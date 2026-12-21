import Foundation

struct FullBackupPayload: Equatable {
    var accounts: [AccountEntity]
    var categories: [CategoryEntity]
    var budgets: [BudgetEntity]
    var allocations: [BudgetAllocationEntity]
    var fixedItems: [FixedItemEntity]
    var transactions: [TransactionEntity]
    var rules: [MerchantRuleEntity]
    var monthlySavings: [MonthlySavingsEntity]
    var savingsGoals: [SavingsGoalEntity]
    var insuranceChecks: [InsuranceCheckEntity]
    var lifeProfile: UserLifeProfileEntity?
    var tariffAlerts: [TariffAlertEntity] = []
    var iouShares: [IouShareEntity] = []
}

/// A JSON file that is no usable FinTrack backup; the message is meant for the user.
struct BackupFormatException: LocalizedError, Equatable {
    var message: String
    var errorDescription: String? { message }
}

/// A JSON object read with the coercions of Android's org.json, so both apps accept the same files.
struct JSONObj {
    let d: [String: Any]
    init(_ d: [String: Any]) { self.d = d }
    init(text: String) throws {
        let t = text.replacing("\u{FEFF}", "")
        guard let o = try? JSONSerialization.jsonObject(with: Data(t.utf8)) as? [String: Any] else {
            throw BackupFormatException(message: "Die Datei ist kein gültiges JSON-Backup.")
        }
        d = o
    }
    static func isBool(_ v: Any?) -> Bool { (v as? NSNumber).map { CFGetTypeID($0) == CFBooleanGetTypeID() } ?? false }

    func has(_ k: String) -> Bool { d[k] != nil }
    func isNull(_ k: String) -> Bool { d[k] is NSNull }
    private func int(_ k: String) -> Int? {
        guard let v = d[k], !Self.isBool(v) else { return nil }
        if let n = v as? NSNumber { return CFNumberIsFloatType(n) ? Self.clamp(n.doubleValue) : n.intValue }
        if let s = v as? String { return s.toIntOrNull() ?? Double(s.trimmed).flatMap(Self.clamp) }
        return nil
    }
    private static func clamp(_ x: Double) -> Int? { x.isFinite && abs(x) < 9e18 ? Int(x) : nil }
    func optInt(_ k: String, _ def: Int = 0) -> Int { int(k) ?? def }
    func optIntOrNull(_ k: String) -> Int? { !has(k) || isNull(k) ? nil : optInt(k) }
    func getInt(_ k: String) throws -> Int {
        guard let v = int(k) else { throw BackupFormatException(message: "Das Backup ist beschädigt (Wert für \(k) fehlt).") }
        return v
    }
    private func bool(_ k: String) -> Bool? {
        if Self.isBool(d[k]) { return d[k] as? Bool }
        switch (d[k] as? String)?.lowercased() {
        case "true": return true
        case "false": return false
        default: return nil
        }
    }
    func optBool(_ k: String, _ def: Bool = false) -> Bool { bool(k) ?? def }
    func optBoolOrNull(_ k: String) -> Bool? { !has(k) || isNull(k) ? nil : optBool(k) }
    func optString(_ k: String, _ def: String = "") -> String {
        guard let v = d[k], !(v is NSNull) else { return def }
        if let s = v as? String { return s }
        if Self.isBool(v) { return (v as? Bool) == true ? "true" : "false" }
        if let n = v as? NSNumber { return n.stringValue }
        return (try? JSONSerialization.data(withJSONObject: v)).flatMap { String(data: $0, encoding: .utf8) } ?? def
    }
    func optStringOrNull(_ k: String) -> String? { !has(k) || isNull(k) ? nil : optString(k) }
    func getString(_ k: String) throws -> String {
        guard has(k), !isNull(k) else { throw BackupFormatException(message: "Das Backup ist beschädigt (Text für \(k) fehlt).") }
        return optString(k)
    }
    func optObject(_ k: String) -> JSONObj? { (d[k] as? [String: Any]).map(JSONObj.init) }
    func optArray(_ k: String) -> [Any]? { d[k] as? [Any] }
    func optDouble(_ k: String, _ def: Double = 0) -> Double {
        if Self.isBool(d[k]) { return def }
        return (d[k] as? NSNumber)?.doubleValue ?? (d[k] as? String).flatMap(Double.init) ?? def
    }
    func objects(_ k: String) -> [JSONObj] { (optArray(k) ?? []).compactMap { ($0 as? [String: Any]).map(JSONObj.init) } }

