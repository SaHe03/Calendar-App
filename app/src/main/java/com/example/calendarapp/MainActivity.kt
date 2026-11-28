package com.example.calendarapp

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.net.Uri
import android.provider.Settings
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.IdRes
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.FragmentActivity
import androidx.navigation.NavController
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.ui.NavigationUI
import androidx.navigation.ui.setupWithNavController
import com.example.calendarapp.databinding.MainActivityBinding
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class MainActivity : FragmentActivity() {

    private lateinit var binding: MainActivityBinding
    private lateinit var navController: NavController
    private val viewModel: CalendarViewModel by viewModels()
    private var lastCalendarDestination: Int? = null
    private var preserveDateOnNavigation = false
    private val permissionUpdates = MutableStateFlow(0)
    val reminderPermissionUpdates = permissionUpdates.asStateFlow()
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        updateReminderPermissions()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CalendarRepositoryProvider.get(applicationContext)
        CalendarReminders.start(applicationContext)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = MainActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            binding.mainContent.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
            binding.drawerNavigation.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(binding.root)

        val navHostFragment = supportFragmentManager
            .findFragmentById(R.id.navHostFragment) as NavHostFragment
        navController = navHostFragment.navController
        lastCalendarDestination = savedInstanceState?.getInt(LAST_CALENDAR_DESTINATION)
            ?.takeIf { it != 0 }
        binding.bottomNavigation.setupWithNavController(navController)
        binding.drawerNavigation.setNavigationItemSelectedListener { item ->
            binding.helpDrawer.closeDrawer(GravityCompat.START)
            when {
                navController.currentDestination?.id == item.itemId -> true
                isUtilityDestination(item.itemId) -> {
                    navController.navigate(item.itemId)
                    true
                }
                else -> NavigationUI.onNavDestinationSelected(item, navController)
            }
        }
        binding.toolbar.setNavigationOnClickListener {
            if (isUtilityDestination(navController.currentDestination?.id)) {
                navController.popBackStack()
            } else {
                binding.helpDrawer.openDrawer(GravityCompat.START)
            }
        }
        binding.helpDrawer.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerSlide(drawerView: android.view.View, slideOffset: Float) {
                if (slideOffset > 0f && !drawerBack.isEnabled) {
                    drawerBack.remove()
                    onBackPressedDispatcher.addCallback(this@MainActivity, drawerBack)
                }
                drawerBack.isEnabled = slideOffset > 0f
            }
        })
        onBackPressedDispatcher.addCallback(this, drawerBack)
        navController.addOnDestinationChangedListener { _, destination, _ ->
            val showingUtility = isUtilityDestination(destination.id)
            binding.drawerNavigation.setCheckedItem(destination.id)
            binding.toolbar.title = destination.label
            binding.toolbar.setNavigationIcon(if (showingUtility) R.drawable.ic_help_back else R.drawable.ic_drawer_menu)
            binding.toolbar.setNavigationContentDescription(if (showingUtility) R.string.action_back else R.string.open_navigation_drawer)
            binding.bottomNavigation.isVisible = !showingUtility
            binding.helpDrawer.setDrawerLockMode(
                if (showingUtility) DrawerLayout.LOCK_MODE_LOCKED_CLOSED else DrawerLayout.LOCK_MODE_UNLOCKED,
            )
            if (!showingUtility && destination.id != lastCalendarDestination) {
                if (lastCalendarDestination != null && !preserveDateOnNavigation) {
                    viewModel.resetCalendarSelection()
                }
                lastCalendarDestination = destination.id
            }
        }
        if (savedInstanceState == null) openReminderDestination(intent)
    }

    override fun onResume() {
        super.onResume()
        updateReminderPermissions()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openReminderDestination(intent)
    }

    private fun openReminderDestination(intent: Intent) {
        if (intent.action != CalendarReminders.OPEN_ACTION) return
        val destination = intent.getIntExtra(CalendarReminders.EXTRA_DESTINATION, 0)
        if (destination in setOf(R.id.nav_appointments, R.id.nav_todo, R.id.nav_habits, R.id.nav_periods)) {
            binding.bottomNavigation.selectedItemId = destination
        }
    }

    fun requestReminderPermission(explicit: Boolean = false) {
        if (CalendarReminders.notificationsAllowed(this)) return
        if (Build.VERSION.SDK_INT >= 33) {
            val prompted = CalendarReminders.alreadyPrompted(this)
            if (!prompted || (explicit && shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
                CalendarReminders.markPrompted(this)
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        if (explicit) {
            val settingsIntent = if (Build.VERSION.SDK_INT >= 26) {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
            }
            startActivity(settingsIntent)
        }
    }

    private fun updateReminderPermissions() {
        permissionUpdates.value += 1
        CalendarReminders.refresh(applicationContext)
    }

    private val drawerBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = binding.helpDrawer.closeDrawer(GravityCompat.START)
    }

    fun openOverviewEditor(@IdRes destinationId: Int, item: CalendarItem) {
        if (navController.currentDestination?.id != R.id.nav_overview) return
        viewModel.requestEdit(item, fromOverview = true)
        preserveDateOnNavigation = true
        try {
            binding.bottomNavigation.selectedItemId = destinationId
        } finally {
            preserveDateOnNavigation = false
        }
    }

    fun finishEditor() {
        val returnToOverview = viewModel.clearEditRequest()
        if (returnToOverview) {
            preserveDateOnNavigation = true
            try {
                navController.popBackStack(R.id.nav_overview, false)
            } finally {
                preserveDateOnNavigation = false
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(LAST_CALENDAR_DESTINATION, lastCalendarDestination ?: 0)
        super.onSaveInstanceState(outState)
    }

    private companion object {
        const val LAST_CALENDAR_DESTINATION = "last_calendar_destination"
        fun isUtilityDestination(id: Int?) = id == R.id.nav_help || id == R.id.nav_settings
    }
}


