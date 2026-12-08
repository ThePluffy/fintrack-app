package com.example.domain

import com.example.data.model.AccountEntity
import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.InsuranceCheckEntity
import com.example.data.model.IouShareEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.MonthlySavingsEntity
import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TariffAlertEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isTransferCounterpart
import com.example.data.model.UserLifeProfileEntity
import org.json.JSONArray
import org.json.JSONObject

data class FullBackupPayload(
    val accounts: List<AccountEntity>,
    val categories: List<CategoryEntity>,
    val budgets: List<BudgetEntity>,
    val allocations: List<BudgetAllocationEntity>,
    val fixedItems: List<FixedItemEntity>,
    val transactions: List<TransactionEntity>,
    val rules: List<MerchantRuleEntity>,
    val monthlySavings: List<MonthlySavingsEntity>,
    val savingsGoals: List<SavingsGoalEntity>,
    val insuranceChecks: List<InsuranceCheckEntity>,
    val lifeProfile: UserLifeProfileEntity?,
    val tariffAlerts: List<TariffAlertEntity> = emptyList(),
    val iouShares: List<IouShareEntity> = emptyList()
)

object BackupSerializer {

    internal fun resolveRestoredCategoryBudgetPeriod(
        rawBudgetPeriod: String?,
        categoryId: Long,
        categoryName: String,
        annualBudgetCatIds: Set<Long>
    ): String {
        if (!rawBudgetPeriod.isNullOrBlank()) {
            return if (rawBudgetPeriod == BudgetPeriod.ANNUAL) BudgetPeriod.ANNUAL else BudgetPeriod.MONTHLY
        }
        val lower = categoryName.trim().lowercase()
        return if (categoryId in annualBudgetCatIds || lower == "urlaub" || lower == "zinsen") {
            BudgetPeriod.ANNUAL
        } else {
            BudgetPeriod.MONTHLY
        }
    }

    fun exportTransactionsCsv(
        transactions: List<TransactionEntity>,
        accounts: List<AccountEntity>,
        categories: List<CategoryEntity>
    ): String {
        val accMap = accounts.associateBy { it.id }
        val catMap = categories.associateBy { it.id }
        // Without the UTF-8 BOM, Excel (the usual tool for a ;-separated German CSV) shows "HÃ¤ndler" instead of umlauts
        val sb = StringBuilder("\uFEFF")
        sb.appendLine("Datum;Händler;Betrag_EUR;Typ;Konto;Kategorie;Verteilung;Originaltext")
        fun cell(raw: String) = raw.replace(";", ",").replace("\r", " ").replace("\n", " ").replace("\"", "'")
        for (tx in transactions) {
            if (tx.isHidden) continue
            val signedCents = when (tx.type) {
                TransactionType.EXPENSE -> -tx.amountCents
                TransactionType.TRANSFER -> if (tx.isTransferCounterpart) tx.amountCents else -tx.amountCents
                else -> tx.amountCents
            }
            val amountStr = String.format(java.util.Locale.GERMANY, "%.2f", signedCents / 100.0)
            val dateStr = DateUtils.formatDateGerman(tx.dateKey)
            val accName = cell(accMap[tx.accountId]?.name.orEmpty())
            val catName = cell(catMap[tx.categoryId]?.name.orEmpty())
            val merchant = cell(tx.merchantName)
            val raw = cell(tx.rawPurpose)
            sb.appendLine("$dateStr;$merchant;$amountStr;${tx.type};$accName;$catName;${tx.allocationMode};$raw")
        }
        return sb.toString()
    }

