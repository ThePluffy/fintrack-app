// Modal dialogs opened from the main tabs (booking form, budgets, Fixposten, accounts, savings goals,
// insurance, CSV import, IOUs). Their open/closed state lives in FinanzKompassApp.kt, which calls these hosts.

package com.example.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.example.ai.AiBudgetSuggestion
import com.example.ai.ScannedReceiptResult
import com.example.data.model.AccountEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.InsuranceCheckEntity
import com.example.data.model.InsuranceStatus
import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TransactionEntity
import com.example.domain.BudgetCalculations
import com.example.domain.CashDepositMatcher
import com.example.domain.IouMatcher
import com.example.domain.OpenIouItem
import com.example.ui.sheets.AccountEditDialog
import com.example.ui.sheets.AllocateFreeYearMoneyDialog
import com.example.ui.sheets.BudgetEditDialog
import com.example.ui.sheets.BudgetReallocationDialog
import com.example.ui.sheets.CsvImportDialog
import com.example.ui.sheets.FixedItemEditDialog
import com.example.ui.sheets.InsuranceAdoptDialog
import com.example.ui.sheets.IouSettleDialog
import com.example.ui.sheets.IouSplitDialog
import com.example.ui.sheets.MonthEndSavingsDialog
import com.example.ui.sheets.SavingsGoalEditDialog
import com.example.ui.sheets.TransactionEditDialog
import com.example.viewmodel.AiAuxiliaryState
import com.example.viewmodel.FinanzKompassUiState
import com.example.viewmodel.FinanzKompassViewModel
import com.example.viewmodel.withContractData

/**
 * Booking form for a new or an edited booking (also prefilled from a receipt scan or as refund of an expense).
 * Whether it is open is decided in FinanzKompassApp: [onClose] after cancel or save, [onRemoved] after hide/delete.
 */
@Composable
internal fun TransactionEditorHost(
    state: FinanzKompassUiState,
    aiState: AiAuxiliaryState,
    viewModel: FinanzKompassViewModel,
    editingTransaction: TransactionEntity?,
    receiptPrefill: ScannedReceiptResult?,
    refundPrefillTx: TransactionEntity?,
    newlyCreatedCategoryId: Long?,
    onCreateRefundFor: (TransactionEntity) -> Unit,
    onOpenQuickAddCategory: (isIncome: Boolean) -> Unit,
    onConsumeNewlyCreatedCategory: () -> Unit,
    onClose: () -> Unit,
    onRemoved: () -> Unit
) {
    TransactionEditDialog(
        existing = editingTransaction,
        prefillFromReceipt = receiptPrefill,
        refundPrefillFor = refundPrefillTx.takeIf { editingTransaction == null },
        onCreateRefundFor = onCreateRefundFor,
        defaultYearMonth = state.selectedYearMonth,
        accounts = state.accounts.map { it.account },
        categories = state.categories,
        fixedExpenseItems = state.fixedExpenseItems,
        fixedIncomeItems = state.fixedIncomeItems,
        savingsGoals = state.savingsGoals,
        allTransactions = state.allTransactions,
        iouShares = state.iouShares,
        aiState = aiState,
        onAutoCategorize = viewModel::categorizeMerchantWithAi,
        onClearAiSuggestion = viewModel::clearMerchantAiSuggestion,
        aiEnabled = state.settings.aiFeaturesEnabled,
        webSearchEnabled = state.settings.aiWebSearchEnabled,
        onOpenQuickAddCategory = onOpenQuickAddCategory,
        newlyCreatedCategoryId = newlyCreatedCategoryId,
        onConsumeNewlyCreatedCategory = onConsumeNewlyCreatedCategory,
        onDismiss = onClose,
        onHide = { tx ->
            viewModel.hideTransaction(tx)
            onRemoved()
        },
        onDelete = { tx ->
            viewModel.deleteTransaction(tx)
            onRemoved()
        },
        onDeleteWithSplitParts = { tx ->
            viewModel.deleteTransactionWithSplitParts(tx)
            onRemoved()
        },
        onSave = { merchant, rawPurpose, cents, type, ym, day, accId, catId, allocMode, spreadCount, incScope, fixId, remRule, fixAdj, newFixTitle, linkedRefundTxId, refundTargetYm, applyFixedRuleToAll, spreadStartYm, savingsGoalId, transferAccountId, isManualCashDeposit, splitSpec, linkedCostExpenseIds, repaidShareId ->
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
                splitSpec = splitSpec,
                linkedCostExpenseIds = linkedCostExpenseIds,
                repaidShareId = repaidShareId
            )
            onClose()
        }
    )
}

