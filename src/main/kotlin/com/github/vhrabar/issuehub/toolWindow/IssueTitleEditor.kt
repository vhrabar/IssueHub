package com.github.vhrabar.issuehub.toolWindow

import com.github.vhrabar.issuehub.IssueHubBundle
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.FlowLayout
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import javax.swing.JButton

/**
 * The new title [typed] asks for, trimmed, or null when it's the one the issue already has. A blank
 * one is refused by [titleError] before it gets here.
 */
internal fun renamedTitle(
    current: String,
    typed: String,
): String? = typed.trim().takeIf { it != current }

/**
 * The issue's title in its tab, with an Edit link that turns it into a text field.
 *
 * [save] is handed the new title; the caller sends it and answers with [saved] or [failed]. Until
 * then the field stays on screen, so a refusal leaves what was typed in place.
 */
internal class IssueTitleEditor(
    private val title: JBLabel,
    private val save: (String) -> Unit,
) : JBPanel<IssueTitleEditor>(CardLayout()) {
    private val editLink = ActionLink(IssueHubBundle["detail.title.edit"]) { startEditing() }

    internal val field =
        JBTextField().apply {
            addKeyListener(
                object : KeyAdapter() {
                    override fun keyPressed(e: KeyEvent) {
                        when (e.keyCode) {
                            KeyEvent.VK_ENTER -> submit()
                            KeyEvent.VK_ESCAPE -> cancel()
                        }
                    }
                },
            )
        }
    internal val saveButton = JButton(IssueHubBundle["detail.title.save"]).apply { addActionListener { submit() } }
    private val cancelLink = ActionLink(IssueHubBundle["detail.title.cancel"]) { cancel() }
    internal val errorLabel = JBLabel().apply { foreground = UIUtil.getErrorForeground() }

    /** True while the new title is on its way; nothing here can be used until it's answered. */
    private var sending = false

    /** The title the field was opened with, kept to tell whether anything changed. */
    private var original = ""

    internal var isEditing = false
        private set

    /** Hides the Edit link for an account that can't write, and greys it while something else is sent. */
    var editState: EditState = EditState.HIDDEN
        set(value) {
            field = value
            editLink.isVisible = value != EditState.HIDDEN
            editLink.isEnabled = value == EditState.ENABLED
            // An account that lost write access mid-edit has nothing left to save to.
            if (value == EditState.HIDDEN && isEditing && !sending) cancel()
        }

    init {
        isOpaque = false
        add(
            JBPanel<JBPanel<*>>(BorderLayout(JBUI.scale(8), 0)).apply {
                isOpaque = false
                add(title, BorderLayout.CENTER)
                add(editLink, BorderLayout.EAST)
            },
            VIEW_CARD,
        )
        add(
            JBPanel<JBPanel<*>>(BorderLayout()).apply {
                isOpaque = false
                add(
                    JBPanel<JBPanel<*>>(BorderLayout(JBUI.scale(6), 0)).apply {
                        isOpaque = false
                        add(field, BorderLayout.CENTER)
                        add(
                            JBPanel<JBPanel<*>>(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)).apply {
                                isOpaque = false
                                add(saveButton)
                                add(cancelLink)
                            },
                            BorderLayout.EAST,
                        )
                    },
                    BorderLayout.CENTER,
                )
                add(errorLabel, BorderLayout.SOUTH)
            },
            EDIT_CARD,
        )
        editState = EditState.HIDDEN
    }

    /** Opens the field on the title as it is now. */
    fun startEditing() {
        if (editState != EditState.ENABLED || isEditing) return
        original = title.text.orEmpty()
        field.text = original
        errorLabel.text = ""
        isEditing = true
        show(EDIT_CARD)
        field.selectAll()
        field.requestFocusInWindow()
    }

    /** The new title is on the tracker: back to showing it. */
    fun saved() {
        sending = false
        close()
    }

    /** The tracker refused it: the field keeps what was typed, with [message] under it. */
    fun failed(message: String) {
        sending = false
        setInputsEnabled(true)
        errorLabel.text = message
    }

    internal fun submit() {
        if (!isEditing || sending) return
        val typed = field.text.orEmpty()
        titleError(typed)?.let {
            errorLabel.text = it
            return
        }
        val renamed = renamedTitle(original, typed)
        if (renamed == null) {
            close()
            return
        }
        sending = true
        errorLabel.text = ""
        setInputsEnabled(false)
        save(renamed)
    }

    internal fun cancel() {
        if (!sending) close()
    }

    private fun close() {
        isEditing = false
        setInputsEnabled(true)
        errorLabel.text = ""
        show(VIEW_CARD)
    }

    private fun setInputsEnabled(enabled: Boolean) {
        field.isEnabled = enabled
        saveButton.isEnabled = enabled
        cancelLink.isEnabled = enabled
    }

    private fun show(card: String) {
        (layout as CardLayout).show(this, card)
        revalidate()
        repaint()
    }

    private companion object {
        const val VIEW_CARD = "view"
        const val EDIT_CARD = "edit"
    }
}
