package com.github.vhrabar.issuehub.toolWindow

import org.junit.Assert.assertEquals
import org.junit.Test

class IssueDraftsTest {
    private val drafts = IssueDrafts()

    @Test
    fun `each issue keeps its own draft`() {
        drafts["a"] = "one"
        drafts["b"] = "two"

        assertEquals("one", drafts["a"])
        assertEquals("two", drafts["b"])
    }

    @Test
    fun `a posted draft goes, unless it was edited since`() {
        drafts["a"] = "one"
        drafts["b"] = "two, edited"

        drafts.posted("a", "one")
        drafts.posted("b", "two")

        assertEquals("", drafts["a"])
        assertEquals("two, edited", drafts["b"])
    }
}
