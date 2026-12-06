package app.foxify.vpn.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.foxify.vpn.model.VpnConnectionState
import app.foxify.vpn.ui.theme.FoxifyColors
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

private data class OrbitalParticle(
    var angleRad: Float,
    val baseRadiusFactor: Float,
    val angularVelocity: Float,
    val sizeDp: Float,
    val phaseOffset: Float,
    val alphaBase: Float
)

/**
 * Native Jetpack Compose reconstruction of the 252dp 48-particle orbital vortex
 * and 172dp tactile power button core (`.b39-core`) from `foxify-vpn-updated (1).html`,
 * using the authentic Tabler `power` vector icon + state label inside the core.
 */
@Composable
fun ParticleVortexButton(
    state: VpnConnectionState,
    powerLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val particles = remember {
        val rng = Random(42)
        List(48) { idx ->
            OrbitalParticle(
                angleRad = (idx.toFloat() / 48f) * (Math.PI.toFloat() * 2f) + rng.nextFloat() * 0.2f,
                baseRadiusFactor = 0.72f + rng.nextFloat() * 0.24f,
                angularVelocity = (0.35f + rng.nextFloat() * 0.55f) * (if (idx % 2 == 0) 1f else -0.7f),
                sizeDp = 1.6f + rng.nextFloat() * 2.4f,
                phaseOffset = rng.nextFloat() * 6.28f,
                alphaBase = 0.28f + rng.nextFloat() * 0.52f
            )
        }
    }

    var elapsedTimeSec by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        var lastNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                if (lastNanos != 0L) {
                    val dt = ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    val speedMultiplier = when (state) {
                        VpnConnectionState.CONNECTING, VpnConnectionState.DISCONNECTING -> 3.2f
                        VpnConnectionState.CONNECTED -> 1.35f
                        VpnConnectionState.ERROR -> 0.8f
                        VpnConnectionState.DISCONNECTED -> 0.45f
                    }
                    elapsedTimeSec += dt
                    for (p in particles) {
                        p.angleRad = (p.angleRad + p.angularVelocity * speedMultiplier * dt) % (Math.PI.toFloat() * 2f)
                    }
                }
                lastNanos = frameNanos
            }
        }
    }

    val primaryGlowColor by animateColorAsState(
        targetValue = when (state) {
            VpnConnectionState.CONNECTED -> FoxifyColors.Success
            VpnConnectionState.CONNECTING, VpnConnectionState.DISCONNECTING -> FoxifyColors.Accent
            VpnConnectionState.ERROR -> FoxifyColors.Danger
            VpnConnectionState.DISCONNECTED -> FoxifyColors.TextMuted
        },
        animationSpec = tween(durationMillis = 420),
        label = "vortexGlow"
    )

    val ringBorderColor by animateColorAsState(
        targetValue = when (state) {
            VpnConnectionState.CONNECTED -> FoxifyColors.Success.copy(alpha = 0.75f)
            VpnConnectionState.CONNECTING, VpnConnectionState.DISCONNECTING -> FoxifyColors.Accent.copy(alpha = 0.85f)
            VpnConnectionState.ERROR -> FoxifyColors.Danger.copy(alpha = 0.75f)
            VpnConnectionState.DISCONNECTED -> FoxifyColors.BorderStrong
        },
        animationSpec = tween(durationMillis = 360),
        label = "ringBorder"
    )

    val iconStrokeColor by animateColorAsState(
        targetValue = when (state) {
            VpnConnectionState.CONNECTED -> FoxifyColors.Success
            VpnConnectionState.CONNECTING, VpnConnectionState.DISCONNECTING -> FoxifyColors.Accent
            VpnConnectionState.ERROR -> FoxifyColors.Danger
            VpnConnectionState.DISCONNECTED -> FoxifyColors.TextPrimary
        },
        animationSpec = tween(durationMillis = 320),
        label = "iconColor"
    )

    Box(
        modifier = modifier.size(300.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(300.dp)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxOrbitPx = size.minDimension / 2f

            val haloAlpha = when (state) {
                VpnConnectionState.CONNECTED -> 0.19f + 0.04f * sin(elapsedTimeSec * 2.1f)
                VpnConnectionState.CONNECTING, VpnConnectionState.DISCONNECTING ->
                    0.22f + 0.08f * sin(elapsedTimeSec * 5.0f)
                VpnConnectionState.ERROR -> 0.15f
                VpnConnectionState.DISCONNECTED -> 0.05f
            }
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        primaryGlowColor.copy(alpha = haloAlpha),
                        primaryGlowColor.copy(alpha = haloAlpha * 0.35f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = maxOrbitPx
                ),
                radius = maxOrbitPx,
                center = center
            )

            val pullFactor = if (state == VpnConnectionState.CONNECTING) {
                0.90f + 0.08f * sin(elapsedTimeSec * 4.5f)
            } else {
                1.0f
            }

            for (p in particles) {
                val radialWave = 1f + 0.045f * sin(elapsedTimeSec * 2.2f + p.phaseOffset)
                val r = maxOrbitPx * p.baseRadiusFactor * radialWave * pullFactor
                val x = center.x + cos(p.angleRad) * r
                val y = center.y + sin(p.angleRad) * r
                val pulseAlpha = (p.alphaBase * (0.65f + 0.35f * sin(elapsedTimeSec * 3f + p.phaseOffset)))
                    .coerceIn(0.08f, 0.95f)
                val effectiveAlpha = if (state == VpnConnectionState.DISCONNECTED) {
                    pulseAlpha * 0.42f
                } else {
                    pulseAlpha
                }
                drawCircle(
                    color = primaryGlowColor.copy(alpha = effectiveAlpha),
                    radius = p.sizeDp.dp.toPx(),
                    center = Offset(x, y)
                )
            }
        }

        val interactionSource = remember { MutableInteractionSource() }
        Box(
            modifier = Modifier
                .size(204.dp)
                .shadow(
                    elevation = 24.dp,
                    shape = CircleShape,
                    ambientColor = primaryGlowColor,
                    spotColor = primaryGlowColor
                )
                .clip(CircleShape)
                .background(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF212124),
                            FoxifyColors.BgSurface,
                            Color(0xFF101012)
                        )
                    )
                )
                .border(width = 2.dp, color = ringBorderColor, shape = CircleShape)
                .semantics { contentDescription = powerLabel }
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick
                ),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                TablerIcon(
                    icon = TablerIcons.Power,
                    tint = iconStrokeColor,
                    size = 56.dp
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = powerLabel,
                    style = MaterialTheme.typography.labelMedium.copy(
                        color = iconStrokeColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                )
            }
        }
    }
}
