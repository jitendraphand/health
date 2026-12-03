package com.movelock.app

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth

/*
 * App-usage lock. Completely separate from the activity lock: its own limits, state,
 * cheat days and rules. Nothing here reads activity goals, and the activity rules never read this.
 *
 * - Each chosen app has a daily limit in minutes, counted per IST day (00:00-24:00).
 * - If any app goes over its limit on day D, the phone is locked on the night of D,
 *   from 22:15 IST to 03:00 IST on D+1. Only phone calls work during that time.
 * - Going over during the night window (22:15-24:00) locks at once until 03:00.
 * - 3 night-lock cheat days per IST calendar month, separate from the activity cheat days.
 */

data class AppLimit(val packageName: String, val label: String, val minutes: Int)

data class LimitPlan(val from: LocalDate, val limits: List<AppLimit>)

object LimitPlans {
    fun limitsFor(plans: List<LimitPlan>, date: LocalDate): List<AppLimit> =
        DatedPlans.valueFor(plans, date, LimitPlan::from)?.limits ?: emptyList()

    /** Loosening a limit (removing an app or raising its minutes) waits this many days. */
    const val LOOSEN_DELAY_DAYS = 7L

    fun loosenDate(today: LocalDate): LocalDate = today.plusDays(LOOSEN_DELAY_DAYS)

    /** The limits already committed: in force today or starting tomorrow. Loosening is measured against these. */
    fun committed(plans: List<LimitPlan>, today: LocalDate): List<AppLimit> = limitsFor(plans, today.plusDays(1))

    /** Apps in [new] that are looser than [base]: removed, or given more minutes. */
    fun loosenings(base: List<AppLimit>, new: List<AppLimit>): List<AppLimit> {
        val newByPkg = new.associateBy { it.packageName }
        return base.filter { b -> newByPkg[b.packageName]?.let { it.minutes > b.minutes } ?: true }
    }

    /** For each app, the stricter of the two: every app in either list, with the lower limit. */
    fun strictest(base: List<AppLimit>, new: List<AppLimit>): List<AppLimit> {
        val baseByPkg = base.associateBy { it.packageName }
        val merged = new.map { n -> baseByPkg[n.packageName]?.takeIf { it.minutes < n.minutes } ?: n }
        return merged + base.filter { b -> new.none { it.packageName == b.packageName } }
    }

    /**
     * Saves new limits. Tighter limits (new apps, fewer minutes) apply from the day after tomorrow.
     * Looser limits (removed apps, more minutes) only apply after [LOOSEN_DELAY_DAYS] days; until then
     * the stricter of old and new applies.
     */
    fun withEdit(plans: List<LimitPlan>, today: LocalDate, limits: List<AppLimit>): List<LimitPlan> {
        val base = committed(plans, today)
        val strict = strictest(base, limits)
        val result = DatedPlans.withEdit(plans, today, LimitPlan::from) { LimitPlan(it, strict) }
        return if (loosenings(base, limits).isEmpty()) result
        else (result + LimitPlan(loosenDate(today), limits)).sortedBy { it.from }
    }

    fun toJson(plans: List<LimitPlan>): String = JSONArray().apply {
        plans.forEach { p ->
            put(JSONObject().apply {
                put("from", p.from.toString())
                put("limits", JSONArray().apply {
                    p.limits.forEach {
                        put(JSONObject().put("pkg", it.packageName).put("label", it.label).put("minutes", it.minutes))
                    }
                })
            })
        }
    }.toString()

    fun fromJson(json: String?): List<LimitPlan> {
        if (json.isNullOrBlank()) return emptyList()
        val arr = JSONArray(json)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val l = o.getJSONArray("limits")
            LimitPlan(
                LocalDate.parse(o.getString("from")),
                (0 until l.length()).map { j ->
                    val a = l.getJSONObject(j)
                    AppLimit(a.getString("pkg"), a.getString("label"), a.getInt("minutes"))
                },
            )
        }
    }
}

/** One app going to the foreground or background, as reported by Android's usage statistics. */
data class UsageEvent(val timeMs: Long, val packageName: String, val className: String?, val kind: Kind) {
    enum class Kind { RESUMED, PAUSED, SCREEN_OFF }
}

object UsageCalc {
    /**
     * Foreground time per app between [startMs] and [endMs]. [events] must be in time order and
     * may start before [startMs] (to know what was already open at the start).
     */
    fun foregroundMillis(events: List<UsageEvent>, startMs: Long, endMs: Long): Map<String, Long> {
        val totals = HashMap<String, Long>()
        val openSince = HashMap<String, Long>() // package -> time its first activity resumed
        val openActivities = HashMap<String, MutableSet<String>>()

        fun close(pkg: String, at: Long) {
            val since = openSince.remove(pkg) ?: return
            val from = maxOf(since, startMs)
            val to = minOf(at, endMs)
            if (to > from) totals[pkg] = (totals[pkg] ?: 0L) + (to - from)
        }

        for (e in events) {
            if (e.timeMs > endMs) break
            when (e.kind) {
                UsageEvent.Kind.RESUMED -> {
                    // Only one app is on screen at a time: another app opening ends every other
                    // app's time, even if its "closed" event was missing or named a different screen.
                    openSince.keys.filter { it != e.packageName }.forEach { close(it, e.timeMs) }
                    openActivities.keys.retainAll(setOf(e.packageName))
                    val set = openActivities.getOrPut(e.packageName) { mutableSetOf() }
                    set += e.className ?: ""
                    openSince.putIfAbsent(e.packageName, e.timeMs)
                }
                UsageEvent.Kind.PAUSED -> {
                    val set = openActivities[e.packageName]
                    if (set == null || set.isEmpty()) {
                        // Opened before our first event: count from the window start.
                        if (e.timeMs > startMs) {
                            totals[e.packageName] = (totals[e.packageName] ?: 0L) + (minOf(e.timeMs, endMs) - startMs)
                        }
                        continue
                    }
                    set -= e.className ?: ""
                    if (set.isEmpty()) close(e.packageName, e.timeMs)
                }
                UsageEvent.Kind.SCREEN_OFF -> {
                    openSince.keys.toList().forEach { close(it, e.timeMs) }
                    openActivities.clear()
                }
            }
        }
        openSince.keys.toList().forEach { close(it, endMs) }
        return totals
    }
}

