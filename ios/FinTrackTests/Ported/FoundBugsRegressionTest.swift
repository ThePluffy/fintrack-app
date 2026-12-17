import XCTest
@testable import FinTrack

/// Ported 1:1 from app/src/test/java/com/example/FoundBugsRegressionTest.kt - expected values are the Kotlin ones.
final class FoundBugsRegressionTest: XCTestCase {

    func test_cash_offset_note_is_replaced_not_repeated() throws {
        let note = CashDepositMatcher.appendCashOffsetNote("", originalCents: 10000, deductedCents: 10000, fullOffset: true)
        let partial = CashDepositMatcher.appendCashOffsetNote("Miete", originalCents: 10000, deductedCents: 4000, fullOffset: false)

        XCTAssertEqual("", CashDepositMatcher.withoutCashOffsetNote(note))
        XCTAssertEqual("Miete", CashDepositMatcher.withoutCashOffsetNote(partial))
        XCTAssertEqual("Miete · Rest", CashDepositMatcher.withoutCashOffsetNote("Miete · \(note) · Rest"))
        XCTAssertEqual(
            "\(CurrencyUtils.formatEuro(10000)) \(CashDepositMatcher.CASH_OFFSET_MARKER)",
            CashDepositMatcher.appendCashOffsetNote(CashDepositMatcher.withoutCashOffsetNote(note), originalCents: 10000, deductedCents: 10000, fullOffset: true)
        )
    }

    func test_an_unknown_allocation_mode_from_a_backup_becomes_a_single_month_booking() throws {
        func parsedMode(mode: String) throws -> String { try BackupSerializer.parseFullJson(
            #"{"version":1,"accounts":[{"id":1,"name":"A"}],"# +
                #""transactions":[{"id":50,"merchantName":"X","yearMonth":"2026-03","allocationMode":"\#(mode)"}]}"#
        ).transactions.kSingle().allocationMode
    }

        // Some calculations treated every mode except SINGLE_MONTH as spread, others only the known spread modes
        XCTAssertEqual(ExpenseAllocationMode.SINGLE_MONTH, try parsedMode(mode: "WEEKLY"))
        XCTAssertEqual(ExpenseAllocationMode.SINGLE_MONTH, try parsedMode(mode: ""))
        XCTAssertEqual(ExpenseAllocationMode.ANNUAL_SPREAD, try parsedMode(mode: ExpenseAllocationMode.ANNUAL_SPREAD))
        XCTAssertEqual(ExpenseAllocationMode.CUSTOM_RANGE, try parsedMode(mode: ExpenseAllocationMode.CUSTOM_RANGE))
    }

    func test_a_live_booking_only_the_row_itself_names_is_not_kept_from_that_row() throws {
        // Push "Kartenzahlung" 6,99 €; the bank row "DHL*Paket" names it only through its generic subtitle
        let live = TransactionEntity(
            id: 7, merchantName: "Kartenzahlung", amountCents: 699, type: TransactionType.EXPENSE,
            yearMonth: "2026-05", dayOfMonth: 6, dateKey: 20260506, accountId: 5,
            externalHash: "\(CsvLiveCaptureMatching.LIVE_CAPTURE_HASH_PREFIX)x"
        )
        func match(reserved: Set<Int>, onlyThisRow: Set<Int>) -> TransactionEntity? { CsvLiveCaptureMatching.findLiveCaptureMatch(
            existingTransactions: [live], consumedExistingIds: [], accountId: 5, dateKey: 20260507,
            amountCents: 699, signedCents: -699, candidateMerchants: ["Paket", "DHL*Paket"],
            candidatePurpose: "DHL*Paket · Kartenzahlung · card_transaction",
            reservedForTextMatchIds: reserved, namedOnlyByThisRowIds: onlyThisRow
        )
    }
        // Named only by this row: it confirms the push instead of importing the payment a second time
        XCTAssertEqual(7, match(reserved: Set([7]), onlyThisRow: Set([7]))?.id)
        // Also named by another row: stays reserved, as before
        XCTAssertNil(match(reserved: Set([7]), onlyThisRow: []))
    }
}
