// ReceiptScanDialog: picks a receipt photo (gallery or camera) for the AI to analyse into a booking.
// Opened from FinanzKompassApp.

package com.example.ui.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.ui.theme.LocalFinanceColors
import com.example.viewmodel.AiAuxiliaryState

@Composable
fun ReceiptScanDialog(
    aiState: AiAuxiliaryState,
    onPickFromGallery: () -> Unit,
    onCaptureFromCamera: () -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalFinanceColors.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Beleg scannen (KI)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Fotografiere einen Kassenbon oder wähle ein Bild aus deiner Galerie – Händler, Betrag, Datum und Kategorie werden automatisch erkannt.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (aiState.isScanningReceipt) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("Beleg wird analysiert…", style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    Button(
                        onClick = onPickFromGallery,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("receipt_pick_gallery_btn")
                    ) {
                        Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Foto aus Galerie wählen")
                    }
                    FilledTonalButton(
                        onClick = onCaptureFromCamera,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("receipt_capture_camera_btn")
                    ) {
                        Icon(Icons.Rounded.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Mit Kamera fotografieren")
                    }
                }

                aiState.receiptError?.let { err ->
                    Text(err, style = MaterialTheme.typography.bodySmall, color = ext.negative)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Schließen") }
        }
    )
}
