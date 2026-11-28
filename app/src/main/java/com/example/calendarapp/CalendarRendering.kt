package com.example.calendarapp

import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.kizitonwose.calendar.core.CalendarDay
import com.kizitonwose.calendar.core.DayPosition
import com.kizitonwose.calendar.core.firstDayOfWeekFromLocale
import com.kizitonwose.calendar.view.CalendarView
import com.kizitonwose.calendar.view.MonthDayBinder
import java.time.LocalDate
import java.time.YearMonth

internal enum class CalendarSection { OVERVIEW, APPOINTMENTS, PERIODS, HABITS, TODOS }

internal fun CalendarView.setupCalendar(
    viewModel: CalendarViewModel,
    section: CalendarSection,
    currentState: () -> CalendarUiState,
) {
    dayBinder = object : MonthDayBinder<CalendarDayViewContainer> {
        override fun create(view: View) = CalendarDayViewContainer(view)

        override fun bind(container: CalendarDayViewContainer, data: CalendarDay) = with(container.binding) {
            val state = currentState()
            val date = data.date
            val marks = state.monthWindow[date]
            val isOverview = section == CalendarSection.OVERVIEW
            val isPeriods = section == CalendarSection.PERIODS
            val actual = marks.periodFlow

            calendarDayText.text = date.dayOfMonth.toString()
            calendarDayText.setBackgroundResource(if (date == state.selectedDate) R.drawable.date_selector else 0)
            calendarDayRoot.setBackgroundResource(
                if (isPeriods) actual?.backgroundRes() ?: predictedBackground(marks) else 0,
            )
            if (isPeriods) {
                val lightText = actual == PeriodFlowStatus.HEAVY || actual == PeriodFlowStatus.FLOODING
                calendarDayText.setTextColor(ContextCompat.getColor(root.context, if (lightText) R.color.white else R.color.black))
            }

            appointmentIndicator.isVisible = (isOverview || section == CalendarSection.APPOINTMENTS) && marks.hasAppointment
            todoIndicator.isVisible = (isOverview || section == CalendarSection.TODOS) && marks.hasTodo
            habitIndicator.isVisible = isOverview && marks.habitStatuses.isNotEmpty()
            if (section == CalendarSection.HABITS) habitDayBars.show(marks.habitStatuses)

            periodIndicator.isVisible = ((isOverview || isPeriods) && actual != null) || (isOverview && marks.hasPredictedPeriod)
            if (isOverview && periodIndicator.isVisible) {
                val color = if (actual != null) R.color.period_Tag_Color else R.color.period_prediction_marker
                val description = if (actual != null) R.string.logged_period_marker else R.string.predicted_period
                periodIndicator.setBackgroundColor(ContextCompat.getColor(root.context, color))
                periodIndicator.contentDescription = root.context.getString(description)
            }

            calendarDayRoot.setOnClickListener {
                viewModel.selectDate(date)
                if (data.position != DayPosition.MonthDate) revealCalendarDate(viewModel, date)
            }
        }
    }

    val today = YearMonth.now()
    val selected = YearMonth.from(viewModel.calendarDate)
    setup(minOf(today.minusMonths(24), selected), maxOf(today.plusMonths(24), selected), firstDayOfWeekFromLocale())
    monthScrollListener = { month ->
        if (isShown) viewModel.showMonth(month.yearMonth)
    }
    viewModel.showMonth(selected)
    scrollToMonth(selected)
}

/** A date picker jump can be much farther away than a swipe to a neighboring page. */
internal fun CalendarView.revealCalendarDate(viewModel: CalendarViewModel, date: LocalDate) {
    val target = YearMonth.from(date)
    val current = findFirstVisibleMonth()?.yearMonth
    viewModel.showMonth(target)
    if (current == target) return

    val today = YearMonth.now()
    val start = today.minusMonths(24)
    val end = today.plusMonths(24)
    if (target < start || target > end) {
        updateMonthData(startMonth = minOf(start, target), endMonth = maxOf(end, target))
    }
    if (current != null && (target == current.minusMonths(1) || target == current.plusMonths(1))) {
        smoothScrollToMonth(target)
    } else {
        scrollToMonth(target)
    }
}

internal fun CalendarView.redrawChangedDays(previous: CalendarUiState, current: CalendarUiState) {
    val changes = current.monthWindow.datesChangedFrom(previous.monthWindow)
    if (previous.selectedDate == current.selectedDate) {
        changes.forEach { redrawDay(it) }
    } else {
        (changes + previous.selectedDate + current.selectedDate).forEach { redrawDay(it) }
    }
}

private fun CalendarView.redrawDay(date: LocalDate) {
    // The same date can also appear as an in- or out-date on an adjacent page.
    notifyDateChanged(date, DayPosition.MonthDate, DayPosition.InDate, DayPosition.OutDate)
}

private fun predictedBackground(marks: CalendarDayMarkers) =
    if (marks.hasPredictedPeriod) R.color.period_prediction_marker else 0
