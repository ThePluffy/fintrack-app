import Foundation

/// Result of the tariff check for one contract, as delivered by the AI.
struct TariffFinding: Equatable, Copyable2 {
    var fixedItemTitle: String
    var hasCheaperOption: Bool
    var estimatedMonthlySavingsCents: Int
    var recommendation: String
    /// True if the individual data of the contract was compared, false for a general market price.
    var isIndividualComparison = false
    var lostBenefits = ""
    /// Price after switching, WITHOUT the lost benefits. 0 = unknown.
    var newTariffMonthlyCents = 0
}

struct ContractQuestion: Equatable {
    var key: String
    var question: String
    var placeholder: String
}

struct AcceptedTariff: Equatable {
    var item: FixedItemEntity
    var monthlySavingsCents: Int
    var summary: String
}

/// Judges a tariff by the individual conditions of the user instead of the general market price.
enum IndividualTariff {
    enum Kind {
        case car, health, life, home, otherInsurance, phoneInternet, energy, subscription, notComparable, other

        var isInsurance: Bool { [.car, .health, .life, .home, .otherInsurance].contains(self) }
        /// The price depends so much on the person that a comparison without individual data is worthless.
        var needsDetails: Bool { [.car, .health, .life, .energy].contains(self) }
        var pitfalls: String {
            switch self {
            case .car:
                "Sondereinstufungen (Young-Driver-, Führerschein-, Eltern-, Partner- oder Zweitwagenregelung) gewährt nur der jetzige Versicherer. Ein neuer übernimmt nur die tatsächlich erfahrenen schadenfreien Jahre (Anfänger: SF 0 oder SF 1/2). Auch Rabattschutz und Bündelrabatte entfallen. Vergleiche immer mit der SF-Klasse NACH dem Wechsel."
            case .health: "Wechsel mit Gesundheitsprüfung, Alter beim Eintritt, Altersrückstellungen und Familien-/Studententarif beachten."
            case .life: "Neuer Vertrag bedeutet neue Gesundheitsprüfung, höheres Eintrittsalter und Abschlusskosten. Ein Wechsel lohnt sich fast nie."
            case .home: "Bündelrabatt, beitragsfreie Mitversicherung bei den Eltern (Ausbildung/Studium) und Leistungsumfang beachten."
            case .otherInsurance: "Leistungsumfang, Schadenverlauf, Treue- und Bündelrabatte beachten."
            case .phoneInternet:
                "Nur Tarife mit gleichem Datenvolumen und Netz vergleichen. Bestandskunden-Rabatt, Kombi-Vorteil, Restlaufzeit, Anschlusspreis und den Preis nach dem Aktionszeitraum einrechnen."
            case .energy: "Verbrauch, Postleitzahl, Preisgarantie und Restlaufzeit zählen; Neukundenbonus nur einmalig rechnen."
            case .subscription: "Familien-, Studenten- oder geteilter Anteil ist bereits ein Sonderpreis; ein Einzelabo ist meist teurer."
            case .notComparable: ""
            case .other: "Persönliche Rabatte, Restlaufzeit und Wechselkosten einrechnen."
            }
        }
    }

    private static let MIN_SAVING_PERCENT_WITH_BENEFITS = 15
    private static let CONFIRMATION_VALID_MILLIS = 365 * 24 * 60 * 60 * 1000
    private static let CONTRACT_KEY_PREFIX = "contract:"

    private static func words(_ p: String) -> KRegex { KRegex("(?<![\\p{L}\\p{N}])(\(p))", ignoreCase: true) }
    private static let kindPatterns: [(Kind, KRegex)] = [
        (.car, words("kfz-?(versicherung|haftpflicht)|kraftfahr|autoversicherung|auto-versicherung|teilkasko|vollkasko|moped-?versicherung|motorrad-?versicherung")),
        (.notComparable, words("\\p{L}*steuer|semesterbeitrag|studiengeb|rundfunk|gez|\\p{L}*inspektion|tüv|hauptuntersuchung|unterhalt|miete|taschengeld")),
        (.health, words("krankenversicherung|krankenkasse|pkv|pflegeversicherung|zahnzusatz")),
        (.life, words("berufsunf|lebensversicherung|rentenversicherung|riester|rürup|sterbegeld")),
        (.home, words("privathaftpflicht|haftpflicht|hausrat|wohngebäude|rechtsschutz|tierhalter|unfallversicherung")),
        (.otherInsurance, words("\\p{L}*versicherung")),
        (.phoneInternet, words("handy|mobilfunk|internet|dsl|glasfaser|festnetz|sim|prepaid|\\d+ ?gb")),
        (.energy, words("strom|gas(?!t)|fernwärme|energie")),
        (.subscription, words("youtube|netflix|spotify|disney|prime|abo|premium|fitness|mitgliedschaft|streaming")),
    ]

