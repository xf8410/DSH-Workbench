package io.github.jackwener.dsh.feature.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorBackTest {
    @Test fun onlyTheRootLeavesTheEditor() {
        assertEquals(EditorBack.Leave, EditorBack.action(false, false, false, false))
        assertFalse(EditorBack.Leave.handlesSystemBack(false))
        assertEquals(EditorBack.UpDirectory, EditorBack.action(false, false, false, true))
        for (nested in listOf(false, true)) {
            assertEquals(EditorBack.CloseFile, EditorBack.action(true, false, false, nested))
            assertEquals(EditorBack.ConfirmDiscard, EditorBack.action(true, true, false, nested))
        }
    }

    @Test fun aSaveOrModalTakesPrecedenceOverLeaving() {
        for (dirty in listOf(false, true)) {
            assertEquals(EditorBack.WaitForSave, EditorBack.action(true, dirty, true, true))
        }
        for (action in EditorBack.values()) {
            assertFalse(action.handlesSystemBack(true))
            if (action != EditorBack.Leave) assertTrue(action.handlesSystemBack(false))
        }
    }
}