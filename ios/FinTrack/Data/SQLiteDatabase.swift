import Foundation
import SQLite3

enum SqlValue {
    case null, int(Int), text(String)
    var intValue: Int? { if case .int(let v) = self { v } else { nil } }
    var textValue: String? {
        switch self {
        case .text(let s): s
        case .int(let v): String(v)
        case .null: nil
        }
    }
}

struct SqlError: LocalizedError {
    var message: String
    var errorDescription: String? { "Datenbankfehler: \(message)" }
}

/// Small wrapper over the system SQLite with a cache of prepared statements.
final class SQLiteDatabase {
    private var handle: OpaquePointer?
    private var cache: [String: OpaquePointer] = [:]
    private static let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

    /// `path` nil opens a database in memory (tests).
    init(path: String?) throws {
        let flags = SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE | SQLITE_OPEN_FULLMUTEX
        guard sqlite3_open_v2(path ?? ":memory:", &handle, flags, nil) == SQLITE_OK else {
            let error = lastError()
            sqlite3_close(handle)
            throw error
        }
        sqlite3_busy_timeout(handle, 3000)
        if path != nil { try run("PRAGMA journal_mode = WAL") }
    }
    deinit {
        cache.values.forEach { sqlite3_finalize($0) }
        sqlite3_close(handle)
    }

    private func lastError() -> SqlError { SqlError(message: handle.flatMap { sqlite3_errmsg($0) }.map { String(cString: $0) } ?? "unbekannt") }

    /// Runs one statement and returns its rows.
    @discardableResult
    func run(_ sql: String, _ args: [SqlValue] = []) throws -> [[SqlValue]] {
        let stmt: OpaquePointer
        if let cached = cache[sql] { stmt = cached } else {
            var p: OpaquePointer?
            guard sqlite3_prepare_v2(handle, sql, -1, &p, nil) == SQLITE_OK, let p else { throw lastError() }
            cache[sql] = p
            stmt = p
        }
        defer { sqlite3_reset(stmt); sqlite3_clear_bindings(stmt) }
        for (i, a) in args.enumerated() {
            let rc: Int32
            switch a {
            case .null: rc = sqlite3_bind_null(stmt, Int32(i + 1))
            case .int(let v): rc = sqlite3_bind_int64(stmt, Int32(i + 1), Int64(v))
            case .text(let s): rc = sqlite3_bind_text(stmt, Int32(i + 1), s, -1, Self.transient)
            }
            guard rc == SQLITE_OK else { throw lastError() }
        }
        var rows: [[SqlValue]] = []
        while true {
            switch sqlite3_step(stmt) {
            case SQLITE_DONE: return rows
            case SQLITE_ROW:
                rows.append((0..<sqlite3_column_count(stmt)).map { c in
                    switch sqlite3_column_type(stmt, c) {
                    case SQLITE_INTEGER: return .int(Int(sqlite3_column_int64(stmt, c)))
                    case SQLITE_NULL: return .null
                    default: return .text(sqlite3_column_text(stmt, c).map { String(cString: $0) } ?? "")
                    }
                })
            default: throw lastError()
            }
        }
    }
    var lastInsertId: Int { Int(sqlite3_last_insert_rowid(handle)) }
    var isInTransaction: Bool { sqlite3_get_autocommit(handle) == 0 }
}
