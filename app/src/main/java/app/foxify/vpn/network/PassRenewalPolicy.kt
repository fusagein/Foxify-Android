package app.foxify.vpn.network

import kotlin.math.min

/**
 * Determines Guardian JWT renewal timing and detects proxy HTTP 401 token rejection
 * in sanitized sing-box engine logs.
 */
object PassRenewalPolicy {

    fun delaySecondsUntilRenewal(expiresAtEpochSec: Long, nowEpochSec: Long): Long {
        if (expiresAtEpochSec <= 0L) return 360L
        // Renew 90 seconds before JWT expiry so active HTTP/2 streams rotate smoothly
        val raw = expiresAtEpochSec - nowEpochSec - 90L
        return raw.coerceIn(10L, 86_400L)
    }

    fun isProxyAuthRejectedLog(logLine: String): Boolean {
        return logLine.contains("outbound/http[proxy-out]", ignoreCase = true) &&
            logLine.contains("unexpected status: 401", ignoreCase = true)
    }

    fun computeRetryBackoffSeconds(failureCount: Int, error: Throwable): Long {
        if (error is GuardianHttpException && error.statusCode == 429) {
            return (error.retryAfterSec ?: 60L).coerceIn(60L, 600L)
        }
        val expShift = (failureCount - 1).coerceIn(0, 4)
        return min(60L, 5L * (1L shl expShift))
    }
}
