import Foundation
import XCTest
@testable import FinTrack

// Kotlin collection and text helpers used by the ported tests, so that they read like the originals.

func + <T>(a: [T], b: T) -> [T] { var r = a; r.append(b); return r }

extension Collection {
    var isNotEmpty: Bool { !isEmpty }
}
extension Sequence {
    func kFirst(file: StaticString = #filePath, line: UInt = #line) -> Element {
        for e in self { return e }
        fatalError("first() on an empty sequence", file: file, line: line)
    }
    func kFirst(file: StaticString = #filePath, line: UInt = #line, _ p: (Element) -> Bool) -> Element {
        for e in self where p(e) { return e }
        fatalError("first { } found nothing", file: file, line: line)
    }
    func kFirstOrNil() -> Element? { first { _ in true } }
    func kFirstOrNil(_ p: (Element) -> Bool) -> Element? { first(where: p) }
    func kSingle(file: StaticString = #filePath, line: UInt = #line, _ p: (Element) -> Bool = { _ in true }) -> Element {
        let m = filter(p)
        precondition(m.count == 1, "single() found \(m.count) elements: \(m)", file: file, line: line)
        return m[0]
    }
    func kSingleOrNil(_ p: (Element) -> Bool = { _ in true }) -> Element? {
        let m = filter(p)
        return m.count == 1 ? m[0] : nil
    }
    func kLast(_ p: (Element) -> Bool = { _ in true }) -> Element { filter(p).last! }
    func filterNot(_ p: (Element) -> Bool) -> [Element] { filter { !p($0) } }
    func kCount(_ p: (Element) -> Bool = { _ in true }) -> Int { filter(p).count }
    func kAssociate<K: Hashable, V>(_ f: (Element) -> (K, V)) -> [K: V] {
        Dictionary(map(f), uniquingKeysWith: { $1 })
    }
    func kGroupBy<K: Hashable>(_ f: (Element) -> K) -> [K: [Element]] { Dictionary(grouping: self, by: f) }
    func kToList() -> [Element] { Array(self) }
    func kDrop(_ n: Int) -> [Element] { Array(dropFirst(n)) }
    func kTake(_ n: Int) -> [Element] { Array(prefix(n)) }
    func kReversed() -> [Element] { reversed() }
    func kMapIndexed<T>(_ f: (Int, Element) -> T) -> [T] { enumerated().map { f($0.offset, $0.element) } }
    func joinToString(_ sep: String = ", ", _ f: (Element) -> String = { "\($0)" }) -> String { map(f).joined(separator: sep) }
}
extension Sequence where Element: Hashable {
    func kToSet() -> Set<Element> { Set(self) }
    func kDistinct() -> [Element] { var s = Set<Element>(); return filter { s.insert($0).inserted } }
}
extension Sequence where Element: Equatable {
    func kContains(_ e: Element) -> Bool { contains(e) }
}
extension Sequence where Element == Int { func kSum() -> Int { reduce(0, +) } }
extension Int {
    func kInt() -> Int { self }
    func kString() -> String { String(self) }
}
extension String {
    func kTrim() -> String { trimmingCharacters(in: .whitespacesAndNewlines) }
    func kReplace(_ a: String, _ b: String) -> String { replacingOccurrences(of: a, with: b, options: .literal) }
    func kInt() -> Int { Int(self)! }
    func kContains(_ s: String) -> Bool { s.isEmpty || range(of: s, options: .literal) != nil }
    func kContainsIC(_ s: String) -> Bool { range(of: s, options: .caseInsensitive) != nil }
    func kPadStart(_ n: Int, _ c: Character) -> String { count >= n ? self : String(repeating: c, count: n - count) + self }
    func kSplit(_ s: String) -> [String] { components(separatedBy: s) }
    func kRepeat(_ n: Int) -> String { String(repeating: self, count: n) }
    func kRemovePrefix(_ p: String) -> String { hasPrefix(p) ? String(dropFirst(p.count)) : self }
    func kIsBlank() -> Bool { kTrim().isEmpty }
    func kIsNotBlank() -> Bool { !kIsBlank() }
}
extension TimeZone { var id: String { identifier } }
extension String {
    func kFormat(_ a: CVarArg...) -> String { String(format: self, arguments: a) }
}
extension Sequence {
    func kZip<S: Sequence>(_ o: S) -> [(Element, S.Element)] { Array(zip(self, o)) }
}
extension String {
    /// Kotlin's `trimIndent` for strings that are built before they are trimmed.
    func trimIndent() -> String {
        var l = components(separatedBy: "\n")
        let m = l.filter { !$0.kIsBlank() }.map { $0.prefix { $0 == " " }.count }.min() ?? 0
        if l.first?.kIsBlank() == true { l.removeFirst() }
        if l.last?.kIsBlank() == true { l.removeLast() }
        return l.map { String($0.dropFirst(m)) }.joined(separator: "\n")
    }
}
extension String { func kIfBlank(_ f: (()) -> String) -> String { kIsBlank() ? f(()) : self } }
extension Dictionary { func kGetValue(_ k: Key) -> Value { self[k]! } }
func XCTAssertEqual<A: Equatable, B: Equatable>(_ e: (A, B), _ a: (A, B)?, file: StaticString = #filePath, line: UInt = #line) {
    guard let a else { return XCTFail("nil is not equal to \(e)", file: file, line: line) }
    XCTAssertTrue(a == e, "\(a) is not equal to \(e)", file: file, line: line)
}
extension Array { func kLet<T>(_ f: ([Element]) -> T) -> T { f(self) } }
