// Full-screen states shown instead of the main tabs: the app lock gate, the onboarding wizard and the
// settings overlay, each wired to the ViewModel. Used by FinanzKompassApp.kt.

package com.example.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ai.AiBudgetSuggestion
import com.example.data.model.BillingInterval
import com.example.bank.SyncTrigger
import com.example.domain.CashDepositMatcher
import com.example.domain.DateUtils
import com.example.ui.screens.OnboardingAiChoices
import com.example.ui.screens.OnboardingScreen
import com.example.ui.screens.defaultAccountStyle
import com.example.ui.screens.BankActions
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SettingsSubRoute
import com.example.ui.theme.LocalFinanceColors
import com.example.viewmodel.FinanzKompassViewModel
import com.example.system.ErrorLogEntry
import com.example.viewmodel.AiAuxiliaryState
import com.example.viewmodel.BankUiState
import com.example.viewmodel.FinanzKompassUiState

@Composable
internal fun AppLockGateScreen(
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

/** First-start setup wizard wired to the ViewModel; [onFinish] closes it (optionally opening a settings page). */
@Composable
internal fun AppOnboarding(
    state: FinanzKompassUiState,
    viewModel: FinanzKompassViewModel,
    onFinish: (openSettings: SettingsSubRoute?) -> Unit
) {
    OnboardingScreen(
        accounts = state.accounts,
        categories = state.categories,
        onAddAccount = { name, accountType, balanceCents ->
            val (iconKey, colorHex) = defaultAccountStyle(accountType)
            viewModel.addOnboardingAccount(name, accountType, balanceCents, iconKey, colorHex)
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
                accountId = CashDepositMatcher.firstNonCashAccount(state.accounts.map { it.account })?.id,
                isContract = false,
                providerName = "",
                cancellationNoticeDays = 0,
                contractEndDate = "",
                startYearMonthInput = DateUtils.currentYearMonth()
            )
        },
        onFinish = onFinish
    )
}

/**
 * The Settings overlay wired to the ViewModel. Navigation state, the notification permission and the
 * document pickers stay in FinanzKompassApp and come in as callbacks.
 */
@Composable
internal fun AppSettingsOverlay(
    viewModel: FinanzKompassViewModel,
    state: FinanzKompassUiState,
    aiState: AiAuxiliaryState,
    errorLogs: List<ErrorLogEntry>,
    bankState: BankUiState,
    initialSubRoute: SettingsSubRoute,
    snackbarHostState: SnackbarHostState,
    onClose: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onAppLockTurnedOn: () -> Unit,
    onRestartOnboarding: () -> Unit,
    onAdoptBudgetSuggestionEditable: (AiBudgetSuggestion) -> Unit,
    onUploadContract: () -> Unit,
    onExportCsv: () -> Unit,
    onExportJsonBackup: () -> Unit,
    onRestoreJsonBackup: () -> Unit,
    onResetAppCompletely: () -> Unit
) {
    val context = LocalContext.current
    SettingsScreen(
        state = state,
        aiState = aiState,
        errorLogs = errorLogs,
        initialSubRoute = initialSubRoute,
        snackbarHostState = snackbarHostState,
        canUndo = state.canUndo,
        onUndo = viewModel::undoLastAction,
        canRedo = state.canRedo,
        onRedo = viewModel::redoLastAction,
        onBack = onClose,
        onSetThemeMode = viewModel::setThemeMode,
        onSetBudgetAlertsEnabled = { enabled ->
            viewModel.setBudgetAlertsEnabled(enabled)
            if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                onRequestNotificationPermission()
            }
        },
        onSetBudgetThreshold = viewModel::setBudgetAlertThreshold,
        onSetTariffCheckEnabled = viewModel::setTariffCheckEnabled,
        onSetContractDeadlineAlertsEnabled = { enabled ->
            viewModel.setContractDeadlineAlertsEnabled(enabled)
            if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                onRequestNotificationPermission()
            }
        },
        onSetContractDeadlineLeadDays = viewModel::setContractDeadlineLeadDays,
        onSetMonthStartDay = viewModel::setFinancialMonthStartDay,
        onSetAppLockEnabled = { enabled ->
            viewModel.setAppLockEnabled(enabled)
            if (enabled) onAppLockTurnedOn()
        },
        onSetHideWidgetAmountsWhenLocked = viewModel::setHideWidgetAmountsWhenLocked,
        onSetSavingsGoalsEnabled = viewModel::setSavingsGoalsEnabled,
        onSetGeminiApiKey = viewModel::setGeminiApiKey,
        onSetAutoMerchantLookupEnabled = viewModel::setAutoMerchantLookupEnabled,
        onSetAiFeaturesEnabled = { viewModel.setAiFeaturesEnabled(it) },
        onSetAiWebSearchEnabled = { viewModel.setAiWebSearchEnabled(it) },
        onRestartOnboarding = onRestartOnboarding,
        onSetLiveCaptureEnabled = viewModel::setLiveCaptureEnabled,
        onSetLiveCaptureBankAccount = viewModel::setLiveCaptureBankAccount,
        onSetTradeRepublicAccountId = viewModel::setTradeRepublicAccountId,
        onSetTradeRepublicReferenceAccountId = viewModel::setTradeRepublicReferenceAccountId,
        onLoadBudgetSuggestions = viewModel::loadBudgetSuggestions,
        onAdoptBudgetSuggestionEditable = onAdoptBudgetSuggestionEditable,
        onRunInsuranceAndTariffCheck = viewModel::runContractAndInsuranceCheck,
        onCancelContractCheck = viewModel::cancelContractCheck,
        onUploadContract = onUploadContract,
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
        onExportCsv = onExportCsv,
        onExportJsonBackup = onExportJsonBackup,
        onRestoreJsonBackup = onRestoreJsonBackup,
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
        onResetAppCompletely = onResetAppCompletely,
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
