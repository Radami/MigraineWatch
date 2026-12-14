# MigraineWatch — Design Spec

How the app works and why it is built the way it is. `README.md` covers building, testing and
releasing; this document covers the architecture, the rules the code enforces, and the
reasoning behind the decisions that aren't obvious from reading the code.

It is distilled from the code's comments and the commit history. When this document and the
code disagree, one of them has a bug: fix whichever is wrong.

## Contents

1. [What the app does](#1-what-the-app-does)
2. [Architecture](#2-architecture)
3. [Domain: detecting pressure events](#3-domain-detecting-pressure-events)
4. [Warnings: from forecast to notification](#4-warnings-from-forecast-to-notification)
5. [Data layer](#5-data-layer)
6. [Time and time zones](#6-time-and-time-zones)
7. [Background refresh](#7-background-refresh)
8. [UI layer](#8-ui-layer)
9. [Error handling](#9-error-handling)
10. [Testing](#10-testing)
11. [Invariants](#11-invariants)
12. [Known exceptions and open questions](#12-known-exceptions-and-open-questions)

---

## 1. What the app does

MigraineWatch is for people whose migraines are triggered by changes in barometric pressure.

1. It tracks hourly pressure at one location, from [Open-Meteo](https://open-meteo.com/).
2. It detects pressure swings large enough to plausibly trigger a migraine ("events").
3. It warns the user ahead of an event with a local notification.
4. It lets the user log symptoms day by day, so they can compare their own pattern with the
   pressure history.

There is **no server**. Fetching, detection, scheduling, notifying and symptom logging all run
on the device. Network calls go to Open-Meteo's public, keyless endpoints, and to the platform's
geocoder (Google on Android, Apple on iOS), which names the device's position after a move
([§5.5](#55-following-the-device)).

---

## 2. Architecture

### 2.1 Overview

**Five inputs drive the app, and everything they feed runs on the device.** The screens and the
background refresh are the only ways in. Both go through the shared domain and data layers, and
warnings leave through a native queue as local notifications.

```mermaid
flowchart TB
    subgraph inputs["Inputs"]
        user(["User<br/>taps, settings, symptom logs"])
        gps(["Device location<br/>Play Services / Core Location"])
        meteo(["Open-Meteo<br/>forecast, archive, city search"])
        geo(["Platform geocoder<br/>Google / Apple"])
        sched(["OS scheduler<br/>WorkManager / BGAppRefreshTask"])
    end

    subgraph entry["Entry points"]
        screens["<b>:ui</b> Screens + ViewModels<br/>Today, Pressure, Calendar,<br/>Settings, Intro, Onboarding"]
        refresh["<b>app / iosApp</b><br/>Background refresh"]
    end

    subgraph domain[":shared domain"]
        usecase["PressureAlertUseCase<br/>events in the forecast"]
        monitor["AlertReconcileMonitor<br/>watches for changes"]
        reconciler["AlertReconciler<br/>which warnings to queue"]
    end

    subgraph data[":shared data"]
        prefs["UserPreferences<br/>DataStore"]
        repo["PressureRepository"]
        symptoms["SymptomRepository"]
        db[("Room database<br/>readings, symptoms, sent warnings")]
    end

    subgraph outputs["Outputs"]
        queue["<b>app / iosApp</b><br/>Warning queue<br/>WorkManager jobs / UN requests"]
        notification(["Local notification"])
    end

    user --> screens
    gps --> screens
    gps -->|moves| refresh
    meteo -->|city search| screens
    meteo -->|hourly pressure| repo
    geo -->|place name| screens
    geo -->|place name| refresh
    sched --> refresh

    screens -->|events, outlook| usecase
    screens -->|location, sensitivity| prefs
    screens -->|chart readings| repo
    screens -->|log entries| symptoms
    refresh -->|fetch| repo
    refresh -->|reconcile| reconciler

    monitor --> reconciler
    reconciler --> usecase
    usecase --> repo
    reconciler -->|sent warnings| db

    prefs -->|location changed| repo
    prefs -.->|settings changed| monitor
    repo -.->|new readings| monitor
    repo --> db
    symptoms --> db

    reconciler --> queue
    queue --> notification
```

Solid arrows are calls. Dotted arrows are changes the monitor watches for.

| Input | Enters through | Feeds |
|---|---|---|
| User | Screens | Settings, symptom logs, what is shown |
| Device location | Onboarding, each app open, and the OS waking the app after a move | The saved location ([§5.5](#55-following-the-device)) |
| Open-Meteo forecast and archive | `PressureRepository` | Stored hourly readings |
| Open-Meteo city search | Onboarding and Settings | The saved location |
| Platform geocoder | Onboarding's "use my location", and each saved move | The saved location's name ([§5.5](#names-never-coordinates)) |
| OS scheduler | Background refresh | A fetch, then a reconcile |

### 2.2 Modules

One Kotlin Multiplatform codebase serves Android and iOS. Only platform services are written per
platform.

```
shared/   KMP library (Android + iOS) — no UI
  domain/         detection, warning decisions, reconcile, outlook, streaks, chart windowing
  data/           Room (KMP), DataStore preferences, Ktor clients, repositories
  format/         nearly every user-visible spelling of dates, pressure, events, severities
  notifications/  the "schedule ahead" warning queue iOS uses
  coroutines/     catchingFailures, the one way failures are caught
  logging/        a three-level expect/actual Logger (Logcat / NSLog)

ui/       Compose Multiplatform (Android + iOS)
  screens/        Today, Pressure, Calendar + Log entry, Settings, Onboarding — one ViewModel each;
                  Intro, which needs none
  navigation/     routes, bottom bar, MigraineWatchApp root
  components/     the pressure chart, DayMarker, shared widgets
  theme/          Material 3 theme, brand palette
  platform/       interfaces/expects the screens need from the OS (location, permissions)

app/      Android application: Hilt wiring, WorkManager workers, the Android notifier
iosApp/   iOS application: SwiftUI host, BGTaskScheduler refresh, notification delegate
```

Dependency direction is one way: `app`/`iosApp` → `ui` → `shared`. Inside `shared`, the pure
rules (`AlertDetector`, `AlertNotificationDecider`, `DayOutlook`, `SymptomFreeStreak`,
`ChartWindow`) take plain domain types and depend on nothing. The orchestrating classes in
`domain` do reach into `data`: `PressureAlertUseCase` uses the repository, preferences and the
`PressureReading` entity (mapped to `PressureSample` before detection), and `AlertReconciler`
uses preferences and `NotifiedAlertDao` directly.

The iOS framework (`MigraineWatchKit`) is built from `:ui` and re-exports `:shared`, so Swift
sees both through one import.

### 2.3 What is shared and what is native

| Concern | Shared | Android | iOS |
|---|---|---|---|
| Detection, decisions, outlook, streaks | ✓ | | |
| Storage (Room, DataStore) | ✓ | `AndroidSQLiteDriver` | `BundledSQLiteDriver`, Application Support dir |
| Network (Ktor) | ✓ | OkHttp engine (+ mock interceptor) | Darwin engine |
| Screens, ViewModels, navigation, chart | ✓ | | |
| Deciding which warnings should be queued | ✓ (`AlertReconciler`) | | |
| Holding queued warnings | interface | WorkManager jobs | `UNUserNotificationCenter` requests |
| Background refresh | | WorkManager, hourly | `BGAppRefreshTask`, when iOS allows |
| Location, permission prompts, settings links | `expect`/interface | Play Services, runtime permission | Core Location, `UNUserNotificationCenter` |

The rule: anything that *decides* lives in `shared`; anything that *talks to the OS* is a thin
platform adapter behind an interface. Adapters are named `Android<Interface>` /
`Ios<Interface>`.

### 2.4 Dependency wiring

Shared classes carry **no DI annotations** — they have plain constructors, because the same
classes are wired by hand on iOS.

- **Android:** Hilt modules in `app/di/` construct the shared classes with `@Provides`
  (`RepositoryModule`, `NetworkModule`, …).
- **iOS:** `IosAppGraph` (in `shared/iosMain`) builds the same graph by hand. One instance per
  process, because it owns the database and DataStore allows one instance per file.
- **Screens:** `UiDependencies` is a small interface listing what ViewModels need. Hilt fills it
  on Android (`AndroidUiDependencies`), the graph fills it on iOS (`IosUiDependencies`). It is
  provided once at the root through `LocalUiDependencies`, and each ViewModel has a
  `create(dependencies)` factory. No Koin, no injection framework inside `ui`.

Long-lived work (the repository's fetches, the reconcile monitor) runs in an
application-lifetime `CoroutineScope` — `@ApplicationScope` on Android, the graph's
`SupervisorJob` scope on iOS — so closing a screen never cancels work others are waiting on.

---

## 3. Domain: detecting pressure events

### 3.1 Inputs

The app stores one row per hour of pressure, for history and forecast alike:

```kotlin
@Entity(tableName = "pressure_readings")
data class PressureReading(
    @PrimaryKey val dateTime: Instant,  // the hour this reading stands for
    val pressureMsl: Float,             // mean sea-level pressure, hPa: what detection uses
    val surfacePressure: Float,         // pressure at ground level, hPa: stored, not used yet
    val fetchedDateTime: Instant        // when it was downloaded: tells a stale forecast from a fresh one
)
```

**Detecting events doesn't depend on how readings are stored.** The detector works on its own,
smaller type, and the data layer converts to it:

```kotlin
data class PressureSample(
    val time: Instant,
    val pressureMsl: Float  // hPa
)

fun PressureReading.toPressureSample() = PressureSample(dateTime, pressureMsl)
```

So a change to the table, like a new column or a renamed field, never touches the detection
rules. Symptom streaks (`SymptomDay`) and warning deduplication (`DeliveredWarning`) work the
same way. Their converters sit next to the stored types in `data/model`.

### 3.2 `AlertDetector.detect` — the core algorithm

```kotlin
fun detect(samples: List<PressureSample>, thresholdHpa: Float): List<AlertWindow>
```

| Parameter | Meaning |
|---|---|
| `samples` | Hourly pressure, sorted by time. |
| `thresholdHpa` | The smallest 24-hour swing worth reporting: the user's sensitivity (6, 8 or 10 hPa). |

It returns every event it finds, earliest first:

```kotlin
data class AlertWindow(
    val start: Instant,               // when pressure turned: the peak of a drop, the trough of a rise
    val end: Instant,                 // when it turned again: the trough of a drop, the peak of a rise
    val delta: Float,                 // the largest swing within any 24 hours of the event, hPa
    val direction: PressureDirection  // DROP or RISE
)
```

`delta` is a 24-hour figure on purpose, since that is what the threshold was tested against. An
event can run for two days, and its total swing from `start` to `end` can be larger.

It works in three steps:

1. **Slide a 24-hour window** from every sample. Keep a window if its highest minus lowest
   pressure is at least the threshold. Its direction comes from **which extreme comes first**:
   peak before trough is a drop. Comparing the window's first and last readings instead is
   fragile on noisy data, and once produced duplicate events labelled in opposite directions.
2. **Merge overlapping windows of the same direction** into one event. A drop followed directly by
   a rise stays two events.
3. **Pin start and end to the real extremes** inside the merged span, so the times shown are
   when pressure actually peaked and bottomed out. `delta` stays the largest swing found in
   step 1.

Pinned events of the same direction never overlap, so no further merge is needed. Step 2 can
leave two overlapping drops apart when a rise falls between them, but pinning always pulls them
apart again. This is checked by search, not proved: about 77 million small series tried
exhaustively (every placement and value, ties and samples on window edges included) and 160k
random ones, with none overlapping. `AlertDetectorTest` keeps a regression case for it.

#### Worked example

A threshold of 8 hPa (`MEDIUM`). Readings are shown every 6 hours to keep the picture small;
the app's are hourly.

```
 1016 ┤          ●
 1015 ┤
 1014 ┤   ●
 1013 ┤                 ●                                         ●      ●
 1012 ┤
 1011 ┤                                                    ●
 1010 ┤
 1009 ┤                        ●
 1008 ┤                                             ●
 1007 ┤
 1006 ┤                               ●
 1005 ┤
 1004 ┤                                      ●
        └─┬──────┬──────┬──────┬──────┬──────┬──────┬──────┬──────┬──────┬──────
       Mon 00 Mon 06 Mon 12 Mon 18 Tue 00 Tue 06 Tue 12 Tue 18 Wed 00 Wed 06

                 ├─────── DROP 12 hPa ───────┤
                                             ├─── RISE 9 hPa ─────┤
```

How the three steps get there (`━` a drop window, `┄` a rise window):

```
       Mon 00 Mon 06 Mon 12 Mon 18 Tue 00 Tue 06 Tue 12 Tue 18 Wed 00 Wed 06
1 raw     ●━━━━━━━━━━━━━━━━━━━━━━━━━━━●  drop 10
                 ●━━━━━━━━━━━━━━━━━━━━━━━━━━━●  drop 12
                        ●━━━━━━━━━━━━━━━━━━━━━━━━━━━●  drop  9
                                      ●┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄●  rise  9
                                             ●┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄●  rise  9
2 merged  ●━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━●  drop 12
                                      ●┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄●  rise  9
3 pinned         ●━━━━━━━━━━━━━━━━━━━━━━━━━━━●  drop 12
                                             ●┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄┄●  rise  9
```

1. Five of the 24-hour windows swing by 8 hPa or more. The three starting Monday at 00:00,
   06:00 and 12:00 have their peak first, so they are drops. The two starting Tuesday at 00:00
   and 06:00 have their trough first, so they are rises. The windows starting Monday 18:00
   (7 hPa) and Tuesday 12:00 (5 hPa) fall short.
2. The three drops overlap, so they merge into Monday 00:00 → Tuesday 12:00, with the largest
   swing, 12 hPa. The two rises merge into Tuesday 00:00 → Wednesday 06:00. The drop and the rise
   overlap in time but stay apart, because their directions differ.
3. Each merged span is pinned to its extremes. The drop runs from the 1016 hPa peak on Monday
   06:00 to the 1004 hPa trough on Tuesday 06:00. The rise runs from that trough to the first
   1013 hPa reading, Wednesday 00:00.
The result is two events: a 12 hPa drop and a 9 hPa rise. At `LOW` (10 hPa) only the drop
would be reported.

#### Which days an event touches

```kotlin
fun daysTouched(alert: AlertWindow, zone: TimeZone): LocalDateRange
fun eventDays(alerts: List<AlertWindow>, zone: TimeZone): Set<LocalDate>
```

| Parameter | Meaning |
|---|---|
| `alert` / `alerts` | Events from `detect`. |
| `zone` | The location's time zone, which decides where each day starts and ends. |

`daysTouched` returns the calendar days an event spends any time in, first to last. `eventDays`
is the same for a list, merged into one set. An event that ends exactly at midnight spends no
time in the day that starts then, so that day doesn't count. In the example above, the drop
touches Monday and Tuesday, and the rise, ending Wednesday 00:00, touches only Tuesday.

The calendar and the day outlook both use these, so they agree on which days had an event.

### 3.3 Sensitivity

Three presets, not a free value — outside this range the app is either constant noise or never
fires.

| Preset | Threshold |
|---|---|
| `HIGH` | 6 hPa |
| `MEDIUM` (default) | 8 hPa |
| `LOW` | 10 hPa |

Sensitivity runs opposite to the threshold. The stored value is still a float (old installs had
a 3–15 slider); `AlertSensitivity.forThreshold` maps it to the nearest preset, and
`setAlertSensitivity` only accepts a preset, so no off-menu value can be written again.

### 3.4 `PressureAlertUseCase` — the single definition of "current events"

Today, Pressure and the warning reconcile all go through this, so a banner can never claim three
events while a notification announces a fourth.

| Constant | Value | What it sets |
|---|---|---|
| `DETECTION_HISTORY_HOURS` | 72 | How far back detection reads |
| `RELEVANCE_HOURS` | 24 | How long a finished event still counts |
| `FORECAST_DAYS` | 7 | How far ahead detection reads: Open-Meteo's forecast horizon |
| `READING_INTERVAL_HOURS` | 1 | How much time one reading stands for |

The examples below use the drop from [§3.2](#worked-example): it peaks on Monday at 06:00 and
bottoms out on Tuesday at 06:00.

#### Detection reads 72 hours back

Detection has to see an event's real start, which can be well in the past.

Say it is Tuesday 12:00 and pressure has been falling since the Monday 06:00 peak, 30 hours
ago. If detection read only the last 24 hours, from Monday 12:00, the peak would be out of
view. The highest reading it could see would be the first one, Monday 12:00, so the drop would
seem to start there. At the next refresh, Tuesday 13:00, it would seem to start at 13:00, and so
on: the start creeps forward an hour with every refresh.

That start is wrong on screen, and the warning's name is built from it, so the same drop looks
like a new event every hour. This once caused a notification every hour. Reading 72 hours back
keeps the Monday 06:00 peak in view, so the start stays put.

**Keep it longer than `RELEVANCE_HOURS`.** The extra history is only for finding true starts;
events are still filtered by relevance afterwards.

#### A finished event counts for 24 more hours

The screens look backwards as well as forwards, so an event doesn't vanish the moment it ends.

On Tuesday at 18:00 the drop ended 12 hours ago. It still counts, so:

- the Pressure chart still shades it in its history half;
- the Today outlook still marks Tuesday as a day to watch.

From Wednesday 06:00, 24 hours after it ended, it no longer counts.

**Counting is not warning.** Anything that warns the user, the Today banner and the
notifications, only takes events that haven't ended yet. A finished event is never announced.

#### Coverage includes the last reading's hour

A reading stands for the hour it starts, so a reading at 23:00 covers 23:00 to midnight.
`coverageEnd()` is therefore the last reading's time **plus one hour**. Without that hour, a
forecast whose last reading is at 23:00 on day 7 would look one hour short of covering day 7,
and the outlook could never call that day clear.

### 3.5 Day outlook

`DayOutlook.forecast` labels each of the next 7 days:

- **Elevated** — a qualifying event touches the day (any direction, any duration).
- **Clear** — the readings cover the day through its final midnight and nothing touches it.
- **Unknown** — coverage stops before the day ends.

`Unknown` is key: an incomplete forecast must never read as a "Clear" week.

A day is `Elevated` however little of it an event touches, and even if the forecast stops before
the day ends: the event is already known.

### 3.6 Symptom-free streak

`SymptomFreeStreak.from` counts days since the last logged `MILD`, `AURA` or `MIGRAINE`. A `CLEAR`
day does not break a streak, and neither does an unlogged day — logging is opt-in, so absence
isn't treated as a symptom. A streak is the run of days *strictly between* two events (events on
consecutive days leave a streak of 0). `longest` includes the run in progress, so a record being
set today shows immediately.

`Severity` is declared in worsening order (`CLEAR, MILD, AURA, MIGRAINE`); every list on screen
shows it in declaration order.

---

## 4. Warnings: from forecast to notification

A warning is a notification sent ahead of a pressure event. The app keeps the warnings it
plans to send in a queue on the device, and rebuilds that queue whenever its inputs change.
Rebuilding is called a **reconcile**.

```mermaid
flowchart LR
    subgraph watched["Watched by AlertReconcileMonitor"]
        fetched["A fetch stored new readings"]
        settings["Sensitivity or the<br/>notifications switch changed"]
    end

    subgraph direct["Call reconcile() themselves"]
        background["Background refresh<br/>(also runs on app open)"]
        debug["Debug: Clear history"]
    end

    fetched --> monitor["AlertReconcileMonitor"]
    settings --> monitor

    subgraph reconcile["AlertReconciler.reconcile()"]
        direction TB
        events["PressureAlertUseCase<br/>events in the forecast"]
        history["notified_alerts<br/>warnings already sent"]
        decide["AlertNotificationDecider.decide()<br/>pure"]
        events --> decide
        history --> decide
    end

    monitor --> reconcile
    background --> reconcile
    debug --> reconcile

    reconcile --> queue["AlertWarningQueue"]
    queue --> android["Android<br/>WorkManagerAlertQueue<br/>→ AlertNotificationWorker<br/>→ AlertNotifier"]
    queue --> ios["iOS<br/>LocalNotificationAlertQueue<br/>→ IosNotificationCenter"]
```

### 4.1 What triggers a reconcile

**A reconcile starts in one of two ways: the monitor sees a change, or a caller asks for one
directly.**

| Trigger | Reaches `reconcile()` through | Platforms |
|---|---|---|
| A fetch stored new readings | `AlertReconcileMonitor` | Both |
| Sensitivity or the notifications switch changed | `AlertReconcileMonitor` | Both |
| A background refresh finished | Direct call | Both |
| "Clear history" in debug settings | Direct call | Both |

#### The monitor

`AlertReconcileMonitor` starts once, at app launch. It reconciles when either of these happens:

- `refreshState` becomes `Updated`. Any fetch, started from anywhere, stored readings.
- The threshold or the notifications switch changes. The value at launch is ignored, since the
  queue was already built from it.

**Why watch instead of asking every caller to reconcile:** a fetch starts from many places. The
hourly job, opening the app and a location change inside the repository all fetch. If each had
to remember to reconcile, one would forget. One did: a user who moved from Berlin to Kathmandu
kept warnings for Berlin's weather.

The monitor runs in the app's scope, not the Settings screen's. Leaving Settings straight after
a change can't cut its reconcile short.

#### The background refresh

The background refresh calls `reconcile()` itself after every run, **even when its fetch failed
or was skipped**. Time has passed either way, and a warning for an event that has ended must be
cancelled. See [§7](#7-background-refresh).

| | Android | iOS |
|---|---|---|
| Who | `PressureFetchWorker` | `refreshAndReconcile` |
| When | Every hour, and once on app open | Each background task, and every return to the foreground |

When its fetch stores readings, the monitor reconciles as well, so that run reconciles twice.
This is on purpose. The background run must not report itself done before the queue matches
what it fetched. The second reconcile is cheap, and the two never run at the same time
([§4.2](#42-alertreconciler--make-the-queue-match)).

### 4.2 `AlertReconciler` — make the queue match

**`reconcile()` rebuilds the whole queue every time; it never just adds to it.** It works out
every warning that should be queued now, and makes the platform queue match.

This is why a sensitivity change works both ways. Raise the threshold and a queued warning is
cancelled. Lower it and a new one is scheduled.

Each run:

1. Reads the settings, the events in the forecast (`PressureAlertUseCase.currentAlerts`) and the
   warnings sent in the last 7 days (`notified_alerts`). Rows dated after now are skipped: on
   iOS they are warnings still queued, not sent ([§4.5](#45-ios-decide-at-schedule-time)).
2. Asks `AlertNotificationDecider.decide()` which warnings should be queued, for where the user
   is now.
3. Cancels queued warnings missing from that list, and schedules every warning in it.
4. Deletes history rows older than 30 days.
5. Reports the outcome on `results`: `Success(pending, cancelled)` or `Failed`. The debug
   settings show it.

Four details:

- **One run at a time.** A `Mutex` serialises runs. Two runs at once could interleave their
  reads and writes, and the one that read older settings could finish last.
- **Warnings are named by direction and start hour**: `alert_notification_<direction>_<hour>`
  (`AlertWarningName`). Scheduling under a name already queued replaces that warning, so a
  refetch never piles up duplicates. If an event's start moves to another hour, the old name is
  cancelled and the new one scheduled.
- **A failure never reaches the caller.** It is logged and reported as `Failed`; the next
  trigger tries again.

- **A move needs no step of its own.** Each sent warning records where the user was told, and
  the decider only counts it near there ([where a warning counts](#where-a-warning-counts)).
  Nothing is cleared, so nothing has to notice the move, in this process or any other.

### 4.3 `AlertNotificationDecider` — what should be queued

```kotlin
fun decide(
    alerts: List<AlertWindow>,               // events in the forecast now, from PressureAlertUseCase
    alreadyNotified: List<DeliveredWarning>, // warnings already sent in the last 7 days
    place: ReadingPlace?,                    // where the user is now; null when settings can't say
    notificationsEnabled: Boolean,           // the user's switch in Settings
    now: Instant
): List<PendingAlertNotification>

data class PendingAlertNotification(
    val alert: AlertWindow,  // the event to warn about
    val notifyAt: Instant,   // when the warning should land
    val phase: AlertPhase    // AHEAD or UNDERWAY: decides the wording
)
```

It is a pure function: it reads no storage, checks no clock and schedules nothing. Every rule
can be tested on its own.

It returns **every** warning that should be queued now, not just new ones. A queued warning
missing from the list has stopped qualifying, and the reconciler cancels it.

How it builds the list:

1. If the user switched notifications off, the list is empty.
2. Events that have already ended are left out.
3. Events a sent warning already covers are left out: the same event
   ([event identity](#event-identity)), told near where the user is now
   ([where a warning counts](#where-a-warning-counts)).
4. Each remaining event gets a time and a phase:
   - **`AHEAD`**, not started yet: the warning lands `LEAD_TIME` (12 hours) before the start. If
     that moment has passed, it lands now: late beats never.
   - **`UNDERWAY`**, already running: the warning lands now, worded as a heads-up. There is no
     "too little left" cut-off: it fires even if pressure has nearly bottomed out.
5. The list is sorted by when each warning lands.

Take the two events from [§3.2](#worked-example): a drop from Monday 06:00 to Tuesday 06:00, and
a rise from Tuesday 06:00 to Wednesday 00:00.

| `now` | Already sent | Result |
|---|---|---|
| Sunday 12:00 | Nothing | Drop `AHEAD` at Sunday 18:00; rise `AHEAD` at Monday 18:00 |
| Monday 20:00 | The drop | Rise `AHEAD` at Monday 20:00 (its 18:00 slot has passed) |
| Wednesday 01:00 | The drop and the rise | Empty: both have ended |

`NOTIFICATION_LOOKBACK` (7 days) is how far back sent warnings are read. It must outlast the
longest event, or a two-day drop would be announced again on day two.

#### Event identity

**Two event windows are the same event when they go the same way and overlap in time.** Sharing
even a single moment counts.

This matters because the forecast is refetched every hour, and each refetch can move an event a
little. Take the drop from [§3.2](#worked-example): its warning goes out on Sunday at 18:00, 12
hours ahead.

```
              Mon 06            Tue 06
sent          ├────── drop ──────┤
refetched        ├────── drop ─────────┤                overlaps, same way   → same event
rise                             ├──── rise ────┤       touches, other way   → another event
later                                     ├── drop ──┤  no overlap           → another event
```

- A refetch moves the drop to Monday 07:00 → Tuesday 09:00. It overlaps the warning already
  sent, so it is the same event and isn't announced again.
- The rise that follows starts at the very moment the drop ends. They touch, but they go
  opposite ways, so the rise is an event of its own.
- A later drop, Tuesday 20:00 → Wednesday 10:00, doesn't overlap the first one. It is a new
  event and gets its own warning.

The rule is one function, shared by every stage that compares event windows:

```kotlin
interface PressureSpan {           // implemented by AlertWindow, DeliveredWarning and the
    val start: Instant             // detector's raw 24-hour windows
    val end: Instant
    val direction: PressureDirection
}

fun PressureSpan.isSameEventAs(other: PressureSpan): Boolean
```

`AlertDetector` calls it to merge windows into one event (step 2 of
[§3.2](#32-alertdetectordetect--the-core-algorithm)). Matching an event to warnings already sent
goes through `DeliveredWarning.covers()`, which calls it and also checks where the user was told
([where a warning counts](#where-a-warning-counts)). The decider uses `covers()`, and the
Android worker uses it again at fire time, after `isSameEventAs` confirms the event is still in
the forecast.

Sharing one rule is deliberate. A stricter match, say by exact start time, would take an hour's
shift for a new event and announce it twice. A looser one could take two events for one, and
the second would never be announced.

`DeliveredWarning` keeps no delta and no threshold, so changing sensitivity can't make an
already-announced event look new.

#### Where a warning counts

**A sent warning covers its event only within 150 km (`SAME_WEATHER_METERS`) of where the user
was told.**

Event identity is direction and time alone, so it can't tell places apart. Pressure changes come
with weather systems hundreds of kilometres across. Within that distance an overlapping event is
the same weather, and the user already knows about it. Further away it is other weather, and
needs its own warning.

```kotlin
data class DeliveredWarning(
    override val start: Instant,
    override val end: Instant,
    override val direction: PressureDirection,
    val place: ReadingPlace?   // where the user was told; null for rows from before places were kept
) : PressureSpan

/** The same event, told within SAME_WEATHER_METERS of [place]. */
fun DeliveredWarning.covers(event: PressureSpan, place: ReadingPlace?): Boolean
```

The user lives in Berlin (52.52, 13.41). The drop from [§3.2](#worked-example) was announced
there on Sunday at 18:00. On Monday at 08:30 the GPS location follows them somewhere else, and the
reconciler runs:

```
Berlin ●──── 15 km ──── office          covered: same weather, not announced again
       ●──────────── 255 km ──────────── Hamburg                       announced
       ●────────────────────────── 670 km ──────────────────────── Zurich   announced
                         ◄─── 150 km ───►
```

| Now at | Distance from where told | Covered? |
|---|---|---|
| The office, 52.52, 13.63 | 15 km | Yes: the 10 km move rule makes it a move, but it's the same weather |
| Hamburg | 255 km | No: announced, underway, at once |
| Zurich | 670 km | No |
| Back in Berlin on Monday evening, after Zurich | under 1 km | Yes: Berlin's row is still there |

Nothing is ever deleted for a move, so a trip and back finds the home warnings where it left
them. The same event told at two places is two rows: the place is part of the key
([§5.3](#notified-alerts)).

**When a place is unknown, the event alone is matched**, as it was before warnings carried a
place. That is a warning row from before `MIGRATION_3_4`, or settings that can't be read. A
repeated warning is the failure a user notices, so the unknown side never re-announces.

**The 150 km is separate from the 10 km move rule** ([§5.5](#a-move-is-10-km-or-more)). That
one asks whether the forecast is still right, which terrain changes within a few kilometres.
This one asks whether an event is the same weather. One distance can't answer both: at 10 km a
daily commute re-announced every warning.

### 4.4 Android: check at fire time

Each queued warning is a delayed `AlertNotificationWorker`, named as in
[§4.2](#42-alertreconciler--make-the-queue-match). `ExistingWorkPolicy.REPLACE` means a moved
event moves its warning.

**When the worker wakes, it checks again before posting:**

1. Are notifications still enabled?
2. Is the event still in the forecast (by overlap)? Up to an hour can pass between reconciles.
3. Was it already sent (by overlap, not just by direction, and nearby)? A drop announced this
   morning must not silence a new one this evening, nor one 670 km away.
4. What is the phase now? Work can run hours late, and an event that was ahead may have started.

Only a **successful post** writes a `notified_alerts` row, dated now, at the saved location. If posting fails because
the permission was revoked, the worker returns `retry`, not "sent".

`AlertNotifier` posts on one channel. Each notification's id comes from the event's start minute
and its direction's **wire name**, since an enum's `hashCode` differs between processes. Tapping
it opens the Pressure tab. The event itself isn't passed along: the screen detects events again
rather than trusting a stale copy.

### 4.5 iOS: decide at schedule time

**iOS can't run the app's code when a notification is due, so there is no check at fire time.**
`LocalNotificationAlertQueue` settles everything when it schedules:

- The title and body are written at schedule time, with the same shared `format` functions
  Android uses.
- Each scheduled warning gets a `notified_alerts` row **dated at its fire time**, in the future,
  at the saved location as of scheduling.
  The reconciler skips rows dated after now; counting one would cancel the very warning it
  stands for. Once the fire time passes, the same row reads as "sent".
- Cancelling a warning deletes its future-dated row (`deleteQueuedAhead`), whatever its place.
  Rows already due are history and stay.
- If posting isn't allowed, nothing is scheduled and no row is written. The next reconcile
  offers the warning again once the user allows notifications.
- Fire times use a UTC calendar trigger: one exact moment, whatever the device's zone. A warning
  due now uses a 1-second interval trigger instead, since a calendar date in the past never
  fires.

The cost: if the forecast changes and no reconcile runs before the fire time, a stale warning
can still show. That happens when iOS grants no background refresh and the app isn't opened.
Every return to the foreground reconciles, which keeps that gap small.

### 4.6 Notification permission: intent vs capability

**The user's switch and the OS permission are two separate things, and are never merged.**

- **Intent**: `notificationsEnabled` in preferences. Only the user's switch writes it.
- **Capability**: what the OS will deliver, read through `NotificationPermissions` on every
  resume. The user can revoke it while the app is in the background.

Syncing the switch to the permission was tried and rejected. Deny once, and the preference is
written `false`. Grant later in system settings, and warnings still never arrive, while the
switch looks deliberately off.

Settings shows the switch as `intent && granted`. When the permission is missing, a row offers
"Allow" or "Open settings", whichever can work.

`NotificationPermissionState` has three values: `GRANTED`, `REQUESTABLE` and `BLOCKED`.

- **Android shows the permission dialog once.** Later requests are silently rejected, so
  `notificationPermissionRequested` separates "never asked" from "refused".
- **"Owed the dialog" is checked before "notifications off".** A fresh Android 13 install reports
  notifications off only because the permission hasn't been asked for yet.
- **iOS needs no flag.** It remembers on its own whether it asked.

Onboarding asks for the permission at the end. Warnings are on by default, and nothing else
would trigger the prompt.

---

## 5. Data layer

The data layer fetches pressure from Open-Meteo, stores it in a local database, and keeps the
user's settings. Screens read pressure from the database, never straight from the network.

### 5.1 Open-Meteo contract

All calls go through one Ktor client, `openMeteoHttpClient`.

| Endpoint | Used for | Key parameters |
|---|---|---|
| `api.open-meteo.com/v1/forecast` | Every refresh | `past_days=30`, `forecast_days=7` |
| `archive-api.open-meteo.com/v1/archive` | History older than 30 days | `start_date`, `end_date` |
| `geocoding-api.open-meteo.com/v1/search` | City search in onboarding | `name`, `count`, `language=en` |

The pressure calls ask for `hourly=pressure_msl,surface_pressure`. All calls share these
settings:

- **Times arrive as instants** (`timeformat=unixtime`). Local clock times repeat an hour when
  clocks go back, and would need a zone to read.
- **The zone is sent with each request** (`timezone=<zone id>`), or `auto` while it is unknown
  ([§6](#6-time-and-time-zones)).
- **An HTTP error throws** (`expectSuccess = true`). Without it, an error page would be decoded
  as an empty body.
- **A call gives up after 20 s** (10 s to connect). Both platforms use the same limit, and it fits
  inside iOS's ~30 s background budget. Without a limit, a stalled call would hold up every
  later refresh, since refreshes join the one running.
- **Bodies are decoded leniently.** Any `Content-Type` is accepted (the dev mock sends none),
  unknown fields are ignored, and hours with a null pressure are dropped.

### 5.2 `PressureRepository`

**`PressureRepository` owns the stored pressure series: it fetches it, writes it, and keeps one
per place.** Most of its rules exist so that a screen watching the table never sees a
half-written or mixed-up series.

```kotlin
class PressureRepository {
    val refreshState: StateFlow<RefreshState>                  // how the last fetch ended
    suspend fun refresh(): RefreshState                        // fetch now, or join the one running
    fun getReadingsInRange(from: Instant, to: Instant): Flow<List<PressureReading>> // the saved place's
    suspend fun isForecastStale(): Boolean                     // is the stored forecast over 1 h old?
}
```

The examples below follow one user. They live in Berlin and refresh on **Tuesday 1 December
2026 at 12:00**.

#### Readings belong to a place

**Every stored reading carries the place it was fetched for, and every read and write names
one.** A place is the saved location's exact latitude and longitude. A location change deletes
nothing: it only changes which place is read.

Why: the app no longer has to notice a move for the data to stay right. A move saved while
nothing was watching, such as by a background wake in a fresh process, is fetched by the next
refresh, which always reads the saved location. Before, such a move merged the new place's
forecast into the old place's history (issue #17).

| Change | Same place? | What happens |
|---|---|---|
| Berlin → Kathmandu | No | Kathmandu's series is fetched beside Berlin's |
| Kathmandu → back to Berlin, chosen city | Yes, Berlin's again | Berlin's rows are read again, and the gap filled |
| Kathmandu → back to Berlin, from GPS | No | A new place: the fix is almost never the exact one saved before |
| Berlin renamed "Berlin, Germany" | Yes | Nothing |
| A GPS fix's zone is resolved | Yes | Nothing: the rows were fetched for that zone already |

After a move, screens switch to the new place's rows at once. They are empty until its first
fetch lands, which a screen shows as loading. That's correct: there is no forecast for the new
place yet, and showing the old place's would be wrong.

**Places left behind are deleted after 90 days.** A place is fetched hourly while it's current,
so its newest fetch is when the user left it. After each stored fetch, every other place whose
newest fetch is older than 90 days is deleted. Within that, a trip and back to a chosen city
reuses its series. From GPS the way back is a new place, and the old one is pruned in time.

**Rows stored before readings carried a place are claimed on first start.** `MIGRATION_3_4`
marks them as place (0, 0), `ReadingPlace.Unassigned`, since a migration can't read the
settings. On first start the repository hands them to the saved location. That's safe because a
location change used to delete every row: they all belong to it. Reads and fetches wait for the
claim.

A claim can be skipped, when settings can't be read at start. The saved place may then get its
own rows for the same hours before the next start. For those hours the place keeps its own,
newer row (`UPDATE OR IGNORE`). The old row stays at (0, 0), a place the user has "left", so the
90-day pruning removes it.

#### What one fetch does

```mermaid
flowchart TD
    start["refresh()"] --> read{"Settings readable?"}
    read -- "no" --> unread["Failed<br/>(a fetch already running is joined)"]
    read -- "yes" --> loc{"Location set?"}
    loc -- "no" --> noLoc["NoLocation"]
    loc -- "yes" --> gap{"Zone known?<br/>(KeepHistory)"}
    gap -- "yes" --> fill["Fill any gap from the archive<br/>(a failure is only logged)"]
    gap -- "no (ReplacePlace)" --> forecast
    fill --> forecast["Fetch 30 days back + 7 ahead"]
    forecast -- "call fails" --> failed["Failed"]
    forecast --> empty{"Any readings?"}
    empty -- "no" --> noReadings["NoReadings<br/>(nothing written)"]
    empty -- "yes" --> write["Write in one transaction,<br/>as the mode says"]
    write --> zone["Zone was unknown?<br/>Store the one Open-Meteo resolved"]
    zone --> updated["Updated"]
    updated --> prune["Delete places left over 90 days ago<br/>(a failure is only logged)"]
```

The result is published on `refreshState`, which lets a screen with an empty table say why:

| State | Meaning |
|---|---|
| `InFlight` | A fetch is running, or none has finished yet. |
| `Updated` | Fetched and stored. |
| `NoReadings` | The call worked but carried no readings. Nothing was written. |
| `NoLocation` | No location is set. |
| `Failed` | The call failed. Stored data is untouched. |

**Unreadable settings are a failure, not a move.** When the store can't be read, the
repository gets defaults that stand in for it, with no location. `refresh()` reports `Failed`
for them, not `NoLocation`, and joins a fetch already running instead of cancelling it.

An empty table right after `Updated` usually means the rows haven't reached the screen yet:
Room delivers a write to observers a moment later.

#### One fetch at a time

**`refresh()` joins a fetch already running instead of starting a second one.** Two fetches
write in the order they finish, so the one landing last might not be the newest.

```
Tue 12:00:00  hourly job calls refresh()      → starts fetch A
Tue 12:00:02  Pressure screen calls refresh() → joins fetch A
Tue 12:00:03  fetch A stores readings         → both callers get Updated
```

The fetch runs in the repository's scope, not the caller's. Closing the screen at 12:00:02.5
cancels only the screen's wait; the hourly job still gets its result.

#### Two ways to write a fetch

Both modes write only the fetched place's rows.

| Mode | Used for | What it writes |
|---|---|---|
| `KeepHistory` | Every refresh once the zone is known | Keeps older history, rewrites what was fetched |
| `ReplacePlace` | While the place's zone is unknown | Deletes the place's rows, then writes the fetch |

**`KeepHistory`** splits the fetch at the moment of the refresh. Hours before it are history and
overwrite stored rows for the same hour. Hours from it on are the forecast: all stored forecast
rows are deleted and the new ones written.

```
               Sun 1 Nov                 Tue 1 Dec 12:00
                   │                            │
fetched            ├───────── history ──────────┼──── forecast, 7 days ────┤
stored before  ────┼────────────────────────────┼──── older forecast ──┤
stored after   kept│  same hours overwritten    │  old forecast deleted,
                   │                            │  new one written
```

**`ReplacePlace`** is needed because overwriting by hour fails when the hour grid moves. A GPS
fix in Kathmandu, saved by an older version, was fetched under a `"UTC"` request: its rows fall
on whole UTC hours. Kathmandu is 5:45 ahead of UTC, so once its zone is known, its hours fall at
a quarter past each UTC hour, and no new row shares a timestamp with an old one:

```
UTC          10:00   10:15   11:00   11:15
under "UTC"    ●               ●            old rows
Kathmandu              ○               ○    new rows: nothing to overwrite
```

Old and new rows would interleave forever, so while the zone is unknown, the place's rows are
replaced instead. Different places never share rows, so this never touches another place.

**Both modes write in one transaction.** Screens watch the table live. A series deleted but not
yet rewritten would look to them like one that never arrived.

#### Reacting to a location change

**The repository watches the saved location, and fetches as soon as its place changes.** This
is only a head start. Correctness doesn't depend on it: any refresh fetches for the saved place.

- It watches latitude and longitude only. A new name or a resolved zone doesn't refetch.
- Its starting value is skipped: the usual refreshes fetch for it.
- Onboarding's first location goes through the same path.
- **A move cancels the running fetch for the old place and waits for it to stop** before
  starting. Its writes would be harmless, since they land under Berlin, but its outcome must not
  be published over Kathmandu's.

```
Tue 12:00:00  hourly job starts fetch A for Berlin
Tue 12:00:01  user picks Kathmandu      → cancel A, wait until it has stopped
Tue 12:00:01  fetch B starts for Kathmandu
Tue 12:00:03  fetch B stores readings   → refreshState = Updated
```

The hourly job, which was waiting on A, gets `InFlight`: its fetch was replaced, not failed.

A location saved without a zone (a GPS fix) is fetched with `timezone=auto`, and the zone
Open-Meteo resolves is then stored. See [§6](#6-time-and-time-zones).

#### Filling gaps from the archive

The forecast call returns 30 days of history. **When the newest stored history is older than
that, the gap is filled from the archive first.**

| Situation on Tue 1 Dec 12:00 | Archive request |
|---|---|
| Newest history: Sat 17 Oct (the app was unused for 45 days) | 17 Oct → 1 Nov |
| No history (first fetch for this place) | 2 Oct → 1 Nov (60 days back) |
| Newest history: Tue 1 Dec 11:00 | None |

The gap fill is skipped while the zone is unknown: `ReplacePlace` deletes the place's rows
anyway. A failed gap fill is only logged. It thins the chart; it isn't a failed refresh.

**A place from GPS starts with 30 days of history, not 60.** A fix arrives without a zone, so
its first fetch is `ReplacePlace` and skips the archive. That fetch stores the 30 days the
forecast call returns, so the next one finds no gap. The history then grows by an hour each
hour.

#### Empty responses are never written

**A fetch with no readings writes nothing and returns `NoReadings`.** Both modes delete before
they write. Writing an empty result would wipe the forecast, or the place's whole series.

#### Is the forecast stale?

`isForecastStale()` is true when no forecast is stored, or the stored forecast was fetched over
an hour ago. Open-Meteo publishes hourly, so fetching more often gains nothing.

| Pressure screen opened | Last fetch | Fetches? |
|---|---|---|
| Tue 12:40 | Tue 12:00 | No |
| Tue 13:05 | Tue 12:00 | Yes |

The Pressure screen and the iOS foreground refresh both check it before fetching.

### 5.3 Database

Room KMP, file `migraine_watch.db`, version 4.

**No build ever falls back to wiping the database.** A missing migration should crash in
development, not delete a user's symptom log. Schemas are exported to `shared/schemas/` and
committed, and every version bump needs a migration and a test.

| Table | Key | Holds |
|---|---|---|
| `pressure_readings` | `(latitude, longitude, dateTime)` | One hour's pressure at one place, and when it was fetched |
| `symptom_entries` | `date` (ISO string) | One entry per day ([below](#symptom-entries)) |
| `notified_alerts` | `(latitude, longitude, startDateTime, direction)` | Warnings sent or queued, and where the user was told ([below](#notified-alerts)) |

Instants are stored as epoch milliseconds.

`MIGRATION_3_4` added the place to `pressure_readings` and `notified_alerts`. SQLite can't
change a primary key in place, so both tables are rebuilt, and existing rows are kept as place
(0, 0). Readings are claimed for the saved location on first start
([§5.2](#readings-belong-to-a-place)). Warnings stay unassigned and count anywhere until they
age out ([§4.3](#where-a-warning-counts)).

The entity is `PressureReadingRow`. Everything outside the data layer sees `PressureReading`,
the same row without its place: queries return it directly.

#### Symptom entries

Each row holds severity, triggers, a duration bucket, relief %, medication, notes, and when it
was created and updated. Triggers are stored comma-joined, in the order the picker shows them.

#### Notified alerts

- **Each row keeps the event's whole window**, start and end, since warnings are matched by
  overlap ([§4.3](#event-identity)).
- `notifiedDateTime` is when the user was told. On iOS it can be in the future: the warning is
  queued, not yet shown ([§4.5](#45-ios-decide-at-schedule-time)).
- `thresholdHpa` is kept for debugging only. Matching never reads it.
- **Each row keeps where the user was told**: the saved location's coordinates, or (0, 0) when
  the settings couldn't say. The place is part of the key, so the same event told in Berlin
  and in Zurich is two rows, and the second doesn't overwrite the first
  ([§4.3](#where-a-warning-counts)).

**History is read by `notifiedDateTime`, never by the event's start.** An underway event is
recorded with a start that is already hours old. Filtering on the start made such a record
expire almost at once, and it suppressed nothing.

`MIGRATION_2_3` added `endDateTime`. Old rows got an end equal to their start; the column's
default (1970) would have made every past warning fire once more.

#### Directions are stored by wire name

**A direction is always stored as `"drop"` or `"rise"`, never as the enum's name or position.**
This holds in the database, in work names and in notification ids. Stored data outlives app
versions, and renaming an enum constant must not change it.

An unreadable direction becomes `null` and matches nothing. Announcing an event again is safer
than silencing the wrong one.

**Severity follows the same rule**, with wire names that match the spellings stored before:
`"CLEAR"`, `"MILD"`, `"AURA"`, `"MIGRAINE"`. An unreadable severity fails loudly, naming the
value: there is no honest stand-in for a user's own log entry.

### 5.4 Preferences

Settings live in DataStore Preferences, in `user_prefs.preferences_pb` on both platforms. The app
reads them as one `AppSettings` value:

```kotlin
data class AppSettings(
    val alertThresholdHpa: Float,                  // 6, 8 or 10 hPa; default 8 (MEDIUM)
    val notificationsEnabled: Boolean,             // the user's switch; default true
    val notificationPermissionRequested: Boolean,  // the Android dialog was shown; default false
    val onboardingComplete: Boolean,               // default false
    val location: LocationData,
    val backgroundLocationAsked: Boolean,          // the background location question was put; default false
    val origin: SettingsOrigin                     // STORED, or FALLBACK while the store can't be read
)

data class LocationData(
    val source: String,    // LocationSource.GPS ("gps") or LocationSource.MANUAL ("manual")
    val lat: Double,       // 0.0 when no location is set
    val lon: Double,       // 0.0 when no location is set
    val name: String,      // shown to the user only; never coordinates
    val timezone: String,  // zone id, or "" while unknown
    val since: Instant?    // when the app arrived at this place; null on older installs
)
```

A user who finished onboarding in Berlin has, for example:

```kotlin
AppSettings(
    alertThresholdHpa = 8f,
    notificationsEnabled = true,
    notificationPermissionRequested = true,
    onboardingComplete = true,
    location = LocationData("manual", 52.52, 13.40, "Berlin", "Europe/Berlin")
)
```

`notificationsEnabled` is the user's intent only, never the OS permission
([§4.6](#46-notification-permission-intent-vs-capability)).

#### Reading never stops

**The `settings` flow never ends, even when a read fails.**

`settings` is a Kotlin `Flow<AppSettings>`: a stream of values rather than a single one. Code
that reads it *collects* it. The collector gets the current settings at once, then each new
value whenever the settings change:

```kotlin
userPreferences.settings.collect { settings ->
    // Runs once at start, then again after every change
}
```

The location watch in [§5.2](#52-pressurerepository) works this way. When the user picks
Kathmandu, DataStore writes the file, `settings` emits the new value, and the watch refetches.

A flow can also *end*. If reading the file throws and nothing catches it, the flow ends with
that error, and every collector stops. Nothing tells the user. The location watch and the
reconcile monitor ([§4.1](#41-what-triggers-a-reconcile)) would ignore every change until the
app restarted.

So `settings` catches read failures and keeps going. When a read fails with an `IOException`:

```
Tue 12:00:00  read fails     → emit defaults once, marked FALLBACK (no location, 8 hPa, …)
Tue 12:00:10  read fails     → emit nothing, try again in 10 s
Tue 12:00:20  read succeeds  → emit the stored settings
```

This uses `retryWhen`, which starts reading again after a failure. `catch` would not do: it can
emit the defaults, but the flow still ends straight after.

Any other exception is a bug, and is left to surface.

#### "No location" is (0, 0)

**A latitude and longitude of 0, 0 means no location is set.** The repository skips fetching
for it.

The defaults hold (0, 0) too, so a failed read also emits it. That must not look like a move,
or the screens would switch to an empty place, and the real location coming back would fetch
again. So the fallback carries `origin = FALLBACK`, and both the location watch and the
readings the screens see skip it:

| Location watch sees | Treated as |
|---|---|
| Berlin (at startup) | Where the data already is: nothing to do |
| (0, 0), `FALLBACK` | Skipped |
| Berlin, `STORED` | Same as before: nothing to do |
| Kathmandu, `STORED` | A move: fetch for Kathmandu |

#### Zones not known yet

`timezone` is `""` until the zone is known: a GPS fix comes without one. Older installs stored
`"UTC"` for this, which is read as unknown too. Until the zone is known, the app counts days in
the device's zone. See [§6](#6-time-and-time-zones).

### 5.5 Following the device

**"Use my location" follows the user: the system wakes the app after a move of 10 km or more,
even when it isn't running.** On Android the request is low power with a one-hour interval, so a
wake can come up to an hour after the move. iOS wakes sooner, on smaller moves, and the app
applies the 10 km rule itself ([below](#a-move-is-10-km-or-more)). A user who relies on warnings may not open the app for weeks, so
checking only on open would leave them with the last city's warnings.

A city picked by name (`LocationSource.MANUAL`) stays put. Only a GPS location is followed.

Running example: set up in Berlin on Saturday 09:10, landed in Zurich on Tuesday 11:38.

#### How closely the app can follow

**What the user wants is the saved source. What the app can do is read from the system every
time, never stored.** This is the same rule as the notification switch
([§4.6](#46-notification-permission-intent-vs-capability)): the permission can change at any
moment, from outside the app.

```kotlin
enum class LocationTracking {
    Following,   // background location: the system wakes the app on moves
    WhileOpen,   // location only while the app is open
    Off,         // no location permission, or location off on the device
}
```

| Tracking | How the location updates | Status line |
|---|---|---|
| `Following` | The system wakes the app on moves | From your location |
| `WhileOpen` | Each time the app opens | Updates only when you open the app |
| `Off` | Never; the last location stays | Location is off |
| (chosen city) | Never; the user picked it | Chosen city |

`WhileOpen` and `Off` draw their line as a warning. Tapping it explains the problem and asks
again, or opens the app's page in Settings once the system won't ask any more. On Android, when
location is off for the whole phone, it opens the system's Location settings instead.

**The status line always shows in Settings, and on Today and Pressure only when it is red.**
A line that only says all is well, on every screen, repeats Settings; a problem is worth
showing wherever the user looks. Each screen picks this with `LocationStatusDisplay`:

```kotlin
enum class LocationStatusDisplay {
    Always,        // Settings: every state, red when there is a problem, and the time
    ProblemsOnly,  // Today and Pressure: only WhileOpen and Off, for a GPS location
}
```

Settings adds the time of the last location change on a second line, from
`formatLastLocationChange`. A line of its own means a narrow screen never breaks it mid-phrase.

| Location | Settings | Today and Pressure |
|---|---|---|
| GPS, `Following` | From your location<br>Last location change Sat 5 Dec, 09:10 | nothing |
| GPS, `WhileOpen` | Updates only when you open the app (red)<br>Last location change … | Updates only when you open the app (red) |
| GPS, `Off` | Location is off (red)<br>Last location change … | Location is off (red) |
| Chosen city | Chosen city | nothing |

The time is when the app arrived at this place (`LocationData.since`), not when it last
looked. A fix that hasn't moved writes nothing. Installs that saved the location before the
time was recorded show no second line.

#### `LocationUpkeep` — one run per open and per background run

```kotlin
class LocationUpkeep(
    preferences: UserPreferences,
    deviceLocation: DeviceLocation,      // tracking() and one fix; never prompts
    follower: LocationFollower,          // start() / stop() the system's move subscription
    refresher: LocationRefresher,        // turns a fix into a saved move
) {
    val tracking: StateFlow<LocationTracking>   // as of the latest run; the header reads it
    suspend fun run(trigger: LocationUpkeepTrigger): LocationCheck?
    fun refreshTracking()                       // re-reads tracking only; screens call it on resume
}
```

A system prompt pauses the screen, so screens showing the tracking call `refreshTracking()` on
resume. Without it, granting location in onboarding would leave the status line on "Location is
off", the value read at launch, until the next open.

Each run:

1. Reads `tracking()` and publishes it on `tracking`.
2. Stops here on fallback settings: they say nothing about what the user wants.
3. A chosen city: stops the subscription, and stops.
4. Starts the subscription when `Following`, stops it otherwise. Starting again replaces the
   earlier request, so every run can make it; this is what restores it after a reboot.
5. On an `AppOpened` only, and unless `Off`: reads one fix and passes it to the refresher.

| Trigger | Android | iOS |
|---|---|---|
| `AppOpened` | `MainActivity.onStart` | `IosAppGraph.appOpened()`, on every foreground |
| `AppOpened` | When a location request returns: the background question, or the header's fix | The same |
| `BackgroundRun` | `PressureFetchWorker`, before its fetch | `IosAppGraph.backgroundRun()`, and once at launch |

A move between runs comes from the system:

| Platform | API | Wakes |
|---|---|---|
| Android | `requestLocationUpdates(request, pendingIntent)`, low power, at least 10 km | `LocationUpdateReceiver`, which hands the fix to `LocationUpdateWorker` |
| iOS | `startMonitoringSignificantLocationChanges()` | The graph's follower, relaunching the app if needed |

```
Tue 11:38  The phone reaches Zurich; the system wakes the app
  │
  ├─ LocationRefresher.onFix(47.37, 8.54)
  │    chosen city?             → NotGps, nothing saved
  │    under 10 km from Berlin? → Unchanged, nothing saved
  │    otherwise                → name it, save it with since = Tue 11:38 → Moved
  │
  └─ Moved: fetch for Zurich, then reconcile
       PressureRepository reads Zurich's own rows (§5.2)
       Berlin's sent warnings don't count 670 km away (§4.3)
```

#### A move is 10 km or more

**A fix counts as a move only when it is at least 10 km (`MIN_MOVE_METERS`) from the saved
location.** GPS noise and a trip across town don't change a pressure forecast, and each move
starts a new place's series.

| From (saved) | To (fix) | Distance | Result |
|---|---|---|---|
| Berlin 52.52, 13.40 | 52.53, 13.41 (noise) | 1.3 km | `Unchanged` |
| Berlin 52.52, 13.40 | Steglitz 52.48, 13.33 | 6.5 km | `Unchanged` |
| Berlin 52.52, 13.40 | Zurich 47.37, 8.54 | 670 km | `Moved` |

iOS wakes on moves of roughly 500 m, so the rule is applied by the refresher, not the system.

A move is saved with `saveDeviceMove`, which writes only while the stored source is still GPS.
A user who picks a city while the new place is being named keeps their city.

#### Names, never coordinates

**The place is named by the platform geocoder: city and country, "Zurich, Switzerland".**
Open-Meteo can find a place by name but can't name coordinates. The name is looked up once per
move. When the lookup fails, the place is saved as "Current location" (`CURRENT_LOCATION_NAME`);
the next move tries again. Coordinates mean nothing to a user and are never shown.

The name shows wherever someone could act on the wrong place, the same way for every location:
the headers, Settings, and every warning, before its timing:

```
Pressure drop (9.0 hPa in 24h)
Zurich, Switzerland · Starts Monday 21:00
```

#### Showing a problem

**When the app can't follow the user, it says so in the app, never by notification.** A user
who turns location off on purpose would read a notification as nagging. Settings shows it the
way it shows blocked notifications: a red card under the location, with the fix.

| Tracking | Status line in Settings | Settings card | Button |
|---|---|---|---|
| `Following` | "From your location" | none | — |
| `WhileOpen` | "Updates only when you open the app", red | "Your location only updates when you open the app…" | Allow |
| `Off` | "Location is off", red | "Location is off, so warnings stay for Berlin…" | Turn on |
| Chosen city | "Chosen city" | none | — |

The red line and the button do the same thing: the explanation Google Play requires, then the
request, or the app's page in Settings once the system won't ask any more (on Android, the
Location settings when location is off for the whole phone). Back in the app, the upkeep runs
again and follows if it now may.

#### Asking for background location

**"Use my location" asks for background location once, as part of the same choice.** The app
root shows the question when a GPS location is saved, tracking isn't `Following`, and
`backgroundLocationAsked` is false. That covers a new user right after onboarding and an
existing GPS user on their next open. Either answer sets the flag; later problems show in
the red status line and in Settings instead (above).

The question closes as soon as it's answered, but the system's request is still open. So the
request is held by the app root, which stays on screen, not by the question. On Android the
answer only arrives while the request is held; on iOS the prompt needs its `CLLocationManager`.

On Android 11 and later, Google Play requires this explanation before the request. Both
versions of it, "Location is off" too, say the location is checked in the background, even when
the app is closed, and where it is sent: Open-Meteo for the forecast, the phone's geocoder for
the name. They name the option to pick, read from `getBackgroundPermissionOptionLabel()`. The
request then opens the app's location page in Settings. Play also wants the privacy policy
reachable in the app: Settings links to it. On iOS the app asks for "While Using" if nobody has answered yet, then for "Always".

---

## 6. Time and time zones

**Every date and time is counted in the location's zone, not the device's.** That covers day
boundaries, the chart's snapping, the outlook's "today", calendar months and notification
text. The weather belongs to the place, and the user is most likely there.

Take a drop that ends on Tuesday 1 December 2026 at 20:00 UTC, for a user whose location is
Kathmandu (UTC+5:45) but whose phone is still set to Berlin (UTC+1):

| Counted in | Local time | Calendar marks |
|---|---|---|
| Kathmandu, the location's zone (what the app does) | Wednesday 01:45 | Wednesday |
| Berlin, the device's zone | Tuesday 21:00 | Tuesday |

**Zones are always passed in, never defaulted.** UI state carries the zone into composables,
and formatters and `ChartWindow.around` take it as a parameter. Nothing quietly falls back to the
device zone.

### 6.1 Where the zone comes from

A searched-for city arrives from the geocoder with its zone. A GPS fix arrives without one, so
the app looks the zone up on its first fetch:

```
Tue 12:00:00  GPS fix saved: 27.71, 85.32, timezone ""      → days counted in the device zone
Tue 12:00:00  forecast requested with timezone=auto
Tue 12:00:02  forecast stored, replacing the place's rows    (ReplacePlace)
Tue 12:00:02  response names "Asia/Kathmandu"               → adoptTimezone stores it
                                                            → days counted in Kathmandu time
```

- **An unknown zone is stored as `""`** (`UNKNOWN_TIMEZONE`). Older installs stored `"UTC"` for
  this, which is read as unknown too.
- **`adoptTimezone` only writes if the location is still the same.** A lookup that finishes
  after the user picked somewhere else must not relabel the new place.
- **The fetch with an unknown zone replaces the place's rows.** Rows fetched before the zone
  was known, such as under the legacy `"UTC"` request, can sit on another hour grid where the
  offset isn't whole hours ([§5.2](#two-ways-to-write-a-fetch)). The `"auto"` request already
  returns the resolved zone's grid, so storing the zone needs no second fetch.
- **Until the zone is known, the app counts in the device's zone.** An unknown zone almost
  always means a GPS fix, so the user is there.

### 6.2 Clock ticks

**Screens don't read the clock once; they follow `clockTicks()`.** It emits the time now, then
again at every quarter hour (:00, :15, :30, :45 UTC).

Every UTC offset in use is a whole number of quarter hours. So a tick lands on every local hour
and every local midnight, wherever the location is. Those are the moments a screen's picture
can change: readings are hourly, and days turn at midnight.

| Location | Local midnight | In UTC | Tick at that moment? |
|---|---|---|---|
| Berlin (UTC+1) | Wed 00:00 | Tue 23:00 | Yes |
| Kathmandu (UTC+5:45) | Wed 00:00 | Tue 18:15 | Yes |

A screen left open, or suspended for days as iOS keeps apps, moves its window and "today" with
the clock instead of keeping the ones it opened with.

### 6.3 Formatting

**User-visible dates, times and numbers don't follow the device locale.** Nearly all
formatting lives in `shared/format`. Text is English, day and month names are spelled out by
hand, and decimals use a `.`:

```
Saturday, 1 August 2026, 14:00
```

The exceptions are a few hPa strings the Pressure and Settings screens build inline, including
`PressureScreen`'s private `formatThreshold`.

---

## 7. Background refresh

**The app refreshes the forecast in the background about once an hour, and again when it is
opened.** Open-Meteo publishes hourly, so refreshing more often gains nothing.

**Every refresh reconciles warnings afterwards, even when the fetch failed or was skipped.**
Time has passed either way. A warning for an event that has since ended must be cancelled
([§4.1](#the-background-refresh)).

### 7.1 Android

Android repeats the refresh on its own, so the app books it once.

| What | When | Fetches |
|---|---|---|
| `PressureFetchWorker`, periodic | About every hour; WorkManager may run it later | Always |
| `PressureFetchWorker.runNow()`, one-off | When `MainActivity` is created | Always |
| `LocationUpdateWorker`, one-off | When the device moves 10 km ([§5.5](#55-following-the-device)) | After a saved move, and on each retry |

The one-off run is needed because periodic work only starts a full hour after being booked.
Without it, a freshly opened app would wait an hour for its first refresh.

Each run first renews location following ([§5.5](#55-following-the-device)), in its own catch so
a location problem never costs the fetch. Then it fetches, reconciles, and reports:

- **`Updated`, `NoReadings`, `NoLocation`**: success. The next run is in an hour.
- **`Failed`, `InFlight`**: `retry`. WorkManager tries again sooner, on its backoff, since the
  app isn't up to date.

`LocationUpdateWorker` retries only on `Failed`. The move is already saved by then, so on a retry
the same fix reads as `Unchanged`. A retry therefore skips `onFix` and goes straight to the fetch.

### 7.2 iOS

**iOS keeps no repeating schedule, and decides itself when background work runs.** So the app
books one refresh at a time, and refreshes on every return to the foreground as well.

```
Tue 12:00  app comes to the foreground  → refresh if stale, reconcile
Tue 12:05  app goes to the background   → book a background refresh, no earlier than 13:05
Tue 14:30  iOS runs it                  → book the next (no earlier than 15:30), refresh, reconcile
```

| Run | Policy | Fetches |
|---|---|---|
| Background task (`BGAppRefreshTask`) | `ALWAYS` | Always: runs are rare |
| Return to the foreground | `WHEN_STALE` | Only if the forecast is over an hour old: opens are frequent |

They go through `backgroundRun()` and `appOpened()`, which renew location following first
([§5.5](#55-following-the-device)), then call `refreshAndReconcile(policy)`.

A move wakes the app separately, through significant location change. iOS relaunches the app
for it only if a manager is already listening, so `start()` renews following at launch.

**A background run reports itself done exactly once, even if it runs out of time.** iOS gives
background work a short budget and ends apps that overrun, then grants them background time less
often. Cancelling the Swift task doesn't reach the Kotlin coroutine doing the fetch. So when
time runs out, the expiration handler reports the task done itself, instead of waiting for the
fetch to notice.

---

## 8. UI layer

**The whole UI is shared Compose Multiplatform code; Android and iOS only host it.** Each
platform builds the dependencies and draws `MigraineWatchApp`. Everything below runs the same
on both, unless it says otherwise.

The examples follow the Berlin user from [§5.2](#52-pressurerepository), on **Tuesday
1 December 2026 at 12:40**.

### 8.1 App root and navigation

```kotlin
@Composable
fun MigraineWatchApp(
    dependencies: UiDependencies,  // repositories, preferences and platform services
    openTab: Screen? = null,       // a tab a notification tap asked for, or null
    onTabOpened: () -> Unit = {}   // called once openTab is shown, so the caller can clear it
)
```

It sets up the theme and `LocalUiDependencies`, then shows the intro or the tabs. The start
screen depends on `onboardingComplete` alone: Intro until a location is saved, Today after.

**Nothing is drawn until the settings load.** Guessing would flash the intro at a returning
user for a frame.

| Screen | Route | Reached from |
|---|---|---|
| Today | `today` | Bottom bar; the start screen once onboarded |
| Pressure | `pressure` | Bottom bar; Today's banner and outlook; a notification tap |
| Calendar | `calendar` | Bottom bar |
| Settings | `settings` | Bottom bar |
| Log entry | `log_entry/{date}` | The "log symptoms" button; a day in Calendar |
| Intro | `intro` | The start screen until onboarded |
| How it works | `how_it_works` | Settings; the intro's pages again |
| Onboarding | `onboarding` | After the intro; "change location" |

The "log symptoms" button floats over every bottom-bar tab. It opens the log for today, counted
in the location's zone.

#### The bottom bar

**The bar and the log button show only while every screen on display is a tab.** A screen
still fading out counts, so the bar waits for it to finish. Shown any sooner, the bar would
squeeze that screen for the rest of its fade.

The bar slides in and the button grows in. Both leave at once, so a screen coming in has its
final size from its first frame. The check reads `visibleEntries`, not the current route:

| Tue 12:40 | On display | Bar |
|---|---|---|
| Settings open | Settings | Shown |
| "How it works" tapped | Settings (fading out), How it works | Hidden at once |
| "Done" tapped | How it works (fading out), Settings | Still hidden |
| Fade finished | Settings | Slides in |
| A tab tapped | Settings, Today (crossfading) | Shown throughout |

**Tabs keep one size whether or not the bar shows.** The screen area keeps clear of the
system's bottom inset only. Each tab adds `bottomBarClearance`, the bar's height above that
inset, under its last item, and Settings lifts its snackbar by the same amount. Resizing the
area as the bar came and went would squeeze a screen mid-fade, and scroll a list resting at its
end.

The bar's height is kept from its last layout, so the room stays while it is hidden. It is zero
until the bar first shows, which only happens on a launch that starts with the intro.

**Transitions.** Switching tabs crossfades on both platforms. A pushed screen, such as Log
entry, keeps each platform's own transition: a slide on iOS. Every screen paints the app
background behind itself, so iOS's slide never shows the old screen through the new one.

#### Opening from a notification

**A notification tap opens Pressure *on top of* Today, not instead of it.** Back then returns
where the app would have opened anyway:

```
App closed   → tap a warning   → [Today, Pressure]   → back   → [Today]
```

| | How the tap arrives |
|---|---|
| Android | An intent extra holding the tab's enum name. It is validated, since any app can start the launcher activity. |
| iOS | `NotificationTaps`, which clears once the tab is shown, so a second tap opens it again. |

A tap during the intro or onboarding waits until onboarding ends: Pressure has nothing to draw
without a location.

Navigation uses JetBrains' multiplatform navigation-compose.

### 8.2 ViewModel pattern

**Every screen turns its inputs into state the same way: combine them, compute with a pure
function, publish the result.**

```mermaid
flowchart LR
    ticks["clockTicks()"] --> combine
    readings["Repository flows"] --> combine
    settings["settings"] --> combine
    refresh["refreshState"] --> combine
    combine["combine"] --> pure["Pure state function<br/>todayState, pressureState, …<br/>on Dispatchers.Default"]
    pure --> flow["StateFlow of …UiState"]
    flow --> screen["Composable"]
```

1. **Combine.** The ViewModel `combine`s every input the screen depends on. Any input changing
   produces a new emission.
2. **Compute.** A pure state function turns one emission into the screen's state. It runs on
   `Dispatchers.Default`, since detection and streaks walk whole histories.
3. **Publish.** The result goes out as a `StateFlow<…UiState>`. Its `isLoading` flag tells
   "computed" apart from "still the default value".

For example, the Today screen recomputes when:

| Tue | What changed | Why the state changes |
|---|---|---|
| 12:45 | A clock tick | "Today" and the data window move with the clock |
| 12:52 | The hourly fetch stored readings | The outlook and banner may change |
| 12:58 | The user switched sensitivity to `LOW` | Fewer events cross 10 hPa |

**Choices local to a screen are kept outside this flow.** The selected chart range or an open
bottom sheet don't wait for the next emission, and survive every one.

### 8.3 Screens

#### Today

**Today answers a risk question: is something coming, and when?** It shows a 7-day outlook
strip, a banner for the earliest live event (the one underway, if any), and the symptom-free
streak.

- **No numbers on its at-a-glance parts.** It says *that* something is coming and when;
  Pressure carries the size. The accessibility description of an outlook day does include it.
- **It refreshes every time it opens.**
- **A forecast shorter than a week is not a gap.** The strip just dims the days it has no data
  for (`Unknown`).

When no day has data, `OutlookGap` says why:

| Gap | When |
|---|---|
| `ForecastBehind` | Readings are stored, but none reach today or later |
| `Loading` | Nothing stored; a fetch is running, or has just stored and Room hasn't delivered yet |
| `NoReadings` | Nothing stored; the fetch worked but carried nothing |
| `FetchFailed` | Nothing stored; the fetch failed |
| `NoLocation` | Nothing stored; no location is set |

`ForecastBehind` is the one gap read from the data. The others come from `RefreshState`.

#### Pressure

**Pressure answers a data question: how much, and when exactly?** It shows the chart, the
current pressure and the events in view. It refreshes on open only if the forecast is stale
([§5.2](#is-the-forecast-stale)).

| Range (`TimeRange`) | Step | Drawn as |
|---|---|---|
| 24 hrs | 3 hours | A line |
| 48 hrs | 6 hours | A line |
| 7 days | 1 day | A band from each day's lowest to highest pressure |

A band at a short step would look like a thick line, so short ranges draw a line.

#### Calendar

A month grid showing logged severity and high-risk days, with counts for this month, last month
and the past year.

- **The counts are always relative to today**, not to the month on screen. Paging back to
  August still shows December's "this month".
- **Tapping a logged day opens its details.** Tapping an unlogged day up to today opens the log
  form. Future days can't be logged.

#### Log entry

A stepped form. **Severity is the only required answer.**

- Relief is offered in quarters (0, 25, 50, 75, 100 %), not as a slider.
- Triggers are saved in the order the picker shows them, so an entry reads the same however it
  was tapped in.

#### Settings

Sensitivity, the location and its status, the notification switch and the permission row
([§4.6](#46-notification-permission-intent-vs-capability)). Two links share one row below them:
"How it works" opens the intro again, and "Privacy policy" opens the published policy, which
Google Play requires to be reachable in the app. The last line credits Open-Meteo beside the
version.

**Debug builds add a debug section**, composed only when `AppInfo.buildType` is `DEBUG`:

- Run the real fetch and reconcile.
- Post the next warning now, without recording it as sent.
- Clear warning history.

#### Intro

Three pages, each teaching one thing Today assumes: which days are circled, that warnings come
ahead of a swing, and how to log a day. The user swipes or taps Next. Each page draws its
picture with the app's own parts (`DayMarker`, the banner's colours, the severity swatches), so
it looks the same in the app.

**Skip and the last page's button do the same thing: leave the intro.** Where they lead depends
on why it is open:

| Opened as | Last button | Leaving goes to | Back from there |
|---|---|---|---|
| First launch (`intro`) | "Get started" | Onboarding | Leaves the app |
| Replay (`how_it_works`) | "Done" | Settings | As usual |

On a first launch the intro is popped on the way out, so Back from the location step closes
the app instead of showing the intro again.

The intro saves nothing. A new user who leaves before picking a location sees it again on the
next launch, since the start screen follows `onboardingComplete` alone.

#### Onboarding

The user picks a location, then is asked for notification permission.

- **Device location** is coarse, about 1 km. Android waits at most 10 s for a fresh fix; iOS has
  no limit of its own. City search is the fallback.
- **City search** waits 300 ms after typing stops, and only the latest query's results are
  shown.

### 8.4 The pressure chart

The chart is built on Vico 3, and split so the maths can be tested on its own:

| Part | Where | Does |
|---|---|---|
| `ChartWindow` | Shared domain | Decides where each moment lands on the x axis |
| `PressureChartData.kt` | UI, pure, unit tested | Per-step min/max, falling back from band to line when data is thin, `seriesEdges` |
| `PressureChartOverlay.kt` | UI, canvas | Risk shading, band wash, edge overhangs, the dashed "now" line |

#### `ChartWindow`: where points land

**Every chart shows 8 points, indices 0 to 7, with "now" at index 3:** three steps back, four
ahead. It lives in the domain so code outside the chart uses the same maths.

**Points are pinned in the location's zone, for every step:**

- **Short steps** round "now" down to a whole step of local time: 00:00, 03:00, 06:00 … for
  3 hours. Points then land on round local hours, which is where the location's hourly readings
  are.
- **The daily step** puts "now" at local noon today, so the "now" line sits near today's label.

All points are whole steps apart in real time. Across a DST change, the labels on the far side
of it drift by an hour, as the daily points do.

At Tue 12:40 in Berlin (11:40 UTC):

```
24 hrs  index   0      1      2      3      4      5      6      7
        Berlin  03:00  06:00  09:00  12:00  15:00  18:00  21:00  00:00 Wed
                                     ▲ now

7 days  index   0      1      2      3      4      5      6      7
        Berlin  Sat 28 Sun 29 Mon 30 Tue 1  Wed 2  Thu 3  Fri 4  Sat 5   (each at 12:00)
                                     ▲ now
```

#### Key decisions

- **Both renderings are a pair of series.** A line is a band whose top and bottom coincide. So
  Vico tweens line ↔ band as one shape, instead of cross-fading two drawings.
- **The overlay moves with the tween.** `TweenSharingLineLayer` shares a remembered tween key
  with the overlay, which reads each in-between frame from Vico's extra store. The key and
  interpolator survive rebuilds; otherwise every rebuild would restart the tween.
- **The shading is drawn from the layer**, not as a Vico decoration, so it sits above the
  gridlines and below the lines. Only the "now" line is a decoration.
- **Risk shading fades; it doesn't tween.** Risk windows are spans of time, not points. On a
  range change the old shading fades out over the first 250 ms of the 500 ms tween, and the new
  one fades in over the last 250 ms.
- **Overhangs** carry the series out to the plot edge. Axis layout leaves a margin there, which
  would otherwise look like missing data under the shading.
- **Event colours follow list position**, capped to the palette. A shaded band always matches its
  row in the list, and colours never repeat.

### 8.5 `DayMarker`

**The calendar grid and the outlook strip draw each day with the same marker.** Each property
carries one meaning:

| Property | Means | Values |
|---|---|---|
| Shape | Pressure risk | Rounded square = normal, circle = high risk |
| Fill | Logged severity | Severity colour, or none |
| Ring | Today | A heavier ring on today |

- **The shape morphs rather than swaps.** A square rounded by 50 % *is* a circle, so a day can
  animate from normal to high risk.
- **Today's ring wins over the high-risk ring.** The circle already says "high risk".

The two places differ on purpose:

| | Outlook strip | Calendar grid |
|---|---|---|
| Risk changes | Animate | Switch instantly: recycled cells would otherwise morph from another day |
| Risky days | Emphasised | Every number stays equally legible |

### 8.6 Theme

| Platform | Colours |
|---|---|
| Android 12 and later | The wallpaper's colours |
| Android 8–11, iOS | A Material 3 tonal-spot scheme generated from the brand terracotta |

The generated scheme keeps its neutrals at low chroma, so cards stay grey rather than peach.
**Regenerate the scheme rather than hand-tune it**, so every colour pairing keeps its contrast.

Event and severity colours are fixed, whatever the theme: they are a legend the user learns.

---

## 9. Error handling

**Every layer handles failure the same way: catch it, log it once, and turn it into a value the
caller must read.**

- **Catch with `catchingFailures`, never `runCatching`.** It is `runCatching` that rethrows
  `CancellationException`. Swallowing cancellation would let a superseded fetch carry on and
  write the old location's readings after the new ones.

  ```kotlin
  catchingFailures { storeForecast(mode, loc, requestZone, now) }
      .onFailure { Logger.e(TAG, "Forecast fetch failed", it) }
      .getOrElse { RefreshState.Failed }
  ```

- **Repositories and the reconciler return outcomes, not exceptions.** `refresh()` returns a
  `RefreshState`, `reconcile()` a `ReconcileResult`. A throw would kill the long-lived collectors
  that call them. Callers must read the outcome: ignored, a failed run looks like a success.
- **Log once, through `Logger`, where the failure becomes a value.** ViewModels keep the screen
  usable: a failed save leaves the form open to retry.
- **Broken setup fails loudly.** A missing migration, a missing Application Support directory
  or a missing `Info.plist` key crashes in development rather than limping on.

---

## 10. Testing

How to run the suites is in `README.md`. What matters for design:

- **Pure rules are tested twice**, on the JVM and on the iOS simulator. They live in common code:
  `shared/domain`, the `…State.kt` files, `PressureChartData` and `format`.
- **Storage is real, only the network is faked.** Tests use real Room and DataStore.
- **Android tests run on the `sandbox` build type**, with its own application id, so they never
  touch the development install or its data.
- **Time rules are pinned by tests written before the multiplatform move**: DST, days without a
  midnight, quarter-hour offsets, and the exact warning names and notification ids.

**Mock data** (Android only, never in release, opt-in with `-PuseMockData=true`) serves fixed
curves sized against the sensitivity presets:

| Scenario | Events at High / Medium / Low |
|---|---|
| `THREE_EVENTS` | 3 / 2 / 1 |
| `TWO_EVENTS` | 2 / 2 / 0 |
| `FOUR_EVENTS` | One more than the event palette holds, at every sensitivity |

iOS development always uses the live API.

---

## 11. Invariants

**Break one of these and a bug that was already fixed comes back.**

| Rule | Why | See |
|---|---|---|
| Everything that lists or warns goes through `PressureAlertUseCase` | One answer to "which events are current" | [§3.4](#34-pressurealertusecase--the-single-definition-of-current-events) |
| Detection reads 72 h back; relevance is 24 h | Shorter, an underway event looks new every refresh | [§3.4](#detection-reads-72-hours-back) |
| Event identity is `isSameEventAs` alone; a sent warning also needs to be within 150 km (`covers()`) | Detection and warnings must agree on one event | [§4.3](#event-identity) |
| `reconcile()` rebuilds the whole queue | A sensitivity change must work both ways | [§4.2](#42-alertreconciler--make-the-queue-match) |
| Sent warnings are read by `notifiedDateTime`, not the event's start | Otherwise an underway event's record expires at once | [§5.3](#notified-alerts) |
| A warning is recorded only once it reached the system | Otherwise a lost post is never retried | [§4.4](#44-android-check-at-fire-time) |
| The notification switch never mirrors the permission | Otherwise one denial turns warnings off for good | [§4.6](#46-notification-permission-intent-vs-capability) |
| An empty fetch is never written | It would wipe the stored series | [§5.2](#empty-responses-are-never-written) |
| Every reading read or written names its place | A move must never mix two places' series | [§5.2](#readings-belong-to-a-place) |
| A sent warning counts only within 150 km of where it was told | A Berlin warning must never suppress Zurich's, nor a commute repeat one | [§4.3](#where-a-warning-counts) |
| Location tracking is read live, never stored | The user can change the permission from outside the app | [§5.5](#how-closely-the-app-can-follow) |
| A fix moves the location only from 10 km | GPS noise must not start a new place | [§5.5](#a-move-is-10-km-or-more) |
| A device fix never replaces a chosen city | The user picked it | [§5.5](#a-move-is-10-km-or-more) |
| Directions and severities are stored by wire name | Renaming an enum mustn't change stored data | [§5.3](#directions-are-stored-by-wire-name) |
| Cancellation always propagates | A superseded fetch mustn't write | [§9](#9-error-handling) |
| Dates and times use the location's zone, passed in | Days must turn at the place's midnight | [§6](#6-time-and-time-zones) |

---

## 12. Known exceptions and open questions

### Deliberate exceptions

- **The calendar calls `AlertDetector.detect` directly**, over a whole month that is often in
  the past. `PressureAlertUseCase` is built around *now*, so it doesn't fit.
- **iOS warnings can be stale.** If the forecast changes and no reconcile runs before the fire
  time, the old warning still shows ([§4.5](#45-ios-decide-at-schedule-time)). This comes with
  scheduling ahead.
- **Android hibernation stops all background work.** Android 12 and later hibernate apps the
  user hasn't opened for a few months: no location, fetches or warnings, and no chance to say
  so. Asking users to exempt the app was ruled out.
- **The line shifts up to 7 px sideways when switching to or from 7 days.** Hourly charts
  inset the edge points by half a label, the 7-day chart by half a cell, and only the heights
  tween. The 7-day margins everywhere stop the hourly line short of the plot edges; the hourly
  ones pull day labels off-centre. Animating between them isn't worth the code for a few pixels.
