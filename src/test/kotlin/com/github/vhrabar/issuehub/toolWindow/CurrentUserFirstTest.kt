package com.github.vhrabar.issuehub.toolWindow

import org.junit.Assert.assertEquals
import org.junit.Test

class CurrentUserFirstTest {
    @Test
    fun `the current user comes first and only once`() {
        assertEquals(listOf("Mia", "adam", "zoe"), withCurrentUserFirst(listOf("adam", "mia", "zoe"), "Mia"))
    }

    @Test
    fun `the current user is offered even when not among the listed people`() {
        assertEquals(listOf("outsider", "adam"), withCurrentUserFirst(listOf("adam"), "outsider"))
    }

    @Test
    fun `without a known login the list is unchanged`() {
        assertEquals(listOf("adam", "zoe"), withCurrentUserFirst(listOf("adam", "zoe"), null))
        assertEquals(listOf("adam", "zoe"), withCurrentUserFirst(listOf("adam", "zoe"), " "))
    }
}
