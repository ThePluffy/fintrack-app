package com.example.domain

import com.example.data.model.BillingInterval
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType

/**
 * After parsing: user edits in the import preview, turning a preview row into a stored booking, and applying a
 * merchant rule to an existing booking. Part of the CSV import, see [CsvBankImporter].
 */
object CsvPreviewEditing {

    fun toTransactionEntity(
        item: ImportPreviewItem,
        categories: List<CategoryEntity> = emptyList(),
        fixedItems: List<FixedItemEntity> = emptyList()
    ): TransactionEntity {
        val cat = item.categoryId?.let { id -> categories.firstOrNull { it.id == id } }
        val resolvedFixedId = if (item.type == TransactionType.EXPENSE || item.type == TransactionType.INCOME) {
            item.linkedFixedItemId
        } else null
        val matchedFixed = resolvedFixedId?.let { id -> fixedItems.firstOrNull { it.id == id } }

        val (allocMode, spreadCount) = if (item.type == TransactionType.EXPENSE && matchedFixed != null) {
            when (matchedFixed.interval) {
                BillingInterval.ANNUAL -> ExpenseAllocationMode.ANNUAL_SPREAD to 12
                BillingInterval.SEMI_ANNUAL -> ExpenseAllocationMode.CUSTOM_RANGE to 6
                BillingInterval.QUARTERLY -> ExpenseAllocationMode.CUSTOM_RANGE to 3
                else -> ExpenseAllocationMode.SINGLE_MONTH to 1
            }
        } else {
            ExpenseAllocationMode.SINGLE_MONTH to 1
        }

        val resolvedIncomeScope = if (
            item.type == TransactionType.INCOME &&
            resolvedFixedId == null &&
            cat != null &&
            cat.isIncome &&
            cat.budgetPeriod == BudgetPeriod.ANNUAL
        ) {
            IncomeAllocationScope.ANNUAL
        } else {
            IncomeAllocationScope.MONTHLY
        }
        val resolvedRefundTarget = if (
            item.type == TransactionType.REFUND &&
            !item.refundTargetYearMonth.isNullOrBlank() &&
            item.refundTargetYearMonth != item.yearMonth
        ) {
            item.refundTargetYearMonth
        } else null

        return TransactionEntity(
            merchantName = item.merchantName,
            rawPurpose = item.rawPurpose,
            amountCents = item.amountCents,
            type = item.type,
            yearMonth = item.yearMonth,
            dayOfMonth = item.dayOfMonth,
            dateKey = item.dateKey,
            accountId = item.accountId,
            categoryId = if (item.type == TransactionType.TRANSFER) null else item.categoryId,
            fixedItemId = resolvedFixedId,
            allocationMode = allocMode,
            spreadStartYearMonth = item.yearMonth,
            spreadMonthsCount = spreadCount,
            incomeAllocationScope = resolvedIncomeScope,
            externalHash = item.externalHash,
            linkedRefundTxId = if (item.type == TransactionType.REFUND) item.linkedRefundTxId else null,
            refundTargetYearMonth = resolvedRefundTarget,
            isCategoryManual = if (item.type == TransactionType.TRANSFER) false else item.isCategoryManual,
            transferAccountId = if (item.type == TransactionType.TRANSFER) item.transferAccountId else null,
            isTransferReviewed = item.type == TransactionType.TRANSFER
        )
    }