    fun exportFullJson(payload: FullBackupPayload): String {
        val root = JSONObject()
        root.put("version", BACKUP_FORMAT_VERSION)
        root.put("exportedAt", System.currentTimeMillis())

        root.put("accounts", JSONArray().apply {
            payload.accounts.forEach { a ->
                put(JSONObject().apply {
                    put("id", a.id); put("name", a.name); put("accountType", a.accountType)
                    put("initialBalanceCents", a.initialBalanceCents); put("iconKey", a.iconKey)
                    put("colorHex", a.colorHex); put("sortOrder", a.sortOrder)
                    a.balanceAnchorCents?.let { put("balanceAnchorCents", it) }
                    put("balanceAnchorDateKey", a.balanceAnchorDateKey)
                    put("balanceAnchorMillis", a.balanceAnchorMillis)
                    put("balanceAnchorSource", a.balanceAnchorSource)
                })
            }
        })

        root.put("categories", JSONArray().apply {
            payload.categories.forEach { c ->
                put(JSONObject().apply {
                    put("id", c.id); put("name", c.name); put("iconKey", c.iconKey)
                    put("colorHex", c.colorHex); put("isIncome", c.isIncome); put("isDefault", c.isDefault)
                    put("budgetPeriod", c.budgetPeriod); put("sortOrder", c.sortOrder)
                })
            }
        })

        root.put("budgets", JSONArray().apply {
            payload.budgets.forEach { b ->
                put(JSONObject().apply {
                    put("id", b.id); put("name", b.name); put("categoryId", b.categoryId)
                    put("limitCents", b.limitCents); put("period", b.period)
                    put("iconKey", b.iconKey); put("colorHex", b.colorHex)
                })
            }
        })

        root.put("allocations", JSONArray().apply {
            payload.allocations.forEach { al ->
                put(JSONObject().apply {
                    put("id", al.id); put("year", al.year); put("targetYearMonth", al.targetYearMonth)
                    put("budgetId", al.budgetId); put("amountCents", al.amountCents); put("note", al.note)
                    put("createdAt", al.createdAt)
                })
            }
        })

        root.put("fixedItems", JSONArray().apply {
            payload.fixedItems.forEach { f ->
                put(JSONObject().apply {
                    put("id", f.id); put("title", f.title); put("type", f.type)
                    put("amountCents", f.amountCents); put("interval", f.interval)
                    put("dayOfMonth", f.dayOfMonth); put("categoryId", f.categoryId ?: JSONObject.NULL)
                    put("accountId", f.accountId ?: JSONObject.NULL); put("isContract", f.isContract)
                    put("providerName", f.providerName); put("cancellationNoticeDays", f.cancellationNoticeDays)
                    put("contractEndDate", f.contractEndDate); put("isActive", f.isActive)
                    put("startYearMonth", f.startYearMonth)
                    put("tariffDetails", f.tariffDetails); put("switchDisadvantages", f.switchDisadvantages)
                    put("bestTariffConfirmedAt", f.bestTariffConfirmedAt)
                    put("isCancelled", f.isCancelled)
                    put("cancellationNoticeMonths", f.cancellationNoticeMonths)
                })
            }
        })

        root.put("transactions", JSONArray().apply {
            payload.transactions.forEach { t ->
                put(JSONObject().apply {
                    put("id", t.id); put("merchantName", t.merchantName); put("rawPurpose", t.rawPurpose)
                    put("amountCents", t.amountCents); put("type", t.type); put("yearMonth", t.yearMonth)
                    put("dayOfMonth", t.dayOfMonth); put("dateKey", t.dateKey); put("accountId", t.accountId)
                    put("categoryId", t.categoryId ?: JSONObject.NULL)
                    put("fixedItemId", t.fixedItemId ?: JSONObject.NULL)
                    put("allocationMode", t.allocationMode); put("spreadStartYearMonth", t.spreadStartYearMonth)
                    put("spreadMonthsCount", t.spreadMonthsCount)
                    put("incomeAllocationScope", t.incomeAllocationScope)
                    put("externalHash", t.externalHash ?: JSONObject.NULL)
                    put("linkedRefundTxId", t.linkedRefundTxId ?: JSONObject.NULL)
                    put("refundTargetYearMonth", t.refundTargetYearMonth ?: JSONObject.NULL)
                    put("isAutoGeneratedFixed", t.isAutoGeneratedFixed)
                    put("transferAccountId", t.transferAccountId ?: JSONObject.NULL)
                    put("isTransferReviewed", t.isTransferReviewed)
                    t.splitParentTxId?.let { put("splitParentTxId", it) }
                    t.costOfIncomeTxId?.let { put("costOfIncomeTxId", it) }
                    put("savingsGoalId", t.savingsGoalId ?: JSONObject.NULL)
                    put("isHidden", t.isHidden)
                    put("isCategoryManual", t.isCategoryManual)
                    put("createdAt", t.createdAt)
                })
            }
        })

        root.put("rules", JSONArray().apply {
            payload.rules.forEach { r ->
                put(JSONObject().apply {
                    put("id", r.id); put("pattern", r.pattern)
                    put("displayNameOverride", r.displayNameOverride)
                    put("categoryId", r.categoryId)
                    put("linkedFixedItemId", r.linkedFixedItemId ?: JSONObject.NULL)
                    put("createdAt", r.createdAt)
                })
            }
        })

        root.put("monthlySavings", JSONArray().apply {
            payload.monthlySavings.forEach { s ->
                put(JSONObject().apply {
                    put("yearMonth", s.yearMonth); put("savedCents", s.savedCents)
                    put("targetAccountId", s.targetAccountId ?: JSONObject.NULL)
                    put("targetGoalId", s.targetGoalId ?: JSONObject.NULL)
                    put("confirmedAt", s.confirmedAt)
                })
            }
        })

        root.put("savingsGoals", JSONArray().apply {
            payload.savingsGoals.forEach { g ->
                put(JSONObject().apply {
                    put("id", g.id); put("name", g.name); put("targetCents", g.targetCents)
                    put("currentCents", g.currentCents); put("iconKey", g.iconKey); put("colorHex", g.colorHex)
                })
            }
        })

        root.put("insuranceChecks", JSONArray().apply {
            payload.insuranceChecks.forEach { ic ->
                put(JSONObject().apply {
                    put("id", ic.id); put("insuranceType", ic.insuranceType)
                    put("description", ic.description); put("recommendedPriority", ic.recommendedPriority)
                    put("status", ic.status); put("linkedFixedItemId", ic.linkedFixedItemId ?: JSONObject.NULL)
                    put("aiAssessment", ic.aiAssessment); put("aiSavingsHintCents", ic.aiSavingsHintCents)
                    put("lastCheckedAt", ic.lastCheckedAt)
                })
            }
        })

        root.put("tariffAlerts", JSONArray().apply {
            payload.tariffAlerts.forEach { t ->
                put(JSONObject().apply {
                    put("id", t.id); put("fixedItemId", t.fixedItemId ?: JSONObject.NULL)
                    put("title", t.title); put("summary", t.summary)
                    put("estimatedMonthlySavingsCents", t.estimatedMonthlySavingsCents)
                    put("createdAt", t.createdAt); put("isDismissed", t.isDismissed)
                })
            }
        })

        root.put("iouShares", JSONArray().apply {
            payload.iouShares.forEach { share ->
                put(JSONObject().apply {
                    put("id", share.id)
                    put("expenseTransactionId", share.expenseTransactionId)
                    put("personName", share.personName)
                    put("amountCents", share.amountCents)
                    put("isSettled", share.isSettled)
                    put("settledByTransactionId", share.settledByTransactionId ?: JSONObject.NULL)
                    put("settledAt", share.settledAt)
                    put("createdAt", share.createdAt)
                })
            }
        })

        payload.lifeProfile?.let { p ->
            root.put("lifeProfile", JSONObject().apply {
                put("housingType", p.housingType); put("employmentStatus", p.employmentStatus)
                put("householdSize", p.householdSize); put("hasCar", p.hasCar ?: JSONObject.NULL)
                put("hasPets", p.hasPets ?: JSONObject.NULL)
                put("livingAreaSqm", p.livingAreaSqm ?: JSONObject.NULL)
                put("annualCarKm", p.annualCarKm ?: JSONObject.NULL)
                put("extraAnswersJson", p.extraAnswersJson)
            })
        }

        return root.toString(2)
    }

