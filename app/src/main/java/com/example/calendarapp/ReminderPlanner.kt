package com.example.calendarapp

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

internal enum class ReminderKind { APPOINTMENT_ADVANCE, APPOINTMENT_START, TODO_ADVANCE, TODO_DUE, HABIT, PERIOD }

internal data class ReminderAlert(
    val kind: ReminderKind,
    val itemId: Long,
    val title: String,
    val date: LocalDate,
    val localTime: LocalTime,
    val trigger: Instant,
    val eventAt: Instant = trigger,
    val hoursBefore: Int? = null,
) {
    // Local date and time make delivery identity stable when the device changes time zones.
    val key: String get() = "${kind.name}:$itemId:$date:$localTime:${hoursBefore ?: 0}"
}

/** Produces upcoming one-shot alerts. A habit contributes only its next eligible occurrence. */
internal fun planReminders(
    snapshot: RepositorySnapshot,
    from: Instant,
    zone: ZoneId,
    wasDelivered: (ReminderAlert) -> Boolean = { false },
): List<ReminderAlert> = buildList {
    val histories by lazy { snapshot.habitEntries.groupBy { it.habitId } }
    for (item in snapshot.items) {
        when (item) {
            is Appointment -> {
                val settings = item.reminder ?: continue
                val time = LocalTime.parse(item.time)
                addAll(eventAlerts(item, item.title, time, settings, zone, ReminderKind.APPOINTMENT_START, ReminderKind.APPOINTMENT_ADVANCE))
            }
            is Todo -> {
                val settings = item.reminder ?: continue
                if (item.isComplete) continue
                addAll(eventAlerts(item, item.title, settings.time, settings.event, zone, ReminderKind.TODO_DUE, ReminderKind.TODO_ADVANCE))
            }
            is HabitCheck -> {
                val time = item.reminderTime ?: continue
                val timeline = HabitTimeline(item, histories[item.id].orEmpty())
                var searchDate = from.atZone(zone).toLocalDate()
                while (true) {
                    val date = timeline.nextPendingDate(searchDate)
                    val alert = ReminderAlert(ReminderKind.HABIT, item.id, item.habitName, date, time, date.atTime(time).atZone(zone).toInstant())
                    if (alert.trigger >= from && !wasDelivered(alert)) {
                        add(alert)
                        break
                    }
                    searchDate = date.plusDays(1)
                }
            }
            else -> Unit
        }
    }

    if (snapshot.periodRemindersEnabled) {
        val today = from.atZone(zone).toLocalDate()
        val estimate = estimateNextPeriod(snapshot.items.filterIsInstance<PeriodLog>(), today)
        if (estimate != null) {
            val date = LocalDate.parse(estimate.dateKey)
            val morning = LocalTime.of(9, 0)
            val trigger = date.minusDays(3).atTime(morning).atZone(zone).toInstant()
            add(ReminderAlert(ReminderKind.PERIOD, 0, "", date, morning, trigger,
                eventAt = date.atStartOfDay(zone).toInstant()))
        }
    }
}.filter { it.trigger >= from && !wasDelivered(it) }

private fun eventAlerts(
    item: CalendarItem,
    title: String,
    time: LocalTime,
    settings: EventReminder,
    zone: ZoneId,
    dueKind: ReminderKind,
    advanceKind: ReminderKind,
): List<ReminderAlert> {
    val date = LocalDate.parse(item.dateKey)
    val event = date.atTime(time).atZone(zone).toInstant()
    return buildList {
        add(ReminderAlert(dueKind, item.id, title, date, time, event))
        settings.hoursBefore?.takeIf { it > 0 }?.let { hours ->
            add(ReminderAlert(advanceKind, item.id, title, date, time, event.minus(hours.toLong(), ChronoUnit.HOURS), event, hours))
        }
    }
}
