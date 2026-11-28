package com.example.calendarapp

import java.time.LocalDate
import java.time.YearMonth

data class CalendarDayMarkers(
    val hasAppointment: Boolean = false,
    val periodFlow: PeriodFlowStatus? = null,
    val hasPredictedPeriod: Boolean = false,
    val habitStatuses: List<HabitStatus> = emptyList(),
    val hasTodo: Boolean = false,
) {
    companion object {
        val EMPTY = CalendarDayMarkers()
    }
}

/** Derived day markers for the visible month and its two immediate neighbors. */
class CalendarMonthWindow private constructor(
    val center: YearMonth?,
    private val months: Map<YearMonth, List<CalendarDayMarkers>>,
) {
    operator fun get(date: LocalDate): CalendarDayMarkers =
        months[YearMonth.from(date)]?.get(date.dayOfMonth - 1) ?: CalendarDayMarkers.EMPTY

    fun centeredOn(month: YearMonth, markersForDate: (LocalDate) -> CalendarDayMarkers): CalendarMonthWindow {
        if (center == month) return this
        val window = listOf(month.minusMonths(1), month, month.plusMonths(1)).associateWith { yearMonth ->
            months[yearMonth] ?: List(yearMonth.lengthOfMonth()) { day -> markersForDate(yearMonth.atDay(day + 1)) }
        }
        return CalendarMonthWindow(month, window)
    }

    fun datesChangedFrom(previous: CalendarMonthWindow): Set<LocalDate> {
        if (this === previous) return emptySet()
        return buildSet {
            for (month in months.keys + previous.months.keys) {
                val currentDays = months[month]
                val previousDays = previous.months[month]
                if (currentDays === previousDays) continue
                repeat(month.lengthOfMonth()) { day ->
                    val current = currentDays?.get(day) ?: CalendarDayMarkers.EMPTY
                    val old = previousDays?.get(day) ?: CalendarDayMarkers.EMPTY
                    if (current != old) add(month.atDay(day + 1))
                }
            }
        }
    }

    companion object {
        val EMPTY = CalendarMonthWindow(null, emptyMap())
    }
}
