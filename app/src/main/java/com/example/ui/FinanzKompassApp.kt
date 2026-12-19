// App root: FinanzKompassApp holds the app-wide UI state, activity launchers and effects (app lock, quick
// launch, snackbars) and switches between lock gate, onboarding, overlays and the main tabs.
// Split-out parts in this package: AppNavigation.kt (tabs, top bar, nav bar / rail), AppOverlayScreens.kt
// (lock gate, onboarding and settings wiring), AppDialogs.kt (modal dialogs) and AppFileHelpers.kt.

package com.example.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.ContextWrapper
import android.os.SystemClock
import android.view.WindowManager
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import com.example.ai.AiBudgetSuggestion
import com.example.ai.ScannedReceiptResult
import com.example.data.model.AccountEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.FixedItemEntity
import com.example.data.model.InsuranceCheckEntity
import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TransactionEntity
import com.example.bank.SyncTrigger
import com.example.domain.DateUtils
import com.example.domain.OpenIouItem
import com.example.system.AppErrorLogger
import com.example.system.BiometricLockHelper
import com.example.system.FinanzKompassWidgetProvider
import com.example.ui.components.KeyboardAwareBackHandler
import com.example.ui.screens.BudgetsScreen
import com.example.ui.screens.FixedCostsScreen
import com.example.ui.screens.AnnualExpensesScreen
import com.example.ui.screens.LentMoneyScreen
import com.example.ui.screens.ForecastScreen
import com.example.ui.screens.OverviewScreen
import com.example.ui.screens.shouldStartOnboarding
import com.example.ui.screens.PlannerScenarioActions
import com.example.ui.screens.PlannerScreen
import com.example.ui.screens.SettingsSubRoute
import com.example.ui.screens.TransactionsScreen
import com.example.ui.screens.TxSortMode
import com.example.ui.screens.TxTopBarActions
import com.example.ui.screens.latestBookingOfFixedItem
import com.example.ui.sheets.BalanceTakeoverDialog
import com.example.ui.sheets.QuickCategoryDialog
import com.example.ui.sheets.ReceiptScanDialog
import com.example.ui.theme.FinanzKompassTheme
import com.example.viewmodel.FinanzKompassViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ActiveOverlayScreen {
    NONE, SETTINGS, PLANNER, LENT_MONEY, ANNUAL_EXPENSES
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
    val plannerScenarios by viewModel.plannerScenarios.collectAsStateWithLifecycle()
    val plannerActiveScenarioId by viewModel.plannerActiveScenarioId.collectAsStateWithLifecycle()
    val plannerCompareScenario by viewModel.plannerCompareScenario.collectAsStateWithLifecycle()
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
            viewModel.emitMessage("Kamera startet nicht. Bitte Galerie-Foto wählen.")
        } else {
            pendingCameraUri = captureUri.toString()
            runCatching { cameraLauncher.launch(captureUri) }.onFailure {
                pendingCameraUri = null
                viewModel.emitMessage("Keine Kamera-App gefunden. Bitte Galerie-Foto wählen.")
            }
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchCameraCapture()
        } else {
            viewModel.emitMessage("Kamera nicht erlaubt. Bitte Galerie-Foto wählen.")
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

    // Survives the file picker: the activity may be recreated meanwhile
    var contractUploadTargetId by rememberSaveable { mutableStateOf<Long?>(null) }
    val contractUploadLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val payload = withContext(Dispatchers.IO) { readDocumentBytesAndMeta(context, uri) }
                if (payload != null) {
                    // Wait until Activity returns to foreground so Android Data Saver doesn't block DNS/network
                    activityLifecycleOwner.lifecycle.withResumed { }
                    viewModel.analyzeUploadedContract(
                        payload.first, payload.second, payload.third, contractUploadTargetId
                    )
                } else {
                    AppErrorLogger.logError("Vertrags-Upload", "Vertragsdatei konnte nicht gelesen werden")
                    viewModel.emitMessage("Vertragsdatei konnte nicht gelesen werden.")
                }
            }
        }
    }

    val launchContractUploadFor: (Long?) -> Unit = { fixedItemId ->
        contractUploadTargetId = fixedItemId
        contractUploadLauncher.launch(arrayOf("application/pdf", "image/*"))
    }
    val launchContractUpload: () -> Unit = { launchContractUploadFor(null) }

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
                lockError = "Keine Bildschirmsperre eingerichtet. Tippe auf „Entsperren“."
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
            AppOnboarding(
                state = state,
                viewModel = viewModel,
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
                        scenarios = plannerScenarios,
                        activeScenarioId = plannerActiveScenarioId,
                        compareScenario = plannerCompareScenario,
                        scenarioActions = PlannerScenarioActions(
                            onSaveNew = viewModel::savePlannerScenario,
                            onSaveActive = viewModel::saveActivePlannerScenario,
                            onLoad = viewModel::loadPlannerScenario,
                            onRename = viewModel::renamePlannerScenario,
                            onDelete = viewModel::deletePlannerScenario,
                            onCompare = viewModel::setPlannerCompareScenario
                        ),
                        onBack = { overlayScreen = ActiveOverlayScreen.NONE }
                    )
                }

                ActiveOverlayScreen.LENT_MONEY -> {
                    LentMoneyScreen(
                        openItems = state.openIouItems,
                        iouShares = state.iouShares,
                        allTransactions = state.allTransactions,
                        snackbarHostState = snackbarHostState,
                        onPaidBack = { iouSettleItem = it },
                        onOpenBooking = { tx ->
                            viewModel.selectYearMonth(tx.yearMonth)
                            requestedTxHighlightId = tx.id
                            selectedTab = 3
                            overlayScreen = ActiveOverlayScreen.NONE
                        },
                        onBack = { overlayScreen = ActiveOverlayScreen.NONE }
                    )
                }

                ActiveOverlayScreen.ANNUAL_EXPENSES -> {
                    AnnualExpensesScreen(
                        year = DateUtils.yearOf(state.selectedYearMonth),
                        expenses = state.annualExpenses,
                        categories = state.categories,
                        snackbarHostState = snackbarHostState,
                        onOpenBooking = { tx -> editingTransactionId = tx.id },
                        onBack = { overlayScreen = ActiveOverlayScreen.NONE }
                    )
                }

                ActiveOverlayScreen.SETTINGS -> {
                    AppSettingsOverlay(
                        viewModel = viewModel,
                        state = state,
                        aiState = aiState,
                        errorLogs = errorLogs,
                        bankState = bankState,
                        initialSubRoute = settingsInitialSubRoute,
                        snackbarHostState = snackbarHostState,
                        onClose = {
                            settingsInitialSubRoute = SettingsSubRoute.MAIN
                            overlayScreen = ActiveOverlayScreen.NONE
                        },
                        onRequestNotificationPermission = {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        },
                        onAppLockTurnedOn = { isAppUnlocked = true },
                        onRestartOnboarding = {
                            settingsInitialSubRoute = SettingsSubRoute.MAIN
                            overlayScreen = ActiveOverlayScreen.NONE
                            onboardingActive = true
                        },
                        onAdoptBudgetSuggestionEditable = { sug ->
                            // Opens pre-filled editable Budget Dialog BEFORE saving!
                            suggestionForBudgetDialog = sug
                        },
                        onUploadContract = launchContractUpload,
                        onExportCsv = { exportCsvLauncher.launch("FinTrack_Buchungen.csv") },
                        onExportJsonBackup = { exportJsonLauncher.launch("FinTrack_Backup.json") },
                        onRestoreJsonBackup = { restoreJsonLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                        onResetAppCompletely = {
                            viewModel.resetAppCompletely()
                            settingsInitialSubRoute = SettingsSubRoute.MAIN
                            overlayScreen = ActiveOverlayScreen.NONE
                        }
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
                                AppTopBar(
                                    title = activeTabObj.title,
                                    selectedTab = selectedTab,
                                    txTopBarActions = txTopBarActions,
                                    lastTxTopBarActions = lastTxTopBarActions,
                                    canUndo = state.canUndo,
                                    onUndo = { viewModel.undoLastAction() },
                                    onOpenSettings = {
                                        settingsInitialSubRoute = SettingsSubRoute.MAIN
                                        overlayScreen = ActiveOverlayScreen.SETTINGS
                                    }
                                )
                            },
                            bottomBar = {
                                if (!useRail) {
                                    AppNavigationBar(selectedTab = selectedTab, onSelectTab = { selectedTab = it })
                                }
                            }
                        ) { innerPadding ->
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                            ) {
                                if (useRail) {
                                    AppNavigationRail(selectedTab = selectedTab, onSelectTab = { selectedTab = it })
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
                                            onOpenLentMoney = { overlayScreen = ActiveOverlayScreen.LENT_MONEY },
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
                                            onOpenAnnualExpenses = { overlayScreen = ActiveOverlayScreen.ANNUAL_EXPENSES },
                                            onAddSavingsGoal = { showNewSavingsGoalDialog = true },
                                            onEditSavingsGoal = { goal -> editingSavingsGoal = goal },
                                            onSetCarryDeficit = viewModel::setCarryDeficit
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
                TransactionEditorHost(
                    state = state,
                    aiState = aiState,
                    viewModel = viewModel,
                    editingTransaction = editingTransaction,
                    receiptPrefill = receiptPrefillForEditor,
                    refundPrefillTx = refundPrefillTx,
                    newlyCreatedCategoryId = pendingNewCategoryId,
                    onCreateRefundFor = { expense ->
                        viewModel.clearMerchantAiSuggestion()
                        editingTransactionId = null
                        receiptPrefillForEditor = null
                        refundPrefillTxId = expense.id
                        showNewTransactionDialog = true
                    },
                    onOpenQuickAddCategory = { isInc -> quickCategoryIsIncome = isInc },
                    onConsumeNewlyCreatedCategory = { pendingNewCategoryId = null },
                    onClose = {
                        showNewTransactionDialog = false
                        editingTransactionId = null
                        receiptPrefillForEditor = null
                        refundPrefillTxId = null
                        pendingNewCategoryId = null
                    },
                    onRemoved = {
                        editingTransactionId = null
                        showNewTransactionDialog = false
                        pendingNewCategoryId = null
                    }
                )
            }

            BudgetDialogs(
                state = state,
                viewModel = viewModel,
                suggestionForBudgetDialog = suggestionForBudgetDialog,
                editingBudget = editingBudget,
                newBudgetPeriod = newBudgetPeriod,
                showAllocateFreeYearDialog = showAllocateFreeYearDialog,
                showMonthEndSavingsDialog = showMonthEndSavingsDialog,
                onClearSuggestion = { suggestionForBudgetDialog = null },
                onClearEditingBudget = { editingBudget = null },
                onClearNewBudgetPeriod = { newBudgetPeriod = null },
                onCloseAllocateFreeYear = { showAllocateFreeYearDialog = false },
                onCloseMonthEndSavings = { showMonthEndSavingsDialog = false }
            )

            FixedItemDialogHost(
                state = state,
                aiState = aiState,
                viewModel = viewModel,
                editingFixedItem = editingFixedItem,
                newFixedItemType = newFixedItemType,
                onReadContract = { item ->
                    editingFixedItem = null
                    launchContractUploadFor(item.id)
                },
                onClearEditingFixedItem = { editingFixedItem = null },
                onClearNewFixedItemType = { newFixedItemType = null }
            )

            AccountDialogHost(
                state = state,
                viewModel = viewModel,
                editingAccount = editingAccount,
                showNewAccountDialog = showNewAccountDialog,
                onClearEditingAccount = { editingAccount = null },
                onCloseNewAccount = { showNewAccountDialog = false }
            )

            SavingsGoalDialogHost(
                viewModel = viewModel,
                editingSavingsGoal = editingSavingsGoal,
                showNewSavingsGoalDialog = showNewSavingsGoalDialog,
                onClearEditingSavingsGoal = { editingSavingsGoal = null },
                onCloseNewSavingsGoal = { showNewSavingsGoalDialog = false }
            )

            InsuranceAdoptDialogHost(
                state = state,
                viewModel = viewModel,
                insuranceForAdoptDialog = insuranceForAdoptDialog,
                onClose = { insuranceForAdoptDialog = null }
            )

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

            CsvImportDialogHost(
                state = state,
                aiState = aiState,
                viewModel = viewModel,
                showCsvImportDialog = showCsvImportDialog,
                onPickCsvFile = { acc ->
                    csvTargetAccountId = acc.id
                    csvFilePickerLauncher.launch(arrayOf("*/*"))
                },
                onClose = { showCsvImportDialog = false }
            )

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

            IouDialogs(
                state = state,
                viewModel = viewModel,
                iouSplitTx = iouSplitTx,
                iouSettleItem = iouSettleItem,
                onCloseIouSplit = { iouSplitTx = null },
                onCloseIouSettle = { iouSettleItem = null }
            )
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
