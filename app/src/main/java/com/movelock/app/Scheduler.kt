package com.movelock.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Scheduling for both locks, so checks still happen in Doze. Each lock has its own alarm:
 * - activity lock: next 04:00 IST when unlocked, every 15 minutes while locked;
 * - usage lock: 22:00 IST (reminder), 22:15 IST (night starts), 03:00 IST (night ends), every 15 minutes in between.
 * A 15-minute WorkManager job runs both as a backup.
 */
object Scheduler {
    private const val WORK_NAME = "movelock-tick"
    val LOCKED_INTERVAL: Duration = Duration.ofMinutes(15)

    fun ensureScheduled(context: Context) {
        val request = PeriodicWorkRequestBuilder<TickWorker>(15, TimeUnit.MINUTES).build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        scheduleNext(context, Store(context).state)
        scheduleUsageNext(context)
    }

    fun scheduleNext(context: Context, state: ActivityLockState) {
        val now = Ist.now()
        val today = now.toLocalDate()
        val next: Instant = when {
            state.locked -> now.toInstant().plus(LOCKED_INTERVAL)
            now.toLocalTime() < ActivityLockRules.CHECK_TIME -> Ist.at(today, ActivityLockRules.CHECK_TIME)
            state.lastCheckDay != today -> now.toInstant().plusSeconds(60)
            else -> Ist.at(today.plusDays(1), ActivityLockRules.CHECK_TIME)
        }
        setAlarm(context, ALARM_ACTIVITY, next)
    }

    /** Usage lock alarm: the next night boundary, or 15 minutes during the night window. */
    fun scheduleUsageNext(context: Context) {
        val now = Ist.now()
        val today = now.toLocalDate()
        val t = now.toLocalTime()
        val next: Instant = when {
            UsageLockRules.nightOf(now.toLocalDateTime()) != null -> {
                val endDay = if (t < UsageLockRules.NIGHT_END) today else today.plusDays(1)
                minOf(now.toInstant().plus(LOCKED_INTERVAL), Ist.at(endDay, UsageLockRules.NIGHT_END).plusSeconds(5))
            }
            // 22:00 reminder ("night lock starts at 10:15 PM"), then 22:15 lock.
            t < UsageLockRules.NIGHT_WARNING -> Ist.at(today, UsageLockRules.NIGHT_WARNING)
            else -> Ist.at(today, UsageLockRules.NIGHT_START)
        }
        setAlarm(context, ALARM_USAGE, next)
    }

    private const val ALARM_ACTIVITY = 0
    private const val ALARM_USAGE = 1

    private fun setAlarm(context: Context, which: Int, next: Instant) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            context, which,
            Intent(context, AlarmReceiver::class.java).putExtra(AlarmReceiver.EXTRA_WHICH, which),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val at = Ist.toDeviceMillis(next)
        if (canScheduleExact(context)) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    fun canScheduleExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
}

private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/** Runs the requested checks and keeps the receiver alive until they finish. */
private fun BroadcastReceiver.tickAsync(context: Context, reason: String, activity: Boolean = true, usage: Boolean = true) {
    val pending = goAsync()
    receiverScope.launch {
        try {
            if (activity) ActivityEngine.tick(context, reason)
            if (usage) UsageEngine.tick(context, reason)
        } finally {
            pending.finish()
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    companion object { const val EXTRA_WHICH = "which" }

    override fun onReceive(context: Context, intent: Intent) {
        val which = intent.getIntExtra(EXTRA_WHICH, 0)
        tickAsync(context, "alarm", activity = which == 0, usage = which == 1)
    }
}

/** Re-arms the schedule after reboot, app update, or a clock/time zone change. */
class SystemEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Scheduler.ensureScheduled(context)
        tickAsync(context, intent.action ?: "system")
    }
}

class TickWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        ActivityEngine.tick(applicationContext, "worker")
        UsageEngine.tick(applicationContext, "worker")
        return Result.success()
    }
}
