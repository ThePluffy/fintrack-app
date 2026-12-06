package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.example.ai.configureAppCheck
import com.example.system.AppErrorLogger
import com.example.system.FinanzKompassWidgetProvider
import com.example.ui.FinanzKompassApp
import com.example.viewmodel.FinanzKompassViewModel

class MainActivity : ComponentActivity() {
    private val viewModel: FinanzKompassViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1 (REQUIRED): Configure Firebase App Check with launch intent BEFORE UI, ViewModels, or Firebase calls
        configureAppCheck(this, intent)

        // STEP 1b: Initialize persistent error log & crash logger
        AppErrorLogger.init(this)

        // STEP 2: Enable Edge-to-Edge layout
        enableEdgeToEdge()

        // STEP 3: Launch FinTrack Compose UI
        setContent {
            FinanzKompassApp(viewModel = viewModel)
        }
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_VIEW -> {
                val url = intent.dataString ?: return
                intent.data = null // not again after a rotation
                viewModel.finishBankAuthorization(url)
            }
            FinanzKompassWidgetProvider.ACTION_QUICK_ADD_TX,
            FinanzKompassWidgetProvider.ACTION_QUICK_SCAN_RECEIPT,
            FinanzKompassWidgetProvider.ACTION_QUICK_IMPORT_CSV -> {
                val action = intent.action ?: return
                intent.action = null // consume once so rotation doesn't re-open dialog
                viewModel.requestQuickLaunchAction(action)
            }
        }
    }
}
