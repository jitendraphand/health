package com.movelock.app

import android.content.Context
import android.util.Log
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth

/** Runs the lock rules against Health Connect data and applies the result. */
object ActivityEngine {
    private const val TAG = "MoveLock"
    private val mutex = Mutex()

    /** Runs one evaluation. Safe to call from anywhere, any number of times. */
    suspend fun tick(context: Context, reason: String) = mutex.withLock {
        val ctx = context.applicationContext
        val store = Store(ctx)
        val reader = HealthReader(ctx)
        val now = Ist.now()
        val nowInstant = now.toInstant()
        val today = now.toLocalDate()
        val plans = store.plans
        var error: String? = null

        suspend fun read(date: LocalDate, types: Collection<GoalType>): Map<GoalType, Double>? {
            val start = Ist.startOf(date)
            val end = minOf(Ist.startOf(date.plusDays(1)), nowInstant)
            return try {
                if (!reader.isAvailable()) throw IllegalStateException("Health Connect is not available")
                reader.totals(types, start, end).also { store.saveReading(Reading(date, it, nowInstant)) }
            } catch (e: Exception) {
                Log.w(TAG, "Health Connect read failed for $date", e)
                error = e.message ?: e.javaClass.simpleName
                null
            }
        }

        val before = store.state
        val after = ActivityLockRules.evaluate(
            now = now.toLocalDateTime(),
            state = before,
            goalsFor = { GoalPlans.goalsFor(plans, it) },
            isMet = { date, goals ->
                val totals = read(date, goals.map { it.type }.toSet())
                totals != null && goals.all { it.isMet(totals) }
            },
        )

        // Keep today's progress fresh for display even when the rules didn't need it.
        val todayGoals = GoalPlans.goalsFor(plans, today)
        if (todayGoals.isNotEmpty() && store.reading(today)?.readAt?.let { it < nowInstant.minusSeconds(60) } != false) {
            read(today, todayGoals.map { it.type }.toSet())
        }

        store.state = after
        store.readError = error
        store.lastTick = nowInstant
        Log.i(TAG, "tick($reason) locked ${before.locked} -> ${after.locked}")

        Scheduler.scheduleNext(ctx, after)
        LockService.refresh()
        after
    }

    /** Uses a cheat day if possible. Returns true on success. */
    suspend fun useCheat(context: Context): Boolean = mutex.withLock {
        val store = Store(context)
        val updated = ActivityLockRules.useCheat(Ist.now().toLocalDateTime(), store.state) ?: return@withLock false
        store.state = updated
        Scheduler.scheduleNext(context.applicationContext, updated)
        LockService.refresh()
        true
    }

    fun cheatsLeftThisMonth(context: Context): Int =
        ActivityLockRules.cheatsLeft(Store(context).state, YearMonth.from(Ist.today()))

    fun isLocked(context: Context): Boolean = Store(context).state.locked

    fun lastTick(context: Context): Instant? = Store(context).lastTick
}
