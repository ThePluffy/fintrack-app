package com.example.domain

import kotlin.math.abs

/** What [CsvRowReader.read] makes of one data row. */
internal sealed interface CsvRow {
    /** Not a booking and not worth a hint: zero amount, PayPal bookkeeping, footer text, foreign money without euro. */
    data object Ignored : CsvRow

    /** Looks like a booking (has numbers) but its date or amount cannot be read. */
    data object Unreadable : CsvRow

    /** Not booked yet ("vorgemerkt"): the bank books it later with its own row. */
    data object Pending : CsvRow

    /** A booking with its date and its signed euro amount (negative = money left the account). */
    class Booking(val cols: List<String>, val yearMonth: String, val dayOfMonth: Int, val signedCents: Long) : CsvRow {
        val dateKey: Int get() = DateUtils.makeDateKey(yearMonth, dayOfMonth)
    }
}

/**
 * Reads the values of the data rows of one file. The column layout, the number style (decimal point or comma), the
 * date style (month or day first) and PayPal's currency conversions are decided once for the whole file.
 */
internal class CsvRowReader(val columns: CsvColumns, val format: BankCsvFormat, dataRows: List<List<String>>) {

    // Decimal point or comma: decided once for the whole file ("1,500" is 1500 in an English export)
    private val dotDecimal = CurrencyUtils.usesDecimalPoint(
        dataRows.take(200).flatMap { r -> listOf(columns.amount, columns.debit, columns.credit).mapNotNull { r.getOrNull(it) } }
    )

    val slashMonthFirst = DateUtils.slashDatesAreMonthFirst(dataRows.mapNotNull { it.getOrNull(columns.date) })

    // PayPal books a purchase in a foreign currency as the foreign row plus two "Währungsumrechnung" rows. The euro
    // conversion row holds what really left the euro balance, keyed by the related code (= the foreign row's code).
    private val currencyCol = if (format == BankCsvFormat.PAYPAL) CsvFormatDetection.findCurrencyColumn(columns.headers) else -1
    private val payPalEuroConversions: Map<String, Long> = collectPayPalEuroConversions(dataRows)

    fun read(cols: List<String>): CsvRow {
        if (cols.size <= columns.date) {
            // Footer lines ("Kontostand am …") have no amount either; only rows with some number count as unreadable
            return if (cols.any { c -> c.any { it.isDigit() } }) CsvRow.Unreadable else CsvRow.Ignored
        }
        if (format == BankCsvFormat.PAYPAL && isPayPalBookkeepingRow(cols)) return CsvRow.Ignored
        // Pending rows ("vorgemerkt"): booked later with their own row, often with another date – importing them
        // now would count the payment twice. A blank booking day with a value date is how Commerzbank marks them.
        if (format != BankCsvFormat.PAYPAL &&
            CsvAmountParsing.isPendingRow(cols, columns.status, columns.type, columns.date, columns.valueDate)
        ) {
            return CsvRow.Pending
        }
        val date = date(cols)
        val cents = amountCents(cols)
        if (date == null || cents == null) return CsvRow.Unreadable
        if (cents == 0L) return CsvRow.Ignored
        val euroCents = euroCents(cols, cents) ?: return CsvRow.Ignored
        return CsvRow.Booking(cols, date.first, date.second, applySignColumn(cols, euroCents))
    }

    /** Booking day as (yearMonth, day); the value date when the booking day is blank (pending Commerzbank rows). */
    fun date(cols: List<String>): Pair<String, Int>? = DateUtils.parseDateStringToYearMonthAndDay(
        cols[columns.date].ifBlank { cols.getOrNull(columns.valueDate).orEmpty() },
        slashMonthFirst
    )

    /** Amount as written, from the amount column or else from the debit/credit columns. */
    fun amountCents(cols: List<String>): Long? =
        CsvAmountParsing.extractSignedCents(cols, columns.amount, columns.debit, columns.credit, dotDecimal)

