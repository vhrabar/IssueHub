package com.github.vhrabar.issuehub.toolWindow

import com.github.vhrabar.issuehub.IssueHubBundle
import com.github.vhrabar.issuehub.model.Issue
import com.github.vhrabar.issuehub.model.IssueUpdate
import com.github.vhrabar.issuehub.provider.IssueProvider
import com.github.vhrabar.issuehub.provider.IssueWriter
import com.github.vhrabar.issuehub.provider.WriteAccess
import com.github.vhrabar.issuehub.provider.WriteForbiddenException
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.project.Project
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.JBScrollPane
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
import javax.swing.JButton
import javax.swing.KeyStroke
import javax.swing.event.DocumentEvent

/**
 * A comment box under the thread. Ctrl+Enter, or Cmd+Enter on macOS, posts it.
 *
 * The text goes to [IssueDrafts] as it is typed and only leaves it once the tracker has the comment,
 * so a failed post keeps it, even when the tab is closed meanwhile. The posted comment reaches the
 * thread through [IssueChangeListener], like any other change made from the IDE.
 *
 * Hidden when the provider can't write, or the account may not. Whoever shows it calls
 * [refreshAccess] when either may have changed.
 */
internal class IssueCommentBox(
    private val project: Project,
    /** The issue as the tab knows it now; its address never changes, the rest may. */
    private val issue: () -> Issue,
    /** Asked each time: a tab opened before the project had a repository has no provider yet. */
    private val provider: () -> IssueProvider?,
) : JBPanel<IssueCommentBox>(BorderLayout(0, JBUI.scale(GAP))) {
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

    private val submitButton = JButton(IssueHubBundle["comment.submit"])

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
        add(JBScrollPane(editor), BorderLayout.CENTER)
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
        updateControls()
        refreshAccess()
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
            add(submitButton, BorderLayout.EAST)
        }

    /** Shows or hides the box after what the account may do has changed. */
    fun refreshAccess() {
        val writer = writer
        isVisible = writer != null && (refused || writer.canWrite(project) != WriteAccess.DENIED)
    }

    @get:VisibleForTesting
    internal val errorText: String? get() = errorLabel.text.takeIf { errorLabel.isVisible }

    @get:VisibleForTesting
    internal val offersTokenPage: Boolean get() = tokenLink.isVisible

    @VisibleForTesting
    internal fun submit() {
        val writer = writer ?: return
        val text = editor.text
        if (isSending || text.isBlank()) return
        val target = issue()
        isSending = true
        showError(null)
        updateControls()

        ApplicationManager.getApplication().executeOnPooledThread {
            val result = runCatching { runBlocking { writer.addComment(project, target, text) } }
            ApplicationManager.getApplication().invokeLater {
                isSending = false
                result
                    .onSuccess { comment ->
                        drafts.posted(issueUrl, text)
                        if (editor.text == text) editor.text = ""
                        if (!project.isDisposed) {
                            val now = issue()
                            project.messageBus
                                .syncPublisher(IssueChangeListener.TOPIC)
                                .issueChanged(IssueUpdate(now.copy(commentCount = now.commentCount + 1), listOf(comment)))
                        }
                    }.onFailure { failure ->
                        val forbidden = failure as? WriteForbiddenException
                        showError(describeFailure(failure, (writer as? IssueProvider)?.displayName.orEmpty()), forbidden?.tokenPageUrl)
                        if (forbidden != null && !project.isDisposed) {
                            refused = true
                            project.messageBus.syncPublisher(IssueChangeListener.TOPIC).writeAccessChanged()
                        }
                    }
                updateControls()
            }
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

    /** Nothing can be changed or sent while a post is on its way, so it can't go out twice. */
    private fun updateControls() {
        editor.isEnabled = !isSending
        submitButton.isEnabled = !isSending && editor.text.isNotBlank()
        submitButton.text = IssueHubBundle[if (isSending) "comment.sending" else "comment.submit"]
    }

    private companion object {
        const val ROWS = 4
        const val GAP = 6
        const val PADDING = 10
        const val SUBMIT_ACTION = "IssueHub.submitComment"
    }
}
