package com.github.vhrabar.issuehub.editor

import com.github.vhrabar.issuehub.model.Issue
import com.github.vhrabar.issuehub.model.IssueActor
import com.github.vhrabar.issuehub.model.IssueState
import com.github.vhrabar.issuehub.model.IssueTimelineItem
import com.github.vhrabar.issuehub.model.IssueUpdate
import com.github.vhrabar.issuehub.toolWindow.IssueChangeListener
import com.github.vhrabar.issuehub.toolWindow.IssueThreadPanel
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.UIUtil

/** The light test project has no repository, so the tab shows the row it was opened from. */
class IssueFileEditorTest : BasePlatformTestCase() {
    private val issue =
        Issue(
            id = 7,
            displayNumber = "#7",
            title = "T",
            state = IssueState.OPEN,
            author = IssueActor("octocat"),
            url = "https://github.com/octocat/hello/issues/7",
            createdAt = "2026-01-01T00:00:00Z",
            updatedAt = "2026-01-01T00:00:00Z",
        )
    private val file = IssueVirtualFile(issue)
    private lateinit var editor: IssueFileEditor

    override fun setUp() {
        super.setUp()
        editor = IssueFileEditor(project, file)
        Disposer.register(testRootDisposable, editor)
    }

    private fun cards() = UIUtil.findComponentOfType(editor.component, IssueThreadPanel::class.java)!!.componentCount

    private fun publish(
        issue: Issue,
        vararg events: IssueTimelineItem,
    ) = project.messageBus.syncPublisher(IssueChangeListener.TOPIC).issueChanged(IssueUpdate(issue, events.toList()))

    private val closed = issue.copy(state = IssueState.CLOSED)
    private val closing = IssueTimelineItem.StateChange(IssueActor("mona"), "2026-01-02T00:00:00Z", IssueState.CLOSED)

    fun testAChangeReachesTheTabAndItsThread() {
        assertEquals(1, cards())

        publish(closed, closing)

        assertEquals(IssueState.CLOSED, file.issue.state)
        assertEquals(2, cards())
    }

    fun testTheSameNumberInAnotherRepositoryIsAnotherIssue() {
        publish(closed.copy(url = "https://github.com/octocat/other/issues/7"), closing)

        assertEquals(IssueState.OPEN, file.issue.state)
        assertEquals(1, cards())
    }

    fun testAClosedTabStopsListening() {
        Disposer.dispose(editor)

        publish(closed, closing)

        assertEquals(IssueState.OPEN, file.issue.state)
        assertEquals(0, UIUtil.findComponentsOfType(editor.component, IssueThreadPanel::class.java).count { it.componentCount > 1 })
    }
}