    /// The objects of an array (missing: none), each turned into a row; nil leaves an object out.
    func mapObjects<T>(_ k: String, _ parse: (JSONObj, Int) throws -> T?) throws -> [T] {
        try (optArray(k) ?? []).enumerated().compactMap { i, v in
            guard let o = v as? [String: Any] else {
                throw BackupFormatException(message: "Das Backup ist beschädigt (Eintrag ohne Inhalt).")
            }
            return try parse(JSONObj(o), i)
        }
    }
}

/// The JSON backup (same format as the Android app, in both directions) and the CSV export.
enum BackupSerializer {
    /// Version of the JSON backup this app writes; files of a newer version are refused instead of half read.
    static let BACKUP_FORMAT_VERSION = 1
    private static let knownAllocationModes: Set<String> = [
        ExpenseAllocationMode.SINGLE_MONTH, ExpenseAllocationMode.ANNUAL_SPREAD, ExpenseAllocationMode.CUSTOM_RANGE,
    ]
    private static func orNull(_ v: Any?) -> Any { v ?? NSNull() }

    static func resolveRestoredCategoryBudgetPeriod(
        rawBudgetPeriod: String?, categoryId: Int, categoryName: String, annualBudgetCatIds: Set<Int>
    ) -> String {
        if !rawBudgetPeriod.isNullOrBlank { return rawBudgetPeriod == BudgetPeriod.ANNUAL ? BudgetPeriod.ANNUAL : BudgetPeriod.MONTHLY }
        let lower = categoryName.trimmed.lowercased()
        return annualBudgetCatIds.contains(categoryId) || lower == "urlaub" || lower == "zinsen" ? BudgetPeriod.ANNUAL : BudgetPeriod.MONTHLY
    }

    static func exportTransactionsCsv(_ transactions: [TransactionEntity], _ accounts: [AccountEntity], _ categories: [CategoryEntity]) -> String {
        let accMap = accounts.associateBy(\.id), catMap = categories.associateBy(\.id)
        func cell(_ raw: String) -> String { String(raw.unicodeScalars.map { c -> Character in
            switch c {
            case ";": ","
            case "\r", "\n": " "
            case "\"": "'"
            default: Character(c)
            }
        }) }
        // Without the UTF-8 BOM, Excel shows broken umlauts
        var sb = "\u{FEFF}Datum;Händler;Betrag_EUR;Typ;Konto;Kategorie;Verteilung;Originaltext\n"
        for tx in transactions where !tx.isHidden {
            let negative = tx.type == TransactionType.EXPENSE || (tx.type == TransactionType.TRANSFER && !tx.isTransferCounterpart)
            let signed = negative ? -tx.amountCents : tx.amountCents
            let amount = "\(signed < 0 ? "-" : "")\(abs(signed) / 100),\(String(abs(signed) % 100).padStart(2, "0"))"
            sb += [
                DateUtils.formatDateGerman(tx.dateKey), cell(tx.merchantName), amount, tx.type, cell((accMap[tx.accountId]?.name).orEmpty),
                cell(tx.categoryId.flatMap { catMap[$0]?.name }.orEmpty), tx.allocationMode, cell(tx.rawPurpose),
            ].joined(separator: ";") + "\n"
        }
        return sb
    }

