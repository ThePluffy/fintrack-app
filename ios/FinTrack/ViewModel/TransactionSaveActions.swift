import Foundation

/// Everything the booking sheet hands over when a booking is saved.
struct TransactionSaveRequest {
    var existing: TransactionEntity?
    var merchantInput: String
    var rawPurpose = ""
    var amountCents: Int
    var type: String
    var yearMonth: String
    var dayOfMonth: Int
    var accountId: Int
    var categoryId: Int?
    var allocationMode = ExpenseAllocationMode.SINGLE_MONTH
    var spreadMonthsCount = 1
    var incomeAllocationScope = IncomeAllocationScope.MONTHLY
    var fixedItemId: Int?
    var rememberMerchantRule = false
    /// If set, the linked Fixposten gets this amount.
    var fixedItemAdjustmentCents: Int?
    /// If set, a new annual Fixposten with this title is created and linked.
    var createNewFixedItemTitle: String?
    var linkedRefundTxId: Int?
    var refundTargetYearMonth: String?
    /// Link every booking of this merchant to the Fixposten (and learn a rule for it).
    var applyFixedRuleToAll = false
    /// First month of a spread cost, nil = month of the booking.
    var spreadStartYearMonth: String?
    var savingsGoalId: Int?
    var transferAccountId: Int?
    var isManualCashDeposit = false
    var splitSpec: TransactionSplitSpec?
    /// Costs of an income ("Versand"); nil keeps the current ones.
    var linkedCostExpenseIds: [Int]?
}

extension AppModel {
    /// Saves a booking with refund detection, merchant rule, Fixposten, split and transfer handling. All writes land
    /// together or not at all, and one undo step reverts the whole save.
    func saveTransaction(_ request: TransactionSaveRequest) {
        perform {
            // The form may be older than the booking: the edits are applied to its current state, and a booking deleted
            // meanwhile is not brought back
            let fresh = request.existing.flatMap { repository.transaction($0.id) }
            if request.existing != nil && fresh == nil {
                emitMessage("Die Buchung wurde inzwischen gelöscht – nichts gespeichert.")
                return
            }
            var hint: String?
            if let old = fresh, old.amountCents != request.amountCents || old.type != request.type || old.yearMonth != request.yearMonth {
                hint = linkedBookingsHint(old)
            }
            var r = request
            r.existing = fresh
            TransactionSave(self, r).run()
            if let hint { emitMessage(hint) }
        }
    }

    /// "Hinweis: …" when refunds, split parts or shares hang on a booking and may no longer fit after a change.
    func linkedBookingsHint(_ tx: TransactionEntity) -> String? {
        let all = repository.transactions
        let parts = [
            (all.countOf { $0.linkedRefundTxId == tx.id && $0.id != tx.id }, "Erstattung(en)"), (all.countOf { $0.splitParentTxId == tx.id }, "Teilbuchung(en)"),
            (all.countOf { $0.costOfIncomeTxId == tx.id }, "Kosten"), (repository.iouSharesForExpense(tx.id).count, "Auslage(n)"),
        ].filter { $0.0 > 0 }.map { "\($0.0) \($0.1)" }
        if parts.isEmpty { return nil }
        return "Hinweis: Mit dieser Buchung sind \(parts.joined(separator: ", ")) verknüpft – bitte prüfen, ob sie noch passen."
    }
}

/// One save: first decide what the booking looks like, then store it and run the follow-up changes. Everything that
/// changes is recorded here for undo.
@MainActor
private final class TransactionSave {
    private let model: AppModel
    private let r: TransactionSaveRequest
    private var repository: FinanceRepository { model.repository }
    private var committer: ImportCommitter { model.committer }

