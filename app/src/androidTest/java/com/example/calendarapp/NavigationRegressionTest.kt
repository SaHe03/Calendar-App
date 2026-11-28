package com.example.calendarapp

import android.view.View
import android.widget.DatePicker
import android.widget.Spinner
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.util.TreeIterables
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.typeText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isDescendantOfA
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.espresso.matcher.ViewMatchers.isChecked
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.lifecycle.ViewModelProvider
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.navigation.fragment.NavHostFragment
import androidx.recyclerview.widget.RecyclerView
import org.hamcrest.Matchers.not
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.kizitonwose.calendar.view.CalendarView
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matcher
import org.hamcrest.Matchers.allOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

@RunWith(AndroidJUnit4::class)
class NavigationRegressionTest {

    @get:Rule
    val activityRule = ActivityScenarioRule(MainActivity::class.java)

    @Test
    fun scrollingCalendarPreparesTheEnteringMonthAndDropsTheExpiredMonth() {
        val repository = CalendarRepositoryProvider.repository
        val month = YearMonth.now()
        val enteringDate = month.plusMonths(2).atDay(12)
        val leavingDate = month.minusMonths(1).atDay(12)
        val title = "Calendar window ${System.nanoTime()}"
        runBlocking {
            repository.add(Appointment(enteringDate.toString(), title, time = "10:00"))
            repository.add(Appointment(leavingDate.toString(), title, time = "10:00"))
        }
        try {
            lateinit var viewModel: CalendarViewModel
            activityRule.scenario.onActivity { viewModel = ViewModelProvider(it)[CalendarViewModel::class.java] }
            runBlocking {
                withTimeout(5_000) {
                    val start = viewModel.uiState.first { it.monthWindow.center == month && it.monthWindow[leavingDate].hasAppointment }
                    assertFalse(start.monthWindow[enteringDate].hasAppointment)
                }
            }
            activityRule.scenario.onActivity {
                it.findViewById<CalendarView>(R.id.calendarView).scrollToMonth(month.plusMonths(1))
            }
            runBlocking {
                withTimeout(5_000) {
                    val shifted = viewModel.uiState.first { it.monthWindow.center == month.plusMonths(1) }
                    assertTrue(shifted.monthWindow[enteringDate].hasAppointment)
                    assertFalse(shifted.monthWindow[leavingDate].hasAppointment)
                    assertEquals(LocalDate.now(), shifted.selectedDate)
                }
            }
        } finally {
            runBlocking {
                repository.snapshot.first().items.filterIsInstance<Appointment>()
                    .filter { it.title == title }
                    .forEach { repository.delete(it.id) }
            }
        }
    }

    @Test
    fun switchingTabsResetsDateAndReturningFromHelpPreservesIt() {
        val earlier = LocalDate.now().minusDays(40)
        selectDate(earlier)
        checkDate(earlier)
        onView(bottomTab(R.id.nav_appointments)).perform(click())
        checkDate(LocalDate.now())

        selectDate(earlier)
        openDrawer()
        onView(drawerItem(R.id.nav_help)).perform(click())
        onView(withText(R.string.help_overview)).check(matches(isDisplayed()))
        onView(withContentDescription(R.string.action_back)).perform(click())
        checkDate(earlier)
        openDrawer()
        onView(drawerItem(R.id.nav_habits)).perform(click())
        onView(withId(R.id.habitSummaryList)).check(matches(isDisplayed()))
        checkDate(LocalDate.now())
    }

    private fun openDrawer() {
        onView(withContentDescription(R.string.open_navigation_drawer)).perform(click())
        onView(withId(R.id.helpDrawer)).perform(object : ViewAction {
            override fun getConstraints() = isAssignableFrom(DrawerLayout::class.java)
            override fun getDescription() = "Wait for the help drawer to open"
            override fun perform(uiController: UiController, view: View) {
                val drawer = view as DrawerLayout
                val deadline = android.os.SystemClock.uptimeMillis() + 5_000
                while (!drawer.isDrawerOpen(GravityCompat.START) && android.os.SystemClock.uptimeMillis() < deadline) {
                    uiController.loopMainThreadForAtLeast(16L)
                }
                check(drawer.isDrawerOpen(GravityCompat.START))
            }
        })
    }

    private fun bottomTab(id: Int) = allOf(withId(id), isDescendantOfA(withId(R.id.bottomNavigation)))
    private fun drawerItem(id: Int) = allOf(withId(id), isDescendantOfA(withId(R.id.drawerNavigation)))