    static func exportFullJson(_ payload: FullBackupPayload) -> String {
        var root: [String: Any] = ["version": BACKUP_FORMAT_VERSION, "exportedAt": nowMillis()]
        root["accounts"] = payload.accounts.map { e -> [String: Any] in
            var o: [String: Any] = [:]
            o["id"] = e.id
            o["name"] = e.name
            o["accountType"] = e.accountType
            o["initialBalanceCents"] = e.initialBalanceCents
            o["iconKey"] = e.iconKey
            o["colorHex"] = e.colorHex
            o["sortOrder"] = e.sortOrder
            if let v = e.balanceAnchorCents { o["balanceAnchorCents"] = v }
            o["balanceAnchorDateKey"] = e.balanceAnchorDateKey
            o["balanceAnchorMillis"] = e.balanceAnchorMillis
            o["balanceAnchorSource"] = e.balanceAnchorSource
            return o
        }
        root["categories"] = payload.categories.map { e -> [String: Any] in
            var o: [String: Any] = [:]
            o["id"] = e.id
            o["name"] = e.name
            o["iconKey"] = e.iconKey
            o["colorHex"] = e.colorHex
            o["isIncome"] = e.isIncome
            o["isDefault"] = e.isDefault
            o["budgetPeriod"] = e.budgetPeriod
            o["sortOrder"] = e.sortOrder
            return o
        }
        root["budgets"] = payload.budgets.map { e -> [String: Any] in
            var o: [String: Any] = [:]
            o["id"] = e.id
            o["name"] = e.name
            o["categoryId"] = e.categoryId
            o["limitCents"] = e.limitCents
            o["period"] = e.period
            o["iconKey"] = e.iconKey
            o["colorHex"] = e.colorHex
            return o
        }
        root["allocations"] = payload.allocations.map { e -> [String: Any] in
            var o: [String: Any] = [:]
            o["id"] = e.id
            o["year"] = e.year
            o["targetYearMonth"] = e.targetYearMonth
            o["budgetId"] = e.budgetId
            o["amountCents"] = e.amountCents
            o["note"] = e.note
            o["createdAt"] = e.createdAt
            return o
        }
        root["fixedItems"] = payload.fixedItems.map { e -> [String: Any] in
            var o: [String: Any] = [:]
            o["id"] = e.id
            o["title"] = e.title
            o["type"] = e.type
            o["amountCents"] = e.amountCents
            o["interval"] = e.interval
            o["dayOfMonth"] = e.dayOfMonth
            o["categoryId"] = orNull(e.categoryId)
            o["accountId"] = orNull(e.accountId)
            o["isContract"] = e.isContract
            o["providerName"] = e.providerName
            o["cancellationNoticeDays"] = e.cancellationNoticeDays
            o["contractEndDate"] = e.contractEndDate
            o["isActive"] = e.isActive
            o["startYearMonth"] = e.startYearMonth
            o["tariffDetails"] = e.tariffDetails
            o["switchDisadvantages"] = e.switchDisadvantages
            o["bestTariffConfirmedAt"] = e.bestTariffConfirmedAt
            o["isCancelled"] = e.isCancelled
            o["cancellationNoticeMonths"] = e.cancellationNoticeMonths
            return o
        }
        root["transactions"] = payload.transactions.map { e -> [String: Any] in
            var o: [String: Any] = [:]
            o["id"] = e.id
            o["merchantName"] = e.merchantName
            o["rawPurpose"] = e.rawPurpose
            o["amountCents"] = e.amountCents
            o["type"] = e.type
            o["yearMonth"] = e.yearMonth
            o["dayOfMonth"] = e.dayOfMonth
            o["dateKey"] = e.dateKey
            o["accountId"] = e.accountId
            o["categoryId"] = orNull(e.categoryId)
            o["fixedItemId"] = orNull(e.fixedItemId)
            o["allocationMode"] = e.allocationMode
            o["spreadStartYearMonth"] = e.spreadStartYearMonth
            o["spreadMonthsCount"] = e.spreadMonthsCount
            o["incomeAllocationScope"] = e.incomeAllocationScope
            o["externalHash"] = orNull(e.externalHash)
            o["linkedRefundTxId"] = orNull(e.linkedRefundTxId)
            o["refundTargetYearMonth"] = orNull(e.refundTargetYearMonth)
            o["isAutoGeneratedFixed"] = e.isAutoGeneratedFixed
            o["transferAccountId"] = orNull(e.transferAccountId)
            o["isTransferReviewed"] = e.isTransferReviewed
            if let v = e.splitParentTxId { o["splitParentTxId"] = v }
            if let v = e.costOfIncomeTxId { o["costOfIncomeTxId"] = v }
            o["savingsGoalId"] = orNull(e.savingsGoalId)
            o["isHidden"] = e.isHidden
            o["isCategoryManual"] = e.isCategoryManual
            o["createdAt"] = e.createdAt
            return o
        }
        root["rules"] = payload.rules.map { e -> [String: Any] in
            var o: [String: Any] = [:]
            o["id"] = e.id
            o["pattern"] = e.pattern
            o["displayNameOverride"] = e.displayNameOverride
            o["categoryId"] = e.categoryId
            o["linkedFixedItemId"] = orNull(e.linkedFixedItemId)
            o["createdAt"] = e.createdAt
            return o
        }
        root["monthlySavings"] = payload.monthlySavings.map { e -> [String: Any] in
            var o: [String: Any] = [:]
            o["yearMonth"] = e.yearMonth
            o["savedCents"] = e.savedCents
            o["targetAccountId"] = orNull(e.targetAccountId)
            o["targetGoalId"] = orNull(e.targetGoalId)
            o["confirmedAt"] = e.confirmedAt
            return o
        }
        root["savingsGoals"] = payload.savingsGoals.map { e -> [String: Any] in
            var o: [String: Any] = [:]
            o["id"] = e.id
            o["name"] = e.name
            o["targetCents"] = e.targetCents
            o["currentCents"] = e.currentCents
            o["iconKey"] = e.iconKey
            o["colorHex"] = e.colorHex
            return o
        }
        root["insuranceChecks"] = payload.insuranceChecks.map { e -> [String: Any] in
            var o: [String: Any] = [:]
            o["id"] = e.id
            o["insuranceType"] = e.insuranceType
            o["description"] = e.description
            o["recommendedPriority"] = e.recommendedPriority
            o["status"] = e.status
            o["linkedFixedItemId"] = orNull(e.linkedFixedItemId)
            o["aiAssessment"] = e.aiAssessment
            o["aiSavingsHintCents"] = e.aiSavingsHintCents
            o["lastCheckedAt"] = e.lastCheckedAt
            return o
        }
        root["tariffAlerts"] = payload.tariffAlerts.map { e -> [String: Any] in
            var o: [String: Any] = [:]
            o["id"] = e.id
            o["fixedItemId"] = orNull(e.fixedItemId)
            o["title"] = e.title
            o["summary"] = e.summary
            o["estimatedMonthlySavingsCents"] = e.estimatedMonthlySavingsCents
            o["createdAt"] = e.createdAt
            o["isDismissed"] = e.isDismissed
            return o
        }
        root["iouShares"] = payload.iouShares.map { e -> [String: Any] in
            var o: [String: Any] = [:]
            o["id"] = e.id
            o["expenseTransactionId"] = e.expenseTransactionId
            o["personName"] = e.personName
            o["amountCents"] = e.amountCents
            o["isSettled"] = e.isSettled
            o["settledByTransactionId"] = orNull(e.settledByTransactionId)
            o["settledAt"] = e.settledAt
            o["createdAt"] = e.createdAt
            return o
        }
        if let p = payload.lifeProfile {
            root["lifeProfile"] = [
                "housingType": p.housingType, "employmentStatus": p.employmentStatus, "householdSize": p.householdSize,
                "hasCar": orNull(p.hasCar), "hasPets": orNull(p.hasPets), "livingAreaSqm": orNull(p.livingAreaSqm),
                "annualCarKm": orNull(p.annualCarKm), "extraAnswersJson": p.extraAnswersJson,
            ] as [String: Any]
        }
        let data = try? JSONSerialization.data(withJSONObject: root, options: [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes])
        return data.flatMap { String(data: $0, encoding: .utf8) } ?? "{}"
    }

