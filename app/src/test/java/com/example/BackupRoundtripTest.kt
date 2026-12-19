package com.example

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.TariffAlertEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.BackupSerializer
import com.example.domain.DateUtils
import com.example.domain.FullBackupPayload
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** org.json needs the Android runtime -> Robolectric. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BackupRoundtripTest {

    private val account = AccountEntity(id = 1, name = "Girokonto")
    private val fixed = FixedItemEntity(id = 5L, title = "Miete", amountCents = 90_000L, startYearMonth = "2026-02")
    private val tx = TransactionEntity(
        id = 9L, merchantName = "Vermieter", amountCents = 90_000L, type = TransactionType.EXPENSE,
        yearMonth = "2025-11", dayOfMonth = 1, dateKey = 20251101, accountId = 1L, fixedItemId = 5L
    )
    private val alert = TariffAlertEntity(
        id = 3L, fixedItemId = 5L, title = "Günstigerer Tarif: Miete", summary = "…",
        estimatedMonthlySavingsCents = 1_500L, createdAt = 1_700_000_000_000L
    )

    private fun payload() = FullBackupPayload(
        accounts = listOf(account), categories = emptyList(), budgets = emptyList(), allocations = emptyList(),
        fixedItems = listOf(fixed), transactions = listOf(tx), rules = emptyList(), monthlySavings = emptyList(),
        savingsGoals = emptyList(), insuranceChecks = emptyList(), lifeProfile = null, tariffAlerts = listOf(alert)
    )

    @Test
    fun `tariff alerts and fixed item start month survive a backup roundtrip`() {
        val restored = BackupSerializer.parseFullJson(BackupSerializer.exportFullJson(payload()))
        assertEquals(listOf(alert), restored.tariffAlerts)
        assertEquals("2026-02", restored.fixedItems.single().startYearMonth)
    }

    @Test
    fun `month settings and planner scenarios survive a backup roundtrip and are empty in older backups`() {
        val settings = listOf(com.example.data.model.MonthSettingEntity("2026-12", carryDeficit = false))
        val scenarios = listOf(
            com.example.data.model.PlannerScenarioEntity(id = 3, name = "Umzug", itemsJson = "[]", horizonMonths = 24, updatedAt = 5L)
        )
        val json = BackupSerializer.exportFullJson(payload().copy(monthSettings = settings, plannerScenarios = scenarios))
        val restored = BackupSerializer.parseFullJson(json)
        assertEquals(settings, restored.monthSettings)
        assertEquals(scenarios, restored.plannerScenarios)

        val old = JSONObject(json).apply { remove("monthSettings"); remove("plannerScenarios") }
        val restoredOld = BackupSerializer.parseFullJson(old.toString())
        assertEquals(0, restoredOld.monthSettings.size + restoredOld.plannerScenarios.size)
    }

    @Test
    fun `older backups without start month derive it from the earliest linked booking`() {
        val json = JSONObject(BackupSerializer.exportFullJson(payload()))
        json.getJSONArray("fixedItems").getJSONObject(0).remove("startYearMonth")
        json.remove("tariffAlerts")
        val restored = BackupSerializer.parseFullJson(json.toString())
        assertEquals("2025-11", restored.fixedItems.single().startYearMonth)
        assertEquals(emptyList<TariffAlertEntity>(), restored.tariffAlerts)

        // Without any linked booking the current month is used
        json.put("transactions", org.json.JSONArray())
        val restoredNoTx = BackupSerializer.parseFullJson(json.toString())
        assertEquals(DateUtils.currentYearMonth(), restoredNoTx.fixedItems.single().startYearMonth)
    }

    @Test
    fun `csv export starts with utf8 bom and preserves german headers`() {
        val csv = BackupSerializer.exportTransactionsCsv(
            transactions = listOf(tx),
            accounts = listOf(account),
            categories = emptyList()
        )
        assertEquals('\uFEFF', csv.first())
        val lines = csv.removePrefix("\uFEFF").lines()
        assertEquals("Datum;Händler;Betrag_EUR;Typ;Konto;Kategorie;Verteilung;Originaltext", lines[0])
        assertEquals("01.11.2025;Vermieter;-900,00;EXPENSE;Girokonto;;SINGLE_MONTH;", lines[1])
    }

    @Test
    fun `legacy backups drop internal transfer bookings and rules while keeping regular data`() {
        val json = JSONObject(BackupSerializer.exportFullJson(payload()))
        json.getJSONArray("transactions").put(
            JSONObject().apply {
                put("id", 99L)
                put("merchantName", "Umbuchung")
                put("rawPurpose", "Umbuchung")
                put("amountCents", 20_000L)
                put("type", "INTERNAL_TRANSFER")
                put("yearMonth", "2025-11")
                put("dayOfMonth", 2)
                put("dateKey", 20251102)
                put("accountId", 1L)
                put("counterAccountId", 2L)
            }
        )
        json.put(
            "rules",
            org.json.JSONArray().apply {
                put(
                    JSONObject().apply {
                        put("id", 1L)
                        put("pattern", "PayPal")
                        put("displayNameOverride", "PayPal")
                        put("categoryId", 0L)
                        put("isInternalTransferRule", true)
                    }
                )
                put(
                    JSONObject().apply {
                        put("id", 2L)
                        put("pattern", "REWE")
                        put("displayNameOverride", "REWE")
                        put("categoryId", 10L)
                        put("isInternalTransferRule", false)
                    }
                )
            }
        )

        val restored = BackupSerializer.parseFullJson(json.toString())
        assertEquals(1, restored.transactions.size)
        assertEquals("Vermieter", restored.transactions.single().merchantName)
        assertEquals(1, restored.rules.size)
        assertEquals("REWE", restored.rules.single().pattern)
    }

    @Test
    fun `migration 5 to 6 drops aktivtausch columns rows and rules cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(null) // in-memory SQLite DB
                .callback(object : SupportSQLiteOpenHelper.Callback(5) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `transactions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `merchantName` TEXT NOT NULL, `rawPurpose` TEXT NOT NULL, `amountCents` INTEGER NOT NULL, `type` TEXT NOT NULL, `yearMonth` TEXT NOT NULL, `dayOfMonth` INTEGER NOT NULL, `dateKey` INTEGER NOT NULL, `accountId` INTEGER NOT NULL, `counterAccountId` INTEGER, `categoryId` INTEGER, `fixedItemId` INTEGER, `allocationMode` TEXT NOT NULL, `spreadStartYearMonth` TEXT NOT NULL, `spreadMonthsCount` INTEGER NOT NULL, `incomeAllocationScope` TEXT NOT NULL, `externalHash` TEXT, `linkedRefundTxId` INTEGER, `refundTargetYearMonth` TEXT, `isAutoGeneratedFixed` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `merchant_rules` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `pattern` TEXT NOT NULL, `displayNameOverride` TEXT NOT NULL, `categoryId` INTEGER NOT NULL, `isInternalTransferRule` INTEGER NOT NULL, `linkedFixedItemId` INTEGER, `createdAt` INTEGER NOT NULL)"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )

        helper.use {
            val db = it.writableDatabase
            db.execSQL(
                "INSERT INTO transactions (id, merchantName, rawPurpose, amountCents, type, yearMonth, dayOfMonth, dateKey, accountId, counterAccountId, categoryId, fixedItemId, allocationMode, spreadStartYearMonth, spreadMonthsCount, incomeAllocationScope, externalHash, linkedRefundTxId, refundTargetYearMonth, isAutoGeneratedFixed, createdAt) VALUES " +
                    "(1, 'REWE', 'REWE', 2500, 'EXPENSE', '2026-03', 10, 20260310, 1, NULL, 10, NULL, 'SINGLE_MONTH', '', 1, 'MONTHLY', 'h1', NULL, NULL, 0, 1000)," +
                    "(2, 'Umbuchung', 'Umbuchung', 5000, 'INTERNAL_TRANSFER', '2026-03', 11, 20260311, 1, 2, NULL, NULL, 'SINGLE_MONTH', '', 1, 'MONTHLY', 'h2', NULL, NULL, 0, 1001)," +
                    "(3, 'Amazon', 'Refund', 1000, 'REFUND', '2026-03', 12, 20260312, 1, NULL, 10, NULL, 'SINGLE_MONTH', '', 1, 'MONTHLY', 'h3', 2, NULL, 0, 1002)"
            )
            db.execSQL(
                "INSERT INTO merchant_rules (id, pattern, displayNameOverride, categoryId, isInternalTransferRule, linkedFixedItemId, createdAt) VALUES " +
                    "(1, 'REWE', 'REWE', 10, 0, NULL, 1000)," +
                    "(2, 'PayPal', 'PayPal', 0, 1, NULL, 1001)"
            )

            AppDatabase.MIGRATION_5_6.migrate(db)

            val txCols = mutableListOf<String>()
            db.query("PRAGMA table_info(transactions)").use { c ->
                while (c.moveToNext()) txCols.add(c.getString(1))
            }
            assertFalse("counterAccountId" in txCols)

            val remainingTx = mutableListOf<Pair<Long, Long?>>()
            db.query("SELECT id, linkedRefundTxId FROM transactions ORDER BY id").use { c ->
                while (c.moveToNext()) {
                    remainingTx.add(c.getLong(0) to if (c.isNull(1)) null else c.getLong(1))
                }
            }
            // Row 2 (INTERNAL_TRANSFER) deleted; Row 3's dangling linkedRefundTxId cleared to NULL
            assertEquals(listOf(1L to null, 3L to null), remainingTx)

            val ruleCols = mutableListOf<String>()
            db.query("PRAGMA table_info(merchant_rules)").use { c ->
                while (c.moveToNext()) ruleCols.add(c.getString(1))
            }
            assertFalse("isInternalTransferRule" in ruleCols)

            val remainingRules = mutableListOf<String>()
            db.query("SELECT pattern FROM merchant_rules ORDER BY id").use { c ->
                while (c.moveToNext()) remainingRules.add(c.getString(0))
            }
            assertEquals(listOf("REWE"), remainingRules)
            assertTrue(remainingRules.single() == "REWE")
        }
    }

    @Test
    fun `hidden flag survives json backup roundtrip while csv export omits hidden transactions`() {
        val hiddenTx = tx.copy(id = 10L, merchantName = "Versteckte Buchung", isHidden = true)
        val combinedPayload = payload().copy(transactions = listOf(tx, hiddenTx))

        val json = BackupSerializer.exportFullJson(combinedPayload)
        val restored = BackupSerializer.parseFullJson(json)
        assertEquals(2, restored.transactions.size)
        assertFalse(restored.transactions.first { it.id == 9L }.isHidden)
        assertTrue(restored.transactions.first { it.id == 10L }.isHidden)

        // Backwards compatibility: older JSON without "isHidden" defaults to false
        val legacyJson = JSONObject(json)
        legacyJson.getJSONArray("transactions").getJSONObject(1).remove("isHidden")
        val restoredLegacy = BackupSerializer.parseFullJson(legacyJson.toString())
        assertFalse(restoredLegacy.transactions.first { it.id == 10L }.isHidden)

        // CSV export skips hidden bookings
        val csv = BackupSerializer.exportTransactionsCsv(
            transactions = listOf(tx, hiddenTx),
            accounts = listOf(account),
            categories = emptyList()
        )
        val lines = csv.removePrefix("\uFEFF").lines().filter { it.isNotBlank() }
        assertEquals(2, lines.size)
        assertTrue(lines[1].contains("Vermieter"))
        assertFalse(csv.contains("Versteckte Buchung"))
    }

    @Test
    fun `migration 6 to 7 adds isHidden column defaulting to 0`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(null)
                .callback(object : SupportSQLiteOpenHelper.Callback(6) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `transactions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `merchantName` TEXT NOT NULL, `rawPurpose` TEXT NOT NULL, `amountCents` INTEGER NOT NULL, `type` TEXT NOT NULL, `yearMonth` TEXT NOT NULL, `dayOfMonth` INTEGER NOT NULL, `dateKey` INTEGER NOT NULL, `accountId` INTEGER NOT NULL, `categoryId` INTEGER, `fixedItemId` INTEGER, `allocationMode` TEXT NOT NULL, `spreadStartYearMonth` TEXT NOT NULL, `spreadMonthsCount` INTEGER NOT NULL, `incomeAllocationScope` TEXT NOT NULL, `externalHash` TEXT, `linkedRefundTxId` INTEGER, `refundTargetYearMonth` TEXT, `isAutoGeneratedFixed` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )

        helper.use {
            val db = it.writableDatabase
            db.execSQL(
                "INSERT INTO transactions (id, merchantName, rawPurpose, amountCents, type, yearMonth, dayOfMonth, dateKey, accountId, categoryId, fixedItemId, allocationMode, spreadStartYearMonth, spreadMonthsCount, incomeAllocationScope, externalHash, linkedRefundTxId, refundTargetYearMonth, isAutoGeneratedFixed, createdAt) VALUES " +
                    "(1, 'REWE', 'REWE', 2500, 'EXPENSE', '2026-03', 10, 20260310, 1, 10, NULL, 'SINGLE_MONTH', '', 1, 'MONTHLY', 'h1', NULL, NULL, 0, 1000)"
            )

            AppDatabase.MIGRATION_6_7.migrate(db)

            val cols = mutableListOf<String>()
            db.query("PRAGMA table_info(transactions)").use { c ->
                while (c.moveToNext()) cols.add(c.getString(1))
            }
            assertTrue("isHidden" in cols)

            db.query("SELECT isHidden FROM transactions WHERE id = 1").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(0, c.getInt(0))
            }
        }
    }

    @Test
    fun `isCategoryManual flag survives json backup roundtrip with backwards-compatible default`() {
        val manualTx = tx.copy(id = 11L, merchantName = "Amazon Geschenk", isCategoryManual = true)
        val combinedPayload = payload().copy(transactions = listOf(tx, manualTx))

        val json = BackupSerializer.exportFullJson(combinedPayload)
        val restored = BackupSerializer.parseFullJson(json)
        assertFalse(restored.transactions.first { it.id == 9L }.isCategoryManual)
        assertTrue(restored.transactions.first { it.id == 11L }.isCategoryManual)

        val legacyJson = JSONObject(json)
        legacyJson.getJSONArray("transactions").getJSONObject(1).remove("isCategoryManual")
        val restoredLegacy = BackupSerializer.parseFullJson(legacyJson.toString())
        assertFalse(restoredLegacy.transactions.first { it.id == 11L }.isCategoryManual)
    }

    @Test
    fun `migration 7 to 8 adds isCategoryManual column defaulting to 0`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(null)
                .callback(object : SupportSQLiteOpenHelper.Callback(7) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `transactions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `merchantName` TEXT NOT NULL, `rawPurpose` TEXT NOT NULL, `amountCents` INTEGER NOT NULL, `type` TEXT NOT NULL, `yearMonth` TEXT NOT NULL, `dayOfMonth` INTEGER NOT NULL, `dateKey` INTEGER NOT NULL, `accountId` INTEGER NOT NULL, `categoryId` INTEGER, `fixedItemId` INTEGER, `allocationMode` TEXT NOT NULL, `spreadStartYearMonth` TEXT NOT NULL, `spreadMonthsCount` INTEGER NOT NULL, `incomeAllocationScope` TEXT NOT NULL, `externalHash` TEXT, `linkedRefundTxId` INTEGER, `refundTargetYearMonth` TEXT, `isAutoGeneratedFixed` INTEGER NOT NULL, `isHidden` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )

        helper.use {
            val db = it.writableDatabase
            db.execSQL(
                "INSERT INTO transactions (id, merchantName, rawPurpose, amountCents, type, yearMonth, dayOfMonth, dateKey, accountId, categoryId, fixedItemId, allocationMode, spreadStartYearMonth, spreadMonthsCount, incomeAllocationScope, externalHash, linkedRefundTxId, refundTargetYearMonth, isAutoGeneratedFixed, isHidden, createdAt) VALUES " +
                    "(1, 'REWE', 'REWE', 2500, 'EXPENSE', '2026-03', 10, 20260310, 1, 10, NULL, 'SINGLE_MONTH', '', 1, 'MONTHLY', 'h1', NULL, NULL, 0, 0, 1000)"
            )

            AppDatabase.MIGRATION_7_8.migrate(db)

            val cols = mutableListOf<String>()
            db.query("PRAGMA table_info(transactions)").use { c ->
                while (c.moveToNext()) cols.add(c.getString(1))
            }
            assertTrue("isCategoryManual" in cols)

            db.query("SELECT isCategoryManual FROM transactions WHERE id = 1").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(0, c.getInt(0))
            }
        }
    }

    @Test
    fun `savingsGoalId survives json backup roundtrip with backwards-compatible default`() {
        val goalIncome = tx.copy(
            id = 12L,
            merchantName = "Bonus",
            type = TransactionType.INCOME,
            fixedItemId = null,
            savingsGoalId = 7L
        )
        val combinedPayload = payload().copy(transactions = listOf(tx, goalIncome))

        val json = BackupSerializer.exportFullJson(combinedPayload)
        val restored = BackupSerializer.parseFullJson(json)
        assertNull(restored.transactions.first { it.id == 9L }.savingsGoalId)
        assertEquals(7L, restored.transactions.first { it.id == 12L }.savingsGoalId)

        val legacyJson = JSONObject(json)
        legacyJson.getJSONArray("transactions").getJSONObject(1).remove("savingsGoalId")
        val restoredLegacy = BackupSerializer.parseFullJson(legacyJson.toString())
        assertNull(restoredLegacy.transactions.first { it.id == 12L }.savingsGoalId)
    }

    @Test
    fun `migration 10 to 11 adds savingsGoalId column defaulting to null`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(null)
                .callback(object : SupportSQLiteOpenHelper.Callback(10) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `transactions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `merchantName` TEXT NOT NULL, `rawPurpose` TEXT NOT NULL, `amountCents` INTEGER NOT NULL, `type` TEXT NOT NULL, `yearMonth` TEXT NOT NULL, `dayOfMonth` INTEGER NOT NULL, `dateKey` INTEGER NOT NULL, `accountId` INTEGER NOT NULL, `categoryId` INTEGER, `fixedItemId` INTEGER, `allocationMode` TEXT NOT NULL, `spreadStartYearMonth` TEXT NOT NULL, `spreadMonthsCount` INTEGER NOT NULL, `incomeAllocationScope` TEXT NOT NULL, `externalHash` TEXT, `linkedRefundTxId` INTEGER, `refundTargetYearMonth` TEXT, `isAutoGeneratedFixed` INTEGER NOT NULL, `isHidden` INTEGER NOT NULL, `isCategoryManual` INTEGER NOT NULL, `transferAccountId` INTEGER, `isTransferReviewed` INTEGER NOT NULL DEFAULT 0, `createdAt` INTEGER NOT NULL)"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )

        helper.use {
            val db = it.writableDatabase
            db.execSQL(
                "INSERT INTO transactions (id, merchantName, rawPurpose, amountCents, type, yearMonth, dayOfMonth, dateKey, accountId, categoryId, fixedItemId, allocationMode, spreadStartYearMonth, spreadMonthsCount, incomeAllocationScope, externalHash, linkedRefundTxId, refundTargetYearMonth, isAutoGeneratedFixed, isHidden, isCategoryManual, transferAccountId, isTransferReviewed, createdAt) VALUES " +
                    "(1, 'Bonus', 'Bonus', 25000, 'INCOME', '2026-03', 10, 20260310, 1, 10, NULL, 'SINGLE_MONTH', '', 1, 'MONTHLY', 'h1', NULL, NULL, 0, 0, 0, NULL, 0, 1000)"
            )

            AppDatabase.MIGRATION_10_11.migrate(db)

            val cols = mutableListOf<String>()
            db.query("PRAGMA table_info(transactions)").use { c ->
                while (c.moveToNext()) cols.add(c.getString(1))
            }
            assertTrue("savingsGoalId" in cols)

            db.query("SELECT savingsGoalId FROM transactions WHERE id = 1").use { c ->
                assertTrue(c.moveToFirst())
                assertTrue(c.isNull(0))
            }
        }
    }
}