    private fun awaitOverviewRow(matcher: Matcher<View>, present: Boolean = true) {
        onView(withId(R.id.dailySummaryList)).perform(object : ViewAction {
            override fun getConstraints() = isAssignableFrom(RecyclerView::class.java)
            override fun getDescription() = "Wait for the overview row to reach its expected state"
            override fun perform(uiController: UiController, view: View) {
                val deadline = android.os.SystemClock.uptimeMillis() + 5_000L
                fun ready() = TreeIterables.breadthFirstViewTraversal(view).any { matcher.matches(it) } == present
                while (!ready() && android.os.SystemClock.uptimeMillis() < deadline) {
                    uiController.loopMainThreadForAtLeast(16L)
                }
                check(ready()) { "Overview row visibility did not reach $present for $matcher" }
            }
        })
    }

    @Test
    fun appointmentSpinnerSaveAndBackReturnToOriginalOverviewDate() {
        val earlier = LocalDate.now().minusDays(8)
        val title = "Spinner regression ${System.nanoTime()}"
        val repository = CalendarRepositoryProvider.repository
        activityRule.scenario.onActivity { AppointmentTimeFormat.save(it, false) }
        runBlocking { repository.add(Appointment(earlier.toString(), title, time = "17:24")) }
        val openRow = {
            awaitOverviewRow(withText(containsString(title)))
            onView(withText(containsString(title))).perform(click())
            onView(allOf(withId(R.id.itemEditButton), isDisplayed())).perform(click())
        }
        selectDate(earlier)
        openRow()
        activityRule.scenario.onActivity { activity ->
            val hour = activity.findViewById<Spinner>(R.id.appointmentHourSpinner)
            val minute = activity.findViewById<Spinner>(R.id.appointmentMinuteSpinner)
            val meridiem = activity.findViewById<Spinner>(R.id.appointmentMeridiemSpinner)
            assertEquals(4, hour.selectedItemPosition)
            assertEquals(24, minute.selectedItemPosition)
            assertEquals(1, meridiem.selectedItemPosition)
            hour.setSelection(11)
            minute.setSelection(59)
            meridiem.setSelection(0)
        }
        onView(withId(R.id.addApptConfirmButton)).perform(click())
        checkDate(earlier)
        runBlocking {
            withTimeout(5_000) {
                repository.snapshot.first { snapshot ->
                    snapshot.items.filterIsInstance<Appointment>().any { it.title == title && it.time == "00:59" }
                }
            }
        }
        openRow()
        pressBack()
        checkDate(earlier)
        onView(withId(R.id.dailySummaryList)).check(matches(isDisplayed()))
        awaitOverviewRow(withText(containsString(title)))
        onView(withText(containsString(title))).perform(click())
        onView(allOf(withId(R.id.itemDeleteButton), isDisplayed())).perform(click())
        checkDate(earlier)
    }

    @Test
    fun settingsSwitchPersistsAndChangesTimePicker() {
        activityRule.scenario.onActivity { AppointmentTimeFormat.save(it, false) }
        openDrawer()
        onView(drawerItem(R.id.nav_settings)).perform(click())
        onView(withId(R.id.use24HourSwitch)).check(matches(not(isChecked()))).perform(click())
        onView(withId(R.id.use24HourSwitch)).check(matches(isChecked()))
        activityRule.scenario.recreate()
        onView(withId(R.id.use24HourSwitch)).check(matches(isChecked()))
        onView(withContentDescription(R.string.action_back)).perform(click())
        openDrawer()
        onView(drawerItem(R.id.nav_appointments)).perform(click())
        onView(withId(R.id.addApptButton)).perform(click())
        onView(withId(R.id.appointmentTimeLabel)).check(matches(withText(R.string.appointment_time_24)))
        onView(withId(R.id.appointmentMeridiemSpinner)).check(matches(not(isDisplayed())))
        activityRule.scenario.onActivity { AppointmentTimeFormat.save(it, false) }
    }

    @Test
    fun firstPeriodUsesFullSetupAndNextDayUsesDailyEntry() {
        val today = LocalDate.now()
        val repository = CalendarRepositoryProvider.repository
        val note = "Period setup regression ${System.nanoTime()}"
        val before = runBlocking { withTimeout(5_000) { repository.snapshot.first { it.loaded } } }
        assumeTrue(before.items.none { it is PeriodLog })
        try {
            logPreviousCycleAndDay(today, repository, note)
        } finally {
            runBlocking {
                repository.snapshot.first().items.filterIsInstance<PeriodLog>()
                    .filter { it.notes == note }
                    .forEach { repository.delete(it.id) }
            }
        }
    }

