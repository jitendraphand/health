package com.movelock.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth

class UsageLockRulesTest {
    private val d = LocalDate.of(2026, 12, 3)
    private val insta = AppLimit("com.instagram.android", "Instagram", 45)
    private fun at(date: LocalDate, h: Int, m: Int = 0) = LocalDateTime.of(date, LocalTime.of(h, m))

    @Test fun nightWindowIs2215To0300() {
        assertNull(UsageLockRules.nightOf(at(d, 22, 14)))
        assertEquals(d, UsageLockRules.nightOf(at(d, 22, 15)))
        assertEquals(d, UsageLockRules.nightOf(at(d, 23, 59)))
        assertEquals(d, UsageLockRules.nightOf(at(d.plusDays(1), 2, 59)))
        assertNull(UsageLockRules.nightOf(at(d.plusDays(1), 3, 0)))
        assertNull(UsageLockRules.nightOf(at(d, 12, 0)))
    }

    @Test fun overLimitDuringDayLocksThatNightOnly() {
        val over = UsageLockRules.overLimit(listOf(insta), mapOf(insta.packageName to 50L))
        assertEquals("Instagram", over)
        val s = UsageLockRules.record(UsageLockState(), d, over, d)
        assertFalse(UsageLockRules.isLocked(at(d, 15), s))      // daytime: free
        assertTrue(UsageLockRules.isLocked(at(d, 22, 15), s))   // night starts
        assertTrue(UsageLockRules.isLocked(at(d.plusDays(1), 2, 30), s))
        assertFalse(UsageLockRules.isLocked(at(d.plusDays(1), 3, 0), s))  // night over
        assertFalse(UsageLockRules.isLocked(at(d.plusDays(1), 22, 30), s)) // next night: new day, not over
    }

    @Test fun underLimitNoLock() {
        val over = UsageLockRules.overLimit(listOf(insta), mapOf(insta.packageName to 44L))
        assertNull(over)
        val s = UsageLockRules.record(UsageLockState(), d, over, d)
        assertFalse(UsageLockRules.isLocked(at(d, 23), s))
    }

    @Test fun noLimitsNeverLocks() {
        assertNull(UsageLockRules.overLimit(emptyList(), null))
    }

    @Test fun unreadableUsageCountsAsOver() {
        assertEquals(UsageLockRules.UNREADABLE, UsageLockRules.overLimit(listOf(insta), null))
    }

    @Test fun nightCheatsAreThreePerMonthAndSeparate() {
        var s = UsageLockState()
        for (day in 1..3) {
            val date = LocalDate.of(2026, 12, day)
            s = UsageLockRules.record(s, date, "Instagram", date)
            s = UsageLockRules.useCheat(at(date, 23), s)!!
            assertFalse(UsageLockRules.isLocked(at(date, 23), s))
        }
        val date4 = LocalDate.of(2026, 12, 4)
        s = UsageLockRules.record(s, date4, "Instagram", date4)
        assertNull(UsageLockRules.useCheat(at(date4, 23), s))
        assertEquals(0, UsageLockRules.cheatsLeft(s, YearMonth.of(2026, 12)))
        assertEquals(3, UsageLockRules.cheatsLeft(s, YearMonth.of(2027, 1)))
    }

    @Test fun cheatAfterMidnightCountsForThatNight() {
        var s = UsageLockRules.record(UsageLockState(), d, "Instagram", d)
        s = UsageLockRules.useCheat(at(d.plusDays(1), 1), s)!!
        assertTrue(d in s.cheatNights)
        assertFalse(UsageLockRules.isLocked(at(d.plusDays(1), 2), s))
    }

    @Test fun cheatNotAllowedOutsideLock() {
        assertNull(UsageLockRules.useCheat(at(d, 23), UsageLockState()))
    }

    @Test fun warnsAtFiveMinutesLeftThenOnceAtLimit() {
        val limits = listOf(insta)
        assertTrue(UsageLockRules.usageAlerts(d, limits, mapOf(insta.packageName to 39L), emptySet()).isEmpty())
        val warn = UsageLockRules.usageAlerts(d, limits, mapOf(insta.packageName to 40L), emptySet()).single()
        assertEquals(UsageLockRules.AlertKind.WARNING, warn.kind)
        assertEquals(5L, warn.minutesLeft)
        // Already shown: not repeated.
        assertTrue(UsageLockRules.usageAlerts(d, limits, mapOf(insta.packageName to 42L), setOf(warn.key)).isEmpty())
        val reached = UsageLockRules.usageAlerts(d, limits, mapOf(insta.packageName to 45L), setOf(warn.key)).single()
        assertEquals(UsageLockRules.AlertKind.REACHED, reached.kind)
        assertTrue(UsageLockRules.usageAlerts(d, limits, mapOf(insta.packageName to 60L), setOf(warn.key, reached.key)).isEmpty())
        // Next day: fresh.
        assertEquals(1, UsageLockRules.usageAlerts(d.plusDays(1), limits, mapOf(insta.packageName to 41L), setOf(warn.key)).size)
    }

