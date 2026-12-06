package com.radami.migrainewatch

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import com.radami.migrainewatch.coroutines.catchingFailures
import com.radami.migrainewatch.data.location.LocationUpkeep
import com.radami.migrainewatch.data.location.LocationUpkeepTrigger
import com.radami.migrainewatch.logging.Logger
import com.radami.migrainewatch.ui.MigraineWatchApp
import com.radami.migrainewatch.ui.UiDependencies
import com.radami.migrainewatch.ui.navigation.Screen
import com.radami.migrainewatch.workers.PressureFetchWorker
import androidx.work.WorkManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    /**
     * A screen the app can be asked to open on top of Today, named by [EXTRA_OPEN_TAB]. An
     * enum, not a raw route, so a name that isn't openable can never reach the nav graph.
     */
    enum class Tab(internal val screen: Screen) {
        PRESSURE(Screen.Pressure)
    }

    companion object {
        /**
         * Which tab to open on top of Today. Holds a [Tab] name rather than a bar position, so
         * reordering the bottom bar can't silently repoint a pending notification.
         */
        const val EXTRA_OPEN_TAB = "openTab"

        private const val TAG = "MainActivity"
    }

    @Inject
    lateinit var uiDependencies: UiDependencies

    @Inject
    lateinit var locationUpkeep: LocationUpkeep

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val workManager = WorkManager.getInstance(this)
        PressureFetchWorker.schedule(workManager)
        // Periodic work does not run until an interval has elapsed, so refresh and rebuild
        // the pending warnings now as well.
        PressureFetchWorker.runNow(workManager)

        // Only on a fresh launch: the extra is a one-shot instruction, but the intent outlives
        // the activity and would otherwise replay over a tab the nav controller just restored.
        val requestedTab = if (savedInstanceState == null) requestedTab() else null

        enableEdgeToEdge()
        setContent {
            MigraineWatchApp(dependencies = uiDependencies, openTab = requestedTab)
        }
    }

    /**
     * Every return to the app, including from the permission page in Settings: reads how
     * closely the app can follow, and where the device is now. For a user who only allows
     * location while the app is open, this is the only time it updates.
     */
    override fun onStart() {
        super.onStart()

        lifecycleScope.launch {
            catchingFailures { locationUpkeep.run(LocationUpkeepTrigger.AppOpened) }
                .onFailure { Logger.e(TAG, "Location upkeep failed", it) }
        }
    }

    /**
     * The tab named by [EXTRA_OPEN_TAB], if it names one. Any app can start this launcher
     * activity with arbitrary extras, so an unrecognized name is ignored, not passed to the
     * nav graph.
     */
    private fun requestedTab(): Screen? {
        val name = intent.getStringExtra(EXTRA_OPEN_TAB) ?: return null
        return Tab.entries.firstOrNull { it.name == name }?.screen
    }
}
