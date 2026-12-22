// TransactionEditDialog: create or edit a booking (expense, income, refund, transfer). It holds all state and the
// save logic; its sections live in TransactionEditFields.kt and TransactionEditMoreOptions.kt, its small dialogs
// in TransactionEditDialogs.kt. Opened from FinanzKompassApp (new booking, tapped booking, receipt scan, refund).

package com.example.ui.sheets

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isTransferCounterpart
import com.example.domain.CashDepositMatcher
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.IouMatcher
import com.example.domain.PayPalTransferMatcher
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.ui.components.SafeAppDialog
import com.example.ui.theme.LocalFinanceColors
import com.example.viewmodel.AiAuxiliaryState
import com.example.viewmodel.TransactionSplitSpec

internal enum class AnnualFixOption {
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
    iouShares: List<IouShareEntity> = emptyList(),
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
        linkedCostExpenseIds: List<Long>?,
        /** Lent money this refund pays back; null = none */
        repaidShareId: Long?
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
    // A new booking starts without an account: the user picks it, saving is refused until then
    var accountId by rememberSaveable(existing, refundPrefillFor) {
        mutableStateOf(existing?.accountId ?: refundPrefillFor?.accountId)
    }
    val existingCashAccount = remember(accounts) { CashDepositMatcher.findCashAccount(accounts) }
    val cashOptionId = existingCashAccount?.id ?: CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID
    val cashOptionLabel = existingCashAccount?.name ?: "Bargeld (neu anlegen)"

    fun isCashOption(id: Long?): Boolean {
        if (id == null) return false
        if (id == CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID) return true
        return accounts.firstOrNull { it.id == id }?.let(CashDepositMatcher::isCashAccount) == true
    }

    fun defaultTransferTargetFor(srcId: Long?): Long? {
        if (srcId == null) return null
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
            else -> defaultTransferTargetFor(accountId)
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
        mutableStateOf(defaultTransferTargetFor(accountId))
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
    val lentMoneyOptions = remember(iouShares, allTransactions, existing?.id) {
        IouMatcher.lentMoneyOptions(iouShares, allTransactions, existing?.id)
    }
    var repaidShareId by rememberSaveable(existing, refundPrefillFor) {
        mutableStateOf(
            repaidShareIdOf(existing?.id, iouShares)
                ?: refundPrefillFor?.let { repaidShareAfterLinkChange(null, it.id, lentMoneyOptions) }
        )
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
                existing.fixedItemId != null ||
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
        val srcAccountId = accountId ?: return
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
                    splitTransferTargetId?.takeIf { it != srcAccountId } ?: defaultTransferTargetFor(srcAccountId)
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
            if (existing?.isTransferCounterpart == true && existing.accountId == srcAccountId && transferAccountId == null) {
                null
            } else {
                transferAccountId?.takeIf { it != srcAccountId } ?: defaultTransferTargetFor(srcAccountId)
            }
        } else null
        val finalManualCashDeposit = txType == TransactionType.INCOME &&
            !isCashOption(srcAccountId) &&
            isManualCashDeposit

        onClearAiSuggestion()
        onSave(
            merchant,
            rawPurpose,
            cents,
            txType,
            selectedYearMonth,
            selectedDayOfMonth,
            srcAccountId,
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
            linkedCostIds.takeIf { costLinksChanged && txType == TransactionType.INCOME && finalFixedId == null },
            repaidShareId.takeIf { txType == TransactionType.REFUND }
        )
    }

    val selectedCatObj = categories.firstOrNull { it.id == categoryId }

