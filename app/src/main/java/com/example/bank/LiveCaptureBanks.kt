package com.example.bank

/**
 * A banking app whose push notifications can be booked live (see [BankNotificationParser]).
 *
 * Only the main banking apps are listed. TAN/approval apps (pushTAN, photoTAN, SecureGo …) are deliberately
 * absent – their notifications are confirmations, never bookings. Wallet apps (Google Wallet, Curve) are absent too,
 * because their payments also show up in the funding bank and would be counted twice. For the same reason PayPal is
 * listed with [purposeOnly]: its notifications only complete bookings, see [PayPalNotificationPurposes].
 */
data class LiveCaptureBank(
    val id: String,
    val displayName: String,
    val packageNames: List<String>,
    /** Notifications never create a booking, they only add the purpose to bookings of the chosen account. */
    val purposeOnly: Boolean = false
)

object LiveCaptureBanks {

    const val TRADE_REPUBLIC_ID = "traderepublic"
    const val PAYPAL_ID = "paypal"

    // Package ids checked against Google Play (December 2026).
    val ALL: List<LiveCaptureBank> = listOf(
        LiveCaptureBank(TRADE_REPUBLIC_ID, "Trade Republic", listOf("de.traderepublic.app")),
        LiveCaptureBank("sparkasse", "Sparkasse", listOf("com.starfinanz.smob.android.sfinanzstatus")),
        LiveCaptureBank("vr", "Volksbank / Raiffeisenbank (VR Banking)", listOf("de.fiduciagad.banking.vr")),
        LiveCaptureBank("n26", "N26", listOf("de.number26.android")),
        LiveCaptureBank("revolut", "Revolut", listOf("com.revolut.revolut")),
        LiveCaptureBank("ing", "ING", listOf("de.ingdiba.bankingapp")),
        LiveCaptureBank("dkb", "DKB", listOf("com.dkbcodefactory.banking")),
        LiveCaptureBank("comdirect", "comdirect", listOf("de.comdirect.app")),
        LiveCaptureBank("commerzbank", "Commerzbank", listOf("de.commerzbanking.mobil")),
        LiveCaptureBank("deutschebank", "Deutsche Bank", listOf("com.db.pwcc.dbmobile")),
        LiveCaptureBank("postbank", "Postbank", listOf("de.postbank.banking")),
        LiveCaptureBank("norisbank", "norisbank", listOf("com.db.mm.norisbank")),
        LiveCaptureBank("consorsbank", "Consorsbank", listOf("de.consorsbank")),
        LiveCaptureBank("c24", "C24 Bank", listOf("de.c24.bankapp")),
        LiveCaptureBank("1822direkt", "1822direkt", listOf("de.direkt1822.banking")),
        LiveCaptureBank("sparda", "Sparda-Bank", listOf("de.sparda.banking.app")),
        LiveCaptureBank("psd", "PSD Bank", listOf("de.psd.banking.app")),
        LiveCaptureBank("santander", "Santander", listOf("de.santander.presentation")),
        LiveCaptureBank("targobank", "TARGOBANK", listOf("com.targo_prod.bad")),
        LiveCaptureBank("hanseatic", "Hanseatic Bank", listOf("com.hanseaticbank.banking")),
        LiveCaptureBank("gls", "GLS Bank", listOf("de.gls.banking")),
        LiveCaptureBank("apobank", "apoBank", listOf("de.apobank.nsa.apoBankingPlus")),
        LiveCaptureBank("bunq", "bunq", listOf("com.bunq.android")),
        LiveCaptureBank("wise", "Wise", listOf("com.transferwise.android")),
        LiveCaptureBank("vivid", "Vivid", listOf("vivid.money")),
        LiveCaptureBank("tomorrow", "Tomorrow", listOf("one.tomorrow.app")),
        LiveCaptureBank("kontist", "Kontist", listOf("com.kontist")),
        LiveCaptureBank("qonto", "Qonto", listOf("eu.qonto.qonto")),
        LiveCaptureBank("holvi", "Holvi", listOf("com.holvi.app")),
        LiveCaptureBank("scalable", "Scalable Capital", listOf("capital.scalable.droid")),
        LiveCaptureBank("barclays", "Barclays Kreditkarte", listOf("com.barclaycard.germany")),
        LiveCaptureBank("amex", "American Express", listOf("com.americanexpress.android.acctsvcs.de")),
        LiveCaptureBank("advanzia", "Advanzia (Gebührenfrei Mastercard)", listOf("com.advanzia.mobile")),
        LiveCaptureBank(PAYPAL_ID, "PayPal", listOf("com.paypal.android.p2pmobile"), purposeOnly = true)
    )

    private val byPackage: Map<String, LiveCaptureBank> =
        ALL.flatMap { bank -> bank.packageNames.map { it.lowercase() to bank } }.toMap()

    private val byId: Map<String, LiveCaptureBank> = ALL.associateBy { it.id }

    val TRADE_REPUBLIC: LiveCaptureBank = byId.getValue(TRADE_REPUBLIC_ID)

    fun forPackage(packageName: String?): LiveCaptureBank? =
        packageName?.trim()?.lowercase()?.let { byPackage[it] }

    fun byId(id: String?): LiveCaptureBank? = id?.let { byId[it] }

    /**
     * Lower-case bank names; a notification titled just "N26" or "Sparkasse" carries no merchant. PayPal is one:
     * a bank's card payment to "PayPal" has to keep that name.
     */
    val lowerCaseNames: Set<String> = ALL.filterNot { it.purposeOnly }.flatMap { bank ->
        listOf(bank.displayName.lowercase()) + bank.displayName.split(" / ", " (").map { it.trim(' ', ')').lowercase() }
    }.filter { it.length >= 2 }.toSet()
}
