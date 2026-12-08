package com.example.domain

/**
 * Reading the file structure: delimiter, RFC-4180 records, header and column detection, and which bank the
 * export comes from. Bottom layer of [CsvBankImporter], see there for how the layers fit together.
 */
sealed class CsvFormatDetection {

    protected fun detectDelimiter(content: String): Char {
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
    protected fun parseCsvRecords(content: String, delimiter: Char): List<List<String>> {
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

    protected fun normalizeHeader(raw: String): String {
        return raw.trim()
            .replace("\"", "")
            .replace("\uFEFF", "")
            .replace(Regex("\\s+"), " ")
            .lowercase()
    }

    protected fun isDateHeader(h: String): Boolean {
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

    protected fun isAmountHeader(h: String): Boolean {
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

    protected fun isDebitHeader(h: String): Boolean {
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

    protected fun isCreditHeader(h: String): Boolean {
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

    protected fun findDateColumn(headers: List<String>): Int {
        return headers.indexOfFirst { it.contains("buchungstag") || it.contains("buchungsdatum") }
            .takeIf { it >= 0 }
            ?: headers.indexOfFirst { it == "datum" || it == "date" || it == "timestamp" }
                .takeIf { it >= 0 }
            ?: headers.indexOfFirst { isDateHeader(it) }
    }

    protected fun findAmountColumn(headers: List<String>): Int {
        return headers.indexOfFirst { it == "betrag" || it.startsWith("betrag") || it == "amount" || it == "value" }
            .takeIf { it >= 0 }
            // PayPal: "Netto" is what reached or left the balance, "Brutto" still includes the fee
            ?: headers.indexOfFirst { it == "netto" }
                .takeIf { it >= 0 }
            ?: headers.indexOfFirst { it == "brutto" || it == "umsatz" || it.contains("betrag") || it.contains("amount") }
                .takeIf { it >= 0 }
            ?: headers.indexOfFirst { isAmountHeader(it) }
    }

    protected fun findTypeColumn(headers: List<String>): Int {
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

    protected fun findNameColumn(headers: List<String>): Int {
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

    protected fun findPurposeColumn(headers: List<String>): Int {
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

    protected fun findOrderedDescriptiveTextColumns(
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

    protected fun findCurrencyColumn(headers: List<String>): Int =
        headers.indexOfFirst { it == "währung" || it == "currency" || it == "waehrung" }

    protected fun isBalanceHeader(h: String): Boolean =
        h.contains("saldo") || h.contains("kontostand") || h.contains("guthaben") || h == "balance" || h.contains("balance")

    protected fun buildRawCsvDetails(rawHeaders: List<String>, cols: List<String>): String {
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

    protected val whitespaceRegex = Regex("\\s+")

    protected fun detectFormat(headers: List<String>, rawContent: String, accountName: String): BankCsvFormat {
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
