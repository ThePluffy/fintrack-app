import Foundation

/// Results of the optional AI features. Plain data, so the domain logic can check them without the network code.
struct AiCategorySuggestion: Equatable {
    var cleanMerchantName: String
    var suggestedCategoryName: String
    var confidence: Double
    var needsManualInput: Bool
    var reason: String
    var matchedCategoryId: Int? = nil
    var requestId: Int = nowMillis()
}

struct ScannedReceiptResult: Equatable {
    var merchantName: String
    var amountCents: Int
    var dateString: String
    var suggestedCategoryName: String
    var summary: String
}

struct UploadedContractAnalysis: Equatable {
    var title: String
    var providerName: String
    var amountCents: Int
    var interval: String
    var dayOfMonth: Int
    var cancellationNoticeDays: Int
    var contractEndDate: String
    var suggestedCategoryName: String
    var isInsurance: Bool
    var insuranceType: String
    var hasCheaperOption: Bool
    var estimatedMonthlySavingsCents: Int
    var assessmentSummary: String
    /// Individual price conditions found in the document.
    var individualDetails: String = ""
    var switchDisadvantages: String = ""
}

struct AiInsuranceAssessment: Equatable {
    var insuranceType: String
    var fitsLifeSituation: Bool
    var status: String // COVERED, REVIEW_NEEDED, NOT_NEEDED
    var assessment: String
    var estimatedMonthlySavingsCents: Int
}

struct AiLifeQuestion: Equatable, Hashable {
    var key: String
    var question: String
    var placeholder: String
}

struct ContractAndInsuranceCheckResult: Equatable {
    var tariffFindings: [TariffFinding]
    var insuranceAssessments: [AiInsuranceAssessment]
    var missingQuestions: [AiLifeQuestion]
    var overallSummary: String
}

struct AiBudgetSuggestion: Equatable, Hashable, Copyable2 {
    var title: String
    var categoryName: String
    var suggestedLimitCents: Int
    var period: String // MONTHLY or ANNUAL
    var reason: String
    /// Optional simultaneous budget reduction that funds this increase (Umschichtung).
    var reduceCategoryName: String = ""
    var reduceToLimitCents: Int = 0
    var reduceBudgetTitle: String = ""
    var isReallocation: Bool { reduceCategoryName.isNotBlank && reduceToLimitCents > 0 }
}
