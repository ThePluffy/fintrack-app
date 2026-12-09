package com.example

import com.example.bank.BankNotificationParser
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Characterization test for [BankNotificationParser.parse]: many notification wordings of different banks, each
 * compared with the full [BankNotificationParser.ParsedNotification] (or "null") recorded from the code before its
 * restructuring.
 *
 * Re-record (only after an intended behaviour change): run the test with the environment variable
 * NOTIFICATION_SNAPSHOT_RECORD=1 and review the diff of [SNAPSHOT_PATH].
 */
class BankNotificationParseCharacterizationTest {

    private class Case(
        val name: String,
        val title: String?,
        val text: String?,
        val subText: String? = null,
        val bank: String = "Trade Republic",
        val detectOwnTransfers: Boolean = bank == "Trade Republic",
        val reference: String? = null,
        val postTime: Long = NOON_2026_05_12,
        val accountId: Long = 7L
    )

    private val cases = listOf(
        // Nothing to read
        Case("empty", null, null),
        Case("blankTitleAndText", " ", "\n", subText = "12,00 € bezahlt"),
        // Security, requests, declined, alerts
        Case("moneyRequest", "PayPal", "Max hat dir eine Zahlungsanforderung über 20,00 € gesendet", bank = "N26"),
        Case("declined", "Kartenzahlung abgelehnt", "12,00 € bei REWE"),
        Case("confirm3ds", "Bestätige deine Zahlung", "49,99 € bei Amazon"),
        Case("tanWord", "Sparkasse", "Ihre TAN für 100,00 € Überweisung", bank = "Sparkasse"),
        Case("codeNumber", "Revolut", "Your code: 483920 for €10.00 payment", bank = "Revolut"),
        Case("statement", "Kontoauszug", "Dein Kontoauszug ist da, 0,00 €"),
        Case("pendingBooking", "DKB", "Vorgemerkte Buchung -12,00 € bei Edeka", bank = "DKB"),
        // Investments are ignored, dividends and interest are not
        Case("savingsPlan", "Sparplan ausgeführt", "Dein Sparplan über 50,00 € wurde ausgeführt"),
        Case("etfBought", "Order ausgeführt", "Du hast für 100,00 € ETF gekauft"),
        Case("saveback", "Saveback", "1,23 € Saveback erhalten"),
        Case("shareWord", "Trade Republic", "Aktien verkauft für 250,00 €"),
        Case("dividendWithShare", "Dividende", "Dividende für Apple Aktie erhalten: 3,21 €"),
        Case("dividendFrom", "Trade Republic", "Dividende von Microsoft erhalten 1,05 €"),
        Case("dividendNoName", "Dividende", "Dividende 0,87 €"),
        Case("ausschuettung", "Ausschüttung", "Ausschüttung 4,10 € gutgeschrieben"),
        Case("interestReceived", "Zinsen", "Du hast 12,34 € Zinsen erhalten"),
        Case("interestEnglish", "Interest", "Interest received €1.23", bank = "Revolut"),
        Case("interestPayment", "Zinszahlung", "Zinszahlung 5,00 €"),
        // Amounts
        Case("noAmount", "Kartenzahlung", "Du hast bei REWE bezahlt"),
        Case("balanceOnly", "Kontostand", "Kontostand: 1.234,56 €", bank = "ING"),
        Case("balanceTitle", "Kontostand 1.234,56 €", "Neue Info", bank = "ING"),
        Case("balanceInSub", "Neuer Umsatz", "Kartenzahlung -3,20 € Bäckerei", subText = "Verfügbarer Betrag 300,00 €", bank = "DKB"),
        Case("balanceIsWord", "N26", "Du hast 15,00 € bezahlt. Dein Kontostand ist jetzt 120,00 €", bank = "N26"),
        Case("foreignFirst", "Kartenzahlung", "Du hast 50,00 USD bei Amazon bezahlt · Gebühr 0,50 €"),
        Case("foreignDollarSign", "Revolut", "Paid $12.99 at Netflix · fee €0.30", bank = "Revolut"),
        Case("foreignAfterEuro", "Kartenzahlung", "Du hast 12,00 € bei Starbucks bezahlt (13,00 USD)"),
        Case("zeroAmount", "Kartenzahlung", "Du hast 0,00 € bei Test bezahlt"),
        Case("euroPrefixDecimalPoint", "Lidl", "Paid €24.99 at Lidl", bank = "Revolut"),
        Case("euroCodeAfter", "Umsatz", "12,50 EUR Lastschrift Telekom", bank = "Commerzbank"),
        Case("euroCodeBeforeSigned", "Kartenzahlung", "Kartenzahlung EUR -8,40 Lidl", bank = "ING"),
        Case("typographicMinus", "Neuer Umsatz", "Neuer Umsatz −12,50 € bei Edeka", bank = "DKB"),
        Case("thousands", "Überweisung", "Überweisung an Vermieter 1.234,56 € gesendet", bank = "N26"),
        Case("plusSpace", "Geldeingang", "+ 5 € sind auf deinem Konto eingegangen", bank = "N26"),
        Case("amountOnlyInTitle", "−12,50 € bei Aldi", "Kartenzahlung", bank = "DKB"),
        Case("multiLineWhitespace", "Kartenzahlung", "Du hast\n 7,50 €\tbei   Bäckerei Korn bezahlt"),
        // Direction signals
        Case("noSignal", "Angebot", "Jetzt 5 € Rabatt sichern", bank = "N26"),
        Case("gotPaid", "Revolut", "You got paid €100", bank = "Revolut"),
        Case("cashWithdrawal", "Bargeldabhebung", "Du hast 100,00 € am Geldautomat abgehoben"),
        Case("atmEnglish", "Revolut", "ATM withdrawal €50.00", bank = "Revolut"),
        Case("withdrewEnglish", "Revolut", "You withdrew €20", bank = "Revolut"),
        Case("refundFrom", "Rückerstattung", "Rückerstattung von Zalando über 49,99 €"),
        Case("refundedEnglish", "Revolut", "Amazon refunded €5.00", bank = "Revolut"),
        Case("refundZurueck", "Kartenzahlung", "12,00 € von H&M zurückerstattet"),
        Case("incomingPlus", "Geldeingang", "+500,00 € sind auf deinem Konto eingegangen", bank = "N26"),
        Case("personSentYou", "Revolut", "Max sent you €20", bank = "Revolut"),
        Case("personPaidYou", "Revolut", "Anna paid you €15.50", bank = "Revolut"),
        Case("personHatDir", "N26", "Max hat dir 20,00 € gesendet", bank = "N26"),
        Case("transferFrom", "Überweisung", "Überweisung von Oma Erna 50,00 €", bank = "Sparkasse"),
        Case("salaryFrom", "N26", "Du hast 2.500,00 € von Arbeitgeber GmbH erhalten", bank = "N26"),
        Case("transferTo", "Überweisung", "Überweisung an Max Mustermann 30,00 €", bank = "ING"),
        Case("sentTo", "N26", "Du hast 25,00 € an Lisa gesendet", bank = "N26"),
        Case("directDebit", "Revolut", "Direct debit €9.99 Spotify", bank = "Revolut"),
        Case("lastschrift", "Lastschrift", "Lastschrift 29,99 € Vodafone", bank = "Sparkasse"),
        Case("youSpent", "Revolut", "You spent €3.40 at Costa", bank = "Revolut"),
        Case("atFor", "Revolut", "Paid at Pret A Manger for €6.20", bank = "Revolut"),
        Case("sparkasseUmsatz", "Sparkasse", "Umsatz auf Girokonto: -24,95 EUR REWE Markt", bank = "Sparkasse"),
        Case("titleIsMerchant", "REWE", "Du hast 12,49 € bezahlt"),
        Case("genericCard", "Kartenzahlung", "Kartenzahlung 12,00 €"),
        Case("genericIncoming", "Geldeingang", "Geldeingang 50,00 €", bank = "N26"),
        Case("belastung", "comdirect", "Belastung Ihrer Karte 45,00 € Shell", bank = "comdirect"),
        // Own transfers (Trade Republic style)
        Case("ownTopUp", "Einzahlung eingegangen", "500,00 € wurden deinem Konto gutgeschrieben"),
        Case("ownTopUpReference", "Trade Republic", "Deine Überweisung von Commerzbank über 200,00 € ist eingegangen", reference = "Commerzbank"),
        Case("ownTopUpNoReference", "Einzahlung", "Einzahlung 150,00 € eingegangen"),
        Case("ownTopUpAufgeladen", "Trade Republic", "Konto aufgeladen: 80,00 € Einzahlung"),
        Case("ownTopUpShortReference", "Trade Republic", "200,00 € von DB erhalten", reference = "DB"),
        Case("ownTopUpDisabled", "Einzahlung eingegangen", "500,00 € wurden deinem Konto gutgeschrieben", bank = "N26"),
        Case("ownPayout", "Auszahlung", "Auszahlung auf dein Referenzkonto 300,00 €", reference = "Girokonto Sparkasse"),
        Case("ownPayoutPlain", "Auszahlung", "Auszahlung 100,00 € ausgeführt"),
        Case("payoutDisabled", "Auszahlung", "Auszahlung 100,00 € ausgeführt", bank = "N26"),
        Case("incomingFromThirdPartyAtBroker", "Trade Republic", "Du hast 40,00 € von Paul erhalten"),
        Case("autoRefundMerchant", "Gutschrift", "Gutschrift von Amazon 12,99 €", bank = "N26"),
        // Date and hash
        Case("lateEveningBerlin", "REWE", "Du hast 5,00 € bezahlt", postTime = MIDNIGHT_BERLIN_MINUS_MINUTE),
        Case("afterMidnightBerlin", "REWE", "Du hast 5,00 € bezahlt", postTime = MIDNIGHT_BERLIN_MINUS_MINUTE + 120_000L),
        Case("otherAccount", "REWE", "Du hast 5,00 € bezahlt", accountId = 8L),
        Case("winterTime", "REWE", "Du hast 5,00 € bezahlt", postTime = WINTER_EVENING)
    )

