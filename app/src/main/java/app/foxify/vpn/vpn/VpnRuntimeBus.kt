package app.foxify.vpn.vpn

import app.foxify.vpn.model.TrafficSnapshot
import app.foxify.vpn.model.VpnConnectionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom

/**
 * In-process reactive state bus shared between `FoxifyVpnService` and `MainViewModel`.
 * Holds live connection state, active edge endpoint, real-time throughput, and ephemeral
 * loopback probe credentials (never persisted to disk).
 */
object VpnRuntimeBus {

    private val secureRandom = SecureRandom()

    private val _snapshot = MutableStateFlow(TrafficSnapshot())
    val snapshot: StateFlow<TrafficSnapshot> = _snapshot.asStateFlow()

    @Volatile
    var activeLoopbackPort: Int = 0
        private set

    @Volatile
    var activeLoopbackPassword: String = ""
        private set

    fun updateSnapshot(transform: (TrafficSnapshot) -> TrafficSnapshot) {
        _snapshot.value = transform(_snapshot.value)
    }

    fun setLoopbackCredentials(port: Int, password: String) {
        activeLoopbackPort = port
        activeLoopbackPassword = password
    }

    fun clearLoopbackCredentials() {
        activeLoopbackPort = 0
        activeLoopbackPassword = ""
    }

    fun generateRandomSecretHex(): String {
        val bytes = ByteArray(24)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun markDisconnected(errorMessage: String? = null, verificationUrl: String? = null) {
        clearLoopbackCredentials()
        _snapshot.value = TrafficSnapshot(
            state = if (errorMessage != null) VpnConnectionState.ERROR else VpnConnectionState.DISCONNECTED,
            lastError = errorMessage?.trimEnd('.'),
            verificationUrl = verificationUrl
        )
    }
}
