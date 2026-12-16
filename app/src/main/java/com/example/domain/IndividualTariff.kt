package com.example.domain

import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Result of the tariff check for one contract, as delivered by the AI. */
data class TariffFinding(
    val fixedItemTitle: String,
    val hasCheaperOption: Boolean,
    val estimatedMonthlySavingsCents: Long,
    val recommendation: String,
    /** true if the individual data of the contract was compared, false for a general market price. */
    val isIndividualComparison: Boolean = false,
    /** What the user loses by switching (special no-claims class, loyalty discount …). */
    val lostBenefits: String = "",
    /** Price after switching, WITHOUT the lost benefits. 0 = unknown. */
    val newTariffMonthlyCents: Long = 0L,
    /** Pages the price was found on by the online search, empty = estimated by the AI. */
    val priceSources: List<String> = emptyList()
)

/** Current offers for one contract, found with the Google search. */
data class ContractOffers(val text: String, val sources: List<String>)

/** A question about one contract; the answer is stored with the contract. */
data class ContractQuestion(val key: String, val question: String, val placeholder: String)

data class AcceptedTariff(val item: FixedItemEntity, val monthlySavingsCents: Long, val summary: String)

/**
 * Judges a tariff by the individual conditions of the user instead of the general market price: a car insurance with a
 * special no-claims class granted by the insurer (young driver, second car …) can't be compared with a price calculator,
 * because a new insurer only takes over the claim-free years that were really driven.
 */
object IndividualTariff {

    enum class Kind(
        val isInsurance: Boolean,
        /** The price depends so much on the person that a comparison without individual data is worthless. */
        val needsDetails: Boolean,
        val pitfalls: String
    ) {
        CAR(
            true, true,
            "Sondereinstufungen (Young-Driver-, Führerschein-, Eltern-, Partner- oder Zweitwagenregelung) gewährt nur der " +
                "jetzige Versicherer. Ein neuer übernimmt nur die tatsächlich erfahrenen schadenfreien Jahre (Anfänger: SF 0 " +
                "oder SF 1/2). Auch Rabattschutz und Bündelrabatte entfallen. Vergleiche immer mit der SF-Klasse NACH dem Wechsel."
        ),
        HEALTH(
            true, true,
            "Wechsel mit Gesundheitsprüfung, Alter beim Eintritt, Altersrückstellungen und Familien-/Studententarif beachten."
        ),
        LIFE(
            true, true,
            "Neuer Vertrag bedeutet neue Gesundheitsprüfung, höheres Eintrittsalter und Abschlusskosten. Ein Wechsel lohnt sich fast nie."
        ),
        HOME(
            true, false,
            "Bündelrabatt, beitragsfreie Mitversicherung bei den Eltern (Ausbildung/Studium) und Leistungsumfang beachten."
        ),
        OTHER_INSURANCE(true, false, "Leistungsumfang, Schadenverlauf, Treue- und Bündelrabatte beachten."),
        PHONE_INTERNET(
            false, false,
            "Nur Tarife mit gleichem Datenvolumen und Netz vergleichen. Bestandskunden-Rabatt, Kombi-Vorteil, Restlaufzeit, " +
                "Anschlusspreis und den Preis nach dem Aktionszeitraum einrechnen."
        ),
        ENERGY(
            false, true,
            "Verbrauch, Postleitzahl, Preisgarantie und Restlaufzeit zählen; Neukundenbonus nur einmalig rechnen."
        ),
        SUBSCRIPTION(
            false, false,
            "Familien-, Studenten- oder geteilter Anteil ist bereits ein Sonderpreis; ein Einzelabo ist meist teurer."
        ),
        /** Taxes, fees, repairs: nobody can switch the provider. */
        NOT_COMPARABLE(false, false, ""),
        OTHER(false, false, "Persönliche Rabatte, Restlaufzeit und Wechselkosten einrechnen.")
    }

