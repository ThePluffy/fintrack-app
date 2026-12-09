package com.example.data.repository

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
import com.example.domain.CashDepositMatcher
import com.example.domain.CsvBankImporter
import com.example.domain.CsvDuplicateDetection
import com.example.domain.CsvLiveCaptureMatching
import com.example.domain.CsvPreviewEditing
import com.example.domain.CurrencyUtils
import com.example.domain.FixedItemCalculations
import com.example.domain.ImportPreviewItem
import com.example.domain.MerchantNameExtractor
import com.example.domain.OwnTransferMatcher
import com.example.domain.PayPalTransferMatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Stores imported bookings (CSV file or bank connection). Usable without UI, e.g. from a background job. */
class ImportCommitter(private val repository: FinanceRepository) {

    class UndoStep(val label: String, val revert: suspend () -> Unit)

    class Result(
        val label: String,
        val importedCount: Int,
        val latestYearMonth: String?,
        val revert: suspend () -> Unit
    ) {
        companion object {
            fun nothing(message: String) = Result(message, 0, null) {}
        }
    }

    /**
     * [skipLiveContentDuplicates]: for a push notification with a known identity. An earlier live capture with the
     * same content is then a separate purchase (offered later under "Mögliche doppelte Buchungen"), not a repeat.
     */
    suspend fun commit(
        items: List<ImportPreviewItem>,
        rememberCategoriesAsRules: Boolean,
        skipLiveContentDuplicates: Boolean = false
    ): Result =
        // Lock first, then the database transaction: the same order everywhere, so two imports cannot block each other
        commitLock.withLock { repository.atomically { commitLocked(items, rememberCategoriesAsRules, skipLiveContentDuplicates) } }

    private suspend fun commitLocked(
        items: List<ImportPreviewItem>,
        rememberCategoriesAsRules: Boolean,
        skipLiveContentDuplicates: Boolean
    ): Result {
        val upgradedSnapshots = upgradeLiveCaptures(items)
        val upgradeLabel = if (upgradedSnapshots.isEmpty()) "" else "${upgradedSnapshots.size} Live-Buchung(en) bestätigt"
        val revertUpgrades: suspend () -> Unit = { upgradedSnapshots.forEach { repository.upsertTransaction(it) } }
        val result = commitNewRows(items, rememberCategoriesAsRules, skipLiveContentDuplicates)
        if (upgradedSnapshots.isEmpty()) return result
        return Result(
            label = if (result.importedCount > 0) "${result.label} · $upgradeLabel" else upgradeLabel,
            importedCount = result.importedCount,
            latestYearMonth = result.latestYearMonth,
            revert = {
                result.revert()
                revertUpgrades()
            }
        )
    }

    /**
     * Bank rows that confirm a booking captured live from a push notification: the live booking keeps its
     * date of purchase and takes over the bank's hash and text, so a later import recognises it immediately.
     * Returns the previous state of every changed booking.
     */
    private suspend fun upgradeLiveCaptures(items: List<ImportPreviewItem>): List<TransactionEntity> {
        val upgrades = items.filter { it.isDuplicate && it.upgradesLiveTxId != null && it.externalHash.isNotBlank() }
        if (upgrades.isEmpty()) return emptyList()
        val byId = repository.getAllTransactionsOnce().associateBy { it.id }
        val hashes = repository.getAllExternalHashes().toMutableSet()
        val snapshots = mutableListOf<TransactionEntity>()
        for (item in upgrades) {
            val live = byId[item.upgradesLiveTxId] ?: continue
            if (live.externalHash?.startsWith(CsvLiveCaptureMatching.LIVE_CAPTURE_HASH_PREFIX) != true) continue
            if (!hashes.add(item.externalHash)) continue
            snapshots.add(live)
            repository.upsertTransaction(CsvLiveCaptureMatching.upgradedLiveCapture(live, item))
        }
        return snapshots
    }

