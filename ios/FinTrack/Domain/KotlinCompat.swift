import Foundation

// Small helpers that keep the port close to the Kotlin original (same rounding, ordering and text rules).

/// Value types that can be changed in a copy, like Kotlin's `copy(...)`.
protocol Copyable2 {}
extension Copyable2 {
    func copy(_ change: (inout Self) -> Void) -> Self {
        var c = self
        change(&c)
        return c
    }
}

/// Kotlin's `Double.roundToLong()`: half rounds up (towards positive infinity), unlike Swift's `rounded()`.
func kRound(_ x: Double) -> Int { Int((x + 0.5).rounded(.down)) }
func kRound(_ x: Float) -> Int { Int((x + 0.5).rounded(.down)) }

func nowMillis() -> Int { Int(Date().timeIntervalSince1970 * 1000) }

extension Int {
    func coerceIn(_ lo: Int, _ hi: Int) -> Int { Swift.min(Swift.max(self, lo), hi) }
    func atLeast(_ lo: Int) -> Int { Swift.max(self, lo) }
    func atMost(_ hi: Int) -> Int { Swift.min(self, hi) }
    static func floorDiv(_ a: Int, _ b: Int) -> Int {
        let q = a / b
        return (a % b != 0 && (a < 0) != (b < 0)) ? q - 1 : q
    }
    static func floorMod(_ a: Int, _ b: Int) -> Int { a - floorDiv(a, b) * b }
}

extension Optional {
    /// Kotlin's `takeIf`.
    func takeIf(_ p: (Wrapped) -> Bool) -> Wrapped? { flatMap { p($0) ? $0 : nil } }
}

extension Optional where Wrapped == String {
    var isNullOrBlank: Bool { self?.isBlank ?? true }
    var orEmpty: String { self ?? "" }
}

extension String {
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
    var isBlank: Bool { unicodeScalars.allSatisfy { CharacterSet.whitespacesAndNewlines.contains($0) } }
    var isNotBlank: Bool { !isBlank }
    func ifBlank(_ other: @autoclosure () -> String) -> String { isBlank ? other() : self }
    var nilIfBlank: String? { isBlank ? nil : self }

    func equalsIgnoreCase(_ o: String) -> Bool { self == o || lowercased() == o.lowercased() }
    func containsIgnoreCase(_ o: String) -> Bool { lowercased().has(o.lowercased()) }
    /// Literal substring search without Unicode normalisation surprises; an empty needle always matches like in Kotlin.
    func has(_ needle: String) -> Bool {
        if needle.isEmpty { return true }
        var h = self, n = needle
        return h.withUTF8 { hb in n.withUTF8 { nb in memmem(hb.baseAddress, hb.count, nb.baseAddress, nb.count) != nil } }
    }
    func hasAny(_ needles: [String]) -> Bool { needles.contains { has($0) } }

    func substringBefore(_ d: String) -> String {
        range(of: d, options: .literal).map { String(self[..<$0.lowerBound]) } ?? self
    }
    func substringAfter(_ d: String, orElse: String? = nil) -> String {
        range(of: d, options: .literal).map { String(self[$0.upperBound...]) } ?? (orElse ?? self)
    }
    func replacing(_ a: String, _ b: String) -> String { replacingOccurrences(of: a, with: b, options: .literal) }
    /// Kotlin's `split("x")` (keeps empty parts).
    func splitBy(_ d: String) -> [String] { components(separatedBy: d) }
    /// Kotlin's `lines()`.
    func kLines() -> [String] {
        replacing("\r\n", "\n").replacing("\r", "\n").components(separatedBy: "\n")
    }
    /// Length in UTF-16 units, as on the JVM.
    var kLength: Int { utf16.count }
    func take(_ n: Int) -> String { String(prefix(n)) }

