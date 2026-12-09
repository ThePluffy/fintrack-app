package com.example.system

import android.content.Context
import com.example.data.model.BudgetPeriod
import com.example.data.prefs.UserPreferencesRepository
import com.example.data.repository.FinanceRepository
import com.example.domain.BudgetCalculations
import com.example.domain.ContractDeadlines
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils

object BudgetAlerts {
    /**
     * Each budget is reported at most once per month (annual budgets once per year). Only the running period counts:
     * editing a booking also re-checks older months, which would otherwise each send their own message.
     */
    suspend fun checkAndNotify(
        context: Context,
        repository: FinanceRepository,
        preferences: UserPreferencesRepository,
        yearMonth: String
    ) {
        val settings = preferences.getSettingsOnce()
        if (!settings.budgetAlertsEnabled) return
        // Before any key is claimed: a warning that can't be shown must still come once notifications are allowed
        if (!NotificationHelper.canPost(context)) return
        val currentYearMonth = DateUtils.currentYearMonth()
        val isCurrentMonth = yearMonth == currentYearMonth
        val isCurrentYear = DateUtils.yearOf(yearMonth) == DateUtils.yearOf(currentYearMonth)
        if (!isCurrentYear) return

        val budgets = repository.getBudgetsOnce()
        val categories = repository.getCategoriesOnce()
        val transactions = repository.getAllTransactionsOnce()
        val allocations = repository.getBudgetAllocationsOnce()
        val iouShares = repository.getIouSharesOnce()

        val progressList = BudgetCalculations.computeBudgetProgressList(
            budgets = budgets,
            categories = categories,
            transactions = transactions,
            allocations = allocations,
            selectedYearMonth = yearMonth,
            iouShares = iouShares
        )

        for (bp in progressList) {
            if (bp.effectiveLimitCents <= 0L) continue
            if (!isCurrentMonth && bp.budget.period != BudgetPeriod.ANNUAL) continue
            val pct = bp.percentInt
            val periodKey = if (bp.budget.period == BudgetPeriod.ANNUAL) {
                DateUtils.yearOf(yearMonth).toString()
            } else {
                yearMonth
            }
            val overdrawnKey = "${bp.budget.id}_${periodKey}_100"
            if (pct >= 100) {
                if (preferences.claimBudgetKey(overdrawnKey)) {
                    NotificationHelper.showBudgetAlert(context, bp, isOverdrawn = true, hideAmounts = settings.appLockEnabled)
                }
            } else if (pct >= settings.budgetAlertThresholdPercent && !preferences.hasNotifiedBudgetKey(overdrawnKey)) {
                // Independent of the threshold: moving the slider doesn't repeat the warning
                if (preferences.claimBudgetKey("${bp.budget.id}_${periodKey}_warn")) {
                    NotificationHelper.showBudgetAlert(context, bp, isOverdrawn = false, hideAmounts = settings.appLockEnabled)
                }
            }
        }
    }

    /**
     * Checks upcoming contract cancellation deadlines and notifies at most once when entering the lead window
     * (e.g. <= 14 days) and once more in the urgent window (<= 3 days).
     */
    suspend fun checkAndNotifyContractDeadlines(
        context: Context,
        repository: FinanceRepository,
        preferences: UserPreferencesRepository,
        todayDateKey: Int = DateUtils.currentDateKey()
    ) {
        val settings = preferences.getSettingsOnce()
        if (!settings.contractDeadlineAlertsEnabled) return
        // Same as for budgets: don't use up the reminder while it can't be shown
        if (!NotificationHelper.canPost(context)) return
        val warnings = ContractDeadlines.computeActiveWarnings(
            fixedItems = repository.getFixedItemsOnce(),
            todayDateKey = todayDateKey,
            leadDays = settings.contractDeadlineLeadDays
        )
        for (w in warnings) {
            val stage = if (w.isUrgent) "urgent3" else "lead"
            val key = "${w.item.id}_${w.deadlineDateKey}_$stage"
            if (preferences.claimContractDeadlineKey(key)) {
                val daysLabel = when (w.daysUntilDeadline) {
                    0 -> "heute (${DateUtils.formatDateGerman(w.deadlineDateKey)})"
                    1 -> "morgen (${DateUtils.formatDateGerman(w.deadlineDateKey)})"
                    else -> "in ${w.daysUntilDeadline} Tagen (${DateUtils.formatDateGerman(w.deadlineDateKey)})"
                }
                val title = if (w.isUrgent) {
                    "Letzte Chance: Kündigungsfrist „${w.item.title}“"
                } else {
                    "Kündigungswecker: „${w.item.title}“"
                }
                // With the app lock on, the lock screen shows no amounts
                val body = if (settings.appLockEnabled) "Letzter Kündigungstag $daysLabel."
                else "Letzter Kündigungstag $daysLabel · ${CurrencyUtils.formatEuro(w.item.monthlyEquivalentCents())}/Monat."
                NotificationHelper.showContractDeadlineNotification(
                    context = context,
                    title = title,
                    message = body,
                    notificationId = (30_000 + w.item.id * 10 + if (w.isUrgent) 1 else 0).toInt()
                )
            }
        }
    }
}
