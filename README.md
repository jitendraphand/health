# MoveLock

A personal Android app with two separate locks:

1. **Activity lock:** locks the phone when yesterday's physical-activity goals (read from Health Connect)
   weren't met, until today's goals are met.
2. **App usage lock:** if any chosen app goes over its daily limit, the phone locks that night
   from 10:15 PM to 3:00 AM IST, with only phone calls allowed.

The two have separate rules, settings, cheat days and code (`ActivityLockRules` / `UsageLockRules`).
If both apply at once, the activity lock is shown, because it's stricter.

## Activity lock rules

- **Goals:** pick any of steps, exercise minutes, active calories, distance (km) and floors climbed.
  *All* selected goals must be met.
- **Daily check:** from **04:00 IST** every day, the app checks **yesterday (00:00–24:00 IST)**.
  - All goals met: nothing happens.
  - Any goal missed, or Health Connect can't be read: **the phone locks**.
- **While locked:** re-checks every **15 minutes** (plus a "Check now" button). It unlocks as soon as
  **all of today's goals** are met, or yesterday's turn out to be met after a late sync from a watch or Fit app.
- **Cheat days:** the lock screen shows **"Use cheat day (N left)"**. You get 3 per IST calendar month.
  Using one unlocks the phone for the rest of that IST day.
- **Goal changes** are blocked while locked. When unlocked, changes apply **from the day after tomorrow**
  (IST), so goals can never be lowered to escape a lock. A change already waiting for tomorrow is kept.
- **IST only:** every date and time is in `Asia/Kolkata`, whatever the phone's time zone. On Android 13+ the
  app uses network time, so changing the phone's clock doesn't move the schedule either.
- **If the phone is off or asleep at 04:00:** the check runs as soon as the phone is awake.
- **No allow-list:** everything is blocked, including incoming calls. The lock screen keeps an
  **Emergency call** button, which opens the phone dialer only. Leaving the dialer brings the lock back.

## App usage lock rules

- **Limits:** pick apps and give each a daily limit in minutes. Time is counted per IST day (00:00–24:00).
- **Going over:** if any app reaches its limit on a day, the phone locks **that night, 10:15 PM–3:00 AM IST**.
  Going over during the night window locks at once. The next day starts fresh.
- **During the night lock:** everything is blocked except **phone calls**. The lock screen's **Phone**
  button opens the dialer, and incoming and ongoing call screens stay usable.
- **Night cheat days:** 3 per IST calendar month, **separate** from the activity cheat days.
  Using one lifts that night's lock.
- **Warnings (notifications):** when an app has 5 minutes left, when it reaches its limit, and at 10:00 PM
  if the night lock is coming. Each is shown once per day.
- **Usage access off:** if usage access is turned off, any day with limits counts as over the limit.
- **Limit changes** follow the goal rules: blocked while locked; apply from the day after tomorrow.

## Install and set up

1. Install the APK (allow "Install unknown apps" for your browser or file manager when asked).
2. Open **MoveLock** and complete every row in **Setup**:
   - **Health Connect:** tap *Grant* and allow all items, including "Access data in the background".
   - **Lock service:** tap *Open settings* → Accessibility → *MoveLock phone lock* → turn on.
     If the switch is greyed out (Android 13+ blocks this for sideloaded apps): Settings → Apps → MoveLock →
     ⋮ (top right) → **Allow restricted settings**, then turn it on.
   - **Usage access** (for app limits): tap *Open settings* and turn on MoveLock.
   - **Notifications** (app-limit warnings): tap *Allow*.
   - **Exact alarms** and **battery optimisation:** tap *Allow*.
3. Make sure something writes your activity to Health Connect (Google Fit, Samsung Health, Fitbit, your watch's app),
   and that it's connected in the Health Connect app.
4. Choose goals and tap **Save goals**, and add app limits and tap **Save limits**.
   Both start from the day after tomorrow.
5. Tap **Preview lock screen** to see the lock for 15 seconds.

## Known limits (option 1: accessibility overlay)

This is deliberately hard to bypass on impulse, but someone determined with physical access still can:

- Turning off the lock service in Accessibility settings while unlocked. While locked, Settings is covered.
- Booting into safe mode, which disables third-party accessibility services.
- Using `adb` from a computer, if USB debugging is on.
- Factory reset.

A stronger version (Device Owner + Lock Task mode) can close most of these. See the project discussion.

## Getting new versions

Every push to `main` runs the tests and builds an APK signed with the permanent MoveLock key
(`.github/workflows/release.yml`). Download it from the repository's **Releases** page. It installs
over earlier versions as an update, keeping your goals, limits and cheat-day history.

### Permanent signing key (one-time setup)

The key is not in this repository (it's public). CI needs two repository secrets,
set in GitHub → this repo → Settings → Secrets and variables → Actions → New repository secret:

| Secret | Value |
|---|---|
| `MOVELOCK_KEYSTORE_B64` | contents of `movelock-release.p12.base64.txt` |
| `MOVELOCK_KEYSTORE_PASSWORD` | contents of `password.txt` |

Keep `movelock-release.p12` and its password somewhere safe (for example a password manager).
If the key is lost, the next build can't update the installed app: it has to be uninstalled first, losing its data.

To build signed locally:

```bash
export MOVELOCK_KEYSTORE=/path/to/movelock-release.p12
export MOVELOCK_KEYSTORE_PASSWORD=...
./gradlew assembleRelease     # app/build/outputs/apk/release/app-release.apk
```

## Build

Requirements: JDK 17+, Android SDK (platform 36).

```bash
./gradlew testDebugUnitTest   # rules unit tests
./gradlew assembleDebug       # app/build/outputs/apk/debug/app-debug.apk
```

Both sets of rules have no Android dependencies and are covered by `ActivityLockRulesTest.kt` and `UsageLockRulesTest.kt`.

| File | Purpose |
|---|---|
| `ActivityLockRules.kt` | Activity lock: when to lock, unlock, use cheat days (pure logic) |
| `UsageLockRules.kt` | Usage lock: limits, night window, night cheat days, foreground-time maths (pure logic) |
| `DatedPlans.kt` | Settings changes apply from the day after tomorrow |
| `Goals.kt` | Goal types and goal plans |
| `ActivityEngine.kt` | Reads Health Connect, applies the activity rules |
| `UsageEngine.kt` | Reads app usage, applies the usage rules (separate storage) |
| `AppLimitsSection.kt` | App limits part of the main screen |
| `HealthReader.kt` | Health Connect aggregation queries |
| `Scheduler.kt` | Separate alarms per lock (04:00; 22:15/03:00 IST), 15-minute re-checks, boot/time-change handling |
| `Notifier.kt` | App-limit warning notifications |
| `LockService.kt` | Accessibility service that draws the full-screen lock in activity or night mode |
| `MainActivity.kt` | Setup, goals, progress, cheat-day count |
| `Ist.kt` | IST clock (network time where available) |
