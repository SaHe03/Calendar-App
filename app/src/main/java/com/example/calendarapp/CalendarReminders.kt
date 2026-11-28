package com.example.calendarapp

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal object CalendarReminders {
    private const val PREFS = "calendar_reminder_runtime"
    private const val SCHEDULED_AT = "scheduled_at"
    private const val SCHEDULED_EXACT = "scheduled_exact"
    private const val DELIVERED_PREFIX = "delivered:"
    private const val PROMPTED = "notification_prompted"
    private const val EVENTS_CHANNEL = "calendar_events"
    private const val HABITS_CHANNEL = "calendar_habits"
    private const val PERIODS_CHANNEL = "calendar_periods"
    private const val GRACE_MILLIS = 6L * 60 * 60 * 1000
    private const val DELIVERY_HISTORY_MILLIS = 31L * 24 * 60 * 60 * 1000

    const val FIRE_ACTION = "com.example.calendarapp.FIRE_REMINDERS"
    const val OPEN_ACTION = "com.example.calendarapp.OPEN_REMINDER"
    const val EXTRA_DESTINATION = "reminder_destination"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val observing = AtomicBoolean()
    private val mutex = Mutex()

    fun start(context: Context) {
        val app = context.applicationContext
        createChannels(app)
        if (!observing.compareAndSet(false, true)) return
        scope.launch {
            CalendarRepositoryProvider.get(app).snapshot.collect { snapshot ->
                if (snapshot.loaded) reconcile(app)
            }
        }
    }

    fun refresh(context: Context) {
        val app = context.applicationContext
        scope.launch { reconcile(app) }
    }

    fun receive(context: Context, result: BroadcastReceiver.PendingResult, systemEvent: Boolean) {
        val app = context.applicationContext
        scope.launch {
            try {
                // Keep within the broadcast receiver's background execution budget.
                withTimeoutOrNull(8_500) { reconcile(app, force = systemEvent) }
            } finally {
                result.finish()
            }
        }
    }

    fun notificationsAllowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun exactAllowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    fun alreadyPrompted(context: Context): Boolean = prefs(context).getBoolean(PROMPTED, false)

    fun markPrompted(context: Context) {
        prefs(context).edit().putBoolean(PROMPTED, true).apply()
    }

    private suspend fun reconcile(context: Context, force: Boolean = false) = mutex.withLock {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val preferences = prefs(context)
        val previousTime = preferences.getLong(SCHEDULED_AT, 0)
        val previousExact = preferences.getBoolean(SCHEDULED_EXACT, false)
        if (!notificationsAllowed(context)) {
            if (previousTime != 0L) {
                alarmManager.cancel(alarmIntent(context))
                preferences.edit().remove(SCHEDULED_AT).remove(SCHEDULED_EXACT).commit()
            }
            return@withLock
        }

        // Always use the latest snapshot, even if a wakeup raced an edit or a list update.
        val snapshot = CalendarRepositoryProvider.get(context).snapshot.first { it.loaded }
        val nowMillis = System.currentTimeMillis()
        val now = Instant.ofEpochMilli(nowMillis)
        val zone = ZoneId.systemDefault()
        val deliveryKeys = preferences.all.filterKeys { it.startsWith(DELIVERED_PREFIX) }.toMutableMap()
        val settings = preferences.edit()
        for ((key, timestamp) in deliveryKeys.toMap()) {
            if (timestamp is Long && timestamp < nowMillis - DELIVERY_HISTORY_MILLIS) {
                settings.remove(key)
                deliveryKeys.remove(key)
            }
        }
        val wasDelivered: (ReminderAlert) -> Boolean = { DELIVERED_PREFIX + it.key in deliveryKeys }

        if (previousTime in 1..nowMillis) {
            val from = Instant.ofEpochMilli(maxOf(previousTime, nowMillis - GRACE_MILLIS))
            val due = planReminders(snapshot, from, zone, wasDelivered)
                .filter { it.trigger <= now && (it.hoursBefore == null || it.eventAt > now) }
                .sortedBy { it.trigger }
            if (due.isNotEmpty()) createChannels(context)
            due.forEach { alert ->
                if (postNotification(context, alert)) {
                    val key = DELIVERED_PREFIX + alert.key
                    deliveryKeys[key] = nowMillis
                    settings.putLong(key, nowMillis)
                }
            }
        }

        // One OS alarm is sufficient regardless of the number of calendar items.
        val next = planReminders(snapshot, now.plusMillis(1), zone, wasDelivered).minOfOrNull { it.trigger.toEpochMilli() }
        val exact = exactAllowed(context)
        when {
            next == null && previousTime != 0L -> {
                alarmManager.cancel(alarmIntent(context))
                settings.remove(SCHEDULED_AT).remove(SCHEDULED_EXACT)
            }
            next != null && (force || next != previousTime || exact != previousExact) -> {
                val operation = alarmIntent(context)
                val scheduledExact = if (exact) {
                    try {
                        alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, operation)
                        true
                    } catch (_: SecurityException) {
                        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, operation)
                        false
                    }
                } else {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, operation)
                    false
                }
                settings.putLong(SCHEDULED_AT, next).putBoolean(SCHEDULED_EXACT, scheduledExact)
            }
        }
        settings.commit()
    }

    private fun alarmIntent(context: Context) = PendingIntent.getBroadcast(
        context, 0, Intent(context, ReminderReceiver::class.java).setAction(FIRE_ACTION),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannels(listOf(
            NotificationChannel(EVENTS_CHANNEL, context.getString(R.string.reminder_channel_events), NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(HABITS_CHANNEL, context.getString(R.string.reminder_channel_habits), NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(PERIODS_CHANNEL, context.getString(R.string.reminder_channel_periods), NotificationManager.IMPORTANCE_DEFAULT).apply {
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            },
        ))
    }

    @SuppressLint("MissingPermission") // Checked immediately before posting; also handle revocation during delivery.
    private fun postNotification(context: Context, alert: ReminderAlert): Boolean {
        if (!notificationsAllowed(context)) return false
        val isPeriod = alert.kind == ReminderKind.PERIOD
        val title = if (isPeriod) context.getString(R.string.reminder_period_title) else alert.title
        val body = when (alert.kind) {
            ReminderKind.APPOINTMENT_ADVANCE, ReminderKind.TODO_ADVANCE -> {
                val time = AppointmentTimeFormat.read(context).display(alert.localTime.toString())
                val date = alert.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
                context.getString(R.string.reminder_advance_body, date, time)
            }
            ReminderKind.APPOINTMENT_START -> context.getString(R.string.reminder_appointment_now)
            ReminderKind.TODO_DUE -> context.getString(R.string.reminder_todo_due)
            ReminderKind.HABIT -> context.getString(R.string.reminder_habit_due)
            ReminderKind.PERIOD -> context.getString(R.string.reminder_period_body)
        }
        val (channel, destination) = when (alert.kind) {
            ReminderKind.APPOINTMENT_START, ReminderKind.APPOINTMENT_ADVANCE -> EVENTS_CHANNEL to R.id.nav_appointments
            ReminderKind.TODO_DUE, ReminderKind.TODO_ADVANCE -> EVENTS_CHANNEL to R.id.nav_todo
            ReminderKind.HABIT -> HABITS_CHANNEL to R.id.nav_habits
            ReminderKind.PERIOD -> PERIODS_CHANNEL to R.id.nav_periods
        }
        val tap = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java)
                .setAction(OPEN_ACTION)
                .setData(Uri.Builder().scheme("calendarapp").authority("reminder").appendPath(alert.key).build())
                .putExtra(EXTRA_DESTINATION, destination)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_calendar_reminder)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(if (isPeriod) NotificationCompat.VISIBILITY_SECRET else NotificationCompat.VISIBILITY_PRIVATE)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(alert.key, 1, notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }
}
