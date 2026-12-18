package com.github.vhrabar.issuehub.toolWindow

import com.github.vhrabar.issuehub.model.IssueDraft
import com.github.vhrabar.issuehub.model.IssueMilestone
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class NewIssueDialogTest : BasePlatformTestCase() {
    fun testAnIssueNeedsATitle() {
        assertEquals("An issue needs a title.", titleError(""))
        assertEquals("An issue needs a title.", titleError("  \n "))
        assertNull(titleError("Crash on start"))
    }

    fun testTheDraftIsWhatWasTyped() {
        val milestone = IssueMilestone(2, "v2")

        val draft = newIssueDraft("  Crash on start ", "Steps:\n1. Start", setOf("bug"), setOf("mona"), milestone)

        assertEquals(IssueDraft("Crash on start", "Steps:\n1. Start", setOf("bug"), setOf("mona"), milestone), draft)
    }

    fun testABlankDescriptionIsLeftOut() {
        assertEquals("", newIssueDraft("T", " \n", emptySet(), emptySet(), null).body)
    }
}
