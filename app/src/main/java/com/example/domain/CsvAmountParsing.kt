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

    /** A pending bank row: status "vorgemerkt"/"pending", or no booking day but a value date. */
    internal fun isPendingRow(cols: List<String>, statusCol: Int, typeCol: Int, dateCol: Int, valueDateCol: Int): Boolean {
        val status = cols.getOrNull(statusCol)?.lowercase().orEmpty()
        val type = cols.getOrNull(typeCol)?.lowercase().orEmpty()
        val pendingWords = listOf("vorgemerkt", "vormerkung", "pending", "pdng", "nicht gebucht")
        if (pendingWords.any { status.contains(it) || type.contains(it) }) return true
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
    internal fun findStatementBalance(
        records: List<List<String>>,
        dataStartIdx: Int,
        headers: List<String>,
        dateCol: Int,
        slashMonthFirst: Boolean = false
    ): StatementBalance? {
        val balanceCol = headers.indexOfFirst { CsvFormatDetection.isBalanceHeader(it) }
        if (balanceCol < 0 || dateCol < 0) return null
        val currencyCol = CsvFormatDetection.findCurrencyColumn(headers)
        val rows = (dataStartIdx until records.size).mapNotNull { idx ->
            val cols = records[idx]
            if (currencyCol >= 0 && cols.getOrNull(currencyCol)?.trim()?.uppercase()?.let { it.isNotBlank() && it != "EUR" } == true) {
                return@mapNotNull null
            }
            val date = cols.getOrNull(dateCol)?.let { DateUtils.parseDateStringToYearMonthAndDay(it, slashMonthFirst) } ?: return@mapNotNull null
            val cents = cols.getOrNull(balanceCol)?.takeIf { it.isNotBlank() }?.let { CurrencyUtils.parseEuroInputToCents(it) }
                ?: return@mapNotNull null
            Triple(idx, DateUtils.makeDateKey(date.first, date.second), cents)
        }
        if (rows.isEmpty()) return null
        val ascending = rows.first().second <= rows.last().second
        val latestDay = rows.maxOf { it.second }
        val ofLatestDay = rows.filter { it.second == latestDay }
        val latest = if (ascending) ofLatestDay.last() else ofLatestDay.first()
        return StatementBalance(cents = latest.third, dateKey = latest.second)
    }
}
