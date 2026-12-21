import Foundation

/// After parsing: user edits in the import preview, turning a preview row into a stored booking, and applying a
/// merchant rule to an existing booking.
enum CsvPreviewEditing {
    /// How a payment of a Fixposten is spread over the months it pays for.
    static func allocation(forInterval interval: String) -> (mode: String, count: Int) {
        switch interval {
        case BillingInterval.ANNUAL: (ExpenseAllocationMode.ANNUAL_SPREAD, 12)
        case BillingInterval.SEMI_ANNUAL: (ExpenseAllocationMode.CUSTOM_RANGE, 6)
        case BillingInterval.QUARTERLY: (ExpenseAllocationMode.CUSTOM_RANGE, 3)
        default: (ExpenseAllocationMode.SINGLE_MONTH, 1)
        }
    }

    static func toTransactionEntity(_ item: ImportPreviewItem, categories: [CategoryEntity] = [], fixedItems: [FixedItemEntity] = []) -> TransactionEntity {
        let cat = item.categoryId.flatMap { id in categories.first { $0.id == id } }
        let isTransfer = item.type == TransactionType.TRANSFER, isRefund = item.type == TransactionType.REFUND
        let fixedId = item.type == TransactionType.EXPENSE || item.type == TransactionType.INCOME ? item.linkedFixedItemId : nil
        let fixed = fixedId.flatMap { id in fixedItems.first { $0.id == id } }
        let alloc = item.type == TransactionType.EXPENSE && fixed != nil ? allocation(forInterval: fixed!.interval) : (ExpenseAllocationMode.SINGLE_MONTH, 1)
        let annualIncome = item.type == TransactionType.INCOME && fixedId == nil && cat?.isIncome == true && cat?.budgetPeriod == BudgetPeriod.ANNUAL
        return TransactionEntity(
            merchantName: item.merchantName, rawPurpose: item.rawPurpose, amountCents: item.amountCents, type: item.type,
            yearMonth: item.yearMonth, dayOfMonth: item.dayOfMonth, dateKey: item.dateKey, accountId: item.accountId,
            categoryId: isTransfer ? nil : item.categoryId, fixedItemId: fixedId, allocationMode: alloc.0, spreadStartYearMonth: item.yearMonth,
            spreadMonthsCount: alloc.1, incomeAllocationScope: annualIncome ? IncomeAllocationScope.ANNUAL : IncomeAllocationScope.MONTHLY,
            externalHash: item.externalHash, linkedRefundTxId: isRefund ? item.linkedRefundTxId : nil,
            refundTargetYearMonth: isRefund ? item.refundTargetYearMonth.takeIf { $0.isNotBlank && $0 != item.yearMonth } : nil,
            isCategoryManual: isTransfer ? false : item.isCategoryManual, transferAccountId: isTransfer ? item.transferAccountId : nil,
            isTransferReviewed: isTransfer)
    }

    /// Bookings whose category was assigned by the user always keep their category and income scope.
    static func applyMerchantRuleToTransaction(
        _ tx: TransactionEntity, _ rule: MerchantRuleEntity, _ catMap: [Int: CategoryEntity], _ fixedMap: [Int: FixedItemEntity]
    ) -> TransactionEntity {
        let ruleFixed = rule.linkedFixedItemId.flatMap { fixedMap[$0] }.takeIf { f in
            (tx.fixedItemId == f.id || CsvFixedItemMatching.isPlausibleFixedAmount(f, tx.amountCents))
                && ((tx.type == TransactionType.EXPENSE && f.type == FixedItemType.EXPENSE) || (tx.type == TransactionType.INCOME && f.type == FixedItemType.INCOME))
        }
        let newFixedId = ruleFixed?.id ?? tx.fixedItemId
        let keepManual = tx.isCategoryManual && tx.categoryId != nil
        let newCategoryId: Int?
        if keepManual || tx.type == TransactionType.TRANSFER { newCategoryId = tx.categoryId }
        else if rule.categoryId > 0 { newCategoryId = rule.categoryId }
        else { newCategoryId = tx.categoryId ?? ruleFixed?.categoryId }
        // Rename only under the same condition as the import: a rule found only in the purpose must not rename
        let o = rule.displayNameOverride.trimmed
        let canRename = o.isNotBlank && (CsvMerchantRuleMatching.containsWholeWordPattern(tx.merchantName, rule.pattern)
            || MerchantNameExtractor.isGenericTechnicalLabel(tx.merchantName) || o.containsIgnoreCase(tx.merchantName.trimmed)
            || tx.merchantName.containsIgnoreCase(o))
        let cat = newCategoryId.flatMap { catMap[$0] }
        return tx.copy {
            if canRename { $0.merchantName = o }
            $0.categoryId = newCategoryId
            $0.fixedItemId = newFixedId
            if keepManual && newFixedId == tx.fixedItemId {
                // keeps its scope
            } else if tx.type == TransactionType.INCOME && newFixedId == nil && cat?.isIncome == true {
                $0.incomeAllocationScope = cat?.budgetPeriod == BudgetPeriod.ANNUAL ? IncomeAllocationScope.ANNUAL : IncomeAllocationScope.MONTHLY
            } else if tx.type == TransactionType.INCOME && newFixedId != nil {
                $0.incomeAllocationScope = IncomeAllocationScope.MONTHLY
            }
            if let ruleFixed, tx.type == TransactionType.EXPENSE, tx.fixedItemId != newFixedId {
                ($0.allocationMode, $0.spreadMonthsCount) = allocation(forInterval: ruleFixed.interval)
            }
        }
    }

