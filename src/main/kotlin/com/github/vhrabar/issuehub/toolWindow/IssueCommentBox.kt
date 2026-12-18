package com.github.vhrabar.issuehub.toolWindow

import com.github.vhrabar.issuehub.IssueHubBundle
import com.github.vhrabar.issuehub.model.Issue
import com.github.vhrabar.issuehub.model.IssueCloseReason
import com.github.vhrabar.issuehub.model.IssueState
import com.github.vhrabar.issuehub.model.IssueStateChange
import com.github.vhrabar.issuehub.model.IssueTimelineItem
import com.github.vhrabar.issuehub.model.IssueUpdate
import com.github.vhrabar.issuehub.provider.IssueProvider
import com.github.vhrabar.issuehub.provider.IssueWriter
import com.github.vhrabar.issuehub.provider.WriteAccess
import com.github.vhrabar.issuehub.provider.WriteForbiddenException
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.Project
import com.intellij.ui.ColorUtil
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBOptionButton
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.runBlocking
import org.jetbrains.annotations.VisibleForTesting
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.Toolkit
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import javax.swing.AbstractAction
import javax.swing.Action
import javax.swing.JButton
import javax.swing.KeyStroke
import javax.swing.event.DocumentEvent

/**
 * A comment box under the thread. Ctrl+Enter, or Cmd+Enter on macOS, posts it. A Preview tab shows
 * the comment as the tracker will render it, when the tracker can say. Beside the comment button,
 * another one closes the issue, as completed or as not planned, or with the comment typed, or reopens it.
 *
 * The text goes to [IssueDrafts] as it is typed and only leaves it once the tracker has the comment,
 * so a failed post keeps it, even when the tab is closed meanwhile. The posted comment reaches the
 * thread through [IssueChangeListener], like any other change made from the IDE.
 *
 * Hidden when the provider can't write, or the account may not. Whoever shows it calls [refresh]
 * when either may have changed, and when the issue did.
 */
