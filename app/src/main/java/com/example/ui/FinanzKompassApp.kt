package com.example.ui

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.ContextWrapper
import android.os.SystemClock
import android.view.WindowManager
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.EventRepeat
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.PieChartOutline
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.EventRepeat
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import com.example.R
import com.example.ai.AiBudgetSuggestion
import com.example.ai.ScannedReceiptResult
import com.example.data.model.AccountEntity
import com.example.data.model.BillingInterval
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.InsuranceCheckEntity
import com.example.data.model.InsuranceStatus
import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TransactionEntity
import com.example.bank.SyncTrigger
import com.example.domain.CashDepositMatcher
import com.example.domain.DateUtils
import com.example.domain.FinanceCalculator
import com.example.domain.IouMatcher
import com.example.domain.OpenIouItem
import com.example.system.AppErrorLogger
import com.example.system.BiometricLockHelper
import com.example.system.FinanzKompassWidgetProvider
import com.example.ui.components.KeyboardAwareBackHandler
import com.example.ui.screens.BudgetsScreen
import com.example.ui.screens.FixedCostsScreen
import com.example.ui.screens.ForecastScreen
import com.example.ui.screens.OnboardingAiChoices
import com.example.ui.screens.OnboardingScreen
import com.example.ui.screens.OverviewScreen
import com.example.ui.screens.defaultAccountStyle
import com.example.ui.screens.shouldStartOnboarding
import com.example.ui.screens.PlannerScreen
import com.example.ui.screens.BankActions
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SettingsSubRoute
import com.example.ui.screens.TransactionsScreen
import com.example.ui.screens.TxSortMode
import com.example.ui.screens.TxTopBarActions
import com.example.ui.screens.latestBookingOfFixedItem
import com.example.ui.sheets.AccountEditDialog
import com.example.ui.sheets.AllocateFreeYearMoneyDialog
import com.example.ui.sheets.BalanceTakeoverDialog
import com.example.ui.sheets.BudgetEditDialog
import com.example.ui.sheets.BudgetReallocationDialog
import com.example.ui.sheets.CsvImportDialog
import com.example.ui.sheets.FixedItemEditDialog
import com.example.ui.sheets.InsuranceAdoptDialog
import com.example.ui.sheets.IouSettleDialog
import com.example.ui.sheets.IouSplitDialog
import com.example.ui.sheets.MonthEndSavingsDialog
import com.example.ui.sheets.QuickCategoryDialog
import com.example.ui.sheets.ReceiptScanDialog
import com.example.ui.sheets.SavingsGoalEditDialog
import com.example.ui.sheets.TransactionEditDialog
import com.example.ui.theme.FinanzKompassTheme
import com.example.ui.theme.LocalFinanceColors
import com.example.viewmodel.FinanzKompassViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class NavTab(
    val index: Int,
    val label: String,
    val title: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val mainTabs = listOf(
    NavTab(0, "Übersicht", "FinTrack", Icons.Rounded.Home, Icons.Outlined.Home, "nav_overview"),
    NavTab(1, "Budgets", "Budgets", Icons.Rounded.PieChart, Icons.Outlined.PieChartOutline, "nav_budgets"),
    NavTab(2, "Fixkosten", "Fixkosten", Icons.Rounded.EventRepeat, Icons.Outlined.EventRepeat, "nav_fixed"),
    NavTab(3, "Buchungen", "Buchungen", Icons.AutoMirrored.Rounded.ReceiptLong, Icons.AutoMirrored.Outlined.ReceiptLong, "nav_transactions"),
    NavTab(4, "Prognose", "Vermögen & Prognose", Icons.Rounded.AccountBalanceWallet, Icons.Outlined.AccountBalanceWallet, "nav_forecast")
)

private enum class ActiveOverlayScreen {
    NONE, SETTINGS, PLANNER
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FinanzKompassApp(viewModel: FinanzKompassViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val aiState by viewModel.aiState.collectAsStateWithLifecycle()
    val errorLogs by viewModel.errorLogs.collectAsStateWithLifecycle()
    val bankState by viewModel.bankState.collectAsStateWithLifecycle()
    val balanceTakeover by viewModel.balanceTakeover.collectAsStateWithLifecycle()
    val plannerItems by viewModel.plannerItems.collectAsStateWithLifecycle()
    val plannerResult by viewModel.plannerResult.collectAsStateWithLifecycle()
    val plannerProjection by viewModel.plannerProjection.collectAsStateWithLifecycle()
    val plannerHorizonMonths by viewModel.plannerHorizonMonths.collectAsStateWithLifecycle()
    val quickLaunchAction by viewModel.pendingQuickLaunchAction.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val activityLifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    // rememberSaveable: rotating the device / switching dark mode must not throw the user back to the Overview tab
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var requestedTxCategoryIds by remember { mutableStateOf<Set<Long?>?>(null) }
    var requestedTxVariableOnly by remember { mutableStateOf(false) }
    // Booking the Buchungen tab scrolls to and outlines once (e.g. tapping a Fixposten)
    var requestedTxHighlightId by remember { mutableStateOf<Long?>(null) }
    // Filter/search shortcuts from the Buchungen tab, non-null while its header row is scrolled away
    var txTopBarActions by remember { mutableStateOf<TxTopBarActions?>(null) }
    // Last non-null value, keeps the icons rendered while they fade out
    var lastTxTopBarActions by remember { mutableStateOf<TxTopBarActions?>(null) }
    var overlayScreen by rememberSaveable { mutableStateOf(ActiveOverlayScreen.NONE) }
    var settingsInitialSubRoute by rememberSaveable { mutableStateOf(SettingsSubRoute.MAIN) }
    // Setup wizard; stays open once started, even after the first account exists
    var onboardingActive by rememberSaveable { mutableStateOf(false) }

    // Biometric App Lock state (Option A - only active if user toggled it ON in Settings!)
    // rememberSaveable: rotating the device must not lock the app again
    var isAppUnlocked by rememberSaveable { mutableStateOf(false) }
    // ...but not a restart after Android ended the process in the background: the saved "unlocked" then belongs to an
    // earlier process and the app has to be unlocked again
    var unlockProcessToken by rememberSaveable { mutableStateOf(APP_PROCESS_TOKEN) }
    if (unlockProcessToken != APP_PROCESS_TOKEN) {
        isAppUnlocked = false
        unlockProcessToken = APP_PROCESS_TOKEN
    }
    var lockError by remember { mutableStateOf<String?>(null) }

    // Dialog / Sheet states
    // Saved as ids: an open booking form survives rotation and Android ending the app in the background
    // (the form keeps its own draft); the bookings are looked up again from the loaded state
    var editingTransactionId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showNewTransactionDialog by rememberSaveable { mutableStateOf(false) }
    // Expense for which a new, prefilled refund is being recorded
    var refundPrefillTxId by rememberSaveable { mutableStateOf<Long?>(null) }
    fun bookingById(id: Long?): TransactionEntity? =
        id?.let { wanted -> state.allTransactions.firstOrNull { it.id == wanted } ?: state.hiddenTransactions.firstOrNull { it.id == wanted } }
    val editingTransaction = bookingById(editingTransactionId)
    val refundPrefillTx = bookingById(refundPrefillTxId)
    // A booking deleted elsewhere (sync, duplicate cleanup) while its form was open: forget its id once loaded
    val bookingsLoaded = state.allTransactions.isNotEmpty() || state.hiddenTransactions.isNotEmpty()
    LaunchedEffect(editingTransactionId, editingTransaction == null, bookingsLoaded) {
        if (bookingsLoaded && editingTransactionId != null && editingTransaction == null) editingTransactionId = null
    }
    var receiptPrefillForEditor by remember { mutableStateOf<ScannedReceiptResult?>(null) }

    var editingBudget by remember { mutableStateOf<BudgetEntity?>(null) }
    var newBudgetPeriod by remember { mutableStateOf<String?>(null) }
    var suggestionForBudgetDialog by remember { mutableStateOf<AiBudgetSuggestion?>(null) }

    var showAllocateFreeYearDialog by remember { mutableStateOf(false) }
    var showMonthEndSavingsDialog by remember { mutableStateOf(false) }

    var editingFixedItem by remember { mutableStateOf<FixedItemEntity?>(null) }
    var newFixedItemType by remember { mutableStateOf<String?>(null) }

    var editingAccount by remember { mutableStateOf<AccountEntity?>(null) }
    var showNewAccountDialog by remember { mutableStateOf(false) }

    var editingSavingsGoal by remember { mutableStateOf<SavingsGoalEntity?>(null) }
    var showNewSavingsGoalDialog by remember { mutableStateOf(false) }

    var insuranceForAdoptDialog by remember { mutableStateOf<InsuranceCheckEntity?>(null) }
    var quickCategoryIsIncome by remember { mutableStateOf<Boolean?>(null) }
    var pendingNewCategoryId by remember { mutableStateOf<Long?>(null) }

    var showCsvImportDialog by rememberSaveable { mutableStateOf(false) }
    var csvTargetAccountId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showReceiptScanDialog by remember { mutableStateOf(false) }
    var iouSplitTx by remember { mutableStateOf<TransactionEntity?>(null) }
    var iouSettleItem by remember { mutableStateOf<OpenIouItem?>(null) }

    // Permissions & System Activity Launchers
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* graceful handling */ }

    // Full-resolution camera capture into a FileProvider file (TakePicturePreview only delivered a tiny thumbnail,
    // far too small for the AI to read receipt amounts). rememberSaveable: the camera app may cause our activity
    // to be recreated before the result arrives.
    var pendingCameraUri by rememberSaveable { mutableStateOf<String?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success: Boolean ->
        val uriString = pendingCameraUri
        pendingCameraUri = null
        if (uriString != null) {
            val uri = uriString.toUri()
            scope.launch {
                val bmp = if (success) withContext(Dispatchers.IO) { decodeUriToBitmap(context, uri) } else null
                // The photo is only needed for the scan – never keep receipt photos around
                withContext(Dispatchers.IO) { runCatching { context.contentResolver.delete(uri, null, null) } }
                if (bmp != null) {
                    // Wait until Activity returns to foreground so Android Data Saver doesn't block DNS/network
                    activityLifecycleOwner.lifecycle.withResumed { }
                    viewModel.scanReceiptBitmap(bmp)
                } else if (success) {
                    AppErrorLogger.logError("Beleg-Scan", "Kamerafoto konnte nicht dekodiert werden")
                    viewModel.emitMessage("Foto konnte nicht geladen werden.")
                }
            }
        }
    }
    val launchCameraCapture: () -> Unit = {
        val captureUri = runCatching { createReceiptCaptureUri(context) }
            .onFailure { AppErrorLogger.logError("Beleg-Scan", "Kamera-Datei konnte nicht angelegt werden", it) }
            .getOrNull()
        if (captureUri == null) {
            viewModel.emitMessage("Kamera konnte nicht gestartet werden – wähle alternativ ein Galerie-Foto.")
        } else {
            pendingCameraUri = captureUri.toString()
            runCatching { cameraLauncher.launch(captureUri) }.onFailure {
                pendingCameraUri = null
                viewModel.emitMessage("Keine Kamera-App gefunden – wähle alternativ ein Galerie-Foto.")
            }
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchCameraCapture()
        } else {
            viewModel.emitMessage("Kamera-Berechtigung wurde verweigert – du kannst alternativ ein Galerie-Foto wählen.")
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val bmp = withContext(Dispatchers.IO) { decodeUriToBitmap(context, uri) }
                if (bmp != null) {
                    activityLifecycleOwner.lifecycle.withResumed { }
                    viewModel.scanReceiptBitmap(bmp)
                } else {
                    AppErrorLogger.logError("Beleg-Import", "Bild konnte nicht dekodiert werden")
                    viewModel.emitMessage("Bild konnte nicht geladen werden.")
                }
            }
        }
    }

    val csvFilePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            showCsvImportDialog = true
            viewModel.parseCsvFromUri(uri, csvTargetAccountId)
        }
    }

    val contractUploadLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val payload = withContext(Dispatchers.IO) { readDocumentBytesAndMeta(context, uri) }
                if (payload != null) {
                    // Wait until Activity returns to foreground so Android Data Saver doesn't block DNS/network
                    activityLifecycleOwner.lifecycle.withResumed { }
                    viewModel.analyzeUploadedContract(payload.first, payload.second, payload.third)
                } else {
                    AppErrorLogger.logError("Vertrags-Upload", "Vertragsdatei konnte nicht gelesen werden")
                    viewModel.emitMessage("Vertragsdatei konnte nicht gelesen werden.")
                }
            }
        }
    }

    val launchContractUpload: () -> Unit = {
        contractUploadLauncher.launch(arrayOf("application/pdf", "image/*"))
    }

    val exportCsvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val csv = viewModel.buildCsvExportString()
                val ok = withContext(Dispatchers.IO) { writeTextToUri(context, uri, csv) }
                if (!ok) {
                    AppErrorLogger.logError("CSV-Export", "CSV-Export konnte nicht geschrieben werden")
                }
                viewModel.emitMessage(if (ok) "CSV-Export gespeichert" else "CSV-Export fehlgeschlagen")
            }
        }
    }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val json = viewModel.buildFullJsonBackupString()
                val ok = withContext(Dispatchers.IO) { writeTextToUri(context, uri, json) }
                if (!ok) {
                    AppErrorLogger.logError("Backup-Export", "JSON-Backup konnte nicht geschrieben werden")
                }
                viewModel.emitMessage(if (ok) "Komplett-Backup gespeichert" else "Backup fehlgeschlagen")
            }
        }
    }

    val restoreJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val json = withContext(Dispatchers.IO) { readUriTextWithFallbackCharset(context, uri) }
                if (json != null) {
                    viewModel.restoreFromJsonBackup(json)
                } else {
                    AppErrorLogger.logError("Backup-Wiederherstellung", "Backup-Datei konnte nicht gelesen werden")
                    viewModel.emitMessage("Backup-Datei konnte nicht gelesen werden.")
                }
            }
        }
    }

    // The consent has to be given in the real browser: banks block embedded web views and switch to their own app
    LaunchedEffect(bankState.openUrl) {
        val url = bankState.openUrl ?: return@LaunchedEffect
        val opened = runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.isSuccess
        viewModel.onBankUrlOpened(opened)
    }

    // Request POST_NOTIFICATIONS gracefully on Android 13+ when alerts are enabled
    LaunchedEffect(state.isInitialized) {
        if (state.isInitialized && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasPerm && (state.settings.budgetAlertsEnabled || state.settings.tariffCheckEnabled || state.settings.contractDeadlineAlertsEnabled)) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(state.isInitialized, state.settings.onboardingDone) {
        if (state.isInitialized && shouldStartOnboarding(
                onboardingDone = state.settings.onboardingDone,
                accountCount = state.accounts.size,
                transactionCount = state.allTransactions.size + state.hiddenTransactions.size
            )
        ) {
            onboardingActive = true
        }
    }

    // Handle quick-launch actions from Homescreen Widget & Launcher App Shortcuts
    LaunchedEffect(quickLaunchAction, state.isInitialized) {
        val action = quickLaunchAction ?: return@LaunchedEffect
        if (!state.isInitialized) return@LaunchedEffect
        overlayScreen = ActiveOverlayScreen.NONE
        when (action) {
            FinanzKompassWidgetProvider.ACTION_QUICK_ADD_TX -> showNewTransactionDialog = true
            FinanzKompassWidgetProvider.ACTION_QUICK_SCAN_RECEIPT -> showReceiptScanDialog = true
            FinanzKompassWidgetProvider.ACTION_QUICK_IMPORT_CSV -> showCsvImportDialog = true
        }
        viewModel.consumeQuickLaunchAction()
    }

    // Automatically open Transaction Editor when Receipt Scan finishes!
    LaunchedEffect(aiState.scannedReceipt) {
        val scanned = aiState.scannedReceipt
        if (scanned != null) {
            showReceiptScanDialog = false
            receiptPrefillForEditor = scanned
            showNewTransactionDialog = true
            viewModel.clearScannedReceipt()
        }
    }

    // Global Undo Snackbar listener.
    // collectLatest: a new event replaces the visible snackbar immediately. With plain collect, events queued up
    // and an older "Rückgängig" snackbar shown later would undo a DIFFERENT (the latest) action.
    LaunchedEffect(Unit) {
        viewModel.snackbarEvents.collectLatest { evt ->
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = snackbarHostState.showSnackbar(
                message = evt.message,
                actionLabel = if (evt.canUndo) "Rückgängig" else null,
                duration = SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed && evt.canUndo) {
                viewModel.undoLastAction()
            }
        }
    }

    // Re-lock when the app was in the background longer than the grace period (short trips to the file
    // picker / camera / biometric dialog don't count). rememberSaveable keeps the timestamp across rotation.
    val appLockEnabled = state.settings.appLockEnabled
    var backgroundedAtMillis by rememberSaveable { mutableLongStateOf(0L) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, appLockEnabled) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> backgroundedAtMillis = SystemClock.elapsedRealtime()
                Lifecycle.Event.ON_START -> {
                    val since = backgroundedAtMillis
                    if (appLockEnabled && since > 0L &&
                        SystemClock.elapsedRealtime() - since > APP_RELOCK_GRACE_MILLIS
                    ) {
                        isAppUnlocked = false
                        lockError = null
                    }
                    backgroundedAtMillis = 0L
                    viewModel.onAppForegrounded()
                    viewModel.syncBanks(SyncTrigger.APP_OPENED)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Hide app content in the recent-apps overview while the App Lock is enabled
    LaunchedEffect(appLockEnabled) {
        val activity = context.findActivity() ?: return@LaunchedEffect
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Android 13+: only the recents thumbnail is hidden, screenshots keep working
            activity.setRecentsScreenshotEnabled(!appLockEnabled)
        } else if (appLockEnabled) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    // Trigger Biometric Prompt automatically if App Lock is enabled
    val shouldShowLock = state.isInitialized && appLockEnabled && !isAppUnlocked
    val onLockError: (String, Boolean) -> Unit = { err, lockUnavailable ->
        if (lockUnavailable) {
            // Device can't authenticate at all (no biometrics enrolled / no screen lock / too old):
            // never lock the user out of their own data.
            lockError = null
            isAppUnlocked = true
        } else {
            lockError = err
        }
    }
    LaunchedEffect(shouldShowLock) {
        if (shouldShowLock) {
            if (BiometricLockHelper.isDeviceLockAvailable(context)) {
                BiometricLockHelper.authenticate(
                    context = context,
                    onSuccess = {
                        lockError = null
                        isAppUnlocked = true
                    },
                    onError = onLockError
                )
            } else {
                lockError = "Auf diesem Gerät ist keine Bildschirmsperre bzw. Biometrie eingerichtet – tippe auf „Entsperren“."
            }
        }
    }

    FinanzKompassTheme(themeMode = state.settings.themeMode) {
        if (shouldShowLock) {
            AppLockGateScreen(
                errorMessage = lockError,
                onUnlockClick = {
                    if (BiometricLockHelper.isDeviceLockAvailable(context)) {
                        BiometricLockHelper.authenticate(
                            context = context,
                            onSuccess = {
                                lockError = null
                                isAppUnlocked = true
                            },
                            onError = onLockError
                        )
                    } else {
                        isAppUnlocked = true
                    }
                }
            )
        } else if (onboardingActive) {
            OnboardingScreen(
                accounts = state.accounts,
                categories = state.categories,
                onAddAccount = { name, accountType, balanceCents ->
                    val (iconKey, colorHex) = defaultAccountStyle(accountType)
                    // The typed balance is today's real balance: auto-bookings of Fixposten due up to today are part of it
                    viewModel.saveAccount(null, name, accountType, balanceCents, iconKey, colorHex, anchorNewBalance = true)
                },
                initialAiChoices = if (state.settings.onboardingDone) {
                    OnboardingAiChoices(
                        aiEnabled = state.settings.aiFeaturesEnabled,
                        webSearchEnabled = state.settings.aiWebSearchEnabled && state.settings.autoMerchantLookupEnabled,
                        tariffCheckEnabled = state.settings.tariffCheckEnabled
                    )
                } else {
                    null
                },
                onApplyAiChoices = { aiEnabled, webSearch, tariffCheck, apiKey ->
                    viewModel.applyOnboardingAiChoices(aiEnabled, webSearch, tariffCheck, apiKey)
                },
                onAddMonthlyFixedItem = { title, type, amountCents, dayOfMonth, categoryId ->
                    viewModel.saveFixedItem(
                        existing = null,
                        title = title,
                        type = type,
                        amountCents = amountCents,
                        interval = BillingInterval.MONTHLY,
                        dayOfMonth = dayOfMonth,
                        categoryId = categoryId,
                        accountId = state.accounts.firstOrNull()?.account?.id,
                        isContract = false,
                        providerName = "",
                        cancellationNoticeDays = 0,
                        contractEndDate = "",
                        startYearMonthInput = DateUtils.currentYearMonth()
                    )
                },
                onFinish = { openSettings ->
                    viewModel.setOnboardingDone(true)
                    onboardingActive = false
                    selectedTab = 0
                    if (openSettings != null) {
                        settingsInitialSubRoute = openSettings
                        overlayScreen = ActiveOverlayScreen.SETTINGS
                    } else {
                        overlayScreen = ActiveOverlayScreen.NONE
                    }
                }
            )
        } else {
            when (overlayScreen) {
                ActiveOverlayScreen.PLANNER -> {
                    PlannerScreen(
                        items = plannerItems,
                        result = plannerResult,
                        projection = plannerProjection,
                        horizonMonths = plannerHorizonMonths,
                        onSelectHorizonMonths = viewModel::setPlannerHorizonMonths,
                        snackbarHostState = snackbarHostState,
                        onInitialize = { viewModel.initializePlannerFromCurrentData() },
                        onAddItem = { title, cents, divisor, isInc, isBud ->
                            viewModel.addPlannerItem(title, cents, divisor, isInc, isBud)
                        },
                        onToggleItem = { item -> viewModel.updatePlannerItem(item.copy(isEnabled = !item.isEnabled)) },
                        onRemoveItem = { id -> viewModel.removePlannerItem(id) },
                        onUpdateItem = { item -> viewModel.updatePlannerItem(item) },
                        onBack = { overlayScreen = ActiveOverlayScreen.NONE }
                    )
                }

                ActiveOverlayScreen.SETTINGS -> {
                    SettingsScreen(
                        state = state,
                        aiState = aiState,
                        errorLogs = errorLogs,
                        initialSubRoute = settingsInitialSubRoute,
                        snackbarHostState = snackbarHostState,
                        canUndo = state.canUndo,
                        onUndo = viewModel::undoLastAction,
                        onBack = {
                            settingsInitialSubRoute = SettingsSubRoute.MAIN
                            overlayScreen = ActiveOverlayScreen.NONE
                        },
                        onSetThemeMode = viewModel::setThemeMode,
                        onSetBudgetAlertsEnabled = { enabled ->
                            viewModel.setBudgetAlertsEnabled(enabled)
                            if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        onSetBudgetThreshold = viewModel::setBudgetAlertThreshold,
                        onSetTariffCheckEnabled = viewModel::setTariffCheckEnabled,
                        onSetContractDeadlineAlertsEnabled = { enabled ->
                            viewModel.setContractDeadlineAlertsEnabled(enabled)
                            if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        onSetContractDeadlineLeadDays = viewModel::setContractDeadlineLeadDays,
                        onSetMonthStartDay = viewModel::setFinancialMonthStartDay,
                        onSetAppLockEnabled = { enabled ->
                            viewModel.setAppLockEnabled(enabled)
                            if (enabled) isAppUnlocked = true
                        },
                        onSetHideWidgetAmountsWhenLocked = viewModel::setHideWidgetAmountsWhenLocked,
                        onSetSavingsGoalsEnabled = viewModel::setSavingsGoalsEnabled,
                        onSetGeminiApiKey = viewModel::setGeminiApiKey,
                        onSetAutoMerchantLookupEnabled = viewModel::setAutoMerchantLookupEnabled,
                        onSetAiFeaturesEnabled = { viewModel.setAiFeaturesEnabled(it) },
                        onSetAiWebSearchEnabled = { viewModel.setAiWebSearchEnabled(it) },
                        onRestartOnboarding = {
                            settingsInitialSubRoute = SettingsSubRoute.MAIN
                            overlayScreen = ActiveOverlayScreen.NONE
                            onboardingActive = true
                        },
                        onSetLiveCaptureEnabled = viewModel::setLiveCaptureEnabled,
                        onSetLiveCaptureBankAccount = viewModel::setLiveCaptureBankAccount,
                        onSetTradeRepublicAccountId = viewModel::setTradeRepublicAccountId,
                        onSetTradeRepublicReferenceAccountId = viewModel::setTradeRepublicReferenceAccountId,
                        onLoadBudgetSuggestions = viewModel::loadBudgetSuggestions,
                        onAdoptBudgetSuggestionEditable = { sug ->
                            // Opens pre-filled editable Budget Dialog BEFORE saving!
                            suggestionForBudgetDialog = sug
                        },
                        onRunInsuranceAndTariffCheck = viewModel::runContractAndInsuranceCheck,
                        onCancelContractCheck = viewModel::cancelContractCheck,
                        onUploadContract = launchContractUpload,
                        onSaveCategory = { existing, name, icon, color, isInc, period ->
                            viewModel.saveCategory(existing, name, icon, color, isInc, period)
                        },
                        onDeleteCategoryAndReassign = viewModel::deleteCategoryAndReassign,
                        onMoveCategoryOrder = viewModel::moveCategoryOrder,
                        onSortCategoriesByUsage = viewModel::sortCategoriesByUsage,
                        onSaveMerchantRule = viewModel::saveMerchantRule,
                        onDeleteMerchantRule = viewModel::deleteMerchantRule,
                        onApplyMerchantRuleToExisting = viewModel::applyMerchantRuleToExistingTransactions,
                        onApplyAllMerchantRulesToExisting = viewModel::applyAllMerchantRulesToExistingTransactions,
                        onSaveLifeProfile = viewModel::saveLifeProfile,
                        onExportCsv = { exportCsvLauncher.launch("FinTrack_Buchungen.csv") },
                        onExportJsonBackup = { exportJsonLauncher.launch("FinTrack_Backup.json") },
                        onRestoreJsonBackup = { restoreJsonLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                        onCopyErrorLogs = {
                            val formatted = viewModel.formatErrorLogsForClipboard()
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clip = ClipData.newPlainText("FinTrack Fehler-Protokoll", formatted).apply {
                                // Keeps the text out of the clipboard preview and keyboard suggestions
                                description.extras = android.os.PersistableBundle().apply {
                                    putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                                }
                            }
                            clipboard?.setPrimaryClip(clip)
                            viewModel.emitMessage("Fehler-Protokoll in Zwischenablage kopiert")
                        },
                        onRemoveErrorLog = viewModel::removeErrorLogEntry,
                        onClearErrorLogs = viewModel::clearErrorLogs,
                        onUnhideTransaction = viewModel::unhideTransaction,
                        onRemoveDuplicateTransactions = viewModel::removeDuplicateTransactions,
                        onDeleteTransactionsOnly = viewModel::deleteAllTransactionsOnly,
                        onDeleteEverything = viewModel::deleteEverythingAndReset,
                        onResetAppCompletely = {
                            viewModel.resetAppCompletely()
                            settingsInitialSubRoute = SettingsSubRoute.MAIN
                            overlayScreen = ActiveOverlayScreen.NONE
                        },
                        bankState = bankState,
                        bankActions = BankActions(
                            onConfigure = viewModel::configureBankAccess,
                            onLoadBanks = viewModel::loadBanks,
                            onConnect = viewModel::startBankAuthorization,
                            onFinish = viewModel::finishBankAuthorization,
                            onAssign = viewModel::assignBankAccount,
                            onFirstImport = viewModel::prepareFirstBankImport,
                            onSync = { viewModel.syncBanks(SyncTrigger.MANUAL) },
                            onDisconnect = viewModel::disconnectBank,
                            onRemoveAccess = viewModel::removeBankAccess
                        )
                    )
                }

                ActiveOverlayScreen.NONE -> {
                    // Keyboard-first back handling on secondary tabs returns to Overview
                    KeyboardAwareBackHandler(enabled = selectedTab != 0) {
                        selectedTab = 0
                    }

                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val useRail = maxWidth >= 700.dp
                        val activeTabObj = mainTabs[selectedTab]

                        Scaffold(
                            contentWindowInsets = WindowInsets.safeDrawing,
                            snackbarHost = { SnackbarHost(snackbarHostState) },
                            topBar = {
                                TopAppBar(
                                    title = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            if (selectedTab == 0) {
                                                Image(
                                                    painter = painterResource(R.drawable.ic_compass_logo),
                                                    contentDescription = null,
                                                    modifier = Modifier.size(26.dp)
                                                )
                                                Spacer(Modifier.width(8.dp))
                                            }
                                            Text(
                                                text = activeTabObj.title,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    },
                                    actions = {
                                        AnimatedVisibility(
                                            visible = selectedTab == 3 && txTopBarActions != null,
                                            enter = fadeIn(),
                                            exit = fadeOut()
                                        ) {
                                            val txActions = txTopBarActions ?: lastTxTopBarActions
                                            if (txActions != null) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    IconButton(
                                                        onClick = txActions.onFilter,
                                                        modifier = Modifier.testTag("top_tx_filter_btn")
                                                    ) {
                                                        BadgedBox(
                                                            badge = {
                                                                if (txActions.activeFilterCount > 0) {
                                                                    Badge { Text(txActions.activeFilterCount.toString()) }
                                                                }
                                                            }
                                                        ) {
                                                            Icon(
                                                                imageVector = Icons.Rounded.FilterList,
                                                                contentDescription = "Nach Konto und Kategorie filtern",
                                                                tint = if (txActions.activeFilterCount > 0) {
                                                                    MaterialTheme.colorScheme.primary
                                                                } else {
                                                                    LocalContentColor.current
                                                                }
                                                            )
                                                        }
                                                    }
                                                    IconButton(
                                                        onClick = txActions.onSearch,
                                                        modifier = Modifier.testTag("top_tx_search_btn")
                                                    ) {
                                                        Icon(Icons.Rounded.Search, contentDescription = "Suchen")
                                                    }
                                                }
                                            }
                                        }
                                        if (state.canUndo) {
                                            IconButton(
                                                onClick = { viewModel.undoLastAction() },
                                                modifier = Modifier.testTag("top_undo_btn")
                                            ) {
                                                Icon(
                                                    Icons.AutoMirrored.Rounded.Undo,
                                                    contentDescription = "Rückgängig"
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = {
                                                settingsInitialSubRoute = SettingsSubRoute.MAIN
                                                overlayScreen = ActiveOverlayScreen.SETTINGS
                                            },
                                            modifier = Modifier.testTag("top_settings_btn")
                                        ) {
                                            Icon(Icons.Rounded.Settings, contentDescription = "Einstellungen")
                                        }
                                    }
                                )
                            },
                            bottomBar = {
                                if (!useRail) {
                                    NavigationBar {
                                        mainTabs.forEach { tab ->
                                            val isSelected = selectedTab == tab.index
                                            NavigationBarItem(
                                                selected = isSelected,
                                                onClick = { selectedTab = tab.index },
                                                icon = {
                                                    Icon(
                                                        imageVector = if (isSelected) tab.selectedIcon else tab.unselectedIcon,
                                                        contentDescription = tab.label
                                                    )
                                                },
                                                label = { Text(tab.label, maxLines = 1) },
                                                modifier = Modifier.testTag(tab.testTag)
                                            )
                                        }
                                    }
                                }
                            }
                        ) { innerPadding ->
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                            ) {
                                if (useRail) {
                                    NavigationRail {
                                        mainTabs.forEach { tab ->
                                            val isSelected = selectedTab == tab.index
                                            NavigationRailItem(
                                                selected = isSelected,
                                                onClick = { selectedTab = tab.index },
                                                icon = {
                                                    Icon(
                                                        imageVector = if (isSelected) tab.selectedIcon else tab.unselectedIcon,
                                                        contentDescription = tab.label
                                                    )
                                                },
                                                label = { Text(tab.label) },
                                                modifier = Modifier.testTag(tab.testTag)
                                            )
                                        }
                                    }
                                }

                                Box(modifier = Modifier.weight(1f)) {
                                    when (selectedTab) {
                                        0 -> OverviewScreen(
                                            state = state,
                                            onNavigateToTab = { selectedTab = it },
                                            onOpenCategoryTransactions = { categoryIds ->
                                                requestedTxCategoryIds = categoryIds
                                                requestedTxVariableOnly = true
                                                selectedTab = 3
                                            },
                                            onStepMonth = viewModel::stepMonth,
                                            onSelectMonth = viewModel::selectYearMonth,
                                            onOpenPlanner = { overlayScreen = ActiveOverlayScreen.PLANNER },
                                            onOpenAddTransaction = { showNewTransactionDialog = true },
                                            onOpenCsvImport = { showCsvImportDialog = true },
                                            onOpenReceiptScan = { showReceiptScanDialog = true },
                                            onOpenAddBudget = { newBudgetPeriod = BudgetPeriod.MONTHLY },
                                            onDismissTariffAlert = viewModel::dismissTariffAlert,
                                            onJumpToCurrentMonth = { viewModel.selectYearMonth(DateUtils.currentYearMonth()) },
                                            onConfirmBestTariff = viewModel::confirmBestTariff,
                                            onResolveHiddenTransfers = viewModel::resolveHiddenTransfers,
                                            onResolvePayPalDebits = viewModel::resolvePayPalDebits,
                                            onResolvePossibleDuplicates = viewModel::resolvePossibleDuplicates,
                                            onResolvePayPalReleases = viewModel::resolvePayPalReleases,
                                            onOpenSettleIou = { iouSettleItem = it },
                                            onQuickLinkIouRepayment = { item, incTx ->
                                                viewModel.settleIouShareWithTransaction(item.share, incTx)
                                            },
                                            onMarkContractCancelled = viewModel::markContractCancelled,
                                            onExtendContractNextCycle = viewModel::extendContractNextCycle
                                        )

                                        1 -> BudgetsScreen(
                                            state = state,
                                            onStepMonth = viewModel::stepMonth,
                                            onSelectMonth = viewModel::selectYearMonth,
                                            onAddBudget = { period -> newBudgetPeriod = period },
                                            onEditBudget = { budget -> editingBudget = budget },
                                            onOpenAllocateFreeYearMoney = { showAllocateFreeYearDialog = true },
                                            onOpenMonthEndSavingsDialog = { showMonthEndSavingsDialog = true },
                                            onAddSavingsGoal = { showNewSavingsGoalDialog = true },
                                            onEditSavingsGoal = { goal -> editingSavingsGoal = goal }
                                        )

                                        2 -> FixedCostsScreen(
                                            state = state,
                                            onStepMonth = viewModel::stepMonth,
                                            onSelectMonth = viewModel::selectYearMonth,
                                            onAddFixedItem = { type -> newFixedItemType = type },
                                            onEditFixedItem = { item -> editingFixedItem = item },
                                            onOpenLatestBooking = { item ->
                                                val target = latestBookingOfFixedItem(item.id, state.allTransactions)
                                                if (target == null) {
                                                    editingFixedItem = item
                                                } else {
                                                    viewModel.selectYearMonth(target.yearMonth)
                                                    requestedTxHighlightId = target.id
                                                    selectedTab = 3
                                                }
                                            },
                                            onMarkContractCancelled = viewModel::markContractCancelled,
                                            onExtendContractNextCycle = viewModel::extendContractNextCycle
                                        )

                                        3 -> TransactionsScreen(
                                            state = state,
                                            iouShares = state.iouShares,
                                            requestedCategoryIds = requestedTxCategoryIds,
                                            requestedVariableOnly = requestedTxVariableOnly,
                                            onConsumeRequestedCategories = {
                                                requestedTxCategoryIds = null
                                                requestedTxVariableOnly = false
                                            },
                                            requestedHighlightTxId = requestedTxHighlightId,
                                            onConsumeRequestedHighlight = { requestedTxHighlightId = null },
                                            sortMode = remember(state.settings.transactionSortMode) {
                                                runCatching { TxSortMode.valueOf(state.settings.transactionSortMode) }
                                                    .getOrDefault(TxSortMode.DATE_DESC)
                                            },
                                            onSortModeChange = { mode -> viewModel.setTransactionSortMode(mode.name) },
                                            hideAnnual = state.settings.hideAnnualTransactions,
                                            onHideAnnualChange = { hide -> viewModel.setHideAnnualTransactions(hide) },
                                            onStepMonth = viewModel::stepMonth,
                                            onSelectMonth = viewModel::selectYearMonth,
                                            onAddManualTransaction = { showNewTransactionDialog = true },
                                            onOpenCsvImport = { showCsvImportDialog = true },
                                            onOpenReceiptScan = { showReceiptScanDialog = true },
                                            onEditTransaction = { tx -> editingTransactionId = tx.id },
                                            onQuickAssignCategory = viewModel::quickAssignTransactionCategory,
                                            onQuickConvertToRefund = viewModel::quickConvertToRefund,
                                            onOpenIouSplit = { tx -> iouSplitTx = tx },
                                            onHideTransaction = viewModel::hideTransaction,
                                            onDeleteTransaction = viewModel::deleteTransaction,
                                            onTopBarActionsChange = { actions ->
                                                txTopBarActions = actions
                                                if (actions != null) lastTxTopBarActions = actions
                                            }
                                        )

                                        4 -> ForecastScreen(
                                            state = state,
                                            aiState = aiState,
                                            onAddAccount = { showNewAccountDialog = true },
                                            onEditAccount = { acc -> editingAccount = acc },
                                            onOpenPlanner = { overlayScreen = ActiveOverlayScreen.PLANNER },
                                            onUploadContract = launchContractUpload,
                                            onSubmitLifeAnswers = viewModel::submitLifeFollowUpAnswers,
                                            onOpenInsuranceAdoptDialog = { ins -> insuranceForAdoptDialog = ins },
                                            onOpenLifeProfile = {
                                                settingsInitialSubRoute = SettingsSubRoute.LIFE_PROFILE
                                                overlayScreen = ActiveOverlayScreen.SETTINGS
                                            },
                                            onTakeOverBalances = viewModel::openBalanceTakeover
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // --- Modal Dialogs & Sheets ---

            balanceTakeover?.let { takeover ->
                BalanceTakeoverDialog(
                    state = takeover,
                    onDismiss = viewModel::dismissBalanceTakeover,
                    onApply = viewModel::applyBalanceTakeover
                )
            }

            if (showNewTransactionDialog || editingTransaction != null) {
                TransactionEditDialog(
                    existing = editingTransaction,
                    prefillFromReceipt = receiptPrefillForEditor,
                    refundPrefillFor = refundPrefillTx.takeIf { editingTransaction == null },
                    onCreateRefundFor = { expense ->
                        viewModel.clearMerchantAiSuggestion()
                        editingTransactionId = null
                        receiptPrefillForEditor = null
                        refundPrefillTxId = expense.id
                        showNewTransactionDialog = true
                    },
                    defaultYearMonth = state.selectedYearMonth,
                    accounts = state.accounts.map { it.account },
                    categories = state.categories,
                    fixedExpenseItems = state.fixedExpenseItems,
                    fixedIncomeItems = state.fixedIncomeItems,
                    savingsGoals = state.savingsGoals,
                    allTransactions = state.allTransactions,
                    aiState = aiState,
                    onAutoCategorize = viewModel::categorizeMerchantWithAi,
                    onClearAiSuggestion = viewModel::clearMerchantAiSuggestion,
                    aiEnabled = state.settings.aiFeaturesEnabled,
                    webSearchEnabled = state.settings.aiWebSearchEnabled,
                    onOpenQuickAddCategory = { isInc -> quickCategoryIsIncome = isInc },
                    newlyCreatedCategoryId = pendingNewCategoryId,
                    onConsumeNewlyCreatedCategory = { pendingNewCategoryId = null },
                    onDismiss = {
                        showNewTransactionDialog = false
                        editingTransactionId = null
                        receiptPrefillForEditor = null
                        refundPrefillTxId = null
                        pendingNewCategoryId = null
                    },
                    onHide = { tx ->
                        viewModel.hideTransaction(tx)
                        editingTransactionId = null
                        showNewTransactionDialog = false
                        pendingNewCategoryId = null
                    },
                    onDelete = { tx ->
                        viewModel.deleteTransaction(tx)
                        editingTransactionId = null
                        showNewTransactionDialog = false
                        pendingNewCategoryId = null
                    },
                    onDeleteWithSplitParts = { tx ->
                        viewModel.deleteTransactionWithSplitParts(tx)
                        editingTransactionId = null
                        showNewTransactionDialog = false
                        pendingNewCategoryId = null
                    },
                    onSave = { merchant, rawPurpose, cents, type, ym, day, accId, catId, allocMode, spreadCount, incScope, fixId, remRule, fixAdj, newFixTitle, linkedRefundTxId, refundTargetYm, applyFixedRuleToAll, spreadStartYm, savingsGoalId, transferAccountId, isManualCashDeposit, splitSpec ->
                        viewModel.saveTransaction(
                            existing = editingTransaction,
                            merchantInput = merchant,
                            rawPurpose = rawPurpose,
                            amountCents = cents,
                            type = type,
                            yearMonth = ym,
                            dayOfMonth = day,
                            accountId = accId,
                            categoryId = catId,
                            allocationMode = allocMode,
                            spreadMonthsCount = spreadCount,
                            incomeAllocationScope = incScope,
                            fixedItemId = fixId,
                            rememberMerchantRule = remRule,
                            fixedItemAdjustmentCents = fixAdj,
                            createNewFixedItemTitle = newFixTitle,
                            linkedRefundTxId = linkedRefundTxId,
                            refundTargetYearMonth = refundTargetYm,
                            applyFixedRuleToAll = applyFixedRuleToAll,
                            spreadStartYearMonth = spreadStartYm,
                            savingsGoalId = savingsGoalId,
                            transferAccountId = transferAccountId,
                            isManualCashDeposit = isManualCashDeposit,
                            splitSpec = splitSpec
                        )
                        showNewTransactionDialog = false
                        editingTransactionId = null
                        receiptPrefillForEditor = null
                        refundPrefillTxId = null
                        pendingNewCategoryId = null
                    }
                )
            }

            val singleSuggestionForDialog = suggestionForBudgetDialog?.takeUnless { it.isReallocation }
            val reallocationSuggestionForDialog = suggestionForBudgetDialog?.takeIf { it.isReallocation }

            if (reallocationSuggestionForDialog != null) {
                val sug = reallocationSuggestionForDialog
                val allExistingBudgets = (state.monthlyBudgets + state.annualBudgets).map { it.budget }
                fun findCat(raw: String) = state.categories.firstOrNull {
                    !it.isIncome && it.name.trim().equals(raw.trim(), ignoreCase = true)
                } ?: state.categories.firstOrNull {
                    !it.isIncome && raw.isNotBlank() && (
                        it.name.contains(raw.trim(), ignoreCase = true) ||
                            raw.trim().contains(it.name, ignoreCase = true)
                        )
                }
                val reduceCat = findCat(sug.reduceCategoryName)
                val targetCat = findCat(sug.categoryName)
                val reduceBudget = reduceCat?.let { rc ->
                    allExistingBudgets.firstOrNull { it.categoryId == rc.id && it.period == sug.period }
                }
                val existingTargetBudget = targetCat?.let { tc ->
                    allExistingBudgets.firstOrNull { it.categoryId == tc.id && it.period == sug.period }
                }
                if (reduceBudget != null && targetCat != null) {
                    val monthlyHeadroom = (
                        state.overview.totalMonthlyIncomeCents -
                            state.overview.fixedExpensesCents -
                            state.monthlyBudgets.sumOf { it.budget.limitCents }
                        ).coerceAtLeast(0L)
                    val maxNetIncrease = if (sug.period == BudgetPeriod.ANNUAL) {
                        state.freeYearMoneyCents.coerceAtLeast(0L) + monthlyHeadroom * 12L
                    } else {
                        monthlyHeadroom
                    }
                    BudgetReallocationDialog(
                        reduceBudget = reduceBudget,
                        suggestedReduceLimitCents = sug.reduceToLimitCents,
                        targetBudgetName = existingTargetBudget?.name ?: targetCat.name,
                        existingTargetLimitCents = existingTargetBudget?.limitCents,
                        suggestedTargetLimitCents = sug.suggestedLimitCents,
                        period = sug.period,
                        reason = sug.reason,
                        maxAllowedNetIncreaseCents = maxNetIncrease,
                        onDismiss = { suggestionForBudgetDialog = null },
                        onConfirm = { newReduceCents, newTargetCents ->
                            viewModel.saveBudgetReallocation(
                                reduceBudget = reduceBudget,
                                newReduceLimitCents = newReduceCents,
                                increaseCategoryId = targetCat.id,
                                newIncreaseLimitCents = newTargetCents,
                                period = sug.period
                            )
                            suggestionForBudgetDialog = null
                        }
                    )
                } else {
                    suggestionForBudgetDialog = null
                }
            }

            if (editingBudget != null || newBudgetPeriod != null || singleSuggestionForDialog != null) {
                val sug = singleSuggestionForDialog
                val allExistingBudgets = (state.monthlyBudgets + state.annualBudgets).map { it.budget }
                val matchedCat = sug?.let { s ->
                    val needle = s.categoryName.trim()
                    state.categories.firstOrNull { it.name.trim().equals(needle, ignoreCase = true) }
                        ?: state.categories.firstOrNull {
                            needle.isNotBlank() && (
                                it.name.contains(needle, ignoreCase = true) ||
                                    needle.contains(it.name, ignoreCase = true)
                                )
                        }
                }
                val targetPeriod = editingBudget?.period ?: sug?.period ?: newBudgetPeriod ?: BudgetPeriod.MONTHLY
                val existingForSuggestion = if (editingBudget == null && sug != null && matchedCat != null) {
                    allExistingBudgets.firstOrNull { it.categoryId == matchedCat.id && it.period == targetPeriod }
                } else null
                val targetBudgetForAllocations = editingBudget ?: existingForSuggestion
                val activeBudgetAllocations = targetBudgetForAllocations?.let { b ->
                    state.budgetAllocations.filter { FinanceCalculator.allocationAppliesTo(it, b, state.selectedYearMonth) }
                }.orEmpty()
                BudgetEditDialog(
                    existing = editingBudget,
                    initialName = editingBudget?.name
                        ?: existingForSuggestion?.name
                        ?: matchedCat?.name
                        ?: sug?.title.orEmpty(),
                    initialLimitCents = editingBudget?.limitCents ?: sug?.suggestedLimitCents ?: 0L,
                    initialPeriod = targetPeriod,
                    initialCategoryId = editingBudget?.categoryId ?: matchedCat?.id,
                    initialIconKey = editingBudget?.iconKey ?: existingForSuggestion?.iconKey,
                    initialColorHex = editingBudget?.colorHex ?: existingForSuggestion?.colorHex,
                    categories = state.categories,
                    otherBudgets = allExistingBudgets,
                    activeAllocations = activeBudgetAllocations,
                    onRemoveAllocation = viewModel::removeBudgetAllocation,
                    onDismiss = {
                        editingBudget = null
                        newBudgetPeriod = null
                        suggestionForBudgetDialog = null
                    },
                    onDelete = { b ->
                        viewModel.deleteBudget(b)
                        editingBudget = null
                    },
                    onSave = { name, catId, limit, period, icon, color ->
                        viewModel.saveBudget(editingBudget, name, catId, limit, period, icon, color)
                        editingBudget = null
                        newBudgetPeriod = null
                        suggestionForBudgetDialog = null
                    }
                )
            }

            if (showAllocateFreeYearDialog) {
                val allBudgets = (state.monthlyBudgets + state.annualBudgets).map { it.budget }
                AllocateFreeYearMoneyDialog(
                    freeYearMoneyCents = state.freeYearMoneyCents,
                    budgets = allBudgets,
                    onDismiss = { showAllocateFreeYearDialog = false },
                    onConfirm = { targetBudget, partCents ->
                        viewModel.allocateFreeYearMoneyToBudget(targetBudget, partCents)
                        showAllocateFreeYearDialog = false
                    }
                )
            }

            if (showMonthEndSavingsDialog) {
                MonthEndSavingsDialog(
                    yearMonth = state.selectedYearMonth,
                    currentAvailableCents = state.overview.availableCents,
                    existingSavedCents = state.currentMonthSavingsEntry?.savedCents ?: 0L,
                    hasExistingEntry = state.currentMonthSavingsEntry != null,
                    existingGoalId = state.currentMonthSavingsEntry?.targetGoalId,
                    savingsGoalsEnabled = state.settings.savingsGoalsEnabled,
                    savingsGoals = state.savingsGoals,
                    onDismiss = { showMonthEndSavingsDialog = false },
                    onConfirm = { savedCents, goalId ->
                        viewModel.saveMonthlySavingsDecision(state.selectedYearMonth, savedCents, goalId)
                        showMonthEndSavingsDialog = false
                    }
                )
            }

            val uploadedContract = aiState.uploadedContractAnalysis
            if (editingFixedItem != null || newFixedItemType != null || uploadedContract != null) {
                FixedItemEditDialog(
                    existing = editingFixedItem,
                    initialType = editingFixedItem?.type ?: newFixedItemType ?: FixedItemType.EXPENSE,
                    prefillFromContract = if (editingFixedItem == null) uploadedContract else null,
                    categories = state.categories,
                    accounts = state.accounts.map { it.account },
                    onDismiss = {
                        editingFixedItem = null
                        newFixedItemType = null
                        if (uploadedContract != null) viewModel.clearUploadedContractAnalysis()
                    },
                    onDelete = { item ->
                        viewModel.deleteFixedItem(item)
                        editingFixedItem = null
                    },
                    onSave = { title, type, cents, interval, day, catId, accId, isContract, provider, noticeDays, noticeMonths, endDate, startInput,
                        tariffDetails, switchDisadvantages, isBestTariff ->
                        if (editingFixedItem == null && uploadedContract != null) {
                            viewModel.saveUploadedContractAsFixedItem(
                                analysis = uploadedContract,
                                title = title,
                                type = type,
                                amountCents = cents,
                                interval = interval,
                                dayOfMonth = day,
                                categoryId = catId,
                                accountId = accId,
                                isContract = isContract,
                                providerName = provider,
                                cancellationNoticeDays = noticeDays,
                                cancellationNoticeMonths = noticeMonths,
                                contractEndDate = endDate,
                                startYearMonthInput = startInput,
                                tariffDetails = tariffDetails,
                                switchDisadvantages = switchDisadvantages,
                                isBestTariff = isBestTariff
                            )
                        } else {
                            viewModel.saveFixedItem(
                                existing = editingFixedItem,
                                title = title,
                                type = type,
                                amountCents = cents,
                                interval = interval,
                                dayOfMonth = day,
                                categoryId = catId,
                                accountId = accId,
                                isContract = isContract,
                                providerName = provider,
                                cancellationNoticeDays = noticeDays,
                                cancellationNoticeMonths = noticeMonths,
                                contractEndDate = endDate,
                                startYearMonthInput = startInput,
                                tariffDetails = tariffDetails,
                                switchDisadvantages = switchDisadvantages,
                                isBestTariff = isBestTariff
                            )
                        }
                        editingFixedItem = null
                        newFixedItemType = null
                    }
                )
            }

            if (editingAccount != null || showNewAccountDialog) {
                val accountForDialog = editingAccount
                val currentBalanceCents = accountForDialog?.let { acc ->
                    state.accounts.firstOrNull { it.account.id == acc.id }?.balanceCents ?: acc.initialBalanceCents
                } ?: 0L
                AccountEditDialog(
                    existing = accountForDialog,
                    currentBalanceCents = currentBalanceCents,
                    otherAccounts = state.accounts.map { it.account }.filter { it.id != accountForDialog?.id },
                    linkedBookingsCount = accountForDialog?.let { acc ->
                        (state.allTransactions + state.hiddenTransactions)
                            .count { it.accountId == acc.id || it.transferAccountId == acc.id }
                    } ?: 0,
                    onDismiss = {
                        editingAccount = null
                        showNewAccountDialog = false
                    },
                    onDelete = { acc, moveToId ->
                        viewModel.deleteAccount(acc, moveToId)
                        editingAccount = null
                    },
                    onSave = { name, type, targetBalanceCents, icon, color ->
                        viewModel.saveAccount(editingAccount, name, type, targetBalanceCents, icon, color)
                        editingAccount = null
                        showNewAccountDialog = false
                    }
                )
            }

            if (editingSavingsGoal != null || showNewSavingsGoalDialog) {
                SavingsGoalEditDialog(
                    existing = editingSavingsGoal,
                    onDismiss = {
                        editingSavingsGoal = null
                        showNewSavingsGoalDialog = false
                    },
                    onDelete = { g ->
                        viewModel.deleteSavingsGoal(g)
                        editingSavingsGoal = null
                    },
                    onSave = { name, target, current, icon, color ->
                        viewModel.saveSavingsGoal(editingSavingsGoal, name, target, current, icon, color)
                        editingSavingsGoal = null
                        showNewSavingsGoalDialog = false
                    }
                )
            }

            insuranceForAdoptDialog?.let { ins ->
                InsuranceAdoptDialog(
                    insurance = ins,
                    fixedExpenseItems = state.fixedExpenseItems,
                    onDismiss = { insuranceForAdoptDialog = null },
                    onAdoptAsNew = { cents, interval, provider ->
                        viewModel.adoptInsuranceAsFixedItem(ins, cents, interval, provider)
                        insuranceForAdoptDialog = null
                    },
                    onLinkExisting = { fixId ->
                        viewModel.linkInsuranceToFixedItem(ins, fixId)
                        insuranceForAdoptDialog = null
                    },
                    onMarkNotNeeded = {
                        viewModel.updateInsuranceStatus(ins, InsuranceStatus.NOT_NEEDED)
                        insuranceForAdoptDialog = null
                    }
                )
            }

            quickCategoryIsIncome?.let { isInc ->
                QuickCategoryDialog(
                    isIncome = isInc,
                    onDismiss = { quickCategoryIsIncome = null },
                    onSave = { name, icon, color, incomeFlag, budgetPeriod ->
                        val shouldAutoSelectInTxEditor = showNewTransactionDialog || editingTransaction != null
                        viewModel.saveCategory(null, name, icon, color, incomeFlag, budgetPeriod) { newId ->
                            if (shouldAutoSelectInTxEditor) {
                                pendingNewCategoryId = newId
                            }
                        }
                        quickCategoryIsIncome = null
                    }
                )
            }

            if (showCsvImportDialog || aiState.isParsingCsv || aiState.csvPreview != null) {
                CsvImportDialog(
                    title = if (aiState.isBankPreview) "Erste Buchungen prüfen" else "CSV importieren",
                    accounts = state.accounts.map { it.account },
                    categories = state.categories,
                    existingTransactions = state.allTransactions,
                    fixedItems = state.fixedIncomeItems + state.fixedExpenseItems,
                    preview = aiState.csvPreview,
                    aiState = aiState,
                    onPickCsvFile = { acc ->
                        csvTargetAccountId = acc.id
                        csvFilePickerLauncher.launch(arrayOf("*/*"))
                    },
                    onToggleItem = viewModel::toggleCsvPreviewItemSelected,
                    onSetAllSelected = viewModel::setAllCsvPreviewItemsSelected,
                    onUpdateItemCategory = viewModel::updateCsvPreviewItemCategory,
                    onUpdateItemDetails = viewModel::updateCsvPreviewItemDetails,
                    onSkipWebLookup = viewModel::cancelCsvWebLookup,
                    onCommitImport = { items, remRules ->
                        viewModel.commitCsvImport(items, remRules)
                        showCsvImportDialog = false
                    },
                    onDismiss = {
                        viewModel.clearCsvPreview()
                        showCsvImportDialog = false
                    }
                )
            }

            if (showReceiptScanDialog) {
                ReceiptScanDialog(
                    aiState = aiState,
                    onPickFromGallery = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onCaptureFromCamera = {
                        val hasCam = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.CAMERA
                        ) == PackageManager.PERMISSION_GRANTED
                        if (hasCam) {
                            launchCameraCapture()
                        } else {
                            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                        }
                    },
                    onDismiss = {
                        viewModel.clearScannedReceipt()
                        showReceiptScanDialog = false
                    }
                )
            }

            iouSplitTx?.let { targetTx ->
                val existingShares = state.iouShares.filter { it.expenseTransactionId == targetTx.id }
                IouSplitDialog(
                    transaction = targetTx,
                    existingShares = existingShares,
                    onSaveShares = { inputs ->
                        viewModel.saveIouSharesForExpense(targetTx, inputs)
                        iouSplitTx = null
                    },
                    onDismiss = { iouSplitTx = null }
                )
            }

            iouSettleItem?.let { targetItem ->
                val candidateIncomes = IouMatcher.eligibleRepaymentTransactions(
                    share = targetItem.share,
                    expenseTx = targetItem.expenseTx,
                    allTransactions = state.allTransactions,
                    allIouShares = state.iouShares
                )
                val hasCashAccount = CashDepositMatcher.findCashAccount(state.accounts.map { it.account }) != null
                IouSettleDialog(
                    openItem = targetItem,
                    candidateIncomes = candidateIncomes,
                    hasCashAccount = hasCashAccount,
                    onSettleDirect = { creditCash ->
                        viewModel.settleIouShareDirect(targetItem.share, creditCash)
                        iouSettleItem = null
                    },
                    onSettleWithIncome = { incTx ->
                        viewModel.settleIouShareWithTransaction(targetItem.share, incTx)
                        iouSettleItem = null
                    },
                    onDismiss = { iouSettleItem = null }
                )
            }
        }
    }
}

@Composable
private fun AppLockGateScreen(
    errorMessage: String?,
    onUnlockClick: () -> Unit
) {
    val ext = LocalFinanceColors.current
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("app_lock_screen"),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Image(
                painter = painterResource(R.drawable.ic_compass_logo),
                contentDescription = null,
                modifier = Modifier.size(64.dp)
            )
            Spacer(Modifier.height(10.dp))
            Icon(
                imageVector = Icons.Rounded.Lock,
                contentDescription = "Gesperrt",
                tint = ext.accentText,
                modifier = Modifier.size(28.dp)
            )
            Spacer(Modifier.height(16.dp))
            Text("FinTrack ist geschützt", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(6.dp))
            Text(
                "Entsperre deine lokalen Finanzdaten per Biometrie oder Geräte-PIN.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!errorMessage.isNullOrBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(errorMessage, style = MaterialTheme.typography.bodySmall, color = ext.negative)
            }
            Spacer(Modifier.height(24.dp))
            Button(onClick = onUnlockClick, modifier = Modifier.testTag("unlock_app_btn")) {
                Text("Entsperren")
            }
        }
    }
}

/** App re-locks if it was in the background longer than this (file picker / camera trips are shorter). */
private const val APP_RELOCK_GRACE_MILLIS = 60_000L

/** New for every app process; a saved unlock from an earlier process doesn't match it. */
private val APP_PROCESS_TOKEN: String = java.util.UUID.randomUUID().toString()

private tailrec fun android.content.Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Creates an empty cache file for a camera photo and returns its FileProvider content URI. */
private fun createReceiptCaptureUri(context: android.content.Context): Uri {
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

private fun decodeUriToBitmap(context: android.content.Context, uri: Uri): Bitmap? {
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

private fun readUriTextWithFallbackCharset(context: android.content.Context, uri: Uri): String? {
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

private fun readDocumentBytesAndMeta(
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

private fun writeTextToUri(context: android.content.Context, uri: Uri, content: String): Boolean {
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