    private fun logPreviousCycleAndDay(today: LocalDate, repository: CalendarRepository, note: String) {
        onView(bottomTab(R.id.nav_periods)).perform(click())
        onView(withText(R.string.period_setup_title)).check(matches(isDisplayed()))
        onView(withId(R.id.periodDurationInput)).check(matches(withText("")))
        onView(withId(R.id.periodStartDateInput)).check(matches(withText("")))
        onView(withId(R.id.periodStartDateInput)).perform(scrollTo(), click())
        onView(isAssignableFrom(DatePicker::class.java)).perform(
            object : ViewAction {
                override fun getConstraints() = isAssignableFrom(DatePicker::class.java)
                override fun getDescription() = "Choose the previous day"
                override fun perform(uiController: UiController, view: View) {
                    val date = today.minusDays(4)
                    (view as DatePicker).updateDate(date.year, date.monthValue - 1, date.dayOfMonth)
                }
            },
        )
        onView(withId(android.R.id.button1)).perform(click())
        onView(withId(R.id.periodDurationInput)).perform(scrollTo(), typeText("3"))
        chooseNormalFlow()
        onView(withId(R.id.periodNotesInput)).perform(scrollTo(), typeText(note))
        closeSoftKeyboard()
        onView(withId(R.id.addPeriodLogButton)).perform(scrollTo(), click())
        runBlocking {
            withTimeout(5_000) { repository.snapshot.first { it.items.filterIsInstance<PeriodLog>().any { log -> log.startsCycle && log.loggedDays == 3 } } }
        }
        selectDate(today.minusDays(2))
        onView(allOf(withId(R.id.itemTextNotes), isDescendantOfA(withId(R.id.periodSummaryList))))
            .check(matches(withText(note)))
        selectDate(today)
        onView(withText(R.string.empty_period_day)).check(matches(isDisplayed()))
        onView(withId(R.id.addPeriodButton)).perform(click())
        onView(withId(R.id.periodCurrentCycle)).check(matches(isChecked()))
        chooseNormalFlow()
        onView(withId(R.id.periodNotesInput)).perform(scrollTo(), typeText(note))
        closeSoftKeyboard()
        onView(withId(R.id.addPeriodLogButton)).perform(scrollTo(), click())
        runBlocking {
            withTimeout(5_000) {
                repository.snapshot.first {
                    it.items.filterIsInstance<PeriodLog>().any { log -> !log.startsCycle && log.dateKey == today.toString() }
                }
            }
        }
    }

    private fun chooseNormalFlow() {
        activityRule.scenario.onActivity { it.findViewById<Spinner>(R.id.flowSpinner).setSelection(2) }
    }

    @Test
    fun habitCalendarShowsDifferentStatusesOnTheSameDate() {
        val repository = CalendarRepositoryProvider.repository
        val date = LocalDate.now()
        val prefix = "Habit bars ${System.nanoTime()} "
        val ids = runBlocking {
            val statuses = listOf(HabitStatus.COMPLETE, HabitStatus.SKIPPED, HabitStatus.UNRECORDED)
            statuses.map { status ->
                val name = prefix + status.name
                repository.add(HabitCheck(date.toString(), name, 1))
                val habit = repository.snapshot.first().items.filterIsInstance<HabitCheck>().first { it.habitName == name }
                repository.setHabitStatus(habit.id, date.toString(), status)
                habit.id
            }
        }
        try {
            var description = ""
            activityRule.scenario.onActivity { description = it.getString(R.string.habit_day_counts, 1, 1, 1) }
            onView(bottomTab(R.id.nav_habits)).perform(click())
            onView(allOf(withId(R.id.habitDayBars), withContentDescription(description))).check(matches(isDisplayed()))
        } finally {
            runBlocking { ids.forEach { repository.delete(it) } }
        }
    }

    private fun selectDate(date: LocalDate) {
        activityRule.scenario.onActivity { activity ->
            ViewModelProvider(activity)[CalendarViewModel::class.java].selectDate(date)
        }
    }

    private fun checkDate(date: LocalDate) {
        onView(withId(R.id.idTVDate)).check(matches(withText(date.format(DateTimeFormatter.ofPattern("MM/dd/yyyy")))))
    }

    @Test
    fun todoListStartsExpandedAndScrollsToLastTaskWithVisibleScrollbar() {
        val repository = CalendarRepositoryProvider.repository
        val prefix = "Scroll test ${System.nanoTime()} "
        val titles = (1..25).map { prefix + it.toString().padStart(2, '0') }
        runBlocking { titles.forEach { repository.add(Todo(LocalDate.now().toString(), it)) } }

        try {
            onView(bottomTab(R.id.nav_todo)).perform(click())
            onView(withId(R.id.calendarView)).check(matches(not(isDisplayed())))
            onView(withId(R.id.todoCalendarToggle)).perform(click())
            onView(withId(R.id.calendarView)).check(matches(isDisplayed()))
            onView(withId(R.id.todoCalendarToggle)).perform(click())
            activityRule.scenario.onActivity { activity ->
                val list = activity.findViewById<RecyclerView>(R.id.todoSummaryList)
                assertTrue(list.isVerticalScrollBarEnabled)
                assertFalse(list.isScrollbarFadingEnabled)
                assertTrue(list.canScrollVertically(1))
                val state = ViewModelProvider(activity)[CalendarViewModel::class.java].uiState.value
                list.scrollToPosition(state.todos.indexOfFirst { it.title == titles.last() })
            }
            onView(withText(titles.last())).check(matches(isDisplayed()))
        } finally {
            runBlocking {
                repository.snapshot.first().items.filterIsInstance<Todo>()
                    .filter { it.title in titles }
                    .forEach { repository.delete(it.id) }
            }
        }
    }

