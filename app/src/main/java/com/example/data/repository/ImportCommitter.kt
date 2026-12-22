package com.example.data.repository

import com.example.data.model.BillingInterval
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.CashDepositMatcher
import com.example.domain.CsvLiveCaptureMatching
import com.example.domain.CurrencyUtils
import com.example.domain.FixedItemCalculations
import com.example.domain.ImportPreviewItem
import com.example.domain.OwnTransferMatcher
import com.example.domain.PayPalTransferMatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Stores imported bookings (CSV file, bank connection or push capture). Usable without UI, e.g. from a background job.
 * The new rows themselves are written by [NewRowsCommit].
 */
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
        val result = NewRowsCommit(repository, this).commit(items, rememberCategoriesAsRules, skipLiveContentDuplicates)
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

    // --- Transfers between own accounts ---

    /** All steps together or none: a transfer marked on one account only would move the balances. */
    suspend fun markCertainTransfers(): List<UndoStep> = repository.atomically {
        listOfNotNull(
            reconcilePrebookedLiveTransfers(),
            markCertainOwnTransfers(),
            markOneSidedTransfers(),
            markPayPalBankMovements(),
            markEarlyPayPalPayouts(),
            markCertainPayPalTransfers(),
            markCreditsFromPayPal(),
            hidePayPalReleases(),
            offsetCashDeposits()
        )
    }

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

    /** PayPal payouts whose bank side is not there yet become a transfer to the usual bank right away (undoable). */
    private suspend fun markEarlyPayPalPayouts(): UndoStep? {
        val all = repository.getAllTransactionsOnce()
        val payouts = PayPalTransferMatcher.findEarlyPayouts(repository.getAccountsOnce(), all)
        if (payouts.isEmpty()) return null
        val originals = all.filter { tx -> payouts.any { it.id == tx.id } }
        payouts.forEach { repository.upsertTransaction(it) }
        return UndoStep(if (payouts.size == 1) "1 PayPal-Auszahlung als Umbuchung erkannt" else "${payouts.size} PayPal-Auszahlungen als Umbuchung erkannt") {
            originals.forEach { repository.upsertTransaction(it.copy(isTransferReviewed = true)) }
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

    /** Own transfers of which only one account delivered its booking: the other account changes too (undoable). */
    private suspend fun markOneSidedTransfers(): UndoStep? {
        val transfers = OwnTransferMatcher.findOneSidedTransfers(repository.getAccountsOnce(), repository.getAllTransactionsOnce())
        if (transfers.isEmpty()) return null
        val addedIds = repository.atomically {
            repository.insertTransactions(transfers.map { it.updated })
            repository.insertTransactions(transfers.mapNotNull { it.addedSending })
        }
        return UndoStep(if (transfers.size == 1) "1 Umbuchung zwischen deinen Konten erkannt" else "${transfers.size} Umbuchungen zwischen deinen Konten erkannt") {
            repository.atomically {
                addedIds.forEach { repository.deleteTransactionById(it) }
                repository.insertTransactions(transfers.map { it.original.copy(isTransferReviewed = true) })
            }
        }
    }

    /**
     * Turns PayPal debits of own accounts into transfers to PayPal, also partial ones of an account that is not the one
     * linked in the PayPal account (undoable).
     */
    private suspend fun markCertainPayPalTransfers(): UndoStep? {
        val accounts = repository.getAccountsOnce()
        val paypal = PayPalTransferMatcher.findPayPalAccount(accounts) ?: return null
        val debits = PayPalTransferMatcher.analyze(accounts, repository.getAllTransactionsOnce()).certain
        if (debits.isEmpty()) return null
        debits.forEach { repository.upsertTransaction(PayPalTransferMatcher.debitAsTransfer(it, paypal.id)) }
        val label = if (debits.size == 1) {
            "1 PayPal-Abbuchung als Umbuchung erkannt"
        } else {
            "${debits.size} PayPal-Abbuchungen als Umbuchung erkannt"
        }
        return UndoStep(label) {
            debits.forEach { repository.upsertTransaction(it.copy(isTransferReviewed = true)) }
        }
    }

    /** Money from PayPal on another own account becomes a transfer from PayPal (undoable). */
    private suspend fun markCreditsFromPayPal(): UndoStep? {
        val credits = PayPalTransferMatcher.findCreditsFromPayPal(repository.getAccountsOnce(), repository.getAllTransactionsOnce())
        if (credits.isEmpty()) return null
        val addedIds = repository.atomically {
            credits.forEach { repository.upsertTransaction(it.updated) }
            repository.insertTransactions(credits.mapNotNull { it.addedSending })
        }
        val label = if (credits.size == 1) {
            "1 Gutschrift von PayPal als Umbuchung erkannt"
        } else {
            "${credits.size} Gutschriften von PayPal als Umbuchung erkannt"
        }
        return UndoStep(label) {
            repository.atomically {
                addedIds.forEach { repository.deleteTransactionById(it) }
                credits.forEach { repository.upsertTransaction(it.original.copy(isTransferReviewed = true)) }
            }
        }
    }

    /** Released PayPal reservations are no income: hidden (undoable, restorable under hidden bookings). */
    private suspend fun hidePayPalReleases(): UndoStep? {
        val releases = PayPalTransferMatcher.findReleasedReservations(repository.getAccountsOnce(), repository.getAllTransactionsOnce())
        if (releases.isEmpty()) return null
        releases.forEach { repository.upsertTransaction(it.copy(isHidden = true, isTransferReviewed = true)) }
        val label = if (releases.size == 1) {
            "1 aufgelöste PayPal-Reservierung versteckt"
        } else {
            "${releases.size} aufgelöste PayPal-Reservierungen versteckt"
        }
        return UndoStep(label) {
            releases.forEach { repository.upsertTransaction(it.copy(isTransferReviewed = true)) }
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
