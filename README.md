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
- **Goal changes** are blocked while locked. Raising a goal or adding one applies **the same day**.
  Lowering or removing a goal takes **7 days** and needs a typed confirmation sentence. While it waits,
  goals can't be edited, and the screen shows when the change takes effect (date, 12:00 AM IST).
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
- **Limit changes** save straight away (there is no separate Save step) and are blocked while locked.
  Adding an app or lowering its minutes applies **the same day** (time already used today counts).
  Removing an app or raising its minutes takes **7 days** and needs a typed confirmation sentence; the app
  stays listed with the date the change takes effect, and limits can't be edited while it waits.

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
4. Choose goals and tap **Save goals**, and add app limits with **Add app** (saved straight away).
   New goals and limits apply the same day.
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

### Permanent signing key

The key is in `signing/` (`movelock-release.p12`, alias `movelock`, password in `signing/password.txt`).
It's committed on purpose for this personal project, so any machine or CI run can build updates.
Every build, local or CI, is signed with it automatically. Keep a backup copy elsewhere too.

## Build

Requirements: JDK 17+, Android SDK (platform 36).

```bash
./gradlew testDebugUnitTest   # rules unit tests
./gradlew assembleRelease     # app/build/outputs/apk/release/app-release.apk (signed)
```

Both sets of rules have no Android dependencies and are covered by `ActivityLockRulesTest.kt` and `UsageLockRulesTest.kt`.

| File | Purpose |
|---|---|
| `ActivityLockRules.kt` | Activity lock: when to lock, unlock, use cheat days (pure logic) |
| `UsageLockRules.kt` | Usage lock: limits, night window, night cheat days, foreground-time maths (pure logic) |
| `DatedPlans.kt` | Editing rules shared by goals and limits: stricter today, looser after 7 days |
| `LooseningUi.kt` | Typed confirmation and "takes effect on" notice for looser changes |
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
