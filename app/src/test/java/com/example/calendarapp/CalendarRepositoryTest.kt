package com.example.calendarapp

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class CalendarRepositoryTest {

    @Test
    fun addUpdateAndDeleteUseAStableId() = runBlocking {
        val repository = InMemoryCalendarRepository()
        repository.add(
            Appointment(
                dateKey = "2026-11-16",
                title = "Planning",
                notes = "Initial",
                time = "9:00",
                meridiem = "AM",
            ),
        )

        val added = repository.snapshot.first().items
            .filterIsInstance<Appointment>()
            .first { it.title == "Planning" }
        assertTrue(added.id > 0)

        repository.update(added.copy(notes = "Updated"))
        val updated = repository.snapshot.first().items.first { it.id == added.id }
        assertTrue(updated is Appointment)
        assertEquals("Updated", (updated as Appointment).notes)

        repository.delete(added.id)
        assertFalse(repository.snapshot.first().items.any { it.id == added.id })
    }

    @Test
    fun periodPredictionsUseLatestActualRecordAndObservedAverage() {
        val records = listOf(
            PeriodLog("2026-01-01", PeriodFlowStatus.NORMAL, durationDays = 5, cycleLengthDays = 30),
            PeriodLog("2026-01-30", PeriodFlowStatus.NORMAL, durationDays = 4, cycleLengthDays = 30),
            PeriodLog("2026-02-28", PeriodFlowStatus.HEAVY, durationDays = 6, cycleLengthDays = 30),
        )
        val prediction = estimateNextPeriod(records, LocalDate.of(2026, 3, 1))
        assertEquals("2026-03-29", prediction?.dateKey)
        assertEquals("2026-04-03", prediction?.endDateKey)
    }

    @Test
    fun skippedAndUndoneHabitEntriesDoNotMoveCompletionAnchor() {
        val habit = HabitCheck("2026-01-01", "Water plants", 3, id = 1)
        val skipped = listOf(HabitEntry(1, "2026-01-04", HabitStatus.SKIPPED))
        val today = LocalDate.of(2026, 1, 6)
        val formerDueDate = today.plusDays(1)
        val nextDueDate = today.plusDays(2)
        assertTrue(CalendarIndex(listOf(habit), skipped, today).habitOccurrences(formerDueDate).single().isExpected)
        val completed = skipped + HabitEntry(1, "2026-01-05", HabitStatus.COMPLETE)
        val updated = CalendarIndex(listOf(habit), completed, today)
        assertTrue(updated.habitOccurrences(formerDueDate).isEmpty())
        assertTrue(updated.habitOccurrences(nextDueDate).single().isExpected)
        val corrected = skipped + HabitEntry(1, "2026-01-05", HabitStatus.UNRECORDED)
        assertTrue(CalendarIndex(listOf(habit), corrected, today).habitOccurrences(formerDueDate).single().isExpected)
    }

    @Test
    fun dailyFlowOverridesLegacyRangeWithoutChangingCyclePrediction() {
        val start = PeriodLog("2026-02-27", PeriodFlowStatus.NORMAL, cycleLengthDays = 28, loggedDays = 5)
        val day = PeriodLog("2026-03-01", PeriodFlowStatus.HEAVY, startsCycle = false)
        val state = CalendarIndex(items = listOf(start, day))
        assertEquals(day, state.loggedPeriodOn(LocalDate.of(2026, 3, 1)))
        assertEquals(start, state.loggedPeriodOn(LocalDate.of(2026, 3, 2)))
        assertEquals(null, state.loggedPeriodOn(LocalDate.of(2026, 3, 4)))
        val prediction = estimateNextPeriod(listOf(day, start), LocalDate.of(2026, 3, 2))
        assertEquals("2026-03-27", prediction?.dateKey)
        assertEquals(null, estimateNextPeriod(listOf(day)))
        assertEquals("2026-03-02", (state.periodSummaryOn(LocalDate.of(2026, 3, 2)) as PeriodLog).displayDateKey)
    }

    @Test
    fun unresolvedPeriodEstimateDoesNotRepeatAcrossMonths() {
        val start = PeriodLog("2026-01-01", PeriodFlowStatus.NORMAL, durationDays = 4, cycleLengthDays = 15)
        val state = CalendarIndex(items = listOf(start))
        val next = estimateNextPeriod(listOf(start), LocalDate.of(2026, 3, 1))
        assertEquals("2026-01-29", next?.dateKey)
        assertEquals("2026-02-01", next?.endDateKey)
        assertEquals(true, next?.overdue)
        assertEquals(null, state.periodPredictionOn(LocalDate.of(2026, 2, 26)))
    }

    @Test
    fun onlyMissedScheduledHabitDaysAreAutomaticallySkipped() {
        val date = LocalDate.of(2026, 5, 1)
        val habit = HabitCheck(date.toString(), "Stretch", 2, id = 1)
        val state = CalendarIndex(items = listOf(habit))
        val today = date.plusDays(2)

        assertTrue(state.habitOccurrences(date, today = today).single().automaticallySkipped)
        assertTrue(state.habitOccurrences(date.plusDays(1), today = today).isEmpty())
        assertEquals(HabitStatus.UNRECORDED, state.habitOccurrences(today, today = today).single().status)
        val completion = CalendarIndex(listOf(habit), listOf(HabitEntry(1, date.toString(), HabitStatus.COMPLETE)))
        assertEquals(HabitStatus.COMPLETE, completion.habitOccurrences(date, today = today).single().status)
        val cleared = CalendarIndex(listOf(habit), listOf(HabitEntry(1, date.toString(), HabitStatus.UNRECORDED)))
        assertFalse(cleared.habitOccurrences(date, today = today).single().automaticallySkipped)
    }

    @Test
    fun twelveHourPickerHandlesMidnightAndNoon() {
        val timeFormat = AppointmentTimeFormat.TWELVE_HOUR
        assertEquals(11, timeFormat.hourPosition(LocalTime.MIDNIGHT))
        assertEquals(11, timeFormat.hourPosition(LocalTime.NOON))
        assertEquals(LocalTime.MIDNIGHT, timeFormat.fromPicker(11, 0, false))
        assertEquals(LocalTime.NOON, timeFormat.fromPicker(11, 0, true))
        assertEquals(LocalTime.of(17, 24), timeFormat.fromPicker(4, 24, true))
        assertEquals(LocalTime.of(17, 24), AppointmentTimeFormat.TWENTY_FOUR_HOUR.fromPicker(17, 24, false))
    }
}
