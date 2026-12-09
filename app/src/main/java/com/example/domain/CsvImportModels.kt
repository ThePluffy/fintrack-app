// Types of the CSV import: the detected bank format, one preview row per booking, the parse result and the
// statement balance. The import logic itself is CsvBankImporter (parseCsv) and the Csv* topic objects it calls.

package com.example.domain

enum class BankCsvFormat(val label: String) {
    COMMERZBANK("Commerzbank"),
    PAYPAL("PayPal"),
    TRADE_REPUBLIC("Trade Republic"),
    GENERIC("Allgemeine CSV")
}

data class ImportPreviewItem(
    val id: String,
    val merchantName: String,
    val rawPurpose: String,
    val amountCents: Long,
    val type: String,
    val yearMonth: String,
    val dayOfMonth: Int,
    val dateKey: Int,
    val accountId: Long,
    val categoryId: Long?,
    val externalHash: String,
    val isDuplicate: Boolean,
    val isRefundDetected: Boolean,
    val needsCategoryReview: Boolean,
    val isSelectedForImport: Boolean = !isDuplicate,
    val reconcileTargetTxId: Long? = null,
    val reconcilePreviousAmountCents: Long? = null,
    val reconcilePreviousMerchant: String? = null,
    val webLookupStatus: String = "", // "", "FOUND", "SKIPPED"
    val webLookupHint: String = "",
    val rawCsvDetails: String = "",
    val hasGenericMerchantName: Boolean = false,
    val linkedRefundTxId: Long? = null,
    val linkedRefundPreviewItemId: String? = null,
    val refundTargetYearMonth: String? = null,
    val linkedFixedItemId: Long? = null,
    val linkedFixedItemTitle: String? = null,
    val replacesAutoFixedTxId: Long? = null,
    val isCategoryManual: Boolean = false,
    val transferAccountId: Long? = null,
    /**
     * Booking captured live from a push notification that this (duplicate) row confirms. The live booking keeps
     * its date – the day of purchase – and takes over this row's hash and bank text.
     */
    val upgradesLiveTxId: Long? = null,
    /** Stored booking this duplicate row stands for, so the commit does not match a second identical row to it. */
    val duplicateOfTxId: Long? = null
)

data class CsvParseResult(
    val detectedFormat: BankCsvFormat,
    val items: List<ImportPreviewItem>,
    val skippedDuplicatesCount: Int,
    val refundsCount: Int,
    val reconciledManualCount: Int = 0,
    val errorMessage: String? = null,
    /** Account balance after the latest row, if the file has a balance column. */
    val statementBalance: StatementBalance? = null,
    /** Rows without a readable date or amount: left out, the import dialog says how many. */
    val unreadableRowsCount: Int = 0,
    /** Pending ("vorgemerkt") rows: left out, the booked row comes with a later statement. */
    val pendingRowsCount: Int = 0
)

/** Balance printed in a bank statement: [cents] after all bookings up to and including [dateKey]. */
data class StatementBalance(val cents: Long, val dateKey: Int)
