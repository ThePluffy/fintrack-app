import Foundation

// How each entity is stored: table, columns (same names as in the Android database, schema version 15) and sort order.

/// One column: its SQL type and how to move the value between an entity and SQLite.
struct DbColumn<E> {
    let name: String
    let sqlType: String
    let get: (E) -> SqlValue
    let set: (inout E, SqlValue) -> Void

    init(_ n: String, _ p: WritableKeyPath<E, Int>) {
        (name, sqlType) = (n, "INTEGER NOT NULL")
        get = { .int($0[keyPath: p]) }
        set = { $0[keyPath: p] = $1.intValue ?? 0 }
    }
    init(_ n: String, _ p: WritableKeyPath<E, Int?>) {
        (name, sqlType) = (n, "INTEGER")
        get = { $0[keyPath: p].map(SqlValue.int) ?? .null }
        set = { $0[keyPath: p] = $1.intValue }
    }
    init(_ n: String, _ p: WritableKeyPath<E, String>) {
        (name, sqlType) = (n, "TEXT NOT NULL")
        get = { .text($0[keyPath: p]) }
        set = { $0[keyPath: p] = $1.textValue ?? "" }
    }
    init(_ n: String, _ p: WritableKeyPath<E, String?>) {
        (name, sqlType) = (n, "TEXT")
        get = { $0[keyPath: p].map(SqlValue.text) ?? .null }
        set = { $0[keyPath: p] = $1.textValue }
    }
    init(_ n: String, _ p: WritableKeyPath<E, Bool>) {
        (name, sqlType) = (n, "INTEGER NOT NULL")
        get = { .int($0[keyPath: p] ? 1 : 0) }
        set = { $0[keyPath: p] = $1.intValue == 1 }
    }
    init(_ n: String, _ p: WritableKeyPath<E, Bool?>) {
        (name, sqlType) = (n, "INTEGER")
        get = { $0[keyPath: p].map { .int($0 ? 1 : 0) } ?? .null }
        set = { $0[keyPath: p] = $1.intValue.map { $0 == 1 } }
    }
}

protocol DbRow {
    associatedtype Key: Hashable
    static var table: String { get }
    /// The first column is the primary key.
    static var columns: [DbColumn<Self>] { get }
    static var blank: Self { get }
    static func order(_ a: Self, _ b: Self) -> ComparisonResult
    var key: Key { get }
    /// Takes over the id SQLite generated; only for tables with AUTOINCREMENT ids.
    mutating func assignId(_ id: Int)
    static var autoIncrement: Bool { get }
}

extension AccountEntity: DbRow {
    static let table = "accounts"
    static let autoIncrement = true
    static let columns: [DbColumn<Self>] = [
        .init("id", \.id), .init("name", \.name), .init("accountType", \.accountType), .init("initialBalanceCents", \.initialBalanceCents),
        .init("iconKey", \.iconKey), .init("colorHex", \.colorHex), .init("sortOrder", \.sortOrder),
        .init("balanceAnchorCents", \.balanceAnchorCents), .init("balanceAnchorDateKey", \.balanceAnchorDateKey),
        .init("balanceAnchorMillis", \.balanceAnchorMillis), .init("balanceAnchorSource", \.balanceAnchorSource),
    ]
    static var blank: Self { .init(name: "") }
    static func order(_ a: Self, _ b: Self) -> ComparisonResult { compare(a.sortOrder, b.sortOrder).then(compare(a.id, b.id)) }
    var key: Int { id }
    mutating func assignId(_ newId: Int) { id = newId }
}

extension CategoryEntity: DbRow {
    static let table = "categories"
    static let autoIncrement = true
    static let columns: [DbColumn<Self>] = [
        .init("id", \.id), .init("name", \.name), .init("iconKey", \.iconKey), .init("colorHex", \.colorHex), .init("isIncome", \.isIncome),
        .init("isDefault", \.isDefault), .init("budgetPeriod", \.budgetPeriod), .init("sortOrder", \.sortOrder),
    ]
    static var blank: Self { .init(name: "") }
    static func order(_ a: Self, _ b: Self) -> ComparisonResult { compare(a.isIncome, b.isIncome).then(compare(a.sortOrder, b.sortOrder)).then(compare(a.name, b.name)).then(compare(a.id, b.id)) }
    var key: Int { id }
    mutating func assignId(_ newId: Int) { id = newId }
}

extension BudgetEntity: DbRow {
    static let table = "budgets"
    static let autoIncrement = true
    static let columns: [DbColumn<Self>] = [
        .init("id", \.id), .init("name", \.name), .init("categoryId", \.categoryId), .init("limitCents", \.limitCents),
        .init("period", \.period), .init("iconKey", \.iconKey), .init("colorHex", \.colorHex),
    ]
    static var blank: Self { .init(name: "", categoryId: 0, limitCents: 0) }
    static func order(_ a: Self, _ b: Self) -> ComparisonResult { compare(a.period, b.period).then(compare(a.name, b.name)).then(compare(a.id, b.id)) }
    var key: Int { id }
    mutating func assignId(_ newId: Int) { id = newId }
}

