package com.movelock.app

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth

data class ActivityLockState(
    val locked: Boolean = false,
    /** IST date on which the current lock started. */
    val lockedOn: LocalDate? = null,
    /** IST date on which the daily "was yesterday met?" check last ran. */
    val lastCheckDay: LocalDate? = null,
    /** IST dates on which a cheat day was used. */
    val cheatDates: Set<LocalDate> = emptySet(),
)

/**
 * The lock rules, with no Android dependencies so they can be unit-tested.
 *
 * - From 04:00 IST each day, check whether all of yesterday's goals were met.
 *   Met: nothing happens. Not met (or data unreadable): the phone locks.
 * - While locked, re-check every 15 minutes. Unlock as soon as all of today's
 *   goals are met, or yesterday's turn out to be met after a late data sync.
 * - A cheat day (3 per IST calendar month) unlocks for the rest of that IST day.
 */
object ActivityLockRules {
    val CHECK_TIME: LocalTime = LocalTime.of(4, 0)
    const val CHEATS_PER_MONTH = 3

    fun cheatsLeft(state: ActivityLockState, month: YearMonth): Int =
        (CHEATS_PER_MONTH - state.cheatDates.count { YearMonth.from(it) == month }).coerceAtLeast(0)

    /**
     * @param isMet returns true only if every goal in the list was met for that IST date
     *   (for today: so far). Must return false if the data cannot be read.
     */
    suspend fun evaluate(
        now: LocalDateTime,
        state: ActivityLockState,
        goalsFor: (LocalDate) -> List<Goal>,
        isMet: suspend (LocalDate, List<Goal>) -> Boolean,
    ): ActivityLockState {
        val today = now.toLocalDate()
        val yesterday = today.minusDays(1)
        val cheatToday = today in state.cheatDates
        var s = state

        // Cached so each date is read from Health Connect at most once per evaluation.
        val metCache = HashMap<LocalDate, Boolean>()
        suspend fun met(date: LocalDate): Boolean {
            val goals = goalsFor(date)
            if (goals.isEmpty()) return false
            return metCache.getOrPut(date) { isMet(date, goals) }
        }

        // Daily check, once per IST day, any time from 04:00 (or as soon as the phone is awake).
        if (!now.toLocalTime().isBefore(CHECK_TIME) && s.lastCheckDay != today) {
            val hasGoals = goalsFor(yesterday).isNotEmpty()
            val lock = hasGoals && !cheatToday && !met(yesterday)
            s = s.copy(
                locked = lock,
                lockedOn = if (lock) (if (s.locked) s.lockedOn ?: today else today) else null,
                lastCheckDay = today,
            )
        }

        if (s.locked) {
            val noGoalsAtAll = goalsFor(today).isEmpty() && goalsFor(yesterday).isEmpty()
            if (cheatToday || noGoalsAtAll || met(today) || met(yesterday)) {
                s = s.copy(locked = false, lockedOn = null)
            }
        }
        return s
    }

    /** Uses a cheat day. Returns null if not locked or none are left this month. */
    fun useCheat(now: LocalDateTime, state: ActivityLockState): ActivityLockState? {
        val today = now.toLocalDate()
        if (!state.locked) return null
        if (cheatsLeft(state, YearMonth.from(today)) <= 0) return null
        // Keep only recent history; older months no longer matter.
        val keepFrom = YearMonth.from(today).minusMonths(1).atDay(1)
        val cheats = state.cheatDates.filter { !it.isBefore(keepFrom) }.toSet() + today
        return state.copy(locked = false, lockedOn = null, cheatDates = cheats)
    }
}
