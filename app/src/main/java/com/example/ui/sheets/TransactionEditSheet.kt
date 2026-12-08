package com.example.ui.sheets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.rounded.Check
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.ai.ScannedReceiptResult
import com.example.data.model.AccountEntity
import com.example.data.model.BillingInterval
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isTransferCounterpart
import com.example.domain.CashDepositMatcher
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.PayPalTransferMatcher
import com.example.ui.components.CategoryIconBadge
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.ui.components.SafeAppDialog
import com.example.ui.theme.LocalFinanceColors
import com.example.viewmodel.AiAuxiliaryState
import com.example.viewmodel.TransactionSplitSpec

private enum class AnnualFixOption {
    WITHOUT_FIXED,
    EXISTING_FIXED,
    NEW_FIXED
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun TransactionEditDialog(
    existing: TransactionEntity?,
    prefillFromReceipt: ScannedReceiptResult? = null,
    defaultYearMonth: String,
    accounts: List<AccountEntity>,
    categories: List<CategoryEntity>,
    fixedExpenseItems: List<FixedItemEntity>,
    fixedIncomeItems: List<FixedItemEntity> = emptyList(),
    savingsGoals: List<SavingsGoalEntity> = emptyList(),
    allTransactions: List<TransactionEntity> = emptyList(),
    aiState: AiAuxiliaryState,
    onAutoCategorize: (merchant: String, rawPurpose: String) -> Unit,
    onClearAiSuggestion: () -> Unit,
    /** KI-Hauptschalter: off hides the lookup button. */
    aiEnabled: Boolean = true,
    /** The lookup may use Google Search: the button says so. */
    webSearchEnabled: Boolean = true,
    onOpenQuickAddCategory: (isIncome: Boolean) -> Unit,
    newlyCreatedCategoryId: Long? = null,
    onConsumeNewlyCreatedCategory: () -> Unit = {},
    onDismiss: () -> Unit,
    onHide: ((TransactionEntity) -> Unit)? = null,
    onDelete: ((TransactionEntity) -> Unit)? = null,
    /** Deletes the booking and the parts split off it; asked for only when such parts exist. */
    onDeleteWithSplitParts: ((TransactionEntity) -> Unit)? = null,
    /** New refund for this expense: prefilled with merchant, category, account and the link */
    refundPrefillFor: TransactionEntity? = null,
    /** Opens a new, prefilled refund for the edited expense */
    onCreateRefundFor: ((TransactionEntity) -> Unit)? = null,
    onSave: (
        merchant: String,
        rawPurpose: String,
        amountCents: Long,
        type: String,
        yearMonth: String,
        dayOfMonth: Int,
        accountId: Long,
        categoryId: Long?,
        allocationMode: String,
        spreadMonthsCount: Int,
        incomeAllocationScope: String,
        fixedItemId: Long?,
        rememberRule: Boolean,
        fixedItemAdjustmentCents: Long?,
        createNewFixedTitle: String?,
        linkedRefundTxId: Long?,
        refundTargetYearMonth: String?,
        applyFixedRuleToAll: Boolean,
        spreadStartYearMonth: String?,
        savingsGoalId: Long?,
        transferAccountId: Long?,
        isManualCashDeposit: Boolean,
        splitSpec: TransactionSplitSpec?,
        /** Expenses that are costs of this income ("Versand"); null = unchanged */
        linkedCostExpenseIds: List<Long>?
    ) -> Unit
) {
    val ext = LocalFinanceColors.current

    if (accounts.isEmpty()) {
        // Every booking belongs to an account; new users have none until they create one
        NoAccountYetDialog(onDismiss = onDismiss)
        return
    }

    val initialDatePair = remember(existing, prefillFromReceipt, defaultYearMonth, refundPrefillFor) {
        when {
            existing != null -> existing.yearMonth to existing.dayOfMonth
            refundPrefillFor != null -> DateUtils.currentYearMonth() to DateUtils.currentDayOfMonth()
            prefillFromReceipt != null && prefillFromReceipt.dateString.isNotBlank() -> {
                DateUtils.parseDateStringToYearMonthAndDay(prefillFromReceipt.dateString)
                    ?: (defaultYearMonth to DateUtils.currentDayOfMonth())
            }
            else -> defaultYearMonth to DateUtils.currentDayOfMonth()
        }
    }
    var selectedYearMonth by rememberSaveable(initialDatePair) { mutableStateOf(initialDatePair.first) }
    var selectedDayOfMonth by rememberSaveable(initialDatePair) { mutableIntStateOf(initialDatePair.second) }
    var showDatePicker by remember { mutableStateOf(false) }

    var merchant by rememberSaveable(existing, prefillFromReceipt, refundPrefillFor) {
        mutableStateOf(existing?.merchantName ?: refundPrefillFor?.merchantName ?: prefillFromReceipt?.merchantName.orEmpty())
    }
    var rawPurpose by rememberSaveable(existing, prefillFromReceipt) {
        mutableStateOf(existing?.rawPurpose ?: prefillFromReceipt?.summary.orEmpty())
    }
    var amountText by rememberSaveable(existing, prefillFromReceipt) {
        val cents = existing?.amountCents ?: prefillFromReceipt?.amountCents ?: 0L
        mutableStateOf(if (cents > 0L) CurrencyUtils.centsToEditText(cents) else "")
    }
    var txType by rememberSaveable(existing, refundPrefillFor) {
        mutableStateOf(existing?.type ?: if (refundPrefillFor != null) TransactionType.REFUND else TransactionType.EXPENSE)
    }
    var showRawPurpose by remember { mutableStateOf(false) }
    var showAllCategoriesPicker by remember { mutableStateOf(false) }
    var showExpenseLinkPicker by remember { mutableStateOf(false) }

    // Choices are keyed on the booking only: a background sync that updates an account (e.g. its balance) or adds
    // one must not reset what the user already picked
    val categoryIdsKey = categories.map { it.id }
    val savingsGoalIdsKey = savingsGoals.map { it.id }
    var accountId by rememberSaveable(existing, refundPrefillFor) {
        mutableLongStateOf(existing?.accountId ?: refundPrefillFor?.accountId ?: accounts.first().id)
    }
    val existingCashAccount = remember(accounts) { CashDepositMatcher.findCashAccount(accounts) }
    val cashOptionId = existingCashAccount?.id ?: CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID
    val cashOptionLabel = existingCashAccount?.name ?: "Bargeld (neu anlegen)"

    fun isCashOption(id: Long?): Boolean {
        if (id == null) return false
        if (id == CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID) return true
        return accounts.firstOrNull { it.id == id }?.let(CashDepositMatcher::isCashAccount) == true
    }

    fun defaultTransferTargetFor(srcId: Long): Long? {
        return if (isCashOption(srcId)) {
            accounts.firstOrNull { !CashDepositMatcher.isCashAccount(it) && it.id != srcId }?.id
                ?: accounts.firstOrNull { it.id != srcId }?.id
        } else {
            cashOptionId.takeIf { it != srcId }
                ?: accounts.firstOrNull { it.id != srcId }?.id
        }
    }

    var transferAccountId by rememberSaveable(existing) {
        val initial = when {
            existing?.isTransferCounterpart == true -> null
            existing?.transferAccountId != null -> existing.transferAccountId
            existing != null -> {
                val ppId = PayPalTransferMatcher.findPayPalAccount(accounts)?.id
                if (ppId != null && PayPalTransferMatcher.looksLikePayPalDebit(existing, ppId)) {
                    ppId
                } else {
                    defaultTransferTargetFor(existing.accountId)
                }
            }
            else -> defaultTransferTargetFor(accounts.first().id)
        }
        mutableStateOf(initial)
    }
    var isManualCashDeposit by rememberSaveable(existing) {
        mutableStateOf(existing?.let(CashDepositMatcher::hasManualCashDepositMarker) ?: false)
    }

    // Partial booking split state ("Teil einer Buchung ändern / aufteilen")
    var showSplitSection by rememberSaveable(existing) { mutableStateOf(false) }
    var splitAmountText by rememberSaveable(existing) { mutableStateOf("") }
    var splitType by rememberSaveable(existing) { mutableStateOf(TransactionType.TRANSFER) }
    var splitTransferTargetId by rememberSaveable(existing) {
        mutableStateOf(defaultTransferTargetFor(existing?.accountId ?: accounts.first().id))
    }
    var splitCategoryId by rememberSaveable(existing) { mutableStateOf<Long?>(null) }
    var splitMerchant by rememberSaveable(existing) { mutableStateOf("") }
    var showSplitCategoryPicker by remember { mutableStateOf(false) }
    var categoryId by rememberSaveable(existing, prefillFromReceipt, categoryIdsKey, refundPrefillFor) {
        val prefillCat = prefillFromReceipt?.suggestedCategoryName?.takeIf { it.isNotBlank() }?.let { name ->
            categories.firstOrNull {
                it.name.equals(name, ignoreCase = true) ||
                    it.name.contains(name, ignoreCase = true)
            }?.id
        }
        mutableStateOf(existing?.categoryId ?: refundPrefillFor?.categoryId ?: prefillCat)
    }
    var rememberRule by remember { mutableStateOf(false) }
    // Set when "Speichern" was tapped with missing name/amount – previously the button silently did nothing
    var showValidationErrors by remember { mutableStateOf(false) }

    // Refund-specific linking & cross-month attribution
    var linkedRefundTxId by rememberSaveable(existing, refundPrefillFor) {
        mutableStateOf(existing?.linkedRefundTxId ?: refundPrefillFor?.id)
    }
    var refundTargetYearMonth by rememberSaveable(existing) { mutableStateOf(existing?.refundTargetYearMonth) }
    // True while the month was only taken over from the linked expense (it then follows a changed link)
    var refundTargetAutoSet by rememberSaveable(existing) { mutableStateOf(false) }

    // Expense allocation mode: SINGLE_MONTH, ANNUAL_SPREAD, CUSTOM_RANGE
    var allocationMode by rememberSaveable(existing) {
        mutableStateOf(existing?.allocationMode ?: ExpenseAllocationMode.SINGLE_MONTH)
    }
    var customSpreadMonths by rememberSaveable(existing) {
        mutableStateOf((existing?.spreadMonthsCount ?: 3).coerceAtLeast(2).toString())
    }
    // Deviating first month of a spread cost (e.g. Semesterbeitrag paid in June for September onwards), null = booking month
    var spreadStartOverride by rememberSaveable(existing) {
        mutableStateOf(
            existing?.spreadStartYearMonth?.takeIf {
                it.isNotBlank() && it != existing.yearMonth &&
                    existing.allocationMode != ExpenseAllocationMode.SINGLE_MONTH
            }
        )
    }
    // Income back payment (e.g. BAföG for past months) spread over several months
    var incomeBackPay by rememberSaveable(existing) {
        mutableStateOf(existing?.type == TransactionType.INCOME && existing.allocationMode == ExpenseAllocationMode.CUSTOM_RANGE)
    }
    var annualFixOption by rememberSaveable(existing) {
        mutableStateOf(
            if (existing?.fixedItemId != null) AnnualFixOption.EXISTING_FIXED
            else AnnualFixOption.WITHOUT_FIXED
        )
    }
    var selectedFixedId by rememberSaveable(existing) {
        mutableStateOf(existing?.fixedItemId)
    }
    var applyFixedRuleToAll by rememberSaveable(existing) {
        mutableStateOf(true)
    }
    var newFixedTitle by rememberSaveable(existing) {
        mutableStateOf(existing?.merchantName.orEmpty())
    }

    // Variable income allocation scope: MONTHLY vs ANNUAL vs SAVINGS_GOAL
    var selectedSavingsGoalId by rememberSaveable(existing, savingsGoalIdsKey) {
        mutableStateOf(existing?.savingsGoalId?.takeIf { id -> savingsGoals.any { it.id == id } })
    }
    var incomeScope by rememberSaveable(existing, savingsGoalIdsKey) {
        val initialScope = when {
            existing?.savingsGoalId != null && savingsGoals.any { it.id == existing.savingsGoalId } ->
                IncomeAllocationScope.SAVINGS_GOAL
            existing?.incomeAllocationScope == IncomeAllocationScope.ANNUAL ->
                IncomeAllocationScope.ANNUAL
            else -> IncomeAllocationScope.MONTHLY
        }
        mutableStateOf(initialScope)
    }

    // Costs of a variable income ("Versand für Verkauf"): they are paid out of it, so it counts net
    var linkedCostIds by rememberSaveable(existing) {
        mutableStateOf(
            existing?.id?.let { id ->
                allTransactions.filter { it.costOfIncomeTxId == id && it.type == TransactionType.EXPENSE }.map { it.id }
            }.orEmpty()
        )
    }
    var costLinksChanged by rememberSaveable(existing) { mutableStateOf(false) }
    var showCostPicker by remember { mutableStateOf(false) }
    val txById = remember(allTransactions) { allTransactions.associateBy { it.id } }

    // "Weitere Optionen" opens by itself when one of its functions is already in use for this booking
    var showMoreOptions by rememberSaveable(existing) {
        mutableStateOf(
            existing != null && (
                (existing.fixedItemId != null && existing.allocationMode != ExpenseAllocationMode.ANNUAL_SPREAD) ||
                    (existing.type == TransactionType.INCOME && existing.allocationMode == ExpenseAllocationMode.CUSTOM_RANGE) ||
                    allTransactions.any {
                        (it.type == TransactionType.REFUND && it.linkedRefundTxId == existing.id && !it.isHidden) ||
                            (it.type == TransactionType.EXPENSE && it.costOfIncomeTxId == existing.id)
                    }
                )
        )
    }

    val compatibleFixedItems = remember(txType, fixedExpenseItems, fixedIncomeItems) {
        when (txType) {
            TransactionType.EXPENSE -> fixedExpenseItems.filter { it.isActive }
            TransactionType.INCOME -> fixedIncomeItems.filter { it.isActive }
            else -> emptyList()
        }
    }
    val activeSelectedFixed = remember(compatibleFixedItems, selectedFixedId) {
        compatibleFixedItems.firstOrNull { it.id == selectedFixedId }
    }
    val parsedAmountCents = remember(amountText) {
        CurrencyUtils.parseEuroInputToCents(amountText) ?: 0L
    }
    val parsedSplitCents = remember(splitAmountText) {
        CurrencyUtils.parseEuroInputToCents(splitAmountText) ?: 0L
    }
    val hasSplitInput = showSplitSection && splitAmountText.isNotBlank()
    val splitAmountInvalid = hasSplitInput && (parsedSplitCents <= 0L || parsedSplitCents >= parsedAmountCents)
    val refundCandidates = remember(allTransactions, existing?.id, merchant, parsedAmountCents, selectedYearMonth, selectedDayOfMonth) {
        buildExpenseLinkCandidates(
            existingTransactions = allTransactions,
            excludeTxId = existing?.id,
            hintMerchant = merchant,
            hintAmountCents = parsedAmountCents,
            referenceDateKey = DateUtils.makeDateKey(selectedYearMonth, selectedDayOfMonth)
        )
    }
    val linkedRefundCandidate = remember(refundCandidates, linkedRefundTxId) {
        linkedRefundTxId?.let { id -> refundCandidates.firstOrNull { it.txId == id } }
    }

    fun syncIncomeScopeForCategory(catId: Long?, type: String) {
        if (type == TransactionType.INCOME &&
            selectedFixedId == null &&
            incomeScope != IncomeAllocationScope.SAVINGS_GOAL &&
            selectedSavingsGoalId == null
        ) {
            val cat = categories.firstOrNull { it.id == catId }
            if (cat != null && cat.isIncome) {
                incomeScope = if (cat.budgetPeriod == BudgetPeriod.ANNUAL) {
                    IncomeAllocationScope.ANNUAL
                } else {
                    IncomeAllocationScope.MONTHLY
                }
            }
        }
    }

    // Confirmation dialog asking whether the amount is already included in the chosen Fixposten or new!
    var pendingFixedConfirmItem by remember { mutableStateOf<FixedItemEntity?>(null) }
    var showDeleteSplitQuestion by remember { mutableStateOf(false) }
    val splitParts = remember(allTransactions, existing?.id) {
        existing?.id?.let { id -> allTransactions.filter { it.splitParentTxId == id } }.orEmpty()
    }

    // Auto-select a newly created category immediately once it appears in the list
    LaunchedEffect(newlyCreatedCategoryId, categories) {
        val newId = newlyCreatedCategoryId ?: return@LaunchedEffect
        if (categories.any { it.id == newId }) {
            categoryId = newId
            syncIncomeScopeForCategory(newId, txType)
            onConsumeNewlyCreatedCategory()
        }
    }

    // Apply AI suggestion reliably every time a new suggestion arrives
    LaunchedEffect(aiState.merchantAiSuggestion?.requestId) {
        val sug = aiState.merchantAiSuggestion ?: return@LaunchedEffect
        if (sug.cleanMerchantName.isNotBlank() && merchant.isBlank()) {
            merchant = sug.cleanMerchantName
        }
        if (sug.matchedCategoryId != null) {
            categoryId = sug.matchedCategoryId
            syncIncomeScopeForCategory(sug.matchedCategoryId, txType)
        } else if (!sug.needsManualInput && sug.suggestedCategoryName.isNotBlank()) {
            categories.firstOrNull {
                it.name.equals(sug.suggestedCategoryName, ignoreCase = true) ||
                    it.name.contains(sug.suggestedCategoryName, ignoreCase = true) ||
                    sug.suggestedCategoryName.contains(it.name, ignoreCase = true)
            }?.let {
                categoryId = it.id
                syncIncomeScopeForCategory(it.id, txType)
            }
        }
    }

    fun executeSave(fixedAdjustmentCents: Long? = null) {
        val cents = CurrencyUtils.parseEuroInputToCents(amountText) ?: return
        if (cents <= 0L || (txType != TransactionType.TRANSFER && merchant.isBlank())) return
        if (hasSplitInput && (parsedSplitCents <= 0L || parsedSplitCents >= cents)) return

        val finalSplitSpec = if (showSplitSection && parsedSplitCents in 1L until cents) {
            TransactionSplitSpec(
                splitAmountCents = parsedSplitCents,
                splitType = splitType,
                splitMerchantName = splitMerchant.trim(),
                splitCategoryId = if (splitType == TransactionType.TRANSFER) null else splitCategoryId,
                splitTransferTargetAccountId = if (splitType == TransactionType.TRANSFER) {
                    splitTransferTargetId?.takeIf { it != accountId } ?: defaultTransferTargetFor(accountId)
                } else null
            )
        } else null

        val finalFixedId = when (txType) {
            TransactionType.INCOME -> activeSelectedFixed?.id
            TransactionType.EXPENSE -> when (allocationMode) {
                ExpenseAllocationMode.ANNUAL_SPREAD -> {
                    if (annualFixOption == AnnualFixOption.EXISTING_FIXED) activeSelectedFixed?.id else null
                }
                // Semi-annual/quarterly Fixposten are stored as CUSTOM_RANGE and must keep their link when edited
                else -> activeSelectedFixed?.id
            }
            else -> null
        }
        val createFixedTitle = if (txType == TransactionType.EXPENSE &&
            allocationMode == ExpenseAllocationMode.ANNUAL_SPREAD &&
            annualFixOption == AnnualFixOption.NEW_FIXED
        ) {
            newFixedTitle.ifBlank { merchant }
        } else null

        val finalLinkedRefundId = if (txType == TransactionType.REFUND) linkedRefundTxId else null
        val finalRefundTargetYm = if (txType == TransactionType.REFUND && linkedRefundCandidate?.spread == null) {
            refundTargetYearMonth?.takeIf { it.isNotBlank() && it != selectedYearMonth }
        } else null
        val isIncomeBackPay = txType == TransactionType.INCOME &&
            incomeBackPay &&
            !(activeSelectedFixed == null && incomeScope == IncomeAllocationScope.SAVINGS_GOAL)
        val finalApplyFixedRule = (finalFixedId != null || createFixedTitle != null) && applyFixedRuleToAll
        val finalSavingsGoalId = if (
            txType == TransactionType.INCOME &&
            finalFixedId == null &&
            incomeScope == IncomeAllocationScope.SAVINGS_GOAL
        ) {
            selectedSavingsGoalId
        } else null
        val finalIncomeScope = if (finalSavingsGoalId != null) {
            IncomeAllocationScope.SAVINGS_GOAL
        } else if (incomeScope == IncomeAllocationScope.SAVINGS_GOAL) {
            IncomeAllocationScope.MONTHLY
        } else {
            incomeScope
        }
        val finalTransferTargetId = if (txType == TransactionType.TRANSFER) {
            if (existing?.isTransferCounterpart == true && existing.accountId == accountId && transferAccountId == null) {
                null
            } else {
                transferAccountId?.takeIf { it != accountId } ?: defaultTransferTargetFor(accountId)
            }
        } else null
        val finalManualCashDeposit = txType == TransactionType.INCOME &&
            !isCashOption(accountId) &&
            isManualCashDeposit

        onClearAiSuggestion()
        onSave(
            merchant,
            rawPurpose,
            cents,
            txType,
            selectedYearMonth,
            selectedDayOfMonth,
            accountId,
            if (txType == TransactionType.TRANSFER) null else categoryId,
            when {
                txType == TransactionType.EXPENSE -> allocationMode
                isIncomeBackPay -> ExpenseAllocationMode.CUSTOM_RANGE
                else -> ExpenseAllocationMode.SINGLE_MONTH
            },
            // Validated before saving (2–60, back pay 1–60); the fallback only covers modes that ignore the count
            customSpreadMonths.toIntOrNull()?.takeIf { it in (if (isIncomeBackPay) 1 else 2)..60 } ?: 3,
            finalIncomeScope,
            finalFixedId,
            if (txType == TransactionType.TRANSFER) false else rememberRule,
            fixedAdjustmentCents,
            createFixedTitle,
            finalLinkedRefundId,
            finalRefundTargetYm,
            finalApplyFixedRule,
            if (txType == TransactionType.INCOME && !isIncomeBackPay) null else spreadStartOverride,
            finalSavingsGoalId,
            finalTransferTargetId,
            finalManualCashDeposit,
            finalSplitSpec,
            linkedCostIds.takeIf { costLinksChanged && txType == TransactionType.INCOME && finalFixedId == null }
        )
    }

    val selectedCatObj = categories.firstOrNull { it.id == categoryId }

    SafeAppDialog(
        onDismissRequest = {
            onClearAiSuggestion()
            onDismiss()
        },
        modifier = Modifier.testTag("transaction_edit_dialog")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Pinned Header
            Text(
                text = if (existing == null) "Neue Buchung" else "Buchung bearbeiten",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 10.dp)
            )

                // Scrollable Body (never pushes bottom action buttons off-screen!)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Primary Types: Ausgabe | Einnahme | Rückzahlung
                    ChoiceDropdown(
                        label = "Art der Buchung",
                        options = listOf(
                            DropdownOption(TransactionType.EXPENSE, "Ausgabe", "tx_type_expense"),
                            DropdownOption(TransactionType.INCOME, "Einnahme", "tx_type_income"),
                            DropdownOption(TransactionType.REFUND, "Rückzahlung", "tx_type_refund"),
                            DropdownOption(TransactionType.TRANSFER, "Umbuchung", "tx_type_transfer")
                        ),
                        selected = txType,
                        onSelect = { newType ->
                            txType = newType
                            when (newType) {
                                TransactionType.EXPENSE -> {
                                    if (selectedFixedId != null && fixedExpenseItems.none { it.id == selectedFixedId }) {
                                        selectedFixedId = null
                                    }
                                }
                                TransactionType.INCOME -> {
                                    if (selectedFixedId != null && fixedIncomeItems.none { it.id == selectedFixedId }) {
                                        selectedFixedId = null
                                    }
                                    syncIncomeScopeForCategory(categoryId, TransactionType.INCOME)
                                }
                                TransactionType.REFUND -> {
                                    selectedFixedId = null
                                    val currentCat = categories.firstOrNull { it.id == categoryId }
                                    if (currentCat != null && currentCat.isIncome) {
                                        categoryId = refundCandidates.firstOrNull {
                                            it.merchantName.equals(merchant.trim(), ignoreCase = true)
                                        }?.categoryId
                                    }
                                }
                                else -> {
                                    selectedFixedId = null
                                    if (transferAccountId == null && !(existing?.isTransferCounterpart == true && existing.accountId == accountId)) {
                                        transferAccountId = defaultTransferTargetFor(accountId)
                                    }
                                }
                            }
                        },
                        fieldTestTag = "tx_type_dropdown"
                    )

                    if (txType == TransactionType.TRANSFER) {
                        val firstNonCashId = accounts.firstOrNull { !CashDepositMatcher.isCashAccount(it) }?.id
                            ?: accounts.firstOrNull()?.id ?: accountId
                        val isCashWithdrawalPreset = !isCashOption(accountId) && isCashOption(transferAccountId)
                        val isCashToAccountPreset = isCashOption(accountId) && transferAccountId != null && !isCashOption(transferAccountId)
                        ChoiceDropdown(
                            label = "Vorlage (optional)",
                            placeholder = "Keine Vorlage",
                            options = listOf(
                                DropdownOption("CASH_WITHDRAWAL", "Geld abheben (→ Bargeld)", "tx_preset_cash_withdrawal"),
                                DropdownOption("CASH_TO_ACCOUNT", "Bargeld → Konto", "tx_preset_cash_to_account")
                            ),
                            selected = when {
                                isCashWithdrawalPreset -> "CASH_WITHDRAWAL"
                                isCashToAccountPreset -> "CASH_TO_ACCOUNT"
                                else -> null
                            },
                            onSelect = { preset ->
                                if (preset == "CASH_WITHDRAWAL") {
                                    if (isCashOption(accountId)) {
                                        accountId = firstNonCashId
                                    }
                                    transferAccountId = cashOptionId
                                } else {
                                    val targetBank = if (!isCashOption(accountId)) accountId else firstNonCashId
                                    accountId = cashOptionId
                                    transferAccountId = targetBank.takeIf { it != cashOptionId } ?: defaultTransferTargetFor(cashOptionId)
                                }
                            },
                            fieldTestTag = "tx_preset_dropdown"
                        )
                    }

                    // Merchant & Amount
                    val merchantInvalid = showValidationErrors && txType != TransactionType.TRANSFER && merchant.isBlank()
                    OutlinedTextField(
                        value = merchant,
                        onValueChange = { merchant = it },
                        label = {
                            Text(
                                if (txType == TransactionType.TRANSFER) {
                                    "Titel / Bezeichnung (optional, frei wählbar)"
                                } else {
                                    "Händler / Name"
                                }
                            )
                        },
                        placeholder = if (txType == TransactionType.TRANSFER) {
                            { Text("Leer = automatisch (z. B. Geld abheben)") }
                        } else null,
                        isError = merchantInvalid,
                        supportingText = if (merchantInvalid) {
                            { Text("Bitte einen Händler oder Namen eingeben") }
                        } else if (txType == TransactionType.TRANSFER) {
                            { Text("Kein bestimmter Begriff wie „Bargeld“ im Titel nötig") }
                        } else null,
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("tx_merchant_input")
                    )

                    val amountInvalid = showValidationErrors && parsedAmountCents <= 0L
                    OutlinedTextField(
                        value = amountText,
                        onValueChange = { amountText = it },
                        label = { Text("Betrag (€)") },
                        isError = amountInvalid,
                        supportingText = if (amountInvalid) {
                            { Text("Bitte einen gültigen Betrag größer 0 eingeben (z. B. 12,50)") }
                        } else if (existing == null) {
                            { Text("Ganze Euro reichen – wird beim CSV-Import automatisch centgenau abgeglichen") }
                        } else null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("tx_amount_input")
                    )

                    // Selectable Transaction Date (Berlin timezone, M3 DatePicker)
                    val formattedDate = DateUtils.formatDateGerman(
                        DateUtils.makeDateKey(selectedYearMonth, selectedDayOfMonth)
                    )
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showDatePicker = true }
                            .testTag("tx_date_picker_btn")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CalendarToday,
                                contentDescription = "Datum wählen",
                                tint = ext.accentText,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Buchungsdatum",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = formattedDate,
                                    style = MaterialTheme.typography.titleSmall
                                )
                            }
                            Text(
                                text = "Ändern",
                                style = MaterialTheme.typography.labelMedium,
                                color = ext.accentText,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    // Category section with working AI auto-categorize + full Category Picker
                    if (txType != TransactionType.TRANSFER) {
                    Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            if (aiEnabled) OutlinedButton(
                                onClick = { onAutoCategorize(merchant, rawPurpose) },
                                enabled = (merchant.isNotBlank() || rawPurpose.isNotBlank()) && !aiState.isCategorizingMerchant,
                                modifier = Modifier.testTag("tx_ai_categorize_btn")
                            ) {
                                if (aiState.isCategorizingMerchant) {
                                    CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (webSearchEnabled) "Suche online…" else "KI prüft…")
                                } else {
                                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (webSearchEnabled) "Online erkennen (Google)" else "Mit KI erkennen")
                                }
                            }
                            TextButton(
                                onClick = { onOpenQuickAddCategory(txType == TransactionType.INCOME) },
                                modifier = Modifier.testTag("tx_create_category_btn")
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Neue Kategorie")
                            }
                        }

                        aiState.merchantAiSuggestion?.let { sug ->
                            val isManual = sug.needsManualInput && sug.matchedCategoryId == null
                            val tint = if (isManual) ext.warning else ext.positive
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = tint.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, tint.copy(alpha = 0.4f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = if (isManual) {
                                        "Nicht eindeutig erkannt – bitte Kategorie auswählen (${sug.reason})."
                                    } else {
                                        "Erkannt: ${sug.suggestedCategoryName}${if (sug.reason.isNotBlank()) " · ${sug.reason}" else ""}"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tint,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                )
                            }
                        }
                        aiState.merchantAiError?.let { err ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = ext.negative.copy(alpha = 0.12f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    err,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ext.negative,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                )
                            }
                        }

                        // Prominent Category Selector Row (opens full CategoryPickerDialog with ALL categories!)
                        Text("Kategorie", style = MaterialTheme.typography.labelLarge)
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            border = BorderStroke(
                                1.dp,
                                if (selectedCatObj == null) ext.warning.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showAllCategoriesPicker = true }
                                .testTag("tx_category_selector_btn")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (selectedCatObj != null) {
                                    CategoryIconBadge(
                                        iconKey = selectedCatObj.iconKey,
                                        colorHex = selectedCatObj.colorHex,
                                        size = 30.dp,
                                        iconSize = 16.dp
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = selectedCatObj.name,
                                            style = MaterialTheme.typography.titleSmall
                                        )
                                        if (selectedCatObj.budgetPeriod == BudgetPeriod.ANNUAL) {
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = MaterialTheme.colorScheme.tertiaryContainer
                                            ) {
                                                Text(
                                                    text = "Jahresbudget",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    Text(
                                        text = "Kategorie auswählen (alle anzeigen)",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = ext.warning,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Icon(
                                    Icons.Rounded.KeyboardArrowDown,
                                    contentDescription = "Alle Kategorien öffnen",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        if (txType == TransactionType.REFUND) {
                            Text(
                                text = "Rückzahlung wird mit der gewählten Kategorie verrechnet (optional mit Original-Ausgabe & Kaufmonat verknüpfbar).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else if (selectedCatObj != null &&
                            ((txType == TransactionType.EXPENSE && selectedCatObj.isIncome) ||
                                (txType == TransactionType.INCOME && !selectedCatObj.isIncome))
                        ) {
                            Text(
                                text = "Gegenteilige Buchung in „${selectedCatObj.name}“ – wird automatisch netto mit den Buchungen dieser Kategorie verrechnet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ext.accentText
                            )
                        }

                        if (existing?.isCategoryManual == true && existing.categoryId != null && !rememberRule) {
                            Text(
                                text = "Manuell zugewiesen – bleibt erhalten, auch wenn die gelernte Händler-Kategorie geändert wird.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ext.accentText
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clickable { rememberRule = !rememberRule }
                        ) {
                            Checkbox(checked = rememberRule, onCheckedChange = { rememberRule = it })
                            Column {
                                Text("Kategorie für diesen Anbieter merken", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    text = if (rememberRule) {
                                        "Aktualisiert auch andere nicht-manuelle Buchungen dieses Anbieters"
                                    } else {
                                        "Nur für diese Buchung speichern (geschützt vor Händler-Regeln)"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        if (txType == TransactionType.REFUND) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            ExpenseLinkSelectorRow(
                                linkedCandidate = linkedRefundCandidate,
                                onOpenPicker = { showExpenseLinkPicker = true },
                                onClear = {
                                    linkedRefundTxId = null
                                    refundTargetAfterLinkChange(refundTargetYearMonth, refundTargetAutoSet, null, selectedYearMonth)
                                        .let { (month, auto) -> refundTargetYearMonth = month; refundTargetAutoSet = auto }
                                }
                            )
                            RefundAttributionSection(
                                bookingYearMonth = selectedYearMonth,
                                linkedCandidate = linkedRefundCandidate,
                                selectedTargetYearMonth = refundTargetYearMonth,
                                onSelectTargetYearMonth = {
                                    refundTargetYearMonth = it
                                    refundTargetAutoSet = false
                                }
                            )
                        }

                    }

                    // This expense is a cost of an income: only shown here, linked and released in the income's dialog
                    val costOfIncome = existing
                        ?.takeIf { txType == TransactionType.EXPENSE && it.type == TransactionType.EXPENSE }
                        ?.costOfIncomeTxId
                        ?.let { txById[it] }
                        ?.takeIf { it.type == TransactionType.INCOME }
                    if (costOfIncome != null) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text(
                            text = "Kosten von: ${costOfIncome.merchantName} (${CurrencyUtils.formatEuro(costOfIncome.amountCents)}, " +
                                "${DateUtils.formatDateGerman(costOfIncome.dateKey)}) – wird von dieser Einnahme abgezogen und zählt " +
                                "nicht als eigene Ausgabe. Lösen kannst du das in der Einnahme.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.accentText,
                            modifier = Modifier.testTag("tx_cost_of_income_info")
                        )
                    }

                    // Account selection (single account vs. Transfer source -> target)
                    if (txType == TransactionType.TRANSFER) {
                        val allSourceOptions = buildList {
                            accounts.forEach { add(it.id to it.name) }
                            if (existingCashAccount == null) {
                                add(CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID to cashOptionLabel)
                            }
                        }
                        ChoiceDropdown(
                            label = "Von Konto",
                            placeholder = "Konto wählen",
                            options = allSourceOptions.map { (optId, optName) ->
                                DropdownOption(optId, optName, "tx_source_account_$optId")
                            },
                            selected = accountId,
                            onSelect = { optId ->
                                accountId = optId
                                if (transferAccountId == optId || transferAccountId == null) {
                                    transferAccountId = defaultTransferTargetFor(optId)
                                }
                            },
                            fieldTestTag = "tx_source_account_dropdown"
                        )

                        val targetOptions = allSourceOptions.filter { it.first != accountId }
                        ChoiceDropdown(
                            label = "Auf Zielkonto",
                            placeholder = "Zielkonto wählen",
                            options = targetOptions.map { (optId, optName) ->
                                DropdownOption(optId, optName, "tx_target_account_$optId")
                            },
                            selected = transferAccountId,
                            onSelect = { optId -> transferAccountId = optId },
                            fieldTestTag = "tx_target_account_dropdown"
                        )
                        if (existing?.isTransferCounterpart == true && transferAccountId == null) {
                            Text(
                                text = "Eingangsseite einer Umbuchung auf diesem Konto (wähle nur dann ein Zielkonto, wenn du die Richtung ändern möchtest).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Text(
                                text = "Zieht den Betrag vom Quellkonto ab und schreibt ihn dem Zielkonto gut (neutral für Einkommen & Ausgaben).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        ChoiceDropdown(
                            label = "Konto",
                            placeholder = "Konto wählen",
                            options = accounts.map { acc -> DropdownOption(acc.id, acc.name, "tx_account_${acc.id}") },
                            selected = accountId,
                            onSelect = { accId ->
                                accountId = accId
                                if (splitTransferTargetId == accId) {
                                    splitTransferTargetId = defaultTransferTargetFor(accId)
                                }
                            },
                            fieldTestTag = "tx_account_dropdown"
                        )

                        if (txType == TransactionType.INCOME &&
                            existing?.externalHash.isNullOrBlank() &&
                            !isCashOption(accountId)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { isManualCashDeposit = !isManualCashDeposit }
                            ) {
                                Checkbox(
                                    checked = isManualCashDeposit,
                                    onCheckedChange = { isManualCashDeposit = it },
                                    modifier = Modifier.testTag("tx_manual_cash_deposit_checkbox")
                                )
                                Column {
                                    Text(
                                        text = "Aus Bargeld eingezahlt (mit Bargeld-Konto verrechnen)",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Text(
                                        text = "Zieht vorhandenes Bargeld automatisch ab – auch ohne „Bargeld“ im Titel",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }


                    // Expense distribution: Month / Year (with or without Fixposten!) / Variable Period
                    if (txType == TransactionType.EXPENSE) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        ChoiceDropdown(
                            label = "Kostenverteilung (jederzeit änderbar)",
                            options = listOf(
                                DropdownOption(ExpenseAllocationMode.SINGLE_MONTH, "Diesen Monat"),
                                DropdownOption(ExpenseAllocationMode.ANNUAL_SPREAD, "Aufs Jahr"),
                                DropdownOption(ExpenseAllocationMode.CUSTOM_RANGE, "Variabler Zeitraum")
                            ),
                            selected = allocationMode,
                            onSelect = { allocationMode = it },
                            fieldTestTag = "tx_allocation_dropdown"
                        )

                        if (allocationMode == ExpenseAllocationMode.CUSTOM_RANGE) {
                            OutlinedTextField(
                                value = customSpreadMonths,
                                onValueChange = { customSpreadMonths = it.filter { ch -> ch.isDigit() }.take(3) },
                                label = { Text("Auf wie viele Monate verteilen? (z. B. 3 oder 6)") },
                                isError = showValidationErrors && !isValidSpreadMonths(customSpreadMonths),
                                supportingText = if (showValidationErrors && !isValidSpreadMonths(customSpreadMonths)) {
                                    { Text("Bitte 2 bis 60 Monate angeben") }
                                } else null,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        if (allocationMode == ExpenseAllocationMode.ANNUAL_SPREAD) {
                            ChoiceDropdown(
                                label = "Jahresumlage",
                                options = buildList {
                                    add(DropdownOption(AnnualFixOption.WITHOUT_FIXED, "Nur aufs Jahr umlegen (ohne Fixposten, z. B. Urlaub)"))
                                    if (fixedExpenseItems.isNotEmpty()) {
                                        add(DropdownOption(AnnualFixOption.EXISTING_FIXED, "Bestehenden Fixposten auswählen"))
                                    }
                                    add(DropdownOption(AnnualFixOption.NEW_FIXED, "Neuen Jahres-Fixposten erstellen"))
                                },
                                selected = annualFixOption,
                                onSelect = { option ->
                                    annualFixOption = option
                                    if (option == AnnualFixOption.EXISTING_FIXED && selectedFixedId == null) {
                                        selectedFixedId = fixedExpenseItems.firstOrNull()?.id
                                    }
                                },
                                fieldTestTag = "tx_annual_option_dropdown"
                            )

                            if (annualFixOption == AnnualFixOption.EXISTING_FIXED && fixedExpenseItems.isNotEmpty()) {
                                FixedItemDropdown(
                                    items = fixedExpenseItems,
                                    selected = fixedExpenseItems.firstOrNull { it.id == selectedFixedId },
                                    allowNone = false,
                                    onSelect = { fix -> selectedFixedId = fix?.id },
                                    fieldTestTag = "tx_annual_fixed_dropdown"
                                )
                            }

                            if (annualFixOption == AnnualFixOption.NEW_FIXED) {
                                OutlinedTextField(
                                    value = newFixedTitle,
                                    onValueChange = { newFixedTitle = it },
                                    label = { Text("Name des neuen Jahres-Fixpostens") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            if ((annualFixOption == AnnualFixOption.EXISTING_FIXED && activeSelectedFixed != null) ||
                                annualFixOption == AnnualFixOption.NEW_FIXED
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.clickable { applyFixedRuleToAll = !applyFixedRuleToAll }
                                ) {
                                    Checkbox(
                                        checked = applyFixedRuleToAll,
                                        onCheckedChange = { applyFixedRuleToAll = it },
                                        modifier = Modifier.testTag("tx_apply_fixed_rule_annual_checkbox")
                                    )
                                    Text(
                                        "Für alle regelmäßigen Buchungen dieses Anbieters übernehmen",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }
                    }


                    // First month of the spread – the payment month isn't always the first month it is meant for
                    val isSpreadByFixed = allocationMode == ExpenseAllocationMode.SINGLE_MONTH &&
                        activeSelectedFixed != null && activeSelectedFixed.interval != BillingInterval.MONTHLY
                    if (txType == TransactionType.EXPENSE &&
                        (allocationMode != ExpenseAllocationMode.SINGLE_MONTH || isSpreadByFixed)
                    ) {
                        val spreadStart = spreadStartOverride ?: selectedYearMonth
                        fun moveStart(delta: Int) {
                            spreadStartOverride = DateUtils.addMonths(spreadStart, delta).takeIf { it != selectedYearMonth }
                        }
                        Text("Verteilen ab", style = MaterialTheme.typography.labelLarge)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(
                                onClick = { moveStart(-1) },
                                modifier = Modifier.testTag("tx_spread_start_prev")
                            ) { Text("−") }
                            Text(
                                text = DateUtils.formatMonthYearGerman(spreadStart),
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier
                                    .padding(horizontal = 12.dp)
                                    .testTag("tx_spread_start_label")
                            )
                            OutlinedButton(
                                onClick = { moveStart(1) },
                                modifier = Modifier.testTag("tx_spread_start_next")
                            ) { Text("+") }
                        }
                        Text(
                            "Erster Monat, für den die Zahlung gilt. Der Kontostand ändert sich am Buchungsdatum.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }


                    // Variable Income allocation scope (Month vs Year vs Savings Goal) – hidden when linked to a fixed income
                    if (txType == TransactionType.INCOME && activeSelectedFixed == null) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        ChoiceDropdown(
                            label = "Einkommen zuordnen auf",
                            options = buildList {
                                add(DropdownOption(IncomeAllocationScope.MONTHLY, "Monatsbudget", "tx_income_scope_monthly"))
                                add(DropdownOption(IncomeAllocationScope.ANNUAL, "Jahresbudget (Freies Geld)", "tx_income_scope_annual"))
                                if (savingsGoals.isNotEmpty()) {
                                    add(DropdownOption(IncomeAllocationScope.SAVINGS_GOAL, "Sparziel", "tx_income_scope_savings_goal"))
                                }
                            },
                            selected = incomeScope,
                            onSelect = { scope ->
                                incomeScope = scope
                                if (scope == IncomeAllocationScope.SAVINGS_GOAL) {
                                    if (selectedSavingsGoalId == null) {
                                        selectedSavingsGoalId = savingsGoals.first().id
                                    }
                                } else {
                                    selectedSavingsGoalId = null
                                }
                            },
                            fieldTestTag = "tx_income_scope_dropdown"
                        )
                        if (incomeScope == IncomeAllocationScope.SAVINGS_GOAL && savingsGoals.isNotEmpty()) {
                            ChoiceDropdown(
                                label = "Ziel-Sparziel",
                                placeholder = "Sparziel wählen",
                                options = savingsGoals.map { goal ->
                                    DropdownOption(
                                        goal.id,
                                        "${goal.name} (${CurrencyUtils.formatEuroCompact(goal.currentCents)} / ${CurrencyUtils.formatEuroCompact(goal.targetCents)})",
                                        "tx_savings_goal_chip_${goal.id}"
                                    )
                                },
                                selected = selectedSavingsGoalId,
                                onSelect = { selectedSavingsGoalId = it },
                                fieldTestTag = "tx_savings_goal_dropdown"
                            )
                            Text(
                                text = "Erhöht direkt dein gewähltes Sparziel und den Kontostand, fließt aber nicht ins freie Ausgabebudget.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ext.accentText
                            )
                        }

                    }

                    // Expandable Original Bank Purpose Text (hidden by default to keep UI clean!)
                    if (rawPurpose.isNotBlank()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showRawPurpose = !showRawPurpose }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Original-Überweisungstext anzeigen",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                if (showRawPurpose) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        AnimatedVisibility(visible = showRawPurpose) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                            ) {
                                Text(
                                    text = rawPurpose,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                    }

                    val savingsGoalChosen = activeSelectedFixed == null && incomeScope == IncomeAllocationScope.SAVINGS_GOAL
                    // Rarely used functions sit behind one toggle to keep the dialog short
                    val linkedRefundCount = existing
                        ?.takeIf { it.type == TransactionType.EXPENSE && txType == TransactionType.EXPENSE }
                        ?.let { exp ->
                            allTransactions.count {
                                it.type == TransactionType.REFUND && it.linkedRefundTxId == exp.id && !it.isHidden
                            }
                        } ?: 0
                    val fixedLinkAvailable = compatibleFixedItems.isNotEmpty() && (
                        txType == TransactionType.INCOME ||
                            (txType == TransactionType.EXPENSE && allocationMode != ExpenseAllocationMode.ANNUAL_SPREAD)
                        )
                    val moreOptionsContent = buildList {
                        if (existing != null && existing.type == TransactionType.EXPENSE &&
                            txType == TransactionType.EXPENSE && onCreateRefundFor != null
                        ) add("Rückzahlungen")
                        if (fixedLinkAvailable) add(if (txType == TransactionType.INCOME) "Feste Einnahme" else "Fixkosten")
                        if (txType == TransactionType.INCOME && !savingsGoalChosen) add("Nachzahlung")
                        if (txType == TransactionType.INCOME && activeSelectedFixed == null) add("Kosten abziehen")
                        add("Aufteilen")
                    }
                    val moreOptionsActive = buildList {
                        if (linkedRefundCount > 0) add(if (linkedRefundCount == 1) "1 Rückzahlung" else "$linkedRefundCount Rückzahlungen")
                        if (fixedLinkAvailable && activeSelectedFixed != null) {
                            add(if (txType == TransactionType.INCOME) "feste Einnahme verknüpft" else "Fixkosten verknüpft")
                        }
                        if (txType == TransactionType.INCOME && !savingsGoalChosen && incomeBackPay) add("Nachzahlung")
                        if (txType == TransactionType.INCOME && activeSelectedFixed == null && linkedCostIds.isNotEmpty()) {
                            add("Kosten abgezogen")
                        }
                        if (hasSplitInput) add("Aufteilung")
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showMoreOptions = !showMoreOptions }
                            .padding(vertical = 4.dp)
                            .testTag("tx_more_options_toggle"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Weitere Optionen",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(
                                text = if (moreOptionsActive.isNotEmpty()) {
                                    "Aktiv: " + moreOptionsActive.joinToString(", ")
                                } else {
                                    moreOptionsContent.joinToString(" · ")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (moreOptionsActive.isNotEmpty()) ext.accentText else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            if (showMoreOptions) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    AnimatedVisibility(visible = showMoreOptions) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            // Refunds of this purchase + shortcut to record a new one
                            if (existing != null && existing.type == TransactionType.EXPENSE &&
                                txType == TransactionType.EXPENSE && onCreateRefundFor != null
                            ) {
                                val linkedRefunds = allTransactions
                                    .filter { it.type == TransactionType.REFUND && it.linkedRefundTxId == existing.id && !it.isHidden }
                                    .sortedBy { it.dateKey }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Text("Rückzahlungen", style = MaterialTheme.typography.labelLarge)
                                if (linkedRefunds.isEmpty()) {
                                    Text(
                                        text = "Noch keine Rückzahlung mit dieser Ausgabe verknüpft.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    linkedRefunds.forEach { refund ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "${refund.merchantName} · ${DateUtils.formatDateGerman(refund.dateKey)}",
                                                style = MaterialTheme.typography.bodySmall,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Text(
                                                text = "+${CurrencyUtils.formatEuro(refund.amountCents)}",
                                                style = MaterialTheme.typography.labelLarge,
                                                color = ext.positive
                                            )
                                        }
                                    }
                                    val refundedSum = linkedRefunds.sumOf { it.amountCents }
                                    Text(
                                        text = "${CurrencyUtils.formatEuro(minOf(refundedSum, existing.amountCents))} von ${CurrencyUtils.formatEuro(existing.amountCents)} erstattet" +
                                            if (refundedSum > existing.amountCents) {
                                                " · ${CurrencyUtils.formatEuro(refundedSum - existing.amountCents)} darüber zählen als Einnahme"
                                            } else "",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        onClearAiSuggestion()
                                        onCreateRefundFor(existing)
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("tx_create_refund_btn")
                                ) {
                                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Rückzahlung erfassen")
                                }
                            }

                            // Universal Fixposten linking for BOTH fixed incomes & normal fixed expenses
                            val showDirectFixedSection = compatibleFixedItems.isNotEmpty() && (
                                txType == TransactionType.INCOME ||
                                    (txType == TransactionType.EXPENSE && allocationMode != ExpenseAllocationMode.ANNUAL_SPREAD)
                                )
                            if (showDirectFixedSection) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Text(
                                    text = if (txType == TransactionType.INCOME) {
                                        "Mit fester Einnahme verknüpfen (optional)"
                                    } else {
                                        "Mit Fixkosten verknüpfen (optional)"
                                    },
                                    style = MaterialTheme.typography.labelLarge
                                )
                                FixedItemDropdown(
                                    items = compatibleFixedItems,
                                    selected = activeSelectedFixed,
                                    allowNone = true,
                                    onSelect = { fix ->
                                        selectedFixedId = fix?.id
                                        if (fix != null) {
                                            if (categoryId == null && fix.categoryId != null) {
                                                categoryId = fix.categoryId
                                            }
                                            if (merchant.isBlank()) {
                                                merchant = fix.providerName.ifBlank { fix.title }
                                            }
                                        }
                                    },
                                    fieldTestTag = "tx_fixed_link_dropdown"
                                )

                                if (activeSelectedFixed != null) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { applyFixedRuleToAll = !applyFixedRuleToAll }
                                    ) {
                                        Checkbox(
                                            checked = applyFixedRuleToAll,
                                            onCheckedChange = { applyFixedRuleToAll = it },
                                            modifier = Modifier.testTag("tx_apply_fixed_rule_checkbox")
                                        )
                                        Text(
                                            text = "Für alle regelmäßigen Buchungen dieses Anbieters übernehmen",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }

                                    val amountDiffers = parsedAmountCents > 0L && parsedAmountCents != activeSelectedFixed.amountCents
                                    val dayDiffers = selectedDayOfMonth != activeSelectedFixed.dayOfMonth
                                    if (amountDiffers || dayDiffers) {
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                if (amountDiffers) {
                                                    Text(
                                                        text = "Für ${DateUtils.formatMonthYearGerman(selectedYearMonth)} zählt dein tatsächlicher Betrag (${CurrencyUtils.formatEuro(parsedAmountCents)}) statt des Planwerts (${CurrencyUtils.formatEuro(activeSelectedFixed.amountCents)}).",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                                    )
                                                }
                                                if (dayDiffers) {
                                                    Text(
                                                        text = "Plantag von „${activeSelectedFixed.title}“ wird automatisch vom ${activeSelectedFixed.dayOfMonth}. auf den ${selectedDayOfMonth}. aktualisiert.",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            // Back payment: income meant for several (past) months, e.g. BAföG paid later for Sep + Oct
                            if (txType == TransactionType.INCOME && !savingsGoalChosen) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { incomeBackPay = !incomeBackPay }
                                        .testTag("tx_income_backpay_toggle")
                                ) {
                                    Checkbox(checked = incomeBackPay, onCheckedChange = { incomeBackPay = it })
                                    Column {
                                        Text("Nachzahlung – auf mehrere Monate verteilen", style = MaterialTheme.typography.bodyMedium)
                                        Text(
                                            "Zählt anteilig in den Monaten, für die sie gilt (auch rückwirkend).",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                if (incomeBackPay) {
                                    val backPayCount = if (isValidBackPayMonths(customSpreadMonths)) {
                                        customSpreadMonths.toInt().coerceAtMost(60)
                                    } else {
                                        0
                                    }
                                    val backPayStart = spreadStartOverride ?: selectedYearMonth
                                    OutlinedTextField(
                                        value = customSpreadMonths,
                                        onValueChange = { customSpreadMonths = it.filter { ch -> ch.isDigit() }.take(2) },
                                        label = { Text("Für wie viele Monate?") },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        singleLine = true,
                                        isError = backPayCount <= 0,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("tx_income_backpay_months")
                                    )
                                    Text("Erster Monat", style = MaterialTheme.typography.labelLarge)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        OutlinedButton(
                                            onClick = {
                                                spreadStartOverride = DateUtils.addMonths(backPayStart, -1).takeIf { it != selectedYearMonth }
                                            },
                                            modifier = Modifier.testTag("tx_income_backpay_start_prev")
                                        ) { Text("−") }
                                        Text(
                                            text = DateUtils.formatMonthYearGerman(backPayStart),
                                            style = MaterialTheme.typography.titleSmall,
                                            modifier = Modifier
                                                .padding(horizontal = 12.dp)
                                                .testTag("tx_income_backpay_start_label")
                                        )
                                        OutlinedButton(
                                            onClick = {
                                                spreadStartOverride = DateUtils.addMonths(backPayStart, 1).takeIf { it != selectedYearMonth }
                                            },
                                            modifier = Modifier.testTag("tx_income_backpay_start_next")
                                        ) { Text("+") }
                                    }
                                    if (backPayCount > 0 && parsedAmountCents > 0L) {
                                        val lastYm = DateUtils.addMonths(backPayStart, backPayCount - 1)
                                        val perMonth = parsedAmountCents / backPayCount
                                        Text(
                                            text = "Je ${CurrencyUtils.formatEuro(perMonth)} in " +
                                                if (backPayCount == 1) DateUtils.formatMonthYearGerman(backPayStart)
                                                else "${DateUtils.formatMonthYearGerman(backPayStart)} – ${DateUtils.formatMonthYearGerman(lastYm)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ext.accentText
                                        )
                                    }
                                    if (activeSelectedFixed != null) {
                                        Text(
                                            text = "Ersetzt in diesen Monaten den geplanten Wert von „${activeSelectedFixed.title}“ (${CurrencyUtils.formatEuro(activeSelectedFixed.amountCents)}).",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Text(
                                        "Der Kontostand ändert sich am Buchungsdatum.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            if (txType == TransactionType.INCOME && activeSelectedFixed == null) {
                                // Costs paid out of this income (shipping for a sale): it counts net, they not as own spending
                                val incomeCents = CurrencyUtils.parseEuroInputToCents(amountText) ?: 0L
                                val costTxs = linkedCostIds.mapNotNull { txById[it] }
                                val costSum = costTxs.sumOf { it.amountCents }
                                val goesToGoal = incomeScope == IncomeAllocationScope.SAVINGS_GOAL && selectedSavingsGoalId != null
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Text("Kosten abziehen (z. B. Versand)", style = MaterialTheme.typography.labelLarge)
                                costTxs.forEach { cost ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${cost.merchantName} · ${DateUtils.formatDateGerman(cost.dateKey)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = "−${CurrencyUtils.formatEuro(cost.amountCents)}",
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                        IconButton(
                                            onClick = {
                                                linkedCostIds = linkedCostIds - cost.id
                                                costLinksChanged = true
                                            },
                                            modifier = Modifier.testTag("tx_income_cost_remove_${cost.id}")
                                        ) {
                                            Icon(Icons.Rounded.Close, contentDescription = "Verknüpfung lösen", modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                                if (costTxs.isEmpty()) {
                                    Text(
                                        text = if (goesToGoal) {
                                            "Verknüpfte Ausgaben werden abgezogen: ins Sparziel geht nur der Rest, und sie zählen nicht als eigene Ausgabe."
                                        } else {
                                            "Verknüpfte Ausgaben werden abgezogen: die Einnahme zählt nur netto, und sie zählen nicht als eigene Ausgabe."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    val net = (incomeCents - costSum).coerceAtLeast(0L)
                                    Text(
                                        text = "${CurrencyUtils.formatEuro(incomeCents)} − ${CurrencyUtils.formatEuro(costSum)} Kosten = " +
                                            "${CurrencyUtils.formatEuro(net)} " + if (goesToGoal) "gehen ins Sparziel" else "zählen als Einnahme",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ext.accentText,
                                        modifier = Modifier.testTag("tx_income_cost_net")
                                    )
                                    if (costSum > incomeCents) {
                                        Text(
                                            text = "Die Kosten sind höher als die Einnahme – was darüber liegt, zählt als normale Ausgabe.",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                                OutlinedButton(
                                    onClick = { showCostPicker = true },
                                    enabled = incomeCents > costSum,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("tx_income_cost_add_btn")
                                ) {
                                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Ausgabe verknüpfen")
                                }
                            }

                            // Partial booking split section ("Teil einer Buchung ändern / aufteilen")
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { showSplitSection = !showSplitSection }
                                    .padding(vertical = 4.dp)
                                    .testTag("tx_split_toggle_btn"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Teil einer Buchung ändern / aufteilen",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                    Text(
                                        text = "z. B. Bargeld beim Einkauf abgehoben oder zweite Kategorie abtrennen",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Icon(
                                    if (showSplitSection) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            AnimatedVisibility(visible = showSplitSection) {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        if (txType == TransactionType.EXPENSE && !isCashOption(accountId)) {
                                            FilterChip(
                                                selected = splitType == TransactionType.TRANSFER && isCashOption(splitTransferTargetId),
                                                onClick = {
                                                    splitType = TransactionType.TRANSFER
                                                    splitTransferTargetId = cashOptionId
                                                },
                                                label = { Text("Davon Bargeld abgehoben (→ Bargeld)") },
                                                modifier = Modifier.testTag("tx_split_preset_cash_withdrawal")
                                            )
                                        }

                                        OutlinedTextField(
                                            value = splitAmountText,
                                            onValueChange = { splitAmountText = it },
                                            label = { Text("Teilbetrag (€)") },
                                            isError = showValidationErrors && splitAmountInvalid,
                                            supportingText = when {
                                                splitAmountInvalid && parsedAmountCents > 0L -> {
                                                    { Text("Teilbetrag muss größer 0 € und kleiner als ${CurrencyUtils.formatEuro(parsedAmountCents)} sein") }
                                                }
                                                parsedAmountCents > 0L && parsedSplitCents in 1L until parsedAmountCents -> {
                                                    {
                                                        Text(
                                                            "Hauptbuchung neu: ${CurrencyUtils.formatEuro(parsedAmountCents - parsedSplitCents)} · " +
                                                                "Abgetrennt: ${CurrencyUtils.formatEuro(parsedSplitCents)}"
                                                        )
                                                    }
                                                }
                                                else -> {
                                                    { Text("Leer lassen, wenn nichts abgetrennt werden soll") }
                                                }
                                            },
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                            singleLine = true,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("tx_split_amount_input")
                                        )

                                        ChoiceDropdown(
                                            label = "Typ des Teilbetrags",
                                            options = listOf(
                                                TransactionType.TRANSFER to "Umbuchung",
                                                TransactionType.EXPENSE to "Ausgabe",
                                                TransactionType.INCOME to "Einnahme",
                                                TransactionType.REFUND to "Rückzahlung"
                                            ).map { (typeVal, typeLabel) ->
                                                DropdownOption(typeVal, typeLabel, "tx_split_type_${typeVal.lowercase()}")
                                            },
                                            selected = splitType,
                                            onSelect = { typeVal ->
                                                splitType = typeVal
                                                if (typeVal == TransactionType.TRANSFER &&
                                                    (splitTransferTargetId == null || splitTransferTargetId == accountId)
                                                ) {
                                                    splitTransferTargetId = defaultTransferTargetFor(accountId)
                                                }
                                            },
                                            fieldTestTag = "tx_split_type_dropdown"
                                        )

                                        if (splitType == TransactionType.TRANSFER) {
                                            val splitAccountOptions = buildList {
                                                accounts.filter { it.id != accountId }.forEach { add(it.id to it.name) }
                                                if (existingCashAccount == null && accountId != CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID) {
                                                    add(CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID to cashOptionLabel)
                                                }
                                            }
                                            val isIncomingMain = txType == TransactionType.INCOME || txType == TransactionType.REFUND
                                            ChoiceDropdown(
                                                label = if (isIncomingMain) "Teilbetrag stammt von Konto" else "Zielkonto des Teilbetrags",
                                                placeholder = "Konto wählen",
                                                options = splitAccountOptions.map { (optId, optName) ->
                                                    DropdownOption(optId, optName, "tx_split_target_account_$optId")
                                                },
                                                selected = splitTransferTargetId,
                                                onSelect = { splitTransferTargetId = it },
                                                fieldTestTag = "tx_split_target_dropdown"
                                            )
                                        } else {
                                            val splitCatObj = categories.firstOrNull { it.id == splitCategoryId }
                                            Text("Kategorie des Teilbetrags", style = MaterialTheme.typography.labelMedium)
                                            Surface(
                                                shape = RoundedCornerShape(12.dp),
                                                color = MaterialTheme.colorScheme.surface,
                                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable { showSplitCategoryPicker = true }
                                                    .testTag("tx_split_category_btn")
                                            ) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        text = splitCatObj?.name ?: "Kategorie auswählen",
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    Icon(
                                                        Icons.Rounded.KeyboardArrowDown,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        }

                                        OutlinedTextField(
                                            value = splitMerchant,
                                            onValueChange = { splitMerchant = it },
                                            label = { Text("Bezeichnung des Teilbetrags (optional)") },
                                            placeholder = { Text("Leer = automatisch (z. B. Geld abheben)") },
                                            singleLine = true,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("tx_split_merchant_input")
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Hide, then delete: rarely needed, so at the very end of the dialog
                    if (existing != null && (onHide != null || onDelete != null)) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        if (onHide != null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onClearAiSuggestion()
                                        onHide(existing)
                                    }
                                    .padding(vertical = 10.dp)
                                    .testTag("tx_hide_btn"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.VisibilityOff,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Buchung verstecken (zählt nicht zum Saldo)",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (onDelete != null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (splitParts.isNotEmpty() && onDeleteWithSplitParts != null) {
                                            showDeleteSplitQuestion = true
                                        } else {
                                            onClearAiSuggestion()
                                            onDelete(existing)
                                        }
                                    }
                                    .padding(vertical = 10.dp)
                                    .testTag("tx_delete_btn"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    tint = ext.negative,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Buchung löschen",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = ext.negative
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(36.dp))
                }

            // Pinned Footer (ALWAYS fully visible & clickable above system navigation bar!)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        onClearAiSuggestion()
                        onDismiss()
                    }) {
                        Text("Abbrechen")
                    }
                    Button(
                        onClick = {
                            val cents = CurrencyUtils.parseEuroInputToCents(amountText) ?: 0L
                            val missingMerchant = txType != TransactionType.TRANSFER && merchant.isBlank()
                            val invalidSplit = hasSplitInput && (parsedSplitCents <= 0L || parsedSplitCents >= cents)
                            // The field is shown red then, so it must not be saved with a made-up number of months
                            val invalidBackPay = txType == TransactionType.INCOME && incomeBackPay &&
                                !(activeSelectedFixed == null && incomeScope == IncomeAllocationScope.SAVINGS_GOAL) &&
                                !isValidBackPayMonths(customSpreadMonths)
                            val invalidSpread = txType == TransactionType.EXPENSE &&
                                allocationMode == ExpenseAllocationMode.CUSTOM_RANGE &&
                                !isValidSpreadMonths(customSpreadMonths)
                            if (cents <= 0L || missingMerchant || invalidSplit || invalidBackPay || invalidSpread) {
                                showValidationErrors = true
                                // These fields sit under "Weitere Optionen": open it so the error can be seen
                                if (invalidSplit || invalidBackPay) showMoreOptions = true
                                return@Button
                            }

                            // If user selected an existing Fixposten on annual spread, ASK first whether already included or new!
                            // (only for a new link: re-saving a booking already linked to it must not ask again)
                            if (txType == TransactionType.EXPENSE &&
                                allocationMode == ExpenseAllocationMode.ANNUAL_SPREAD &&
                                annualFixOption == AnnualFixOption.EXISTING_FIXED &&
                                existing?.fixedItemId != selectedFixedId
                            ) {
                                val targetFix = fixedExpenseItems.firstOrNull { it.id == selectedFixedId }
                                if (targetFix != null) {
                                    pendingFixedConfirmItem = targetFix
                                    return@Button
                                }
                            }
                            executeSave()
                        },
                        modifier = Modifier.testTag("tx_save_btn")
                    ) {
                        Text("Speichern")
                    }
                }
            }
        }
    }

    if (showAllCategoriesPicker) {
        CategoryPickerDialog(
            title = "Kategorie wählen",
            subtitle = merchant.ifBlank { null },
            categories = categories,
            selectedCategoryId = categoryId,
            onCreateNewCategory = {
                showAllCategoriesPicker = false
                onOpenQuickAddCategory(txType == TransactionType.INCOME)
            },
            onSelect = { id, _ ->
                categoryId = id
                syncIncomeScopeForCategory(id, txType)
                showAllCategoriesPicker = false
            },
            onDismiss = { showAllCategoriesPicker = false }
        )
    }

    if (showSplitCategoryPicker) {
        CategoryPickerDialog(
            title = "Kategorie für Teilbetrag",
            subtitle = splitMerchant.ifBlank { merchant }.ifBlank { null },
            categories = categories,
            selectedCategoryId = splitCategoryId,
            onCreateNewCategory = {
                showSplitCategoryPicker = false
                onOpenQuickAddCategory(splitType == TransactionType.INCOME)
            },
            onSelect = { id, _ ->
                splitCategoryId = id
                showSplitCategoryPicker = false
            },
            onDismiss = { showSplitCategoryPicker = false }
        )
    }

    if (showExpenseLinkPicker) {
        ExpenseLinkPickerDialog(
            candidates = refundCandidates,
            categories = categories,
            selectedTxId = linkedRefundTxId,
            selectedPreviewItemId = null,
            referenceYearMonth = selectedYearMonth,
            onSelect = { cand ->
                linkedRefundTxId = cand?.txId
                if (cand != null) {
                    if (cand.categoryId != null) {
                        categoryId = cand.categoryId
                    }
                }
                refundTargetAfterLinkChange(refundTargetYearMonth, refundTargetAutoSet, cand, selectedYearMonth)
                    .let { (month, auto) -> refundTargetYearMonth = month; refundTargetAutoSet = auto }
                showExpenseLinkPicker = false
            },
            onDismiss = { showExpenseLinkPicker = false }
        )
    }

    if (showCostPicker) {
        val incomeCents = CurrencyUtils.parseEuroInputToCents(amountText) ?: 0L
        val costSum = linkedCostIds.mapNotNull { txById[it] }.sumOf { it.amountCents }
        val costCandidates = remember(allTransactions, linkedCostIds, incomeCents, selectedYearMonth, selectedDayOfMonth) {
            buildIncomeCostCandidates(
                existingTransactions = allTransactions,
                incomeTxId = existing?.id,
                referenceDateKey = DateUtils.makeDateKey(
                    selectedYearMonth,
                    selectedDayOfMonth.coerceIn(1, DateUtils.daysInMonth(selectedYearMonth))
                ),
                linkedIds = linkedCostIds.toSet(),
                remainingCents = incomeCents - costSum
            )
        }
        ExpenseLinkPickerDialog(
            candidates = costCandidates,
            categories = categories,
            selectedTxId = null,
            selectedPreviewItemId = null,
            referenceYearMonth = selectedYearMonth,
            title = "Kosten verknüpfen",
            subtitle = "Wähle die Ausgabe, die zu dieser Einnahme gehört (z. B. Versand). Sie wird von der Einnahme " +
                "abgezogen und zählt nicht mehr als eigene Ausgabe.",
            noneLabel = null,
            onSelect = { cand ->
                cand?.txId?.let {
                    linkedCostIds = linkedCostIds + it
                    costLinksChanged = true
                }
                showCostPicker = false
            },
            onDismiss = { showCostPicker = false }
        )
    }

    if (showDeleteSplitQuestion && existing != null) {
        AlertDialog(
            onDismissRequest = { showDeleteSplitQuestion = false },
            title = { Text("Teilbuchungen mitlöschen?") },
            text = {
                Text(
                    "Von dieser Buchung wurden ${splitParts.size} Teilbuchung(en) abgetrennt (" +
                        splitParts.joinToString(", ") { "${it.merchantName} ${CurrencyUtils.formatEuro(it.amountCents)}" } +
                        "). „Nur diese Buchung“ lässt sie als eigene Buchungen stehen, „Mit Teilbuchungen“ entfernt die ganze Zahlung."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteSplitQuestion = false
                        onClearAiSuggestion()
                        onDeleteWithSplitParts?.invoke(existing)
                    },
                    modifier = Modifier.testTag("tx_delete_with_parts")
                ) { Text("Mit Teilbuchungen") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showDeleteSplitQuestion = false
                    onClearAiSuggestion()
                    onDelete?.invoke(existing)
                }) { Text("Nur diese Buchung") }
            }
        )
    }

    // Required confirmation dialog before adjusting linked Fixposten amount!
    pendingFixedConfirmItem?.let { fix ->
        val txCents = CurrencyUtils.parseEuroInputToCents(amountText) ?: 0L
        AlertDialog(
            onDismissRequest = { pendingFixedConfirmItem = null },
            title = { Text("Fixposten „${fix.title}“ anpassen?") },
            text = {
                Text(
                    "Aktueller Fixposten: ${CurrencyUtils.formatEuro(fix.amountCents)}.\n" +
                        "Buchungsbetrag: ${CurrencyUtils.formatEuro(txCents)}.\n\n" +
                        "Ist dieser Betrag bereits im Fixposten enthalten oder ist er neu und soll hinzugefügt werden?"
                )
            },
            confirmButton = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = {
                            pendingFixedConfirmItem = null
                            executeSave(fixedAdjustmentCents = fix.amountCents + txCents)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Neu – hinzufügen (${CurrencyUtils.formatEuro(fix.amountCents + txCents)})")
                    }
                    OutlinedButton(
                        onClick = {
                            pendingFixedConfirmItem = null
                            executeSave(fixedAdjustmentCents = txCents)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Auf ${CurrencyUtils.formatEuro(txCents)} anpassen")
                    }
                    TextButton(
                        onClick = {
                            pendingFixedConfirmItem = null
                            executeSave(fixedAdjustmentCents = null)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Bereits enthalten (unverändert)")
                    }
                }
            }
        )
    }

    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = DateUtils.yearMonthDayToUtcPickerMillis(selectedYearMonth, selectedDayOfMonth)
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            val (ym, day) = DateUtils.utcPickerMillisToYearMonthAndDay(millis)
                            selectedYearMonth = ym
                            selectedDayOfMonth = day
                        }
                        showDatePicker = false
                    },
                    modifier = Modifier.testTag("tx_date_picker_confirm")
                ) {
                    Text("Übernehmen")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("Abbrechen")
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }
}

/**
 * Dropdown to link a booking with a Fixposten: the field shows the chosen one (or "Kein Fixposten"),
 * tapping it lists all compatible Fixposten.
 */
@Composable
private fun FixedItemDropdown(
    items: List<FixedItemEntity>,
    selected: FixedItemEntity?,
    allowNone: Boolean,
    onSelect: (FixedItemEntity?) -> Unit,
    fieldTestTag: String
) {
    var expanded by remember { mutableStateOf(false) }
    fun label(fix: FixedItemEntity) = "${fix.title} · ${CurrencyUtils.formatEuroCompact(fix.amountCents)}"
    Box(modifier = Modifier.fillMaxWidth()) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = true }
                .testTag(fieldTestTag)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = selected?.let(::label) ?: if (allowNone) "Kein Fixposten" else "Fixposten auswählen",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (selected != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "Fixposten wählen",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.heightIn(max = 360.dp)
        ) {
            if (allowNone) {
                DropdownMenuItem(
                    text = { Text("Kein Fixposten") },
                    trailingIcon = if (selected == null) {
                        { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
                    } else null,
                    onClick = {
                        expanded = false
                        onSelect(null)
                    },
                    modifier = Modifier.testTag("tx_fixed_link_none")
                )
            }
            items.forEach { fix ->
                DropdownMenuItem(
                    text = { Text(label(fix), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingIcon = if (selected?.id == fix.id) {
                        { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
                    } else null,
                    onClick = {
                        expanded = false
                        onSelect(fix)
                    },
                    modifier = Modifier.testTag("tx_fixed_link_${fix.id}")
                )
            }
        }
    }
}

@Composable
private fun NoAccountYetDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Noch kein Konto angelegt") },
        text = {
            Text(
                "Jede Buchung gehört zu einem Konto. Lege zuerst im Tab „Prognose“ unter „Vermögen & Konten“ dein Girokonto, " +
                    "Tagesgeld, PayPal oder Bargeld mit dem aktuellen Kontostand an."
            )
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Verstanden") } }
    )
}

/** Number of months for an income back payment ("Nachzahlung"): at least one, so an empty or 0 field is invalid. */
internal fun isValidBackPayMonths(text: String): Boolean = (text.toIntOrNull() ?: 0) in 1..60

/** Months of a spread expense ("Variabler Zeitraum"): 2 to 60; anything else is refused instead of silently changed. */
internal fun isValidSpreadMonths(text: String): Boolean = (text.toIntOrNull() ?: 0) in 2..60
