package com.movelock.app

import java.time.LocalDate

/**
 * Settings that change over time (activity goals, app limits). Each plan applies from its start
 * date (IST, from 00:00) until the next plan starts.
 *
 * Editing rules, the same for goals and limits:
 * - Tightening (stricter) applies the same day.
 * - Loosening applies after [LOOSEN_DELAY_DAYS] days. Until then the stricter of old and new applies.
 * - While a loosening is waiting, no edits are allowed.
 */
object DatedPlans {
    const val LOOSEN_DELAY_DAYS = 7L

    fun loosenDate(today: LocalDate): LocalDate = today.plusDays(LOOSEN_DELAY_DAYS)

    /** Describes what "stricter" means for one kind of setting. */
    interface Strictness<V> {
        /** For each item, the stricter of the two lists. */
        fun strictest(base: V, new: V): V
        /** True if [new] is looser than [base] anywhere. */
        fun isLooser(base: V, new: V): Boolean
    }

    fun <P> valueFor(plans: List<P>, date: LocalDate, from: (P) -> LocalDate): P? =
        plans.filter { !from(it).isAfter(date) }.maxByOrNull(from)

    /** The waiting (future) plan, if any. Only loosenings ever wait. */
    fun <P> pending(plans: List<P>, today: LocalDate, from: (P) -> LocalDate): P? =
        plans.filter { from(it).isAfter(today) }.minByOrNull(from)

    /**
     * Applies an edit made on [today]. Callers must not edit while [pending] is non-null;
     * if they do, the waiting plan is replaced (and the new loosening waits the full delay again).
     */
    fun <P, V> withEdit(
        plans: List<P>,
        today: LocalDate,
        new: V,
        empty: V,
        from: (P) -> LocalDate,
        valueOf: (P) -> V,
        make: (LocalDate, V) -> P,
        rules: Strictness<V>,
    ): List<P> {
        val base = valueFor(plans, today, from)?.let(valueOf) ?: empty
        val strict = rules.strictest(base, new)
        // Keep everything before today: yesterday's plan is still needed for the daily check.
        val earlier = plans.filter { from(it).isBefore(today) }
        val baseline = earlier.maxByOrNull(from)
        val kept = earlier.filter { baseline == null || !from(it).isBefore(from(baseline)) }
        var result = kept + make(today, strict)
        if (rules.isLooser(base, new)) result = result + make(loosenDate(today), new)
        return result.sortedBy(from)
    }

    /**
     * Brings plans saved by older versions (which delayed tightening too) in line with the
     * current rules: a waiting plan that is only stricter than today's applies from today.
     */
    fun <P, V> normalize(
        plans: List<P>,
        today: LocalDate,
        empty: V,
        from: (P) -> LocalDate,
        valueOf: (P) -> V,
        make: (LocalDate, V) -> P,
        rules: Strictness<V>,
    ): List<P> {
        var result = plans
        while (true) {
            val next = pending(result, today, from) ?: return result
            val current = valueFor(result, today, from)?.let(valueOf) ?: empty
            if (rules.isLooser(current, valueOf(next))) return result
            val pulled = make(today, valueOf(next))
            result = (result.filter { it !== next && from(it) != today } + pulled).sortedBy(from)
        }
    }
}