    // What changed besides the booking itself
    private var createdAccounts: [AccountEntity] = []
    private var createdFixed: FixedItemEntity?
    private var fixedSnapshots: [Int: FixedItemEntity] = [:]
    private var syncedPlaceholders: [TransactionEntity] = []
    private var retroPayPal: [TransactionEntity] = []
    private var createdSplitTxId: Int?
    private var costLinkChanges: [TxChange] = []
    private var goalSnapshots: [SavingsGoalEntity] = []
    private var releasedPartner: TransactionEntity?
    private var deletedAutoPlaceholders: [TransactionEntity] = []
    private var retroFixedUpdated: [TransactionEntity] = []
    private var retroCategoryUpdated: [TransactionEntity] = []
    private var prevRule: MerchantRuleEntity?
    private var createdRule: MerchantRuleEntity?
    private var movedRefunds: [TransactionEntity] = []
    private var affectedMonths: Set<String> = []

    // Result of the first phase
    private var tx: TransactionEntity!
    private var linkedFixed: FixedItemEntity?
    private var split: TransactionSplitSpec?
    private var isIncomeBackPay = false
    private var savedId = 0

    init(_ model: AppModel, _ r: TransactionSaveRequest) {
        self.model = model
        self.r = r
    }

    func run() {
        resolveBooking()
        savedId = repository.upsertTransaction(tx)
        let saved = tx.copy { $0.id = savedId }
        if let split { saveSplitPart(split) }
        if saved.type == TransactionType.INCOME && saved.fixedItemId == nil {
            costLinkChanges = r.linkedCostExpenseIds.map { model.relinkIncomeCosts(savedId, Set($0)) } ?? []
        } else if r.existing?.type == TransactionType.INCOME {
            costLinkChanges = model.relinkIncomeCosts(savedId, [])
        }
        goalSnapshots = repository.syncSavingsGoalsForChanges([(r.existing, saved)] + costLinkChanges.map { ($0.0, $0.1) })
        updateTransferPartner()
        affectedMonths.insert(r.yearMonth)
        if let t = tx.refundTargetYearMonth { affectedMonths.insert(t) }
        let newDay = linkToFixedItem()
        learnMerchantRule()
        moveLinkedRefunds()
        replaceBackPayPlaceholders()
        if let old = r.existing?.fixedItemId, old != tx.fixedItemId { committer.syncFixedItemDayOfMonth(old, &fixedSnapshots) }

        model.pushUndo(undoLabel(newDay)) { self.revert() }
        if (tx.type == TransactionType.INCOME && tx.savingsGoalId == nil) || split?.splitType == TransactionType.INCOME,
           let step = committer.offsetCashDeposits() {
            model.pushUndo(step.label, step.revert)
        }
        affectedMonths.forEach(model.checkBudgets)
    }

    // MARK: Phase 1, what the booking looks like

