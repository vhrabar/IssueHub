package com.github.vhrabar.issuehub.provider.github

import com.github.vhrabar.issuehub.model.Issue
import com.github.vhrabar.issuehub.model.IssueActor
import com.github.vhrabar.issuehub.model.IssueCloseReason
import com.github.vhrabar.issuehub.model.IssueDraft
import com.github.vhrabar.issuehub.model.IssueField
import com.github.vhrabar.issuehub.model.IssueFieldsChange
import com.github.vhrabar.issuehub.model.IssueLabel
import com.github.vhrabar.issuehub.model.IssueMilestone
import com.github.vhrabar.issuehub.model.IssueQuery
import com.github.vhrabar.issuehub.model.IssueState
import com.github.vhrabar.issuehub.model.IssueStateChange
import com.github.vhrabar.issuehub.model.IssueTimelineItem
import com.github.vhrabar.issuehub.model.MilestoneChange
import com.github.vhrabar.issuehub.provider.AuthenticationRequiredException
import com.github.vhrabar.issuehub.provider.IssueWriter
import com.github.vhrabar.issuehub.provider.RateLimitedException
import com.github.vhrabar.issuehub.provider.WriteAccess
import com.github.vhrabar.issuehub.provider.WriteForbiddenException
import com.github.vhrabar.issuehub.settings.IssueHubAccounts
import com.github.vhrabar.issuehub.settings.IssueHubProjectSettings
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList

/** Writes through the provider, against a local server standing in for an Enterprise install. */
class GitHubIssueWriterTest : BasePlatformTestCase() {
    private val accounts get() = IssueHubAccounts.getInstance()
    private val settings get() = IssueHubProjectSettings.getInstance(project)
    private val provider = GitHubIssueProvider()
    private val writer: IssueWriter = provider

    private lateinit var server: HttpServer
    private val requests = CopyOnWriteArrayList<String>()

    @Volatile
    private var status = 200

    @Volatile
    private var answer = ""

    @Volatile
    private var scopes: String? = null

    @Volatile
    private var etag: String? = null

