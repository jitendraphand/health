# MoveLock: to-do for the next build (1.1)

## 1. Goal changes take effect from the day after tomorrow
- [ ] `GoalPlans.withEdit`: new plans start at `today + 2` instead of `today + 1`.
- [ ] A plan already scheduled for tomorrow stays as it is. Editing again replaces only the `today + 2` plan.
- [ ] First-time goals also start from the day after tomorrow, so the rule is the same for everyone.
- [ ] Update the wording on the main screen, the save dialog and the README ("applies from <date>").
- [ ] Update the unit tests (`goalEditsApplyFromTomorrow` → day after tomorrow, and the tomorrow plan is kept).

## 2. App-usage limits (new lock trigger)
- [ ] Add a "Usage access" row to Setup. This is Android's special permission for reading app usage time.
- [ ] Add an "App limits" section: pick installed apps and set a daily limit in minutes for each.
- [ ] Count each app's screen time per IST day (00:00–24:00 IST) using Android's usage statistics.
- [ ] Watch usage live through the lock service, which already sees which app is in front, so the lock comes
      within about a minute of crossing the limit, not at the next 15-minute check.
- [ ] Show remaining time per app on the main screen. Optionally warn 5 minutes before a limit.
- [ ] Lock screen: say which app crossed its limit, and how to unlock.
- [ ] Changes to app limits follow the same rules as goals: no edits while locked; changes apply from the
      day after tomorrow.
- [ ] Unit tests for the usage rules, kept in pure logic like `LockRules`.
- [ ] Decide the open questions below before building.

### Open questions on app limits
- [ ] What unlocks the phone after a limit is crossed?
      (a) meeting today's activity goals, (b) nothing until 04:00 IST the next day,
      (c) meeting today's goals *plus* an extra amount, e.g. 2,000 more steps.
- [ ] Can a cheat day lift a usage lock too, sharing the same 3 per month?
- [ ] One limit per app, or also a combined limit (for example, all social apps together)?

## 3. Carried over
- [ ] Permanent signing key so future builds install as updates without losing goals and history.
      The repo is public, so the key must stay out of it.
- [ ] Decide whether this branch is pushed to `main`.
- [ ] Feedback from testing 1.0 on the phone (add items here).