    /** Version of the JSON backup this app writes; files of a newer version are refused instead of half read. */
    const val BACKUP_FORMAT_VERSION = 1

    fun parseFullJson(jsonText: String): FullBackupPayload {
        val root = JSONObject(jsonText)
        checkFormat(root)
        // Timestamps are missing in older backups. The duplicate search tells import runs apart by them.
        val now = System.currentTimeMillis()

        fun JSONObject.optLongOrNull(key: String): Long? =
            if (isNull(key) || !has(key)) null else optLong(key)

        fun JSONObject.optIntOrNull(key: String): Int? =
            if (isNull(key) || !has(key)) null else optInt(key)

        fun JSONObject.optBooleanOrNull(key: String): Boolean? =
            if (isNull(key) || !has(key)) null else optBoolean(key)

        val accounts = buildList {
            val arr = root.optJSONArray("accounts") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                add(AccountEntity(
                    id = o.optLong("id"), name = o.getString("name"),
                    accountType = o.optString("accountType", "CHECKING"),
                    initialBalanceCents = o.optLong("initialBalanceCents"),
                    iconKey = o.optString("iconKey", "account_balance"),
                    colorHex = o.optString("colorHex", "#00A89D"),
                    sortOrder = o.optInt("sortOrder", i),
                    balanceAnchorCents = if (o.has("balanceAnchorCents")) o.getLong("balanceAnchorCents") else null,
                    balanceAnchorDateKey = o.optInt("balanceAnchorDateKey", 0),
                    balanceAnchorMillis = o.optLong("balanceAnchorMillis", 0L),
                    balanceAnchorSource = o.optString("balanceAnchorSource", "")
                ))
            }
        }

