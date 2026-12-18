package com.github.vhrabar.issuehub.provider.github

import com.github.vhrabar.issuehub.model.Issue
import com.github.vhrabar.issuehub.model.IssueActor
import com.github.vhrabar.issuehub.model.IssueDraft
import com.github.vhrabar.issuehub.model.IssueField
import com.github.vhrabar.issuehub.model.IssueFieldsChange
import com.github.vhrabar.issuehub.model.IssueState
import com.github.vhrabar.issuehub.model.IssueTimelineItem
import com.github.vhrabar.issuehub.model.IssueUpdate
import com.github.vhrabar.issuehub.model.MilestoneChange

/** Whether [this] issue's page is in [repo]; GitHub ignores case in owner and repository names. */
internal fun Issue.isIn(repo: RepoCoordinates): Boolean {
    val home = RepoDetector.parseGitHubUrl(url, setOf(repo.host)) ?: return false
    return home.host == repo.host &&
        home.owner.equals(repo.owner, ignoreCase = true) &&
        home.name.equals(repo.name, ignoreCase = true)
}

/** The fields [this] draft fills in, as a change from an issue that has none of them. */
internal fun IssueDraft.requestedFields(): IssueFieldsChange =
    IssueFieldsChange(
        labels = labels.ifEmpty { null },
        assignees = assignees.ifEmpty { null },
        milestone = milestone?.let { MilestoneChange.Set(it) },
    )

/**
 * The fields of [this] change that [result] doesn't show.
 *
 * GitHub drops what the user may not set and still reports success, so the answer is the only
 * place it can be noticed.
 */
internal fun IssueFieldsChange.ignoredIn(result: Issue): Set<IssueField> =
    buildSet {
        if (labels != null && !sameNames(labels, result.labels.map { it.name })) add(IssueField.LABELS)
        if (assignees != null && !sameNames(assignees, result.assignees.map { it.login })) add(IssueField.ASSIGNEES)
        val milestoneApplied =
            when (milestone) {
                null -> true
                MilestoneChange.Clear -> result.milestone == null
                is MilestoneChange.Set -> result.milestone?.number == milestone.milestone.number
            }
        if (!milestoneApplied) add(IssueField.MILESTONE)
    }

private fun sameNames(
    asked: Collection<String>,
    got: Collection<String>,
): Boolean = asked.mapTo(HashSet()) { it.lowercase() } == got.mapTo(HashSet()) { it.lowercase() }

/**
 * The issue as GitHub answered a write to [before], with the history entries the write caused.
 *
 * GitHub returns the issue but not its new history, so the entries come from comparing the two.
 * They are credited to [login], which is wrong for anything somebody else changed since [before]
 * was read; the next reload replaces them with GitHub's own.
 */
internal fun GitHubIssueDto.toUpdate(
    before: Issue,
    login: String?,
): IssueUpdate {
    val after = toIssue()
    val actor =
        login?.let {
            // The account is stored without a picture, but the user is often on the issue already.
            (listOfNotNull(after.author) + after.assignees).firstOrNull { known -> known.login.equals(it, ignoreCase = true) }
                ?: IssueActor(it)
        }
    return IssueUpdate(after, changesBetween(before, after, actor, stateReason))
}

private fun changesBetween(
    before: Issue,
    after: Issue,
    actor: IssueActor?,
    closeReason: String?,
): List<IssueTimelineItem> {
    val at = after.updatedAt
    return buildList {
        if (before.title != after.title) add(IssueTimelineItem.Renamed(actor, at, before.title, after.title))

        (after.labels - before.labels.toSet()).forEach { add(IssueTimelineItem.LabelChange(actor, at, it, added = true)) }
        (before.labels - after.labels.toSet()).forEach { add(IssueTimelineItem.LabelChange(actor, at, it, added = false)) }

        // By login: the same account can come back with a different picture address.
        val had = before.assignees.map { it.login }.toSet()
        val has = after.assignees.map { it.login }.toSet()
        after.assignees.filter { it.login !in had }.forEach { add(IssueTimelineItem.AssigneeChange(actor, at, it, added = true)) }
        before.assignees.filter { it.login !in has }.forEach { add(IssueTimelineItem.AssigneeChange(actor, at, it, added = false)) }

        if (before.milestone?.number != after.milestone?.number) {
            before.milestone?.let { add(IssueTimelineItem.MilestoneChange(actor, at, it, added = false)) }
            after.milestone?.let { add(IssueTimelineItem.MilestoneChange(actor, at, it, added = true)) }
        }

        if (before.state != after.state) {
            val reason = closeReason.takeIf { after.state == IssueState.CLOSED }
            add(IssueTimelineItem.StateChange(actor, at, after.state, reason))
        }
    }
}
