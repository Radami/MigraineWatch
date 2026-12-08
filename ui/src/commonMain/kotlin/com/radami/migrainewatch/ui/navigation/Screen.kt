package com.radami.migrainewatch.ui.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TrendingDown
import androidx.compose.ui.graphics.vector.ImageVector

sealed class Screen(val route: String) {
    /** Three pages on how the app works, shown once, before the first location is set. */
    data object Intro : Screen("intro")

    /** The same three pages, opened again from Settings. */
    data object HowItWorks : Screen("how_it_works")

    data object Onboarding : Screen("onboarding")
    data object Today : Screen("today")
    data object Pressure : Screen("pressure")
    data object Calendar : Screen("calendar")
    data object Settings : Screen("settings")
    data object LogEntry : Screen("log_entry/{$LOG_ENTRY_DATE}") {
        fun withDate(date: String) = "log_entry/$date"
    }
}

/** The Log entry route's argument: the day being logged, as an ISO date. */
internal const val LOG_ENTRY_DATE = "date"

data class BottomNavItem(
    val screen: Screen,
    val label: String,
    val icon: ImageVector,
    val contentDescription: String
)

val bottomNavItems = listOf(
    BottomNavItem(Screen.Today, "Today", Icons.Default.Home, "Today screen"),
    BottomNavItem(Screen.Pressure, "Pressure", Icons.Default.TrendingDown, "Pressure screen"),
    BottomNavItem(Screen.Calendar, "Calendar", Icons.Default.CalendarMonth, "Calendar screen"),
    BottomNavItem(Screen.Settings, "Settings", Icons.Default.Settings, "Settings screen")
)
