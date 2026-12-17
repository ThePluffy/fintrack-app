import Foundation
import XCTest
@testable import FinTrack

/// The few org.json calls the Kotlin backup tests use, on top of JSONSerialization.
final class JSONArray {
    var a: [Any] = []
    init() {}
    init(_ v: [Any]) { a = v.map(JSONObject.wrap) }
    @discardableResult func put(_ v: Any?) -> JSONArray { a.append(v ?? NSNull()); return self }
    func getJSONObject(_ i: Int) -> JSONObject { a[i] as! JSONObject }
    var plain: [Any] { a.map(JSONObject.unwrap) }
}
final class JSONObject {
    static let NULL = NSNull()
    var d: [String: Any] = [:]
    init() {}
    init(_ v: [String: Any]) { d = v.mapValues(JSONObject.wrap) }
    convenience init(_ text: String) {
        self.init(try! JSONSerialization.jsonObject(with: Data(text.utf8)) as! [String: Any])
    }
    static func wrap(_ v: Any) -> Any {
        if let o = v as? [String: Any] { return JSONObject(o) }
        if let o = v as? [Any] { return JSONArray(o) }
        return v
    }
    static func unwrap(_ v: Any) -> Any { (v as? JSONObject)?.plain ?? (v as? JSONArray)?.plain ?? v }
    var plain: [String: Any] { d.mapValues(JSONObject.unwrap) }
    @discardableResult func put(_ k: String, _ v: Any?) -> JSONObject { d[k] = v ?? NSNull(); return self }
    func getJSONArray(_ k: String) -> JSONArray { d[k] as! JSONArray }
    func remove(_ k: String) { d[k] = nil }
    func toString() -> String { String(data: try! JSONSerialization.data(withJSONObject: plain), encoding: .utf8)! }
}
