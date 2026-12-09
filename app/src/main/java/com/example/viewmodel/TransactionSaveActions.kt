package com.example.viewmodel

import com.example.data.model.AccountEntity
import com.example.data.model.BillingInterval
import com.example.data.model.BudgetPeriod
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isProratedFixedShare
import com.example.data.model.isTransferCounterpart
import com.example.data.repository.syncSavingsGoalsForChanges
import com.example.domain.BookingImpactCalculations
import com.example.domain.CashDepositMatcher
import com.example.domain.CsvFixedItemMatching
import com.example.domain.CsvMerchantRuleMatching
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.MerchantNameExtractor
import com.example.domain.PayPalTransferMatcher
import kotlinx.coroutines.flow.update

/**
 * Saving a booking from the booking dialog ([saveTransaction] / [saveTransactionNow]) with smart refund, merchant
 * rule, Fixposten, split and transfer handling. Part of [FinanzKompassViewModel].
 */
interface TransactionSaveActions : ViewModelCore, TransactionHelpers, TransferActions, TransactionActions {

    // --- Transactions CRUD + Smart Refund / Rule / Fixed-Cost Handling ---

    fun saveTransaction(
        existing: TransactionEntity?,
        merchantInput: String,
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
        rememberMerchantRule: Boolean,
        fixedItemAdjustmentCents: Long? = null, // If non-null, updates linked FixedItem amount
        createNewFixedItemTitle: String? = null, // If non-null, creates new annual Fixposten and links it
        linkedRefundTxId: Long? = existing?.linkedRefundTxId,
        refundTargetYearMonth: String? = existing?.refundTargetYearMonth,
        applyFixedRuleToAll: Boolean = false,
        spreadStartYearMonth: String? = null, // First month of a spread cost, null = month of the booking
        savingsGoalId: Long? = existing?.savingsGoalId,
        transferAccountId: Long? = existing?.transferAccountId,
        isManualCashDeposit: Boolean = existing?.let(CashDepositMatcher::hasManualCashDepositMarker) ?: false,
        splitSpec: TransactionSplitSpec? = null,
        linkedCostExpenseIds: List<Long>? = null // Costs of an income ("Versand"); null keeps the current ones
    ) {
        launchIo {
            // The form may be older than the booking (a sync or the duplicate check changed it meanwhile): the edits
            // are applied to its current state, and a booking deleted meanwhile is not brought back
            val all = repository.getAllTransactionsOnce()
            val fresh = existing?.let { old -> all.firstOrNull { it.id == old.id } }
            if (existing != null && fresh == null) {
                emitMessage("Die Buchung wurde inzwischen gelöscht – nichts gespeichert.")
                return@launchIo
            }
            val linkHint = fresh?.let { old ->
                val changed = old.amountCents != amountCents || old.type != type || old.yearMonth != yearMonth
                if (changed) linkedBookingsHint(old, all) else null
            }
            saveTransactionNow(
                existing = fresh,
                merchantInput = merchantInput,
                rawPurpose = rawPurpose,
                amountCents = amountCents,
                type = type,
                yearMonth = yearMonth,
                dayOfMonth = dayOfMonth,
                accountId = accountId,
                categoryId = categoryId,
                allocationMode = allocationMode,
                spreadMonthsCount = spreadMonthsCount,
                incomeAllocationScope = incomeAllocationScope,
                fixedItemId = fixedItemId,
                rememberMerchantRule = rememberMerchantRule,
                fixedItemAdjustmentCents = fixedItemAdjustmentCents,
                createNewFixedItemTitle = createNewFixedItemTitle,
                linkedRefundTxId = linkedRefundTxId,
                refundTargetYearMonth = refundTargetYearMonth,
                applyFixedRuleToAll = applyFixedRuleToAll,
                spreadStartYearMonth = spreadStartYearMonth,
                savingsGoalId = savingsGoalId,
                transferAccountId = transferAccountId,
                isManualCashDeposit = isManualCashDeposit,
                splitSpec = splitSpec,
                linkedCostExpenseIds = linkedCostExpenseIds
            )
            linkHint?.let { emitMessage(it) }
        }
    }

