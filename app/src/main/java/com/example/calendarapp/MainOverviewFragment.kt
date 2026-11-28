package com.example.calendarapp

import android.app.DatePickerDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.calendarapp.databinding.MainOverviewBinding
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

class MainOverviewFragment : Fragment() {
    private var _binding: MainOverviewBinding? = null
    private val binding get() = _binding!!
    private val viewModel: CalendarViewModel by activityViewModels()
    private lateinit var itemAdapter: CalendarItemAdapter
    private var state = CalendarUiState()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = MainOverviewBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupEventList()
        setupCalendar()
        binding.idTVDate.setOnClickListener { showDatePicker() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect(::render)
            }
        }
    }

    private fun setupEventList() {
        itemAdapter = CalendarItemAdapter(
            onDeleteRequested = viewModel::delete,
            onEditRequested = edit@{ item ->
                if (item is PeriodPrediction) return@edit
                val destination = when (item) {
                    is Appointment -> R.id.nav_appointments
                    is PeriodLog -> R.id.nav_periods
                    is HabitCheck, is HabitOccurrence -> R.id.nav_habits
                    is Todo -> R.id.nav_todo
                    is PeriodPrediction -> error("Predictions are not editable")
                }
                (requireActivity() as MainActivity).openOverviewEditor(destination, item)
            },
            onCompletionChanged = viewModel::toggleComplete,
            onHabitStatusChanged = { occurrence, status ->
                viewModel.setHabitStatus(occurrence.habit.id, LocalDate.parse(occurrence.dateKey), status)
            },
        )
        binding.dailySummaryList.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = itemAdapter
            // Changing the selected day replaces the entire list. Keep the new rows
            // immediately tappable, with no outgoing rows intercepting touches.
            itemAnimator = null
        }
    }

    private fun setupCalendar() = binding.calendarView.setupCalendar(viewModel, CalendarSection.OVERVIEW) { state }

    private fun render(newState: CalendarUiState) {
        val previous = state
        state = newState
        binding.idTVDate.text = newState.selectedDate.format(DATE_FORMAT)
        val rows = newState.selectedDay.items
        itemAdapter.submitList(rows)
        binding.overviewEmptyState.isVisible = rows.isEmpty()
        binding.calendarView.redrawChangedDays(previous, newState)
    }

    private fun showDatePicker() {
        val selectedDate = state.selectedDate
        DatePickerDialog(
            requireContext(),
            { _, year, month, dayOfMonth ->
                val date = LocalDate.of(year, month + 1, dayOfMonth)
                viewModel.selectDate(date)
                binding.calendarView.revealCalendarDate(viewModel, date)
            },
            selectedDate.year,
            selectedDate.monthValue - 1,
            selectedDate.dayOfMonth,
        ).show()
    }

    override fun onDestroyView() {
        binding.dailySummaryList.adapter = null
        _binding = null
        super.onDestroyView()
    }

    private companion object {
        val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM/dd/yyyy")
    }
}
