import Foundation
// Types of the CSV import: the detected bank format, one preview row per booking, the parse result and the
// statement balance. The import logic itself is CsvBankImporter (parseCsv) and the Csv* topic objects it calls.

enum BankCsvFormat: String {
    case commerzbank = "COMMERZBANK"
    case paypal = "PAYPAL"
    case tradeRepublic = "TRADE_REPUBLIC"
    case generic = "GENERIC"

    /// Stored in the hashes of imported bookings: must stay identical to the Android enum names.
    var name: String { rawValue }
    var label: String {
        switch self {
        case .commerzbank: "Commerzbank"
        case .paypal: "PayPal"
        case .tradeRepublic: "Trade Republic"
        case .generic: "Allgemeine CSV"
        }
    }
}

struct ImportPreviewItem: Equatable, Identifiable, Copyable2 {
    var id: String
    var merchantName: String
    var rawPurpose: String
    var amountCents: Int
    var type: String
    var yearMonth: String
    var dayOfMonth: Int
    var dateKey: Int
    var accountId: Int
    var categoryId: Int?
    var externalHash: String
    var isDuplicate: Bool
    var isRefundDetected: Bool
    var needsCategoryReview: Bool
    var isSelectedForImport: Bool
    var reconcileTargetTxId: Int? = nil
    var reconcilePreviousAmountCents: Int? = nil
    var reconcilePreviousMerchant: String? = nil
    var webLookupStatus: String = "" // "", "FOUND", "SKIPPED"
    var webLookupHint: String = ""
    var rawCsvDetails: String = ""
    var hasGenericMerchantName: Bool = false
    var linkedRefundTxId: Int? = nil
    var linkedRefundPreviewItemId: String? = nil
    var refundTargetYearMonth: String? = nil
    var linkedFixedItemId: Int? = nil
    var linkedFixedItemTitle: String? = nil
    var replacesAutoFixedTxId: Int? = nil
    var isCategoryManual: Bool = false
    var transferAccountId: Int? = nil
    /**
     * Booking captured live from a push notification that this (duplicate) row confirms. The live booking keeps
     * its date – the day of purchase – and takes over this row's hash and bank text.
     */
    var upgradesLiveTxId: Int? = nil
    /** Stored booking this duplicate row stands for, so the commit does not match a second identical row to it. */
    var duplicateOfTxId: Int? = nil

    init(
        id: String,
        merchantName: String,
        rawPurpose: String,
        amountCents: Int,
        type: String,
        yearMonth: String,
        dayOfMonth: Int,
        dateKey: Int,
        accountId: Int,
        categoryId: Int?,
        externalHash: String,
        isDuplicate: Bool,
        isRefundDetected: Bool,
        needsCategoryReview: Bool,
        isSelectedForImport: Bool? = nil,
        reconcileTargetTxId: Int? = nil,
        reconcilePreviousAmountCents: Int? = nil,
        reconcilePreviousMerchant: String? = nil,
        webLookupStatus: String = "",
        webLookupHint: String = "",
        rawCsvDetails: String = "",
        hasGenericMerchantName: Bool = false,
        linkedRefundTxId: Int? = nil,
        linkedRefundPreviewItemId: String? = nil,
        refundTargetYearMonth: String? = nil,
        linkedFixedItemId: Int? = nil,
        linkedFixedItemTitle: String? = nil,
        replacesAutoFixedTxId: Int? = nil,
        isCategoryManual: Bool = false,
        transferAccountId: Int? = nil,
        upgradesLiveTxId: Int? = nil,
        duplicateOfTxId: Int? = nil
    ) {
        self.id = id
        self.merchantName = merchantName
        self.rawPurpose = rawPurpose
        self.amountCents = amountCents
        self.type = type
        self.yearMonth = yearMonth
        self.dayOfMonth = dayOfMonth
        self.dateKey = dateKey
        self.accountId = accountId
        self.categoryId = categoryId
        self.externalHash = externalHash
        self.isDuplicate = isDuplicate
        self.isRefundDetected = isRefundDetected
        self.needsCategoryReview = needsCategoryReview
        self.isSelectedForImport = isSelectedForImport ?? !isDuplicate
        self.reconcileTargetTxId = reconcileTargetTxId
        self.reconcilePreviousAmountCents = reconcilePreviousAmountCents
        self.reconcilePreviousMerchant = reconcilePreviousMerchant
        self.webLookupStatus = webLookupStatus
        self.webLookupHint = webLookupHint
        self.rawCsvDetails = rawCsvDetails
        self.hasGenericMerchantName = hasGenericMerchantName
        self.linkedRefundTxId = linkedRefundTxId
        self.linkedRefundPreviewItemId = linkedRefundPreviewItemId
        self.refundTargetYearMonth = refundTargetYearMonth
        self.linkedFixedItemId = linkedFixedItemId
        self.linkedFixedItemTitle = linkedFixedItemTitle
        self.replacesAutoFixedTxId = replacesAutoFixedTxId
        self.isCategoryManual = isCategoryManual
        self.transferAccountId = transferAccountId
        self.upgradesLiveTxId = upgradesLiveTxId
        self.duplicateOfTxId = duplicateOfTxId
    }
}

struct CsvParseResult: Equatable, Copyable2 {
    var detectedFormat: BankCsvFormat
    var items: [ImportPreviewItem]
    var skippedDuplicatesCount: Int
    var refundsCount: Int
    var reconciledManualCount: Int = 0
    var errorMessage: String? = nil
    /** Account balance after the latest row, if the file has a balance column. */
    var statementBalance: StatementBalance? = nil
    /** Rows without a readable date or amount: left out, the import dialog says how many. */
    var unreadableRowsCount: Int = 0
    /** Pending ("vorgemerkt") rows: left out, the booked row comes with a later statement. */
    var pendingRowsCount: Int = 0
}

/** Balance printed in a bank statement: [cents] after all bookings up to and including [dateKey]. */
struct StatementBalance: Equatable, Copyable2 {
    var cents: Int
    var dateKey: Int
}
