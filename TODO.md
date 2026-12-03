# MoveLock: to-do

## Done in 1.1
- [x] Goal changes take effect from the day after tomorrow. A change already waiting for tomorrow is kept.
- [x] App usage lock: per-app daily limits (IST day). Going over locks the phone 10:15 PM–3:00 AM IST
      that night, with only phone calls allowed.
- [x] 3 night cheat days per IST calendar month, separate from the activity cheat days.
- [x] Activity lock and usage lock kept separate: own rules, storage, alarms, cheat days and tests.
- [x] App-limit changes: blocked while locked; apply from the day after tomorrow.

## Done in 1.2
- [x] Warning notifications: 5 minutes left, limit reached, and a 10:00 PM reminder before the night lock.
- [x] Permanent signing key (same key as 1.0/1.1, so no reinstall), kept out of the repo.
- [x] CI: every push to `main` builds a signed APK and publishes it as a GitHub Release.
- [x] Code moved to `main`.

## Done in 1.3
- [x] Fix app usage overcount (Instagram showed 1212 min instead of ~15): an app's time now stops
      as soon as another app opens.
- [x] Looser app limits (remove app / raise minutes) take 7 days and need a typed confirmation.
- [x] Signing key committed in `signing/`, so CI needs no secrets.

## Done in 1.4
- [x] Stricter changes apply the same day: raising or adding a goal; adding an app or lowering its minutes.
- [x] Looser changes take 7 days with a typed confirmation: lowering or removing a goal; removing an app or raising its minutes.
- [x] While a looser change waits, that section can't be edited and shows exactly when it takes effect.
- [x] Settings saved by earlier versions that were only waiting to tighten now apply immediately.

## Done in 1.5
- [x] Fix app usage overcount for real (Instagram showed 1222 min at 22:20): a "closed" event logged
      just after the next app opened was counted from midnight.
- [x] App limits save straight away (no draft, no Save button). Remove and raising minutes go
      straight to the 7-day typed confirmation; the app stays listed with the date it changes.

## Next
- [ ] Feedback from testing on the phone (add items here).