    /** Below this the saving isn't worth the risk of losing individual benefits. */
    private const val MIN_SAVING_PERCENT_WITH_BENEFITS = 15L
    private const val CONFIRMATION_VALID_MILLIS = 365L * 24 * 60 * 60 * 1000
    private const val CONTRACT_KEY_PREFIX = "contract:"

    /** Every search costs time and quota: only the most expensive contracts are looked up. */
    private const val MAX_OFFER_SEARCHES = 8
    const val ESTIMATED_PRICE_NOTE = "Preis geschätzt, ohne aktuelle Online-Suche."

    private fun words(pattern: String) = Regex("(?<![\\p{L}\\p{N}])($pattern)", RegexOption.IGNORE_CASE)

    private val kindPatterns = listOf(
        Kind.CAR to words("kfz-?(versicherung|haftpflicht)|kraftfahr|autoversicherung|auto-versicherung|teilkasko|vollkasko|moped-?versicherung|motorrad-?versicherung"),
        Kind.NOT_COMPARABLE to words("\\p{L}*steuer|semesterbeitrag|studiengeb|rundfunk|gez|\\p{L}*inspektion|tüv|hauptuntersuchung|unterhalt|miete|taschengeld"),
        Kind.HEALTH to words("krankenversicherung|krankenkasse|pkv|pflegeversicherung|zahnzusatz"),
        Kind.LIFE to words("berufsunf|lebensversicherung|rentenversicherung|riester|rürup|sterbegeld"),
        Kind.HOME to words("privathaftpflicht|haftpflicht|hausrat|wohngebäude|rechtsschutz|tierhalter|unfallversicherung"),
        Kind.OTHER_INSURANCE to words("\\p{L}*versicherung"),
        Kind.PHONE_INTERNET to words("handy|mobilfunk|internet|dsl|glasfaser|festnetz|sim|prepaid|\\d+ ?gb"),
        Kind.ENERGY to words("strom|gas(?!t)|fernwärme|energie"),
        Kind.SUBSCRIPTION to words("youtube|netflix|spotify|disney|prime|abo|premium|fitness|mitgliedschaft|streaming")
    )

    /** Benefits that end with the contract. */
    private val benefitRegex = Regex(
        "young ?-?driver|junge fahrer|sondereinstufung|sonder-?einstufung|höherstufung|hochstufung|führerschein-?regel|" +
            "zweitwagen|zweitfahrzeug|eltern-?regel|partner-?regel|rabattschutz|rabatt-?retter|treue|bündel|bestandskund|" +
            "familientarif|studententarif|geteilt|altersrückstellung|entfällt|verlier|wegfallen|wegfällt",
        RegexOption.IGNORE_CASE
    )
    private val deniedLineRegex = Regex(":\\s*(keine?[nrs]?|nein|nichts?|ohne|-)(?!\\p{L})", RegexOption.IGNORE_CASE)
    private val negatedRegex = Regex(
        "\\b(keine?n?|nein|ohne|nicht vorhanden|nie)\\b[^,;.\\n]*", RegexOption.IGNORE_CASE
    )

    fun kindOf(item: FixedItemEntity): Kind {
        val text = "${item.title} ${item.providerName}"
        return kindPatterns.firstOrNull { it.second.containsMatchIn(text) }?.first ?: Kind.OTHER
    }

    fun isCheckable(item: FixedItemEntity, yearMonth: String): Boolean =
        item.type == FixedItemType.EXPENSE && FixedItemCalculations.isFixedItemActiveInMonth(item, yearMonth) &&
            kindOf(item) != Kind.NOT_COMPARABLE

    /** The user's own "cheapest tariff for me" counts for a year, then prices are worth another look. */
    fun isConfirmedBest(item: FixedItemEntity, now: Long = System.currentTimeMillis()): Boolean =
        item.bestTariffConfirmedAt > 0L && now - item.bestTariffConfirmedAt < CONFIRMATION_VALID_MILLIS

