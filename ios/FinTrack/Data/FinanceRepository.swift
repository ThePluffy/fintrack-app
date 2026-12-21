import Foundation

/// All rows of the app. Everything is kept in memory in the sort order of the screens and written through to SQLite.
/// Reads never fail. A failed write is remembered: `atomically` then rolls everything back, in SQLite and in memory.
@MainActor
final class FinanceRepository {
    /// In-memory copy of all tables; cheap to copy, so a failed transaction can be undone.
    struct Data {
        var accounts: [AccountEntity] = []
        var categories: [CategoryEntity] = []
        var budgets: [BudgetEntity] = []
        var budgetAllocations: [BudgetAllocationEntity] = []
        var fixedItems: [FixedItemEntity] = []
        var transactions: [TransactionEntity] = []
        var merchantRules: [MerchantRuleEntity] = []
        var monthlySavings: [MonthlySavingsEntity] = []
        var savingsGoals: [SavingsGoalEntity] = []
        var insuranceChecks: [InsuranceCheckEntity] = []
        var lifeProfiles: [UserLifeProfileEntity] = []
        var tariffAlerts: [TariffAlertEntity] = []
        var iouShares: [IouShareEntity] = []
    }

    /// Same schema as version 15 of the Android database.
    static let SCHEMA_VERSION = 15
    private let db: SQLiteDatabase
    private(set) var data = Data()
    private var depth = 0
    private var pendingError: Error?

    init(path: String?) throws {
        db = try SQLiteDatabase(path: path)
        let version = try db.run("PRAGMA user_version").first?.first?.intValue ?? 0
        if version > Self.SCHEMA_VERSION { throw SqlError(message: "Die Daten stammen aus einer neueren App-Version.") }
        try db.run("BEGIN IMMEDIATE")
        do {
            try createTables()
            try db.run("PRAGMA user_version = \(Self.SCHEMA_VERSION)")
            try db.run("COMMIT")
        } catch {
            _ = try? db.run("ROLLBACK")
            throw error
        }
        data = try loadAll()
    }

    private func createTables() throws {
        func create<E: DbRow>(_: E.Type) throws {
            let cols = E.columns.enumerated().map { i, c in
                let key = i == 0 ? (E.autoIncrement ? " PRIMARY KEY AUTOINCREMENT" : " PRIMARY KEY") : ""
                let type = i == 0 ? c.sqlType.replacing(" NOT NULL", "") + key + " NOT NULL" : c.sqlType
                return "`\(c.name)` \(type)"
            }
            try db.run("CREATE TABLE IF NOT EXISTS `\(E.table)` (\(cols.joined(separator: ", ")))")
        }
        try create(AccountEntity.self)
        try create(CategoryEntity.self)
        try create(BudgetEntity.self)
        try create(BudgetAllocationEntity.self)
        try create(FixedItemEntity.self)
        try create(TransactionEntity.self)
        try create(MerchantRuleEntity.self)
        try create(MonthlySavingsEntity.self)
        try create(SavingsGoalEntity.self)
        try create(InsuranceCheckEntity.self)
        try create(UserLifeProfileEntity.self)
        try create(TariffAlertEntity.self)
        try create(IouShareEntity.self)
        for c in ["expenseTransactionId", "settledByTransactionId"] {
            try db.run("CREATE INDEX IF NOT EXISTS `index_iou_shares_\(c)` ON `iou_shares` (`\(c)`)")
        }
    }

    private func loadAll() throws -> Data {
        func load<E: DbRow>(_: E.Type) throws -> [E] {
            let cols = E.columns
            return try db.run("SELECT \(cols.map { "`\($0.name)`" }.joined(separator: ", ")) FROM `\(E.table)`").map { row in
                var e = E.blank
                for (c, v) in zip(cols, row) { c.set(&e, v) }
                return e
            }.sorted { E.order($0, $1) == .orderedAscending }
        }
        return Data(
            accounts: try load(AccountEntity.self), categories: try load(CategoryEntity.self), budgets: try load(BudgetEntity.self),
            budgetAllocations: try load(BudgetAllocationEntity.self), fixedItems: try load(FixedItemEntity.self),
            transactions: try load(TransactionEntity.self), merchantRules: try load(MerchantRuleEntity.self),
            monthlySavings: try load(MonthlySavingsEntity.self), savingsGoals: try load(SavingsGoalEntity.self),
            insuranceChecks: try load(InsuranceCheckEntity.self), lifeProfiles: try load(UserLifeProfileEntity.self),
            tariffAlerts: try load(TariffAlertEntity.self), iouShares: try load(IouShareEntity.self))
    }

