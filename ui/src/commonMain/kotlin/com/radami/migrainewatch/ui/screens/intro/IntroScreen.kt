package com.radami.migrainewatch.ui.screens.intro

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.radami.migrainewatch.domain.PressureDirection
import com.radami.migrainewatch.domain.Severity
import com.radami.migrainewatch.format.label
import com.radami.migrainewatch.ui.components.DayMarker
import com.radami.migrainewatch.ui.components.DayRisk
import com.radami.migrainewatch.ui.components.LEGEND_SWATCH_SIZE
import com.radami.migrainewatch.ui.components.SeveritySwatch
import com.radami.migrainewatch.ui.theme.FAINT_ALPHA
import com.radami.migrainewatch.ui.theme.SECONDARY_ALPHA
import com.radami.migrainewatch.ui.theme.SUPPORTING_ALPHA
import com.radami.migrainewatch.ui.theme.color
import kotlinx.coroutines.launch

/** One page of the intro, in the order shown. Each teaches one thing the Today screen assumes. */
enum class IntroPage(
    val title: String,
    val body: String
) {
    DaysToWatch(
        title = "Know which days to watch",
        body = "Big swings in air pressure can trigger migraines. We check the forecast where " +
            "you are and circle the days with a big swing."
    ),
    HeadsUp(
        title = "A heads-up before it hits",
        body = "We'll notify you before a swing starts. Choose how big a swing counts in Settings."
    ),
    LogHowYouFeel(
        title = "Log how you feel",
        body = "Tap + to note your day. Over time, the Calendar shows your days next to the risky ones."
    )
}

/** Why the intro is on screen, which decides what its last button says. */
enum class IntroPurpose(val finishLabel: String) {

    /** A new user, about to pick a location next. */
    FirstLaunch("Get started"),

    /** Opened again from Settings, to read and go back. */
    Replay("Done")
}

private const val SKIP = "Skip"
private const val NEXT = "Next"

/** Same edge as the location step that follows, so the two read as one flow. */
private val PAGE_PADDING = 32.dp

/** Every illustration gets the same box, so the titles under them line up from page to page. */
private val ILLUSTRATION_HEIGHT = 120.dp

private val ILLUSTRATION_TO_TITLE = 32.dp
private val TITLE_TO_BODY = 16.dp
private val DOTS_TO_BUTTONS = 24.dp

private val DOT_SIZE = 8.dp
private val DOT_GAP = 8.dp

/**
 * The intro: three pages, then [onFinish]. "Skip" and the last page's button both finish, so
 * what follows is the same whichever way the user leaves.
 *
 * @param purpose first launch or a replay from Settings; only the last button's label differs.
 * @param onFinish leaves the intro; the caller decides where to.
 */
@Composable
fun IntroScreen(purpose: IntroPurpose, onFinish: () -> Unit) {
    val pagerState = rememberPagerState { IntroPage.entries.size }
    val scope = rememberCoroutineScope()

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(PAGE_PADDING)
        ) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.weight(1f)
            ) { index ->
                IntroPageContent(IntroPage.entries[index])
            }

            PageDots(pagerState, modifier = Modifier.align(Alignment.CenterHorizontally))
            Spacer(Modifier.height(DOTS_TO_BUTTONS))

            // The last page finishes instead of moving on, and drops "Skip", which would do
            // the same. A forward button is always there, so swiping is never the only way on.
            val isLastPage = pagerState.currentPage == IntroPage.entries.lastIndex
            IntroButtons(
                forwardLabel = if (isLastPage) purpose.finishLabel else NEXT,
                onSkip = onFinish.takeUnless { isLastPage },
                onForward = {
                    if (isLastPage) {
                        onFinish()
                        return@IntroButtons
                    }

                    scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                }
            )
        }
    }
}

@Composable
private fun IntroPageContent(page: IntroPage) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Pictures only echo the words below them, so screen readers skip them.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(ILLUSTRATION_HEIGHT)
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center
        ) {
            when (page) {
                IntroPage.DaysToWatch -> WeekIllustration()
                IntroPage.HeadsUp -> WarningIllustration()
                IntroPage.LogHowYouFeel -> LogIllustration()
            }
        }

        Spacer(Modifier.height(ILLUSTRATION_TO_TITLE))
        Text(
            page.title,
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(TITLE_TO_BODY))
        Text(
            page.body,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = SUPPORTING_ALPHA)
        )
    }
}

