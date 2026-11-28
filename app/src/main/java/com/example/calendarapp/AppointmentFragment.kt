package com.example.calendarapp

import android.app.DatePickerDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.calendarapp.databinding.AppointmentFragmentBinding
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import android.widget.ArrayAdapter
import java.util.Locale
import kotlinx.coroutines.launch

class AppointmentFragment : Fragment() {
    private var _binding: AppointmentFragmentBinding? = null
    private val binding get() = _binding!!
    private val viewModel: CalendarViewModel by activityViewModels()
    private lateinit var itemAdapter: CalendarItemAdapter
    private lateinit var backCallback: OnBackPressedCallback
    private lateinit var reminderEditor: ReminderEditor
    private var state = CalendarUiState()
    private var editingAppointment: Appointment? = null
    private var editorDate = LocalDate.now()
    private var timeFormat = AppointmentTimeFormat.TWELVE_HOUR

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = AppointmentFragmentBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        backCallback = object : OnBackPressedCallback(false) { override fun handleOnBackPressed() = closeEditor() }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backCallback)
        setupEventList()
        setupCalendar()
        setupEditor()
        binding.idTVDate.setOnClickListener { showCalendarDatePicker() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.uiState.collect(::render) }
        }
    }

    private fun setupEventList() {
        itemAdapter = CalendarItemAdapter(viewModel::delete, viewModel::requestEdit, viewModel::toggleComplete)
        binding.apptSummaryList.apply { layoutManager = LinearLayoutManager(requireContext()); adapter = itemAdapter }
    }

    private fun setupEditor() = with(binding) {
        reminderEditor = ReminderEditor(reminderFields, allowsAdvance = true)
        appointmentMinuteSpinner.adapter = timeOptions(0..59)
        addApptButton.setOnClickListener { openEditor(null) }
        closeApptButton.setOnClickListener { closeEditor() }
        appointmentDateInput.setOnClickListener { showEditorDatePicker() }
        addApptConfirmButton.setOnClickListener {
            val title = appointmentTitleInput.text.toString().trim()
            if (title.isBlank()) { appointmentTitleInput.error = getString(R.string.appointment_title_error); return@setOnClickListener }
            if (!reminderEditor.validate()) return@setOnClickListener
            val time = timeFormat.fromPicker(
                appointmentHourSpinner.selectedItemPosition,
                appointmentMinuteSpinner.selectedItemPosition,
                appointmentMeridiemSpinner.selectedItemPosition == 1,
            )
            val previous = editingAppointment
            val appointment = Appointment(
                editorDate.toString(), title, appointmentNotesInput.text.toString().trim(), time.format(STORAGE_TIME),
                id = previous?.id ?: 0, reminder = reminderEditor.event,
            )
            if (previous == null) viewModel.add(appointment) else viewModel.update(appointment)
            if (appointment.reminder != null) (requireActivity() as MainActivity).requestReminderPermission()
            closeEditor()
        }
    }

    private fun openEditor(appointment: Appointment?) = with(binding) {
        editingAppointment = appointment
        editorDate = appointment?.let { LocalDate.parse(it.dateKey) } ?: state.selectedDate
        appointmentDateInput.setText(editorDate.format(DISPLAY_DATE))
        appointmentTitleInput.setText(appointment?.title.orEmpty())
        appointmentNotesInput.setText(appointment?.notes.orEmpty())
        reminderEditor.bind(appointment?.reminder != null, hoursBefore = appointment?.reminder?.hoursBefore)
        appointmentAddNewPanel.scrollTo(0, 0)
        val localTime = appointment?.time?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
            ?: LocalTime.of(9, 0)
        timeFormat = AppointmentTimeFormat.read(requireContext())
        val use24Hour = timeFormat == AppointmentTimeFormat.TWENTY_FOUR_HOUR
        appointmentHourSpinner.adapter = timeOptions(if (use24Hour) 0..23 else 1..12, pad = use24Hour)
        appointmentTimeLabel.setText(if (use24Hour) R.string.appointment_time_24 else R.string.appointment_time_12)
        appointmentMeridiemSpinner.isVisible = !use24Hour
        appointmentMeridiemSpinner.setSelection(if (localTime.hour >= 12) 1 else 0)
        appointmentHourSpinner.setSelection(timeFormat.hourPosition(localTime))
        appointmentMinuteSpinner.setSelection(localTime.minute)
        addApptConfirmButton.setText(if (appointment == null) R.string.add_appointment_text else R.string.save_changes)
        apptSummaryPanel.isVisible = false
        calendarView.isVisible = false
        idTVDate.isVisible = false
        appointmentAddNewPanel.isVisible = true
        backCallback.isEnabled = true
    }

    private fun closeEditor() {
        editingAppointment = null
        binding.appointmentAddNewPanel.isVisible = false
        binding.apptSummaryPanel.isVisible = true
        binding.calendarView.isVisible = true
        binding.idTVDate.isVisible = true
        backCallback.isEnabled = false
        (requireActivity() as MainActivity).finishEditor()
    }

    private fun timeOptions(range: IntRange, pad: Boolean = true) = ArrayAdapter(
        requireContext(), android.R.layout.simple_spinner_item,
        range.map { String.format(Locale.getDefault(), if (pad) "%02d" else "%d", it) },
    ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

    private fun setupCalendar() = binding.calendarView.setupCalendar(viewModel, CalendarSection.APPOINTMENTS) { state }

    private fun render(newState: CalendarUiState) {
        val previous = state
        state = newState
        binding.idTVDate.text = newState.selectedDate.format(DISPLAY_DATE)
        itemAdapter.submitList(newState.appointments)
        binding.appointmentEmptyState.isVisible = newState.appointments.isEmpty()
        binding.calendarView.redrawChangedDays(previous, newState)
        val requested = newState.editingItem as? Appointment
        if (requested != null && editingAppointment?.id != requested.id) openEditor(requested)
    }

    private fun showCalendarDatePicker() = showDatePicker(state.selectedDate) { date ->
        viewModel.selectDate(date)
        binding.calendarView.revealCalendarDate(viewModel, date)
    }

    private fun showEditorDatePicker() = showDatePicker(editorDate) { date ->
        editorDate = date; binding.appointmentDateInput.setText(date.format(DISPLAY_DATE))
    }

    private fun showDatePicker(initial: LocalDate, onPicked: (LocalDate) -> Unit) {
        DatePickerDialog(requireContext(), { _, y, m, d -> onPicked(LocalDate.of(y, m + 1, d)) }, initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
    }

    override fun onDestroyView() { editingAppointment = null; binding.apptSummaryList.adapter = null; _binding = null; super.onDestroyView() }

    private companion object {
        val DISPLAY_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("MM/dd/yyyy")
        val STORAGE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }
}
