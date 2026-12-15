package com.example

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.repository.FinanceRepository
import com.example.domain.AccountBalanceCalculations
import com.example.domain.BackupSerializer
import com.example.domain.BookingImpactCalculations
import com.example.domain.FullBackupPayload
import com.example.domain.IouMatcher
import com.example.domain.MonthlyTotalCalculations
import com.example.domain.TrendAndForecastCalculations
import com.example.domain.displayName
import com.example.ui.sheets.IouShareInput
import com.example.ui.sheets.repaidShareAfterLinkChange
import com.example.viewmodel.FinanzKompassViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Lent money ("Verliehenes Geld") and the refunds that pay it back: nothing may count twice. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LentMoneyTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val category = CategoryEntity(id = 5L, name = "Freizeit")

    private fun <T> withVm(block: suspend (FinanzKompassViewModel, FinanceRepository) -> T): T = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            block(FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false), FinanceRepository(db.dao()))
        } finally {
            db.close()
        }
    }

    private fun expense(cents: Long, id: Long = 10L) = TransactionEntity(
        id = id, merchantName = "Pizzeria", amountCents = cents, yearMonth = "2026-11", dayOfMonth = 10,
        dateKey = 20261110, accountId = 1L, categoryId = category.id
    )

    private fun refund(cents: Long, linkedTo: Long? = 10L, id: Long = 11L, type: String = TransactionType.REFUND) = TransactionEntity(
        id = id, merchantName = "Max", amountCents = cents, type = type, yearMonth = "2026-11", dayOfMonth = 12,
        dateKey = 20261112, accountId = 1L, categoryId = category.id, linkedRefundTxId = linkedTo
    )

    private fun lent(cents: Long, paidBy: Long? = null, id: Long = 1L, name: String = "Max") = IouShareEntity(
        id = id, expenseTransactionId = 10L, personName = name, amountCents = cents,
        isSettled = paidBy != null, settledByTransactionId = paidBy
    )

    /** Net spending and net income of November, the same in the month and the year calculation. */
    private fun net(transactions: List<TransactionEntity>, shares: List<IouShareEntity>): Pair<Long, Long> {
        val nets = MonthlyTotalCalculations.computeMonthlyVariableCategoryNets(
            "2026-11", transactions, listOf(category), emptyList(), shares
        ).values
        return MonthlyTotalCalculations.signedNetExpenseCents(nets) to nets.sumOf { it.netIncomeCents }
    }

    // --- Calculation ---

    @Test
    fun `lent money that came back as a refund counts neither as spending nor as income`() {
        val txs = listOf(expense(5_000), refund(5_000))
        assertEquals(0L to 0L, net(txs, listOf(lent(5_000, paidBy = 11L))))
        val ytd = TrendAndForecastCalculations.computeYearToDateSummary(2026, txs, listOf(lent(5_000, paidBy = 11L)))
        val ytdWithout = TrendAndForecastCalculations.computeYearToDateSummary(2026, emptyList(), emptyList())
        assertEquals(ytdWithout, ytd)
        val balance = AccountBalanceCalculations.computeAccountBalances(
            listOf(AccountEntity(id = 1L, name = "Giro", initialBalanceCents = 10_000L)), txs, 20261231
        ).single().balanceCents
        assertEquals(10_000L, balance)
    }

    @Test
    fun `own part of a shared expense stays after the lent part came back`() {
        val shares = listOf(lent(2_000, paidBy = 11L))
        assertEquals(2_000L to 0L, net(listOf(expense(4_000), refund(2_000)), shares))
        // Also without a link to the expense
        assertEquals(2_000L to 0L, net(listOf(expense(4_000), refund(2_000, linkedTo = null)), shares))
    }

    @Test
    fun `what comes back beyond the lent money offsets the own part and then counts as income`() {
        val shares = listOf(lent(2_000, paidBy = 11L))
        assertEquals(1_500L to 0L, net(listOf(expense(4_000), refund(2_500)), shares))
        assertEquals(0L to 1_000L, net(listOf(expense(4_000), refund(5_000)), shares))
    }

    @Test
    fun `lent part of a spread expense stays neutral in every month`() {
        val spread = expense(12_000).copy(allocationMode = ExpenseAllocationMode.ANNUAL_SPREAD, spreadStartYearMonth = "2026-01")
        val shares = listOf(lent(6_000, paidBy = 11L))
        val txs = listOf(spread, refund(6_000))
        assertEquals(500L to 0L, net(txs, shares))
        assertTrue(BookingImpactCalculations.refundEffectMonths(txs[1], BookingImpactCalculations.buildRefundShares(txs, shares).getValue(11L)).isEmpty())
    }

    // --- Matching ---

    @Test
    fun `a refund already linked to the expense is suggested first and foreign refunds are not`() {
        val txs = listOf(expense(5_000), expense(700, id = 20L), refund(5_000), refund(5_000, linkedTo = 20L, id = 12L))
        val item = IouMatcher.buildOpenIouItems(listOf(lent(5_000)), txs).single()
        assertEquals(11L, item.suggestedRepaymentTx?.id)
        assertEquals(
            listOf(11L),
            IouMatcher.eligibleRepaymentTransactions(item.share, item.expenseTx, txs, listOf(item.share)).map { it.id }
        )
    }

    @Test
    fun `options join the paid part with its open rest and preselect follows the linked expense`() {
        val shares = listOf(lent(2_000, paidBy = 11L), lent(3_000, id = 2L), lent(500, id = 3L, name = ""))
        val options = IouMatcher.lentMoneyOptions(shares, listOf(expense(6_000), refund(2_000)), 11L)
        assertEquals(listOf(1L to 5_000L, 3L to 500L), options.map { it.shareId to it.amountCents })
        assertEquals("Ohne Namen", options.last().personName)
        assertEquals(3L, repaidShareAfterLinkChange(3L, 10L, options))
        assertEquals(1L, repaidShareAfterLinkChange(null, 10L, options))
        assertNull(repaidShareAfterLinkChange(1L, 99L, options))
    }

    // --- Saving ---

    private suspend fun FinanzKompassViewModel.saveRefund(
        existing: TransactionEntity?,
        cents: Long,
        repaidShareId: Long?,
        type: String = TransactionType.REFUND
    ) = saveTransactionNow(
        existing = existing,
        merchantInput = "Max",
        rawPurpose = "",
        amountCents = cents,
        type = type,
        yearMonth = "2026-11",
        dayOfMonth = 12,
        accountId = 1L,
        categoryId = null,
        allocationMode = ExpenseAllocationMode.SINGLE_MONTH,
        spreadMonthsCount = 1,
        incomeAllocationScope = IncomeAllocationScope.MONTHLY,
        fixedItemId = null,
        rememberMerchantRule = false,
        linkedRefundTxId = 10L,
        repaidShareId = repaidShareId
    )

    private suspend fun FinanceRepository.seed(vararg shares: IouShareEntity) {
        upsertAccount(AccountEntity(id = 1L, name = "Giro"))
        upsertTransaction(expense(6_000))
        upsertIouShares(shares.toList())
    }

    private suspend fun FinanceRepository.open() = getIouSharesOnce().filter { !it.isSettled }.sumOf { it.amountCents }
    private suspend fun FinanceRepository.paid() = getIouSharesOnce().filter { it.isSettled }.sumOf { it.amountCents }
    private suspend fun FinanceRepository.theRefund() = getAllTransactionsOnce().single { it.id != 10L }

    @Test
    fun `a partial repayment leaves the rest open and follows later changes of the booking`() = withVm { vm, repo ->
        repo.seed(lent(5_000))

        vm.saveRefund(existing = null, cents = 2_000, repaidShareId = 1L)
        assertEquals(3_000L to 2_000L, repo.open() to repo.paid())

        val paidId = repo.getIouSharesOnce().single { it.isSettled }.id
        vm.saveRefund(existing = repo.theRefund(), cents = 5_000, repaidShareId = paidId)
        assertEquals(0L to 5_000L, repo.open() to repo.paid())
        assertEquals(1, repo.getIouSharesOnce().size)

        vm.undoLastActionNow()
        assertEquals(3_000L to 2_000L, repo.open() to repo.paid())

        vm.saveRefund(existing = repo.theRefund(), cents = 1_000, repaidShareId = repo.getIouSharesOnce().single { it.isSettled }.id)
        assertEquals(4_000L to 1_000L, repo.open() to repo.paid())

        // Turned into another type: nothing is paid back any more
        vm.saveRefund(existing = repo.theRefund(), cents = 1_000, repaidShareId = null, type = TransactionType.EXPENSE)
        assertEquals(5_000L to 0L, repo.open() to repo.paid())
        assertEquals(1, repo.getIouSharesOnce().size)
    }

    @Test
    fun `undo of a new repayment removes the booking and restores the lent money`() = withVm { vm, repo ->
        val share = lent(5_000)
        repo.seed(share)
        vm.saveRefund(existing = null, cents = 2_000, repaidShareId = 1L)
        vm.undoLastActionNow()
        assertEquals(listOf(share), repo.getIouSharesOnce().map { it.copy(createdAt = share.createdAt) })
        assertEquals(listOf(10L), repo.getAllTransactionsOnce().map { it.id })
    }

    @Test
    fun `deleting a repayment opens the lent money again and undo closes it`() = withVm { vm, repo ->
        repo.seed(lent(5_000))
        vm.saveRefund(existing = null, cents = 2_000, repaidShareId = 1L)
        vm.deleteTransactionNow(repo.theRefund())
        assertEquals(5_000L to 0L, repo.open() to repo.paid())
        assertEquals(1, repo.getIouSharesOnce().size)
        vm.undoLastActionNow()
        assertEquals(3_000L to 2_000L, repo.open() to repo.paid())
    }

    @Test
    fun `editing an income that paid back lent money keeps the link`() = withVm { vm, repo ->
        repo.seed(lent(2_000, paidBy = 11L))
        repo.upsertTransaction(refund(2_000, linkedTo = null, type = TransactionType.INCOME))
        vm.saveRefund(existing = repo.theRefund(), cents = 2_000, repaidShareId = null, type = TransactionType.INCOME)
        assertEquals(0L to 2_000L, repo.open() to repo.paid())
    }

    @Test
    fun `marking an income as refund links the chosen lent money`() = withVm { vm, repo ->
        repo.seed(lent(2_000))
        repo.upsertTransaction(refund(2_000, linkedTo = null, type = TransactionType.INCOME))
        vm.quickConvertToRefund(repo.theRefund(), category.id, 10L, null, 1L)
        waitUntil { repo.paid() == 2_000L }
        assertEquals(TransactionType.REFUND, repo.theRefund().type)
        assertEquals(0L, repo.open())
    }

    @Test
    fun `lent money can be saved without a name and survives a backup`() = withVm { vm, repo ->
        repo.seed()
        vm.saveIouSharesForExpense(
            expense(6_000),
            listOf(IouShareInput(personName = " ", amountCents = 1_000), IouShareInput(personName = "", amountCents = 500))
        )
        waitUntil { repo.getIouSharesOnce().isNotEmpty() }
        val stored = repo.getIouSharesOnce().single()
        assertEquals(1_500L, stored.amountCents)
        assertEquals("Ohne Namen", stored.displayName)

        val payload = FullBackupPayload(
            accounts = repo.getAccountsOnce(), budgets = emptyList(), categories = emptyList(), allocations = emptyList(),
            fixedItems = emptyList(), transactions = repo.getAllTransactionsOnce(), rules = emptyList(), lifeProfile = null,
            monthlySavings = emptyList(), savingsGoals = emptyList(), insuranceChecks = emptyList(), iouShares = listOf(stored)
        )
        assertEquals(listOf(stored), BackupSerializer.parseFullJson(BackupSerializer.exportFullJson(payload)).iouShares)
    }

    private suspend fun waitUntil(condition: suspend () -> Boolean) {
        repeat(80) { if (condition()) return else delay(25) }
    }
}