    // Only cash there: a transfer has no second account, so it is refused instead of being saved as an expense
    val transferWithoutSecondAccount = CashDepositMatcher.isTransferWithoutSecondAccount(
        type = txType,
        existing = existing,
        accountId = accountId,
        transferAccountId = transferAccountId,
        accounts = accounts
    )
    val splitWithoutSecondAccount = CashDepositMatcher.isTransferWithoutSecondAccount(
        type = splitType,
        existing = null,
        accountId = accountId,
        transferAccountId = splitTransferTargetId,
        accounts = accounts
    )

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
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 8.dp)
            )

                // Scrollable Body (never pushes bottom action buttons off-screen!)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val typeColor = bookingTypeColor(txType, ext.isDark)
                    FormSectionCard {
                    // Primary Types: Ausgabe | Einnahme | Rückzahlung | Umbuchung, each in its own colour
                    BookingTypeChips(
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
                        }
                    )

                    if (txType == TransactionType.TRANSFER) {
                        // Only used when a preset is picked: it fills the bank side when none is chosen yet
                        val firstNonCashId = CashDepositMatcher.firstNonCashAccount(accounts)?.id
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
                                    if (accountId == null || isCashOption(accountId)) {
                                        accountId = firstNonCashId
                                    }
                                    transferAccountId = cashOptionId
                                } else {
                                    val targetBank = accountId?.takeIf { !isCashOption(it) } ?: firstNonCashId
                                    accountId = cashOptionId
                                    transferAccountId = targetBank.takeIf { it != cashOptionId } ?: defaultTransferTargetFor(cashOptionId)
                                }
                            },
                            fieldTestTag = "tx_preset_dropdown"
                        )
                    }
                    }

                    FormSectionCard {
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
                            { Text("Bitte Betrag über 0 eingeben (z. B. 12,50)") }
                        } else if (existing == null) {
                            { Text("Ganze Euro reichen · CSV-Import gleicht Cents ab") }
                        } else null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        // The amount takes the colour of the booking type
                        textStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = typeColor,
                            unfocusedTextColor = typeColor,
                            errorTextColor = typeColor,
                            focusedBorderColor = typeColor,
                            focusedLabelColor = typeColor,
                            cursorColor = typeColor
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("tx_amount_input")
                    )

                    // Selectable Transaction Date (Berlin timezone, M3 DatePicker) + online lookup on the same line
                    TransactionDateField(
                        selectedYearMonth = selectedYearMonth,
                        selectedDayOfMonth = selectedDayOfMonth,
                        onClick = { showDatePicker = true },
                        trailing = if (aiEnabled && txType != TransactionType.TRANSFER) {
                            {
                                AiCategorizeButton(
                                    merchant = merchant,
                                    rawPurpose = rawPurpose,
                                    aiState = aiState,
                                    webSearchEnabled = webSearchEnabled,
                                    onClick = { onAutoCategorize(merchant, rawPurpose) }
                                )
                            }
                        } else null
                    )
                    }

                    // Category section with the AI result + full Category Picker
                    if (txType != TransactionType.TRANSFER) FormSectionCard {
                        TransactionCategorySection(
                            txType = txType,
                            selectedCatObj = selectedCatObj,
                            existing = existing,
                            rememberRule = rememberRule,
                            aiState = aiState,
                            onOpenCategoryPicker = { showAllCategoriesPicker = true },
                            onRememberRuleChange = { rememberRule = it }
                        )

                        if (txType == TransactionType.REFUND) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            LentMoneyRepaymentSection(
                                options = lentMoneyOptions,
                                selectedShareId = repaidShareId,
                                repaymentCents = parsedAmountCents,
                                onSelect = { option ->
                                    repaidShareId = option?.shareId
                                    if (option != null) {
                                        linkedRefundTxId = option.expenseTx.id
                                        option.expenseTx.categoryId?.let { categoryId = it }
                                        refundTargetAfterLinkChange(
                                            refundTargetYearMonth,
                                            refundTargetAutoSet,
                                            refundCandidates.firstOrNull { it.txId == option.expenseTx.id },
                                            selectedYearMonth
                                        ).let { (month, auto) -> refundTargetYearMonth = month; refundTargetAutoSet = auto }
                                    }
                                }
                            )
                            ExpenseLinkSelectorRow(
                                linkedCandidate = linkedRefundCandidate,
                                onOpenPicker = { showExpenseLinkPicker = true },
                                onClear = {
                                    linkedRefundTxId = null
                                    repaidShareId = null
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
                        Text(
                            text = "Kosten von ${costOfIncome.merchantName} (${CurrencyUtils.formatEuro(costOfIncome.amountCents)}, " +
                                "${DateUtils.formatDateGerman(costOfIncome.dateKey)})\n" +
                                "• Mindert diese Einnahme, zählt nicht als Ausgabe\n• Lösen in der Einnahme",
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.accentText,
                            modifier = Modifier.testTag("tx_cost_of_income_info")
                        )
                    }

                    // Account selection (single account vs. Transfer source -> target)
                    FormSectionCard {
                    TransactionAccountSection(
                        txType = txType,
                        existing = existing,
                        accounts = accounts,
                        existingCashAccount = existingCashAccount,
                        cashOptionLabel = cashOptionLabel,
                        accountId = accountId,
                        transferAccountId = transferAccountId,
                        isManualCashDeposit = isManualCashDeposit,
                        accountMissing = showValidationErrors && accountId == null,
                        secondAccountMissing = transferWithoutSecondAccount,
                        isCashOption = { isCashOption(it) },
                        onSourceAccountSelect = { optId ->
                            accountId = optId
                            if (transferAccountId == optId || transferAccountId == null) {
                                transferAccountId = defaultTransferTargetFor(optId)
                            }
                        },
                        onTargetAccountSelect = { optId -> transferAccountId = optId },
                        onAccountSelect = { accId ->
                            accountId = accId
                            if (splitTransferTargetId == accId) {
                                splitTransferTargetId = defaultTransferTargetFor(accId)
                            }
                        },
                        onToggleManualCashDeposit = { isManualCashDeposit = !isManualCashDeposit },
                        onManualCashDepositChange = { isManualCashDeposit = it }
                    )
                    }


                    // Expense distribution: this month, or spread over 12 / another number of months
                    // (the Fixposten of a 12-month spread sits under "Weitere Optionen")
                    if (txType == TransactionType.EXPENSE) FormSectionCard {
                        ExpenseAllocationSection(
                            allocationMode = allocationMode,
                            customSpreadMonths = customSpreadMonths,
                            showValidationErrors = showValidationErrors,
                            onAllocationModeChange = { allocationMode = it },
                            onCustomSpreadMonthsChange = { customSpreadMonths = it }
                        )

                    // First month of the spread – the payment month isn't always the first month it is meant for
                    val isSpreadByFixed = allocationMode == ExpenseAllocationMode.SINGLE_MONTH &&
                        activeSelectedFixed != null && activeSelectedFixed.interval != BillingInterval.MONTHLY
                    if (allocationMode != ExpenseAllocationMode.SINGLE_MONTH || isSpreadByFixed) {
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
                            "Erster Monat der Zahlung · Kontostand ändert sich am Buchungsdatum",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    }

                    // Variable Income allocation scope (Month vs Year vs Savings Goal) – hidden when linked to a fixed income
                    if (txType == TransactionType.INCOME && activeSelectedFixed == null) FormSectionCard {
                        IncomeScopeSection(
                            incomeScope = incomeScope,
                            savingsGoals = savingsGoals,
                            selectedSavingsGoalId = selectedSavingsGoalId,
                            onIncomeScopeSelect = { scope ->
                                incomeScope = scope
                                if (scope == IncomeAllocationScope.SAVINGS_GOAL) {
                                    if (selectedSavingsGoalId == null) {
                                        selectedSavingsGoalId = savingsGoals.first().id
                                    }
                                } else {
                                    selectedSavingsGoalId = null
                                }
                            },
                            onSavingsGoalSelect = { selectedSavingsGoalId = it }
                        )
                    }

                    // Expandable Original Bank Purpose Text (hidden by default to keep UI clean!)
                    if (rawPurpose.isNotBlank()) {
                        RawPurposeSection(
                            rawPurpose = rawPurpose,
                            showRawPurpose = showRawPurpose,
                            onToggle = { showRawPurpose = !showRawPurpose }
                        )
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
                    val annualFixedAvailable = txType == TransactionType.EXPENSE &&
                        allocationMode == ExpenseAllocationMode.ANNUAL_SPREAD
                    val moreOptionsContent = buildList {
                        if (existing != null && existing.type == TransactionType.EXPENSE &&
                            txType == TransactionType.EXPENSE && onCreateRefundFor != null
                        ) add("Rückzahlungen")
                        if (annualFixedAvailable) add("Jahres-Fixposten")
                        if (fixedLinkAvailable) add(if (txType == TransactionType.INCOME) "Feste Einnahme" else "Fixkosten")
                        if (txType == TransactionType.INCOME && !savingsGoalChosen) add("Nachzahlung")
                        if (txType == TransactionType.INCOME && activeSelectedFixed == null) add("Kosten abziehen")
                        add("Aufteilen")
                    }
                    val moreOptionsActive = buildList {
                        if (linkedRefundCount > 0) add(if (linkedRefundCount == 1) "1 Rückzahlung" else "$linkedRefundCount Rückzahlungen")
                        if (annualFixedAvailable && (
                                (annualFixOption == AnnualFixOption.EXISTING_FIXED && activeSelectedFixed != null) ||
                                    annualFixOption == AnnualFixOption.NEW_FIXED
                                )
                        ) add("Jahres-Fixposten")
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
                                LinkedRefundsSection(
                                    existing = existing,
                                    allTransactions = allTransactions,
                                    onCreateRefundClick = {
                                        onClearAiSuggestion()
                                        onCreateRefundFor(existing)
                                    }
                                )
                            }

                            // A 12-month spread: only spread, or linked to an existing / new annual Fixposten
                            if (annualFixedAvailable) {
                                AnnualFixedSection(
                                    annualFixOption = annualFixOption,
                                    fixedExpenseItems = fixedExpenseItems,
                                    selectedFixedId = selectedFixedId,
                                    activeSelectedFixed = activeSelectedFixed,
                                    newFixedTitle = newFixedTitle,
                                    applyFixedRuleToAll = applyFixedRuleToAll,
                                    onAnnualFixOptionSelect = { option ->
                                        annualFixOption = option
                                        if (option == AnnualFixOption.EXISTING_FIXED && selectedFixedId == null) {
                                            selectedFixedId = fixedExpenseItems.firstOrNull()?.id
                                        }
                                    },
                                    onSelectedFixedIdChange = { selectedFixedId = it },
                                    onNewFixedTitleChange = { newFixedTitle = it },
                                    onToggleApplyFixedRule = { applyFixedRuleToAll = !applyFixedRuleToAll },
                                    onApplyFixedRuleChange = { applyFixedRuleToAll = it }
                                )
                            }

                            // Universal Fixposten linking for BOTH fixed incomes & normal fixed expenses
                            val showDirectFixedSection = compatibleFixedItems.isNotEmpty() && (
                                txType == TransactionType.INCOME ||
                                    (txType == TransactionType.EXPENSE && allocationMode != ExpenseAllocationMode.ANNUAL_SPREAD)
                                )
                            if (showDirectFixedSection) {
                                FixedLinkSection(
                                    txType = txType,
                                    compatibleFixedItems = compatibleFixedItems,
                                    activeSelectedFixed = activeSelectedFixed,
                                    applyFixedRuleToAll = applyFixedRuleToAll,
                                    parsedAmountCents = parsedAmountCents,
                                    selectedYearMonth = selectedYearMonth,
                                    selectedDayOfMonth = selectedDayOfMonth,
                                    onFixedSelect = { fix ->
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
                                    onToggleApplyFixedRule = { applyFixedRuleToAll = !applyFixedRuleToAll },
                                    onApplyFixedRuleChange = { applyFixedRuleToAll = it }
                                )
                            }

                            // Back payment: income meant for several (past) months, e.g. BAföG paid later for Sep + Oct
                            if (txType == TransactionType.INCOME && !savingsGoalChosen) {
                                IncomeBackPaySection(
                                    incomeBackPay = incomeBackPay,
                                    customSpreadMonths = customSpreadMonths,
                                    spreadStartOverride = spreadStartOverride,
                                    selectedYearMonth = selectedYearMonth,
                                    parsedAmountCents = parsedAmountCents,
                                    activeSelectedFixed = activeSelectedFixed,
                                    onToggleBackPay = { incomeBackPay = !incomeBackPay },
                                    onBackPayChange = { incomeBackPay = it },
                                    onCustomSpreadMonthsChange = { customSpreadMonths = it },
                                    onBackPayStartChange = { ym -> spreadStartOverride = ym.takeIf { it != selectedYearMonth } }
                                )
                            }

                            if (txType == TransactionType.INCOME && activeSelectedFixed == null) {
                                IncomeCostsSection(
                                    amountText = amountText,
                                    linkedCostIds = linkedCostIds,
                                    txById = txById,
                                    incomeScope = incomeScope,
                                    selectedSavingsGoalId = selectedSavingsGoalId,
                                    onRemoveCost = { costId ->
                                        linkedCostIds = linkedCostIds - costId
                                        costLinksChanged = true
                                    },
                                    onAddCostClick = { showCostPicker = true }
                                )
                            }

                            // Partial booking split section ("Teil einer Buchung ändern / aufteilen")
                            SplitBookingSection(
                                showSplitSection = showSplitSection,
                                txType = txType,
                                accounts = accounts,
                                accountId = accountId,
                                existingCashAccount = existingCashAccount,
                                cashOptionLabel = cashOptionLabel,
                                categories = categories,
                                splitAmountText = splitAmountText,
                                splitAmountInvalid = splitAmountInvalid,
                                showValidationErrors = showValidationErrors,
                                parsedAmountCents = parsedAmountCents,
                                parsedSplitCents = parsedSplitCents,
                                splitType = splitType,
                                splitTransferTargetId = splitTransferTargetId,
                                splitCategoryId = splitCategoryId,
                                splitMerchant = splitMerchant,
                                secondAccountMissing = splitWithoutSecondAccount,
                                isCashOption = { isCashOption(it) },
                                onToggleSplitSection = { showSplitSection = !showSplitSection },
                                onCashWithdrawalPreset = {
                                    splitType = TransactionType.TRANSFER
                                    splitTransferTargetId = cashOptionId
                                },
                                onSplitAmountTextChange = { splitAmountText = it },
                                onSplitTypeSelect = { typeVal ->
                                    splitType = typeVal
                                    if (typeVal == TransactionType.TRANSFER &&
                                        (splitTransferTargetId == null || splitTransferTargetId == accountId)
                                    ) {
                                        splitTransferTargetId = defaultTransferTargetFor(accountId)
                                    }
                                },
                                onSplitTransferTargetChange = { splitTransferTargetId = it },
                                onOpenSplitCategoryPicker = { showSplitCategoryPicker = true },
                                onSplitMerchantChange = { splitMerchant = it }
                            )
                        }
                    }

                    // Hide, then delete: rarely needed, so at the very end of the dialog
                    if (existing != null && (onHide != null || onDelete != null)) {
                        HideAndDeleteActions(
                            onHideClick = if (onHide != null) {
                                {
                                    onClearAiSuggestion()
                                    onHide(existing)
                                }
                            } else null,
                            onDeleteClick = if (onDelete != null) {
                                {
                                    if (splitParts.isNotEmpty() && onDeleteWithSplitParts != null) {
                                        showDeleteSplitQuestion = true
                                    } else {
                                        onClearAiSuggestion()
                                        onDelete(existing)
                                    }
                                }
                            } else null
                        )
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
                            val invalidSplit = hasSplitInput &&
                                (parsedSplitCents <= 0L || parsedSplitCents >= cents || splitWithoutSecondAccount)
                            // The field is shown red then, so it must not be saved with a made-up number of months
                            val invalidBackPay = txType == TransactionType.INCOME && incomeBackPay &&
                                !(activeSelectedFixed == null && incomeScope == IncomeAllocationScope.SAVINGS_GOAL) &&
                                !isValidBackPayMonths(customSpreadMonths)
                            val invalidSpread = txType == TransactionType.EXPENSE &&
                                allocationMode == ExpenseAllocationMode.CUSTOM_RANGE &&
                                !isValidSpreadMonths(customSpreadMonths)
                            val missingAccount = accountId == null
                            if (cents <= 0L || missingMerchant || missingAccount || transferWithoutSecondAccount ||
                                invalidSplit || invalidBackPay || invalidSpread
                            ) {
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
            createEntryTestTag = "tx_create_category_btn",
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
                repaidShareId = repaidShareAfterLinkChange(repaidShareId, cand?.txId, lentMoneyOptions)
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
            subtitle = "Wird von der Einnahme abgezogen, zählt nicht als eigene Ausgabe",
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
        DeleteSplitPartsDialog(
            splitParts = splitParts,
            onDismiss = { showDeleteSplitQuestion = false },
            onDeleteWithParts = {
                showDeleteSplitQuestion = false
                onClearAiSuggestion()
                onDeleteWithSplitParts?.invoke(existing)
            },
            onDeleteOnly = {
                showDeleteSplitQuestion = false
                onClearAiSuggestion()
                onDelete?.invoke(existing)
            }
        )
    }

    // Required confirmation dialog before adjusting linked Fixposten amount!
    pendingFixedConfirmItem?.let { fix ->
        FixedAdjustConfirmDialog(
            fix = fix,
            amountText = amountText,
            onDismiss = { pendingFixedConfirmItem = null },
            onConfirm = { adjustmentCents ->
                pendingFixedConfirmItem = null
                executeSave(fixedAdjustmentCents = adjustmentCents)
            }
        )
    }

    if (showDatePicker) {
        TransactionDatePickerDialog(
            selectedYearMonth = selectedYearMonth,
            selectedDayOfMonth = selectedDayOfMonth,
            onDismiss = { showDatePicker = false },
            onDatePicked = { ym, day ->
                selectedYearMonth = ym
                selectedDayOfMonth = day
            }
        )
    }
}
/** Number of months for an income back payment ("Nachzahlung"): at least one, so an empty or 0 field is invalid. */
internal fun isValidBackPayMonths(text: String): Boolean = (text.toIntOrNull() ?: 0) in 1..60

/** Months of a spread expense ("Variabler Zeitraum"): 2 to 60; anything else is refused instead of silently changed. */
internal fun isValidSpreadMonths(text: String): Boolean = (text.toIntOrNull() ?: 0) in 2..60
