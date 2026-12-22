package com.example.data.repository

import com.example.data.model.AccountEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.CashDepositMatcher
import com.example.domain.CsvBankImporter
import com.example.domain.CsvDuplicateDetection
import com.example.domain.CsvLiveCaptureMatching
import com.example.domain.CsvPreviewEditing
import com.example.domain.ImportPreviewItem
import com.example.domain.MerchantNameExtractor

/**
 * Stores the new rows of one import (CSV file, bank sync or push capture) and their follow-up changes. Runs inside
 * the caller's lock and database transaction. One instance per commit: it collects everything the undo needs.
 *
 * Steps, in the order of their writes:
 * 1. drop rows that became duplicates since the preview ([CommitDuplicateFilter])
 * 2. create the cash account when a withdrawal asks for it
 * 3. reconcile rows with the manual bookings they replace
 * 4. insert the other rows: cash deposit counterparts, ordinary rows, then refunds of rows of this import
 * 5. move the planned day of every Fixposten booked
 * 6. give repeated PayPal senders the category Freizeit
 * 7. optionally remember the categories as merchant rules and apply them to stored bookings
 * 8. follow up the savings goals of reconciled bookings
 */
internal class NewRowsCommit(
    private val repository: FinanceRepository,
    private val committer: ImportCommitter
) {
    private val undo = NewRowsUndo()

    /** Stored booking of every committed preview row, so a refund can link to a purchase of the same import. */
    private val txIdByPreviewId = mutableMapOf<String, Long>()

    /** Fixposten booked by this import, in the order of booking: their planned day follows the bookings. */
    private val bookedFixedItemIds = linkedSetOf<Long>()

    /** Bank side of reconciled cash deposits: inserted before the ordinary rows. */
    private val receivingCounterparts = mutableListOf<TransactionEntity>()

    /** Data read once per commit, after the cash account exists. */
    private class Lookups(
        val existingById: Map<Long, TransactionEntity>,
        val accountById: Map<Long, AccountEntity>,
        val categories: List<CategoryEntity>,
        val fixedItems: List<FixedItemEntity>
    ) {
        val categoryById = categories.associateBy { it.id }
        val fixedById = fixedItems.associateBy { it.id }
    }

    suspend fun commit(
        items: List<ImportPreviewItem>,
        rememberCategoriesAsRules: Boolean,
        skipLiveContentDuplicates: Boolean
    ): ImportCommitter.Result {
        val chosen = items.filter { it.isSelectedForImport && !it.isDuplicate }
        if (chosen.isEmpty()) return ImportCommitter.Result.nothing(NOTHING_SELECTED)

        val existingTransactions = repository.getAllTransactionsOnce()
        val duplicateFilter = CommitDuplicateFilter(
            existingTransactions,
            repository.getAllExternalHashes(),
            skipLiveContentDuplicates
        )
        duplicateFilter.reserveBookingsOf(items.filter { it.isDuplicate })
        // The filter remembers every row it saw, so the rows are checked one after another in import order
        val (stripped, selected) = chosen.partition { duplicateFilter.isDuplicate(it) }
        if (selected.isEmpty()) {
            return ImportCommitter.Result.nothing(
                if (stripped.isNotEmpty()) "${stripped.size} doppelte Buchung(en) gestrichen – nichts neu zu importieren."
                else NOTHING_SELECTED
            )
        }

        val rows = withCashAccountResolved(selected)
        val lookups = Lookups(
            existingById = existingTransactions.associateBy { it.id },
            accountById = repository.getAccountsOnce().associateBy { it.id },
            categories = repository.getCategoriesOnce(),
            fixedItems = repository.getFixedItemsOnce()
        )
        val newRows = mutableListOf<ImportPreviewItem>()
        for (row in rows) {
            val manual = row.reconcileTargetTxId?.let { lookups.existingById[it] }
            if (manual == null) newRows.add(row) else reconcile(row, manual, lookups)
        }
        insertNewRows(newRows, lookups)
        bookedFixedItemIds.forEach { committer.syncFixedItemDayOfMonth(it, undo.fixedDaySnapshots) }
        categorizeRepeatedPayPalSenders()
        if (rememberCategoriesAsRules) rememberCategoriesAsRules(selected, lookups)
        syncSavingsGoalsOfReconciledBookings()

        return ImportCommitter.Result(
            label = summaryLabel(processedCount = selected.size, strippedCount = stripped.size),
            importedCount = rows.size,
            latestYearMonth = rows.maxOfOrNull { it.yearMonth }
        ) { undo.revert(repository) }
    }

    // --- Cash account ---

    /** Withdrawals to "the cash account" ([CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID]) get the real one, created if missing. */
    private suspend fun withCashAccountResolved(rows: List<ImportPreviewItem>): List<ImportPreviewItem> {
        if (rows.none { it.wantsCashAccount }) return rows
        val accounts = repository.getAccountsOnce()
        val cashAccountId = CashDepositMatcher.findCashAccount(accounts)?.id ?: createCashAccount(accounts)
        return rows.map { if (it.wantsCashAccount) it.copy(transferAccountId = cashAccountId) else it }
    }

    private suspend fun createCashAccount(accounts: List<AccountEntity>): Long {
        val nextOrder = (accounts.maxOfOrNull { it.sortOrder } ?: -1) + 1
        val created = CashDepositMatcher.newDefaultCashAccount(nextOrder)
        val id = repository.upsertAccount(created)
        undo.createdCashAccount = created.copy(id = id)
        return id
    }

    private val ImportPreviewItem.wantsCashAccount: Boolean
        get() = type == TransactionType.TRANSFER && transferAccountId == CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID

    // --- Reconciling with manual bookings ---

    private suspend fun reconcile(row: ImportPreviewItem, manual: TransactionEntity, lookups: Lookups) {
        undo.reconciledManualBookings.add(manual)
        when {
            // Bank cash deposit reconciles with a direct manual Bargeld -> Bank transfer (any custom title!)
            isDirectCashDeposit(row, manual, lookups.accountById) ->
                receivingCounterparts.add(reconcileCashDeposit(row, manual))
            // Bank row is the receiving side of a manual transfer from another own account (e.g. PayPal -> Bank)
            isIncomingOwnTransfer(row, manual) ->
                receivingCounterparts.add(reconcileIncomingTransfer(row, manual))
            // Imported ATM withdrawal reconciles with a manual Konto -> Bargeld transfer
            row.type == TransactionType.TRANSFER && manual.type == TransactionType.TRANSFER &&
                manual.accountId == row.accountId -> {
                repository.upsertTransaction(reconciledWithdrawal(row, manual))
                txIdByPreviewId[row.id] = manual.id
            }
            else -> reconcileBooking(row, manual, lookups)
        }
    }

    private fun isDirectCashDeposit(
        row: ImportPreviewItem,
        manual: TransactionEntity,
        accountById: Map<Long, AccountEntity>
    ): Boolean =
        manual.type == TransactionType.TRANSFER &&
            manual.accountId != row.accountId &&
            manual.transferAccountId == row.accountId &&
            accountById[manual.accountId]?.let(CashDepositMatcher::isCashAccount) == true

    private fun isIncomingOwnTransfer(row: ImportPreviewItem, manual: TransactionEntity): Boolean =
        manual.type == TransactionType.TRANSFER &&
            manual.accountId != row.accountId &&
            manual.transferAccountId == row.accountId

    /**
     * The manual transfer keeps its direction and takes over the exact bank amount; returns the receiving side to
     * insert. Moving the transfer onto the bank account instead would make it a transfer to itself.
     */
    private suspend fun reconcileIncomingTransfer(row: ImportPreviewItem, manual: TransactionEntity): TransactionEntity {
        repository.upsertTransaction(manual.copy(amountCents = row.amountCents, isTransferReviewed = true))
        return TransactionEntity(
            merchantName = row.merchantName,
            rawPurpose = row.rawPurpose,
            amountCents = row.amountCents,
            type = TransactionType.TRANSFER,
            yearMonth = row.yearMonth,
            dayOfMonth = row.dayOfMonth,
            dateKey = row.dateKey,
            accountId = row.accountId,
            categoryId = null,
            externalHash = row.externalHash,
            transferAccountId = null,
            isTransferReviewed = true
        )
    }

    /**
     * The manual transfer stays and is marked reviewed; returns the bank side to insert. If the cash covers the whole
     * deposit, the bank side is the receiving side of the transfer; otherwise only the rest is income.
     */
    private suspend fun reconcileCashDeposit(row: ImportPreviewItem, manual: TransactionEntity): TransactionEntity {
        val cashCoversDeposit = row.amountCents <= manual.amountCents
        repository.upsertTransaction(
            if (cashCoversDeposit) manual.copy(amountCents = row.amountCents, isTransferReviewed = true)
            else manual.copy(isTransferReviewed = true)
        )
        val deductedCents = if (cashCoversDeposit) row.amountCents else manual.amountCents
        return TransactionEntity(
            merchantName = row.merchantName,
            rawPurpose = CashDepositMatcher.appendCashOffsetNote(
                rawPurpose = row.rawPurpose,
                originalCents = row.amountCents,
                deductedCents = deductedCents,
                fullOffset = cashCoversDeposit
            ),
            amountCents = if (cashCoversDeposit) row.amountCents else row.amountCents - manual.amountCents,
            type = if (cashCoversDeposit) TransactionType.TRANSFER else TransactionType.INCOME,
            yearMonth = row.yearMonth,
            dayOfMonth = row.dayOfMonth,
            dateKey = row.dateKey,
            accountId = row.accountId,
            categoryId = if (cashCoversDeposit) null else row.categoryId,
            externalHash = row.externalHash,
            transferAccountId = null,
            isTransferReviewed = true
        )
    }

    private fun reconciledWithdrawal(row: ImportPreviewItem, manual: TransactionEntity): TransactionEntity =
        manual.copy(
            merchantName = manual.merchantName.ifBlank { row.merchantName },
            rawPurpose = row.rawPurpose.ifBlank { manual.rawPurpose },
            amountCents = row.amountCents,
            yearMonth = row.yearMonth,
            dayOfMonth = row.dayOfMonth,
            dateKey = row.dateKey,
            accountId = row.accountId,
            categoryId = null,
            fixedItemId = null,
            externalHash = row.externalHash,
            transferAccountId = manual.transferAccountId ?: row.transferAccountId,
            isTransferReviewed = true
        )

    /** A rounded manual booking takes over the exact bank cent amount and date. */
    private suspend fun reconcileBooking(row: ImportPreviewItem, manual: TransactionEntity, lookups: Lookups) {
        // Keep the user's manually assigned category intact unless explicitly overridden in preview
        val keepManualCategory = manual.isCategoryManual && manual.categoryId != null && !row.isCategoryManual
        val categoryId = if (keepManualCategory) manual.categoryId else row.categoryId ?: manual.categoryId
        val fixedId = if (row.type.isExpenseOrIncome()) row.linkedFixedItemId ?: manual.fixedItemId else null
        val fixed = fixedId?.let { lookups.fixedById[it] }
        val (allocationMode, spreadCount) = if (row.type == TransactionType.EXPENSE && fixed != null) {
            committer.resolveAllocationForFixedItem(fixed, manual.allocationMode, manual.spreadMonthsCount)
        } else {
            manual.allocationMode to manual.spreadMonthsCount
        }
        val amount = ReconciledAmount.of(row, manual)
        val isTransfer = amount.type == TransactionType.TRANSFER

        repository.upsertTransaction(
            manual.copy(
                merchantName = row.merchantName.ifBlank { manual.merchantName },
                rawPurpose = amount.rawPurpose,
                amountCents = amount.cents,
                type = amount.type,
                yearMonth = row.yearMonth,
                dayOfMonth = row.dayOfMonth,
                dateKey = row.dateKey,
                accountId = row.accountId,
                categoryId = if (isTransfer) null else categoryId,
                fixedItemId = if (isTransfer) null else fixedId,
                allocationMode = allocationMode,
                spreadStartYearMonth = manual.spreadStartYearMonth
                    .takeIf { it.isNotBlank() && it != manual.yearMonth } ?: row.yearMonth,
                spreadMonthsCount = spreadCount,
                incomeAllocationScope = reconciledIncomeScope(row, fixedId, categoryId?.let { lookups.categoryById[it] }, manual),
                externalHash = row.externalHash,
                // The bank knows neither the purchase nor the month: what the user chose stays
                linkedRefundTxId = (row.linkedRefundTxId ?: manual.linkedRefundTxId).takeIf { amount.type == TransactionType.REFUND },
                costOfIncomeTxId = manual.costOfIncomeTxId?.takeIf { amount.type == TransactionType.EXPENSE && fixedId == null },
                refundTargetYearMonth = refundTargetOf(row) ?: manual.refundTargetYearMonth
                    ?.takeIf { amount.type == TransactionType.REFUND && it != row.yearMonth },
                isCategoryManual = keepManualCategory || row.isCategoryManual,
                transferAccountId = if (amount.hasCashOffset) null else manual.transferAccountId,
                isTransferReviewed = amount.hasCashOffset || manual.isTransferReviewed
            )
        )
        txIdByPreviewId[row.id] = manual.id
        if (fixedId != null) bookFixedItem(fixedId, row)
    }

    private fun reconciledIncomeScope(
        row: ImportPreviewItem,
        fixedId: Long?,
        category: CategoryEntity?,
        manual: TransactionEntity
    ): String = when {
        row.type != TransactionType.INCOME -> manual.incomeAllocationScope
        fixedId == null && category?.isIncome == true && category.budgetPeriod == BudgetPeriod.ANNUAL -> IncomeAllocationScope.ANNUAL
        fixedId != null -> IncomeAllocationScope.MONTHLY
        else -> manual.incomeAllocationScope
    }

    /**
     * Amount, type and purpose of a reconciled booking. Cash already deducted from a manual deposit, or a part split
     * off a manual booking, stays deducted from the bank amount; a fully offset deposit becomes a transfer.
     */
    private class ReconciledAmount(val type: String, val cents: Long, val rawPurpose: String, val hasCashOffset: Boolean) {
        companion object {
            fun of(row: ImportPreviewItem, manual: TransactionEntity): ReconciledAmount {
                val basePurpose = row.rawPurpose.ifBlank { manual.rawPurpose }
                val cashDeducted = CashDepositMatcher.deductedAmountCents(manual)
                if (cashDeducted > 0L) {
                    // The manual booking already carries the note; when its purpose is reused, the note must not repeat
                    val purposeWithoutNote = CashDepositMatcher.withoutCashOffsetNote(basePurpose)
                    val remaining = (row.amountCents - cashDeducted).coerceAtLeast(0L)
                    val fullyOffset = remaining == 0L
                    return ReconciledAmount(
                        type = if (fullyOffset) TransactionType.TRANSFER else row.type,
                        cents = if (fullyOffset) row.amountCents else remaining,
                        rawPurpose = CashDepositMatcher.appendCashOffsetNote(
                            rawPurpose = purposeWithoutNote,
                            originalCents = row.amountCents,
                            deductedCents = cashDeducted,
                            fullOffset = fullyOffset
                        ),
                        hasCashOffset = true
                    )
                }
                val splitDeducted = CashDepositMatcher.splitDeductedAmountCents(manual)
                if (splitDeducted > 0L) {
                    val remaining = (row.amountCents - splitDeducted).coerceAtLeast(0L)
                    return ReconciledAmount(
                        type = row.type,
                        cents = remaining,
                        rawPurpose = CashDepositMatcher.appendSplitNote(
                            rawPurpose = row.rawPurpose,
                            currentBeforeSplitCents = remaining,
                            newlySplitCents = splitDeducted
                        ),
                        hasCashOffset = false
                    )
                }
                return ReconciledAmount(row.type, row.amountCents, basePurpose, hasCashOffset = false)
            }
        }
    }

    // --- New rows ---

    private suspend fun insertNewRows(newRows: List<ImportPreviewItem>, lookups: Lookups) {
        if (receivingCounterparts.isNotEmpty()) {
            undo.insertedIds.addAll(repository.insertTransactions(receivingCounterparts))
        }
        // A refund of a purchase in this import needs the purchase's id, so it is inserted after all other rows
        val (refundsOfNewPurchases, ordinaryRows) = newRows.partition {
            it.type == TransactionType.REFUND && it.linkedRefundTxId == null && it.linkedRefundPreviewItemId != null
        }
        if (ordinaryRows.isNotEmpty()) {
            val ids = repository.insertTransactions(ordinaryRows.map { toEntity(it, lookups) })
            undo.insertedIds.addAll(ids)
            ordinaryRows.zip(ids).forEach { (row, id) ->
                txIdByPreviewId[row.id] = id
                if (row.linkedFixedItemId != null && row.type.isExpenseOrIncome()) bookFixedItem(row.linkedFixedItemId, row)
            }
        }
        if (refundsOfNewPurchases.isNotEmpty()) {
            val linked = refundsOfNewPurchases.map { refund ->
                refund.copy(linkedRefundTxId = refund.linkedRefundPreviewItemId?.let { txIdByPreviewId[it] })
            }
            undo.insertedIds.addAll(repository.insertTransactions(linked.map { toEntity(it, lookups) }))
        }
    }

    private fun toEntity(row: ImportPreviewItem, lookups: Lookups): TransactionEntity =
        CsvPreviewEditing.toTransactionEntity(row, lookups.categories, lookups.fixedItems)

    /** The real booking replaces the Fixposten's auto placeholder of that month. */
    private suspend fun bookFixedItem(fixedId: Long, row: ImportPreviewItem) {
        bookedFixedItemIds.add(fixedId)
        committer.removeAutoPlaceholdersForFixed(fixedId, row.yearMonth, row.type, undo.deletedAutoPlaceholders)
    }

    // --- Follow-up changes ---

    /** Retroactively categorize earlier uncategorized PayPal incoming tx once the sender reaches the repeat minimum. */
    private suspend fun categorizeRepeatedPayPalSenders() {
        val accounts = repository.getAccountsOnce().associateBy { it.id }
        val freizeitId = repository.getCategoriesOnce()
            .firstOrNull { it.name.contains("freizeit", ignoreCase = true) }?.id ?: return
        val payPalIncome = repository.getAllTransactionsOnce().filter { tx ->
            accounts[tx.accountId]?.name.orEmpty().contains("paypal", ignoreCase = true) &&
                tx.type == TransactionType.INCOME && tx.fixedItemId == null &&
                // "Buchung (ohne Händler)" is no sender
                !MerchantNameExtractor.isGenericTechnicalLabel(tx.merchantName)
        }
        val repeatedSenders = payPalIncome
            .groupingBy { merchantKey(it.merchantName) }
            .eachCount()
            .filter { (key, count) -> key.isNotBlank() && count >= CsvBankImporter.PAYPAL_REPEAT_SENDER_MIN }
            .keys
        payPalIncome
            .filter { it.categoryId == null && merchantKey(it.merchantName) in repeatedSenders }
            .forEach { tx ->
                undo.recategorizedPayPalIncome.add(tx)
                repository.upsertTransaction(tx.copy(categoryId = freizeitId))
            }
    }

    private suspend fun rememberCategoriesAsRules(selected: List<ImportPreviewItem>, lookups: Lookups) {
        val categoryByMerchant = saveMerchantRules(selected, lookups)
        if (categoryByMerchant.isNotEmpty()) applyCategoriesToStoredBookings(categoryByMerchant, lookups)
    }

    /** What a merchant's rule now says: its category and the type of the imported row it came from. */
    private class MerchantCategory(val categoryId: Long, val sourceType: String)

    /** Saves one rule per merchant of this import whose category came from the importer, not from the user. */
    private suspend fun saveMerchantRules(
        selected: List<ImportPreviewItem>,
        lookups: Lookups
    ): Map<String, MerchantCategory> {
        val rulesByKey = repository.getMerchantRulesOnce().associateBy { merchantKey(it.pattern) }
        val categoryByMerchant = mutableMapOf<String, MerchantCategory>()
        selected
            .filter { it.canBecomeRule() }
            .distinctBy { merchantKey(it.merchantName) }
            .forEach { row ->
                val key = merchantKey(row.merchantName)
                val existing = rulesByKey[key]
                val categoryId = row.categoryId
                    ?: row.linkedFixedItemId?.let { lookups.fixedById[it]?.categoryId }
                    ?: existing?.categoryId
                    ?: 0L
                val fixedId = if (row.type.isExpenseOrIncome()) {
                    row.linkedFixedItemId ?: existing?.linkedFixedItemId
                } else {
                    existing?.linkedFixedItemId
                }
                if (categoryId > 0L) categoryByMerchant[key] = MerchantCategory(categoryId, row.type)
                val unchanged = existing != null && existing.categoryId == categoryId && existing.linkedFixedItemId == fixedId
                if (!unchanged) saveRule(row.merchantName.trim(), existing, categoryId, fixedId)
            }
        return categoryByMerchant
    }

    private fun ImportPreviewItem.canBecomeRule(): Boolean =
        (categoryId != null || linkedFixedItemId != null) &&
            !isCategoryManual &&
            !hasGenericMerchantName &&
            merchantName.trim().length >= 2 &&
            !MerchantNameExtractor.isGenericTechnicalLabel(merchantName)

    private suspend fun saveRule(merchant: String, existing: MerchantRuleEntity?, categoryId: Long, fixedId: Long?) {
        if (existing != null) undo.previousRules.add(existing)
        val rule = MerchantRuleEntity(
            id = existing?.id ?: 0L,
            pattern = existing?.pattern ?: merchant,
            displayNameOverride = existing?.displayNameOverride?.ifBlank { merchant } ?: merchant,
            categoryId = categoryId,
            linkedFixedItemId = fixedId
        )
        val newId = repository.upsertMerchantRule(rule)
        if (existing == null) undo.createdRules.add(rule.copy(id = newId))
    }

    /**
     * Retroactively apply newly chosen/updated merchant categories to already-stored bookings
     * of those merchants, while preserving manually assigned categories.
     */
    private suspend fun applyCategoriesToStoredBookings(categoryByMerchant: Map<String, MerchantCategory>, lookups: Lookups) {
        val insertedNow = undo.insertedIds.toSet()
        for (stored in repository.getAllTransactionsOnce()) {
            if (stored.id in insertedNow || stored.isAutoGeneratedFixed || (stored.isCategoryManual && stored.categoryId != null)) continue
            val update = categoryByMerchant[merchantKey(stored.merchantName)] ?: continue
            if (stored.categoryId == update.categoryId) continue
            if (!committer.isCompatibleTypeForCategorySync(update.sourceType, stored.type)) continue
            val category = lookups.categoryById[update.categoryId]
            val incomeScope = if (stored.type == TransactionType.INCOME && stored.fixedItemId == null && category?.isIncome == true) {
                if (category.budgetPeriod == BudgetPeriod.ANNUAL) IncomeAllocationScope.ANNUAL else IncomeAllocationScope.MONTHLY
            } else {
                stored.incomeAllocationScope
            }
            undo.recategorizedStoredBookings.add(stored)
            repository.upsertTransaction(stored.copy(categoryId = update.categoryId, incomeAllocationScope = incomeScope))
        }
    }

    /** A reconciled booking may have a new amount or type: its savings goal (or that of the income it is a cost of) follows. */
    private suspend fun syncSavingsGoalsOfReconciledBookings() {
        val now = repository.getAllTransactionsOnce().associateBy { it.id }
        undo.goalSnapshots = repository.syncSavingsGoalsForChanges(
            undo.reconciledManualBookings.map { it to now[it.id] }
        )
    }

    private fun summaryLabel(processedCount: Int, strippedCount: Int): String = buildString {
        append("$processedCount Buchungen verarbeitet")
        if (strippedCount > 0) append(" · $strippedCount Duplikat(e) gestrichen")
        if (undo.recategorizedStoredBookings.isNotEmpty()) append(" · ${undo.recategorizedStoredBookings.size} bestehende aktualisiert")
        if (undo.reconciledManualBookings.isNotEmpty()) append(" (${undo.reconciledManualBookings.size} manuelle abgeglichen)")
        if (undo.deletedAutoPlaceholders.isNotEmpty()) append(" · ${undo.deletedAutoPlaceholders.size} Auto-Fixposten ersetzt")
    }

    private companion object {
        const val NOTHING_SELECTED = "Keine neuen Buchungen zum Importieren ausgewählt."

        fun merchantKey(name: String): String = name.trim().lowercase()

        fun refundTargetOf(row: ImportPreviewItem): String? =
            row.refundTargetYearMonth.takeIf {
                row.type == TransactionType.REFUND && !it.isNullOrBlank() && it != row.yearMonth
            }

        fun String.isExpenseOrIncome(): Boolean = this == TransactionType.EXPENSE || this == TransactionType.INCOME
    }
}

