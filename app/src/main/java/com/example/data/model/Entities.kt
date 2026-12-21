package com.example.data.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlin.math.roundToLong

object AccountType {
    const val CHECKING = "CHECKING"
    const val SAVINGS_DEPOT = "SAVINGS_DEPOT"
    const val WALLET = "WALLET"
    const val CASH = "CASH"

    fun labelGerman(type: String): String = when (type) {
        SAVINGS_DEPOT -> "Depot / Tagesgeld"
        WALLET -> "Wallet / PayPal"
        CASH -> "Bargeld"
        else -> "Girokonto"
    }
}

object BudgetPeriod {
    const val MONTHLY = "MONTHLY"
    const val ANNUAL = "ANNUAL"
}

object FixedItemType {
    const val INCOME = "INCOME"
    const val EXPENSE = "EXPENSE"
}

object BillingInterval {
    const val MONTHLY = "MONTHLY"
    const val QUARTERLY = "QUARTERLY"
    const val SEMI_ANNUAL = "SEMI_ANNUAL"
    const val ANNUAL = "ANNUAL"

    /** Number of months covered by one payment. */
    fun monthsCovered(interval: String): Int {
        return when (interval) {
            QUARTERLY -> 3
            SEMI_ANNUAL -> 6
            ANNUAL -> 12
            else -> 1
        }
    }

    fun monthlyEquivalent(amountCents: Long, interval: String): Long =
        (amountCents / monthsCovered(interval).toDouble()).roundToLong()

    fun labelGerman(interval: String): String {
        return when (interval) {
            QUARTERLY -> "Vierteljährlich"
            SEMI_ANNUAL -> "Halbjährlich"
            ANNUAL -> "Jährlich"
            else -> "Monatlich"
        }
    }
}

object TransactionType {
    const val EXPENSE = "EXPENSE"
    const val INCOME = "INCOME"
    const val REFUND = "REFUND"
    /** Money moved to another own account ([TransactionEntity.transferAccountId]) – neither income nor expense. */
    const val TRANSFER = "TRANSFER"
}

object ExpenseAllocationMode {
    const val SINGLE_MONTH = "SINGLE_MONTH"
    const val ANNUAL_SPREAD = "ANNUAL_SPREAD"
    const val CUSTOM_RANGE = "CUSTOM_RANGE"
}

object IncomeAllocationScope {
    const val MONTHLY = "MONTHLY"
    const val ANNUAL = "ANNUAL"
    const val SAVINGS_GOAL = "SAVINGS_GOAL"
}

object InsurancePriority {
    const val ESSENTIAL = "ESSENTIAL"
    const val RECOMMENDED = "RECOMMENDED"
    const val OPTIONAL = "OPTIONAL"
}

object InsuranceStatus {
    const val UNCHECKED = "UNCHECKED"
    const val COVERED = "COVERED"
    const val REVIEW_NEEDED = "REVIEW_NEEDED"
    const val NOT_NEEDED = "NOT_NEEDED"
}

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val accountType: String = AccountType.CHECKING,
    val initialBalanceCents: Long = 0L,
    val iconKey: String = "account_balance",
    val colorHex: String = "#00A89D",
    val sortOrder: Int = 0,
    /**
     * Real balance taken from the bank, a CSV statement or typed by the user. When set, it replaces
     * [initialBalanceCents]: the balance is this value plus the bookings that came after it ([BalanceAnchor]).
     */
    val balanceAnchorCents: Long? = null,
    /** Day (yyyyMMdd) the anchored balance refers to. */
    @ColumnInfo(defaultValue = "0")
    val balanceAnchorDateKey: Int = 0,
    /** When the anchored balance was taken: bookings stored before that moment are part of it. */
    @ColumnInfo(defaultValue = "0")
    val balanceAnchorMillis: Long = 0L,
    /** [BalanceAnchorSource] of the anchored balance. */
    @ColumnInfo(defaultValue = "")
    val balanceAnchorSource: String = "",
    /** PayPal only: the bank account PayPal collects from when its own balance does not cover a purchase. */
    val fundingAccountId: Long? = null,
    /** PayPal only: what it still had to collect from [fundingAccountId] when the anchored balance was taken. */
    @ColumnInfo(defaultValue = "0")
    val openFundingCents: Long = 0L
)

object BalanceAnchorSource {
    const val BANK_SYNC = "BANK_SYNC"
    const val CSV = "CSV"
    const val MANUAL = "MANUAL"