    /** Whether the stored conditions contain something a new provider wouldn't grant. */
    fun hasNonTransferableBenefits(item: FixedItemEntity): Boolean =
        "${item.tariffDetails}\n${item.switchDisadvantages}".lines()
            .filterNot { deniedLineRegex.containsMatchIn(it) }
            .any { benefitRegex.containsMatchIn(answerPart(it).replace(negatedRegex, "")) }

    /**
     * The answer of a stored "Label: answer" line ([withAnswer]). Some question labels contain benefit words themselves
     * ("Sondereinstufung …", "… verlieren"), so only the answer may count; other lines stay whole ("Treue: ja").
     */
    private fun answerPart(line: String): String =
        questionLabels.firstOrNull { line.startsWith("$it:", ignoreCase = true) }?.let { line.substring(it.length + 1) } ?: line

    /** What is known about the tariff, as one line for the AI prompt. */
    fun describe(item: FixedItemEntity, now: Long = System.currentTimeMillis()): String = buildString {
        fun oneLine(text: String) = text.trim().replace(Regex("\\s*\\n\\s*"), "; ")
        append("Individuelle Tarifdaten: ${oneLine(item.tariffDetails).ifBlank { "unbekannt" }}")
        if (item.switchDisadvantages.isNotBlank()) append(" | Entfällt bei Wechsel: ${oneLine(item.switchDisadvantages)}")
        if (item.contractExtract.isNotBlank()) append(" | Auszug aus dem Vertrag: ${oneLine(item.contractExtract)}")
        if (isConfirmedBest(item, now)) append(" | Vom Nutzer als günstigster individueller Tarif bestätigt: KEINEN Wechsel empfehlen")
    }

    // --- Questions ---

    private val carQuestions = listOf(
        Triple("sf", "SF-Klasse und Beitragssatz", "z. B. SF 4 / 55 %"),
        Triple("sonder", "Sondereinstufung oder Rabatt nur bei diesem Versicherer", "z. B. Young-Driver, Zweitwagen, Rabattschutz – oder keine"),
        Triple("jahre", "Selbst erfahrene schadenfreie Jahre", "z. B. 3"),
        Triple("fahrer", "Fahrerkreis und jüngster Fahrer", "z. B. nur ich, Jahrgang 1990")
    )
    private val energyQuestions = listOf(
        Triple("verbrauch", "Jahresverbrauch und Postleitzahl", "z. B. 2.500 kWh, 10115"),
        Triple("garantie", "Preisgarantie oder Vertragsende", "z. B. bis 08.2027")
    )
    private val personalQuestions = listOf(
        Triple("leistung", "Wichtigste Leistungen und persönliche Konditionen", "z. B. Eintritt 2018, Rente 1.000 €"),
        Triple("wechsel", "Was würdest du bei einem Wechsel verlieren?", "z. B. Altersrückstellungen – oder nichts")
    )

    /** Question labels as [withAnswer] stores them (without question mark). */
    val questionLabels: List<String> = (carQuestions + energyQuestions + personalQuestions).map { it.second.trimEnd('?') }

    /** Data that must be known before a comparison makes sense. Answered ones are part of the stored details. */
    fun openQuestions(item: FixedItemEntity, now: Long = System.currentTimeMillis()): List<ContractQuestion> {
        if (isConfirmedBest(item, now)) return emptyList()
        val templates = when (kindOf(item)) {
            Kind.CAR -> carQuestions
            Kind.ENERGY -> energyQuestions
            Kind.HEALTH, Kind.LIFE -> personalQuestions
            else -> emptyList()
        }
        // Details from an uploaded contract count as answered as well
        val known = item.tariffDetails
        return templates
            .filter { (key, label, _) ->
                // Answers are stored without the question mark ([withAnswer])
                !known.contains(label.trimEnd('?'), ignoreCase = true) &&!(key == "sf" && Regex("\\bSF\\b").containsMatchIn(known)) &&
                    !(key == "sonder" && (item.switchDisadvantages.isNotBlank() || benefitRegex.containsMatchIn(known)))
            }
            .map { (key, label, placeholder) -> ContractQuestion(contractKey(item.id, key), "${item.title}: $label", placeholder) }
    }

