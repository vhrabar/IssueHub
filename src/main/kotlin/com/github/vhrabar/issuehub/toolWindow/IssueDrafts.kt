package com.github.vhrabar.issuehub.toolWindow

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import java.util.concurrent.ConcurrentHashMap

/**
 * Comments typed but not posted yet, by the issue's web address.
 *
 * Kept here rather than in the tab, so closing a tab, or a post that failed, never loses the text.
 * In memory only: a draft doesn't survive restarting the IDE.
 */
@Service(Service.Level.PROJECT)
internal class IssueDrafts {
    private val texts = ConcurrentHashMap<String, String>()

    operator fun get(issueUrl: String): String = texts[issueUrl].orEmpty()

    operator fun set(
        issueUrl: String,
        text: String,
    ) {
        if (text.isBlank()) texts.remove(issueUrl) else texts[issueUrl] = text
    }

    /** Drops the draft once [posted] went through, unless it has been edited since. */
    fun posted(
        issueUrl: String,
        posted: String,
    ) {
        texts.remove(issueUrl, posted)
    }

    companion object {
        fun getInstance(project: Project): IssueDrafts = project.service()
    }
}
