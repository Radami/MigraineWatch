package com.radami.migrainewatch.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.savedstate.read
import com.radami.migrainewatch.ui.screens.calendar.CalendarScreen
import com.radami.migrainewatch.ui.screens.calendar.LogEntryScreen
import com.radami.migrainewatch.ui.screens.intro.IntroPurpose
import com.radami.migrainewatch.ui.screens.intro.IntroScreen
import com.radami.migrainewatch.ui.screens.onboarding.OnboardingScreen
import com.radami.migrainewatch.ui.screens.pressure.PressureScreen
import com.radami.migrainewatch.ui.screens.settings.SettingsScreen
import com.radami.migrainewatch.ui.screens.today.TodayScreen
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlin.time.Clock

/**
 * @param locationZone the location's zone, so "today" for a new log entry means today there.
 * @param openTab a tab to show on top of [startDestination] once, for a notification that
 *   opens the app on a different screen than usual.
 * @param onTabOpened called once [openTab] is shown, so a caller can clear the request and make
 *   the same tab openable again.
 */
@Composable
fun AppNavigation(
    startDestination: String,
    locationZone: TimeZone,
    openTab: Screen? = null,
    onTabOpened: () -> Unit = {}
) {
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination

    // The bar and the log button belong to the tabs, so they show only once every screen on
    // display is a tab. A screen still fading out counts: showing the bar as soon as the route
    // changes would squeeze that screen up above the bar for the rest of its fade.
    // Before the first screen is set up nothing is on display yet; the start destination
    // stands in, so launching onto a tab shows the bar at once instead of sliding it in.
    val visibleEntries by navController.visibleEntries.collectAsState()
    val visibleRoutes = visibleEntries.map { it.destination.route }.ifEmpty { listOf(startDestination) }
    val showBottomBar = visibleRoutes.all { it in TAB_ROUTES }

    // The bar's height as last laid out, kept while it is hidden so the tabs' room for it
    // never changes. Zero until it first shows, on a launch that starts with the intro.
    val density = LocalDensity.current
    var barHeight by remember { mutableStateOf(0.dp) }

    // Navigating rather than starting there keeps Today underneath, so back out of an alert
    // leaves the user where the app would have opened anyway.
    val tabOpened by rememberUpdatedState(onTabOpened)
    LaunchedEffect(openTab) {
        val tab = openTab ?: return@LaunchedEffect
        navController.navigateToTab(tab)
        tabOpened()
    }

    Scaffold(
        floatingActionButton = {
            // One shared log-symptoms FAB for the three main tabs. The Scaffold slot keeps
            // it pinned to the bottom-right corner, floating above scrolling content. It grows
            // in when the tabs return, and leaves at once so it never sits over another screen.
            AnimatedVisibility(
                visible = showBottomBar,
                enter = scaleIn() + fadeIn(),
                exit = ExitTransition.None
            ) {
                FloatingActionButton(
                    onClick = {
                        navController.navigate(
                            Screen.LogEntry.withDate(Clock.System.todayIn(locationZone).toString())
                        )
                    }
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Log today's symptoms")
                }
            }
        },
        bottomBar = {
            // Slides up from the edge when the tabs return, and leaves at once, so a full-screen
            // page coming in has its final size from its first frame.
            AnimatedVisibility(
                visible = showBottomBar,
                enter = slideInVertically { fullHeight -> fullHeight },
                exit = ExitTransition.None
            ) {
                NavigationBar(
                    windowInsets = bottomBarInsets(),
                    modifier = Modifier.onSizeChanged { barHeight = with(density) { it.height.toDp() } }
                ) {
                    bottomNavItems.forEach { item ->
                        NavigationBarItem(
                            selected = currentDestination?.hierarchy?.any { it.route == item.screen.route } == true,
                            onClick = { navController.navigateToTab(item.screen) },
                            icon = {
                                Icon(
                                    imageVector = item.icon,
                                    contentDescription = item.contentDescription
                                )
                            },
                            label = { Text(item.label) }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        // The screen area keeps one size whether or not the bar shows: only the system's own
        // bottom inset is kept clear here, and each tab makes room for the bar in its list.
        // Resizing the area as the bar came and went would squeeze a screen mid-fade, and
        // scroll a list that sits at its end.
        val layoutDirection = LocalLayoutDirection.current
        val systemBottom = ScaffoldDefaults.contentWindowInsets.asPaddingValues().calculateBottomPadding()
        val screenPadding = PaddingValues(
            start = innerPadding.calculateStartPadding(layoutDirection),
            top = innerPadding.calculateTopPadding(),
            end = innerPadding.calculateEndPadding(layoutDirection),
            bottom = systemBottom
        )

        // How far the bar reaches above that inset: the room each tab leaves under its content.
        val barClearance = (barHeight - systemBottom).coerceAtLeast(0.dp)

        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = Modifier.padding(screenPadding)
        ) {
            // Popped on the way out, so Back from the location step leaves the app rather
            // than replaying the intro.
            screen(Screen.Intro.route) {
                IntroScreen(
                    purpose = IntroPurpose.FirstLaunch,
                    onFinish = {
                        navController.navigate(Screen.Onboarding.route) {
                            popUpTo(Screen.Intro.route) { inclusive = true }
                        }
                    }
                )
            }
            // Read again from Settings: leaving goes back there.
            screen(Screen.HowItWorks.route) {
                IntroScreen(
                    purpose = IntroPurpose.Replay,
                    onFinish = { navController.popBackStack() }
                )
            }
            screen(Screen.Onboarding.route) {
                OnboardingScreen(
                    onComplete = {
                        navController.navigate(Screen.Today.route) {
                            popUpTo(Screen.Onboarding.route) { inclusive = true }
                        }
                    }
                )
            }
            screen(Screen.Today.route) {
                TodayScreen(
                    // The banner and outlook days both lead here: Pressure lists and shades
                    // every event and day on the chart.
                    onViewPressure = { navController.navigateToTab(Screen.Pressure) },
                    onChangeLocation = { navController.navigate(Screen.Onboarding.route) },
                    bottomBarClearance = barClearance
                )
            }
            screen(Screen.Pressure.route) {
                PressureScreen(
                    onChangeLocation = { navController.navigate(Screen.Onboarding.route) },
                    bottomBarClearance = barClearance
                )
            }
            screen(Screen.Calendar.route) {
                CalendarScreen(
                    onLogEntry = { date ->
                        navController.navigate(Screen.LogEntry.withDate(date.toString()))
                    },
                    bottomBarClearance = barClearance
                )
            }
            screen(Screen.Settings.route) {
                SettingsScreen(
                    onChangeLocation = { navController.navigate(Screen.Onboarding.route) },
                    onShowIntro = { navController.navigate(Screen.HowItWorks.route) },
                    bottomBarClearance = barClearance
                )
            }
            screen(Screen.LogEntry.route) { backStackEntry ->
                val dateStr = backStackEntry.arguments?.read { getStringOrNull(LOG_ENTRY_DATE) } ?: return@screen
                LogEntryScreen(
                    date = LocalDate.parse(dateStr),
                    onSaved = { navController.popBackStack() },
                    onBack = { navController.popBackStack() }
                )
            }
        }
    }
}

/**
 * Switches to a bottom-bar tab: one entry per tab on the back stack, each remembering where it
 * was left, and back always returning to the start destination rather than retracing the tabs.
 */
private fun NavController.navigateToTab(screen: Screen) {
    navigate(screen.route) {
        popUpTo(graph.findStartDestination().id) {
            saveState = true
        }
        launchSingleTop = true
        restoreState = true
    }
}
