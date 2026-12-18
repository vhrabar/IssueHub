package com.github.vhrabar.issuehub.toolWindow

import com.github.vhrabar.issuehub.model.Issue
import com.github.vhrabar.issuehub.model.IssueActor
import com.github.vhrabar.issuehub.model.IssueCloseReason
import com.github.vhrabar.issuehub.model.IssueDraft
import com.github.vhrabar.issuehub.model.IssueFieldsChange
import com.github.vhrabar.issuehub.model.IssuePage
import com.github.vhrabar.issuehub.model.IssueQuery
import com.github.vhrabar.issuehub.model.IssueState
import com.github.vhrabar.issuehub.model.IssueStateChange
import com.github.vhrabar.issuehub.model.IssueTimelineItem
import com.github.vhrabar.issuehub.model.IssueUpdate
import com.github.vhrabar.issuehub.provider.IssueProvider
import com.github.vhrabar.issuehub.provider.IssueWriter
import com.github.vhrabar.issuehub.provider.WriteAccess
import com.github.vhrabar.issuehub.provider.WriteForbiddenException
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.util.concurrent.CopyOnWriteArrayList

class IssueCommentBoxTest : BasePlatformTestCase() {
    private val issue =
        Issue(
            id = 7,
            displayNumber = "#7",
            title = "T",
            state = IssueState.OPEN,
            commentCount = 2,
            url = "https://github.com/octocat/hello/issues/7",
            createdAt = "2026-01-01T00:00:00Z",
            updatedAt = "2026-01-01T00:00:00Z",
        )
    private val comment = IssueTimelineItem.Comment(IssueActor("mona"), "2026-01-02T00:00:00Z", body = "Hi")

    /** Answers every comment with [answer], or fails with it. */
    private inner class Writer :
        IssueProvider,
        IssueWriter {
        val posted = CopyOnWriteArrayList<String>()

        @Volatile
        var answer: Result<IssueTimelineItem.Comment> = Result.success(comment)

        @Volatile
        var access = WriteAccess.UNKNOWN

        @Volatile
        var previews = true

        @Volatile
        var rendered: Result<String> = Result.success("<p><b>Hi</b></p>")

        override val previewsMarkdown get() = previews

        override suspend fun renderMarkdown(
            project: Project,
            markdown: String,
        ) = rendered.getOrThrow()

        override val identifier = "test"
        override val displayName = "Test"

        override fun isApplicable(project: Project) = true

        override fun sourceLabel(project: Project) = null

        override suspend fun fetchIssues(
            project: Project,
            query: IssueQuery,
        ) = IssuePage(emptyList())

        override fun canWrite(project: Project) = access

        override suspend fun addComment(
            project: Project,
            issue: Issue,
            body: String,
        ): IssueTimelineItem.Comment {
            posted += body
            return answer.getOrThrow()
        }

        val stateChanges = CopyOnWriteArrayList<IssueStateChange>()

        @Volatile
        var stateFailure: Throwable? = null

        override suspend fun setState(
            project: Project,
            issue: Issue,
            change: IssueStateChange,
        ): IssueUpdate {
            stateChanges += change
            stateFailure?.let { throw it }
            val closed = change is IssueStateChange.Close
            return IssueUpdate(issue.copy(state = if (closed) IssueState.CLOSED else IssueState.OPEN))
        }

        override suspend fun updateFields(
            project: Project,
            issue: Issue,
            change: IssueFieldsChange,
        ) = error("not used")

        override suspend fun createIssue(
            project: Project,
            draft: IssueDraft,
        ) = error("not used")
    }

    private val writer = Writer()
    private val drafts get() = IssueDrafts.getInstance(project)
    private val updates = CopyOnWriteArrayList<IssueUpdate>()

    override fun setUp() {
        super.setUp()
        project.messageBus.connect(testRootDisposable).subscribe(IssueChangeListener.TOPIC, IssueChangeListener { updates += it })
    }

    override fun tearDown() {
        try {
            drafts[issue.url] = ""
        } finally {
            super.tearDown()
        }
    }