    /// Kotlin's `toIntOrNull`: optional sign and ASCII digits only.
    func toIntOrNull() -> Int? {
        let u = Array(utf8)
        guard !u.isEmpty else { return nil }
        let digits = (u[0] == 45 || u[0] == 43) ? u.dropFirst() : u[...]
        guard !digits.isEmpty, digits.allSatisfy({ $0 >= 48 && $0 <= 57 }) else { return nil }
        return Int(self)
    }
    func padStart(_ n: Int, _ ch: Character) -> String {
        count >= n ? self : String(repeating: ch, count: n - count) + self
    }
}

extension Sequence {
    func sumOf(_ f: (Element) -> Int) -> Int { reduce(0) { $0 + f($1) } }
    /// The last element wins, like in Kotlin.
    func associateBy<K: Hashable>(_ key: (Element) -> K) -> [K: Element] {
        var d: [K: Element] = [:]
        for e in self { d[key(e)] = e }
        return d
    }
    /// `groupBy` that keeps the order of first appearance.
    func groupByOrdered<K: Hashable>(_ key: (Element) -> K) -> [(key: K, value: [Element])] {
        var idx: [K: Int] = [:]
        var out: [(key: K, value: [Element])] = []
        for e in self {
            let k = key(e)
            if let i = idx[k] { out[i].value.append(e) } else { idx[k] = out.count; out.append((k, [e])) }
        }
        return out
    }
    /// The first of several maxima, like Kotlin's `maxByOrNull` (Swift's `max` returns the last one).
    func maxBy<C: Comparable>(_ f: (Element) -> C) -> Element? {
        var best: (Element, C)?
        for e in self { let v = f(e); if best == nil || v > best!.1 { best = (e, v) } }
        return best?.0
    }
    func minBy<C: Comparable>(_ f: (Element) -> C) -> Element? {
        var best: (Element, C)?
        for e in self { let v = f(e); if best == nil || v < best!.1 { best = (e, v) } }
        return best?.0
    }
    /// Stable sort; `cmp` returns the order of the first differing key.
    func sortedStable(_ cmp: (Element, Element) -> ComparisonResult) -> [Element] {
        enumerated().sorted { a, b in
            switch cmp(a.element, b.element) {
            case .orderedAscending: return true
            case .orderedDescending: return false
            case .orderedSame: return a.offset < b.offset
            }
        }.map(\.element)
    }
    func sortedByKey<C: Comparable>(_ f: (Element) -> C) -> [Element] {
        map { ($0, f($0)) }.sortedStable { kCompare($0.1, $1.1) }.map(\.0)
    }
    func sortedByKeyDescending<C: Comparable>(_ f: (Element) -> C) -> [Element] {
        map { ($0, f($0)) }.sortedStable { kCompare($1.1, $0.1) }.map(\.0)
    }
    func distinctBy<K: Hashable>(_ f: (Element) -> K) -> [Element] {
        var seen = Set<K>()
        return filter { seen.insert(f($0)).inserted }
    }
    func none(_ p: (Element) -> Bool) -> Bool { !contains(where: p) }
    func countOf(_ p: (Element) -> Bool) -> Int { reduce(0) { p($1) ? $0 + 1 : $0 } }
}

func compare<C: Comparable>(_ a: C, _ b: C) -> ComparisonResult {
    a < b ? .orderedAscending : (b < a ? .orderedDescending : .orderedSame)
}
func compare(_ a: Bool, _ b: Bool) -> ComparisonResult { compare(a ? 1 : 0, b ? 1 : 0) }

extension ComparisonResult {
    /// Kotlin's `thenBy`: only evaluated when the earlier keys are equal.
    func then(_ next: @autoclosure () -> ComparisonResult) -> ComparisonResult {
        self == .orderedSame ? next() : self
    }
}