    /**
     * Resolves the updated [TransactionEntity] when applying a [MerchantRuleEntity] to an existing
     * booking. Bookings whose category was manually assigned by the user ([TransactionEntity.isCategoryManual])
     * ALWAYS keep their manually chosen category and income scope even when the merchant rule changes.
     */
    fun applyMerchantRuleToTransaction(
        tx: TransactionEntity,
        rule: MerchantRuleEntity,
        catMap: Map<Long, CategoryEntity>,
        fixedMap: Map<Long, FixedItemEntity>
    ): TransactionEntity {
        val newType = tx.type
        val ruleFixed = rule.linkedFixedItemId?.let { fixedMap[it] }
        val fixedCompatible = ruleFixed != null &&
            (tx.fixedItemId == ruleFixed.id || CsvFixedItemMatching.isPlausibleFixedAmount(ruleFixed, tx.amountCents)) && (
            (newType == TransactionType.EXPENSE && ruleFixed.type == FixedItemType.EXPENSE) ||
                (newType == TransactionType.INCOME && ruleFixed.type == FixedItemType.INCOME)
            )
        val newFixedId = if (fixedCompatible) ruleFixed.id else tx.fixedItemId

        val keepManualCategory = tx.isCategoryManual && tx.categoryId != null
        val newCategoryId = when {
            keepManualCategory -> tx.categoryId
            // A transfer between own accounts has no category, the import leaves it out as well
            newType == TransactionType.TRANSFER -> tx.categoryId
            rule.categoryId > 0L -> rule.categoryId
            fixedCompatible && tx.categoryId == null && ruleFixed.categoryId != null -> ruleFixed.categoryId
            else -> tx.categoryId
        }
        // Rename only under the same condition as the import (canApplyRuleOverride): a rule "Miete" found only in the
        // purpose must not turn "Hausverwaltung Müller" into "Miete".
        val override = rule.displayNameOverride.trim()
        val canRename = override.isNotBlank() && (
            CsvMerchantRuleMatching.containsWholeWordPattern(tx.merchantName, rule.pattern) ||
                MerchantNameExtractor.isGenericTechnicalLabel(tx.merchantName) ||
                override.contains(tx.merchantName.trim(), ignoreCase = true) ||
                tx.merchantName.contains(override, ignoreCase = true)
            )
        val newDisplayName = if (canRename) override else tx.merchantName
        val targetCat = newCategoryId?.let { catMap[it] }
        val newIncomeScope = when {
            keepManualCategory && newFixedId == tx.fixedItemId -> tx.incomeAllocationScope
            newType == TransactionType.INCOME && newFixedId == null && targetCat?.isIncome == true -> {
                if (targetCat.budgetPeriod == BudgetPeriod.ANNUAL) IncomeAllocationScope.ANNUAL else IncomeAllocationScope.MONTHLY
            }
            newType == TransactionType.INCOME && newFixedId != null -> IncomeAllocationScope.MONTHLY
            else -> tx.incomeAllocationScope
        }
        val (newAllocMode, newSpreadCount) = if (newType == TransactionType.EXPENSE && fixedCompatible && tx.fixedItemId != newFixedId) {
            when (ruleFixed.interval) {
                BillingInterval.ANNUAL -> ExpenseAllocationMode.ANNUAL_SPREAD to 12
                BillingInterval.SEMI_ANNUAL -> ExpenseAllocationMode.CUSTOM_RANGE to 6
                BillingInterval.QUARTERLY -> ExpenseAllocationMode.CUSTOM_RANGE to 3
                else -> ExpenseAllocationMode.SINGLE_MONTH to 1
            }
        } else {
            tx.allocationMode to tx.spreadMonthsCount
        }

        return tx.copy(
            merchantName = newDisplayName,
            type = newType,
            categoryId = newCategoryId,
            fixedItemId = newFixedId,
            allocationMode = newAllocMode,
            spreadMonthsCount = newSpreadCount,
            incomeAllocationScope = newIncomeScope
        )
    }

    /**
     * Applies a chosen category to the clicked CSV preview item AND immediately to all other
     * non-duplicate, non-internal-transfer bookings of the same normalized merchant in the preview
     * (skipping bulk propagation for generic placeholder rows without a real merchant name).
     * Returns the updated list alongside the number of affected bookings.
     */
    fun applyCategoryToMerchant(
        items: List<ImportPreviewItem>,
        clickedItemId: String,
        categoryId: Long?
    ): Pair<List<ImportPreviewItem>, Int> {
        val clicked = items.firstOrNull { it.id == clickedItemId } ?: return items to 0
        val merchantKey = clicked.merchantName.trim().lowercase()
        val allowBulkByMerchant = !clicked.hasGenericMerchantName &&
            merchantKey.isNotEmpty() &&
            !MerchantNameExtractor.isGenericTechnicalLabel(clicked.merchantName)
        var affected = 0
        val updated = items.map { item ->
            val isSameMerchant = allowBulkByMerchant &&
                !item.isDuplicate &&
                item.type != TransactionType.TRANSFER &&
                !item.hasGenericMerchantName &&
                item.merchantName.trim().lowercase() == merchantKey
            if ((item.id == clickedItemId && item.type != TransactionType.TRANSFER) || isSameMerchant) {
                affected++
                item.copy(
                    categoryId = categoryId,
                    needsCategoryReview = categoryId == null
                )
            } else {
                item
            }
        }
        return updated to affected
    }