    private func resolveBooking() {
        let existing = r.existing
        let accountId = model.ensureAccountId(r.accountId, &createdAccounts)
        let typedName = r.merchantInput.trimmed
        let day = r.dayOfMonth.coerceIn(1, DateUtils.daysInMonth(r.yearMonth))
        split = r.splitSpec.takeIf { $0.splitAmountCents >= 1 && $0.splitAmountCents < r.amountCents }
        let cents = r.amountCents - (split?.splitAmountCents ?? 0)

        let chosenFixedId = createOrAdjustFixedItem(accountId, day, cents)
        let preliminaryName = typedName.isNotBlank ? typedName
            : MerchantNameExtractor.extractCleanName(r.rawPurpose, r.merchantInput)
        let recognized = recognizeNewIncome(accountId, preliminaryName, cents, chosenFixedId)
        // Only expenses and incomes can belong to a Fixposten
        let fixedId = recognized.type == TransactionType.EXPENSE || recognized.type == TransactionType.INCOME ? chosenFixedId : nil
        let (type, transferAccountId) = resolveTransferTarget(recognized.type, accountId)

        let accounts = repository.accounts.associateBy(\.id)
        let name = typedName.isNotBlank ? typedName
            : type == TransactionType.TRANSFER ? transferTitle(accounts[accountId], transferAccountId.flatMap { accounts[$0] }) : preliminaryName
        linkedFixed = fixedId.flatMap { f in repository.fixedItems.first { $0.id == f } }
        // A transfer has no category; otherwise an empty category comes from the Fixposten
        let categoryId = type == TransactionType.TRANSFER ? nil : recognized.categoryId ?? linkedFixed?.categoryId

        // A monthly share stays a share when e.g. only its category changes; another amount is the real payment
        let isShare = existing?.isProratedFixedShare == true
        let keepsShare = isShare && cents == existing!.amountCents && fixedId == existing!.fixedItemId
        let alloc = committer.resolveAllocationForFixedItem(keepsShare ? nil : linkedFixed, r.allocationMode, r.spreadMonthsCount)
        let goalId = type == TransactionType.INCOME && fixedId == nil ? r.savingsGoalId : nil
        // Back payment of an income for several months (savings-goal incomes stay in their month)
        isIncomeBackPay = type == TransactionType.INCOME && r.allocationMode == ExpenseAllocationMode.CUSTOM_RANGE && goalId == nil
        let isSpread = (type == TransactionType.EXPENSE && alloc.mode != ExpenseAllocationMode.SINGLE_MONTH) || isIncomeBackPay

        // A manual cash deposit is marked in the purpose of a typed income on a non-cash account
        let wasCashDeposit = existing.map(CashDepositMatcher.hasManualCashDepositMarker) ?? false
        let canMark = type == TransactionType.INCOME && (existing?.externalHash).isNullOrBlank
            && accounts[accountId].map(CashDepositMatcher.isCashAccount) != true
        let newlyMarked = canMark && r.isManualCashDeposit && !wasCashDeposit

        // A monthly share turned into the real payment drops the "monatlicher Anteil" text
        var purpose = isShare && !keepsShare ? "" : r.rawPurpose.ifBlank((existing?.rawPurpose).orEmpty)
        if canMark { purpose = CashDepositMatcher.withManualCashDepositMarker(purpose, r.isManualCashDeposit) }
        else if wasCashDeposit { purpose = CashDepositMatcher.withManualCashDepositMarker(purpose, false) }
        if let split {
            purpose = CashDepositMatcher.appendSplitNote(purpose, currentBeforeSplitCents: r.amountCents, newlySplitCents: split.splitAmountCents)
        }

        tx = TransactionEntity(
            id: existing?.id ?? 0, merchantName: name, rawPurpose: purpose, amountCents: cents, type: type, yearMonth: r.yearMonth, dayOfMonth: day,
            dateKey: DateUtils.makeDateKey(r.yearMonth, day), accountId: accountId, categoryId: categoryId, fixedItemId: fixedId)
        tx.allocationMode = type == TransactionType.EXPENSE ? alloc.mode
            : isIncomeBackPay ? ExpenseAllocationMode.CUSTOM_RANGE : ExpenseAllocationMode.SINGLE_MONTH
        tx.spreadStartYearMonth = (isSpread ? r.spreadStartYearMonth : nil) ?? r.yearMonth
        tx.spreadMonthsCount = type == TransactionType.EXPENSE ? alloc.count : isIncomeBackPay ? r.spreadMonthsCount.coerceIn(1, 60) : 1
        tx.incomeAllocationScope = fixedId != nil ? IncomeAllocationScope.MONTHLY
            : goalId != nil ? IncomeAllocationScope.SAVINGS_GOAL
            : r.incomeAllocationScope == IncomeAllocationScope.SAVINGS_GOAL ? IncomeAllocationScope.MONTHLY : r.incomeAllocationScope
        tx.externalHash = isShare && !keepsShare && fixedId == existing?.fixedItemId ? nil : existing?.externalHash
        tx.linkedRefundTxId = type == TransactionType.REFUND ? recognized.linkedRefundTxId : nil
        tx.refundTargetYearMonth = type == TransactionType.REFUND ? r.refundTargetYearMonth.takeIf { $0.isNotBlank && $0 != r.yearMonth } : nil
        tx.isAutoGeneratedFixed = existing?.isAutoGeneratedFixed == true && (keepsShare || !isShare)
        tx.isHidden = existing?.isHidden ?? false
        // A category chosen for this booking only is "manual"; one remembered as merchant rule is not
        tx.isCategoryManual = categoryId != nil && !r.rememberMerchantRule
            && (existing == nil || existing?.categoryId != categoryId || existing?.isCategoryManual == true)
        tx.transferAccountId = transferAccountId
        tx.isTransferReviewed = !newlyMarked
            && (existing?.isTransferReviewed == true || existing?.type == TransactionType.TRANSFER || type == TransactionType.TRANSFER)
        tx.savingsGoalId = goalId
        tx.splitParentTxId = existing?.splitParentTxId
        tx.costOfIncomeTxId = type == TransactionType.EXPENSE && fixedId == nil ? existing?.costOfIncomeTxId : nil
        tx.createdAt = existing?.createdAt ?? nowMillis()
    }