    // MARK: Atomic writes

    /// Runs several writes as one transaction: all or nothing. Nested calls join the outer transaction.
    @discardableResult
    func atomically<T>(_ block: () throws -> T) throws -> T {
        if depth > 0 {
            do { return try block() } catch {
                // The outer transaction must not commit half of an inner one, even if the caller swallows the error
                pendingError = pendingError ?? error
                throw error
            }
        }
        let snapshot = data
        pendingError = nil
        try db.run("BEGIN IMMEDIATE")
        depth = 1
        defer { depth = 0; pendingError = nil }
        do {
            let result = try block()
            if let pendingError { throw pendingError }
            try db.run("COMMIT")
            return result
        } catch {
            if db.isInTransaction { _ = try? db.run("ROLLBACK") }
            data = snapshot
            throw error
        }
    }

    /// A write outside `atomically` is its own transaction; the error is kept for the caller to check.
    private(set) var lastWriteError: Error?
    private func write(_ body: () throws -> Void) {
        if depth > 0 {
            if pendingError != nil { return }
            do { try body() } catch { pendingError = error }
        } else {
            lastWriteError = nil
            do { try atomically(body) } catch { lastWriteError = error }
        }
    }

    @discardableResult
    private func upsert<E: DbRow>(_ entities: [E], _ path: WritableKeyPath<Data, [E]>) -> [Int] {
        var ids: [Int] = []
        if entities.isEmpty { return ids }
        write {
            let cols = E.columns
            let sql = "INSERT OR REPLACE INTO `\(E.table)` (\(cols.map { "`\($0.name)`" }.joined(separator: ", "))) VALUES (\(cols.map { _ in "?" }.joined(separator: ", ")))"
            var stored: [E] = []
            for var e in entities {
                var values = cols.map { $0.get(e) }
                // Id 0 means "new": SQLite generates the next one
                let isNew = E.autoIncrement && values[0].intValue == 0
                if isNew { values[0] = .null }
                try db.run(sql, values)
                if isNew { e.assignId(db.lastInsertId) }
                ids.append((e.key as? Int) ?? 0)
                stored.append(e)
            }
            if stored.count == 1 {
                let e = stored[0]
                if let i = data[keyPath: path].firstIndex(where: { $0.key == e.key }) { data[keyPath: path].remove(at: i) }
                var lo = 0, hi = data[keyPath: path].count
                while lo < hi {
                    let mid = (lo + hi) / 2
                    if E.order(data[keyPath: path][mid], e) == .orderedAscending { lo = mid + 1 } else { hi = mid }
                }
                data[keyPath: path].insert(e, at: lo)
            } else {
                var last: [E.Key: E] = [:]
                for e in stored { last[e.key] = e }
                data[keyPath: path] = (data[keyPath: path].filter { last[$0.key] == nil } + last.values)
                    .sorted { E.order($0, $1) == .orderedAscending }
            }
        }
        // After a failed write the ids are never used: the whole transaction is rolled back
        return ids.count == entities.count ? ids : entities.map { _ in 0 }
    }
    private func delete<E: DbRow>(_ path: WritableKeyPath<Data, [E]>, where match: (E) -> Bool) {
        let doomed = data[keyPath: path].filter(match)
        if doomed.isEmpty { return }
        write {
            for e in doomed { try db.run("DELETE FROM `\(E.table)` WHERE `\(E.columns[0].name)` = ?", [E.columns[0].get(e)]) }
            let keys = Set(doomed.map(\.key))
            data[keyPath: path].removeAll { keys.contains($0.key) }
        }
    }
    private func clear<E: DbRow>(_ path: WritableKeyPath<Data, [E]>) {
        write {
            try db.run("DELETE FROM `\(E.table)`")
            data[keyPath: path] = []
        }
    }

    // MARK: Reads

