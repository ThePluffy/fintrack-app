import Foundation

/// A change that can be taken back. `revert` runs inside a transaction.
struct UndoStep {
    let label: String
    let revert: @MainActor () -> Void
}

/// Stores imported bookings (CSV file or bank connection). The new rows themselves are written by `NewRowsCommit`.
@MainActor
struct ImportCommitter {
    struct Result {
        var label: String
        var importedCount: Int
        var latestYearMonth: String?
        var revert: @MainActor () -> Void
        static func nothing(_ message: String) -> Result { Result(label: message, importedCount: 0, latestYearMonth: nil, revert: {}) }
    }

    let repository: FinanceRepository

    func commit(_ items: [ImportPreviewItem], rememberCategoriesAsRules: Bool) throws -> Result {
        try repository.atomically {
            let upgraded = upgradeLiveCaptures(items)
            let result = NewRowsCommit(repository: repository, committer: self).commit(items, rememberCategoriesAsRules)
            if upgraded.isEmpty { return result }
            let label = "\(upgraded.count) Live-Buchung(en) bestätigt"
            return Result(
                label: result.importedCount > 0 ? "\(result.label) · \(label)" : label, importedCount: result.importedCount,
                latestYearMonth: result.latestYearMonth, revert: { [repository] in
                    result.revert()
                    repository.insertTransactions(upgraded)
                })
        }
    }

    /// Bank rows that confirm a booking captured live on Android: it keeps its date and takes over hash and text.
    private func upgradeLiveCaptures(_ items: [ImportPreviewItem]) -> [TransactionEntity] {
        let upgrades = items.filter { $0.isDuplicate && $0.upgradesLiveTxId != nil && $0.externalHash.isNotBlank }
        if upgrades.isEmpty { return [] }
        let byId = repository.transactions.associateBy(\.id)
        var hashes = repository.allExternalHashes, snapshots: [TransactionEntity] = []
        for item in upgrades {
            guard let live = byId[item.upgradesLiveTxId!], CsvLiveCaptureMatching.isLiveCapture(live), hashes.insert(item.externalHash).inserted
            else { continue }
            snapshots.append(live)
            repository.upsertTransaction(CsvLiveCaptureMatching.upgradedLiveCapture(live, item))
        }
        return snapshots
    }

    // MARK: Transfers between own accounts

    /// Only call inside `atomically`.
    func markCertainTransfers() -> [UndoStep] {
        [reconcilePrebookedLiveTransfers(), markCertainOwnTransfers(), markPayPalBankMovements(), markCertainPayPalTransfers(), offsetCashDeposits()]
            .compactMap { $0 }
    }

    /// PayPal top-ups and payouts delivered by the bank connection without text become one transfer.
    private func markPayPalBankMovements() -> UndoStep? {
        let movements = PayPalTransferMatcher.findBankMovements(repository.accounts, repository.transactions)
        if movements.isEmpty { return nil }
        repository.insertTransactions(movements.flatMap(PayPalTransferMatcher.toTransfer))
        let topUps = movements.countOf(\.isTopUp), payouts = movements.count - topUps
        let label = [topUps > 0 ? "\(topUps) PayPal-Aufladung(en)" : nil, payouts > 0 ? "\(payouts) PayPal-Auszahlung(en)" : nil]
            .compactMap { $0 }.joined(separator: " und ") + " als Umbuchung erkannt"
        return restoreStep(label, movements.flatMap { [$0.paypalRow, $0.bankRow] })
    }
    private func restoreStep(_ label: String, _ originals: [TransactionEntity]) -> UndoStep {
        UndoStep(label: label) { [repository] in
            repository.insertTransactions(originals.map { t in t.copy { $0.isTransferReviewed = true } })
        }
    }

    private func reconcilePrebookedLiveTransfers() -> UndoStep? {
        let rec = OwnTransferMatcher.findPrebookedTransferReconciliations(repository.accounts, repository.transactions)
        if rec.toUpsert.isEmpty && rec.toDeleteIds.isEmpty { return nil }
        repository.insertTransactions(rec.toUpsert)
        rec.toDeleteIds.forEach(repository.deleteTransactionById)
        return UndoStep(label: "Live-Umbuchung mit Bankauszug abgeglichen") { [repository] in repository.insertTransactions(rec.undoRestoreUpsert) }
    }

