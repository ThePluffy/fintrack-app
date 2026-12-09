package com.example.viewmodel

import com.example.data.model.FixedItemEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.TransactionEntity
import com.example.domain.CsvMerchantRuleMatching
import com.example.domain.CsvPreviewEditing

/**
 * Merchant rules of [FinanzKompassViewModel]: save, apply to existing bookings and delete.
 */
class MerchantRuleActions(
    private val core: ViewModelCore,
    private val transactionHelpers: TransactionHelpers
) {
    private val repository = core.repository

    private data class RuleApplicationResult(
        val updatedTxSnapshots: List<TransactionEntity>,
        val deletedAutoPlaceholders: List<TransactionEntity>,
        val fixedDaySnapshots: Map<Long, FixedItemEntity>
    )

    fun saveMerchantRule(
        existing: MerchantRuleEntity?,
        pattern: String,
        displayNameOverride: String,
        categoryId: Long,
        applyToExisting: Boolean,
        linkedFixedItemId: Long?
    ) {
        core.launchIo {
            val entity = MerchantRuleEntity(
                id = existing?.id ?: 0L,
                pattern = pattern.trim(),
                displayNameOverride = displayNameOverride.trim(),
                categoryId = categoryId,
                linkedFixedItemId = linkedFixedItemId
            )
            val id = repository.upsertMerchantRule(entity)
            val savedRule = entity.copy(id = id)

            val applied = if (applyToExisting) {
                applyRulesInternal(listOf(savedRule))
            } else {
                RuleApplicationResult(emptyList(), emptyList(), emptyMap())
            }

            val msg = buildString {
                append(if (existing == null) "Regel „${entity.pattern}“ gespeichert" else "Regel „${entity.pattern}“ aktualisiert")
                if (applied.updatedTxSnapshots.isNotEmpty()) {
                    append(" · ${applied.updatedTxSnapshots.size} Buchungen angepasst")
                }
            }
            core.pushUndo(msg) {
                if (existing == null) repository.deleteMerchantRule(savedRule)
                else repository.upsertMerchantRule(existing)
                applied.updatedTxSnapshots.forEach { repository.upsertTransaction(it) }
                applied.deletedAutoPlaceholders.forEach { repository.upsertTransaction(it) }
                applied.fixedDaySnapshots.values.forEach { repository.upsertFixedItem(it) }
            }
        }
    }

    fun applyMerchantRuleToExistingTransactions(rule: MerchantRuleEntity) {
        core.launchIo {
            val applied = applyRulesInternal(listOf(rule))
            if (applied.updatedTxSnapshots.isEmpty() && applied.deletedAutoPlaceholders.isEmpty()) {
                core.emitMessage("Keine passenden Buchungen für „${rule.pattern}“ gefunden.")
            } else {
                core.pushUndo("${applied.updatedTxSnapshots.size} Buchungen nach Regel „${rule.pattern}“ aktualisiert") {
                    applied.updatedTxSnapshots.forEach { repository.upsertTransaction(it) }
                    applied.deletedAutoPlaceholders.forEach { repository.upsertTransaction(it) }
                    applied.fixedDaySnapshots.values.forEach { repository.upsertFixedItem(it) }
                }
            }
        }
    }

    fun applyAllMerchantRulesToExistingTransactions() {
        core.launchIo {
            val rules = repository.getMerchantRulesOnce()
            if (rules.isEmpty()) {
                core.emitMessage("Keine Händler-Regeln vorhanden.")
                return@launchIo
            }
            val applied = applyRulesInternal(rules)
            if (applied.updatedTxSnapshots.isEmpty() && applied.deletedAutoPlaceholders.isEmpty()) {
                core.emitMessage("Alle bestehenden Buchungen entsprechen bereits deinen Regeln.")
            } else {
                core.pushUndo("${applied.updatedTxSnapshots.size} Buchungen nach deinen Regeln aktualisiert") {
                    applied.updatedTxSnapshots.forEach { repository.upsertTransaction(it) }
                    applied.deletedAutoPlaceholders.forEach { repository.upsertTransaction(it) }
                    applied.fixedDaySnapshots.values.forEach { repository.upsertFixedItem(it) }
                }
            }
        }
    }

    private suspend fun applyRulesInternal(rules: List<MerchantRuleEntity>): RuleApplicationResult {
        val allTx = repository.getAllTransactionsOnce()
        val catMap = repository.getCategoriesOnce().associateBy { it.id }
        val fixedMap = repository.getFixedItemsOnce().associateBy { it.id }
        val snapshots = mutableListOf<TransactionEntity>()
        val deletedAuto = mutableListOf<TransactionEntity>()
        val touchedFixedIds = mutableSetOf<Long>()
        val fixedDaySnapshots = mutableMapOf<Long, FixedItemEntity>()
        // All rules compete, so applying "Amazon" alone leaves the bookings of a more specific "Amazon Prime" rule alone
        val ruleIds = rules.map { it.id }.toSet()
        val compiledRules = CsvMerchantRuleMatching.compileMerchantRules(repository.getMerchantRulesOnce())

        for (tx in allTx) {
            if (tx.isAutoGeneratedFixed) continue
            val matchingRule = CsvMerchantRuleMatching.findMerchantRule(tx.merchantName, tx.rawPurpose, compiledRules)
                ?.takeIf { it.id in ruleIds }
                ?: continue

            val updatedTx = CsvPreviewEditing.applyMerchantRuleToTransaction(
                tx = tx,
                rule = matchingRule,
                catMap = catMap,
                fixedMap = fixedMap
            )

            if (updatedTx != tx) {
                snapshots.add(tx)
                repository.upsertTransaction(updatedTx)
            }

            if (updatedTx.fixedItemId != null) {
                touchedFixedIds.add(updatedTx.fixedItemId)
                transactionHelpers.removeAutoPlaceholdersForFixed(updatedTx.fixedItemId, tx.yearMonth, updatedTx.type, deletedAuto)
            }
        }

        for (fixedId in touchedFixedIds) {
            transactionHelpers.syncFixedItemDayOfMonth(fixedId, fixedDaySnapshots)
        }
        return RuleApplicationResult(snapshots, deletedAuto, fixedDaySnapshots)
    }

    fun deleteMerchantRule(rule: MerchantRuleEntity) {
        core.launchIo {
            repository.deleteMerchantRule(rule)
            core.pushUndo("Regel „${rule.pattern}“ gelöscht") {
                repository.upsertMerchantRule(rule)
            }
        }
    }
}
