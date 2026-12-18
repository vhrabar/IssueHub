package com.github.vhrabar.issuehub.provider

import com.github.vhrabar.issuehub.model.Issue
import com.github.vhrabar.issuehub.model.IssueDraft
import com.github.vhrabar.issuehub.model.IssueFieldsChange
import com.github.vhrabar.issuehub.model.IssueStateChange
import com.github.vhrabar.issuehub.model.IssueTimelineItem
import com.github.vhrabar.issuehub.model.IssueUpdate
import com.intellij.openapi.project.Project

/** Whether the account serving a project may change its issues. */
enum class WriteAccess {
    ALLOWED,

    /** The tracker doesn't say; only trying will tell. */
    UNKNOWN,

    DENIED,
}

/**
 * Changing issues, for an [IssueProvider] that can do more than read them.
 *
 * Optional: a provider implements this next to [IssueProvider], and one that doesn't is read-only.
 *
 * No write is ever sent twice automatically. When one may have gone through without the tracker
 * confirming it, it fails with [WriteOutcomeUnknownException] and the user decides what to do.
 */
interface IssueWriter {
    /** Called on the EDT, so it answers from what is already known rather than asking the tracker. */
    fun canWrite(project: Project): WriteAccess

    /** Whether [renderMarkdown] works, which decides if a comment can be previewed. */
    val previewsMarkdown: Boolean get() = false

    /**
     * [markdown] as HTML, rendered the way the tracker would render it in the project's repository.
     * Only called when [previewsMarkdown] is true. It changes nothing, so it is safe to retry.
     */
    suspend fun renderMarkdown(
        project: Project,
        markdown: String,
    ): String = throw UnsupportedOperationException("This tracker can't preview Markdown.")

    /**
     * The web address of [lines] (counted from 1) of the file at [path] in [commit], in whichever of
     * [remoteUrls] this tracker hosts; null when none of them is. [path] is relative to the
     * repository's root, with `/` between folders.
     */
    fun permalink(
        project: Project,
        remoteUrls: List<String>,
        commit: String,
        path: String,
        lines: IntRange,
    ): String? = null

    /** Posts [body], Markdown source, and returns the comment as the tracker stored it. */
    suspend fun addComment(
        project: Project,
        issue: Issue,
        body: String,
    ): IssueTimelineItem.Comment

    suspend fun setState(
        project: Project,
        issue: Issue,
        change: IssueStateChange,
    ): IssueUpdate

    suspend fun updateFields(
        project: Project,
        issue: Issue,
        change: IssueFieldsChange,
    ): IssueUpdate

    suspend fun createIssue(
        project: Project,
        draft: IssueDraft,
    ): IssueUpdate
}
