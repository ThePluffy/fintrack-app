package com.example.viewmodel

import com.example.bank.BankSyncManager
import com.example.bank.SyncTrigger
import com.example.data.model.BalanceAnchorSource
import com.example.domain.AccountBalanceCalculations
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The "Kontostände übernehmen" dialog of [FinanzKompassViewModel]: proposes the real account balances and
 * applies the chosen ones.
 */
class BalanceTakeoverActions(
    private val core: ViewModelCore,
    private val transferActions: TransferActions,
    private val bankStatus: BankStatus
) {
    private val repository = core.repository
    private val bankStore = core.bankStore
    private val bankSync = core.bankSync

    private val _balanceTakeover = MutableStateFlow<BalanceTakeoverState?>(null)

    /** The open dialog, null while it is closed. */
    val state: StateFlow<BalanceTakeoverState?> = _balanceTakeover.asStateFlow()

    // --- Kontostände übernehmen ---

    /** Opens the dialog: fetches fresh bank balances first, then shows what would be taken over per account. */
    fun openBalanceTakeover() {
        _balanceTakeover.value = BalanceTakeoverState(isLoading = true)
        core.launchIo {
            var notice = ""
            val hasBank = bankStore.load().connections.any { c -> c.accounts.any { it.firstImportDone && it.localAccountId != null } }
            if (hasBank && core.aiState.value.csvPreview == null) {
                try {
                    val summary = bankSync.sync(SyncTrigger.MANUAL)
                    summary.undoSteps.forEach { core.pushUndo(it.label, it.revert) }
                    if (summary.importedCount > 0) {
                        transferActions.markCertainTransfers()
                        core.applyPayPalPurposes()
                    }
                    notice = summary.errors.distinct().joinToString("\n")
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    notice = BankSyncManager.germanMessage(e)
                }
                runCatching { bankStatus.refresh() }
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
        val today = core.todayDateKey.value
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
                // What the balance will be after taking it over: a linked PayPal account collects the rest from the bank
                val anchored = acc.copy(
                    balanceAnchorCents = cents, balanceAnchorDateKey = dateKey, balanceAnchorMillis = millis, balanceAnchorSource = source
                )
                val updated = anchored.copy(
                    openFundingCents = AccountBalanceCalculations.openFundingAtNewBalance(anchored, accounts, transactions, today)
                )
                val after = AccountBalanceCalculations.computeAccountBalances(
                    accounts.map { if (it.id == acc.id) updated else it }, transactions, today
                ).first { it.account.id == acc.id }
                BalanceTakeoverRow(
                    account = acc,
                    appBalanceCents = appBalance,
                    source = source,
                    sourceCents = cents,
                    sourceDateKey = dateKey,
                    sourceMillis = millis,
                    newBookingsCount = since.count,
                    newBookingsSumCents = since.sumCents,
                    proposedCents = after.balanceCents,
                    openDebitCents = after.openDebitCents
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
        core.launchIo {
            val before = repository.getAccountsOnce()
            var changed = 0
            for (row in rows) {
                val typed = typedCents[row.account.id]
                when {
                    typed != null -> {
                        BankSyncManager.adoptBalance(
                            repository, row.account.id, typed, core.todayDateKey.value, System.currentTimeMillis(), BalanceAnchorSource.MANUAL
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
            core.pushUndo(if (changed == 1) "1 Kontostand übernommen" else "$changed Kontostände übernommen") {
                before.forEach { repository.upsertAccount(it) }
            }
        }
    }
}