    var accounts: [AccountEntity] { data.accounts }
    var categories: [CategoryEntity] { data.categories }
    var budgets: [BudgetEntity] { data.budgets }
    var budgetAllocations: [BudgetAllocationEntity] { data.budgetAllocations }
    var fixedItems: [FixedItemEntity] { data.fixedItems }
    var transactions: [TransactionEntity] { data.transactions }
    var merchantRules: [MerchantRuleEntity] { data.merchantRules }
    var monthlySavings: [MonthlySavingsEntity] { data.monthlySavings }
    var savingsGoals: [SavingsGoalEntity] { data.savingsGoals }
    var insuranceChecks: [InsuranceCheckEntity] { data.insuranceChecks }
    var lifeProfile: UserLifeProfileEntity { data.lifeProfiles.first ?? UserLifeProfileEntity() }
    var allTariffAlerts: [TariffAlertEntity] { data.tariffAlerts }
    var activeTariffAlerts: [TariffAlertEntity] { data.tariffAlerts.filter { !$0.isDismissed } }
    var iouShares: [IouShareEntity] { data.iouShares }
    func iouSharesForExpense(_ id: Int) -> [IouShareEntity] { data.iouShares.filter { $0.expenseTransactionId == id }.sortedByKey(\.id) }
    var allExternalHashes: Set<String> { Set(data.transactions.compactMap(\.externalHash)) }
    func transaction(_ id: Int) -> TransactionEntity? { data.transactions.first { $0.id == id } }

    // MARK: Writes

    @discardableResult func upsertAccount(_ e: AccountEntity) -> Int { upsert([e], \.accounts)[0] }
    func deleteAccount(_ e: AccountEntity) { delete(\.accounts) { $0.id == e.id } }
    @discardableResult func upsertCategory(_ e: CategoryEntity) -> Int { upsert([e], \.categories)[0] }
    func upsertCategories(_ e: [CategoryEntity]) { upsert(e, \.categories) }
    func deleteCategory(_ e: CategoryEntity) { delete(\.categories) { $0.id == e.id } }
    @discardableResult func upsertBudget(_ e: BudgetEntity) -> Int { upsert([e], \.budgets)[0] }
    func deleteBudget(_ e: BudgetEntity) { delete(\.budgets) { $0.id == e.id } }
    @discardableResult func upsertBudgetAllocation(_ e: BudgetAllocationEntity) -> Int { upsert([e], \.budgetAllocations)[0] }
    func deleteBudgetAllocation(_ e: BudgetAllocationEntity) { delete(\.budgetAllocations) { $0.id == e.id } }
    @discardableResult func upsertFixedItem(_ e: FixedItemEntity) -> Int { upsert([e], \.fixedItems)[0] }
    func deleteFixedItem(_ e: FixedItemEntity) { delete(\.fixedItems) { $0.id == e.id } }
    @discardableResult func upsertTransaction(_ e: TransactionEntity) -> Int { upsert([e], \.transactions)[0] }
    @discardableResult func insertTransactions(_ e: [TransactionEntity]) -> [Int] { upsert(e, \.transactions) }
    func deleteTransaction(_ e: TransactionEntity) { deleteTransactionById(e.id) }
    func deleteTransactionById(_ id: Int) { delete(\.transactions) { $0.id == id } }
    @discardableResult func upsertMerchantRule(_ e: MerchantRuleEntity) -> Int { upsert([e], \.merchantRules)[0] }
    func deleteMerchantRule(_ e: MerchantRuleEntity) { delete(\.merchantRules) { $0.id == e.id } }
    func upsertMonthlySavings(_ e: MonthlySavingsEntity) { upsert([e], \.monthlySavings) }
    func deleteMonthlySavings(_ yearMonth: String) { delete(\.monthlySavings) { $0.yearMonth == yearMonth } }
    @discardableResult func upsertSavingsGoal(_ e: SavingsGoalEntity) -> Int { upsert([e], \.savingsGoals)[0] }
    func deleteSavingsGoal(_ e: SavingsGoalEntity) { delete(\.savingsGoals) { $0.id == e.id } }
    @discardableResult func upsertInsuranceCheck(_ e: InsuranceCheckEntity) -> Int { upsert([e], \.insuranceChecks)[0] }
    func upsertLifeProfile(_ e: UserLifeProfileEntity) { upsert([e.copy { $0.id = 1 }], \.lifeProfiles) }
    @discardableResult func upsertTariffAlert(_ e: TariffAlertEntity) -> Int { upsert([e], \.tariffAlerts)[0] }
    func dismissTariffAlert(_ id: Int) { dismissTariffAlerts { $0.id == id } }
    func dismissTariffAlertsOf(_ fixedItemId: Int) { dismissTariffAlerts { $0.fixedItemId == fixedItemId } }
    private func dismissTariffAlerts(_ match: (TariffAlertEntity) -> Bool) {
        upsert(data.tariffAlerts.filter { match($0) && !$0.isDismissed }.map { a in a.copy { $0.isDismissed = true } }, \.tariffAlerts)
    }
    @discardableResult func upsertIouShare(_ e: IouShareEntity) -> Int { upsert([e], \.iouShares)[0] }
    @discardableResult func upsertIouShares(_ e: [IouShareEntity]) -> [Int] { upsert(e, \.iouShares) }
    func deleteIouShare(_ e: IouShareEntity) { delete(\.iouShares) { $0.id == e.id } }
    func deleteIouSharesForExpense(_ id: Int) { delete(\.iouShares) { $0.expenseTransactionId == id } }

