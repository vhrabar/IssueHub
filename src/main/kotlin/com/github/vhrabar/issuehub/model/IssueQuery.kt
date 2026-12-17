package com.github.vhrabar.issuehub.model

/** Which issue states a query should return. */
enum class IssueStateFilter { OPEN, CLOSED, ALL }

/** The field a result list is ordered by. */
enum class IssueSortField { CREATED, UPDATED, COMMENTS, NUMBER }

enum class IssueSortDirection { ASC, DESC }

/**
 * Assignee restriction.
 */
sealed interface AssigneeFilter {
    data object Unassigned : AssigneeFilter

    data class User(
        val login: String,
    ) : AssigneeFilter
}

/** Milestone restriction; */
sealed interface MilestoneFilter {
    data object None : MilestoneFilter

    data class Named(
        val milestone: IssueMilestone,
    ) : MilestoneFilter
}

/**
 * A search/filter/sort request against a provider.
 *
 */
data class IssueQuery(
    val state: IssueStateFilter = IssueStateFilter.OPEN,
    val text: String = "",
    val labels: Set<String> = emptySet(),
    val assignee: AssigneeFilter? = null,
    val author: String? = null,
    val milestone: MilestoneFilter? = null,
    val sortField: IssueSortField = IssueSortField.CREATED,
    val sortDirection: IssueSortDirection = IssueSortDirection.DESC,
    val limit: Int = 50,
    /** 1-based; each page holds up to [limit] issues. */
    val page: Int = 1,
) {
    /** True when the query narrows the result set beyond the default "all open issues" view. */
    val isFiltered: Boolean
        get() =
            state != IssueStateFilter.OPEN ||
                text.isNotBlank() ||
                labels.isNotEmpty() ||
                assignee != null ||
                author != null ||
                milestone != null

    /**
     * Whether [issue] belongs in this query's results, for an issue that changed after they were read.
     *
     * Null when only the tracker can tell: every filter checked here lets it through, but there is
     * a text search too, and what that matches is up to the tracker.
     */
    fun accepts(issue: Issue): Boolean? {
        val stateFits =
            when (state) {
                IssueStateFilter.OPEN -> issue.state != IssueState.CLOSED
                IssueStateFilter.CLOSED -> issue.state != IssueState.OPEN
                IssueStateFilter.ALL -> true
            }
        val labelsFit = labels.all { wanted -> issue.labels.any { it.name.equals(wanted, ignoreCase = true) } }
        val assigneeFits =
            when (assignee) {
                null -> true
                AssigneeFilter.Unassigned -> issue.assignees.isEmpty()
                is AssigneeFilter.User -> issue.assignees.any { it.login.equals(assignee.login, ignoreCase = true) }
            }
        val authorFits = author == null || issue.author?.login.equals(author, ignoreCase = true)
        val milestoneFits =
            when (milestone) {
                null -> true
                MilestoneFilter.None -> issue.milestone == null
                is MilestoneFilter.Named -> issue.milestone?.number == milestone.milestone.number
            }
        return when {
            !(stateFits && labelsFit && assigneeFits && authorFits && milestoneFits) -> false
            text.isNotBlank() -> null
            else -> true
        }
    }
}

/**
 * One page of a query's results.
 *
 * [hasMore] comes from the provider rather than from comparing [issues] with the page size: a
 * provider may drop entries after fetching (GitHub's issue list also returns pull requests), so a
 * short page doesn't mean the last one.
 */
data class IssuePage(
    val issues: List<Issue>,
    val hasMore: Boolean = false,
    /** Every match across all pages, when the provider reports it. */
    val totalCount: Int? = null,
)

/**
 * The values a user can pick from in the filter UI, as reported by the provider.
 *
 * Any list may be empty: providers that cannot enumerate a dimension (or whose token lacks the
 * permission to) simply offer no choices for it rather than failing the whole refresh.
 */
data class IssueFilterOptions(
    val labels: List<IssueLabel> = emptyList(),
    val assignees: List<String> = emptyList(),
    val milestones: List<IssueMilestone> = emptyList(),
    val authors: List<String> = emptyList(),
    /** The login of the account reading the repository, when known, for an "assigned to me" choice. */
    val currentUser: String? = null,
) {
    /** Union with [other], de-duplicated and alphabetically ordered. */
    fun mergedWith(other: IssueFilterOptions): IssueFilterOptions =
        IssueFilterOptions(
            labels = (labels + other.labels).distinctBy { it.name }.sortedBy { it.name.lowercase() },
            assignees = (assignees + other.assignees).distinct().sortedBy(String::lowercase),
            milestones = (milestones + other.milestones).distinctBy { it.number }.sortedBy { it.title.lowercase() },
            authors = (authors + other.authors).distinct().sortedBy(String::lowercase),
            currentUser = currentUser ?: other.currentUser,
        )
}

/**
 * The filter values visible on an already-loaded page of issues.
 *
 */
fun optionsFrom(issues: List<Issue>): IssueFilterOptions =
    IssueFilterOptions(
        labels = issues.flatMap { it.labels },
        assignees = issues.mapNotNull { it.assignee?.login },
        milestones = issues.mapNotNull { it.milestone },
        authors = issues.mapNotNull { it.author?.login },
    ).mergedWith(IssueFilterOptions())
