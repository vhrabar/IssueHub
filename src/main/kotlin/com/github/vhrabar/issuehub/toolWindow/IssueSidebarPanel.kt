package com.github.vhrabar.issuehub.toolWindow

import com.github.vhrabar.issuehub.IssueHubBundle
import com.github.vhrabar.issuehub.model.Issue
import com.github.vhrabar.issuehub.model.IssueActor
import com.github.vhrabar.issuehub.model.IssueDetail
import com.github.vhrabar.issuehub.model.IssueDevelopment
import com.github.vhrabar.issuehub.model.IssueFieldsChange
import com.github.vhrabar.issuehub.model.IssueFilterOptions
import com.github.vhrabar.issuehub.model.IssueProjectItem
import com.intellij.ide.BrowserUtil
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.JBColor
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Dimension
import javax.swing.JComponent
import javax.swing.SwingConstants

/** What the sidebar needs to edit an issue's labels, assignees and milestone. */
internal interface IssueFieldEditor {
    /** The values the popups offer, beside what the issue already has. */
    fun options(): IssueFilterOptions

    /** Sends [change]; the sidebar learns the outcome through [IssueSidebarPanel.show] and [IssueSidebarPanel.showNotice]. */
    fun apply(change: IssueFieldsChange)
}

/** Whether the Edit links are shown, and whether they can be used right now. */
internal enum class EditState { HIDDEN, DISABLED, ENABLED }