    @Test fun noFiveMinuteWarningForTinyLimits() {
        val tiny = AppLimit("x", "X", 5)
        assertTrue(UsageLockRules.usageAlerts(d, listOf(tiny), mapOf("x" to 3L), emptySet()).isEmpty())
    }

    @Test fun nightReminderBetween2200And2215Only() {
        val s = UsageLockRules.record(UsageLockState(), d, "Instagram", d)
        assertNull(UsageLockRules.nightSoonAlert(at(d, 21, 59), s, emptySet()))
        val a = UsageLockRules.nightSoonAlert(at(d, 22, 0), s, emptySet())!!
        assertNull(UsageLockRules.nightSoonAlert(at(d, 22, 5), s, setOf(a.key)))
        assertNull(UsageLockRules.nightSoonAlert(at(d, 22, 15), s, emptySet()))
        assertNull(UsageLockRules.nightSoonAlert(at(d, 22, 5), UsageLockState(), emptySet()))
        val cheated = s.copy(cheatNights = setOf(d))
        assertNull(UsageLockRules.nightSoonAlert(at(d, 22, 5), cheated, emptySet()))
    }

    // ---- Foreground time maths ----
    private val min = 60_000L
    private fun ev(t: Long, pkg: String, kind: UsageEvent.Kind, cls: String = "Main") = UsageEvent(t, pkg, cls, kind)

    @Test fun closeLoggedAfterNextAppOpensDoesNotCountFromMidnight() {
        // Seen on a real phone: Instagram showed 1222 min at 22:20. When leaving Instagram, Android
        // logged "launcher opened" a moment before "Instagram closed".
        val e = listOf(
            ev(-60 * min, "launcher", UsageEvent.Kind.RESUMED),
            ev(1200 * min, "launcher", UsageEvent.Kind.PAUSED),
            ev(1200 * min, "insta", UsageEvent.Kind.RESUMED),
            ev(1215 * min, "launcher", UsageEvent.Kind.RESUMED),
            ev(1215 * min, "insta", UsageEvent.Kind.PAUSED),
        )
        val r = UsageCalc.foregroundMillis(e, 0, 1340 * min)
        assertEquals(15 * min, r["insta"])
    }

    @Test fun unmatchedCloseCountsOnlySinceLastAppSwitch() {
        val e = listOf(
            ev(100 * min, "chrome", UsageEvent.Kind.RESUMED),
            ev(110 * min, "chrome", UsageEvent.Kind.PAUSED),
            ev(130 * min, "insta", UsageEvent.Kind.PAUSED),
        )
        assertEquals(20 * min, UsageCalc.foregroundMillis(e, 0, 600 * min)["insta"])
    }

    @Test fun countsResumeToPause() {
        val e = listOf(ev(10 * min, "a", UsageEvent.Kind.RESUMED), ev(25 * min, "a", UsageEvent.Kind.PAUSED))
        assertEquals(15 * min, UsageCalc.foregroundMillis(e, 0, 60 * min)["a"])
    }

    @Test fun clipsToWindowAndCountsOpenAppToEnd() {
        val e = listOf(ev(-30 * min, "a", UsageEvent.Kind.RESUMED), ev(50 * min, "b", UsageEvent.Kind.RESUMED))
        val r = UsageCalc.foregroundMillis(e, 0, 60 * min)
        assertEquals(50 * min, r["a"]) // from the window start until b opened
        assertEquals(10 * min, r["b"])
    }

    @Test fun pauseWithoutResumeCountsFromWindowStart() {
        val e = listOf(ev(5 * min, "a", UsageEvent.Kind.PAUSED))
        assertEquals(5 * min, UsageCalc.foregroundMillis(e, 0, 60 * min)["a"])
    }

    @Test fun screenOffStopsCounting() {
        val e = listOf(ev(0, "a", UsageEvent.Kind.RESUMED), ev(10 * min, "x", UsageEvent.Kind.SCREEN_OFF))
        assertEquals(10 * min, UsageCalc.foregroundMillis(e, 0, 60 * min)["a"])
    }

    @Test fun activitySwitchInsideAppIsContinuous() {
        val e = listOf(
            ev(0, "a", UsageEvent.Kind.RESUMED, "One"),
            ev(5 * min, "a", UsageEvent.Kind.RESUMED, "Two"),
            ev(5 * min, "a", UsageEvent.Kind.PAUSED, "One"),
            ev(20 * min, "a", UsageEvent.Kind.PAUSED, "Two"),
        )
        assertEquals(20 * min, UsageCalc.foregroundMillis(e, 0, 60 * min)["a"])
    }

