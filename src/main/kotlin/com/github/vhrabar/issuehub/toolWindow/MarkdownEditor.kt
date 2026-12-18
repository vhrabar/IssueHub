package com.github.vhrabar.issuehub.toolWindow

import com.github.vhrabar.issuehub.IssueHubBundle
import com.github.vhrabar.issuehub.provider.IssueProvider
import com.github.vhrabar.issuehub.provider.IssueWriter
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.intellij.ui.ColorUtil
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.runBlocking

/**
 * Markdown source in a Write tab, and in a Preview tab as the tracker will render it, when the
 * tracker can say. Used for comments and for the description of a new issue.
 *
 * The preview never touches the text: switching tabs keeps it, and a failed preview only says why.
 * Whoever shows it calls [refreshPreviewTab] when the provider may have changed.
 */
@Suppress("UnstableApiUsage")
internal class MarkdownEditor(
    private val project: Project,
    private val writer: () -> IssueWriter?,
    text: String,
    placeholder: String,
    rows: Int,
) : JBTabbedPane(),
    Disposable {
    val textArea =
        JBTextArea(text, rows, 0).apply {
            lineWrap = true
            wrapStyleWord = true
            emptyText.text = placeholder
        }

    private val editorScroll = JBScrollPane(textArea)
    private val preview = IssueHtmlPane()
    private val previewScroll = JBScrollPane(preview).apply { preferredSize = editorScroll.preferredSize }

    /** Guards against a slow preview landing after the text was changed and previewed again. */
    private var previewId = 0

    var isRendering = false
        private set

    init {
        addTab(IssueHubBundle["comment.write"], editorScroll)
        addChangeListener { if (selectedComponent == previewScroll) renderPreview() }
        refreshPreviewTab()
    }

    /** Offers the Preview tab only while the provider can render Markdown. */
    fun refreshPreviewTab() {
        val previews = writer()?.previewsMarkdown == true
        if (previews && !offersPreview) addTab(IssueHubBundle["comment.preview"], previewScroll)
        if (!previews && offersPreview) remove(previewScroll)
    }

    val offersPreview: Boolean get() = indexOfComponent(previewScroll) >= 0

    fun showTab(previewing: Boolean) {
        selectedComponent = if (previewing) previewScroll else editorScroll
    }

    val previewHtml: String get() = preview.text

    /** Asks the tracker to render the text. A failure only replaces the preview; the text stays as it is. */
    private fun renderPreview() {
        val writer = writer() ?: return
        val text = textArea.text
        val id = ++previewId
        if (text.isBlank()) {
            showPreview(muted(IssueHubBundle["comment.preview.empty"]))
            return
        }
        isRendering = true
        showPreview(muted(IssueHubBundle["comment.preview.loading"]))
        // A dialog may be showing this, and its events only run in its own modality.
        val modality = ModalityState.stateForComponent(this)
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = runCatching { runBlocking { writer.renderMarkdown(project, text) } }
            ApplicationManager.getApplication().invokeLater({
                if (id != previewId) return@invokeLater
                isRendering = false
                result
                    .onSuccess(::showPreview)
                    .onFailure {
                        val reason = describeFailure(it, (writer as? IssueProvider)?.displayName.orEmpty())
                        showPreview(muted(IssueHubBundle["comment.preview.error", escapeHtml(reason)]))
                    }
            }, modality)
        }
    }

    private fun showPreview(html: String) {
        preview.text = "<html><body>$html</body></html>"
    }

    private fun muted(text: String) = "<div style=\"color:${ColorUtil.toHtmlColor(UIUtil.getContextHelpForeground())}\">$text</div>"

    override fun dispose() = preview.dispose()
}
