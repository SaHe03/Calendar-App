package com.example.calendarapp

import java.time.LocalTime

/** A non-null configuration always includes a reminder at the event time. */
data class EventReminder(val hoursBefore: Int? = null)
data class TodoReminder(val time: LocalTime, val event: EventReminder = EventReminder())

data class Appointment(
    override val dateKey: String,
    val title: String,
    val notes: String = "",
    /** Normalized 24-hour value (HH:mm). */
    val time: String,
    val meridiem: String = "",
    override val id: Long = 0,
    val reminder: EventReminder? = null,
) : CalendarItem

enum class HabitStatus { COMPLETE, SKIPPED, UNRECORDED }

/** A habit definition. Its dateKey is the user's chosen start date. */
data class HabitCheck(
    override val dateKey: String,
    val habitName: String,
    val frequency: Int,
    val currentStatus: HabitStatus = HabitStatus.UNRECORDED,
    val notes: String = "",
    override val id: Long = 0,
    val reminderTime: LocalTime? = null,
) : CalendarItem

data class HabitEntry(val habitId: Long, val dateKey: String, val status: HabitStatus)

/** A date-specific row derived from a habit definition and its stored history. */
data class HabitOccurrence(
    val habit: HabitCheck,
    override val dateKey: String,
    val status: HabitStatus,
    val expectedDateKey: String,
    val isExpected: Boolean,
    val automaticallySkipped: Boolean = false,
) : CalendarItem {
    override val id: Long = -(habit.id * 10_000_000L + dateKey.hashCode().toLong().absoluteValue)
}

enum class PeriodFlowStatus { SPOTTY, NORMAL, HEAVY, FLOODING }

data class PeriodLog(
    override val dateKey: String,
    val flow: PeriodFlowStatus,
    val notes: String = "",
    val durationDays: Int = 5,
    val cycleLengthDays: Int = 28,
    override val id: Long = 0,
    val startsCycle: Boolean = true,
    val loggedDays: Int = 1,
    val displayDateKey: String = dateKey,
) : CalendarItem

data class PeriodPrediction(
    override val dateKey: String,
    val endDateKey: String,
    val overdue: Boolean,
    override val id: Long,
    val displayDateKey: String = dateKey,
) : CalendarItem

data class Todo(
    override val dateKey: String,
    val title: String,
    val notes: String = "",
    val isComplete: Boolean = false,
    override val id: Long = 0,
    val reminder: TodoReminder? = null,
) : CalendarItem

data class RepositorySnapshot(
    val items: List<CalendarItem> = emptyList(),
    val habitEntries: List<HabitEntry> = emptyList(),
    val periodRetentionMonths: Int = 24,
    val loaded: Boolean = true,
    val periodRemindersEnabled: Boolean = false,
)

private val Long.absoluteValue: Long get() = if (this == Long.MIN_VALUE) Long.MAX_VALUE else kotlin.math.abs(this)