@Suppress("UnstableApiUsage")
internal class IssueCommentBox(
    private val project: Project,
    /** The issue as the tab knows it now; its address never changes, the rest may. */
    private val issue: () -> Issue,
    /** Asked each time: a tab opened before the project had a repository has no provider yet. */
    private val provider: () -> IssueProvider?,
) : JBPanel<IssueCommentBox>(BorderLayout(0, JBUI.scale(GAP))),
    Disposable {
    private val writer: IssueWriter? get() = provider() as? IssueWriter
    private val drafts = IssueDrafts.getInstance(project)
    private val issueUrl = issue().url

    @VisibleForTesting
    internal val editor =
        JBTextArea(drafts[issueUrl], ROWS, 0).apply {
            lineWrap = true
            wrapStyleWord = true
            emptyText.text = IssueHubBundle["comment.placeholder"]
        }

    private val editorScroll = JBScrollPane(editor)
    private val preview = IssueHtmlPane()
    private val previewScroll = JBScrollPane(preview).apply { preferredSize = editorScroll.preferredSize }
    private val tabs =
        JBTabbedPane().apply {
            addTab(IssueHubBundle["comment.write"], editorScroll)
            addChangeListener { if (selectedComponent == previewScroll) renderPreview() }
        }

    /** Guards against a slow preview landing after the text was changed and previewed again. */
    private var previewId = 0

    @VisibleForTesting
    internal var isRendering = false
        private set

    private val submitButton = JButton(IssueHubBundle["comment.submit"])

    private val closeAsCompleted = stateAction("state.close.completed", IssueStateChange.Close(IssueCloseReason.COMPLETED))
    private val closeAsNotPlanned = stateAction("state.close.notPlanned", IssueStateChange.Close(IssueCloseReason.NOT_PLANNED))
    private val closeWithComment =
        object : AbstractAction(IssueHubBundle["state.close.withComment"]) {
            override fun actionPerformed(event: ActionEvent) = closeWithComment()
        }
    private val reopen = stateAction("state.reopen", IssueStateChange.Reopen)
    private val stateButton = JBOptionButton(closeAsCompleted, arrayOf(closeAsNotPlanned, closeWithComment))

    private val errorLabel = JBLabel().apply { foreground = UIUtil.getErrorForeground() }

    private var tokenPageUrl: String? = null
    private val tokenLink = ActionLink(IssueHubBundle["comment.tokenPage"]) { tokenPageUrl?.let(BrowserUtil::browse) }

    @VisibleForTesting
    internal var isSending = false
        private set

    /** Set once the tracker refused the token, so the box stays up to explain why, though writes are off. */
    private var refused = false

    init {
        border =
            JBUI.Borders.compound(
                JBUI.Borders.customLineTop(JBColor.border()),
                JBUI.Borders.empty(GAP, PADDING),
            )
        add(tabs, BorderLayout.CENTER)
        add(footer(), BorderLayout.SOUTH)

        val shortcut = KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, Toolkit.getDefaultToolkit().menuShortcutKeyMaskEx)
        editor.inputMap.put(shortcut, SUBMIT_ACTION)
        editor.actionMap.put(
            SUBMIT_ACTION,
            object : AbstractAction() {
                override fun actionPerformed(event: ActionEvent) = submit()
            },
        )
        submitButton.toolTipText = KeymapUtil.getKeystrokeText(shortcut)
        submitButton.addActionListener { submit() }
        editor.document.addDocumentListener(
            object : DocumentAdapter() {
                override fun textChanged(event: DocumentEvent) {
                    drafts[issueUrl] = editor.text
                    updateControls()
                }
            },
        )
        showError(null)
        refresh()
    }

    private fun stateAction(
        key: String,
        change: IssueStateChange,
    ) = object : AbstractAction(IssueHubBundle[key]) {
        override fun actionPerformed(event: ActionEvent) = changeState(change)
    }

    private fun footer() =
        JBPanel<JBPanel<*>>(BorderLayout(JBUI.scale(GAP), 0)).apply {
            isOpaque = false
            add(
                JBPanel<JBPanel<*>>(FlowLayout(FlowLayout.LEFT, JBUI.scale(GAP), 0)).apply {
                    isOpaque = false
                    add(errorLabel)
                    add(tokenLink)
                },
                BorderLayout.CENTER,
            )
            add(
                JBPanel<JBPanel<*>>(FlowLayout(FlowLayout.RIGHT, JBUI.scale(GAP), 0)).apply {
                    isOpaque = false
                    add(stateButton)
                    add(submitButton)
                },
                BorderLayout.EAST,
            )
        }

    /** Catches up with the issue, and with what the account may do. */
    fun refresh() {
        refreshAccess()
        updateControls()
    }

    private fun refreshAccess() {
        val writer = writer
        isVisible = writer != null && (refused || writer.canWrite(project) != WriteAccess.DENIED)
        val previews = writer?.previewsMarkdown == true
        val shown = tabs.indexOfComponent(previewScroll) >= 0
        if (previews && !shown) tabs.addTab(IssueHubBundle["comment.preview"], previewScroll)
        if (!previews && shown) tabs.remove(previewScroll)
    }

    @get:VisibleForTesting
    internal val offersPreview: Boolean get() = tabs.indexOfComponent(previewScroll) >= 0

    @VisibleForTesting
    internal fun showTab(previewing: Boolean) {
        tabs.selectedComponent = if (previewing) previewScroll else editorScroll
    }

    @get:VisibleForTesting
    internal val previewHtml: String get() = preview.text

    /** Asks the tracker to render the text. A failure only replaces the preview; the text stays as it is. */
    private fun renderPreview() {
        val writer = writer ?: return
        val text = editor.text
        val id = ++previewId
        if (text.isBlank()) {
            showPreview(muted(IssueHubBundle["comment.preview.empty"]))
            return
        }
        isRendering = true
        showPreview(muted(IssueHubBundle["comment.preview.loading"]))
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = runCatching { runBlocking { writer.renderMarkdown(project, text) } }
            ApplicationManager.getApplication().invokeLater {
                if (id != previewId) return@invokeLater
                isRendering = false
                result
                    .onSuccess(::showPreview)
                    .onFailure {
                        val reason = describeFailure(it, (writer as? IssueProvider)?.displayName.orEmpty())
                        showPreview(muted(IssueHubBundle["comment.preview.error", escapeHtml(reason)]))
                    }
            }
        }
    }

    private fun showPreview(html: String) {
        preview.text = "<html><body>$html</body></html>"
    }

    private fun muted(text: String) = "<div style=\"color:${ColorUtil.toHtmlColor(UIUtil.getContextHelpForeground())}\">$text</div>"

    override fun dispose() = preview.dispose()

    @get:VisibleForTesting
    internal val errorText: String? get() = errorLabel.text.takeIf { errorLabel.isVisible }

    @get:VisibleForTesting
    internal val offersTokenPage: Boolean get() = tokenLink.isVisible

    /** What the state button does now, then what its menu offers; null when it isn't shown. */
    @get:VisibleForTesting
    internal val stateChoices: List<String>?
        get() =
            if (!stateButton.isVisible) {
                null
            } else {
                (listOfNotNull(stateButton.action) + stateButton.options.orEmpty()).map { it.getValue(Action.NAME) as String }
            }

    @VisibleForTesting
    internal fun offersCloseWithComment(): Boolean = closeWithComment.isEnabled

    @VisibleForTesting
    internal fun submit() {
        val text = editor.text
        if (text.isBlank()) return
        send({ writer, target -> writer.addComment(project, target, text) }) { comment ->
            drafts.posted(issueUrl, text)
            if (editor.text == text) editor.text = ""
            commentPosted(text, comment)
        }
    }

    private fun commentPosted(
        text: String,
        comment: IssueTimelineItem.Comment,
    ) {
        drafts.posted(issueUrl, text)
        if (editor.text == text) editor.text = ""
        showTab(previewing = false)
        val now = issue()
        publish(IssueUpdate(now.copy(commentCount = now.commentCount + 1), listOf(comment)))
    }

    /**
     * Posts the comment, then closes the issue. Nothing is closed when the comment fails. When only
     * the close fails, the comment is treated as posted, draft and all, so that trying again closes
     * the issue without posting the comment a second time.
     */
    @VisibleForTesting
    internal fun closeWithComment() {
        val text = editor.text
        if (text.isBlank()) return
        val close = IssueStateChange.Close(IssueCloseReason.COMPLETED)
        send({ writer, target ->
            val comment = writer.addComment(project, target, text)
            comment to runCatching { writer.setState(project, target, close) }
        }) { (comment, closed) ->
            commentPosted(text, comment)
            closed.onSuccess(::publish).onFailure { failure ->
                writer?.let { showFailure(it, failure) { reason -> IssueHubBundle["state.close.afterComment", reason] } }
            }
        }
    }

    @VisibleForTesting
    internal fun changeState(change: IssueStateChange) = send({ writer, target -> writer.setState(project, target, change) }, ::publish)

    /**
     * Runs one write against the issue as it is now. Only one is ever on its way: everything that
     * could start another is disabled until it is answered.
     */
    private fun <T> send(
        write: suspend (IssueWriter, Issue) -> T,
        onSuccess: (T) -> Unit,
    ) {
        val writer = writer ?: return
        if (isSending) return
        val target = issue()
        isSending = true
        showError(null)
        updateControls()

        ApplicationManager.getApplication().executeOnPooledThread {
            val result = runCatching { runBlocking { write(writer, target) } }
            ApplicationManager.getApplication().invokeLater {
                isSending = false
                result.onSuccess(onSuccess).onFailure { showFailure(writer, it) }
                updateControls()
            }
        }
    }

    private fun publish(update: IssueUpdate) {
        if (!project.isDisposed) project.messageBus.syncPublisher(IssueChangeListener.TOPIC).issueChanged(update)
    }

    private fun showFailure(
        writer: IssueWriter,
        failure: Throwable,
        explain: (String) -> String = { it },
    ) {
        val forbidden = failure as? WriteForbiddenException
        showError(explain(describeFailure(failure, (writer as? IssueProvider)?.displayName.orEmpty())), forbidden?.tokenPageUrl)
        if (forbidden != null && !project.isDisposed) {
            refused = true
            project.messageBus.syncPublisher(IssueChangeListener.TOPIC).writeAccessChanged()
        }
    }

    private fun showError(
        text: String?,
        tokenPage: String? = null,
    ) {
        errorLabel.text = text.orEmpty()
        errorLabel.isVisible = text != null
        tokenPageUrl = tokenPage
        tokenLink.isVisible = tokenPage != null
        revalidate()
        repaint()
    }

    /** Nothing can be changed or sent while a write is on its way, so it can't go out twice. */
    private fun updateControls() {
        editor.isEnabled = !isSending
        submitButton.isEnabled = !isSending && editor.text.isNotBlank()
        submitButton.text = IssueHubBundle[if (isSending) "comment.sending" else "comment.submit"]

        // GitHub only knows open and closed; any other state gets no button rather than a wrong one.
        val state = issue().state
        stateButton.isVisible = state != IssueState.OTHER
        val closed = state == IssueState.CLOSED
        val main = if (closed) reopen else closeAsCompleted
        if (stateButton.action !== main) {
            stateButton.action = main
            stateButton.options = if (closed) null else arrayOf(closeAsNotPlanned, closeWithComment)
        }
        listOf(closeAsCompleted, closeAsNotPlanned, reopen).forEach { it.isEnabled = !isSending }
        closeWithComment.isEnabled = !isSending && editor.text.isNotBlank()
    }

    private companion object {
        const val ROWS = 4
        const val GAP = 6
        const val PADDING = 10
        const val SUBMIT_ACTION = "IssueHub.submitComment"
    }
}
