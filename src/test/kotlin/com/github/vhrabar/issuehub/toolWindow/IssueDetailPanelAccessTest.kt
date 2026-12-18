package com.github.vhrabar.issuehub.toolWindow

import com.github.vhrabar.issuehub.model.Issue
import com.github.vhrabar.issuehub.model.IssueState
import com.github.vhrabar.issuehub.settings.IssueHubAccounts
import com.github.vhrabar.issuehub.settings.IssueHubProjectSettings
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.UIUtil

/**
 * An issue tab follows the accounts page. Nothing here reaches a server: the account added is on a
 * port nobody listens on, and the tab only asks what the account may do.
 */
class IssueDetailPanelAccessTest : BasePlatformTestCase() {
    private val accounts get() = IssueHubAccounts.getInstance()

    override fun tearDown() {
        try {
            IssueHubProjectSettings.getInstance(project).repositoryOverride = null
            accounts.accounts.forEach(accounts::remove)
        } finally {
            super.tearDown()
        }
    }

    /** The light test project has no git remote, so no provider applies until a repository is named. */
    fun testATabOpenedBeforeTheAccountGetsTheCommentBoxOnceItIsAdded() {
        val issue =
            Issue(7, "#7", "T", IssueState.OPEN, url = "http://127.0.0.1/o/r/issues/7", createdAt = "", updatedAt = "")
        val panel = IssueDetailPanel(project, issue)
        Disposer.register(testRootDisposable, panel)
        val box = UIUtil.findComponentOfType(panel, IssueCommentBox::class.java)!!
        assertFalse(box.isVisible)

        accounts.add("github", "http://127.0.0.1:9", "mona", "t")
        IssueHubProjectSettings.getInstance(project).repositoryOverride = "127.0.0.1/o/r"
        accounts.update(accounts.accounts.single().copy(canWriteIssues = true))
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

        assertTrue(box.isVisible)
    }
}