    private fun box(target: Issue = issue) =
        IssueCommentBox(project, { target }, { writer }).also { Disposer.register(testRootDisposable, it) }

    private fun IssueCommentBox.preview() {
        showTab(previewing = true)
        PlatformTestUtil.waitWithEventsDispatching("the preview didn't finish", { !isRendering }, 10)
    }

    fun testPreviewingAndGoingBackKeepsTheText() {
        val box = box()
        box.editor.text = "**Hi**"

        box.preview()
        box.showTab(previewing = false)

        assertTrue(box.previewHtml, box.previewHtml.contains("<b>Hi</b>"))
        assertEquals("**Hi**", box.editor.text)
        assertEquals("**Hi**", drafts[issue.url])
    }

    fun testAFailedPreviewLeavesTheTextAlone() {
        writer.rendered = Result.failure(IllegalStateException("Offline."))
        val box = box()
        box.editor.text = "**Hi**"

        box.preview()

        assertTrue(box.previewHtml, box.previewHtml.contains("Offline."))
        assertEquals("**Hi**", box.editor.text)
    }

    private fun IssueCommentBox.waitForWrite() = PlatformTestUtil.waitWithEventsDispatching("the write didn't finish", { !isSending }, 10)

    fun testAnOpenIssueCanBeClosedEitherWay() {
        assertEquals(listOf("Close as completed", "Close as not planned", "Close with comment"), box().stateChoices)
    }

    fun testClosingWithACommentNeedsText() {
        val box = box()
        assertFalse(box.offersCloseWithComment())

        box.editor.text = "Fixed in #8."

        assertTrue(box.offersCloseWithComment())
    }

    fun testClosingWithACommentPostsItFirst() {
        val box = box()
        box.editor.text = "Fixed in #8."

        box.closeWithComment()
        box.waitForWrite()

        assertEquals(listOf("Fixed in #8."), writer.posted)
        assertEquals(listOf(IssueStateChange.Close(IssueCloseReason.COMPLETED)), writer.stateChanges)
        assertEquals(listOf(listOf<IssueTimelineItem>(comment), emptyList()), updates.map { it.events })
        assertEquals(IssueState.CLOSED, updates.last().issue.state)
        assertEquals("", drafts[issue.url])
    }

    fun testAFailedCommentClosesNothing() {
        writer.answer = Result.failure(IllegalStateException("Issue is locked."))
        val box = box()
        box.editor.text = "Fixed in #8."

        box.closeWithComment()
        box.waitForWrite()

        assertEmpty(writer.stateChanges)
        assertEquals("Fixed in #8.", box.editor.text)
        assertEquals("Issue is locked.", box.errorText)
        assertEmpty(updates)
    }

    /** Trying again must not post the comment twice, so it counts as posted and only the close is left. */
    fun testWhenOnlyTheCloseFailsTheCommentStaysPosted() {
        writer.stateFailure = IllegalStateException("Repository is archived.")
        val box = box()
        box.editor.text = "Fixed in #8."

        box.closeWithComment()
        box.waitForWrite()

        assertEquals("", box.editor.text)
        assertEquals("", drafts[issue.url])
        assertEquals(listOf(listOf<IssueTimelineItem>(comment)), updates.map { it.events })
        assertEquals("The comment was posted, but closing the issue failed: Repository is archived.", box.errorText)
        assertFalse(box.offersCloseWithComment())
    }

    fun testClosingSendsTheReasonAndTellsEveryView() {
        val box = box()

        box.changeState(IssueStateChange.Close(IssueCloseReason.NOT_PLANNED))
        box.waitForWrite()

        assertEquals(listOf(IssueStateChange.Close(IssueCloseReason.NOT_PLANNED)), writer.stateChanges)
        assertEquals(IssueState.CLOSED, updates.single().issue.state)
    }