    /// Benefits that end with the contract.
    private static let benefitRegex = KRegex(
        "young ?-?driver|junge fahrer|sondereinstufung|sonder-?einstufung|höherstufung|hochstufung|führerschein-?regel|"
            + "zweitwagen|zweitfahrzeug|eltern-?regel|partner-?regel|rabattschutz|rabatt-?retter|treue|bündel|bestandskund|"
            + "familientarif|studententarif|geteilt|altersrückstellung|entfällt|verlier|wegfallen|wegfällt", ignoreCase: true)
    private static let deniedLineRegex = KRegex(":\\s*(keine?[nrs]?|nein|nichts?|ohne|-)(?!\\p{L})", ignoreCase: true)
    private static let negatedRegex = KRegex("\\b(keine?n?|nein|ohne|nicht vorhanden|nie)\\b[^,;.\\n]*", ignoreCase: true)

    static func kindOf(_ item: FixedItemEntity) -> Kind {
        let text = "\(item.title) \(item.providerName)"
        return kindPatterns.first { $0.1.containsMatch(text) }?.0 ?? .other
    }
    static func isCheckable(_ item: FixedItemEntity, _ yearMonth: String) -> Bool {
        item.type == FixedItemType.EXPENSE && FixedItemCalculations.isFixedItemActiveInMonth(item, yearMonth) && kindOf(item) != .notComparable
    }
    /// The user's own "cheapest tariff for me" counts for a year.
    static func isConfirmedBest(_ item: FixedItemEntity, now: Int = nowMillis()) -> Bool {
        item.bestTariffConfirmedAt > 0 && now - item.bestTariffConfirmedAt < CONFIRMATION_VALID_MILLIS
    }
    static func hasNonTransferableBenefits(_ item: FixedItemEntity) -> Bool {
        "\(item.tariffDetails)\n\(item.switchDisadvantages)".kLines()
            .filter { !deniedLineRegex.containsMatch($0) }
            .contains { benefitRegex.containsMatch(negatedRegex.replace(answerPart($0), "")) }
    }
    /// Only the answer of a stored "Label: answer" line counts; some labels contain benefit words themselves.
    private static func answerPart(_ line: String) -> String {
        questionLabels.first { line.lowercased().hasPrefix("\($0):".lowercased()) }.map { String(line.dropFirst($0.count + 1)) } ?? line
    }

    private static let newlineRun = KRegex("\\s*\\n\\s*")
    /// What is known about the tariff, as one line for the AI prompt.
    static func describe(_ item: FixedItemEntity, now: Int = nowMillis()) -> String {
        func oneLine(_ t: String) -> String { newlineRun.replace(t.trimmed, "; ") }
        var s = "Individuelle Tarifdaten: \(oneLine(item.tariffDetails).ifBlank("unbekannt"))"
        if item.switchDisadvantages.isNotBlank { s += " | Entfällt bei Wechsel: \(oneLine(item.switchDisadvantages))" }
        if isConfirmedBest(item, now: now) { s += " | Vom Nutzer als günstigster individueller Tarif bestätigt: KEINEN Wechsel empfehlen" }
        return s
    }

    // MARK: Questions

    private typealias Template = (key: String, label: String, placeholder: String)
    private static let carQuestions: [Template] = [
        ("sf", "SF-Klasse und Beitragssatz", "z. B. SF 4 / 55 %"),
        ("sonder", "Sondereinstufung oder Rabatt nur bei diesem Versicherer", "z. B. Young-Driver, Zweitwagen, Rabattschutz – oder keine"),
        ("jahre", "Selbst erfahrene schadenfreie Jahre", "z. B. 3"),
        ("fahrer", "Fahrerkreis und jüngster Fahrer", "z. B. nur ich, Jahrgang 1990"),
    ]
    private static let energyQuestions: [Template] = [
        ("verbrauch", "Jahresverbrauch und Postleitzahl", "z. B. 2.500 kWh, 10115"),
        ("garantie", "Preisgarantie oder Vertragsende", "z. B. bis 08.2027"),
    ]
    private static let personalQuestions: [Template] = [
        ("leistung", "Wichtigste Leistungen und persönliche Konditionen", "z. B. Eintritt 2018, Rente 1.000 €"),
        ("wechsel", "Was würdest du bei einem Wechsel verlieren?", "z. B. Altersrückstellungen – oder nichts"),
    ]
    private static func noQuestionMark(_ s: String) -> String { s.hasSuffix("?") ? noQuestionMark(String(s.dropLast())) : s }
    private static let questionLabels = (carQuestions + energyQuestions + personalQuestions).map { noQuestionMark($0.label) }
    private static let sfRegex = KRegex("\\bSF\\b")

