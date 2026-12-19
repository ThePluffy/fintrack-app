package com.example

import com.example.domain.PlannerCalculations
import com.example.domain.PlannerItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Saved planner scenarios keep their items, and a plan compared with a scenario shows the difference to it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlannerScenarioTest {

    private val salary = PlannerItem(id = "inc_1", title = "Gehalt", amountCents = 250_000, isIncome = true, startYearMonth = "2026-01")
    private val rent = PlannerItem(id = "fix_2", title = "Miete", amountCents = 90_000, divisor = 2, endYearMonth = "2027-06")
    private val food = PlannerItem(id = "bud_3", title = "Lebensmittel", amountCents = 40_000, isBudget = true, isEnabled = false)

    @Test
    fun `items survive the json roundtrip`() {
        val items = listOf(salary, rent, food)
        assertEquals(items, PlannerCalculations.itemsFromJson(PlannerCalculations.itemsToJson(items)))
    }

    @Test
    fun `unreadable json gives an empty plan instead of failing`() {
        assertTrue(PlannerCalculations.itemsFromJson("kaputt").isEmpty())
        assertEquals(1, PlannerCalculations.itemsFromJson("""[{"title":"Strom","amountCents":5000},{"amountCents":1}]""").size)
    }

    @Test
    fun `plan compared with a scenario shows the difference to it`() {
        val plan = listOf(salary, rent.copy(divisor = 1))
        val scenario = listOf(salary, rent)
        val projection = PlannerCalculations.computePlannerProjection("2026-12", 100_000, plan, scenario, horizonMonths = 3)
        assertTrue(projection.hasBaselineDifference)
        // Rent alone instead of split: 450 € less in each of the 3 months
        assertEquals(-135_000L, projection.differenceToBaselineCents)
        assertFalse(PlannerCalculations.computePlannerProjection("2026-12", 100_000, plan, plan, horizonMonths = 3).hasBaselineDifference)
    }
}
