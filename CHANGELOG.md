# Changelog

Every change that ships in a release, newest first.

Entries are written for users — see [Cutting a release](README.md#cutting-a-release) for how a
version is put together. While a version is in progress, `## [Unreleased]` also carries an
**Internal** section for refactors, tests and build changes; it is a working note for whoever
is in the code, and it is dropped when the version is cut. What a released version keeps in
its place is the Play "What's new" text it actually shipped with, so the store listing can be
read back later without digging through the Play console.

Each released version is tagged in git (`v1.2`), and the heading records the `versionCode`
Play actually keys on, because the store shows users the `versionName` and nothing else.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project
uses [Semantic Versioning](https://semver.org/spec/v2.0.0.html) loosely: the patch number is
for fixes alone, the minor number for anything users would notice.

## [Unreleased]

## [1.5] — 2026-12-14 · versionCode 6

### Added
- "Use my location" now follows you: if you allow location all the time, a move of 10 km or
  more switches the forecast and warnings to where you are, even while the app is closed.
- Three short pages introduce the app on first launch, and Settings → How it works shows them
  again.
- Settings links to the privacy policy.

### Changed
- Before asking for location all the time, the app explains why and where your location is
  sent.
- When the app can only update your location while it is open, or location is off, Today,
  Pressure and Settings say so in red, and Settings offers the fix.
- A place found from your location is named the same way everywhere: its city, or else its
  district or region, with the country.
- Pressure history is kept for each place, so returning to a place you used in the last 90
  days brings its history back.
- A warning you have already had is not sent again when you travel and come back.
- Settings lists alert sensitivity first and location second, and talks about pressure
  "changes" rather than "drops", since rises are warned about too.
- How old the forecast is now shows at the bottom of Today and Pressure, as "Forecast updated
  …", and the last location change shows in Settings only.

### Fixed
- In time zones that are not a whole number of hours from UTC, such as India's or Nepal's, the
  24- and 48-hour charts placed their points between readings instead of on the hour.

### Play "What's new"

```
Warnings now follow you: allow location all the time, and a move of 10 km or more switches the forecast and alerts to where you are. New users get a short intro, which Settings → How it works shows again. Pressure history is kept for each place, and a warning you already had isn't sent again when you come back. Settings now links to the privacy policy.

Fixed: in time zones such as India's, the 24- and 48-hour charts plot their points on the hour.
```

## [1.4] — 2026-11-23 · versionCode 5

### Changed
- Dates, times, "today" and the times in alert notifications follow your chosen location's time
  zone, not the phone's, so travelling or picking a faraway city no longer shifts them.
- A location found with "Allow location" gets its own time zone instead of UTC.
- "Allow location" finds where you are even when the phone has no recent location, and the
  button says it is looking while it does.
- City search waits until you pause typing, and always shows the results for what you typed
  last.
- Screens left open keep up with the clock: the week ahead, "today" and the calendar move on
  without having to reopen them.
- On Android 8 to 11 the app uses its own terracotta colours instead of a generic purple theme;
  Android 12 and later keep matching your wallpaper.
- Changing alert sensitivity or turning alerts off updates the alerts waiting to be sent even
  if you leave Settings straight away.

### Fixed
- On the night the clocks go back, one hour of pressure readings could be lost.
- Opening a day to log could close the app if that day's entry couldn't be read; it now opens
  an empty form.

### Play "What's new"

```
Dates, times and alerts now follow your chosen location's time zone, wherever your phone is. Allow location finds you even without a recent fix, and city search shows results for what you typed last. Screens left open keep up with the clock, and on Android 8 to 11 the app has its own colours.

Fixed: an hour of readings could be lost when the clocks go back, and opening a day to log could close the app.
```

## [1.3] — 2026-09-27 · versionCode 4

### Added
- Switching the Pressure chart between 24 hrs, 48 hrs and 7 days animates, the line moving
  into its new shape while the risk shading fades back in behind it.
- The Calendar slides between months in the direction you moved, and its statistics settle
  onto the new figures when you change period.
- The Today screen settles onto a new forecast rather than switching to it, and a day that
  becomes one to watch rounds into its circle.
- The Alerts card crosses over when the events it lists change, and an event's "not in view"
  line fades in when you change range.

### Changed
- Changing your location fetches pressure for the new place straight away, and the alerts
  waiting to be sent are rebuilt for it at the same time.
- The 24- and 48-hour charts draw pressure in the same blue as the 7-day chart, so the line
  can no longer be mistaken for the orange of a risk window.
- The chart line runs out to both edges of the plot instead of stopping short of them.
- The Today headline is coloured in the app's terracotta, not error red, when the day is one
  to watch.
- When the Today outlook has no forecast to show it says why: still loading, the connection
  failed, no location is set, nothing is available for the place, or the forecast it has is
  out of date.
- The Pressure chart explains an empty plot in the same way, where it used to show nothing.
- Pressure alert notifications carry the app's own mark instead of a generic chat bubble.
- The themed icon on Android 13 and later is drawn as a clean outline of the mark.
- The app is named "MigraineWatch" on the home screen and in Settings, where it was
  "Migraine Watch".

### Fixed
- After a change of location, the chart could show readings from the old and new places
  mixed together.
- Alerts already queued for your old location could still arrive for up to an hour after
  you moved.
- The Today screen could briefly report that it was unable to load while a forecast was
  arriving.
- A background update that failed to reach the forecast waited an hour before trying again.

### Play "What's new"

```
The Pressure chart now animates as you switch between 24 hours, 48 hours and 7 days, drawn in one blue line throughout. The calendar slides between months, and Today settles onto each new forecast.

Changing your location now fetches pressure for the new place straight away and updates any alerts waiting to be sent. When there is no forecast to show, the app says why, and notifications carry the app's own icon.
```

## [1.2] — 2026-08-27 · versionCode 3

### Added
- The Today screen opens on a seven-day outlook: whether today is one to watch, how many of
  the six days after it are, and a circle on each day a pressure event touches.
- The Today screen counts how long you have gone without symptoms, and remembers your longest
  streak and the dates it ran between.

### Changed
- The 7-day chart draws the daily minimum and maximum as two lines with the range shaded
  between them.
- The Pressure screen absorbs the alert screen: its chart shades every current event's risk
  window and the card beneath lists them.
- An event outside the range the chart is set to is listed as "not in view" rather than left
  unexplained.
- The Alerts card lists at most three events and says how many it is holding back.
- The chart card is headed "Pressure" with the current reading beside it, and both cards on
  the screen now head at the same size.
- Calendar days at high risk are drawn as a circle instead of a trend arrow, with a "High
  risk" legend entry in place of "Drop" and "Rise".
- The Today banner says only that risk is elevated and when — "Starts Saturday 14:00", or
  "Underway since Saturday 14:00" once you are in it.
- The whole alert banner is the tap target rather than its chevron, and each day in the
  outlook strip is one too.
- An event is named the same way everywhere it appears: "Pressure rise (8.2 hPa in 24h)".
- Relief on the log entry screen is picked from 0 / 25 / 50 / 75 / 100 % chips rather than a
  slider, and tapping the chosen one clears it.
- Section headings read the same on every screen, Settings included.

### Removed
- The barometric pressure card on the Today screen, replaced by the outlook above.
- The seven-day symptom strip on the Today screen, replaced by the streak count; the same
  seven days are still on the Calendar screen.
- The up and down pressure arrows on the Calendar screen.
- The "Last 3 events" card on the Pressure screen, replaced by the alerts still worth acting on.
- The separate pressure alert screen, merged into the Pressure screen above.

### Fixed
- The Today banner announced an event that had already finished, headed "Next", while the
  event genuinely coming went unmentioned.
- The banner announced an event already under way as the next one coming, at a start time that
  had passed.
- A pressure event that ended exactly at midnight marked the following day as one to watch.
- Opening the app from an alert notification and then moving to another tab no longer snaps
  back to Pressure when the screen is rotated.
- The Alerts card said it had found nothing "in the next 7 days" when it also covers events
  that finished within the last day.
- Tapping a chart range chip now selects it immediately rather than after a database read.
- An event running longer than a day was reported at a swing no 24-hour period in it ever
  reached, so it could vanish when the sensitivity was raised past that figure.
- The last day of the seven-day outlook was dimmed as having no forecast even with a full
  seven days in hand.

### Play "What's new"

```
Today now opens on a seven-day outlook: whether today is one to watch, how many of the next six are, and a circle on every day a pressure event touches. It also counts how long you have gone without symptoms.

The Pressure screen shades each event's risk window on the chart and lists the events beneath it, replacing the separate alert screen. High-risk days are circled on the calendar, and the Today banner says when an event starts or that you are already in it.
```

## [1.1] — 2026-08-06 · versionCode 2

### Fixed
- Notification permission is now requested when the app first starts, so pressure alerts
  arrive for people who never opened Settings.
- Dates and times always display in English. On a device set to another language, parts of
  the app disagreed with each other — a chart axis reading "Sat" under a heading reading
  "Samstag".

## [1.0] — 2026-08-01 · versionCode 1

First public release.

### Added
- Today screen: current barometric pressure for your location, a chart covering three days
  back and four days ahead, and a banner when a pressure swing large enough to matter is
  coming.
- Pressure screen: seven-day history with a min/max band, and the three most recent alerts.
- Calendar screen: log a day as clear, mild, aura or migraine, with triggers, duration,
  relief, medication and notes; month view with per-severity statistics.
- Alert detail screen: the pressure curve behind an alert, for up to three overlapping events.
- Notifications ahead of a pressure alert, at one of three sensitivity settings.
- Onboarding that asks for a location and notification permission on first run.

[Unreleased]: https://github.com/Radami/MigraineWatch/compare/v1.5...HEAD
[1.5]: https://github.com/Radami/MigraineWatch/compare/v1.4...v1.5
[1.4]: https://github.com/Radami/MigraineWatch/compare/v1.3...v1.4
[1.3]: https://github.com/Radami/MigraineWatch/compare/v1.2...v1.3
[1.2]: https://github.com/Radami/MigraineWatch/compare/v1.1...v1.2
[1.1]: https://github.com/Radami/MigraineWatch/compare/v1.0...v1.1
[1.0]: https://github.com/Radami/MigraineWatch/releases/tag/v1.0
