package app.foxify.vpn.ui.components

import android.graphics.BitmapFactory
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.foxify.vpn.data.FlagCatalog
import app.foxify.vpn.ui.i18n.FoxifyStrings
import app.foxify.vpn.ui.theme.FoxifyColors
import java.util.concurrent.ConcurrentHashMap

enum class FoxifyTab {
    CONNECT,
    SERVERS,
    STATS,
    SETTINGS
}

private val flagBitmapCache = ConcurrentHashMap<String, ImageBitmap>()

@Composable
fun FlagBadge(
    countryCode: String,
    size: Dp = 32.dp
) {
    val context = LocalContext.current
    val assetPath = remember(countryCode) { FlagCatalog.flagAssetPath(countryCode) }
    val bitmap = remember(assetPath) {
        if (assetPath == null) null
        else flagBitmapCache.getOrPut(assetPath) {
            try {
                context.assets.open(assetPath).use { stream ->
                    BitmapFactory.decodeStream(stream)?.asImageBitmap()
                }
            } catch (_: Exception) {
                null
            } ?: return@remember null
        }
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = countryCode,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .border(1.dp, FoxifyColors.BorderStrong, CircleShape)
        )
    } else {
        // Authentic Tabler `bolt` badge for "Fastest server" (auto / REC)
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(FoxifyColors.AccentSubtle)
                .border(1.dp, FoxifyColors.Accent.copy(alpha = 0.45f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            TablerIcon(
                icon = TablerIcons.Bolt,
                tint = FoxifyColors.Accent,
                size = size * 0.56f
            )
        }
    }
}

/**
 * Custom 48dp x 28dp pill toggle switch matching `foxify-vpn-updated (1).html`.
 */
@Composable
fun FoxifySwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    val trackColor by animateColorAsState(
        targetValue = if (checked && enabled) FoxifyColors.Accent else Color(0xFF2A2A2D),
        label = "switchTrack"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 23.dp else 3.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "switchThumb"
    )

    Box(
        modifier = Modifier
            .width(48.dp)
            .height(28.dp)
            .alpha(if (enabled) 1f else 0.42f)
            .clip(RoundedCornerShape(14.dp))
            .background(trackColor)
            .border(1.dp, FoxifyColors.BorderSubtle, RoundedCornerShape(14.dp))
            .let { base ->
                if (enabled) base.clickable { onCheckedChange(!checked) } else base
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset)
                .size(22.dp)
                .shadow(2.dp, CircleShape)
                .clip(CircleShape)
                .background(Color.White)
        )
    }
}

@Composable
fun FoxifyStatusTag(
    text: String,
    color: Color,
    subtleBg: Color = color.copy(alpha = 0.14f)
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(subtleBg)
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(
                color = color,
                fontWeight = FontWeight.SemiBold
            )
        )
    }
}

@Composable
fun <T> FoxifySelectRow(
    title: String,
    description: String? = null,
    selectedValue: T,
    options: List<T>,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = true }
            .padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge
            )
            if (!description.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Box {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(FoxifyColors.BgElevated)
                    .border(1.dp, FoxifyColors.BorderStrong, RoundedCornerShape(10.dp))
                    .padding(horizontal = 11.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = optionLabel(selectedValue),
                    style = MaterialTheme.typography.labelMedium.copy(
                        color = FoxifyColors.TextPrimary,
                        fontWeight = FontWeight.Medium
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.width(6.dp))
                TablerIcon(
                    icon = if (expanded) TablerIcons.ChevronUp else TablerIcons.ChevronDown,
                    tint = FoxifyColors.TextSecondary,
                    size = 14.dp
                )
            }

            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier
                    .background(FoxifyColors.BgElevated)
                    .border(1.dp, FoxifyColors.BorderStrong, RoundedCornerShape(12.dp))
            ) {
                for (opt in options) {
                    val isSelected = opt == selectedValue
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = optionLabel(opt),
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    color = if (isSelected) FoxifyColors.Accent else FoxifyColors.TextPrimary,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                )
                            )
                        },
                        onClick = {
                            expanded = false
                            onSelect(opt)
                        }
                    )
                }
            }
        }
    }
}

/**
 * Floating 72dp bottom navigation dock (`26dp` corner radius) with authentic Tabler Icons.
 */
@Composable
fun FoxifyFloatingBottomNav(
    activeTab: FoxifyTab,
    strings: FoxifyStrings,
    onSelectTab: (FoxifyTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val items = listOf(
        Triple(FoxifyTab.CONNECT, strings.navConnect, TablerIcons.Shield),
        Triple(FoxifyTab.SERVERS, strings.navServers, TablerIcons.World),
        Triple(FoxifyTab.STATS, strings.navStats, TablerIcons.ChartBar),
        Triple(FoxifyTab.SETTINGS, strings.navSettings, TablerIcons.Settings)
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(72.dp)
            .shadow(24.dp, RoundedCornerShape(26.dp))
            .clip(RoundedCornerShape(26.dp))
            .background(FoxifyColors.BgSurface.copy(alpha = 0.96f))
            // FIX #4: Removed the thick outer border .border(1.dp, FoxifyColors.BorderStrong, RoundedCornerShape(26.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        for ((tab, label, iconVec) in items) {
            val selected = tab == activeTab
            val tint by animateColorAsState(
                targetValue = if (selected) FoxifyColors.Accent else FoxifyColors.TextSecondary,
                label = "navTint"
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize()
                    .clip(RoundedCornerShape(20.dp))
                    .background(if (selected) FoxifyColors.AccentSubtle else Color.Transparent)
                    .clickable { onSelectTab(tab) },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                TablerIcon(
                    icon = iconVec,
                    tint = tint,
                    size = 21.dp,
                    contentDescription = label
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = tint,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