        val budgets = buildList {
            val arr = root.optJSONArray("budgets") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                add(BudgetEntity(
                    id = o.optLong("id"), name = o.getString("name"),
                    categoryId = o.optLong("categoryId"), limitCents = o.optLong("limitCents"),
                    period = o.optString("period", BudgetPeriod.MONTHLY),
                    iconKey = o.optString("iconKey", "pie_chart"),
                    colorHex = o.optString("colorHex", "#857AF5")
                ))
            }
        }
        val annualBudgetCatIds = budgets.filter { it.period == BudgetPeriod.ANNUAL }.map { it.categoryId }.toSet()

        val categories = buildList {
            val arr = root.optJSONArray("categories") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val catId = o.optLong("id")
                val catName = o.getString("name")
                val rawPeriod = if (o.has("budgetPeriod") && !o.isNull("budgetPeriod")) {
                    o.optString("budgetPeriod", BudgetPeriod.MONTHLY)
                } else null
                val period = resolveRestoredCategoryBudgetPeriod(
                    rawBudgetPeriod = rawPeriod,
                    categoryId = catId,
                    categoryName = catName,
                    annualBudgetCatIds = annualBudgetCatIds
                )
                add(CategoryEntity(
                    id = catId, name = catName,
                    iconKey = o.optString("iconKey", "category"),
                    colorHex = o.optString("colorHex", "#857AF5"),
                    isIncome = o.optBoolean("isIncome", false),
                    isDefault = o.optBoolean("isDefault", false),
                    budgetPeriod = period,
                    sortOrder = o.optInt("sortOrder", i)
                ))
            }
        }

        val allocations = buildList {
            val arr = root.optJSONArray("allocations") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                add(BudgetAllocationEntity(
                    id = o.optLong("id"), year = o.optInt("year", DateUtils.currentYear()),
                    targetYearMonth = o.optString("targetYearMonth", ""),
                    budgetId = o.optLong("budgetId"), amountCents = o.optLong("amountCents"),
                    note = o.optString("note", ""),
                    createdAt = o.optLong("createdAt", now)
                ))
            }
        }

        val fixedIdsWithoutStart = mutableSetOf<Long>()
        val parsedFixedItems = buildList {
            val arr = root.optJSONArray("fixedItems") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (!o.has("startYearMonth")) fixedIdsWithoutStart.add(o.optLong("id"))
                add(FixedItemEntity(
                    id = o.optLong("id"), title = o.getString("title"),
                    type = o.optString("type", "EXPENSE"), amountCents = o.optLong("amountCents"),
                    interval = o.optString("interval", "MONTHLY"), dayOfMonth = o.optInt("dayOfMonth", 1),
                    categoryId = o.optLongOrNull("categoryId"), accountId = o.optLongOrNull("accountId"),
                    isContract = o.optBoolean("isContract", false),
                    providerName = o.optString("providerName", ""),
                    cancellationNoticeDays = o.optInt("cancellationNoticeDays", 30),
                    contractEndDate = o.optString("contractEndDate", ""),
                    isActive = o.optBoolean("isActive", true),
                    startYearMonth = o.optString("startYearMonth", ""),
                    tariffDetails = o.optString("tariffDetails", ""),
                    switchDisadvantages = o.optString("switchDisadvantages", ""),
                    bestTariffConfirmedAt = o.optLong("bestTariffConfirmedAt", 0L),
                    isCancelled = o.optBoolean("isCancelled", false),
                    cancellationNoticeMonths = o.optInt("cancellationNoticeMonths", 0)
                ))
            }
        }

        val transactions = buildList {
            val arr = root.optJSONArray("transactions") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val rawType = o.optString("type", TransactionType.EXPENSE)
                if (rawType == "INTERNAL_TRANSFER") continue
                add(TransactionEntity(
                    id = o.optLong("id"), merchantName = o.getString("merchantName"),
                    rawPurpose = o.optString("rawPurpose", ""), amountCents = o.optLong("amountCents"),
                    type = rawType, yearMonth = o.getString("yearMonth"),
                    dayOfMonth = o.optInt("dayOfMonth", 1), dateKey = o.optInt("dateKey"),
                    accountId = o.optLong("accountId"),
                    categoryId = o.optLongOrNull("categoryId"),
                    fixedItemId = o.optLongOrNull("fixedItemId"),
                    allocationMode = o.optString("allocationMode", "SINGLE_MONTH"),
                    spreadStartYearMonth = o.optString("spreadStartYearMonth", ""),
                    spreadMonthsCount = o.optInt("spreadMonthsCount", 1),
                    incomeAllocationScope = o.optString("incomeAllocationScope", "MONTHLY"),
                    externalHash = if (o.isNull("externalHash") || !o.has("externalHash")) null else o.optString("externalHash"),
                    linkedRefundTxId = o.optLongOrNull("linkedRefundTxId"),
                    refundTargetYearMonth = if (o.isNull("refundTargetYearMonth") || !o.has("refundTargetYearMonth")) {
                        null
                    } else {
                        o.optString("refundTargetYearMonth").takeIf { it.isNotBlank() }
                    },
                    isAutoGeneratedFixed = o.optBoolean("isAutoGeneratedFixed", false),
                    isHidden = o.optBoolean("isHidden", false),
                    isCategoryManual = o.optBoolean("isCategoryManual", false),
                    transferAccountId = o.optLongOrNull("transferAccountId"),
                    isTransferReviewed = o.optBoolean("isTransferReviewed", false),
                    splitParentTxId = o.optLongOrNull("splitParentTxId"),
                    costOfIncomeTxId = o.optLongOrNull("costOfIncomeTxId"),
                    savingsGoalId = o.optLongOrNull("savingsGoalId"),
                    createdAt = o.optLong("createdAt", now)
                ))
            }
        }

        // Older backups have no "startYearMonth": derive it like DB migration 4->5 does (earliest linked
        // booking, otherwise the current month) so restoring doesn't re-enable retroactive auto-bookings.
        val firstLinkedMonthByFixedId = transactions
            .filter { it.fixedItemId != null }
            .groupBy { it.fixedItemId!! }
            .mapValues { (_, txs) -> txs.minOf { it.yearMonth } }
        val fixedItems = parsedFixedItems.map { f ->
            if (f.id in fixedIdsWithoutStart) {
                f.copy(startYearMonth = firstLinkedMonthByFixedId[f.id] ?: DateUtils.currentYearMonth())
            } else f
        }

        val rules = buildList {
            val arr = root.optJSONArray("rules") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.optBoolean("isInternalTransferRule", false)) continue
                add(MerchantRuleEntity(
                    id = o.optLong("id"), pattern = o.getString("pattern"),
                    displayNameOverride = o.optString("displayNameOverride", ""),
                    categoryId = o.optLong("categoryId"),
                    linkedFixedItemId = o.optLongOrNull("linkedFixedItemId"),
                    createdAt = o.optLong("createdAt", now)
                ))
            }
        }

        val savings = buildList {
            val arr = root.optJSONArray("monthlySavings") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                add(MonthlySavingsEntity(
                    yearMonth = o.getString("yearMonth"), savedCents = o.optLong("savedCents"),
                    targetAccountId = o.optLongOrNull("targetAccountId"),
                    targetGoalId = o.optLongOrNull("targetGoalId"),
                    confirmedAt = o.optLong("confirmedAt", now)
                ))
            }
        }

        val goals = buildList {
            val arr = root.optJSONArray("savingsGoals") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                add(SavingsGoalEntity(
                    id = o.optLong("id"), name = o.getString("name"),
                    targetCents = o.optLong("targetCents"), currentCents = o.optLong("currentCents"),
                    iconKey = o.optString("iconKey", "savings"), colorHex = o.optString("colorHex", "#34D3C5")
                ))
            }
        }

        val insurances = buildList {
            val arr = root.optJSONArray("insuranceChecks") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                add(InsuranceCheckEntity(
                    id = o.optLong("id"), insuranceType = o.getString("insuranceType"),
                    description = o.optString("description", ""),
                    recommendedPriority = o.optString("recommendedPriority", "RECOMMENDED"),
                    status = o.optString("status", "UNCHECKED"),
                    linkedFixedItemId = o.optLongOrNull("linkedFixedItemId"),
                    aiAssessment = o.optString("aiAssessment", ""),
                    aiSavingsHintCents = o.optLong("aiSavingsHintCents", 0L),
                    lastCheckedAt = o.optLong("lastCheckedAt", 0L)
                ))
            }
        }

        val profile = root.optJSONObject("lifeProfile")?.let { p ->
            UserLifeProfileEntity(
                id = 1,
                housingType = p.optString("housingType", ""),
                employmentStatus = p.optString("employmentStatus", ""),
                householdSize = p.optString("householdSize", ""),
                hasCar = p.optBooleanOrNull("hasCar"),
                hasPets = p.optBooleanOrNull("hasPets"),
                livingAreaSqm = p.optIntOrNull("livingAreaSqm"),
                annualCarKm = p.optIntOrNull("annualCarKm"),
                extraAnswersJson = p.optString("extraAnswersJson", "{}")
            )
        }

        val tariffAlerts = buildList {
            val arr = root.optJSONArray("tariffAlerts") ?: JSONArray() // missing in older backups
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                add(TariffAlertEntity(
                    id = o.optLong("id"),
                    fixedItemId = o.optLongOrNull("fixedItemId"),
                    title = o.optString("title", ""),
                    summary = o.optString("summary", ""),
                    estimatedMonthlySavingsCents = o.optLong("estimatedMonthlySavingsCents", 0L),
                    createdAt = o.optLong("createdAt", System.currentTimeMillis()),
                    isDismissed = o.optBoolean("isDismissed", false)
                ))
            }
        }

        val iouShares = buildList {
            val arr = root.optJSONArray("iouShares") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                add(IouShareEntity(
                    id = o.optLong("id"),
                    expenseTransactionId = o.optLong("expenseTransactionId"),
                    personName = o.optString("personName", ""),
                    amountCents = o.optLong("amountCents", 0L),
                    isSettled = o.optBoolean("isSettled", false),
                    settledByTransactionId = o.optLongOrNull("settledByTransactionId"),
                    settledAt = o.optLong("settledAt", 0L),
                    createdAt = o.optLong("createdAt", now)
                ))
            }
        }

        return FullBackupPayload(
            tariffAlerts = tariffAlerts,
            iouShares = iouShares,
            accounts = accounts,
            categories = categories,
            budgets = budgets,
            allocations = allocations,
            fixedItems = fixedItems,
            transactions = transactions,
            rules = rules,
            monthlySavings = savings,
            savingsGoals = goals,
            insuranceChecks = insurances,
            lifeProfile = profile
        )
    }
}

