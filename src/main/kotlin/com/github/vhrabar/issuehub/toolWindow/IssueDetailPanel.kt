package com.github.vhrabar.issuehub.toolWindow

import com.github.vhrabar.issuehub.IssueHubBundle
import com.github.vhrabar.issuehub.model.Issue
import com.github.vhrabar.issuehub.model.IssueDetail
import com.github.vhrabar.issuehub.model.IssueFieldsChange
import com.github.vhrabar.issuehub.model.IssueFilterOptions
import com.github.vhrabar.issuehub.model.IssueUpdate
import com.github.vhrabar.issuehub.provider.IssueProvider
import com.github.vhrabar.issuehub.provider.IssueWriter
import com.github.vhrabar.issuehub.provider.NetworkUnavailableException
import com.github.vhrabar.issuehub.provider.WriteAccess
import com.github.vhrabar.issuehub.provider.WriteForbiddenException
import com.github.vhrabar.issuehub.settings.AccountsListener
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.text.DateFormatUtil
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.runBlocking
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.FlowLayout
import java.time.Instant
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.ScrollPaneConstants
import javax.swing.SwingUtilities

/**
 * The "main body" view of a single issue: title, metadata and the thread of activity below them.
 *
 * Opens against the list row it was launched from, so there is something on screen immediately,
 * then replaces it with the provider's fuller answer once that arrives.
 */
