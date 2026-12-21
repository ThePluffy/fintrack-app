package com.example

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.repository.FinanceRepository
import com.example.viewmodel.FinanzKompassViewModel
import com.example.viewmodel.SnackbarEvent
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Saving an edited booking that changes nothing writes nothing and shows no "aktualisiert" message. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UnchangedSaveTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private class Env(val vm: FinanzKompassViewModel, val repo: FinanceRepository, val events: MutableList<SnackbarEvent>)

    private fun withVm(block: suspend Env.() -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val vm = FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false)
            val events = mutableListOf<SnackbarEvent>()
            val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                vm.snackbarEvents.collect { events += it }
            }
            try {
                Env(vm, FinanceRepository(db.dao()), events).block()
            } finally {
                collector.cancel()
            }
        } finally {
            db.close()
        }
    }

    private suspend fun Env.dump(): String = buildString {
        repo.getAccountsOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getAllTransactionsOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getFixedItemsOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getMerchantRulesOnce().sortedBy { it.id }.forEach { appendLine(it) }
    }

    /** Saves [existing] the way the dialog does when nothing was touched (or only [rememberRule] / [applyFixedRuleToAll]). */
    private suspend fun Env.saveAsIs(
        existing: TransactionEntity,
        rememberRule: Boolean = false,
        applyFixedRuleToAll: Boolean = false,
        allocationMode: String = existing.allocationMode
    ) = vm.saveTransactionNow(
        existing = existing,
        merchantInput = existing.merchantName,
        rawPurpose = existing.rawPurpose,
        amountCents = existing.amountCents,
        type = existing.type,
        yearMonth = existing.yearMonth,
        dayOfMonth = existing.dayOfMonth,
        accountId = existing.accountId,
        categoryId = existing.categoryId,
        allocationMode = allocationMode,
        // The dialog never sends fewer than 2 months
        spreadMonthsCount = existing.spreadMonthsCount.coerceAtLeast(2),
        incomeAllocationScope = IncomeAllocationScope.MONTHLY,
        fixedItemId = existing.fixedItemId,
        rememberMerchantRule = rememberRule,
        applyFixedRuleToAll = applyFixedRuleToAll,
        spreadStartYearMonth = null
    )

    private fun booking(
        merchant: String,
        yearMonth: String = "2026-11",
        day: Int = 10,
        categoryId: Long? = null,
        fixedItemId: Long? = null
    ) = TransactionEntity(
        merchantName = merchant, amountCents = 1_299, type = TransactionType.EXPENSE, yearMonth = yearMonth,
        dayOfMonth = day, dateKey = yearMonth.replace("-", "").toInt() * 100 + day, accountId = 1,
        categoryId = categoryId, fixedItemId = fixedItemId, createdAt = 1L
    )

    private suspend fun Env.tx(id: Long) = repo.getAllTransactionsOnce().single { it.id == id }

    @Test
    fun `saving an unchanged booking writes nothing and shows no message`() = withVm {
        repo.upsertAccount(AccountEntity(id = 1, name = "Giro"))
        val cat = repo.upsertCategory(CategoryEntity(name = "Lebensmittel"))
        // Imported bookings have no first month of the spread stored
        val id = repo.upsertTransaction(booking("Rewe", categoryId = cat).copy(spreadStartYearMonth = ""))
        val existing = tx(id)
        // Changed behind the dialog's back: a write of the booking would put the dialog's state back
        repo.upsertTransaction(existing.copy(merchantName = "Rewe Markt"))
        val before = dump()

        saveAsIs(existing)

        assertEquals(before, dump())
        assertTrue(events.isEmpty())
    }

    @Test
    fun `saving an unchanged Fixposten booking whose merchant is linked already writes nothing`() = withVm {
        repo.upsertAccount(AccountEntity(id = 1, name = "Giro"))
        val cat = repo.upsertCategory(CategoryEntity(name = "Abos"))
        val fixedId = repo.upsertFixedItem(FixedItemEntity(title = "Netflix", amountCents = 1_299, dayOfMonth = 10, accountId = 1, categoryId = cat))
        repo.upsertMerchantRule(
            MerchantRuleEntity(pattern = "Netflix", displayNameOverride = "Netflix", categoryId = cat, linkedFixedItemId = fixedId)
        )
        repo.upsertTransaction(booking("Netflix", yearMonth = "2026-10", categoryId = cat, fixedItemId = fixedId))
        val id = repo.upsertTransaction(booking("Netflix", categoryId = cat, fixedItemId = fixedId))
        val before = dump()

        saveAsIs(tx(id), applyFixedRuleToAll = true)

        assertEquals(before, dump())
        assertTrue(events.isEmpty())
    }

    @Test
    fun `an unchanged Fixposten booking still links the merchant's other bookings`() = withVm {
        repo.upsertAccount(AccountEntity(id = 1, name = "Giro"))
        val fixedId = repo.upsertFixedItem(FixedItemEntity(title = "Netflix", amountCents = 1_299, dayOfMonth = 10, accountId = 1))
        val other = repo.upsertTransaction(booking("Netflix", yearMonth = "2026-10"))
        val id = repo.upsertTransaction(booking("Netflix", fixedItemId = fixedId))

        saveAsIs(tx(id), applyFixedRuleToAll = true)

        assertEquals(fixedId, tx(other).fixedItemId)
        assertEquals(
            "Buchung „Netflix“ aktualisiert · 1 weitere mit Fixposten verknüpft",
            events.last { it.canUndo }.message
        )
    }

    @Test
    fun `only ticking remember the category saves as before`() = withVm {
        repo.upsertAccount(AccountEntity(id = 1, name = "Giro"))
        val cat = repo.upsertCategory(CategoryEntity(name = "Lebensmittel"))
        val other = repo.upsertTransaction(booking("Rewe", yearMonth = "2026-10"))
        val id = repo.upsertTransaction(booking("Rewe", categoryId = cat).copy(isCategoryManual = true))

        saveAsIs(tx(id), rememberRule = true)

        assertEquals(
            "Buchung „Rewe“ aktualisiert · 1 weitere Buchungen aktualisiert",
            events.last { it.canUndo }.message
        )
        assertEquals(cat, repo.getMerchantRulesOnce().single().categoryId)
        assertEquals(cat, tx(other).categoryId)
    }

    @Test
    fun `a changed spread is saved`() = withVm {
        repo.upsertAccount(AccountEntity(id = 1, name = "Giro"))
        val id = repo.upsertTransaction(booking("Laptop"))

        saveAsIs(tx(id), allocationMode = ExpenseAllocationMode.ANNUAL_SPREAD)

        assertEquals(ExpenseAllocationMode.ANNUAL_SPREAD, tx(id).allocationMode)
        assertEquals("Buchung „Laptop“ aktualisiert", events.last { it.canUndo }.message)
    }
}
