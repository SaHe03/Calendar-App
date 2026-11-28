package com.example.calendarapp

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.action.ViewActions.typeText
import androidx.test.espresso.matcher.ViewMatchers.isDescendantOfA
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.hamcrest.Matchers.allOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReminderDeliveryTest {
    @Test
    fun upgradingVersionTwoKeepsRecordsAndLeavesRemindersOff() = runBlocking {
        val context = testContext()
        val file = File.createTempFile("reminder_migration_", ".db", context.cacheDir)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("""
                CREATE TABLE calendar_items (
                    id INTEGER PRIMARY KEY AUTOINCREMENT, type TEXT NOT NULL, date_key TEXT NOT NULL,
                    title TEXT NOT NULL DEFAULT '', notes TEXT NOT NULL DEFAULT '', time_value TEXT NOT NULL DEFAULT '',
                    status TEXT NOT NULL DEFAULT '', first_int INTEGER NOT NULL DEFAULT 0, second_int INTEGER NOT NULL DEFAULT 0,
                    completed INTEGER NOT NULL DEFAULT 0, starts_cycle INTEGER NOT NULL DEFAULT 1, logged_days INTEGER NOT NULL DEFAULT 1
                )
            """.trimIndent())
            db.execSQL("CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            db.execSQL("CREATE TABLE habit_history (habit_id INTEGER, date_key TEXT, status TEXT, PRIMARY KEY(habit_id, date_key))")
            db.execSQL("INSERT INTO calendar_items(type,date_key,title,time_value) VALUES('appointment','2026-11-27','Existing appointment','18:00')")
            db.version = 2
        }
        val wrapped = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getDatabasePath(name: String): File = file
        }
        val upgraded = withTimeout(5_000) { SqliteCalendarRepository(wrapped).snapshot.first { it.loaded } }
        val appointment = upgraded.items.filterIsInstance<Appointment>().single()
        assertEquals("Existing appointment", appointment.title)
        assertEquals("18:00", appointment.time)
        assertEquals(null, appointment.reminder)
        assertEquals(false, upgraded.periodRemindersEnabled)
    }

    @Test
    fun appointmentEditorSavesOneAdvanceReminder() = runBlocking {
        val context = testContext()
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                context.packageName, Manifest.permission.POST_NOTIFICATIONS,
            )
        }
        val repository = CalendarRepositoryProvider.get(context)
        val title = "Editor reminder ${System.nanoTime()}"
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                onView(allOf(withId(R.id.nav_appointments), isDescendantOfA(withId(R.id.bottomNavigation)))).perform(click())
                onView(withId(R.id.addApptButton)).perform(click())
                onView(withId(R.id.appointmentTitleInput)).perform(typeText(title))
                closeSoftKeyboard()
                onView(withId(R.id.reminderSwitch)).perform(scrollTo(), click())
                onView(withId(R.id.reminderAdvanceHours)).perform(scrollTo(), typeText("2"))
                closeSoftKeyboard()
                onView(withId(R.id.addApptConfirmButton)).perform(scrollTo(), click())
                val stored = withTimeout(5_000) {
                    repository.snapshot.first { snapshot ->
                        snapshot.items.filterIsInstance<Appointment>().any { it.title == title }
                    }.items.filterIsInstance<Appointment>().first { it.title == title }
                }
                assertEquals(EventReminder(2), stored.reminder)
            }
        } finally {
            repository.snapshot.first().items.filterIsInstance<Appointment>()
                .filter { it.title == title }.forEach { repository.delete(it.id) }
        }
    }

    @Test
    fun diskRoundTripPreservesReminderSettings() = runBlocking {
        val context = testContext()
        val source = CalendarRepositoryProvider.get(context)
        val suffix = System.nanoTime()
        val date = LocalDateTime.now().plusDays(3).toLocalDate().toString()
        val appointment = Appointment(date, "Reminder appointment $suffix", time = "18:00", reminder = EventReminder(2))
        val habit = HabitCheck(date, "Reminder habit $suffix", 3, reminderTime = LocalTime.of(8, 15))
        val todo = Todo(date, "Reminder task $suffix", reminder = TodoReminder(LocalTime.of(12, 30), EventReminder(4)))
        val periodWasEnabled = withTimeout(5_000) { source.snapshot.first { it.loaded } }.periodRemindersEnabled
        try {
            source.add(appointment)
            source.add(habit)
            source.add(todo)
            source.setPeriodRemindersEnabled(true)
            val snapshot = withTimeout(5_000) { SqliteCalendarRepository(context).snapshot.first { it.loaded } }
            assertEquals(appointment.reminder, snapshot.items.filterIsInstance<Appointment>().first { it.title == appointment.title }.reminder)
            assertEquals(habit.reminderTime, snapshot.items.filterIsInstance<HabitCheck>().first { it.habitName == habit.habitName }.reminderTime)
            assertEquals(todo.reminder, snapshot.items.filterIsInstance<Todo>().first { it.title == todo.title }.reminder)
            assertTrue(snapshot.periodRemindersEnabled)
        } finally {
            source.setPeriodRemindersEnabled(periodWasEnabled)
            source.snapshot.first().items.filter { item ->
                when (item) {
                    is Appointment -> item.title == appointment.title
                    is HabitCheck -> item.habitName == habit.habitName
                    is Todo -> item.title == todo.title
                    else -> false
                }
            }.forEach { source.delete(it.id) }
        }
    }

    @Test
    fun androidPostsAnAlarmAfterTheActivityCloses() = runBlocking {
        val context = testContext()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        if (Build.VERSION.SDK_INT >= 33) {
            automation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        if (Build.VERSION.SDK_INT >= 31) {
            val command = "appops set ${context.packageName} SCHEDULE_EXACT_ALARM allow"
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { it.readBytes() }
        }
        assertTrue(CalendarReminders.notificationsAllowed(context))
        assertTrue(CalendarReminders.exactAllowed(context))

        val repository = CalendarRepositoryProvider.get(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val title = "Closed-screen appointment ${System.nanoTime()}"
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val time = LocalDateTime.now().plusSeconds(10).withNano(0)
                repository.add(Appointment(time.toLocalDate().toString(), title, time = time.toLocalTime().toString(), reminder = EventReminder()))
                val at = time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                val schedule = context.getSharedPreferences("calendar_reminder_runtime", Context.MODE_PRIVATE)
                withTimeout(5_000) {
                    while (schedule.getLong("scheduled_at", 0) != at) delay(25)
                }
            }
            withTimeout(25_000) {
                while (manager.activeNotifications.none { it.notification.extras.getCharSequence(Notification.EXTRA_TITLE) == title }) {
                    delay(100)
                }
            }
            assertEquals(1, manager.activeNotifications.count { it.notification.extras.getCharSequence(Notification.EXTRA_TITLE) == title })
        } finally {
            repository.snapshot.first().items.filterIsInstance<Appointment>()
                .filter { it.title == title }.forEach { repository.delete(it.id) }
            manager.activeNotifications.filter { it.notification.extras.getCharSequence(Notification.EXTRA_TITLE) == title }
                .forEach { manager.cancel(it.tag, it.id) }
        }
    }

    private fun testContext(): Context {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue(context.packageName == "com.example.calendarapp.verification")
        return context
    }
}