data class UsageLockState(
    /** IST days on which some app went over its limit (each locks the night of that day). */
    val exceededDays: Set<LocalDate> = emptySet(),
    /** Label of the first app that went over, per day, for the lock screen. */
    val exceededBy: Map<LocalDate, String> = emptyMap(),
    /** Nights (by their start date) on which a night cheat day was used. */
    val cheatNights: Set<LocalDate> = emptySet(),
)

object UsageLockRules {
    val NIGHT_START: LocalTime = LocalTime.of(22, 15)
    val NIGHT_END: LocalTime = LocalTime.of(3, 0)
    const val CHEATS_PER_MONTH = 3

    /** Label used when usage can't be read (usage access turned off). Treated as over the limit. */
    const val UNREADABLE = "Usage access is off"

    /** The day whose night window contains [now], or null outside 22:15-03:00. */
    fun nightOf(now: LocalDateTime): LocalDate? = when {
        !now.toLocalTime().isBefore(NIGHT_START) -> now.toLocalDate()
        now.toLocalTime().isBefore(NIGHT_END) -> now.toLocalDate().minusDays(1)
        else -> null
    }

    fun isLocked(now: LocalDateTime, s: UsageLockState): Boolean {
        val night = nightOf(now) ?: return false
        return night in s.exceededDays && night !in s.cheatNights
    }

    fun cheatsLeft(s: UsageLockState, month: YearMonth): Int =
        (CHEATS_PER_MONTH - s.cheatNights.count { YearMonth.from(it) == month }).coerceAtLeast(0)

    /**
     * Records whether any app went over its limit on [day].
     * @param usageMinutes minutes per package for [day], or null if usage can't be read.
     * @return the app that went over first (by limit order), or null if none.
     */
    fun overLimit(limits: List<AppLimit>, usageMinutes: Map<String, Long>?): String? {
        if (limits.isEmpty()) return null
        if (usageMinutes == null) return UNREADABLE
        return limits.firstOrNull { (usageMinutes[it.packageName] ?: 0L) >= it.minutes }?.label
    }

    /** Updates the state with what's known about [day]'s usage. Exceeding is never undone for a day. */
    fun record(s: UsageLockState, day: LocalDate, overBy: String?, today: LocalDate): UsageLockState {
        val keepFrom = today.minusDays(40)
        var days = s.exceededDays.filter { !it.isBefore(keepFrom) }.toSet()
        var by = s.exceededBy.filterKeys { !it.isBefore(keepFrom) }
        if (overBy != null && day !in days) {
            days = days + day
            by = by + (day to overBy)
        }
        return s.copy(exceededDays = days, exceededBy = by)
    }

    // ---- Warning notifications ----

    const val WARN_MINUTES_LEFT = 5L
    val NIGHT_WARNING: LocalTime = LocalTime.of(22, 0)

    enum class AlertKind { WARNING, REACHED, NIGHT_SOON }

    /** [key] is unique per day and event, so each alert is shown once. */
    data class Alert(val key: String, val kind: AlertKind, val label: String, val minutesLeft: Long = 0)

    /**
     * Alerts not yet shown for [day]: a warning when an app has [WARN_MINUTES_LEFT] or fewer minutes left,
     * and a notice when it reaches its limit (which replaces the warning).
     */
    fun usageAlerts(day: LocalDate, limits: List<AppLimit>, usageMinutes: Map<String, Long>, sent: Set<String>): List<Alert> =
        limits.mapNotNull { l ->
            val used = usageMinutes[l.packageName] ?: 0L
            val left = l.minutes - used
            when {
                left <= 0 -> Alert("$day|${l.packageName}|reached", AlertKind.REACHED, l.label)
                l.minutes > WARN_MINUTES_LEFT && left <= WARN_MINUTES_LEFT ->
                    Alert("$day|${l.packageName}|warn", AlertKind.WARNING, l.label, left)
                else -> null
            }
        }.filter { it.key !in sent }

    /** From 22:00 to 22:15 IST, a reminder that tonight's lock is about to start. */
    fun nightSoonAlert(now: LocalDateTime, s: UsageLockState, sent: Set<String>): Alert? {
        val t = now.toLocalTime()
        if (t.isBefore(NIGHT_WARNING) || !t.isBefore(NIGHT_START)) return null
        val today = now.toLocalDate()
        if (today !in s.exceededDays || today in s.cheatNights) return null
        val key = "$today|night"
        return if (key in sent) null else Alert(key, AlertKind.NIGHT_SOON, s.exceededBy[today] ?: "")
    }

    /** Uses a night cheat day for the current night. Null if not locked or none left. */
    fun useCheat(now: LocalDateTime, s: UsageLockState): UsageLockState? {
        if (!isLocked(now, s)) return null
        val night = nightOf(now)!!
        if (cheatsLeft(s, YearMonth.from(night)) <= 0) return null
        val keepFrom = YearMonth.from(night).minusMonths(1).atDay(1)
        return s.copy(cheatNights = s.cheatNights.filter { !it.isBefore(keepFrom) }.toSet() + night)
    }
}
