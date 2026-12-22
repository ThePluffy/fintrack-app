package com.example

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.BalanceAnchorSource
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isTransferCounterpart
import com.example.data.repository.FinanceRepository
import com.example.data.repository.ImportCommitter
import com.example.domain.AccountBalanceCalculations
import com.example.domain.DateUtils
import com.example.domain.OwnTransferMatcher
import com.example.ui.sheets.IouShareInput
import com.example.viewmodel.FinanzKompassViewModel
import com.example.viewmodel.TransactionSplitSpec
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Findings of the review of December 2026, part 1: balances and transfers between own accounts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReviewFindingsBalancesTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val bank = AccountEntity(id = 1, name = "Commerzbank", initialBalanceCents = 100_000)
    private val broker = AccountEntity(id = 2, name = "Trade Republic", initialBalanceCents = 500_000)
    private val cash = AccountEntity(id = 3, name = "Bargeld", accountType = AccountType.CASH)

    private fun at(dateKey: Int, hour: Int) = DateUtils.endOfDayMillis(dateKey) - (24 - hour) * 3_600_000L

    private fun AccountEntity.withRealBalance(
        cents: Long, dateKey: Int, hour: Int = 12, source: String = BalanceAnchorSource.MANUAL
    ) = copy(
        balanceAnchorCents = cents, balanceAnchorDateKey = dateKey, balanceAnchorMillis = at(dateKey, hour),
        balanceAnchorSource = source
    )

    private fun tx(
        id: Long, dateKey: Int, cents: Long, account: AccountEntity, type: String,
        name: String = "Erika Muster", purpose: String = "", storedAt: Long = at(dateKey, 18)
    ) = TransactionEntity(
        id = id, merchantName = name, rawPurpose = purpose, amountCents = cents, type = type,
        yearMonth = "%04d-%02d".format(dateKey / 10_000, dateKey / 100 % 100), dayOfMonth = dateKey % 100,
        dateKey = dateKey, accountId = account.id, externalHash = "h$id", createdAt = storedAt
    )

    private fun deposit(id: Long, dateKey: Int, cents: Long, storedAt: Long = at(dateKey, 18)) =
        tx(id, dateKey, cents, bank, TransactionType.INCOME, "Bargeldeinzahlung", "BARGELDEINZAHLUNG KARTE 0", storedAt)

    private inner class Env(val db: AppDatabase, val repo: FinanceRepository, val vm: FinanzKompassViewModel) {
        suspend fun all() = repo.getAllTransactionsOnce()
        suspend fun row(id: Long) = all().single { it.id == id }
        suspend fun balances() = AccountBalanceCalculations.computeAccountBalances(repo.getAccountsOnce(), all(), 20261231)
            .associate { it.account.id to it.balanceCents }

        /** Runs a user action and waits until its background work is done. */
        suspend inline fun act(action: FinanzKompassViewModel.() -> Unit) {
            val job = checkNotNull(vm.viewModelScope.coroutineContext[Job])
            val before = job.children.toSet()
            vm.action()
            (job.children.toSet() - before).forEach { it.join() }
        }

        /** From now on every matching write fails, as if the app was ended in the middle of the action. */
        fun failOnInsert(table: String, condition: String = "1") = db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_$table BEFORE INSERT ON `$table` WHEN $condition BEGIN SELECT RAISE(ABORT, 'test'); END"
        )
    }

    private fun withData(
        accounts: List<AccountEntity>, vararg txs: TransactionEntity, block: suspend Env.() -> Unit
    ) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = FinanceRepository(db.dao(), db)
            accounts.forEach { repo.upsertAccount(it) }
            repo.insertTransactions(txs.toList())
            Env(db, repo, FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false)).block()
        } finally {
            db.close()
        }
    }

    // --- 1: cash deposits and a typed cash balance ---

    @Test
    fun `typed cash paid in on the bank account is no new income`() =
        withData(listOf(bank, cash.withRealBalance(20_000, 20261201)), deposit(1, 20261205, 20_000)) {
            ImportCommitter(repo).markCertainTransfers()
            assertEquals(0L, balances()[cash.id])
            assertEquals(120_000L, balances()[bank.id])
            assertTrue(row(1).isTransferCounterpart)
        }

    @Test
    fun `only the part of a deposit above the typed cash is new income`() =
        withData(listOf(bank, cash.withRealBalance(20_000, 20261201)), deposit(1, 20261205, 30_000)) {
            ImportCommitter(repo).markCertainTransfers()
            assertEquals(0L, balances()[cash.id])
            assertEquals(130_000L, balances()[bank.id])
            assertEquals(TransactionType.INCOME, row(1).type)
            assertEquals(10_000L, row(1).amountCents)
        }

    @Test
    fun `cash earned before the typed balance is not paid in a second time`() = withData(
        listOf(bank, cash.withRealBalance(5_000, 20261201)),
        // 200 € earned, 150 € of it spent without booking it: 50 € counted
        tx(1, 20261110, 20_000, cash, TransactionType.INCOME, "Trinkgeld"),
        tx(2, 20261203, 1_000, cash, TransactionType.INCOME, "Trinkgeld"),
        deposit(3, 20261205, 20_000)
    ) {
        ImportCommitter(repo).markCertainTransfers()
        assertEquals(0L, balances()[cash.id])
        assertEquals(120_000L, balances()[bank.id])
        assertEquals(14_000L, row(3).amountCents)
    }

    @Test
    fun `a deposit made or known before the balance was typed leaves the counted cash alone`() {
        val before = listOf(
            deposit(1, 20261128, 20_000),
            // The bank delivered it only after the balance was typed
            deposit(1, 20261128, 20_000, storedAt = at(20261202, 9)),
            deposit(1, 20261201, 20_000, storedAt = at(20261201, 9))
        )
        for (known in before) withData(listOf(bank, cash.withRealBalance(20_000, 20261201)), known) {
            ImportCommitter(repo).markCertainTransfers()
            assertEquals(20_000L, balances()[cash.id])
            assertEquals(known, row(1))
        }
    }

    // --- 2: partly offset deposits and the real balance of the bank ---

    @Test
    fun `a partly offset deposit counts on the bank account exactly as before`() {
        val earned = tx(1, 20260905, 20_000, cash, TransactionType.INCOME, "Trinkgeld")
        val cases = listOf(
            // Part of the reported balance
            deposit(2, 20261205, 30_000, storedAt = at(20261206, 9)) to BalanceAnchorSource.BANK_SYNC,
            // Old booking imported after the balance was reported
            deposit(2, 20261010, 30_000, storedAt = at(20261207, 9)) to BalanceAnchorSource.BANK_SYNC,
            // Known before the statement was imported, but newer than its last row
            deposit(2, 20261207, 30_000, storedAt = at(20261206, 9)) to BalanceAnchorSource.CSV,
            // New since then
            deposit(2, 20261207, 30_000) to BalanceAnchorSource.BANK_SYNC
        )
        for ((deposit, source) in cases) {
            withData(listOf(bank.withRealBalance(130_000, 20261206, source = source), cash), earned, deposit) {
                val before = balances()[bank.id]
                ImportCommitter(repo).markCertainTransfers()
                assertEquals(10_000L, row(2).amountCents)
                assertEquals("$deposit", before, balances()[bank.id])
                assertEquals(0L, balances()[cash.id])
            }
        }
    }

    // --- 3: splitting an old booking ---

    private suspend fun Env.splitOff(booking: TransactionEntity, type: String, target: Long? = null) = vm.saveTransactionNow(
        existing = booking, merchantInput = booking.merchantName, rawPurpose = booking.rawPurpose,
        amountCents = booking.amountCents, type = booking.type, yearMonth = booking.yearMonth,
        dayOfMonth = booking.dayOfMonth, accountId = booking.accountId, categoryId = null,
        allocationMode = ExpenseAllocationMode.SINGLE_MONTH, spreadMonthsCount = 1,
        incomeAllocationScope = IncomeAllocationScope.MONTHLY, fixedItemId = null, rememberMerchantRule = false,
        splitSpec = TransactionSplitSpec(
            splitAmountCents = 4_000, splitType = type, splitMerchantName = "", splitCategoryId = null,
            splitTransferTargetAccountId = target
        )
    )

    @Test
    fun `splitting a booking does not move the balance of its account`() {
        val expense = tx(1, 20261204, 10_000, bank, TransactionType.EXPENSE, "Markt")
        val income = tx(1, 20261204, 10_000, bank, TransactionType.INCOME, "Verkauf")
        val cases = listOf(
            Triple(expense, TransactionType.EXPENSE, null),
            Triple(expense, TransactionType.TRANSFER, broker.id),
            Triple(income, TransactionType.INCOME, null),
            Triple(income, TransactionType.TRANSFER, broker.id),
            // Old booking, imported after the balance was reported
            Triple(income.copy(dateKey = 20261104, yearMonth = "2026-11", createdAt = at(20261207, 9)), TransactionType.TRANSFER, broker.id),
            // Planned booking, stored at the start of the month and due after the balance was reported
            Triple(
                expense.copy(dateKey = 20261215, dayOfMonth = 15, createdAt = at(20261201, 9), isAutoGeneratedFixed = true),
                TransactionType.EXPENSE, null
            )
        )
        for ((booking, type, target) in cases) {
            withData(listOf(bank.withRealBalance(130_000, 20261206, source = BalanceAnchorSource.BANK_SYNC), broker), booking) {
                val before = balances()[bank.id]
                splitOff(booking, type, target)
                assertEquals(2, all().size)
                assertEquals("$booking / $type", before, balances()[bank.id])
            }
        }
    }

    // --- 4: removing one of several transfers ---

    private val sent = tx(10, 20261210, 20_000, bank, TransactionType.TRANSFER).copy(transferAccountId = broker.id)
    private val arrived = tx(20, 20261210, 20_000, broker, TransactionType.TRANSFER)

    @Test
    fun `removing a doubled or hidden transfer leaves the valid one alone`() {
        val doubled = sent.copy(id = 11, externalHash = "h11")
        val doubledArrival = arrived.copy(id = 21, externalHash = "h21")
        for (extra in listOf(doubled, doubled.copy(isHidden = true), doubledArrival, doubledArrival.copy(isHidden = true))) {
            withData(listOf(bank, broker), sent, arrived, extra) {
                vm.deleteTransactionNow(extra)
                assertEquals("$extra", setOf(sent, arrived), all().toSet())
            }
            if (!extra.isHidden) withData(listOf(bank, broker), sent, arrived, extra) {
                act { hideTransaction(extra) }
                assertEquals("$extra", setOf(sent, arrived, extra.copy(isHidden = true)), all().toSet())
            }
        }
    }

    @Test
    fun `the arrival that is left alone is released, not the nearest one`() {
        val sentToo = sent.copy(id = 11, externalHash = "h11")
        val arrivedLater = tx(21, 20261212, 20_000, broker, TransactionType.TRANSFER)
        withData(listOf(bank, broker), sent, sentToo, arrived, arrivedLater) {
            vm.deleteTransactionNow(sent)
            assertTrue(row(arrived.id).isTransferCounterpart)
            assertEquals(TransactionType.INCOME, row(arrivedLater.id).type)
            vm.undoLastActionNow()
            assertEquals(setOf(sent, sentToo, arrived, arrivedLater), all().toSet())
        }
    }

    // --- 5: bringing back a hidden transfer ---

    @Test
    fun `hiding a transfer and bringing it back changes nothing`() {
        for (side in listOf(sent, arrived)) {
            for (category in listOf(null, 5L)) {
                // The category an import rule gave the booking before it was recognised as a transfer
                val rows = listOf(sent, arrived).map { it.copy(categoryId = category) }
                withData(listOf(bank, broker), *rows.toTypedArray()) {
                    val before = balances()
                    act { hideTransaction(rows.single { it.id == side.id }) }
                    val hidden = all().toSet()
                    act { unhideTransaction(row(side.id)) }
                    assertEquals(before, balances())
                    assertEquals(
                        rows.toSet(), all().map { it.copy(isTransferReviewed = false) }.toSet()
                    )
                    vm.undoLastActionNow()
                    assertEquals(hidden, all().toSet())
                }
            }
        }
    }

    @Test
    fun `bringing back a transfer takes no booking the user decided on or cannot be told apart`() {
        val income = tx(20, 20261210, 20_000, broker, TransactionType.INCOME).copy(isTransferReviewed = true)
        val untouched = listOf(
            listOf(income.copy(categoryId = 5, isCategoryManual = true)),
            listOf(income.copy(isTransferReviewed = false)),
            listOf(income.copy(amountCents = 20_001)),
            listOf(income.copy(dateKey = 20261215, dayOfMonth = 15)),
            listOf(income, income.copy(id = 21, externalHash = "h21"))
        )
        for (others in untouched) withData(listOf(bank, broker), sent.copy(isHidden = true), *others.toTypedArray()) {
            act { unhideTransaction(row(sent.id)) }
            assertFalse(row(sent.id).isHidden)
            assertEquals(others.toSet(), all().filter { it.id != sent.id }.toSet())
        }
    }

    @Test
    fun `an arrival brought back without its sender is income again and checked anew`() =
        withData(listOf(bank, broker), arrived.copy(isHidden = true, isTransferReviewed = true)) {
            act { unhideTransaction(row(arrived.id)) }
            assertEquals(TransactionType.INCOME, row(arrived.id).type)
            assertFalse(row(arrived.id).isTransferReviewed)
            assertEquals(520_000L, balances()[broker.id])
        }

    // --- 6: outdated copies on the screen and actions that stop halfway ---

    @Test
    fun `quick actions keep what a sync changed meanwhile`() {
        val category = CategoryEntity(id = 5, name = "Test")
        fun check(shown: TransactionEntity, action: FinanzKompassViewModel.(TransactionEntity) -> Unit) {
            withData(listOf(bank, broker), shown) {
                repo.upsertCategory(category)
                repo.upsertTransaction(shown.copy(externalHash = "bank", rawPurpose = "Text der Bank"))
                act { action(shown) }
                assertEquals("bank", row(1).externalHash)
                assertEquals("Text der Bank", row(1).rawPurpose)
                vm.undoLastActionNow()
                assertEquals(shown.copy(externalHash = "bank", rawPurpose = "Text der Bank"), row(1))
            }
            withData(listOf(bank, broker), shown) {
                repo.upsertCategory(category)
                repo.deleteTransactionById(shown.id)
                act { action(shown) }
                assertTrue("a deleted booking stays deleted", all().isEmpty())
            }
        }
        val income = tx(1, 20261210, 5_000, bank, TransactionType.INCOME, "Shop")
        check(income) { hideTransaction(it) }
        check(income.copy(isHidden = true)) { unhideTransaction(it) }
        check(income) { quickConvertToRefund(it, 5, null, null) }
        check(income) { quickAssignTransactionCategory(it, 5, rememberRule = false) }
    }

    @Test
    fun `deleting an outdated copy never brings the booking back`() {
        val planned = tx(1, 20261210, 5_000, bank, TransactionType.EXPENSE, "Miete").copy(isAutoGeneratedFixed = true, fixedItemId = 7)
        withData(listOf(bank), planned) {
            repo.deleteTransactionById(planned.id)
            vm.deleteTransactionNow(planned)
            assertTrue(all().isEmpty())
            vm.undoLastActionNow()
            assertTrue(all().isEmpty())
        }
    }

    @Test
    fun `an action that stops halfway changes nothing`() {
        withData(listOf(bank, broker), sent, arrived) {
            failOnInsert("transactions", "NEW.isHidden = 1")
            act { hideTransaction(sent) }
            assertEquals(setOf(sent, arrived), all().toSet())
        }
        val expense = tx(1, 20261210, 5_000, bank, TransactionType.EXPENSE, "Kino")
        withData(listOf(bank, cash), expense) {
            val shareId = repo.upsertIouShare(IouShareEntity(expenseTransactionId = 1, personName = "Max", amountCents = 2_000))
            val share = repo.getIouSharesOnce().single { it.id == shareId }
            failOnInsert("iou_shares")
            act { saveIouSharesForExpense(expense, listOf(IouShareInput(personName = "Max", amountCents = 3_000))) }
            assertEquals(listOf(share), repo.getIouSharesOnce())
            act { settleIouShareDirect(share, creditCashAccount = true) }
            assertEquals(listOf(share), repo.getIouSharesOnce())
            assertEquals(0L, balances()[cash.id])
        }
    }

    @Test
    fun `lent money follows the stored amount of the booking`() {
        val expense = tx(1, 20261210, 5_000, bank, TransactionType.EXPENSE, "Kino")
        withData(listOf(bank), expense) {
            repo.upsertTransaction(expense.copy(amountCents = 1_000))
            act { saveIouSharesForExpense(expense, listOf(IouShareInput(personName = "Max", amountCents = 3_000))) }
            assertTrue(repo.getIouSharesOnce().isEmpty())
            repo.deleteTransactionById(1)
            act { saveIouSharesForExpense(expense, listOf(IouShareInput(personName = "Max", amountCents = 500))) }
            assertTrue(repo.getIouSharesOnce().isEmpty())
        }
    }

    @Test
    fun `the partner of a transfer is the one it is paired with`() {
        val sentToo = sent.copy(id = 11, externalHash = "h11")
        val rows = listOf(sent, sentToo, arrived)
        assertEquals(arrived, OwnTransferMatcher.partnerOf(sent, rows))
        assertNull(OwnTransferMatcher.partnerOf(sentToo, rows))
        assertEquals(sent, OwnTransferMatcher.partnerOf(arrived, rows))
        assertNull(OwnTransferMatcher.partnerOf(arrived.copy(isHidden = true), rows))
    }
}