    static func parseFullJson(_ jsonText: String) throws -> FullBackupPayload {
        let root = try JSONObj(text: jsonText)
        try checkFormat(root)
        // Timestamps are missing in older backups. The duplicate search tells import runs apart by them.
        let now = nowMillis()
        let budgets = try root.mapObjects("budgets") { o, _ in try parseBudget(o) }
        let annual = Set(budgets.filter { $0.period == BudgetPeriod.ANNUAL }.map(\.categoryId))
        // Legacy "Aktivtausch" bookings and rules no longer exist
        let transactions = try root.mapObjects("transactions") { o, _ in
            o.optString("type", TransactionType.EXPENSE) == "INTERNAL_TRANSFER" ? nil : try parseTransaction(o, now)
        }
        let fixedAsStored = try root.mapObjects("fixedItems") { o, _ in (item: try parseFixedItem(o), noStart: !o.has("startYearMonth")) }
        return FullBackupPayload(
            accounts: try root.mapObjects("accounts") { try parseAccount($0, $1) },
            categories: try root.mapObjects("categories") { try parseCategory($0, $1, annual) },
            budgets: budgets,
            allocations: try root.mapObjects("allocations") { o, _ in try parseAllocation(o, now) },
            fixedItems: withDerivedStartMonth(fixedAsStored, transactions),
            transactions: transactions,
            rules: try root.mapObjects("rules") { o, _ in o.optBool("isInternalTransferRule") ? nil : try parseRule(o, now) },
            monthlySavings: try root.mapObjects("monthlySavings") { o, _ in try parseMonthlySavings(o, now) },
            savingsGoals: try root.mapObjects("savingsGoals") { o, _ in try parseSavingsGoal(o) },
            insuranceChecks: try root.mapObjects("insuranceChecks") { o, _ in try parseInsuranceCheck(o) },
            lifeProfile: try root.optObject("lifeProfile").map(parseLifeProfile),
            tariffAlerts: try root.mapObjects("tariffAlerts") { o, _ in try parseTariffAlert(o) },
            iouShares: try root.mapObjects("iouShares") { o, _ in try parseIouShare(o, now) })
    }

