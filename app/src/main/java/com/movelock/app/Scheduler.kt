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
 * Two layers of scheduling so checks still happen in Doze:
 * - an exact alarm: next 04:00 IST when unlocked, every 15 minutes while locked;
 * - a 15-minute WorkManager job as a backup.
 */
object Scheduler {
    private const val WORK_NAME = "movelock-tick"
    val LOCKED_INTERVAL: Duration = Duration.ofMinutes(15)

    fun ensureScheduled(context: Context) {
        val request = PeriodicWorkRequestBuilder<TickWorker>(15, TimeUnit.MINUTES).build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        scheduleNext(context, Store(context).state)
    }

    fun scheduleNext(context: Context, state: LockState) {
        val now = Ist.now()
        val today = now.toLocalDate()
        val next: Instant = when {
            state.locked -> now.toInstant().plus(LOCKED_INTERVAL)
            now.toLocalTime() < LockRules.CHECK_TIME -> Ist.at(today, LockRules.CHECK_TIME)
            state.lastCheckDay != today -> now.toInstant().plusSeconds(60)
            else -> Ist.at(today.plusDays(1), LockRules.CHECK_TIME)
        }
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(
            context, 0, Intent(context, AlarmReceiver::class.java),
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

/** Runs a tick and keeps the receiver alive until it finishes. */
private fun BroadcastReceiver.tickAsync(context: Context, reason: String) {
    val pending = goAsync()
    receiverScope.launch {
        try {
            Engine.tick(context, reason)
        } finally {
            pending.finish()
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = tickAsync(context, "alarm")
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
        Engine.tick(applicationContext, "worker")
        return Result.success()
    }
}
