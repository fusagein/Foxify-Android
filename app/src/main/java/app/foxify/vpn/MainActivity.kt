package app.foxify.vpn

import android.Manifest
import android.app.Activity
import android.graphics.Color
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.foxify.vpn.model.VpnConnectionState
import app.foxify.vpn.ui.MainViewModel
import app.foxify.vpn.ui.components.FoxifyFloatingBottomNav
import app.foxify.vpn.ui.components.FoxifyTab
import app.foxify.vpn.ui.i18n.FoxifyI18n
import app.foxify.vpn.ui.screens.AccountSignInSheet
import app.foxify.vpn.ui.screens.HomeScreen
import app.foxify.vpn.ui.screens.InteractiveVerificationDialog
import app.foxify.vpn.ui.screens.ServersScreen
import app.foxify.vpn.ui.screens.SettingsScreen
import app.foxify.vpn.ui.screens.StatsActivityScreen
import app.foxify.vpn.ui.theme.FoxifyColors
import app.foxify.vpn.ui.theme.FoxifyTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        setContent {
            val vm: MainViewModel = viewModel()
            val settings by vm.settings.collectAsStateWithLifecycle()
            val account by vm.account.collectAsStateWithLifecycle()
            val entitlement by vm.entitlement.collectAsStateWithLifecycle()
            val logs by vm.logs.collectAsStateWithLifecycle()
            val usage by vm.usageSummary.collectAsStateWithLifecycle()
            val countries by vm.countries.collectAsStateWithLifecycle()
            val latencies by vm.latenciesMs.collectAsStateWithLifecycle()
            val traffic by vm.trafficSnapshot.collectAsStateWithLifecycle()
            val authUi by vm.authUi.collectAsStateWithLifecycle()
            val isRefreshingDir by vm.isRefreshingDirectory.collectAsStateWithLifecycle()
            val isPinging by vm.isPingingAll.collectAsStateWithLifecycle()
            val isRunningDiag by vm.isRunningDiagnostics.collectAsStateWithLifecycle()
            val diagResults by vm.diagnosticResults.collectAsStateWithLifecycle()
            val verificationDialogUrl by vm.verificationDialogUrl.collectAsStateWithLifecycle()

            var activeTab by rememberSaveable { mutableStateOf(FoxifyTab.CONNECT) }
            var autoVerifyCountForAttempt by rememberSaveable { mutableIntStateOf(0) }
            val context = LocalContext.current

            val notificationPermLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission()
            ) {
            }

            val vpnConsentLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.StartActivityForResult()
            ) { res ->
                if (res.resultCode == Activity.RESULT_OK) {
                    vm.startVpnService()
                }
            }

            fun requestConnectWithConsent() {
                autoVerifyCountForAttempt = 0
                if (account == null) {
                    vm.openSignInSheet()
                    return
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                val prepareIntent = VpnService.prepare(context)
                if (prepareIntent != null) {
                    vpnConsentLauncher.launch(prepareIntent)
                } else {
                    vm.startVpnService()
                }
            }

            LaunchedEffect(account, settings.connectOnAppLaunch) {
                if (vm.shouldAutoConnectOnAppOpen()) {
                    requestConnectWithConsent()
                }
            }

            LaunchedEffect(traffic.state, traffic.verificationUrl) {
                if (traffic.state == VpnConnectionState.CONNECTED || traffic.state == VpnConnectionState.DISCONNECTED) {
                    autoVerifyCountForAttempt = 0
                } else if (traffic.state == VpnConnectionState.ERROR &&
                    !traffic.verificationUrl.isNullOrBlank() &&
                    autoVerifyCountForAttempt == 0
                ) {
                    autoVerifyCountForAttempt = 1
                    vm.openInteractiveVerification(traffic.verificationUrl!!)
                }
            }

            val strings = FoxifyI18n.forLanguage(settings.language)

            FoxifyTheme(language = settings.language) {
                val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                val screenContentPadding = PaddingValues(
                    top = topInset + 8.dp,
                    bottom = bottomInset + 96.dp
                )

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(FoxifyColors.Bg),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Box(
                        modifier = Modifier
                            .widthIn(max = 520.dp)
                            .fillMaxSize()
                    ) {
                        Crossfade(
                            targetState = activeTab,
                            animationSpec = tween(durationMillis = 200),
                            label = "tabTransition"
                        ) { tab ->
                            when (tab) {
                                FoxifyTab.CONNECT -> HomeScreen(
                                    settings = settings,
                                    account = account,
                                    countries = countries,
                                    latenciesMs = latencies,
                                    traffic = traffic,
                                    strings = strings,
                                    onTogglePower = {
                                        when (traffic.state) {
                                            VpnConnectionState.CONNECTED,
                                            VpnConnectionState.CONNECTING -> vm.stopVpnService()
                                            VpnConnectionState.DISCONNECTED,
                                            VpnConnectionState.ERROR -> requestConnectWithConsent()
                                            VpnConnectionState.DISCONNECTING -> Unit
                                        }
                                    },
                                    onOpenLocations = { activeTab = FoxifyTab.SERVERS },
                                    onOpenSignIn = { vm.openSignInSheet() },
                                    onOpenVerification = { vm.openInteractiveVerification(it) },
                                    contentPadding = screenContentPadding
                                )

                                FoxifyTab.SERVERS -> ServersScreen(
                                    settings = settings,
                                    countries = countries,
                                    latenciesMs = latencies,
                                    isRefreshing = isRefreshingDir,
                                    isPinging = isPinging,
                                    strings = strings,
                                    onSelectLocation = { locId ->
                                        vm.selectLocation(locId)
                                        activeTab = FoxifyTab.CONNECT
                                    },
                                    onToggleFavorite = { vm.toggleFavoriteLocation(it) },
                                    onSortChange = { vm.setServerSortMode(it) },
                                    onRefreshDirectory = { vm.refreshServerDirectory(silent = false) },
                                    onPingAll = { vm.pingAllServers() },
                                    contentPadding = screenContentPadding
                                )

                                FoxifyTab.STATS -> StatsActivityScreen(
                                    usage = usage,
                                    logs = logs,
                                    strings = strings,
                                    onClearLogs = { vm.clearActivityLogs() },
                                    contentPadding = screenContentPadding
                                )

                                FoxifyTab.SETTINGS -> SettingsScreen(
                                    settings = settings,
                                    account = account,
                                    entitlement = entitlement,
                                    isRunningDiagnostics = isRunningDiag,
                                    diagnosticResults = diagResults,
                                    strings = strings,
                                    onOpenSignIn = { vm.openSignInSheet() },
                                    onSignOut = { vm.signOutAndWipe() },
                                    onSetLanguage = { vm.setLanguage(it) },
                                    onUpdateSettings = { vm.updateSettings(it) },
                                    onSetDnsPreset = { vm.setDnsPreset(it) },
                                    onSaveCustomDoh = { vm.updateCustomDohUrl(it) },
                                    onSetIpMode = { vm.setIpMode(it) },
                                    onRunDiagnostics = { vm.runDirectDiagnostics() },
                                    onReadLicenseFile = { vm.readBundledNoticeText(it) },
                                    contentPadding = screenContentPadding
                                )
                            }
                        }

                        FoxifyFloatingBottomNav(
                            activeTab = activeTab,
                            strings = strings,
                            onSelectTab = { activeTab = it },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .padding(horizontal = 18.dp, vertical = 10.dp)
                        )
                    }

                    AccountSignInSheet(
                        authUi = authUi,
                        strings = strings,
                        onDismiss = { vm.dismissSignInSheet() },
                        onOpenGmailSignIn = { vm.openGmailSignIn() },
                        onOpenBrowserSignIn = { vm.openBrowserSignIn() },
                        onBackToCredentials = { vm.backToCredentialsSignIn() },
                        onSubmitBrowserOAuthCode = { code, state, expectedState, verifier, email ->
                            vm.submitBrowserOAuthCode(code, state, expectedState, verifier, email)
                        },
                        onSubmitBrowserSession = { token, email -> vm.submitBrowserSessionToken(token, email) },
                        onSubmitCredentials = { email, pw -> vm.submitCredentials(email, pw) },
                        onSubmitCode = { code -> vm.submitVerificationCode(code) },
                        onResendEmailCode = { vm.resendVerificationEmail() }
                    )

                    InteractiveVerificationDialog(
                        url = verificationDialogUrl,
                        strings = strings,
                        onDismiss = { vm.dismissInteractiveVerification() },
                        onComplete = { vm.completeInteractiveVerificationAndRetry() }
                    )
                }
            }
        }
    }
}