extension BudgetAllocationEntity: DbRow {
    static let table = "budget_allocations"
    static let autoIncrement = true
    static let columns: [DbColumn<Self>] = [
        .init("id", \.id), .init("year", \.year), .init("targetYearMonth", \.targetYearMonth), .init("budgetId", \.budgetId),
        .init("amountCents", \.amountCents), .init("note", \.note), .init("createdAt", \.createdAt),
    ]
    static var blank: Self { .init(year: 0, budgetId: 0, amountCents: 0) }
    static func order(_ a: Self, _ b: Self) -> ComparisonResult { compare(b.createdAt, a.createdAt).then(compare(a.id, b.id)) }
    var key: Int { id }
    mutating func assignId(_ newId: Int) { id = newId }
}

extension FixedItemEntity: DbRow {
    static let table = "fixed_items"
    static let autoIncrement = true
    static let columns: [DbColumn<Self>] = [
        .init("id", \.id), .init("title", \.title), .init("type", \.type), .init("amountCents", \.amountCents), .init("interval", \.interval),
        .init("dayOfMonth", \.dayOfMonth), .init("categoryId", \.categoryId), .init("accountId", \.accountId),
        .init("isContract", \.isContract), .init("providerName", \.providerName), .init("cancellationNoticeDays", \.cancellationNoticeDays),
        .init("contractEndDate", \.contractEndDate), .init("isActive", \.isActive), .init("startYearMonth", \.startYearMonth),
        .init("tariffDetails", \.tariffDetails), .init("switchDisadvantages", \.switchDisadvantages),
        .init("bestTariffConfirmedAt", \.bestTariffConfirmedAt), .init("isCancelled", \.isCancelled),
        .init("cancellationNoticeMonths", \.cancellationNoticeMonths),
    ]
    static var blank: Self { .init(title: "", amountCents: 0) }
    static func order(_ a: Self, _ b: Self) -> ComparisonResult { compare(b.type, a.type).then(compare(a.title, b.title)).then(compare(a.id, b.id)) }
    var key: Int { id }
    mutating func assignId(_ newId: Int) { id = newId }
}

extension TransactionEntity: DbRow {
    static let table = "transactions"
    static let autoIncrement = true
    static let columns: [DbColumn<Self>] = [
        .init("id", \.id), .init("merchantName", \.merchantName), .init("rawPurpose", \.rawPurpose), .init("amountCents", \.amountCents),
        .init("type", \.type), .init("yearMonth", \.yearMonth), .init("dayOfMonth", \.dayOfMonth), .init("dateKey", \.dateKey),
        .init("accountId", \.accountId), .init("categoryId", \.categoryId), .init("fixedItemId", \.fixedItemId),
        .init("allocationMode", \.allocationMode), .init("spreadStartYearMonth", \.spreadStartYearMonth),
        .init("spreadMonthsCount", \.spreadMonthsCount), .init("incomeAllocationScope", \.incomeAllocationScope),
        .init("externalHash", \.externalHash), .init("linkedRefundTxId", \.linkedRefundTxId),
        .init("refundTargetYearMonth", \.refundTargetYearMonth), .init("isAutoGeneratedFixed", \.isAutoGeneratedFixed),
        .init("isHidden", \.isHidden), .init("isCategoryManual", \.isCategoryManual), .init("transferAccountId", \.transferAccountId),
        .init("isTransferReviewed", \.isTransferReviewed), .init("savingsGoalId", \.savingsGoalId), .init("createdAt", \.createdAt),
        .init("splitParentTxId", \.splitParentTxId), .init("costOfIncomeTxId", \.costOfIncomeTxId),
    ]
    static var blank: Self { .init(merchantName: "", amountCents: 0, yearMonth: "", dateKey: 0, accountId: 0) }
    static func order(_ a: Self, _ b: Self) -> ComparisonResult { compare(b.dateKey, a.dateKey).then(compare(b.id, a.id)) }
    var key: Int { id }
    mutating func assignId(_ newId: Int) { id = newId }
}

extension MerchantRuleEntity: DbRow {
    static let table = "merchant_rules"
    static let autoIncrement = true
    static let columns: [DbColumn<Self>] = [
        .init("id", \.id), .init("pattern", \.pattern), .init("displayNameOverride", \.displayNameOverride),
        .init("categoryId", \.categoryId), .init("linkedFixedItemId", \.linkedFixedItemId), .init("createdAt", \.createdAt),
    ]
    static var blank: Self { .init(pattern: "", categoryId: 0) }
    static func order(_ a: Self, _ b: Self) -> ComparisonResult { compare(a.pattern, b.pattern).then(compare(a.id, b.id)) }
    var key: Int { id }
    mutating func assignId(_ newId: Int) { id = newId }
}

