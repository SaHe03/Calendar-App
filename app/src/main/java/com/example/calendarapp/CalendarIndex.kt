package com.example.calendarapp

import java.time.LocalDate

/** Record lookups shared across selections and month scrolls for one database snapshot. */
class CalendarIndex(
    val items: List<CalendarItem> = emptyList(),
    habitEntries: List<HabitEntry> = emptyList(),
    private val today: LocalDate = LocalDate.now(),
) {
    val itemsById = items.associateBy { it.id }
    val appointments = items.filterIsInstance<Appointment>().sortedWith(compareBy({ it.dateKey }, { it.time }))
    val todos = items.filterIsInstance<Todo>().sortedWith(
        compareBy<Todo> { it.isComplete }.thenBy { it.dateKey }.thenBy { it.title.lowercase() },
    )
    val periods = items.filterIsInstance<PeriodLog>().sortedByDescending { it.dateKey }
    val cycleStarts = periods.filter { it.startsCycle }

    private val appointmentsByDate = appointments.groupBy { it.dateKey }
    private val todosByDate = todos.groupBy { it.dateKey }
    private val periodEntries = periods.groupBy { it.dateKey }.mapValues { (_, logs) -> logs.first() }
    private val coveredPeriodDates = buildMap {
        // A direct daily log takes precedence over a range. For overlapping ranges,
        // the most recent start wins, matching the previous calendar behavior.
        periods.filter { it.loggedDays > 1 }.forEach { log ->
            val start = LocalDate.parse(log.dateKey)
            repeat(log.loggedDays) { offset -> putIfAbsent(start.plusDays(offset.toLong()), log) }
        }
    }
    private val prediction = estimateNextPeriod(cycleStarts, today)
    private val predictedStart = prediction?.let { LocalDate.parse(it.dateKey) }
    private val predictedEnd = prediction?.let { LocalDate.parse(it.endDateKey) }
    private val habitTimelines = habitEntries.groupBy { it.habitId }.let { groupedEntries ->
        items.filterIsInstance<HabitCheck>()
            .sortedBy { it.habitName.lowercase() }
            .map { habit -> HabitTimeline(habit, groupedEntries[habit.id].orEmpty()) }
    }

    fun hasPeriodEntry(dateKey: String) = dateKey in periodEntries

    fun loggedPeriodOn(date: LocalDate): PeriodLog? = periodEntries[date.toString()] ?: coveredPeriodDates[date]

    fun periodPredictionOn(date: LocalDate): PeriodPrediction? {
        val start = predictedStart ?: return null
        val end = checkNotNull(predictedEnd)
        return prediction.takeIf { date in start..end }
    }

    fun periodSummaryOn(date: LocalDate): CalendarItem? =
        (loggedPeriodOn(date)?.copy(displayDateKey = date.toString())
            ?: periodPredictionOn(date)?.copy(displayDateKey = date.toString()))

    fun habitOccurrences(
        date: LocalDate,
        includeOverdue: Boolean = true,
        today: LocalDate = this.today,
    ): List<HabitOccurrence> {
        val dateKey = date.toString()
        return habitTimelines.mapNotNull { it.occurrenceOn(date, dateKey, today, includeOverdue) }
    }

    fun agendaOn(date: LocalDate): CalendarDayAgenda {
        val key = date.toString()
        return CalendarDayAgenda(
            appointments = appointmentsByDate[key].orEmpty(),
            period = periodSummaryOn(date),
            habits = habitOccurrences(date),
            todos = todosByDate[key].orEmpty(),
        )
    }

    fun markersOn(date: LocalDate): CalendarDayMarkers {
        val key = date.toString()
        val actual = loggedPeriodOn(date)
        val habitMarkers = habitOccurrences(date, includeOverdue = false).mapNotNull { occurrence ->
            occurrence.status.takeIf { it != HabitStatus.UNRECORDED || occurrence.isExpected }
        }
        return CalendarDayMarkers(
            hasAppointment = key in appointmentsByDate,
            periodFlow = actual?.flow,
            hasPredictedPeriod = actual == null && periodPredictionOn(date) != null,
            habitStatuses = habitMarkers,
            hasTodo = key in todosByDate,
        )
    }
}

data class CalendarDayAgenda(
    val appointments: List<Appointment> = emptyList(),
    val period: CalendarItem? = null,
    val habits: List<HabitOccurrence> = emptyList(),
    val todos: List<Todo> = emptyList(),
) {
    val items: List<CalendarItem> = buildList {
        addAll(appointments)
        period?.let(::add)
        addAll(habits)
        addAll(todos)
    }
}

internal class HabitTimeline(private val habit: HabitCheck, history: List<HabitEntry>) {
    private val entries = history.sortedBy { it.dateKey }
    private val completionDays = entries.asSequence()
        .filter { it.status == HabitStatus.COMPLETE }
        .map { LocalDate.parse(it.dateKey).toEpochDay() }
        .toList().toLongArray()
    private val start = LocalDate.parse(habit.dateKey)
    private val frequency = habit.frequency.coerceAtLeast(1).toLong()
    private val nextExpectedDate = completionDays.lastOrNull()
        ?.let { LocalDate.ofEpochDay(it + frequency) } ?: start

    fun occurrenceOn(date: LocalDate, dateKey: String, today: LocalDate, includeOverdue: Boolean): HabitOccurrence? {
        val entryIndex = entries.binarySearchBy(dateKey) { it.dateKey }
        val entry = entries.getOrNull(entryIndex)
        val isScheduled = isScheduledOn(date)
        val overdue = includeOverdue && date == today && nextExpectedDate.isBefore(date)
        if (entry == null && !isScheduled && !overdue) return null

        val automaticallySkipped = isScheduled && date.isBefore(today) && entry == null
        val status = entry?.status ?: if (automaticallySkipped) HabitStatus.SKIPPED else HabitStatus.UNRECORDED
        return HabitOccurrence(
            habit = habit,
            dateKey = dateKey,
            status = status,
            expectedDateKey = if (isScheduled) dateKey else nextExpectedDate.toString(),
            isExpected = status == HabitStatus.UNRECORDED && (overdue || (isScheduled && !date.isBefore(today))),
            automaticallySkipped = automaticallySkipped,
        )
    }

    private fun isScheduledOn(date: LocalDate): Boolean {
        val day = date.toEpochDay()
        val completionIndex = completionDays.binarySearch(day)
        // A logged completion is displayed from history instead of as a prediction.
        if (completionIndex >= 0) return false
        val previousCompletion = -completionIndex - 2
        val anchor = completionDays.getOrNull(previousCompletion) ?: start.toEpochDay()
        return day >= anchor && (day - anchor) % frequency == 0L
    }

    fun nextPendingDate(from: LocalDate): LocalDate {
        var day = from.toEpochDay()
        while (true) {
            val found = completionDays.binarySearch(day)
            val previous = if (found >= 0) found else -found - 2
            val anchor = completionDays.getOrNull(previous) ?: start.toEpochDay()
            val earliest = maxOf(day, if (previous >= 0) anchor + frequency else anchor)
            val candidate = earliest + (frequency - (earliest - anchor) % frequency) % frequency

            val nextCompletion = completionDays.getOrNull(previous + 1)
            if (nextCompletion != null && nextCompletion <= candidate) {
                day = nextCompletion
                continue
            }
            val date = LocalDate.ofEpochDay(candidate)
            val entry = entries.getOrNull(entries.binarySearchBy(date.toString()) { it.dateKey })
            if (entry?.status != HabitStatus.SKIPPED) return date
            day = candidate + 1
        }
    }
}
