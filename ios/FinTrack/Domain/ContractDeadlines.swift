import Foundation

struct ContractDeadlineWarning: Equatable {
    var item: FixedItemEntity
    var endDateKey: Int
    var deadlineDateKey: Int
    var daysUntilDeadline: Int
    var isUrgent: Bool
}

enum ContractDeadlines {
    private static func yearMonth(_ dateKey: Int) -> String { DateUtils.formatYearMonthKey(dateKey / 10000, (dateKey / 100) % 100) }

    /// A full date gives that day, a month ("12.2026") its last day.
    static func resolveContractEndDateKey(_ raw: String) -> Int? {
        let t = raw.trimmed
        if t.isEmpty { return nil }
        if let p = DateUtils.parseDateStringToYearMonthAndDay(t) { return DateUtils.makeDateKey(p.yearMonth, p.day) }
        return DateUtils.parseFlexibleYearMonth(t).map { DateUtils.makeDateKey($0, DateUtils.daysInMonth($0)) }
    }
    static func hasNoticePeriod(_ item: FixedItemEntity) -> Bool { item.cancellationNoticeMonths > 0 || item.cancellationNoticeDays > 0 }

    /// Last day for a cancellation. Months are calendar months: "3 Monate zum 30.06." ends on 31.03.
    static func deadlineDateKey(_ item: FixedItemEntity, _ endDateKey: Int) -> Int {
        if item.cancellationNoticeMonths <= 0 { return minusCalendarDays(endDateKey, item.cancellationNoticeDays.atLeast(0)) }
        let endYm = yearMonth(endDateKey), endDay = endDateKey % 100
        let ym = DateUtils.addMonths(endYm, -item.cancellationNoticeMonths)
        let days = DateUtils.daysInMonth(ym)
        return DateUtils.makeDateKey(ym, endDay >= DateUtils.daysInMonth(endYm) ? days : endDay.atMost(days))
    }

    /// Months a contract renews by when it isn't cancelled.
    static func renewalStepMonths(_ item: FixedItemEntity) -> Int {
        switch item.interval {
        case BillingInterval.QUARTERLY: 3
        case BillingInterval.SEMI_ANNUAL: 6
        default: 12
        }
    }

    /// An uncancelled contract whose stored end passed renews until its deadline lies today or later.
    static func currentTermEndDateKey(_ item: FixedItemEntity, _ todayDateKey: Int) -> Int? {
        guard let stored = resolveContractEndDateKey(item.contractEndDate) else { return nil }
        if item.isCancelled { return stored }
        let endDay = stored % 100
        var ym = yearMonth(stored)
        let lastDay = endDay >= DateUtils.daysInMonth(ym)
        var end = stored, guardCount = 0
        while deadlineDateKey(item, end) < todayDateKey && guardCount < 200 {
            guardCount += 1
            ym = DateUtils.addMonths(ym, renewalStepMonths(item))
            let days = DateUtils.daysInMonth(ym)
            end = DateUtils.makeDateKey(ym, lastDay ? days : endDay.atMost(days))
        }
        return end
    }

    static func minusCalendarDays(_ dateKey: Int, _ days: Int) -> Int {
        DateUtils.dateKeyOfEpochDay(DateUtils.epochDay(dateKey / 10000, (dateKey / 100) % 100, dateKey % 100) - days)
    }

    /// Uncancelled contracts whose last cancellation date is within `0...leadDays` from today.
    static func computeActiveWarnings(
        _ fixedItems: [FixedItemEntity], todayDateKey: Int = DateUtils.currentDateKey(), leadDays: Int = 14
    ) -> [ContractDeadlineWarning] {
        let lead = leadDays.coerceIn(1, 90)
        return fixedItems.compactMap { item -> ContractDeadlineWarning? in
            guard item.isActive, item.type == FixedItemType.EXPENSE, item.isContract, !item.isCancelled, hasNoticePeriod(item),
                  item.contractEndDate.isNotBlank, let end = currentTermEndDateKey(item, todayDateKey) else { return nil }
            let deadline = deadlineDateKey(item, end)
            let days = DateUtils.daysBetweenDateKeys(todayDateKey, deadline)
            guard (0...lead).contains(days) else { return nil }
            return ContractDeadlineWarning(item: item, endDateKey: end, deadlineDateKey: deadline, daysUntilDeadline: days, isUrgent: days <= 3)
        }.sortedStable {
            compare($0.daysUntilDeadline, $1.daysUntilDeadline)
                .then(compare($1.item.monthlyEquivalentCents(), $0.item.monthlyEquivalentCents()))
        }
    }

    /// "Behalten / Verlängert": rolls the end date to the next period whose deadline is still ahead.
    static func advanceContractEndDate(_ item: FixedItemEntity, _ todayDateKey: Int = DateUtils.currentDateKey()) -> String {
        let raw = item.contractEndDate.trimmed
        let step = renewalStepMonths(item)
        if let full = DateUtils.parseDateStringToYearMonthAndDay(raw) {
            var ym = DateUtils.addMonths(full.yearMonth, step)
            var key = DateUtils.makeDateKey(ym, full.day)
            while deadlineDateKey(item, key) <= todayDateKey {
                ym = DateUtils.addMonths(ym, step)
                key = DateUtils.makeDateKey(ym, full.day)
            }
            return DateUtils.formatDateGerman(key)
        }
        var ym = DateUtils.addMonths(DateUtils.parseFlexibleYearMonth(raw) ?? DateUtils.currentYearMonth(), step)
        while deadlineDateKey(item, DateUtils.makeDateKey(ym, DateUtils.daysInMonth(ym))) <= todayDateKey { ym = DateUtils.addMonths(ym, step) }
        return DateUtils.formatYearMonthForInput(ym)
    }
}