    @Test
    fun `parse results match the recorded snapshot`() {
        val actual = cases.joinToString("\n") { case ->
            val parsed = BankNotificationParser.parse(
                title = case.title,
                text = case.text,
                subText = case.subText,
                postTimeMillis = case.postTime,
                targetAccountId = case.accountId,
                referenceAccountName = case.reference,
                bankName = case.bank,
                detectOwnTransfers = case.detectOwnTransfers
            )
            "${case.name}: $parsed"
        } + "\n"
        val file = File(SNAPSHOT_PATH)
        if (System.getenv("NOTIFICATION_SNAPSHOT_RECORD") == "1") {
            file.parentFile.mkdirs()
            file.writeText(actual)
            return
        }
        assertEquals(file.readText().replace("\r\n", "\n"), actual)
    }

    private companion object {
        const val SNAPSHOT_PATH = "src/test/resources/bank/notification-parse-characterization.txt"

        /** 2026-05-12 12:00 Berlin (CEST). */
        const val NOON_2026_05_12 = 1_778_580_000_000L

        /** 2026-05-12 23:59 Berlin (CEST) = 21:59 UTC. */
        const val MIDNIGHT_BERLIN_MINUS_MINUTE = 1_778_623_140_000L

        /** 2026-01-15 23:30 Berlin (CET) = 22:30 UTC. */
        const val WINTER_EVENING = 1_768_516_200_000L
    }
}