    /// Deducts recorded cash from cash deposits, so earned cash isn't counted twice.
    func offsetCashDeposits() -> UndoStep? {
        let offsets = CashDepositMatcher.analyze(repository.accounts, repository.transactions)
        if offsets.isEmpty { return nil }
        let created = repository.insertTransactions(offsets.flatMap(\.cashTransfers))
        repository.insertTransactions(offsets.map(\.updatedDeposit))
        let total = CurrencyUtils.formatEuro(offsets.sumOf { $0.deductedCents })
        return UndoStep(label: offsets.count == 1 ? "\(total) Bargeld von Einzahlung abgezogen" : "\(offsets.count) Einzahlungen mit Bargeld verrechnet (\(total))") {
            [repository] in
            created.forEach(repository.deleteTransactionById)
            repository.insertTransactions(offsets.map { o in o.originalDeposit.copy { $0.isTransferReviewed = true } })
        }
    }

    private func markCertainOwnTransfers() -> UndoStep? {
        let pairs = OwnTransferMatcher.analyze(repository.accounts, repository.transactions).certain
        if pairs.isEmpty { return nil }
        repository.insertTransactions(pairs.flatMap(OwnTransferMatcher.toTransfers))
        return restoreStep(
            pairs.count == 1 ? "1 Umbuchung zwischen deinen Konten erkannt" : "\(pairs.count) Umbuchungen zwischen deinen Konten erkannt",
            pairs.flatMap { [$0.outgoing, $0.incoming] })
    }

    /// Bank debits that exactly match a purchase on the PayPal account become transfers.
    private func markCertainPayPalTransfers() -> UndoStep? {
        guard let paypal = PayPalTransferMatcher.findPayPalAccount(repository.accounts) else { return nil }
        let debits = PayPalTransferMatcher.analyze(repository.accounts, repository.transactions).certain
        if debits.isEmpty { return nil }
        repository.insertTransactions(debits.map { d in
            d.copy { $0.type = TransactionType.TRANSFER; $0.transferAccountId = paypal.id; $0.categoryId = nil }
        })
        return restoreStep(
            debits.count == 1 ? "1 PayPal-Abbuchung als Umbuchung erkannt" : "\(debits.count) PayPal-Abbuchungen als Umbuchung erkannt", debits)
    }

    // MARK: Fixposten

    func resolveAllocationForFixedItem(_ fixed: FixedItemEntity?, _ requestedMode: String, _ requestedSpreadCount: Int) -> (mode: String, count: Int) {
        if requestedMode == ExpenseAllocationMode.SINGLE_MONTH, let fixed, fixed.type == FixedItemType.EXPENSE {
            return CsvPreviewEditing.allocation(forInterval: fixed.interval)
        }
        switch requestedMode {
        case ExpenseAllocationMode.ANNUAL_SPREAD: return (requestedMode, 12)
        case ExpenseAllocationMode.CUSTOM_RANGE: return (requestedMode, requestedSpreadCount.coerceIn(2, 60))
        default: return (requestedMode, 1)
        }
    }

    /// Deletes the month's auto placeholders of a Fixposten and collects them for undo.
    func removeAutoPlaceholdersForFixed(_ fixedItemId: Int, _ yearMonth: String, _ txType: String, _ deleted: inout [TransactionEntity]) {
        for p in repository.transactions where p.isAutoGeneratedFixed && p.fixedItemId == fixedItemId && p.yearMonth == yearMonth && p.type == txType {
            if deleted.none({ $0.id == p.id }) { deleted.append(p) }
            repository.deleteTransaction(p)
        }
    }

    /// The planned day of a Fixposten follows its latest real booking.
    @discardableResult
    func syncFixedItemDayOfMonth(_ fixedItemId: Int, _ snapshots: inout [Int: FixedItemEntity]) -> Int? {
        guard let current = repository.fixedItems.first(where: { $0.id == fixedItemId }),
              let day = FixedItemCalculations.resolveLatestFixedDayOfMonth(fixedItemId, repository.transactions), day != current.dayOfMonth
        else { return nil }
        if snapshots[current.id] == nil { snapshots[current.id] = current }
        repository.upsertFixedItem(current.copy { $0.dayOfMonth = day })
        return day
    }

    static func isCompatibleTypeForCategorySync(_ a: String, _ b: String) -> Bool {
        let expenseSide = [TransactionType.EXPENSE, TransactionType.REFUND]
        return a == b || (expenseSide.contains(a) && expenseSide.contains(b))
    }
}