    /** Applies an explicit Soll/Haben or direction column, if the file has one. */
    fun applySignColumn(cols: List<String>, cents: Long): Long {
        val sh = cols.getOrNull(columns.sign)?.trim()?.lowercase() ?: return cents
        return when {
            (sh == "s" || sh == "soll" || sh == "d" || sh == "-" || sh == "out" || sh == "outbound" || sh == "debit") && cents > 0L -> -cents
            (sh == "h" || sh == "haben" || sh == "c" || sh == "+" || sh == "in" || sh == "inbound" || sh == "credit") && cents < 0L -> -cents
            else -> cents
        }
    }

    /** The booking type text (Umsatzart, PayPal "Typ", `card_transaction`, ...). */
    fun typeText(cols: List<String>): String = cols.getOrNull(columns.type)?.trim().orEmpty()

    /** The bank's id of the booking; "NOTPROVIDED" counts as none. */
    fun txCode(cols: List<String>): String =
        cols.getOrNull(columns.txCode)?.trim()?.takeUnless { it.equals("NOTPROVIDED", ignoreCase = true) }.orEmpty()

    /** The non-blank descriptive texts of the row, most important column first, without repeats. */
    fun descriptiveValues(cols: List<String>): List<String> = columns.orderedText
        .mapNotNull { colIdx ->
            cols.getOrNull(colIdx)?.replace(CsvFormatDetection.whitespaceRegex, " ")?.trim()?.takeIf { it.isNotBlank() }
        }
        .distinct()

    /** "Header: value" lines of all non-blank cells, for the preview's inspector dialog. */
    fun rawDetails(cols: List<String>): String = CsvFormatDetection.buildRawCsvDetails(columns.rawHeaders, cols)

    /**
     * PayPal pending/canceled/authorization/bank-funding rows would import a payment twice. Holds ("Einbehaltung") and
     * their release cancel each other out: the hold is pending and skipped, so its release is no income either.
     */
    private fun isPayPalBookkeepingRow(cols: List<String>): Boolean {
        val status = cols.getOrNull(columns.status)?.lowercase().orEmpty()
        if (status.contains("storniert") || status.contains("abgelehnt") || status.contains("ausstehend") || status.contains("autorisierung")) {
            return true
        }
        val type = cols.getOrNull(columns.type)?.lowercase().orEmpty()
        return type.contains("autorisierung") || CsvAmountParsing.isPayPalCurrencyConversion(type) ||
            type.contains("bankeinzug") || type.contains("einbehaltung")
    }

    /**
     * A PayPal row in a foreign currency counts with the euro amount of its currency conversion. Without one the money
     * stays in a foreign-currency balance and nothing left the euro account: null.
     */
    private fun euroCents(cols: List<String>, signedCents: Long): Long? {
        if (currencyCol < 0) return signedCents
        val currency = cols.getOrNull(currencyCol)?.trim()?.uppercase().orEmpty()
        if (currency.isBlank() || currency == "EUR") return signedCents
        val euroCents = listOfNotNull(
            CsvAmountParsing.payPalConversionKey(cols, columns.txCode, columns.date, -1),
            CsvAmountParsing.payPalConversionKey(cols, -1, columns.date, columns.payPalTime)
        ).firstNotNullOfOrNull { payPalEuroConversions[it] } ?: return null
        return if (signedCents < 0L) -abs(euroCents) else abs(euroCents)
    }

    private fun collectPayPalEuroConversions(dataRows: List<List<String>>): Map<String, Long> {
        if (currencyCol < 0 || columns.type < 0) return emptyMap()
        val conversions = mutableMapOf<String, Long>()
        for (cols in dataRows) {
            if (!CsvAmountParsing.isPayPalCurrencyConversion(cols.getOrNull(columns.type)?.lowercase().orEmpty())) continue
            if (cols.getOrNull(currencyCol)?.trim()?.uppercase() != "EUR") continue
            val key = CsvAmountParsing.payPalConversionKey(cols, columns.payPalRelatedCode, columns.date, columns.payPalTime) ?: continue
            conversions[key] = amountCents(cols) ?: continue
        }
        return conversions
    }
}
