package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.BalanceAnchorSource
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isTransferCounterpart
import com.example.data.repository.FinanceRepository
import com.example.data.repository.ImportCommitter
import com.example.domain.AccountBalanceCalculations
import com.example.domain.BackupSerializer
import com.example.domain.CsvBankImporter
import com.example.domain.CsvLiveCaptureMatching
import com.example.domain.DateUtils
import com.example.domain.FullBackupPayload
import com.example.domain.OwnTransferMatcher
import com.example.domain.PayPalTransferMatcher
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Real-data cases from December 2026: Trade Republic settles card payments a day after the purchase and names the shop
 * differently than the push notification; PayPal top-ups and payouts arrive without text through the bank connection.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BalanceAnchorTest {

    private val tr = AccountEntity(id = 2L, name = "Trade Republic", accountType = AccountType.SAVINGS_DEPOT)
    private val bank = AccountEntity(id = 1L, name = "Commerzbank", accountType = AccountType.CHECKING)
    private val paypal = AccountEntity(id = 3L, name = "PayPal", accountType = AccountType.WALLET)

    private val trCsvHeader =
        "\"datetime\",\"date\",\"account_type\",\"category\",\"type\",\"asset_class\",\"name\",\"symbol\",\"shares\",\"price\",\"amount\",\"fee\",\"tax\",\"currency\",\"original_amount\",\"original_currency\",\"fx_rate\",\"description\",\"transaction_id\",\"counterparty_name\",\"counterparty_iban\",\"payment_reference\",\"mcc_code\""

    private fun trCardRow(date: String, time: String, amount: String, name: String, id: String) =
        "\"${date}T$time.000000Z\",\"$date\",\"DEFAULT\",\"CASH\",\"CARD_TRANSACTION\",\"\",\"$name\",\"\",\"\",\"\",\"$amount\",\"\",\"\",\"EUR\",\"\",\"\",\"\",\"\",\"$id\",\"\",\"\",\"\",\"5814\""

    private fun tx(
        id: Long,
        account: AccountEntity,
        dateKey: Int,
        cents: Long,
        type: String = TransactionType.EXPENSE,
        merchant: String = "Shop",
        purpose: String = merchant,
        hash: String? = "h$id",
        createdAt: Long = 1_000L * id,
        transferAccountId: Long? = null
    ) = TransactionEntity(
        id = id,
        merchantName = merchant,
        rawPurpose = purpose,
        amountCents = cents,
        type = type,
        yearMonth = DateUtils.formatYearMonthKey(dateKey / 10000, dateKey / 100 % 100),
        dayOfMonth = dateKey % 100,
        dateKey = dateKey,
        accountId = account.id,
        externalHash = hash,
        createdAt = createdAt,
        transferAccountId = transferAccountId
    )

    private fun livePush(id: Long, dateKey: Int, cents: Long, merchant: String, createdAt: Long = 1_000L * id) = tx(
        id = id,
        account = tr,
        dateKey = dateKey,
        cents = cents,
        merchant = merchant,
        purpose = "$merchant · $merchant · ${cents / 100},${"%02d".format(cents % 100)} € bei $merchant ausgegeben · card_transaction",
        hash = "tr_notif_live$id",
        createdAt = createdAt
    )

    // --- Push notification + CSV ---

    @Test
    fun `tr csv rows confirm push bookings with other shop names and keep the date of purchase`() {
        val bakery = livePush(1, 20261204, 1_450, "Sonnenbäck Die Backmanufaktur")
        val dhl = livePush(2, 20261205, 95, "DHL")
        val csv = listOf(
            trCsvHeader,
            trCardRow("2026-12-05", "14:40:00", "-14.500000", "Sonnenbaeck Backmanufaktur", "tx-a"),
            trCardRow("2026-12-06", "11:05:00", "-0.950000", "DHL*AB12CD34EF56", "tx-b"),
            trCardRow("2026-12-06", "12:02:00", "-4.040000", "ALDI SUED", "tx-c")
        ).joinToString("\n")

        val result = CsvBankImporter.parseCsv(
            csvContent = csv,
            targetAccount = tr,
            allAccounts = listOf(tr),
            categories = emptyList(),
            rules = emptyList(),
            existingTransactions = listOf(bakery, dhl),
            existingHashes = setOf(bakery.externalHash!!, dhl.externalHash!!)
        )

        val byAmount = result.items.associateBy { it.amountCents }
        assertTrue(byAmount.getValue(1_450).isDuplicate)
        assertEquals(bakery.id, byAmount.getValue(1_450).upgradesLiveTxId)
        assertTrue(byAmount.getValue(95).isDuplicate)
        assertEquals(dhl.id, byAmount.getValue(95).upgradesLiveTxId)
        assertFalse("Aldi has no push booking and is new", byAmount.getValue(404).isDuplicate)
    }

    @Test
    fun `committing confirms the push booking once and a second import adds nothing`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = FinanceRepository(db.dao())
            repo.upsertAccount(tr)
            repo.insertTransactions(listOf(livePush(1, 20261204, 1_450, "Sonnenbäck Die Backmanufaktur")))
            val csv = listOf(
                trCsvHeader,
                trCardRow("2026-12-05", "14:40:00", "-14.500000", "Sonnenbaeck Backmanufaktur", "tx-a"),
                trCardRow("2026-12-05", "15:00:00", "-3.000000", "BackWerk", "tx-d")
            ).joinToString("\n")
            fun parse() = runBlocking {
                CsvBankImporter.parseCsv(
                    csvContent = csv,
                    targetAccount = tr,
                    allAccounts = listOf(tr),
                    categories = emptyList(),
                    rules = emptyList(),
                    existingTransactions = repo.getAllTransactionsOnce(),
                    existingHashes = repo.getAllExternalHashes()
                )
            }
            val committer = ImportCommitter(repo)
            val first = committer.commit(parse().items, rememberCategoriesAsRules = false)
            assertEquals(1, first.importedCount)

            val stored = repo.getAllTransactionsOnce()
            assertEquals(2, stored.size)
            val bakery = stored.single { it.amountCents == 1_450L }
            assertEquals("Date of the push (purchase) stays", 20261204, bakery.dateKey)
            assertFalse(bakery.externalHash!!.startsWith("tr_notif_"))
            assertTrue(bakery.rawPurpose.contains("Sonnenbaeck Backmanufaktur"))

            val second = parse()
            assertTrue(second.items.all { it.isDuplicate })
            assertTrue(second.items.all { it.upgradesLiveTxId == null })
            assertEquals(0, committer.commit(second.items, rememberCategoriesAsRules = false).importedCount)
            assertEquals(2, repo.getAllTransactionsOnce().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun `two equal amounts are matched to the push of the right day`() {
        val first = livePush(1, 20261203, 480, "BackWerk")
        val second = livePush(2, 20261204, 480, "BackWerk")
        val csv = listOf(
            trCsvHeader,
            trCardRow("2026-12-04", "08:00:00", "-4.800000", "BackWerk Musterstadt HBF 85", "tx-1"),
            trCardRow("2026-12-05", "08:00:00", "-4.800000", "BackWerk Musterstadt HBF 85", "tx-2")
        ).joinToString("\n")
        val result = CsvBankImporter.parseCsv(
            csvContent = csv,
            targetAccount = tr,
            allAccounts = listOf(tr),
            categories = emptyList(),
            rules = emptyList(),
            existingTransactions = listOf(first, second),
            existingHashes = emptySet()
        )
        assertEquals(listOf(first.id, second.id), result.items.sortedBy { it.dateKey }.map { it.upgradesLiveTxId })
    }

    @Test
    fun `a second push with the same amount is not swallowed by the first one`() {
        val first = livePush(1, 20261203, 195, "BackWerk")
        val item = com.example.bank.BankNotificationParser.toImportPreviewItem(
            parsed = com.example.bank.BankNotificationParser.parse(
                title = "BackWerk",
                text = "Du hast 1,95 € bei BackWerk ausgegeben",
                postTimeMillis = java.util.Calendar.getInstance().apply { set(2026, 11, 5, 9, 0, 0) }.timeInMillis
            )!!,
            targetAccount = tr,
            allAccounts = listOf(tr),
            categories = emptyList(),
            rules = emptyList(),
            existingTransactions = listOf(first),
            existingHashes = setOf(first.externalHash!!),
            fixedItems = emptyList()
        )
        assertFalse(item.isDuplicate)
    }

    @Test
    fun `stored push and csv duplicates are merged with the date of purchase`() {
        val bakery = livePush(1, 20261204, 1_450, "Sonnenbäck Die Backmanufaktur")
        val dhl = livePush(2, 20261205, 95, "DHL")
        val bakeryCsv = tx(10, tr, 20261205, 1_450, merchant = "Sonnenbaeck Backmanufaktur", purpose = "Sonnenbaeck Backmanufaktur · CARD_TRANSACTION")
        val dhlCsv = tx(11, tr, 20261206, 95, merchant = "Ab12cd34ef56", purpose = "DHL*AB12CD34EF56 · CARD_TRANSACTION")
        val zalando = tx(12, tr, 20261204, 1_299, merchant = "Zalando", purpose = "ZALANDO OUTLET · CARD_TRANSACTION")

        val merges = CsvLiveCaptureMatching.findStoredLiveCaptureDuplicates(listOf(bakery, dhl, bakeryCsv, dhlCsv, zalando))

        assertEquals(setOf(10L, 11L), merges.map { it.bankRow.id }.toSet())
        merges.forEach { merge ->
            assertEquals(merge.live.dateKey, merge.merged.dateKey)
            assertEquals(merge.bankRow.externalHash, merge.merged.externalHash)
        }
        // A booking that another one refers to is left alone
        assertTrue(CsvLiveCaptureMatching.findStoredLiveCaptureDuplicates(listOf(bakery, bakeryCsv), referencedIds = setOf(10L)).isEmpty())
    }

    // --- PayPal top-ups and payouts ---

    @Test
    fun `paypal top up and payout without text become transfers and stop counting twice`() {
        val topUpBank = tx(1, bank, 20261119, 1_000, type = TransactionType.TRANSFER, merchant = "PayPal",
            purpose = "PayPal Europe · 1054553154049/ADD TO BALANCE", transferAccountId = paypal.id)
        val topUpPaypal = tx(2, paypal, 20261118, 1_000, type = TransactionType.INCOME, merchant = "Buchung (ohne Händler)", purpose = "")
        val payoutPaypal = tx(3, paypal, 20261206, 2_504, merchant = "Buchung (ohne Händler)", purpose = "")
        val payoutBank = tx(4, bank, 20261207, 2_504, type = TransactionType.INCOME, merchant = "PayPal",
            purpose = "PAYPAL · INSTANT TRANSFER PAYPAL INSTANT TRANSFER")
        val friend = tx(5, paypal, 20261205, 2_100, type = TransactionType.INCOME, merchant = "Lena", purpose = "Lena")
        val all = listOf(topUpBank, topUpPaypal, payoutPaypal, payoutBank, friend)
        val accounts = listOf(bank, paypal)

        val before = AccountBalanceCalculations.computeAccountBalances(accounts, all, 20261210).associate { it.account.id to it.balanceCents }
        assertEquals("top-up counted twice before", 1_000 + 1_000 + 2_100 - 2_504L, before[paypal.id])

        val movements = PayPalTransferMatcher.findBankMovements(accounts, all)
        assertEquals(2, movements.size)
        val fixed = movements.flatMap { PayPalTransferMatcher.toTransfer(it) }.associateBy { it.id }
        val after = all.map { fixed[it.id] ?: it }

        val payoutSide = after.single { it.id == 3L }
        assertEquals(TransactionType.TRANSFER, payoutSide.type)
        assertEquals(bank.id, payoutSide.transferAccountId)
        assertTrue(after.single { it.id == 2L }.isTransferCounterpart)
        assertTrue(after.single { it.id == 4L }.isTransferCounterpart)

        val balances = AccountBalanceCalculations.computeAccountBalances(accounts, after, 20261210).associate { it.account.id to it.balanceCents }
        assertEquals(1_000 + 2_100 - 2_504L, balances[paypal.id])
        assertEquals(-1_000 + 2_504L, balances[bank.id])
        assertTrue("nothing left to match", PayPalTransferMatcher.findBankMovements(accounts, after).isEmpty())
    }

    @Test
    fun `paypal payout is a transfer before the bank side arrives and gets it attached later`() {
        val earlier = tx(1, paypal, 20261215, 5_756, type = TransactionType.TRANSFER,
            merchant = PayPalTransferMatcher.PAYOUT_NAME, purpose = "", transferAccountId = bank.id)
        val earlierBank = tx(2, bank, 20261216, 5_756, type = TransactionType.TRANSFER, merchant = "PayPal",
            purpose = "PAYPAL · INSTANT TRANSFER")
        val payout = tx(3, paypal, 20261218, 1_375, merchant = "Buchung (ohne Händler)", purpose = "")
        val accounts = listOf(bank, paypal)

        // Only the PayPal side is there: no expense without merchant, but a transfer to the usual bank
        val early = PayPalTransferMatcher.findEarlyPayouts(accounts, listOf(earlier, earlierBank, payout))
        assertEquals(listOf(3L), early.map { it.id })
        val booked = early.single()
        assertEquals(TransactionType.TRANSFER, booked.type)
        assertEquals(bank.id, booked.transferAccountId)
        assertEquals(PayPalTransferMatcher.PAYOUT_NAME, booked.merchantName)

        // The bank books it three days later, sometimes as a refund
        val arrival = tx(4, bank, 20261221, 1_375, type = TransactionType.REFUND, merchant = "PayPal",
            purpose = "PAYPAL · INSTANT TRANSFER PAYPAL INSTANT TRANSFER")
        val other = tx(5, bank, 20261221, 1_375, type = TransactionType.INCOME, merchant = "Lena", purpose = "Lena")
        val all = listOf(earlier, earlierBank, booked, arrival, other)
        val rec = OwnTransferMatcher.findPrebookedTransferReconciliations(accounts, all)
        assertEquals(listOf(4L), rec.toUpsert.map { it.id })
        val after = all.map { tx -> rec.toUpsert.firstOrNull { it.id == tx.id } ?: tx }
        assertTrue(after.single { it.id == 4L }.isTransferCounterpart)

        val balances = AccountBalanceCalculations.computeAccountBalances(accounts, after, 20261222).associate { it.account.id to it.balanceCents }
        assertEquals(-5_756 - 1_375L, balances[paypal.id])
        assertEquals(5_756 + 1_375 + 1_375L, balances[bank.id])
        assertTrue("nothing left", PayPalTransferMatcher.findEarlyPayouts(accounts, after).isEmpty())
        assertTrue(PayPalTransferMatcher.findBankMovements(accounts, after).isEmpty())
    }

    @Test
    fun `paypal payout waits when no earlier payout names the bank`() {
        val payout = tx(3, paypal, 20261218, 1_375, merchant = "Buchung (ohne Händler)", purpose = "")
        assertTrue(PayPalTransferMatcher.findEarlyPayouts(listOf(bank, paypal), listOf(payout)).isEmpty())
    }

    // --- Balance anchor ---

    @Test
    fun `anchored balance adds only bookings after it`() {
        val anchorMillis = 50_000L
        val account = tr.copy(
            initialBalanceCents = 999_999,
            balanceAnchorCents = 100_00,
            balanceAnchorDateKey = 20261206,
            balanceAnchorMillis = anchorMillis,
            balanceAnchorSource = BalanceAnchorSource.MANUAL
        )
        val old = tx(1, tr, 20261205, 5_00, createdAt = 1_000)
        val pushSameDayLater = tx(2, tr, 20261206, 3_00, createdAt = 60_000)
        val oldImportedLater = tx(3, tr, 20261101, 7_00, createdAt = 70_000)
        val incomingTransfer = tx(4, bank, 20261206, 20_00, type = TransactionType.TRANSFER, transferAccountId = tr.id, createdAt = 80_000)
        val incomingKnownBefore = tx(5, bank, 20261207, 11_00, type = TransactionType.TRANSFER, transferAccountId = tr.id, createdAt = 2_000)
        val all = listOf(old, pushSameDayLater, oldImportedLater, incomingTransfer, incomingKnownBefore)

        val balance = AccountBalanceCalculations.computeAccountBalances(listOf(account, bank), all, 20261210).first { it.account.id == tr.id }
        assertEquals(100_00 - 3_00 + 20_00L, balance.balanceCents)

        val since = AccountBalanceCalculations.bookingsSinceAnchor(tr.id, 20261206, anchorMillis, BalanceAnchorSource.MANUAL, all, 20261210)
        assertEquals(2, since.count)
        assertEquals(-3_00 + 20_00L, since.sumCents)
    }

    @Test
    fun `bank balance is the balance when it was read even with an old reference date or future booking dates`() {
        val account = bank.copy(
            balanceAnchorCents = 707_21,
            balanceAnchorDateKey = 20261201,
            balanceAnchorMillis = 100_000L,
            balanceAnchorSource = BalanceAnchorSource.BANK_SYNC
        )
        // Booked by the bank on 05.12. with the date 07.12. – already part of the balance
        val bookedWithFutureDate = tx(1, bank, 20261207, 25_12, type = TransactionType.TRANSFER, transferAccountId = paypal.id, createdAt = 90_000)
        val beforeRead = tx(2, bank, 20261203, 10_00, createdAt = 95_000)
        val afterRead = tx(3, bank, 20261206, 4_00, createdAt = 110_000)
        val balance = AccountBalanceCalculations.computeAccountBalances(
            listOf(account, paypal), listOf(bookedWithFutureDate, beforeRead, afterRead), 20261206
        ).single { it.account.id == bank.id }
        assertEquals(707_21L - 4_00L, balance.balanceCents)
    }

    @Test
    fun `statement balance counts pushes dated after the last row even if stored before the import`() {
        val account = paypal.copy(
            balanceAnchorCents = 0,
            balanceAnchorDateKey = 20261205,
            balanceAnchorMillis = 100_000L,
            balanceAnchorSource = BalanceAnchorSource.CSV
        )
        val inStatement = tx(1, paypal, 20261205, 4_00, createdAt = 90_000)
        val afterStatement = tx(2, paypal, 20261206, 2_50, createdAt = 95_000)
        val balance = AccountBalanceCalculations.computeAccountBalances(listOf(account), listOf(inStatement, afterStatement), 20261210).single()
        assertEquals(-2_50L, balance.balanceCents)
    }

    @Test
    fun `csv balance column gives the balance after the latest row in either sort order`() {
        val ascending = """
            Datum;Uhrzeit;Name;Typ;Status;Währung;Brutto;Guthaben;Transaktionscode
            03.12.2026;10:00:00;Shop;Zahlung;Abgeschlossen;EUR;-25,12;0,00;T1
            05.12.2026;09:00:00;Lena;Zahlung;Abgeschlossen;EUR;21,00;21,00;T2
            05.12.2026;18:00:00;Paul;Zahlung;Abgeschlossen;EUR;4,04;25,04;T3
            05.12.2026;18:00:00;Shop US;Zahlung;Abgeschlossen;USD;-3,00;-3,00;T4
        """.trimIndent()
        val parsed = CsvBankImporter.parseCsv(ascending, paypal, listOf(paypal), emptyList(), emptyList(), emptyList(), emptySet())
        assertEquals(2_504L, parsed.statementBalance?.cents)
        assertEquals(20261205, parsed.statementBalance?.dateKey)

        val descending = ascending.lines().let { listOf(it.first()) + it.drop(1).reversed() }.joinToString("\n")
        val parsedDesc = CsvBankImporter.parseCsv(descending, paypal, listOf(paypal), emptyList(), emptyList(), emptyList(), emptySet())
        assertEquals(2_504L, parsedDesc.statementBalance?.cents)

        val noBalance = "Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag;Währung\n05.12.2026;05.12.2026;Lastschrift;REWE;-3,10;EUR"
        assertNull(CsvBankImporter.parseCsv(noBalance, bank, listOf(bank), emptyList(), emptyList(), emptyList(), emptySet()).statementBalance)
    }

    // --- Storage ---

    @Test
    fun `balance anchor survives a backup roundtrip`() {
        val anchored = tr.copy(balanceAnchorCents = -1_234, balanceAnchorDateKey = 20261206, balanceAnchorMillis = 42L, balanceAnchorSource = BalanceAnchorSource.BANK_SYNC)
        val payload = FullBackupPayload(
            accounts = listOf(anchored, bank),
            categories = emptyList(), budgets = emptyList(), allocations = emptyList(), fixedItems = emptyList(),
            transactions = emptyList(), rules = emptyList(), monthlySavings = emptyList(), savingsGoals = emptyList(),
            insuranceChecks = emptyList(), lifeProfile = null
        )
        val restored = BackupSerializer.parseFullJson(BackupSerializer.exportFullJson(payload)).accounts
        assertEquals(anchored, restored.single { it.id == tr.id })
        assertNull(restored.single { it.id == bank.id }.balanceAnchorCents)
    }

    @Test
    fun `migration 12 to 13 keeps accounts and adds an empty balance anchor`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "migration-12-13.db"
        context.deleteDatabase(name)
        val schema = JSONObject(File("schemas/com.example.data.db.AppDatabase/12.json").readText()).getJSONObject("database")
        FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(12) {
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
                            "INSERT INTO accounts (id, name, accountType, initialBalanceCents, iconKey, colorHex, sortOrder) " +
                                "VALUES (1, 'Girokonto', 'CHECKING', -118397, 'account_balance', '#00A89D', 0)"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        ).use { it.writableDatabase }

        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            val account = runBlocking { db.dao().getAccountsOnce() }.single()
            assertEquals(-118_397L, account.initialBalanceCents)
            assertNull(account.balanceAnchorCents)
            assertEquals("", account.balanceAnchorSource)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun `typed balance in the account dialog formula stays independent of later imports`() {
        val account = bank.copy(balanceAnchorCents = 500_00, balanceAnchorDateKey = 20261206, balanceAnchorMillis = 10_000L, balanceAnchorSource = BalanceAnchorSource.MANUAL)
        val backfilled = tx(1, bank, 20260115, 80_00, createdAt = 20_000L)
        val balance = AccountBalanceCalculations.computeAccountBalances(listOf(account), listOf(backfilled), 20261210).single()
        assertEquals(500_00L, balance.balanceCents)
        assertNotNull(account.balanceAnchorCents)
    }
}
