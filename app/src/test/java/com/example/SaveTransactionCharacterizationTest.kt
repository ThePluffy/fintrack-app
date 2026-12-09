package com.example

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.BillingInterval
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.PRORATED_FIXED_MARKER
import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.repository.FinanceRepository
import com.example.domain.CashDepositMatcher
import com.example.domain.CurrencyUtils
import com.example.viewmodel.FinanzKompassViewModel
import com.example.viewmodel.SnackbarEvent
import com.example.viewmodel.TransactionSplitSpec
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Characterization tests of `saveTransactionNow`: every follow-up change of a save (new or adjusted Fixposten,
 * automatic refund / interest / PayPal categories, transfers, split part, merchant rules, moved refunds, back pay,
 * savings goal, cash account) with its undo label, and that one undo puts the whole database back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SaveTransactionCharacterizationTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private class Env(val vm: FinanzKompassViewModel, val repo: FinanceRepository, val labels: MutableList<SnackbarEvent>)

    private fun withVm(block: suspend Env.() -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val vm = FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false)
            val labels = mutableListOf<SnackbarEvent>()
            val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                vm.snackbarEvents.collect { labels += it }
            }
            try {
                Env(vm, FinanceRepository(db.dao()), labels).block()
            } finally {
                collector.cancel()
            }
        } finally {
            db.close()
        }
    }

    /** Everything a save may touch, to compare the state before the save with the state after its undo. */
    private suspend fun Env.dump(): String = buildString {
        repo.getAccountsOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getCategoriesOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getAllTransactionsOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getFixedItemsOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getMerchantRulesOnce().sortedBy { it.id }.forEach { appendLine(it.copy(createdAt = 0L)) }
        repo.getSavingsGoalsOnce().sortedBy { it.id }.forEach { appendLine(it) }
    }

    /** Runs [save], checks the undo label, undoes and checks that the database is exactly as before. */
    private suspend fun Env.saveAndUndo(expectedLabel: String, save: suspend () -> Unit, afterSave: suspend () -> Unit) {
        val before = dump()
        save()
        assertEquals(expectedLabel, labels.last { it.canUndo }.message)
        afterSave()
        vm.undoLastActionNow()
        assertEquals(before, dump())
    }

    private suspend fun Env.save(
        existing: TransactionEntity? = null,
        merchant: String = existing?.merchantName ?: "Händler",
        rawPurpose: String = "",
        cents: Long = existing?.amountCents ?: 1_000,
        type: String = existing?.type ?: TransactionType.EXPENSE,
        yearMonth: String = existing?.yearMonth ?: "2026-11",
        day: Int = existing?.dayOfMonth ?: 10,
        accountId: Long = existing?.accountId ?: 1,
        categoryId: Long? = existing?.categoryId,
        allocationMode: String = ExpenseAllocationMode.SINGLE_MONTH,
        spreadMonthsCount: Int = 1,
        incomeScope: String = IncomeAllocationScope.MONTHLY,
        fixedItemId: Long? = existing?.fixedItemId,
        rememberRule: Boolean = false,
        fixedAdjustment: Long? = null,
        newFixedTitle: String? = null,
        linkedRefundTxId: Long? = existing?.linkedRefundTxId,
        refundTargetYearMonth: String? = existing?.refundTargetYearMonth,
        applyFixedRuleToAll: Boolean = false,
        spreadStart: String? = null,
        savingsGoalId: Long? = existing?.savingsGoalId,
        transferAccountId: Long? = existing?.transferAccountId,
        split: TransactionSplitSpec? = null
    ) = vm.saveTransactionNow(
        existing = existing,
        merchantInput = merchant,
        rawPurpose = rawPurpose,
        amountCents = cents,
        type = type,
        yearMonth = yearMonth,
        dayOfMonth = day,
        accountId = accountId,
        categoryId = categoryId,
        allocationMode = allocationMode,
        spreadMonthsCount = spreadMonthsCount,
        incomeAllocationScope = incomeScope,
        fixedItemId = fixedItemId,
        rememberMerchantRule = rememberRule,
        fixedItemAdjustmentCents = fixedAdjustment,
        createNewFixedItemTitle = newFixedTitle,
        linkedRefundTxId = linkedRefundTxId,
        refundTargetYearMonth = refundTargetYearMonth,
        applyFixedRuleToAll = applyFixedRuleToAll,
        spreadStartYearMonth = spreadStart,
        savingsGoalId = savingsGoalId,
        transferAccountId = transferAccountId,
        splitSpec = split
    )

    private fun booking(
        merchant: String,
        cents: Long,
        yearMonth: String,
        day: Int = 10,
        type: String = TransactionType.EXPENSE,
        accountId: Long = 1,
        categoryId: Long? = null,
        fixedItemId: Long? = null,
        isAuto: Boolean = false,
        rawPurpose: String = ""
    ) = TransactionEntity(
        merchantName = merchant, rawPurpose = rawPurpose, amountCents = cents, type = type, yearMonth = yearMonth,
        dayOfMonth = day, dateKey = yearMonth.replace("-", "").toInt() * 100 + day, accountId = accountId,
        categoryId = categoryId, fixedItemId = fixedItemId, isAutoGeneratedFixed = isAuto, createdAt = 1L
    )

    private fun euro(cents: Long) = CurrencyUtils.formatEuro(cents)

    private suspend fun Env.tx(id: Long) = repo.getAllTransactionsOnce().single { it.id == id }
    private suspend fun Env.newest() = repo.getAllTransactionsOnce().maxBy { it.id }

    private suspend fun Env.giro() = repo.upsertAccount(AccountEntity(id = 1, name = "Giro"))

    // --- Fixposten ---

    @Test
    fun `a new annual Fixposten is created and linked, undo removes both`() = withVm {
        giro()
        val cat = repo.upsertCategory(CategoryEntity(name = "Versicherung"))
        saveAndUndo(
            "Buchung „HUK“ gespeichert",
            { save(merchant = " HUK ", cents = 36_000, yearMonth = "2025-02", day = 31, categoryId = cat, newFixedTitle = " Kfz-Versicherung ") }
        ) {
            val fixed = repo.getFixedItemsOnce().single()
            assertEquals("Kfz-Versicherung", fixed.title)
            assertEquals(FixedItemType.EXPENSE, fixed.type)
            assertEquals(BillingInterval.ANNUAL, fixed.interval)
            assertEquals(36_000L, fixed.amountCents)
            assertEquals(28, fixed.dayOfMonth)
            assertEquals(cat, fixed.categoryId)
            assertEquals(1L, fixed.accountId)
            assertFalse(fixed.isContract)
            assertEquals("2025-02", fixed.startYearMonth)
            val saved = newest()
            assertEquals("HUK", saved.merchantName)
            assertEquals(fixed.id, saved.fixedItemId)
            assertEquals(ExpenseAllocationMode.ANNUAL_SPREAD, saved.allocationMode)
            assertEquals(12, saved.spreadMonthsCount)
            assertEquals("2025-02", saved.spreadStartYearMonth)
            assertEquals(28, saved.dayOfMonth)
            assertEquals(20250228, saved.dateKey)
            assertTrue(saved.isCategoryManual)
        }
    }

    @Test
    fun `adjusting the Fixposten amount updates its future auto-bookings but not the edited one or past ones`() = withVm {
        giro()
        val fixedId = repo.upsertFixedItem(FixedItemEntity(title = "Strom", amountCents = 8_000, dayOfMonth = 5, accountId = 1))
        val past = repo.upsertTransaction(booking("Strom", 8_000, "2025-01", day = 5, fixedItemId = fixedId, isAuto = true))
        val edited = repo.upsertTransaction(booking("Strom", 8_000, "2030-01", day = 5, fixedItemId = fixedId, isAuto = true))
        val next = repo.upsertTransaction(booking("Strom", 8_000, "2030-02", day = 5, fixedItemId = fixedId, isAuto = true))
        saveAndUndo(
            "Buchung „Strom“ aktualisiert",
            { save(existing = tx(edited), cents = 9_500, fixedAdjustment = 9_500) }
        ) {
            assertEquals(9_500L, repo.getFixedItemsOnce().single().amountCents)
            assertEquals(9_500L, tx(next).amountCents)
            assertEquals(8_000L, tx(past).amountCents)
            val savedEdit = tx(edited)
            assertEquals(9_500L, savedEdit.amountCents)
            assertTrue(savedEdit.isAutoGeneratedFixed)
            assertEquals(3, repo.getAllTransactionsOnce().size)
        }
    }

    @Test
    fun `a booking linked to a Fixposten takes its category, replaces the auto-booking and moves the planned day`() = withVm {
        giro()
        val cat = repo.upsertCategory(CategoryEntity(name = "Wohnen"))
        val fixedId = repo.upsertFixedItem(FixedItemEntity(title = "Miete", amountCents = 90_000, dayOfMonth = 1, categoryId = cat, accountId = 1))
        val placeholder = repo.upsertTransaction(booking("Miete", 90_000, "2026-11", day = 1, fixedItemId = fixedId, isAuto = true))
        val otherMonth = repo.upsertTransaction(booking("Miete", 90_000, "2026-12", day = 1, fixedItemId = fixedId, isAuto = true))
        saveAndUndo(
            "Buchung „Miete“ gespeichert · Plantag auf 3. aktualisiert",
            { save(merchant = "Miete", cents = 90_000, day = 3, categoryId = null, fixedItemId = fixedId) }
        ) {
            val saved = newest()
            assertEquals(cat, saved.categoryId)
            assertEquals(fixedId, saved.fixedItemId)
            assertEquals(ExpenseAllocationMode.SINGLE_MONTH, saved.allocationMode)
            assertTrue(saved.isCategoryManual)
            assertTrue(repo.getAllTransactionsOnce().none { it.id == placeholder })
            assertEquals(90_000L, tx(otherMonth).amountCents)
            assertEquals(3, repo.getFixedItemsOnce().single().dayOfMonth)
        }
    }

    @Test
    fun `unlinking a booking from its Fixposten moves the planned day back to the latest remaining booking`() = withVm {
        giro()
        val fixedId = repo.upsertFixedItem(FixedItemEntity(title = "Gym", amountCents = 3_000, dayOfMonth = 20, accountId = 1))
        repo.upsertTransaction(booking("Gym", 3_000, "2026-10", day = 5, fixedItemId = fixedId))
        val latest = repo.upsertTransaction(booking("Gym", 3_000, "2026-11", day = 20, fixedItemId = fixedId))
        saveAndUndo(
            "Buchung „Gym“ aktualisiert",
            { save(existing = tx(latest), fixedItemId = null) }
        ) {
            assertNull(tx(latest).fixedItemId)
            assertEquals(5, repo.getFixedItemsOnce().single().dayOfMonth)
        }
    }

    @Test
    fun `apply Fixposten to all links the merchant's other bookings and learns the rule`() = withVm {
        giro()
        val cat = repo.upsertCategory(CategoryEntity(name = "Abos"))
        val manualCat = repo.upsertCategory(CategoryEntity(name = "Freizeit"))
        val fixedId = repo.upsertFixedItem(FixedItemEntity(title = "Netflix", amountCents = 1_299, dayOfMonth = 15, categoryId = cat, accountId = 1))
        val older = repo.upsertTransaction(booking("Netflix", 1_299, "2026-09", day = 15))
        val manual = repo.upsertTransaction(booking("netflix", 1_299, "2026-10", day = 15).copy(categoryId = manualCat, isCategoryManual = true))
        val implausible = repo.upsertTransaction(booking("Netflix", 9_999, "2026-08", day = 15))
        val placeholderSep = repo.upsertTransaction(booking("Netflix", 1_299, "2026-09", day = 15, fixedItemId = fixedId, isAuto = true))
        saveAndUndo(
            "Buchung „Netflix“ gespeichert · 2 weitere mit Fixposten verknüpft",
            { save(merchant = "Netflix", cents = 1_299, day = 15, categoryId = null, fixedItemId = fixedId, applyFixedRuleToAll = true) }
        ) {
            val rule = repo.getMerchantRulesOnce().single()
            assertEquals("Netflix", rule.pattern)
            assertEquals("Netflix", rule.displayNameOverride)
            assertEquals(cat, rule.categoryId)
            assertEquals(fixedId, rule.linkedFixedItemId)
            assertEquals(fixedId, tx(older).fixedItemId)
            assertEquals(cat, tx(older).categoryId)
            assertEquals(fixedId, tx(manual).fixedItemId)
            assertEquals(manualCat, tx(manual).categoryId)
            assertNull(tx(implausible).fixedItemId)
            assertTrue(repo.getAllTransactionsOnce().none { it.id == placeholderSep })
        }
    }

    @Test
    fun `a changed amount turns a monthly share into the real payment, a category change keeps the share`() = withVm {
        giro()
        val cat = repo.upsertCategory(CategoryEntity(name = "Versicherung"))
        val other = repo.upsertCategory(CategoryEntity(name = "Auto"))
        val fixedId = repo.upsertFixedItem(
            FixedItemEntity(title = "Haftpflicht", amountCents = 12_000, interval = BillingInterval.ANNUAL, dayOfMonth = 1, categoryId = cat, accountId = 1)
        )
        val share = repo.upsertTransaction(
            booking("Haftpflicht", 1_000, "2026-11", day = 1, categoryId = cat, fixedItemId = fixedId, isAuto = true, rawPurpose = "Fixposten · $PRORATED_FIXED_MARKER")
                .copy(externalHash = "h1")
        )
        saveAndUndo(
            "Buchung „Haftpflicht“ aktualisiert",
            { save(existing = tx(share), categoryId = other) }
        ) {
            val kept = tx(share)
            assertTrue(kept.isAutoGeneratedFixed)
            assertEquals(ExpenseAllocationMode.SINGLE_MONTH, kept.allocationMode)
            assertEquals("Fixposten · $PRORATED_FIXED_MARKER", kept.rawPurpose)
            assertEquals("h1", kept.externalHash)
            assertEquals(other, kept.categoryId)
        }
        saveAndUndo(
            "Buchung „Haftpflicht“ aktualisiert",
            { save(existing = tx(share), cents = 12_000) }
        ) {
            val paid = tx(share)
            assertFalse(paid.isAutoGeneratedFixed)
            assertEquals(ExpenseAllocationMode.ANNUAL_SPREAD, paid.allocationMode)
            assertEquals(12, paid.spreadMonthsCount)
            assertEquals("", paid.rawPurpose)
            assertNull(paid.externalHash)
        }
    }

    // --- Automatic recognition of new incomes ---

    @Test
    fun `an Amazon income becomes a refund of the latest matching purchase`() = withVm {
        giro()
        val cat = repo.upsertCategory(CategoryEntity(name = "Shopping"))
        repo.upsertTransaction(booking("Amazon", 5_000, "2026-09", categoryId = cat))
        val latest = repo.upsertTransaction(booking("amazon", 3_000, "2026-10", day = 20, categoryId = cat))
        repo.upsertTransaction(booking("Amazon", 1_000, "2026-10", day = 25, categoryId = cat))
        saveAndUndo(
            "Buchung „Amazon“ gespeichert",
            { save(merchant = "Amazon", cents = 2_000, type = TransactionType.INCOME, categoryId = null, linkedRefundTxId = null, refundTargetYearMonth = "2026-10") }
        ) {
            val saved = newest()
            assertEquals(TransactionType.REFUND, saved.type)
            assertEquals(cat, saved.categoryId)
            assertEquals(latest, saved.linkedRefundTxId)
            assertEquals("2026-10", saved.refundTargetYearMonth)
            assertTrue(saved.isCategoryManual)
        }
    }

    @Test
    fun `Trade Republic interest gets the Zinsen category`() = withVm {
        repo.upsertAccount(AccountEntity(id = 1, name = "Trade Republic"))
        val zinsen = repo.upsertCategory(CategoryEntity(name = "Zinsen", isIncome = true))
        saveAndUndo(
            "Buchung „Zinsen“ gespeichert",
            { save(merchant = "Zinsen", cents = 123, type = TransactionType.INCOME, categoryId = null) }
        ) {
            val saved = newest()
            assertEquals(TransactionType.INCOME, saved.type)
            assertEquals(zinsen, saved.categoryId)
            assertEquals("", saved.rawPurpose)
        }
    }

    @Test
    fun `a second PayPal income of the same sender goes to Freizeit, also the earlier uncategorized one`() = withVm {
        repo.upsertAccount(AccountEntity(id = 1, name = "PayPal"))
        val freizeit = repo.upsertCategory(CategoryEntity(name = "Freizeit & Sport", isIncome = true))
        val earlier = repo.upsertTransaction(booking("Max Muster", 1_500, "2026-10", type = TransactionType.INCOME))
        saveAndUndo(
            "Buchung „Max Muster“ gespeichert",
            { save(merchant = "Max Muster", cents = 2_000, type = TransactionType.INCOME, categoryId = null) }
        ) {
            assertEquals(freizeit, newest().categoryId)
            assertEquals(freizeit, tx(earlier).categoryId)
        }
    }

    // --- Transfers ---

    @Test
    fun `a transfer without target goes to the PayPal account and gets a default name`() = withVm {
        giro()
        repo.upsertAccount(AccountEntity(id = 2, name = "PayPal"))
        val cat = repo.upsertCategory(CategoryEntity(name = "Egal"))
        saveAndUndo(
            "Buchung „Umbuchung“ gespeichert",
            { save(merchant = "  ", cents = 5_000, type = TransactionType.TRANSFER, categoryId = cat, transferAccountId = null) }
        ) {
            val saved = newest()
            assertEquals(TransactionType.TRANSFER, saved.type)
            assertEquals(2L, saved.transferAccountId)
            assertNull(saved.categoryId)
            assertTrue(saved.isTransferReviewed)
            assertFalse(saved.isCategoryManual)
        }
    }

    @Test
    fun `a transfer without any possible target becomes an expense`() = withVm {
        giro()
        saveAndUndo(
            "Buchung „Bank“ gespeichert",
            { save(merchant = "Bank", cents = 5_000, type = TransactionType.TRANSFER, transferAccountId = null) }
        ) {
            val saved = newest()
            assertEquals(TransactionType.EXPENSE, saved.type)
            assertNull(saved.transferAccountId)
            assertFalse(saved.isTransferReviewed)
        }
    }

    @Test
    fun `transfers to and from cash get the cash names, a missing cash account is created`() = withVm {
        giro()
        saveAndUndo(
            "Buchung „Geld abheben“ gespeichert",
            { save(merchant = "", cents = 5_000, type = TransactionType.TRANSFER, transferAccountId = CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID) }
        ) {
            val cash = repo.getAccountsOnce().single { it.id != 1L }
            assertTrue(CashDepositMatcher.isCashAccount(cash))
            assertEquals(cash.id, newest().transferAccountId)
        }
        val cashId = repo.upsertAccount(AccountEntity(name = "Bargeld", accountType = AccountType.CASH))
        saveAndUndo(
            "Buchung „Bareinzahlung“ gespeichert",
            { save(merchant = "", cents = 5_000, type = TransactionType.TRANSFER, accountId = cashId, transferAccountId = 1) }
        ) {
            assertEquals(1L, newest().transferAccountId)
        }
    }

    // --- Split part ---

    @Test
    fun `splitting off an expense part books it separately with its own category`() = withVm {
        giro()
        val food = repo.upsertCategory(CategoryEntity(name = "Essen"))
        val home = repo.upsertCategory(CategoryEntity(name = "Haushalt"))
        saveAndUndo(
            "Buchung „Rewe“ gespeichert · ${euro(3_000)} abgetrennt",
            {
                save(
                    merchant = "Rewe", cents = 10_000, categoryId = food,
                    split = TransactionSplitSpec(splitAmountCents = 3_000, splitType = TransactionType.EXPENSE, splitCategoryId = home)
                )
            }
        ) {
            val all = repo.getAllTransactionsOnce()
            val main = all.single { it.splitParentTxId == null }
            val part = all.single { it.splitParentTxId != null }
            assertEquals(7_000L, main.amountCents)
            assertTrue(main.rawPurpose.isNotBlank())
            assertEquals(main.id, part.splitParentTxId)
            assertEquals("Rewe", part.merchantName)
            assertEquals("Teilbetrag von Rewe (${euro(10_000)})", part.rawPurpose)
            assertEquals(3_000L, part.amountCents)
            assertEquals(home, part.categoryId)
            assertTrue(part.isCategoryManual)
            assertEquals(IncomeAllocationScope.MONTHLY, part.incomeAllocationScope)
        }
    }

    @Test
    fun `an invalid split amount is ignored`() = withVm {
        giro()
        saveAndUndo(
            "Buchung „Rewe“ gespeichert",
            { save(merchant = "Rewe", cents = 10_000, split = TransactionSplitSpec(splitAmountCents = 10_000, splitType = TransactionType.EXPENSE)) }
        ) {
            assertEquals(10_000L, repo.getAllTransactionsOnce().single().amountCents)
        }
    }

    @Test
    fun `a split transfer part of an income comes from the other account, an annual income part gets the annual scope`() = withVm {
        giro()
        repo.upsertAccount(AccountEntity(id = 2, name = "Bargeld", accountType = AccountType.CASH))
        saveAndUndo(
            "Buchung „Verkauf“ gespeichert · ${euro(2_000)} abgetrennt",
            {
                save(
                    merchant = "Verkauf", cents = 5_000, type = TransactionType.INCOME,
                    split = TransactionSplitSpec(splitAmountCents = 2_000, splitType = TransactionType.TRANSFER, splitTransferTargetAccountId = 2)
                )
            }
        ) {
            val part = repo.getAllTransactionsOnce().single { it.splitParentTxId != null }
            assertEquals(TransactionType.TRANSFER, part.type)
            assertEquals(2L, part.accountId)
            assertEquals(1L, part.transferAccountId)
            assertEquals("Bareinzahlung", part.merchantName)
            assertTrue(part.isTransferReviewed)
        }
        val bonus = repo.upsertCategory(CategoryEntity(name = "Bonus", isIncome = true, budgetPeriod = BudgetPeriod.ANNUAL))
        saveAndUndo(
            "Buchung „Lohn“ gespeichert · ${euro(1_000)} abgetrennt",
            {
                save(
                    merchant = "Lohn", cents = 5_000, type = TransactionType.INCOME,
                    split = TransactionSplitSpec(splitAmountCents = 1_000, splitType = TransactionType.INCOME, splitMerchantName = " Bonus ", splitCategoryId = bonus)
                )
            }
        ) {
            val part = repo.getAllTransactionsOnce().single { it.splitParentTxId != null }
            assertEquals("Bonus", part.merchantName)
            assertEquals(IncomeAllocationScope.ANNUAL, part.incomeAllocationScope)
        }
    }

    // --- Merchant rule ---

    @Test
    fun `remembering the category learns the rule and recategorizes the merchant's other bookings except manual ones`() = withVm {
        giro()
        val food = repo.upsertCategory(CategoryEntity(name = "Essen"))
        val manualCat = repo.upsertCategory(CategoryEntity(name = "Party"))
        val open = repo.upsertTransaction(booking("REWE ", 2_000, "2026-10"))
        val refund = repo.upsertTransaction(booking("Rewe", 500, "2026-10", type = TransactionType.REFUND))
        val manual = repo.upsertTransaction(booking("Rewe", 2_000, "2026-09").copy(categoryId = manualCat, isCategoryManual = true))
        val income = repo.upsertTransaction(booking("Rewe", 2_000, "2026-09", type = TransactionType.INCOME))
        saveAndUndo(
            "Buchung „Rewe“ gespeichert · 2 weitere Buchungen aktualisiert",
            { save(merchant = "Rewe", cents = 3_000, categoryId = food, rememberRule = true) }
        ) {
            val rule = repo.getMerchantRulesOnce().single()
            assertEquals("Rewe", rule.pattern)
            assertEquals(food, rule.categoryId)
            assertNull(rule.linkedFixedItemId)
            assertFalse(newest().isCategoryManual)
            assertEquals(food, tx(open).categoryId)
            assertEquals(food, tx(refund).categoryId)
            assertEquals(manualCat, tx(manual).categoryId)
            assertNull(tx(income).categoryId)
        }
    }

    @Test
    fun `remembering an income category updates the existing rule and the annual scope of other incomes`() = withVm {
        giro()
        val oldCat = repo.upsertCategory(CategoryEntity(name = "Alt", isIncome = true))
        val bonus = repo.upsertCategory(CategoryEntity(name = "Bonus", isIncome = true, budgetPeriod = BudgetPeriod.ANNUAL))
        repo.upsertMerchantRule(MerchantRuleEntity(pattern = "firma gmbh", displayNameOverride = "", categoryId = oldCat, createdAt = 1L))
        val other = repo.upsertTransaction(booking("Firma GmbH", 2_000, "2026-09", type = TransactionType.INCOME))
        saveAndUndo(
            "Buchung „Firma GmbH“ gespeichert · 1 weitere Buchungen aktualisiert",
            { save(merchant = "Firma GmbH", cents = 3_000, type = TransactionType.INCOME, categoryId = bonus, rememberRule = true) }
        ) {
            val rule = repo.getMerchantRulesOnce().single()
            assertEquals("firma gmbh", rule.pattern)
            assertEquals("Firma GmbH", rule.displayNameOverride)
            assertEquals(bonus, rule.categoryId)
            assertEquals(bonus, tx(other).categoryId)
            assertEquals(IncomeAllocationScope.ANNUAL, tx(other).incomeAllocationScope)
        }
    }

    @Test
    fun `a generic merchant name never learns a rule`() = withVm {
        giro()
        val food = repo.upsertCategory(CategoryEntity(name = "Essen"))
        saveAndUndo(
            "Buchung „card_transaction“ gespeichert",
            { save(merchant = "card_transaction", categoryId = food, rememberRule = true) }
        ) {
            assertTrue(repo.getMerchantRulesOnce().isEmpty())
        }
    }

    // --- Linked refunds, back pay, savings goal ---

    @Test
    fun `changing the category of an expense moves the refunds that were in its old category`() = withVm {
        giro()
        val a = repo.upsertCategory(CategoryEntity(name = "A"))
        val b = repo.upsertCategory(CategoryEntity(name = "B"))
        val c = repo.upsertCategory(CategoryEntity(name = "C"))
        val expense = repo.upsertTransaction(booking("Shop", 5_000, "2026-10", categoryId = a))
        val follows = repo.upsertTransaction(booking("Shop", 1_000, "2026-10", type = TransactionType.REFUND, categoryId = a).copy(linkedRefundTxId = expense))
        val stays = repo.upsertTransaction(booking("Shop", 1_000, "2026-10", type = TransactionType.REFUND, categoryId = b).copy(linkedRefundTxId = expense))
        saveAndUndo(
            "Buchung „Shop“ aktualisiert · Kategorie 1 verknüpfte Rückzahlung angepasst",
            { save(existing = tx(expense), categoryId = c) }
        ) {
            assertEquals(c, tx(follows).categoryId)
            assertEquals(b, tx(stays).categoryId)
            assertTrue(tx(expense).isCategoryManual)
        }
    }

    @Test
    fun `a back payment linked to a Fixposten replaces the auto-bookings of every month it covers`() = withVm {
        giro()
        val fixedId = repo.upsertFixedItem(FixedItemEntity(title = "Gehalt", type = FixedItemType.INCOME, amountCents = 300_000, dayOfMonth = 1, accountId = 1))
        val placeholders = listOf("2026-08", "2026-09", "2026-10", "2026-11").associateWith {
            repo.upsertTransaction(booking("Gehalt", 300_000, it, day = 1, type = TransactionType.INCOME, fixedItemId = fixedId, isAuto = true))
        }
        saveAndUndo(
            "Buchung „Gehalt“ gespeichert",
            {
                save(
                    merchant = "Gehalt", cents = 900_000, type = TransactionType.INCOME, yearMonth = "2026-10", day = 1, fixedItemId = fixedId,
                    allocationMode = ExpenseAllocationMode.CUSTOM_RANGE, spreadMonthsCount = 3, spreadStart = "2026-08"
                )
            }
        ) {
            val saved = newest()
            assertEquals(ExpenseAllocationMode.CUSTOM_RANGE, saved.allocationMode)
            assertEquals(3, saved.spreadMonthsCount)
            assertEquals("2026-08", saved.spreadStartYearMonth)
            assertEquals(IncomeAllocationScope.MONTHLY, saved.incomeAllocationScope)
            val left = repo.getAllTransactionsOnce().map { it.id }.toSet()
            assertEquals(setOf(placeholders.getValue("2026-11")), placeholders.values.filter { it in left }.toSet())
        }
    }

    @Test
    fun `an income for a savings goal credits the goal, an income linked to a Fixposten drops the goal`() = withVm {
        giro()
        val goal = repo.upsertSavingsGoal(SavingsGoalEntity(name = "Urlaub", targetCents = 100_000, currentCents = 1_000))
        saveAndUndo(
            "Buchung „Oma“ gespeichert",
            { save(merchant = "Oma", cents = 5_000, type = TransactionType.INCOME, savingsGoalId = goal) }
        ) {
            val saved = newest()
            assertEquals(goal, saved.savingsGoalId)
            assertEquals(IncomeAllocationScope.SAVINGS_GOAL, saved.incomeAllocationScope)
            assertEquals(6_000L, repo.getSavingsGoalsOnce().single().currentCents)
        }
        val fixedId = repo.upsertFixedItem(FixedItemEntity(title = "Taschengeld", type = FixedItemType.INCOME, amountCents = 5_000, dayOfMonth = 10, accountId = 1))
        saveAndUndo(
            "Buchung „Oma“ gespeichert",
            { save(merchant = "Oma", cents = 5_000, type = TransactionType.INCOME, savingsGoalId = goal, fixedItemId = fixedId, incomeScope = IncomeAllocationScope.SAVINGS_GOAL) }
        ) {
            val saved = newest()
            assertNull(saved.savingsGoalId)
            assertEquals(IncomeAllocationScope.MONTHLY, saved.incomeAllocationScope)
            assertEquals(1_000L, repo.getSavingsGoalsOnce().single().currentCents)
        }
    }

    @Test
    fun `an expense booked to the auto cash account creates it, undo removes it again`() = withVm {
        giro()
        saveAndUndo(
            "Buchung „Bäcker“ gespeichert",
            { save(merchant = "Bäcker", cents = 350, accountId = CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID) }
        ) {
            val cash = repo.getAccountsOnce().single { it.id != 1L }
            assertEquals(cash.id, newest().accountId)
        }
    }

    @Test
    fun `editing keeps id, hidden flag, creation time and the manual flag of an unchanged category`() = withVm {
        giro()
        val cat = repo.upsertCategory(CategoryEntity(name = "Essen"))
        val id = repo.upsertTransaction(booking("Bäcker", 350, "2026-11", categoryId = cat).copy(isHidden = true, isCategoryManual = false, rawPurpose = "alt"))
        saveAndUndo(
            "Buchung „Bäcker“ aktualisiert",
            { save(existing = tx(id), cents = 400, rawPurpose = "") }
        ) {
            val saved = tx(id)
            assertEquals(400L, saved.amountCents)
            assertTrue(saved.isHidden)
            assertEquals(1L, saved.createdAt)
            assertFalse(saved.isCategoryManual)
            assertEquals("alt", saved.rawPurpose)
            assertEquals(1, repo.getAllTransactionsOnce().size)
        }
    }
}
