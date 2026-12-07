package app.foxify.vpn.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.net.wifi.WifiManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import app.foxify.vpn.FoxifyApplication
import app.foxify.vpn.MainActivity
import app.foxify.vpn.R
import app.foxify.vpn.model.LogLevel
import app.foxify.vpn.model.ProxyCandidate
import app.foxify.vpn.model.TrafficSnapshot
import app.foxify.vpn.model.VpnConnectionState
import app.foxify.vpn.network.AccountSessionExpiredException
import app.foxify.vpn.network.EdgeFallback
import app.foxify.vpn.network.GuardianAuthException
import app.foxify.vpn.network.InteractiveVerificationRequiredException
import app.foxify.vpn.network.PassRenewalPolicy
import io.nekohasekai.libbox.CommandClient
import io.nekohasekai.libbox.CommandClientHandler
import io.nekohasekai.libbox.CommandClientOptions
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionEvents
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LogIterator
import io.nekohasekai.libbox.OutboundGroupIterator
import kotlinx.coroutines.withContext
import io.nekohasekai.libbox.OutboundGroupItemIterator
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.StatusMessage
import io.nekohasekai.libbox.StringIterator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Foreground Android `VpnService` hosting Foxify's native `sing-box` (`libbox.aar`) engine:
 * - Acquires a real Mozilla Guardian HTTP/2 CONNECT JWT pass
 * - Establishes the Android TUN interface (`FoxifyPlatformInterface`)
 * - Performs bounded up-to-3-server fallback (`EdgeFallback`) with end-to-end tunnel verification
 * - Streams real-time throughput (`StatusMessage`) to `VpnRuntimeBus` and `UsageTracker`
 * - Streams sanitized engine logs (`CommandLog`) and hot-renews Guardian JWT passes (`Libbox.setBearerToken`)
 * - Handles Doze / screen-wake / network handoffs cleanly
 */
class FoxifyVpnService : VpnService() {

