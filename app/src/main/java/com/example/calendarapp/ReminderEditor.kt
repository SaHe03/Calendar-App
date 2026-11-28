package com.example.calendarapp

import android.app.TimePickerDialog
import androidx.core.view.isVisible
import com.example.calendarapp.databinding.ReminderFieldsBinding
import java.time.LocalTime

internal class ReminderEditor(
    private val binding: ReminderFieldsBinding,
    private val timeLabel: Int? = null,
    private val allowsAdvance: Boolean = false,
) {
    private val context get() = binding.root.context
    val enabled: Boolean get() = binding.reminderSwitch.isChecked
    var time: LocalTime? = null
        private set
    val event: EventReminder? get() = if (enabled) EventReminder(readHours()) else null

    init {
        binding.reminderSwitch.setOnCheckedChangeListener { _, _ -> updateVisibility() }
        binding.reminderTimeButton.setOnClickListener {
            val current = time ?: LocalTime.of(9, 0)
            val use24Hour = AppointmentTimeFormat.read(context) == AppointmentTimeFormat.TWENTY_FOUR_HOUR
            TimePickerDialog(context, { _, hour, minute ->
                time = LocalTime.of(hour, minute)
                binding.reminderTimeButton.error = null
                updateTimeLabel()
            }, current.hour, current.minute, use24Hour).show()
        }
    }

    fun bind(enabled: Boolean, time: LocalTime? = null, hoursBefore: Int? = null) {
        this.time = time
        binding.reminderTimeButton.error = null
        binding.reminderAdvanceHours.error = null
        binding.reminderAdvanceHours.setText(hoursBefore?.toString().orEmpty())
        binding.reminderSwitch.isChecked = enabled
        updateTimeLabel()
        updateVisibility()
    }

    fun validate(): Boolean {
        if (!enabled) return true
        if (timeLabel != null && time == null) {
            binding.reminderTimeButton.error = context.getString(R.string.reminder_time_required)
            binding.reminderTimeButton.requestFocus()
            return false
        }
        if (allowsAdvance && binding.reminderAdvanceHours.text.isNotBlank() && (readHours() ?: 0) <= 0) {
            binding.reminderAdvanceHours.error = context.getString(R.string.reminder_hours_error)
            binding.reminderAdvanceHours.requestFocus()
            return false
        }
        return true
    }

    private fun readHours() = binding.reminderAdvanceHours.text.toString().trim().toIntOrNull()

    private fun updateVisibility() {
        binding.reminderTimeButton.isVisible = enabled && timeLabel != null
        binding.reminderAtEventNote.isVisible = enabled && allowsAdvance
        binding.reminderAdvanceHours.isVisible = enabled && allowsAdvance
    }

    private fun updateTimeLabel() {
        binding.reminderTimeButton.text = time?.let {
            val shown = AppointmentTimeFormat.read(context).display(it.toString())
            context.getString(if (allowsAdvance) R.string.reminder_todo_time_value else R.string.reminder_habit_time_value, shown)
        } ?: context.getString(timeLabel ?: R.string.choose_reminder_time)
    }
}