    @Test
    fun seededTodoAppearsOnMainWhenItsDateIsSelected() {
        runBlocking {
            CalendarRepositoryProvider.repository.add(Todo("2026-08-17", "Eat", "food"))
        }
        activityRule.scenario.onActivity { activity ->
            ViewModelProvider(activity)[CalendarViewModel::class.java]
                .selectDate(LocalDate.of(2026, 8, 17))
        }

        onView(
            allOf(
                withText(containsString("Eat")),
                isDescendantOfA(withId(R.id.dailySummaryList)),
            ),
        ).check(matches(isDisplayed()))
    }

    @Test
    fun todoCreatedOnTodoTabAppearsOnMain() {
        onView(bottomTab(R.id.nav_todo)).perform(click())
        onView(withId(R.id.addNewToDoButton)).perform(click())
        onView(withId(R.id.toDoTitleInput)).perform(typeText("Main visibility test"))
        onView(withId(R.id.toDoNotesInput)).perform(typeText("Created from To-Dos"))
        closeSoftKeyboard()
        onView(withId(R.id.addToDoConfirmButton)).perform(click())

        onView(bottomTab(R.id.nav_overview)).perform(click())

        activityRule.scenario.onActivity { activity ->
            val navHost = activity.supportFragmentManager
                .findFragmentById(R.id.navHostFragment) as NavHostFragment
            assertEquals(R.id.nav_overview, navHost.navController.currentDestination?.id)
        }
        onView(withId(R.id.dailySummaryList)).check(matches(isDisplayed()))
        onView(
            allOf(
                withText(containsString("Main visibility test")),
                isDescendantOfA(withId(R.id.dailySummaryList)),
            ),
        )
            .check(matches(isDisplayed()))
    }

    @Test
    fun mainMenuReturnsFromAppointmentEditorToOverview() {
        runBlocking {
            CalendarRepositoryProvider.repository.add(
                Appointment(
                    dateKey = LocalDate.now().toString(),
                    title = "Navigation test",
                    notes = "Editor navigation",
                    time = "9",
                    meridiem = "AM",
                ),
            )
        }
        onView(withText(containsString("Navigation test"))).perform(click())
        onView(allOf(withId(R.id.itemEditButton), isDisplayed())).perform(click())

        activityRule.scenario.onActivity { activity ->
            val navHost = activity.supportFragmentManager
                .findFragmentById(R.id.navHostFragment) as NavHostFragment
            assertEquals(R.id.nav_appointments, navHost.navController.currentDestination?.id)
            assertEquals(
                R.id.nav_appointments,
                activity.findViewById<BottomNavigationView>(R.id.bottomNavigation).selectedItemId,
            )
        }
        onView(withId(R.id.appointmentAddNewPanel)).check(matches(isDisplayed()))

        onView(bottomTab(R.id.nav_overview)).perform(click())

        onView(withId(R.id.dailySummaryList)).check(matches(isDisplayed()))
    }

    @Test
    fun deleteFromMainRemovesTheItemAndStaysOnMain() {
        val title = "Delete navigation test ${System.nanoTime()}"
        val repository = CalendarRepositoryProvider.repository
        runBlocking {
            repository.add(
                Todo(
                    dateKey = LocalDate.now().toString(),
                    title = title,
                    notes = "Temporary",
                ),
            )
        }

        awaitOverviewRow(withText(title))
        onView(withText(title)).perform(click())
        onView(allOf(withId(R.id.itemDeleteButton), isDisplayed())).perform(click())
        runBlocking {
            withTimeout(5_000) { repository.snapshot.first { it.items.filterIsInstance<Todo>().none { task -> task.title == title } } }
        }

        activityRule.scenario.onActivity { activity ->
            val navHost = activity.supportFragmentManager
                .findFragmentById(R.id.navHostFragment) as NavHostFragment
            assertEquals(R.id.nav_overview, navHost.navController.currentDestination?.id)
        }
        awaitOverviewRow(withText(title), present = false)
        onView(withText(title)).check(doesNotExist())
        onView(withId(R.id.dailySummaryList)).check(matches(isDisplayed()))
    }
}
