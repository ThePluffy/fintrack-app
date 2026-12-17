import Foundation
import XCTest
@testable import FinTrack

// Snapshot plumbing of CsvParseCharacterizationTest. The snapshot file is the Android one, read in place or - when the
// tests run where the repository is not readable (device) - from the test bundle.

private let snapshots: [String: String] = {
    let path = "app/src/test/resources/csv/parse-characterization.txt"
    var candidates: [URL] = []
    if let root = ProcessInfo.processInfo.environment["FINTRACK_REPO"] { candidates.append(URL(fileURLWithPath: root)) }
    var dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
    for _ in 0..<5 { candidates.append(dir); dir.deleteLastPathComponent() }
    var text = candidates.lazy.compactMap { try? String(contentsOf: $0.appendingPathComponent(path), encoding: .utf8) }.first
    if text == nil, let url = Bundle(for: CsvParseCharacterizationTest.self).url(forResource: "parse-characterization", withExtension: "txt") {
        text = try? String(contentsOf: url, encoding: .utf8)
    }
    var out: [String: String] = [:]
    for section in ("\n" + (text ?? "")).components(separatedBy: "\n## ") where !section.kIsBlank() {
        let parts = section.split(separator: "\n", maxSplits: 1, omittingEmptySubsequences: false)
        var body = String(parts[1])
        while body.hasSuffix("\n") { body.removeLast() }
        out[String(parts[0])] = body
    }
    return out
}()

extension CsvParseCharacterizationTest {
    /// Same comparison as in Kotlin, reported line by line so that a difference is readable.
    func check(name: String, result: CsvParseResult, file: StaticString = #filePath, line: UInt = #line) {
        guard let expected = snapshots[name] else { return XCTFail("snapshot '\(name)' not found", file: file, line: line) }
        let e = expected.components(separatedBy: "\n"), a = render(result)
        XCTAssertEqual(e.count, a.count, "number of lines in '\(name)'", file: file, line: line)
        for (i, (x, y)) in zip(e, a).enumerated() where x != y {
            let common = zip(x, y).prefix { $0 == $1 }.count, from = max(0, common - 40)
            XCTFail("snapshot '\(name)' line \(i): expected ...\(x.dropFirst(from).prefix(220)) | got ...\(y.dropFirst(from).prefix(220))", file: file, line: line)
        }
    }

    private func render(_ r: CsvParseResult) -> [String] {
        let balance = r.statementBalance.map { "StatementBalance(cents=\($0.cents), dateKey=\($0.dateKey))" } ?? "null"
        var out = ["format=\(r.detectedFormat.name) dup=\(r.skippedDuplicatesCount) refunds=\(r.refundsCount) " +
            "reconciled=\(r.reconciledManualCount) unreadable=\(r.unreadableRowsCount) pending=\(r.pendingRowsCount) balance=\(balance)"]
        if let e = r.errorMessage { out.append("error=\(e)") }
        return out + r.items.map(kotlinText)
    }

    /// Kotlin's data class text without fields at their default null/false/empty value, newlines made visible.
    private func kotlinText(_ item: ImportPreviewItem) -> String {
        let fields = Mirror(reflecting: item).children.compactMap { c -> String? in
            var v: Any = c.value
            let m = Mirror(reflecting: v)
            if m.displayStyle == .optional {
                guard let some = m.children.first else { return nil }
                v = some.value
            }
            let text = "\(v)".replacingOccurrences(of: "\n", with: "⏎")
            return text.isEmpty || text == "false" ? nil : "\(c.label!)=\(text)"
        }
        return "ImportPreviewItem(" + fields.joined(separator: ", ") + ")"
    }
}
