package com.dailytally.app

import android.content.Intent
import android.net.Uri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Mass
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.Period
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * Reads exercise, calories burned, steps and weight from Health Connect
 * (where Samsung Health shares its data) and writes weight entries back.
 */
class HealthBridge(private val activity: MainActivity) {

    private val readPermissions = setOf(
        HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class),
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(ExerciseSessionRecord::class),
        HealthPermission.getReadPermission(WeightRecord::class),
    )
    private val writeWeightPermission = HealthPermission.getWritePermission(WeightRecord::class)

    private val client by lazy { HealthConnectClient.getOrCreate(activity) }

    private fun sdkStatus(): String = when (HealthConnectClient.getSdkStatus(activity)) {
        HealthConnectClient.SDK_AVAILABLE -> "available"
        HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> "update_required"
        else -> "unavailable"
    }

    suspend fun handle(action: String, args: JSONObject): String = when (action) {
        "status" -> status()
        "connect" -> connect()
        "readDays" -> readDays(LocalDate.parse(args.getString("start")), LocalDate.parse(args.getString("end")))
        "writeWeight" -> writeWeight(args.getDouble("kg"))
        "openSettings" -> { openHealthConnectSettings(); "{}" }
        else -> throw IllegalArgumentException("Unknown action $action")
    }

    private suspend fun status(): String {
        val st = sdkStatus()
        val granted = if (st == "available") client.permissionController.getGrantedPermissions() else emptySet()
        return JSONObject()
            .put("status", st)
            .put("connected", granted.containsAll(readPermissions))
            .put("someGranted", granted.any { it in readPermissions })
            .put("canWriteWeight", granted.contains(writeWeightPermission))
            .toString()
    }

    private suspend fun connect(): String {
        when (sdkStatus()) {
            "update_required" -> {
                // Health Connect needs installing/updating from the Play Store first.
                val uri = Uri.parse("market://details?id=com.google.android.apps.healthdata&url=healthconnect%3A%2F%2Fonboarding")
                activity.startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage("com.android.vending"))
                return status()
            }
            "unavailable" -> return status()
        }
        activity.askHealthPermissions(readPermissions + writeWeightPermission)
        return status()
    }

    private fun openHealthConnectSettings() {
        activity.startActivity(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS))
    }

    /** One JSON object per local date: activeKcal, totalKcal, steps, exerciseMin, exercises[], weightKg. */
    private suspend fun readDays(startDate: LocalDate, endDate: LocalDate): String {
        val zone = ZoneId.systemDefault()
        val start = startDate.atStartOfDay()
        val end = endDate.plusDays(1).atStartOfDay()
        val out = JSONObject()
        fun day(d: String): JSONObject = out.optJSONObject(d) ?: JSONObject().also { out.put(d, it) }

        val groups = client.aggregateGroupByPeriod(
            AggregateGroupByPeriodRequest(
                metrics = setOf(
                    ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL,
                    TotalCaloriesBurnedRecord.ENERGY_TOTAL,
                    StepsRecord.COUNT_TOTAL,
                    ExerciseSessionRecord.EXERCISE_DURATION_TOTAL,
                ),
                timeRangeFilter = TimeRangeFilter.between(start, end),
                timeRangeSlicer = Period.ofDays(1),
            )
        )
        for (g in groups) {
            val d = g.startTime.toLocalDate().toString()
            val r = g.result
            r[ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL]?.let { day(d).put("activeKcal", it.inKilocalories.roundToInt()) }
            r[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.let { day(d).put("totalKcal", it.inKilocalories.roundToInt()) }
            r[StepsRecord.COUNT_TOTAL]?.let { day(d).put("steps", it) }
            r[ExerciseSessionRecord.EXERCISE_DURATION_TOTAL]?.let { day(d).put("exerciseMin", it.toMinutes()) }
        }

        val sessions = client.readRecords(
            ReadRecordsRequest(ExerciseSessionRecord::class, TimeRangeFilter.between(start, end))
        ).records
        for (s in sessions.sortedBy { it.startTime }) {
            val d = s.startTime.atZone(zone).toLocalDate().toString()
            val list = day(d).optJSONArray("exercises") ?: JSONArray().also { day(d).put("exercises", it) }
            val minutes = java.time.Duration.between(s.startTime, s.endTime).toMinutes()
            list.put(JSONObject().put("name", s.title?.takeIf { it.isNotBlank() } ?: exerciseName(s.exerciseType)).put("min", minutes))
        }

        // Last weight reading of each day wins.
        val weights = client.readRecords(
            ReadRecordsRequest(WeightRecord::class, TimeRangeFilter.between(start, end))
        ).records
        for (w in weights.sortedBy { it.time }) {
            val d = w.time.atZone(zone).toLocalDate().toString()
            day(d).put("weightKg", (w.weight.inKilograms * 10).roundToInt() / 10.0)
        }
        return out.toString()
    }

    private suspend fun writeWeight(kg: Double): String {
        val now = Instant.now()
        client.insertRecords(
            listOf(
                WeightRecord(
                    time = now,
                    zoneOffset = ZoneId.systemDefault().rules.getOffset(now),
                    weight = Mass.kilograms(kg),
                    metadata = Metadata.manualEntry(),
                )
            )
        )
        return "{}"
    }

    private fun exerciseName(type: Int): String = when (type) {
        ExerciseSessionRecord.EXERCISE_TYPE_WALKING -> "Walking"
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING -> "Running"
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL -> "Treadmill"
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING -> "Cycling"
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY -> "Stationary bike"
        ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING -> "Strength training"
        ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING -> "Weightlifting"
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL -> "Swimming"
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER -> "Open-water swim"
        ExerciseSessionRecord.EXERCISE_TYPE_HIKING -> "Hiking"
        ExerciseSessionRecord.EXERCISE_TYPE_YOGA -> "Yoga"
        ExerciseSessionRecord.EXERCISE_TYPE_ELLIPTICAL -> "Elliptical"
        ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE -> "Rowing machine"
        ExerciseSessionRecord.EXERCISE_TYPE_STAIR_CLIMBING -> "Stair climbing"
        ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING -> "HIIT"
        else -> "Workout"
    }
}
