package com.example.ai

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.edit
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory

private const val TAG = "AppCheckInit"

private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"

@Volatile
private var isAppCheckConfigured = false

/**
 * True only when the debug app was launched by Google AI Studio with an explicit App Check debug token.
 * Public APK builds never fall back to the publisher's Firebase project, keeping publisher costs at $0
 * and avoiding background Firebase / reCAPTCHA initialization on end-user devices.
 */
@Volatile
var isAiStudioPreviewSession: Boolean = false
    internal set

fun configureAppCheck(context: Context, intent: Intent? = null) {
    try {
        val explicitDebugToken = if (BuildConfig.DEBUG) {
            intent?.getStringExtra(DEBUG_TOKEN_EXTRA)?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }

        if (explicitDebugToken == null) {
            // Outside an AI Studio preview launch, AI requests use the user's own Gemini API key directly.
            return
        }

        isAiStudioPreviewSession = true
        if (isAppCheckConfigured) return

        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }

        val persistenceKey = FirebaseApp.getInstance().persistenceKey
        val prefs = context.getSharedPreferences(
            "$DEBUG_STORE_PREFIX$persistenceKey",
            Context.MODE_PRIVATE
        )
        // MUST use synchronous commit = true before DebugAppCheckProviderFactory reads it.
        prefs.edit(commit = true) {
            putString(DEBUG_SECRET_KEY, explicitDebugToken)
        }
        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
            DebugAppCheckProviderFactory.getInstance()
        )
        isAppCheckConfigured = true
        Log.d(TAG, "DebugAppCheckProviderFactory installed for AI Studio preview session.")
    } catch (e: Exception) {
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
    }
}
