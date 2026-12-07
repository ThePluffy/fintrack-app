package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Rule
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Savings
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.ai.AiBudgetSuggestion
import com.example.bank.LiveCaptureBanks
import com.example.bank.TradeRepublicNotificationService
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.UserLifeProfileEntity
import com.example.domain.CsvBankImporter
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import androidx.compose.ui.platform.LocalContext
import com.example.system.BiometricLockHelper
import com.example.system.ErrorLogEntry
import com.example.ui.components.CategoryIconBadge
import com.example.ui.components.ExpandableSectionCard
import com.example.ui.components.FinanceCard
import com.example.ui.components.KeyboardAwareBackHandler
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.MoneyAmountStyle
import com.example.ui.theme.ThemeMode
import com.example.viewmodel.AiAuxiliaryState
import com.example.viewmodel.BankUiState
import com.example.viewmodel.FinanzKompassUiState
import kotlin.math.roundToInt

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
                title = { Text(titleText) },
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
                    CsvBankImporter.findDuplicateTransactionsToRemove(allStoredTransactions).size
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
                    "Einmal im Monat schickt FinTrack im Hintergrund deine Verträge (Anbieter, Beträge, Tarifdetails) " +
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
            ExpandableSectionCard(
                title = "Budget- & Sparvorschläge",
                subtitle = "KI-Empfehlungen – vor Übernahme frei anpassbar",
                initiallyExpanded = aiState.budgetSuggestions.isNotEmpty()
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledTonalButton(
                        onClick = onLoadBudgetSuggestions,
                        enabled = !aiState.isLoadingBudgetSuggestions,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("load_budget_suggestions_btn")
                    ) {
                        if (aiState.isLoadingBudgetSuggestions) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Analysiere Ausgaben…")
                        } else {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Vorschläge jetzt erstellen")
                        }
                    }

                    aiState.budgetSuggestionsError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = ext.negative)
                    }

                    aiState.budgetSuggestions.forEach { sug ->
                        val unitSuffix = if (sug.period == BudgetPeriod.ANNUAL) "/Jahr" else "/Monat"
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (sug.isReallocation) {
                                    Text(
                                        text = "Budget-Umschichtung",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = ext.accentText,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "↓ ${sug.reduceBudgetTitle.ifBlank { sug.reduceCategoryName }}",
                                            style = MaterialTheme.typography.titleSmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = "auf ${CurrencyUtils.formatEuroCompact(sug.reduceToLimitCents)}$unitSuffix",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = ext.positive
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "↑ ${sug.title}",
                                            style = MaterialTheme.typography.titleSmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = "auf ${CurrencyUtils.formatEuroCompact(sug.suggestedLimitCents)}$unitSuffix",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = ext.accentText
                                        )
                                    }
                                    Text(
                                        text = sug.reason,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    OutlinedButton(
                                        onClick = { onAdoptBudgetSuggestionEditable(sug) },
                                        modifier = Modifier.align(Alignment.End)
                                    ) {
                                        Text("Anpassen & gemeinsam übernehmen")
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(sug.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                        Text(
                                            text = CurrencyUtils.formatEuroCompact(sug.suggestedLimitCents) + unitSuffix,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = ext.accentText
                                        )
                                    }
                                    Text(
                                        text = "${sug.categoryName} · ${sug.reason}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    OutlinedButton(
                                        onClick = { onAdoptBudgetSuggestionEditable(sug) },
                                        modifier = Modifier.align(Alignment.End)
                                    ) {
                                        Text("Anpassen & übernehmen")
                                    }
                                }
                            }
                        }
                    }
                }
            }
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
            FinanceCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Shield, contentDescription = null, tint = ext.accentText)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Versicherungs- & Tarif-Check", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "Zuletzt aktualisiert: ${DateUtils.formatDateTimeGerman(settings.lastInsuranceCheckMillis)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.accentText,
                            modifier = Modifier.testTag("settings_last_insurance_check")
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Monatlich automatisch prüfen", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Sendet Verträge und Profil monatlich an Google und meldet günstigere Tarife",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.tariffCheckEnabled,
                        onCheckedChange = { on -> if (on) confirmTariffCheck = true else onSetTariffCheckEnabled(false) },
                        modifier = Modifier.testTag("settings_tariff_check_switch")
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = onRunInsuranceAndTariffCheck,
                        enabled = !aiState.isCheckingContracts,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_run_contract_check_btn")
                    ) {
                        if (aiState.isCheckingContracts) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Prüfung läuft…")
                        } else {
                            Text("Versicherungen & Verträge jetzt prüfen")
                        }
                    }
                    if (aiState.isCheckingContracts) {
                        OutlinedButton(
                            onClick = onCancelContractCheck,
                            modifier = Modifier.testTag("settings_cancel_contract_check_btn")
                        ) {
                            Text("Abbrechen")
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onUploadContract,
                    enabled = !aiState.isAnalyzingContract,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_upload_contract_btn")
                ) {
                    if (aiState.isAnalyzingContract) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Analysiere Vertragsdokument…")
                    } else {
                        Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Vertrag hochladen (PDF / Foto)")
                    }
                }
                aiState.contractCheckSummary?.takeIf { it.isNotBlank() }?.let { summary ->
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                    ) {
                        Text(
                            text = summary,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
                aiState.contractCheckError?.let { err ->
                    Spacer(Modifier.height(6.dp))
                    Text(err, style = MaterialTheme.typography.bodySmall, color = ext.negative)
                }
                aiState.contractUploadError?.let { err ->
                    Spacer(Modifier.height(6.dp))
                    Text(err, style = MaterialTheme.typography.bodySmall, color = ext.negative)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Hinweis: Unverbindliche KI-Orientierung – keine Finanz-, Rechts- oder Versicherungsberatung. Vor einem Tarifwechsel bitte stets alle Vertragsbedingungen selbst prüfen.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 3b. Direct Gemini API Key
        item {
            val keyContext = LocalContext.current
            val envKeyActive = remember { BuildConfig.GEMINI_API_KEY.trim().trim('"').isNotBlank() }
            // Never pre-filled with the stored key: even hidden, the field's text is readable by accessibility services
            val keyFieldState = remember { TextFieldState() }
            var showKey by remember { mutableStateOf(false) }
            val hasStoredKey = settings.geminiApiKey.isNotBlank()
            val currentInput = keyFieldState.text.toString()

            FinanceCard {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Rounded.Key,
                        contentDescription = null,
                        tint = if (hasStoredKey || envKeyActive) ext.positive else ext.accentText,
                        modifier = Modifier.size(20.dp)
                    )
                    Text("KI-Verbindung (Gemini API Key)", style = MaterialTheme.typography.titleSmall)
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("KI-Funktionen nutzen", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (aiOn) "Beleg-Scan, Vertragsanalyse, Kategorie erkennen, Budgetvorschläge und Tarif-Check"
                            else "Aus: Alle KI-Knöpfe sind ausgeblendet, es wird nichts an Google gesendet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = aiOn,
                        onCheckedChange = onSetAiFeaturesEnabled,
                        modifier = Modifier.testTag("settings_ai_features_switch")
                    )
                }
                if (aiOn) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = when {
                        hasStoredKey ->
                            "Aktiv: Eigener Gemini API Key gespeichert – KI-Anfragen laufen direkt über dein Konto."
                        envKeyActive ->
                            "Aktiv: Gemini API Key aus lokaler Debug-.env-Konfiguration."
                        else ->
                            "Erforderlich für KI-Funktionen (Beleg-Scan, Vertrags-Upload, Tarif-Check & KI-Vorschläge): Kostenloser eigener Key von Google AI Studio. Wird nur auf diesem Gerät gespeichert, verschlüsselt mit dem Android Keystore."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (hasStoredKey || envKeyActive) ext.positive else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!hasStoredKey && !envKeyActive) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                keyContext.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_open_aistudio_key_btn")
                    ) {
                        Text("Kostenlosen Key holen (aistudio.google.com)")
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedSecureTextField(
                    state = keyFieldState,
                    label = {
                        Text(if (hasStoredKey) "Neuen Key eingeben (ersetzt den gespeicherten)" else "Gemini API Key (AIza… / AQ.…)")
                    },
                    textObfuscationMode = if (showKey) {
                        TextObfuscationMode.Visible
                    } else {
                        TextObfuscationMode.Hidden
                    },
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                imageVector = if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showKey) "Key verbergen" else "Key anzeigen"
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_gemini_api_key_input")
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            onSetGeminiApiKey(currentInput)
                            keyFieldState.clearText()
                        },
                        enabled = currentInput.isNotBlank(),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("settings_save_gemini_key_btn")
                    ) {
                        Text("Key speichern")
                    }
                    if (hasStoredKey) {
                        OutlinedButton(
                            onClick = {
                                keyFieldState.clearText()
                                onSetGeminiApiKey("")
                            },
                            modifier = Modifier.testTag("settings_clear_gemini_key_btn")
                        ) {
                            Text("Entfernen")
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Online-Suche über Google", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Die KI darf unbekannte Händler mit der Google-Suche nachschlagen. Aus: Die KI ordnet nur " +
                                "mit ihrem eigenen Wissen zu.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.aiWebSearchEnabled,
                        onCheckedChange = onSetAiWebSearchEnabled,
                        modifier = Modifier.testTag("settings_ai_web_search_switch")
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Automatische KI-Händlersuche", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Sucht unbekannte Händler nach CSV-Import, erstem Bankabruf und bei Live-Buchungen selbst " +
                                "(mit Google-Suche). Dabei gehen der Händlername und der Verwendungszweck ohne IBAN, " +
                                "Referenzen und lange Nummern an Google. Braucht die Online-Suche. " +
                                "Aus: Du ordnest selbst zu oder tippst im Buchungsdialog auf „Online erkennen“.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.autoMerchantLookupEnabled && settings.aiWebSearchEnabled,
                        onCheckedChange = onSetAutoMerchantLookupEnabled,
                        enabled = settings.aiWebSearchEnabled,
                        modifier = Modifier.testTag("settings_auto_merchant_lookup_switch")
                    )
                }
                } // if (aiOn)
            }
        }

        // 4. Notifications, Appearance & Optional Feature Toggles (Option A & Option B!)
        item {
            FinanceCard {
                Text("Darstellung, Benachrichtigungen & Optionen", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(10.dp))

                // Theme selector
                Text("Farbschema", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        ThemeMode.SYSTEM to "System",
                        ThemeMode.LIGHT to "Hell",
                        ThemeMode.DARK to "Dunkel"
                    ).forEach { (mode, label) ->
                        FilterChip(
                            selected = settings.themeMode == mode,
                            onClick = { onSetThemeMode(mode) },
                            label = { Text(label) }
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(10.dp))

                // Budget Warning Notifications
                // Local slider state: writing to DataStore on every drag tick made the thumb jump back and forth
                val thresholdSliderState = remember(settings.budgetAlertThresholdPercent) {
                    SliderState(
                        value = settings.budgetAlertThresholdPercent.toFloat(),
                        steps = 6,
                        trackRange = 60f..95f
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Budget-Warnungen", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Meldung ab ${thresholdSliderState.value.roundToInt()} % Verbrauch",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.budgetAlertsEnabled,
                        onCheckedChange = onSetBudgetAlertsEnabled
                    )
                }
                if (settings.budgetAlertsEnabled) {
                    Slider(
                        state = thresholdSliderState,
                        onValueChange = { thresholdSliderState.value = it },
                        onValueChangeFinished = { onSetBudgetThreshold(thresholdSliderState.value.roundToInt()) }
                    )
                }

                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(10.dp))

                // Contract Cancellation Deadline Warnings (Kündigungswecker)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Kündigungswecker für Verträge", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Erinnert ${settings.contractDeadlineLeadDays} Tage & 3 Tage vor letztem Kündigungstag",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.contractDeadlineAlertsEnabled,
                        onCheckedChange = onSetContractDeadlineAlertsEnabled,
                        modifier = Modifier.testTag("settings_contract_deadline_switch")
                    )
                }
                if (settings.contractDeadlineAlertsEnabled) {
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(7, 14, 30).forEach { days ->
                            FilterChip(
                                selected = settings.contractDeadlineLeadDays == days,
                                onClick = { onSetContractDeadlineLeadDays(days) },
                                label = { Text("$days Tage vorher") }
                            )
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(10.dp))

                // Financial month start day
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        // Only drives the "Der Monat hat noch X Tage" counter – budgets & overview always use
                        // calendar months, so the label must not promise a shifted financial month.
                        Text("Starttag für „Tage übrig“", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Am ${settings.financialMonthStartDay}. (z. B. Gehaltseingang) – zählt nur die verbleibenden Tage in der Übersicht. Budgets laufen weiter nach Kalendermonat.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { onSetMonthStartDay((settings.financialMonthStartDay - 1).coerceAtLeast(1)) }
                        ) { Text("-") }
                        Text("${settings.financialMonthStartDay}.", fontWeight = FontWeight.Bold)
                        TextButton(
                            onClick = { onSetMonthStartDay((settings.financialMonthStartDay + 1).coerceAtMost(28)) }
                        ) { Text("+") }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(10.dp))

                // Option A: Toggleable Biometric App Lock
                // Without biometrics / screen lock the gate can't authenticate and would just let everyone in.
                val lockContext = LocalContext.current
                val deviceLockAvailable = remember { BiometricLockHelper.isDeviceLockAvailable(lockContext) }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Fingerprint, contentDescription = null, tint = ext.accentText, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text("App-Sperre (Biometrie / PIN)", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                if (deviceLockAvailable) {
                                    "Beim Öffnen per Fingerabdruck oder PIN schützen"
                                } else {
                                    "Nicht verfügbar: Richte zuerst eine Bildschirmsperre oder Biometrie in den Geräteeinstellungen ein (ab Android 9)."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (deviceLockAvailable) MaterialTheme.colorScheme.onSurfaceVariant else ext.warning
                            )
                        }
                    }
                    Switch(
                        checked = settings.appLockEnabled,
                        onCheckedChange = onSetAppLockEnabled,
                        // Turning it OFF must always stay possible
                        enabled = deviceLockAvailable || settings.appLockEnabled,
                        modifier = Modifier.testTag("settings_app_lock_switch")
                    )
                }
                if (settings.appLockEnabled) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Widget-Beträge bei App-Sperre ausblenden", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Zeigt auf dem Homescreen-Widget ••• € statt des echten Betrags",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.hideWidgetAmountsWhenLocked,
                            onCheckedChange = onSetHideWidgetAmountsWhenLocked,
                            modifier = Modifier.testTag("settings_hide_widget_switch")
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(Modifier.height(10.dp))

                // Option B: Toggleable Savings Goals
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Savings, contentDescription = null, tint = ext.freeMoney, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text("Sparziele anzeigen", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Monatsersparnisse als Sparziel-Fortschritt im Budgets-Tab",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Switch(
                        checked = settings.savingsGoalsEnabled,
                        onCheckedChange = onSetSavingsGoalsEnabled,
                        modifier = Modifier.testTag("settings_savings_goals_switch")
                    )
                }
            }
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
                CsvBankImporter.findDuplicateTransactionsToRemove(allStoredTransactions).size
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

