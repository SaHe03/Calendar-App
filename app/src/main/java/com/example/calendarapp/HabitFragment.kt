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
import com.example.calendarapp.databinding.HabitFragmentBinding
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

class HabitFragment : Fragment() {
    private var _binding: HabitFragmentBinding? = null
    private val binding get() = _binding!!
    private val viewModel: CalendarViewModel by activityViewModels()
    private lateinit var itemAdapter: CalendarItemAdapter
    private lateinit var backCallback: OnBackPressedCallback
    private lateinit var reminderEditor: ReminderEditor
    private var state = CalendarUiState()
    private var editingHabit: HabitCheck? = null
    private var editorDate = LocalDate.now()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = HabitFragmentBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        backCallback = object : OnBackPressedCallback(false) { override fun handleOnBackPressed() = closeEditor() }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backCallback)
        setupList(); setupEditor(); setupCalendar()
        binding.idTVDate.setOnClickListener {
            showDatePicker(state.selectedDate) { date ->
                viewModel.selectDate(date)
                binding.calendarView.revealCalendarDate(viewModel, date)
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.uiState.collect(::render) }
        }
    }

    private fun setupList() {
        itemAdapter = CalendarItemAdapter(
            onDeleteRequested = viewModel::delete,
            onEditRequested = viewModel::requestEdit,
            onCompletionChanged = viewModel::toggleComplete,
            onHabitStatusChanged = { occurrence, status -> viewModel.setHabitStatus(occurrence.habit.id, LocalDate.parse(occurrence.dateKey), status) },
        )
        binding.habitSummaryList.apply { layoutManager = LinearLayoutManager(requireContext()); adapter = itemAdapter }
    }

    private fun setupEditor() = with(binding) {
        reminderEditor = ReminderEditor(reminderFields, timeLabel = R.string.choose_reminder_time)
        addNewHabitButton.setOnClickListener { openEditor(null) }
        closeHabitButton.setOnClickListener { closeEditor() }
        habitStartDateInput.setOnClickListener { showDatePicker(editorDate) { date -> editorDate = date; habitStartDateInput.setText(date.format(DISPLAY_DATE)) } }
        confirmHabitButton.setOnClickListener {
            val name = habitTitleInput.text.toString().trim()
            if (name.isBlank()) { habitTitleInput.error = getString(R.string.habit_name_error); return@setOnClickListener }
            val frequency = habitFrequencyInput.text.toString().toIntOrNull()
            if (frequency == null || frequency !in 1..365) { habitFrequencyInput.error = getString(R.string.habit_frequency_error); return@setOnClickListener }
            if (!reminderEditor.validate()) return@setOnClickListener
            val previous = editingHabit
            val habit = HabitCheck(
                editorDate.toString(), name, frequency, notes = habitNotesInput.text.toString().trim(),
                id = previous?.id ?: 0, reminderTime = reminderEditor.time.takeIf { reminderEditor.enabled },
            )
            if (previous == null) viewModel.add(habit) else viewModel.update(habit)
            if (habit.reminderTime != null) (requireActivity() as MainActivity).requestReminderPermission()
            closeEditor()
        }
    }

    private fun openEditor(habit: HabitCheck?) = with(binding) {
        editingHabit = habit
        editorDate = habit?.let { LocalDate.parse(it.dateKey) } ?: state.selectedDate
        habitTitleInput.setText(habit?.habitName.orEmpty())
        habitStartDateInput.setText(editorDate.format(DISPLAY_DATE))
        habitFrequencyInput.setText((habit?.frequency ?: 1).toString())
        habitNotesInput.setText(habit?.notes.orEmpty())
        reminderEditor.bind(habit?.reminderTime != null, time = habit?.reminderTime)
        habitAddNewPanel.scrollTo(0, 0)
        confirmHabitButton.setText(if (habit == null) R.string.add_habit_text else R.string.save_changes)
        habitSummaryPanel.isVisible = false
        calendarView.isVisible = false
        idTVDate.isVisible = false
        habitAddNewPanel.isVisible = true
        backCallback.isEnabled = true
    }

    private fun closeEditor() {
        editingHabit = null
        binding.habitAddNewPanel.isVisible = false
        binding.habitSummaryPanel.isVisible = true
        binding.calendarView.isVisible = true
        binding.idTVDate.isVisible = true
        backCallback.isEnabled = false
        (requireActivity() as MainActivity).finishEditor()
    }

    private fun setupCalendar() = binding.calendarView.setupCalendar(viewModel, CalendarSection.HABITS) { state }

    private fun render(newState: CalendarUiState) {
        val previous = state
        state = newState
        binding.idTVDate.text = newState.selectedDate.format(DISPLAY_DATE)
        val rows = newState.selectedDay.habits
        itemAdapter.submitList(rows)
        binding.habitEmptyState.isVisible = rows.isEmpty()
        binding.calendarView.redrawChangedDays(previous, newState)
        val requested = newState.editingItem as? HabitCheck
        if (requested != null && editingHabit?.id != requested.id) openEditor(requested)
    }

    private fun showDatePicker(initial: LocalDate, onPicked: (LocalDate) -> Unit) {
        DatePickerDialog(requireContext(), { _, y, m, d -> onPicked(LocalDate.of(y, m + 1, d)) }, initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
    }

    override fun onDestroyView() { editingHabit = null; binding.habitSummaryList.adapter = null; _binding = null; super.onDestroyView() }
    private companion object { val DISPLAY_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("MM/dd/yyyy") }
}
