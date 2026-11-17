package com.movelock.app

import android.os.Build
import android.os.SystemClock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * All scheduling is done in Indian Standard Time, regardless of the phone's time zone.
 * IST has no daylight saving, so it is always UTC+05:30.
 */
object Ist {
    val ZONE: ZoneId = ZoneId.of("Asia/Kolkata")

    /**
     * The current instant, preferring network time (Android 13+) so that changing
     * the phone's clock does not move the schedule. Falls back to the device clock.
     */
    fun nowInstant(): Instant {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                return SystemClock.currentNetworkTimeClock().instant()
            } catch (_: Exception) {
                // No network time fix yet; use the device clock.
            }
        }
        return Instant.now()
    }

    fun now(): ZonedDateTime = nowInstant().atZone(ZONE)

    fun today(): LocalDate = now().toLocalDate()

    fun startOf(date: LocalDate): Instant = date.atStartOfDay(ZONE).toInstant()

    fun at(date: LocalDate, time: LocalTime): Instant = ZonedDateTime.of(date, time, ZONE).toInstant()

    /** Converts a trusted instant into a device-clock timestamp for AlarmManager. */
    fun toDeviceMillis(target: Instant): Long {
        val offset = Instant.now().toEpochMilli() - nowInstant().toEpochMilli()
        return target.toEpochMilli() + offset
    }
}