/**
 * Dialogs of the Budgets tab: AI suggestion (single budget or reallocation), budget editor, allocating free
 * annual money and month-end savings. The open flags live in FinanzKompassApp and are cleared via the callbacks.
 */
@Composable
internal fun BudgetDialogs(
    state: FinanzKompassUiState,
    viewModel: FinanzKompassViewModel,
    suggestionForBudgetDialog: AiBudgetSuggestion?,
    editingBudget: BudgetEntity?,
    newBudgetPeriod: String?,
    showAllocateFreeYearDialog: Boolean,
    showMonthEndSavingsDialog: Boolean,
    onClearSuggestion: () -> Unit,
    onClearEditingBudget: () -> Unit,
    onClearNewBudgetPeriod: () -> Unit,
    onCloseAllocateFreeYear: () -> Unit,
    onCloseMonthEndSavings: () -> Unit
) {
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
                state.annualPoolBreakdown.distributableCents.coerceAtLeast(0L) + monthlyHeadroom * 12L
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
                onDismiss = { onClearSuggestion() },
                onConfirm = { newReduceCents, newTargetCents ->
                    viewModel.saveBudgetReallocation(
                        reduceBudget = reduceBudget,
                        newReduceLimitCents = newReduceCents,
                        increaseCategoryId = targetCat.id,
                        newIncreaseLimitCents = newTargetCents,
                        period = sug.period
                    )
                    onClearSuggestion()
                }
            )
        } else {
            onClearSuggestion()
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
            state.budgetAllocations.filter { BudgetCalculations.allocationAppliesTo(it, b, state.selectedYearMonth) }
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
                onClearEditingBudget()
                onClearNewBudgetPeriod()
                onClearSuggestion()
            },
            onDelete = { b ->
                viewModel.deleteBudget(b)
                onClearEditingBudget()
            },
            onSave = { name, catId, limit, period, icon, color ->
                viewModel.saveBudget(editingBudget, name, catId, limit, period, icon, color)
                onClearEditingBudget()
                onClearNewBudgetPeriod()
                onClearSuggestion()
            }
        )
    }

    if (showAllocateFreeYearDialog) {
        val allBudgets = (state.monthlyBudgets + state.annualBudgets).map { it.budget }
        AllocateFreeYearMoneyDialog(
            freeYearMoneyCents = state.annualPoolBreakdown.distributableCents.coerceAtLeast(0L),
            budgets = allBudgets,
            onDismiss = { onCloseAllocateFreeYear() },
            onConfirm = { targetBudget, partCents ->
                viewModel.allocateFreeYearMoneyToBudget(targetBudget, partCents)
                onCloseAllocateFreeYear()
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
            onDismiss = { onCloseMonthEndSavings() },
            onConfirm = { savedCents, goalId ->
                viewModel.saveMonthlySavingsDecision(state.selectedYearMonth, savedCents, goalId)
                onCloseMonthEndSavings()
            }
        )
    }
}