    fun labelGerman(source: String): String = when (source) {
        BANK_SYNC -> "Bankverbindung"
        CSV -> "CSV-Import"
        MANUAL -> "von Hand"
        else -> ""
    }
}

@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val iconKey: String = "category",
    val colorHex: String = "#857AF5",
    val isIncome: Boolean = false,
    val isDefault: Boolean = false,
    val budgetPeriod: String = BudgetPeriod.MONTHLY,
    val sortOrder: Int = 0
)

@Entity(tableName = "budgets")
data class BudgetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val categoryId: Long,
    val limitCents: Long,
    val period: String = BudgetPeriod.MONTHLY,
    val iconKey: String = "pie_chart",
    val colorHex: String = "#857AF5"
)

/**
 * Partial allocation transferred from "Freies Geld dieses Jahr" into a specific budget.
 */
@Entity(tableName = "budget_allocations")
data class BudgetAllocationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val year: Int,
    val targetYearMonth: String = "",
    val budgetId: Long,
    val amountCents: Long,
    val note: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "fixed_items")
data class FixedItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val type: String = FixedItemType.EXPENSE,
    val amountCents: Long,
    val interval: String = BillingInterval.MONTHLY,
    val dayOfMonth: Int = 1,
    val categoryId: Long? = null,
    val accountId: Long? = null,
    val isContract: Boolean = false,
    val providerName: String = "",
    val cancellationNoticeDays: Int = 30,
    val contractEndDate: String = "",
    val isActive: Boolean = true,
    /** First month (YYYY-MM) in which this Fixposten applies. Blank = no restriction (legacy / tests). */
    val startYearMonth: String = "",
    /** Individual price conditions, e.g. no-claims class, drivers, data volume, personal discounts. */
    @ColumnInfo(defaultValue = "")
    val tariffDetails: String = "",
    /** What the user would lose by switching the provider, e.g. a special no-claims class. */
    @ColumnInfo(defaultValue = "")
    val switchDisadvantages: String = "",
    /** When the user confirmed this as the cheapest tariff for them, 0 = not confirmed. */
    @ColumnInfo(defaultValue = "0")
    val bestTariffConfirmedAt: Long = 0L,
    /** Whether the user already cancelled this contract (continues until contractEndDate, no deadline reminders). */
    @ColumnInfo(defaultValue = "0")
    val isCancelled: Boolean = false,
    /**
     * Notice period in calendar months ("3 Monate zum Laufzeitende"). 0 = [cancellationNoticeDays] applies.
     * Months can't be expressed in days: 90 days before 30.06. is 01.04., three months are 31.03.
     */
    @ColumnInfo(defaultValue = "0")
    val cancellationNoticeMonths: Int = 0,
    /**
     * Services, prices and clauses read from the uploaded contract ("topic: content" lines). Kept apart from
     * [tariffDetails]: clause wording must not count as an individual benefit of the user.
     */
    @ColumnInfo(defaultValue = "")
    val contractExtract: String = ""
) {
    fun monthlyEquivalentCents(): Long = BillingInterval.monthlyEquivalent(amountCents, interval)
}

@Entity(tableName = "transactions")
data class TransactionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val merchantName: String,
    val rawPurpose: String = "",
    val amountCents: Long,
    val type: String = TransactionType.EXPENSE,
    val yearMonth: String,
    val dayOfMonth: Int = 1,
    val dateKey: Int,
    val accountId: Long,
    val categoryId: Long? = null,
    val fixedItemId: Long? = null,
    val allocationMode: String = ExpenseAllocationMode.SINGLE_MONTH,
    val spreadStartYearMonth: String = "",
    val spreadMonthsCount: Int = 1,
    val incomeAllocationScope: String = IncomeAllocationScope.MONTHLY,
    val externalHash: String? = null,
    val linkedRefundTxId: Long? = null,
    val refundTargetYearMonth: String? = null,
    val isAutoGeneratedFixed: Boolean = false,
    val isHidden: Boolean = false,
    val isCategoryManual: Boolean = false,
    /** Receiving account of a [TransactionType.TRANSFER], null for the receiving side itself ([isTransferCounterpart]). */
    val transferAccountId: Long? = null,
    /** The user decided whether this booking is a transfer – it is never reclassified automatically again. */
    @ColumnInfo(defaultValue = "0")
    val isTransferReviewed: Boolean = false,
    /** Optional savings goal to which an [TransactionType.INCOME] booking is directly credited. */
    val savingsGoalId: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    /** The booking this one was split off from ("Teilbuchung"); null for every other booking. */
    val splitParentTxId: Long? = null,
    /**
     * Set on an [TransactionType.EXPENSE] that is a cost of an income ("Versand für Verkauf"): the expense no longer
     * counts as own spending and the income counts net (also towards its savings goal).
     */
    val costOfIncomeTxId: Long? = null
)

