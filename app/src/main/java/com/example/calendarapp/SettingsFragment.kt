package com.example.calendarapp

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.calendarapp.databinding.SettingsFragmentBinding
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class SettingsFragment : Fragment(R.layout.settings_fragment) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = SettingsFragmentBinding.bind(view)
        binding.use24HourSwitch.isChecked = AppointmentTimeFormat.read(requireContext()) == AppointmentTimeFormat.TWENTY_FOUR_HOUR
        binding.use24HourSwitch.setOnCheckedChangeListener { button, enabled ->
            AppointmentTimeFormat.save(button.context, enabled)
        }

        val activity = requireActivity() as MainActivity
        val repository = CalendarRepositoryProvider.repository
        binding.allowNotificationsButton.setOnClickListener { activity.requestReminderPermission(explicit = true) }
        binding.allowExactAlarmButton.setOnClickListener {
            if (Build.VERSION.SDK_INT >= 31) {
                startActivity(Intent(
                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.fromParts("package", activity.packageName, null),
                ))
            }
        }
        var syncingPeriodSwitch = false
        binding.periodRemindersSwitch.isEnabled = false
        binding.periodRemindersSwitch.setOnCheckedChangeListener { _, enabled ->
            if (syncingPeriodSwitch) return@setOnCheckedChangeListener
            // The Activity scope keeps the setting write alive when leaving this screen.
            activity.lifecycleScope.launch { repository.setPeriodRemindersEnabled(enabled) }
            if (enabled) activity.requestReminderPermission()
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    repository.snapshot.filter { it.loaded }.map { it.periodRemindersEnabled }
                        .distinctUntilChanged().collect { enabled ->
                            syncingPeriodSwitch = true
                            binding.periodRemindersSwitch.isChecked = enabled
                            binding.periodRemindersSwitch.isEnabled = true
                            syncingPeriodSwitch = false
                        }
                }
                launch {
                    activity.reminderPermissionUpdates.collect {
                        val allowed = CalendarReminders.notificationsAllowed(activity)
                        val exact = CalendarReminders.exactAllowed(activity)
                        binding.notificationPermissionStatus.setText(
                            if (allowed) R.string.reminder_permissions_allowed else R.string.reminder_permissions_blocked,
                        )
                        binding.allowNotificationsButton.isVisible = !allowed
                        binding.exactAlarmStatus.setText(if (exact) R.string.reminder_exact_allowed else R.string.reminder_exact_delayed)
                        binding.allowExactAlarmButton.isVisible = !exact
                    }
                }
            }
        }
    }
}