/** Where the user is in the three pages: the current one full strength, the rest faint. */
@Composable
private fun PageDots(pagerState: PagerState, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(DOT_GAP)
    ) {
        IntroPage.entries.indices.forEach { index ->
            val alpha = if (index == pagerState.currentPage) 1f else FAINT_ALPHA
            Box(
                Modifier
                    .size(DOT_SIZE)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = alpha))
            )
        }
    }
}

/**
 * "Skip" bottom left, the forward button bottom right, so both sit in thumb reach.
 *
 * @param onSkip null hides "Skip".
 */
@Composable
private fun IntroButtons(forwardLabel: String, onSkip: (() -> Unit)?, onForward: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        onSkip?.let { TextButton(onClick = it) { Text(SKIP) } }

        Spacer(Modifier.weight(1f))
        Button(onClick = onForward) { Text(forwardLabel) }
    }
}

// --- Page 1: a sample week, drawn with the outlook's own day markers ---

/** One day of the sample week: its weekday letter pair, its date, and whether it is circled. */
private data class SampleDay(val weekday: String, val day: Int, val risk: DayRisk)

/** Two risky days mid-week, so the circles stand out against plain days on both sides. */
private val SAMPLE_WEEK = listOf(
    SampleDay("Sat", 26, DayRisk.Normal),
    SampleDay("Sun", 27, DayRisk.Normal),
    SampleDay("Mon", 28, DayRisk.High),
    SampleDay("Tue", 29, DayRisk.High),
    SampleDay("Wed", 30, DayRisk.Normal),
    SampleDay("Thu", 1, DayRisk.Normal)
)

private val SAMPLE_MARKER_SIZE = 36.dp
private val SAMPLE_DAY_GAP = 6.dp
private val WEEKDAY_TO_MARKER = 4.dp

@Composable
private fun WeekIllustration() {
    Row(horizontalArrangement = Arrangement.spacedBy(SAMPLE_DAY_GAP)) {
        SAMPLE_WEEK.forEach { sample ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    sample.weekday,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = SECONDARY_ALPHA)
                )
                Spacer(Modifier.height(WEEKDAY_TO_MARKER))
                DayMarker(
                    day = sample.day,
                    severityColor = null,
                    risk = sample.risk,
                    isToday = false,
                    modifier = Modifier.size(SAMPLE_MARKER_SIZE)
                )
            }
        }
    }
}

// --- Page 2: a warning, styled like Today's alert banner ---

/** When the sample swing starts. A plain example time; no threshold, as hPa means little here. */
private const val SAMPLE_WARNING_TIMING = "Starts Monday 21:00"

private val WARNING_SHAPE = RoundedCornerShape(12.dp)
private val WARNING_PADDING_HORIZONTAL = 16.dp
private val WARNING_PADDING_VERTICAL = 12.dp
private val WARNING_ICON_TO_TEXT = 12.dp

@Composable
private fun WarningIllustration() {
    val headline = PressureDirection.DROP.label.replaceFirstChar { it.uppercase() }
    val onContainer = MaterialTheme.colorScheme.onErrorContainer

    Surface(
        shape = WARNING_SHAPE,
        color = MaterialTheme.colorScheme.errorContainer
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = WARNING_PADDING_HORIZONTAL,
                vertical = WARNING_PADDING_VERTICAL
            ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Warning, contentDescription = null, tint = onContainer)
            Spacer(Modifier.width(WARNING_ICON_TO_TEXT))
            Text(
                "$headline\n$SAMPLE_WARNING_TIMING",
                style = MaterialTheme.typography.bodyMedium,
                color = onContainer
            )
        }
    }
}

// --- Page 3: the log button and the four colours a logged day can take ---

/** The log button's size on the main tabs, so the user recognises it there. */
private val SAMPLE_FAB_SIZE = 56.dp
private val SAMPLE_FAB_SHAPE = RoundedCornerShape(16.dp)
private val FAB_TO_LEGEND = 16.dp
private val LEGEND_ITEM_GAP = 12.dp
private val SWATCH_TO_LABEL = 4.dp

@Composable
private fun LogIllustration() {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            shape = SAMPLE_FAB_SHAPE,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(SAMPLE_FAB_SIZE)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Default.Add,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }

        Spacer(Modifier.height(FAB_TO_LEGEND))
        Row(horizontalArrangement = Arrangement.spacedBy(LEGEND_ITEM_GAP)) {
            Severity.entries.forEach { severity ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SeveritySwatch(color = severity.color, size = LEGEND_SWATCH_SIZE)
                    Spacer(Modifier.width(SWATCH_TO_LABEL))
                    Text(severity.label, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
