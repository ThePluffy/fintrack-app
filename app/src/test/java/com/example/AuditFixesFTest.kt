package com.example

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.ai.FinanceAiService
import com.example.bank.TradeRepublicNotificationService
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isTransferCounterpart
import com.example.data.prefs.UserPreferencesRepository
import com.example.data.repository.FinanceRepository
import com.example.data.repository.ImportCommitter
import com.example.domain.AccountBalanceCalculations
import com.example.domain.DateUtils
import com.example.domain.OverviewCalculations
import com.example.domain.PayPalTransferMatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Bugs found in the review of 2026-12-21: transfers booked too eagerly or twice. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuditFixesFTest {

    private val bank = AccountEntity(id = 1, name = "Commerzbank", accountType = AccountType.CHECKING, initialBalanceCents = 100_000)
    private val broker = AccountEntity(id = 2, name = "Trade Republic", accountType = AccountType.SAVINGS_DEPOT, initialBalanceCents = 500_000)
    private val paypal = AccountEntity(id = 3, name = "PayPal", initialBalanceCents = 0)

    private fun tx(
        id: Long, dateKey: Int, cents: Long, accountId: Long, type: String, name: String = "Erika Muster", purpose: String = ""
    ) = TransactionEntity(
        id = id, merchantName = name, rawPurpose = purpose, amountCents = cents, type = type,
        yearMonth = "%04d-%02d".format(dateKey / 10_000, dateKey / 100 % 100), dayOfMonth = dateKey % 100,
        dateKey = dateKey, accountId = accountId, externalHash = "h$id", createdAt = DateUtils.endOfDayMillis(dateKey)
    )

    // --- PayPal payouts ---

    private val earlierPayout = tx(1, 20261201, 5_000, 3, TransactionType.TRANSFER, PayPalTransferMatcher.PAYOUT_NAME).copy(transferAccountId = 1)

    @Test
    fun `a paypal purchase without purpose is no payout`() {
        fun early(tx: TransactionEntity) =
            PayPalTransferMatcher.findEarlyPayouts(listOf(bank, paypal), listOf(earlierPayout, tx)).map { it.id }
        val payout = tx(2, 20261218, 1_375, 3, TransactionType.EXPENSE, "Buchung (ohne Händler)")
        assertEquals(listOf(2L), early(payout))
        assertTrue("typed by hand", early(payout.copy(merchantName = "Steam", externalHash = null)).isEmpty())
        assertTrue("typed by hand without a name", early(payout.copy(externalHash = null)).isEmpty())
        assertTrue("imported and named by the user", early(payout.copy(merchantName = "Steam")).isEmpty())
    }

    // --- Minus taken over from the month before ---

    private fun carryInto(yearMonth: String, vararg txs: TransactionEntity) = OverviewCalculations.computeOverviewWithCarry(
        selectedYearMonth = yearMonth, currentYearMonth = "2026-12", carryOffMonths = emptySet(), financialMonthStartDay = 1,
        // An old Fixposten without "gültig ab" is planned in every month
        fixedItems = listOf(FixedItemEntity(id = 1, title = "Miete", type = FixedItemType.EXPENSE, amountCents = 90_000)),
        budgets = emptyList(), categories = emptyList(), transactions = txs.toList(), allocations = emptyList(),
        todayDateKey = 20261215, iouShares = emptyList()
    ).carry.carriedCents

    @Test
    fun `months without a booking of their own hand no planned minus on`() {
        val salary = tx(1, 20261103, 150_000, 1, TransactionType.INCOME)
        val insurance = tx(2, 20261105, 12_000, 1, TransactionType.EXPENSE)
            .copy(allocationMode = ExpenseAllocationMode.ANNUAL_SPREAD, spreadStartYearMonth = "2026-01")
        assertEquals("a spread reaching back to January", 0L, carryInto("2026-11", salary, insurance))

        // May: 100.000 spent and 90.000 rent; June to October have no bookings and pass that on unchanged
        val may = tx(3, 20260503, 100_000, 1, TransactionType.EXPENSE)
        assertEquals("a gap between two months", 190_000L, carryInto("2026-11", may, salary))
        assertEquals("November makes up for a part", 130_000L, carryInto("2026-12", may, salary))
    }

    // --- Push of the broker after the bank connection ---

    /** An older transfer that shows whose name belongs to the user. */
    private val known = tx(
        1, 20261103, 60_000, 1, TransactionType.TRANSFER, purpose = "Erika Muster TRBKDEBB DE75100123450600000001 Sparbetrag"
    ).copy(transferAccountId = 2)

    /** Balances after the bank row alone and after the push that follows it, plus the final bookings. */
    private fun bankRowThenPush(bankRow: TransactionEntity, title: String, text: String, dateKey: Int): Triple<Map<Long, Long>, Map<Long, Long>, List<TransactionEntity>> =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
            try {
                val repo = FinanceRepository(db.dao())
                val accounts = listOf(bank, broker)
                accounts.forEach { repo.upsertAccount(it) }
                repo.insertTransactions(listOf(known, bankRow))
                ImportCommitter(repo).markCertainTransfers()
                suspend fun balances() = AccountBalanceCalculations
                    .computeAccountBalances(accounts, repo.getAllTransactionsOnce(), 20261231)
                    .associate { it.account.id to it.balanceCents }
                val before = balances()
                val preferences = UserPreferencesRepository(app)
                preferences.setLiveCaptureEnabled(true)
                val imported = TradeRepublicNotificationService.processIncomingNotification(
                    context = app, repository = repo, preferences = preferences, aiService = FinanceAiService { "" },
                    title = title, text = text, postTimeMillis = DateUtils.endOfDayMillis(dateKey) - 6 * 3_600_000L
                )
                assertEquals("the push was read", 1, imported)
                ImportCommitter(repo).markCertainTransfers()
                Triple(before, balances(), repo.getAllTransactionsOnce())
            } finally {
                db.close()
            }
        }

    @Test
    fun `a top-up the bank delivered first is not sent twice when the broker reports it`() {
        val sent = tx(11, 20261215, 20_000, 1, TransactionType.EXPENSE, purpose = "Erika Muster TRBKDEBB DE75100123450600000001 Sparbetrag")
        val (before, after, txs) = bankRowThenPush(
            sent, "Einzahlung eingegangen", "Deine Einzahlung von 200,00 € ist eingegangen", 20261216
        )
        assertEquals(before, after)
        assertEquals(3, txs.size)
        assertEquals(1, txs.count { it.accountId == 2L && it.isTransferCounterpart })
    }

    @Test
    fun `a payout the bank delivered first leaves the broker only once when the broker reports it`() {
        val arrived = tx(10, 20261215, 30_000, 1, TransactionType.INCOME, purpose = "Erika Muster Kundenreferenz: TRBKDEBBXXX20261215abc")
        val (before, after, txs) = bankRowThenPush(
            arrived, "Auszahlung", "Deine Auszahlung von 300,00 € auf dein Referenzkonto wurde ausgeführt", 20261215
        )
        assertEquals(before, after)
        assertEquals(3, txs.size)
        assertTrue("the push confirms the added side", txs.single { it.accountId == 2L }.externalHash!!.startsWith("tr_notif_"))
    }
}