    /// Data that must be known before a comparison makes sense.
    static func openQuestions(_ item: FixedItemEntity, now: Int = nowMillis()) -> [ContractQuestion] {
        if isConfirmedBest(item, now: now) { return [] }
        let templates: [Template]
        switch kindOf(item) {
        case .car: templates = carQuestions
        case .energy: templates = energyQuestions
        case .health, .life: templates = personalQuestions
        default: templates = []
        }
        let known = item.tariffDetails
        return templates.filter { t in
            !known.containsIgnoreCase(noQuestionMark(t.label)) && !(t.key == "sf" && sfRegex.containsMatch(known))
                && !(t.key == "sonder" && (item.switchDisadvantages.isNotBlank || benefitRegex.containsMatch(known)))
        }.map { ContractQuestion(key: contractKey(item.id, $0.key), question: "\(item.title): \($0.label)", placeholder: $0.placeholder) }
    }
    static func contractKey(_ itemId: Int, _ key: String) -> String { "\(CONTRACT_KEY_PREFIX)\(itemId):\(key)" }
    /// Nil for questions about the life situation.
    static func contractIdOf(_ questionKey: String) -> Int? {
        questionKey.hasPrefix(CONTRACT_KEY_PREFIX)
            ? String(questionKey.dropFirst(CONTRACT_KEY_PREFIX.count)).substringBefore(":").toIntOrNull() : nil
    }
    /// Stores an answer as "Label: answer" line, replacing an earlier answer to the same question.
    static func withAnswer(_ item: FixedItemEntity, question: String, answer: String) -> FixedItemEntity {
        let prefix = "\(item.title): "
        let label = noQuestionMark((question.hasPrefix(prefix) ? String(question.dropFirst(prefix.count)) : question).trimmed)
        let lines = item.tariffDetails.kLines().filter { $0.isNotBlank && !$0.hasPrefix("\(label):") }
        return item.copy { $0.tariffDetails = (lines + ["\(label): \(answer.trimmed)"]).joined(separator: "\n") }
    }

    // MARK: Evaluation

    /// Switching options that are still cheaper with the individual data and without the benefits of the contract.
    static func acceptedFindings(_ findings: [TariffFinding], _ items: [FixedItemEntity], now: Int = nowMillis()) -> [AcceptedTariff] {
        findings.compactMap { f in
            guard let item = itemFor(f, items), rejectionReason(f, item, now: now) == nil else { return nil }
            var summary = f.recommendation.trimmed
            if f.lostBenefits.isNotBlank { summary += " Entfällt beim Wechsel (bereits eingerechnet): \(f.lostBenefits.trimmed)." }
            return AcceptedTariff(item: item, monthlySavingsCents: savingsCents(f, item), summary: summary)
        }
    }
    static func keepNotes(_ findings: [TariffFinding], _ items: [FixedItemEntity], now: Int = nowMillis()) -> [String] {
        findings.compactMap { f in
            guard let item = itemFor(f, items), f.hasCheaperOption else { return nil }
            return rejectionReason(f, item, now: now).map { "\(item.title): \($0)" }
        }
    }
    /// Nil = the finding is valid for this user.
    static func rejectionReason(_ f: TariffFinding, _ item: FixedItemEntity, now: Int = nowMillis()) -> String? {
        let kind = kindOf(item)
        let keeps = item.switchDisadvantages.trimmed.ifBlank(f.lostBenefits.trimmed)
        if !f.hasCheaperOption || savingsCents(f, item) <= 0 { return "Kein günstigerer Tarif gefunden." }
        if kind == .notComparable { return "Kein Anbieterwechsel möglich." }
        if isConfirmedBest(item, now: now) { return "Behalten – dein individueller Tarif ist günstiger." + (keeps.isEmpty ? "" : " \(keeps)") }
        if kind.needsDetails && item.tariffDetails.isBlank {
            return "Ohne deine individuellen Tarifdaten ist kein ehrlicher Vergleich möglich. Beantworte die Rückfragen oder lade die Police hoch."
        }
        if !f.isIndividualComparison { return "Nur allgemeiner Marktpreis gefunden, kein Vergleich mit deinem Tarif." }
        if hasNonTransferableBenefits(item) && !isClearlyCheaper(f, item) {
            var k = keeps
            while k.hasSuffix(".") { k.removeLast() }
            return "Behalten – beim Wechsel entfallen Vorteile" + (keeps.isEmpty ? "." : ": \(k).")
        }
        return nil
    }
    /// With a known new price the saving is calculated, not guessed.
    private static func savingsCents(_ f: TariffFinding, _ item: FixedItemEntity) -> Int {
        let monthly = item.monthlyEquivalentCents(), estimate = f.estimatedMonthlySavingsCents
        return f.newTariffMonthlyCents > 0 ? min(monthly - f.newTariffMonthlyCents, estimate > 0 ? estimate : Int.max) : estimate.atMost(monthly)
    }
    private static func isClearlyCheaper(_ f: TariffFinding, _ item: FixedItemEntity) -> Bool {
        f.newTariffMonthlyCents > 0 && f.lostBenefits.isNotBlank
            && savingsCents(f, item) * 100 >= item.monthlyEquivalentCents() * MIN_SAVING_PERCENT_WITH_BENEFITS
    }
    private static func itemFor(_ f: TariffFinding, _ items: [FixedItemEntity]) -> FixedItemEntity? {
        let title = f.fixedItemTitle.trimmed
        if title.isEmpty { return nil }
        let expenses = items.filter { $0.type == FixedItemType.EXPENSE }
        if let exact = expenses.first(where: { $0.title.equalsIgnoreCase(title) }) { return exact }
        let similar = expenses.filter { $0.title.containsIgnoreCase(title) || title.containsIgnoreCase($0.title) }
        return similar.count == 1 ? similar[0] : nil
    }
}