    /// Older backups have no "startYearMonth": the earliest linked booking, otherwise the current month, so that
    /// restoring doesn't re-enable retroactive auto-bookings.
    private static func withDerivedStartMonth(_ stored: [(item: FixedItemEntity, noStart: Bool)], _ transactions: [TransactionEntity]) -> [FixedItemEntity] {
        var first: [Int: String] = [:]
        for t in transactions { if let f = t.fixedItemId { first[f] = Swift.min(first[f] ?? t.yearMonth, t.yearMonth) } }
        return stored.map { s in s.noStart ? s.item.copy { $0.startYearMonth = first[s.item.id] ?? DateUtils.currentYearMonth() } : s.item }
    }

    /// Refuses files that would be restored only partly: no FinTrack backup, a newer format, or rows without id.
    static func checkFormat(_ root: JSONObj) throws {
        if !root.has("version") || root.isNull("version") {
            throw BackupFormatException(message: "Die Datei ist kein FinTrack-Backup (Versionsangabe fehlt).")
        }
        let version = root.optInt("version", -1)
        if version < 1 { throw BackupFormatException(message: "Die Datei ist kein FinTrack-Backup (unbekannte Version).") }
        if version > BACKUP_FORMAT_VERSION {
            throw BackupFormatException(message: "Das Backup stammt aus einer neueren FinTrack-Version (Format \(version)). Bitte aktualisiere die App und versuche es erneut.")
        }
        for section in ["accounts", "categories", "fixedItems", "transactions", "budgets"] {
            for v in root.optArray(section) ?? [] {
                guard let o = v as? [String: Any] else { throw BackupFormatException(message: "Das Backup ist beschädigt (Eintrag ohne Inhalt).") }
                if JSONObj(o).optInt("id") <= 0 {
                    throw BackupFormatException(message: "Das Backup ist unvollständig: Einträge ohne ID können nicht sicher wiederhergestellt werden.")
                }
            }
        }
    }

    // MARK: One parser per table; defaults are those of rows written before the field existed