    /// Applies a chosen category to the clicked row and to all other rows of the same merchant.
    static func applyCategoryToMerchant(_ items: [ImportPreviewItem], _ clickedItemId: String, _ categoryId: Int?) -> ([ImportPreviewItem], Int) {
        guard let clicked = items.first(where: { $0.id == clickedItemId }) else { return (items, 0) }
        let key = clicked.merchantName.trimmed.lowercased()
        let bulk = !clicked.hasGenericMerchantName && !key.isEmpty && !MerchantNameExtractor.isGenericTechnicalLabel(clicked.merchantName)
        var affected = 0
        let updated = items.map { item in
            let same = bulk && !item.isDuplicate && !item.hasGenericMerchantName && item.merchantName.trimmed.lowercased() == key
            guard item.type != TransactionType.TRANSFER, item.id == clickedItemId || same else { return item }
            affected += 1
            return item.copy { $0.categoryId = categoryId; $0.needsCategoryReview = categoryId == nil }
        }
        return (updated, affected)
    }

    static func updatePreviewItemDetails(
        _ items: [ImportPreviewItem], itemId: String, newMerchantName: String, newType: String, newCategoryId: Int?, applyToSameGroup: Bool = false,
        linkedRefundTxId: Int? = nil, linkedRefundPreviewItemId: String? = nil, refundTargetYearMonth: String? = nil, linkedFixedItemId: Int? = nil,
        fixedItems: [FixedItemEntity] = [], existingTransactions: [TransactionEntity] = [], transferAccountId: Int? = nil
    ) -> ([ImportPreviewItem], Int) {
        guard let target = items.first(where: { $0.id == itemId }) else { return (items, 0) }
        let merchant = newMerchantName.trimmed.ifBlank(target.merchantName)
        let originalKey = target.merchantName.trimmed.lowercased()
        let isRefund = newType == TransactionType.REFUND, isTransfer = newType == TransactionType.TRANSFER
        let finalCatId = isTransfer ? nil : newCategoryId
        let canLinkFixed = newType == TransactionType.INCOME || newType == TransactionType.EXPENSE
        let finalFixedId = canLinkFixed ? linkedFixedItemId : nil
        let fixedTitle = finalFixedId.flatMap { id in fixedItems.first { $0.id == id }?.title ?? target.linkedFixedItemTitle }
        var affected = 0
        let updated = items.map { item -> ImportPreviewItem in
            let isTarget = item.id == itemId
            let group = applyToSameGroup && !item.isDuplicate && !originalKey.isEmpty && item.merchantName.trimmed.lowercased() == originalKey
            guard isTarget || group else { return item }
            affected += 1
            return item.copy {
                $0.merchantName = merchant
                $0.type = newType
                $0.categoryId = finalCatId
                $0.isRefundDetected = isRefund
                $0.needsCategoryReview = !isTransfer && finalCatId == nil
                $0.hasGenericMerchantName = MerchantNameExtractor.isGenericTechnicalLabel(merchant)
                if !isRefund {
                    $0.linkedRefundTxId = nil
                    $0.linkedRefundPreviewItemId = nil
                    $0.refundTargetYearMonth = nil
                } else if isTarget {
                    $0.linkedRefundTxId = linkedRefundTxId
                    $0.linkedRefundPreviewItemId = linkedRefundPreviewItemId
                    $0.refundTargetYearMonth = refundTargetYearMonth.takeIf { $0.isNotBlank && $0 != item.yearMonth }
                }
                $0.linkedFixedItemId = finalFixedId
                $0.linkedFixedItemTitle = fixedTitle
                $0.replacesAutoFixedTxId = item.isDuplicate ? nil
                    : CsvFixedItemMatching.findMatchingAutoFixedPlaceholder(existingTransactions, finalFixedId, item.yearMonth, newType)?.id
                $0.isCategoryManual = !applyToSameGroup && !isTransfer && finalCatId != nil && (finalCatId != target.categoryId || target.isCategoryManual)
                $0.transferAccountId = isTransfer ? (transferAccountId ?? item.transferAccountId).takeIf { $0 != item.accountId } : nil
            }
        }
        return (updated, affected)
    }
}
