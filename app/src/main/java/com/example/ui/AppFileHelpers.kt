// File and content-URI helpers for the activity launchers in FinanzKompassApp.kt: camera capture file,
// downsampled image decoding, reading CSV / backup / contract documents and writing exports.

package com.example.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns

/** Creates an empty cache file for a camera photo and returns its FileProvider content URI. */
internal fun createReceiptCaptureUri(context: android.content.Context): Uri {
    val dir = java.io.File(context.cacheDir, "receipts").apply { mkdirs() }
    // Clean up leftovers from cancelled/crashed captures
    dir.listFiles()?.forEach { runCatching { it.delete() } }
    val file = java.io.File.createTempFile("receipt_", ".jpg", dir)
    return androidx.core.content.FileProvider.getUriForFile(context, receiptFileProviderAuthority(context), file)
}

/** Must match android:authorities in the manifest exactly – authorities are case-sensitive. */
internal fun receiptFileProviderAuthority(context: android.content.Context): String =
    "${context.packageName}.fileProvider"

/** Max edge length when decoding gallery photos – the AI scan downsizes to 1280 px anyway. */
private const val MAX_DECODE_EDGE_PX = 2048

internal fun decodeUriToBitmap(context: android.content.Context, uri: Uri): Bitmap? {
    // Decode already downsampled: a full-resolution 50+ MP photo would need hundreds of MB and crash with OOM.
    return runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.isMutableRequired = true
                val w = info.size.width
                val h = info.size.height
                val longest = maxOf(w, h)
                if (longest > MAX_DECODE_EDGE_PX) {
                    val scale = MAX_DECODE_EDGE_PX.toFloat() / longest
                    decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                }
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_DECODE_EDGE_PX) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            }
        }
    }.getOrNull()
}

internal fun readUriTextWithFallbackCharset(context: android.content.Context, uri: Uri): String? {
    return runCatching {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            // UTF-16 LE BOM (FF FE)
            if (b0 == 0xFF && b1 == 0xFE) {
                return@runCatching String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            }
            // UTF-16 BE BOM (FE FF)
            if (b0 == 0xFE && b1 == 0xFF) {
                return@runCatching String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            }
        }
        if (bytes.size >= 3) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            if (b0 == 0xEF && b1 == 0xBB && b2 == 0xBF) {
                return@runCatching String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            }
        }
        val utf8 = String(bytes, Charsets.UTF_8)
        // German Commerzbank exports often use Windows-1252 / ISO-8859-1 (umlauts & €)
        if (utf8.contains("\uFFFD")) {
            val cp1252 = runCatching { java.nio.charset.Charset.forName("windows-1252") }
                .getOrDefault(Charsets.ISO_8859_1)
            String(bytes, cp1252)
        } else {
            utf8
        }
    }.getOrNull()
}

internal fun readDocumentBytesAndMeta(
    context: android.content.Context,
    uri: Uri
): Triple<ByteArray, String, String>? {
    return runCatching {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        val mime = context.contentResolver.getType(uri) ?: "application/pdf"
        var displayName = "Vertrag"
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    displayName = cursor.getString(idx) ?: displayName
                }
            }
        }
        Triple(bytes, mime, displayName)
    }.getOrNull()
}

internal fun writeTextToUri(context: android.content.Context, uri: Uri, content: String): Boolean {
    // "wt" = write + truncate: with plain "w" some document providers keep the old file length, so overwriting
    // a larger existing backup left trailing garbage behind and produced a corrupt JSON file.
    return runCatching {
        val os = runCatching { context.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
            ?: context.contentResolver.openOutputStream(uri, "w")
            ?: return false
        os.use { it.write(content.toByteArray(Charsets.UTF_8)) }
        true
    }.getOrDefault(false)
}