    /// "Als neuen Fixposten anlegen" or "Fixposten-Betrag anpassen". Returns the Fixposten the booking is linked to.
    private func createOrAdjustFixedItem(_ accountId: Int, _ day: Int, _ cents: Int) -> Int? {
        if let title = r.createNewFixedItemTitle, title.isNotBlank {
            let new = FixedItemEntity(
                title: title.trimmed, type: r.type == TransactionType.INCOME ? FixedItemType.INCOME : FixedItemType.EXPENSE, amountCents: cents,
                interval: BillingInterval.ANNUAL, dayOfMonth: day, categoryId: r.categoryId, accountId: accountId, isContract: false)
                .copy { $0.startYearMonth = min(r.yearMonth, DateUtils.currentYearMonth()) }
            let id = repository.upsertFixedItem(new)
            createdFixed = new.copy { $0.id = id }
            return id
        }
        guard let fixedId = r.fixedItemId, let amount = r.fixedItemAdjustmentCents, let target = repository.fixedItems.first(where: { $0.id == fixedId })
        else { return r.fixedItemId }
        if fixedSnapshots[target.id] == nil { fixedSnapshots[target.id] = target }
        let adjusted = target.copy { $0.amountCents = amount }
        repository.upsertFixedItem(adjusted)
        // Otherwise e.g. the November auto-booking keeps the old amount after adjusting it via October
        syncedPlaceholders = model.syncAutoPlaceholders(adjusted, exceptTxId: r.existing?.id)
        return fixedId
    }

    /// A new income typed by hand may be recognised: Trade Republic interest gets "Zinsen", an Amazon payment becomes a
    /// refund of the latest matching purchase, a repeated PayPal sender goes to "Freizeit".
    private func recognizeNewIncome(_ accountId: Int, _ name: String, _ cents: Int, _ fixedId: Int?)
        -> (type: String, categoryId: Int?, linkedRefundTxId: Int?) {
        let typedCategory = r.type == TransactionType.TRANSFER ? nil : r.categoryId
        let asTyped = (type: r.type, categoryId: typedCategory, linkedRefundTxId: r.linkedRefundTxId)
        if r.existing != nil || r.type != TransactionType.INCOME || r.isManualCashDeposit { return asTyped }
        let account = repository.accounts.first { $0.id == accountId }
        if let account, MerchantNameExtractor.isTradeRepublicInterest(
            account.name, name, r.rawPurpose, cents) {
            return (r.type, typedCategory ?? repository.categories.first { $0.name.equalsIgnoreCase("Zinsen") }?.id, r.linkedRefundTxId)
        }
        if r.savingsGoalId == nil && MerchantNameExtractor.isAutoRefundMerchant(name, "\(r.merchantInput) \(r.rawPurpose)") {
            let expense = repository.transactions.filter {
                $0.type == TransactionType.EXPENSE && !$0.isAutoGeneratedFixed && $0.merchantName.equalsIgnoreCase(name) && $0.amountCents >= cents
            }.maxBy(\.dateKey)
            return (TransactionType.REFUND, typedCategory ?? expense?.categoryId, r.linkedRefundTxId ?? expense?.id)
        }
        guard let account, account.name.containsIgnoreCase("paypal"), fixedId == nil else { return asTyped }
        let earlier = repository.transactions.filter {
            $0.accountId == accountId && $0.type == TransactionType.INCOME && $0.merchantName.equalsIgnoreCase(name)
        }
        guard !earlier.isEmpty, let freizeit = repository.categories.first(where: { $0.name.containsIgnoreCase("freizeit") })?.id else { return asTyped }
        retroPayPal = earlier.filter { $0.categoryId == nil }
        model.put(retroPayPal.map { t in t.copy { $0.categoryId = freizeit } })
        return (r.type, typedCategory ?? freizeit, r.linkedRefundTxId)
    }

