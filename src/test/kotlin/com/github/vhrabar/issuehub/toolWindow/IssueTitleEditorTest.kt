package com.github.vhrabar.issuehub.toolWindow

import com.intellij.ui.components.JBLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IssueTitleEditorTest {
    private val sent = mutableListOf<String>()
    private val editor = IssueTitleEditor(JBLabel("Crash on start")) { sent += it }.apply { editState = EditState.ENABLED }

    @Test
    fun `an unchanged title, spaces aside, is no rename`() {
        assertNull(renamedTitle("Crash", "  Crash "))
        assertEquals("Crash on start", renamedTitle("Crash", " Crash on start "))
    }

    @Test
    fun `the field opens on the current title and sends the trimmed new one`() {
        editor.startEditing()
        assertEquals("Crash on start", editor.field.text)

        editor.field.text = "  Crash when starting  "
        editor.submit()

        assertEquals(listOf("Crash when starting"), sent)
        assertFalse(editor.field.isEnabled)
        assertTrue(editor.isEditing)

        editor.saved()
        assertFalse(editor.isEditing)
    }

    @Test
    fun `a blank title is refused without sending`() {
        editor.startEditing()
        editor.field.text = "   "
        editor.submit()

        assertTrue(sent.isEmpty())
        assertTrue(editor.errorLabel.text.isNotEmpty())
        assertTrue(editor.isEditing)
    }

    @Test
    fun `saving the same title just closes the field`() {
        editor.startEditing()
        editor.submit()

        assertTrue(sent.isEmpty())
        assertFalse(editor.isEditing)
    }

    @Test
    fun `a refusal keeps the typed title and lets it be sent again`() {
        editor.startEditing()
        editor.field.text = "New"
        editor.submit()
        editor.failed("No permission")

        assertTrue(editor.isEditing)
        assertEquals("New", editor.field.text)
        assertEquals("No permission", editor.errorLabel.text)
        assertTrue(editor.field.isEnabled)

        editor.submit()
        assertEquals(listOf("New", "New"), sent)
    }

    @Test
    fun `nothing can be cancelled while the title is on its way`() {
        editor.startEditing()
        editor.field.text = "New"
        editor.submit()
        editor.cancel()

        assertTrue(editor.isEditing)
    }

    @Test
    fun `the field only opens when editing is allowed`() {
        editor.editState = EditState.DISABLED
        editor.startEditing()
        assertFalse(editor.isEditing)

        editor.editState = EditState.ENABLED
        editor.startEditing()
        editor.editState = EditState.HIDDEN
        assertFalse(editor.isEditing)
    }
}
