package com.movelock.app

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.HealthConnectFeatures
import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.FloorsClimbedRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.Instant

class HealthReader(private val context: Context) {

    companion object {
        const val PROVIDER_PACKAGE = "com.google.android.apps.healthdata"

        val READ_PERMISSIONS: Set<String> = setOf(
            HealthPermission.getReadPermission(StepsRecord::class),
            HealthPermission.getReadPermission(ExerciseSessionRecord::class),
            HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class),
            HealthPermission.getReadPermission(DistanceRecord::class),
            HealthPermission.getReadPermission(FloorsClimbedRecord::class),
        )
        const val BACKGROUND_PERMISSION = HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND
    }

    fun sdkStatus(): Int = HealthConnectClient.getSdkStatus(context, PROVIDER_PACKAGE)

    fun isAvailable(): Boolean = sdkStatus() == HealthConnectClient.SDK_AVAILABLE

    private val client by lazy { HealthConnectClient.getOrCreate(context) }

    fun backgroundReadSupported(): Boolean = runCatching {
        client.features.getFeatureStatus(HealthConnectFeatures.FEATURE_READ_HEALTH_DATA_IN_BACKGROUND) ==
            HealthConnectFeatures.FEATURE_STATUS_AVAILABLE
    }.getOrDefault(false)

    /** All permissions this app asks for (background reading only where supported). */
    fun permissionsToRequest(): Set<String> =
        if (backgroundReadSupported()) READ_PERMISSIONS + BACKGROUND_PERMISSION else READ_PERMISSIONS

    suspend fun missingPermissions(): Set<String> {
        val granted = client.permissionController.getGrantedPermissions()
        return permissionsToRequest() - granted
    }

    /** Totals for [types] between [start] and [end]. Throws if Health Connect can't be read. */
    suspend fun totals(types: Collection<GoalType>, start: Instant, end: Instant): Map<GoalType, Double> {
        if (types.isEmpty() || !end.isAfter(start)) return types.associateWith { 0.0 }
        val metrics: Set<AggregateMetric<*>> = types.map { metricFor(it) }.toSet()
        val result = client.aggregate(AggregateRequest(metrics, TimeRangeFilter.between(start, end)))
        return types.associateWith { type ->
            when (type) {
                GoalType.STEPS -> result[StepsRecord.COUNT_TOTAL]?.toDouble()
                GoalType.EXERCISE_MINUTES ->
                    result[ExerciseSessionRecord.EXERCISE_DURATION_TOTAL]?.let { d: Duration -> d.seconds / 60.0 }
                GoalType.ACTIVE_CALORIES -> result[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.inKilocalories
                GoalType.DISTANCE_KM -> result[DistanceRecord.DISTANCE_TOTAL]?.inKilometers
                GoalType.FLOORS -> result[FloorsClimbedRecord.FLOORS_CLIMBED_TOTAL]
            } ?: 0.0
        }
    }

    private fun metricFor(type: GoalType): AggregateMetric<*> = when (type) {
        GoalType.STEPS -> StepsRecord.COUNT_TOTAL
        GoalType.EXERCISE_MINUTES -> ExerciseSessionRecord.EXERCISE_DURATION_TOTAL
        GoalType.ACTIVE_CALORIES -> ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL
        GoalType.DISTANCE_KM -> DistanceRecord.DISTANCE_TOTAL
        GoalType.FLOORS -> FloorsClimbedRecord.FLOORS_CLIMBED_TOTAL
    }
}
