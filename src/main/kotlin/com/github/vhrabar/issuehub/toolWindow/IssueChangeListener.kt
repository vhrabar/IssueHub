package com.github.vhrabar.issuehub.toolWindow

import com.github.vhrabar.issuehub.model.IssueUpdate
import com.intellij.util.messages.Topic

/**
 * Told on the EDT when an issue was changed from inside the IDE, so every view showing it can take
 * over the tracker's answer instead of reading the issue again.
 */
internal fun interface IssueChangeListener {
    fun issueChanged(update: IssueUpdate)

    companion object {
        @Topic.ProjectLevel
        val TOPIC: Topic<IssueChangeListener> = Topic(IssueChangeListener::class.java)
    }
}
