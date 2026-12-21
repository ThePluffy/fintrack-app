import XCTest
@testable import FinTrack

/// Ported 1:1 from app/src/test/java/com/example/BankNotificationTest.kt - expected values are the Kotlin ones.
final class BankNotificationTest: XCTestCase {

    func test_later_trade_republic_csv_import_recognizes_live_notification_within_4_days_settlement_window_as_duplicate() throws {
        let trAccount = AccountEntity(id: 2, name: "Trade Republic", accountType: AccountType.CHECKING)
        let foodCat = CategoryEntity(id: 10, name: "Lebensmittel", isIncome: false)

        // Live notification arrived Friday 20.11.2026
        let liveTx = TransactionEntity(
            id: 1,
            merchantName: "REWE",
            rawPurpose: "REWE SAGT DANKE · Du hast 14,50 € bezahlt",
            amountCents: 1_450,
            type: TransactionType.EXPENSE,
            yearMonth: "2026-11",
            dayOfMonth: 20,
            dateKey: DateUtils.makeDateKey("2026-11", 20),
            accountId: trAccount.id,
            categoryId: foodCat.id,
            externalHash: "tr_notif_2_20261120_EXPENSE_1450_rewe"
        )

        // Official Trade Republic CSV settles on Tuesday 24.11.2026 (+4 days later)
        let trCsv = #"""
        Datum;Typ;Beschreibung;Betrag
        2026-11-24;Kartenzahlung;Kartenzahlung REWE Markt GmbH;-14,50
        2026-11-24;Kartenzahlung;Kartenzahlung DM Drogerie;-8,95
        """#

        let parseResult = CsvBankImporter.parseCsv(
            csvContent: trCsv,
            targetAccount: trAccount,
            allAccounts: [trAccount],
            categories: [foodCat],
            rules: [],
            existingTransactions: [liveTx],
            existingHashes: Set([liveTx.externalHash!])
        )

        XCTAssertEqual(2, parseResult.items.count)
        let reweItem = parseResult.items.kFirst { it in it.amountCents == 1_450 }
        let dmItem = parseResult.items.kFirst { it in it.amountCents == 895 }
        XCTAssertTrue( reweItem.isDuplicate, "REWE settled +4 days after live notification must be flagged as duplicate")
        XCTAssertFalse( dmItem.isDuplicate, "Unrelated DM booking must remain selected for import")
    }
}
