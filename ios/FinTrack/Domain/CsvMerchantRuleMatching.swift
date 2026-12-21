import Foundation

/// Learned merchant rules: whole-word pattern matching, compiled rules in priority order and the rule display name.
enum CsvMerchantRuleMatching {
    typealias CompiledRule = (rule: MerchantRuleEntity, regex: KRegex)

    private static let technicalPurposeTokensRegex = KRegex(
        "(?i)(?<![\\p{L}\\p{N}])(card[\\s_]+(transaction|payment|purchase|refund|payout)|transfer[\\s_]+(instant[\\s_]+)?(inbound|outbound)|"
            + "sepa[\\s_]+(instant[\\s_]+)?(inbound|outbound)|interest[\\s_]+(payout|payment|credit)|"
            + "instant[\\s_]+transfer|incoming[\\s_]+transfer|outgoing[\\s_]+transfer|bank[\\s_]+transfer|wallet[\\s_]+top[\\s_]+up|"
            + "kartentransaktion|kartenzahlung|transaction)(?![\\p{L}\\p{N}])")

    private static func wholeWord(_ p: String) -> KRegex {
        KRegex("(?<![\\p{L}\\p{N}])\(KRegex.escape(p))(?![\\p{L}\\p{N}])", ignoreCase: true)
    }
    static func containsWholeWordPattern(_ text: String, _ pattern: String) -> Bool {
        let p = pattern.trimmed
        if p.kLength < 2 || text.isBlank || !text.containsIgnoreCase(p) && !text.uppercased().has(p.uppercased()) { return false }
        return wholeWord(p).containsMatch(text)
    }
    /// Shorter patterns are never applied, so the rule dialog must not save them.
    static func isValidRulePattern(_ pattern: String) -> Bool { pattern.trimmed.kLength >= 2 }

    /// Editing keeps a display name that differs from the pattern as long as it still belongs to the pattern.
    static func ruleDisplayNameOnSave(_ existing: MerchantRuleEntity?, _ pattern: String) -> String {
        let p = pattern.trimmed
        guard let existing, existing.displayNameOverride.isNotBlank else { return p }
        let previous = existing.displayNameOverride.trimmed
        if previous == existing.pattern.trimmed { return p }
        let related = p.equalsIgnoreCase(existing.pattern.trimmed) || previous.containsIgnoreCase(p) || p.containsIgnoreCase(previous)
        return related ? previous : p
    }

    /// Rules with precompiled whole-word regexes, the most specific (longest) pattern first.
    static func compileMerchantRules(_ rules: [MerchantRuleEntity]) -> [CompiledRule] {
        rules.filter { isValidRulePattern($0.pattern) }.sortedByKeyDescending { $0.pattern.trimmed.kLength }
            .map { ($0, wholeWord($0.pattern.trimmed)) }
    }
    static func findRuleInMerchant(_ rules: [CompiledRule], _ merchantName: String) -> MerchantRuleEntity? {
        rules.first { $0.regex.containsMatch(merchantName) }?.rule
    }
    static func findRuleInPurpose(_ rules: [CompiledRule], _ rawPurpose: String) -> MerchantRuleEntity? {
        if rules.isEmpty { return nil }
        let purpose = technicalPurposeTokensRegex.replace(rawPurpose, " ")
        return rules.first { $0.regex.containsMatch(purpose) }?.rule
    }
    /// A match in the merchant name beats one in the purpose, a longer pattern beats a shorter one.
    static func findMerchantRule(_ merchantName: String, _ rawPurpose: String, _ rules: [CompiledRule]) -> MerchantRuleEntity? {
        findRuleInMerchant(rules, merchantName) ?? findRuleInPurpose(rules, rawPurpose)
    }
    static func matchesMerchantRule(_ merchantName: String, _ rawPurpose: String, _ rule: MerchantRuleEntity) -> Bool {
        let p = rule.pattern.trimmed
        if p.kLength < 2 { return false }
        return containsWholeWordPattern(merchantName, p)
            || containsWholeWordPattern(technicalPurposeTokensRegex.replace(rawPurpose, " "), p)
    }
}
