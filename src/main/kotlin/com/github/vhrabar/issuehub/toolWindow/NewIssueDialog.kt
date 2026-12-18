package com.github.vhrabar.issuehub.toolWindow

import com.github.vhrabar.issuehub.IssueHubBundle
import com.github.vhrabar.issuehub.editor.IssueVirtualFile
import com.github.vhrabar.issuehub.model.IssueDraft
import com.github.vhrabar.issuehub.model.IssueFilterOptions
import com.github.vhrabar.issuehub.model.IssueMilestone
import com.github.vhrabar.issuehub.model.IssueUpdate
import com.github.vhrabar.issuehub.provider.IssueProvider
import com.github.vhrabar.issuehub.provider.IssueWriter
import com.github.vhrabar.issuehub.provider.WriteAccess
import com.github.vhrabar.issuehub.provider.WriteForbiddenException
import com.github.vhrabar.issuehub.provider.WriteOutcomeUnknownException
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.Disposer
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import kotlinx.coroutines.runBlocking
import javax.swing.JComponent

/** The provider that may file an issue for [project] now, or null when there is none. */
internal fun writableIssueWriter(project: Project): IssueWriter? {
    val writer = IssueProvider.firstApplicable(project) as? IssueWriter ?: return null
    return writer.takeIf { it.canWrite(project) != WriteAccess.DENIED }
}

/**
 * Asks for a new issue and files it, then opens it and tells every view, so the list takes it if
 * its filters do. [options] are what the pickers offer, the stored ones when not given.
 */
internal fun fileNewIssue(
    project: Project,
    body: String = "",
    notes: List<String> = emptyList(),
    options: IssueFilterOptions? = null,
) {
    val writer = writableIssueWriter(project) ?: return
    val offered =
        options
            ?: IssueOptionsStore.getInstance(project).options((writer as? IssueProvider)?.sourceLabel(project))
            ?: IssueFilterOptions()
    val dialog = NewIssueDialog(project, writer, offered, body, notes)
    if (!dialog.showAndGet()) return
    val update = dialog.created ?: return
    // Opened first, so the new tab hears about the fields the tracker skipped.
    IssueVirtualFile.open(project, update.issue)
    project.messageBus.syncPublisher(IssueChangeListener.TOPIC).issueChanged(update)
}

/** Why [title] can't be filed, or null when it can. */
internal fun titleError(title: String): String? = if (title.isBlank()) IssueHubBundle["create.titleRequired"] else null

/** The issue as typed. The title is trimmed; the description goes as written. */
internal fun newIssueDraft(
    title: String,
    body: String,
    labels: Set<String>,
    assignees: Set<String>,
    milestone: IssueMilestone?,
): IssueDraft = IssueDraft(title.trim(), body.takeIf { it.isNotBlank() }.orEmpty(), labels.toSet(), assignees.toSet(), milestone)

/**
 * Title, Markdown description with a preview, labels, assignees and milestone for a new issue.
 *
 * It stays open until the tracker answers, so a failure keeps everything typed. [created] is set once
 * the issue is filed, and the dialog closes then; until that answer it can't be cancelled, or a filed
 * issue would never get its tab.
 */
internal class NewIssueDialog(
    private val project: Project,
    private val writer: IssueWriter,
    options: IssueFilterOptions,
    initialBody: String = "",
    /** Warnings about what the description was started with, shown above the form. */
    private val notes: List<String> = emptyList(),
) : DialogWrapper(project, true) {
    private val titleField = JBTextField(TITLE_COLUMNS)
    private val body =
        MarkdownEditor(project, { writer }, initialBody, IssueHubBundle["create.body.placeholder"], BODY_ROWS).also {
            Disposer.register(disposable, it)
        }
    private val pickers = IssueFieldPickers(options)

    private var sending = false

    var created: IssueUpdate? = null
        private set

    init {
        title = IssueHubBundle["create.title"]
        setOKButtonText(IssueHubBundle["create.submit"])
        init()
    }

    override fun getPreferredFocusedComponent(): JComponent = titleField

    override fun createCenterPanel(): JComponent =
        FormBuilder
            .createFormBuilder()
            .apply {
                notes.forEach {
                    addComponent(
                        JBLabel(it).apply { foreground = JBColor.namedColor("Label.warningForeground", JBColor.ORANGE) },
                    )
                }
            }.addLabeledComponent(IssueHubBundle["create.field.title"], titleField)
            .addLabeledComponentFillVertically(IssueHubBundle["create.field.body"], body)
            .addComponent(pickers)
            .panel

    override fun doValidate(): ValidationInfo? = titleError(titleField.text)?.let { ValidationInfo(it, titleField) }

    override fun doOKAction() {
        if (sending) return
        doValidate()?.let {
            setErrorText(it.message, titleField)
            return
        }
        val draft = newIssueDraft(titleField.text, body.textArea.text, pickers.labels, pickers.assignees, pickers.milestone)
        sending = true
        isOKActionEnabled = false
        setErrorText(null)
        val modality = ModalityState.stateForComponent(contentPane)
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = runCatching { runBlocking { writer.createIssue(project, draft) } }
            ApplicationManager.getApplication().invokeLater({
                sending = false
                isOKActionEnabled = true
                result
                    .onSuccess {
                        created = it
                        close(OK_EXIT_CODE)
                    }.onFailure { failure ->
                        setErrorText(failureText(failure))
                        if (failure is WriteForbiddenException && !project.isDisposed) {
                            project.messageBus.syncPublisher(IssueChangeListener.TOPIC).writeAccessChanged()
                        }
                    }
            }, modality)
        }
    }

    override fun doCancelAction() {
        if (!sending) super.doCancelAction()
    }

    /** Filing twice is worse than not at all, so an unconfirmed attempt says where to look first. */
    private fun failureText(failure: Throwable): String {
        val provider = (writer as? IssueProvider)?.displayName.orEmpty()
        return if (failure is WriteOutcomeUnknownException) {
            IssueHubBundle["create.unconfirmed", failure.server ?: provider]
        } else {
            describeFailure(failure, provider)
        }
    }

    private companion object {
        const val TITLE_COLUMNS = 48
        const val BODY_ROWS = 10
    }
}