/**
 * Final safety deduplication right before DB insert (protects against double-taps, overlapping re-imports, or hash
 * changes since preview generation). Stateful: a checked row reserves its hash and the stored booking it matched.
 */
private class CommitDuplicateFilter(
    existingTransactions: List<TransactionEntity>,
    storedHashes: Set<String>,
    skipLiveContentDuplicates: Boolean
) {
    private val existingIds = existingTransactions.map { it.id }.toSet()
    private val existingByHash = existingTransactions
        .mapNotNull { tx -> tx.externalHash?.takeIf { it.isNotBlank() }?.let { it to tx } }
        .toMap()
    private val seenHashes = storedHashes.toMutableSet()
    private val consumedExistingIds = mutableSetOf<Long>()

    /**
     * [ImportCommitter.commit]'s skipLiveContentDuplicates: an earlier live capture with the same content is a
     * separate purchase then, so it is no candidate for a content duplicate.
     */
    private val contentCandidates = if (!skipLiveContentDuplicates) existingTransactions else existingTransactions
        .filterNot { it.externalHash?.startsWith(CsvLiveCaptureMatching.LIVE_CAPTURE_HASH_PREFIX) == true }

    /**
     * Rows that are already stored keep their booking: a second identical purchase of the same day (two coffees)
     * must not be mistaken for the first one.
     * The preview may have matched a row by content or to a live booking (other hash), so its own id counts first.
     */
    fun reserveBookingsOf(duplicateRows: List<ImportPreviewItem>) {
        duplicateRows.forEach { dup ->
            (dup.duplicateOfTxId ?: existingByHash[dup.externalHash]?.id)?.let(consumedExistingIds::add)
        }
    }

    fun isDuplicate(row: ImportPreviewItem): Boolean {
        // A row that reconciles a stored manual booking replaces it and is never a duplicate
        if (row.reconcileTargetTxId != null && row.reconcileTargetTxId in existingIds) return false
        if (row.externalHash.isNotBlank() && !seenHashes.add(row.externalHash)) {
            existingByHash[row.externalHash]?.let { consumedExistingIds.add(it.id) }
            return true
        }
        // Money leaves the account for expenses and for the sending side of a transfer (e.g. ATM withdrawal)
        val isOutgoing = row.type == TransactionType.EXPENSE ||
            (row.type == TransactionType.TRANSFER && row.transferAccountId != null)
        val contentDuplicate = CsvDuplicateDetection.findMatchingExistingDuplicate(
            existingTransactions = contentCandidates,
            consumedExistingIds = consumedExistingIds,
            accountId = row.accountId,
            dateKey = row.dateKey,
            amountCents = row.amountCents,
            signedCents = if (isOutgoing) -row.amountCents else row.amountCents,
            candidateMerchant = row.merchantName,
            candidatePurpose = row.rawPurpose,
            candidateType = row.type
        ) ?: return false
        consumedExistingIds.add(contentDuplicate.id)
        return true
    }
}