    private suspend fun commitNewRows(
        items: List<ImportPreviewItem>,
        rememberCategoriesAsRules: Boolean,
        skipLiveContentDuplicates: Boolean = false
    ): Result {
        val initialSelected = items.filter { it.isSelectedForImport && !it.isDuplicate }
        if (initialSelected.isEmpty()) {
            return Result.nothing("Keine neuen Buchungen zum Importieren ausgewählt.")
        }

        val existingTransactions = repository.getAllTransactionsOnce()
        val existingTxMap = existingTransactions.associateBy { it.id }
        val latestHashes = repository.getAllExternalHashes().toMutableSet()
        val consumedExistingIds = mutableSetOf<Long>()
        val existingTxByHash = existingTransactions
            .mapNotNull { tx -> tx.externalHash?.takeIf { it.isNotBlank() }?.let { it to tx } }
            .toMap()

        // Rows that are already stored keep their booking: a second identical purchase of the same day (two coffees)
        // must not be mistaken for the first one.
        // The preview may have matched a row by content or to a live booking (other hash), so its own id counts first.
        items.filter { it.isDuplicate }.forEach { dup ->
            (dup.duplicateOfTxId ?: existingTxByHash[dup.externalHash]?.id)?.let(consumedExistingIds::add)
        }

        // Final safety deduplication right before DB insert (protects against double-taps,
        // overlapping re-imports, or hash changes since preview generation).
        val selected = mutableListOf<ImportPreviewItem>()
        var strippedAtCommit = 0
        for (item in initialSelected) {
            val isReconcilingManual = item.reconcileTargetTxId != null && existingTxMap.containsKey(item.reconcileTargetTxId)
            if (!isReconcilingManual) {
                if (item.externalHash.isNotBlank() && !latestHashes.add(item.externalHash)) {
                    existingTxByHash[item.externalHash]?.let { consumedExistingIds.add(it.id) }
                    strippedAtCommit++
                    continue
                }
                // Money leaves the account for expenses and for the sending side of a transfer (e.g. ATM withdrawal)
                val isOutgoing = item.type == TransactionType.EXPENSE ||
                    (item.type == TransactionType.TRANSFER && item.transferAccountId != null)
                val signedCents = if (isOutgoing) -item.amountCents else item.amountCents
                val contentDup = CsvDuplicateDetection.findMatchingExistingDuplicate(
                    existingTransactions = if (!skipLiveContentDuplicates) existingTransactions
                    else existingTransactions.filterNot { it.externalHash?.startsWith(CsvLiveCaptureMatching.LIVE_CAPTURE_HASH_PREFIX) == true },
                    consumedExistingIds = consumedExistingIds,
                    accountId = item.accountId,
                    dateKey = item.dateKey,
                    amountCents = item.amountCents,
                    signedCents = signedCents,
                    candidateMerchant = item.merchantName,
                    candidatePurpose = item.rawPurpose,
                    candidateType = item.type
                )
                if (contentDup != null) {
                    consumedExistingIds.add(contentDup.id)
                    strippedAtCommit++
                    continue
                }
            }
            selected.add(item)
        }

        if (selected.isEmpty()) {
            return Result.nothing(
                if (strippedAtCommit > 0) "$strippedAtCommit doppelte Buchung(en) gestrichen – nichts neu zu importieren."
                else "Keine neuen Buchungen zum Importieren ausgewählt."
            )
        }

        var autoCreatedCashAccount: AccountEntity? = null
        val initialAccounts = repository.getAccountsOnce()
        val needsAutoCashAccount = selected.any {
            it.type == TransactionType.TRANSFER && it.transferAccountId == CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID
        }
        val resolvedCashAccountId: Long? = if (needsAutoCashAccount) {
            val existingCash = CashDepositMatcher.findCashAccount(initialAccounts)
            if (existingCash != null) {
                existingCash.id
            } else {
                val nextOrder = (initialAccounts.maxOfOrNull { it.sortOrder } ?: -1) + 1
                val created = CashDepositMatcher.newDefaultCashAccount(nextOrder)
                val id = repository.upsertAccount(created)
                autoCreatedCashAccount = created.copy(id = id)
                id
            }
        } else {
            CashDepositMatcher.findCashAccount(initialAccounts)?.id
        }

        val resolvedSelected = selected.map { item ->
            if (item.type == TransactionType.TRANSFER && item.transferAccountId == CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID) {
                item.copy(transferAccountId = resolvedCashAccountId)
            } else {
                item
            }
        }
        val accountById = repository.getAccountsOnce().associateBy { it.id }

        val allCategories = repository.getCategoriesOnce()
        val catMap = allCategories.associateBy { it.id }
        val allFixedItems = repository.getFixedItemsOnce()
        val fixedMap = allFixedItems.associateBy { it.id }
        val updatedManualSnapshots = mutableListOf<TransactionEntity>()
        val deletedAutoPlaceholders = mutableListOf<TransactionEntity>()
        val fixedDaySnapshots = mutableMapOf<Long, FixedItemEntity>()
        val touchedFixedIds = mutableSetOf<Long>()

        val firstPassItems = mutableListOf<ImportPreviewItem>()
        val deferredRefundItems = mutableListOf<ImportPreviewItem>()
        val directCounterpartEntities = mutableListOf<TransactionEntity>()
        val previewIdToInsertedTxId = mutableMapOf<String, Long>()

        for (item in resolvedSelected) {
            val targetManual = item.reconcileTargetTxId?.let { existingTxMap[it] }
            if (targetManual != null) {
                updatedManualSnapshots.add(targetManual)

                // Case 1: Bank cash deposit reconciles with a direct manual Bargeld -> Bank transfer (any custom title!)
                val isDirectCashDepositTransfer = targetManual.type == TransactionType.TRANSFER &&
                    targetManual.accountId != item.accountId &&
                    targetManual.transferAccountId == item.accountId &&
                    accountById[targetManual.accountId]?.let(CashDepositMatcher::isCashAccount) == true

                if (isDirectCashDepositTransfer) {
                    if (item.amountCents <= targetManual.amountCents) {
                        repository.upsertTransaction(
                            targetManual.copy(
                                amountCents = item.amountCents,
                                isTransferReviewed = true
                            )
                        )
                        directCounterpartEntities.add(
                            TransactionEntity(
                                merchantName = item.merchantName,
                                rawPurpose = CashDepositMatcher.appendCashOffsetNote(
                                    rawPurpose = item.rawPurpose,
                                    originalCents = item.amountCents,
                                    deductedCents = item.amountCents,
                                    fullOffset = true
                                ),
                                amountCents = item.amountCents,
                                type = TransactionType.TRANSFER,
                                yearMonth = item.yearMonth,
                                dayOfMonth = item.dayOfMonth,
                                dateKey = item.dateKey,
                                accountId = item.accountId,
                                categoryId = null,
                                externalHash = item.externalHash,
                                transferAccountId = null,
                                isTransferReviewed = true
                            )
                        )
                    } else {
                        val remainingIncome = item.amountCents - targetManual.amountCents
                        repository.upsertTransaction(
                            targetManual.copy(isTransferReviewed = true)
                        )
                        directCounterpartEntities.add(
                            TransactionEntity(
                                merchantName = item.merchantName,
                                rawPurpose = CashDepositMatcher.appendCashOffsetNote(
                                    rawPurpose = item.rawPurpose,
                                    originalCents = item.amountCents,
                                    deductedCents = targetManual.amountCents,
                                    fullOffset = false
                                ),
                                amountCents = remainingIncome,
                                type = TransactionType.INCOME,
                                yearMonth = item.yearMonth,
                                dayOfMonth = item.dayOfMonth,
                                dateKey = item.dateKey,
                                accountId = item.accountId,
                                categoryId = item.categoryId,
                                externalHash = item.externalHash,
                                transferAccountId = null,
                                isTransferReviewed = true
                            )
                        )
                    }
                    continue
                }

                // Case 2: Imported ATM withdrawal reconciles with a manual Konto -> Bargeld transfer
                if (item.type == TransactionType.TRANSFER && targetManual.type == TransactionType.TRANSFER &&
                    targetManual.accountId == item.accountId
                ) {
                    repository.upsertTransaction(
                        targetManual.copy(
                            merchantName = targetManual.merchantName.ifBlank { item.merchantName },
                            rawPurpose = item.rawPurpose.ifBlank { targetManual.rawPurpose },
                            amountCents = item.amountCents,
                            yearMonth = item.yearMonth,
                            dayOfMonth = item.dayOfMonth,
                            dateKey = item.dateKey,
                            accountId = item.accountId,
                            categoryId = null,
                            fixedItemId = null,
                            externalHash = item.externalHash,
                            transferAccountId = targetManual.transferAccountId ?: item.transferAccountId,
                            isTransferReviewed = true
                        )
                    )
                    previewIdToInsertedTxId[item.id] = targetManual.id
                    continue
                }

                // Automatically reconcile rounded manual booking with exact bank cent amount & date!
                // Keep the user's manually assigned category intact unless explicitly overridden in preview.
                val keepExistingManualCat = targetManual.isCategoryManual &&
                    targetManual.categoryId != null &&
                    !item.isCategoryManual
                val resolvedCatId = if (keepExistingManualCat) {
                    targetManual.categoryId
                } else {
                    item.categoryId ?: targetManual.categoryId
                }
                val resolvedIsManual = keepExistingManualCat || item.isCategoryManual
                val resolvedCat = resolvedCatId?.let { catMap[it] }
                val resolvedFixedId = if (item.type == TransactionType.EXPENSE || item.type == TransactionType.INCOME) {
                    item.linkedFixedItemId ?: targetManual.fixedItemId
                } else null
                val matchedFixed = resolvedFixedId?.let { fixedMap[it] }
                val (resolvedAllocMode, resolvedSpreadCount) = if (item.type == TransactionType.EXPENSE && matchedFixed != null) {
                    resolveAllocationForFixedItem(matchedFixed, targetManual.allocationMode, targetManual.spreadMonthsCount)
                } else {
                    targetManual.allocationMode to targetManual.spreadMonthsCount
                }
                val resolvedIncomeScope = if (
                    item.type == TransactionType.INCOME &&
                    resolvedFixedId == null &&
                    resolvedCat?.isIncome == true &&
                    resolvedCat.budgetPeriod == BudgetPeriod.ANNUAL
                ) {
                    IncomeAllocationScope.ANNUAL
                } else if (item.type == TransactionType.INCOME && resolvedFixedId != null) {
                    IncomeAllocationScope.MONTHLY
                } else {
                    targetManual.incomeAllocationScope
                }
                val resolvedRefundTarget = if (
                    item.type == TransactionType.REFUND &&
                    !item.refundTargetYearMonth.isNullOrBlank() &&
                    item.refundTargetYearMonth != item.yearMonth
                ) {
                    item.refundTargetYearMonth
                } else null

                val priorCashDeducted = CashDepositMatcher.deductedAmountCents(targetManual)
                val priorSplitDeducted = CashDepositMatcher.splitDeductedAmountCents(targetManual)
                val hasPriorCashOffset = priorCashDeducted > 0L
                val hasPriorSplit = !hasPriorCashOffset && priorSplitDeducted > 0L
                val remainingAfterCash = (item.amountCents - priorCashDeducted).coerceAtLeast(0L)
                val remainingAfterSplit = (item.amountCents - priorSplitDeducted).coerceAtLeast(0L)
                val reconciledType = if (hasPriorCashOffset && remainingAfterCash == 0L) {
                    TransactionType.TRANSFER
                } else {
                    item.type
                }
                val reconciledAmount = when {
                    hasPriorCashOffset && remainingAfterCash > 0L -> remainingAfterCash
                    hasPriorSplit -> remainingAfterSplit
                    else -> item.amountCents
                }
                val basePurpose = item.rawPurpose.ifBlank { targetManual.rawPurpose }
                val reconciledPurpose = when {
                    hasPriorCashOffset -> CashDepositMatcher.appendCashOffsetNote(
                        rawPurpose = basePurpose,
                        originalCents = item.amountCents,
                        deductedCents = priorCashDeducted,
                        fullOffset = remainingAfterCash == 0L
                    )
                    hasPriorSplit -> CashDepositMatcher.appendSplitNote(
                        rawPurpose = item.rawPurpose,
                        currentBeforeSplitCents = remainingAfterSplit,
                        newlySplitCents = priorSplitDeducted
                    )
                    else -> basePurpose
                }

                repository.upsertTransaction(
                    targetManual.copy(
                        merchantName = item.merchantName.ifBlank { targetManual.merchantName },
                        rawPurpose = reconciledPurpose,
                        amountCents = reconciledAmount,
                        type = reconciledType,
                        yearMonth = item.yearMonth,
                        dayOfMonth = item.dayOfMonth,
                        dateKey = item.dateKey,
                        accountId = item.accountId,
                        categoryId = if (reconciledType == TransactionType.TRANSFER) null else resolvedCatId,
                        fixedItemId = if (reconciledType == TransactionType.TRANSFER) null else resolvedFixedId,
                        allocationMode = resolvedAllocMode,
                        spreadStartYearMonth = targetManual.spreadStartYearMonth
                            .takeIf { it.isNotBlank() && it != targetManual.yearMonth } ?: item.yearMonth,
                        spreadMonthsCount = resolvedSpreadCount,
                        incomeAllocationScope = resolvedIncomeScope,
                        externalHash = item.externalHash,
                        linkedRefundTxId = if (reconciledType == TransactionType.REFUND) item.linkedRefundTxId else null,
                        costOfIncomeTxId = targetManual.costOfIncomeTxId?.takeIf {
                            reconciledType == TransactionType.EXPENSE && resolvedFixedId == null
                        },
                        refundTargetYearMonth = resolvedRefundTarget,
                        isCategoryManual = resolvedIsManual,
                        transferAccountId = if (hasPriorCashOffset) null else targetManual.transferAccountId,
                        isTransferReviewed = hasPriorCashOffset || targetManual.isTransferReviewed
                    )
                )
                previewIdToInsertedTxId[item.id] = targetManual.id
                if (resolvedFixedId != null) {
                    touchedFixedIds.add(resolvedFixedId)
                    removeAutoPlaceholdersForFixed(resolvedFixedId, item.yearMonth, item.type, deletedAutoPlaceholders)
                }
            } else if (item.type == TransactionType.REFUND && item.linkedRefundTxId == null && item.linkedRefundPreviewItemId != null) {
                deferredRefundItems.add(item)
            } else {
                firstPassItems.add(item)
            }
        }

        val insertedIds = mutableListOf<Long>()
        if (directCounterpartEntities.isNotEmpty()) {
            insertedIds.addAll(repository.insertTransactions(directCounterpartEntities))
        }
        if (firstPassItems.isNotEmpty()) {
            val entities = firstPassItems.map { CsvPreviewEditing.toTransactionEntity(it, allCategories, allFixedItems) }
            val ids = repository.insertTransactions(entities)
            insertedIds.addAll(ids)
            firstPassItems.zip(ids).forEach { (item, id) ->
                previewIdToInsertedTxId[item.id] = id
                if (item.linkedFixedItemId != null && (item.type == TransactionType.EXPENSE || item.type == TransactionType.INCOME)) {
                    touchedFixedIds.add(item.linkedFixedItemId)
                    removeAutoPlaceholdersForFixed(item.linkedFixedItemId, item.yearMonth, item.type, deletedAutoPlaceholders)
                }
            }
        }

        if (deferredRefundItems.isNotEmpty()) {
            val refundEntities = deferredRefundItems.map { item ->
                val resolvedLinkId = item.linkedRefundPreviewItemId?.let { previewIdToInsertedTxId[it] }
                CsvPreviewEditing.toTransactionEntity(
                    item = item.copy(linkedRefundTxId = resolvedLinkId),
                    categories = allCategories,
                    fixedItems = allFixedItems
                )
            }
            val refundIds = repository.insertTransactions(refundEntities)
            insertedIds.addAll(refundIds)
        }

        // Sync planned dayOfMonth on all Fixposten touched by this CSV import
        for (fixedId in touchedFixedIds) {
            syncFixedItemDayOfMonth(fixedId, fixedDaySnapshots)
        }

        // Retroactively categorize earlier uncategorized PayPal incoming tx once the sender reaches the repeat minimum
        val retroactivelyUpdatedPayPal = mutableListOf<TransactionEntity>()
        val accounts = repository.getAccountsOnce().associateBy { it.id }
        val freizeitCatId = repository.getCategoriesOnce()
            .firstOrNull { it.name.contains("freizeit", ignoreCase = true) }?.id
        if (freizeitCatId != null) {
            val allAfterImport = repository.getAllTransactionsOnce()
            val paypalIncoming = allAfterImport.filter { tx ->
                val accName = accounts[tx.accountId]?.name.orEmpty()
                accName.contains("paypal", ignoreCase = true) && tx.type == TransactionType.INCOME && tx.fixedItemId == null &&
                    // "Buchung (ohne Händler)" is no sender
                    !MerchantNameExtractor.isGenericTechnicalLabel(tx.merchantName)
            }
            val repeatedSenders = paypalIncoming
                .groupingBy { it.merchantName.trim().lowercase() }
                .eachCount()
                .filter { (key, count) -> key.isNotBlank() && count >= CsvBankImporter.PAYPAL_REPEAT_SENDER_MIN }
                .keys
            paypalIncoming
                .filter { it.categoryId == null && it.merchantName.trim().lowercase() in repeatedSenders }
                .forEach { oldTx ->
                    retroactivelyUpdatedPayPal.add(oldTx)
                    repository.upsertTransaction(oldTx.copy(categoryId = freizeitCatId))
                }
        }

        val previousRulesForUndo = mutableListOf<MerchantRuleEntity>()
        val createdRulesForUndo = mutableListOf<MerchantRuleEntity>()
        val retroCategoryUpdatedExisting = mutableListOf<TransactionEntity>()
        if (rememberCategoriesAsRules) {
            val existingRulesByKey = repository.getMerchantRulesOnce()
                .associateBy { it.pattern.trim().lowercase() }
                .toMutableMap()
            val merchantCategoryUpdates = mutableMapOf<String, Pair<Long, String>>()
            selected
                .filter {
                    (it.categoryId != null || it.linkedFixedItemId != null) &&
                        !it.isCategoryManual &&
                        !it.hasGenericMerchantName &&
                        it.merchantName.trim().length >= 2 &&
                        !MerchantNameExtractor.isGenericTechnicalLabel(it.merchantName)
                }
                .distinctBy { it.merchantName.trim().lowercase() }
                .forEach { item ->
                    val key = item.merchantName.trim().lowercase()
                    val existingRule = existingRulesByKey[key]
                    val targetCatId = item.categoryId
                        ?: item.linkedFixedItemId?.let { fixedMap[it]?.categoryId }
                        ?: existingRule?.categoryId
                        ?: 0L
                    val targetFixedId = if (item.type == TransactionType.EXPENSE || item.type == TransactionType.INCOME) {
                        item.linkedFixedItemId ?: existingRule?.linkedFixedItemId
                    } else {
                        existingRule?.linkedFixedItemId
                    }
                    if (targetCatId > 0L) {
                        merchantCategoryUpdates[key] = targetCatId to item.type
                    }
                    if (existingRule == null ||
                        existingRule.categoryId != targetCatId ||
                        existingRule.linkedFixedItemId != targetFixedId
                    ) {
                        if (existingRule != null) previousRulesForUndo.add(existingRule)
                        val saved = MerchantRuleEntity(
                            id = existingRule?.id ?: 0L,
                            pattern = existingRule?.pattern ?: item.merchantName.trim(),
                            displayNameOverride = existingRule?.displayNameOverride?.ifBlank { item.merchantName.trim() }
                                ?: item.merchantName.trim(),
                            categoryId = targetCatId,
                            linkedFixedItemId = targetFixedId
                        )
                        val newId = repository.upsertMerchantRule(saved)
                        val savedWithId = saved.copy(id = newId)
                        if (existingRule == null) createdRulesForUndo.add(savedWithId)
                        existingRulesByKey[key] = savedWithId
                    }
                }

            // Retroactively apply newly chosen/updated merchant categories to already-stored bookings
            // of those merchants, while preserving manually assigned categories.
            if (merchantCategoryUpdates.isNotEmpty()) {
                val insertedSet = insertedIds.toSet()
                val allStored = repository.getAllTransactionsOnce()
                for (stored in allStored) {
                    if (stored.id in insertedSet ||
                        stored.isAutoGeneratedFixed ||
                        (stored.isCategoryManual && stored.categoryId != null)
                    ) {
                        continue
                    }
                    val update = merchantCategoryUpdates[stored.merchantName.trim().lowercase()] ?: continue
                    val (newCatId, sourceType) = update
                    if (stored.categoryId != newCatId && isCompatibleTypeForCategorySync(sourceType, stored.type)) {
                        val targetCat = catMap[newCatId]
                        val newScope = if (stored.type == TransactionType.INCOME && stored.fixedItemId == null && targetCat?.isIncome == true) {
                            if (targetCat.budgetPeriod == BudgetPeriod.ANNUAL) IncomeAllocationScope.ANNUAL else IncomeAllocationScope.MONTHLY
                        } else {
                            stored.incomeAllocationScope
                        }
                        retroCategoryUpdatedExisting.add(stored)
                        repository.upsertTransaction(
                            stored.copy(
                                categoryId = newCatId,
                                incomeAllocationScope = newScope
                            )
                        )
                    }
                }
            }
        }

        // A reconciled booking may have a new amount or type: its savings goal (or that of the income it is a cost of) follows
        val reconciledNow = repository.getAllTransactionsOnce().associateBy { it.id }
        val goalSnapshots = repository.syncSavingsGoalsForChanges(
            updatedManualSnapshots.map { it to reconciledNow[it.id] }
        )

        val summaryLabel = buildString {
            append("${selected.size} Buchungen verarbeitet")
            if (strippedAtCommit > 0) {
                append(" · $strippedAtCommit Duplikat(e) gestrichen")
            }
            if (retroCategoryUpdatedExisting.isNotEmpty()) {
                append(" · ${retroCategoryUpdatedExisting.size} bestehende aktualisiert")
            }
            if (updatedManualSnapshots.isNotEmpty()) {
                append(" (${updatedManualSnapshots.size} manuelle abgeglichen)")
            }
            if (deletedAutoPlaceholders.isNotEmpty()) {
                append(" · ${deletedAutoPlaceholders.size} Auto-Fixposten ersetzt")
            }
        }
        return Result(
            label = summaryLabel,
            importedCount = resolvedSelected.size,
            latestYearMonth = resolvedSelected.maxOfOrNull { it.yearMonth }
        ) {
            insertedIds.forEach { repository.deleteTransactionById(it) }
            updatedManualSnapshots.forEach { repository.upsertTransaction(it) }
            retroCategoryUpdatedExisting.forEach { repository.upsertTransaction(it) }
            deletedAutoPlaceholders.forEach { repository.upsertTransaction(it) }
            retroactivelyUpdatedPayPal.forEach { repository.upsertTransaction(it) }
            fixedDaySnapshots.values.forEach { repository.upsertFixedItem(it) }
            previousRulesForUndo.forEach { repository.upsertMerchantRule(it) }
            createdRulesForUndo.forEach { repository.deleteMerchantRule(it) }
            autoCreatedCashAccount?.let { repository.deleteAccount(it) }
            goalSnapshots.forEach { repository.upsertSavingsGoal(it) }
        }
    }

