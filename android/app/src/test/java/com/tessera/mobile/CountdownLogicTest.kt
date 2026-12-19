package com.tessera.mobile

import com.tessera.mobile.data.CountdownItem
import com.tessera.mobile.data.CountdownLogic
import com.tessera.mobile.data.CountdownRepeat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class CountdownLogicTest {

    @Test
    fun computesOneOffAndRepeatingCountdownsMatchingDesktop() {
        val today = LocalDate.of(2026, 12, 19)

        val upcoming = CountdownItem(name = "元旦", date = "2027-01-01")
        val upStatus = CountdownLogic.statusOf(upcoming, today)
        assertTrue(upStatus.valid)
        assertFalse(upStatus.ended)
        assertEquals(13L, upStatus.days)
        assertEquals("还有 13 天", upStatus.daysText)

        val ended = CountdownItem(name = "过去", date = "2026-12-10")
        val endStatus = CountdownLogic.statusOf(ended, today)
        assertTrue(endStatus.ended)
        assertEquals("已过 9 天", endStatus.daysText)

        // Yearly birthday repeat (1995-12-25 -> 2026-12-25 is 31st anniversary)
        val birthday = CountdownItem(
            name = "生日",
            date = "1995-12-25",
            repeat = CountdownRepeat("year", 1)
        )
        val bStatus = CountdownLogic.statusOf(birthday, today)
        assertEquals(LocalDate.of(2026, 12, 25), bStatus.nextDate)
        assertEquals(6L, bStatus.days)
        assertEquals("第 31 个周年", bStatus.milestoneLabel)
        assertTrue(CountdownLogic.occursOn(birthday, LocalDate.of(2026, 12, 25)))

        // Month-end clamping: Jan 31 repeating monthly -> Feb 28 in non-leap year 2026
        val monthEnd = CountdownItem(
            name = "月底账单",
            date = "2026-01-31",
            repeat = CountdownRepeat("month", 1)
        )
        assertTrue(CountdownLogic.occursOn(monthEnd, LocalDate.of(2026, 2, 28)))
        assertTrue(CountdownLogic.occursOn(monthEnd, LocalDate.of(2026, 3, 31)))
    }
}