/// Thin wrapper over NSRegularExpression with Kotlin's `Regex` vocabulary.
final class KRegex {
    struct Match {
        let groups: [String?]
        let range: Range<String.Index>
        var value: String { groups[0] ?? "" }
        /// Like `groupValues`: a group that did not take part is an empty string.
        func group(_ i: Int) -> String { groups[i] ?? "" }
    }
    let re: NSRegularExpression
    init(_ pattern: String, ignoreCase: Bool = false) {
        do {
            re = try NSRegularExpression(pattern: pattern, options: ignoreCase ? [.caseInsensitive] : [])
        } catch { fatalError("Invalid regex: \(pattern)") }
    }
    private func convert(_ m: NSTextCheckingResult, _ s: String) -> Match? {
        guard let r = Range(m.range, in: s) else { return nil }
        return Match(groups: (0..<m.numberOfRanges).map { i in Range(m.range(at: i), in: s).map { String(s[$0]) } }, range: r)
    }
    func containsMatch(_ s: String) -> Bool { re.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)) != nil }
    func find(_ s: String) -> Match? {
        re.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)).flatMap { convert($0, s) }
    }
    func findAll(_ s: String) -> [Match] {
        re.matches(in: s, range: NSRange(s.startIndex..., in: s)).compactMap { convert($0, s) }
    }
    func matchEntire(_ s: String) -> Match? {
        let full = NSRange(s.startIndex..., in: s)
        guard let wrapped = KRegex.entire(re) else { return nil }
        guard let m = wrapped.firstMatch(in: s, range: full), m.range == full else { return nil }
        return convert(m, s)
    }
    func matches(_ s: String) -> Bool { matchEntire(s) != nil }
    /// `template` uses `$1` like Kotlin.
    func replace(_ s: String, _ template: String) -> String {
        re.stringByReplacingMatches(in: s, range: NSRange(s.startIndex..., in: s), withTemplate: template)
    }
    func replaceFirst(_ s: String, _ template: String) -> String {
        guard let m = re.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)), let r = Range(m.range, in: s) else { return s }
        return s.replacingCharacters(in: r, with: re.replacementString(for: m, in: s, offset: 0, template: template))
    }
    func split(_ s: String) -> [String] {
        var out: [String] = []
        var last = s.startIndex
        for m in findAll(s) {
            if m.range.isEmpty { continue }
            out.append(String(s[last..<m.range.lowerBound]))
            last = m.range.upperBound
        }
        out.append(String(s[last...]))
        return out
    }

    private static var entireCache: [NSRegularExpression: NSRegularExpression] = [:]
    private static let lock = NSLock()
    private static func entire(_ re: NSRegularExpression) -> NSRegularExpression? {
        lock.lock(); defer { lock.unlock() }
        if let c = entireCache[re] { return c }
        let n = try? NSRegularExpression(pattern: "\\A(?:\(re.pattern))\\z", options: re.options)
        entireCache[re] = n
        return n
    }
    static func escape(_ s: String) -> String { NSRegularExpression.escapedPattern(for: s) }
}

extension Array {
    /// Kotlin's `getOrNull`.
    func at(_ i: Int) -> Element? { indices.contains(i) ? self[i] : nil }
    func firstIndexOrMinus1(_ p: (Element) -> Bool) -> Int { firstIndex(where: p) ?? -1 }
    /// Kotlin's `singleOrNull`.
    var singleOrNull: Element? { count == 1 ? self[0] : nil }
}
extension Sequence where Element: Hashable {
    func distinct() -> [Element] { distinctBy { $0 } }
}
extension String {
    /// Kotlin's `trim(vararg chars)`.
    func trimmed(of chars: String) -> String { trimmingCharacters(in: CharacterSet(charactersIn: chars)) }
    /// Kotlin's `replaceFirstChar { it.titlecase() }`.
    var titlecasedFirst: String { isEmpty ? self : String(prefix(1)).capitalized + String(dropFirst()) }
}

/// Same as `compare`, callable inside Sequence extensions where a method of that name hides it.
private func kCompare<C: Comparable>(_ a: C, _ b: C) -> ComparisonResult { compare(a, b) }
