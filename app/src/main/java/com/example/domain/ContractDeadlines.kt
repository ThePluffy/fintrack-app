package com.example.domain

import com.example.data.model.BillingInterval
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

data class ContractDeadlineWarning(
    val item: FixedItemEntity,
    val endDateKey: Int,
    val deadlineDateKey: Int,
    val daysUntilDeadline: Int,
    val isUrgent: Boolean
)

object ContractDeadlines {

    /**
     * Parses [FixedItemEntity.contractEndDate] into a concrete YYYYMMDD dateKey:
     * - Full date ("31.12.2026", "2026-12-31") -> exact day
     * - Month ("12.2026", "2026-12", "12/2026") -> last day of that month
     */
    fun resolveContractEndDateKey(rawEndDate: String): Int? {
        val trimmed = rawEndDate.trim()
        if (trimmed.isEmpty()) return null
        DateUtils.parseDateStringToYearMonthAndDay(trimmed)?.let { (ym, day) ->
            return DateUtils.makeDateKey(ym, day)
        }
        val ym = DateUtils.parseFlexibleYearMonth(trimmed) ?: return null
        return DateUtils.makeDateKey(ym, DateUtils.daysInMonth(ym))
    }

    /** Subtracts [days] calendar days from a YYYYMMDD [dateKey]. */
    fun minusCalendarDays(dateKey: Int, days: Int): Int {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US)
        cal.clear()
        cal.set(dateKey / 10000, (dateKey / 100) % 100 - 1, dateKey % 100, 12, 0, 0)
        cal.add(Calendar.DAY_OF_MONTH, -days)
        return cal.get(Calendar.YEAR) * 10000 +
            (cal.get(Calendar.MONTH) + 1) * 100 +
            cal.get(Calendar.DAY_OF_MONTH)
    }

    /**
     * Computes active cancellation deadline warnings for uncancelled contracts whose last cancellation date
     * (`contractEndDate - cancellationNoticeDays`) is within `0..leadDays` from [todayDateKey].
     */
    fun computeActiveWarnings(
        fixedItems: List<FixedItemEntity>,
        todayDateKey: Int = DateUtils.currentDateKey(),
        leadDays: Int = 14
    ): List<ContractDeadlineWarning> {
        val safeLead = leadDays.coerceIn(1, 90)
        return fixedItems.mapNotNull { item ->
            if (!item.isActive ||
                item.type != FixedItemType.EXPENSE ||
                !item.isContract ||
                item.isCancelled ||
                item.cancellationNoticeDays <= 0 ||
                item.contractEndDate.isBlank()
            ) {
                return@mapNotNull null
            }
            val endDateKey = resolveContractEndDateKey(item.contractEndDate) ?: return@mapNotNull null
            val deadlineKey = minusCalendarDays(endDateKey, item.cancellationNoticeDays)
            val daysUntil = DateUtils.daysBetweenDateKeys(todayDateKey, deadlineKey)
            if (daysUntil !in 0..safeLead) return@mapNotNull null
            ContractDeadlineWarning(
                item = item,
                endDateKey = endDateKey,
                deadlineDateKey = deadlineKey,
                daysUntilDeadline = daysUntil,
                isUrgent = daysUntil <= 3
            )
        }.sortedWith(
            compareBy<ContractDeadlineWarning> { it.daysUntilDeadline }
                .thenByDescending { it.item.monthlyEquivalentCents() }
        )
    }

    /**
     * Advances [item]'s `contractEndDate` by one renewal cycle (12 months for standard monthly/annual contracts,
     * 6 months for semi-annual, 3 months for quarterly) so "Behalten / Verlängert" rolls the deadline to the next period.
     */
    fun advanceContractEndDate(
        item: FixedItemEntity,
        todayDateKey: Int = DateUtils.currentDateKey()
    ): String {
        val raw = item.contractEndDate.trim()
        val stepMonths = when (item.interval) {
            BillingInterval.QUARTERLY -> 3
            BillingInterval.SEMI_ANNUAL -> 6
            else -> 12
        }
        val fullDate = DateUtils.parseDateStringToYearMonthAndDay(raw)
        if (fullDate != null) {
            var ym = DateUtils.addMonths(fullDate.first, stepMonths)
            var safeDay = fullDate.second.coerceIn(1, DateUtils.daysInMonth(ym))
            while (minusCalendarDays(DateUtils.makeDateKey(ym, safeDay), item.cancellationNoticeDays.coerceAtLeast(0)) <= todayDateKey) {
                ym = DateUtils.addMonths(ym, stepMonths)
                safeDay = fullDate.second.coerceIn(1, DateUtils.daysInMonth(ym))
            }
            return DateUtils.formatDateGerman(DateUtils.makeDateKey(ym, safeDay))
        }

        val monthOnly = DateUtils.parseFlexibleYearMonth(raw) ?: DateUtils.currentYearMonth()
        var nextYm = DateUtils.addMonths(monthOnly, stepMonths)
        while (minusCalendarDays(DateUtils.makeDateKey(nextYm, DateUtils.daysInMonth(nextYm)), item.cancellationNoticeDays.coerceAtLeast(0)) <= todayDateKey) {
            nextYm = DateUtils.addMonths(nextYm, stepMonths)
        }
        return DateUtils.formatYearMonthForInput(nextYm)
    }
}