    companion object {
        const val ACTION_CONNECT = "com.foxify.vpn.action.CONNECT"
        const val ACTION_DISCONNECT = "com.foxify.vpn.action.DISCONNECT"

        private const val NOTIFICATION_CHANNEL_ID = "foxify_vpn_tunnel"
        private const val NOTIFICATION_ID = 1042
        private val ANSI_ESCAPE_REGEX = Regex("\\u001B\\[[0-9;]*m")

        internal fun notificationIconRes(connected: Boolean): Int =
            if (connected) R.drawable.ic_vpn_notification_connected else R.drawable.ic_vpn_notification

        internal fun formatLocationLabel(countryName: String, cityName: String): String {
            val country = countryName.trim()
            val city = cityName.trim()
            return when {
                country.isEmpty() -> city
                city.isEmpty() || city.equals(country, ignoreCase = true) -> country
                else -> "$country · $city"
            }
        }

        internal fun stripAnsi(text: String): String = ANSI_ESCAPE_REGEX.replace(text, "")

        internal fun isLikelyTlsOrResetFailure(detail: String): Boolean {
            val d = detail.lowercase()
            return d.contains("connection reset") ||
                d.contains("connectionreset") ||
                d.contains("eof") ||
                d.contains("ssl") ||
                d.contains("handshake") ||
                d.contains("broken pipe") ||
                d.contains("timed out") ||
                d.contains("timeout") ||
                d.contains("unexpected end of stream") ||
                d.contains("protocol") ||
                d.contains("http 502")
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var connectJob: Job? = null
    private var renewalJob: Job? = null
    private var watchdogJob: Job? = null

    private var commandServer: CommandServer? = null
    private var statusClient: CommandClient? = null
    private val openTunDescriptors = mutableListOf<ParcelFileDescriptor>()
    private val urgentRenewalRequested = AtomicBoolean(false)
    private val urgentRecoveryRequested = AtomicBoolean(false)
    private val gatewayVerificationRequested = AtomicBoolean(false)
    private val recoveryInProgress = AtomicBoolean(false)
    private val activeSessionId = AtomicLong(0L)
    @Volatile
    private var activeCandidate: ProxyCandidate? = null
    @Volatile
    private var activeEdgeIps: List<String> = emptyList()
    @Volatile
    private var activeLoopbackPort: Int = 0
    @Volatile
    private var activeLoopbackSecret: String = ""
    @Volatile
    private var activePassToken: String = ""
    @Volatile
    private var activePassExpiresAtSec: Long = 0L
    private val recentCollapseTimesMs = ArrayDeque<Long>()
    private val recentGatewayErrorTimesMs = ArrayDeque<Long>()
    private val failedEdgeIps = LinkedHashSet<String>()
    private var wifiLock: WifiManager.WifiLock? = null
    private var cpuWakeLock: PowerManager.WakeLock? = null
    private var idleReceiverRegistered = false

    private val appContainer by lazy { (application as FoxifyApplication).container }

    private val deviceIdleReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                val srv = commandServer ?: return
                try {
                    if (!pm.isDeviceIdleMode) {
                        srv.wake()
                        srv.resetNetwork()
                        gatewayVerificationRequested.set(true)
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        appContainer.ensureLibboxInitialized()
        appContainer.controlHttp.vpnSocketProtector = { socket -> protect(socket) }
        registerIdleReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                disconnectInternal(userInitiated = true, errorMessage = null)
                return START_NOT_STICKY
            }
            ACTION_CONNECT, null -> {
                promoteToForeground(statusText = "Starting Foxify VPN…", connected = false)
                startConnectionFlow()
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        appContainer.store.appendLog(
            LogLevel.WARN,
            "VPN",
            "VPN permission was revoked by Android system settings."
        )
        disconnectInternal(userInitiated = true, errorMessage = null)
        super.onRevoke()
    }

    override fun onDestroy() {
        unregisterIdleReceiver()
        appContainer.controlHttp.vpnSocketProtector = null
        teardownEngine()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startConnectionFlow() {
        val currentState = VpnRuntimeBus.snapshot.value.state
        if (currentState == VpnConnectionState.CONNECTING || currentState == VpnConnectionState.CONNECTED) {
            return
        }

        connectJob?.cancel()
        renewalJob?.cancel()
        watchdogJob?.cancel()
        urgentRecoveryRequested.set(false)
        gatewayVerificationRequested.set(false)
        recoveryInProgress.set(false)
        synchronized(recentCollapseTimesMs) { recentCollapseTimesMs.clear() }
        synchronized(recentGatewayErrorTimesMs) { recentGatewayErrorTimesMs.clear() }
        synchronized(failedEdgeIps) { failedEdgeIps.clear() }
        activeEdgeIps = emptyList()
        acquireTunnelLocks()
        VpnRuntimeBus.updateSnapshot {
            TrafficSnapshot(state = VpnConnectionState.CONNECTING)
        }

        connectJob = serviceScope.launch {
            try {
                if (appContainer.store.account.value == null) {
                    throw AccountSessionExpiredException("Sign in with your Mozilla account before connecting.")
                }

                val settings = appContainer.store.settings.value
                appContainer.store.appendLog(
                    LogLevel.INFO,
                    "AUTH",
                    "Requesting Mozilla Guardian HTTP/2 CONNECT proxy pass…"
                )
                val initialPass = appContainer.guardianClient.obtainProxyPass()
                activePassToken = initialPass.token
                activePassExpiresAtSec = initialPass.expiresAtEpochSec
                Libbox.setBearerToken(initialPass.token)

                appContainer.store.appendLog(
                    LogLevel.INFO,
                    "DIR",
                    "Selecting Mozilla edge candidates for '${settings.selectedLocationId}'…"
                )
                val candidates = appContainer.directoryRepo.pickRankedCandidates(settings.selectedLocationId)
                if (candidates.isEmpty()) {
                    throw IllegalStateException("No reachable Mozilla HTTP/2 CONNECT servers found for '${settings.selectedLocationId}'.")
                }

                ensureCommandServerStarted()

                val (chosenCandidate, probeCreds) = EdgeFallback.runWithFallback(
                    candidates = candidates,
                    fallbackEnabled = settings.tryAlternateServers,
                    attempt = { candidate, attemptNum, totalAttempts ->
                        tryStartCandidate(
                            candidate = candidate,
                            passToken = initialPass.token,
                            attemptNum = attemptNum,
                            totalAttempts = totalAttempts
                        )
                    },
                    onAttemptFailed = { candidate, attemptNum, reason ->
                        appContainer.store.appendLog(
                            LogLevel.WARN,
                            "FALLBACK",
                            "Attempt #$attemptNum (${candidate.host}:${candidate.port}) failed: $reason"
                        )
                    }
                )

                val connectedAt = System.currentTimeMillis()
                activeSessionId.set(connectedAt)
                activeCandidate = chosenCandidate
                activeLoopbackPort = probeCreds.first
                activeLoopbackSecret = probeCreds.second
                VpnRuntimeBus.setLoopbackCredentials(probeCreds.first, probeCreds.second)
                appContainer.usageTracker.resetSessionBaseline()

                VpnRuntimeBus.updateSnapshot {
                    TrafficSnapshot(
                        state = VpnConnectionState.CONNECTED,
                        connectedSinceEpochMs = connectedAt,
                        activeCandidate = chosenCandidate,
                        uplinkBps = 0L,
                        downlinkBps = 0L,
                        sessionUplinkBytes = 0L,
                        sessionDownlinkBytes = 0L,
                        lastError = null
                    )
                }

                val locLabel = formatLocationLabel(chosenCandidate.countryName, chosenCandidate.cityName)
                promoteToForeground(statusText = "Connected · $locLabel", connected = true)
                appContainer.store.appendLog(
                    LogLevel.SUCCESS,
                    "TUNNEL",
                    "Connected via HTTP/2 CONNECT to $locLabel (${chosenCandidate.host}:${chosenCandidate.port})"
                )

                startStatusTelemetryClient()
                startPassRenewalLoop(initialExpiresAtSec = initialPass.expiresAtEpochSec)
                startConnectionWatchdog()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Throwable) {
                val safeMsg = err.message ?: "VPN connection failed."
                val verifyUrl = (err as? InteractiveVerificationRequiredException)?.challengeUrl
                appContainer.store.appendLog(LogLevel.ERROR, "VPN", safeMsg)
                disconnectInternal(
                    userInitiated = false,
                    errorMessage = safeMsg,
                    verificationUrl = verifyUrl
                )
            }
        }
    }

    private suspend fun tryStartCandidate(
        candidate: ProxyCandidate,
        passToken: String,
        attemptNum: Int,
        totalAttempts: Int
    ): Pair<Int, String>? {
        val baseSettings = appContainer.store.settings.value
        val initialResult = runSingleTunnelAttempt(
            settings = baseSettings,
            candidate = candidate,
            passToken = passToken,
            attemptNum = attemptNum,
            totalAttempts = totalAttempts,
            fragmentSuffix = if (baseSettings.tlsFragmentEnabled) " [TLS Fragment]" else ""
        )
        if (initialResult.first != null) {
            return initialResult.first
        }

        val initialDetail = initialResult.second
        if (!baseSettings.tlsFragmentEnabled && isLikelyTlsOrResetFailure(initialDetail)) {
            appContainer.store.appendLog(
                LogLevel.WARN,
                "FALLBACK",
                "Attempt #$attemptNum hit reset/TLS failure ($initialDetail); retrying with TLS ClientHello fragmentation…"
            )
            val fragSettings = baseSettings.copy(tlsFragmentEnabled = true)
            val fragResult = runSingleTunnelAttempt(
                settings = fragSettings,
                candidate = candidate,
                passToken = passToken,
                attemptNum = attemptNum,
                totalAttempts = totalAttempts,
                fragmentSuffix = " [TLS Fragment]"
            )
            if (fragResult.first != null) {
                appContainer.store.updateSettings { it.copy(tlsFragmentEnabled = true) }
                appContainer.store.appendLog(
                    LogLevel.INFO,
                    "TUNNEL",
                    "Auto-enabled TLS Fragmentation after successful handshake recovery."
                )
                return fragResult.first
            }
            throw IllegalStateException("Tunnel verification failed (${fragResult.second})")
        }

        throw IllegalStateException("Tunnel verification failed ($initialDetail)")
    }

    private suspend fun runSingleTunnelAttempt(
        settings: app.foxify.vpn.model.FoxifySettings,
        candidate: ProxyCandidate,
        passToken: String,
        attemptNum: Int,
        totalAttempts: Int,
        fragmentSuffix: String
    ): Pair<Pair<Int, String>?, String> {
        val loopbackPort = allocateEphemeralLoopbackPort()
        val loopbackSecret = VpnRuntimeBus.generateRandomSecretHex()

        val excludedSnapshot = synchronized(failedEdgeIps) { failedEdgeIps.toSet() }
        val preResolvedEdgeIps = withContext(Dispatchers.IO) {
            appContainer.controlHttp.resolveEdgeHostPreconnect(
                hostname = candidate.host,
                includeIpv6 = settings.ipMode.hasIpv6,
                port = candidate.port,
                excludedIps = excludedSnapshot
            )
        }
        activeEdgeIps = preResolvedEdgeIps
        if (preResolvedEdgeIps.isNotEmpty()) {
            appContainer.store.appendLog(
                LogLevel.INFO,
                "DNS",
                "Verified ${candidate.host} -> ${preResolvedEdgeIps.joinToString(", ")}"
            )
        } else {
            appContainer.store.appendLog(
                LogLevel.WARN,
                "DNS",
                "Pre-connect DNS returned empty for ${candidate.host}; using runtime local-dns fallback"
            )
        }

        val configJson = SingBoxConfigBuilder.buildTunnelConfig(
            settings = settings,
            candidate = candidate,
            proxyPassJwt = passToken,
            appPackageName = packageName,
            loopbackProbePort = loopbackPort,
            loopbackProbePassword = loopbackSecret,
            preResolvedEdgeIps = preResolvedEdgeIps
        )

        promoteToForeground(
            statusText = "Connecting (${attemptNum}/${totalAttempts}) · ${candidate.cityName}…",
            connected = false
        )
        appContainer.store.appendLog(
            LogLevel.INFO,
            "CONNECT",
            "Starting HTTP/2 CONNECT tunnel (${attemptNum}/${totalAttempts}) -> ${candidate.host}:${candidate.port}$fragmentSuffix"
        )

        val srv = commandServer ?: throw IllegalStateException("CommandServer is not initialized.")
        stopStatusTelemetryClient()
        srv.startOrReloadService(configJson, OverrideOptions())
        // Start CommandClient AFTER startOrReloadService so `s.instance` is non-nil
        // (`GetDefaultLogLevel` fails when `s.instance == nil`) and buffered startup logs replay.
        startStatusTelemetryClient()

        delay(500)
        val verification = appContainer.exitIpVerifier.verifyTunnelConnectivity(
            loopbackPort = loopbackPort,
            loopbackPassword = loopbackSecret
        )
        if (!verification.ok) {
            if (preResolvedEdgeIps.isNotEmpty()) {
                synchronized(failedEdgeIps) {
                    failedEdgeIps.add(preResolvedEdgeIps.first())
                }
            }
            stopStatusTelemetryClient()
            try {
                srv.closeService()
            } catch (_: Exception) {
            }
            closeTrackedTunDescriptors()
            return null to verification.detail
        }
        return (loopbackPort to loopbackSecret) to verification.detail
    }

    private fun startPassRenewalLoop(initialExpiresAtSec: Long) {
        renewalJob?.cancel()
        renewalJob = serviceScope.launch {
            var currentExpirySec = initialExpiresAtSec
            var consecutiveFailures = 0

            while (isActive) {
                val nowSec = System.currentTimeMillis() / 1000L
                val sleepSec = PassRenewalPolicy.delaySecondsUntilRenewal(currentExpirySec, nowSec)

                var waited = 0L
                while (isActive && waited < sleepSec && !urgentRenewalRequested.getAndSet(false)) {
                    delay(1000L)
                    waited++
                }
                if (!isActive) break

                try {
                    val freshPass = appContainer.guardianClient.obtainProxyPass()
                    activePassToken = freshPass.token
                    activePassExpiresAtSec = freshPass.expiresAtEpochSec
                    Libbox.setBearerToken(freshPass.token)
                    currentExpirySec = freshPass.expiresAtEpochSec
                    consecutiveFailures = 0
                    appContainer.store.appendLog(
                        LogLevel.INFO,
                        "PASS",
                        "Rotated Mozilla Guardian HTTP/2 bearer pass seamlessly."
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (fatal: AccountSessionExpiredException) {
                    appContainer.store.appendLog(LogLevel.ERROR, "AUTH", fatal.message ?: "Account session expired.")
                    disconnectInternal(userInitiated = false, errorMessage = fatal.message)
                    break
                } catch (fatal: GuardianAuthException) {
                    appContainer.store.appendLog(LogLevel.ERROR, "AUTH", fatal.message ?: "Guardian rejected renewal.")
                    disconnectInternal(userInitiated = false, errorMessage = fatal.message)
                    break
                } catch (transient: Throwable) {
                    consecutiveFailures++
                    val backoffSec = PassRenewalPolicy.computeRetryBackoffSeconds(consecutiveFailures, transient)
                    appContainer.store.appendLog(
                        LogLevel.WARN,
                        "PASS",
                        "Guardian pass renewal retry #$consecutiveFailures in ${backoffSec}s (${transient.message})"
                    )
                    delay(backoffSec * 1000L)
                }
            }
        }
    }

    private fun startConnectionWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = serviceScope.launch {
            var lastRecoveryAtMs = 0L
            var lastBytesCheckAtMs = System.currentTimeMillis()
            var lastActiveProbeAtMs = System.currentTimeMillis()
            var lastUpBytes = 0L
            var lastDownBytes = 0L
            var unidirectionalStallChecks = 0
            var consecutiveProbeFailures = 0

            while (isActive) {
                delay(1000L)
                val snap = VpnRuntimeBus.snapshot.value
                if (snap.state != VpnConnectionState.CONNECTED) {
                    continue
                }

                val nowMs = System.currentTimeMillis()
                val singleErrorAgedOut = synchronized(recentCollapseTimesMs) {
                    while (recentCollapseTimesMs.isNotEmpty() && nowMs - recentCollapseTimesMs.first() > 20_000L) {
                        recentCollapseTimesMs.removeFirst()
                    }
                    recentCollapseTimesMs.size == 1 && (nowMs - recentCollapseTimesMs.first() >= 8_000L)
                }

                if (nowMs - lastBytesCheckAtMs >= 15_000L) {
                    val upDelta = (snap.sessionUplinkBytes - lastUpBytes).coerceAtLeast(0L)
                    val downDelta = (snap.sessionDownlinkBytes - lastDownBytes).coerceAtLeast(0L)
                    if (upDelta > 12_288L && downDelta == 0L) {
                        unidirectionalStallChecks++
                    } else {
                        unidirectionalStallChecks = 0
                    }
                    lastUpBytes = snap.sessionUplinkBytes
                    lastDownBytes = snap.sessionDownlinkBytes
                    lastBytesCheckAtMs = nowMs
                }

                val reactiveProbeRequested = gatewayVerificationRequested.getAndSet(false)
                val recoveryHintRequested = urgentRecoveryRequested.getAndSet(false) ||
                    singleErrorAgedOut ||
                    unidirectionalStallChecks >= 2
                val periodicProbeDue = (nowMs - lastActiveProbeAtMs) >= 30_000L
                val authRejected = urgentRenewalRequested.get()
                var probeConfirmedBroken = false

                if ((reactiveProbeRequested || recoveryHintRequested || periodicProbeDue) &&
                    !authRejected &&
                    currentPortInWatchdog() in 1024..65535 &&
                    activeLoopbackSecret.isNotBlank()
                ) {
                    lastActiveProbeAtMs = nowMs
                    if (!hasPhysicalInternetNetwork()) {
                        consecutiveProbeFailures = 0
                        synchronized(recentCollapseTimesMs) { recentCollapseTimesMs.clear() }
                    } else {
                        val gwCheck = appContainer.exitIpVerifier.verifyTunnelConnectivity(
                            loopbackPort = activeLoopbackPort,
                            loopbackPassword = activeLoopbackSecret,
                            timeoutSec = 5L
                        )
                        if (gwCheck.ok) {
                            consecutiveProbeFailures = 0
                            unidirectionalStallChecks = 0
                            synchronized(recentCollapseTimesMs) { recentCollapseTimesMs.clear() }
                            synchronized(recentGatewayErrorTimesMs) { recentGatewayErrorTimesMs.clear() }
                        } else if (reactiveProbeRequested || recoveryHintRequested) {
                            consecutiveProbeFailures++
                            probeConfirmedBroken = true
                        } else {
                            consecutiveProbeFailures++
                            appContainer.store.appendLog(
                                LogLevel.WARN,
                                "HEALTH",
                                "Active tunnel probe failed (#$consecutiveProbeFailures): ${gwCheck.detail}"
                            )
                        }
                    }
                }

                val triggered = authRejected ||
                    probeConfirmedBroken ||
                    consecutiveProbeFailures >= 2

                if (!triggered) continue
                if (nowMs - lastRecoveryAtMs < 12_000L) continue
                if (!hasPhysicalInternetNetwork()) continue
                if (!recoveryInProgress.compareAndSet(false, true)) continue

                try {
                    lastRecoveryAtMs = System.currentTimeMillis()
                    lastActiveProbeAtMs = lastRecoveryAtMs
                    unidirectionalStallChecks = 0
                    consecutiveProbeFailures = 0
                    recoverActiveTunnel()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } finally {
                    recoveryInProgress.set(false)
                }
            }
        }
    }

    private suspend fun recoverActiveTunnel() {
        val srv = commandServer ?: return
        val currentCandidate = activeCandidate ?: return
        val currentPort = activeLoopbackPort
        val currentSecret = activeLoopbackSecret

        appContainer.store.appendLog(
            LogLevel.WARN,
            "RECOVERY",
            "Detected mid-session HTTP/2 connection loss; resetting upstream HTTP/2 session…"
        )

        val nowSec = System.currentTimeMillis() / 1000L
        if (activePassToken.isBlank() || activePassExpiresAtSec - nowSec <= 120L || urgentRenewalRequested.getAndSet(false)) {
            try {
                val freshPass = appContainer.guardianClient.obtainProxyPass()
                activePassToken = freshPass.token
                activePassExpiresAtSec = freshPass.expiresAtEpochSec
                Libbox.setBearerToken(freshPass.token)
            } catch (fatal: AccountSessionExpiredException) {
                disconnectInternal(userInitiated = false, errorMessage = fatal.message)
                return
            } catch (fatal: GuardianAuthException) {
                disconnectInternal(userInitiated = false, errorMessage = fatal.message)
                return
            } catch (_: Throwable) {
                // Proceed with existing pass if renewal momentarily fails before reset
            }
        }

        runCatching { srv.resetNetwork() }
        delay(500L)

        if (currentPort in 1024..65535 && currentSecret.isNotBlank()) {
            val fastCheck = appContainer.exitIpVerifier.verifyTunnelConnectivity(
                loopbackPort = currentPort,
                loopbackPassword = currentSecret,
                timeoutSec = 6L
            )
            if (fastCheck.ok) {
                synchronized(recentCollapseTimesMs) { recentCollapseTimesMs.clear() }
                appContainer.store.appendLog(
                    LogLevel.SUCCESS,
                    "RECOVERY",
                    "Recovered HTTP/2 session seamlessly on ${currentCandidate.host} (${fastCheck.detail})"
                )
                return
            }
            appContainer.store.appendLog(
                LogLevel.WARN,
                "RECOVERY",
                "In-place HTTP/2 reset did not restore traffic (${fastCheck.detail}); switching edge server…"
            )
        }
        val failingPrimaryIp = activeEdgeIps.firstOrNull()
        if (!failingPrimaryIp.isNullOrBlank()) {
            synchronized(failedEdgeIps) {
                failedEdgeIps.add(failingPrimaryIp)
            }
        }

        val settings = appContainer.store.settings.value
        val ranked = try {
            appContainer.directoryRepo.pickRankedCandidates(settings.selectedLocationId)
        } catch (_: Throwable) {
            emptyList()
        }
        val orderedCandidates = buildList {
            for (c in ranked) {
                if (!c.host.equals(currentCandidate.host, ignoreCase = true)) {
                    add(c)
                }
            }
            add(currentCandidate)
        }.take(if (settings.tryAlternateServers) EdgeFallback.MAX_FALLBACK_ATTEMPTS else 1)

        var lastFailDetail = "All recovery attempts failed"
        for ((idx, candidate) in orderedCandidates.withIndex()) {
            if (VpnRuntimeBus.snapshot.value.state != VpnConnectionState.CONNECTED) return
            promoteToForeground(
                statusText = "Reconnecting (${idx + 1}/${orderedCandidates.size}) · ${candidate.cityName}…",
                connected = true
            )
            val result = try {
                tryStartCandidate(
                    candidate = candidate,
                    passToken = activePassToken,
                    attemptNum = idx + 1,
                    totalAttempts = orderedCandidates.size
                )
            } catch (e: Throwable) {
                lastFailDetail = e.message ?: e.javaClass.simpleName
                null
            }
            if (result != null) {
                activeCandidate = candidate
                activeLoopbackPort = result.first
                activeLoopbackSecret = result.second
                VpnRuntimeBus.setLoopbackCredentials(result.first, result.second)
                synchronized(recentCollapseTimesMs) { recentCollapseTimesMs.clear() }

                val locLabel = formatLocationLabel(candidate.countryName, candidate.cityName)
                VpnRuntimeBus.updateSnapshot { prev ->
                    if (prev.state != VpnConnectionState.CONNECTED) prev
                    else prev.copy(activeCandidate = candidate, lastError = null)
                }
                promoteToForeground(statusText = "Connected · $locLabel", connected = true)
                appContainer.store.appendLog(
                    LogLevel.SUCCESS,
                    "RECOVERY",
                    "Failover succeeded -> $locLabel (${candidate.host}:${candidate.port})"
                )
                return
            }
        }

        appContainer.store.appendLog(
            LogLevel.ERROR,
            "RECOVERY",
            "Automatic tunnel recovery failed: $lastFailDetail"
        )
        disconnectInternal(
            userInitiated = false,
            errorMessage = "Connection lost and recovery failed ($lastFailDetail)"
        )
    }

    private fun ensureCommandServerStarted() {
        if (commandServer != null) return
        val handler = object : CommandServerHandler {
            override fun serviceStop() {
                closeTrackedTunDescriptors()
            }

            override fun serviceReload() {}

            override fun getSystemProxyStatus() = null

            override fun setSystemProxyEnabled(isEnabled: Boolean) {}

            override fun connectSSHAgent(): Int = -1

            override fun triggerNativeCrash() {}

            override fun writeDebugMessage(message: String?) {
                val msg = message?.trim().orEmpty()
                if (msg.isNotEmpty()) {
                    if (PassRenewalPolicy.isProxyAuthRejectedLog(msg)) {
                        urgentRenewalRequested.set(true)
                    }
                    appContainer.store.appendLog(LogLevel.INFO, "ENGINE", msg)
                }
            }
        }
        val platform = FoxifyPlatformInterface(
            vpnService = this,
            store = appContainer.store,
            controlHttp = appContainer.controlHttp,
            onTunOpened = { pfd ->
                synchronized(openTunDescriptors) {
                    openTunDescriptors.add(pfd)
                }
            },
            onUnderlyingNetworkChanged = { net ->
                runCatching {
                    setUnderlyingNetworks(net?.let { arrayOf(it) })
                }
            }
        )
        val server = Libbox.newCommandServer(handler, platform)
        server.start()
        commandServer = server
    }

    private fun startStatusTelemetryClient() {
        if (statusClient != null) return
        val options = CommandClientOptions().apply {
            addCommand(Libbox.CommandStatus)
            addCommand(Libbox.CommandLog)
            statusInterval = 1_000_000_000L // 1 second in nanoseconds
        }
        val handler = object : CommandClientHandler {
            override fun connected() {}
            override fun disconnected(message: String?) {
                val msg = message?.trim().orEmpty()
                val st = VpnRuntimeBus.snapshot.value.state
                if (msg.isNotEmpty() && (st == VpnConnectionState.CONNECTING || st == VpnConnectionState.CONNECTED)) {
                    appContainer.store.appendLog(LogLevel.WARN, "CORE-IPC", msg)
                }
            }
            override fun clearLogs() {}
            override fun setDefaultLogLevel(level: Int) {}

            override fun writeLogs(messageList: LogIterator?) {
                val iter = messageList ?: return
                val currentState = VpnRuntimeBus.snapshot.value.state
                val isConnecting = currentState == VpnConnectionState.CONNECTING
                val isConnected = currentState == VpnConnectionState.CONNECTED
                while (iter.hasNext()) {
                    val entry = iter.next() ?: continue
                    val line = stripAnsi(entry.message.orEmpty()).trim()
                    if (line.isEmpty()) continue
                    if (PassRenewalPolicy.isProxyAuthRejectedLog(line)) {
                        urgentRenewalRequested.set(true)
                        if (isConnected) {
                            urgentRecoveryRequested.set(true)
                        }
                    }
                    if (isConnected && !recoveryInProgress.get() && PassRenewalPolicy.isTunnelCollapseErrorLog(line)) {
                        val nowMs = System.currentTimeMillis()
                        val shouldRecoverNow = synchronized(recentCollapseTimesMs) {
                            while (recentCollapseTimesMs.isNotEmpty() && nowMs - recentCollapseTimesMs.first() > 20_000L) {
                                recentCollapseTimesMs.removeFirst()
                            }
                            recentCollapseTimesMs.addLast(nowMs)
                            recentCollapseTimesMs.size >= 2
                        }
                        if (shouldRecoverNow) {
                            urgentRecoveryRequested.set(true)
                        }
                    } else if (isConnected && !recoveryInProgress.get() && PassRenewalPolicy.isUpstreamGatewayErrorLog(line)) {
                        val nowMs = System.currentTimeMillis()
                        val shouldProbeGateway = synchronized(recentGatewayErrorTimesMs) {
                            while (recentGatewayErrorTimesMs.isNotEmpty() && nowMs - recentGatewayErrorTimesMs.first() > 15_000L) {
                                recentGatewayErrorTimesMs.removeFirst()
                            }
                            recentGatewayErrorTimesMs.addLast(nowMs)
                            recentGatewayErrorTimesMs.size >= 3
                        }
                        if (shouldProbeGateway) {
                            gatewayVerificationRequested.set(true)
                        }
                    }
                    // sing-box log.Level: 0=PANIC, 1=FATAL, 2=ERROR, 3=WARN, 4=INFO, 5=DEBUG, 6=TRACE
                    val isDebugLine = line.startsWith("DEBUG[", ignoreCase = true) || entry.level >= 5
                    when {
                        !isDebugLine && (entry.level <= 2 || line.startsWith("ERROR[", ignoreCase = true) || line.startsWith("FATAL[", ignoreCase = true)) ->
                            appContainer.store.appendLog(LogLevel.ERROR, "CORE", line)
                        !isDebugLine && (entry.level == 3 || line.startsWith("WARN[", ignoreCase = true)) ->
                            appContainer.store.appendLog(LogLevel.WARN, "CORE", line)
                        isConnecting && entry.level == 4 ->
                            appContainer.store.appendLog(LogLevel.INFO, "CORE", line)
                    }
                }
            }

            override fun initializeClashMode(modeList: StringIterator?, currentMode: String?) {}
            override fun updateClashMode(newMode: String?) {}
            override fun writeConnectionEvents(events: ConnectionEvents?) {}
            override fun writeGroups(groups: OutboundGroupIterator?) {}
            override fun writeOutbounds(items: OutboundGroupItemIterator?) {}

            override fun writeStatus(message: StatusMessage?) {
                val status = message ?: return
                val sid = activeSessionId.get()
                if (sid <= 0L) return
                val upBps = status.uplink.coerceAtLeast(0L)
                val downBps = status.downlink.coerceAtLeast(0L)
                val upTotal = status.uplinkTotal.coerceAtLeast(0L)
                val downTotal = status.downlinkTotal.coerceAtLeast(0L)

                VpnRuntimeBus.updateSnapshot { prev ->
                    if (prev.state != VpnConnectionState.CONNECTED) prev
                    else prev.copy(
                        uplinkBps = upBps,
                        downlinkBps = downBps,
                        sessionUplinkBytes = upTotal,
                        sessionDownlinkBytes = downTotal
                    )
                }
                appContainer.usageTracker.onSessionTotals(
                    sessionId = sid,
                    uplinkTotalBytes = upTotal,
                    downlinkTotalBytes = downTotal
                )
            }
        }
        try {
            val client = Libbox.newCommandClient(handler, options)
            client.connect()
            statusClient = client
        } catch (e: Exception) {
            appContainer.store.appendLog(
                LogLevel.WARN,
                "STATS",
                "Real-time throughput stream unavailable: ${e.message}"
            )
            VpnRuntimeBus.updateSnapshot { prev ->
                prev.copy(uplinkBps = -1L, downlinkBps = -1L)
            }
        }
    }

    private fun stopStatusTelemetryClient() {
        try {
            statusClient?.disconnect()
        } catch (_: Exception) {
        }
        statusClient = null
    }

    private fun disconnectInternal(
        userInitiated: Boolean,
        errorMessage: String?,
        verificationUrl: String? = null
    ) {
        connectJob?.cancel()
        connectJob = null
        renewalJob?.cancel()
        renewalJob = null
        watchdogJob?.cancel()
        watchdogJob = null
        urgentRecoveryRequested.set(false)
        gatewayVerificationRequested.set(false)
        recoveryInProgress.set(false)
        activeCandidate = null
        activeEdgeIps = emptyList()
        activeLoopbackPort = 0
        activeLoopbackSecret = ""
        activePassToken = ""
        activePassExpiresAtSec = 0L
        synchronized(recentCollapseTimesMs) { recentCollapseTimesMs.clear() }
        synchronized(recentGatewayErrorTimesMs) { recentGatewayErrorTimesMs.clear() }
        synchronized(failedEdgeIps) { failedEdgeIps.clear() }
        activeSessionId.set(0L)

        VpnRuntimeBus.updateSnapshot { prev ->
            prev.copy(state = VpnConnectionState.DISCONNECTING)
        }

        teardownEngine()
        Libbox.setBearerToken("")
        VpnRuntimeBus.markDisconnected(errorMessage = errorMessage, verificationUrl = verificationUrl)
        appContainer.usageTracker.resetSessionBaseline()

        if (userInitiated) {
            appContainer.store.appendLog(LogLevel.INFO, "TUNNEL", "Disconnected Foxify VPN tunnel.")
        }

        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        stopSelf()
    }

    private fun teardownEngine() {
        releaseTunnelLocks()
        stopStatusTelemetryClient()
        try {
            commandServer?.closeService()
        } catch (_: Exception) {
        }
        try {
            commandServer?.close()
        } catch (_: Exception) {
        }
        commandServer = null
        closeTrackedTunDescriptors()
    }

    private fun currentPortInWatchdog(): Int = activeLoopbackPort

    @Suppress("DEPRECATION")
    private fun hasPhysicalInternetNetwork(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val networks = runCatching { cm.allNetworks }.getOrNull() ?: return true
        for (net in networks) {
            val caps = runCatching { cm.getNetworkCapabilities(net) }.getOrNull() ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            ) {
                return true
            }
        }
        return false
    }

    private fun acquireTunnelLocks() {
        if (wifiLock?.isHeld != true) {
            runCatching {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                if (wm != null) {
                    @Suppress("DEPRECATION")
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    val lock = wm.createWifiLock(mode, "Foxify:VpnTunnel")
                    lock.setReferenceCounted(false)
                    lock.acquire()
                    wifiLock = lock
                }
            }
        }
        if (cpuWakeLock?.isHeld != true) {
            runCatching {
                val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (pm != null) {
                    val wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Foxify:VpnCpuWakeLock")
                    wake.setReferenceCounted(false)
                    wake.acquire()
                    cpuWakeLock = wake
                }
            }
        }
    }

    private fun releaseTunnelLocks() {
        runCatching {
            wifiLock?.let { if (it.isHeld) it.release() }
        }
        wifiLock = null
        runCatching {
            cpuWakeLock?.let { if (it.isHeld) it.release() }
        }
        cpuWakeLock = null
    }

    private fun closeTrackedTunDescriptors() {
        synchronized(openTunDescriptors) {
            for (pfd in openTunDescriptors) {
                try {
                    pfd.close()
                } catch (_: Exception) {
                }
            }
            openTunDescriptors.clear()
        }
    }

    private fun allocateEphemeralLoopbackPort(): Int {
        return try {
            ServerSocket(0).use { it.localPort }
        } catch (_: Exception) {
            29481
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                getString(R.string.vpn_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.vpn_notification_channel_desc)
                setShowBadge(false)
            }
            mgr.createNotificationChannel(channel)
        }
    }

    private fun promoteToForeground(statusText: String, connected: Boolean = false) {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val disconnectIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, FoxifyVpnService::class.java).apply {
                action = ACTION_DISCONNECT
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        val notification = builder
            .setSmallIcon(notificationIconRes(connected))
            .setContentTitle("Foxify VPN")
            .setContentText(statusText)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "Disconnect",
                    disconnectIntent
                ).build()
            )
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun registerIdleReceiver() {
        if (idleReceiverRegistered) return
        try {
            registerReceiver(
                deviceIdleReceiver,
                IntentFilter(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            )
            idleReceiverRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterIdleReceiver() {
        if (!idleReceiverRegistered) return
        try {
            unregisterReceiver(deviceIdleReceiver)
        } catch (_: Exception) {
        }
        idleReceiverRegistered = false
    }
}