    fun contractKey(itemId: Long, key: String): String = "$CONTRACT_KEY_PREFIX$itemId:$key"

    /** Id of the contract a question belongs to, null for questions about the life situation. */
    fun contractIdOf(questionKey: String): Long? =
        questionKey.takeIf { it.startsWith(CONTRACT_KEY_PREFIX) }?.removePrefix(CONTRACT_KEY_PREFIX)?.substringBefore(":")?.toLongOrNull()

    /** Stores an answer as "Label: answer" line, replacing an earlier answer to the same question. */
    fun withAnswer(item: FixedItemEntity, question: String, answer: String): FixedItemEntity {
        val label = question.removePrefix("${item.title}: ").trim().trimEnd('?')
        val lines = item.tariffDetails.lines().filter { it.isNotBlank() && !it.startsWith("$label:") }
        return item.copy(tariffDetails = (lines + "$label: ${answer.trim()}").joinToString("\n"))
    }

    /**
     * Details read from a contract document together with what is already stored: the document replaces lines with the
     * same label, everything else (e.g. answers of the user) stays.
     */
    fun mergeDetails(stored: String, fromDocument: String): String {
        fun label(line: String) = line.substringBefore(':', "").trim().removePrefix("- ").lowercase()
        val new = fromDocument.lines().map { it.trim() }.filter { it.isNotBlank() }
        val newLabels = new.map(::label).filter { it.isNotBlank() }.toSet()
        val kept = stored.lines().map { it.trim() }.filter { it.isNotBlank() && it !in new && label(it) !in newLabels }
        return (new + kept).joinToString("\n")
    }

    // --- Online search for current offers ---

    /** Contracts for which looking up current offers makes sense, the most expensive ones first. */
    fun contractsToSearch(
        items: List<FixedItemEntity>,
        yearMonth: String,
        now: Long = System.currentTimeMillis()
    ): List<FixedItemEntity> = items
        .filter {
            it.isContract && isCheckable(it, yearMonth) && !isConfirmedBest(it, now) &&
                // Without the individual data a found price would be rejected anyway ([rejectionReason])
                !(kindOf(it).needsDetails && it.tariffDetails.isBlank())
        }
        .sortedByDescending { it.monthlyEquivalentCents() }
        .take(MAX_OFFER_SEARCHES)

    /** Sources of the offer the AI compared with, empty if that offer isn't among the [offers] really found. */
    fun sourcesOf(offerName: String, offers: ContractOffers?): List<String> {
        val provider = offerName.trim().split(Regex("[\\s,|–-]+")).firstOrNull { it.isNotBlank() } ?: return emptyList()
        return offers?.sources.orEmpty().takeIf { offers?.text?.contains(provider, ignoreCase = true) == true }.orEmpty()
    }

    private fun priceNote(finding: TariffFinding, now: Long): String =
        if (finding.priceSources.isEmpty()) {
            ESTIMATED_PRICE_NOTE
        } else {
            "Preis aus Google-Suche (${finding.priceSources.joinToString(", ")}), " +
                "Stand ${SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY).format(Date(now))}."
        }

    // --- Evaluation ---

    /**
     * Findings worth showing: real switching options that are still cheaper with the individual data and without the
     * benefits of the current contract.
     */
    fun acceptedFindings(
        findings: List<TariffFinding>,
        items: List<FixedItemEntity>,
        now: Long = System.currentTimeMillis()
    ): List<AcceptedTariff> = findings.mapNotNull { finding ->
        val item = itemFor(finding, items) ?: return@mapNotNull null
        if (rejectionReason(finding, item, now) != null) return@mapNotNull null
        val summary = buildString {
            append(finding.recommendation.trim())
            if (finding.lostBenefits.isNotBlank()) append(" Entfällt beim Wechsel (bereits eingerechnet): ${finding.lostBenefits.trim()}.")
            append(" ${priceNote(finding, now)}")
        }
        AcceptedTariff(item, savingsCents(finding, item), summary)
    }

