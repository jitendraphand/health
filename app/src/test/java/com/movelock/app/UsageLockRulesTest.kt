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

    @Test fun limitEditsApplyFromDayAfterTomorrow() {
        val plans = LimitPlans.withEdit(emptyList(), d, listOf(insta))
        assertTrue(LimitPlans.limitsFor(plans, d.plusDays(1)).isEmpty())
        assertEquals(listOf(insta), LimitPlans.limitsFor(plans, d.plusDays(2)))
        assertEquals(plans, LimitPlans.fromJson(LimitPlans.toJson(plans)))
    }

    // ---- Warning notifications ----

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

    @Test fun countsResumeToPause() {
        val e = listOf(ev(10 * min, "a", UsageEvent.Kind.RESUMED), ev(25 * min, "a", UsageEvent.Kind.PAUSED))
        assertEquals(15 * min, UsageCalc.foregroundMillis(e, 0, 60 * min)["a"])
    }

    @Test fun clipsToWindowAndCountsOpenAppToEnd() {
        val e = listOf(ev(-30 * min, "a", UsageEvent.Kind.RESUMED), ev(50 * min, "b", UsageEvent.Kind.RESUMED))
        val r = UsageCalc.foregroundMillis(e, 0, 60 * min)
        assertEquals(60 * min, r["a"])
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
}