    // --- Transfers between own accounts ---

    suspend fun markCertainTransfers(): List<UndoStep> =
        listOfNotNull(
            reconcilePrebookedLiveTransfers(),
            markCertainOwnTransfers(),
            markPayPalBankMovements(),
            markCertainPayPalTransfers(),
            offsetCashDeposits()
        )

    /** PayPal top-ups and payouts delivered by the bank connection without text become one transfer (undoable). */
    private suspend fun markPayPalBankMovements(): UndoStep? {
        val movements = PayPalTransferMatcher.findBankMovements(repository.getAccountsOnce(), repository.getAllTransactionsOnce())
        if (movements.isEmpty()) return null
        movements.forEach { movement -> PayPalTransferMatcher.toTransfer(movement).forEach { repository.upsertTransaction(it) } }
        val topUps = movements.count { it.isTopUp }
        val payouts = movements.size - topUps
        val label = listOfNotNull(
            topUps.takeIf { it > 0 }?.let { "$it PayPal-Aufladung(en)" },
            payouts.takeIf { it > 0 }?.let { "$it PayPal-Auszahlung(en)" }
        ).joinToString(" und ") + " als Umbuchung erkannt"
        return UndoStep(label) {
            movements.forEach { movement ->
                repository.upsertTransaction(movement.paypalRow.copy(isTransferReviewed = true))
                repository.upsertTransaction(movement.bankRow.copy(isTransferReviewed = true))
            }
        }
    }

