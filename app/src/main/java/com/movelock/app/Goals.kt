package com.movelock.app

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** Physical-activity goal types read from Health Connect. */
enum class GoalType(val label: String, val unit: String, val decimals: Boolean) {
    STEPS("Steps", "steps", false),
    EXERCISE_MINUTES("Exercise", "min", false),
    ACTIVE_CALORIES("Active calories", "kcal", false),
    DISTANCE_KM("Distance", "km", true),
    FLOORS("Floors climbed", "floors", false);

    fun format(value: Double): String =
        if (decimals) String.format(java.util.Locale.US, "%.2f", value)
        else String.format(java.util.Locale.US, "%,d", value.toLong())
}

data class Goal(val type: GoalType, val target: Double) {
    fun isMet(totals: Map<GoalType, Double>): Boolean = (totals[type] ?: 0.0) >= target
}

/** A set of goals that applies from [from] (an IST date) until the next plan starts. */
data class GoalPlan(val from: LocalDate, val goals: List<Goal>)

object GoalPlans {
    /** The goals in force on [date]. Empty if none have been set up for that date. */
    fun goalsFor(plans: List<GoalPlan>, date: LocalDate): List<Goal> =
        plans.filter { !it.from.isAfter(date) }.maxByOrNull { it.from }?.goals ?: emptyList()

    /**
     * Saves new goals. Changes never affect the current IST day: they take effect
     * from tomorrow. Plans no longer needed for yesterday/today are pruned.
     */
    fun withEdit(plans: List<GoalPlan>, today: LocalDate, goals: List<Goal>): List<GoalPlan> {
        val tomorrow = today.plusDays(1)
        val yesterday = today.minusDays(1)
        val kept = plans.filter { it.from.isBefore(tomorrow) }
        // Keep the plan covering yesterday and anything newer than it.
        val baseline = kept.filter { !it.from.isAfter(yesterday) }.maxByOrNull { it.from }
        val pruned = kept.filter { baseline == null || !it.from.isBefore(baseline.from) }
        return (pruned + GoalPlan(tomorrow, goals)).sortedBy { it.from }
    }

    fun toJson(plans: List<GoalPlan>): String = JSONArray().apply {
        plans.forEach { p ->
            put(JSONObject().apply {
                put("from", p.from.toString())
                put("goals", JSONArray().apply {
                    p.goals.forEach { g ->
                        put(JSONObject().put("type", g.type.name).put("target", g.target))
                    }
                })
            })
        }
    }.toString()

    fun fromJson(json: String?): List<GoalPlan> {
        if (json.isNullOrBlank()) return emptyList()
        val arr = JSONArray(json)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val goalsArr = o.getJSONArray("goals")
            GoalPlan(
                LocalDate.parse(o.getString("from")),
                (0 until goalsArr.length()).mapNotNull { j ->
                    val g = goalsArr.getJSONObject(j)
                    runCatching { GoalType.valueOf(g.getString("type")) }.getOrNull()
                        ?.let { Goal(it, g.getDouble("target")) }
                },
            )
        }
    }
}
