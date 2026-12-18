package com.github.vhrabar.issuehub.toolWindow

import com.github.vhrabar.issuehub.model.Issue
import com.github.vhrabar.issuehub.model.IssueQuery
import com.github.vhrabar.issuehub.model.IssueSortDirection
import com.github.vhrabar.issuehub.model.IssueState
import com.github.vhrabar.issuehub.model.IssueStateFilter
import com.github.vhrabar.issuehub.provider.AuthenticationRequiredException
import com.github.vhrabar.issuehub.provider.NetworkUnavailableException
import com.github.vhrabar.issuehub.provider.RateLimitedException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class IssueListSnapshotTest {
    private val now = Instant.parse("2026-11-05T12:00:00Z")

    private fun snapshot(query: IssueQuery = IssueQuery()) = IssueListSnapshot("octocat/hello", query, emptyList(), null, null, now)

    private fun due(
        intervalMinutes: Int = 5,
        lastAttemptAt: Instant? = now.minusSeconds(300),
        rateLimitedUntil: Instant? = null,
        visible: Boolean = true,
        busy: Boolean = false,
        pagesLoaded: Int = 1,
    ) = shouldAutoRefresh(intervalMinutes, lastAttemptAt, now, rateLimitedUntil, visible, busy, pagesLoaded)

    @Test
    fun `a snapshot answers its query however many pages it holds`() {
        assertTrue(snapshot(IssueQuery(page = 3)).matches("octocat/hello", IssueQuery()))
    }

    @Test
    fun `a snapshot does not answer another query or repository`() {
        assertFalse(snapshot().matches("octocat/hello", IssueQuery(state = IssueStateFilter.ALL)))
        assertFalse(snapshot().matches("octocat/fork", IssueQuery()))
    }

    @Test
    fun `rows survive being offline or rate limited whoever asked`() {
        val offline = NetworkUnavailableException(NetworkUnavailableException.Kind.OFFLINE, "api.github.com", "offline")
        val limited = RateLimitedException(now, authenticated = true, message = "limited")
        listOf(true, false).forEach { background ->
            assertTrue(keepsRowsOn(offline, background))
            assertTrue(keepsRowsOn(limited, background))
        }
    }

    @Test
    fun `rows never survive a rejected token`() {
        val rejected = AuthenticationRequiredException(AuthenticationRequiredException.Reason.REJECTED, "rejected")
        assertFalse(keepsRowsOn(rejected, background = true))
        assertFalse(keepsRowsOn(rejected, background = false))
    }

    @Test
    fun `other failures only spare the rows when nobody asked for the reload`() {
        assertTrue(keepsRowsOn(IllegalStateException("500"), background = true))
        assertFalse(keepsRowsOn(IllegalStateException("500"), background = false))
    }

    @Test
    fun `a reload is due once the interval has passed`() {
        assertTrue(due())
        assertTrue(due(lastAttemptAt = null))
        assertFalse(due(lastAttemptAt = now.minusSeconds(299)))
    }

    @Test
    fun `no reload while off, hidden, busy or with further pages loaded`() {
        assertFalse(due(intervalMinutes = 0))
        assertFalse(due(visible = false))
        assertFalse(due(busy = true))
        assertFalse(due(pagesLoaded = 2))
    }

    @Test
    fun `no reload until a rate limit lifts`() {
        assertFalse(due(rateLimitedUntil = now.plusSeconds(1)))
        assertTrue(due(rateLimitedUntil = now))
    }

    private fun issue(
        id: Int,
        state: IssueState = IssueState.OPEN,
        title: String = "Issue $id",
    ) = Issue(
        id = id,
        displayNumber = "#$id",
        title = title,
        state = state,
        url = "https://github.com/octocat/hello/issues/$id",
        createdAt = "2026-01-%02dT00:00:00Z".format(id),
        updatedAt = "2026-01-%02dT00:00:00Z".format(id),
    )

    /** Newest first, as the default query has it. */
    private fun listOfIssues(
        vararg ids: Int,
        query: IssueQuery = IssueQuery(),
        nextPage: Int? = null,
        totalCount: Int? = null,
    ) = IssueListSnapshot("octocat/hello", query, ids.map { issue(it) }, nextPage, totalCount, now)

    private val IssueListSnapshot.ids get() = issues.map { it.id }

    @Test
    fun `a changed issue replaces its row in place`() {
        val changed = listOfIssues(5, 4, 3).withChanged(issue(4, title = "Renamed"))

        assertEquals(listOf("Issue 5", "Renamed", "Issue 3"), changed.issues.map { it.title })
    }

    @Test
    fun `closing an issue takes it out of a list of open ones`() {
        val changed = listOfIssues(5, 4, 3, totalCount = 3).withChanged(issue(4, IssueState.CLOSED))

        assertEquals(listOf(5, 3), changed.ids)
        assertEquals(2, changed.totalCount)
        assertNull("every page was loaded", changed.nextPage)
    }

    @Test
    fun `closing an issue leaves it in a list of all of them`() {
        val changed =
            listOfIssues(5, 4, query = IssueQuery(state = IssueStateFilter.ALL)).withChanged(issue(4, IssueState.CLOSED))

        assertEquals(listOf(IssueState.OPEN, IssueState.CLOSED), changed.issues.map { it.state })
    }

    @Test
    fun `after a row goes the last page is read again so the next one isn't a row short`() {
        val snapshot = listOfIssues(5, 4, 3, query = IssueQuery(page = 2), nextPage = 3)

        assertEquals(2, snapshot.withChanged(issue(4, IssueState.CLOSED)).nextPage)
        assertEquals(3, snapshot.withChanged(issue(4)).nextPage)
    }

    @Test
    fun `a reopened issue returns to where the sort order has it`() {
        assertEquals(listOf(5, 4, 3), listOfIssues(5, 3).withChanged(issue(4)).ids)
        assertEquals(listOf(5, 4, 3), listOfIssues(5, 4).withChanged(issue(3)).ids)

        val oldestFirst = IssueQuery(sortDirection = IssueSortDirection.ASC)
        assertEquals(listOf(3, 4, 5), listOfIssues(3, 5, query = oldestFirst).withChanged(issue(4)).ids)
    }

    @Test
    fun `an issue that belongs on a later page isn't added early`() {
        assertEquals(listOf(5, 4), listOfIssues(5, 4, nextPage = 2).withChanged(issue(3)).ids)
    }

    /** A new issue is the newest, so it heads a newest-first list and ends an oldest-first one. */
    @Test
    fun `a new issue goes where the sort order puts it`() {
        assertEquals(listOf(9, 5, 4), listOfIssues(5, 4).withChanged(issue(9)).ids)
        assertEquals(
            listOf(4, 5, 9),
            listOfIssues(4, 5, query = IssueQuery(sortDirection = IssueSortDirection.ASC)).withChanged(issue(9)).ids,
        )
        // Oldest first with more pages to load: it belongs on the last one.
        assertEquals(
            listOf(4, 5),
            listOfIssues(4, 5, query = IssueQuery(sortDirection = IssueSortDirection.ASC), nextPage = 2).withChanged(issue(9)).ids,
        )
    }

    @Test
    fun `a new issue the filters don't take is left out`() {
        assertEquals(listOf(5, 4), listOfIssues(5, 4, query = IssueQuery(labels = setOf("bug"))).withChanged(issue(9)).ids)
        assertEquals(listOf(5, 4), listOfIssues(5, 4, query = IssueQuery(state = IssueStateFilter.CLOSED)).withChanged(issue(9)).ids)
    }

    @Test
    fun `a text search keeps its rows but takes no new ones`() {
        val search = listOfIssues(5, 4, query = IssueQuery(text = "crash"))

        assertEquals(listOf(5, 4), search.withChanged(issue(4, title = "Renamed")).ids)
        assertEquals(listOf(5, 4), search.withChanged(issue(3)).ids)
        assertEquals(listOf(5), search.withChanged(issue(4, IssueState.CLOSED)).ids)
    }
}
