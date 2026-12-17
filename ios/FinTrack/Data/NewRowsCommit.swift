import Foundation

/// Stores the new rows of one import and their follow-up changes, inside the caller's transaction. Steps: drop rows
/// that became duplicates since the preview, create the cash account if needed, reconcile manual bookings, insert the
/// other rows, move the planned day of Fixposten, categorize repeated PayPal senders, remember rules, sync goals.
@MainActor
final class NewRowsCommit {
    private let repository: FinanceRepository
    private let committer: ImportCommitter
    private let undo = NewRowsUndo()
    /// Stored booking of every committed preview row, so a refund can link to a purchase of the same import.
    private var txIdByPreviewId: [String: Int] = [:]
    private var bookedFixedItemIds: [Int] = []
    /// Bank side of reconciled cash deposits: inserted before the ordinary rows.
    private var receivingCounterparts: [TransactionEntity] = []
    private static let NOTHING_SELECTED = "Keine neuen Buchungen zum Importieren ausgewählt."

    private struct Lookups {
        var existingById: [Int: TransactionEntity] = [:]
        var accountById: [Int: AccountEntity] = [:]
        var categories: [CategoryEntity] = []
        var fixedItems: [FixedItemEntity] = []
        var categoryById: [Int: CategoryEntity] = [:]
        var fixedById: [Int: FixedItemEntity] = [:]
    }
    private var lookups = Lookups()

    init(repository: FinanceRepository, committer: ImportCommitter) {
        self.repository = repository
        self.committer = committer
    }

    func commit(_ items: [ImportPreviewItem], _ rememberRules: Bool) -> ImportCommitter.Result {
        let chosen = items.filter { $0.isSelectedForImport && !$0.isDuplicate }
        if chosen.isEmpty { return .nothing(Self.NOTHING_SELECTED) }
        let existing = repository.transactions
        var filter = CommitDuplicateFilter(existing, repository.allExternalHashes)
        filter.reserveBookingsOf(items.filter(\.isDuplicate))
        // The filter remembers every row it saw, so the rows are checked one after another in import order
        let selected = chosen.filter { !filter.isDuplicate($0) }
        let stripped = chosen.count - selected.count
        if selected.isEmpty {
            return .nothing(stripped > 0 ? "\(stripped) doppelte Buchung(en) gestrichen – nichts neu zu importieren." : Self.NOTHING_SELECTED)
        }
        let rows = withCashAccountResolved(selected)
        lookups = Lookups(
            existingById: existing.associateBy(\.id), accountById: repository.accounts.associateBy(\.id), categories: repository.categories,
            fixedItems: repository.fixedItems, categoryById: repository.categories.associateBy(\.id), fixedById: repository.fixedItems.associateBy(\.id))
        var newRows: [ImportPreviewItem] = []
        for row in rows {
            if let manual = row.reconcileTargetTxId.flatMap({ lookups.existingById[$0] }) { reconcile(row, manual) } else { newRows.append(row) }
        }
        insertNewRows(newRows)
        for id in bookedFixedItemIds { committer.syncFixedItemDayOfMonth(id, &undo.fixedDaySnapshots) }
        categorizeRepeatedPayPalSenders()
        if rememberRules { applyCategoriesToStoredBookings(saveMerchantRules(selected)) }
        let now = repository.transactions.associateBy(\.id)
        undo.goalSnapshots = repository.syncSavingsGoalsForChanges(undo.reconciledManualBookings.map { ($0, now[$0.id]) })
        return ImportCommitter.Result(
            label: summaryLabel(selected.count, stripped), importedCount: rows.count, latestYearMonth: rows.map(\.yearMonth).max(),
            revert: { [undo, repository] in undo.revert(repository) })
    }

    // MARK: Cash account

    private func wantsCashAccount(_ r: ImportPreviewItem) -> Bool {
        r.type == TransactionType.TRANSFER && r.transferAccountId == CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID
    }
    private func withCashAccountResolved(_ rows: [ImportPreviewItem]) -> [ImportPreviewItem] {
        if rows.none(wantsCashAccount) { return rows }
        let id: Int
        if let cash = CashDepositMatcher.findCashAccount(repository.accounts) { id = cash.id } else {
            let created = CashDepositMatcher.newDefaultCashAccount(sortOrder: (repository.accounts.map(\.sortOrder).max() ?? -1) + 1)
            id = repository.upsertAccount(created)
            undo.createdCashAccount = created.copy { $0.id = id }
        }
        return rows.map { r in wantsCashAccount(r) ? r.copy { $0.transferAccountId = id } : r }
    }

