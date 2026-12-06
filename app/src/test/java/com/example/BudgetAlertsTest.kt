package com.example

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.BudgetEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.prefs.UserPreferencesRepository
import com.example.data.repository.FinanceRepository
import com.example.domain.DateUtils
import com.example.system.BudgetAlerts
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BudgetAlertsTest {

    @Test
    fun `an overdrawn budget is reported once per month and never for other months`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shown = { shadowOf(manager).size() }
        val preferences = UserPreferencesRepository(context)
        preferences.clearNotifiedBudgetKeys()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repository = FinanceRepository(db.dao())
            val now = DateUtils.currentYearMonth()
            val previous = DateUtils.addMonths(now, -1)
            val next = DateUtils.addMonths(now, 1)
            val categoryId = repository.upsertCategory(CategoryEntity(name = "Essen"))
            repository.upsertBudget(BudgetEntity(id = 900, name = "Essen", categoryId = categoryId, limitCents = 10_000))
            fun booking(id: Long, ym: String, cents: Long) = TransactionEntity(
                id = id, merchantName = "T$id", amountCents = cents, type = TransactionType.EXPENSE, yearMonth = ym,
                dateKey = ym.replace("-", "").toInt() * 100 + 1, accountId = 1, categoryId = categoryId
            )
            suspend fun check(ym: String) = BudgetAlerts.checkAndNotify(context, repository, preferences, ym)
            listOf(previous, now, next).forEachIndexed { i, ym -> repository.upsertTransaction(booking(i + 1L, ym, 15_000)) }

            check(previous)
            check(next)
            assertEquals(0, shown())
            check(now)
            assertEquals(1, shown())
            manager.cancelAll()

            // Changed booking, changed limit, and back below the limit: no further message this month
            repository.upsertTransaction(booking(2, now, 20_000))
            check(now)
            repository.upsertBudget(BudgetEntity(id = 900, name = "Essen neu", categoryId = categoryId, limitCents = 12_000))
            check(now)
            repository.upsertTransaction(booking(2, now, 11_000))
            check(now)
            assertEquals(0, shown())
        } finally {
            db.close()
            preferences.clearNotifiedBudgetKeys()
        }
    }
}