    /// Auto-generated Fixposten bookings are only hidden: the stored hash tells that this month was handled, a really
    /// deleted one came back on every app start. Returns true if the booking was kept hidden.
    func deleteTransactionByUser(_ tx: TransactionEntity) -> Bool {
        let keep = tx.isAutoGeneratedFixed && tx.fixedItemId != nil && !tx.externalHash.isNullOrBlank
        if keep { upsertTransaction(tx.copy { $0.isHidden = true }) } else { deleteTransaction(tx) }
        return keep
    }

    /// Updates the still visible alert for the same contract instead of adding another one.
    @discardableResult
    func upsertActiveTariffAlert(_ alert: TariffAlertEntity) -> Int {
        let existing = activeTariffAlerts.first { c in
            alert.fixedItemId != nil ? c.fixedItemId == alert.fixedItemId : c.fixedItemId == nil && c.title.equalsIgnoreCase(alert.title)
        }
        return upsertTariffAlert(alert.copy { $0.id = existing?.id ?? alert.id })
    }

    /// Deletes a category; its bookings, Fixposten, rules and budgets move to another one.
    func deleteCategoryAndReassign(_ category: CategoryEntity, _ targetId: Int) {
        if category.id == targetId { return }
        write {
            upsert(transactions.filter { $0.categoryId == category.id }.map { t in t.copy { $0.categoryId = targetId } }, \.transactions)
            upsert(fixedItems.filter { $0.categoryId == category.id }.map { t in t.copy { $0.categoryId = targetId } }, \.fixedItems)
            upsert(merchantRules.filter { $0.categoryId == category.id }.map { t in t.copy { $0.categoryId = targetId } }, \.merchantRules)
            let targetPeriod = categories.first { $0.id == targetId }?.budgetPeriod
            var byPeriod = budgets.filter { $0.categoryId == targetId }.associateBy(\.period)
            for old in budgets.filter({ $0.categoryId == category.id }) {
                let period = targetPeriod ?? old.period
                if let target = byPeriod[period] {
                    let merged = target.copy { $0.limitCents += old.limitCents }
                    upsertBudget(merged)
                    byPeriod[period] = merged
                    upsert(budgetAllocations.filter { $0.budgetId == old.id }.map { a in a.copy { $0.budgetId = target.id } }, \.budgetAllocations)
                    deleteBudget(old)
                } else {
                    let moved = old.copy { $0.categoryId = targetId; $0.period = period }
                    upsertBudget(moved)
                    byPeriod[period] = moved
                }
            }
            deleteCategory(category)
        }
    }

    func clearTransactionsOnly() {
        write { clear(\.iouShares); clear(\.transactions) }
    }
    private func clearAllTables() {
        clear(\.iouShares)
        clear(\.transactions)
        clear(\.budgetAllocations)
        clear(\.budgets)
        clear(\.fixedItems)
        clear(\.merchantRules)
        clear(\.monthlySavings)
        clear(\.savingsGoals)
        clear(\.insuranceChecks)
        clear(\.lifeProfiles)
        clear(\.tariffAlerts)
        clear(\.accounts)
        clear(\.categories)
    }
    func clearAllAndReseed() {
        write { clearAllTables(); initializeDefaults() }
    }
    func restoreFullSnapshot(_ p: FullBackupPayload) {
        write {
            clearAllTables()
            upsert(p.accounts, \.accounts)
            upsert(p.categories, \.categories)
            upsert(p.budgets, \.budgets)
            upsert(p.allocations, \.budgetAllocations)
            upsert(p.fixedItems, \.fixedItems)
            upsert(p.transactions, \.transactions)
            upsert(p.iouShares, \.iouShares)
            upsert(p.rules, \.merchantRules)
            upsert(p.monthlySavings, \.monthlySavings)
            upsert(p.savingsGoals, \.savingsGoals)
            upsert(p.insuranceChecks, \.insuranceChecks)
            if let l = p.lifeProfile { upsertLifeProfile(l) }
            upsert(p.tariffAlerts, \.tariffAlerts)
            initializeDefaults()
        }
    }
    func fullSnapshot() -> FullBackupPayload {
        FullBackupPayload(
            accounts: accounts, categories: categories, budgets: budgets, allocations: budgetAllocations, fixedItems: fixedItems,
            transactions: transactions, rules: merchantRules, monthlySavings: monthlySavings, savingsGoals: savingsGoals,
            insuranceChecks: insuranceChecks, lifeProfile: lifeProfile, tariffAlerts: allTariffAlerts, iouShares: iouShares)
    }

