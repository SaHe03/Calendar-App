package com.example.calendarapp

import android.app.DatePickerDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.calendarapp.databinding.PeriodFragmentBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

class PeriodFragment : Fragment() {
    private var _binding: PeriodFragmentBinding? = null
    private val binding get() = _binding!!
    private val viewModel: CalendarViewModel by activityViewModels()
    private lateinit var itemAdapter: CalendarItemAdapter
    private lateinit var backCallback: OnBackPressedCallback
    private var state = CalendarUiState()
    private var editingPeriod: PeriodLog? = null
    private var editorDate: LocalDate? = null
    private var suppressRetentionCallback = false
    private var settingUpCycle = false
    private var savingInitialCycle = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = PeriodFragmentBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        backCallback = object : OnBackPressedCallback(false) { override fun handleOnBackPressed() = closeEditor() }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backCallback)
        setupList(); setupSpinners(); setupEditor(); setupCalendar()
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
        itemAdapter = CalendarItemAdapter(viewModel::delete, viewModel::requestEdit, viewModel::toggleComplete)
        binding.periodSummaryList.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = itemAdapter
            itemAnimator = null
        }
    }

    private fun setupSpinners() {
        val flows = listOf(getString(R.string.period_choose_flow)) + spinnerPeriodFlows.map { getString(it.labelRes()) }
        binding.flowSpinner.adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, flows).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.periodRetentionSpinner.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_item, listOf(getString(R.string.retention_24), getString(R.string.retention_12)),
        ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        binding.periodRetentionSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressRetentionCallback) return
                val requested = if (position == 1) 12 else 24
                if (requested == state.periodRetentionMonths) return
                if (requested == 12) {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.retention_warning_title)
                        .setMessage(R.string.retention_warning_message)
                        .setPositiveButton(R.string.retention_12) { _, _ -> viewModel.setPeriodRetentionMonths(12) }
                        .setNegativeButton(R.string.action_keep_24) { _, _ -> setRetentionSelection(24) }
                        .setOnCancelListener { setRetentionSelection(24) }
                        .show()
                } else viewModel.setPeriodRetentionMonths(24)
            }
        }
    }

    private fun setupEditor() = with(binding) {
        addPeriodButton.setOnClickListener {
            val existing = state.index.loggedPeriodOn(state.selectedDate)?.takeIf { it.dateKey == state.selectedDateKey }
            if (existing == null) openEditor(null) else viewModel.requestEdit(existing)
        }
        closePeriodButton.setOnClickListener {
            if (settingUpCycle) findNavController().popBackStack() else closeEditor()
        }
        periodStartDateInput.setOnClickListener {
            showDatePicker(editorDate ?: LocalDate.now(), pastOnly = true) { date ->
                editorDate = date
                periodStartDateInput.error = null
                updateEditorDate()
            }
        }
        addPeriodLogButton.setOnClickListener {
            val previous = editingPeriod
            val date = editorDate
            if (date == null) {
                periodStartDateInput.error = getString(R.string.period_pick_start_error)
                return@setOnClickListener
            }
            val dateKey = date.toString()
            val startsCycle = previous?.startsCycle ?: (settingUpCycle || periodNewCycle.isChecked)
            if (state.periods.any { it.id != previous?.id && it.dateKey == dateKey }) {
                periodStartDateInput.error = getString(R.string.period_date_already_logged)
                return@setOnClickListener
            }
            if (!startsCycle && state.cycleStarts.none { it.dateKey < dateKey }) {
                periodStartDateInput.error = getString(R.string.period_day_needs_cycle)
                return@setOnClickListener
            }
            val defaults = state.cycleStarts.firstOrNull { it.dateKey < dateKey } ?: state.cycleStarts.firstOrNull()
            val loggedDays = if (periodDurationInput.isVisible) periodDurationInput.text.toString().toIntOrNull() else 1
            if (loggedDays == null || loggedDays !in 1..60) {
                periodDurationInput.error = getString(R.string.period_duration_error)
                return@setOnClickListener
            }
            if (date.plusDays(loggedDays - 1L).isAfter(LocalDate.now())) {
                periodDurationInput.error = getString(R.string.period_duration_future_error)
                return@setOnClickListener
            }
            val flow = spinnerPeriodFlows.getOrNull(flowSpinner.selectedItemPosition - 1)
            if (flow == null) {
                periodFlowLabel.error = getString(R.string.period_pick_flow_error)
                return@setOnClickListener
            }
            periodFlowLabel.error = null
            val log = PeriodLog(
                dateKey = dateKey,
                flow = flow,
                notes = periodNotesInput.text.toString().trim(),
                durationDays = if (periodDurationInput.isVisible) loggedDays else defaults?.durationDays ?: 5,
                cycleLengthDays = previous?.cycleLengthDays ?: 28,
                id = previous?.id ?: 0,
                startsCycle = startsCycle,
                loggedDays = loggedDays,
            )
            if (previous == null) viewModel.add(log) else viewModel.update(log)
            if (settingUpCycle) {
                savingInitialCycle = true
                viewModel.selectDate(date)
                addPeriodLogButton.isEnabled = false
                closePeriodButton.isEnabled = false
            } else closeEditor()
        }
    }

    private fun openEditor(period: PeriodLog?, initialSetup: Boolean = false) = with(binding) {
        editingPeriod = period
        settingUpCycle = initialSetup
        editorDate = when {
            initialSetup -> null
            period != null -> LocalDate.parse(period.dateKey)
            else -> state.selectedDate
        }
        periodEditorTitle.setText(when {
            initialSetup -> R.string.period_setup_title
            period != null -> if (period.startsCycle) R.string.period_edit_cycle else R.string.period_edit_day
            else -> R.string.add_period_day
        })
        periodSetupMessage.isVisible = initialSetup
        periodEditorDateLabel.setText(if (initialSetup) R.string.period_previous_start else R.string.period_entry_date)
        periodEntryType.isVisible = !initialSetup && period == null
        periodEntryType.check(R.id.periodCurrentCycle)
        periodStartDateInput.error = null
        periodStartDateInput.setHint(if (initialSetup) R.string.period_pick_start_hint else R.string.period_entry_date)
        updateEditorDate()
        periodDurationInput.isVisible = initialSetup || period?.startsCycle == true
        periodDurationInput.error = null
        periodDurationInput.setText(period?.loggedDays?.toString().orEmpty())
        periodNotesInput.setText(period?.notes.orEmpty())
        periodFlowLabel.error = null
        flowSpinner.setSelection(spinnerPeriodFlows.indexOf(period?.flow) + 1)
        addPeriodLogButton.setText(if (initialSetup) R.string.period_save_first_cycle else R.string.save_changes)
        addPeriodLogButton.isEnabled = true
        closePeriodButton.isEnabled = true
        periodCalendarPanel.isVisible = false
        periodAddNewPanel.isVisible = true
        periodAddNewPanel.scrollTo(0, 0)
        backCallback.isEnabled = !initialSetup
    }

    private fun updateEditorDate() = with(binding) {
        periodStartDateInput.text = editorDate?.format(DISPLAY_DATE).orEmpty()
        val dateKey = editorDate?.toString()
        val hasEarlierCycle = dateKey != null && state.cycleStarts.any { it.dateKey < dateKey }
        periodCurrentCycle.isEnabled = hasEarlierCycle
        if (!hasEarlierCycle) periodEntryType.check(R.id.periodNewCycle)
    }

    private fun closeEditor() {
        editingPeriod = null
        settingUpCycle = false
        savingInitialCycle = false
        binding.periodAddNewPanel.isVisible = false
        binding.periodCalendarPanel.isVisible = true
        backCallback.isEnabled = false
        (requireActivity() as MainActivity).finishEditor()
    }

    private fun setupCalendar() = binding.calendarView.setupCalendar(viewModel, CalendarSection.PERIODS) { state }

    private fun render(newState: CalendarUiState) {
        val previous = state
        state = newState
        binding.calendarView.redrawChangedDays(previous, newState)
        if (!newState.loaded) return
        if (newState.cycleStarts.isEmpty()) {
            if (!settingUpCycle) openEditor(null, initialSetup = true)
            return
        }
        if (savingInitialCycle) {
            closeEditor()
            binding.calendarView.revealCalendarDate(viewModel, newState.selectedDate)
        }
        if (!binding.periodAddNewPanel.isVisible) binding.periodCalendarPanel.isVisible = true
        binding.idTVDate.text = newState.selectedDate.format(DISPLAY_DATE)
        val daySummary = newState.selectedDay.period
        itemAdapter.submitList(listOfNotNull(daySummary))
        binding.addPeriodButton.isEnabled = !newState.selectedDate.isAfter(LocalDate.now()) &&
            !newState.selectedDate.isBefore(LocalDate.now().minusMonths(newState.periodRetentionMonths.toLong()))
        val hasEntry = newState.index.hasPeriodEntry(newState.selectedDateKey)
        binding.addPeriodButton.setText(if (hasEntry) R.string.period_edit_day else R.string.add_period_day)
        binding.periodDateStatus.isVisible = daySummary == null
        setRetentionSelection(newState.periodRetentionMonths)
        val requested = newState.editingItem as? PeriodLog
        if (requested != null && editingPeriod?.id != requested.id) openEditor(requested)
    }

    private fun setRetentionSelection(months: Int) {
        suppressRetentionCallback = true
        binding.periodRetentionSpinner.setSelection(if (months == 12) 1 else 0)
        binding.periodRetentionSpinner.post { suppressRetentionCallback = false }
    }

    private fun showDatePicker(initial: LocalDate, pastOnly: Boolean = false, onPicked: (LocalDate) -> Unit) {
        val picker = DatePickerDialog(
            requireContext(), { _, y, m, d -> onPicked(LocalDate.of(y, m + 1, d)) },
            initial.year, initial.monthValue - 1, initial.dayOfMonth,
        )
        if (pastOnly) {
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now()
            picker.datePicker.minDate = today.minusMonths(state.periodRetentionMonths.toLong()).atStartOfDay(zone).toInstant().toEpochMilli()
            picker.datePicker.maxDate = System.currentTimeMillis()
        }
        picker.show()
    }

    override fun onDestroyView() {
        editingPeriod = null
        settingUpCycle = false
        savingInitialCycle = false
        binding.periodSummaryList.adapter = null
        _binding = null
        super.onDestroyView()
    }
    private companion object { val DISPLAY_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("MM/dd/yyyy") }
}
