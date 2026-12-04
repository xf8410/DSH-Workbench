package io.github.jackwener.dsh.feature.workspace

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable

internal enum class EditorBack {
    Leave, WaitForSave, ConfirmDiscard, CloseFile, UpDirectory;

    fun handlesSystemBack(dialogOpen: Boolean): Boolean = !dialogOpen && this != Leave

    companion object {
        fun action(fileOpen: Boolean, dirty: Boolean, saving: Boolean, nested: Boolean): EditorBack = when {
            saving -> WaitForSave
            fileOpen && dirty -> ConfirmDiscard
            fileOpen -> CloseFile
            nested -> UpDirectory
            else -> Leave
        }
    }
}

@Composable
internal fun EditorLocalBack(action: EditorBack, dialogOpen: Boolean, onBack: () -> Unit) {
    BackHandler(enabled = action.handlesSystemBack(dialogOpen), onBack = onBack)
}