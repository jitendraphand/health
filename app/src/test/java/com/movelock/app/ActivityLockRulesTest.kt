package com.movelock.app

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth

class ActivityLockRulesTest {
    private val d = LocalDate.of(2026, 11, 17) // "today"
    private val goals = listOf(Goal(GoalType.STEPS, 8000.0))
    private val plans = listOf(GoalPlan(d.minusDays(10), goals))
    private fun at(date: LocalDate, h: Int, m: Int = 0) = LocalDateTime.of(date, java.time.LocalTime.of(h, m))

    /** Fake Health Connect: steps per date. Dates missing from the map read as "unreadable". */
    private fun eval(now: LocalDateTime, s: ActivityLockState, steps: Map<LocalDate, Double>, p: List<GoalPlan> = plans) =
        runBlocking {
            ActivityLockRules.evaluate(now, s, { GoalPlans.goalsFor(p, it) }) { date, gs ->
                val v = steps[date] ?: return@evaluate false
                gs.all { it.isMet(mapOf(GoalType.STEPS to v)) }
            }
        }

    @Test fun beforeFourAmNothingIsChecked() {
        val s = eval(at(d, 3, 59), ActivityLockState(lastCheckDay = d.minusDays(1)), emptyMap())
        assertFalse(s.locked)
        assertEquals(d.minusDays(1), s.lastCheckDay)
    }

    @Test fun yesterdayMetStaysUnlocked() {
        val s = eval(at(d, 4), ActivityLockState(), mapOf(d.minusDays(1) to 9000.0))
        assertFalse(s.locked)
        assertEquals(d, s.lastCheckDay)
    }

    @Test fun yesterdayMissedLocksUntilTodayMet() {
        var s = eval(at(d, 4), ActivityLockState(), mapOf(d.minusDays(1) to 2000.0, d to 0.0))
        assertTrue(s.locked)
        assertEquals(d, s.lockedOn)
        s = eval(at(d, 9), s, mapOf(d.minusDays(1) to 2000.0, d to 5000.0))
        assertTrue(s.locked)
        s = eval(at(d, 11), s, mapOf(d.minusDays(1) to 2000.0, d to 8000.0))
        assertFalse(s.locked)
        // Once unlocked, it does not re-lock later the same day.
        s = eval(at(d, 15), s, mapOf(d.minusDays(1) to 2000.0, d to 8000.0))
        assertFalse(s.locked)
    }

    @Test fun lateSyncOfYesterdayUnlocks() {
        var s = eval(at(d, 4), ActivityLockState(), mapOf(d.minusDays(1) to 1000.0, d to 0.0))
        assertTrue(s.locked)
        s = eval(at(d, 6), s, mapOf(d.minusDays(1) to 8500.0, d to 0.0))
        assertFalse(s.locked)
    }

    @Test fun unreadableDataLocks() {
        val s = eval(at(d, 4), ActivityLockState(), emptyMap())
        assertTrue(s.locked)
    }

    @Test fun noGoalsNeverLocks() {
        val s = eval(at(d, 4), ActivityLockState(), emptyMap(), p = emptyList())
        assertFalse(s.locked)
    }

    @Test fun goalsStartingTodayDontJudgeYesterday() {
        val s = eval(at(d, 4), ActivityLockState(), emptyMap(), p = listOf(GoalPlan(d, goals)))
        assertFalse(s.locked)
    }

    @Test fun lockCarriesPastMidnightThenRechecks() {
        // Locked on d, never met. At 01:00 on d+1 still locked; at 04:00 checks d (missed) and stays locked.
        var s = eval(at(d, 4), ActivityLockState(), mapOf(d.minusDays(1) to 0.0, d to 0.0))
        val next = d.plusDays(1)
        s = eval(at(next, 1), s, mapOf(d to 100.0, next to 0.0))
        assertTrue(s.locked)
        s = eval(at(next, 4), s, mapOf(d to 100.0, next to 0.0))
        assertTrue(s.locked)
        assertEquals(d, s.lockedOn)
        s = eval(at(next, 18), s, mapOf(d to 100.0, next to 9000.0))
        assertFalse(s.locked)
    }

    @Test fun cheatDaysThreePerCalendarMonth() {
        var s = ActivityLockState(locked = true, lockedOn = d, lastCheckDay = d)
        repeat(3) { i ->
            val day = LocalDate.of(2026, 11, 10 + i)
            s = ActivityLockRules.useCheat(at(day, 10), s.copy(locked = true))!!
            assertFalse(s.locked)
        }
        assertEquals(0, ActivityLockRules.cheatsLeft(s, YearMonth.of(2026, 11)))
        assertNull(ActivityLockRules.useCheat(at(LocalDate.of(2026, 11, 20), 10), s.copy(locked = true)))
        // New month, new allowance.
        assertEquals(3, ActivityLockRules.cheatsLeft(s, YearMonth.of(2026, 12)))
        assertNotNull(ActivityLockRules.useCheat(at(LocalDate.of(2026, 12, 1), 10), s.copy(locked = true)))
    }

