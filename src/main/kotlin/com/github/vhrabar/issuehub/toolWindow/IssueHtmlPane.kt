package com.github.vhrabar.issuehub.toolWindow

import com.intellij.ide.BrowserUtil
import com.intellij.ui.components.JBHtmlPane
import com.intellij.ui.components.JBHtmlPaneConfiguration
import com.intellij.util.ui.JBUI
import java.awt.Dimension
import javax.swing.event.HyperlinkEvent

/**
 * Shows HTML as GitHub rendered it, in the IDE's own styling, with links opening in the browser.
 *
 *
 */
@Suppress("UnstableApiUsage")
internal class IssueHtmlPane : JBHtmlPane() {
    init {
        isEditable = false
        isOpaque = false
        border = JBUI.Borders.empty()
        // GitHub renders every reference as an absolute URL, so there is no base to resolve against.
        addHyperlinkListener { event ->
            if (event.eventType == HyperlinkEvent.EventType.ACTIVATED) {
                event.url?.let { BrowserUtil.browse(it) }
            }
        }
    }

    /** The pane resolves `<icon src="…">` through this, since it can't be handed a painted icon. */
    override fun initializePaneConfiguration(builder: JBHtmlPaneConfiguration.Builder) {
        super.initializePaneConfiguration(builder)
        builder.iconResolver(ThreadIcons::resolve)
    }

    override fun getPreferredSize(): Dimension {
        val preferred = super.getPreferredSize()
        return if (width > 0) Dimension(width, preferred.height) else preferred
    }
}