    override fun setUp() {
        super.setUp()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            requests += "${exchange.requestMethod} ${exchange.requestURI.path}"
            exchange.requestBody.readBytes()
            val bytes = answer.toByteArray(StandardCharsets.UTF_8)
            scopes?.let { exchange.responseHeaders.add("X-OAuth-Scopes", it) }
            etag?.let { exchange.responseHeaders.add("ETag", it) }
            if (etag != null && exchange.requestHeaders.getFirst("If-None-Match") == etag) {
                exchange.sendResponseHeaders(304, -1)
                exchange.close()
            } else {
                exchange.sendResponseHeaders(status, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        server.start()
    }

    override fun tearDown() {
        try {
            server.stop(0)
            settings.repositoryOverride = null
            accounts.accounts.forEach(accounts::remove)
        } finally {
            super.tearDown()
        }
    }

    private fun signIn() {
        accounts.add("github", "http://127.0.0.1:${server.address.port}", "mona", "secret")
        settings.repositoryOverride = "127.0.0.1/octocat/hello-world"
    }

    private val issue =
        Issue(
            id = 7,
            displayNumber = "#7",
            title = "T",
            state = IssueState.OPEN,
            labels = listOf(IssueLabel("bug")),
            assignees = listOf(IssueActor("hubot")),
            milestone = IssueMilestone(1, "v1"),
            url = "http://127.0.0.1/octocat/hello-world/issues/7",
            createdAt = "2026-01-01T00:00:00Z",
            updatedAt = "2026-01-01T00:00:00Z",
        )

    private fun issueJson(
        state: String = "open",
        title: String = "T",
        extra: String = "",
        labels: String = """[{"name":"bug"}]""",
        assignees: String = """[{"login":"hubot"}]""",
        milestone: String = """{"number":1,"title":"v1"}""",
    ) = """{"number":7,"title":"$title","state":"$state",$extra"labels":$labels,"assignees":$assignees,"milestone":$milestone,
        "user":{"login":"mona","avatar_url":"https://a/mona"},"html_url":"http://127.0.0.1/octocat/hello-world/issues/7",
        "created_at":"2026-01-01T00:00:00Z","updated_at":"2026-02-02T00:00:00Z"}"""

    fun testWritingNeedsAnAccount() {
        settings.repositoryOverride = "octocat/hello-world"
        assertEquals(WriteAccess.DENIED, writer.canWrite(project))

        signIn()
        assertEquals(WriteAccess.UNKNOWN, writer.canWrite(project))
    }

    fun testWriteAccessFollowsWhatTheAccountMayDo() {
        signIn()
        val account = accounts.accounts.single()

        accounts.update(account.copy(canWriteIssues = true))
        assertEquals(WriteAccess.ALLOWED, writer.canWrite(project))

        accounts.update(account.copy(canWriteIssues = false))
        assertEquals(WriteAccess.DENIED, writer.canWrite(project))
    }

    fun testCheckingATokenTellsWhetherItMayWrite() {
        answer = """{"login":"mona"}"""
        scopes = "read:project"

        val verification = runBlocking { provider.verifyToken("http://127.0.0.1:${server.address.port}", "secret") }

        assertEquals(false, verification.canWriteIssues)
    }

    fun testLoadingTheListFillsInWriteAccess() {
        signIn()
        answer = "[]"
        scopes = "repo, read:project"

        runBlocking { provider.fetchIssues(project, IssueQuery()) }

        assertEquals(true, accounts.accounts.single().canWriteIssues)
        assertEquals(WriteAccess.ALLOWED, writer.canWrite(project))
    }

    /** A 304 replays the stored list, but its own headers say what the token may do now. */
    fun testAnUnchangedListStillNoticesChangedScopes() {
        signIn()
        answer = "[]"
        etag = "\"v1\""
        scopes = "read:project"
        runBlocking { provider.fetchIssues(project, IssueQuery()) }
        assertEquals(WriteAccess.DENIED, writer.canWrite(project))

        scopes = "repo"
        runBlocking { provider.fetchIssues(project, IssueQuery()) }

        assertEquals(WriteAccess.ALLOWED, writer.canWrite(project))
    }

    fun testAListWithoutScopesLeavesWriteAccessUnknown() {
        signIn()
        answer = "[]"

        runBlocking { provider.fetchIssues(project, IssueQuery()) }

        assertEquals(WriteAccess.UNKNOWN, writer.canWrite(project))
    }

    fun testAWriteWithoutAnAccountAsksForOne() {
        settings.repositoryOverride = "octocat/hello-world"

        val error = runCatching { runBlocking { writer.createIssue(project, IssueDraft("T")) } }.exceptionOrNull()

        assertEquals(AuthenticationRequiredException.Reason.MISSING, (error as AuthenticationRequiredException).reason)
    }

    fun testACommentComesBackAsStored() {
        signIn()
        status = 201
        answer =
            """{"user":{"login":"mona"},"created_at":"2026-02-02T00:00:00Z","body":"Hi","body_html":"<p>Hi</p>"}"""

        val comment = runBlocking { writer.addComment(project, issue, "Hi") }

        assertEquals("mona", comment.actor?.login)
        assertEquals("<p>Hi</p>", comment.bodyHtml)
        assertEquals(listOf("POST /repos/octocat/hello-world/issues/7/comments"), requests)
    }

    fun testClosingReportsTheNewStateAndItsHistoryEntry() {
        signIn()
        answer = issueJson(state = "closed", extra = """"state_reason":"not_planned",""")

        val update = runBlocking { writer.setState(project, issue, IssueStateChange.Close(IssueCloseReason.NOT_PLANNED)) }

        assertEquals(IssueState.CLOSED, update.issue.state)
        assertEquals(
            listOf(
                IssueTimelineItem.StateChange(
                    IssueActor("mona", "https://a/mona"),
                    "2026-02-02T00:00:00Z",
                    IssueState.CLOSED,
                    "not_planned",
                ),
            ),
            update.events,
        )
    }

    fun testChangedFieldsBecomeHistoryEntries() {
        signIn()
        answer =
            issueJson(
                labels = """[{"name":"docs"}]""",
                assignees = """[{"login":"mona"}]""",
                milestone = """{"number":2,"title":"v2"}""",
            )
        val change =
            IssueFieldsChange(setOf("docs"), setOf("mona"), MilestoneChange.Set(IssueMilestone(2, "v2")))

        val update = runBlocking { writer.updateFields(project, issue, change) }

        assertEmpty(update.ignoredFields)
        assertEquals(
            listOf("+docs", "-bug", "+mona", "-hubot", "-v1", "+v2"),
            update.events.map {
                when (it) {
                    is IssueTimelineItem.LabelChange -> sign(it.added) + it.label.name
                    is IssueTimelineItem.AssigneeChange -> sign(it.added) + it.assignee.login
                    is IssueTimelineItem.MilestoneChange -> sign(it.added) + it.milestone.title
                    else -> it.toString()
                }
            },
        )
    }

    fun testARenameBecomesAHistoryEntryAndIsNeverReportedIgnored() {
        signIn()
        answer = issueJson(title = "Better")

        val update = runBlocking { writer.updateFields(project, issue, IssueFieldsChange(title = "Better")) }

        assertEquals("Better", update.issue.title)
        assertEmpty(update.ignoredFields)
        assertEquals(
            listOf(IssueTimelineItem.Renamed(IssueActor("mona", "https://a/mona"), "2026-02-02T00:00:00Z", "T", "Better")),
            update.events,
        )
    }

    private fun sign(added: Boolean) = if (added) "+" else "-"

    fun testFieldsGitHubSilentlyDroppedAreReported() {
        signIn()
        answer = issueJson()
        val change = IssueFieldsChange(setOf("docs"), setOf("mona"), MilestoneChange.Clear)

        val update = runBlocking { writer.updateFields(project, issue, change) }

        assertEquals(setOf(IssueField.LABELS, IssueField.ASSIGNEES, IssueField.MILESTONE), update.ignoredFields)
        assertEmpty(update.events)
    }

    fun testOnlyFieldsThatWereAskedForCanBeIgnored() {
        signIn()
        answer = issueJson()

        val update = runBlocking { writer.updateFields(project, issue, IssueFieldsChange(labels = setOf("BUG"))) }

        assertEmpty(update.ignoredFields)
    }

    fun testANewIssueReportsTheFieldsItWasFiledWithout() {
        signIn()
        status = 201
        answer = issueJson(labels = "[]", assignees = "[]", milestone = "null")

        val update = runBlocking { writer.createIssue(project, IssueDraft("T", labels = setOf("bug"))) }

        assertEquals(7, update.issue.id)
        assertEquals(setOf(IssueField.LABELS), update.ignoredFields)
    }

    fun testAnIssueFromAnotherRepositoryIsNeverWrittenTo() {
        signIn()
        settings.repositoryOverride = "127.0.0.1/octocat/other"

        val error = runCatching { runBlocking { writer.addComment(project, issue, "Hi") } }.exceptionOrNull()

        assertTrue(error.toString(), error?.message.orEmpty().startsWith("This issue isn't in octocat/other"))
        assertEmpty(requests)
    }

    fun testTheRepositoryIsComparedByHostOwnerAndName() {
        val repo = RepoCoordinates("octocat", "hello-world")

        fun at(url: String) = issue.copy(url = url).isIn(repo)

        assertTrue(at("https://github.com/octocat/hello-world/issues/7"))
        assertTrue(at("https://github.com/Octocat/Hello-World/issues/7"))
        assertFalse(at("https://github.com/octocat/hello/issues/7"))
        assertFalse(at("https://github.com/someone/hello-world/issues/7"))
        assertFalse(at("https://ghe.example.com/octocat/hello-world/issues/7"))
        // Seen from an Enterprise repository, the same name on github.com is another one too.
        assertFalse(
            issue
                .copy(url = "https://github.com/octocat/hello-world/issues/7")
                .isIn(repo.copy(host = "ghe.example.com")),
        )
    }

    private fun failedComment(): Throwable? = runCatching { runBlocking { writer.addComment(project, issue, "Hi") } }.exceptionOrNull()

    fun testATokenWithoutPermissionTurnsWritesOffAndSaysWhereToFixIt() {
        signIn()
        status = 403
        answer = """{"message":"Resource not accessible by personal access token"}"""

        val error = failedComment() as WriteForbiddenException

        assertTrue(error.message.orEmpty(), error.message.orEmpty().startsWith("The GitHub token isn't allowed to change issues in"))
        assertEquals("http://127.0.0.1:${server.address.port}/settings/personal-access-tokens", error.tokenPageUrl)
        assertEquals(WriteAccess.DENIED, writer.canWrite(project))
    }

    fun testARefusalOnOneRepositoryLeavesOthersAlone() {
        signIn()
        status = 403
        answer = """{"message":"Resource not accessible by personal access token"}"""
        failedComment()

        settings.repositoryOverride = "127.0.0.1/octocat/other"

        assertEquals(WriteAccess.UNKNOWN, writer.canWrite(project))
    }

    fun testAddingTheAccountAgainGivesItANewChance() {
        signIn()
        status = 403
        answer = """{"message":"Resource not accessible by personal access token"}"""
        failedComment()

        accounts.remove(accounts.accounts.single())
        signIn()

        assertEquals(WriteAccess.UNKNOWN, writer.canWrite(project))
    }

    fun testALockedIssueDoesNotTurnWritesOff() {
        signIn()
        status = 403
        answer = """{"message":"Unable to create comment because issue is locked."}"""

        val error = failedComment()

        assertEquals("GitHub refused the change (403): Unable to create comment because issue is locked.", error?.message)
        assertEquals(WriteAccess.UNKNOWN, writer.canWrite(project))
    }

    fun testARateLimitDoesNotTurnWritesOff() {
        signIn()
        status = 403
        answer = """{"message":"You have exceeded a secondary rate limit."}"""

        assertTrue(failedComment() is RateLimitedException)
        assertEquals(WriteAccess.UNKNOWN, writer.canWrite(project))
    }

    fun testARefusedTokenIsReportedAsSuch() {
        signIn()
        status = 401
        answer = """{"message":"Bad credentials"}"""

        val error = runCatching { runBlocking { writer.addComment(project, issue, "Hi") } }.exceptionOrNull()

        assertEquals(AuthenticationRequiredException.Reason.REJECTED, (error as AuthenticationRequiredException).reason)
    }
}