@Composable
private fun MerchantRulesSubscreen(
    modifier: Modifier,
    rules: List<MerchantRuleEntity>,
    categories: List<CategoryEntity>,
    fixedItems: List<com.example.data.model.FixedItemEntity>,
    onSaveRule: (MerchantRuleEntity?, String, String, Long, Boolean, Long?) -> Unit,
    onDeleteRule: (MerchantRuleEntity) -> Unit,
    onApplyRule: (MerchantRuleEntity) -> Unit,
    onApplyAllRules: () -> Unit
) {
    var search by remember { mutableStateOf("") }
    var showAddDialog by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<MerchantRuleEntity?>(null) }
    val catMap = remember(categories) { categories.associateBy { it.id } }
    val fixedMap = remember(fixedItems) { fixedItems.associateBy { it.id } }

    val filtered = remember(rules, search, catMap, fixedMap) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) rules
        else rules.filter { r ->
            r.pattern.lowercase().contains(q) ||
                r.displayNameOverride.lowercase().contains(q) ||
                (catMap[r.categoryId]?.name?.lowercase()?.contains(q) == true) ||
                (fixedMap[r.linkedFixedItemId]?.title?.lowercase()?.contains(q) == true)
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("merchant_rules_subscreen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                placeholder = { Text("Händler, Schlüsselwort oder Kategorie suchen…") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("rules_search_input")
            )
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { showAddDialog = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rules_add_btn")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Neue Händler-Regel anlegen")
                }

                if (rules.isNotEmpty()) {
                    FilledTonalButton(
                        onClick = onApplyAllRules,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("rules_apply_all_btn")
                    ) {
                        Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Alle Regeln auf bestehende Buchungen anwenden")
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                FinanceCard {
                    Text(
                        text = if (rules.isEmpty()) "Noch keine Händler-Regeln gespeichert. Regeln werden automatisch beim Merken eines Anbieters oder hier manuell erstellt."
                        else "Keine Regel für „$search“ gefunden.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(filtered, key = { it.id }) { rule ->
                FinanceCard(
                    onClick = { editingRule = rule },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(rule.pattern, style = MaterialTheme.typography.titleSmall)
                            val target = buildString {
                                append("→ ${catMap[rule.categoryId]?.name ?: "Kategorie"}")
                                fixedMap[rule.linkedFixedItemId]?.let { fix ->
                                    append(" · Fixposten: ${fix.title}")
                                }
                            }
                            Text(
                                text = target,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = { onApplyRule(rule) },
                            modifier = Modifier.testTag("rule_apply_btn_${rule.id}")
                        ) {
                            Icon(Icons.Rounded.AutoFixHigh, contentDescription = "Auf bestehende Buchungen anwenden")
                        }
                        IconButton(
                            onClick = { editingRule = rule },
                            modifier = Modifier.testTag("rule_edit_btn_${rule.id}")
                        ) {
                            Icon(Icons.Rounded.Edit, contentDescription = "Regel bearbeiten")
                        }
                        IconButton(
                            onClick = { onDeleteRule(rule) },
                            modifier = Modifier.testTag("rule_delete_btn_${rule.id}")
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Regel löschen")
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        MerchantRuleEditDialog(
            existing = null,
            categories = categories,
            fixedItems = fixedItems,
            onDismiss = { showAddDialog = false },
            onSave = { pattern, displayName, catId, applyToExisting, fixedId ->
                onSaveRule(null, pattern, displayName, catId, applyToExisting, fixedId)
                showAddDialog = false
            }
        )
    }

    editingRule?.let { rule ->
        MerchantRuleEditDialog(
            existing = rule,
            categories = categories,
            fixedItems = fixedItems,
            onDismiss = { editingRule = null },
            onSave = { pattern, displayName, catId, applyToExisting, fixedId ->
                onSaveRule(rule, pattern, displayName, catId, applyToExisting, fixedId)
                editingRule = null
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LifeProfileSubscreen(
    modifier: Modifier,
    profile: UserLifeProfileEntity,
    onSave: (UserLifeProfileEntity) -> Unit
) {
    var housing by remember(profile) { mutableStateOf(profile.housingType) }
    var employment by remember(profile) { mutableStateOf(profile.employmentStatus) }
    var household by remember(profile) { mutableStateOf(profile.householdSize) }
    var hasCar by remember(profile) { mutableStateOf(profile.hasCar ?: false) }
    var hasPets by remember(profile) { mutableStateOf(profile.hasPets ?: false) }
    var sqmText by remember(profile) { mutableStateOf(profile.livingAreaSqm?.toString().orEmpty()) }
    var kmText by remember(profile) { mutableStateOf(profile.annualCarKm?.toString().orEmpty()) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("life_profile_subscreen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            FinanceCard {
                Text(
                    "Deine Angaben bleiben rein lokal auf deinem Gerät und helfen beim Versicherungs- & Tarif-Check.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))

                Text("Wohnsituation", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Miete", "WG", "Eigentum", "Bei Eltern").forEach { opt ->
                        FilterChip(selected = housing == opt, onClick = { housing = opt }, label = { Text(opt) })
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text("Berufsstatus", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Studium", "Angestellt", "Selbstständig", "Beamter", "Ausbildung").forEach { opt ->
                        FilterChip(selected = employment == opt, onClick = { employment = opt }, label = { Text(opt) })
                    }
                }

                Spacer(Modifier.height(10.dp))
                Text("Haushalt", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Single", "Paar", "Familie mit Kindern").forEach { opt ->
                        FilterChip(selected = household == opt, onClick = { household = opt }, label = { Text(opt) })
                    }
                }

                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Eigenes Auto / Fahrzeug")
                    Switch(checked = hasCar, onCheckedChange = { hasCar = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Haustiere (z. B. Hund)")
                    Switch(checked = hasPets, onCheckedChange = { hasPets = it })
                }

                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = sqmText,
                    onValueChange = { sqmText = it },
                    label = { Text("Wohnfläche in m² (optional, für Hausrat)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (hasCar) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = kmText,
                        onValueChange = { kmText = it },
                        label = { Text("Jährliche Fahrleistung in km (optional)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = {
                        onSave(
                            profile.copy(
                                housingType = housing,
                                employmentStatus = employment,
                                householdSize = household,
                                hasCar = hasCar,
                                hasPets = hasPets,
                                livingAreaSqm = sqmText.toIntOrNull(),
                                annualCarKm = kmText.toIntOrNull()
                            )
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Lebenssituation speichern")
                }
            }
        }
    }
}

@Composable
private fun BackupExportSubscreen(
    modifier: Modifier,
    transactionCount: Int,
    onExportCsv: () -> Unit,
    onExportJsonBackup: () -> Unit,
    onRestoreJsonBackup: () -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
            .testTag("backup_export_subscreen"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        FinanceCard {
            Text("Lokale Sicherung & Export", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "Da alle Daten offline auf diesem Gerät gespeichert sind, kannst du hier jederzeit eine Sicherung erstellen oder Buchungen als CSV exportieren.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = onExportJsonBackup,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("export_json_backup_btn")
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Komplettes Backup sichern (JSON)")
            }
            Spacer(Modifier.height(10.dp))
            FilledTonalButton(
                onClick = onRestoreJsonBackup,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("restore_json_backup_btn")
            ) {
                Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Backup wiederherstellen (JSON)")
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onExportCsv,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("export_csv_btn")
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Buchungen als CSV exportieren ($transactionCount)")
            }
        }
    }
}

@Composable
private fun DeleteDataSubscreen(
    modifier: Modifier,
    transactionCount: Int,
    duplicateCount: Int,
    onRemoveDuplicateTransactions: () -> Unit,
    onDeleteTransactionsOnly: () -> Unit,
    onDeleteEverything: () -> Unit,
    onResetAppCompletely: () -> Unit
) {
    val ext = LocalFinanceColors.current
    var confirmMode by remember { mutableStateOf<String?>(null) } // "TX", "ALL" or "RESET"

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
            .testTag("delete_data_subscreen"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        FinanceCard {
            Text("Doppelte Buchungen bereinigen", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (duplicateCount > 0) {
                    "Es wurden $duplicateCount Buchung(en) mit derselben Bank-Kennung doppelt gefunden. Pro Buchung wird der am besten kategorisierte Eintrag behalten."
                } else {
                    "Aktuell sind keine Buchungen mit derselben Bank-Kennung doppelt vorhanden."
                } + " Buchungen, die nur gleich aussehen (gleicher Tag, Betrag und Händler), fragt die Übersicht unter „Mögliche doppelte Buchungen“ einzeln ab.",
                style = MaterialTheme.typography.bodySmall,
                color = if (duplicateCount > 0) ext.warning else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(
                onClick = onRemoveDuplicateTransactions,
                enabled = duplicateCount > 0,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("remove_duplicate_tx_btn")
            ) {
                Text(
                    if (duplicateCount > 0) "$duplicateCount doppelte Buchung(en) streichen"
                    else "Keine Duplikate gefunden"
                )
            }
        }

        FinanceCard {
            Text("Nur Buchungen löschen", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "Entfernt alle $transactionCount Buchungen. Konten, Kategorien, Budgets, Fixposten und Händler-Regeln bleiben vollständig erhalten.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { confirmMode = "TX" },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = ext.negative),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("delete_tx_only_btn")
            ) {
                Text("Alle Buchungen löschen")
            }
        }

        FinanceCard {
            Text("Alles löschen & zurücksetzen", style = MaterialTheme.typography.titleMedium, color = ext.negative)
            Spacer(Modifier.height(4.dp))
            Text(
                "Löscht sämtliche Buchungen, Budgets, Fixkosten, Händler-Regeln, Konten und Profildaten. Einstellungen, Gemini API Key, Bankzugang und Fehler-Protokoll bleiben – dafür gibt es „App komplett zurücksetzen“.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { confirmMode = "ALL" },
                colors = ButtonDefaults.buttonColors(containerColor = ext.negative),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("delete_everything_btn")
            ) {
                Text("Alles vollständig löschen")
            }
        }

        FinanceCard {
            Text("App komplett zurücksetzen", style = MaterialTheme.typography.titleMedium, color = ext.negative)
            Spacer(Modifier.height(4.dp))
            Text(
                "Wie neu installiert: löscht alle Daten und zusätzlich alle Einstellungen, den Gemini API Key, den Enable-Banking-Zugang (Bankverbindungen werden beendet) und das Fehler-Protokoll. Nicht rückgängig zu machen – vorher ggf. ein JSON-Backup erstellen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { confirmMode = "RESET" },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = ext.negative),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("reset_app_completely_btn")
            ) {
                Text("App komplett zurücksetzen")
            }
        }
    }

    confirmMode?.let { mode ->
        AlertDialog(
            onDismissRequest = { confirmMode = null },
            title = {
                Text(
                    when (mode) {
                        "TX" -> "Alle Buchungen löschen?"
                        "RESET" -> "App komplett zurücksetzen?"
                        else -> "Wirklich alles löschen?"
                    }
                )
            },
            text = {
                Text(
                    when (mode) {
                        "TX" -> "Alle Buchungen werden entfernt. Du kannst diese Aktion direkt danach über „Rückgängig“ wiederherstellen."
                        "RESET" -> "Alle Daten, Einstellungen, der Gemini API Key, der Bankzugang und das Fehler-Protokoll werden gelöscht. Das kann nicht rückgängig gemacht werden. Den Zugriff auf Benachrichtigungen (Live-Erfassung) entziehst du bei Bedarf in den Android-Einstellungen."
                        else -> "Alle deine lokalen Daten werden zurückgesetzt. Über „Rückgängig“ kannst du den Schritt direkt danach noch rückgängig machen."
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        when (mode) {
                            "TX" -> onDeleteTransactionsOnly()
                            "RESET" -> onResetAppCompletely()
                            else -> onDeleteEverything()
                        }
                        confirmMode = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ext.negative)
                ) {
                    Text(if (mode == "RESET") "Zurücksetzen" else "Löschen")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmMode = null }) { Text("Abbrechen") }
            }
        )
    }
}

@Composable
private fun HiddenTransactionsSubscreen(
    modifier: Modifier,
    state: FinanzKompassUiState,
    onUnhideTransaction: (TransactionEntity) -> Unit
) {
    val ext = LocalFinanceColors.current
    var search by remember { mutableStateOf("") }
    val catMap = remember(state.categories) { state.categories.associateBy { it.id } }
    val accMap = remember(state.accounts) { state.accounts.associateBy { it.account.id } }

    val sortedHidden = remember(state.hiddenTransactions) {
        state.hiddenTransactions.sortedWith(
            compareByDescending<TransactionEntity> { it.dateKey }.thenByDescending { it.id }
        )
    }
    val filtered = remember(sortedHidden, search, catMap, accMap) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) sortedHidden
        else sortedHidden.filter { tx ->
            tx.merchantName.lowercase().contains(q) ||
                tx.rawPurpose.lowercase().contains(q) ||
                (catMap[tx.categoryId]?.name?.lowercase()?.contains(q) == true) ||
                (accMap[tx.accountId]?.account?.name?.lowercase()?.contains(q) == true)
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("hidden_transactions_subscreen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            FinanceCard {
                Text(
                    text = "Versteckte Buchungen werden nicht im Kontosaldo, in Budgets oder im Jahresbudget mitgerechnet. Sie bleiben aber gespeichert, damit erneute CSV-Importe sie nicht wieder anlegen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (sortedHidden.isNotEmpty()) {
            item {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    placeholder = { Text("Versteckte Buchung suchen…") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("hidden_tx_search_input")
                )
            }
        }

        if (filtered.isEmpty()) {
            item {
                FinanceCard {
                    Text(
                        text = if (sortedHidden.isEmpty()) {
                            "Aktuell sind keine Buchungen versteckt. Du kannst jede Buchung im Tab „Buchungen“ über das Drei-Punkte-Menü oder beim Bearbeiten verstecken."
                        } else {
                            "Keine versteckte Buchung für „$search“ gefunden."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(filtered, key = { it.id }) { tx ->
                val cat = catMap[tx.categoryId]
                val accName = accMap[tx.accountId]?.account?.name ?: "Konto"
                val isPositive = tx.type == TransactionType.INCOME || tx.type == TransactionType.REFUND
                val displayAmount = if (isPositive) {
                    CurrencyUtils.formatEuro(tx.amountCents, showPlus = true)
                } else {
                    "-${CurrencyUtils.formatEuro(tx.amountCents)}"
                }
                val amountColor = if (isPositive) ext.positive else MaterialTheme.colorScheme.onSurface

                FinanceCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CategoryIconBadge(
                                iconKey = cat?.iconKey ?: if (tx.type == TransactionType.INCOME) "payments" else "category",
                                colorHex = cat?.colorHex ?: if (tx.type == TransactionType.INCOME) "#34D399" else "#857AF5",
                                size = 38.dp,
                                iconSize = 18.dp
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tx.merchantName,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${DateUtils.formatDateGerman(tx.dateKey)} · ${cat?.name ?: "Ohne Kategorie"} · $accName",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = displayAmount,
                                style = MoneyAmountStyle,
                                color = amountColor,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        FilledTonalButton(
                            onClick = { onUnhideTransaction(tx) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("hidden_tx_restore_${tx.id}")
                        ) {
                            Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Zurückholen (wieder im Saldo anzeigen)")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ErrorLogsSubscreen(
    modifier: Modifier,
    errorLogs: List<ErrorLogEntry>,
    onCopyAll: () -> Unit,
    onRemoveEntry: (String) -> Unit,
    onClearAll: () -> Unit
) {
    val ext = LocalFinanceColors.current
    var showClearConfirm by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("error_logs_subscreen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            FinanceCard {
                Text("Automatisches Fehler-Protokoll", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Auftretende Fehler bei CSV-Import, KI-Suche, Beleg-Scan oder App-Abstürzen werden lokal mit Berliner Uhrzeit gespeichert. Du kannst das Protokoll komplett kopieren und nach der Behebung bereinigen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onCopyAll,
                        enabled = errorLogs.isNotEmpty(),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("error_logs_copy_all_btn")
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Alles kopieren")
                    }
                    OutlinedButton(
                        onClick = { showClearConfirm = true },
                        enabled = errorLogs.isNotEmpty(),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ext.negative),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("error_logs_clear_all_btn")
                    ) {
                        Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Log bereinigen")
                    }
                }
            }
        }

        if (errorLogs.isEmpty()) {
            item {
                FinanceCard {
                    Text(
                        text = "Keine Fehler protokolliert. Alles läuft sauber.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(errorLogs, key = { it.id }) { entry ->
                var expanded by remember(entry.id) { mutableStateOf(false) }
                FinanceCard(contentPadding = PaddingValues(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "${DateUtils.formatDateTimeGerman(entry.timestampMillis)} (Berlin) · ${entry.source}",
                                style = MaterialTheme.typography.labelMedium,
                                color = ext.accentText,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = entry.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        IconButton(
                            onClick = { onRemoveEntry(entry.id) },
                            modifier = Modifier.testTag("error_log_delete_${entry.id}")
                        ) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = "Eintrag entfernen",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (entry.details.isNotBlank()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { expanded = !expanded }
                                .padding(top = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (expanded) "Technische Details ausblenden" else "Technische Details anzeigen",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        AnimatedVisibility(visible = expanded) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp)
                            ) {
                                Text(
                                    text = entry.details,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Fehler-Protokoll bereinigen?") },
            text = {
                Text("Alle ${errorLogs.size} gespeicherten Fehler-Einträge werden dauerhaft entfernt. Deine Finanzdaten bleiben davon unberührt.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        onClearAll()
                        showClearConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ext.negative)
                ) {
                    Text("Bereinigen")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("Abbrechen") }
            }
        )
    }
}

/** One card of the in-app guide: a title and its bullet points (a single entry is shown as a plain paragraph). */
private data class HelpSection(val title: String, val bullets: List<String>)

private val helpSections = listOf(
    HelpSection(
        "Erste Schritte",
        listOf(
            "Beim ersten Start führt dich der Einrichtungs-Assistent durch Konten sowie Einkommen & Miete. Über den Button oben startest du ihn jederzeit erneut.",
            "Konten legst du im Tab „Prognose“ unter „Vermögen & Konten“ (+) mit dem aktuellen Kontostand an: Girokonto, Depot / Tagesgeld, Wallet / PayPal oder Bargeld.",
            "Buchungen kommen auf fünf Wegen in die App: von Hand („Neue Buchung“), per Beleg-Scan (KI), per CSV-Import, per automatischem Bankabruf oder per Live-Erfassung aus den Benachrichtigungen deiner Bank-App.",
            "Die Einstellungen öffnest du über das Zahnrad oben rechts. Erscheint daneben der Pfeil „Rückgängig“, machst du damit die letzte Änderung rückgängig.",
            "Schnellzugriff ohne App-Start: das Homescreen-Widget (verfügbarer Betrag, „+ Buchung“, „Beleg-Scan“) und die App-Shortcuts beim langen Drücken des App-Symbols."
        )
    ),
    HelpSection(
        "Übersicht",
        listOf(
            "Oben steht, was dir in diesem Monat nach Fixkosten und Budgets noch frei bleibt, samt „≈ X / Tag frei“. Gibt es mehrere Monate, wechselst du über die Monatsauswahl.",
            "„Einnahmen“, „Fixkosten“ und „Gesamtvermögen“ führen per Tippen zum passenden Tab.",
            "Kündigungswecker: Läuft eine Kündigungsfrist bald ab, erscheint eine Karte mit „Ist gekündigt“ und „Behalten / Verlängert“.",
            "„Offene Auslagen“ zeigt, wer dir noch Geld schuldet. Einen passenden Zahlungseingang verknüpfst du direkt mit „Verknüpfen“.",
            "„Monatsverteilung“: Ein Tipp auf ein Segment zeigt die Buchungen dieser Kategorie.",
            "Prüfkarten fragen nach, wenn FinTrack unsicher ist: „PayPal-Abbuchungen prüfen“, „PayPal-Rückbuchungen prüfen“ und „Versteckte Umbuchungen prüfen“.",
            "„Vertrags- & Sparhinweise“ zeigen günstigere Tarife. Mit „Mein Tarif ist besser“ hältst du fest, was bei einem Wechsel wegfallen würde.",
            "Schnellaktionen: „Buchung“, „Beleg-Scan“, „CSV-Import“ und „Planer“."
        )
    ),
    HelpSection(
        "Budgets & Freies Geld",
        listOf(
            "Monatsbudgets steuern laufende Ausgaben (z. B. Lebensmittel), Jahresbudgets größere Posten (z. B. Urlaub). Beim Anlegen kannst du direkt eine neue Kategorie erstellen.",
            "Die Kopfkarte zeigt, ob deine Budgets das freie Geld über- oder unterplanen.",
            "„Freies Geld“ ist dein Jahrespool aus Jahres-Einnahmen (z. B. Zinsen) und dem Budget-Guthaben am Monatsende. Mit „Teil umlegen“ verschiebst du Geld auf ein Budget, mit „Monat sparen“ legst du es fest zurück.",
            "Sparziele erscheinen, sobald du in den Einstellungen „Sparziele anzeigen“ einschaltest.",
            "Budget-Warnungen melden sich ab einem einstellbaren Verbrauch (60–95 %) und wenn ein Budget überzogen ist."
        )
    ),
    HelpSection(
        "Fixkosten & Verträge",
        listOf(
            "Unter „Einnahmen“ und „Ausgaben & Verträge“ trägst du feste Posten ein: monatlich, vierteljährlich, halbjährlich oder jährlich. Nicht-monatliche Posten werden auf den Monat heruntergerechnet.",
            "Posten mit „Vertrag / Abo“ bekommen Kündigungsfrist und Laufzeit. Der Kündigungswecker erinnert 7, 14 oder 30 Tage und nochmals 3 Tage vor dem letzten Kündigungstag.",
            "Verträge kannst du auch per „Vertrag hochladen (PDF / Foto)“ auslesen lassen (KI).",
            "Mit deinen individuellen Tarifdaten und „Günstigster Tarif für mich“ vermeidest du unpassende Wechselvorschläge.",
            "Ein Tipp auf einen Posten springt zu seiner letzten Buchung."
        )
    ),
    HelpSection(
        "Buchungen",
        listOf(
            "Filter: „Ungeprüft“, Ausgaben, Einnahmen, Rückzahlungen, Umbuchungen und Fixposten. Dazu kommen Suche, Sortierung sowie Konto- und Kategoriefilter.",
            "„Ausstehende Buchungen“ sind geplante Fixposten, die von der Bank noch nicht bestätigt wurden.",
            "Das ⋮-Menü einer Buchung bietet „Auslage / Teilen“, „Als Rückzahlung markieren“, „Kategorie ändern“, „Bearbeiten“, „Verstecken“ und „Löschen“.",
            "Auslagen: Teile gemeinsame Ausgaben mit „: 2“, „: 3“, „: 4“ oder „100 % Auslage“. Dein Kontostand bleibt auf den Cent genau, dein Budget zählt nur deinen Anteil. Zahlt jemand zurück, verknüpfst du den Eingang oder hakst die Auslage ab.",
            "Rückzahlungen (Retouren, Erstattungen) werden mit der ursprünglichen Ausgabe verrechnet. Du wählst, in welchem Monat sie zählen.",
            "Im Bearbeiten-Dialog: „Kategorie für diesen Anbieter merken“, Kosten aufs Jahr oder einen variablen Zeitraum verteilen, „Nachzahlung – auf mehrere Monate verteilen“ für Einnahmen und „Teil einer Buchung ändern / aufteilen“ (z. B. beim Einkauf Bargeld abgehoben).",
            "Bargeld: Umbuchung „Geld abheben (→ Bargeld)“ oder „Bargeld → Konto“. Das Bargeld-Konto wird bei Bedarf automatisch angelegt.",
            "Versteckte Buchungen zählen nicht zum Saldo. Du holst sie unter „Einstellungen → Versteckte Buchungen“ zurück."
        )
    ),
    HelpSection(
        "Prognose & Was-wäre-wenn-Planer",
        listOf(
            "„Vermögen & Konten“ zeigt alle Konten und dein Gesamtvermögen.",
            "„Kontostände übernehmen“ (Symbol neben der Überschrift) gleicht die App-Salden mit dem echten Kontostand ab, von der Bank oder von Hand eingegeben. Spätere Buchungen werden darauf aufgerechnet.",
            "Beim Löschen eines Kontos verschiebst du seine Buchungen mit „Umbuchen & löschen“ auf ein anderes Konto.",
            "Trends der letzten 6 Monate, Prognose für den Monat und Jahresübersicht mit Überschuss oder Fehlbetrag.",
            "„Versicherungscheck & Lebenssituation“: Verträge hochladen, Lebenssituations-Profil pflegen und Verträge als Fixposten übernehmen.",
            "Der „Was-wäre-wenn-Planer“ simuliert neue Fixkosten, Einnahmen und Budgets (auch geteilt, z. B. : 2) und zeigt den Verlauf über 3 bis 24 Monate. Deine echten Daten bleiben dabei unverändert."
        )
    ),
    HelpSection(
        "Umbuchungen & PayPal",
        listOf(
            "Überweisungen zwischen deinen eigenen Konten werden als Umbuchung zusammengeführt und zählen weder als Ausgabe noch als Einnahme.",
            "Importierst du Girokonto und PayPal, fragt „PayPal-Abbuchungen prüfen“ nach, ob ein Einkauf schon im PayPal-Konto steht („Umbuchung“) oder als „Ausgabe“ zählt.",
            "„PayPal-Rückbuchungen prüfen“ und „Versteckte Umbuchungen prüfen“ klären Sonderfälle. Mit „Alle …“ entscheidest du alle Fälle auf einmal."
        )
    ),
    HelpSection(
        "CSV-Import",
        listOf(
            "Über „CSV-Import“ (Übersicht) oder + → „CSV importieren“ (Buchungen) wählst du Zielkonto und Datei. Erkannt werden Commerzbank, PayPal, Trade Republic und allgemeine CSV-Dateien; PDF-Auszüge nicht.",
            "Doppelte, bereits importierte oder versteckte Buchungen werden übersprungen. Live-Buchungen werden erkannt und mit der Bankbuchung zusammengeführt.",
            "Unbekannte Händler sucht FinTrack mit KI online (überspringbar). Kategorien und Fixposten-Zuordnungen kannst du als Regeln merken."
        )
    ),
    HelpSection(
        "Live-Erfassung per Benachrichtigung (optional)",
        listOf(
            "Unter „Einstellungen → Bankverbindung & Live-Übertragung“ liest FinTrack auf Wunsch die Push-Benachrichtigungen von 33 Bank-Apps (u. a. Sparkasse, VR Banking, N26, ING, DKB, comdirect, Commerzbank, Trade Republic) und bucht sie sofort.",
            "Einrichtung: Live-Erfassung einschalten, „Benachrichtigungszugriff in Android freigeben“ und je Bank das Konto wählen. Banken ohne gewähltes Konto bleiben aus (Ausnahme Trade Republic: dann ein Konto mit „Trade Republic“ im Namen). Ist FinTrack in der Android-Liste ausgegraut (ab Android 13), erst „Eingeschränkte Einstellungen zulassen“.",
            "Gebucht werden Kartenzahlungen, Überweisungen, Zahlungseingänge, Erstattungen, Bargeldabhebungen, Zinsen und Dividenden. Ignoriert werden u. a. abgelehnte und vorgemerkte Zahlungen, TAN- und Sicherheitsmeldungen, reine Kontostandsmeldungen, Wertpapierkäufe und Sparpläne.",
            "Trade Republic: Eigene Ein- und Auszahlungen werden sofort als Umbuchung zum Referenz-Girokonto gebucht (wählbar, sonst automatisch).",
            "Kommt dieselbe Buchung später per CSV oder Bankabruf, erkennt FinTrack sie (Bankdatum 1 Tag vor bis 4 Tage nach der Benachrichtigung) und führt beide zusammen.",
            "TAN-Apps, Wallets und PayPal sind bewusst nicht dabei, damit nichts doppelt gezählt wird."
        )
    ),
    HelpSection(
        "Automatischer Bankabruf über Enable Banking (optional)",
        listOf(
            "Für private Nutzung mit eigenen Konten kostenlos. Die App hat nur Lesezugriff und kann keine Überweisungen auslösen.",
            "Einrichtung unter „Bankverbindung“ → „Einmalig einrichten“: 1. im Control Panel von Enable Banking anmelden, 2. Anwendung mit Environment „Production“ anlegen und die angezeigte Redirect-URL eintragen, 3. „Activate by linking accounts“ wählen und deine Konten verknüpfen, 4. „Links erlauben“ (ab Android 12), 5. die .pem-Datei mit „Schlüsseldatei wählen“ auswählen und „Zugang prüfen und speichern“.",
            "Danach „Bank verbinden“ → „Bankliste laden“, Bank suchen und bei der Bank freigeben. Öffnet sich FinTrack danach nicht von selbst, kopiere die Adresse aus dem Browser in „Adresse aus dem Browser“ und tippe „Freigabe abschließen“.",
            "Je Bankkonto das Konto in der App wählen und „Erste Buchungen prüfen“. Danach ruft FinTrack beim Öffnen und etwa alle 6 Stunden automatisch ab; „Jetzt abrufen“ holt sofort neue Buchungen.",
            "Die Freigabe gilt je nach Bank bis zu 180 Tage. Danach „Freigabe erneuern“."
        )
    ),
    HelpSection(
        "KI-Funktionen mit eigenem Gemini API Key (optional)",
        listOf(
            "Alle Kernfunktionen laufen ohne KI. Für die KI brauchst du einen kostenlosen eigenen Key: „Kostenlosen Key holen (aistudio.google.com)“ → „Create API key“ → Key unter „Einstellungen → KI-Verbindung (Gemini API Key)“ einfügen → „Key speichern“.",
            "Beleg-Scan: Kassenbon fotografieren oder aus der Galerie wählen.",
            "„Vertrag hochladen (PDF / Foto)“ liest Anbieter, Betrag, Fristen und Tarifdaten aus.",
            "„Versicherungs- & Tarif-Check“ prüft deine Verträge passend zu deinem Lebenssituations-Profil. „Monatlich automatisch prüfen“ ist standardmäßig aus; eingeschaltet gehen einmal im Monat Verträge und Profil an Google, und du wirst über günstigere Tarife benachrichtigt.",
            "Ob du KI und Online-Suche nutzen willst, fragt der Einrichtungsassistent. „KI-Funktionen nutzen“ unter Einstellungen → KI-Verbindung blendet alle KI-Knöpfe aus, „Online-Suche über Google“ schaltet nur die Google-Suche ab.",
            "Händlererkennung: „Online erkennen (Google)“ im Buchungsdialog (ohne Online-Suche: „Mit KI erkennen“). Mit dem Schalter „Automatische KI-Händlersuche“ (standardmäßig aus) sucht FinTrack unbekannte Händler zusätzlich selbst: nach einem CSV-Import, beim ersten Bankabruf und für Live-Buchungen (mit Google-Suche). Gelernte Händler-Regeln haben Vorrang.",
            "„Budget- & Sparvorschläge“: KI-Empfehlungen, die du vor der Übernahme frei anpassen kannst."
        )
    ),
    HelpSection(
        "Einstellungen, Sicherheit & Widget",
        listOf(
            "„Kategorien verwalten“: anlegen, sortieren („Meistbenutzt nach oben“), umziehen & löschen. „Händler-Regeln verwalten“: Regeln anlegen und auf bestehende Buchungen anwenden.",
            "„Darstellung, Benachrichtigungen & Optionen“: Farbschema, Budget-Warnungen, Kündigungswecker, Starttag für „Tage übrig“ (nur für den Tage-Zähler, z. B. dein Gehaltstag) und Sparziele.",
            "„App-Sperre (Biometrie / PIN)“ schützt die App beim Öffnen und sperrt nach über 60 Sekunden im Hintergrund erneut. Optional blendet „Widget-Beträge bei App-Sperre ausblenden“ die Beträge im Widget aus.",
            "„Fehler-Protokoll (Logs)“: Einträge kopieren, z. B. für eine Fehlermeldung auf GitHub, oder bereinigen."
        )
    ),
    HelpSection(
        "Backup, Gerätewechsel & Löschen",
        listOf(
            "„Backup & Export“: „Komplettes Backup sichern (JSON)“, „Backup wiederherstellen (JSON)“ und „Buchungen als CSV exportieren“.",
            "Es gibt keine Cloud-Synchronisation. Erstelle deshalb vor jedem Handywechsel ein JSON-Backup.",
            "Das Backup enthält alle Finanzdaten (Konten, Buchungen, Budgets, Fixkosten, Regeln, Sparziele, Profil), aber keine Einstellungen. Gemini Key, Bankzugang (.pem-Datei, Application ID), Live-Erfassung samt Bank-Zuordnungen, App-Sperre und Optionen richtest du auf dem neuen Gerät neu ein.",
            "„Daten bereinigen & löschen“: doppelte Buchungen streichen, nur Buchungen löschen oder alle Finanzdaten löschen (direkt danach rückgängig machbar; Gemini Key, Einstellungen und Bankzugang bleiben). „App komplett zurücksetzen“ entfernt zusätzlich Einstellungen, Gemini Key, Bankzugang und Fehler-Protokoll – wie neu installiert und nicht rückgängig zu machen.",
            "Der Gemini Key ist mit dem Android Keystore verschlüsselt. Bei einer Übertragung von Gerät zu Gerät kann das neue Handy ihn nicht lesen, du gibst ihn dort neu ein."
        )
    ),
    HelpSection(
        "Datenschutz & lokale Datenspeicherung",
        listOf(
            "Offline-First: Alle Daten liegen nur lokal auf deinem Gerät. Es gibt kein Benutzerkonto, keine eigenen Server und kein Tracking.",
            "Google Gemini (nur mit deinem Key): beim Beleg-Scan das Foto, beim Vertrags-Upload das Dokument und dein Profil, beim Tarif-Check Vertragsdaten und Profil, bei Budgetvorschlägen eine Zusammenfassung deiner Finanzen. Zur Händlererkennung gehen der Händlername und der Verwendungszweck ohne IBAN, Referenzen und lange Nummern an Google – automatisch nach Importen und für Live-Buchungen (dann der Text der Benachrichtigung) nur, wenn du „Automatische KI-Händlersuche“ einschaltest.",
            "Enable Banking (nur mit deinem Zugang): Umsätze und Kontostand werden über api.enablebanking.com von deiner Bank abgerufen.",
            "Benachrichtigungszugriff: Ausgewertet werden nur Benachrichtigungen der gelisteten Bank-Apps. Alle anderen werden ungelesen verworfen.",
            "Details stehen in der Datenschutzerklärung (PRIVACY.md) im GitHub-Projekt."
        )
    ),
    HelpSection(
        "Haftungsausschluss (Keine Beratung)",
        listOf(
            "FinTrack dient ausschließlich der unverbindlichen privaten Finanzübersicht. Sämtliche Berechnungen, Prognosen sowie KI-gestützten Vertrags-, Tarif-, Budget- und Versicherungseinschätzungen erfolgen ohne Gewähr und können Fehler enthalten. Sie stellen ausdrücklich keine Finanz-, Anlage-, Steuer-, Rechts- oder Versicherungsberatung dar. Prüfe vor Vertragsabschlüssen, Kündigungen oder Tarifwechseln stets alle Originalunterlagen und Tarifbedingungen eigenverantwortlich."
        )
    )
)

@Composable
private fun HelpAndPrivacySubscreen(modifier: Modifier, onRestartOnboarding: () -> Unit) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("help_privacy_subscreen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            OutlinedButton(
                onClick = onRestartOnboarding,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("help_restart_onboarding")
            ) { Text("Einrichtungs-Assistent erneut starten") }
        }

        helpSections.forEachIndexed { index, section ->
            item {
                FinanceCard {
                    Text("${index + 1}. ${section.title}", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = section.bullets.singleOrNull()
                            ?: section.bullets.joinToString("\n") { "• $it" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

