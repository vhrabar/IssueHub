package com.github.vhrabar.issuehub.provider.github

import com.github.vhrabar.issuehub.model.IssueQuery
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets

class GitHubConditionalRequestTest {
    private lateinit var server: HttpServer
    private val cache = ConditionalCache(capacity = 2)
    private lateinit var client: GitHubClient
    private val repo = RepoCoordinates("octocat", "hello-world")

    /** What GitHub would currently hold: its tag and body. */
    private var etag: String? = "\"v1\""
    private var body = issuesJson(1, 2)
    private var status = 200

    /** The `If-None-Match` each request arrived with, in order. */
    private val sentTags = mutableListOf<String?>()

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val asked = exchange.requestHeaders.getFirst("If-None-Match")
            sentTags += asked
            exchange.responseHeaders.add("Link", "<http://x?page=2>; rel=\"next\"")
            etag?.let { exchange.responseHeaders.add("ETag", it) }
            if (status == 200 && asked != null && asked == etag) {
                exchange.sendResponseHeaders(304, -1)
                exchange.close()
                return@createContext
            }
            val bytes = (if (status == 200) body else """{"message":"x"}""").toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        client = GitHubClient(baseUrl = "http://127.0.0.1:${server.address.port}", conditionalCache = cache)
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun fetch(
        token: String? = "token-a",
        query: IssueQuery = IssueQuery(),
    ) = runBlocking { client.fetchIssues(repo, token, query) }

    @Test
    fun `an unchanged list is answered from the earlier response`() {
        val first = fetch()
        val second = fetch()

        assertEquals(listOf(null, "\"v1\""), sentTags)
        assertEquals(first.issues.map { it.number }, second.issues.map { it.number })
        assertTrue("Link of the stored answer still says more pages follow", second.hasNext)
    }

    @Test
    fun `a changed list replaces the stored answer and its tag`() {
        fetch()
        etag = "\"v2\""
        body = issuesJson(3)

        assertEquals(listOf(3), fetch().issues.map { it.number })
        fetch()

        assertEquals(listOf(null, "\"v1\"", "\"v2\""), sentTags)
    }

    @Test
    fun `one account never gets an answer stored for another`() {
        fetch(token = "token-a")
        fetch(token = "token-b")
        fetch(token = null)

        assertEquals(listOf(null, null, null), sentTags)
    }

    @Test
    fun `a failed request drops the stored answer`() {
        fetch()
        status = 404
        try {
            fetch()
            fail("expected the 404 to surface")
        } catch (e: GitHubApiException) {
            assertEquals(404, e.status)
        }
        status = 200
        fetch()

        assertEquals(listOf(null, "\"v1\"", null), sentTags)
    }

    @Test
    fun `an untagged answer is not stored`() {
        etag = null
        fetch()
        fetch()

        assertEquals(listOf(null, null), sentTags)
        assertEquals(0, cache.size)
    }

    @Test
    fun `the least recently used answer is dropped past capacity`() {
        val pageOne = IssueQuery(page = 1)
        val pageTwo = IssueQuery(page = 2)
        val pageThree = IssueQuery(page = 3)
        fetch(query = pageOne)
        fetch(query = pageTwo)
        fetch(query = pageOne) // touches page one, so page two is now the oldest
        fetch(query = pageThree)
        sentTags.clear()

        fetch(query = pageOne)
        fetch(query = pageTwo)

        assertEquals(2, cache.size)
        assertEquals("page one survived", "\"v1\"", sentTags[0])
        assertNull("page two was evicted", sentTags[1])
    }

    private fun issuesJson(vararg numbers: Int): String =
        numbers.joinToString(",", "[", "]") { n ->
            """
            {"number": $n, "title": "Issue $n", "state": "open",
             "html_url": "https://github.com/octocat/hello-world/issues/$n",
             "created_at": "2026-07-19T10:00:00Z", "updated_at": "2026-07-20T10:00:00Z"}
            """.trimIndent()
        }
}