    /**
     * Updates merchant name, booking type, category, refund linking/target month, fixed-item link, and transfer target
     * for a CSV preview item (and optionally all other non-duplicate items sharing the original merchant).
     * Returns the updated item list alongside the number of affected items.
     */
    fun updatePreviewItemDetails(
        items: List<ImportPreviewItem>,
        itemId: String,
        newMerchantName: String,
        newType: String,
        newCategoryId: Long?,
        applyToSameGroup: Boolean = false,
        linkedRefundTxId: Long? = null,
        linkedRefundPreviewItemId: String? = null,
        refundTargetYearMonth: String? = null,
        linkedFixedItemId: Long? = null,
        fixedItems: List<FixedItemEntity> = emptyList(),
        existingTransactions: List<TransactionEntity> = emptyList(),
        transferAccountId: Long? = null
    ): Pair<List<ImportPreviewItem>, Int> {
        val target = items.firstOrNull { it.id == itemId } ?: return items to 0
        val cleanedMerchant = newMerchantName.trim().ifBlank { target.merchantName }
        val originalKey = target.merchantName.trim().lowercase()
        val isGenericNow = MerchantNameExtractor.isGenericTechnicalLabel(cleanedMerchant)
        val isRefund = newType == TransactionType.REFUND
        val isTransfer = newType == TransactionType.TRANSFER
        val finalCatId = if (isTransfer) null else newCategoryId

        val compatibleFixedType = when (newType) {
            TransactionType.INCOME -> FixedItemType.INCOME
            TransactionType.EXPENSE -> FixedItemType.EXPENSE
            else -> null
        }
        val resolvedFixed = if (compatibleFixedType != null && linkedFixedItemId != null) {
            fixedItems.firstOrNull { it.id == linkedFixedItemId && it.type == compatibleFixedType }
        } else null
        val finalFixedId = if (compatibleFixedType != null) (resolvedFixed?.id ?: linkedFixedItemId) else null
        val finalFixedTitle = if (finalFixedId != null) {
            resolvedFixed?.title ?: fixedItems.firstOrNull { it.id == finalFixedId }?.title ?: target.linkedFixedItemTitle
        } else null

        var affected = 0
        val updated = items.map { item ->
            val matchesGroup = applyToSameGroup &&
                !item.isDuplicate &&
                originalKey.isNotEmpty() &&
                item.merchantName.trim().lowercase() == originalKey
            if (item.id == itemId || matchesGroup) {
                affected++
                val isTargetItem = item.id == itemId
                val normalizedRefundTarget = if (isRefund && !refundTargetYearMonth.isNullOrBlank() && refundTargetYearMonth != item.yearMonth) {
                    refundTargetYearMonth
                } else null
                val replacedAuto = if (finalFixedId != null && !item.isDuplicate) {
                    CsvFixedItemMatching.findMatchingAutoFixedPlaceholder(
                        existingTransactions = existingTransactions,
                        fixedItemId = finalFixedId,
                        yearMonth = item.yearMonth,
                        txType = newType
                    )?.id
                } else null

                val isManualSingleRow = !isTransfer && !applyToSameGroup && finalCatId != null &&
                    (finalCatId != target.categoryId || target.isCategoryManual)
                val resolvedTransferTarget = if (isTransfer) {
                    (transferAccountId ?: item.transferAccountId)?.takeIf { it != item.accountId }
                } else null
                item.copy(
                    merchantName = cleanedMerchant,
                    type = newType,
                    categoryId = finalCatId,
                    isRefundDetected = isRefund,
                    needsCategoryReview = !isTransfer && finalCatId == null,
                    hasGenericMerchantName = isGenericNow,
                    linkedRefundTxId = if (isRefund && isTargetItem) linkedRefundTxId else if (isRefund) item.linkedRefundTxId else null,
                    linkedRefundPreviewItemId = if (isRefund && isTargetItem) linkedRefundPreviewItemId else if (isRefund) item.linkedRefundPreviewItemId else null,
                    refundTargetYearMonth = if (isRefund && isTargetItem) normalizedRefundTarget else if (isRefund) item.refundTargetYearMonth else null,
                    linkedFixedItemId = finalFixedId,
                    linkedFixedItemTitle = finalFixedTitle,
                    replacesAutoFixedTxId = replacedAuto,
                    isCategoryManual = if (applyToSameGroup) false else isManualSingleRow,
                    transferAccountId = resolvedTransferTarget
                )
            } else {
                item
            }
        }
        return updated to affected
    }
}
