package com.github.vhrabar.issuehub.toolWindow

import com.github.vhrabar.issuehub.model.IssueFilterOptions
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project

/**
 * The labels, assignees and milestones the provider last listed for the project's repository, so an
 * issue tab can offer them without asking the tracker again.
 *
 * Kept with the repository they came from, [IssueProvider.sourceLabel][com.github.vhrabar.issuehub.provider.IssueProvider.sourceLabel]:
 * pointing the project at another one makes them useless rather than wrong. In memory only.
 */
@Service(Service.Level.PROJECT)
internal class IssueOptionsStore {
    private data class Stored(
        val source: String?,
        val options: IssueFilterOptions,
    )

    @Volatile
    private var stored: Stored? = null

    /** What was listed for [source], or null when nothing has been, or only for another repository. */
    fun options(source: String?): IssueFilterOptions? = stored?.takeIf { it.source == source }?.options

    fun store(
        source: String?,
        options: IssueFilterOptions,
    ) {
        stored = Stored(source, options)
    }

    companion object {
        fun getInstance(project: Project): IssueOptionsStore = project.service()
    }
}
