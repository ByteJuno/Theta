package io.github.bytejuno.thetacore.personal

import android.content.Context
import android.health.connect.*
import android.health.connect.datatypes.*
import android.os.OutcomeReceiver
import androidx.annotation.RequiresApi
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import java.time.Instant
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@RequiresApi(34)
private suspend fun <T> awaitHealth(register: (OutcomeReceiver<T, HealthConnectException>) -> Unit): T =
    suspendCancellableCoroutine { continuation ->
        register(object : OutcomeReceiver<T, HealthConnectException> {
            override fun onResult(result: T) { continuation.resume(result) }
            override fun onError(error: HealthConnectException) { continuation.resumeWithException(error) }
        })
    }

@RequiresApi(34)
internal suspend fun readHealthSummary(app: Context, kind: ActivityKind, start: Long, end: Long): JsonObject {
    val manager = checkNotNull(app.getSystemService(HealthConnectManager::class.java))
    val range = TimeInstantRangeFilter.Builder().setStartTime(Instant.ofEpochMilli(start))
        .setEndTime(Instant.ofEpochMilli(end)).build()

    suspend fun <T : Any> aggregate(metric: AggregationType<T>, field: String, convert: (T) -> Number): JsonObject {
        val request = AggregateRecordsRequest.Builder<T>(range).addAggregationType(metric).build()
        val response = awaitHealth<AggregateRecordsResponse<T>> { manager.aggregate(request, app.mainExecutor, it) }
        val value = response.get(metric)
        return buildJsonObject {
            put("source", "health_connect")
            put("available", value != null)
            if (value != null) put(field, convert(value))
        }
    }

    return when (kind) {
        ActivityKind.STEPS -> aggregate(StepsRecord.STEPS_COUNT_TOTAL, "steps") { it }
        ActivityKind.SLEEP -> aggregate(SleepSessionRecord.SLEEP_DURATION_TOTAL, "sleep_ms") { it }
        ActivityKind.EXERCISE -> aggregate(ExerciseSessionRecord.EXERCISE_DURATION_TOTAL, "exercise_ms") { it }
        ActivityKind.HEART -> aggregate(HeartRateRecord.BPM_AVG, "average_bpm") { it }
        ActivityKind.WEIGHT -> aggregate(WeightRecord.WEIGHT_AVG, "average_kg") { it.inGrams / 1000.0 }
        ActivityKind.OXYGEN -> {
            val request = ReadRecordsRequestUsingFilters.Builder(OxygenSaturationRecord::class.java)
                .setTimeRangeFilter(range).setAscending(false).setPageSize(1).build()
            val response = awaitHealth<ReadRecordsResponse<OxygenSaturationRecord>> {
                manager.readRecords(request, app.mainExecutor, it)
            }
            val latest = response.records.firstOrNull()
            buildJsonObject {
                put("source", "health_connect")
                put("available", latest != null)
                if (latest != null) {
                    put("latest_percent", latest.percentage.value)
                    put("recorded_ms", latest.time.toEpochMilli())
                }
            }
        }
        else -> error("Not a health indicator")
    }
}
