package com.example.ai

import android.content.Context
import android.content.Intent

/**
 * Release builds never run as an AI Studio preview session: AI requests always use the user's own
 * Gemini API key, so no Firebase App Check provider is ever installed. The App Check debug provider
 * only exists in the debug source set (and as a debugImplementation dependency).
 */
@Volatile
var isAiStudioPreviewSession: Boolean = false
    internal set

@Suppress("UNUSED_PARAMETER")
fun configureAppCheck(context: Context, intent: Intent? = null) {
    // Intentionally empty in release builds.
}