    @Test fun mismatchedCloseEventStopsAtNextApp() {
        // Bug seen on a real phone: Instagram "opened" as one screen and "closed" as another,
        // so it was counted as open all day (1212 min instead of ~15).
        val e = listOf(
            ev(10 * min, "insta", UsageEvent.Kind.RESUMED, "LauncherAlias"),
            ev(25 * min, "insta", UsageEvent.Kind.PAUSED, "MainActivity"),
            ev(25 * min, "launcher", UsageEvent.Kind.RESUMED, "Home"),
        )
        val r = UsageCalc.foregroundMillis(e, 0, 600 * min)
        assertEquals(15 * min, r["insta"])
    }

    @Test fun missingCloseEventStopsAtNextApp() {
        val e = listOf(
            ev(0, "insta", UsageEvent.Kind.RESUMED),
            ev(20 * min, "chrome", UsageEvent.Kind.RESUMED),
            ev(30 * min, "chrome", UsageEvent.Kind.PAUSED),
        )
        val r = UsageCalc.foregroundMillis(e, 0, 600 * min)
        assertEquals(20 * min, r["insta"])
        assertEquals(10 * min, r["chrome"])
    }

    // ---- Editing limits: stricter today, looser after 7 days ----

    private val yt = AppLimit("com.google.android.youtube", "YouTube", 60)
    private val committedPlans = listOf(LimitPlan(d.minusDays(5), listOf(insta, yt)))

    @Test fun addingAnAppAppliesToday() {
        val tiktok = AppLimit("tiktok", "TikTok", 10)
        val plans = LimitPlans.withEdit(committedPlans, d, listOf(insta, yt, tiktok))
        assertEquals(listOf(insta, yt, tiktok), LimitPlans.limitsFor(plans, d))
        assertEquals(listOf(insta, yt), LimitPlans.limitsFor(plans, d.minusDays(1)))
        assertNull(LimitPlans.pending(plans, d))
    }

    @Test fun loweringMinutesAppliesToday() {
        val plans = LimitPlans.withEdit(committedPlans, d, listOf(insta.copy(minutes = 20), yt))
        assertEquals(20, LimitPlans.limitsFor(plans, d).first().minutes)
        assertNull(LimitPlans.pending(plans, d))
    }

    @Test fun removingAnAppWaitsSevenDays() {
        val plans = LimitPlans.withEdit(committedPlans, d, listOf(insta))
        assertEquals(listOf(insta, yt), LimitPlans.limitsFor(plans, d.plusDays(6)))
        assertEquals(listOf(insta), LimitPlans.limitsFor(plans, d.plusDays(7)))
        assertEquals(d.plusDays(7), LimitPlans.pending(plans, d)!!.from)
    }

    @Test fun raisingMinutesWaitsButLoweringInSameSaveAppliesToday() {
        val edit = listOf(insta.copy(minutes = 90), yt.copy(minutes = 30))
        val plans = LimitPlans.withEdit(committedPlans, d, edit)
        assertEquals(listOf(insta, yt.copy(minutes = 30)), LimitPlans.limitsFor(plans, d))
        assertEquals(edit, LimitPlans.limitsFor(plans, d.plusDays(7)))
    }

    @Test fun sameDayReEditCantSneakALooseningThrough() {
        // Tighten 45 -> 20, then set back to 45 the same day: that's a loosening of today's 20.
        val tighter = LimitPlans.withEdit(committedPlans, d, listOf(insta.copy(minutes = 20), yt))
        val back = LimitPlans.withEdit(tighter, d, listOf(insta, yt))
        assertEquals(20, LimitPlans.limitsFor(back, d).first().minutes)
        assertEquals(45, LimitPlans.limitsFor(back, d.plusDays(7)).first().minutes)
    }

    @Test fun olderLimitPlansWaitingToTightenAreAppliedToday() {
        // The Instagram limit saved with 1.3 was set to start on the day after tomorrow.
        val legacy = listOf(LimitPlan(d.plusDays(2), listOf(insta)))
        val n = LimitPlans.normalize(legacy, d)
        assertEquals(listOf(insta), LimitPlans.limitsFor(n, d))
        assertNull(LimitPlans.pending(n, d))
    }

    @Test fun looseningsDetectsRemovedAndRaised() {
        val l = LimitPlans.loosenings(listOf(insta, yt), listOf(insta.copy(minutes = 50)))
        assertEquals(listOf(insta, yt), l)
        assertTrue(LimitPlans.loosenings(listOf(insta), listOf(insta.copy(minutes = 10), yt)).isEmpty())
    }
}
