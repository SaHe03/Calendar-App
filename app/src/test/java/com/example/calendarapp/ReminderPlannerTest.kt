package com.example.calendarapp

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderPlannerTest {
    private val zone = ZoneId.of("America/New_York")
    private val start = Instant.parse("2026-03-06T00:00:00Z")

    @Test
    fun appointmentsAndTodosGetOneAdvanceAlertAndOneAtTheEvent() {
        val appointment = Appointment("2026-03-08", "Dentist", time = "09:00", id = 1, reminder = EventReminder(24))
        val task = Todo("2026-03-08", "Submit form", id = 2, reminder = TodoReminder(LocalTime.of(12, 30), EventReminder(2)))
        val snapshot = RepositorySnapshot(items = listOf(appointment, task, task.copy(id = 3, isComplete = true),
            appointment.copy(id = 4, reminder = null)))

        val alerts = planReminders(snapshot, start, zone).associate { it.kind to it.trigger }
        assertEquals(
            mapOf(
                ReminderKind.APPOINTMENT_ADVANCE to Instant.parse("2026-03-07T13:00:00Z"),
                ReminderKind.APPOINTMENT_START to Instant.parse("2026-03-08T13:00:00Z"),
                ReminderKind.TODO_ADVANCE to Instant.parse("2026-03-08T14:30:00Z"),
                ReminderKind.TODO_DUE to Instant.parse("2026-03-08T16:30:00Z"),
            ),
            alerts,
        )
        assertEquals(4, planReminders(snapshot, start, zone).size)
    }

    @Test
    fun blankAdvanceOnlySchedulesTheEventAndEditsReplaceItsTime() {
        val item = Appointment("2026-03-08", "Dentist", time = "09:00", id = 1, reminder = EventReminder())
        val previous = planReminders(RepositorySnapshot(items = listOf(item)), start, zone).single()
        val moved = planReminders(RepositorySnapshot(items = listOf(item.copy(time = "10:15"))), start, zone).single()
        assertEquals(ReminderKind.APPOINTMENT_START, moved.kind)
        assertEquals(Instant.parse("2026-03-08T14:15:00Z"), moved.trigger)
        assertTrue(previous.key != moved.key)
        assertTrue(planReminders(RepositorySnapshot(items = listOf(item)), start, zone) { it.key == previous.key }.isEmpty())
    }

    @Test
    fun habitReminderFollowsFrequencyCompletionAndExplicitSkips() {
        val habit = HabitCheck("2026-03-06", "Stretch", 3, id = 1, reminderTime = LocalTime.of(8, 0))
        val history = listOf(
            HabitEntry(habit.id, "2026-03-07", HabitStatus.COMPLETE),
            HabitEntry(habit.id, "2026-03-10", HabitStatus.SKIPPED),
        )
        val snapshot = RepositorySnapshot(items = listOf(habit), habitEntries = history)
        val search = Instant.parse("2026-03-07T00:00:00Z")
        val alert = planReminders(snapshot, search, zone).single()
        assertEquals(Instant.parse("2026-03-13T12:00:00Z"), alert.trigger)
        val next = planReminders(snapshot, search, zone) { it.key == alert.key }.single()
        assertEquals(Instant.parse("2026-03-16T12:00:00Z"), next.trigger)
        val clearedSkip = snapshot.copy(habitEntries = history.dropLast(1))
        assertEquals(Instant.parse("2026-03-10T12:00:00Z"), planReminders(clearedSkip, search, zone).single().trigger)
    }

    @Test
    fun periodReminderUsesTheLatestPredictionThreeLocalDaysAhead() {
        val period = PeriodLog("2026-02-20", PeriodFlowStatus.NORMAL)
        val snapshot = RepositorySnapshot(items = listOf(period), periodRemindersEnabled = true)
        val alert = planReminders(snapshot, start, zone).single()
        assertEquals(ReminderKind.PERIOD, alert.kind)
        assertEquals("2026-03-20", alert.date.toString())
        assertEquals(Instant.parse("2026-03-17T13:00:00Z"), alert.trigger)
        assertTrue(planReminders(snapshot.copy(periodRemindersEnabled = false), start, zone).isEmpty())
        assertTrue(planReminders(snapshot, alert.trigger.plusSeconds(1), zone).isEmpty())
    }
}
