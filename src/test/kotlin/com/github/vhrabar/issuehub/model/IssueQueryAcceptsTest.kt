package com.github.vhrabar.issuehub.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IssueQueryAcceptsTest {
    private val issue =
        Issue(
            id = 1,
            displayNumber = "#1",
            title = "Crash on start",
            state = IssueState.OPEN,
            labels = listOf(IssueLabel("Bug"), IssueLabel("ui")),
            assignees = listOf(IssueActor("mona"), IssueActor("hubot")),
            milestone = IssueMilestone(3, "v3"),
            author = IssueActor("octocat"),
            url = "https://github.com/octocat/hello/issues/1",
            createdAt = "2026-01-01T00:00:00Z",
            updatedAt = "2026-01-01T00:00:00Z",
        )

    private fun check(
        expected: Boolean,
        query: IssueQuery,
        issue: Issue = this.issue,
    ) = assertEquals(query.toString(), expected, query.accepts(issue))

    @Test
    fun `state`() {
        val closed = issue.copy(state = IssueState.CLOSED)
        check(true, IssueQuery())
        check(false, IssueQuery(), closed)
        check(false, IssueQuery(state = IssueStateFilter.CLOSED))
        check(true, IssueQuery(state = IssueStateFilter.CLOSED), closed)
        check(true, IssueQuery(state = IssueStateFilter.ALL), closed)
    }

    @Test
    fun `every label has to be there, whatever its case`() {
        check(true, IssueQuery(labels = setOf("bug")))
        check(true, IssueQuery(labels = setOf("bug", "UI")))
        check(false, IssueQuery(labels = setOf("bug", "docs")))
    }

    @Test
    fun `any of the assignees will do`() {
        check(true, IssueQuery(assignee = AssigneeFilter.User("Hubot")))
        check(false, IssueQuery(assignee = AssigneeFilter.User("octocat")))
        check(false, IssueQuery(assignee = AssigneeFilter.Unassigned))
        check(true, IssueQuery(assignee = AssigneeFilter.Unassigned), issue.copy(assignees = emptyList()))
    }

    @Test
    fun `author`() {
        check(true, IssueQuery(author = "Octocat"))
        check(false, IssueQuery(author = "mona"))
        check(false, IssueQuery(author = "mona"), issue.copy(author = null))
    }

    @Test
    fun `milestone`() {
        check(true, IssueQuery(milestone = MilestoneFilter.Named(IssueMilestone(3, "v3"))))
        check(false, IssueQuery(milestone = MilestoneFilter.Named(IssueMilestone(4, "v4"))))
        check(false, IssueQuery(milestone = MilestoneFilter.None))
        check(true, IssueQuery(milestone = MilestoneFilter.None), issue.copy(milestone = null))
    }

    @Test
    fun `a text search is left to the tracker unless another filter already says no`() {
        assertNull(IssueQuery(text = "crash").accepts(issue))
        check(false, IssueQuery(text = "crash"), issue.copy(state = IssueState.CLOSED))
    }
}
