// Settings overlay: sub-route enum, SettingsScreen (top bar + sub-route switch) and the main settings list.
// Split-out parts in this package: SettingsAiCards.kt, SettingsPreferencesCard.kt (cards of the main list),
// SettingsRulesAndProfileSubscreens.kt, SettingsDataSubscreens.kt, SettingsErrorLogsSubscreen.kt and
// SettingsHelpSubscreen.kt (sub-screens); bank connection and categories live in their own screen files.

package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Rule
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Feedback
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.ai.AiBudgetSuggestion
import com.example.bank.LiveCaptureBanks
import com.example.bank.TradeRepublicNotificationService
import com.example.data.model.CategoryEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.UserLifeProfileEntity
import androidx.compose.ui.platform.LocalContext
import com.example.domain.CsvDuplicateDetection
import com.example.system.ErrorLogEntry
import com.example.ui.components.FinanceCard
import com.example.ui.components.KeyboardAwareBackHandler
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.ThemeMode
import com.example.viewmodel.AiAuxiliaryState
import com.example.viewmodel.BankUiState
import com.example.viewmodel.FinanzKompassUiState

enum class SettingsSubRoute {
    MAIN,
    BANK_CONNECTION,
    CATEGORIES,
    MERCHANT_RULES,
    HIDDEN_TRANSACTIONS,
    LIFE_PROFILE,
    BACKUP_EXPORT,
    ERROR_LOGS,
    DELETE_DATA,
    HELP_AND_PRIVACY
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: FinanzKompassUiState,
    aiState: AiAuxiliaryState,
    errorLogs: List<ErrorLogEntry> = emptyList(),
    initialSubRoute: SettingsSubRoute = SettingsSubRoute.MAIN,
    snackbarHostState: SnackbarHostState? = null,
    canUndo: Boolean = false,
    onUndo: () -> Unit = {},
    onBack: () -> Unit,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetBudgetAlertsEnabled: (Boolean) -> Unit,
    onSetBudgetThreshold: (Int) -> Unit,
    onSetTariffCheckEnabled: (Boolean) -> Unit,
    onSetContractDeadlineAlertsEnabled: (Boolean) -> Unit = {},
    onSetContractDeadlineLeadDays: (Int) -> Unit = {},
    onSetMonthStartDay: (Int) -> Unit,
    onSetAppLockEnabled: (Boolean) -> Unit,
    onSetHideWidgetAmountsWhenLocked: (Boolean) -> Unit = {},
    onSetSavingsGoalsEnabled: (Boolean) -> Unit,
    onSetGeminiApiKey: (String) -> Unit = {},
    onSetAutoMerchantLookupEnabled: (Boolean) -> Unit = {},
    onSetAiFeaturesEnabled: (Boolean) -> Unit = {},
    onSetAiWebSearchEnabled: (Boolean) -> Unit = {},
    onRestartOnboarding: () -> Unit = {},
    onSetLiveCaptureEnabled: (Boolean) -> Unit = {},
    onSetLiveCaptureBankAccount: (String, Long?) -> Unit = { _, _ -> },
    onSetTradeRepublicAccountId: (Long?) -> Unit = {},
    onSetTradeRepublicReferenceAccountId: (Long?) -> Unit = {},
    onLoadBudgetSuggestions: () -> Unit,
    onAdoptBudgetSuggestionEditable: (AiBudgetSuggestion) -> Unit,
    onRunInsuranceAndTariffCheck: () -> Unit,
    onCancelContractCheck: () -> Unit,
    onUploadContract: () -> Unit,
    onSaveCategory: (CategoryEntity?, String, String, String, Boolean, String) -> Unit = { _, _, _, _, _, _ -> },
    onDeleteCategoryAndReassign: (CategoryEntity, Long) -> Unit = { _, _ -> },
    onMoveCategoryOrder: (CategoryEntity, Int) -> Unit = { _, _ -> },
    onSortCategoriesByUsage: () -> Unit = {},
    onSaveMerchantRule: (MerchantRuleEntity?, String, String, Long, Boolean, Long?) -> Unit,
    onDeleteMerchantRule: (MerchantRuleEntity) -> Unit,
    onApplyMerchantRuleToExisting: (MerchantRuleEntity) -> Unit = {},
    onApplyAllMerchantRulesToExisting: () -> Unit = {},
    onSaveLifeProfile: (UserLifeProfileEntity) -> Unit,
    onExportCsv: () -> Unit,
    onExportJsonBackup: () -> Unit,
    onRestoreJsonBackup: () -> Unit,
    onCopyErrorLogs: () -> Unit = {},
    onRemoveErrorLog: (String) -> Unit = {},
    onClearErrorLogs: () -> Unit = {},
    onUnhideTransaction: (TransactionEntity) -> Unit = {},
    onRemoveDuplicateTransactions: () -> Unit = {},
    onDeleteTransactionsOnly: () -> Unit,
    onDeleteEverything: () -> Unit,
    onResetAppCompletely: () -> Unit = {},
    bankState: BankUiState = BankUiState(),
    bankActions: BankActions = BankActions()
) {
    var subRoute by rememberSaveable(initialSubRoute) { mutableStateOf(initialSubRoute) }
    val handleBack: () -> Unit = {
        if (subRoute != SettingsSubRoute.MAIN) {
            subRoute = SettingsSubRoute.MAIN
        } else {
            onBack()
        }
    }

    KeyboardAwareBackHandler(onClose = handleBack)

    val titleText = when (subRoute) {
        SettingsSubRoute.MAIN -> "Einstellungen"
        SettingsSubRoute.BANK_CONNECTION -> "Bankverbindung"
        SettingsSubRoute.CATEGORIES -> "Kategorien verwalten"
        SettingsSubRoute.MERCHANT_RULES -> "Händler-Regeln"
        SettingsSubRoute.HIDDEN_TRANSACTIONS -> "Versteckte Buchungen"
        SettingsSubRoute.LIFE_PROFILE -> "Lebenssituation"
        SettingsSubRoute.BACKUP_EXPORT -> "Backup & Export"
        SettingsSubRoute.ERROR_LOGS -> "Fehler-Protokoll"
        SettingsSubRoute.DELETE_DATA -> "Daten löschen"
        SettingsSubRoute.HELP_AND_PRIVACY -> "Hilfe & Datenschutz"
    }

    Scaffold(
        snackbarHost = {
            snackbarHostState?.let { SnackbarHost(it) }
        },
        topBar = {
            TopAppBar(
                title = { Text(titleText, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = handleBack, modifier = Modifier.testTag("settings_back_btn")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Zurück")
                    }
                },
                actions = {
                    if (canUndo) {
                        IconButton(
                            onClick = onUndo,
                            modifier = Modifier.testTag("settings_undo_btn")
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Rückgängig")
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        when (subRoute) {
            SettingsSubRoute.MAIN -> SettingsMainContent(
                modifier = Modifier.padding(innerPadding),
                state = state,
                aiState = aiState,
                bankState = bankState,
                errorLogCount = errorLogs.size,
                onNavigateSub = { subRoute = it },
                onSetThemeMode = onSetThemeMode,
                onSetBudgetAlertsEnabled = onSetBudgetAlertsEnabled,
                onSetBudgetThreshold = onSetBudgetThreshold,
                onSetTariffCheckEnabled = onSetTariffCheckEnabled,
                onSetContractDeadlineAlertsEnabled = onSetContractDeadlineAlertsEnabled,
                onSetContractDeadlineLeadDays = onSetContractDeadlineLeadDays,
                onSetMonthStartDay = onSetMonthStartDay,
                onSetAppLockEnabled = onSetAppLockEnabled,
                onSetHideWidgetAmountsWhenLocked = onSetHideWidgetAmountsWhenLocked,
                onSetSavingsGoalsEnabled = onSetSavingsGoalsEnabled,
                onSetGeminiApiKey = onSetGeminiApiKey,
                onSetAutoMerchantLookupEnabled = onSetAutoMerchantLookupEnabled,
                onSetAiFeaturesEnabled = onSetAiFeaturesEnabled,
                onSetAiWebSearchEnabled = onSetAiWebSearchEnabled,
                onLoadBudgetSuggestions = onLoadBudgetSuggestions,
                onAdoptBudgetSuggestionEditable = onAdoptBudgetSuggestionEditable,
                onRunInsuranceAndTariffCheck = onRunInsuranceAndTariffCheck,
                onCancelContractCheck = onCancelContractCheck,
                onUploadContract = onUploadContract
            )

            SettingsSubRoute.BANK_CONNECTION -> BankConnectionSubscreen(
                modifier = Modifier.padding(innerPadding),
                bankState = bankState,
                accounts = state.accounts.map { it.account },
                settings = state.settings,
                onSetLiveEnabled = onSetLiveCaptureEnabled,
                onSetLiveBankAccount = onSetLiveCaptureBankAccount,
                onSetTrAccountId = onSetTradeRepublicAccountId,
                onSetTrReferenceAccountId = onSetTradeRepublicReferenceAccountId,
                actions = bankActions
            )

            SettingsSubRoute.CATEGORIES -> CategoriesSubscreen(
                modifier = Modifier.padding(innerPadding),
                state = state,
                onSaveCategory = onSaveCategory,
                onDeleteCategoryAndReassign = onDeleteCategoryAndReassign,
                onMoveCategoryOrder = onMoveCategoryOrder,
                onSortCategoriesByUsage = onSortCategoriesByUsage
            )

            SettingsSubRoute.MERCHANT_RULES -> MerchantRulesSubscreen(
                modifier = Modifier.padding(innerPadding),
                rules = state.merchantRules,
                categories = state.categories,
                fixedItems = state.fixedIncomeItems + state.fixedExpenseItems,
                onSaveRule = onSaveMerchantRule,
                onDeleteRule = onDeleteMerchantRule,
                onApplyRule = onApplyMerchantRuleToExisting,
                onApplyAllRules = onApplyAllMerchantRulesToExisting
            )

            SettingsSubRoute.HIDDEN_TRANSACTIONS -> HiddenTransactionsSubscreen(
                modifier = Modifier.padding(innerPadding),
                state = state,
                onUnhideTransaction = onUnhideTransaction
            )

            SettingsSubRoute.LIFE_PROFILE -> LifeProfileSubscreen(
                modifier = Modifier.padding(innerPadding),
                profile = state.lifeProfile,
                onSave = {
                    onSaveLifeProfile(it)
                    subRoute = SettingsSubRoute.MAIN
                }
            )

            SettingsSubRoute.BACKUP_EXPORT -> BackupExportSubscreen(
                modifier = Modifier.padding(innerPadding),
                transactionCount = state.allTransactions.size,
                onExportCsv = onExportCsv,
                onExportJsonBackup = onExportJsonBackup,
                onRestoreJsonBackup = onRestoreJsonBackup
            )

            SettingsSubRoute.ERROR_LOGS -> ErrorLogsSubscreen(
                modifier = Modifier.padding(innerPadding),
                errorLogs = errorLogs,
                onCopyAll = onCopyErrorLogs,
                onRemoveEntry = onRemoveErrorLog,
                onClearAll = onClearErrorLogs
            )

            SettingsSubRoute.DELETE_DATA -> {
                val allStoredTransactions = remember(state.allTransactions, state.hiddenTransactions) {
                    state.allTransactions + state.hiddenTransactions
                }
                val duplicateCount = remember(allStoredTransactions) {
                    CsvDuplicateDetection.findDuplicateTransactionsToRemove(allStoredTransactions).size
                }
                DeleteDataSubscreen(
                    modifier = Modifier.padding(innerPadding),
                    transactionCount = allStoredTransactions.size,
                    duplicateCount = duplicateCount,
                    onRemoveDuplicateTransactions = onRemoveDuplicateTransactions,
                    onDeleteTransactionsOnly = onDeleteTransactionsOnly,
                    onDeleteEverything = onDeleteEverything,
                    onResetAppCompletely = onResetAppCompletely
                )
            }

            SettingsSubRoute.HELP_AND_PRIVACY -> HelpAndPrivacySubscreen(
                modifier = Modifier.padding(innerPadding),
                onRestartOnboarding = onRestartOnboarding
            )
        }
    }
}

@Composable
private fun SettingsMainContent(
    modifier: Modifier,
    state: FinanzKompassUiState,
    aiState: AiAuxiliaryState,
    bankState: BankUiState,
    errorLogCount: Int,
    onNavigateSub: (SettingsSubRoute) -> Unit,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetBudgetAlertsEnabled: (Boolean) -> Unit,
    onSetBudgetThreshold: (Int) -> Unit,
    onSetTariffCheckEnabled: (Boolean) -> Unit,
    onSetContractDeadlineAlertsEnabled: (Boolean) -> Unit = {},
    onSetContractDeadlineLeadDays: (Int) -> Unit = {},
    onSetMonthStartDay: (Int) -> Unit,
    onSetAppLockEnabled: (Boolean) -> Unit,
    onSetHideWidgetAmountsWhenLocked: (Boolean) -> Unit = {},
    onSetSavingsGoalsEnabled: (Boolean) -> Unit,
    onSetGeminiApiKey: (String) -> Unit,
    onSetAutoMerchantLookupEnabled: (Boolean) -> Unit,
    onSetAiFeaturesEnabled: (Boolean) -> Unit = {},
    onSetAiWebSearchEnabled: (Boolean) -> Unit = {},
    onLoadBudgetSuggestions: () -> Unit,
    onAdoptBudgetSuggestionEditable: (AiBudgetSuggestion) -> Unit,
    onRunInsuranceAndTariffCheck: () -> Unit,
    onCancelContractCheck: () -> Unit,
    onUploadContract: () -> Unit
) {
    val ext = LocalFinanceColors.current
    val settings = state.settings
    val aiOn = settings.aiFeaturesEnabled
    // Switching the background tariff check on sends contracts and the life profile to Google: explain it first
    var confirmTariffCheck by remember { mutableStateOf(false) }
    if (confirmTariffCheck) {
        AlertDialog(
            onDismissRequest = { confirmTariffCheck = false },
            title = { Text("Monatlichen Tarif-Check einschalten?") },
            text = {
                Text(
                    "Einmal im Monat schickt FinTrack im Hintergrund deine Verträge (Anbieter, Beträge, Tarifdetails, Vertragsauszug) " +
                        "und dein Lebenssituations-Profil an Google Gemini und meldet günstigere Tarife. " +
                        "Ausschalten kannst du das hier jederzeit."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmTariffCheck = false
                        onSetTariffCheckEnabled(true)
                    },
                    modifier = Modifier.testTag("confirm_tariff_check_btn")
                ) { Text("Einschalten") }
            },
            dismissButton = {
                TextButton(onClick = { confirmTariffCheck = false }) { Text("Abbrechen") }
            }
        )
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("settings_main_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Collapsible Budget & Saving Suggestions (editable before saving!) – AI only
        if (aiOn) item {
            BudgetSuggestionsCard(
                aiState = aiState,
                onLoadBudgetSuggestions = onLoadBudgetSuggestions,
                onAdoptBudgetSuggestionEditable = onAdoptBudgetSuggestionEditable
            )
        }

        // 2. Hidden behind 1 click: Categories, Merchant Rules (with Search) & Life Profile
        item {
            val navContext = LocalContext.current
            val liveActive = settings.liveCaptureEnabled &&
                TradeRepublicNotificationService.isNotificationAccessGranted(navContext)
            val liveBankNames = if (!liveActive) emptyList() else LiveCaptureBanks.ALL.filter { bank ->
                if (bank.id == LiveCaptureBanks.TRADE_REPUBLIC_ID) {
                    TradeRepublicNotificationService.resolveTargetAccount(bank, settings, state.accounts.map { it.account }) != null
                } else {
                    bank.id in settings.liveCaptureBankAccounts
                }
            }.map { it.displayName }
            val bankNames = buildList {
                if (liveBankNames.isNotEmpty()) add("Live: " + liveBankNames.joinToString())
                if (bankState.isConfigured) addAll(bankState.connections.map { it.bankName })
            }
            FinanceCard(contentPadding = PaddingValues(vertical = 4.dp)) {
                SettingsNavRow(
                    icon = Icons.Rounded.AccountBalance,
                    title = "Bankverbindung & Live-Übertragung",
                    subtitle = when {
                        bankNames.isNotEmpty() -> bankNames.joinToString()
                        !bankState.isConfigured -> "Live-Erfassung per Benachrichtigung & automatischer Bankabruf"
                        else -> "Noch keine Bank verbunden"
                    },
                    testTag = "settings_open_bank_connection",
                    onClick = { onNavigateSub(SettingsSubRoute.BANK_CONNECTION) }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                SettingsNavRow(
                    icon = Icons.Rounded.Category,
                    title = "Kategorien verwalten",
                    subtitle = "${state.categories.size} Ausgabe- & Einnahme-Kategorien bearbeiten oder löschen",
                    testTag = "settings_open_categories",
                    onClick = { onNavigateSub(SettingsSubRoute.CATEGORIES) }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                SettingsNavRow(
                    icon = Icons.AutoMirrored.Rounded.Rule,
                    title = "Händler-Regeln verwalten",
                    subtitle = "${state.merchantRules.size} gelernte Anbieter- & Schlüsselwort-Regeln",
                    testTag = "settings_open_rules",
                    onClick = { onNavigateSub(SettingsSubRoute.MERCHANT_RULES) }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                SettingsNavRow(
                    icon = Icons.Rounded.VisibilityOff,
                    title = "Versteckte Buchungen",
                    subtitle = if (state.hiddenTransactions.isEmpty()) {
                        "Keine versteckten Buchungen"
                    } else {
                        "${state.hiddenTransactions.size} versteckte Buchung(en) – nicht im Saldo enthalten"
                    },
                    testTag = "settings_open_hidden_transactions",
                    onClick = { onNavigateSub(SettingsSubRoute.HIDDEN_TRANSACTIONS) }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                SettingsNavRow(
                    icon = Icons.Rounded.Person,
                    title = "Lebenssituations-Profil",
                    subtitle = "Für personalisierte Versicherungs- & Tarifprüfungen",
                    testTag = "settings_open_life_profile",
                    onClick = { onNavigateSub(SettingsSubRoute.LIFE_PROFILE) }
                )
            }
        }

        // 3. Insurance & Tariff Check with Last Updated Timestamp! – AI only
        if (aiOn) item {
            InsuranceTariffCheckCard(
                settings = settings,
                aiState = aiState,
                onRequestEnableTariffCheck = { confirmTariffCheck = true },
                onSetTariffCheckEnabled = onSetTariffCheckEnabled,
                onRunInsuranceAndTariffCheck = onRunInsuranceAndTariffCheck,
                onCancelContractCheck = onCancelContractCheck,
                onUploadContract = onUploadContract
            )
        }

        // 3b. Direct Gemini API Key
        item {
            GeminiApiKeyCard(
                settings = settings,
                onSetAiFeaturesEnabled = onSetAiFeaturesEnabled,
                onSetGeminiApiKey = onSetGeminiApiKey,
                onSetAiWebSearchEnabled = onSetAiWebSearchEnabled,
                onSetAutoMerchantLookupEnabled = onSetAutoMerchantLookupEnabled
            )
        }

        // 4. Notifications, Appearance & Optional Feature Toggles (Option A & Option B!)
        item {
            SettingsPreferencesCard(
                settings = settings,
                onSetThemeMode = onSetThemeMode,
                onSetBudgetAlertsEnabled = onSetBudgetAlertsEnabled,
                onSetBudgetThreshold = onSetBudgetThreshold,
                onSetContractDeadlineAlertsEnabled = onSetContractDeadlineAlertsEnabled,
                onSetContractDeadlineLeadDays = onSetContractDeadlineLeadDays,
                onSetMonthStartDay = onSetMonthStartDay,
                onSetAppLockEnabled = onSetAppLockEnabled,
                onSetHideWidgetAmountsWhenLocked = onSetHideWidgetAmountsWhenLocked,
                onSetSavingsGoalsEnabled = onSetSavingsGoalsEnabled
            )
        }

        // 5. SEPARATE Click #1 (Backup & Export), Error Log, and SEPARATE Click #2 (Delete Data)
        item {
            FinanceCard(contentPadding = PaddingValues(vertical = 4.dp)) {
                SettingsNavRow(
                    icon = Icons.Rounded.Backup,
                    title = "Backup & Export",
                    subtitle = "CSV-Export & lokales JSON-Komplettbackup",
                    testTag = "settings_open_backup",
                    onClick = { onNavigateSub(SettingsSubRoute.BACKUP_EXPORT) }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                SettingsNavRow(
                    icon = Icons.Rounded.BugReport,
                    title = "Fehler-Protokoll (Logs)",
                    subtitle = if (errorLogCount > 0) {
                        "$errorLogCount Einträge gespeichert – kopieren oder bereinigen"
                    } else {
                        "Keine Fehler protokolliert"
                    },
                    iconTint = if (errorLogCount > 0) ext.warning else ext.accentText,
                    testTag = "settings_open_error_logs",
                    onClick = { onNavigateSub(SettingsSubRoute.ERROR_LOGS) }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                val reportContext = LocalContext.current
                SettingsNavRow(
                    icon = Icons.Rounded.Feedback,
                    title = "Fehler melden",
                    subtitle = "Problem auf GitHub beschreiben – öffnet den Browser",
                    testTag = "settings_report_bug",
                    onClick = {
                        runCatching {
                            reportContext.startActivity(Intent(Intent.ACTION_VIEW, bugReportUri()))
                        }.onFailure {
                            Toast.makeText(reportContext, "Kein Browser gefunden: $BUG_REPORT_URL", Toast.LENGTH_LONG).show()
                        }
                    }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                SettingsNavRow(
                    icon = Icons.Rounded.Info,
                    title = "Hilfe, Anleitung & Datenschutz",
                    subtitle = "Alle Tabs erklärt, Bank & Live-Erfassung, KI, Backup & Datenschutz",
                    testTag = "settings_open_help_privacy",
                    onClick = { onNavigateSub(SettingsSubRoute.HELP_AND_PRIVACY) }
                )
            }
        }

        item {
            val allStoredTransactions = remember(state.allTransactions, state.hiddenTransactions) {
                state.allTransactions + state.hiddenTransactions
            }
            val duplicateCount = remember(allStoredTransactions) {
                CsvDuplicateDetection.findDuplicateTransactionsToRemove(allStoredTransactions).size
            }
            FinanceCard(contentPadding = PaddingValues(vertical = 4.dp)) {
                SettingsNavRow(
                    icon = Icons.Rounded.DeleteForever,
                    title = "Daten bereinigen & löschen",
                    subtitle = if (duplicateCount > 0) {
                        "$duplicateCount doppelte Buchung(en) gefunden · oder Daten zurücksetzen"
                    } else {
                        "Duplikate prüfen, Buchungen entfernen oder App zurücksetzen"
                    },
                    iconTint = if (duplicateCount > 0) ext.warning else ext.negative,
                    testTag = "settings_open_delete",
                    onClick = { onNavigateSub(SettingsSubRoute.DELETE_DATA) }
                )
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

private const val BUG_REPORT_URL = "https://github.com/ThePluffy/fintrack-app/issues/new"

/** New-issue link with the template text and the technical facts a report needs; it holds no user data. */
private fun bugReportUri(): Uri {
    val body = """
        **Was ist passiert?**


        **Was hast du erwartet?**


        **Schritte zum Nachstellen**
        1.

        ---
        App-Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})
        Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})
        Gerät: ${Build.MANUFACTURER} ${Build.MODEL}
    """.trimIndent()
    return Uri.parse(BUG_REPORT_URL).buildUpon()
        .appendQueryParameter("labels", "bug")
        .appendQueryParameter("body", body)
        .build()
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    testTag: String,
    iconTint: androidx.compose.ui.graphics.Color? = null,
    onClick: () -> Unit
) {
    val ext = LocalFinanceColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint ?: ext.accentText,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(
            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
