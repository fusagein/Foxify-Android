package app.foxify.vpn.data

import app.foxify.vpn.model.UsageBarPoint
import app.foxify.vpn.model.UsageSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Records real tunnel byte deltas reported by libbox (`uplinkTotal + downlinkTotal`)
 * into local daily/hourly buckets.
 *
 * Uses `java.util.Calendar` + `TimeZone` (API 1+) instead of `java.time.*` (API 26+) so
 * Android 7.0–7.1 (API 24–25) never hits `NoClassDefFoundError` without desugaring.
 *
 * Explicitly local-only: these approximate counters reflect bytes observed by the
 * Foxify Android VpnService on this device and are distinct from any server-side
 * Mozilla account quota.
 */
class UsageTracker(
    private val storageFile: File,
    private val timeZone: TimeZone = TimeZone.getDefault()
) {
    @Serializable
    private data class PersistedUsage(
        val totalBytesAllTime: Long = 0L,
        val dailyBytes: Map<String, Long> = emptyMap(),
        val hourlyBytesToday: Map<Int, Long> = emptyMap(),
        val hourlyDateIso: String = ""
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()
    private var state: PersistedUsage = loadFromDisk()

    private var lastSessionId: Long = -1L
    private var lastObservedSessionTotal: Long = 0L

    private val _summary = MutableStateFlow(computeSummary(state, System.currentTimeMillis()))
    val summary: StateFlow<UsageSummary> = _summary.asStateFlow()

    private fun loadFromDisk(): PersistedUsage {
        if (!storageFile.exists()) return PersistedUsage()
        return try {
            json.decodeFromString<PersistedUsage>(storageFile.readText())
        } catch (_: Exception) {
            PersistedUsage()
        }
    }

    private fun saveToDisk(snapshot: PersistedUsage) {
        try {
            storageFile.parentFile?.mkdirs()
            storageFile.writeText(json.encodeToString(snapshot))
        } catch (_: Exception) {
            // Non-fatal persistence failure
        }
    }

    /**
     * Records cumulative bytes (`uplinkTotal + downlinkTotal`) for a specific tunnel session
     * (`connectedSinceEpochMs`). Resets baseline cleanly when a new session starts or when
     * sing-box reloads so bytes are never negative or double-counted.
     */
    fun onSessionTotals(
        sessionId: Long,
        uplinkTotalBytes: Long,
        downlinkTotalBytes: Long,
        nowEpochMs: Long = System.currentTimeMillis()
    ) {
        val combined = (uplinkTotalBytes.coerceAtLeast(0L)) + (downlinkTotalBytes.coerceAtLeast(0L))
        synchronized(lock) {
            if (sessionId != lastSessionId || combined < lastObservedSessionTotal) {
                lastSessionId = sessionId
                lastObservedSessionTotal = 0L
            }
            val delta = combined - lastObservedSessionTotal
            if (delta <= 0L) return
            lastObservedSessionTotal = combined

            val cal = calendarAt(nowEpochMs)
            val todayIso = formatIsoDate(cal)
            val hourBucket = cal.get(Calendar.HOUR_OF_DAY) / 3 // Eight 3-hour buckets (0..7) for Day view

            val updatedDaily = state.dailyBytes.toMutableMap()
            updatedDaily[todayIso] = (updatedDaily[todayIso] ?: 0L) + delta
            // Prune entries older than 65 days to keep file compact
            val cutoffCal = (cal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -65) }
            val cutoffIso = formatIsoDate(cutoffCal)
            updatedDaily.keys.removeAll { it < cutoffIso }

            val baseHourly = if (state.hourlyDateIso == todayIso) {
                state.hourlyBytesToday.toMutableMap()
            } else {
                mutableMapOf()
            }
            baseHourly[hourBucket] = (baseHourly[hourBucket] ?: 0L) + delta

            state = state.copy(
                totalBytesAllTime = state.totalBytesAllTime + delta,
                dailyBytes = updatedDaily,
                hourlyBytesToday = baseHourly,
                hourlyDateIso = todayIso
            )
            saveToDisk(state)
            _summary.value = computeSummary(state, nowEpochMs)
        }
    }

    fun resetSessionBaseline() {
        synchronized(lock) {
            lastSessionId = -1L
            lastObservedSessionTotal = 0L
        }
    }

    fun refreshForCurrentDate(nowEpochMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            _summary.value = computeSummary(state, nowEpochMs)
        }
    }

    fun clearAll() {
        synchronized(lock) {
            state = PersistedUsage()
            lastSessionId = -1L
            lastObservedSessionTotal = 0L
            if (storageFile.exists()) storageFile.delete()
            _summary.value = computeSummary(state, System.currentTimeMillis())
        }
    }

    private fun computeSummary(data: PersistedUsage, nowEpochMs: Long): UsageSummary {
        val baseCal = calendarAt(nowEpochMs)
        val todayIso = formatIsoDate(baseCal)
        val todayBytes = data.dailyBytes[todayIso] ?: 0L

        val enWeekdayFormat = SimpleDateFormat("EEE", Locale.ENGLISH).apply {
            timeZone = this@UsageTracker.timeZone
        }

        var weekBytes = 0L
        val weekBars = mutableListOf<UsageBarPoint>()
        for (offset in 6 downTo 0) {
            val dCal = (baseCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -offset) }
            val dIso = formatIsoDate(dCal)
            val b = data.dailyBytes[dIso] ?: 0L
            weekBytes += b
            val enLabel = enWeekdayFormat.format(dCal.time)
            val faLabel = persianWeekdayShort(isoDayOfWeek(dCal.get(Calendar.DAY_OF_WEEK)))
            weekBars.add(
                UsageBarPoint(
                    labelEn = enLabel,
                    labelFa = faLabel,
                    bytes = b,
                    isCurrent = offset == 0
                )
            )
        }

        var monthBytes = 0L
        for (offset in 29 downTo 0) {
            val dCal = (baseCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -offset) }
            monthBytes += data.dailyBytes[formatIsoDate(dCal)] ?: 0L
        }

        // Six 5-day buckets covering the last 30 days for Month chart
        val monthBars = mutableListOf<UsageBarPoint>()
        for (bucketIdx in 5 downTo 0) {
            val startOffset = bucketIdx * 5 + 4
            val endOffset = bucketIdx * 5
            var sum = 0L
            for (off in startOffset downTo endOffset) {
                val dCal = (baseCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -off) }
                sum += data.dailyBytes[formatIsoDate(dCal)] ?: 0L
            }
            val endCal = (baseCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -endOffset) }
            val label = "${endCal.get(Calendar.MONTH) + 1}/${endCal.get(Calendar.DAY_OF_MONTH)}"
            monthBars.add(
                UsageBarPoint(
                    labelEn = label,
                    labelFa = label,
                    bytes = sum,
                    isCurrent = bucketIdx == 0
                )
            )
        }

        val currentHourBucket = baseCal.get(Calendar.HOUR_OF_DAY) / 3
        val activeHourly = if (data.hourlyDateIso == todayIso) data.hourlyBytesToday else emptyMap()
        val hourLabels = listOf("00", "03", "06", "09", "12", "15", "18", "21")
        val dayBars = hourLabels.mapIndexed { idx, h ->
            UsageBarPoint(
                labelEn = "${h}h",
                labelFa = h,
                bytes = activeHourly[idx] ?: 0L,
                isCurrent = idx == currentHourBucket
            )
        }

        return UsageSummary(
            todayBytes = todayBytes,
            weekBytes = weekBytes,
            monthBytes = monthBytes,
            totalBytes = data.totalBytesAllTime,
            dayBars = dayBars,
            weekBars = weekBars,
            monthBars = monthBars
        )
    }

    private fun calendarAt(epochMs: Long): Calendar =
        Calendar.getInstance(timeZone, Locale.US).apply { timeInMillis = epochMs }

    private fun formatIsoDate(cal: Calendar): String = String.format(
        Locale.US,
        "%04d-%02d-%02d",
        cal.get(Calendar.YEAR),
        cal.get(Calendar.MONTH) + 1,
        cal.get(Calendar.DAY_OF_MONTH)
    )

    private fun isoDayOfWeek(calendarDayOfWeek: Int): Int = when (calendarDayOfWeek) {
        Calendar.MONDAY -> 1
        Calendar.TUESDAY -> 2
        Calendar.WEDNESDAY -> 3
        Calendar.THURSDAY -> 4
        Calendar.FRIDAY -> 5
        Calendar.SATURDAY -> 6
        Calendar.SUNDAY -> 7
        else -> 0
    }

    private fun persianWeekdayShort(isoDayOfWeek: Int): String = when (isoDayOfWeek) {
        1 -> "د"
        2 -> "س"
        3 -> "چ"
        4 -> "پ"
        5 -> "ج"
        6 -> "ش"
        7 -> "ی"
        else -> "—"
    }
}