    // MARK: Reconciling with manual bookings

    private func reconcile(_ row: ImportPreviewItem, _ manual: TransactionEntity) {
        undo.reconciledManualBookings.append(manual)
        let isTransfer = manual.type == TransactionType.TRANSFER
        if isTransfer && manual.accountId != row.accountId && manual.transferAccountId == row.accountId {
            let fromCash = lookups.accountById[manual.accountId].map(CashDepositMatcher.isCashAccount) ?? false
            receivingCounterparts.append(fromCash ? reconcileCashDeposit(row, manual) : reconcileIncomingTransfer(row, manual))
        } else if isTransfer && row.type == TransactionType.TRANSFER && manual.accountId == row.accountId {
            // Imported ATM withdrawal reconciles with a manual Konto -> Bargeld transfer
            repository.upsertTransaction(manual.copy {
                $0.merchantName = manual.merchantName.ifBlank(row.merchantName)
                $0.rawPurpose = row.rawPurpose.ifBlank(manual.rawPurpose)
                $0.amountCents = row.amountCents
                $0.yearMonth = row.yearMonth
                $0.dayOfMonth = row.dayOfMonth
                $0.dateKey = row.dateKey
                $0.categoryId = nil
                $0.fixedItemId = nil
                $0.externalHash = row.externalHash
                $0.transferAccountId = manual.transferAccountId ?? row.transferAccountId
                $0.isTransferReviewed = true
            })
            txIdByPreviewId[row.id] = manual.id
        } else {
            reconcileBooking(row, manual)
        }
    }

    private func bankSide(_ row: ImportPreviewItem, cents: Int, type: String, purpose: String, categoryId: Int?) -> TransactionEntity {
        TransactionEntity(
            merchantName: row.merchantName, rawPurpose: purpose, amountCents: cents, type: type, yearMonth: row.yearMonth, dayOfMonth: row.dayOfMonth,
            dateKey: row.dateKey, accountId: row.accountId, categoryId: categoryId, externalHash: row.externalHash, isTransferReviewed: true)
    }
    /// The manual transfer keeps its direction and takes over the exact bank amount; returns the receiving side.
    private func reconcileIncomingTransfer(_ row: ImportPreviewItem, _ manual: TransactionEntity) -> TransactionEntity {
        repository.upsertTransaction(manual.copy { $0.amountCents = row.amountCents; $0.isTransferReviewed = true })
        return bankSide(row, cents: row.amountCents, type: TransactionType.TRANSFER, purpose: row.rawPurpose, categoryId: nil)
    }
    /// If the cash covers the whole deposit, the bank side is the receiving side; otherwise only the rest is income.
    private func reconcileCashDeposit(_ row: ImportPreviewItem, _ manual: TransactionEntity) -> TransactionEntity {
        let covers = row.amountCents <= manual.amountCents
        repository.upsertTransaction(manual.copy {
            if covers { $0.amountCents = row.amountCents }
            $0.isTransferReviewed = true
        })
        let purpose = CashDepositMatcher.appendCashOffsetNote(
            row.rawPurpose, originalCents: row.amountCents, deductedCents: covers ? row.amountCents : manual.amountCents, fullOffset: covers)
        return bankSide(
            row, cents: covers ? row.amountCents : row.amountCents - manual.amountCents,
            type: covers ? TransactionType.TRANSFER : TransactionType.INCOME, purpose: purpose, categoryId: covers ? nil : row.categoryId)
    }