    private suspend fun reconcilePrebookedLiveTransfers(): UndoStep? {
        val rec = OwnTransferMatcher.findPrebookedTransferReconciliations(
            repository.getAccountsOnce(),
            repository.getAllTransactionsOnce()
        )
        if (rec.toUpsert.isEmpty() && rec.toDeleteIds.isEmpty()) return null
        rec.toUpsert.forEach { repository.upsertTransaction(it) }
        rec.toDeleteIds.forEach { repository.deleteTransactionById(it) }
        return UndoStep("Live-Umbuchung mit Bankauszug abgeglichen") {
            rec.undoRestoreUpsert.forEach { repository.upsertTransaction(it) }
        }
    }

    /**
     * Deducts accumulated cash ("Bargeld") balances from cash deposits onto card/bank accounts so
     * earned cash isn't double-counted and the cash account drops to 0 €.
     */
    suspend fun offsetCashDeposits(): UndoStep? {
        val offsets = CashDepositMatcher.analyze(repository.getAccountsOnce(), repository.getAllTransactionsOnce())
        if (offsets.isEmpty()) return null
        val createdTransferIds = repository.insertTransactions(offsets.flatMap { it.cashTransfers })
        offsets.forEach { repository.upsertTransaction(it.updatedDeposit) }
        val totalDeducted = offsets.sumOf { it.deductedCents }
        val label = if (offsets.size == 1) {
            "${CurrencyUtils.formatEuro(totalDeducted)} Bargeld von Einzahlung abgezogen"
        } else {
            "${offsets.size} Einzahlungen mit Bargeld verrechnet (${CurrencyUtils.formatEuro(totalDeducted)})"
        }
        return UndoStep(label) {
            createdTransferIds.forEach { repository.deleteTransactionById(it) }
            offsets.forEach { repository.upsertTransaction(it.originalDeposit.copy(isTransferReviewed = true)) }
        }
    }