extension MonthlySavingsEntity: DbRow {
    static let table = "monthly_savings"
    static let autoIncrement = false
    static let columns: [DbColumn<Self>] = [
        .init("yearMonth", \.yearMonth), .init("savedCents", \.savedCents), .init("targetAccountId", \.targetAccountId),
        .init("targetGoalId", \.targetGoalId), .init("confirmedAt", \.confirmedAt),
    ]
    static var blank: Self { .init(yearMonth: "", savedCents: 0) }
    static func order(_ a: Self, _ b: Self) -> ComparisonResult { compare(b.yearMonth, a.yearMonth) }
    var key: String { yearMonth }
    mutating func assignId(_ newId: Int) {  }
}

extension SavingsGoalEntity: DbRow {
    static let table = "savings_goals"
    static let autoIncrement = true
    static let columns: [DbColumn<Self>] = [
        .init("id", \.id), .init("name", \.name), .init("targetCents", \.targetCents), .init("currentCents", \.currentCents),
        .init("iconKey", \.iconKey), .init("colorHex", \.colorHex),
    ]
    static var blank: Self { .init(name: "", targetCents: 0) }
    static func order(_ a: Self, _ b: Self) -> ComparisonResult { compare(a.id, b.id) }
    var key: Int { id }
    mutating func assignId(_ newId: Int) { id = newId }
}

extension InsuranceCheckEntity: DbRow {
    static let table = "insurance_checks"
    static let autoIncrement = true
    static let columns: [DbColumn<Self>] = [
        .init("id", \.id), .init("insuranceType", \.insuranceType), .init("description", \.description),
        .init("recommendedPriority", \.recommendedPriority), .init("status", \.status), .init("linkedFixedItemId", \.linkedFixedItemId),
        .init("aiAssessment", \.aiAssessment), .init("aiSavingsHintCents", \.aiSavingsHintCents), .init("lastCheckedAt", \.lastCheckedAt),
    ]
    static var blank: Self { .init(insuranceType: "", description: "") }
    static func order(_ a: Self, _ b: Self) -> ComparisonResult { compare(a.id, b.id) }
    var key: Int { id }
    mutating func assignId(_ newId: Int) { id = newId }
}

extension UserLifeProfileEntity: DbRow {
    static let table = "user_life_profile"
    static let autoIncrement = false
    static let columns: [DbColumn<Self>] = [
        .init("id", \.id), .init("housingType", \.housingType), .init("employmentStatus", \.employmentStatus),
        .init("householdSize", \.householdSize), .init("hasCar", \.hasCar), .init("hasPets", \.hasPets),
        .init("livingAreaSqm", \.livingAreaSqm), .init("annualCarKm", \.annualCarKm),
    ]
    static var blank: Self { .init() }
    static func order(_ a: Self, _ b: Self) -> ComparisonResult { compare(a.id, b.id) }
    var key: Int { id }
    mutating func assignId(_ newId: Int) { id = newId }
}

extension TariffAlertEntity: DbRow {
    static let table = "tariff_alerts"
    static let autoIncrement = true
    static let columns: [DbColumn<Self>] = [
        .init("id", \.id), .init("fixedItemId", \.fixedItemId), .init("title", \.title), .init("summary", \.summary),
        .init("estimatedMonthlySavingsCents", \.estimatedMonthlySavingsCents), .init("createdAt", \.createdAt),
        .init("isDismissed", \.isDismissed),
    ]
    static var blank: Self { .init(title: "", summary: "") }
    static func order(_ a: Self, _ b: Self) -> ComparisonResult { compare(b.createdAt, a.createdAt).then(compare(a.id, b.id)) }
    var key: Int { id }
    mutating func assignId(_ newId: Int) { id = newId }
}

extension IouShareEntity: DbRow {
    static let table = "iou_shares"
    static let autoIncrement = true
    static let columns: [DbColumn<Self>] = [
        .init("id", \.id), .init("expenseTransactionId", \.expenseTransactionId), .init("personName", \.personName),
        .init("amountCents", \.amountCents), .init("isSettled", \.isSettled), .init("settledByTransactionId", \.settledByTransactionId),
        .init("settledAt", \.settledAt), .init("createdAt", \.createdAt),
    ]
    static var blank: Self { .init(expenseTransactionId: 0, personName: "", amountCents: 0) }
    static func order(_ a: Self, _ b: Self) -> ComparisonResult { compare(a.isSettled, b.isSettled).then(compare(b.createdAt, a.createdAt)).then(compare(a.id, b.id)) }
    var key: Int { id }
    mutating func assignId(_ newId: Int) { id = newId }
}
