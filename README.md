# MigraineWatch

An Android and iPhone app for people whose migraines track the weather. It charts
barometric pressure for your location, flags the pressure swings large enough to be worth
knowing about, and lets you log symptoms day by day so the two can be compared.

Both platforms run one [Compose Multiplatform](https://www.jetbrains.com/compose-multiplatform/)
app built with Kotlin Multiplatform; only platform services (notifications, background refresh,
location, system settings links) are written per platform. See [Architecture](#architecture).

Pressure data comes from [Open-Meteo](https://open-meteo.com/) (forecast, archive and
geocoding endpoints — no API key required).

## Requirements

| | |
|---|---|
| JDK | 17 or newer |
| Android SDK | compileSdk 37, minSdk 26 |
| Emulator / device | API 26+ |
| iOS (optional) | Xcode 27, [XcodeGen](https://github.com/yonaskolb/XcodeGen), iOS 17+ |

The Gradle wrapper pins the Gradle version, so `./gradlew` is all you need — no local
Gradle install. Point the build at your SDK with `local.properties`:

```properties
sdk.dir=/path/to/Android/Sdk
```

## Running the app

```bash
# Build and install on the connected device or running emulator
./gradlew installDebug

# Or just build the APK (app/build/outputs/apk/debug/)
./gradlew assembleDebug
```

Then launch **MigraineWatch** from the launcher, or:

```bash
adb shell am start -n com.radami.migrainewatch/.MainActivity
```

On first launch the app shows three intro pages, which can be skipped, then asks for a
location — either the device's own or a city found by search. After that it opens on the
Today screen. A `PressureFetchWorker` refreshes the data hourly in the background.

### iOS

The Xcode project is generated from `iosApp/project.yml` and is not checked in:

```bash
cd iosApp && xcodegen
open MigraineWatch.xcodeproj
```

Pick a simulator or a connected iPhone and run (⌘R). The build's first step compiles the
shared Kotlin into the `MigraineWatchKit` framework with Gradle, so the first build takes a few
minutes. Running on a phone needs your own signing team in `project.yml` (`DEVELOPMENT_TEAM`)
and Developer Mode on the phone.

The app icon is rendered from the Android launcher icon's vectors; after changing them, run
`swift iosApp/make_app_icon.swift` from the repository root.

#### From Linux, with a Mac over SSH

`scripts/ios-remote.sh` runs the iOS steps on a Mac from another machine. Each command mirrors
the working tree, uncommitted changes included, to a folder of its own on the Mac, then runs
there. Build output, `.git` and signing files are never copied.

```bash
scripts/ios-remote.sh test          # the shared suites on the iOS simulator
scripts/ios-remote.sh sim           # build, install and launch on the simulator
scripts/ios-remote.sh device        # the same on the iPhone plugged into the Mac
scripts/ios-remote.sh shot device   # a screenshot, copied to build/ios-remote/screenshots
scripts/ios-remote.sh logs sim      # the app's log lines, until Ctrl+C
```

It expects key-based SSH to the Mac under the alias `mac`, and Xcode and XcodeGen on the Mac.
`MAC_HOST`, `MAC_DIR`, `IOS_SIMULATOR` and `IOS_DEVICE` override the defaults; running it with
no command lists them. To launch on the iPhone, unlock it first. If the Mac's keychain is
locked, `device` asks for the Mac password to unlock it for signing, so run it from a terminal.

### Mock data

`MockDataInterceptor` can serve the pressure endpoints instead of the network, so the app
has realistic data without waiting on a real weather pattern. It is off by default. Turn it
on per developer in `local.properties`, which is untracked:

```properties
useMockData=true
```

or for a single build:

```bash
./gradlew installDebug -PuseMockData=true
```

Release builds ignore both and always call the real API. Tests ignore both too — they
install their own client (`di/FakeHttpClientModule`) and always get mock data, so pointing
your own build at Open-Meteo never turns the suite red.

Choose the pattern it generates in `data/remote/mock/MockDataInterceptor.kt`:

```kotlin
var currentScenario: Scenario = Scenario.THREE_EVENTS  // THREE_EVENTS | FOUR_EVENTS | TWO_EVENTS | NO_EVENTS
```

Each scenario is named for what its forecast contains, and the sizes are exact — the curves
carry no noise, so a scenario behaves the same at every location:

| scenario | events | alerts at High / Medium / Low |
| --- | --- | --- |
| `THREE_EVENTS` | 12 hPa drop, 9 hPa rise, 7 hPa drop | 3 / 2 / 1 |
| `FOUR_EVENTS` | 12 hPa drop, 13 hPa rise, 14 hPa drop, 12 hPa rise | 4 / 4 / 4 |
| `TWO_EVENTS` | 9 hPa drop, 9 hPa rise | 2 / 2 / 0 |
| `NO_EVENTS` | none | 0 / 0 / 0 |

`THREE_EVENTS` is the default: its events are laid out back to back inside the window the
Pressure chart's widest range draws, and each sensitivity preset drops one of them.
`FOUR_EVENTS` holds one more than the alert palette has colours, which is what the Alerts
card caps its list at; its deltas are all well clear of every preset so the count stays four
whatever the sensitivity. City search always goes to the real geocoding service — it is never
mocked. Release builds use the live API regardless of these values.

## Running the tests

The app's two suites run against the `sandbox` build type rather than `debug` — see
[The sandbox build type](#the-sandbox-build-type) for why, and why the task names read the way
they do. The shared modules have suites of their own, run on the JVM and on the iOS simulator —
see [Shared modules](#shared-modules).

### Unit tests (JVM, no device needed)

```bash
./gradlew testSandboxUnitTest
```

Report: `app/build/reports/tests/testSandboxUnitTest/index.html`

Covers the Android side of the app: the workers and the notifier, the warning queue and its
reconcile, every screen's ViewModel and the app root's, the repositories, preferences and
Open-Meteo client, the mock interceptor, and five end-to-end user journeys that drive the real
Compose UI under Robolectric. The pure rules (alert detection, the outlook, streaks, chart
windows) live in `shared` and are tested there — see [Shared modules](#shared-modules).

Useful variants:

```bash
# One class
./gradlew testSandboxUnitTest --tests "*AlertDetectorTest"

# One test method
./gradlew testSandboxUnitTest --tests "*TodayViewModelTest.initial state is loading"

# Ignore up-to-date checks
./gradlew testSandboxUnitTest --rerun-tasks
```

### Instrumented tests (device or emulator required)

```bash
adb devices                      # confirm one is attached
./gradlew connectedSandboxAndroidTest
```

A run installs `com.radami.migrainewatch.sandbox`, exercises it and uninstalls it again, so it
never disturbs the app you have been developing with on that device. Pin a particular device
with `ANDROID_SERIAL=emulator-5556`; without it the task installs on every attached one.

Report: `app/build/reports/androidTests/connected/sandbox/index.html`

Covers the readings DAO, the schema migrations and the on-disk formats against a real database;
navigation, including the intro on first launch and from Settings; a warning in the real
notification shade; and "use my location" against Android's own permission pages and a faked
move while the app is closed (`LocationFollowingTest`).

### Shared modules

`shared` (domain, data, wording) and `ui` (screens, ViewModels, theme, chart, navigation) test
their common code twice: on the JVM, and compiled for iOS on the simulator.

```bash
./gradlew :shared:testAndroidHostTest :ui:testAndroidHostTest           # JVM
./gradlew :shared:iosSimulatorArm64Test :ui:iosSimulatorArm64Test       # iOS simulator, macOS only
```

### Everything

```bash
./gradlew testSandboxUnitTest connectedSandboxAndroidTest \
    :shared:testAndroidHostTest :ui:testAndroidHostTest \
    :shared:iosSimulatorArm64Test :ui:iosSimulatorArm64Test
```

### The sandbox build type

Tests do not run against `debug`. They run against `sandbox`, which `initWith(debug)` makes an
identical build except for an application id of `com.radami.migrainewatch.sandbox` and a
`-sandbox` version name suffix.

The reason is that `connectedAndroidTest` **uninstalls the app under test when it finishes**.
With one shared id that is the app you develop with, so every instrumented run deleted its data
directory and any symptom log accumulated in it. A separate id makes the test install a
different app on the same device: it appears, runs, and is removed, while the build you have
been using is neither reinstalled nor touched.

It also removes a second, sharper failure. Installing over an app signed with a different key
is refused outright — `INSTALL_FAILED_UPDATE_INCOMPATIBLE` — and the test task resolves that by
uninstalling first, so pointing a test run at a device carrying a release build wiped it. Two
different ids can never collide that way, which is what lets a store build and a development
build sit on one emulator.

`testBuildType` decides the variant for *both* test suites, not just the instrumented one, so
the JVM tests are `testSandboxUnitTest` rather than `testDebugUnitTest` even though nothing
about them is instrumented. The task name is the only trace of it; the code and configuration
they compile against are the debug ones.

One thing `initWith` does *not* copy is source directories — it copies build type properties
alone — so `src/debug/` would belong to `debug` and nothing else. `sourceSets` in
`app/build.gradle.kts` hands it to `sandbox` as well, which is what keeps `DebugAlertReceiver`
and its `adb shell am broadcast` trigger working if you launch the sandbox build by hand to
reproduce a test failure. Without that line it would install and run, and the broadcast would
quietly reach nothing.

### Notes on the test setup

- Tests that launch the app seed their own preferences and pick a mock scenario **before**
  launching the activity, so they start as a returning user with deterministic data.
- Storage is **not** faked. Tests write to a real Room database and a real DataStore, exactly
  as the app does; the isolation comes from the sandbox build type's own data directory, which
  is created on install and destroyed on uninstall. Only the network is stubbed, by
  `FakeHttpClientModule`, since a test cannot depend on live weather.
- `HiltTestApplication` replaces the app's `Application` class, so tests initialize
  WorkManager themselves via `WorkManagerTestInitHelper`.
- City search is served by a fake in `FakeGeocodingModule`, which replaces `GeocodingModule`
  so no test depends on the live geocoding service.

## Cutting a release

### Version numbers

Both sit in `defaultConfig` in `app/build.gradle.kts`:

```kotlin
versionCode = 3
versionName = "1.2"
```

They are not two spellings of the same thing:

| | `versionCode` | `versionName` |
| --- | --- | --- |
| type | integer | free-form string |
| read by | Play and Android | people |
| shown | nowhere user-facing | store listing, system app info |
| must change | every upload | only when you want it to |

`versionCode` is the identity of the upload. Play refuses a bundle carrying a code it has
already seen, and Android compares codes to decide whether an install is an upgrade — so it
has to strictly increase. Gaps are harmless. Bump it for every build that leaves the machine,
including one that only fixes the upload before it.

`versionName` is a label. Nothing enforces it and nothing compares it; two uploads may share
one. Change it when the difference is worth telling users about.

So a re-upload that fixes a broken release is `versionCode = 4` with `versionName` left alone,
while a real release moves both.

### The changelog

`CHANGELOG.md` records what each version contains. It is written **as the work lands**, in the
same commit as the change itself — reconstructed from the git log at release time, entries end
up describing commits rather than describing what changed for the user, and the store listing
is the only place most users ever read about this app.

Everything in progress goes under `## [Unreleased]`. Entries above that section's `### Internal`
heading are for users and are what the store text is written from; refactors, tests and build
changes go under `Internal` and never leave the repository. If a change has no user-visible
effect it belongs under `Internal`; if it has one, say what a user would notice rather than what
the code now does. Keep each entry to one sentence — the file is read by someone deciding
whether a version matters to them, and the reasoning behind a change belongs in the code and
the commit that made it.

At release time the `## [Unreleased]` heading becomes the version being cut —
`## [1.3] — 2026-09-01 · versionCode 4` — a fresh empty `## [Unreleased]` opens above it, and
the link definitions at the bottom of the file get the new tag.

The cut also **drops the `### Internal` section** and puts the version's Play "What's new" text
in its place, in a fenced block so its length is countable. Internal notes are for the work in
progress; once it has shipped, what is worth keeping beside the version is what users were
told about it.

### Signing

The upload key is read from `keystore.properties` at the repo root. It is untracked, so it has
to exist on whichever machine builds the release:

```properties
storeFile=/home/you/keys/migrainewatch-upload.jks
storePassword=…
keyAlias=upload
keyPassword=…
```

Without it the build still **succeeds** and produces an *unsigned* bundle. That is deliberate —
the signing config is only declared when the file is present, so a fresh clone or CI fails on
whatever it was actually doing rather than on a missing keystore. The cost is that a forgotten
keystore surfaces at upload time, not build time, so it is worth confirming:

```bash
unzip -l app/build/outputs/bundle/release/app-release.aab | grep META-INF
# META-INF/UPLOAD.SF and META-INF/UPLOAD.RSA — present means signed
```

### Building

```bash
./gradlew testSandboxUnitTest    # not enforced, just cheap
./gradlew bundleRelease
```

What you upload is:

```
app/build/outputs/bundle/release/app-release.aab
```

`assembleRelease` also exists and leaves an `app-release.apk` under `outputs/apk/release/`.
That one is for putting a release build on a device by hand — Play wants the `.aab` and
generates per-device APKs from it itself.

Release builds always call the live Open-Meteo API. `USE_MOCK_DATA` is hard-coded false for
the release build type, so neither `local.properties` nor `-PuseMockData=true` can reach one.

### Tagging

Every upload gets an annotated tag on the commit it was built from, so a bug report naming a
version can be traced to the exact code that user is running:

```bash
git tag -a v1.2 -m "Release 1.2 (versionCode 3)"
git push origin main v1.2
```

Annotated rather than lightweight — the tag then carries its own date and author, and
`git describe` will use it. If a fix lands after tagging, that is a new version, not a re-tag:
Play has already tied that `versionCode` to a specific bundle, and moving a pushed tag makes
the two disagree about what shipped.

`v1.0` and `v1.1` were tagged after the fact, from the release history rather than at upload:

| Tag | `versionCode` | Commit | |
| --- | --- | --- | --- |
| `v1.0` | 1 | `e09dc6a` | Fix minor Play build issues |
| `v1.1` | 2 | `6ac19b3` | Exclude play assets from github |

### Release notes

Play's "What's new" box takes 500 characters per language, so it is a **trim** of the version's
changelog section rather than a copy of it: lead with the change people will actually notice,
and drop fixes nobody reported. Write it into the version's section as the `### Play "What's
new"` block, which is both where the next release finds an example and the record of what the
listing said.

### Store assets

`play-assets/` holds what the listing needs. The two graphics are generated rather than drawn,
so they can be rebuilt from the launcher icon if the brand moves:

```bash
python3 play-assets/make_feature_graphic.py   # 1024x500 feature graphic
python3 play-assets/make_icon.py              # 512x512 listing icon
```

Both need `numpy` and `Pillow`. The screenshots alongside them are captured from a device.

## Architecture

```
shared/   Kotlin Multiplatform, Android and iOS
          domain/          alert detection, the warning decider and reconcile, outlook, streaks
          data/            Room (SQLite driver), DataStore preferences, Ktor clients for
                           Open-Meteo, repositories
          format/          how dates, pressure events and severities are spelled for the user
          notifications/   the iOS warning queue: local notifications scheduled ahead
ui/       Compose Multiplatform, Android and iOS
          screens/         Today, Pressure, Calendar and Log entry, Settings, Onboarding,
                           one ViewModel each, built from UiDependencies; and the Intro,
                           which needs none
          navigation/      the bottom bar and routes; MigraineWatchApp is the app root
          theme/ components/   Material 3 theme, the pressure chart and shared pieces
          platform/        what the screens ask of the platform, per platform
app/      the Android app: Hilt wiring, WorkManager workers, alert notifications
iosApp/   the iOS app: SwiftUI host, background refresh, notification delegate
```

Android fills `UiDependencies` from Hilt; iOS fills it from `IosAppGraph`. Warnings are
scheduled differently because the platforms differ: Android re-checks the forecast in a
WorkManager job when one is due, while iOS can't run code then, so it schedules local
notifications ahead of time.

Built with Kotlin Multiplatform, Compose Multiplatform, Room, DataStore, Ktor + kotlinx
serialization, Hilt and WorkManager on Android, and [Vico](https://github.com/patrykandpatrick/vico)
for the charts.
