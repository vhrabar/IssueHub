package com.github.vhrabar.issuehub.toolWindow

import com.github.vhrabar.issuehub.IssueHubBundle
import com.github.vhrabar.issuehub.model.Issue
import com.github.vhrabar.issuehub.model.IssueField
import com.github.vhrabar.issuehub.model.IssueFieldsChange
import com.github.vhrabar.issuehub.model.IssueFilterOptions
import com.github.vhrabar.issuehub.model.IssueLabel
import com.github.vhrabar.issuehub.model.IssueMilestone
import com.github.vhrabar.issuehub.model.MilestoneChange

/*
 * What the sidebar's edit popups offer, and the change a selection in them amounts to.
 *
 * Choices are the provider's values plus whatever the issue already has: only the first page of
 * each is listed, and a value missing from it must not be dropped when the user saves.
 */

internal fun labelChoices(
    options: IssueFilterOptions,
    issue: Issue,
): List<IssueLabel> = (issue.labels + options.labels).distinctBy { it.name.lowercase() }.sortedBy { it.name.lowercase() }

internal fun assigneeChoices(
    options: IssueFilterOptions,
    issue: Issue,
): List<String> =
    withCurrentUserFirst(
        (issue.assignees.map { it.login } + options.assignees).distinctBy { it.lowercase() }.sortedBy { it.lowercase() },
        options.currentUser,
    )

internal fun milestoneChoices(
    options: IssueFilterOptions,
    issue: Issue,
): List<IssueMilestone> = (listOfNotNull(issue.milestone) + options.milestones).distinctBy { it.number }.sortedBy { it.title.lowercase() }

/** The labels change for [picked], or null when it is what the issue already has. Names ignore case, as GitHub's do. */
internal fun labelsChange(
    issue: Issue,
    picked: Set<String>,
): IssueFieldsChange? = if (picked.lowercased() == issue.labels.map { it.name }.lowercased()) null else IssueFieldsChange(labels = picked)

internal fun assigneesChange(
    issue: Issue,
    picked: Set<String>,
): IssueFieldsChange? =
    if (picked.lowercased() == issue.assignees.map { it.login }.lowercased()) null else IssueFieldsChange(assignees = picked)

/** [picked] null takes the milestone away. */
internal fun milestoneChange(
    issue: Issue,
    picked: IssueMilestone?,
): IssueFieldsChange? =
    when {
        picked?.number == issue.milestone?.number -> null
        picked == null -> IssueFieldsChange(milestone = MilestoneChange.Clear)
        else -> IssueFieldsChange(milestone = MilestoneChange.Set(picked))
    }

/** Why the sidebar still shows the old values, when the tracker accepted the change but skipped [fields]. */
internal fun ignoredFieldsText(fields: Set<IssueField>): String? {
    val names =
        IssueField.entries.filter { it in fields }.map {
            when (it) {
                IssueField.LABELS -> IssueHubBundle["detail.sidebar.field.labels"]
                IssueField.ASSIGNEES -> IssueHubBundle["detail.sidebar.field.assignees"]
                IssueField.MILESTONE -> IssueHubBundle["detail.sidebar.field.milestone"]
            }
        }
    if (names.isEmpty()) return null
    return IssueHubBundle["detail.sidebar.ignored", names.joinToString(IssueHubBundle["detail.sidebar.field.and"])]
}

private fun Iterable<String>.lowercased(): Set<String> = mapTo(HashSet()) { it.lowercase() }