    @Test fun cheatNotAllowedWhenUnlocked() {
        assertNull(ActivityLockRules.useCheat(at(d, 10), ActivityLockState(locked = false)))
    }

    @Test fun cheatUsedAfterMidnightCoversThatWholeDay() {
        val next = d.plusDays(1)
        var s = ActivityLockState(locked = true, lockedOn = d, lastCheckDay = d)
        s = ActivityLockRules.useCheat(at(next, 1), s)!!
        s = eval(at(next, 4), s, mapOf(d to 0.0, next to 0.0))
        assertFalse(s.locked)
    }

    // ---- Editing goals: stricter today, looser after 7 days ----

    @Test fun raisingAGoalAppliesToday() {
        val edited = GoalPlans.withEdit(plans, d, listOf(Goal(GoalType.STEPS, 10000.0)))
        assertEquals(8000.0, GoalPlans.goalsFor(edited, d.minusDays(1)).single().target, 0.0) // yesterday unchanged
        assertEquals(10000.0, GoalPlans.goalsFor(edited, d).single().target, 0.0)
        assertNull(GoalPlans.pending(edited, d))
    }

    @Test fun addingAGoalAppliesToday() {
        val edited = GoalPlans.withEdit(plans, d, goals + Goal(GoalType.EXERCISE_MINUTES, 30.0))
        assertEquals(2, GoalPlans.goalsFor(edited, d).size)
        assertNull(GoalPlans.pending(edited, d))
    }

    @Test fun firstGoalsApplyToday() {
        val edited = GoalPlans.withEdit(emptyList(), d, goals)
        assertEquals(goals, GoalPlans.goalsFor(edited, d))
    }

    @Test fun loweringAGoalWaitsSevenDays() {
        val edited = GoalPlans.withEdit(plans, d, listOf(Goal(GoalType.STEPS, 5000.0)))
        assertEquals(8000.0, GoalPlans.goalsFor(edited, d.plusDays(6)).single().target, 0.0)
        assertEquals(5000.0, GoalPlans.goalsFor(edited, d.plusDays(7)).single().target, 0.0)
        assertEquals(d.plusDays(7), GoalPlans.pending(edited, d)!!.from)
        // Once it has taken effect, nothing is waiting.
        assertNull(GoalPlans.pending(edited, d.plusDays(7)))
    }

    @Test fun removingAGoalWaitsSevenDaysButRaisingAnotherAppliesToday() {
        val start = listOf(GoalPlan(d.minusDays(10), listOf(Goal(GoalType.STEPS, 8000.0), Goal(GoalType.FLOORS, 10.0))))
        val edited = GoalPlans.withEdit(start, d, listOf(Goal(GoalType.STEPS, 9000.0)))
        assertEquals(listOf(Goal(GoalType.STEPS, 9000.0), Goal(GoalType.FLOORS, 10.0)), GoalPlans.goalsFor(edited, d))
        assertEquals(listOf(Goal(GoalType.STEPS, 9000.0)), GoalPlans.goalsFor(edited, d.plusDays(7)))
    }

    @Test fun olderPlansWaitingToTightenAreAppliedToday() {
        // Saved by 1.1-1.3, which delayed even stricter goals by 1-2 days.
        val legacy = plans + GoalPlan(d.plusDays(2), listOf(Goal(GoalType.STEPS, 12000.0)))
        val n = GoalPlans.normalize(legacy, d)
        assertEquals(12000.0, GoalPlans.goalsFor(n, d).single().target, 0.0)
        assertEquals(8000.0, GoalPlans.goalsFor(n, d.minusDays(1)).single().target, 0.0)
        assertNull(GoalPlans.pending(n, d))
        // A waiting looser plan stays waiting.
        val loosening = plans + GoalPlan(d.plusDays(2), listOf(Goal(GoalType.STEPS, 1000.0)))
        assertEquals(loosening, GoalPlans.normalize(loosening, d))
    }

    @Test fun goalPlansJsonRoundTrip() {
        val p = listOf(GoalPlan(d, listOf(Goal(GoalType.DISTANCE_KM, 3.5), Goal(GoalType.EXERCISE_MINUTES, 30.0))))
        assertEquals(p, GoalPlans.fromJson(GoalPlans.toJson(p)))
    }
}
