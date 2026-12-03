package com.movelock.app

import java.time.LocalDate

/**
 * Settings that change over time (activity goals, app limits). Each plan applies from its
 * start date until the next plan starts.
 *
 * Changes never affect today or tomorrow: they apply from the day after tomorrow (IST).
 * A plan already waiting for tomorrow is kept. Editing again only replaces the newest plan.
 */
object DatedPlans {
    const val EFFECT_DELAY_DAYS = 2L

    fun effectiveDate(today: LocalDate): LocalDate = today.plusDays(EFFECT_DELAY_DAYS)

    fun <P> valueFor(plans: List<P>, date: LocalDate, from: (P) -> LocalDate): P? =
        plans.filter { !from(it).isAfter(date) }.maxByOrNull(from)

    fun <P> withEdit(plans: List<P>, today: LocalDate, from: (P) -> LocalDate, make: (LocalDate) -> P): List<P> {
        val start = effectiveDate(today)
        val yesterday = today.minusDays(1)
        val kept = plans.filter { from(it).isBefore(start) }
        // Keep the plan covering yesterday (needed for the daily check) and anything newer.
        val baseline = kept.filter { !from(it).isAfter(yesterday) }.maxByOrNull(from)
        val pruned = kept.filter { baseline == null || !from(it).isBefore(from(baseline)) }
        return (pruned + make(start)).sortedBy(from)
    }
}