internal class IssueDetailPanel(
    private val project: Project,
    private var issue: Issue,
) : JBPanel<IssueDetailPanel>(BorderLayout()),
    Disposable {
    /**
     * Re-renders rather than repaints: the byline and assignee hold whatever icon they were given,
     * so a downloaded avatar only reaches the screen if we ask the loader for it again.
     */
    private val avatarLoader = AvatarLoader(::renderHeader)

    private val title =
        JBLabel().apply {
            font = JBFont.label().biggerOn(2f).asBold()
            icon = IssueStateIcon(issue.state)
            iconTextGap = JBUI.scale(6)
        }
    private val byline = JBLabel().apply { foreground = UIUtil.getContextHelpForeground() }

    /** The title, which turns into a text field to rename the issue. */
    private val titleEditor = IssueTitleEditor(title) { rename(it) }

    /** Description and history, as one card per run of activity by the same account. */
    private val thread = IssueThreadPanel()

    /** Assignees, labels, projects, milestone and linked work, down the right the way GitHub has them. */
    private val sidebar =
        IssueSidebarPanel(
            object : IssueFieldEditor {
                override fun options() = storedOptions() ?: IssueFilterOptions()

                override fun apply(change: IssueFieldsChange) = editFields(change)
            },
        )

    /** True while a sidebar edit is on its way, so a second one can't race it. */
    private var editing = false

    private val statusLabel = JBLabel(IssueHubBundle["detail.loading"])

    /**
     * Under the byline when the server couldn't be reached: the thread below then shows what the
     * list row knew, and this says so, with a way to try again.
     */
    private val noticeLabel = JBLabel().apply { foreground = UIUtil.getErrorForeground() }
    private val notice =
        JBPanel<JBPanel<*>>(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
            isOpaque = false
            border = JBUI.Borders.emptyTop(4)
            isVisible = false
            add(noticeLabel)
            add(ActionLink(IssueHubBundle["detail.retry"]) { refresh() }.apply { border = JBUI.Borders.emptyLeft(8) })
        }
    private val threadScroll =
        JBScrollPane(thread).apply {
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
            border = JBUI.Borders.empty()
        }
    private val commentBox = IssueCommentBox(project, { issue }, { IssueProvider.firstApplicable(project) })

    private val cardLayout = CardLayout()
    private val center =
        JBPanel<JBPanel<*>>(cardLayout).apply {
            add(
                JBPanel<JBPanel<*>>(BorderLayout()).apply {
                    border = JBUI.Borders.empty(10)
                    add(statusLabel, BorderLayout.NORTH)
                },
                STATUS_CARD,
            )
            add(
                JBPanel<JBPanel<*>>(BorderLayout()).apply {
                    // Below the scroll pane, not in the thread, which removes every child when it redraws.
                    add(threadScroll, BorderLayout.CENTER)
                    add(commentBox, BorderLayout.SOUTH)
                },
                BODY_CARD,
            )
        }

    /** Guards against a slow reload landing after a newer one. */
    private var requestId = 0
    private var loading = false

    /** What the thread was last drawn from; [bodyShown] is false while a message is in its place. */
    private var detail: IssueDetail? = null
    private var bodyShown = false

    /**
     * Thread and sidebar side by side, on a divider the user can move and the IDE remembers, since
     * how much room a sidebar deserves depends on the boards a repository keeps.
     */
    private val body =
        OnePixelSplitter(false, SIDEBAR_PROPORTION_KEY, SIDEBAR_PROPORTION).apply {
            firstComponent = center
            secondComponent =
                JBScrollPane(sidebar).apply {
                    horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
                    border = JBUI.Borders.empty()
                }
        }

    /** The thread, so an editor host can hand it the focus and arrow keys scroll straight away. */
    internal fun preferredFocusComponent(): JComponent = thread

    init {
        Disposer.register(this, commentBox)
        add(header(), BorderLayout.NORTH)
        add(body, BorderLayout.CENTER)
        renderHeader()
        project.messageBus
            .connect(this)
            .subscribe(
                IssueChangeListener.TOPIC,
                object : IssueChangeListener {
                    override fun issueChanged(update: IssueUpdate) = applyChange(update)

                    override fun writeAccessChanged() = refreshWriteControls()
                },
            )
        ApplicationManager
            .getApplication()
            .messageBus
            .connect(this)
            .subscribe(
                AccountsListener.TOPIC,
                AccountsListener {
                    // An account learns what its token may do while a list loads, off the EDT.
                    ApplicationManager.getApplication().invokeLater({ refreshWriteControls() }, { project.isDisposed })
                },
            )
        refresh()
    }

    override fun dispose() = thread.dispose()

    private fun header(): JBPanel<*> =
        JBPanel<JBPanel<*>>(BorderLayout()).apply {
            border = JBUI.Borders.empty(8, 10, 4, 10)
            add(
                JBPanel<JBPanel<*>>(BorderLayout()).apply {
                    isOpaque = false
                    add(titleEditor, BorderLayout.CENTER)
                    add(actions(), BorderLayout.EAST)
                },
                BorderLayout.NORTH,
            )
            add(byline, BorderLayout.CENTER)
            add(notice, BorderLayout.SOUTH)
        }

    private fun actions(): JBPanel<*> =
        JBPanel<JBPanel<*>>(FlowLayout(FlowLayout.RIGHT, JBUI.scale(4), 0)).apply {
            isOpaque = false
            add(
                JButton(IssueHubBundle["detail.openInBrowser"]).apply {
                    addActionListener { BrowserUtil.browse(issue.url) }
                },
            )
            add(
                JButton(IssueHubBundle["detail.refresh"]).apply {
                    addActionListener { refresh() }
                },
            )
        }

    private fun renderHeader() {
        title.icon = IssueStateIcon(issue.state)
        title.text = issue.title
        title.toolTipText = issue.title

        val created = runCatching { DateFormatUtil.formatDate(Instant.parse(issue.createdAt).toEpochMilli()) }.getOrNull()
        byline.text =
            IssueHubBundle[
                "detail.byline",
                issue.displayNumber,
                issue.author?.login ?: IssueHubBundle["detail.unknownAuthor"],
                created ?: issue.createdAt,
                issue.commentCount,
            ]
        byline.icon = issue.author?.let { avatarLoader.avatar(it.avatarUrl, IssueAvatarIcon(it.login)) }
        byline.iconTextGap = JBUI.scale(6)

        revalidate()
        repaint()
    }

    /**
     * The provider re-reads the issue because only that response carries the rendered description;
     * a provider that can't serve details leaves us on the list row, which still has the source text.
     */
    private fun refresh() {
        val provider = IssueProvider.firstApplicable(project)
        if (provider == null) {
            showBody(null)
            return
        }
        val id = ++requestId
        loading = true
        bodyShown = false
        notice.isVisible = false
        statusLabel.text = IssueHubBundle["detail.loading"]
        cardLayout.show(center, STATUS_CARD)
        sidebar.showLoading(issue)
        refreshWriteControls()

        ApplicationManager.getApplication().executeOnPooledThread {
            val result = runCatching { runBlocking { provider.fetchIssueDetail(project, issue) } }
            // The sidebar's popups offer these; the tool window may not have listed them for this repository yet.
            if (provider is IssueWriter && storedOptions() == null) {
                runCatching { runBlocking { provider.fetchFilterOptions(project) } }
                    .onSuccess { IssueOptionsStore.getInstance(project).store(provider.sourceLabel(project), it) }
            }
            ApplicationManager.getApplication().invokeLater {
                if (id != requestId) return@invokeLater
                loading = false
                // The repository may have been named, or an account added, since the tab opened.
                refreshWriteControls()
                result
                    .onSuccess { detail ->
                        detail?.issue?.let { issue = it }
                        renderHeader()
                        refreshWriteControls()
                        showBody(detail)
                    }.onFailure {
                        val text = describeFailure(it, provider.displayName)
                        if (it is NetworkUnavailableException) {
                            noticeLabel.text = text
                            notice.isVisible = true
                            showBody(null)
                            return@onFailure
                        }
                        statusLabel.text = IssueHubBundle["detail.error", text]
                        cardLayout.show(center, STATUS_CARD)
                        // The sidebar keeps what the list row knows rather than waiting on a request that failed.
                        sidebar.show(issue, null)
                    }
            }
        }
    }

    /**
     * The issue as cards. An issue with nothing in it still gets its opening card, which says so
     * where the description would be, rather than replacing the whole view with a message.
     */
    private fun showBody(detail: IssueDetail?) {
        this.detail = detail
        bodyShown = true
        thread.show(issueThread(issue, detail))
        sidebar.show(issue, detail)
        cardLayout.show(center, BODY_CARD)
    }

    /**
     * Takes over a change made from the IDE: the issue as the tracker returned it, and the history
     * it caused added to the end of the thread.
     */
    private fun applyChange(update: IssueUpdate) {
        if (!issue.isSameAs(update.issue)) return
        issue = update.issue
        // What the tracker skipped, whether from the sidebar or from filing the issue in the first place.
        ignoredFieldsText(update.ignoredFields)?.let(sidebar::showNotice)
        renderHeader()
        refreshWriteControls()
        when {
            // The answer on its way may predate the change, so ask again.
            loading -> {
                refresh()
            }

            bodyShown -> {
                val known = detail ?: IssueDetail(issue)
                keepingScroll { showBody(known.copy(issue = issue, timeline = known.timeline + update.events)) }
            }

            // The thread couldn't be loaded; its place still says why, and the sidebar is all there is to update.
            else -> {
                sidebar.show(issue, null)
            }
        }
    }

    private fun storedOptions(): IssueFilterOptions? {
        val provider = IssueProvider.firstApplicable(project) ?: return null
        return IssueOptionsStore.getInstance(project).options(provider.sourceLabel(project))
    }

    /** The comment box and the sidebar's Edit links, after what the account may do or the issue changed. */
    private fun refreshWriteControls() {
        commentBox.refresh()
        val writer = IssueProvider.firstApplicable(project) as? IssueWriter
        val state =
            when {
                writer == null || writer.canWrite(project) == WriteAccess.DENIED -> EditState.HIDDEN
                loading || editing -> EditState.DISABLED
                else -> EditState.ENABLED
            }
        sidebar.editState = state
        titleEditor.editState = state
    }

    /**
     * Sends one sidebar edit. The sidebar keeps showing the old values until the tracker answers, so
     * a failure leaves it as it was, with the reason above the sections.
     */
    private fun editFields(change: IssueFieldsChange) {
        sidebar.showNotice(null)
        sendChange(change, onSuccess = {}, onFailure = sidebar::showNotice)
    }

    /** Sends a new title; the title editor keeps what was typed until the tracker answers. */
    private fun rename(title: String) {
        val sent = sendChange(IssueFieldsChange(title = title), onSuccess = titleEditor::saved, onFailure = titleEditor::failed)
        if (!sent) titleEditor.failed(IssueHubBundle["detail.title.busy"])
    }

    /**
     * Sends [change], one at a time, and tells every view about the result. False when nothing was
     * sent, because another change is on its way or the provider can't write.
     */
    private fun sendChange(
        change: IssueFieldsChange,
        onSuccess: () -> Unit,
        onFailure: (String) -> Unit,
    ): Boolean {
        val provider = IssueProvider.firstApplicable(project)
        val writer = provider as? IssueWriter ?: return false
        if (editing) return false
        val target = issue
        editing = true
        refreshWriteControls()
        ApplicationManager.getApplication().executeOnPooledThread {
            val result = runCatching { runBlocking { writer.updateFields(project, target, change) } }
            ApplicationManager.getApplication().invokeLater({
                editing = false
                result
                    .onSuccess { update ->
                        onSuccess()
                        project.messageBus.syncPublisher(IssueChangeListener.TOPIC).issueChanged(update)
                    }.onFailure {
                        onFailure(describeFailure(it, provider.displayName))
                        if (it is WriteForbiddenException) {
                            project.messageBus.syncPublisher(IssueChangeListener.TOPIC).writeAccessChanged()
                        }
                    }
                refreshWriteControls()
            }, { project.isDisposed })
        }
        return true
    }

    /** Redraws the thread without sending the reader back to another part of it. */
    private fun keepingScroll(redraw: () -> Unit) {
        val position = threadScroll.viewport.viewPosition
        redraw()
        // Queued behind the thread's own second measurement, when the cards have their real height.
        SwingUtilities.invokeLater {
            threadScroll.validate()
            threadScroll.viewport.viewPosition = position
        }
    }

    private companion object {
        const val STATUS_CARD = "status"
        const val BODY_CARD = "body"

        /** Wide enough for the thread to keep its cards readable, with the column beside it. */
        const val SIDEBAR_PROPORTION = 0.75f
        const val SIDEBAR_PROPORTION_KEY = "IssueHub.detail.sidebar"
    }
}
