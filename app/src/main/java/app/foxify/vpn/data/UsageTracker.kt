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
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/**
 * Records real tunnel byte deltas reported by libbox (`uplinkTotal + downlinkTotal`)
 * into local daily/hourly buckets.
 *
 * Explicitly local-only: these approximate counters reflect bytes observed by the
 * Foxify Android VpnService on this device and are distinct from any server-side
 * Mozilla account quota.
 */
class UsageTracker(
    private val storageFile: File,
    private val zoneId: ZoneId = ZoneId.systemDefault()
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

    private val _summary = MutableStateFlow(computeSummary(state, LocalDate.now(zoneId)))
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

            val zonedNow = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId)
            val todayIso = zonedNow.toLocalDate().toString()
            val hourBucket = zonedNow.hour / 3 // Eight 3-hour buckets (0..7) for Day view

            val updatedDaily = state.dailyBytes.toMutableMap()
            updatedDaily[todayIso] = (updatedDaily[todayIso] ?: 0L) + delta
            // Prune entries older than 65 days to keep file compact
            val cutoffIso = zonedNow.toLocalDate().minusDays(65).toString()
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
            _summary.value = computeSummary(state, zonedNow.toLocalDate())
        }
    }

    fun resetSessionBaseline() {
        synchronized(lock) {
            lastSessionId = -1L
            lastObservedSessionTotal = 0L
        }
    }

    fun refreshForCurrentDate(now: LocalDate = LocalDate.now(zoneId)) {
        synchronized(lock) {
            _summary.value = computeSummary(state, now)
        }
    }

    fun clearAll() {
        synchronized(lock) {
            state = PersistedUsage()
            lastSessionId = -1L
            lastObservedSessionTotal = 0L
            if (storageFile.exists()) storageFile.delete()
            _summary.value = computeSummary(state, LocalDate.now(zoneId))
        }
    }

    private fun computeSummary(data: PersistedUsage, today: LocalDate): UsageSummary {
        val todayIso = today.toString()
        val todayBytes = data.dailyBytes[todayIso] ?: 0L

        var weekBytes = 0L
        val weekBars = mutableListOf<UsageBarPoint>()
        for (offset in 6 downTo 0) {
            val d = today.minusDays(offset.toLong())
            val b = data.dailyBytes[d.toString()] ?: 0L
            weekBytes += b
            val enLabel = d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
            val faLabel = persianWeekdayShort(d.dayOfWeek.value)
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
            val d = today.minusDays(offset.toLong())
            monthBytes += data.dailyBytes[d.toString()] ?: 0L
        }

        // Six 5-day buckets covering the last 30 days for Month chart
        val monthBars = mutableListOf<UsageBarPoint>()
        for (bucketIdx in 5 downTo 0) {
            val startOffset = bucketIdx * 5 + 4
            val endOffset = bucketIdx * 5
            var sum = 0L
            for (off in startOffset downTo endOffset) {
                sum += data.dailyBytes[today.minusDays(off.toLong()).toString()] ?: 0L
            }
            val endDate = today.minusDays(endOffset.toLong())
            val label = "${endDate.monthValue}/${endDate.dayOfMonth}"
            monthBars.add(
                UsageBarPoint(
                    labelEn = label,
                    labelFa = label,
                    bytes = sum,
                    isCurrent = bucketIdx == 0
                )
            )
        }

        val currentHourBucket = Instant.now().atZone(zoneId).hour / 3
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
