package com.example.calendarapp

import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.typeText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isDescendantOfA
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.fragment.NavHostFragment
import com.google.android.material.bottomnavigation.BottomNavigationView
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.allOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import kotlinx.coroutines.runBlocking

@RunWith(AndroidJUnit4::class)
class NavigationRegressionTest {

    @get:Rule
    val activityRule = ActivityScenarioRule(MainActivity::class.java)

    @Test
    fun seededTodoAppearsOnMainWhenItsDateIsSelected() {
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
        onView(withId(R.id.nav_todo)).perform(click())
        onView(withId(R.id.addNewToDoButton)).perform(click())
        onView(withId(R.id.toDoTitleInput)).perform(typeText("Main visibility test"))
        onView(withId(R.id.toDoNotesInput)).perform(typeText("Created from To-Dos"))
        closeSoftKeyboard()
        onView(withId(R.id.addToDoConfirmButton)).perform(click())

        onView(withId(R.id.nav_overview)).perform(click())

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

        onView(withId(R.id.nav_overview)).perform(click())

        onView(withId(R.id.dailySummaryList)).check(matches(isDisplayed()))
    }

    @Test
    fun deleteFromMainRemovesTheItemAndStaysOnMain() {
        runBlocking {
            CalendarRepositoryProvider.repository.add(
                Todo(
                    dateKey = LocalDate.now().toString(),
                    title = "Delete navigation test",
                    notes = "Temporary",
                ),
            )
        }

        onView(withText("Delete navigation test")).perform(click())
        onView(allOf(withId(R.id.itemDeleteButton), isDisplayed())).perform(click())

        activityRule.scenario.onActivity { activity ->
            val navHost = activity.supportFragmentManager
                .findFragmentById(R.id.navHostFragment) as NavHostFragment
            assertEquals(R.id.nav_overview, navHost.navController.currentDestination?.id)
        }
        onView(withText("Delete navigation test")).check(doesNotExist())
        onView(withId(R.id.dailySummaryList)).check(matches(isDisplayed()))
    }
}
