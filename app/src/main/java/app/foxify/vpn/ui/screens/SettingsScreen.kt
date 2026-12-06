package app.foxify.vpn.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.foxify.vpn.model.AccountSession
import app.foxify.vpn.model.AppLanguage
import app.foxify.vpn.model.DiagnosticStepResult
import app.foxify.vpn.model.DnsPreset
import app.foxify.vpn.model.FoxifySettings
import app.foxify.vpn.model.GuardianEntitlement
import app.foxify.vpn.model.IpMode
import app.foxify.vpn.ui.components.FoxifySelectRow
import app.foxify.vpn.ui.components.FoxifyStatusTag
import app.foxify.vpn.ui.components.FoxifySwitch
import app.foxify.vpn.ui.components.TablerIcon
import app.foxify.vpn.ui.components.TablerIcons
import app.foxify.vpn.ui.i18n.FoxifyI18n
import app.foxify.vpn.ui.i18n.FoxifyStrings
import app.foxify.vpn.ui.theme.FoxifyColors

@Composable
fun SettingsScreen(
    settings: FoxifySettings,
    account: AccountSession?,
    entitlement: GuardianEntitlement?,
    isRunningDiagnostics: Boolean,
    diagnosticResults: List<DiagnosticStepResult>,
    strings: FoxifyStrings,
    onOpenSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onSetLanguage: (AppLanguage) -> Unit,
    onUpdateSettings: ((FoxifySettings) -> FoxifySettings) -> Unit,
    onSetDnsPreset: (DnsPreset) -> Unit,
    onSaveCustomDoh: (String) -> String?,
    onSetIpMode: (IpMode) -> Unit,
    onRunDiagnostics: () -> Unit,
    onReadLicenseFile: (String) -> String,
    contentPadding: PaddingValues
) {
    val context = LocalContext.current
    var customDohDraft by remember(settings.customDohUrl) { mutableStateOf(settings.customDohUrl) }
    var customDohError by remember { mutableStateOf<String?>(null) }
    var showLicensesDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(horizontal = 20.dp)
    ) {
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = strings.settingsTitle,
            style = MaterialTheme.typography.headlineMedium
        )
        Spacer(modifier = Modifier.height(14.dp))

        // 1. Mozilla Account Card (`.account-card` from HTML with Tabler `user` avatar)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(FoxifyColors.BgSurface)
                .border(1.dp, FoxifyColors.BorderStrong, RoundedCornerShape(18.dp))
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(FoxifyColors.AccentSubtle)
                        .border(1.dp, FoxifyColors.Accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    TablerIcon(
                        icon = TablerIcons.User,
                        tint = FoxifyColors.Accent,
                        size = 22.dp
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = strings.accountSectionTitle,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = account?.email ?: strings.accountSignedOutDesc,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                // FIX #5: Removed Keystore badge
            }

            if (account == null) {
                Spacer(modifier = Modifier.height(14.dp))
                Button(
                    onClick = onOpenSignIn,
                    colors = ButtonDefaults.buttonColors(containerColor = FoxifyColors.Accent),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TablerIcon(
                        icon = TablerIcons.Login,
                        tint = FoxifyColors.TextPrimary,
                        size = 17.dp
                    )
                    Spacer(modifier = Modifier.width(7.dp))
                    Text(
                        text = strings.signInMozillaBtn,
                        color = FoxifyColors.TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            } else {
                // FIX #5: Removed Pass active/unavailable status tags
                if (entitlement != null && entitlement.hasQuotaField && entitlement.maxBytes > 0L) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "${strings.accountQuotaLabel}: ${FoxifyI18n.formatBytes(entitlement.quotaRemainingBytes)} / ${FoxifyI18n.formatBytes(entitlement.maxBytes)}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                    )
                }

                if (entitlement?.statusNote?.isNotBlank() == true && !(entitlement?.hasPassAccess == true)) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = entitlement.statusNote.trimEnd('.'),
                        style = MaterialTheme.typography.labelSmall.copy(color = FoxifyColors.Warning)
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                OutlinedButton(
                    onClick = onSignOut,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TablerIcon(
                        icon = TablerIcons.Logout,
                        tint = FoxifyColors.Danger,
                        size = 15.dp
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = strings.signOutBtn,
                        color = FoxifyColors.Danger
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // 2. General Group (ONLY place where App Language can be changed!)
        CollapsibleSettingsGroup(
            icon = TablerIcons.Adjustments,
            title = strings.groupGeneral,
            initiallyExpanded = false
        ) {
            FoxifySelectRow(
                title = strings.settingLanguage,
                description = strings.settingLanguageDesc,
                selectedValue = settings.language,
                options = listOf(AppLanguage.FA, AppLanguage.EN),
                optionLabel = { if (it == AppLanguage.FA) "فارسی" else "English" },
                onSelect = onSetLanguage
            )
            GroupDivider()
            SwitchSettingRow(
                title = strings.settingConnectOnLaunch,
                description = strings.settingConnectOnLaunchDesc,
                checked = settings.connectOnAppLaunch,
                onCheckedChange = { enabled -> onUpdateSettings { it.copy(connectOnAppLaunch = enabled) } }
            )
            GroupDivider()
            SwitchSettingRow(
                title = strings.settingAlternateServers,
                description = strings.settingAlternateServersDesc,
                checked = settings.tryAlternateServers,
                onCheckedChange = { enabled -> onUpdateSettings { it.copy(tryAlternateServers = enabled) } }
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 3. Tunnel & DNS Group
        CollapsibleSettingsGroup(
            icon = TablerIcons.World,
            title = strings.groupTunnelDns,
            initiallyExpanded = false
        ) {
            FoxifySelectRow(
                title = strings.settingDnsProvider,
                description = strings.settingDnsProviderDesc,
                selectedValue = settings.dnsPreset,
                options = DnsPreset.entries,
                optionLabel = { strings.dnsLabel(it) },
                onSelect = onSetDnsPreset
            )
            if (settings.dnsPreset == DnsPreset.CUSTOM_DOH) {
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = customDohDraft,
                    onValueChange = {
                        customDohDraft = it
                        customDohError = onSaveCustomDoh(it)
                    },
                    label = { Text(strings.settingCustomDohUrl) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (customDohError != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = customDohError!!,
                        style = MaterialTheme.typography.labelSmall.copy(color = FoxifyColors.Danger)
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
            GroupDivider()
            FoxifySelectRow(
                title = strings.settingIpMode,
                description = strings.settingIpModeDesc,
                selectedValue = settings.ipMode,
                options = IpMode.entries,
                optionLabel = { strings.ipModeLabel(it) },
                onSelect = onSetIpMode
            )
            GroupDivider()
            SwitchSettingRow(
                title = strings.settingBypassLan,
                description = strings.settingBypassLanDesc,
                checked = settings.bypassLan,
                onCheckedChange = { enabled -> onUpdateSettings { it.copy(bypassLan = enabled) } }
            )
            GroupDivider()
            FoxifySelectRow(
                title = strings.settingMtu,
                description = strings.settingMtuDesc,
                selectedValue = settings.mtu,
                options = listOf(1280, 1360, 1400, 1420, 1480, 1500),
                optionLabel = { "$it" },
                onSelect = { mtu -> onUpdateSettings { it.copy(mtu = mtu) } }
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 4. Protocol & TLS Group
        CollapsibleSettingsGroup(
            icon = TablerIcons.Server,
            title = strings.groupProtocolDpi,
            initiallyExpanded = false
        ) {
            SwitchSettingRow(
                title = strings.settingTlsFragment,
                description = strings.settingTlsFragmentDesc,
                checked = settings.tlsFragmentEnabled,
                onCheckedChange = { enabled -> onUpdateSettings { it.copy(tlsFragmentEnabled = enabled) } }
            )
            GroupDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = strings.settingProtocolTitle, style = MaterialTheme.typography.bodyLarge)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(text = strings.settingProtocolDesc, style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(modifier = Modifier.width(8.dp))
                // FIX #5: Removed Check badge
            }
            GroupDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = strings.settingUdpUnsupported,
                    style = MaterialTheme.typography.bodyLarge.copy(color = FoxifyColors.TextSecondary),
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                FoxifyStatusTag(text = strings.badgeUnsupported, color = FoxifyColors.TextSecondary)
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 5. System VPN & Pending Features
        CollapsibleSettingsGroup(
            icon = TablerIcons.Shield,
            title = strings.groupSecurityPending,
            initiallyExpanded = false
        ) {
            DisabledPendingRow(
                title = strings.settingKillSwitch,
                description = strings.settingKillSwitchDesc,
                badgeText = strings.badgeDisabled
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    try {
                        context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
                    } catch (_: Exception) {
                        context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
                    }
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                TablerIcon(
                    icon = TablerIcons.ExternalLink,
                    tint = FoxifyColors.Accent,
                    size = 15.dp
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = strings.openAndroidVpnSettingsBtn,
                    color = FoxifyColors.Accent,
                    fontWeight = FontWeight.SemiBold
                )
            }
            GroupDivider()
            DisabledPendingRow(
                title = strings.settingSplitTunnel,
                description = strings.settingSplitTunnelDesc,
                badgeText = strings.badgeDisabled
            )
            GroupDivider()
            DisabledPendingRow(
                title = strings.settingAutoReconnect,
                description = strings.settingAutoReconnectDesc,
                badgeText = strings.badgeDisabled
            )
            GroupDivider()
            DisabledPendingRow(
                title = strings.settingWifiAutoConnect,
                description = strings.settingWifiAutoConnectDesc,
                badgeText = strings.badgeDisabled
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 6. Diagnostics
        CollapsibleSettingsGroup(
            icon = TablerIcons.Activity,
            title = strings.groupDiagnostics,
            initiallyExpanded = false
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = strings.diagnosticsSub,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Button(
                    onClick = onRunDiagnostics,
                    enabled = !isRunningDiagnostics,
                    colors = ButtonDefaults.buttonColors(containerColor = FoxifyColors.AccentSubtle),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = if (isRunningDiagnostics) strings.runningDiagnostics else strings.runDiagnosticsBtn,
                        color = FoxifyColors.Accent,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            if (diagnosticResults.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                for (step in diagnosticResults) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TablerIcon(
                            icon = if (step.passed) TablerIcons.Check else TablerIcons.X,
                            tint = if (step.passed) FoxifyColors.Success else FoxifyColors.Danger,
                            size = 16.dp
                        )
                        Spacer(modifier = Modifier.width(9.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (strings.isFa) step.titleFa else step.titleEn,
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)
                            )
                            Text(
                                text = step.detail.trimEnd('.'),
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        FoxifyStatusTag(
                            text = "${step.durationMs}ms",
                            color = if (step.passed) FoxifyColors.Success else FoxifyColors.Danger
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 7. Engine & Open-Source Licenses (including Tabler Icons MIT!)
        CollapsibleSettingsGroup(
            icon = TablerIcons.License,
            title = strings.groupAboutLicenses,
            initiallyExpanded = false
        ) {
            Text(
                text = strings.engineVersionLabel,
                style = MaterialTheme.typography.bodyMedium.copy(color = FoxifyColors.TextPrimary)
            )
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedButton(
                onClick = { showLicensesDialog = true },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = strings.viewLicensesBtn,
                    color = FoxifyColors.TextPrimary
                )
            }
        }

        Spacer(modifier = Modifier.height(22.dp))

        // App Branding & Team Footer
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = "Foxify",
                        style = MaterialTheme.typography.titleMedium.copy(
                            color = FoxifyColors.TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    FoxifyStatusTag(
                        text = "BETA",
                        color = FoxifyColors.Accent
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Made By PICXY Team",
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = FoxifyColors.TextSecondary
                    )
                )
            }
        }
    }

    if (showLicensesDialog) {
        LicensesViewerDialog(
            onReadFile = onReadLicenseFile,
            onDismiss = { showLicensesDialog = false }
        )
    }
}

@Composable
private fun CollapsibleSettingsGroup(
    icon: ImageVector,
    title: String,
    initiallyExpanded: Boolean,
    content: @Composable () -> Unit
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(FoxifyColors.BgSurface)
            .border(1.dp, FoxifyColors.BorderSubtle, RoundedCornerShape(18.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TablerIcon(
                    icon = icon,
                    tint = FoxifyColors.Accent,
                    size = 18.dp
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(color = FoxifyColors.Accent)
                )
            }
            TablerIcon(
                icon = if (expanded) TablerIcons.ChevronUp else TablerIcons.ChevronDown,
                tint = FoxifyColors.TextSecondary,
                size = 16.dp
            )
        }
        if (expanded) {
            Spacer(modifier = Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Spacer(modifier = Modifier.height(2.dp))
            Text(text = description, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(modifier = Modifier.width(12.dp))
        FoxifySwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = true)
    }
}

@Composable
private fun DisabledPendingRow(
    title: String,
    description: String,
    badgeText: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge.copy(color = FoxifyColors.TextSecondary)
                )
                Spacer(modifier = Modifier.width(8.dp))
                FoxifyStatusTag(text = badgeText, color = FoxifyColors.Warning)
            }
            Spacer(modifier = Modifier.height(3.dp))
            Text(text = description, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(modifier = Modifier.width(12.dp))
        FoxifySwitch(checked = false, onCheckedChange = {}, enabled = false)
    }
}

@Composable
private fun GroupDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(vertical = 4.dp),
        thickness = 1.dp,
        color = FoxifyColors.BorderSubtle
    )
}

@Composable
private fun LicensesViewerDialog(
    onReadFile: (String) -> String,
    onDismiss: () -> Unit
) {
    val files = listOf(
        "sing-box (GPL-3.0)" to "LICENSE-sing-box.txt",
        "GNU GPL v3.0" to "GPL-3.0.txt",
        "Tabler Icons (MIT)" to "TABLER-LICENSE.txt",
        "Vazirmatn Font (OFL-1.1)" to "LICENSE-Vazirmatn-OFL.txt",
        "Inter Font (OFL-1.1)" to "OFL-1.1.txt",
        "flag-icons (MIT)" to "LICENSE-flag-icons.txt"
    )
    var selectedIdx by remember { mutableStateOf(0) }
    val licenseText = remember(selectedIdx) { onReadFile(files[selectedIdx].second) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FoxifyColors.BgSurface,
        title = {
            Text("Open-Source Licenses", color = FoxifyColors.TextPrimary)
        },
        text = {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    files.forEachIndexed { idx, _ ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (idx == selectedIdx) FoxifyColors.Accent else FoxifyColors.BgElevated)
                                .clickable { selectedIdx = idx }
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "${idx + 1}",
                                style = MaterialTheme.typography.labelSmall.copy(color = FoxifyColors.TextPrimary)
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = files[selectedIdx].first,
                    style = MaterialTheme.typography.titleMedium.copy(color = FoxifyColors.Accent)
                )
                Spacer(modifier = Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(260.dp)
                        .verticalScroll(rememberScrollState())
                        .background(FoxifyColors.Bg)
                        .padding(10.dp)
                ) {
                    Text(
                        text = licenseText,
                        style = MaterialTheme.typography.labelSmall.copy(color = FoxifyColors.TextSecondary)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = FoxifyColors.Accent)
            }
        }
    )
}