    /// A rounded manual booking takes over the exact bank cent amount and date.
    private func reconcileBooking(_ row: ImportPreviewItem, _ manual: TransactionEntity) {
        let keepManual = manual.isCategoryManual && manual.categoryId != nil && !row.isCategoryManual
        let categoryId = keepManual ? manual.categoryId : row.categoryId ?? manual.categoryId
        let fixedId = isExpenseOrIncome(row.type) ? row.linkedFixedItemId ?? manual.fixedItemId : nil
        let fixed = fixedId.flatMap { lookups.fixedById[$0] }
        let alloc = row.type == TransactionType.EXPENSE && fixed != nil
            ? committer.resolveAllocationForFixedItem(fixed, manual.allocationMode, manual.spreadMonthsCount) : (manual.allocationMode, manual.spreadMonthsCount)
        let amount = reconciledAmount(row, manual)
        let isTransfer = amount.type == TransactionType.TRANSFER
        let cat = categoryId.flatMap { lookups.categoryById[$0] }
        repository.upsertTransaction(manual.copy {
            $0.merchantName = row.merchantName.ifBlank(manual.merchantName)
            $0.rawPurpose = amount.purpose
            $0.amountCents = amount.cents
            $0.type = amount.type
            $0.yearMonth = row.yearMonth
            $0.dayOfMonth = row.dayOfMonth
            $0.dateKey = row.dateKey
            $0.accountId = row.accountId
            $0.categoryId = isTransfer ? nil : categoryId
            $0.fixedItemId = isTransfer ? nil : fixedId
            $0.allocationMode = alloc.0
            let start = manual.spreadStartYearMonth
            $0.spreadStartYearMonth = start.isNotBlank && start != manual.yearMonth ? start : row.yearMonth
            $0.spreadMonthsCount = alloc.1
            if row.type == TransactionType.INCOME {
                if fixedId != nil { $0.incomeAllocationScope = IncomeAllocationScope.MONTHLY }
                else if cat?.isIncome == true && cat?.budgetPeriod == BudgetPeriod.ANNUAL { $0.incomeAllocationScope = IncomeAllocationScope.ANNUAL }
            }
            $0.externalHash = row.externalHash
            $0.linkedRefundTxId = amount.type == TransactionType.REFUND ? row.linkedRefundTxId : nil
            $0.costOfIncomeTxId = amount.type == TransactionType.EXPENSE && fixedId == nil ? manual.costOfIncomeTxId : nil
            $0.refundTargetYearMonth = row.type == TransactionType.REFUND
                ? row.refundTargetYearMonth.takeIf { $0.isNotBlank && $0 != row.yearMonth } : nil
            $0.isCategoryManual = keepManual || row.isCategoryManual
            if amount.hasCashOffset { $0.transferAccountId = nil; $0.isTransferReviewed = true }
        })
        txIdByPreviewId[row.id] = manual.id
        if let fixedId { bookFixedItem(fixedId, row) }
    }

    /// Cash already deducted from a manual deposit, or a part split off, stays deducted from the bank amount.
    private func reconciledAmount(_ row: ImportPreviewItem, _ manual: TransactionEntity) -> (type: String, cents: Int, purpose: String, hasCashOffset: Bool) {
        let base = row.rawPurpose.ifBlank(manual.rawPurpose)
        let cash = CashDepositMatcher.deductedAmountCents(manual)
        if cash > 0 {
            let remaining = (row.amountCents - cash).atLeast(0), full = remaining == 0
            return (full ? TransactionType.TRANSFER : row.type, full ? row.amountCents : remaining, CashDepositMatcher.appendCashOffsetNote(
                CashDepositMatcher.withoutCashOffsetNote(base), originalCents: row.amountCents, deductedCents: cash, fullOffset: full), true)
        }
        let split = CashDepositMatcher.splitDeductedAmountCents(manual)
        if split > 0 {
            let remaining = (row.amountCents - split).atLeast(0)
            return (row.type, remaining, CashDepositMatcher.appendSplitNote(row.rawPurpose, currentBeforeSplitCents: remaining, newlySplitCents: split), false)
        }
        return (row.type, row.amountCents, base, false)
    }

    // MARK: New rows

    private func insertNewRows(_ newRows: [ImportPreviewItem]) {
        undo.insertedIds += repository.insertTransactions(receivingCounterparts)
        // A refund of a purchase in this import needs the purchase's id, so it is inserted after all other rows
        func refundOfNew(_ r: ImportPreviewItem) -> Bool {
            r.type == TransactionType.REFUND && r.linkedRefundTxId == nil && r.linkedRefundPreviewItemId != nil
        }
        let ordinary = newRows.filter { !refundOfNew($0) }
        let ids = repository.insertTransactions(ordinary.map(toEntity))
        undo.insertedIds += ids
        for (row, id) in zip(ordinary, ids) {
            txIdByPreviewId[row.id] = id
            if let f = row.linkedFixedItemId, isExpenseOrIncome(row.type) { bookFixedItem(f, row) }
        }
        undo.insertedIds += repository.insertTransactions(newRows.filter(refundOfNew).map { r in
            toEntity(r.copy { $0.linkedRefundTxId = txIdByPreviewId[r.linkedRefundPreviewItemId!] })
        })
    }
    private func toEntity(_ row: ImportPreviewItem) -> TransactionEntity {
        CsvPreviewEditing.toTransactionEntity(row, categories: lookups.categories, fixedItems: lookups.fixedItems)
    }
    /// The real booking replaces the Fixposten's auto placeholder of that month.
    private func bookFixedItem(_ fixedId: Int, _ row: ImportPreviewItem) {
        if !bookedFixedItemIds.contains(fixedId) { bookedFixedItemIds.append(fixedId) }
        committer.removeAutoPlaceholdersForFixed(fixedId, row.yearMonth, row.type, &undo.deletedAutoPlaceholders)
    }

