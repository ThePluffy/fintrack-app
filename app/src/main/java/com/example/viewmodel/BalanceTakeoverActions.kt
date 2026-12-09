package com.example.viewmodel

import com.example.bank.BankSyncManager
import com.example.bank.SyncTrigger
import com.example.data.model.BalanceAnchorSource
import com.example.domain.AccountBalanceCalculations
import kotlinx.coroutines.CancellationException

/**
 * The "Kontostände übernehmen" dialog of [FinanzKompassViewModel]: proposes the real account balances and
 * applies the chosen ones.
 */
interface BalanceTakeoverActions : ViewModelCore, TransferActions, BankConnectionActions {

    // --- Kontostände übernehmen ---

    /** Opens the dialog: fetches fresh bank balances first, then shows what would be taken over per account. */
    fun openBalanceTakeover() {
        _balanceTakeover.value = BalanceTakeoverState(isLoading = true)
        launchIo {
            var notice = ""
            val hasBank = bankStore.load().connections.any { c -> c.accounts.any { it.firstImportDone && it.localAccountId != null } }
            if (hasBank && _aiState.value.csvPreview == null) {
                try {
                    val summary = bankSync.sync(SyncTrigger.MANUAL)
                    summary.undoSteps.forEach { pushUndo(it.label, it.revert) }
                    if (summary.importedCount > 0) markCertainTransfers()
                    notice = summary.errors.distinct().joinToString("\n")
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    notice = BankSyncManager.germanMessage(e)
                }
                runCatching { refreshBankState() }
            }
            _balanceTakeover.value = BalanceTakeoverState(isLoading = false, rows = buildBalanceTakeoverRows(), notice = notice)
        }
    }

    fun dismissBalanceTakeover() {
        _balanceTakeover.value = null
    }

    private suspend fun buildBalanceTakeoverRows(): List<BalanceTakeoverRow> {
        val accounts = repository.getAccountsOnce().sortedBy { it.sortOrder }
        val transactions = repository.getAllTransactionsOnce()
        val today = _todayDateKey.value
        val balances = AccountBalanceCalculations.computeAccountBalances(accounts, transactions, today).associateBy { it.account.id }
        val linked = bankStore.load().connections.flatMap { it.accounts }
        return accounts.map { acc ->
            val bank = linked.firstOrNull { it.localAccountId == acc.id && it.balanceCents != null }
            val appBalance = balances[acc.id]?.balanceCents ?: acc.initialBalanceCents
            val (source, cents, dateKey, millis) = when {
                bank != null -> SourceBalance(BalanceAnchorSource.BANK_SYNC, bank.balanceCents, bank.balanceDateKey, bank.balanceFetchedMillis)
                acc.balanceAnchorSource == BalanceAnchorSource.CSV && acc.balanceAnchorCents != null ->
                    SourceBalance(BalanceAnchorSource.CSV, acc.balanceAnchorCents, acc.balanceAnchorDateKey, acc.balanceAnchorMillis)
                else -> SourceBalance("", null, 0, 0L)
            }
            if (cents == null) {
                BalanceTakeoverRow(account = acc, appBalanceCents = appBalance, source = "")
            } else {
                val since = AccountBalanceCalculations.bookingsSinceAnchor(acc.id, dateKey, millis, source, transactions, today)
                BalanceTakeoverRow(
                    account = acc,
                    appBalanceCents = appBalance,
                    source = source,
                    sourceCents = cents,
                    sourceDateKey = dateKey,
                    sourceMillis = millis,
                    newBookingsCount = since.count,
                    newBookingsSumCents = since.sumCents
                )
            }
        }
    }

    private data class SourceBalance(val source: String, val cents: Long?, val dateKey: Int, val millis: Long)

    /**
     * Takes over the real balances: from the bank or the statement for [fromSourceIds], typed by the user in
     * [typedCents] (account id → balance now). Bookings after the source balance are added automatically.
     */
    fun applyBalanceTakeover(fromSourceIds: Set<Long>, typedCents: Map<Long, Long>) {
        val rows = _balanceTakeover.value?.rows.orEmpty()
        _balanceTakeover.value = null
        launchIo {
            val before = repository.getAccountsOnce()
            var changed = 0
            for (row in rows) {
                val typed = typedCents[row.account.id]
                when {
                    typed != null -> {
                        BankSyncManager.adoptBalance(
                            repository, row.account.id, typed, _todayDateKey.value, System.currentTimeMillis(), BalanceAnchorSource.MANUAL
                        )
                        changed++
                    }
                    row.account.id in fromSourceIds && row.sourceCents != null -> {
                        BankSyncManager.adoptBalance(
                            repository, row.account.id, row.sourceCents, row.sourceDateKey, row.sourceMillis, row.source
                        )
                        changed++
                    }
                }
            }
            if (changed == 0) return@launchIo
            pushUndo(if (changed == 1) "1 Kontostand übernommen" else "$changed Kontostände übernommen") {
                before.forEach { repository.upsertAccount(it) }
            }
        }
    }
}
