package app.foxify.vpn.ui

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.foxify.vpn.FoxifyApplication
import app.foxify.vpn.model.AppLanguage
import app.foxify.vpn.model.DiagnosticStepResult
import app.foxify.vpn.model.DnsPreset
import app.foxify.vpn.model.FoxifySettings
import app.foxify.vpn.model.IpMode
import app.foxify.vpn.model.LogLevel
import app.foxify.vpn.model.ServerSortMode
import app.foxify.vpn.model.VpnConnectionState
import app.foxify.vpn.network.FxALoginOutcome
import app.foxify.vpn.network.InteractiveVerificationRequiredException
import app.foxify.vpn.vpn.FoxifyVpnService
import app.foxify.vpn.vpn.SingBoxConfigBuilder
import app.foxify.vpn.vpn.VpnRuntimeBus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class AuthSheetStep {
    HIDDEN,
    CREDENTIALS,
    BROWSER_WEBVIEW,
    EMAIL_CODE,
    TOTP_CODE
}

data class AuthUiState(
    val step: AuthSheetStep = AuthSheetStep.HIDDEN,
    val busy: Boolean = false,
    val autoGoogleMode: Boolean = false,
    val emailInput: String = "",
    val errorMessage: String? = null,
    val infoMessage: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as FoxifyApplication).container

    val settings = container.store.settings
    val account = container.store.account
    val entitlement = container.store.entitlement
    val logs = container.store.logs
    val usageSummary = container.usageTracker.summary
    val countries = container.directoryRepo.countries
    val latenciesMs = container.directoryRepo.latenciesMs
    val trafficSnapshot = VpnRuntimeBus.snapshot

    private val _authUi = MutableStateFlow(AuthUiState())
    val authUi: StateFlow<AuthUiState> = _authUi.asStateFlow()

    private val _isRefreshingDirectory = MutableStateFlow(false)
    val isRefreshingDirectory: StateFlow<Boolean> = _isRefreshingDirectory.asStateFlow()

    private val _isPingingAll = MutableStateFlow(false)
    val isPingingAll: StateFlow<Boolean> = _isPingingAll.asStateFlow()

    private val _isRunningDiagnostics = MutableStateFlow(false)
    val isRunningDiagnostics: StateFlow<Boolean> = _isRunningDiagnostics.asStateFlow()

    private val _diagnosticResults = MutableStateFlow<List<DiagnosticStepResult>>(emptyList())
    val diagnosticResults: StateFlow<List<DiagnosticStepResult>> = _diagnosticResults.asStateFlow()

    private val _isRefreshingEntitlement = MutableStateFlow(false)
    val isRefreshingEntitlement: StateFlow<Boolean> = _isRefreshingEntitlement.asStateFlow()

    private val _verificationDialogUrl = MutableStateFlow<String?>(null)
    val verificationDialogUrl: StateFlow<String?> = _verificationDialogUrl.asStateFlow()

    private var launchConnectHandled = false
    private var verificationTriggeredFromSignIn = false

    init {
        viewModelScope.launch {
            if (countries.value.isEmpty()) {
                refreshServerDirectory(silent = true)
            }
        }
    }

    fun shouldAutoConnectOnAppOpen(): Boolean {
        if (launchConnectHandled) return false
        launchConnectHandled = true
        return settings.value.connectOnAppLaunch &&
            account.value != null &&
            trafficSnapshot.value.state == VpnConnectionState.DISCONNECTED
    }

    // ---------------- VPN Tunnel Lifecycle ----------------

    fun startVpnService() {
        val ctx = getApplication<Application>()
        val intent = Intent(ctx, FoxifyVpnService::class.java).apply {
            action = FoxifyVpnService.ACTION_CONNECT
        }
        ContextCompat.startForegroundService(ctx, intent)
    }

    fun stopVpnService() {
        val ctx = getApplication<Application>()
        val intent = Intent(ctx, FoxifyVpnService::class.java).apply {
            action = FoxifyVpnService.ACTION_DISCONNECT
        }
        ctx.startService(intent)
    }

    fun openInteractiveVerification(url: String) {
        verificationTriggeredFromSignIn = false
        _verificationDialogUrl.value = url.ifBlank { "https://accounts.firefox.com/" }
    }

    fun dismissInteractiveVerification() {
        verificationTriggeredFromSignIn = false
        _verificationDialogUrl.value = null
    }

    fun completeInteractiveVerificationAndRetry() {
        val fromSignIn = verificationTriggeredFromSignIn
        verificationTriggeredFromSignIn = false
        _verificationDialogUrl.value = null
        container.controlHttp.cookieJar.importFromWebView(
            listOf(
                "https://firefox.com/",
                "https://accounts.firefox.com/",
                "https://api.accounts.firefox.com/",
                "https://oauth.accounts.firefox.com/",
                "https://profile.accounts.firefox.com/",
                "https://vpn.mozilla.org/"
            )
        )
        container.fastlySolver.markAllTrustedPreferWebView()
        container.store.appendLog(
            LogLevel.INFO,
            "AUTH",
            "Completed interactive verification; retrying via WebView session…"
        )
        if (fromSignIn) {
            _authUi.value = _authUi.value.copy(
                busy = false,
                errorMessage = null,
                infoMessage = "Verification completed. Tap Continue"
            )
        } else {
            startVpnService()
        }
    }

    // ---------------- Server Directory & TCP Ping ----------------

    fun refreshServerDirectory(silent: Boolean = false) {
        if (_isRefreshingDirectory.value) return
        viewModelScope.launch {
            _isRefreshingDirectory.value = true
            try {
                val res = container.directoryRepo.refreshDirectory()
                res.fold(
                    onSuccess = { list ->
                        if (!silent) {
                            container.store.appendLog(
                                LogLevel.INFO,
                                "DIR",
                                "Loaded ${list.size} regions"
                            )
                        }
                    },
                    onFailure = { err ->
                        container.store.appendLog(
                            LogLevel.WARN,
                            "DIR",
                            "Directory refresh failed: ${err.message?.trimEnd('.') ?: "error"}"
                        )
                    }
                )
            } finally {
                _isRefreshingDirectory.value = false
            }
        }
    }

    fun pingAllServers() {
        if (_isPingingAll.value) return
        viewModelScope.launch {
            _isPingingAll.value = true
            try {
                container.directoryRepo.pingAllLocations()
            } finally {
                _isPingingAll.value = false
            }
        }
    }

    fun selectLocation(locationId: String) {
        container.store.updateSettings { it.copy(selectedLocationId = locationId) }
    }

    fun toggleFavoriteLocation(locationId: String) {
        container.store.updateSettings { current ->
            val updated = current.favoriteLocationIds.toMutableSet()
            if (!updated.add(locationId)) {
                updated.remove(locationId)
            }
            current.copy(favoriteLocationIds = updated)
        }
    }

    fun setServerSortMode(mode: ServerSortMode) {
        container.store.updateSettings { it.copy(serverSortMode = mode) }
    }

    // ---------------- Mozilla Account Sign-In / 2FA / Sign-Out ----------------

    fun openSignInSheet() {
        _authUi.value = AuthUiState(step = AuthSheetStep.CREDENTIALS)
    }

    fun openGmailSignIn() {
        _authUi.value = _authUi.value.copy(
            step = AuthSheetStep.BROWSER_WEBVIEW,
            busy = false,
            autoGoogleMode = true,
            errorMessage = null,
            infoMessage = null
        )
    }

    fun openBrowserSignIn() {
        _authUi.value = _authUi.value.copy(
            step = AuthSheetStep.BROWSER_WEBVIEW,
            busy = false,
            autoGoogleMode = false,
            errorMessage = null,
            infoMessage = null
        )
    }

    fun backToCredentialsSignIn() {
        _authUi.value = _authUi.value.copy(
            step = AuthSheetStep.CREDENTIALS,
            busy = false,
            autoGoogleMode = false,
            errorMessage = null,
            infoMessage = null
        )
    }

    fun submitBrowserOAuthCode(
        code: String,
        returnedState: String,
        expectedState: String,
        codeVerifier: String,
        emailHint: String
    ) {
        if (_authUi.value.busy) return
        viewModelScope.launch {
            _authUi.value = _authUi.value.copy(
                busy = true,
                emailInput = emailHint.trim(),
                errorMessage = null,
                infoMessage = null
            )
            try {
                val session = container.fxaClient.completeBrowserOAuthCode(
                    code = code,
                    returnedState = returnedState,
                    expectedState = expectedState,
                    codeVerifier = codeVerifier,
                    hintEmail = emailHint
                )
                container.fastlySolver.markAllTrustedPreferWebView()
                container.store.appendLog(
                    LogLevel.SUCCESS,
                    "AUTH",
                    "Signed in via OAuth (${session.email})"
                )
                _authUi.value = AuthUiState(step = AuthSheetStep.HIDDEN)
                refreshAccountStatus()
            } catch (e: Exception) {
                _authUi.value = _authUi.value.copy(
                    step = AuthSheetStep.CREDENTIALS,
                    busy = false,
                    autoGoogleMode = false,
                    errorMessage = (e.message ?: "Google / Mozilla sign-in failed").trimEnd('.')
                )
            }
        }
    }

    fun submitBrowserSessionToken(sessionToken: String, emailHint: String) {
        if (_authUi.value.busy) return
        viewModelScope.launch {
            _authUi.value = _authUi.value.copy(
                busy = true,
                emailInput = emailHint.trim(),
                errorMessage = null,
                infoMessage = null
            )
            try {
                val session = container.fxaClient.completeBrowserLogin(sessionToken, emailHint)
                container.fastlySolver.markAllTrustedPreferWebView()
                container.store.appendLog(
                    LogLevel.SUCCESS,
                    "AUTH",
                    "Signed in via browser (${session.email})"
                )
                _authUi.value = AuthUiState(step = AuthSheetStep.HIDDEN)
                refreshAccountStatus()
            } catch (e: Exception) {
                _authUi.value = _authUi.value.copy(
                    step = AuthSheetStep.CREDENTIALS,
                    busy = false,
                    autoGoogleMode = false,
                    errorMessage = (e.message ?: "Mozilla browser sign-in failed").trimEnd('.')
                )
            }
        }
    }

    fun dismissSignInSheet() {
        _authUi.value = AuthUiState(step = AuthSheetStep.HIDDEN)
    }

    fun submitCredentials(email: String, password: String) {
        if (_authUi.value.busy) return
        viewModelScope.launch {
            _authUi.value = _authUi.value.copy(
                busy = true,
                emailInput = email.trim(),
                errorMessage = null,
                infoMessage = null
            )
            try {
                when (val outcome = container.fxaClient.startLogin(email, password)) {
                    is FxALoginOutcome.Authorized -> {
                        container.store.appendLog(
                            LogLevel.SUCCESS,
                            "AUTH",
                            "Signed in (${outcome.session.email})"
                        )
                        _authUi.value = AuthUiState(step = AuthSheetStep.HIDDEN)
                        refreshAccountStatus()
                    }
                    is FxALoginOutcome.NeedsEmailCode -> {
                        container.store.appendLog(
                            LogLevel.INFO,
                            "AUTH",
                            "Email verification code requested"
                        )
                        _authUi.value = AuthUiState(
                            step = AuthSheetStep.EMAIL_CODE,
                            busy = false,
                            emailInput = outcome.email
                        )
                    }
                    is FxALoginOutcome.NeedsTotpCode -> {
                        container.store.appendLog(
                            LogLevel.INFO,
                            "AUTH",
                            "TOTP verification code requested"
                        )
                        _authUi.value = AuthUiState(
                            step = AuthSheetStep.TOTP_CODE,
                            busy = false,
                            emailInput = outcome.email
                        )
                    }
                }
            } catch (e: InteractiveVerificationRequiredException) {
                verificationTriggeredFromSignIn = true
                _authUi.value = _authUi.value.copy(
                    busy = false,
                    errorMessage = (e.message ?: "Complete verification to continue").trimEnd('.')
                )
                _verificationDialogUrl.value = e.challengeUrl
            } catch (e: Exception) {
                _authUi.value = _authUi.value.copy(
                    busy = false,
                    errorMessage = (e.message ?: "Mozilla sign-in failed").trimEnd('.')
                )
            }
        }
    }

    fun submitVerificationCode(code: String) {
        val currentStep = _authUi.value.step
        if (_authUi.value.busy || (currentStep != AuthSheetStep.EMAIL_CODE && currentStep != AuthSheetStep.TOTP_CODE)) {
            return
        }
        viewModelScope.launch {
            _authUi.value = _authUi.value.copy(busy = true, errorMessage = null, infoMessage = null)
            try {
                val session = if (currentStep == AuthSheetStep.TOTP_CODE) {
                    container.fxaClient.verifyTotpCode(code)
                } else {
                    container.fxaClient.verifyEmailCode(code)
                }
                container.store.appendLog(
                    LogLevel.SUCCESS,
                    "AUTH",
                    "Account verified (${session.email})"
                )
                _authUi.value = AuthUiState(step = AuthSheetStep.HIDDEN)
                refreshAccountStatus()
            } catch (e: Exception) {
                _authUi.value = _authUi.value.copy(
                    busy = false,
                    errorMessage = (e.message ?: "Verification failed").trimEnd('.')
                )
            }
        }
    }

    fun resendVerificationEmail() {
        if (_authUi.value.busy) return
        viewModelScope.launch {
            _authUi.value = _authUi.value.copy(busy = true, errorMessage = null, infoMessage = null)
            try {
                container.fxaClient.resendEmailCode()
                _authUi.value = _authUi.value.copy(
                    busy = false,
                    infoMessage = "Code sent"
                )
            } catch (e: Exception) {
                _authUi.value = _authUi.value.copy(
                    busy = false,
                    errorMessage = (e.message ?: "Could not resend code").trimEnd('.')
                )
            }
        }
    }

    fun refreshAccountStatus() {
        if (_isRefreshingEntitlement.value || account.value == null) return
        viewModelScope.launch {
            _isRefreshingEntitlement.value = true
            try {
                val ent = container.guardianClient.refreshEntitlementStatus()
                container.store.appendLog(
                    if (ent.hasPassAccess) LogLevel.SUCCESS else LogLevel.WARN,
                    "GUARDIAN",
                    if (ent.hasPassAccess) {
                        "Guardian HTTP/2 pass ready"
                    } else {
                        ent.statusNote.trimEnd('.').ifBlank { "Pass unavailable" }
                    }
                )
            } catch (e: Exception) {
                container.store.appendLog(
                    LogLevel.WARN,
                    "GUARDIAN",
                    "Status check error: ${(e.message ?: "failed").trimEnd('.')}"
                )
            } finally {
                _isRefreshingEntitlement.value = false
            }
        }
    }

    fun signOutAndWipe() {
        viewModelScope.launch {
            if (trafficSnapshot.value.state != VpnConnectionState.DISCONNECTED) {
                stopVpnService()
            }
            container.fxaClient.logoutAndWipe()
            container.store.appendLog(
                LogLevel.INFO,
                "AUTH",
                "Signed out and wiped credentials"
            )
        }
    }

    // ---------------- Settings Updates (Language changeable ONLY in Settings) ----------------

    fun setLanguage(lang: AppLanguage) {
        container.store.updateSettings { it.copy(language = lang, languageExplicitlySet = true) }
    }

    fun updateSettings(transform: (FoxifySettings) -> FoxifySettings) {
        container.store.updateSettings(transform)
    }

    fun setDnsPreset(preset: DnsPreset) {
        container.store.updateSettings { it.copy(dnsPreset = preset) }
    }

    fun updateCustomDohUrl(url: String): String? {
        return try {
            SingBoxConfigBuilder.validateAndParseDoh(DnsPreset.CUSTOM_DOH, url)
            container.store.updateSettings { it.copy(customDohUrl = url.trim()) }
            null
        } catch (e: Exception) {
            (e.message ?: "Invalid HTTPS DoH URL").trimEnd('.')
        }
    }

    fun setIpMode(mode: IpMode) {
        container.store.updateSettings { it.copy(ipMode = mode) }
    }

    // ---------------- Diagnostics & Activity Logs ----------------

    fun runDirectDiagnostics() {
        if (_isRunningDiagnostics.value) return
        viewModelScope.launch {
            _isRunningDiagnostics.value = true
            try {
                val results = container.diagnosticsRunner.runAll(settings.value.selectedLocationId)
                _diagnosticResults.value = results
                val passCount = results.count { it.passed }
                container.store.appendLog(
                    if (passCount == results.size) LogLevel.SUCCESS else LogLevel.WARN,
                    "DIAG",
                    "Diagnostics finished: $passCount/${results.size} passed"
                )
            } finally {
                _isRunningDiagnostics.value = false
            }
        }
    }

    fun clearActivityLogs() {
        container.store.clearLogs()
    }

    fun readBundledNoticeText(fileName: String): String {
        return try {
            getApplication<Application>().assets.open("notices/$fileName")
                .bufferedReader()
                .use { it.readText() }
        } catch (_: Exception) {
            "Notice file $fileName unavailable"
        }
    }
}
