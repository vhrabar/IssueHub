package com.github.vhrabar.issuehub.provider.github

import com.github.vhrabar.issuehub.model.IssueCloseReason
import com.github.vhrabar.issuehub.model.IssueDraft
import com.github.vhrabar.issuehub.model.IssueFieldsChange
import com.github.vhrabar.issuehub.model.IssueMilestone
import com.github.vhrabar.issuehub.model.IssueQuery
import com.github.vhrabar.issuehub.model.IssueStateChange
import com.github.vhrabar.issuehub.model.MilestoneChange
import com.github.vhrabar.issuehub.provider.NetworkUnavailableException
import com.github.vhrabar.issuehub.provider.WriteOutcomeUnknownException
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class GitHubWriteRequestTest {
    private enum class Answer { NORMAL, DROP, HANG }

    private data class Received(
        val method: String,
        val path: String,
        val body: String,
        val accept: String?,
        val conditional: Boolean,
    )

    private lateinit var server: HttpServer
    private lateinit var client: GitHubClient
    private val executor = Executors.newCachedThreadPool()
    private val release = CountDownLatch(1)
    private val repo = RepoCoordinates("octocat", "hello-world")

    private val received = CopyOnWriteArrayList<Received>()
    private val writes get() = received.filter { it.method != "GET" }

    /** How writes are answered; reads always succeed with an `ETag`. */
    @Volatile
    private var answer = Answer.NORMAL

    @Volatile
    private var status = 200

    @Volatile
    private var body = ISSUE

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = executor
        server.createContext("/") { exchange ->
            val request =
                Received(
                    exchange.requestMethod,
                    exchange.requestURI.path,
                    exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8),
                    exchange.requestHeaders.getFirst("Accept"),
                    exchange.requestHeaders.getFirst("If-None-Match") != null,
                )
            received += request
            val reading = request.method == "GET"
            if (!reading && answer == Answer.HANG) release.await()
            if (!reading && answer != Answer.NORMAL) {
                exchange.close()
                return@createContext
            }
            if (reading) exchange.responseHeaders.add("ETag", "\"v1\"")
            val text = if (reading) readBody(request.path) else body
            val bytes = text.toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(if (reading) 200 else status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        client = GitHubClient("http://127.0.0.1:${server.address.port}")
    }

    @After
    fun tearDown() {
        release.countDown()
        server.stop(0)
        executor.shutdownNow()
    }

    private fun readBody(path: String): String =
        when {
            path == "/search/issues" -> """{"items":[]}"""
            path.endsWith("/issues/7") || path.endsWith("/issues/70") -> ISSUE
            else -> "[]"
        }

    private fun assertSent(
        method: String,
        path: String,
        json: String,
    ) {
        val write = writes.single()
        assertEquals(method, write.method)
        assertEquals("/repos/octocat/hello-world$path", write.path)
        assertEquals(Json.parseToJsonElement(json), Json.parseToJsonElement(write.body))
    }

    private fun comment() = runBlocking { client.addComment(repo, "t", 7, "Hi") }

    private fun updateFields(change: IssueFieldsChange) = runBlocking { client.updateFields(repo, "t", 7, change) }

    @Test
    fun `a comment is posted and comes back as a timeline comment`() {
        status = 201
        body =
            """{"user":{"login":"mona"},"created_at":"2026-01-01T00:00:00Z","updated_at":"2026-01-01T00:00:00Z",
            "body":"Hi","body_html":"<p>Hi</p>","html_url":"https://github.com/c/1"}"""

        val comment = comment()

        assertSent("POST", "/issues/7/comments", """{"body":"Hi"}""")
        assertEquals("application/vnd.github.full+json", writes.single().accept)
        assertEquals("<p>Hi</p>", comment.bodyHtml)
        assertNotNull(comment.toTimelineItem())
    }

    @Test
    fun `a preview is rendered as GitHub would in the repository`() {
        body = "<p><strong>Hi</strong> <a href=\"https://github.com/octocat/hello-world/issues/7\">#7</a></p>"

        val html = runBlocking { client.renderMarkdown(repo, "t", "**Hi** #7") }

        val sent = writes.single()
        assertEquals("POST" to "/markdown", sent.method to sent.path)
        assertEquals(
            Json.parseToJsonElement("""{"text":"**Hi** #7","mode":"gfm","context":"octocat/hello-world"}"""),
            Json.parseToJsonElement(sent.body),
        )
        assertEquals(body, html)
    }

    @Test
    fun `closing sends the reason`() {
        runBlocking { client.setState(repo, "t", 7, IssueStateChange.Close(IssueCloseReason.NOT_PLANNED)) }

        assertSent("PATCH", "/issues/7", """{"state":"closed","state_reason":"not_planned"}""")
    }

    @Test
    fun `reopening sends the open state`() {
        runBlocking { client.setState(repo, "t", 7, IssueStateChange.Reopen) }

        assertSent("PATCH", "/issues/7", """{"state":"open","state_reason":"reopened"}""")
    }

    @Test
    fun `only the fields that change are sent`() {
        updateFields(IssueFieldsChange(labels = setOf("bug", "help wanted")))

        assertSent("PATCH", "/issues/7", """{"labels":["bug","help wanted"]}""")
    }

    @Test
    fun `clearing fields sends empty lists and an explicit null`() {
        updateFields(IssueFieldsChange(emptySet(), emptySet(), MilestoneChange.Clear))

        assertSent("PATCH", "/issues/7", """{"labels":[],"assignees":[],"milestone":null}""")
    }

    @Test
    fun `a new title is sent on its own`() {
        updateFields(IssueFieldsChange(title = "Crash on start"))

        assertSent("PATCH", "/issues/7", """{"title":"Crash on start"}""")
    }

    @Test
    fun `a milestone is set by number`() {
        updateFields(IssueFieldsChange(milestone = MilestoneChange.Set(IssueMilestone(3, "v3"))))

        assertSent("PATCH", "/issues/7", """{"milestone":3}""")
    }

    @Test
    fun `a new issue carries every field that was filled in`() {
        status = 201
        val draft = IssueDraft("Title", "Text", setOf("bug"), setOf("mona"), IssueMilestone(3, "v3"))

        val created = runBlocking { client.createIssue(repo, "t", draft) }

        assertSent(
            "POST",
            "/issues",
            """{"title":"Title","body":"Text","labels":["bug"],"assignees":["mona"],"milestone":3}""",
        )
        assertEquals(7, created.number)
    }

    @Test
    fun `a new issue leaves out fields that are empty`() {
        status = 201
        runBlocking { client.createIssue(repo, "t", IssueDraft("Title")) }

        assertSent("POST", "/issues", """{"title":"Title"}""")
    }

    @Test
    fun `a server error leaves the outcome unknown and is not sent again`() {
        listOf(500, 502, 503, 504).forEach {
            received.clear()
            status = it

            assertThrows(WriteOutcomeUnknownException::class.java) { comment() }

            assertEquals("status $it", 1, writes.size)
        }
    }

    @Test
    fun `a write that gets no answer in time is not sent again`() {
        answer = Answer.HANG
        client = GitHubClient("http://127.0.0.1:${server.address.port}", requestTimeout = Duration.ofMillis(500))

        val error = assertThrows(WriteOutcomeUnknownException::class.java) { comment() }

        assertEquals("127.0.0.1", error.server)
        assertEquals(1, writes.size)
    }

    @Test
    fun `a write whose connection drops is not sent again`() {
        answer = Answer.DROP

        assertThrows(WriteOutcomeUnknownException::class.java) { comment() }
        assertEquals(1, writes.size)

        received.clear()
        assertThrows(WriteOutcomeUnknownException::class.java) { updateFields(IssueFieldsChange(labels = emptySet())) }
        assertEquals(1, writes.size)
    }

    @Test
    fun `a write that never connected is an ordinary network failure`() {
        val unusedPort = ServerSocket(0).use { it.localPort }
        client = GitHubClient("http://127.0.0.1:$unusedPort")

        val error = assertThrows(NetworkUnavailableException::class.java) { comment() }

        assertEquals(NetworkUnavailableException.Kind.OFFLINE, error.kind)
    }

    @Test
    fun `an accepted write with an unreadable answer counts as unconfirmed`() {
        body = "not json"

        assertThrows(WriteOutcomeUnknownException::class.java) { updateFields(IssueFieldsChange(labels = emptySet())) }
    }

    @Test
    fun `a refused write says why in GitHub's words`() {
        status = 403
        body = """{"message":"Unable to create comment because issue is locked."}"""

        val error = assertThrows(GitHubApiException::class.java) { comment() }

        assertEquals("GitHub refused the change (403): Unable to create comment because issue is locked.", error.message)
        assertEquals(403, error.status)
        assertNull(error.rateLimitResetAt)
    }

    @Test
    fun `a rejected write lists what was wrong with it`() {
        status = 422
        body = """{"message":"Validation Failed","errors":[{"field":"title","code":"missing"},"Body is too long"]}"""

        val error = assertThrows(GitHubApiException::class.java) { comment() }

        assertEquals("GitHub refused the change (422): Validation Failed; title missing; Body is too long", error.message)
    }

    @Test
    fun `a rate limited write still says when it lifts`() {
        status = 403
        body = """{"message":"You have exceeded a secondary rate limit."}"""

        assertNotNull(assertThrows(GitHubApiException::class.java) { comment() }.rateLimitResetAt)
    }

    /** Reads everything once so it is stored, for two accounts. */
    private fun fillCache() =
        runBlocking {
            listOf("t", "other").forEach { token ->
                client.fetchIssues(repo, token, IssueQuery())
                client.fetchIssues(repo, token, IssueQuery(text = "crash"))
                client.fetchIssue(repo, token, 7)
                client.fetchIssue(repo, token, 70)
                client.fetchTimeline(repo, token, 7)
                client.fetchLabels(repo, token)
            }
        }

    /** Reads it all again, returning the paths GitHub was asked about without an earlier answer to go by. */
    private fun rereadInFull(): List<String> {
        received.clear()
        fillCache()
        return received.filterNot { it.conditional }.map { it.path }
    }

    @Test
    fun `a write drops the stored answers it outdates for every account and keeps the rest`() {
        fillCache()
        assertEquals(emptyList<String>(), rereadInFull())

        updateFields(IssueFieldsChange(labels = emptySet()))

        val issues = "/repos/octocat/hello-world/issues"
        val outdated = listOf(issues, "/search/issues", "$issues/7", "$issues/7/timeline")
        assertEquals(outdated + outdated, rereadInFull())
    }

    @Test
    fun `an unconfirmed write drops the stored answers too`() {
        fillCache()
        status = 503

        assertThrows(WriteOutcomeUnknownException::class.java) { comment() }

        assertTrue("/repos/octocat/hello-world/issues/7" in rereadInFull())
    }

    @Test
    fun `a refused write keeps the stored answers`() {
        fillCache()
        status = 403

        assertThrows(GitHubApiException::class.java) { comment() }

        assertEquals(emptyList<String>(), rereadInFull())
    }

    private companion object {
        const val ISSUE =
            """{"number":7,"title":"T","state":"open","html_url":"https://github.com/octocat/hello-world/issues/7",
            "created_at":"2026-01-01T00:00:00Z","updated_at":"2026-01-01T00:00:00Z"}"""
    }
}