internal class IssueSidebarPanel(
    /** Null for a read-only sidebar. */
    private val editor: IssueFieldEditor? = null,
) : JBPanel<IssueSidebarPanel>(VerticalLayout(JBUI.scale(SECTION_GAP))) {
    /**
     * Rebuilds rather than repaints: a label keeps whatever icon it was handed, so a downloaded
     * avatar only reaches the screen if the rows are made again.
     */
    private val avatarLoader = AvatarLoader(::render)

    private var issue: Issue? = null
    private var detail: IssueDetail? = null

    /** True between asking the provider for the detail and being given it. */
    private var loading = false

    var editState = EditState.HIDDEN
        set(value) {
            if (field == value) return
            field = value
            render()
        }

    /** Above the sections: why an edit didn't go through, or was only partly applied. */
    private var notice: String? = null

    init {
        border = JBUI.Borders.empty(10)
        isOpaque = false
        preferredSize = Dimension(JBUI.scale(WIDTH), 0)
        minimumSize = Dimension(JBUI.scale(MIN_WIDTH), 0)
    }

    /**
     * Shows what the list row already knows while the provider is asked for the rest.
     *
     * Labels, assignees and the milestone are on the row, so those sections are right from the
     * first frame; only the two that need a second request are left saying so.
     */
    fun showLoading(issue: Issue) {
        this.issue = issue
        this.detail = null
        loading = true
        render()
    }

    fun show(
        issue: Issue,
        detail: IssueDetail?,
    ) {
        this.issue = issue
        this.detail = detail
        loading = false
        render()
    }

    fun showNotice(text: String?) {
        notice = text
        render()
    }

    private fun render() {
        removeAll()
        notice?.let { add(JBLabel(it).apply { foreground = UIUtil.getErrorForeground() }) }
        issue?.let { issue ->
            add(assigneesSection(issue))
            add(labelsSection(issue))
            add(projectsSection())
            add(milestoneSection(issue))
            add(developmentSection())
        }
        revalidate()
        repaint()
    }

    private fun assigneesSection(issue: Issue): JComponent =
        section(
            IssueHubBundle["detail.sidebar.assignees"],
            editLink { editAssignees(it, issue) },
            issue.assignees.map(::actorRow).ifEmpty { listOf(mutedRow(IssueHubBundle["detail.sidebar.noAssignees"])) },
        )

    private fun labelsSection(issue: Issue): JComponent =
        section(
            IssueHubBundle["detail.sidebar.labels"],
            editLink { editLabels(it, issue) },
            issue.labels
                .map { label ->
                    row(label.name, IssueLabelIcon(labelTint(label.color, UIUtil.getPanelBackground())))
                }.ifEmpty { listOf(mutedRow(IssueHubBundle["detail.sidebar.noLabels"])) },
        )

    private fun milestoneSection(issue: Issue): JComponent =
        section(
            IssueHubBundle["detail.sidebar.milestone"],
            editLink { editMilestone(it, issue) },
            listOf(
                issue.milestone
                    ?.let { row(it.title, IssueEventIcon(IssueEventIcon.Kind.MILESTONE)) }
                    ?: mutedRow(IssueHubBundle["detail.sidebar.noMilestone"]),
            ),
        )

    /**
     * Each board the issue is on, followed by that board's own columns as they stand for it —
     * status, size, estimate, dates, whatever the board defines — rather than a fixed set we'd have
     * to guess at.
     */
    private fun projectsSection(): JComponent {
        val projects = detail?.projects
        val rows =
            when {
                projects == null -> listOf(mutedRow(pendingText(IssueHubBundle["detail.sidebar.projectsUnavailable"])))
                projects.isEmpty() -> listOf(mutedRow(IssueHubBundle["detail.sidebar.noProjects"]))
                else -> projects.flatMap(::projectRows)
            }
        return section(IssueHubBundle["detail.sidebar.projects"], rows)
    }

    private fun projectRows(project: IssueProjectItem): List<JComponent> =
        buildList {
            add(
                project.url?.let { url -> linkRow(project.title, url, null) }
                    ?: row(project.title, null).apply { font = JBFont.label().asBold() },
            )
            project.fields.forEach { add(fieldRow(it.name, it.value)) }
        }

    /** The pull requests that will close the issue, and the branches opened for it. */
    private fun developmentSection(): JComponent {
        val development = detail?.development
        val rows =
            when {
                development == null -> listOf(mutedRow(pendingText(IssueHubBundle["detail.sidebar.developmentUnavailable"])))
                development.isEmpty -> listOf(mutedRow(IssueHubBundle["detail.sidebar.noDevelopment"]))
                else -> developmentRows(development)
            }
        return section(IssueHubBundle["detail.sidebar.development"], rows)
    }

    private fun developmentRows(development: IssueDevelopment): List<JComponent> =
        buildList {
            development.pullRequests.forEach { pr ->
                add(
                    linkRow(
                        text = "${pr.displayNumber} ${pr.title}",
                        url = pr.url,
                        icon = PullRequestStateIcon(pr.state),
                        tooltip = "${pr.displayNumber} ${pr.title}",
                    ),
                )
            }
            development.branches.forEach { branch ->
                val icon = IssueEventIcon(IssueEventIcon.Kind.COMMIT)
                add(branch.url?.let { linkRow(branch.name, it, icon) } ?: row(branch.name, icon))
            }
        }

    /** A section's own heading, underlined the width of the column, with its rows beneath it. */
    private fun section(
        heading: String,
        rows: List<JComponent>,
    ): JComponent = section(heading, null, rows)

    private fun section(
        heading: String,
        action: JComponent?,
        rows: List<JComponent>,
    ): JComponent =
        JBPanel<JBPanel<*>>(VerticalLayout(JBUI.scale(ROW_GAP))).apply {
            isOpaque = false
            val title =
                JBLabel(heading).apply {
                    font = JBFont.medium().asBold()
                    foreground = UIUtil.getContextHelpForeground()
                }
            val underline =
                JBUI.Borders.compound(
                    JBUI.Borders.customLineBottom(JBColor.border()),
                    JBUI.Borders.emptyBottom(ROW_GAP),
                )
            if (action == null) {
                add(title.apply { border = underline })
            } else {
                add(
                    JBPanel<JBPanel<*>>(BorderLayout()).apply {
                        isOpaque = false
                        border = underline
                        add(title, BorderLayout.CENTER)
                        add(action, BorderLayout.EAST)
                    },
                )
            }
            rows.forEach { add(it) }
        }

    /** The Edit link of a section, or null while the sidebar is read-only. */
    private fun editLink(open: (JComponent) -> Unit): JComponent? {
        if (editor == null || editState == EditState.HIDDEN) return null
        lateinit var link: ActionLink
        link = ActionLink(IssueHubBundle["detail.sidebar.edit"]) { open(link) }
        link.isEnabled = editState == EditState.ENABLED
        return link
    }

    /** Ticks are collected while the popup is open; one change goes out once it closes, if there is one. */
    private fun editLabels(
        link: JComponent,
        issue: Issue,
    ) {
        val editor = editor ?: return
        val picked = issue.labels.mapTo(LinkedHashSet()) { it.name }
        val group = DefaultActionGroup()
        labelChoices(editor.options(), issue.labels).forEach { label ->
            group.add(toggleAction(label.name, { label.name in picked }) { if (!picked.add(label.name)) picked.remove(label.name) })
        }
        showEditPopup(IssueHubBundle["detail.sidebar.labels"], group, link) { labelsChange(issue, picked) }
    }

    private fun editAssignees(
        link: JComponent,
        issue: Issue,
    ) {
        val editor = editor ?: return
        val picked = issue.assignees.mapTo(LinkedHashSet()) { it.login }
        val group = DefaultActionGroup()
        assigneeChoices(editor.options(), issue.assignees.map { it.login }).forEach { login ->
            val ticked = { picked.any { it.equals(login, ignoreCase = true) } }
            group.add(
                toggleAction(login, ticked) {
                    if (ticked()) picked.removeAll { it.equals(login, ignoreCase = true) } else picked.add(login)
                },
            )
        }
        showEditPopup(IssueHubBundle["detail.sidebar.assignees"], group, link) { assigneesChange(issue, picked) }
    }

    /** A single choice, so picking one closes the popup, and with it sends the change. */
    private fun editMilestone(
        link: JComponent,
        issue: Issue,
    ) {
        val editor = editor ?: return
        var picked = issue.milestone
        val group = DefaultActionGroup()
        group.add(toggleAction(IssueHubBundle["detail.sidebar.noMilestone"], { picked == null }, keepOpen = false) { picked = null })
        milestoneChoices(editor.options(), issue.milestone).forEach { milestone ->
            group.add(
                toggleAction(milestone.title, { picked?.number == milestone.number }, keepOpen = false) { picked = milestone },
            )
        }
        showEditPopup(IssueHubBundle["detail.sidebar.milestone"], group, link) { milestoneChange(issue, picked) }
    }

    private fun showEditPopup(
        title: String,
        group: DefaultActionGroup,
        link: JComponent,
        change: () -> IssueFieldsChange?,
    ) {
        val popup = actionPopup(title, group, link)
        popup.addListener(
            object : JBPopupListener {
                override fun onClosed(event: LightweightWindowEvent) {
                    change()?.let { editor?.apply(it) }
                }
            },
        )
        popup.showUnderneathOf(link)
    }

    private fun actorRow(actor: IssueActor): JComponent =
        row(actor.login, avatarLoader.avatar(actor.avatarUrl, IssueAvatarIcon(actor.login)))

    private fun row(
        text: String,
        icon: javax.swing.Icon?,
    ): JBLabel =
        JBLabel(shorten(text)).apply {
            this.icon = icon
            iconTextGap = JBUI.scale(ICON_GAP)
            toolTipText = text
        }

    private fun mutedRow(text: String): JComponent = row(text, null).apply { foreground = UIUtil.getContextHelpForeground() }

    /** One of a board's columns: its name on the left, the issue's value for it on the right. */
    private fun fieldRow(
        name: String,
        value: String,
    ): JComponent =
        JBPanel<JBPanel<*>>(BorderLayout(JBUI.scale(ICON_GAP), 0)).apply {
            isOpaque = false
            add(
                JBLabel(name).apply { foreground = UIUtil.getContextHelpForeground() },
                BorderLayout.WEST,
            )
            add(
                JBLabel(shorten(value)).apply {
                    horizontalAlignment = SwingConstants.RIGHT
                    toolTipText = value
                },
                BorderLayout.CENTER,
            )
        }

    private fun linkRow(
        text: String,
        url: String,
        icon: javax.swing.Icon?,
        tooltip: String = text,
    ): JComponent =
        ActionLink(shorten(text)) { BrowserUtil.browse(url) }.apply {
            this.icon = icon
            iconTextGap = JBUI.scale(ICON_GAP)
            horizontalAlignment = SwingConstants.LEFT
            toolTipText = tooltip
        }

    /** While the detail request is still out, an empty section is unknown rather than unavailable. */
    private fun pendingText(unavailable: String): String = if (loading) IssueHubBundle["detail.sidebar.loading"] else unavailable

    /** The column is narrow and doesn't scroll sideways, so long titles are cut rather than clipped. */
    private fun shorten(text: String): String = StringUtil.shortenTextWithEllipsis(text, MAX_TEXT, 0, true)

    private companion object {
        const val WIDTH = 260
        const val MIN_WIDTH = 160
        const val SECTION_GAP = 14
        const val ROW_GAP = 4
        const val ICON_GAP = 6

        /** Roughly what the column fits; past it a title is cut rather than half-drawn at the edge. */
        const val MAX_TEXT = 40
    }
}