    /** Turns both sides of a transfer between two own accounts into a transfer (undoable). */
    private suspend fun markCertainOwnTransfers(): UndoStep? {
        val pairs = OwnTransferMatcher.analyze(repository.getAccountsOnce(), repository.getAllTransactionsOnce()).certain
        if (pairs.isEmpty()) return null
        repository.insertTransactions(pairs.flatMap { OwnTransferMatcher.toTransfers(it) })
        return UndoStep(if (pairs.size == 1) "1 Umbuchung zwischen deinen Konten erkannt" else "${pairs.size} Umbuchungen zwischen deinen Konten erkannt") {
            repository.insertTransactions(pairs.flatMap { listOf(it.outgoing, it.incoming) }.map { it.copy(isTransferReviewed = true) })
        }
    }

    /** Turns bank debits that exactly match a purchase on the PayPal account into transfers (undoable). */
    private suspend fun markCertainPayPalTransfers(): UndoStep? {
        val accounts = repository.getAccountsOnce()
        val paypal = PayPalTransferMatcher.findPayPalAccount(accounts) ?: return null
        val debits = PayPalTransferMatcher.analyze(accounts, repository.getAllTransactionsOnce()).certain
        if (debits.isEmpty()) return null
        debits.forEach {
            // A transfer has no category (like every imported transfer)
            repository.upsertTransaction(it.copy(type = TransactionType.TRANSFER, transferAccountId = paypal.id, categoryId = null))
        }
        val label = if (debits.size == 1) {
            "1 PayPal-Abbuchung als Umbuchung erkannt"
        } else {
            "${debits.size} PayPal-Abbuchungen als Umbuchung erkannt"
        }
        return UndoStep(label) {
            debits.forEach { repository.upsertTransaction(it.copy(isTransferReviewed = true)) }
        }
    }

