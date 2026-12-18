package com.github.vhrabar.issuehub.toolWindow

import com.github.vhrabar.issuehub.model.IssueUpdate
import com.intellij.util.messages.Topic

/** Told on the EDT about changes made from inside the IDE, so every view can follow them. */
internal fun interface IssueChangeListener {
    /** An issue was changed; views showing it take over the tracker's answer instead of reading it again. */
    fun issueChanged(update: IssueUpdate)

    /** The tracker refused a write because of the token, so what the account may do has changed. */
    fun writeAccessChanged() = Unit

    companion object {
        @Topic.ProjectLevel
        val TOPIC: Topic<IssueChangeListener> = Topic(IssueChangeListener::class.java)
    }
}