    /// The chosen target, the previous one or the PayPal account. A transfer without another account is an expense.
    private func resolveTransferTarget(_ type: String, _ accountId: Int) -> (String, Int?) {
        if type != TransactionType.TRANSFER { return (type, nil) }
        // The receiving side of a transfer has no target of its own and stays the receiving side
        if let e = r.existing, e.isTransferCounterpart, e.accountId == accountId, r.transferAccountId == nil { return (type, nil) }
        guard let raw = r.transferAccountId ?? r.existing?.transferAccountId ?? PayPalTransferMatcher.findPayPalAccount(repository.accounts)?.id
        else { return (TransactionType.EXPENSE, nil) }
        let target = model.ensureAccountId(raw, &createdAccounts)
        return target == accountId ? (TransactionType.EXPENSE, nil) : (type, target)
    }

    private func transferTitle(_ from: AccountEntity?, _ to: AccountEntity?) -> String {
        let fromCash = from.map(CashDepositMatcher.isCashAccount) ?? false, toCash = to.map(CashDepositMatcher.isCashAccount) ?? false
        return toCash && !fromCash ? "Geld abheben" : fromCash && !toCash ? "Bareinzahlung" : "Umbuchung"
    }

    // MARK: Phase 2, follow-up changes

    private func saveSplitPart(_ split: TransactionSplitSpec) {
        let main = tx!
        var part = TransactionEntity(
            merchantName: split.splitMerchantName.trimmed, rawPurpose: "Teilbetrag von \(main.merchantName) (\(CurrencyUtils.formatEuro(r.amountCents)))",
            amountCents: split.splitAmountCents, type: split.splitType, yearMonth: main.yearMonth, dayOfMonth: main.dayOfMonth, dateKey: main.dateKey,
            accountId: main.accountId, categoryId: nil)
        if split.splitType == TransactionType.TRANSFER {
            let other = split.splitTransferTargetAccountId.map { model.ensureAccountId($0, &createdAccounts) }.takeIf { $0 != main.accountId }
            // Money coming in: the part came from the other account; money going out: it goes there
            let incoming = main.type == TransactionType.INCOME || main.type == TransactionType.REFUND
            if incoming, let other { part.accountId = other; part.transferAccountId = main.accountId } else { part.transferAccountId = other }
            let accounts = repository.accounts.associateBy(\.id)
            part.merchantName = part.merchantName.ifBlank(transferTitle(accounts[part.accountId], part.transferAccountId.flatMap { accounts[$0] }))
            part.isTransferReviewed = true
        } else {
            part.merchantName = part.merchantName.ifBlank(main.merchantName)
            part.categoryId = split.splitCategoryId
            part.isCategoryManual = split.splitCategoryId != nil
            let category = repository.categories.first { $0.id == split.splitCategoryId }
            if split.splitType == TransactionType.INCOME && category?.isIncome == true && category?.budgetPeriod == BudgetPeriod.ANNUAL {
                part.incomeAllocationScope = IncomeAllocationScope.ANNUAL
            }
        }
        part.splitParentTxId = savedId
        createdSplitTxId = repository.upsertTransaction(part)
    }