    /// Deletes a Fixposten together with its auto-generated placeholder bookings (used by undo).
    func deleteFixedItemWithAutoPlaceholders(_ item: FixedItemEntity) {
        write {
            delete(\.transactions) { $0.isAutoGeneratedFixed && $0.fixedItemId == item.id }
            deleteFixedItem(item)
        }
    }

    /// Records the due Fixposten of a month; a deterministic hash makes sure they are never duplicated.
    @discardableResult
    func ensureAutoFixedTransactionsForMonth(_ yearMonth: String) -> Int {
        // No retroactive bookings before the start and none after the end of a contract
        let due = fixedItems.filter { FixedItemCalculations.isFixedItemActiveInMonth($0, yearMonth) }
        guard !due.isEmpty, let defaultAccountId = accounts.first?.id else { return 0 }
        let hashes = allExternalHashes
        let linked = Dictionary(grouping: transactions.filter { $0.fixedItemId != nil }, by: { $0.fixedItemId! })
        var new: [TransactionEntity] = []
        for fixed in due {
            let hash = "auto_fixed_\(fixed.id)_\(yearMonth)"
            let amount = fixed.monthlyEquivalentCents()
            if hashes.contains(hash) || amount <= 0 { continue }
            // A real booking in this month, or one spread over it, already covers the cost
            if (linked[fixed.id] ?? []).contains(where: {
                $0.yearMonth == yearMonth || (!$0.isAutoGeneratedFixed
                    && (BookingImpactCalculations.expenseImpactForMonth($0, yearMonth) > 0 || BookingImpactCalculations.incomeImpactForMonth($0, yearMonth) > 0))
            }) { continue }
            let day = fixed.dayOfMonth.coerceIn(1, DateUtils.daysInMonth(yearMonth))
            new.append(TransactionEntity(
                merchantName: fixed.title, rawPurpose: autoFixedPurpose(fixed.interval), amountCents: amount,
                type: fixed.type == FixedItemType.INCOME ? TransactionType.INCOME : TransactionType.EXPENSE, yearMonth: yearMonth,
                dayOfMonth: day, dateKey: DateUtils.makeDateKey(yearMonth, day), accountId: fixed.accountId ?? defaultAccountId,
                categoryId: fixed.categoryId, fixedItemId: fixed.id, spreadStartYearMonth: yearMonth, externalHash: hash, isAutoGeneratedFixed: true))
        }
        insertTransactions(new)
        return new.count
    }

