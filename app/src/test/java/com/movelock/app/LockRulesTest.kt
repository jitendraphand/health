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

class LockRulesTest {
    private val d = LocalDate.of(2026, 11, 17) // "today"
    private val goals = listOf(Goal(GoalType.STEPS, 8000.0))
    private val plans = listOf(GoalPlan(d.minusDays(10), goals))
    private fun at(date: LocalDate, h: Int, m: Int = 0) = LocalDateTime.of(date, java.time.LocalTime.of(h, m))

    /** Fake Health Connect: steps per date. Dates missing from the map read as "unreadable". */
    private fun eval(now: LocalDateTime, s: LockState, steps: Map<LocalDate, Double>, p: List<GoalPlan> = plans) =
        runBlocking {
            LockRules.evaluate(now, s, { GoalPlans.goalsFor(p, it) }) { date, gs ->
                val v = steps[date] ?: return@evaluate false
                gs.all { it.isMet(mapOf(GoalType.STEPS to v)) }
            }
        }

    @Test fun beforeFourAmNothingIsChecked() {
        val s = eval(at(d, 3, 59), LockState(lastCheckDay = d.minusDays(1)), emptyMap())
        assertFalse(s.locked)
        assertEquals(d.minusDays(1), s.lastCheckDay)
    }

    @Test fun yesterdayMetStaysUnlocked() {
        val s = eval(at(d, 4), LockState(), mapOf(d.minusDays(1) to 9000.0))
        assertFalse(s.locked)
        assertEquals(d, s.lastCheckDay)
    }

    @Test fun yesterdayMissedLocksUntilTodayMet() {
        var s = eval(at(d, 4), LockState(), mapOf(d.minusDays(1) to 2000.0, d to 0.0))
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
        var s = eval(at(d, 4), LockState(), mapOf(d.minusDays(1) to 1000.0, d to 0.0))
        assertTrue(s.locked)
        s = eval(at(d, 6), s, mapOf(d.minusDays(1) to 8500.0, d to 0.0))
        assertFalse(s.locked)
    }

    @Test fun unreadableDataLocks() {
        val s = eval(at(d, 4), LockState(), emptyMap())
        assertTrue(s.locked)
    }

    @Test fun noGoalsNeverLocks() {
        val s = eval(at(d, 4), LockState(), emptyMap(), p = emptyList())
        assertFalse(s.locked)
    }

    @Test fun goalsStartingTodayDontJudgeYesterday() {
        val s = eval(at(d, 4), LockState(), emptyMap(), p = listOf(GoalPlan(d, goals)))
        assertFalse(s.locked)
    }

    @Test fun lockCarriesPastMidnightThenRechecks() {
        // Locked on d, never met. At 01:00 on d+1 still locked; at 04:00 checks d (missed) and stays locked.
        var s = eval(at(d, 4), LockState(), mapOf(d.minusDays(1) to 0.0, d to 0.0))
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
        var s = LockState(locked = true, lockedOn = d, lastCheckDay = d)
        repeat(3) { i ->
            val day = LocalDate.of(2026, 11, 10 + i)
            s = LockRules.useCheat(at(day, 10), s.copy(locked = true))!!
            assertFalse(s.locked)
        }
        assertEquals(0, LockRules.cheatsLeft(s, YearMonth.of(2026, 11)))
        assertNull(LockRules.useCheat(at(LocalDate.of(2026, 11, 20), 10), s.copy(locked = true)))
        // New month, new allowance.
        assertEquals(3, LockRules.cheatsLeft(s, YearMonth.of(2026, 12)))
        assertNotNull(LockRules.useCheat(at(LocalDate.of(2026, 12, 1), 10), s.copy(locked = true)))
    }

    @Test fun cheatNotAllowedWhenUnlocked() {
        assertNull(LockRules.useCheat(at(d, 10), LockState(locked = false)))
    }

    @Test fun cheatUsedAfterMidnightCoversThatWholeDay() {
        val next = d.plusDays(1)
        var s = LockState(locked = true, lockedOn = d, lastCheckDay = d)
        s = LockRules.useCheat(at(next, 1), s)!!
        s = eval(at(next, 4), s, mapOf(d to 0.0, next to 0.0))
        assertFalse(s.locked)
    }

    @Test fun goalEditsApplyFromTomorrow() {
        val newGoals = listOf(Goal(GoalType.STEPS, 1000.0))
        val edited = GoalPlans.withEdit(plans, d, newGoals)
        assertEquals(goals, GoalPlans.goalsFor(edited, d))
        assertEquals(goals, GoalPlans.goalsFor(edited, d.minusDays(1)))
        assertEquals(newGoals, GoalPlans.goalsFor(edited, d.plusDays(1)))
        // Editing twice the same day replaces the pending plan.
        val again = GoalPlans.withEdit(edited, d, goals)
        assertEquals(goals, GoalPlans.goalsFor(again, d.plusDays(1)))
        assertEquals(2, again.size)
    }

    @Test fun goalPlansJsonRoundTrip() {
        val p = listOf(GoalPlan(d, listOf(Goal(GoalType.DISTANCE_KM, 3.5), Goal(GoalType.EXERCISE_MINUTES, 30.0))))
        assertEquals(p, GoalPlans.fromJson(GoalPlans.toJson(p)))
    }
}
