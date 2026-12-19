package com.example.domain

/**
 * Reading the file structure: delimiter, RFC-4180 records, header and column detection, and which bank the
 * export comes from. Used by [CsvBankImporter.parseCsv].
 */
object CsvFormatDetection {

    internal fun detectDelimiter(content: String): Char {
        val sampleLines = content.lines().filter { it.isNotBlank() }.take(12)
        var semiScore = 0
        var commaScore = 0
        var tabScore = 0
        for (line in sampleLines) {
            semiScore += countOutsideQuotes(line, ';')
            commaScore += countOutsideQuotes(line, ',')
            tabScore += countOutsideQuotes(line, '\t')
        }
        return when {
            semiScore >= commaScore && semiScore >= tabScore && semiScore > 0 -> ';'
            tabScore > commaScore && tabScore > 0 -> '\t'
            else -> ','
        }
    }

    private fun countOutsideQuotes(line: String, ch: Char): Int {
        var inQuotes = false
        // A quote opens a quoted field only at the start of a field (RFC 4180), see parseCsvRecords
        var atFieldStart = true
        var count = 0
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                inQuotes -> if (c == '"') {
                    if (i + 1 < line.length && line[i + 1] == '"') i++ else inQuotes = false
                }
                c == '"' && atFieldStart -> {
                    inQuotes = true
                    atFieldStart = false
                }
                c == ';' || c == ',' || c == '\t' -> {
                    if (c == ch) count++
                    atFieldStart = true
                }
                !c.isWhitespace() -> atFieldStart = false
            }
            i++
        }
        return count
    }

    /**
     * Full RFC-4180 CSV record parser supporting quoted fields containing line breaks,
     * escaped quotes (""), and CRLF/LF line endings (required for real Commerzbank exports!).
     */
    internal fun parseCsvRecords(content: String, delimiter: Char): List<List<String>> {
        val records = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var i = 0
        val len = content.length

        while (i < len) {
            val c = content[i]
            when {
                inQuotes -> {
                    if (c == '"') {
                        if (i + 1 < len && content[i + 1] == '"') {
                            cell.append('"')
                            i++
                        } else {
                            inQuotes = false
                        }
                    } else {
                        cell.append(c)
                    }
                }
                // Only a quote at the start of a field opens a quoted field (RFC 4180). A single quote inside a name
                // like `Gasthof "Hirsch` used to swallow every delimiter and line break up to the next quote.
                c == '"' && cell.isBlank() -> {
                    cell.clear()
                    inQuotes = true
                }
                c == delimiter -> {
                    currentRow.add(cell.toString().trim())
                    cell.clear()
                }
                c == '\r' -> {
                    if (i + 1 < len && content[i + 1] == '\n') i++
                    currentRow.add(cell.toString().trim())
                    cell.clear()
                    records.add(currentRow.toList())
                    currentRow.clear()
                }
                c == '\n' -> {
                    currentRow.add(cell.toString().trim())
                    cell.clear()
                    records.add(currentRow.toList())
                    currentRow.clear()
                }
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(cell.toString().trim())
            records.add(currentRow.toList())
        }
        return records
    }

    /**
     * Where each value sits in the rows. A header row is the first row with a date and an amount header; banks
     * like Commerzbank put several metadata lines before it. Without a recognisable header (e.g. a headerless
     * Commerzbank export) the date, amount and purpose columns are guessed from the content.
     */
    internal fun detectColumns(records: List<List<String>>): CsvColumns {
        val headerIdx = records.indexOfFirst { isHeaderRow(it) }
        val hasExplicitHeader = headerIdx >= 0
        val rawHeaders = if (hasExplicitHeader) records[headerIdx].map { it.trim().replace("\"", "").replace("\uFEFF", "") } else emptyList()
        val dataStartIdx = if (hasExplicitHeader) headerIdx + 1 else 0
        val dataRows = records.drop(dataStartIdx)

        var columns = columnsFromHeaders(rawHeaders, hasExplicitHeader, dataStartIdx)
        if (!columns.hasDateAndAmount) columns = guessColumnsFromContent(columns, dataRows.take(15))
        // A debit/credit column without a header (e.g. Volksbank "S"/"H"): found by its content
        if (columns.sign < 0) columns = columns.copy(sign = findSignColumnByContent(columns, dataRows.take(50)))
        return columns.copy(orderedText = orderedTextColumns(columns))
    }

    private fun isHeaderRow(row: List<String>): Boolean {
        val lowerCells = row.map { normalizeHeader(it) }
        val hasDateHeader = lowerCells.any { isDateHeader(it) }
        val hasAmountHeader = lowerCells.any { isAmountHeader(it) || isDebitHeader(it) || isCreditHeader(it) }
        return hasDateHeader && hasAmountHeader
    }

    /** Columns named by the header; all -1 without a header row. */
    private fun columnsFromHeaders(rawHeaders: List<String>, hasExplicitHeader: Boolean, dataStartIdx: Int): CsvColumns {
        val headers = rawHeaders.map { normalizeHeader(it) }
        return CsvColumns(
            hasExplicitHeader = hasExplicitHeader,
            rawHeaders = rawHeaders,
            headers = headers,
            dataStartIdx = dataStartIdx,
            date = findDateColumn(headers),
            // Fallback to Wertstellung if Buchungstag is empty (e.g. pending Commerzbank bookings)
            valueDate = headers.indexOfFirst { it.contains("wertstellung") || it.contains("valuta") },
            amount = findAmountColumn(headers),
            debit = headers.indexOfFirst { isDebitHeader(it) },
            credit = headers.indexOfFirst { isCreditHeader(it) },
            name = findNameColumn(headers),
            purpose = findPurposeColumn(headers),
            type = findTypeColumn(headers),
            status = headers.indexOfFirst { it == "status" || it == "state" },
            // Only real per-booking ids. A "Mandatsreferenz" is the same for every debit of a creditor and a
            // "Kundenreferenz" is often "NOTPROVIDED": as a hash key every later month counted as a duplicate.
            // Plain "Referenz" is the unique key written by BankTransactionParser.
            txCode = headers.indexOfFirst {
                it.contains("transaktionscode") ||
                    it == "referenz" ||
                    it.contains("transaction id") ||
                    it.contains("transaction_id") ||
                    it == "id" ||
                    it == "tx_id"
            },
            sign = headers.indexOfFirst { it == "soll/haben" || it == "s/h" || it == "vorzeichen" || it == "direction" },
            payPalTime = headers.indexOfFirst { it == "uhrzeit" || it == "time" },
            payPalRelatedCode = headers.indexOfFirst {
                it.contains("zugehörig") || it.contains("zugehoerig") || it.contains("reference txn")
            }
        )
    }

    /** Date, amount and purpose column found by what most sample rows contain (headerless or unusual exports). */
    private fun guessColumnsFromContent(columns: CsvColumns, sampleRows: List<List<String>>): CsvColumns {
        val maxCols = sampleRows.maxOfOrNull { it.size } ?: 0
        // The column that holds a date / an amount in most sample rows, not the first one with a single hit
        // (one booking text with a date in it would otherwise become the date column)
        fun bestColumn(exclude: Int, hit: (String) -> Boolean): Int {
            val counts = (0 until maxCols).filter { it != exclude }.associateWith { col -> sampleRows.count { r -> col < r.size && hit(r[col]) } }
            val best = counts.maxByOrNull { it.value } ?: return -1
            return if (best.value >= 1) counts.entries.first { it.value == best.value }.key else -1
        }
        val date = if (columns.date >= 0) columns.date else bestColumn(-1) { DateUtils.parseDateStringToYearMonthAndDay(it) != null }
        val amount = if (columns.hasAmount) columns.amount else bestColumn(date) { CsvAmountParsing.looksLikeAmountCell(it) }
        // The purpose is the column with the most text
        val purpose = if (columns.purpose >= 0) columns.purpose else (0 until maxCols).maxByOrNull { col ->
            if (col == date || col == amount || col == columns.type) 0
            else sampleRows.sumOf { r -> r.getOrNull(col)?.length ?: 0 }
        } ?: -1
        return columns.copy(date = date, amount = amount, purpose = purpose)
    }

    private fun findSignColumnByContent(columns: CsvColumns, sample: List<List<String>>): Int {
        val width = sample.maxOfOrNull { it.size } ?: 0
        return (0 until width).firstOrNull { col ->
            col != columns.date && col != columns.amount && col != columns.type &&
                sample.mapNotNull { it.getOrNull(col)?.trim()?.uppercase()?.takeIf { v -> v.isNotEmpty() } }.let { vals ->
                    vals.size >= 2 && vals.all { it == "S" || it == "H" }
                }
        } ?: -1
    }

    /** All descriptive text columns (no numbers, dates, types or balances), most important first. */
    private fun orderedTextColumns(columns: CsvColumns): List<Int> {
        if (!columns.hasExplicitHeader) return listOf(columns.name, columns.purpose).filter { it >= 0 }.distinct()
        val excluded = with(columns) { setOf(date, amount, debit, credit, type, status, txCode, sign) }
        return findOrderedDescriptiveTextColumns(columns.headers, excluded, columns.name, columns.purpose)
    }

    private fun normalizeHeader(raw: String): String {
        return raw.trim()
            .replace("\"", "")
            .replace("\uFEFF", "")
            .replace(Regex("\\s+"), " ")
            .lowercase()
    }

    private fun isDateHeader(h: String): Boolean {
        return h == "buchungstag" ||
            h.contains("buchungstag") ||
            h.contains("buchungsdatum") ||
            h == "datum" ||
            h.contains("datum") ||
            h == "date" ||
            h.contains("date") ||
            h == "timestamp" ||
            h.contains("wertstellung") ||
            h == "valuta" ||
            h == "zeitpunkt"
    }

    private fun isAmountHeader(h: String): Boolean {
        if (h.contains("wertstellung") || h.contains("saldo") || h.contains("balance")) return false
        return h == "betrag" ||
            h.contains("betrag") ||
            h == "brutto" ||
            h == "netto" ||
            h == "umsatz" ||
            h.contains("umsatz in") ||
            h.contains("amount") ||
            h == "wert" ||
            h == "value" ||
            h == "total" ||
            h == "gesamt"
    }

    private fun isDebitHeader(h: String): Boolean {
        if (h.contains("saldo") || h.contains("balance")) return false
        return h == "soll" ||
            h.contains("sollbetrag") ||
            h == "ausgabe" ||
            h == "ausgaben" ||
            h == "ausgang" ||
            h.contains("zahlungsausgang") ||
            h.contains("money out") ||
            h == "out" ||
            h == "debit" ||
            h == "belastung" ||
            h == "abgang"
    }

    private fun isCreditHeader(h: String): Boolean {
        if (h.contains("saldo") || h.contains("balance")) return false
        return h == "haben" ||
            h.contains("habenbetrag") ||
            h == "einnahme" ||
            h == "einnahmen" ||
            h == "eingang" ||
            h.contains("zahlungseingang") ||
            h.contains("money in") ||
            h == "in" ||
            h == "credit" ||
            h == "gutschrift" ||
            h == "zugang"
    }

    private fun findDateColumn(headers: List<String>): Int {
        return headers.indexOfFirst { it.contains("buchungstag") || it.contains("buchungsdatum") }
            .takeIf { it >= 0 }
            ?: headers.indexOfFirst { it == "datum" || it == "date" || it == "timestamp" }
                .takeIf { it >= 0 }
            ?: headers.indexOfFirst { isDateHeader(it) }
    }

    private fun findAmountColumn(headers: List<String>): Int {
        return headers.indexOfFirst { it == "betrag" || it.startsWith("betrag") || it == "amount" || it == "value" }
            .takeIf { it >= 0 }
            // PayPal: "Netto" is what reached or left the balance, "Brutto" still includes the fee
            ?: headers.indexOfFirst { it == "netto" }
                .takeIf { it >= 0 }
            ?: headers.indexOfFirst { it == "brutto" || it == "umsatz" || it.contains("betrag") || it.contains("amount") }
                .takeIf { it >= 0 }
            ?: headers.indexOfFirst { isAmountHeader(it) }
    }

    private fun findTypeColumn(headers: List<String>): Int {
        return headers.indexOfFirst {
            it == "typ" ||
                it == "type" ||
                it == "event_type" ||
                it == "eventtype" ||
                it == "transaction_type" ||
                it == "transaction type" ||
                it.contains("umsatzart") ||
                it.contains("vorgang") ||
                it == "art"
        }
    }

    private fun findNameColumn(headers: List<String>): Int {
        return headers.indexOfFirst {
            it == "name" ||
                it == "merchant" ||
                it == "counterparty" ||
                it == "counterparty_name" ||
                it == "gegenpartei" ||
                it == "title" ||
                it == "titel" ||
                it == "payee" ||
                it == "partner" ||
                it.contains("empfänger") ||
                it.contains("empfaenger") ||
                (it.contains("auftraggeber") && !it.contains("konto") && !it.contains("iban")) ||
                it.contains("begünstigter") ||
                it.contains("zahlungspflichtiger") ||
                it.contains("händler") ||
                it.contains("beneficiary") ||
                it.contains("recipient") ||
                it.contains("sender")
        }
    }

    private fun findPurposeColumn(headers: List<String>): Int {
        return headers.indexOfFirst {
            it.contains("buchungstext") ||
                it.contains("verwendungszweck") ||
                it.contains("beschreibung") ||
                it.contains("description") ||
                it == "subtitle" ||
                it == "untertitel" ||
                it == "note" ||
                it == "notes" ||
                it == "memo" ||
                it == "details" ||
                it.contains("artikel") ||
                it.contains("titel") ||
                it.contains("title") ||
                it.contains("notiz") ||
                it == "subject" ||
                it == "text"
        }
    }

    private fun isMetadataOrNumericHeader(h: String): Boolean {
        return h.contains("saldo") ||
            h.contains("balance") ||
            h.contains("währung") ||
            h.contains("waehrung") ||
            h == "currency" ||
            h == "isin" ||
            h == "wkn" ||
            h == "shares" ||
            h == "stück" ||
            h == "stueck" ||
            h == "fees" ||
            h == "gebühren" ||
            h == "gebuehren" ||
            h == "taxes" ||
            h == "steuern" ||
            h == "iban" ||
            h == "bic" ||
            h.contains("kontonummer") ||
            h.contains("konto") && !h.contains("inhaber") ||
            h == "id" ||
            h == "uuid"
    }

    private fun findOrderedDescriptiveTextColumns(
        headers: List<String>,
        excludedCols: Set<Int>,
        nameCol: Int,
        purposeCol: Int
    ): List<Int> {
        val result = mutableListOf<Int>()
        fun addIfValid(idx: Int) {
            if (idx >= 0 && idx !in excludedCols && idx !in result) result.add(idx)
        }

        // Priority 1: explicit name / merchant / counterparty / title column
        addIfValid(nameCol)
        headers.forEachIndexed { idx, h ->
            if (idx !in excludedCols && !isMetadataOrNumericHeader(h) && (
                    h == "name" || h == "merchant" || h == "counterparty" || h == "counterparty_name" ||
                        (h.contains("counterparty") && !h.contains("iban")) ||
                        h == "gegenpartei" || h == "title" || h == "titel" || h == "payee" ||
                        h.contains("empfänger") || h.contains("empfaenger") || h.contains("händler")
                    )
            ) {
                addIfValid(idx)
            }
        }
        // Priority 2: subtitle / description / purpose / note / memo / payment_reference
        headers.forEachIndexed { idx, h ->
            if (idx !in excludedCols && !isMetadataOrNumericHeader(h) && (
                    h == "subtitle" || h == "untertitel" || h.contains("description") ||
                        h.contains("beschreibung") || h.contains("buchungstext") ||
                        h.contains("verwendungszweck") || h == "payment_reference" ||
                        h == "note" || h == "notes" || h.contains("notiz") ||
                        h == "memo" || h == "details" || h == "subject"
                    )
            ) {
                addIfValid(idx)
            }
        }
        addIfValid(purposeCol)
        return result
    }

    internal fun findCurrencyColumn(headers: List<String>): Int =
        headers.indexOfFirst { it == "währung" || it == "currency" || it == "waehrung" }

    internal fun isBalanceHeader(h: String): Boolean =
        h.contains("saldo") || h.contains("kontostand") || h.contains("guthaben") || h == "balance" || h.contains("balance")

    internal fun buildRawCsvDetails(rawHeaders: List<String>, cols: List<String>): String {
        val parts = mutableListOf<String>()
        cols.forEachIndexed { idx, rawVal ->
            val cleaned = rawVal.replace(whitespaceRegex, " ").trim()
            if (cleaned.isNotEmpty()) {
                val label = rawHeaders.getOrNull(idx)?.takeIf { it.isNotBlank() } ?: "Spalte ${idx + 1}"
                parts.add("$label: $cleaned")
            }
        }
        return parts.joinToString("\n")
    }

    internal val whitespaceRegex = Regex("\\s+")

    internal fun detectFormat(headers: List<String>, rawContent: String, accountName: String): BankCsvFormat {
        val joined = headers.joinToString("|")
        val contentLower = rawContent.take(2000).lowercase()
        return when {
            // 1. Explicit CSV headers take priority over body content or account name
            joined.contains("transaktionscode") || joined.contains("brutto") ->
                BankCsvFormat.PAYPAL
            joined.contains("buchungstag") || joined.contains("buchungstext") || joined.contains("umsatzart") ->
                BankCsvFormat.COMMERZBANK
            (joined.contains("wertstellung") && joined.contains("isin")) ||
                (joined.contains("zahlungseingang") && joined.contains("zahlungsausgang")) ||
                (joined.contains("account_type") && joined.contains("transaction_id")) ||
                (joined.contains("counterparty_iban") && joined.contains("mcc_code")) ||
                contentLower.contains("card_transaction") ||
                contentLower.contains("customer_inbound") ||
                contentLower.contains("customer_outbound") ||
                contentLower.contains("interest_payment") ||
                contentLower.contains("transfer_instant_inbound") ||
                contentLower.contains("interest_payout") ||
                contentLower.contains("saveback") ->
                BankCsvFormat.TRADE_REPUBLIC
            // 2. Selected target account name
            accountName.contains("paypal", true) ->
                BankCsvFormat.PAYPAL
            accountName.contains("trade republic", true) ->
                BankCsvFormat.TRADE_REPUBLIC
            accountName.contains("commerzbank", true) ->
                BankCsvFormat.COMMERZBANK
            // 3. Last resort: bank brand mentioned in file content
            contentLower.contains("trade republic") ->
                BankCsvFormat.TRADE_REPUBLIC
            contentLower.contains("commerzbank") ->
                BankCsvFormat.COMMERZBANK
            else -> BankCsvFormat.GENERIC
        }
    }
}

