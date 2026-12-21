import Foundation

enum AccountType {
    static let CHECKING = "CHECKING"
    static let SAVINGS_DEPOT = "SAVINGS_DEPOT"
    static let WALLET = "WALLET"
    static let CASH = "CASH"

    static func labelGerman(_ type: String) -> String {
        switch type {
        case SAVINGS_DEPOT: "Depot / Tagesgeld"
        case WALLET: "Wallet / PayPal"
        case CASH: "Bargeld"
        default: "Girokonto"
        }
    }
}

enum BudgetPeriod {
    static let MONTHLY = "MONTHLY"
    static let ANNUAL = "ANNUAL"
}

enum FixedItemType {
    static let INCOME = "INCOME"
    static let EXPENSE = "EXPENSE"
}

enum BillingInterval {
    static let MONTHLY = "MONTHLY"
    static let QUARTERLY = "QUARTERLY"
    static let SEMI_ANNUAL = "SEMI_ANNUAL"
    static let ANNUAL = "ANNUAL"

    /** Number of months covered by one payment. */
    static func monthsCovered(_ interval: String) -> Int {
        switch interval {
        case QUARTERLY: 3
        case SEMI_ANNUAL: 6
        case ANNUAL: 12
        default: 1
        }
    }

    static func monthlyEquivalent(_ amountCents: Int, _ interval: String) -> Int {
        kRound(Double(amountCents) / Double(monthsCovered(interval)))
    }

    static func labelGerman(_ interval: String) -> String {
        switch interval {
        case QUARTERLY: "Vierteljährlich"
        case SEMI_ANNUAL: "Halbjährlich"
        case ANNUAL: "Jährlich"
        default: "Monatlich"
        }
    }
}

enum TransactionType {
    static let EXPENSE = "EXPENSE"
    static let INCOME = "INCOME"
    static let REFUND = "REFUND"
    /** Money moved to another own account ([TransactionEntity.transferAccountId]) – neither income nor expense. */
    static let TRANSFER = "TRANSFER"
}

enum ExpenseAllocationMode {
    static let SINGLE_MONTH = "SINGLE_MONTH"
    static let ANNUAL_SPREAD = "ANNUAL_SPREAD"
    static let CUSTOM_RANGE = "CUSTOM_RANGE"
}

enum IncomeAllocationScope {
    static let MONTHLY = "MONTHLY"
    static let ANNUAL = "ANNUAL"
    static let SAVINGS_GOAL = "SAVINGS_GOAL"
}

enum InsurancePriority {
    static let ESSENTIAL = "ESSENTIAL"
    static let RECOMMENDED = "RECOMMENDED"
    static let OPTIONAL = "OPTIONAL"
}

enum InsuranceStatus {
    static let UNCHECKED = "UNCHECKED"
    static let COVERED = "COVERED"
    static let REVIEW_NEEDED = "REVIEW_NEEDED"
    static let NOT_NEEDED = "NOT_NEEDED"
}

struct AccountEntity: Hashable, Identifiable, Copyable2 {
    var id: Int = 0
    var name: String
    var accountType: String = AccountType.CHECKING
    var initialBalanceCents: Int = 0
    var iconKey: String = "account_balance"
    var colorHex: String = "#00A89D"
    var sortOrder: Int = 0
    /**
     * Real balance taken from the bank, a CSV statement or typed by the user. When set, it replaces
     * [initialBalanceCents]: the balance is this value plus the bookings that came after it ([BalanceAnchor]).
     */
    var balanceAnchorCents: Int? = nil
    /** Day (yyyyMMdd) the anchored balance refers to. */
    var balanceAnchorDateKey: Int = 0
    /** When the anchored balance was taken: bookings stored before that moment are part of it. */
    var balanceAnchorMillis: Int = 0
    /** [BalanceAnchorSource] of the anchored balance. */
    var balanceAnchorSource: String = ""
}

enum BalanceAnchorSource {
    static let BANK_SYNC = "BANK_SYNC"
    static let CSV = "CSV"
    static let MANUAL = "MANUAL"

