package com.example.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

/** Undo and redo buttons of a top bar, each only while there is something to undo / redo. */
@Composable
fun UndoRedoButtons(
    canUndo: Boolean,
    onUndo: () -> Unit,
    canRedo: Boolean,
    onRedo: () -> Unit,
    testTagPrefix: String
) {
    if (canUndo) {
        IconButton(onClick = onUndo, modifier = Modifier.testTag("${testTagPrefix}_undo_btn")) {
            Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Rückgängig")
        }
    }
    if (canRedo) {
        IconButton(onClick = onRedo, modifier = Modifier.testTag("${testTagPrefix}_redo_btn")) {
            Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = "Wiederholen")
        }
    }
}
