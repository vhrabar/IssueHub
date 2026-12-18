package com.github.vhrabar.issuehub.editor

import org.junit.Assert.assertEquals
import org.junit.Test

class CodeSelectionTest {
    @Test
    fun `lines are counted from one`() {
        assertEquals(3..5, selectedLines(2, 4, 7))
    }

    @Test
    fun `a selection ending at the start of a line leaves that line out`() {
        assertEquals(3..4, selectedLines(2, 4, 0))
    }

    @Test
    fun `the caret's line alone, even at its start`() {
        assertEquals(1..1, selectedLines(0, 0, 0))
    }

    @Test
    fun `the fence outgrows any backtick run in the code`() {
        assertEquals("```", codeFence("val x = 1"))
        assertEquals("```", codeFence("a `b` c"))
        assertEquals("````", codeFence("```kotlin\nx\n```"))
        assertEquals("``````", codeFence("`````"))
    }

    @Test
    fun `the body links the lines and quotes the code`() {
        assertEquals(
            "https://example.com/x#L1\n\n```kt\nval x = 1\n```\n",
            selectionIssueBody("https://example.com/x#L1", "a.kt:1", "val x = 1\n", "kt"),
        )
    }

    @Test
    fun `without a link the body names the lines`() {
        assertEquals(
            "src/a.kt:2-3\n\n````\nuse ```this```\n````\n",
            selectionIssueBody(null, "src/a.kt:2-3", "use ```this```", null),
        )
    }
}
