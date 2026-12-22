package com.example

import android.app.Application
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.bank.LiveCaptureBanks
import com.example.bank.TradeRepublicNotificationService
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isTransferCounterpart
import com.example.data.prefs.UserPreferencesRepository
import com.example.data.repository.FinanceRepository
import com.example.data.repository.ImportCommitter
import com.example.domain.CsvAmountParsing
import com.example.domain.CsvBankImporter
import com.example.domain.CsvDuplicateDetection
import com.example.domain.DateUtils
import com.example.domain.ImportPreviewItem
import com.example.viewmodel.FinanzKompassViewModel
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
import java.util.TimeZone

/** Findings of the review of December 2026, part 2: import, notifications and background work. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReviewFindingsImportTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val bank = AccountEntity(id = 1, name = "Commerzbank", initialBalanceCents = 100_000)
    private val broker = AccountEntity(id = 2, name = "Trade Republic", initialBalanceCents = 500_000)
    private val cash = AccountEntity(id = 3, name = "Bargeld", accountType = AccountType.CASH)

    private fun tx(
        id: Long, dateKey: Int, cents: Long, account: AccountEntity, type: String,
        name: String = "Erika Muster", purpose: String = "", hash: String = "h$id"
    ) = TransactionEntity(
        id = id, merchantName = name, rawPurpose = purpose, amountCents = cents, type = type,
        yearMonth = "%04d-%02d".format(dateKey / 10_000, dateKey / 100 % 100), dayOfMonth = dateKey % 100,
        dateKey = dateKey, accountId = account.id, externalHash = hash,
        createdAt = DateUtils.endOfDayMillis(dateKey) - 6 * 3_600_000L
    )

    private inner class Env(val db: AppDatabase, val repo: FinanceRepository) {
        val vm by lazy { FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false) }
        val preferences = UserPreferencesRepository(app)
        suspend fun all() = repo.getAllTransactionsOnce()
        suspend fun row(id: Long) = all().single { it.id == id }

        suspend inline fun act(action: FinanzKompassViewModel.() -> Unit) {
            val job = checkNotNull(vm.viewModelScope.coroutineContext[Job])
            val before = job.children.toSet()
            vm.action()
            (job.children.toSet() - before).forEach { it.join() }
        }

        /** Runs [block] while every matching write fails, as if Android ended the app in the middle of it. */
        suspend fun whileFailing(event: String, block: suspend () -> Unit) {
            val sql = db.openHelper.writableDatabase
            sql.execSQL("CREATE TRIGGER fail_write BEFORE $event BEGIN SELECT RAISE(ABORT, 'test'); END")
            try {
                block()
            } finally {
                sql.execSQL("DROP TRIGGER fail_write")
            }
        }

        /** The push notification of Trade Republic about 50 € of [type] on 10 December. */
        suspend fun notify(text: String, title: String = "Einzahlung eingegangen") =
            TradeRepublicNotificationService.processIncomingNotification(
                context = null, repository = repo, preferences = preferences, bank = LiveCaptureBanks.TRADE_REPUBLIC,
                title = title, text = text, postTimeMillis = DateUtils.endOfDayMillis(20261210) - 12 * 3_600_000L,
                notificationIdentity = "key|1"
            )

        suspend fun topUp() = notify("Deine Einzahlung von 50,00 € ist eingegangen")
    }

    private fun withData(
        accounts: List<AccountEntity>, vararg txs: TransactionEntity, block: suspend Env.() -> Unit
    ) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = FinanceRepository(db.dao(), db)
            accounts.forEach { repo.upsertAccount(it) }
            repo.insertTransactions(txs.toList())
            val env = Env(db, repo)
            env.preferences.clearAll()
            env.preferences.setLiveCaptureEnabled(true)
            env.preferences.setTradeRepublicAccountId(broker.id)
            env.preferences.setTradeRepublicReferenceAccountId(bank.id)
            try {
                env.block()
            } finally {
                env.preferences.clearAll()
            }
        } finally {
            db.close()
        }
    }

    // --- 7: which booking of the bank account belongs to a live transfer ---

    @Test
    fun `a purchase of the same amount is not taken for the transfer`() {
        val fuel = tx(1, 20261209, 5_000, bank, TransactionType.EXPENSE, "Shell").copy(categoryId = 5)
        val untouched = listOf(
            fuel, fuel.copy(categoryId = null, fixedItemId = 7), fuel.copy(categoryId = null, isTransferReviewed = true)
        )
        for (purchase in untouched) withData(listOf(bank, broker), purchase) {
            assertEquals(1, topUp())
            assertEquals(purchase, row(1))
            // The outgoing side is added instead until the bank delivers it
            assertEquals(1, all().count { it.accountId == bank.id && it.transferAccountId == broker.id })
        }
    }

    @Test
    fun `the booking that names the broker is the other side of the transfer`() {
        val fuel = tx(1, 20261209, 5_000, bank, TransactionType.EXPENSE, "Shell")
        for (naming in listOf(
            tx(2, 20261209, 5_000, bank, TransactionType.EXPENSE, purpose = "TRBKDEBB DE75 1001 2345 0600 0000 01"),
            tx(2, 20261209, 5_000, bank, TransactionType.EXPENSE, "Trade Republic Bank")
        )) withData(listOf(bank, broker), fuel, naming.copy(categoryId = 5)) {
            topUp()
            assertEquals(fuel, row(1))
            assertEquals(broker.id, row(2).transferAccountId)
        }
        // Nothing names it, but nobody has sorted in the booking yet either
        withData(listOf(bank, broker), fuel.copy(merchantName = "Überweisung")) {
            topUp()
            assertEquals(broker.id, row(1).transferAccountId)
        }
    }

    @Test
    fun `an income of the same amount is not taken for the payout`() {
        val gift = tx(1, 20261210, 5_000, bank, TransactionType.INCOME, "Oma").copy(categoryId = 5)
        val arrival = tx(2, 20261210, 5_000, bank, TransactionType.INCOME, purpose = "Kundenreferenz TRBKDEBBXXX")
        val giftToo = gift.copy(id = 3, externalHash = "h3")
        withData(listOf(bank, broker), gift, arrival, giftToo) {
            assertEquals(1, notify("Auszahlung auf dein Referenzkonto 50,00 €", title = "Auszahlung"))
            assertEquals(listOf(gift, giftToo), listOf(row(1), row(3)))
            assertTrue(row(2).isTransferCounterpart)
        }
    }

    // --- 8 and 9: Android ends the service in the middle ---

    @Test
    fun `a notification that could not be stored is booked the next time`() {
        for (text in listOf("Du hast 14,50 € bei REWE bezahlt", "Deine Einzahlung von 50,00 € ist eingegangen")) {
            withData(listOf(bank, broker)) {
                whileFailing("INSERT ON transactions") { assertTrue(runCatching { notify(text) }.isFailure) }
                assertTrue(all().isEmpty())
                assertEquals(text, 1, notify(text))
                val stored = all()
                assertEquals("the same notification again", 0, notify(text))
                assertEquals(stored, all())
            }
        }
    }

    @Test
    fun `a live transfer is stored with both sides or not at all`() = withData(listOf(bank, broker)) {
        whileFailing("INSERT ON transactions WHEN NEW.accountId = ${broker.id}") { runCatching { topUp() } }
        assertTrue(all().isEmpty())
        assertEquals(1, topUp())
        assertEquals(2, all().size)
    }

    @Test
    fun `recognised transfers are stored together or not at all`() {
        val rows = listOf(
            tx(1, 20261209, 5_000, bank, TransactionType.EXPENSE, purpose = "TRBKDEBB"),
            tx(2, 20261209, 5_000, broker, TransactionType.INCOME),
            tx(3, 20261201, 2_000, cash, TransactionType.INCOME, "Trinkgeld"),
            tx(4, 20261210, 2_000, bank, TransactionType.INCOME, "Bargeldeinzahlung", "BARGELDEINZAHLUNG KARTE 0")
        )
        withData(listOf(bank, broker, cash), *rows.toTypedArray()) {
            whileFailing("INSERT ON transactions WHEN NEW.accountId = ${cash.id}") {
                assertTrue(runCatching { ImportCommitter(repo).markCertainTransfers() }.isFailure)
            }
            assertEquals(rows.toSet(), all().toSet())
            assertEquals(2, ImportCommitter(repo).markCertainTransfers().size)
        }
    }

    // --- 10 ---

    @Test
    fun `an atomic block without a result runs once`() = withData(emptyList()) {
        var runs = 0
        val result = repo.atomically<String?> {
            runs++
            null
        }
        assertNull(result)
        assertEquals(1, runs)
    }

    // --- 11: removing doubled bookings ---

    @Test
    fun `the visible one of two equal bookings stays`() {
        val visible = tx(2, 20261209, 5_000, bank, TransactionType.INCOME, "Shop", hash = "same")
        val hidden = visible.copy(id = 1, isHidden = true, categoryId = 5, savingsGoalId = 9)
        assertEquals(visible, CsvDuplicateDetection.findDuplicates(listOf(hidden, visible)).certain.single().keeper)
        withData(listOf(bank), hidden, visible) {
            val goal = SavingsGoalEntity(id = 9, name = "Urlaub", targetCents = 100_000, currentCents = 1_000)
            repo.upsertSavingsGoal(goal)
            act { removeDuplicateTransactions() }
            assertEquals(listOf(visible), all())
            assertEquals("the hidden booking never counted for the goal", listOf(goal), repo.getSavingsGoalsOnce())
            vm.undoLastActionNow()
            assertEquals(setOf(hidden, visible), all().toSet())
        }
    }

    @Test
    fun `removing doubled bookings that stops halfway changes nothing`() {
        val first = tx(1, 20261209, 5_000, bank, TransactionType.EXPENSE, "Shop", hash = "same")
        val second = first.copy(id = 2)
        val refund = tx(3, 20261210, 1_000, bank, TransactionType.REFUND, "Shop").copy(linkedRefundTxId = 2)
        withData(listOf(bank), first, second, refund) {
            whileFailing("DELETE ON transactions WHEN OLD.id = 2") { act { removeDuplicateTransactions() } }
            assertEquals(setOf(first, second, refund), all().toSet())
            act { removeDuplicateTransactions() }
            assertEquals(setOf(first, refund.copy(linkedRefundTxId = 1)), all().toSet())
        }
    }

    // --- 12 and 13: reading a statement ---

    private fun balanceOf(vararg lines: String) = CsvBankImporter.parseCsv(
        lines.joinToString("\n"), bank, listOf(bank), emptyList(), emptyList(), emptyList(), emptySet()
    ).statementBalance

    @Test
    fun `the balance of an english statement keeps its thousands`() {
        val balance = balanceOf(
            "Date;Description;Amount;Balance",
            "2026-12-04;Shop;-12.50;1,512.50",
            "2026-12-05;Rent;-12.50;1,500"
        )
        assertEquals(150_000L, balance?.cents)
    }

    @Test
    fun `the balance of a single day is the one after its last booking in either order`() {
        val rows = listOf("05.12.2026;Shop;-20,00;80,00", "05.12.2026;Lena;50,00;130,00", "05.12.2026;Rewe;-30,00;100,00")
        val header = "Buchungstag;Buchungstext;Betrag;Saldo"
        assertEquals(10_000L, balanceOf(header, *rows.toTypedArray())?.cents)
        assertEquals(10_000L, balanceOf(header, *rows.reversed().toTypedArray())?.cents)
        // Separate columns for debit and credit
        val split = listOf("05.12.2026;Shop;20,00;;80,00", "05.12.2026;Lena;;50,00;130,00", "05.12.2026;Rewe;30,00;;100,00")
        assertEquals(10_000L, balanceOf("Buchungstag;Buchungstext;Soll;Haben;Saldo", *split.reversed().toTypedArray())?.cents)
    }

    @Test
    fun `only the word pending marks a pending row`() {
        fun isPending(text: String) = CsvAmountParsing.isPendingRow(listOf("04.12.2026", text, "X", "-1"), 1, -1, 0, -1)
        assertFalse(isPending("Card spending"))
        assertFalse(isPending("Spending"))
        for (text in listOf("Pending", "card_pending", "PDNG", "Vorgemerkt", "Vorgemerkte Umsätze", "Umsatz nicht gebucht")) {
            assertTrue(text, isPending(text))
        }
    }

    // --- 14: own refund and the bank's row ---

    @Test
    fun `an own refund keeps its purchase and its month when the bank confirms it`() {
        val own = tx(1, 20261203, 3_000, bank, TransactionType.REFUND, "Amazon")
            .copy(externalHash = null, linkedRefundTxId = 77, refundTargetYearMonth = "2026-11")
        fun bankRow(link: Long? = null, target: String? = null) = ImportPreviewItem(
            id = "r", merchantName = "Amazon", rawPurpose = "Gutschrift", amountCents = 2_999, type = TransactionType.REFUND,
            yearMonth = "2026-12", dayOfMonth = 5, dateKey = 20261205, accountId = bank.id, categoryId = null,
            externalHash = "bank", isDuplicate = false, isRefundDetected = true, needsCategoryReview = false,
            reconcileTargetTxId = 1, linkedRefundTxId = link, refundTargetYearMonth = target
        )
        withData(listOf(bank), own) {
            ImportCommitter(repo).commit(listOf(bankRow()), rememberCategoriesAsRules = false)
            assertEquals(2_999L, row(1).amountCents)
            assertEquals(77L, row(1).linkedRefundTxId)
            assertEquals("2026-11", row(1).refundTargetYearMonth)
        }
        withData(listOf(bank), own) {
            ImportCommitter(repo).commit(listOf(bankRow(link = 88, target = "2026-10")), rememberCategoriesAsRules = false)
            assertEquals(88L, row(1).linkedRefundTxId)
            assertEquals("2026-10", row(1).refundTargetYearMonth)
        }
        // The month of the refund itself needs no target
        withData(listOf(bank), own.copy(refundTargetYearMonth = "2026-12", dateKey = 20261130, yearMonth = "2026-11", dayOfMonth = 30)) {
            ImportCommitter(repo).commit(listOf(bankRow()), rememberCategoriesAsRules = false)
            assertNull(row(1).refundTargetYearMonth)
        }
    }

    // --- 15 ---

    @Test
    fun `the day of a booking does not depend on where the phone is`() {
        val before = TimeZone.getDefault()
        try {
            for (zone in listOf("America/New_York", "Asia/Tokyo", "Europe/Berlin")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone))
                assertEquals(zone, "2026-12-06", DateUtils.isoInstantToLocalDate("2026-12-05T23:30:00Z"))
            }
        } finally {
            TimeZone.setDefault(before)
        }
    }

    // --- 16: recognised refunds ---

    private val bought = tx(1, 20261201, 5_000, bank, TransactionType.EXPENSE, "Amazon")
    private val boughtHidden = tx(2, 20261205, 5_000, bank, TransactionType.EXPENSE, "Amazon").copy(isHidden = true)
    private val boughtLater = tx(3, 20261215, 5_000, bank, TransactionType.EXPENSE, "Amazon")

    @Test
    fun `a typed refund belongs to an earlier visible purchase`() =
        withData(listOf(bank), bought, boughtHidden, boughtLater) {
            vm.saveTransactionNow(
                existing = null, merchantInput = "Amazon", rawPurpose = "", amountCents = 2_000, type = TransactionType.INCOME,
                yearMonth = "2026-12", dayOfMonth = 10, accountId = bank.id, categoryId = null,
                allocationMode = ExpenseAllocationMode.SINGLE_MONTH, spreadMonthsCount = 1,
                incomeAllocationScope = IncomeAllocationScope.MONTHLY, fixedItemId = null, rememberMerchantRule = false
            )
            assertEquals(bought.id, all().single { it.type == TransactionType.REFUND }.linkedRefundTxId)
        }

    @Test
    fun `an imported refund belongs to an earlier visible purchase`() {
        val refund = CsvBankImporter.parseCsv(
            "Buchungstag;Buchungstext;Betrag\n10.12.2026;Amazon;20,00", bank, listOf(bank), emptyList(), emptyList(),
            listOf(bought, boughtHidden, boughtLater), emptySet()
        ).items.single()
        assertEquals(TransactionType.REFUND, refund.type)
        assertEquals(bought.id, refund.linkedRefundTxId)
    }

    // --- A refund typed by hand and the bank's row, which arrives as an income ---

    private val shoes = tx(1, 20261201, 8_000, bank, TransactionType.EXPENSE, "Zalando")
    private val typedRefund = tx(2, 20261210, 3_000, bank, TransactionType.REFUND, "Zalando")
        .copy(externalHash = null, linkedRefundTxId = shoes.id, categoryId = 5, isCategoryManual = true)

    private fun preview(existing: List<TransactionEntity>, vararg rows: String, fixedItems: List<FixedItemEntity> = emptyList()) =
        CsvBankImporter.parseCsv(
            "Buchungstag;Buchungstext;Betrag\n" + rows.joinToString("\n"), bank, listOf(bank, broker, cash), emptyList(), emptyList(),
            existing, emptySet(), fixedItems
        ).items

    private suspend fun Env.importRows(vararg rows: String) =
        ImportCommitter(repo).commit(preview(all(), *rows), rememberCategoriesAsRules = false)

    @Test
    fun `a typed refund and the bank row of any shop become one refund`() {
        for (row in listOf("12.12.2026;Zalando;30,00", "12.12.2026;Zalando SE Berlin;29,99")) {
            withData(listOf(bank), shoes, typedRefund.copy(refundTargetYearMonth = "2026-11")) {
                importRows(row)
                assertEquals(row, 2, all().size)
                val refund = row(2)
                assertEquals(TransactionType.REFUND, refund.type)
                assertEquals(shoes.id, refund.linkedRefundTxId)
                assertEquals("2026-11", refund.refundTargetYearMonth)
                assertEquals(5L, refund.categoryId)
                assertFalse(refund.externalHash.isNullOrBlank())
                // The same statement once more adds nothing
                importRows(row)
                assertEquals(row, 2, all().size)
            }
        }
    }

    @Test
    fun `the preview shows the matched refund as a refund`() {
        val item = preview(listOf(shoes, typedRefund), "12.12.2026;Zalando;30,00").single()
        assertEquals(typedRefund.id, item.reconcileTargetTxId)
        assertEquals(TransactionType.REFUND, item.type)
        assertTrue(item.isRefundDetected)
        assertEquals(shoes.id, item.linkedRefundTxId)
    }

    @Test
    fun `a typed refund with a name of its own is found by the exact amount`() {
        val named = typedRefund.copy(merchantName = "Schuhe")
        assertEquals(named.id, preview(listOf(named), "11.12.2026;Zalando;30,00").single().reconcileTargetTxId)
        // Without a common name a different amount or a later day may be someone else's money
        for (row in listOf("11.12.2026;Lena;30,50", "14.12.2026;Lena;30,00")) {
            val item = preview(listOf(named), row).single()
            assertNull(row, item.reconcileTargetTxId)
            assertEquals(row, TransactionType.INCOME, item.type)
        }
    }

    @Test
    fun `a push notification about a refund confirms the typed one`() =
        withData(listOf(bank, broker), typedRefund.copy(accountId = broker.id, linkedRefundTxId = null)) {
            notify("Du hast eine Erstattung von Zalando über 30,00 € erhalten", title = "Erstattung")
            assertEquals(1, all().size)
            assertEquals(TransactionType.REFUND, row(2).type)
        }

    @Test
    fun `the purchase chosen for a typed refund stays when the bank row suggests another`() {
        val chosen = tx(1, 20261201, 5_000, bank, TransactionType.EXPENSE, "Amazon")
        val latest = tx(3, 20261208, 5_000, bank, TransactionType.EXPENSE, "Amazon")
        val own = typedRefund.copy(merchantName = "Amazon", linkedRefundTxId = chosen.id)
        withData(listOf(bank), chosen, latest, own) {
            importRows("12.12.2026;Amazon;30,00")
            assertEquals(3, all().size)
            assertEquals(chosen.id, row(2).linkedRefundTxId)
        }
    }

    @Test
    fun `an income the user typed stays one when the bank row looks like a refund`() {
        val own = tx(2, 20261210, 3_000, bank, TransactionType.INCOME, "Amazon").copy(externalHash = null)
        withData(listOf(bank), own) {
            importRows("12.12.2026;Amazon;30,00")
            assertEquals(TransactionType.INCOME, all().single().type)
            assertNull(all().single().linkedRefundTxId)
        }
        // A refund of the shop is not the money of someone else, even with the same amount
        assertNull(preview(listOf(own.copy(merchantName = "Lena")), "11.12.2026;Amazon;30,00").single().reconcileTargetTxId)
    }

    @Test
    fun `other incoming money is not taken for a typed refund`() {
        // Cash, interest and a fixed income are never the refund of a shop
        for (text in listOf("Bargeldeinzahlung", "Zinsen")) {
            val own = typedRefund.copy(merchantName = text)
            assertNull(text, preview(listOf(own), "11.12.2026;$text;30,00").single().reconcileTargetTxId)
        }
        val share = FixedItemEntity(id = 9, title = "Mitbewohner", amountCents = 3_000, type = FixedItemType.INCOME, categoryId = 5)
        val fromFlatmate = typedRefund.copy(merchantName = "Mitbewohner")
        val fixed = preview(listOf(fromFlatmate), "11.12.2026;Mitbewohner;30,00", fixedItems = listOf(share)).single()
        assertEquals(share.id, fixed.linkedFixedItemId)
        assertNull(fixed.reconcileTargetTxId)
        // Another account, a hidden refund and money going out
        assertNull(preview(listOf(typedRefund.copy(isHidden = true)), "11.12.2026;Zalando;30,00").single().reconcileTargetTxId)
        assertNull(preview(listOf(typedRefund.copy(accountId = cash.id)), "11.12.2026;Zalando;30,00").single().reconcileTargetTxId)
        assertNull(preview(listOf(typedRefund), "11.12.2026;Zalando;-30,00").single().reconcileTargetTxId)
    }

    @Test
    fun `a typed income goes before a typed refund of the same shop`() {
        val income = typedRefund.copy(id = 3, type = TransactionType.INCOME, linkedRefundTxId = null)
        val items = preview(listOf(typedRefund, income), "10.12.2026;Zalando;30,00", "10.12.2026;Zalando;30,00")
        assertEquals(listOf(income.id, typedRefund.id), items.map { it.reconcileTargetTxId })
        assertEquals(listOf(TransactionType.INCOME, TransactionType.REFUND), items.map { it.type })
    }
}
