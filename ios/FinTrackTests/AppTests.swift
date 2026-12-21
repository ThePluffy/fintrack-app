import XCTest
@testable import FinTrack

final class AppTests: XCTestCase {
    @MainActor func testPersistence() throws {
        let url = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: url) }
        let model = try AppModel(path: url.path)
        let db = model.repository
        let cat = try XCTUnwrap(db.categories.first)
        let id = try db.atomically { db.upsertAccount(.init(name: "Giro", initialBalanceCents: 50000)) }
        model.perform { db.upsertBudget(.init(name: cat.name, categoryId: cat.id, limitCents: 5000)) }
        model.saveTransaction(.init(merchantInput: "Markt", amountCents: 1550, type: "EXPENSE", yearMonth: model.month, dayOfMonth: 1, accountId: id, categoryId: cat.id))
        let reopened = try AppModel(path: url.path)
        XCTAssertEqual(reopened.state.totalWealthCents, 48450)
        XCTAssertEqual(reopened.state.monthlyBudgets.first?.remainingCents, 3450)
        let booking = try XCTUnwrap(reopened.repository.transactions.first)
        reopened.deleteTransaction(booking)
        XCTAssertEqual(reopened.state.totalWealthCents, 50000)
        let undo = try XCTUnwrap(reopened.undoSteps.last)
        reopened.perform(undo.revert)
        XCTAssertEqual(reopened.state.totalWealthCents, 48450)
    }

    @MainActor func testAmountInput() {
        XCTAssertEqual(Editor.parseCents("12,03"), 1203)
        XCTAssertEqual(Editor.parseCents("-0.4"), -40)
        XCTAssertNil(Editor.parseCents("1,234"))
        XCTAssertNil(Editor.parseCents("1,2.4"))
    }
}