    fun resolveAllocationForFixedItem(
        fixed: FixedItemEntity?,
        requestedMode: String,
        requestedSpreadCount: Int
    ): Pair<String, Int> {
        if (requestedMode == ExpenseAllocationMode.SINGLE_MONTH && fixed != null && fixed.type == FixedItemType.EXPENSE) {
            return when (fixed.interval) {
                BillingInterval.ANNUAL -> ExpenseAllocationMode.ANNUAL_SPREAD to 12
                BillingInterval.SEMI_ANNUAL -> ExpenseAllocationMode.CUSTOM_RANGE to 6
                BillingInterval.QUARTERLY -> ExpenseAllocationMode.CUSTOM_RANGE to 3
                else -> ExpenseAllocationMode.SINGLE_MONTH to 1
            }
        }
        val count = when (requestedMode) {
            ExpenseAllocationMode.ANNUAL_SPREAD -> 12
            ExpenseAllocationMode.CUSTOM_RANGE -> requestedSpreadCount.coerceIn(2, 60)
            else -> 1
        }
        return requestedMode to count
    }

    suspend fun removeAutoPlaceholdersForFixed(
        fixedItemId: Long,
        yearMonth: String,
        txType: String,
        deletedAutoSnapshots: MutableList<TransactionEntity>
    ) {
        val placeholders = repository.getAllTransactionsOnce().filter { tx ->
            tx.isAutoGeneratedFixed &&
                tx.fixedItemId == fixedItemId &&
                tx.yearMonth == yearMonth &&
                tx.type == txType
        }
        for (p in placeholders) {
            if (deletedAutoSnapshots.none { it.id == p.id }) {
                deletedAutoSnapshots.add(p)
            }
            repository.deleteTransaction(p)
        }
    }

    suspend fun syncFixedItemDayOfMonth(
        fixedItemId: Long,
        previousFixedSnapshots: MutableMap<Long, FixedItemEntity>
    ): Int? {
        val currentFixed = repository.getFixedItemsOnce().firstOrNull { it.id == fixedItemId } ?: return null
        val allTx = repository.getAllTransactionsOnce()
        val latestDay = FixedItemCalculations.resolveLatestFixedDayOfMonth(fixedItemId, allTx) ?: return null
        if (latestDay != currentFixed.dayOfMonth) {
            previousFixedSnapshots.putIfAbsent(currentFixed.id, currentFixed)
            repository.upsertFixedItem(currentFixed.copy(dayOfMonth = latestDay))
            return latestDay
        }
        return null
    }

    fun isCompatibleTypeForCategorySync(sourceType: String, otherType: String): Boolean {
        if (sourceType == otherType) return true
        val expenseSide = setOf(TransactionType.EXPENSE, TransactionType.REFUND)
        return sourceType in expenseSide && otherType in expenseSide
    }

    private companion object {
        /** A manual import and a background sync must not insert the same bookings at the same time. */
        val commitLock = Mutex()
    }
}