/** Where each value sits in the rows of a bank export ([CsvFormatDetection.detectColumns]); -1 = no such column. */
internal data class CsvColumns(
    val hasExplicitHeader: Boolean,
    /** Header cells as written (labels of the raw details in the preview); empty without a header row. */
    val rawHeaders: List<String>,
    /** Normalized header cells (lowercase, single spaces); empty without a header row. */
    val headers: List<String>,
    /** Index of the first data row in the records. */
    val dataStartIdx: Int,
    val date: Int,
    /** Wertstellung/Valuta: the date of pending rows whose booking day is still blank. */
    val valueDate: Int,
    /** Signed amount; banks without one have separate [debit] and [credit] columns. */
    val amount: Int,
    val debit: Int,
    val credit: Int,
    val name: Int,
    val purpose: Int,
    /** Booking type (Umsatzart, PayPal "Typ", Trade Republic event type). */
    val type: Int,
    val status: Int,
    /** Unique id of a booking at the bank (PayPal Transaktionscode, transaction_id, ...). */
    val txCode: Int,
    /** Soll/Haben or direction marker that decides the sign of [amount]. */
    val sign: Int,
    val payPalTime: Int,
    /** PayPal "Zugehöriger Transaktionscode": links currency conversion rows to their purchase. */
    val payPalRelatedCode: Int,
    /** Descriptive text columns, most important first. */
    val orderedText: List<Int> = emptyList()
) {
    val hasAmount: Boolean get() = amount >= 0 || debit >= 0 || credit >= 0
    val hasDateAndAmount: Boolean get() = date >= 0 && hasAmount
}
