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
        DatedPlans.valueFor(plans, date, GoalPlan::from)?.goals ?: emptyList()

    /** Goals in [new] that are looser than [base]: removed, or given a lower target. */
    fun loosenings(base: List<Goal>, new: List<Goal>): List<Goal> {
        val newByType = new.associateBy { it.type }
        return base.filter { b -> newByType[b.type]?.let { it.target < b.target } ?: true }
    }

    /** Adding a goal or raising a target is stricter; removing a goal or lowering a target is looser. */
    val STRICTNESS = object : DatedPlans.Strictness<List<Goal>> {
        override fun strictest(base: List<Goal>, new: List<Goal>): List<Goal> {
            val baseByType = base.associateBy { it.type }
            val merged = new.map { n -> baseByType[n.type]?.takeIf { it.target > n.target } ?: n }
            return (merged + base.filter { b -> new.none { it.type == b.type } }).sortedBy { it.type.ordinal }
        }

        override fun isLooser(base: List<Goal>, new: List<Goal>) = loosenings(base, new).isNotEmpty()
    }

    /** Stricter goals apply today; looser ones after 7 days (see [DatedPlans]). */
    fun withEdit(plans: List<GoalPlan>, today: LocalDate, goals: List<Goal>): List<GoalPlan> =
        DatedPlans.withEdit(plans, today, goals, emptyList(), GoalPlan::from, GoalPlan::goals, ::GoalPlan, STRICTNESS)

    fun pending(plans: List<GoalPlan>, today: LocalDate): GoalPlan? = DatedPlans.pending(plans, today, GoalPlan::from)

    fun normalize(plans: List<GoalPlan>, today: LocalDate): List<GoalPlan> =
        DatedPlans.normalize(plans, today, emptyList(), GoalPlan::from, GoalPlan::goals, ::GoalPlan, STRICTNESS)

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