    static func labelGerman(_ source: String) -> String {
        switch source {
        case BANK_SYNC: "Bankverbindung"
        case CSV: "CSV-Import"
        case MANUAL: "von Hand"
        default: ""
        }
    }
}

struct CategoryEntity: Hashable, Identifiable, Copyable2 {
    var id: Int = 0
    var name: String
    var iconKey: String = "category"
    var colorHex: String = "#857AF5"
    var isIncome: Bool = false
    var isDefault: Bool = false
    var budgetPeriod: String = BudgetPeriod.MONTHLY
    var sortOrder: Int = 0
}

struct BudgetEntity: Hashable, Identifiable, Copyable2 {
    var id: Int = 0
    var name: String
    var categoryId: Int
    var limitCents: Int
    var period: String = BudgetPeriod.MONTHLY
    var iconKey: String = "pie_chart"
    var colorHex: String = "#857AF5"
}

/**
 * Partial allocation transferred from "Freies Geld dieses Jahr" into a specific budget.
 */
struct BudgetAllocationEntity: Hashable, Identifiable, Copyable2 {
    var id: Int = 0
    var year: Int
    var targetYearMonth: String = ""
    var budgetId: Int
    var amountCents: Int
    var note: String = ""
    var createdAt: Int = nowMillis()
}

struct FixedItemEntity: Hashable, Identifiable, Copyable2 {
    var id: Int = 0
    var title: String
    var type: String = FixedItemType.EXPENSE
    var amountCents: Int
    var interval: String = BillingInterval.MONTHLY
    var dayOfMonth: Int = 1
    var categoryId: Int? = nil
    var accountId: Int? = nil
    var isContract: Bool = false
    var providerName: String = ""
    var cancellationNoticeDays: Int = 30
    var contractEndDate: String = ""
    var isActive: Bool = true
    /** First month (YYYY-MM) in which this Fixposten applies. Blank = no restriction (legacy / tests). */
    var startYearMonth: String = ""
    /** Individual price conditions, e.g. no-claims class, drivers, data volume, personal discounts. */
    var tariffDetails: String = ""
    /** What the user would lose by switching the provider, e.g. a special no-claims class. */
    var switchDisadvantages: String = ""
    /** When the user confirmed this as the cheapest tariff for them, 0 = not confirmed. */
    var bestTariffConfirmedAt: Int = 0
    /** Whether the user already cancelled this contract (continues until contractEndDate, no deadline reminders). */
    var isCancelled: Bool = false
    /**
     * Notice period in calendar months ("3 Monate zum Laufzeitende"). 0 = [cancellationNoticeDays] applies.
     * Months can't be expressed in days: 90 days before 30.06. is 01.04., three months are 31.03.
     */
    var cancellationNoticeMonths: Int = 0

    func monthlyEquivalentCents() -> Int { BillingInterval.monthlyEquivalent(amountCents, interval) }
}

struct TransactionEntity: Hashable, Identifiable, Copyable2 {
    var id: Int = 0
    var merchantName: String
    var rawPurpose: String = ""
    var amountCents: Int
    var type: String = TransactionType.EXPENSE
    var yearMonth: String
    var dayOfMonth: Int = 1
    var dateKey: Int
    var accountId: Int
    var categoryId: Int? = nil
    var fixedItemId: Int? = nil
    var allocationMode: String = ExpenseAllocationMode.SINGLE_MONTH
    var spreadStartYearMonth: String = ""
    var spreadMonthsCount: Int = 1
    var incomeAllocationScope: String = IncomeAllocationScope.MONTHLY
    var externalHash: String? = nil
    var linkedRefundTxId: Int? = nil
    var refundTargetYearMonth: String? = nil
    var isAutoGeneratedFixed: Bool = false
    var isHidden: Bool = false
    var isCategoryManual: Bool = false
    /** Receiving account of a [TransactionType.TRANSFER], null for the receiving side itself ([isTransferCounterpart]). */
    var transferAccountId: Int? = nil
    /** The user decided whether this booking is a transfer – it is never reclassified automatically again. */
    var isTransferReviewed: Bool = false
    /** Optional savings goal to which an [TransactionType.INCOME] booking is directly credited. */
    var savingsGoalId: Int? = nil
    var createdAt: Int = nowMillis()
    /** The booking this one was split off from ("Teilbuchung"); null for every other booking. */
    var splitParentTxId: Int? = nil
    /**
     * Set on an [TransactionType.EXPENSE] that is a cost of an income ("Versand für Verkauf"): the expense no longer
     * counts as own spending and the income counts net (also towards its savings goal).
     */
    var costOfIncomeTxId: Int? = nil
}

