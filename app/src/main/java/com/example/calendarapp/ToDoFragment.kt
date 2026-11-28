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
import com.example.calendarapp.databinding.TodoFragmentBinding
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

class ToDoFragment : Fragment() {
    private var _binding: TodoFragmentBinding? = null
    private val binding get() = _binding!!
    private val viewModel: CalendarViewModel by activityViewModels()
    private lateinit var itemAdapter: CalendarItemAdapter
    private lateinit var backCallback: OnBackPressedCallback
    private lateinit var reminderEditor: ReminderEditor
    private var state = CalendarUiState()
    private var editingTodo: Todo? = null
    private var editorDate = LocalDate.now()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = TodoFragmentBinding.inflate(inflater, container, false)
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
                if (binding.calendarView.isVisible) binding.calendarView.revealCalendarDate(viewModel, date)
            }
        }
        setCalendarExpanded(savedInstanceState?.getBoolean(CALENDAR_EXPANDED) == true)
        binding.todoCalendarToggle.setOnClickListener { setCalendarExpanded(!binding.calendarView.isVisible) }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.uiState.collect(::render) }
        }
    }

    private fun setupList() {
        itemAdapter = CalendarItemAdapter(viewModel::delete, viewModel::requestEdit, viewModel::toggleComplete)
        binding.todoSummaryList.apply { layoutManager = LinearLayoutManager(requireContext()); adapter = itemAdapter }
    }

    private fun setupEditor() = with(binding) {
        reminderEditor = ReminderEditor(reminderFields, timeLabel = R.string.choose_due_time, allowsAdvance = true)
        addNewToDoButton.setOnClickListener { openEditor(null) }
        closeToDoButton.setOnClickListener { closeEditor() }
        toDoDateInput.setOnClickListener { showDatePicker(editorDate) { date -> editorDate = date; toDoDateInput.setText(date.format(DISPLAY_DATE)) } }
        addToDoConfirmButton.setOnClickListener {
            val title = toDoTitleInput.text.toString().trim()
            if (title.isBlank()) { toDoTitleInput.error = getString(R.string.todo_title_error); return@setOnClickListener }
            if (!reminderEditor.validate()) return@setOnClickListener
            val previous = editingTodo
            val reminder = reminderEditor.event?.let { TodoReminder(checkNotNull(reminderEditor.time), it) }
            val todo = Todo(
                editorDate.toString(), title, toDoNotesInput.text.toString().trim(),
                previous?.isComplete ?: false, previous?.id ?: 0, reminder,
            )
            if (previous == null) viewModel.add(todo) else viewModel.update(todo)
            if (reminder != null) (requireActivity() as MainActivity).requestReminderPermission()
            closeEditor()
        }
    }

    private fun openEditor(todo: Todo?) = with(binding) {
        editingTodo = todo
        editorDate = todo?.let { LocalDate.parse(it.dateKey) } ?: state.selectedDate
        toDoTitleInput.setText(todo?.title.orEmpty())
        toDoDateInput.setText(editorDate.format(DISPLAY_DATE))
        toDoNotesInput.setText(todo?.notes.orEmpty())
        reminderEditor.bind(todo?.reminder != null, time = todo?.reminder?.time, hoursBefore = todo?.reminder?.event?.hoursBefore)
        toDoAddNewPanel.scrollTo(0, 0)
        addToDoConfirmButton.setText(if (todo == null) R.string.add_todo_text else R.string.save_changes)
        todoSummaryPanel.isVisible = false
        toDoAddNewPanel.isVisible = true
        backCallback.isEnabled = true
    }

    private fun closeEditor() {
        editingTodo = null
        binding.toDoAddNewPanel.isVisible = false
        binding.todoSummaryPanel.isVisible = true
        backCallback.isEnabled = false
        (requireActivity() as MainActivity).finishEditor()
    }

    private fun setCalendarExpanded(expanded: Boolean) = with(binding) {
        calendarView.isVisible = expanded
        todoCalendarToggle.setText(if (expanded) R.string.hide_calendar else R.string.show_calendar)
        if (expanded) calendarView.revealCalendarDate(viewModel, viewModel.calendarDate)
    }

    private fun setupCalendar() = binding.calendarView.setupCalendar(viewModel, CalendarSection.TODOS) { state }

    private fun render(newState: CalendarUiState) {
        val previous = state
        state = newState
        binding.idTVDate.text = newState.selectedDate.format(DISPLAY_DATE)
        itemAdapter.submitList(newState.todos)
        binding.todoEmptyState.isVisible = newState.todos.isEmpty()
        binding.calendarView.redrawChangedDays(previous, newState)
        val requested = newState.editingItem as? Todo
        if (requested != null && editingTodo?.id != requested.id) openEditor(requested)
    }

    private fun showDatePicker(initial: LocalDate, onPicked: (LocalDate) -> Unit) {
        DatePickerDialog(requireContext(), { _, y, m, d -> onPicked(LocalDate.of(y, m + 1, d)) }, initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
    }

    override fun onDestroyView() { editingTodo = null; binding.todoSummaryList.adapter = null; _binding = null; super.onDestroyView() }

    override fun onSaveInstanceState(outState: Bundle) {
        _binding?.let { outState.putBoolean(CALENDAR_EXPANDED, it.calendarView.isVisible) }
        super.onSaveInstanceState(outState)
    }

    private companion object {
        val DISPLAY_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("MM/dd/yyyy")
        const val CALENDAR_EXPANDED = "calendar_expanded"
    }
}
