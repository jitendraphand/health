# MoveLock

A personal Android app that locks the phone when yesterday's physical-activity goals
(read from Health Connect) weren't met, and keeps it locked until today's goals are met.

## Rules

- **Goals:** pick any of steps, exercise minutes, active calories, distance (km) and floors climbed.
  *All* selected goals must be met.
- **Daily check:** from **04:00 IST** every day, the app checks **yesterday (00:00–24:00 IST)**.
  - All goals met: nothing happens.
  - Any goal missed, or Health Connect can't be read: **the phone locks**.
- **While locked:** re-checks every **15 minutes** (plus a "Check now" button). It unlocks as soon as
  **all of today's goals** are met, or yesterday's turn out to be met after a late sync from a watch or Fit app.
- **Cheat days:** the lock screen shows **"Use cheat day (N left)"**. You get 3 per IST calendar month.
  Using one unlocks the phone for the rest of that IST day.
- **Goal changes** are blocked while locked. When unlocked, changes apply **from tomorrow** (IST),
  so goals can never be lowered to escape a lock. New goals also start from tomorrow.
- **IST only:** every date and time is in `Asia/Kolkata`, whatever the phone's time zone. On Android 13+ the
  app uses network time, so changing the phone's clock doesn't move the schedule either.
- **If the phone is off or asleep at 04:00:** the check runs as soon as the phone is awake.
- **No allow-list:** everything is blocked, including incoming calls. The lock screen keeps an
  **Emergency call** button, which opens the phone dialer only. Leaving the dialer brings the lock back.

## Install and set up

1. Install the APK (allow "Install unknown apps" for your browser or file manager when asked).
2. Open **MoveLock** and complete every row in **Setup**:
   - **Health Connect:** tap *Grant* and allow all items, including "Access data in the background".
   - **Lock service:** tap *Open settings* → Accessibility → *MoveLock phone lock* → turn on.
     If the switch is greyed out (Android 13+ blocks this for sideloaded apps): Settings → Apps → MoveLock →
     ⋮ (top right) → **Allow restricted settings**, then turn it on.
   - **Exact alarms** and **battery optimisation:** tap *Allow*.
3. Make sure something writes your activity to Health Connect (Google Fit, Samsung Health, Fitbit, your watch's app),
   and that it's connected in the Health Connect app.
4. Choose goals and tap **Save goals**. They start from tomorrow, so the first possible lock is
   the morning after that.
5. Tap **Preview lock screen** to see the lock for 15 seconds.

## Known limits (option 1: accessibility overlay)

This is deliberately hard to bypass on impulse, but someone determined with physical access still can:

- Turning off the lock service in Accessibility settings while unlocked. While locked, Settings is covered.
- Booting into safe mode, which disables third-party accessibility services.
- Using `adb` from a computer, if USB debugging is on.
- Factory reset.

A stronger version (Device Owner + Lock Task mode) can close most of these. See the project discussion.

## Build

Requirements: JDK 17+, Android SDK (platform 36).

```bash
./gradlew testDebugUnitTest   # rules unit tests
./gradlew assembleDebug       # app/build/outputs/apk/debug/app-debug.apk
```

The lock rules are in `LockRules.kt` with no Android dependencies, and are covered by `LockRulesTest.kt`.

| File | Purpose |
|---|---|
| `LockRules.kt` | When to lock, unlock, and use cheat days (pure logic) |
| `Goals.kt` | Goal types and goal plans (edits apply from tomorrow) |
| `Engine.kt` | Reads Health Connect, applies the rules, saves state |
| `HealthReader.kt` | Health Connect aggregation queries |
| `Scheduler.kt` | 04:00 IST exact alarm, 15-minute re-checks, boot/time-change handling |
| `LockService.kt` | Accessibility service that draws the full-screen lock |
| `MainActivity.kt` | Setup, goals, progress, cheat-day count |
| `Ist.kt` | IST clock (network time where available) |