    /** Short explanations for contracts the user should keep although there is a cheaper general price. */
    fun keepNotes(
        findings: List<TariffFinding>,
        items: List<FixedItemEntity>,
        now: Long = System.currentTimeMillis()
    ): List<String> = findings.mapNotNull { finding ->
        val item = itemFor(finding, items) ?: return@mapNotNull null
        if (!finding.hasCheaperOption) return@mapNotNull null
        rejectionReason(finding, item, now)?.let { "${item.title}: $it" }
    }

    /** null = the finding is valid for this user. */
    fun rejectionReason(finding: TariffFinding, item: FixedItemEntity, now: Long = System.currentTimeMillis()): String? {
        val kind = kindOf(item)
        val keeps = item.switchDisadvantages.trim().ifBlank { finding.lostBenefits.trim() }
        return when {
            !finding.hasCheaperOption || savingsCents(finding, item) <= 0L -> "Kein günstigerer Tarif gefunden."
            kind == Kind.NOT_COMPARABLE -> "Kein Anbieterwechsel möglich."
            isConfirmedBest(item, now) -> "Behalten – dein individueller Tarif ist günstiger.${if (keeps.isBlank()) "" else " $keeps"}"
            kind.needsDetails && item.tariffDetails.isBlank() ->
                "Ohne deine individuellen Tarifdaten ist kein ehrlicher Vergleich möglich. Beantworte die Rückfragen oder lade die Police hoch."
            !finding.isIndividualComparison -> "Nur allgemeiner Marktpreis gefunden, kein Vergleich mit deinem Tarif."
            hasNonTransferableBenefits(item) && !isClearlyCheaper(finding, item) ->
                "Behalten – beim Wechsel entfallen Vorteile${if (keeps.isBlank()) "." else ": ${keeps.trimEnd('.')}."}"
            else -> null
        }
    }

    /** With a known new price the saving is calculated, not guessed. */
    private fun savingsCents(finding: TariffFinding, item: FixedItemEntity): Long =
        if (finding.newTariffMonthlyCents > 0L) {
            minOf(
                item.monthlyEquivalentCents() - finding.newTariffMonthlyCents,
                finding.estimatedMonthlySavingsCents.takeIf { it > 0L } ?: Long.MAX_VALUE
            )
        } else {
            finding.estimatedMonthlySavingsCents.coerceAtMost(item.monthlyEquivalentCents())
        }

    private fun isClearlyCheaper(finding: TariffFinding, item: FixedItemEntity): Boolean =
        finding.newTariffMonthlyCents > 0L && finding.lostBenefits.isNotBlank() &&
            savingsCents(finding, item) * 100 >= item.monthlyEquivalentCents() * MIN_SAVING_PERCENT_WITH_BENEFITS

    private fun itemFor(finding: TariffFinding, items: List<FixedItemEntity>): FixedItemEntity? =
        itemByTitle(finding.fixedItemTitle, items)

    /** The contract the AI means with [rawTitle], null if that isn't clear. */
    fun itemByTitle(rawTitle: String, items: List<FixedItemEntity>): FixedItemEntity? {
        val title = rawTitle.trim()
        if (title.isBlank()) return null
        val expenses = items.filter { it.type == FixedItemType.EXPENSE }
        return expenses.firstOrNull { it.title.equals(title, ignoreCase = true) }
            ?: expenses.filter { it.title.contains(title, ignoreCase = true) || title.contains(it.title, ignoreCase = true) }.singleOrNull()
    }
}