    /** "Hinweis: …" when refunds, split parts or IOU shares hang on [tx] and may no longer fit after a change. */
    suspend fun linkedBookingsHint(tx: TransactionEntity, all: List<TransactionEntity>): String? {
        val parts = buildList {
            all.count { it.linkedRefundTxId == tx.id && it.id != tx.id }.takeIf { it > 0 }?.let { add("$it Erstattung(en)") }
            all.count { it.splitParentTxId == tx.id }.takeIf { it > 0 }?.let { add("$it Teilbuchung(en)") }
            all.count { it.costOfIncomeTxId == tx.id }.takeIf { it > 0 }?.let { add("$it Kosten") }
            repository.getIouSharesForExpenseOnce(tx.id).size.takeIf { it > 0 }?.let { add("$it Auslage(n)") }
        }
        if (parts.isEmpty()) return null
        return "Hinweis: Mit dieser Buchung sind ${parts.joinToString(", ")} verknüpft – bitte prüfen, ob sie noch passen."
    }

    suspend fun saveTransactionNow(
        existing: TransactionEntity?,
        merchantInput: String,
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
        rememberMerchantRule: Boolean,
        fixedItemAdjustmentCents: Long? = null,
        createNewFixedItemTitle: String? = null,
        linkedRefundTxId: Long? = existing?.linkedRefundTxId,
        refundTargetYearMonth: String? = existing?.refundTargetYearMonth,
        applyFixedRuleToAll: Boolean = false,
        spreadStartYearMonth: String? = null,
        savingsGoalId: Long? = existing?.savingsGoalId,
        transferAccountId: Long? = existing?.transferAccountId,
        isManualCashDeposit: Boolean = existing?.let(CashDepositMatcher::hasManualCashDepositMarker) ?: false,
        splitSpec: TransactionSplitSpec? = null,
        linkedCostExpenseIds: List<Long>? = null // Costs of an income ("Versand"); null keeps the current ones
    ) {
        // All writes of one save (booking, split part, rule, fixed item, placeholders) land together or not at all
        repository.atomically {
            val createdAccountsForUndo = mutableListOf<AccountEntity>()
            val resolvedAccountId = ensureAccountId(accountId, createdAccountsForUndo)
            val trimmedMerchant = merchantInput.trim()
            val safeDay = dayOfMonth.coerceIn(1, DateUtils.daysInMonth(yearMonth))
            val dateKey = DateUtils.makeDateKey(yearMonth, safeDay)

            val validSplit = splitSpec?.takeIf { it.splitAmountCents in 1L until amountCents }
            val effectiveMainAmountCents = if (validSplit != null) {
                amountCents - validSplit.splitAmountCents
            } else {
                amountCents
            }

            var resolvedFixedId = fixedItemId
            var createdFixedForUndo: FixedItemEntity? = null
            var syncedPlaceholdersForUndo = emptyList<TransactionEntity>()
            val fixedSnapshotsForUndo = mutableMapOf<Long, FixedItemEntity>()

            if (!createNewFixedItemTitle.isNullOrBlank()) {
                val newFixed = FixedItemEntity(
                    title = createNewFixedItemTitle.trim(),
                    type = if (type == TransactionType.INCOME) FixedItemType.INCOME else FixedItemType.EXPENSE,
                    amountCents = effectiveMainAmountCents,
                    interval = BillingInterval.ANNUAL,
                    dayOfMonth = safeDay,
                    categoryId = categoryId,
                    accountId = resolvedAccountId,
                    isContract = false,
                    startYearMonth = minOf(yearMonth, DateUtils.currentYearMonth())
                )
                val id = repository.upsertFixedItem(newFixed)
                resolvedFixedId = id
                createdFixedForUndo = newFixed.copy(id = id)
            } else if (resolvedFixedId != null && fixedItemAdjustmentCents != null) {
                val targetFixed = repository.getFixedItemsOnce().firstOrNull { it.id == resolvedFixedId }
                if (targetFixed != null) {
                    fixedSnapshotsForUndo.putIfAbsent(targetFixed.id, targetFixed)
                    val adjustedFixed = targetFixed.copy(amountCents = fixedItemAdjustmentCents)
                    repository.upsertFixedItem(adjustedFixed)
                    // Otherwise e.g. the November auto-booking keeps the old amount after adjusting it via October
                    syncedPlaceholdersForUndo = syncAutoPlaceholders(adjustedFixed, exceptTxId = existing?.id)
                }
            }

            val preliminaryCleanName = if (trimmedMerchant.isNotBlank()) {
                trimmedMerchant
            } else {
                MerchantNameExtractor.extractCleanName(
                    rawText = rawPurpose,
                    fallbackMerchant = merchantInput
                )
            }

            // Auto-detect refund if user logged positive income matching recent expense or refund keyword
            var resolvedType = type
            var resolvedCategoryId = if (type == TransactionType.TRANSFER) null else categoryId
            var resolvedLinkedRefundTxId = linkedRefundTxId
            var retroactivelyUpdatedPayPal = emptyList<TransactionEntity>()
            if (existing == null && type == TransactionType.INCOME && !isManualCashDeposit) {
                val allTx = repository.getAllTransactionsOnce()
                val acc = repository.getAccountsOnce().firstOrNull { it.id == resolvedAccountId }
                val cats = repository.getCategoriesOnce()
                val isTrInterest = acc != null && MerchantNameExtractor.isTradeRepublicInterest(
                    sourceAccountName = acc.name,
                    merchantOrCounterparty = preliminaryCleanName,
                    rawPurpose = rawPurpose,
                    signedCents = effectiveMainAmountCents
                )
                if (isTrInterest) {
                    if (resolvedCategoryId == null) {
                        resolvedCategoryId = cats.firstOrNull { it.name.equals("Zinsen", ignoreCase = true) }?.id
                    }
                } else {
                    if (savingsGoalId == null && MerchantNameExtractor.isAutoRefundMerchant(preliminaryCleanName, "$merchantInput $rawPurpose")) {
                        val matchedExpense = allTx
                            .filter {
                                it.type == TransactionType.EXPENSE &&
                                    !it.isAutoGeneratedFixed &&
                                    it.merchantName.equals(preliminaryCleanName, ignoreCase = true) &&
                                    it.amountCents >= effectiveMainAmountCents
                            }
                            .maxByOrNull { it.dateKey }
                        resolvedType = TransactionType.REFUND
                        if (resolvedCategoryId == null) resolvedCategoryId = matchedExpense?.categoryId
                        if (resolvedLinkedRefundTxId == null) resolvedLinkedRefundTxId = matchedExpense?.id
                    } else if (acc != null && acc.name.contains("paypal", ignoreCase = true) && resolvedFixedId == null) {
                        // PayPal rule: >= 2x from the same person on PayPal -> Freizeit & Sport
                        val previousFromSameSender = allTx.filter {
                            it.accountId == resolvedAccountId &&
                                it.type == TransactionType.INCOME &&
                                it.merchantName.equals(preliminaryCleanName, ignoreCase = true)
                        }
                        if (previousFromSameSender.isNotEmpty()) {
                            val freizeitId = cats.firstOrNull { it.name.contains("freizeit", ignoreCase = true) }?.id
                            if (freizeitId != null) {
                                if (resolvedCategoryId == null) resolvedCategoryId = freizeitId
                                val uncategorizedEarlier = previousFromSameSender.filter { it.categoryId == null }
                                if (uncategorizedEarlier.isNotEmpty()) {
                                    retroactivelyUpdatedPayPal = uncategorizedEarlier
                                    uncategorizedEarlier.forEach { oldTx ->
                                        repository.upsertTransaction(oldTx.copy(categoryId = freizeitId))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (resolvedType != TransactionType.EXPENSE && resolvedType != TransactionType.INCOME) {
                resolvedFixedId = null
            }

            var resolvedTransferAccountId: Long? = null
            val isUnchangedCounterpart = existing?.isTransferCounterpart == true &&
                existing.accountId == resolvedAccountId &&
                transferAccountId == null
            if (resolvedType == TransactionType.TRANSFER && !isUnchangedCounterpart) {
                val rawTargetId = transferAccountId
                    ?: existing?.transferAccountId
                    ?: PayPalTransferMatcher.findPayPalAccount(repository.getAccountsOnce())?.id
                val ensuredTargetId = rawTargetId?.let { ensureAccountId(it, createdAccountsForUndo) }
                resolvedTransferAccountId = ensuredTargetId?.takeIf { it != resolvedAccountId }
                if (resolvedTransferAccountId == null) resolvedType = TransactionType.EXPENSE
            }
            if (resolvedType == TransactionType.TRANSFER) {
                resolvedCategoryId = null
            }

            val accountsById = repository.getAccountsOnce().associateBy { it.id }
            val cleanName = when {
                trimmedMerchant.isNotBlank() -> trimmedMerchant
                resolvedType == TransactionType.TRANSFER -> {
                    val srcIsCash = accountsById[resolvedAccountId]?.let(CashDepositMatcher::isCashAccount) == true
                    val dstIsCash = resolvedTransferAccountId?.let { accountsById[it]?.let(CashDepositMatcher::isCashAccount) } == true
                    when {
                        dstIsCash && !srcIsCash -> "Geld abheben"
                        srcIsCash && !dstIsCash -> "Bareinzahlung"
                        else -> "Umbuchung"
                    }
                }
                else -> preliminaryCleanName
            }

            val linkedFixedEntity = resolvedFixedId?.let { fid ->
                repository.getFixedItemsOnce().firstOrNull { it.id == fid }
            }
            if (resolvedType != TransactionType.TRANSFER && resolvedCategoryId == null && linkedFixedEntity?.categoryId != null) {
                resolvedCategoryId = linkedFixedEntity.categoryId
            }

            // A monthly share stays a share when e.g. only its category changes; another amount is the real payment
            val isShare = existing != null && existing.isProratedFixedShare
            val keepsShare = isShare && effectiveMainAmountCents == existing.amountCents && resolvedFixedId == existing.fixedItemId
            val (finalAllocMode, finalSpreadCount) = resolveAllocationForFixedItem(
                fixed = linkedFixedEntity.takeIf { !keepsShare },
                requestedMode = allocationMode,
                requestedSpreadCount = spreadMonthsCount
            )
            val finalRefundTargetYm = if (
                resolvedType == TransactionType.REFUND &&
                !refundTargetYearMonth.isNullOrBlank() &&
                refundTargetYearMonth != yearMonth
            ) {
                refundTargetYearMonth
            } else null

            val isCategoryManualNow = when {
                resolvedCategoryId == null -> false
                rememberMerchantRule -> false
                existing == null -> true
                existing.categoryId != resolvedCategoryId -> true
                else -> existing.isCategoryManual
            }

            val resolvedSavingsGoalId = if (resolvedType == TransactionType.INCOME && resolvedFixedId == null) {
                savingsGoalId
            } else {
                null
            }
            val resolvedIncomeScope = when {
                resolvedFixedId != null -> IncomeAllocationScope.MONTHLY
                resolvedSavingsGoalId != null -> IncomeAllocationScope.SAVINGS_GOAL
                incomeAllocationScope == IncomeAllocationScope.SAVINGS_GOAL -> IncomeAllocationScope.MONTHLY
                else -> incomeAllocationScope
            }

            var resolvedRawPurpose = if (isShare && !keepsShare) "" else rawPurpose.ifBlank { existing?.rawPurpose.orEmpty() }
            val wasManualCashDepositBefore = existing?.let(CashDepositMatcher::hasManualCashDepositMarker) == true
            val applyCashDepositFlag = resolvedType == TransactionType.INCOME &&
                existing?.externalHash.isNullOrBlank() &&
                accountsById[resolvedAccountId]?.let(CashDepositMatcher::isCashAccount) != true
            if (applyCashDepositFlag) {
                resolvedRawPurpose = CashDepositMatcher.withManualCashDepositMarker(resolvedRawPurpose, isManualCashDeposit)
            } else if (wasManualCashDepositBefore) {
                resolvedRawPurpose = CashDepositMatcher.withManualCashDepositMarker(resolvedRawPurpose, false)
            }
            if (validSplit != null) {
                resolvedRawPurpose = CashDepositMatcher.appendSplitNote(
                    rawPurpose = resolvedRawPurpose,
                    currentBeforeSplitCents = amountCents,
                    newlySplitCents = validSplit.splitAmountCents
                )
            }

            val newlyMarkedManualCashDeposit = applyCashDepositFlag && isManualCashDeposit && !wasManualCashDepositBefore
            // Back payment of an income for several months (savings-goal incomes stay in their month)
            val isIncomeBackPay = resolvedType == TransactionType.INCOME &&
                allocationMode == ExpenseAllocationMode.CUSTOM_RANGE &&
                resolvedSavingsGoalId == null

            val txToSave = TransactionEntity(
                id = existing?.id ?: 0L,
                merchantName = cleanName,
                rawPurpose = resolvedRawPurpose,
                amountCents = effectiveMainAmountCents,
                type = resolvedType,
                yearMonth = yearMonth,
                dayOfMonth = safeDay,
                dateKey = dateKey,
                accountId = resolvedAccountId,
                categoryId = resolvedCategoryId,
                fixedItemId = resolvedFixedId,
                allocationMode = when {
                    resolvedType == TransactionType.EXPENSE -> finalAllocMode
                    isIncomeBackPay -> ExpenseAllocationMode.CUSTOM_RANGE
                    else -> ExpenseAllocationMode.SINGLE_MONTH
                },
                spreadStartYearMonth = spreadStartYearMonth
                    ?.takeIf {
                        (resolvedType == TransactionType.EXPENSE && finalAllocMode != ExpenseAllocationMode.SINGLE_MONTH) ||
                            isIncomeBackPay
                    }
                    ?: yearMonth,
                spreadMonthsCount = when {
                    resolvedType == TransactionType.EXPENSE -> finalSpreadCount
                    isIncomeBackPay -> spreadMonthsCount.coerceIn(1, 60)
                    else -> 1
                },
                incomeAllocationScope = resolvedIncomeScope,
                externalHash = existing?.externalHash?.takeUnless { isShare && !keepsShare && resolvedFixedId == existing.fixedItemId },
                linkedRefundTxId = if (resolvedType == TransactionType.REFUND) resolvedLinkedRefundTxId else null,
                refundTargetYearMonth = finalRefundTargetYm,
                isAutoGeneratedFixed = existing?.isAutoGeneratedFixed == true && (keepsShare || !isShare),
                isHidden = existing?.isHidden ?: false,
                isCategoryManual = isCategoryManualNow,
                transferAccountId = resolvedTransferAccountId,
                isTransferReviewed = if (newlyMarkedManualCashDeposit) {
                    false
                } else {
                    existing?.isTransferReviewed == true ||
                        existing?.type == TransactionType.TRANSFER ||
                        resolvedType == TransactionType.TRANSFER
                },
                savingsGoalId = resolvedSavingsGoalId,
                splitParentTxId = existing?.splitParentTxId,
                costOfIncomeTxId = existing?.costOfIncomeTxId
                    ?.takeIf { resolvedType == TransactionType.EXPENSE && resolvedFixedId == null },
                createdAt = existing?.createdAt ?: System.currentTimeMillis()
            )

            val savedId = repository.upsertTransaction(txToSave)
            var createdSplitTxId: Long? = null
            if (validSplit != null) {
                val refreshedAccountsById = repository.getAccountsOnce().associateBy { it.id }
                val allCategoriesById = repository.getCategoriesOnce().associateBy { it.id }
                val splitEntity = if (validSplit.splitType == TransactionType.TRANSFER) {
                    val otherAccId = validSplit.splitTransferTargetAccountId
                        ?.let { ensureAccountId(it, createdAccountsForUndo) }
                        ?.takeIf { it != resolvedAccountId }
                    val updatedAccs = repository.getAccountsOnce().associateBy { it.id }
                    val isIncomingMain = resolvedType == TransactionType.INCOME || resolvedType == TransactionType.REFUND
                    val splitSrcId = if (isIncomingMain && otherAccId != null) otherAccId else resolvedAccountId
                    val splitDstId = if (isIncomingMain && otherAccId != null) resolvedAccountId else otherAccId
                    val srcIsCash = updatedAccs[splitSrcId]?.let(CashDepositMatcher::isCashAccount) == true
                    val dstIsCash = splitDstId?.let { updatedAccs[it]?.let(CashDepositMatcher::isCashAccount) } == true
                    val defaultSplitTitle = when {
                        dstIsCash && !srcIsCash -> "Geld abheben"
                        srcIsCash && !dstIsCash -> "Bareinzahlung"
                        else -> "Umbuchung"
                    }
                    TransactionEntity(
                        merchantName = validSplit.splitMerchantName.trim().ifBlank { defaultSplitTitle },
                        rawPurpose = "Teilbetrag von $cleanName (${CurrencyUtils.formatEuro(amountCents)})",
                        amountCents = validSplit.splitAmountCents,
                        type = TransactionType.TRANSFER,
                        yearMonth = yearMonth,
                        dayOfMonth = safeDay,
                        dateKey = dateKey,
                        accountId = splitSrcId,
                        categoryId = null,
                        transferAccountId = splitDstId,
                        isTransferReviewed = true
                    )
                } else {
                    val splitCat = validSplit.splitCategoryId?.let { allCategoriesById[it] }
                    val splitIncomeScope = if (
                        validSplit.splitType == TransactionType.INCOME &&
                        splitCat?.isIncome == true &&
                        splitCat.budgetPeriod == BudgetPeriod.ANNUAL
                    ) {
                        IncomeAllocationScope.ANNUAL
                    } else {
                        IncomeAllocationScope.MONTHLY
                    }
                    TransactionEntity(
                        merchantName = validSplit.splitMerchantName.trim().ifBlank { cleanName },
                        rawPurpose = "Teilbetrag von $cleanName (${CurrencyUtils.formatEuro(amountCents)})",
                        amountCents = validSplit.splitAmountCents,
                        type = validSplit.splitType,
                        yearMonth = yearMonth,
                        dayOfMonth = safeDay,
                        dateKey = dateKey,
                        accountId = resolvedAccountId,
                        categoryId = validSplit.splitCategoryId,
                        incomeAllocationScope = splitIncomeScope,
                        isCategoryManual = validSplit.splitCategoryId != null
                    )
                }
                @Suppress("UNUSED_VARIABLE")
                val unusedRefreshed = refreshedAccountsById
                createdSplitTxId = repository.upsertTransaction(splitEntity.copy(splitParentTxId = savedId))
            }

            // Costs linked to the income (only a variable income keeps them)
            val costLinkChanges = when {
                resolvedType == TransactionType.INCOME && resolvedFixedId == null ->
                    linkedCostExpenseIds?.let { relinkIncomeCosts(savedId, it.toSet()) }.orEmpty()
                existing?.type == TransactionType.INCOME -> relinkIncomeCosts(savedId, emptySet())
                else -> emptyList()
            }
            val goalSnapshotsForUndo = syncSavingsGoalsForChanges(
                listOf(existing to txToSave.copy(id = savedId)) + costLinkChanges
            )
            // Still the same side of the same transfer (only amount, date or the paying account changed): the other side
            // keeps its role and follows the amount. Releasing it would create money on one account or lose it on the other.
            val keepsTransferRole = existing != null && existing.type == TransactionType.TRANSFER &&
                resolvedType == TransactionType.TRANSFER &&
                if (existing.isTransferCounterpart) {
                    existing.accountId == resolvedAccountId && resolvedTransferAccountId == null
                } else {
                    existing.transferAccountId == resolvedTransferAccountId
                }
            val releasedPartnerForUndo = if (keepsTransferRole) {
                existing?.takeIf { it.amountCents != effectiveMainAmountCents }
                    ?.let { resizeTransferPartner(it, effectiveMainAmountCents) }
            } else {
                existing
                    ?.takeIf {
                        it.type != resolvedType || it.transferAccountId != resolvedTransferAccountId ||
                            it.accountId != resolvedAccountId || it.amountCents != effectiveMainAmountCents
                    }
                    ?.let { releaseTransferPartner(it) }
            }

            val deletedAutoPlaceholders = mutableListOf<TransactionEntity>()
            val retroFixedUpdatedSnapshots = mutableListOf<TransactionEntity>()
            val retroCategoryUpdatedSnapshots = mutableListOf<TransactionEntity>()
            var prevRuleForUndo: MerchantRuleEntity? = null
            var createdRuleForUndo: MerchantRuleEntity? = null
            var updatedDayOfMonth: Int? = null
            val affectedBudgetMonths = mutableSetOf(yearMonth)
            if (finalRefundTargetYm != null) affectedBudgetMonths.add(finalRefundTargetYm)

            if (resolvedFixedId != null && !txToSave.isAutoGeneratedFixed) {
                // Remove duplicate auto-generated placeholder for this Fixposten in this month
                removeAutoPlaceholdersForFixed(
                    fixedItemId = resolvedFixedId,
                    yearMonth = yearMonth,
                    txType = resolvedType,
                    deletedAutoSnapshots = deletedAutoPlaceholders
                )

                // Permanently apply Fixposten link to all recurring bookings of this merchant if requested
                if (applyFixedRuleToAll && cleanName.isNotBlank()) {
                    val existingRules = repository.getMerchantRulesOnce()
                    val already = existingRules.firstOrNull { it.pattern.equals(cleanName, ignoreCase = true) }
                    prevRuleForUndo = already
                    val ruleCatId = resolvedCategoryId ?: linkedFixedEntity?.categoryId ?: already?.categoryId ?: 0L
                    val ruleEntity = MerchantRuleEntity(
                        id = already?.id ?: 0L,
                        pattern = already?.pattern ?: cleanName,
                        displayNameOverride = already?.displayNameOverride?.ifBlank { cleanName } ?: cleanName,
                        categoryId = ruleCatId,
                        linkedFixedItemId = resolvedFixedId
                    )
                    val savedRuleId = repository.upsertMerchantRule(ruleEntity)
                    if (already == null) createdRuleForUndo = ruleEntity.copy(id = savedRuleId)

                    val merchantKey = cleanName.trim().lowercase()
                    val matchingExisting = repository.getAllTransactionsOnce().filter { other ->
                        other.id != savedId &&
                            !other.isAutoGeneratedFixed &&
                            other.type == resolvedType &&
                            (linkedFixedEntity == null || other.fixedItemId == resolvedFixedId ||
                                CsvFixedItemMatching.isPlausibleFixedAmount(linkedFixedEntity, other.amountCents)) &&
                            (
                                other.merchantName.trim().lowercase() == merchantKey ||
                                    CsvMerchantRuleMatching.matchesMerchantRule(other.merchantName, other.rawPurpose, ruleEntity)
                                )
                    }
                    for (other in matchingExisting) {
                        val keepManualCat = other.isCategoryManual && other.categoryId != null
                        val nextCategoryId = if (keepManualCat) {
                            other.categoryId
                        } else {
                            resolvedCategoryId ?: other.categoryId ?: linkedFixedEntity?.categoryId
                        }
                        if (other.fixedItemId != resolvedFixedId || other.categoryId != nextCategoryId) {
                            retroFixedUpdatedSnapshots.add(other)
                            val (otherMode, otherCount) = resolveAllocationForFixedItem(
                                fixed = linkedFixedEntity,
                                requestedMode = other.allocationMode,
                                requestedSpreadCount = other.spreadMonthsCount
                            )
                            repository.upsertTransaction(
                                other.copy(
                                    fixedItemId = resolvedFixedId,
                                    categoryId = nextCategoryId,
                                    allocationMode = if (other.type == TransactionType.EXPENSE) otherMode else other.allocationMode,
                                    spreadMonthsCount = if (other.type == TransactionType.EXPENSE) otherCount else other.spreadMonthsCount,
                                    incomeAllocationScope = if (other.type == TransactionType.INCOME) IncomeAllocationScope.MONTHLY else other.incomeAllocationScope
                                )
                            )
                            affectedBudgetMonths.add(other.yearMonth)
                        }
                        removeAutoPlaceholdersForFixed(
                            fixedItemId = resolvedFixedId,
                            yearMonth = other.yearMonth,
                            txType = other.type,
                            deletedAutoSnapshots = deletedAutoPlaceholders
                        )
                    }
                }

                // Automatically update Fixposten's planned dayOfMonth from the chronologically latest real booking
                updatedDayOfMonth = syncFixedItemDayOfMonth(resolvedFixedId, fixedSnapshotsForUndo)
            }

            // Only update the merchant rule and retroactively sync other bookings when the user
            // explicitly opted into "Kategorie für diesen Anbieter merken" – single-booking manual
            // edits stay isolated and manually assigned bookings are never overwritten.
            val shouldUpdateMerchantRule = rememberMerchantRule &&
                resolvedCategoryId != null &&
                cleanName.isNotBlank() &&
                !MerchantNameExtractor.isGenericTechnicalLabel(cleanName)

            if (shouldUpdateMerchantRule) {
                val targetCatId = resolvedCategoryId
                val targetCat = repository.getCategoriesOnce().firstOrNull { it.id == targetCatId }
                val existingRules = repository.getMerchantRulesOnce()
                val alreadyRule = existingRules.firstOrNull { it.pattern.equals(cleanName, ignoreCase = true) }

                if (prevRuleForUndo == null && createdRuleForUndo == null) {
                    prevRuleForUndo = alreadyRule
                    val ruleEntity = MerchantRuleEntity(
                        id = alreadyRule?.id ?: 0L,
                        pattern = alreadyRule?.pattern ?: cleanName,
                        displayNameOverride = alreadyRule?.displayNameOverride?.ifBlank { cleanName } ?: cleanName,
                        categoryId = targetCatId,
                        linkedFixedItemId = alreadyRule?.linkedFixedItemId
                    )
                    val savedRuleId = repository.upsertMerchantRule(ruleEntity)
                    if (alreadyRule == null) createdRuleForUndo = ruleEntity.copy(id = savedRuleId)
                }

                val merchantKey = cleanName.trim().lowercase()
                val alreadyFixedIds = retroFixedUpdatedSnapshots.map { it.id }.toSet()
                val otherMerchantBookings = repository.getAllTransactionsOnce().filter { other ->
                    other.id != savedId &&
                        other.id !in alreadyFixedIds &&
                        !other.isAutoGeneratedFixed &&
                        !(other.isCategoryManual && other.categoryId != null) &&
                        isCompatibleTypeForCategorySync(resolvedType, other.type) &&
                        other.merchantName.trim().lowercase() == merchantKey &&
                        other.categoryId != targetCatId
                }
                for (other in otherMerchantBookings) {
                    val updatedScope = if (other.type == TransactionType.INCOME &&
                        other.fixedItemId == null &&
                        other.savingsGoalId == null &&
                        targetCat?.isIncome == true
                    ) {
                        if (targetCat.budgetPeriod == BudgetPeriod.ANNUAL) IncomeAllocationScope.ANNUAL else IncomeAllocationScope.MONTHLY
                    } else {
                        other.incomeAllocationScope
                    }
                    retroCategoryUpdatedSnapshots.add(other)
                    repository.upsertTransaction(
                        other.copy(
                            categoryId = targetCatId,
                            incomeAllocationScope = updatedScope
                        )
                    )
                    affectedBudgetMonths.add(other.yearMonth)
                }
            }

            // Refunds linked to an expense whose category changed move along with it
            val movedRefundSnapshots = mutableListOf<TransactionEntity>()
            if (existing != null && existing.type == TransactionType.EXPENSE && resolvedType == TransactionType.EXPENSE) {
                movedRefundSnapshots += moveLinkedRefundsWithExpense(existing, resolvedCategoryId)
            }
            val retroUpdated = retroFixedUpdatedSnapshots + retroCategoryUpdatedSnapshots
            if (retroUpdated.isNotEmpty()) {
                val currentById = repository.getAllTransactionsOnce().associateBy { it.id }
                retroUpdated.forEach { before ->
                    movedRefundSnapshots += moveLinkedRefundsWithExpense(before, currentById[before.id]?.categoryId)
                }
            }
            movedRefundSnapshots.forEach { affectedBudgetMonths.add(BookingImpactCalculations.effectiveRefundYearMonth(it)) }

            // A back payment linked to a Fixposten replaces the auto-bookings of every month it covers
            if (isIncomeBackPay && resolvedFixedId != null) {
                BookingImpactCalculations.incomeSpread(txToSave)?.let { spread ->
                    BookingImpactCalculations.spreadMonths(spread).forEach { ym ->
                        removeAutoPlaceholdersForFixed(
                            fixedItemId = resolvedFixedId,
                            yearMonth = ym,
                            txType = TransactionType.INCOME,
                            deletedAutoSnapshots = deletedAutoPlaceholders
                        )
                        affectedBudgetMonths.add(ym)
                    }
                }
            }

            // If an existing booking was unlinked from a previous Fixposten, re-sync that old Fixposten's day
            val previousFixedId = existing?.fixedItemId
            if (previousFixedId != null && previousFixedId != resolvedFixedId) {
                syncFixedItemDayOfMonth(previousFixedId, fixedSnapshotsForUndo)
            }

            val label = buildString {
                append(if (existing == null) "Buchung „$cleanName“ gespeichert" else "Buchung „$cleanName“ aktualisiert")
                if (validSplit != null) {
                    append(" · ${CurrencyUtils.formatEuro(validSplit.splitAmountCents)} abgetrennt")
                }
                if (retroCategoryUpdatedSnapshots.isNotEmpty()) {
                    append(" · ${retroCategoryUpdatedSnapshots.size} weitere Buchungen aktualisiert")
                }
                if (retroFixedUpdatedSnapshots.isNotEmpty()) {
                    append(" · ${retroFixedUpdatedSnapshots.size} weitere mit Fixposten verknüpft")
                }
                if (updatedDayOfMonth != null) {
                    append(" · Plantag auf $updatedDayOfMonth. aktualisiert")
                }
                if (movedRefundSnapshots.isNotEmpty()) {
                    append(" · Kategorie")
                    append(linkedRefundsSuffix(movedRefundSnapshots.size).replaceFirst(" und", ""))
                    append(" angepasst")
                }
            }
            pushUndo(label) {
                movedRefundSnapshots.forEach { repository.upsertTransaction(it) }
                costLinkChanges.forEach { (previous, _) -> repository.upsertTransaction(previous) }
                createdSplitTxId?.let { repository.deleteTransactionById(it) }
                if (existing == null) {
                    repository.deleteTransactionById(savedId)
                } else {
                    repository.upsertTransaction(existing)
                }
                releasedPartnerForUndo?.let { repository.upsertTransaction(it) }
                syncedPlaceholdersForUndo.forEach { repository.upsertTransaction(it) }
                retroactivelyUpdatedPayPal.forEach { repository.upsertTransaction(it) }
                retroFixedUpdatedSnapshots.forEach { repository.upsertTransaction(it) }
                retroCategoryUpdatedSnapshots.forEach { repository.upsertTransaction(it) }
                deletedAutoPlaceholders.forEach { repository.upsertTransaction(it) }
                if (prevRuleForUndo != null) {
                    repository.upsertMerchantRule(prevRuleForUndo)
                } else if (createdRuleForUndo != null) {
                    repository.deleteMerchantRule(createdRuleForUndo)
                }
                createdFixedForUndo?.let { repository.deleteFixedItem(it) }
                fixedSnapshotsForUndo.values.forEach { repository.upsertFixedItem(it) }
                goalSnapshotsForUndo.forEach { repository.upsertSavingsGoal(it) }
                createdAccountsForUndo.forEach { repository.deleteAccount(it) }
            }

            if ((resolvedType == TransactionType.INCOME && resolvedSavingsGoalId == null) ||
                validSplit?.splitType == TransactionType.INCOME
            ) {
                importCommitter.offsetCashDeposits()?.let { pushUndo(it.label, it.revert) }
            }

            affectedBudgetMonths.forEach { ym -> checkAndNotifyBudgets(ym) }
        }
    }
}