    /// Still the same side of the same transfer: the other side follows the amount. Any other change releases it,
    /// because it would create money on one account or lose it on the other.
    private func updateTransferPartner() {
        guard let old = r.existing else { return }
        let keepsRole = old.type == TransactionType.TRANSFER && tx.type == TransactionType.TRANSFER
            && (old.isTransferCounterpart ? old.accountId == tx.accountId && tx.transferAccountId == nil : old.transferAccountId == tx.transferAccountId)
        if keepsRole {
            if old.amountCents != tx.amountCents { releasedPartner = model.resizeTransferPartner(old, tx.amountCents) }
        } else if old.type != tx.type || old.transferAccountId != tx.transferAccountId || old.accountId != tx.accountId || old.amountCents != tx.amountCents {
            releasedPartner = model.releaseTransferPartner(old)
        }
    }

    /// A real booking replaces the auto-booking of its month and moves the planned day. Returns the new day, if changed.
    private func linkToFixedItem() -> Int? {
        guard let fixedId = tx.fixedItemId, !tx.isAutoGeneratedFixed else { return nil }
        committer.removeAutoPlaceholdersForFixed(fixedId, r.yearMonth, tx.type, &deletedAutoPlaceholders)
        if r.applyFixedRuleToAll && tx.merchantName.isNotBlank { linkMerchantToFixedItem(fixedId) }
        return committer.syncFixedItemDayOfMonth(fixedId, &fixedSnapshots)
    }

    /// Links all recurring bookings of this merchant to the Fixposten, via a merchant rule.
    private func linkMerchantToFixedItem(_ fixedId: Int) {
        let already = model.findRule(tx.merchantName)
        let rule = model.ruleFor(
            tx.merchantName, already, categoryId: tx.categoryId ?? linkedFixed?.categoryId ?? already?.categoryId ?? 0, linkedFixedItemId: fixedId)
        storeRule(rule, already)
        let key = tx.merchantName.trimmed.lowercased()
        for other in repository.transactions where other.id != savedId && !other.isAutoGeneratedFixed && other.type == tx.type
            && (linkedFixed == nil || other.fixedItemId == fixedId || CsvFixedItemMatching.isPlausibleFixedAmount(linkedFixed!, other.amountCents))
            && (other.merchantName.trimmed.lowercased() == key || CsvMerchantRuleMatching.matchesMerchantRule(other.merchantName, other.rawPurpose, rule)) {
            // A category the user set by hand on that booking stays
            let nextCategory = other.isCategoryManual && other.categoryId != nil ? other.categoryId
                : tx.categoryId ?? other.categoryId ?? linkedFixed?.categoryId
            if other.fixedItemId != fixedId || other.categoryId != nextCategory {
                retroFixedUpdated.append(other)
                let alloc = committer.resolveAllocationForFixedItem(linkedFixed, other.allocationMode, other.spreadMonthsCount)
                repository.upsertTransaction(other.copy {
                    $0.fixedItemId = fixedId
                    $0.categoryId = nextCategory
                    if other.type == TransactionType.EXPENSE { $0.allocationMode = alloc.mode; $0.spreadMonthsCount = alloc.count }
                    if other.type == TransactionType.INCOME { $0.incomeAllocationScope = IncomeAllocationScope.MONTHLY }
                })
                affectedMonths.insert(other.yearMonth)
            }
            committer.removeAutoPlaceholdersForFixed(fixedId, other.yearMonth, other.type, &deletedAutoPlaceholders)
        }
    }