/** Fixposten editor: edit, new (income / expense) or prefilled from an uploaded contract analysis. */
@Composable
internal fun FixedItemDialogHost(
    state: FinanzKompassUiState,
    aiState: AiAuxiliaryState,
    viewModel: FinanzKompassViewModel,
    editingFixedItem: FixedItemEntity?,
    newFixedItemType: String?,
    onReadContract: (FixedItemEntity) -> Unit,
    onClearEditingFixedItem: () -> Unit,
    onClearNewFixedItemType: () -> Unit
) {
    val uploadedContract = aiState.uploadedContractAnalysis
    if (editingFixedItem != null || newFixedItemType != null || uploadedContract != null) {
        // Document read for an existing Fixposten: its editor opens with the data of the document filled in
        val uploadTarget = uploadedContract?.takeIf { editingFixedItem == null }?.let {
            (state.fixedExpenseItems + state.fixedIncomeItems).firstOrNull { item -> item.id == aiState.contractUploadTargetId }
        }
        val storedItem = editingFixedItem ?: uploadTarget
        val shownItem = remember(storedItem, uploadTarget, uploadedContract) {
            if (uploadedContract != null) uploadTarget?.withContractData(uploadedContract) ?: storedItem else storedItem
        }
        FixedItemEditDialog(
            existing = shownItem,
            initialType = shownItem?.type ?: newFixedItemType ?: FixedItemType.EXPENSE,
            prefillFromContract = if (storedItem == null) uploadedContract else null,
            isFilledFromDocument = uploadTarget != null,
            onReadContract = editingFixedItem?.takeIf { state.settings.aiFeaturesEnabled && !aiState.isAnalyzingContract }
                ?.let { item -> { onReadContract(item) } },
            categories = state.categories,
            accounts = state.accounts.map { it.account },
            onDismiss = {
                onClearEditingFixedItem()
                onClearNewFixedItemType()
                if (uploadedContract != null) viewModel.clearUploadedContractAnalysis()
            },
            onDelete = { item ->
                viewModel.deleteFixedItem(storedItem ?: item)
                if (uploadTarget != null) viewModel.clearUploadedContractAnalysis()
                onClearEditingFixedItem()
            },
            onSave = { title, type, cents, interval, day, catId, accId, isContract, provider, noticeDays, noticeMonths, endDate, startInput,
                tariffDetails, switchDisadvantages, isBestTariff, contractExtract ->
                if (storedItem == null && uploadedContract != null) {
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
                        isBestTariff = isBestTariff,
                        contractExtract = contractExtract
                    )
                } else {
                    viewModel.saveFixedItem(
                        existing = storedItem,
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
                        isBestTariff = isBestTariff,
                        contractExtract = contractExtract
                    )
                    if (uploadTarget != null) viewModel.clearUploadedContractAnalysis()
                }
                onClearEditingFixedItem()
                onClearNewFixedItemType()
            }
        )
    }
}

/** Account editor (new or existing account, delete with moving its bookings). */
@Composable
internal fun AccountDialogHost(
    state: FinanzKompassUiState,
    viewModel: FinanzKompassViewModel,
    editingAccount: AccountEntity?,
    showNewAccountDialog: Boolean,
    onClearEditingAccount: () -> Unit,
    onCloseNewAccount: () -> Unit
) {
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
                onClearEditingAccount()
                onCloseNewAccount()
            },
            onDelete = { acc, moveToId ->
                viewModel.deleteAccount(acc, moveToId)
                onClearEditingAccount()
            },
            onSave = { name, type, targetBalanceCents, icon, color, fundingAccountId ->
                viewModel.saveAccount(editingAccount, name, type, targetBalanceCents, icon, color, fundingAccountId = fundingAccountId)
                onClearEditingAccount()
                onCloseNewAccount()
            }
        )
    }
}

/** Savings goal editor (new or existing goal). */
@Composable
internal fun SavingsGoalDialogHost(
    viewModel: FinanzKompassViewModel,
    editingSavingsGoal: SavingsGoalEntity?,
    showNewSavingsGoalDialog: Boolean,
    onClearEditingSavingsGoal: () -> Unit,
    onCloseNewSavingsGoal: () -> Unit
) {
    if (editingSavingsGoal != null || showNewSavingsGoalDialog) {
        SavingsGoalEditDialog(
            existing = editingSavingsGoal,
            onDismiss = {
                onClearEditingSavingsGoal()
                onCloseNewSavingsGoal()
            },
            onDelete = { g ->
                viewModel.deleteSavingsGoal(g)
                onClearEditingSavingsGoal()
            },
            onSave = { name, target, current, icon, color ->
                viewModel.saveSavingsGoal(editingSavingsGoal, name, target, current, icon, color)
                onClearEditingSavingsGoal()
                onCloseNewSavingsGoal()
            }
        )
    }
}