/** A JSON file that is no usable FinTrack backup; the message is meant for the user. */
class BackupFormatException(message: String) : IllegalArgumentException(message)

/**
 * Refuses files that would be restored only partly: no FinTrack backup (no version), a newer format than this app
 * knows, or rows without their id – bookings, budgets and Fixposten refer to accounts and categories by id, so a
 * new id would silently cut those links.
 */
internal fun checkFormat(root: JSONObject) {
    if (!root.has("version") || root.isNull("version")) {
        throw BackupFormatException("Die Datei ist kein FinTrack-Backup (Versionsangabe fehlt).")
    }
    val version = root.optInt("version", -1)
    if (version < 1) throw BackupFormatException("Die Datei ist kein FinTrack-Backup (unbekannte Version).")
    if (version > BackupSerializer.BACKUP_FORMAT_VERSION) {
        throw BackupFormatException(
            "Das Backup stammt aus einer neueren FinTrack-Version (Format $version). Bitte aktualisiere die App und versuche es erneut."
        )
    }
    for (section in listOf("accounts", "categories", "fixedItems", "transactions", "budgets")) {
        val arr = root.optJSONArray(section) ?: continue
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: throw BackupFormatException("Das Backup ist beschädigt (Eintrag ohne Inhalt).")
            if (!o.has("id") || o.optLong("id", 0L) <= 0L) {
                throw BackupFormatException("Das Backup ist unvollständig: Einträge ohne ID können nicht sicher wiederhergestellt werden.")
            }
        }
    }
}