    /// Runs on every app start: only an empty table is filled, so deleted or renamed defaults don't come back.
    func initializeDefaults() {
        write {
            if categories.isEmpty { upsert(Self.defaultCategories, \.categories) }
            if insuranceChecks.isEmpty { upsert(Self.defaultInsurances, \.insuranceChecks) }
            if data.lifeProfiles.isEmpty { upsertLifeProfile(UserLifeProfileEntity()) }
        }
    }
    private static func cat(_ name: String, _ icon: String, _ color: String, _ order: Int, income: Bool = false, annual: Bool = false) -> CategoryEntity {
        CategoryEntity(name: name, iconKey: icon, colorHex: color, isIncome: income, isDefault: true,
                       budgetPeriod: annual ? BudgetPeriod.ANNUAL : BudgetPeriod.MONTHLY, sortOrder: order)
    }
    private static let defaultCategories = [
        cat("Lebensmittel", "shopping_cart", "#10B981", 0), cat("Wohnen", "home", "#857AF5", 1), cat("Shopping", "shopping_bag", "#EC4899", 2),
        cat("Essen & Trinken", "restaurant", "#F59E0B", 3), cat("Mobilität", "directions_car", "#3B82F6", 4),
        cat("Versicherungen", "shield", "#6366F1", 5), cat("Internet & Mobilfunk", "wifi", "#06B6D4", 6),
        cat("Abos & Streaming", "subscriptions", "#A855F7", 7), cat("Elektronik", "devices", "#0EA5E9", 8),
        cat("Urlaub", "flight", "#14B8A6", 9, annual: true), cat("Freizeit & Sport", "fitness_center", "#F97316", 10),
        cat("Drogerie", "spa", "#84CC16", 11), cat("Gesundheit", "local_hospital", "#EF4444", 12), cat("Sonstiges", "category", "#64748B", 13),
        cat("Einkommen", "payments", "#059669", 0, income: true), cat("Zinsen", "trending_up", "#10B981", 1, income: true, annual: true),
        cat("Förderung & Stipendium", "school", "#00A89D", 2, income: true), cat("Nebeneinkommen", "work", "#34D3C5", 3, income: true),
    ]
    private static let defaultInsurances = [
        InsuranceCheckEntity(insuranceType: "Privathaftpflicht", description: "Schützt vor hohen Schadensersatzforderungen im Alltag.",
                             recommendedPriority: InsurancePriority.ESSENTIAL),
        InsuranceCheckEntity(insuranceType: "Krankenversicherung", description: "Gesetzliche oder private Absicherung – Zusatzbeitrag prüfen.",
                             recommendedPriority: InsurancePriority.ESSENTIAL),
        InsuranceCheckEntity(insuranceType: "Berufsunfähigkeit", description: "Sichert dein Einkommen bei längerer Krankheit ab."),
        InsuranceCheckEntity(insuranceType: "Hausratversicherung", description: "Schützt Möbel & Elektronik in deiner Wohnung."),
        InsuranceCheckEntity(insuranceType: "KFZ-Versicherung", description: "Pflicht bei eigenem Auto – jährlicher Tarifvergleich lohnt sich.",
                             recommendedPriority: InsurancePriority.OPTIONAL),
        InsuranceCheckEntity(insuranceType: "Auslandsreisekrankenversicherung", description: "Günstiger Schutz für Urlaube außerhalb Deutschlands."),
    ]

    // MARK: Savings goals

    /// What each savings-goal income credits to its goal after its costs.
    private static func goalCredits(_ incomeIds: Set<Int>, _ txs: [TransactionEntity]) -> [Int: [Int]] {
        let costs = IouAndLinkedCostCalculations.buildLinkedCostMaps(txs).costByIncome
        var out: [Int: [Int]] = [:]
        for t in txs where incomeIds.contains(t.id) && !t.isHidden && t.type == TransactionType.INCOME {
            let net = IouAndLinkedCostCalculations.netGoalCreditCents(t, costs)
            if let g = t.savingsGoalId, net > 0 { out[t.id] = [g, net] }
        }
        return out
    }

    /// Moves savings-goal progress along with changed bookings, each given as (previous, updated) with nil for "not
    /// there". Works whether the changes are already written or not. Returns the goals as they were, for undo.
    @discardableResult
    func syncSavingsGoalsForChanges(_ changes: [(TransactionEntity?, TransactionEntity?)]) -> [SavingsGoalEntity] {
        let relevant = changes.filter { $0.0 != $0.1 }
        let ids = Set(relevant.flatMap { [$0.0, $0.1] }.compactMap { $0 }.flatMap { tx in
            [tx.type == TransactionType.INCOME && tx.id != 0 ? tx.id : nil, tx.costOfIncomeTxId].compactMap { $0 }
        })
        if ids.isEmpty { return [] }
        var before = transactions.associateBy(\.id)
        var after = before
        for (old, new) in relevant {
            let id = (new ?? old)!.id
            before[id] = old
            after[id] = new
        }
        let oldCredits = Self.goalCredits(ids, Array(before.values)), newCredits = Self.goalCredits(ids, Array(after.values))
        if oldCredits == newCredits { return [] }
        var deltas: [Int: Int] = [:]
        for c in oldCredits.values { deltas[c[0], default: 0] -= c[1] }
        for c in newCredits.values { deltas[c[0], default: 0] += c[1] }
        return savingsGoals.filter { (deltas[$0.id] ?? 0) != 0 }.map { goal in
            upsertSavingsGoal(goal.copy { $0.currentCents = ($0.currentCents + deltas[goal.id]!).atLeast(0) })
            return goal
        }
    }
}