/** Adopting a checked insurance as Fixposten, linking it to an existing one or marking it as not needed. */
@Composable
internal fun InsuranceAdoptDialogHost(
    state: FinanzKompassUiState,
    viewModel: FinanzKompassViewModel,
    insuranceForAdoptDialog: InsuranceCheckEntity?,
    onClose: () -> Unit
) {
    insuranceForAdoptDialog?.let { ins ->
        InsuranceAdoptDialog(
            insurance = ins,
            fixedExpenseItems = state.fixedExpenseItems,
            onDismiss = { onClose() },
            onAdoptAsNew = { cents, interval, provider ->
                viewModel.adoptInsuranceAsFixedItem(ins, cents, interval, provider)
                onClose()
            },
            onLinkExisting = { fixId ->
                viewModel.linkInsuranceToFixedItem(ins, fixId)
                onClose()
            },
            onMarkNotNeeded = {
                viewModel.updateInsuranceStatus(ins, InsuranceStatus.NOT_NEEDED)
                onClose()
            }
        )
    }
}

/** CSV import (and first bank import preview): pick account and file, review and commit the bookings. */
@Composable
internal fun CsvImportDialogHost(
    state: FinanzKompassUiState,
    aiState: AiAuxiliaryState,
    viewModel: FinanzKompassViewModel,
    showCsvImportDialog: Boolean,
    onPickCsvFile: (AccountEntity) -> Unit,
    onClose: () -> Unit
) {
    if (showCsvImportDialog || aiState.isParsingCsv || aiState.csvPreview != null) {
        CsvImportDialog(
            title = if (aiState.isBankPreview) "Erste Buchungen prüfen" else "CSV importieren",
            accounts = state.accounts.map { it.account },
            categories = state.categories,
            existingTransactions = state.allTransactions,
            fixedItems = state.fixedIncomeItems + state.fixedExpenseItems,
            preview = aiState.csvPreview,
            aiState = aiState,
            onPickCsvFile = onPickCsvFile,
            onToggleItem = viewModel::toggleCsvPreviewItemSelected,
            onSetAllSelected = viewModel::setAllCsvPreviewItemsSelected,
            onUpdateItemCategory = viewModel::updateCsvPreviewItemCategory,
            onUpdateItemDetails = viewModel::updateCsvPreviewItemDetails,
            onSkipWebLookup = viewModel::cancelCsvWebLookup,
            onCommitImport = { items, remRules ->
                viewModel.commitCsvImport(items, remRules)
                onClose()
            },
            onDismiss = {
                viewModel.clearCsvPreview()
                onClose()
            }
        )
    }
}

/** Lent money dialogs: marking an expense as lent and marking lent money as paid back. */
@Composable
internal fun IouDialogs(
    state: FinanzKompassUiState,
    viewModel: FinanzKompassViewModel,
    iouSplitTx: TransactionEntity?,
    iouSettleItem: OpenIouItem?,
    onCloseIouSplit: () -> Unit,
    onCloseIouSettle: () -> Unit
) {
    iouSplitTx?.let { targetTx ->
        val existingShares = state.iouShares.filter { it.expenseTransactionId == targetTx.id }
        IouSplitDialog(
            transaction = targetTx,
            existingShares = existingShares,
            onSaveShares = { inputs ->
                viewModel.saveIouSharesForExpense(targetTx, inputs)
                onCloseIouSplit()
            },
            onDismiss = { onCloseIouSplit() }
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
                onCloseIouSettle()
            },
            onSettleWithIncome = { incTx ->
                viewModel.settleIouShareWithTransaction(targetItem.share, incTx)
                onCloseIouSettle()
            },
            onDismiss = { onCloseIouSettle() }
        )
    }
}
