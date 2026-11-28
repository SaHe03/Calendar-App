package com.example.calendarapp

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.LocalDate
import java.time.LocalTime
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

interface CalendarRepository {
    val snapshot: Flow<RepositorySnapshot>
    suspend fun add(item: CalendarItem)
    suspend fun update(item: CalendarItem)
    suspend fun delete(itemId: Long)
    suspend fun setHabitStatus(habitId: Long, dateKey: String, status: HabitStatus)
    suspend fun setPeriodRetentionMonths(months: Int)
    suspend fun setPeriodRemindersEnabled(enabled: Boolean)
}

/** Used by local unit tests; production uses [SqliteCalendarRepository]. */
class InMemoryCalendarRepository(initial: RepositorySnapshot = RepositorySnapshot()) : CalendarRepository {
    private val nextId = AtomicLong((initial.items.maxOfOrNull { it.id } ?: 0) + 1)
    private val stored = MutableStateFlow(initial)
    override val snapshot: Flow<RepositorySnapshot> = stored.asStateFlow()

    override suspend fun add(item: CalendarItem) {
        val saved = if (item.id == 0L) item.withId(nextId.getAndIncrement()) else item
        stored.update { it.copy(items = it.items + saved) }
    }

    override suspend fun update(item: CalendarItem) {
        stored.update { state -> state.copy(items = state.items.map { if (it.id == item.id) item else it }) }
    }

    override suspend fun delete(itemId: Long) {
        stored.update { state ->
            state.copy(
                items = state.items.filterNot { it.id == itemId },
                habitEntries = state.habitEntries.filterNot { it.habitId == itemId },
            )
        }
    }

    override suspend fun setHabitStatus(habitId: Long, dateKey: String, status: HabitStatus) {
        stored.update { state ->
            val remaining = state.habitEntries.filterNot { it.habitId == habitId && it.dateKey == dateKey }
            state.copy(habitEntries = remaining + HabitEntry(habitId, dateKey, status))
        }
    }

    override suspend fun setPeriodRetentionMonths(months: Int) {
        val cutoff = LocalDate.now().minusMonths(months.toLong())
        stored.update { state ->
            state.copy(
                periodRetentionMonths = months,
                items = state.items.filterNot { it is PeriodLog && LocalDate.parse(it.dateKey).isBefore(cutoff) },
            )
        }
    }

    override suspend fun setPeriodRemindersEnabled(enabled: Boolean) {
        stored.update { it.copy(periodRemindersEnabled = enabled) }
    }
}

class SqliteCalendarRepository(context: Context) : CalendarRepository {
    private val database = CalendarDatabase(context.applicationContext)
    private val state = MutableStateFlow(RepositorySnapshot(loaded = false))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    override val snapshot: Flow<RepositorySnapshot> = state.asStateFlow()

    init {
        scope.launch {
            mutex.withLock {
                prunePeriods(database.writableDatabase)
                refreshLocked(database.readableDatabase)
            }
        }
    }

    override suspend fun add(item: CalendarItem) = mutate { db ->
        require(item !is HabitOccurrence && item !is PeriodPrediction)
        db.insertOrThrow(ITEMS, null, item.toValues())
    }

    override suspend fun update(item: CalendarItem) = mutate { db ->
        require(item.id > 0 && item !is HabitOccurrence && item !is PeriodPrediction)
        db.update(ITEMS, item.toValues(), "id = ?", arrayOf(item.id.toString()))
    }

    override suspend fun delete(itemId: Long) = mutate { db ->
        db.delete(ITEMS, "id = ?", arrayOf(itemId.toString()))
    }

