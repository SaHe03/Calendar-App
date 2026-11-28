package com.example.calendarapp

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class CalendarUiState(
    val selectedDate: LocalDate = LocalDate.now(),
    val index: CalendarIndex = CalendarIndex(),
    val selectedDay: CalendarDayAgenda = CalendarDayAgenda(),
    val monthWindow: CalendarMonthWindow = CalendarMonthWindow.EMPTY,
    val periodRetentionMonths: Int = 24,
    val editingItem: CalendarItem? = null,
    val loaded: Boolean = false,
) {
    val selectedDateKey: String get() = selectedDate.toString()
    val items: List<CalendarItem> get() = index.items
    val appointments: List<Appointment> get() = index.appointments
    val periods: List<PeriodLog> get() = index.periods
    val cycleStarts: List<PeriodLog> get() = index.cycleStarts
    val todos: List<Todo> get() = index.todos
}

/** Runs on the background flow and reuses work while the records and day are unchanged. */
private class CalendarStateBuilder {
    private var lastSnapshot: RepositorySnapshot? = null
    private var lastToday: LocalDate? = null
    private var lastSelection: LocalDate? = null
    private var index = CalendarIndex()
    private var window = CalendarMonthWindow.EMPTY
    private var agenda = CalendarDayAgenda()

    fun build(snapshot: RepositorySnapshot, date: LocalDate, edit: CalendarItem?, month: YearMonth): CalendarUiState {
        val today = LocalDate.now()
        if (snapshot !== lastSnapshot || today != lastToday) {
            index = CalendarIndex(snapshot.items, snapshot.habitEntries, today)
            window = CalendarMonthWindow.EMPTY
            lastSelection = null
            lastSnapshot = snapshot
            lastToday = today
        }
        window = window.centeredOn(month, index::markersOn)
        if (date != lastSelection) {
            agenda = index.agendaOn(date)
            lastSelection = date
        }
        return CalendarUiState(
            selectedDate = date,
            index = index,
            selectedDay = agenda,
            monthWindow = window,
            periodRetentionMonths = snapshot.periodRetentionMonths,
            editingItem = edit?.let { index.itemsById[it.id] },
            loaded = snapshot.loaded,
        )
    }
}

class CalendarViewModel : ViewModel() {
    private val repository = CalendarRepositoryProvider.repository
    private val selectedDate = MutableStateFlow(LocalDate.now())
    val calendarDate: LocalDate get() = selectedDate.value
    private val visibleMonth = MutableStateFlow(YearMonth.from(calendarDate))
    private val editingItem = MutableStateFlow<CalendarItem?>(null)
    private var editingFromOverview = false
    private val stateBuilder = CalendarStateBuilder()

    val uiState: StateFlow<CalendarUiState> = combine(
        repository.snapshot,
        selectedDate,
        editingItem,
        visibleMonth,
        stateBuilder::build,
    ).flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, CalendarUiState())

    fun selectDate(date: LocalDate) { selectedDate.value = date }

    fun showMonth(month: YearMonth) { visibleMonth.value = month }

    fun requestEdit(item: CalendarItem) = requestEdit(item, fromOverview = false)

    fun requestEdit(item: CalendarItem, fromOverview: Boolean) {
        val storedItem = if (item is HabitOccurrence) item.habit else item
        editingFromOverview = fromOverview
        editingItem.value = storedItem
    }

    fun clearEditRequest(): Boolean {
        val returnToOverview = editingFromOverview
        editingFromOverview = false
        editingItem.value = null
        return returnToOverview
    }

    fun resetCalendarSelection() {
        clearEditRequest()
        selectDate(LocalDate.now())
    }
    fun add(item: CalendarItem) { viewModelScope.launch { repository.add(item) } }
    fun update(item: CalendarItem) { viewModelScope.launch { repository.update(item) } }

    fun delete(item: CalendarItem) {
        val storedItem = if (item is HabitOccurrence) item.habit else item
        if (editingItem.value?.id == storedItem.id) clearEditRequest()
        viewModelScope.launch { repository.delete(storedItem.id) }
    }

    fun toggleComplete(item: CalendarItem, isComplete: Boolean) {
        if (item is Todo) update(item.copy(isComplete = isComplete))
    }

    fun setHabitStatus(habitId: Long, date: LocalDate, status: HabitStatus) {
        viewModelScope.launch { repository.setHabitStatus(habitId, date.toString(), status) }
    }

    fun setPeriodRetentionMonths(months: Int) {
        viewModelScope.launch { repository.setPeriodRetentionMonths(months) }
    }
}

fun estimateNextPeriod(records: List<PeriodLog>, today: LocalDate = LocalDate.now()): PeriodPrediction? {
    val chronological = records.filter { it.startsCycle }.distinctBy { it.dateKey }.sortedBy { it.dateKey }
    val latest = chronological.lastOrNull() ?: return null
    val observedIntervals = chronological.zipWithNext { first, second ->
        ChronoUnit.DAYS.between(LocalDate.parse(first.dateKey), LocalDate.parse(second.dateKey)).toInt()
    }.filter { it in 15..60 }
    val cycleLength = if (observedIntervals.isNotEmpty()) observedIntervals.average().toInt() else 28
    val duration = latest.durationDays.coerceIn(1, cycleLength)
    val anchor = LocalDate.parse(latest.dateKey)
    val start = anchor.plusDays(cycleLength.toLong())
    return PeriodPrediction(start.toString(), start.plusDays(duration - 1L).toString(), start.isBefore(today), -1L)
}
