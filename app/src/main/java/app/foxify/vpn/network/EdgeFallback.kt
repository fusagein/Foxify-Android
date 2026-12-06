package app.foxify.vpn.network

import app.foxify.vpn.model.ProxyCandidate
import kotlin.math.min

/**
 * Bounded sequential fallback across candidate Mozilla HTTP/2 CONNECT edges
 * for initial tunnel establishment (at most 3 candidates when enabled, 1 when disabled).
 */
object EdgeFallback {

    const val MAX_FALLBACK_ATTEMPTS = 3

    suspend fun <T> runWithFallback(
        candidates: List<ProxyCandidate>,
        fallbackEnabled: Boolean,
        attempt: suspend (candidate: ProxyCandidate, attemptNumber: Int, totalAttempts: Int) -> T?,
        onAttemptFailed: (candidate: ProxyCandidate, attemptNumber: Int, reason: String) -> Unit = { _, _, _ -> }
    ): Pair<ProxyCandidate, T> {
        require(candidates.isNotEmpty()) {
            "No usable Mozilla server found in the selected location."
        }
        val limit = min(candidates.size, if (fallbackEnabled) MAX_FALLBACK_ATTEMPTS else 1)
        var lastError: Throwable? = null

        for (index in 0 until limit) {
            val candidate = candidates[index]
            try {
                val outcome = attempt(candidate, index + 1, limit)
                if (outcome != null) {
                    return candidate to outcome
                }
                onAttemptFailed(candidate, index + 1, "Tunnel handshake verification did not succeed")
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (err: Throwable) {
                lastError = err
                onAttemptFailed(candidate, index + 1, err.message ?: err::class.java.simpleName)
            }
        }
        throw IllegalStateException(
            lastError?.message ?: "All $limit Mozilla edge attempt(s) failed in the selected location."
        )
    }
}