    /// Only when the user ticked "Kategorie für diesen Anbieter merken"; manually assigned bookings are never changed.
    private func learnMerchantRule() {
        let name = tx.merchantName
        guard let categoryId = tx.categoryId, r.rememberMerchantRule, name.isNotBlank, !MerchantNameExtractor.isGenericTechnicalLabel(name) else { return }
        let category = repository.categories.first { $0.id == categoryId }
        // "Für alle Buchungen" of a Fixposten has stored the rule already
        if prevRule == nil && createdRule == nil {
            let already = model.findRule(name)
            storeRule(model.ruleFor(name, already, categoryId: categoryId, linkedFixedItemId: already?.linkedFixedItemId), already)
        }
        let key = name.trimmed.lowercased(), done = Set(retroFixedUpdated.map(\.id))
        for other in repository.transactions where other.id != savedId && !done.contains(other.id) && !other.isAutoGeneratedFixed
            && !(other.isCategoryManual && other.categoryId != nil) && ImportCommitter.isCompatibleTypeForCategorySync(tx.type, other.type)
            && other.merchantName.trimmed.lowercased() == key && other.categoryId != categoryId {
            retroCategoryUpdated.append(other)
            repository.upsertTransaction(other.copy {
                $0.categoryId = categoryId
                $0.incomeAllocationScope = model.incomeScopeInCategory(other, category)
            })
            affectedMonths.insert(other.yearMonth)
        }
    }
    private func storeRule(_ rule: MerchantRuleEntity, _ already: MerchantRuleEntity?) {
        prevRule = already
        let id = repository.upsertMerchantRule(rule)
        if already == nil { createdRule = rule.copy { $0.id = id } }
    }

    private func moveLinkedRefunds() {
        if let old = r.existing, old.type == TransactionType.EXPENSE, tx.type == TransactionType.EXPENSE {
            movedRefunds += model.moveLinkedRefundsWithExpense(old, tx.categoryId)
        }
        for before in retroFixedUpdated + retroCategoryUpdated {
            movedRefunds += model.moveLinkedRefundsWithExpense(before, repository.transaction(before.id)?.categoryId)
        }
        movedRefunds.forEach { affectedMonths.insert(BookingImpactCalculations.effectiveRefundYearMonth($0)) }
    }

    /// A back payment linked to a Fixposten replaces the auto-bookings of every month it covers.
    private func replaceBackPayPlaceholders() {
        guard isIncomeBackPay, let fixedId = tx.fixedItemId, let spread = BookingImpactCalculations.incomeSpread(tx) else { return }
        for ym in BookingImpactCalculations.spreadMonths(spread) {
            committer.removeAutoPlaceholdersForFixed(fixedId, ym, TransactionType.INCOME, &deletedAutoPlaceholders)
            affectedMonths.insert(ym)
        }
    }

    private func undoLabel(_ newDay: Int?) -> String {
        var s = "Buchung „\(tx.merchantName)“ \(r.existing == nil ? "gespeichert" : "aktualisiert")"
        if let split { s += " · \(CurrencyUtils.formatEuro(split.splitAmountCents)) abgetrennt" }
        if !retroCategoryUpdated.isEmpty { s += " · \(retroCategoryUpdated.count) weitere Buchungen aktualisiert" }
        if !retroFixedUpdated.isEmpty { s += " · \(retroFixedUpdated.count) weitere mit Fixposten verknüpft" }
        if let newDay { s += " · Plantag auf \(newDay). aktualisiert" }
        if !movedRefunds.isEmpty { s += " · Kategorie \(model.linkedRefundsText(movedRefunds.count)) angepasst" }
        return s
    }

    private func revert() {
        model.put(movedRefunds)
        model.putBack(costLinkChanges)
        if let createdSplitTxId { repository.deleteTransactionById(createdSplitTxId) }
        if let old = r.existing { repository.upsertTransaction(old) } else { repository.deleteTransactionById(savedId) }
        if let releasedPartner { repository.upsertTransaction(releasedPartner) }
        for list in [syncedPlaceholders, retroPayPal, retroFixedUpdated, retroCategoryUpdated, deletedAutoPlaceholders] { model.put(list) }
        if let prevRule { repository.upsertMerchantRule(prevRule) } else if let createdRule { repository.deleteMerchantRule(createdRule) }
        if let createdFixed { repository.deleteFixedItem(createdFixed) }
        model.put(Array(fixedSnapshots.values))
        model.put(goalSnapshots)
        createdAccounts.forEach(repository.deleteAccount)
    }
}
