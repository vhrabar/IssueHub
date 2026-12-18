package com.github.vhrabar.issuehub.model

/** Why an issue is being closed. */
enum class IssueCloseReason { COMPLETED, NOT_PLANNED }

/** A change to whether an issue is open. */
sealed interface IssueStateChange {
    data class Close(
        val reason: IssueCloseReason,
    ) : IssueStateChange

    data object Reopen : IssueStateChange
}

/** A new milestone for an issue; taking the milestone away is a change of its own, unlike not touching it. */
sealed interface MilestoneChange {
    data object Clear : MilestoneChange

    data class Set(
        val milestone: IssueMilestone,
    ) : MilestoneChange
}

/**
 * New values for an issue's title and the fields it is triaged by.
 *
 * Null leaves a field alone. [labels] and [assignees] are the whole set the issue should end up
 * with, so an empty one clears the field.
 */
data class IssueFieldsChange(
    val labels: Set<String>? = null,
    val assignees: Set<String>? = null,
    val milestone: MilestoneChange? = null,
    val title: String? = null,
)

/** An issue that hasn't been filed yet. [body] is Markdown source, [assignees] are logins. */
data class IssueDraft(
    val title: String,
    val body: String = "",
    val labels: Set<String> = emptySet(),
    val assignees: Set<String> = emptySet(),
    val milestone: IssueMilestone? = null,
)

/** A field a tracker may decline to change while accepting the rest of a write. */
enum class IssueField { LABELS, ASSIGNEES, MILESTONE }

/**
 * What a write left behind, enough to update the views without reading the issue again.
 *
 * [events] are the history entries the write caused, oldest first.
 *
 * [ignoredFields] were asked for but not applied. GitHub drops label and assignee changes from
 * users without push access and still reports success, so the user has to be told.
 */
data class IssueUpdate(
    val issue: Issue,
    val events: List<IssueTimelineItem> = emptyList(),
    val ignoredFields: Set<IssueField> = emptySet(),
)
