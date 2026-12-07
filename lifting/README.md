# Lift Log

Phone web app for a two-day (Day A / Day B) lifting program.

- **This week:** each day's exercises with target weight per set. Type actual weight × reps, or tap ✓ to log a set as planned. RPE per exercise, session notes, bodyweight. Smith machine lifts show the plates to load on each side (bar weight and plates are set in Settings; default 25 lb bar).
- **End week:** sends the week plus recent history to Claude, which writes notes on each session and sets next week's weights, which then appear as targets. Without an API key it copies this week's weights forward. "Undo last End week" is in Settings.
- **Trends:** per exercise, top set and estimated 1RM (Epley) by week, plus a table of every session.
- **History:** every week with logged sets, notes and Claude's reviews.
- **Import history:** paste copied spreadsheet text or chat messages; Claude converts them into weeks.

Data lives in the browser's localStorage on the device. Use Settings → Export JSON for backups.
Starting data: weeks 12–13 from `Workout_Tracker_Week13`, week 30 from the Week 31 sheet's "Last week" lines, and week 31 open (Day A logged, Day B planned).

## Android app

`lifting/android/` wraps the page in a WebView, like Daily Tally's app. The **Build Lift Log APK** workflow builds it on every push to `main` that touches `lifting/`, signs it with the same key as Daily Tally, and posts `LiftLog.apk` to the `lift-log` release. Its data is separate from the browser version: use Export / Restore JSON to move it.
