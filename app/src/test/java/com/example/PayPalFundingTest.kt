package com.example

import android.app.Application
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.bank.BankSyncManager
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.BalanceAnchorSource
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.repository.FinanceRepository
import com.example.data.repository.ImportCommitter
import com.example.domain.AccountBalanceCalculations
import com.example.domain.AccountBalanceSummary
import com.example.domain.BackupSerializer
import com.example.domain.DateUtils
import com.example.domain.FullBackupPayload
import com.example.domain.PayPalTransferMatcher
import com.example.viewmodel.FinanzKompassViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Calendar

/**
 * PayPal account linked to the bank account it collects from: PayPal never goes negative, the open debit is shown on the
 * bank account, and the total wealth is the same before and after the debit – whichever balance is read in between.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PayPalFundingTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private val bankId = 1L
    private val paypalId = 2L
    private val otherId = 3L

    /** All balances are taken at [start]; bookings and later balances follow in this order. */
    private val start = 1_000_000L

    private fun day(daysAgo: Int): Int {
        val c = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, -daysAgo) }
        return c.get(Calendar.YEAR) * 10_000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH)
    }

    private fun account(id: Long, name: String, cents: Long, type: String = AccountType.CHECKING, fundingId: Long? = null) = AccountEntity(
        id = id, name = name, accountType = type, balanceAnchorCents = cents, balanceAnchorDateKey = day(10),
        balanceAnchorMillis = start, balanceAnchorSource = BalanceAnchorSource.MANUAL, fundingAccountId = fundingId, sortOrder = id.toInt()
    )

    private fun accounts(paypalCents: Long = 10_00, linked: Boolean = true) = listOf(
        account(bankId, "Commerzbank", 500_00),
        account(paypalId, "PayPal", paypalCents, AccountType.WALLET, fundingId = bankId.takeIf { linked }),
        account(otherId, "Sparkasse", 100_00)
    )

    private fun tx(
        accountId: Long, cents: Long, daysAgo: Int, millis: Long, merchant: String, type: String = TransactionType.EXPENSE, id: Long = 0
    ): TransactionEntity {
        val key = day(daysAgo)
        return TransactionEntity(
            id = id, merchantName = merchant, rawPurpose = merchant, amountCents = cents, type = type,
            yearMonth = DateUtils.formatYearMonthKey(key / 10_000, key / 100 % 100), dayOfMonth = key % 100, dateKey = key,
            accountId = accountId, externalHash = "h-$accountId-$millis", createdAt = millis
        )
    }

    private fun purchase(cents: Long, daysAgo: Int = 3, millis: Long = start + 1) = tx(paypalId, cents, daysAgo, millis, "Buchladen")
    private fun debit(cents: Long, daysAgo: Int = 1, millis: Long = start + 100, from: Long = bankId) =
        tx(from, cents, daysAgo, millis, "PayPal Europe S.a.r.l.")

    private class Env(val repo: FinanceRepository, val vm: FinanzKompassViewModel)

    private fun withDb(accounts: List<AccountEntity>, block: suspend Env.() -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val vm = FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false)
            vm.preferences.clearAll()
            val repo = FinanceRepository(db.dao())
            accounts.forEach { repo.upsertAccount(it) }
            Env(repo, vm).block()
            vm.preferences.clearAll()
        } finally {
            db.close()
        }
    }

    private suspend fun Env.balances(): Map<Long, AccountBalanceSummary> =
        AccountBalanceCalculations.computeAccountBalances(repo.getAccountsOnce(), repo.getAllTransactionsOnce()).associateBy { it.account.id }

    private suspend fun Env.expect(paypal: Long, open: Long, bank: Long, total: Long, step: String) {
        val now = balances()
        assertEquals("$step: PayPal", paypal, now.getValue(paypalId).balanceCents)
        assertEquals("$step: open debit", open, now.getValue(paypalId).openDebitCents)
        assertEquals("$step: hint on the bank account", open, now.getValue(bankId).upcomingDebitCents)
        assertEquals("$step: bank", bank, now.getValue(bankId).balanceCents)
        assertEquals("$step: total", total, now.values.sumOf { it.ledgerCents })
    }

    private suspend fun Env.adopt(accountId: Long, cents: Long, millis: Long) =
        BankSyncManager.adoptBalance(repo, accountId, cents, day(0), millis, BalanceAnchorSource.BANK_SYNC)

    private suspend fun Env.account(id: Long) = repo.getAccountsOnce().single { it.id == id }

    private suspend fun Env.waitUntil(what: String, condition: suspend () -> Boolean) {
        repeat(200) {
            if (condition()) return
            delay(25)
        }
        throw AssertionError("Timeout: $what")
    }

    // --- Purchase and debit ---

    @Test
    fun `purchase covered in part, then the debit of the rest`() = withDb(accounts()) {
        repo.insertTransactions(listOf(purchase(30_00)))
        expect(paypal = 0, open = 20_00, bank = 500_00, total = 580_00, step = "after the purchase")
        repo.insertTransactions(listOf(debit(20_00)))
        val undo = ImportCommitter(repo).markCertainTransfers()
        expect(paypal = 0, open = 0, bank = 480_00, total = 580_00, step = "after the debit")

        undo.single().revert()
        assertTrue("the user's decision stays", ImportCommitter(repo).markCertainTransfers().isEmpty())
    }

    @Test
    fun `purchase covered completely needs no debit`() = withDb(accounts(paypalCents = 50_00)) {
        repo.insertTransactions(listOf(purchase(30_00)))
        expect(paypal = 20_00, open = 0, bank = 500_00, total = 620_00, step = "after the purchase")
    }

    @Test
    fun `without a link everything stays as before`() = withDb(accounts(linked = false)) {
        repo.insertTransactions(listOf(purchase(30_00), debit(20_00)))
        assertTrue(ImportCommitter(repo).markCertainTransfers().isEmpty())
        assertEquals(1, PayPalTransferMatcher.analyze(repo.getAccountsOnce(), repo.getAllTransactionsOnce()).uncertain.size)
        adopt(paypalId, 0, start + 200)
        assertEquals(0L, account(paypalId).openFundingCents)
        expect(paypal = 0, open = 0, bank = 480_00, total = 580_00, step = "unlinked")
        repo.insertTransactions(listOf(purchase(5_00, millis = start + 300)))
        expect(paypal = -5_00, open = 0, bank = 480_00, total = 575_00, step = "unlinked below zero")
    }

    @Test
    fun `partial debit of another account still asks`() = withDb(accounts()) {
        repo.insertTransactions(listOf(purchase(30_00), debit(20_00, from = otherId)))
        assertTrue(ImportCommitter(repo).markCertainTransfers().isEmpty())
        assertEquals(
            listOf(otherId),
            PayPalTransferMatcher.analyze(repo.getAccountsOnce(), repo.getAllTransactionsOnce()).uncertain.map { it.accountId }
        )
    }

    // --- Real balances in between ---

    @Test
    fun `PayPal reports zero before the debit arrives`() = withDb(accounts()) {
        repo.insertTransactions(listOf(purchase(30_00)))
        adopt(paypalId, 0, start + 50)
        assertEquals(20_00L, account(paypalId).openFundingCents)
        expect(paypal = 0, open = 20_00, bank = 500_00, total = 580_00, step = "after the PayPal sync")
        adopt(paypalId, 0, start + 60)
        expect(paypal = 0, open = 20_00, bank = 500_00, total = 580_00, step = "after a second PayPal sync")

        repo.insertTransactions(listOf(debit(20_00)))
        adopt(bankId, 480_00, start + 101)
        ImportCommitter(repo).markCertainTransfers()
        expect(paypal = 0, open = 0, bank = 480_00, total = 580_00, step = "after the debit")
        adopt(paypalId, 0, start + 200)
        expect(paypal = 0, open = 0, bank = 480_00, total = 580_00, step = "after the next PayPal sync")
    }

    @Test
    fun `the order of the banks in one sync does not matter`() {
        for (bankFirst in listOf(true, false)) withDb(accounts()) {
            repo.insertTransactions(listOf(purchase(30_00)))
            adopt(paypalId, 0, start + 50)
            // One sync: bookings and balance of each bank in turn, transfers are recognised at the very end
            if (!bankFirst) adopt(paypalId, 0, start + 90)
            repo.insertTransactions(listOf(debit(20_00)))
            adopt(bankId, 480_00, start + 101)
            if (bankFirst) adopt(paypalId, 0, start + 110)
            ImportCommitter(repo).markCertainTransfers()
            expect(paypal = 0, open = 0, bank = 480_00, total = 580_00, step = "bank first: $bankFirst")
        }
    }

    @Test
    fun `the balance PayPal reports is shown even while a debit is open`() = withDb(accounts()) {
        // PayPal collects the whole purchase and leaves its own 10 € untouched
        repo.insertTransactions(listOf(purchase(30_00)))
        adopt(paypalId, 10_00, start + 50)
        expect(paypal = 10_00, open = 30_00, bank = 500_00, total = 580_00, step = "after the PayPal sync")
        repo.insertTransactions(listOf(purchase(15_00, daysAgo = 2, millis = start + 60)))
        expect(paypal = 0, open = 35_00, bank = 500_00, total = 565_00, step = "after another purchase")
        repo.insertTransactions(listOf(debit(30_00)))
        ImportCommitter(repo).markCertainTransfers()
        expect(paypal = 0, open = 5_00, bank = 470_00, total = 565_00, step = "after the first debit")
    }

    @Test
    fun `a wrong open amount disappears once the purchase is older than a week`() = withDb(accounts()) {
        repo.insertTransactions(listOf(purchase(30_00, daysAgo = 8)))
        repo.upsertAccount(account(paypalId).copy(openFundingCents = 20_00))
        adopt(paypalId, 0, start + 50)
        assertEquals(0L, account(paypalId).openFundingCents)
        expect(paypal = 0, open = 0, bank = 500_00, total = 600_00, step = "after a week")
    }

    @Test
    fun `an exactly debited purchase does not allow an open amount`() = withDb(accounts(paypalCents = 0)) {
        repo.insertTransactions(listOf(purchase(30_00), debit(30_00)))
        ImportCommitter(repo).markCertainTransfers()
        adopt(paypalId, 7_00, start + 200)
        assertEquals(0L, account(paypalId).openFundingCents)
    }

    // --- Account dialog ---

    @Test
    fun `linking turns open review cards into transfers, unlinking restores the old behaviour`() = withDb(accounts(linked = false)) {
        repo.insertTransactions(listOf(purchase(30_00), debit(20_00)))
        val paypal = account(paypalId)
        vm.saveAccount(paypal, paypal.name, paypal.accountType, null, paypal.iconKey, paypal.colorHex, fundingAccountId = bankId)
        waitUntil("debit becomes a transfer") { repo.getAllTransactionsOnce().any { it.type == TransactionType.TRANSFER } }
        expect(paypal = 0, open = 0, bank = 480_00, total = 580_00, step = "linked")

        repo.upsertAccount(account(paypalId).copy(openFundingCents = 3_00))
        // Switching the bank account keeps what is still open, so the total does not jump
        vm.saveAccount(account(paypalId), "PayPal", paypal.accountType, null, paypal.iconKey, paypal.colorHex, fundingAccountId = otherId)
        waitUntil("switched") { account(paypalId).fundingAccountId == otherId }
        assertEquals(3_00L, account(paypalId).openFundingCents)
        assertEquals(3_00L, balances().getValue(otherId).upcomingDebitCents)

        vm.saveAccount(account(paypalId), "PayPal", paypal.accountType, null, paypal.iconKey, paypal.colorHex, fundingAccountId = null)
        waitUntil("unlinked") { account(paypalId).fundingAccountId == null }
        assertEquals(0L, account(paypalId).openFundingCents)
    }

    @Test
    fun `a typed PayPal balance keeps the open debit, and an outdated dialog does not bring back old values`() = withDb(accounts()) {
        val outdated = account(paypalId)
        repo.insertTransactions(listOf(purchase(30_00)))
        adopt(paypalId, 0, start + 50)
        vm.saveAccount(outdated, "PayPal neu", outdated.accountType, null, outdated.iconKey, outdated.colorHex)
        waitUntil("renamed") { account(paypalId).name == "PayPal neu" }
        expect(paypal = 0, open = 20_00, bank = 500_00, total = 580_00, step = "renamed")

        vm.saveAccount(account(paypalId), "PayPal", outdated.accountType, 0L, outdated.iconKey, outdated.colorHex)
        waitUntil("typed") { account(paypalId).name == "PayPal" }
        assertEquals(BalanceAnchorSource.MANUAL, account(paypalId).balanceAnchorSource)
        expect(paypal = 0, open = 20_00, bank = 500_00, total = 580_00, step = "typed")
    }

    // --- Deleting accounts ---

    private suspend fun Env.deleteAndUndo(id: Long, moveTo: Long?, afterDelete: suspend () -> Unit) {
        val before = repo.getAccountsOnce().toSet()
        vm.deleteAccount(account(id), moveTo)
        waitUntil("deleted") { repo.getAccountsOnce().none { it.id == id } }
        delay(200)
        afterDelete()
        vm.undoLastActionNow()
        assertEquals(before, repo.getAccountsOnce().toSet())
    }

    @Test
    fun `deleting the linked account moves or removes the link`() = withDb(
        accounts() + account(4L, "Bargeld", 0, AccountType.CASH)
    ) {
        repo.insertTransactions(listOf(purchase(30_00)))
        adopt(paypalId, 0, start + 50)
        deleteAndUndo(bankId, otherId) {
            assertEquals(otherId, account(paypalId).fundingAccountId)
            val now = balances()
            assertEquals(20_00L, now.getValue(otherId).upcomingDebitCents)
            assertEquals(580_00L, now.values.sumOf { it.ledgerCents })
        }
        deleteAndUndo(bankId, null) {
            assertNull(account(paypalId).fundingAccountId)
            assertEquals(0L, account(paypalId).openFundingCents)
        }
        deleteAndUndo(bankId, 4L) { assertNull("cash cannot be linked", account(paypalId).fundingAccountId) }
        deleteAndUndo(bankId, paypalId) {
            assertNull(account(paypalId).fundingAccountId)
            assertEquals("the open debit counts once", 580_00L, balances().values.sumOf { it.ledgerCents })
        }
        deleteAndUndo(otherId, paypalId) {
            assertEquals(bankId, account(paypalId).fundingAccountId)
            assertEquals("the open debit counts once", 580_00L, balances().values.sumOf { it.ledgerCents })
        }
    }

    // --- Storage ---

    @Test
    fun `backup keeps the link, older backups have none`() {
        val paypal = accounts()[1].copy(openFundingCents = 20_00)
        val json = BackupSerializer.exportFullJson(
            FullBackupPayload(
                accounts = listOf(paypal), categories = emptyList(), budgets = emptyList(), allocations = emptyList(),
                fixedItems = emptyList(), transactions = emptyList(), rules = emptyList(), monthlySavings = emptyList(),
                savingsGoals = emptyList(), insuranceChecks = emptyList(), lifeProfile = null
            )
        )
        assertEquals(paypal, BackupSerializer.parseFullJson(json).accounts.single())

        val old = JSONObject(json).apply {
            getJSONArray("accounts").getJSONObject(0).apply { remove("fundingAccountId"); remove("openFundingCents") }
        }
        assertEquals(
            paypal.copy(fundingAccountId = null, openFundingCents = 0L),
            BackupSerializer.parseFullJson(old.toString()).accounts.single()
        )
    }

    @Test
    fun `migration 17 to 18 keeps accounts without a link`() {
        val name = "migration-17-18.db"
        app.deleteDatabase(name)
        val schema = JSONObject(File("schemas/com.example.data.db.AppDatabase/17.json").readText()).getJSONObject("database")
        FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(app)
                .name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(17) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        val entities = schema.getJSONArray("entities")
                        for (i in 0 until entities.length()) {
                            val entity = entities.getJSONObject(i)
                            val table = entity.getString("tableName")
                            db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                            val indices = entity.optJSONArray("indices") ?: continue
                            for (j in 0 until indices.length()) {
                                db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                            }
                        }
                        val setup = schema.getJSONArray("setupQueries")
                        for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
                        db.execSQL(
                            "INSERT INTO accounts (id, name, accountType, initialBalanceCents, iconKey, colorHex, sortOrder, balanceAnchorCents) " +
                                "VALUES (2, 'PayPal', 'WALLET', 0, 'account_balance', '#00A89D', 0, 1234)"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        ).use { it.writableDatabase }

        val db = Room.databaseBuilder(app, AppDatabase::class.java, name)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            val account = runBlocking { db.dao().getAccountsOnce() }.single()
            assertEquals(1234L, account.balanceAnchorCents)
            assertNull(account.fundingAccountId)
            assertEquals(0L, account.openFundingCents)
        } finally {
            db.close()
            app.deleteDatabase(name)
        }
    }
}
