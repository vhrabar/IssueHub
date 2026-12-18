package com.github.vhrabar.issuehub.toolWindow

import com.github.vhrabar.issuehub.model.Issue
import com.github.vhrabar.issuehub.model.IssueActor
import com.github.vhrabar.issuehub.model.IssueField
import com.github.vhrabar.issuehub.model.IssueFieldsChange
import com.github.vhrabar.issuehub.model.IssueFilterOptions
import com.github.vhrabar.issuehub.model.IssueLabel
import com.github.vhrabar.issuehub.model.IssueMilestone
import com.github.vhrabar.issuehub.model.IssueState
import com.github.vhrabar.issuehub.model.MilestoneChange
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class IssueFieldEditsTest : BasePlatformTestCase() {
    private val v1 = IssueMilestone(1, "v1")
    private val v2 = IssueMilestone(2, "v2")
    private val issue =
        Issue(
            id = 7,
            displayNumber = "#7",
            title = "T",
            state = IssueState.OPEN,
            labels = listOf(IssueLabel("bug"), IssueLabel("ui")),
            assignees = listOf(IssueActor("mona")),
            milestone = v1,
            url = "https://github.com/octocat/hello/issues/7",
            createdAt = "",
            updatedAt = "",
        )

    fun testTicksThatChangeNothingSendNothing() {
        assertNull(labelsChange(issue, setOf("ui", "bug")))
        assertNull(labelsChange(issue, setOf("BUG", "ui")))
        assertNull(assigneesChange(issue, setOf("Mona")))
        assertNull(milestoneChange(issue, v1))
    }

    fun testTheWholeNewSetIsSent() {
        assertEquals(IssueFieldsChange(labels = setOf("bug", "docs")), labelsChange(issue, setOf("bug", "docs")))
        assertEquals(IssueFieldsChange(assignees = setOf("mona", "hubot")), assigneesChange(issue, setOf("mona", "hubot")))
        assertEquals(IssueFieldsChange(milestone = MilestoneChange.Set(v2)), milestoneChange(issue, v2))
    }

    /** An empty set is a change of its own: it takes every label away, where null would leave them. */
    fun testClearingEverythingIsSentAsEmpty() {
        assertEquals(IssueFieldsChange(labels = emptySet()), labelsChange(issue, emptySet()))
        assertEquals(IssueFieldsChange(assignees = emptySet()), assigneesChange(issue, emptySet()))
        assertEquals(IssueFieldsChange(milestone = MilestoneChange.Clear), milestoneChange(issue, null))
        assertNull(milestoneChange(issue.copy(milestone = null), null))
    }

    /** Only the first page of each list is read, so what the issue has is offered even when it isn't on it. */
    fun testWhatTheIssueHasIsAlwaysOffered() {
        val options =
            IssueFilterOptions(labels = listOf(IssueLabel("docs"), IssueLabel("BUG")), assignees = listOf("hubot"), milestones = listOf(v2))

        assertEquals(listOf("bug", "docs", "ui"), labelChoices(options, issue.labels).map { it.name })
        assertEquals(listOf("hubot", "mona"), assigneeChoices(options, listOf("mona")))
        assertEquals(listOf(v1, v2), milestoneChoices(options, v1))
    }

    fun testTheCurrentUserComesFirstAmongAssignees() {
        assertEquals(
            listOf("zed", "hubot", "mona"),
            assigneeChoices(IssueFilterOptions(assignees = listOf("hubot"), currentUser = "zed"), listOf("mona")),
        )
    }

    fun testSkippedFieldsAreNamed() {
        assertNull(ignoredFieldsText(emptySet()))
        assertEquals(
            "GitHub didn't change the labels and assignees. This needs triage or push access.",
            ignoredFieldsText(setOf(IssueField.ASSIGNEES, IssueField.LABELS)),
        )
    }
}