/** Receiving side of a transfer between two own accounts: shown in the list, the money is moved by the sending side. */
val TransactionEntity.isTransferCounterpart: Boolean
    get() = type == TransactionType.TRANSFER && transferAccountId == null

/** Marks the monthly share of a quarterly, semi-annual or annual Fixposten in the purpose of its auto-booking. */
const val PRORATED_FIXED_MARKER = "monatlicher Anteil"

fun autoFixedPurpose(interval: String): String =
    if (interval == BillingInterval.MONTHLY) {
        "Automatische Fixposten-Buchung"
    } else {
        "Automatische Fixposten-Buchung (${BillingInterval.labelGerman(interval)}, $PRORATED_FIXED_MARKER)"
    }

/**
 * Monthly share of a non-monthly Fixposten. It belongs into the monthly plan, but the bank never books it:
 * balances and yearly totals only count the real payment.
 */
val TransactionEntity.isProratedFixedShare: Boolean
    get() = isAutoGeneratedFixed &&
        allocationMode == ExpenseAllocationMode.SINGLE_MONTH &&
        rawPurpose.contains(PRORATED_FIXED_MARKER)

@Entity(tableName = "merchant_rules")
data class MerchantRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val pattern: String,
    val displayNameOverride: String = "",
    val categoryId: Long,
    val linkedFixedItemId: Long? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "monthly_savings")
data class MonthlySavingsEntity(
    @PrimaryKey val yearMonth: String,
    val savedCents: Long,
    val targetAccountId: Long? = null,
    val targetGoalId: Long? = null,
    val confirmedAt: Long = System.currentTimeMillis()
)

/** Per-month choice: whether the minus of the month before is carried into this month (default yes). */
@Entity(tableName = "month_settings")
data class MonthSettingEntity(
    @PrimaryKey val yearMonth: String,
    val carryDeficit: Boolean = true
)

/** A saved what-if plan: its planner items as JSON and the period it was looked at. */
@Entity(tableName = "planner_scenarios")
data class PlannerScenarioEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val itemsJson: String,
    val horizonMonths: Int = 12,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "savings_goals")
data class SavingsGoalEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val targetCents: Long,
    val currentCents: Long = 0L,
    val iconKey: String = "savings",
    val colorHex: String = "#34D3C5"
)

@Entity(tableName = "insurance_checks")
data class InsuranceCheckEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val insuranceType: String,
    val description: String,
    val recommendedPriority: String = InsurancePriority.RECOMMENDED,
    val status: String = InsuranceStatus.UNCHECKED,
    val linkedFixedItemId: Long? = null,
    val aiAssessment: String = "",
    val aiSavingsHintCents: Long = 0L,
    val lastCheckedAt: Long = 0L
)

@Entity(tableName = "user_life_profile")
data class UserLifeProfileEntity(
    @PrimaryKey val id: Int = 1,
    val housingType: String = "",        // Miete, Eigentum, WG, Bei Eltern
    val employmentStatus: String = "",   // Studium, Angestellt, Selbstständig, Beamter
    val householdSize: String = "",      // Single, Paar, Familie mit Kindern
    val hasCar: Boolean? = null,
    val hasPets: Boolean? = null,
    val livingAreaSqm: Int? = null,
    val annualCarKm: Int? = null,
    val extraAnswersJson: String = "{}"
)

@Entity(tableName = "tariff_alerts")
data class TariffAlertEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val fixedItemId: Long? = null,
    val title: String,
    val summary: String,
    val estimatedMonthlySavingsCents: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    val isDismissed: Boolean = false
)

/**
 * Portion of an expense transaction lent to another person ("Verliehenes Geld"); [personName] may be blank.
 * Reduces the user's own budget/expense impact while keeping the bank balance accurate.
 */
@Entity(
    tableName = "iou_shares",
    indices = [
        Index(value = ["expenseTransactionId"]),
        Index(value = ["settledByTransactionId"])
    ]
)
data class IouShareEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val expenseTransactionId: Long,
    val personName: String,
    val amountCents: Long,
    val isSettled: Boolean = false,
    val settledByTransactionId: Long? = null,
    val settledAt: Long = 0L,
    val createdAt: Long = System.currentTimeMillis()
)
