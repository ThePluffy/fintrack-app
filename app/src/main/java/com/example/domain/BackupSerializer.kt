package com.example.domain

import com.example.data.model.AccountEntity
import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.InsuranceCheckEntity
import com.example.data.model.IouShareEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.MonthSettingEntity
import com.example.data.model.MonthlySavingsEntity
import com.example.data.model.PlannerScenarioEntity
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
    val iouShares: List<IouShareEntity> = emptyList(),
    val monthSettings: List<MonthSettingEntity> = emptyList(),
    val plannerScenarios: List<PlannerScenarioEntity> = emptyList()
)

object BackupSerializer {

    private val knownAllocationModes = setOf(
        ExpenseAllocationMode.SINGLE_MONTH, ExpenseAllocationMode.ANNUAL_SPREAD, ExpenseAllocationMode.CUSTOM_RANGE
    )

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
                    a.fundingAccountId?.let { put("fundingAccountId", it) }
                    put("openFundingCents", a.openFundingCents)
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
                    put("contractExtract", f.contractExtract)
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

        root.put("monthSettings", JSONArray().apply {
            payload.monthSettings.forEach { m ->
                put(JSONObject().apply { put("yearMonth", m.yearMonth); put("carryDeficit", m.carryDeficit) })
            }
        })

        root.put("plannerScenarios", JSONArray().apply {
            payload.plannerScenarios.forEach { s ->
                put(JSONObject().apply {
                    put("id", s.id); put("name", s.name); put("itemsJson", s.itemsJson)
                    put("horizonMonths", s.horizonMonths); put("updatedAt", s.updatedAt)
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

        val accounts = root.mapObjects("accounts") { o, index -> parseAccount(o, index) }
        val budgets = root.mapObjects("budgets") { o, _ -> parseBudget(o) }
        val annualBudgetCatIds = budgets.filter { it.period == BudgetPeriod.ANNUAL }.map { it.categoryId }.toSet()
        val categories = root.mapObjects("categories") { o, index -> parseCategory(o, index, annualBudgetCatIds) }
        val allocations = root.mapObjects("allocations") { o, _ -> parseAllocation(o, now) }
        // Paired with "has no startYearMonth" (older backups): derived from the bookings below
        val fixedItemsAsStored = root.mapObjects("fixedItems") { o, _ -> parseFixedItem(o) to !o.has("startYearMonth") }
        val transactions = root.mapObjects("transactions") { o, _ ->
            // Legacy "Aktivtausch" bookings no longer exist
            if (o.optString("type", TransactionType.EXPENSE) == "INTERNAL_TRANSFER") null else parseTransaction(o, now)
        }

        return FullBackupPayload(
            accounts = accounts,
            categories = categories,
            budgets = budgets,
            allocations = allocations,
            fixedItems = withDerivedStartMonth(fixedItemsAsStored, transactions),
            transactions = transactions,
            rules = root.mapObjects("rules") { o, _ ->
                // Legacy "Aktivtausch" rules no longer exist
                if (o.optBoolean("isInternalTransferRule", false)) null else parseRule(o, now)
            },
            monthlySavings = root.mapObjects("monthlySavings") { o, _ -> parseMonthlySavings(o, now) },
            savingsGoals = root.mapObjects("savingsGoals") { o, _ -> parseSavingsGoal(o) },
            insuranceChecks = root.mapObjects("insuranceChecks") { o, _ -> parseInsuranceCheck(o) },
            lifeProfile = root.optJSONObject("lifeProfile")?.let(::parseLifeProfile),
            tariffAlerts = root.mapObjects("tariffAlerts") { o, _ -> parseTariffAlert(o) }, // missing in older backups
            iouShares = root.mapObjects("iouShares") { o, _ -> parseIouShare(o, now) },
            // Both missing in older backups
            monthSettings = root.mapObjects("monthSettings") { o, _ ->
                MonthSettingEntity(yearMonth = o.getString("yearMonth"), carryDeficit = o.optBoolean("carryDeficit", true))
            },
            plannerScenarios = root.mapObjects("plannerScenarios") { o, _ ->
                PlannerScenarioEntity(
                    id = o.optLong("id"), name = o.getString("name"), itemsJson = o.optString("itemsJson", "[]"),
                    horizonMonths = o.optInt("horizonMonths", 12), updatedAt = o.optLong("updatedAt", now)
                )
            }
        )
    }

    /**
     * Older backups have no "startYearMonth": derive it like DB migration 4->5 does (earliest linked
     * booking, otherwise the current month) so restoring doesn't re-enable retroactive auto-bookings.
     */
    private fun withDerivedStartMonth(
        fixedItemsAsStored: List<Pair<FixedItemEntity, Boolean>>,
        transactions: List<TransactionEntity>
    ): List<FixedItemEntity> {
        val idsWithoutStart = fixedItemsAsStored.filter { (_, hasNoStart) -> hasNoStart }.map { (f, _) -> f.id }.toSet()
        val firstLinkedMonthByFixedId = transactions
            .filter { it.fixedItemId != null }
            .groupBy { it.fixedItemId!! }
            .mapValues { (_, txs) -> txs.minOf { it.yearMonth } }
        return fixedItemsAsStored.map { (f, _) ->
            if (f.id in idsWithoutStart) {
                f.copy(startYearMonth = firstLinkedMonthByFixedId[f.id] ?: DateUtils.currentYearMonth())
            } else f
        }
    }

    // --- One parser per table; defaults are those of rows written before the field existed ---

    private fun parseAccount(o: JSONObject, index: Int) = AccountEntity(
        id = o.optLong("id"), name = o.getString("name"),
        accountType = o.optString("accountType", "CHECKING"),
        initialBalanceCents = o.optLong("initialBalanceCents"),
        iconKey = o.optString("iconKey", "account_balance"),
        colorHex = o.optString("colorHex", "#00A89D"),
        sortOrder = o.optInt("sortOrder", index),
        balanceAnchorCents = if (o.has("balanceAnchorCents")) o.getLong("balanceAnchorCents") else null,
        balanceAnchorDateKey = o.optInt("balanceAnchorDateKey", 0),
        balanceAnchorMillis = o.optLong("balanceAnchorMillis", 0L),
        balanceAnchorSource = o.optString("balanceAnchorSource", ""),
        fundingAccountId = o.optLongOrNull("fundingAccountId"),
        openFundingCents = o.optLong("openFundingCents", 0L)
    )

    private fun parseBudget(o: JSONObject) = BudgetEntity(
        id = o.optLong("id"), name = o.getString("name"),
        categoryId = o.optLong("categoryId"), limitCents = o.optLong("limitCents"),
        period = o.optString("period", BudgetPeriod.MONTHLY),
        iconKey = o.optString("iconKey", "pie_chart"),
        colorHex = o.optString("colorHex", "#857AF5")
    )

    private fun parseCategory(o: JSONObject, index: Int, annualBudgetCatIds: Set<Long>): CategoryEntity {
        val id = o.optLong("id")
        val name = o.getString("name")
        val rawPeriod = if (o.has("budgetPeriod") && !o.isNull("budgetPeriod")) o.optString("budgetPeriod", BudgetPeriod.MONTHLY) else null
        return CategoryEntity(
            id = id, name = name,
            iconKey = o.optString("iconKey", "category"),
            colorHex = o.optString("colorHex", "#857AF5"),
            isIncome = o.optBoolean("isIncome", false),
            isDefault = o.optBoolean("isDefault", false),
            budgetPeriod = resolveRestoredCategoryBudgetPeriod(
                rawBudgetPeriod = rawPeriod,
                categoryId = id,
                categoryName = name,
                annualBudgetCatIds = annualBudgetCatIds
            ),
            sortOrder = o.optInt("sortOrder", index)
        )
    }

    private fun parseAllocation(o: JSONObject, now: Long) = BudgetAllocationEntity(
        id = o.optLong("id"), year = o.optInt("year", DateUtils.currentYear()),
        targetYearMonth = o.optString("targetYearMonth", ""),
        budgetId = o.optLong("budgetId"), amountCents = o.optLong("amountCents"),
        note = o.optString("note", ""),
        createdAt = o.optLong("createdAt", now)
    )

    private fun parseFixedItem(o: JSONObject) = FixedItemEntity(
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
        cancellationNoticeMonths = o.optInt("cancellationNoticeMonths", 0),
        contractExtract = o.optString("contractExtract", "")
    )

    private fun parseTransaction(o: JSONObject, now: Long) = TransactionEntity(
        id = o.optLong("id"), merchantName = o.getString("merchantName"),
        rawPurpose = o.optString("rawPurpose", ""), amountCents = o.optLong("amountCents"),
        type = o.optString("type", TransactionType.EXPENSE), yearMonth = o.getString("yearMonth"),
        dayOfMonth = o.optInt("dayOfMonth", 1), dateKey = o.optInt("dateKey"),
        accountId = o.optLong("accountId"),
        categoryId = o.optLongOrNull("categoryId"),
        fixedItemId = o.optLongOrNull("fixedItemId"),
        // An unknown mode (damaged or foreign file) counts the booking in its own month, as the totals already do
        allocationMode = o.optString("allocationMode", ExpenseAllocationMode.SINGLE_MONTH)
            .takeIf { it in knownAllocationModes } ?: ExpenseAllocationMode.SINGLE_MONTH,
        spreadStartYearMonth = o.optString("spreadStartYearMonth", ""),
        spreadMonthsCount = o.optInt("spreadMonthsCount", 1),
        incomeAllocationScope = o.optString("incomeAllocationScope", "MONTHLY"),
        externalHash = o.optStringOrNull("externalHash"),
        linkedRefundTxId = o.optLongOrNull("linkedRefundTxId"),
        refundTargetYearMonth = o.optStringOrNull("refundTargetYearMonth")?.takeIf { it.isNotBlank() },
        isAutoGeneratedFixed = o.optBoolean("isAutoGeneratedFixed", false),
        isHidden = o.optBoolean("isHidden", false),
        isCategoryManual = o.optBoolean("isCategoryManual", false),
        transferAccountId = o.optLongOrNull("transferAccountId"),
        isTransferReviewed = o.optBoolean("isTransferReviewed", false),
        splitParentTxId = o.optLongOrNull("splitParentTxId"),
        costOfIncomeTxId = o.optLongOrNull("costOfIncomeTxId"),
        savingsGoalId = o.optLongOrNull("savingsGoalId"),
        createdAt = o.optLong("createdAt", now)
    )

    private fun parseRule(o: JSONObject, now: Long) = MerchantRuleEntity(
        id = o.optLong("id"), pattern = o.getString("pattern"),
        displayNameOverride = o.optString("displayNameOverride", ""),
        categoryId = o.optLong("categoryId"),
        linkedFixedItemId = o.optLongOrNull("linkedFixedItemId"),
        createdAt = o.optLong("createdAt", now)
    )

    private fun parseMonthlySavings(o: JSONObject, now: Long) = MonthlySavingsEntity(
        yearMonth = o.getString("yearMonth"), savedCents = o.optLong("savedCents"),
        targetAccountId = o.optLongOrNull("targetAccountId"),
        targetGoalId = o.optLongOrNull("targetGoalId"),
        confirmedAt = o.optLong("confirmedAt", now)
    )

    private fun parseSavingsGoal(o: JSONObject) = SavingsGoalEntity(
        id = o.optLong("id"), name = o.getString("name"),
        targetCents = o.optLong("targetCents"), currentCents = o.optLong("currentCents"),
        iconKey = o.optString("iconKey", "savings"), colorHex = o.optString("colorHex", "#34D3C5")
    )

    private fun parseInsuranceCheck(o: JSONObject) = InsuranceCheckEntity(
        id = o.optLong("id"), insuranceType = o.getString("insuranceType"),
        description = o.optString("description", ""),
        recommendedPriority = o.optString("recommendedPriority", "RECOMMENDED"),
        status = o.optString("status", "UNCHECKED"),
        linkedFixedItemId = o.optLongOrNull("linkedFixedItemId"),
        aiAssessment = o.optString("aiAssessment", ""),
        aiSavingsHintCents = o.optLong("aiSavingsHintCents", 0L),
        lastCheckedAt = o.optLong("lastCheckedAt", 0L)
    )

    private fun parseLifeProfile(p: JSONObject) = UserLifeProfileEntity(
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

    private fun parseTariffAlert(o: JSONObject) = TariffAlertEntity(
        id = o.optLong("id"),
        fixedItemId = o.optLongOrNull("fixedItemId"),
        title = o.optString("title", ""),
        summary = o.optString("summary", ""),
        estimatedMonthlySavingsCents = o.optLong("estimatedMonthlySavingsCents", 0L),
        createdAt = o.optLong("createdAt", System.currentTimeMillis()),
        isDismissed = o.optBoolean("isDismissed", false)
    )

    private fun parseIouShare(o: JSONObject, now: Long) = IouShareEntity(
        id = o.optLong("id"),
        expenseTransactionId = o.optLong("expenseTransactionId"),
        personName = o.optString("personName", ""),
        amountCents = o.optLong("amountCents", 0L),
        isSettled = o.optBoolean("isSettled", false),
        settledByTransactionId = o.optLongOrNull("settledByTransactionId"),
        settledAt = o.optLong("settledAt", 0L),
        createdAt = o.optLong("createdAt", now)
    )
}

/**
 * The objects of array [key] (missing or no array: none), each turned into a row by [parse] in file order;
 * [parse] returns null to leave an object out. Every entry must be an object.
 */
private inline fun <T : Any> JSONObject.mapObjects(key: String, parse: (JSONObject, Int) -> T?): List<T> {
    val array = optJSONArray(key) ?: return emptyList()
    return (0 until array.length()).mapNotNull { index -> parse(array.getJSONObject(index), index) }
}

// Missing and JSON null both mean "no value"
private fun JSONObject.optLongOrNull(key: String): Long? = if (isNull(key) || !has(key)) null else optLong(key)
private fun JSONObject.optIntOrNull(key: String): Int? = if (isNull(key) || !has(key)) null else optInt(key)
private fun JSONObject.optBooleanOrNull(key: String): Boolean? = if (isNull(key) || !has(key)) null else optBoolean(key)
private fun JSONObject.optStringOrNull(key: String): String? = if (isNull(key) || !has(key)) null else optString(key)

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