    override suspend fun setHabitStatus(habitId: Long, dateKey: String, status: HabitStatus) = mutate { db ->
        db.insertWithOnConflict(
            HABIT_HISTORY,
            null,
            ContentValues().apply {
                put("habit_id", habitId)
                put("date_key", dateKey)
                put("status", status.name)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    override suspend fun setPeriodRetentionMonths(months: Int) = mutate { db ->
        require(months == 12 || months == 24)
        db.insertWithOnConflict(
            SETTINGS,
            null,
            ContentValues().apply { put("key", RETENTION_KEY); put("value", months.toString()) },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        prunePeriods(db, months)
    }

    override suspend fun setPeriodRemindersEnabled(enabled: Boolean) = mutate { db ->
        db.insertWithOnConflict(
            SETTINGS,
            null,
            ContentValues().apply { put("key", PERIOD_REMINDERS_KEY); put("value", if (enabled) "1" else "0") },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private suspend fun mutate(block: (SQLiteDatabase) -> Unit) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val db = database.writableDatabase
            db.beginTransaction()
            try {
                block(db)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            refreshLocked(db)
        }
    }

    private fun refreshLocked(db: SQLiteDatabase) {
        val items = buildList {
            db.query(ITEMS, null, null, null, null, null, "date_key ASC, time_value ASC, id ASC").use { cursor ->
                val reminderEnabledColumn = cursor.getColumnIndexOrThrow("reminder_enabled")
                val reminderTimeColumn = cursor.getColumnIndexOrThrow("reminder_time")
                val hoursBeforeColumn = cursor.getColumnIndexOrThrow("reminder_hours_before")
                while (cursor.moveToNext()) {
                    val id = cursor.long("id")
                    val type = cursor.string("type")
                    val date = cursor.string("date_key")
                    val title = cursor.string("title")
                    val notes = cursor.string("notes")
                    val firstInt = cursor.int("first_int")
                    val secondInt = cursor.int("second_int")
                    val reminderEnabled = cursor.getInt(reminderEnabledColumn) == 1
                    when (type) {
                        TYPE_APPOINTMENT -> add(Appointment(
                            date, title, notes, cursor.string("time_value"), id = id,
                            reminder = if (reminderEnabled) EventReminder(cursor.getInt(hoursBeforeColumn).takeIf { it > 0 }) else null,
                        ))
                        TYPE_PERIOD -> add(
                            PeriodLog(
                                date, PeriodFlowStatus.valueOf(cursor.string("status")), notes,
                                firstInt, secondInt, id,
                                startsCycle = cursor.int("starts_cycle") == 1,
                                loggedDays = cursor.int("logged_days"),
                            ),
                        )
                        TYPE_HABIT -> add(HabitCheck(
                            date, title, firstInt, notes = notes, id = id,
                            reminderTime = if (reminderEnabled) LocalTime.parse(cursor.getString(reminderTimeColumn)) else null,
                        ))
                        TYPE_TODO -> add(Todo(
                            date, title, notes, cursor.int("completed") == 1, id,
                            reminder = if (reminderEnabled) TodoReminder(
                                LocalTime.parse(cursor.getString(reminderTimeColumn)),
                                EventReminder(cursor.getInt(hoursBeforeColumn).takeIf { it > 0 }),
                            ) else null,
                        ))
                    }
                }
            }
        }
        val history = buildList {
            db.query(HABIT_HISTORY, null, null, null, null, null, "date_key ASC").use { cursor ->
                while (cursor.moveToNext()) add(HabitEntry(cursor.long("habit_id"), cursor.string("date_key"), HabitStatus.valueOf(cursor.string("status"))))
            }
        }
        state.value = RepositorySnapshot(
            items, history, readRetention(db), periodRemindersEnabled = readSetting(db, PERIOD_REMINDERS_KEY) == "1",
        )
    }

    private fun prunePeriods(db: SQLiteDatabase, months: Int = readRetention(db)) {
        val cutoff = LocalDate.now().minusMonths(months.toLong()).toString()
        db.delete(ITEMS, "type = ? AND date_key < ?", arrayOf(TYPE_PERIOD, cutoff))
    }

    private fun readRetention(db: SQLiteDatabase): Int = readSetting(db, RETENTION_KEY)?.toIntOrNull() ?: 24

    private fun readSetting(db: SQLiteDatabase, key: String): String? = db.query(
        SETTINGS, arrayOf("value"), "key = ?", arrayOf(key), null, null, null,
    ).use { if (it.moveToFirst()) it.getString(0) else null }

    private class CalendarDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {
        override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)
        override fun onCreate(db: SQLiteDatabase) = createSchema(db)
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE $ITEMS ADD COLUMN starts_cycle INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE $ITEMS ADD COLUMN logged_days INTEGER NOT NULL DEFAULT 1")
                db.execSQL("UPDATE $ITEMS SET logged_days = first_int WHERE type = ?", arrayOf(TYPE_PERIOD))
            }
            if (oldVersion < 3) {
                db.execSQL("ALTER TABLE $ITEMS ADD COLUMN reminder_enabled INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE $ITEMS ADD COLUMN reminder_time TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE $ITEMS ADD COLUMN reminder_hours_before INTEGER NOT NULL DEFAULT 0")
            }
        }

        private fun createSchema(db: SQLiteDatabase) {
            db.execSQL(
                """CREATE TABLE IF NOT EXISTS $ITEMS (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    type TEXT NOT NULL,
                    date_key TEXT NOT NULL,
                    title TEXT NOT NULL DEFAULT '',
                    notes TEXT NOT NULL DEFAULT '',
                    time_value TEXT NOT NULL DEFAULT '',
                    status TEXT NOT NULL DEFAULT '',
                    first_int INTEGER NOT NULL DEFAULT 0,
                    second_int INTEGER NOT NULL DEFAULT 0,
                    completed INTEGER NOT NULL DEFAULT 0,
                    starts_cycle INTEGER NOT NULL DEFAULT 1,
                    logged_days INTEGER NOT NULL DEFAULT 1,
                    reminder_enabled INTEGER NOT NULL DEFAULT 0,
                    reminder_time TEXT NOT NULL DEFAULT '',
                    reminder_hours_before INTEGER NOT NULL DEFAULT 0
                )""".trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS item_date_index ON $ITEMS(date_key)")
            db.execSQL(
                """CREATE TABLE IF NOT EXISTS $HABIT_HISTORY (
                    habit_id INTEGER NOT NULL,
                    date_key TEXT NOT NULL,
                    status TEXT NOT NULL,
                    PRIMARY KEY(habit_id, date_key),
                    FOREIGN KEY(habit_id) REFERENCES $ITEMS(id) ON DELETE CASCADE
                )""".trimIndent(),
            )
            db.execSQL("CREATE TABLE IF NOT EXISTS $SETTINGS (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            db.execSQL("INSERT OR IGNORE INTO $SETTINGS(key, value) VALUES('$RETENTION_KEY', '24')")
        }
    }

    private fun CalendarItem.toValues() = ContentValues().apply {
        put("date_key", dateKey)
        when (this@toValues) {
            is Appointment -> {
                put("type", TYPE_APPOINTMENT); put("title", title); put("notes", notes); put("time_value", time)
                writeReminder(reminder != null, null, reminder?.hoursBefore)
            }
            is PeriodLog -> {
                put("type", TYPE_PERIOD)
                put("status", flow.name)
                put("notes", notes)
                put("first_int", durationDays)
                put("second_int", cycleLengthDays)
                put("starts_cycle", if (startsCycle) 1 else 0)
                put("logged_days", loggedDays)
            }
            is HabitCheck -> {
                put("type", TYPE_HABIT); put("title", habitName); put("notes", notes); put("first_int", frequency)
                writeReminder(reminderTime != null, reminderTime, null)
            }
            is Todo -> {
                put("type", TYPE_TODO); put("title", title); put("notes", notes); put("completed", if (isComplete) 1 else 0)
                writeReminder(reminder != null, reminder?.time, reminder?.event?.hoursBefore)
            }
            is HabitOccurrence, is PeriodPrediction -> error("Derived rows are not stored")
        }
    }

    private fun ContentValues.writeReminder(enabled: Boolean, time: LocalTime?, hoursBefore: Int?) {
        put("reminder_enabled", if (enabled) 1 else 0)
        put("reminder_time", time?.toString().orEmpty())
        put("reminder_hours_before", hoursBefore ?: 0)
    }

    private fun android.database.Cursor.string(name: String) = getString(getColumnIndexOrThrow(name))
    private fun android.database.Cursor.int(name: String) = getInt(getColumnIndexOrThrow(name))
    private fun android.database.Cursor.long(name: String) = getLong(getColumnIndexOrThrow(name))

    private companion object {
        const val DB_NAME = "calendar_app.db"
        const val DB_VERSION = 3
        const val ITEMS = "calendar_items"
        const val HABIT_HISTORY = "habit_history"
        const val SETTINGS = "settings"
        const val RETENTION_KEY = "period_retention_months"
        const val PERIOD_REMINDERS_KEY = "period_reminders_enabled"
        const val TYPE_APPOINTMENT = "appointment"
        const val TYPE_PERIOD = "period"
        const val TYPE_HABIT = "habit"
        const val TYPE_TODO = "todo"
    }
}

object CalendarRepositoryProvider {
    @Volatile private var instance: CalendarRepository? = null
    fun get(context: Context): CalendarRepository = instance ?: synchronized(this) {
        instance ?: SqliteCalendarRepository(context).also { instance = it }
    }
    val repository: CalendarRepository get() = checkNotNull(instance) { "Repository must be initialized by MainActivity" }
}

private fun CalendarItem.withId(id: Long): CalendarItem = when (this) {
    is Appointment -> copy(id = id)
    is HabitCheck -> copy(id = id)
    is PeriodLog -> copy(id = id)
    is Todo -> copy(id = id)
    is HabitOccurrence, is PeriodPrediction -> error("Derived rows cannot be assigned stored IDs")
}
