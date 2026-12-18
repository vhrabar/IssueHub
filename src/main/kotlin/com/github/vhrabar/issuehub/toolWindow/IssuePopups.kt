package com.github.vhrabar.issuehub.toolWindow

import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.KeepPopupOnPerform
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import javax.swing.JComponent

/** A searchable popup of [group] under [host], as the filter dropdowns use. */
internal fun actionPopup(
    title: String,
    group: ActionGroup,
    host: JComponent,
): JBPopup =
    JBPopupFactory.getInstance().createActionGroupPopup(
        title,
        group,
        DataManager.getInstance().getDataContext(host),
        JBPopupFactory.ActionSelectionAid.SPEEDSEARCH,
        true,
    )

/**
 * A popup entry with a tick when [selected]. [keepOpen] leaves the popup up after it is picked,
 * so several can be ticked in one go.
 */
@Suppress("UnstableApiUsage")
internal fun toggleAction(
    text: String,
    selected: () -> Boolean,
    keepOpen: Boolean = true,
    onToggle: () -> Unit,
) = object : DumbAwareToggleAction(text) {
    init {
        templatePresentation.keepPopupOnPerform =
            if (keepOpen) KeepPopupOnPerform.Always else KeepPopupOnPerform.Never
    }

    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun isSelected(e: AnActionEvent) = selected()

    override fun setSelected(
        e: AnActionEvent,
        state: Boolean,
    ) = onToggle()
}
