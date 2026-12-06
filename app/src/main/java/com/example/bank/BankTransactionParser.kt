package com.example.bank

import com.example.data.model.AccountEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.TransactionEntity
import com.example.domain.CsvBankImporter
import com.example.domain.CsvParseResult
import java.util.Locale
import kotlin.math.abs

/**
 * Turns API bookings into import items. They deliberately take the same way as a CSV export of the bank, so that names,
 * categories, Fixposten, refunds and duplicates are recognised identically – also against bookings imported by CSV.
 */
object BankTransactionParser {

    class KeyedTransaction(val key: String, val dateKey: Int, val tx: ApiTransaction)

    class Parsed(val result: CsvParseResult, val keysByItemId: Map<String, String>)

    /** Gives every booking a key that stays the same in the next sync. */
    fun withKeys(transactions: List<ApiTransaction>): List<KeyedTransaction> {
        val referenceCounts = transactions.groupingBy { it.entryReference }.eachCount()
        val occurrences = mutableMapOf<String, Int>()
        return transactions.mapNotNull { tx ->
            val dateKey = tx.date.replace("-", "").toIntOrNull()?.takeIf { it in 19700101..29991231 } ?: return@mapNotNull null
            // Some banks send no reference, or the same one for several bookings
            val unique = tx.entryReference.isNotBlank() && referenceCounts[tx.entryReference] == 1
            val key = if (unique) {
                tx.entryReference
            } else {
                val basis = "eb|${tx.entryReference}|$dateKey|${tx.signedCents}|${tx.counterparty}|${tx.purpose}"
                val occurrence = (occurrences[basis] ?: 0) + 1
                occurrences[basis] = occurrence
                "$basis|$occurrence"
            }
            KeyedTransaction(key, dateKey, tx)
        }
    }

    fun parse(
        transactions: List<KeyedTransaction>,
        bankName: String,
        account: AccountEntity,
        categories: List<CategoryEntity>,
        rules: List<MerchantRuleEntity>,
        existingTransactions: List<TransactionEntity>,
        existingHashes: Set<String>,
        fixedItems: List<FixedItemEntity>,
        allAccounts: List<AccountEntity> = listOf(account)
    ): Parsed {
        val result = CsvBankImporter.parseCsv(
            csvContent = toCsv(transactions, isPayPal = bankName.contains("paypal", ignoreCase = true)),
            targetAccount = account,
            allAccounts = allAccounts,
            categories = categories,
            rules = rules,
            existingTransactions = existingTransactions,
            existingHashes = existingHashes,
            fixedItems = fixedItems
        )
        // Item ids start with the row number, row 0 is the header
        val keys = result.items.associate { item ->
            item.id to transactions[item.id.substringBefore('_').toInt() - 1].key
        }
        return Parsed(result, keys)
    }

    private fun toCsv(transactions: List<KeyedTransaction>, isPayPal: Boolean): String {
        val header = if (isPayPal) {
            listOf("Datum", "Typ", "Name", "Beschreibung", "Brutto", "Transaktionscode")
        } else {
            listOf("Buchungstag", "Umsatzart", "Auftraggeber", "Buchungstext", "Betrag", "Referenz")
        }
        val rows = transactions.map { keyed ->
            val tx = keyed.tx
            listOf(tx.date, tx.typeLabel, tx.counterparty, tx.purpose, formatCents(tx.signedCents), keyed.key)
        }
        return (listOf(header) + rows).joinToString("\n") { row -> row.joinToString(";") { quote(it) } }
    }

    private fun quote(value: String): String =
        "\"" + value.replace(Regex("\\s+"), " ").trim().replace("\"", "\"\"") + "\""

    private fun formatCents(cents: Long): String =
        (if (cents < 0) "-" else "") + String.format(Locale.US, "%d,%02d", abs(cents) / 100, abs(cents) % 100)
}
