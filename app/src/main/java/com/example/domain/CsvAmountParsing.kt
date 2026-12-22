package com.example.domain

import kotlin.math.abs

/**
 * Values of a single row: signed amount from amount or debit/credit columns, pending rows, PayPal currency
 * conversions, and the statement balance after the latest row. Used by [CsvBankImporter.parseCsv].
 */
object CsvAmountParsing {

    internal fun extractSignedCents(
        cols: List<String>,
        amountCol: Int,
        debitCol: Int,
        creditCol: Int,
        decimalPoint: Boolean = false
    ): Long? {
        if (amountCol >= 0 && amountCol < cols.size) {
            val v = CurrencyUtils.parseEuroInputToCents(cols[amountCol], decimalPoint)
            if (v != null && v != 0L) return v
        }
        val debit = debitCol.takeIf { it >= 0 && it < cols.size }?.let { CurrencyUtils.parseEuroInputToCents(cols[it], decimalPoint) }
        if (debit != null && debit != 0L) return -abs(debit)
        val credit = creditCol.takeIf { it >= 0 && it < cols.size }?.let { CurrencyUtils.parseEuroInputToCents(cols[it], decimalPoint) }
        if (credit != null && credit != 0L) return abs(credit)
        return null
    }

    internal fun looksLikeAmountCell(raw: String): Boolean {
        val t = raw.trim().replace("\"", "")
        if (t.isEmpty() || DateUtils.parseDateStringToYearMonthAndDay(t) != null) return false
        if (!t.contains(",") && !t.contains(".")) return false
        return CurrencyUtils.parseEuroInputToCents(t) != null
    }

    /** "spending" is no pending booking; endings may follow ("vorgemerkte Umsätze"). */
    private val pendingWords = Regex("(?<!\\p{L})(vorgemerkt|vormerkung|pending|pdng|nicht gebucht)", RegexOption.IGNORE_CASE)

    /** A pending bank row: status "vorgemerkt"/"pending", or no booking day but a value date. */
    internal fun isPendingRow(cols: List<String>, statusCol: Int, typeCol: Int, dateCol: Int, valueDateCol: Int): Boolean {
        if (listOf(statusCol, typeCol).any { pendingWords.containsMatchIn(cols.getOrNull(it).orEmpty()) }) return true
        return valueDateCol >= 0 && valueDateCol != dateCol &&
            cols.getOrNull(dateCol).isNullOrBlank() && !cols.getOrNull(valueDateCol).isNullOrBlank()
    }

    internal fun isPayPalCurrencyConversion(typeText: String): Boolean =
        typeText.contains("währungsumrechnung") || typeText.contains("currency conversion")

    /** Links the rows of one PayPal currency conversion: by transaction code, else by date and time. */
    internal fun payPalConversionKey(cols: List<String>, codeCol: Int, dateCol: Int, timeCol: Int): String? {
        cols.getOrNull(codeCol)?.trim()?.takeIf { it.isNotBlank() }?.let { return "code:$it" }
        val date = cols.getOrNull(dateCol)?.trim().orEmpty()
        val time = cols.getOrNull(timeCol)?.trim().orEmpty()
        return if (date.isNotBlank() && time.isNotBlank()) "time:$date|$time" else null
    }

    /**
     * Balance after the latest row of the statement, from a "Saldo"/"Kontostand"/"Guthaben"/"Balance" column.
     * The file may be sorted either way; rows of the latest day are taken in the file's own order.
     * With a currency column only euro rows count (PayPal keeps one balance per currency).
     */
    internal fun findStatementBalance(records: List<List<String>>, reader: CsvRowReader): StatementBalance? {
        val headers = reader.columns.headers
        val dateCol = reader.columns.date
        val balanceCol = headers.indexOfFirst { CsvFormatDetection.isBalanceHeader(it) }
        if (balanceCol < 0 || dateCol < 0) return null
        val currencyCol = CsvFormatDetection.findCurrencyColumn(headers)
        val rows = records.drop(reader.columns.dataStartIdx).mapNotNull { cols ->
            if (currencyCol >= 0 && cols.getOrNull(currencyCol)?.trim()?.uppercase()?.let { it.isNotBlank() && it != "EUR" } == true) {
                return@mapNotNull null
            }
            val date = cols.getOrNull(dateCol)?.let { DateUtils.parseDateStringToYearMonthAndDay(it, reader.slashMonthFirst) } ?: return@mapNotNull null
            val cents = cols.getOrNull(balanceCol)?.takeIf { it.isNotBlank() }?.let { CurrencyUtils.parseEuroInputToCents(it, reader.decimalPoint) }
                ?: return@mapNotNull null
            val amount = reader.amountCents(cols)?.let { reader.applySignColumn(cols, it) }
            BalanceRow(DateUtils.makeDateKey(date.first, date.second), cents, amount)
        }
        if (rows.isEmpty()) return null
        val firstDay = rows.first().dateKey
        val lastDay = rows.last().dateKey
        val newestFirst = if (firstDay == lastDay) isNewestFirst(rows) else firstDay > lastDay
        val latestDay = rows.maxOf { it.dateKey }
        val ofLatestDay = rows.filter { it.dateKey == latestDay }
        val latest = if (newestFirst) ofLatestDay.first() else ofLatestDay.last()
        return StatementBalance(cents = latest.balanceCents, dateKey = latest.dateKey)
    }

    private class BalanceRow(val dateKey: Int, val balanceCents: Long, val amountCents: Long?)

    /** Order of the rows of a single day: each balance is the one of the older neighbour plus the row's own amount. */
    private fun isNewestFirst(rows: List<BalanceRow>): Boolean {
        fun follows(newer: BalanceRow, older: BalanceRow) =
            newer.amountCents != null && newer.balanceCents == older.balanceCents + newer.amountCents
        val neighbours = rows.zipWithNext()
        return neighbours.count { (upper, lower) -> follows(upper, lower) } >
            neighbours.count { (upper, lower) -> follows(lower, upper) }
    }
}
