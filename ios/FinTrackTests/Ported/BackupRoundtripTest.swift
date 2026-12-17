import XCTest
@testable import FinTrack

/// Ported 1:1 from app/src/test/java/com/example/BackupRoundtripTest.kt - expected values are the Kotlin ones.
final class BackupRoundtripTest: XCTestCase {

    lazy var account = AccountEntity(id: 1, name: "Girokonto")

    lazy var fixed = FixedItemEntity(id: 5, title: "Miete", amountCents: 90_000, startYearMonth: "2026-02")

    lazy var tx = TransactionEntity(
        id: 9, merchantName: "Vermieter", amountCents: 90_000, type: TransactionType.EXPENSE,
        yearMonth: "2025-11", dayOfMonth: 1, dateKey: 20251101, accountId: 1, fixedItemId: 5
    )

    lazy var alert = TariffAlertEntity(
        id: 3, fixedItemId: 5, title: "Günstigerer Tarif: Miete", summary: "…",
        estimatedMonthlySavingsCents: 1_500, createdAt: 1_700_000_000_000
    )

    func payload() -> FullBackupPayload { FullBackupPayload(
        accounts: [account], categories: [], budgets: [], allocations: [],
        fixedItems: [fixed], transactions: [tx], rules: [], monthlySavings: [],
        savingsGoals: [], insuranceChecks: [], lifeProfile: nil, tariffAlerts: [alert]
    )
    }

    func test_tariff_alerts_and_fixed_item_start_month_survive_a_backup_roundtrip() throws {
        let restored = try BackupSerializer.parseFullJson(BackupSerializer.exportFullJson(payload()))
        XCTAssertEqual([alert], restored.tariffAlerts)
        XCTAssertEqual("2026-02", restored.fixedItems.kSingle().startYearMonth)
    }

    func test_csv_export_starts_with_utf8_bom_and_preserves_german_headers() throws {
        let csv = BackupSerializer.exportTransactionsCsv(
            [tx],
            [account],
            []
        )
        XCTAssertEqual("\u{FEFF}", csv.kFirst())
        let lines = csv.kRemovePrefix("\u{FEFF}").kLines()
        XCTAssertEqual("Datum;Händler;Betrag_EUR;Typ;Konto;Kategorie;Verteilung;Originaltext", lines[0])
        XCTAssertEqual("01.11.2025;Vermieter;-900,00;EXPENSE;Girokonto;;SINGLE_MONTH;", lines[1])
    }
}