/** Everything one commit changed, and how to put it back. */
private class NewRowsUndo {
    val insertedIds = mutableListOf<Long>()
    val reconciledManualBookings = mutableListOf<TransactionEntity>()
    val recategorizedStoredBookings = mutableListOf<TransactionEntity>()
    val deletedAutoPlaceholders = mutableListOf<TransactionEntity>()
    val recategorizedPayPalIncome = mutableListOf<TransactionEntity>()
    val fixedDaySnapshots = mutableMapOf<Long, FixedItemEntity>()
    val previousRules = mutableListOf<MerchantRuleEntity>()
    val createdRules = mutableListOf<MerchantRuleEntity>()
    var createdCashAccount: AccountEntity? = null
    var goalSnapshots: List<SavingsGoalEntity> = emptyList()

    suspend fun revert(repository: FinanceRepository) {
        insertedIds.forEach { repository.deleteTransactionById(it) }
        reconciledManualBookings.forEach { repository.upsertTransaction(it) }
        recategorizedStoredBookings.forEach { repository.upsertTransaction(it) }
        deletedAutoPlaceholders.forEach { repository.upsertTransaction(it) }
        recategorizedPayPalIncome.forEach { repository.upsertTransaction(it) }
        fixedDaySnapshots.values.forEach { repository.upsertFixedItem(it) }
        previousRules.forEach { repository.upsertMerchantRule(it) }
        createdRules.forEach { repository.deleteMerchantRule(it) }
        createdCashAccount?.let { repository.deleteAccount(it) }
        goalSnapshots.forEach { repository.upsertSavingsGoal(it) }
    }
}