/** Marks the monthly share of a quarterly, semi-annual or annual Fixposten in the purpose of its auto-booking. */
let PRORATED_FIXED_MARKER = "monatlicher Anteil"

func autoFixedPurpose(_ interval: String) -> String {
    interval == BillingInterval.MONTHLY
        ? "Automatische Fixposten-Buchung"
        : "Automatische Fixposten-Buchung (\(BillingInterval.labelGerman(interval)), \(PRORATED_FIXED_MARKER))"
}

extension TransactionEntity {
    /** Receiving side of a transfer between two own accounts: shown in the list, the money is moved by the sending side. */
    var isTransferCounterpart: Bool { type == TransactionType.TRANSFER && transferAccountId == nil }

    /**
     * Monthly share of a non-monthly Fixposten. It belongs into the monthly plan, but the bank never books it:
     * balances and yearly totals only count the real payment.
     */
    var isProratedFixedShare: Bool {
        isAutoGeneratedFixed && allocationMode == ExpenseAllocationMode.SINGLE_MONTH && rawPurpose.has(PRORATED_FIXED_MARKER)
    }
}

struct MerchantRuleEntity: Hashable, Identifiable, Copyable2 {
    var id: Int = 0
    var pattern: String
    var displayNameOverride: String = ""
    var categoryId: Int
    var linkedFixedItemId: Int? = nil
    var createdAt: Int = nowMillis()
}

struct MonthlySavingsEntity: Hashable, Copyable2 {
    var yearMonth: String
    var savedCents: Int
    var targetAccountId: Int? = nil
    var targetGoalId: Int? = nil
    var confirmedAt: Int = nowMillis()
}

struct SavingsGoalEntity: Hashable, Identifiable, Copyable2 {
    var id: Int = 0
    var name: String
    var targetCents: Int
    var currentCents: Int = 0
    var iconKey: String = "savings"
    var colorHex: String = "#34D3C5"
}

struct InsuranceCheckEntity: Hashable, Identifiable, Copyable2 {
    var id: Int = 0
    var insuranceType: String
    var description: String
    var recommendedPriority: String = InsurancePriority.RECOMMENDED
    var status: String = InsuranceStatus.UNCHECKED
    var linkedFixedItemId: Int? = nil
    var aiAssessment: String = ""
    var aiSavingsHintCents: Int = 0
    var lastCheckedAt: Int = 0
}

struct UserLifeProfileEntity: Hashable, Identifiable, Copyable2 {
    var id: Int = 1
    var housingType: String = ""        // Miete, Eigentum, WG, Bei Eltern
    var employmentStatus: String = ""   // Studium, Angestellt, Selbstständig, Beamter
    var householdSize: String = ""      // Single, Paar, Familie mit Kindern
    var hasCar: Bool? = nil
    var hasPets: Bool? = nil
    var livingAreaSqm: Int? = nil
    var annualCarKm: Int? = nil
    var extraAnswersJson: String = "{}"
}

struct TariffAlertEntity: Hashable, Identifiable, Copyable2 {
    var id: Int = 0
    var fixedItemId: Int? = nil
    var title: String
    var summary: String
    var estimatedMonthlySavingsCents: Int = 0
    var createdAt: Int = nowMillis()
    var isDismissed: Bool = false
}

/**
 * Portion of an expense transaction fronted for another person ("Auslage / Vorgestreckt").
 * Reduces the user's own budget/expense impact while keeping the bank balance accurate.
 */
struct IouShareEntity: Hashable, Identifiable, Copyable2 {
    var id: Int = 0
    var expenseTransactionId: Int
    var personName: String
    var amountCents: Int
    var isSettled: Bool = false
    var settledByTransactionId: Int? = nil
    var settledAt: Int = 0
    var createdAt: Int = nowMillis()
}
