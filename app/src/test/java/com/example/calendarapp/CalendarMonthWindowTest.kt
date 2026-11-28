package com.example.calendarapp

import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarMonthWindowTest {
    @Test
    fun movingOneMonthReusesTwoMonthsAndDropsTheExpiredMonth() {
        val february = YearMonth.of(2028, 2)
        val calculated = mutableSetOf<LocalDate>()
        val markers = CalendarDayMarkers(hasAppointment = true)
        val load: (LocalDate) -> CalendarDayMarkers = { calculated.add(it); markers }
        val februaryWindow = CalendarMonthWindow.EMPTY.centeredOn(february, load)
        assertEquals(31 + 29 + 31, calculated.size)
        assertEquals(markers, februaryWindow[february.atEndOfMonth()])

        calculated.clear()
        assertSame(februaryWindow, februaryWindow.centeredOn(february, load))
        assertTrue(calculated.isEmpty())

        val marchWindow = februaryWindow.centeredOn(february.plusMonths(1), load)
        assertEquals(setOf(YearMonth.of(2028, 4)), calculated.map(YearMonth::from).toSet())
        assertEquals(30, calculated.size)
        assertEquals(CalendarDayMarkers.EMPTY, marchWindow[LocalDate.of(2028, 1, 15)])
        assertSame(markers, marchWindow[LocalDate.of(2028, 2, 29)])
        assertEquals(
            setOf(YearMonth.of(2028, 1), YearMonth.of(2028, 4)),
            marchWindow.datesChangedFrom(februaryWindow).map(YearMonth::from).toSet(),
        )
    }

    @Test
    fun habitCompletionOutsideTheWindowStillAnchorsTheVisibleSchedule() {
        val start = LocalDate.of(2026, 1, 1)
        val completion = start.plusDays(1)
        val due = completion.plusDays(140)
        val habit = HabitCheck(start.toString(), "Walk", 7, id = 1)
        val history = listOf(HabitEntry(habit.id, completion.toString(), HabitStatus.COMPLETE))
        val index = CalendarIndex(listOf(habit), history, today = due.minusDays(1))
        val window = CalendarMonthWindow.EMPTY.centeredOn(YearMonth.from(due), index::markersOn)

        assertEquals(CalendarDayMarkers.EMPTY, window[completion])
        assertEquals(listOf(HabitStatus.UNRECORDED), window[due].habitStatuses)
        assertTrue(window[due.minusDays(1)].habitStatuses.isEmpty())
        assertEquals(HabitStatus.COMPLETE, index.agendaOn(completion).habits.single().status)
    }
}
