package com.github.vhrabar.issuehub.toolWindow

import com.github.vhrabar.issuehub.IssueHubBundle
import com.github.vhrabar.issuehub.model.IssueFilterOptions
import com.github.vhrabar.issuehub.model.IssueMilestone
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBPanel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.WrapLayout
import java.awt.FlowLayout

/**
 * Labels, assignees and milestone for an issue that doesn't exist yet: the sidebar's popups, without
 * anything to send until the issue is filed.
 */
internal class IssueFieldPickers(
    private val options: IssueFilterOptions,
) : JBPanel<IssueFieldPickers>(WrapLayout(FlowLayout.LEFT, JBUI.scale(12), 0)) {
    val labels = LinkedHashSet<String>()
    val assignees = LinkedHashSet<String>()
    var milestone: IssueMilestone? = null
        private set

    private val labelsLink = ActionLink("") { pickLabels() }
    private val assigneesLink = ActionLink("") { pickAssignees() }
    private val milestoneLink = ActionLink("") { pickMilestone() }

    init {
        isOpaque = false
        add(labelsLink)
        add(assigneesLink)
        add(milestoneLink)
        updateLinks()
    }

    private fun pickLabels() {
        val group = DefaultActionGroup()
        labelChoices(options, emptyList()).forEach { label ->
            group.add(toggleAction(label.name, { label.name in labels }) { toggle(labels, label.name) })
        }
        actionPopup(IssueHubBundle["detail.sidebar.labels"], group, labelsLink).showUnderneathOf(labelsLink)
    }

    private fun pickAssignees() {
        val group = DefaultActionGroup()
        assigneeChoices(options, emptyList()).forEach { login ->
            group.add(toggleAction(login, { login in assignees }) { toggle(assignees, login) })
        }
        actionPopup(IssueHubBundle["detail.sidebar.assignees"], group, assigneesLink).showUnderneathOf(assigneesLink)
    }

    private fun pickMilestone() {
        val group = DefaultActionGroup()
        group.add(toggleAction(IssueHubBundle["detail.sidebar.noMilestone"], { milestone == null }, keepOpen = false) { pick(null) })
        milestoneChoices(options, null).forEach { choice ->
            group.add(toggleAction(choice.title, { milestone?.number == choice.number }, keepOpen = false) { pick(choice) })
        }
        actionPopup(IssueHubBundle["detail.sidebar.milestone"], group, milestoneLink).showUnderneathOf(milestoneLink)
    }

    private fun toggle(
        picked: MutableSet<String>,
        value: String,
    ) {
        if (!picked.add(value)) picked.remove(value)
        updateLinks()
    }

    private fun pick(choice: IssueMilestone?) {
        milestone = choice
        updateLinks()
    }

    private fun updateLinks() {
        val none = IssueHubBundle["create.field.none"]
        labelsLink.text = IssueHubBundle["filter.chip", IssueHubBundle["detail.sidebar.labels"], labels.joinToString().ifEmpty { none }]
        assigneesLink.text =
            IssueHubBundle["filter.chip", IssueHubBundle["detail.sidebar.assignees"], assignees.joinToString().ifEmpty { none }]
        milestoneLink.text = IssueHubBundle["filter.chip", IssueHubBundle["detail.sidebar.milestone"], milestone?.title ?: none]
    }
}
