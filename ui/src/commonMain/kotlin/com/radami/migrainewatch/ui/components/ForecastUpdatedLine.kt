package com.radami.migrainewatch.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.radami.migrainewatch.format.AppDateFormats
import com.radami.migrainewatch.format.format
import com.radami.migrainewatch.ui.theme.SECONDARY_ALPHA
import kotlinx.datetime.TimeZone
import kotlin.time.Instant

/** Names what was updated: next to the location, a bare "Updated" read as the place's time. */
private const val FORECAST_UPDATED = "Forecast updated"

/** Stands in for the time before the first forecast has arrived. */
private const val NO_TIME = "—"

/**
 * When the forecast was last fetched, as a footer under a screen's cards: "Forecast updated
 * Sunday, 6 December 2026, 23:55".
 *
 * @param lastUpdated the newest fetch; null before the first one.
 * @param zone the location's, which the time is given in.
 */
@Composable
fun ForecastUpdatedLine(lastUpdated: Instant?, zone: TimeZone, modifier: Modifier = Modifier) {
    val time = lastUpdated?.let { AppDateFormats.FULL_DATE_TIME.format(it, zone) } ?: NO_TIME

    // Centred as a footer; the text itself settles in place when a new fetch lands.
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        SettlingText(
            text = "$FORECAST_UPDATED $time",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = SECONDARY_ALPHA),
            label = "forecastUpdated"
        )
    }
}
