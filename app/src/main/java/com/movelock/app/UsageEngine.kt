package com.movelock.app

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth

/** Storage for the app-usage lock only (separate file from the activity lock). */
class UsageStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("movelock_usage", Context.MODE_PRIVATE)

    var plans: List<LimitPlan>
        get() = LimitPlans.normalize(LimitPlans.fromJson(prefs.getString("plans", null)), Ist.today())
        set(v) = prefs.edit { putString("plans", LimitPlans.toJson(v)) }

    var state: UsageLockState
        get() = UsageLockState(
            exceededDays = prefs.getStringSet("exceededDays", emptySet())!!.map(LocalDate::parse).toSet(),
            exceededBy = runCatching {
                val o = JSONObject(prefs.getString("exceededBy", "{}")!!)
                o.keys().asSequence().associate { LocalDate.parse(it) to o.getString(it) }
            }.getOrDefault(emptyMap()),
            cheatNights = prefs.getStringSet("cheatNights", emptySet())!!.map(LocalDate::parse).toSet(),
        )
        set(s) = prefs.edit(commit = true) {
            putStringSet("exceededDays", s.exceededDays.map(LocalDate::toString).toSet())
            putString("exceededBy", JSONObject().apply { s.exceededBy.forEach { (k, v) -> put(k.toString(), v) } }.toString())
            putStringSet("cheatNights", s.cheatNights.map(LocalDate::toString).toSet())
        }

    /** Keys of alerts already shown (see [UsageLockRules.Alert]); only the last few days are kept. */
    var sentAlerts: Set<String>
        get() = prefs.getStringSet("sentAlerts", emptySet())!!
        set(v) {
            val keepFrom = Ist.today().minusDays(2)
            val kept = v.filter { k -> runCatching { !LocalDate.parse(k.substringBefore('|')).isBefore(keepFrom) }.getOrDefault(false) }
            prefs.edit { putStringSet("sentAlerts", kept.toSet()) }
        }

    /** Today's minutes per package, for display. */
    var todayUsage: Pair<LocalDate, Map<String, Long>>?
        get() = runCatching {
            val o = JSONObject(prefs.getString("todayUsage", null)!!)
            val m = o.getJSONObject("minutes")
            LocalDate.parse(o.getString("date")) to m.keys().asSequence().associateWith { m.getLong(it) }
        }.getOrNull()
        set(v) = prefs.edit {
            putString("todayUsage", v?.let { (d, m) ->
                JSONObject().put("date", d.toString()).put("minutes", JSONObject(m as Map<*, *>)).toString()
            })
        }
}

/** Reads per-app foreground time from Android's usage statistics. */
class UsageReader(private val context: Context) {

    fun hasAccess(): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        @Suppress("DEPRECATION")
        val mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** Minutes in the foreground per package for an IST [day] (up to now for today); null if unreadable. */
    fun minutesFor(day: LocalDate): Map<String, Long>? {
        if (!hasAccess()) return null
        val start = Ist.startOf(day).toEpochMilli()
        val end = minOf(Ist.startOf(day.plusDays(1)).toEpochMilli(), Ist.nowInstant().toEpochMilli())
        // UsageStatsManager works in device-clock time; shift if the device clock differs from network time.
        val shift = Ist.toDeviceMillis(java.time.Instant.ofEpochMilli(0))
        val usm = context.getSystemService(UsageStatsManager::class.java) ?: return null
        // Look back 3 hours so apps already open at midnight are seen.
        val raw = runCatching { usm.queryEvents(start + shift - 3 * 3600_000L, end + shift) }.getOrNull() ?: return null
        val events = ArrayList<UsageEvent>()
        val e = UsageEvents.Event()
        while (raw.hasNextEvent()) {
            raw.getNextEvent(e)
            val kind = when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> UsageEvent.Kind.RESUMED
                UsageEvents.Event.ACTIVITY_PAUSED -> UsageEvent.Kind.PAUSED
                UsageEvents.Event.SCREEN_NON_INTERACTIVE, UsageEvents.Event.DEVICE_SHUTDOWN -> UsageEvent.Kind.SCREEN_OFF
                else -> null
            } ?: continue
            events += UsageEvent(e.timeStamp - shift, e.packageName, e.className, kind)
        }
        return UsageCalc.foregroundMillis(events, start, end).mapValues { it.value / 60_000L }
    }
}

/** Applies the app-usage rules. Independent of [ActivityEngine]. */
object UsageEngine {
    private const val TAG = "MoveLock"
    private val mutex = Mutex()

    suspend fun tick(context: Context, reason: String) = mutex.withLock {
        val ctx = context.applicationContext
        val store = UsageStore(ctx)
        val reader = UsageReader(ctx)
        val now = Ist.now().toLocalDateTime()
        val today = now.toLocalDate()
        val plans = store.plans
        var s = store.state

        // Today: always (for display, and a breach today locks tonight).
        // A one-off read failure is skipped; only usage access being off counts as over the limit.
        val access = reader.hasAccess()
        val todayMinutes = runCatching { reader.minutesFor(today) }.getOrNull()
        if (todayMinutes != null) store.todayUsage = today to todayMinutes
        if (todayMinutes != null || !access) {
            s = UsageLockRules.record(s, today, UsageLockRules.overLimit(LimitPlans.limitsFor(plans, today), todayMinutes), today)
        }

        // Before 03:00 the current night belongs to yesterday: make sure yesterday was recorded,
        // e.g. if the phone was off during the evening.
        val night = UsageLockRules.nightOf(now)
        if (night != null && night != today && night !in s.exceededDays) {
            val m = runCatching { reader.minutesFor(night) }.getOrNull()
            if (m != null || !access) {
                s = UsageLockRules.record(s, night, UsageLockRules.overLimit(LimitPlans.limitsFor(plans, night), m), today)
            }
        }

        store.state = s

        // Warning notifications (shown once each).
        val sent = store.sentAlerts
        val alerts = buildList {
            if (todayMinutes != null) addAll(UsageLockRules.usageAlerts(today, LimitPlans.limitsFor(plans, today), todayMinutes, sent))
            UsageLockRules.nightSoonAlert(now, s, sent)?.let(::add)
        }
        if (alerts.isNotEmpty()) {
            alerts.forEach { Notifier.show(ctx, it) }
            store.sentAlerts = sent + alerts.map { it.key }
        }

        Log.i(TAG, "usage tick($reason) lockedNow=${UsageLockRules.isLocked(now, s)}")
        Scheduler.scheduleUsageNext(ctx)
        LockService.refresh()
        s
    }

    suspend fun useCheat(context: Context): Boolean = mutex.withLock {
        val store = UsageStore(context)
        val updated = UsageLockRules.useCheat(Ist.now().toLocalDateTime(), store.state) ?: return@withLock false
        store.state = updated
        LockService.refresh()
        true
    }

    fun isLocked(context: Context): Boolean =
        UsageLockRules.isLocked(Ist.now().toLocalDateTime(), UsageStore(context).state)

    fun cheatsLeftThisMonth(context: Context): Int {
        val now = Ist.now().toLocalDateTime()
        val month = YearMonth.from(UsageLockRules.nightOf(now) ?: now.toLocalDate())
        return UsageLockRules.cheatsLeft(UsageStore(context).state, month)
    }
}
