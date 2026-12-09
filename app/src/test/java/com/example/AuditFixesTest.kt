package com.example

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.ai.offlineAiMessage
import com.example.bank.BankNotificationParser
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.repository.FinanceRepository
import com.example.domain.AccountBalanceCalculations
import com.example.ui.screens.canMarkAsRefund
import com.example.ui.sheets.ExpenseLinkCandidate
import com.example.ui.sheets.isValidBackPayMonths
import com.example.ui.sheets.refundTargetAfterLinkChange
import com.example.viewmodel.FinanzKompassViewModel
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Regression tests for the bugs found in the audit of December 2026 (ViewModel and booking dialogs). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuditFixesTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun <T> withVm(block: suspend (FinanzKompassViewModel, FinanceRepository) -> T): T = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            block(FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false), FinanceRepository(db.dao()))
        } finally {
            db.close()
        }
    }

    private fun transfer(accountId: Long, targetId: Long?, cents: Long) = TransactionEntity(
        merchantName = "Umbuchung", amountCents = cents, type = TransactionType.TRANSFER, yearMonth = "2026-11",
        dayOfMonth = 10, dateKey = 20261110, accountId = accountId, transferAccountId = targetId
    )

    private suspend fun FinanzKompassViewModel.saveAmount(tx: TransactionEntity, cents: Long) = saveTransactionNow(
        existing = tx,
        merchantInput = tx.merchantName,
        rawPurpose = "",
        amountCents = cents,
        type = TransactionType.TRANSFER,
        yearMonth = tx.yearMonth,
        dayOfMonth = tx.dayOfMonth,
        accountId = tx.accountId,
        categoryId = null,
        allocationMode = ExpenseAllocationMode.SINGLE_MONTH,
        spreadMonthsCount = 1,
        incomeAllocationScope = IncomeAllocationScope.MONTHLY,
        fixedItemId = null,
        rememberMerchantRule = false,
        transferAccountId = tx.transferAccountId
    )

    private suspend fun balances(repo: FinanceRepository): Map<String, Long> =
        AccountBalanceCalculations.computeAccountBalances(repo.getAccountsOnce(), repo.getAllTransactionsOnce(), 20261231)
            .associate { it.account.name to it.balanceCents }

    // --- M1: editing one side of a transfer keeps the pair --------------------------------------------------

    @Test
    fun `changing the amount of the outgoing transfer side moves the other side along`() = withVm { vm, repo ->
        val giro = repo.upsertAccount(AccountEntity(name = "Giro"))
        val paypal = repo.upsertAccount(AccountEntity(name = "PayPal"))
        val outId = repo.upsertTransaction(transfer(giro, paypal, 10_000))
        repo.upsertTransaction(transfer(paypal, null, 10_000))

        vm.saveAmount(repo.getAllTransactionsOnce().single { it.id == outId }, 9_000)

        val all = repo.getAllTransactionsOnce()
        assertTrue(all.all { it.type == TransactionType.TRANSFER })
        assertEquals(mapOf("Giro" to -9_000L, "PayPal" to 9_000L), balances(repo))

        vm.undoLastActionNow()
        assertTrue(repo.getAllTransactionsOnce().all { it.amountCents == 10_000L && it.type == TransactionType.TRANSFER })
    }

    @Test
    fun `changing the amount of the receiving transfer side moves the other side along`() = withVm { vm, repo ->
        val giro = repo.upsertAccount(AccountEntity(name = "Giro"))
        val paypal = repo.upsertAccount(AccountEntity(name = "PayPal"))
        repo.upsertTransaction(transfer(giro, paypal, 10_000))
        val inId = repo.upsertTransaction(transfer(paypal, null, 10_000))

        vm.saveAmount(repo.getAllTransactionsOnce().single { it.id == inId }, 9_000)

        assertTrue(repo.getAllTransactionsOnce().none { it.type == TransactionType.EXPENSE })
        assertEquals(mapOf("Giro" to -9_000L, "PayPal" to 9_000L), balances(repo))
    }

    // --- M2: only money that came in can become a refund ----------------------------------------------------

    @Test
    fun `an expense cannot be marked as refund`() = withVm { vm, repo ->
        val giro = repo.upsertAccount(AccountEntity(name = "Giro"))
        val expense = TransactionEntity(
            merchantName = "Amazon", amountCents = 5_000, type = TransactionType.EXPENSE, yearMonth = "2026-11",
            dayOfMonth = 3, dateKey = 20261103, accountId = giro
        )
        assertFalse(canMarkAsRefund(expense))
        assertTrue(canMarkAsRefund(expense.copy(type = TransactionType.INCOME)))
        assertTrue(canMarkAsRefund(expense.copy(type = TransactionType.REFUND)))

        val id = repo.upsertTransaction(expense)
        vm.quickConvertToRefund(expense.copy(id = id), null, null, null)
        assertEquals(TransactionType.EXPENSE, repo.getAllTransactionsOnce().single().type)
    }

    // --- N2: an automatically taken over refund month follows the linked expense ----------------------------

    @Test
    fun `refund month follows a changed link unless the user picked it`() {
        fun cand(ym: String) = ExpenseLinkCandidate(
            key = ym, merchantName = "Shop", amountCents = 1_000, yearMonth = ym, dateKey = 0, categoryId = null
        )
        val january = refundTargetAfterLinkChange(null, false, cand("2026-01"), "2026-04")
        assertEquals("2026-01" to true, january)
        assertEquals("2026-03" to true, refundTargetAfterLinkChange(january.first, january.second, cand("2026-03"), "2026-04"))
        assertEquals(null to false, refundTargetAfterLinkChange(january.first, january.second, null, "2026-04"))
        assertEquals("2026-02" to false, refundTargetAfterLinkChange("2026-02", false, cand("2026-03"), "2026-04"))
        assertEquals(null to false, refundTargetAfterLinkChange(null, false, cand("2026-04"), "2026-04"))
    }

    // --- N5: a back payment needs at least one month ---------------------------------------------------------

    @Test
    fun `back payment months must be at least one`() {
        assertFalse(isValidBackPayMonths(""))
        assertFalse(isValidBackPayMonths("0"))
        assertTrue(isValidBackPayMonths("1"))
        assertTrue(isValidBackPayMonths("12"))
    }

    // --- N7: every undo step is taken exactly once, also from several threads -------------------------------

    @Test
    fun `parallel undo takes every step exactly once`() = withVm { vm, _ ->
        val counters = List(20) { AtomicInteger() }
        coroutineScopeAll(counters.map { c -> { vm.pushUndo("Schritt") { c.incrementAndGet() } } })
        runBlocking {
            List(25) { async(Dispatchers.Default) { vm.undoLastActionNow() } }.awaitAll()
        }
        assertTrue(counters.all { it.get() == 1 })
    }

    private fun coroutineScopeAll(actions: List<() -> Unit>) = runBlocking {
        actions.map { a -> async(Dispatchers.Default) { a() } }.awaitAll()
    }

    // --- M5 / N9: the full reset leaves nothing to undo and nothing in memory -------------------------------

    @Test
    fun `full reset clears undo steps and the planner`() = withVm { vm, repo ->
        val giro = repo.upsertAccount(AccountEntity(name = "Giro"))
        val id = repo.upsertTransaction(transfer(giro, null, 1_000).copy(type = TransactionType.EXPENSE))
        vm.pushUndo("Alte Aktion") { repo.upsertTransaction(transfer(giro, null, 1_000).copy(id = id, type = TransactionType.EXPENSE)) }
        vm.addPlannerItem("Neues Abo", 1_000, 1, isIncome = false, isBudget = false)

        vm.resetAppCompletelyNow()
        vm.undoLastActionNow()

        assertTrue(repo.getAllTransactionsOnce().isEmpty())
        assertTrue(vm.plannerItems.value.isEmpty())
    }

    // --- N6: a closed CSV preview does not come back --------------------------------------------------------

    @Test
    fun `closing the csv preview drops a parse still running`() = withVm { vm, repo ->
        val giro = repo.upsertAccount(AccountEntity(name = "Giro"))
        val account = repo.getAccountsOnce().single { it.id == giro }
        vm.parseCsvText("Datum;Betrag;Empfänger\n01.11.2026;-12,50;Bäcker\n", account)
        vm.clearCsvPreview()
        vm.csvParseJob?.join()
        assertNull(vm.aiState.value.csvPreview)
    }

    // --- A-M1: money sent by another person is income, a money request is no booking ------------------------

    @Test
    fun `money another person sends is booked as income`() {
        fun parse(text: String, bank: String) =
            BankNotificationParser.parse(title = bank, text = text, bankName = bank, detectOwnTransfers = false)

        val german = parse("Max hat dir 20,00 € gesendet", "N26")
        assertEquals(2_000L, german!!.signedCents)
        assertEquals("Max", german.merchantName)
        assertEquals(2_000L, parse("Max sent you €20.00", "Revolut")!!.signedCents)
        assertEquals(2_000L, parse("Max paid you €20.00", "Revolut")!!.signedCents)
        assertEquals(-2_000L, parse("Du hast 20,00 € an Max gesendet", "N26")!!.signedCents)
        assertNull(parse("Max hat dir eine Zahlungsanforderung über 20,00 € gesendet", "N26"))
    }

    // --- A-N13: the data saver hint only after picking a file ------------------------------------------------

    @Test
    fun `offline message mentions the file pick only after one`() {
        assertFalse(offlineAiMessage(afterFilePick = false).contains("Dateiauswahl"))
        assertTrue(offlineAiMessage(afterFilePick = true).contains("Datensparmodus"))
    }
}