    /** The tab tells the box when its issue changes; from then on it offers the opposite. */
    fun testAClosedIssueOffersOnlyReopen() {
        var current = issue
        val box = IssueCommentBox(project, { current }, { writer }).also { Disposer.register(testRootDisposable, it) }

        current = issue.copy(state = IssueState.CLOSED)
        box.refresh()
        assertEquals(listOf("Reopen"), box.stateChoices)

        box.changeState(IssueStateChange.Reopen)
        box.waitForWrite()
        assertEquals(listOf(IssueStateChange.Reopen), writer.stateChanges)
    }

    fun testAFailedCloseSaysWhyAndChangesNothing() {
        writer.stateFailure = IllegalStateException("Repository is archived.")
        val box = box()

        box.changeState(IssueStateChange.Close(IssueCloseReason.COMPLETED))
        box.waitForWrite()

        assertEquals("Repository is archived.", box.errorText)
        assertEmpty(updates)
        assertEquals(listOf("Close as completed", "Close as not planned", "Close with comment"), box.stateChoices)
    }

    fun testNoStateButtonForAStateTheTrackerCantSet() {
        assertNull(box(issue.copy(state = IssueState.OTHER)).stateChoices)
    }

    fun testNoPreviewWhenTheTrackerCantRender() {
        writer.previews = false

        assertFalse(box().offersPreview)
    }

    private fun IssueCommentBox.send(text: String) {
        editor.text = text
        submit()
        PlatformTestUtil.waitWithEventsDispatching("the post didn't finish", { !isSending }, 10)
    }

    fun testAPostedCommentReachesTheThreadAndClearsTheDraft() {
        val box = box()

        box.send("Hi")

        assertEquals(listOf("Hi"), writer.posted)
        assertEquals("", box.editor.text)
        assertEquals("", drafts[issue.url])
        assertEquals(listOf(comment), updates.single().events)
        assertEquals(3, updates.single().issue.commentCount)
    }

    fun testAFailedPostKeepsTheTextAndSaysWhy() {
        writer.answer = Result.failure(IllegalStateException("Issue is locked."))
        val box = box()

        box.send("Hi")

        assertEquals("Hi", box.editor.text)
        assertEquals("Hi", drafts[issue.url])
        assertEquals("Issue is locked.", box.errorText)
        assertFalse(box.offersTokenPage)
        assertEmpty(updates)
    }

    /** The text lives on after the tab: a new box for the same issue picks it up. */
    fun testADraftOutlivesItsTab() {
        box().editor.text = "Half written"

        assertEquals("Half written", box().editor.text)
        assertEquals("", box(issue.copy(url = "https://github.com/octocat/hello/issues/8")).editor.text)
    }

    fun testBlankTextIsNotSent() {
        val box = box()

        box.send("  \n ")

        assertEmpty(writer.posted)
    }

    fun testARefusedTokenLinksToItsPageAndHidesOtherBoxes() {
        val other = box(issue.copy(url = "https://github.com/octocat/hello/issues/8"))
        project.messageBus.connect(testRootDisposable).subscribe(
            IssueChangeListener.TOPIC,
            object : IssueChangeListener {
                override fun issueChanged(update: IssueUpdate) = Unit

                override fun writeAccessChanged() = other.refresh()
            },
        )
        writer.answer = Result.failure(WriteForbiddenException("Needs Issues: Read and write.", "https://github.com/settings/x"))
        val box = box()

        writer.access = WriteAccess.DENIED
        box.send("Hi")

        assertTrue(box.offersTokenPage)
        assertEquals("Hi", box.editor.text)
        assertFalse(other.isVisible)
        // The box that was refused stays, so the reason and the text are still on screen.
        box.refresh()
        assertTrue(box.isVisible)
    }

    fun testNoBoxForAnAccountThatMayNotWrite() {
        writer.access = WriteAccess.DENIED

        assertFalse(box().isVisible)
    }

    /** A tab opened before an account was added gets the box once it is. */
    fun testTheBoxAppearsOnceAnAccountMayWrite() {
        writer.access = WriteAccess.DENIED
        val box = box()

        writer.access = WriteAccess.UNKNOWN
        box.refresh()

        assertTrue(box.isVisible)
    }
}
