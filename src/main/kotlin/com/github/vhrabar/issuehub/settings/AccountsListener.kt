package com.github.vhrabar.issuehub.settings

import com.intellij.util.messages.Topic

/**
 * Told when an account is added, removed or updated, such as when a list load learns what its token
 * may do. May be told on any thread.
 */
internal fun interface AccountsListener {
    fun accountsChanged()

    companion object {
        @Topic.AppLevel
        val TOPIC: Topic<AccountsListener> = Topic(AccountsListener::class.java)
    }
}
