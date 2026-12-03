package com.movelock.app

import android.content.Context
import androidx.core.content.edit
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate

/** Totals read from Health Connect for one IST date (for today: up to [readAt]). */
data class Reading(val date: LocalDate, val totals: Map<GoalType, Double>, val readAt: Instant) {
    fun toJson(): String = JSONObject().apply {
        put("date", date.toString())
        put("readAt", readAt.toEpochMilli())
        put("totals", JSONObject().apply { totals.forEach { (k, v) -> put(k.name, v) } })
    }.toString()

    companion object {
        fun fromJson(json: String?): Reading? = runCatching {
            val o = JSONObject(json!!)
            val t = o.getJSONObject("totals")
            Reading(
                LocalDate.parse(o.getString("date")),
                t.keys().asSequence().mapNotNull { k ->
                    runCatching { GoalType.valueOf(k) }.getOrNull()?.let { it to t.getDouble(k) }
                }.toMap(),
                Instant.ofEpochMilli(o.getLong("readAt")),
            )
        }.getOrNull()
    }
}

class Store(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("movelock", Context.MODE_PRIVATE)

    var plans: List<GoalPlan>
        get() = GoalPlans.normalize(GoalPlans.fromJson(prefs.getString("plans", null)), Ist.today())
        set(value) = prefs.edit { putString("plans", GoalPlans.toJson(value)) }

    var state: ActivityLockState
        get() = ActivityLockState(
            locked = prefs.getBoolean("locked", false),
            lockedOn = prefs.getString("lockedOn", null)?.let(LocalDate::parse),
            lastCheckDay = prefs.getString("lastCheckDay", null)?.let(LocalDate::parse),
            cheatDates = prefs.getStringSet("cheatDates", emptySet())!!.map(LocalDate::parse).toSet(),
        )
        set(s) = prefs.edit(commit = true) {
            putBoolean("locked", s.locked)
            putString("lockedOn", s.lockedOn?.toString())
            putString("lastCheckDay", s.lastCheckDay?.toString())
            putStringSet("cheatDates", s.cheatDates.map(LocalDate::toString).toSet())
        }

    /** Latest reading per date, kept for today and yesterday only. */
    fun reading(date: LocalDate): Reading? =
        Reading.fromJson(prefs.getString("reading_$date", null))?.takeIf { it.date == date }

    fun saveReading(r: Reading) {
        val keep = setOf("reading_${r.date}", "reading_${r.date.minusDays(1)}", "reading_${r.date.plusDays(1)}")
        prefs.edit {
            prefs.all.keys.filter { it.startsWith("reading_") && it !in keep }.forEach { remove(it) }
            putString("reading_${r.date}", r.toJson())
        }
    }

    /** Last Health Connect error, or null if the last read worked. */
    var readError: String?
        get() = prefs.getString("readError", null)
        set(v) = prefs.edit { putString("readError", v) }

    var lastTick: Instant?
        get() = prefs.getLong("lastTick", 0L).takeIf { it > 0 }?.let(Instant::ofEpochMilli)
        set(v) = prefs.edit { putLong("lastTick", v?.toEpochMilli() ?: 0L) }
}