    // MARK: Follow-up changes

    /// Earlier uncategorized PayPal income gets "Freizeit" once the sender reaches the repeat minimum.
    private func categorizeRepeatedPayPalSenders() {
        guard let freizeit = repository.categories.first(where: { $0.name.containsIgnoreCase("freizeit") })?.id else { return }
        let paypalIds = Set(repository.accounts.filter { $0.name.containsIgnoreCase("paypal") }.map(\.id))
        let income = repository.transactions.filter {
            paypalIds.contains($0.accountId) && $0.type == TransactionType.INCOME && $0.fixedItemId == nil
                && !MerchantNameExtractor.isGenericTechnicalLabel($0.merchantName)
        }
        let counts = Dictionary(grouping: income) { key($0.merchantName) }.mapValues(\.count)
        let changed = income.filter {
            $0.categoryId == nil && key($0.merchantName).isNotBlank && counts[key($0.merchantName)]! >= CsvBankImporter.PAYPAL_REPEAT_SENDER_MIN
        }
        undo.recategorizedPayPalIncome += changed
        repository.insertTransactions(changed.map { t in t.copy { $0.categoryId = freizeit } })
    }

    private typealias MerchantCategory = (categoryId: Int, sourceType: String)

    /// Saves one rule per merchant of this import whose category came from the importer, not from the user.
    private func saveMerchantRules(_ selected: [ImportPreviewItem]) -> [String: MerchantCategory] {
        let rules = repository.merchantRules.associateBy { key($0.pattern) }
        var out: [String: MerchantCategory] = [:]
        for row in selected.filter(canBecomeRule).distinctBy({ key($0.merchantName) }) {
            let k = key(row.merchantName), existing = rules[k]
            let categoryId = row.categoryId ?? row.linkedFixedItemId.flatMap { lookups.fixedById[$0]?.categoryId } ?? existing?.categoryId ?? 0
            let fixedId = isExpenseOrIncome(row.type) ? row.linkedFixedItemId ?? existing?.linkedFixedItemId : existing?.linkedFixedItemId
            if categoryId > 0 { out[k] = (categoryId, row.type) }
            if let existing, existing.categoryId == categoryId, existing.linkedFixedItemId == fixedId { continue }
            let merchant = row.merchantName.trimmed
            if let existing { undo.previousRules.append(existing) }
            let rule = MerchantRuleEntity(
                id: existing?.id ?? 0, pattern: existing?.pattern ?? merchant, displayNameOverride: (existing?.displayNameOverride).orEmpty.ifBlank(merchant),
                categoryId: categoryId, linkedFixedItemId: fixedId)
            let id = repository.upsertMerchantRule(rule)
            if existing == nil { undo.createdRules.append(rule.copy { $0.id = id }) }
        }
        return out
    }
    private func canBecomeRule(_ r: ImportPreviewItem) -> Bool {
        (r.categoryId != nil || r.linkedFixedItemId != nil) && !r.isCategoryManual && !r.hasGenericMerchantName && r.merchantName.trimmed.kLength >= 2
            && !MerchantNameExtractor.isGenericTechnicalLabel(r.merchantName)
    }

    /// Applies new merchant categories to already stored bookings; manually assigned categories stay.
    private func applyCategoriesToStoredBookings(_ byMerchant: [String: MerchantCategory]) {
        if byMerchant.isEmpty { return }
        let inserted = Set(undo.insertedIds)
        var changed: [TransactionEntity] = []
        for stored in repository.transactions where !inserted.contains(stored.id) && !stored.isAutoGeneratedFixed
            && !(stored.isCategoryManual && stored.categoryId != nil) {
            guard let update = byMerchant[key(stored.merchantName)], stored.categoryId != update.categoryId,
                  ImportCommitter.isCompatibleTypeForCategorySync(update.sourceType, stored.type) else { continue }
            let cat = lookups.categoryById[update.categoryId]
            undo.recategorizedStoredBookings.append(stored)
            changed.append(stored.copy {
                $0.categoryId = update.categoryId
                if stored.type == TransactionType.INCOME && stored.fixedItemId == nil && cat?.isIncome == true {
                    $0.incomeAllocationScope = cat?.budgetPeriod == BudgetPeriod.ANNUAL ? IncomeAllocationScope.ANNUAL : IncomeAllocationScope.MONTHLY
                }
            })
        }
        repository.insertTransactions(changed)
    }