    private static func parseCategory(_ o: JSONObj, _ index: Int, _ annualBudgetCatIds: Set<Int>) throws -> CategoryEntity {
        let id = o.optInt("id"), name = try o.getString("name")
        return CategoryEntity(
            id: id, name: name, iconKey: o.optString("iconKey", "category"), colorHex: o.optString("colorHex", "#857AF5"),
            isIncome: o.optBool("isIncome"), isDefault: o.optBool("isDefault"),
            budgetPeriod: resolveRestoredCategoryBudgetPeriod(
                rawBudgetPeriod: o.optStringOrNull("budgetPeriod"), categoryId: id, categoryName: name, annualBudgetCatIds: annualBudgetCatIds),
            sortOrder: o.optInt("sortOrder", index))
    }
    private static func parseAccount(_ o: JSONObj, _ index: Int) throws -> AccountEntity {
        AccountEntity(
            id: o.optInt("id"),
            name: try o.getString("name"),
            accountType: o.optString("accountType", "CHECKING"),
            initialBalanceCents: o.optInt("initialBalanceCents"),
            iconKey: o.optString("iconKey", "account_balance"),
            colorHex: o.optString("colorHex", "#00A89D"),
            sortOrder: o.optInt("sortOrder", index),
            balanceAnchorCents: o.has("balanceAnchorCents") ? try o.getInt("balanceAnchorCents") : nil,
            balanceAnchorDateKey: o.optInt("balanceAnchorDateKey", 0),
            balanceAnchorMillis: o.optInt("balanceAnchorMillis", 0),
            balanceAnchorSource: o.optString("balanceAnchorSource", ""))
    }
    private static func parseBudget(_ o: JSONObj) throws -> BudgetEntity {
        BudgetEntity(
            id: o.optInt("id"),
            name: try o.getString("name"),
            categoryId: o.optInt("categoryId"),
            limitCents: o.optInt("limitCents"),
            period: o.optString("period", BudgetPeriod.MONTHLY),
            iconKey: o.optString("iconKey", "pie_chart"),
            colorHex: o.optString("colorHex", "#857AF5"))
    }
    private static func parseAllocation(_ o: JSONObj, _ now: Int) throws -> BudgetAllocationEntity {
        BudgetAllocationEntity(
            id: o.optInt("id"),
            year: o.optInt("year", DateUtils.currentYear()),
            targetYearMonth: o.optString("targetYearMonth", ""),
            budgetId: o.optInt("budgetId"),
            amountCents: o.optInt("amountCents"),
            note: o.optString("note", ""),
            createdAt: o.optInt("createdAt", now))
    }
    private static func parseFixedItem(_ o: JSONObj) throws -> FixedItemEntity {
        FixedItemEntity(
            id: o.optInt("id"),
            title: try o.getString("title"),
            type: o.optString("type", "EXPENSE"),
            amountCents: o.optInt("amountCents"),
            interval: o.optString("interval", "MONTHLY"),
            dayOfMonth: o.optInt("dayOfMonth", 1),
            categoryId: o.optIntOrNull("categoryId"),
            accountId: o.optIntOrNull("accountId"),
            isContract: o.optBool("isContract", false),
            providerName: o.optString("providerName", ""),
            cancellationNoticeDays: o.optInt("cancellationNoticeDays", 30),
            contractEndDate: o.optString("contractEndDate", ""),
            isActive: o.optBool("isActive", true),
            startYearMonth: o.optString("startYearMonth", ""),
            tariffDetails: o.optString("tariffDetails", ""),
            switchDisadvantages: o.optString("switchDisadvantages", ""),
            bestTariffConfirmedAt: o.optInt("bestTariffConfirmedAt", 0),
            isCancelled: o.optBool("isCancelled", false),
            cancellationNoticeMonths: o.optInt("cancellationNoticeMonths", 0))
    }
    private static func parseTransaction(_ o: JSONObj, _ now: Int) throws -> TransactionEntity {
        TransactionEntity(
            id: o.optInt("id"),
            merchantName: try o.getString("merchantName"),
            rawPurpose: o.optString("rawPurpose", ""),
            amountCents: o.optInt("amountCents"),
            type: o.optString("type", TransactionType.EXPENSE),
            yearMonth: try o.getString("yearMonth"),
            dayOfMonth: o.optInt("dayOfMonth", 1),
            dateKey: o.optInt("dateKey"),
            accountId: o.optInt("accountId"),
            categoryId: o.optIntOrNull("categoryId"),
            fixedItemId: o.optIntOrNull("fixedItemId"),
            allocationMode: knownAllocationModes.contains(o.optString("allocationMode", "")) ? o.optString("allocationMode", "") : ExpenseAllocationMode.SINGLE_MONTH,
            spreadStartYearMonth: o.optString("spreadStartYearMonth", ""),
            spreadMonthsCount: o.optInt("spreadMonthsCount", 1),
            incomeAllocationScope: o.optString("incomeAllocationScope", "MONTHLY"),
            externalHash: o.optStringOrNull("externalHash"),
            linkedRefundTxId: o.optIntOrNull("linkedRefundTxId"),
            refundTargetYearMonth: o.optStringOrNull("refundTargetYearMonth").takeIf { $0.isNotBlank },
            isAutoGeneratedFixed: o.optBool("isAutoGeneratedFixed", false),
            isHidden: o.optBool("isHidden", false),
            isCategoryManual: o.optBool("isCategoryManual", false),
            transferAccountId: o.optIntOrNull("transferAccountId"),
            isTransferReviewed: o.optBool("isTransferReviewed", false),
            savingsGoalId: o.optIntOrNull("savingsGoalId"),
            createdAt: o.optInt("createdAt", now),
            splitParentTxId: o.optIntOrNull("splitParentTxId"),
            costOfIncomeTxId: o.optIntOrNull("costOfIncomeTxId"))
    }
    private static func parseRule(_ o: JSONObj, _ now: Int) throws -> MerchantRuleEntity {
        MerchantRuleEntity(
            id: o.optInt("id"),
            pattern: try o.getString("pattern"),
            displayNameOverride: o.optString("displayNameOverride", ""),
            categoryId: o.optInt("categoryId"),
            linkedFixedItemId: o.optIntOrNull("linkedFixedItemId"),
            createdAt: o.optInt("createdAt", now))
    }
    private static func parseMonthlySavings(_ o: JSONObj, _ now: Int) throws -> MonthlySavingsEntity {
        MonthlySavingsEntity(
            yearMonth: try o.getString("yearMonth"),
            savedCents: o.optInt("savedCents"),
            targetAccountId: o.optIntOrNull("targetAccountId"),
            targetGoalId: o.optIntOrNull("targetGoalId"),
            confirmedAt: o.optInt("confirmedAt", now))
    }
    private static func parseSavingsGoal(_ o: JSONObj) throws -> SavingsGoalEntity {
        SavingsGoalEntity(
            id: o.optInt("id"),
            name: try o.getString("name"),
            targetCents: o.optInt("targetCents"),
            currentCents: o.optInt("currentCents"),
            iconKey: o.optString("iconKey", "savings"),
            colorHex: o.optString("colorHex", "#34D3C5"))
    }
    private static func parseInsuranceCheck(_ o: JSONObj) throws -> InsuranceCheckEntity {
        InsuranceCheckEntity(
            id: o.optInt("id"),
            insuranceType: try o.getString("insuranceType"),
            description: o.optString("description", ""),
            recommendedPriority: o.optString("recommendedPriority", "RECOMMENDED"),
            status: o.optString("status", "UNCHECKED"),
            linkedFixedItemId: o.optIntOrNull("linkedFixedItemId"),
            aiAssessment: o.optString("aiAssessment", ""),
            aiSavingsHintCents: o.optInt("aiSavingsHintCents", 0),
            lastCheckedAt: o.optInt("lastCheckedAt", 0))
    }
    private static func parseLifeProfile(_ o: JSONObj) throws -> UserLifeProfileEntity {
        UserLifeProfileEntity(
            id: 1,
            housingType: o.optString("housingType", ""),
            employmentStatus: o.optString("employmentStatus", ""),
            householdSize: o.optString("householdSize", ""),
            hasCar: o.optBoolOrNull("hasCar"),
            hasPets: o.optBoolOrNull("hasPets"),
            livingAreaSqm: o.optIntOrNull("livingAreaSqm"),
            annualCarKm: o.optIntOrNull("annualCarKm"),
            extraAnswersJson: o.optString("extraAnswersJson", "{}"))
    }
    private static func parseTariffAlert(_ o: JSONObj) throws -> TariffAlertEntity {
        TariffAlertEntity(
            id: o.optInt("id"),
            fixedItemId: o.optIntOrNull("fixedItemId"),
            title: o.optString("title", ""),
            summary: o.optString("summary", ""),
            estimatedMonthlySavingsCents: o.optInt("estimatedMonthlySavingsCents", 0),
            createdAt: o.optInt("createdAt", nowMillis()),
            isDismissed: o.optBool("isDismissed", false))
    }
    private static func parseIouShare(_ o: JSONObj, _ now: Int) throws -> IouShareEntity {
        IouShareEntity(
            id: o.optInt("id"),
            expenseTransactionId: o.optInt("expenseTransactionId"),
            personName: o.optString("personName", ""),
            amountCents: o.optInt("amountCents", 0),
            isSettled: o.optBool("isSettled", false),
            settledByTransactionId: o.optIntOrNull("settledByTransactionId"),
            settledAt: o.optInt("settledAt", 0),
            createdAt: o.optInt("createdAt", now))
    }
}
