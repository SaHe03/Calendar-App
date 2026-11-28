package com.example.calendarapp

import android.content.Context
import java.time.LocalTime
import java.time.format.DateTimeFormatter

enum class AppointmentTimeFormat(private val formatter: DateTimeFormatter) {
    TWELVE_HOUR(DateTimeFormatter.ofPattern("h:mm a")),
    TWENTY_FOUR_HOUR(DateTimeFormatter.ofPattern("HH:mm"));

    fun hourPosition(time: LocalTime): Int = when (this) {
        TWELVE_HOUR -> (time.hour + 11) % 12
        TWENTY_FOUR_HOUR -> time.hour
    }

    fun fromPicker(hourPosition: Int, minute: Int, isPm: Boolean): LocalTime {
        val hour = when (this) {
            TWELVE_HOUR -> (hourPosition + 1) % 12 + if (isPm) 12 else 0
            TWENTY_FOUR_HOUR -> hourPosition
        }
        return LocalTime.of(hour, minute)
    }

    fun display(storedTime: String): String =
        runCatching { LocalTime.parse(storedTime).format(formatter) }.getOrDefault(storedTime)

    companion object {
        private const val PREFS = "calendar_display"
        private const val USE_24_HOUR = "use_24_hour"

        fun read(context: Context): AppointmentTimeFormat =
            if (preferences(context).getBoolean(USE_24_HOUR, false)) TWENTY_FOUR_HOUR else TWELVE_HOUR

        fun save(context: Context, use24Hour: Boolean) {
            preferences(context).edit().putBoolean(USE_24_HOUR, use24Hour).apply()
        }

        private fun preferences(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }
}