    private func summaryLabel(_ processed: Int, _ stripped: Int) -> String {
        var s = "\(processed) Buchungen verarbeitet"
        if stripped > 0 { s += " · \(stripped) Duplikat(e) gestrichen" }
        if !undo.recategorizedStoredBookings.isEmpty { s += " · \(undo.recategorizedStoredBookings.count) bestehende aktualisiert" }
        if !undo.reconciledManualBookings.isEmpty { s += " (\(undo.reconciledManualBookings.count) manuelle abgeglichen)" }
        if !undo.deletedAutoPlaceholders.isEmpty { s += " · \(undo.deletedAutoPlaceholders.count) Auto-Fixposten ersetzt" }
        return s
    }
    private func key(_ name: String) -> String { name.trimmed.lowercased() }
    private func isExpenseOrIncome(_ t: String) -> Bool { t == TransactionType.EXPENSE || t == TransactionType.INCOME }
}

/// Final deduplication right before the insert (double taps, overlapping re-imports). A checked row reserves its hash
/// and the stored booking it matched.
private struct CommitDuplicateFilter {
    private let existing: [TransactionEntity]
    private let existingIds: Set<Int>
    private let existingByHash: [String: TransactionEntity]
    private var seenHashes: Set<String>
    private var consumed = Set<Int>()

    init(_ existing: [TransactionEntity], _ storedHashes: Set<String>) {
        self.existing = existing
        existingIds = Set(existing.map(\.id))
        existingByHash = existing.filter { !$0.externalHash.isNullOrBlank }.associateBy { $0.externalHash! }
        seenHashes = storedHashes
    }

    /// Rows that are already stored keep their booking: a second identical purchase must not be mistaken for it.
    mutating func reserveBookingsOf(_ rows: [ImportPreviewItem]) {
        for d in rows { if let id = d.duplicateOfTxId ?? existingByHash[d.externalHash]?.id { consumed.insert(id) } }
    }
    mutating func isDuplicate(_ row: ImportPreviewItem) -> Bool {
        // A row that reconciles a stored manual booking replaces it and is never a duplicate
        if let id = row.reconcileTargetTxId, existingIds.contains(id) { return false }
        if row.externalHash.isNotBlank && !seenHashes.insert(row.externalHash).inserted {
            if let e = existingByHash[row.externalHash] { consumed.insert(e.id) }
            return true
        }
        let outgoing = row.type == TransactionType.EXPENSE || (row.type == TransactionType.TRANSFER && row.transferAccountId != nil)
        guard let dup = CsvDuplicateDetection.findMatchingExistingDuplicate(
            existingTransactions: existing, consumedExistingIds: consumed, accountId: row.accountId, dateKey: row.dateKey, amountCents: row.amountCents,
            signedCents: outgoing ? -row.amountCents : row.amountCents, candidateMerchant: row.merchantName, candidatePurpose: row.rawPurpose,
            candidateType: row.type) else { return false }
        consumed.insert(dup.id)
        return true
    }
}

/// Everything one commit changed, and how to put it back.
@MainActor
private final class NewRowsUndo {
    var insertedIds: [Int] = []
    var reconciledManualBookings: [TransactionEntity] = []
    var recategorizedStoredBookings: [TransactionEntity] = []
    var deletedAutoPlaceholders: [TransactionEntity] = []
    var recategorizedPayPalIncome: [TransactionEntity] = []
    var fixedDaySnapshots: [Int: FixedItemEntity] = [:]
    var previousRules: [MerchantRuleEntity] = []
    var createdRules: [MerchantRuleEntity] = []
    var createdCashAccount: AccountEntity?
    var goalSnapshots: [SavingsGoalEntity] = []

    func revert(_ repository: FinanceRepository) {
        insertedIds.forEach(repository.deleteTransactionById)
        for list in [reconciledManualBookings, recategorizedStoredBookings, deletedAutoPlaceholders, recategorizedPayPalIncome] {
            repository.insertTransactions(list)
        }
        fixedDaySnapshots.values.forEach { repository.upsertFixedItem($0) }
        previousRules.forEach { repository.upsertMerchantRule($0) }
        createdRules.forEach(repository.deleteMerchantRule)
        if let createdCashAccount { repository.deleteAccount(createdCashAccount) }
        goalSnapshots.forEach { repository.upsertSavingsGoal($0) }
    }
}
