package app.foxify.vpn.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.foxify.vpn.data.FlagCatalog
import app.foxify.vpn.model.AccountSession
import app.foxify.vpn.model.FoxifySettings
import app.foxify.vpn.model.TrafficSnapshot
import app.foxify.vpn.model.VpnConnectionState
import app.foxify.vpn.model.VpnCountry
import app.foxify.vpn.ui.components.FlagBadge
import app.foxify.vpn.ui.components.FoxifyStatusTag
import app.foxify.vpn.ui.components.ParticleVortexButton
import app.foxify.vpn.ui.components.TablerIcon
import app.foxify.vpn.ui.components.TablerIcons
import app.foxify.vpn.ui.i18n.FoxifyI18n
import app.foxify.vpn.ui.i18n.FoxifyStrings
import app.foxify.vpn.ui.theme.FoxifyColors
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(
    settings: FoxifySettings,
    account: AccountSession?,
    countries: List<VpnCountry>,
    latenciesMs: Map<String, Long>,
    traffic: TrafficSnapshot,
    strings: FoxifyStrings,
    onTogglePower: () -> Unit,
    onOpenLocations: () -> Unit,
    onOpenSignIn: () -> Unit,
    onOpenVerification: (String) -> Unit,
    contentPadding: PaddingValues
) {
    var elapsedSec by remember { mutableLongStateOf(0L) }

    LaunchedEffect(traffic.state, traffic.connectedSinceEpochMs) {
        if (traffic.state == VpnConnectionState.CONNECTED && traffic.connectedSinceEpochMs > 0L) {
            while (true) {
                elapsedSec = ((System.currentTimeMillis() - traffic.connectedSinceEpochMs) / 1000L)
                    .coerceAtLeast(0L)
                delay(1000L)
            }
        } else {
            elapsedSec = 0L
        }
    }

    val powerLabel = when (traffic.state) {
        VpnConnectionState.DISCONNECTED -> strings.powerConnect
        VpnConnectionState.CONNECTING -> strings.powerConnecting
        VpnConnectionState.CONNECTED -> strings.powerConnected
        VpnConnectionState.DISCONNECTING -> strings.powerDisconnecting
        VpnConnectionState.ERROR -> strings.powerError
    }

    val activeCand = traffic.activeCandidate
    val resolvedLoc = remember(settings.selectedLocationId, countries, activeCand, strings.isFa) {
        resolveLocationPresentation(
            selectedId = settings.selectedLocationId,
            countries = countries,
            activeCandidate = activeCand,
            strings = strings
        )
    }
    val measuredPing = latenciesMs[settings.selectedLocationId]

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.weight(1f))

        // Concise Sign-In Banner if not signed in yet
        if (account == null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(FoxifyColors.AccentSubtle)
                    .border(1.dp, FoxifyColors.Accent.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TablerIcon(
                    icon = TablerIcons.User,
                    tint = FoxifyColors.Accent,
                    size = 19.dp
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = strings.signInPromptBanner,
                    style = MaterialTheme.typography.bodyMedium.copy(color = FoxifyColors.TextPrimary),
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Button(
                    onClick = onOpenSignIn,
                    colors = ButtonDefaults.buttonColors(containerColor = FoxifyColors.Accent),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = strings.signInBtnShort,
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = FoxifyColors.TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        // 48-Particle Orbital Vortex Power Button (FIX #2: Larger Core & Button)
        ParticleVortexButton(
            state = traffic.state,
            powerLabel = powerLabel,
            onClick = onTogglePower
        )

        // Session Timer ONLY (no tap-to-connect hint text)
        Text(
            text = FoxifyI18n.formatDurationHms(elapsedSec),
            style = MaterialTheme.typography.headlineMedium.copy(
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum",
                color = if (traffic.state == VpnConnectionState.CONNECTED) {
                    FoxifyColors.TextPrimary
                } else {
                    FoxifyColors.TextMuted
                }
            )
        )

        Spacer(modifier = Modifier.height(12.dp))

        // Error Banner (if last connection attempt failed)
        if (!traffic.lastError.isNullOrBlank()) {
            val needsInteractive = !traffic.verificationUrl.isNullOrBlank() ||
                traffic.lastError.contains("interactive verification", ignoreCase = true)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(FoxifyColors.DangerSubtle)
                    .border(1.dp, FoxifyColors.Danger.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TablerIcon(
                    icon = TablerIcons.AlertTriangle,
                    tint = FoxifyColors.Danger,
                    size = 18.dp
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = traffic.lastError.trimEnd('.'),
                    style = MaterialTheme.typography.bodyMedium.copy(color = FoxifyColors.Danger),
                    modifier = Modifier.weight(1f)
                )
                if (needsInteractive) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            onOpenVerification(
                                traffic.verificationUrl ?: "https://accounts.firefox.com/"
                            )
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = FoxifyColors.Danger),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = strings.verifyBotCheckBtn,
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold
                            )
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(22.dp))

        // Selected Location Selector Card (`.server-card` from HTML)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(FoxifyColors.BgSurface)
                .border(1.dp, FoxifyColors.BorderSubtle, RoundedCornerShape(18.dp))
                .clickable { onOpenLocations() }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FlagBadge(countryCode = resolvedLoc.flagCode, size = 38.dp)
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = resolvedLoc.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = resolvedLoc.subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (measuredPing != null && measuredPing > 0L) {
                FoxifyStatusTag(
                    text = "${measuredPing} ms",
                    color = when {
                        measuredPing < 90L -> FoxifyColors.Success
                        measuredPing < 200L -> FoxifyColors.Warning
                        else -> FoxifyColors.Accent
                    }
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            TablerIcon(
                icon = if (strings.isFa) TablerIcons.ChevronLeft else TablerIcons.ChevronRight,
                tint = FoxifyColors.TextSecondary,
                size = 18.dp
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Real Download / Upload Throughput Cards (`.speed-grid` from HTML)
        val isConnected = traffic.state == VpnConnectionState.CONNECTED
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SpeedStatCard(
                label = strings.downloadLabel,
                icon = TablerIcons.ArrowDown,
                iconColor = FoxifyColors.Accent,
                speedValue = if (isConnected) FoxifyI18n.formatSpeedBps(traffic.downlinkBps) else "—",
                totalSub = if (isConnected) FoxifyI18n.formatBytes(traffic.sessionDownlinkBytes) else "—",
                modifier = Modifier.weight(1f)
            )
            SpeedStatCard(
                label = strings.uploadLabel,
                icon = TablerIcons.ArrowUp,
                iconColor = FoxifyColors.Success,
                speedValue = if (isConnected) FoxifyI18n.formatSpeedBps(traffic.uplinkBps) else "—",
                totalSub = if (isConnected) FoxifyI18n.formatBytes(traffic.sessionUplinkBytes) else "—",
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.weight(1f))
    }
}

@Composable
private fun SpeedStatCard(
    label: String,
    icon: ImageVector,
    iconColor: Color,
    speedValue: String,
    totalSub: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(FoxifyColors.BgSurface)
            .border(1.dp, FoxifyColors.BorderSubtle, RoundedCornerShape(18.dp))
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium
            )
            TablerIcon(
                icon = icon,
                tint = iconColor,
                size = 16.dp
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = speedValue,
            style = MaterialTheme.typography.titleLarge.copy(
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum"
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = totalSub,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
        )
    }
}

private data class LocationPresentation(
    val flagCode: String,
    val title: String,
    val subtitle: String
)

private fun resolveLocationPresentation(
    selectedId: String,
    countries: List<VpnCountry>,
    activeCandidate: app.foxify.vpn.model.ProxyCandidate?,
    strings: FoxifyStrings
): LocationPresentation {
    if (activeCandidate != null) {
        val cName = FlagCatalog.localizedCountryName(
            activeCandidate.countryCode,
            activeCandidate.countryName,
            strings.isFa
        )
        return LocationPresentation(
            flagCode = activeCandidate.countryCode,
            title = cName,
            subtitle = activeCandidate.cityName
        )
    }
    if (selectedId.isBlank() || selectedId.equals("auto", ignoreCase = true) || selectedId.equals("REC", ignoreCase = true)) {
        return LocationPresentation(
            flagCode = "REC",
            title = strings.fastestAvailableTitle,
            subtitle = strings.fastestAvailableSub
        )
    }
    val parts = selectedId.split('/', limit = 2)
    val cCode = parts[0]
    val cityCode = parts.getOrNull(1).orEmpty()
    val country = countries.firstOrNull { it.code.equals(cCode, ignoreCase = true) }
    val cTitle = FlagCatalog.localizedCountryName(
        cCode,
        country?.name ?: cCode,
        strings.isFa
    )
    val cityName = if (cityCode.isNotEmpty()) {
        country?.cities?.firstOrNull { it.code.equals(cityCode, ignoreCase = true) }?.name ?: cityCode
    } else {
        val count = country?.usableServerCount ?: 0
        if (count > 0) "$count ${strings.serversCountSuffix}" else "HTTP/2"
    }
    return LocationPresentation(
        flagCode = cCode,
        title = cTitle,
        subtitle = cityName
    )
}
