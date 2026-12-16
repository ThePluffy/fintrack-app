package com.example

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.BillingInterval
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.AccountBalanceCalculations
import com.example.domain.BackupSerializer
import com.example.domain.BudgetCalculations
import com.example.domain.ContractDeadlines
import com.example.domain.FullBackupPayload
import com.example.domain.IouMatcher
import com.example.domain.MonthlyTotalCalculations
import com.example.domain.OverviewCalculations
import com.example.ui.screens.displayedMonthlyAmountCents
import com.example.ui.screens.spreadLabel
import com.example.viewmodel.FinanzKompassViewModel
import kotlinx.coroutines.delay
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class IouAndDeadlinesTest {

    @Test
    fun `multi-person iou reduces own budget immediately while keeping real bank balance and neutralizes repayment`() {
        val giro = AccountEntity(id = 1L, name = "Girokonto", initialBalanceCents = 100_000L)
        val gastroCat = CategoryEntity(id = 5L, name = "Freizeit", isIncome = false)
        val gastroBudget = BudgetEntity(id = 1L, name = "Freizeit", categoryId = gastroCat.id, limitCents = 20_000L)

        // Paid 30,00 € for dinner with Max (10 €) and Lisa (10 €) -> own share is 10,00 €
        val dinnerTx = TransactionEntity(
            id = 10L,
            merchantName = "Pizzeria",
            amountCents = 3_000L,
            type = TransactionType.EXPENSE,
            yearMonth = "2026-11",
            dayOfMonth = 10,
            dateKey = 20261110,
            accountId = giro.id,
            categoryId = gastroCat.id
        )
        val maxShare = IouShareEntity(
            id = 1L,
            expenseTransactionId = dinnerTx.id,
            personName = "Max Mustermann",
            amountCents = 1_000L,
            isSettled = false
        )
        val lisaShare = IouShareEntity(
            id = 2L,
            expenseTransactionId = dinnerTx.id,
            personName = "Lisa",
            amountCents = 1_000L,
            isSettled = false
        )

        // 1. Bank balance drops by full 30 € (to 970 €), but budget & overview count only own 10 €!
        val balancesBeforeRepay = AccountBalanceCalculations.computeAccountBalances(
            accounts = listOf(giro),
            transactions = listOf(dinnerTx),
            todayKey = 20261115
        )
        assertEquals(97_000L, balancesBeforeRepay.single().balanceCents)

        val progress = BudgetCalculations.computeBudgetProgressList(
            budgets = listOf(gastroBudget),
            categories = listOf(gastroCat),
            transactions = listOf(dinnerTx),
            allocations = emptyList(),
            selectedYearMonth = "2026-11",
            iouShares = listOf(maxShare, lisaShare)
        ).single()
        assertEquals(1_000L, progress.spentCents)

        // 2. Max sends 10,00 € back via bank transfer -> IouMatcher suggests pairing it!
        val maxRepaymentTx = TransactionEntity(
            id = 11L,
            merchantName = "Max Mustermann",
            rawPurpose = "Pizza gestern",
            amountCents = 1_000L,
            type = TransactionType.INCOME,
            yearMonth = "2026-11",
            dayOfMonth = 12,
            dateKey = 20261112,
            accountId = giro.id
        )
        val openItems = IouMatcher.buildOpenIouItems(
            iouShares = listOf(maxShare, lisaShare),
            transactions = listOf(dinnerTx, maxRepaymentTx)
        )
        assertEquals(2, openItems.size)
        val maxOpenItem = openItems.first { it.share.id == maxShare.id }
        assertNotNull(maxOpenItem.suggestedRepaymentTx)
        assertEquals(maxRepaymentTx.id, maxOpenItem.suggestedRepaymentTx!!.id)

        // 3. Once linked, bank balance rises by +10 € (to 980 €), while monthly income remains 0 €!
        val settledMaxShare = maxShare.copy(isSettled = true, settledByTransactionId = maxRepaymentTx.id)
        val balancesAfterRepay = AccountBalanceCalculations.computeAccountBalances(
            accounts = listOf(giro),
            transactions = listOf(dinnerTx, maxRepaymentTx),
            todayKey = 20261115
        )
        assertEquals(98_000L, balancesAfterRepay.single().balanceCents)
        assertEquals(
            0L,
            MonthlyTotalCalculations.computeMonthlyIncomeCents(
                yearMonth = "2026-11",
                fixedItems = emptyList(),
                transactions = listOf(dinnerTx, maxRepaymentTx),
                iouShares = listOf(settledMaxShare, lisaShare)
            )
        )
    }

    @Test
    fun `contract deadline warnings trigger at 14 and 3 days skip cancelled contracts and extend to next cycle`() {
        val dslContract = FixedItemEntity(
            id = 4L,
            title = "DSL Glasfaser",
            type = FixedItemType.EXPENSE,
            amountCents = 3_999L,
            interval = BillingInterval.MONTHLY,
            isContract = true,
            cancellationNoticeDays = 30,
            contractEndDate = "31.12.2026", // Last cancellation day = 01.12.2026
            isCancelled = false
        )

        // 20 days before deadline -> no warning yet for 14-day window
        assertTrue(ContractDeadlines.computeActiveWarnings(listOf(dslContract), todayDateKey = 20261110, leadDays = 14).isEmpty())

        // 11 days before deadline -> active non-urgent warning
        val warn11 = ContractDeadlines.computeActiveWarnings(listOf(dslContract), todayDateKey = 20261120, leadDays = 14)
        assertEquals(1, warn11.size)
        assertEquals(11, warn11.single().daysUntilDeadline)
        assertFalse(warn11.single().isUrgent)

        // 2 days before deadline -> urgent warning!
        val warn2 = ContractDeadlines.computeActiveWarnings(listOf(dslContract), todayDateKey = 20261129, leadDays = 14)
        assertEquals(1, warn2.size)
        assertTrue(warn2.single().isUrgent)

        // Marked as cancelled -> warning disappears immediately
        assertTrue(
            ContractDeadlines.computeActiveWarnings(
                listOf(dslContract.copy(isCancelled = true)),
                todayDateKey = 20261129,
                leadDays = 14
            ).isEmpty()
        )

        // Extend to next cycle -> 31.12.2027
        val nextEnd = ContractDeadlines.advanceContractEndDate(dslContract, todayDateKey = 20261129)
        assertEquals("31.12.2027", nextEnd)
    }

    @Test
    fun `daily available budget divides by remaining days including today and handles last day of month safely`() {
        val salary = FixedItemEntity(id = 1L, title = "Gehalt", type = FixedItemType.INCOME, amountCents = 300_000L)

        // 21.11.2026: 9 days after today -> 10 days including today -> 3.000 € / 10 = 300 €/day
        val midMonth = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth = "2026-11",
            financialMonthStartDay = 1,
            fixedItems = listOf(salary),
            budgets = emptyList(),
            categories = emptyList(),
            transactions = emptyList(),
            allocations = emptyList(),
            todayDateKey = 20261121
        )
        assertEquals(9, midMonth.remainingDays)
        assertEquals(30_000L, midMonth.dailyAvailableCents)

        // 30.11.2026 (last day of month): remainingDays == 0 -> full availableCents for today, no division by zero
        val lastDay = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth = "2026-11",
            financialMonthStartDay = 1,
            fixedItems = listOf(salary),
            budgets = emptyList(),
            categories = emptyList(),
            transactions = emptyList(),
            allocations = emptyList(),
            todayDateKey = 20261130
        )
        assertEquals(0, lastDay.remainingDays)
        assertEquals(300_000L, lastDay.dailyAvailableCents)
    }

    @Test
    fun `displayedMonthlyAmountCents shows monthly share for annual fixed bookings and multi-month spreads`() {
        val carIns = FixedItemEntity(
            id = 7L,
            title = "Kfz-Versicherung",
            type = FixedItemType.EXPENSE,
            amountCents = 60_000L,
            interval = BillingInterval.ANNUAL
        )
        val realAnnualBooking = TransactionEntity(
            id = 1L,
            merchantName = "HUK-Coburg",
            amountCents = 60_000L,
            type = TransactionType.EXPENSE,
            yearMonth = "2026-01",
            dayOfMonth = 5,
            dateKey = 20260105,
            accountId = 1L,
            fixedItemId = carIns.id,
            allocationMode = ExpenseAllocationMode.SINGLE_MONTH
        )
        val spreadExpense = TransactionEntity(
            id = 2L,
            merchantName = "Jahresticket",
            amountCents = 12_000L,
            type = TransactionType.EXPENSE,
            yearMonth = "2026-03",
            dayOfMonth = 1,
            dateKey = 20260301,
            accountId = 1L,
            allocationMode = ExpenseAllocationMode.ANNUAL_SPREAD,
            spreadStartYearMonth = "2026-03",
            spreadMonthsCount = 12
        )

        val fixedMap = mapOf(carIns.id to carIns)
        assertEquals(5_000L, displayedMonthlyAmountCents(realAnnualBooking, "2026-01", fixedMap))
        assertEquals(1_000L, displayedMonthlyAmountCents(spreadExpense, "2026-05", fixedMap))
    }

    @Test
    fun `spreadLabel tells the full amount and months whenever only a monthly share is shown`() {
        val quarterly = FixedItemEntity(id = 7L, title = "GEZ", amountCents = 5_508L, interval = BillingInterval.QUARTERLY)
        val single = TransactionEntity(
            id = 1L, merchantName = "M", amountCents = 60_000L, yearMonth = "2026-03", dateKey = 20260301, accountId = 1L
        )
        val fixedMap = mapOf(quarterly.id to quarterly)

        assertEquals(
            "Aufs Jahr umgelegt: 600,00 € gesamt · Jan 2026 – Dez 2026",
            spreadLabel(single.copy(allocationMode = ExpenseAllocationMode.ANNUAL_SPREAD, spreadStartYearMonth = "2026-01"), fixedMap)
                ?.replace('\u00a0', ' ')
        )
        assertTrue(
            spreadLabel(single.copy(allocationMode = ExpenseAllocationMode.CUSTOM_RANGE, spreadMonthsCount = 6), fixedMap)!!
                .startsWith("Auf 6 Monate verteilt")
        )
        assertEquals(
            "Aufs Jahr umgelegt · Jan 2026 – Dez 2026",
            spreadLabel(
                single.copy(allocationMode = ExpenseAllocationMode.ANNUAL_SPREAD, spreadStartYearMonth = "2026-01"),
                fixedMap,
                withTotal = false
            )
        )
        assertTrue(spreadLabel(single.copy(fixedItemId = 7L), fixedMap)!!.startsWith("Auf 3 Monate verteilt"))
        assertNull(spreadLabel(single, fixedMap))
        assertNull(spreadLabel(single.copy(fixedItemId = 7L, isAutoGeneratedFixed = true), fixedMap))
    }

    @Test
    fun `new budget with null categoryId creates matching category atomically and undoes both`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val vm = FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false)
            vm.saveBudget(
                existing = null,
                name = "Klettern & Boulderhalle",
                categoryId = null,
                limitCents = 8_500L,
                period = BudgetPeriod.MONTHLY,
                iconKey = "fitness_center",
                colorHex = "#857AF5"
            )
            // Wait briefly for IO coroutine
            var budgets = db.dao().getBudgetsOnce()
            var attempts = 0
            while (budgets.isEmpty() && attempts < 40) {
                delay(25)
                budgets = db.dao().getBudgetsOnce()
                attempts++
            }
            assertEquals(1, budgets.size)
            val categories = db.dao().getCategoriesOnce()
            val createdCat = categories.single()
            assertEquals("Klettern & Boulderhalle", createdCat.name)
            assertEquals(createdCat.id, budgets.single().categoryId)

            // Undo removes both the budget and the auto-created category
            vm.undoLastAction()
            attempts = 0
            while (db.dao().getBudgetsOnce().isNotEmpty() && attempts < 40) {
                delay(25)
                attempts++
            }
            assertTrue(db.dao().getBudgetsOnce().isEmpty())
            assertTrue(db.dao().getCategoriesOnce().isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun `migration 11 to 12 and backup roundtrip preserve iouShares and isCancelled`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(null)
                .callback(object : SupportSQLiteOpenHelper.Callback(11) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `fixed_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, `type` TEXT NOT NULL, `amountCents` INTEGER NOT NULL, `interval` TEXT NOT NULL, `dayOfMonth` INTEGER NOT NULL, `categoryId` INTEGER, `accountId` INTEGER, `startYearMonth` TEXT NOT NULL DEFAULT '', `isContract` INTEGER NOT NULL, `providerName` TEXT NOT NULL, `cancellationNoticeDays` INTEGER NOT NULL, `contractEndDate` TEXT NOT NULL, `isActive` INTEGER NOT NULL, `tariffDetails` TEXT NOT NULL DEFAULT '', `switchDisadvantages` TEXT NOT NULL DEFAULT '', `bestTariffConfirmedAt` INTEGER NOT NULL DEFAULT 0)"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `transactions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `merchantName` TEXT NOT NULL, `rawPurpose` TEXT NOT NULL, `amountCents` INTEGER NOT NULL, `type` TEXT NOT NULL, `yearMonth` TEXT NOT NULL, `dayOfMonth` INTEGER NOT NULL, `dateKey` INTEGER NOT NULL, `accountId` INTEGER NOT NULL, `categoryId` INTEGER, `fixedItemId` INTEGER, `savingsGoalId` INTEGER DEFAULT NULL, `allocationMode` TEXT NOT NULL, `spreadStartYearMonth` TEXT NOT NULL, `spreadMonthsCount` INTEGER NOT NULL, `incomeAllocationScope` TEXT NOT NULL, `externalHash` TEXT, `linkedRefundTxId` INTEGER, `refundTargetYearMonth` TEXT, `isAutoGeneratedFixed` INTEGER NOT NULL, `isHidden` INTEGER NOT NULL, `isCategoryManual` INTEGER NOT NULL, `transferAccountId` INTEGER, `isTransferReviewed` INTEGER NOT NULL DEFAULT 0, `createdAt` INTEGER NOT NULL)"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )

        helper.use {
            val db = it.writableDatabase
            db.execSQL(
                "INSERT INTO fixed_items (id, title, type, amountCents, interval, dayOfMonth, categoryId, accountId, startYearMonth, isContract, providerName, cancellationNoticeDays, contractEndDate, isActive, tariffDetails, switchDisadvantages, bestTariffConfirmedAt) VALUES " +
                    "(1, 'Fitnessstudio', 'EXPENSE', 2990, 'MONTHLY', 1, NULL, 1, '2026-01', 1, 'McFit', 30, '12.2026', 1, '', '', 0)"
            )
            AppDatabase.MIGRATION_11_12.migrate(db)

            db.query("SELECT isCancelled FROM fixed_items WHERE id = 1").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(0, c.getInt(0))
            }
            db.execSQL(
                "INSERT INTO transactions (id, merchantName, rawPurpose, amountCents, type, yearMonth, dayOfMonth, dateKey, accountId, categoryId, fixedItemId, savingsGoalId, allocationMode, spreadStartYearMonth, spreadMonthsCount, incomeAllocationScope, externalHash, linkedRefundTxId, refundTargetYearMonth, isAutoGeneratedFixed, isHidden, isCategoryManual, transferAccountId, isTransferReviewed, createdAt) VALUES " +
                    "(5, 'Pizza', '', 3000, 'EXPENSE', '2026-11', 10, 20261110, 1, NULL, NULL, NULL, 'SINGLE_MONTH', '', 1, 'MONTHLY', NULL, NULL, NULL, 0, 0, 0, NULL, 0, 1000)"
            )
            db.execSQL(
                "INSERT INTO iou_shares (id, expenseTransactionId, personName, amountCents, isSettled, settledByTransactionId, settledAt, createdAt) VALUES " +
                    "(1, 5, 'Max', 1500, 0, NULL, 0, 2000)"
            )
            db.query("SELECT personName, amountCents FROM iou_shares WHERE id = 1").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Max", c.getString(0))
                assertEquals(1500L, c.getLong(1))
            }
        }

        // Backup JSON roundtrip + legacy compatibility
        val fixedCancelled = FixedItemEntity(id = 3L, title = "Abo", amountCents = 999L, startYearMonth = "2026-01", isContract = true, isCancelled = true)
        val expTx = TransactionEntity(id = 8L, merchantName = "Kino", amountCents = 2_400L, type = TransactionType.EXPENSE, yearMonth = "2026-11", dayOfMonth = 5, dateKey = 20261105, accountId = 1L)
        val share = IouShareEntity(id = 2L, expenseTransactionId = 8L, personName = "Anna", amountCents = 1_200L, isSettled = false, settledAt = 0L, createdAt = 5000L)
        val payload = FullBackupPayload(
            accounts = listOf(AccountEntity(id = 1L, name = "Giro")),
            categories = emptyList(),
            budgets = emptyList(),
            allocations = emptyList(),
            fixedItems = listOf(fixedCancelled),
            transactions = listOf(expTx),
            rules = emptyList(),
            monthlySavings = emptyList(),
            savingsGoals = emptyList(),
            insuranceChecks = emptyList(),
            lifeProfile = null,
            tariffAlerts = emptyList(),
            iouShares = listOf(share)
        )
        val exported = BackupSerializer.exportFullJson(payload)
        val restored = BackupSerializer.parseFullJson(exported)
        assertTrue(restored.fixedItems.single().isCancelled)
        assertEquals(listOf(share), restored.iouShares)

        val legacyObj = JSONObject(exported)
        legacyObj.remove("iouShares")
        legacyObj.getJSONArray("fixedItems").getJSONObject(0).remove("isCancelled")
        val restoredLegacy = BackupSerializer.parseFullJson(legacyObj.toString())
        assertFalse(restoredLegacy.fixedItems.single().isCancelled)
        assertTrue(restoredLegacy.iouShares.isEmpty())
    }
}
