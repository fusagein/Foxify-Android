package app.foxify.vpn.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.foxify.vpn.model.ActivityLogEntry
import app.foxify.vpn.model.LogLevel
import app.foxify.vpn.model.StatsPeriod
import app.foxify.vpn.model.UsageSummary
import app.foxify.vpn.ui.components.FoxifyStatusTag
import app.foxify.vpn.ui.components.TablerIcon
import app.foxify.vpn.ui.components.TablerIcons
import app.foxify.vpn.ui.i18n.FoxifyI18n
import app.foxify.vpn.ui.i18n.FoxifyStrings
import app.foxify.vpn.ui.theme.FoxifyColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun StatsActivityScreen(
    usage: UsageSummary,
    logs: List<ActivityLogEntry>,
    strings: FoxifyStrings,
    onClearLogs: () -> Unit,
    contentPadding: PaddingValues
) {
    var selectedPeriod by remember { mutableStateOf(StatsPeriod.WEEK) }
    val context = LocalContext.current
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    val activeBars = when (selectedPeriod) {
        StatsPeriod.DAY -> usage.dayBars
        StatsPeriod.WEEK -> usage.weekBars
        StatsPeriod.MONTH -> usage.monthBars
    }
    val periodTotalBytes = when (selectedPeriod) {
        StatsPeriod.DAY -> usage.todayBytes
        StatsPeriod.WEEK -> usage.weekBytes
        StatsPeriod.MONTH -> usage.monthBytes
    }
    val maxBarBytes = remember(activeBars) {
        activeBars.maxOfOrNull { it.bytes }?.coerceAtLeast(1L) ?: 1L
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        item(key = "header") {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = strings.statsTitle,
                style = MaterialTheme.typography.headlineMedium
            )
        }

        // Segmented Period Selector (Day / Week / Month)
        item(key = "period_tabs") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(FoxifyColors.BgSurface)
                    .border(1.dp, FoxifyColors.BorderSubtle, RoundedCornerShape(14.dp))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                PeriodTabButton(
                    label = strings.periodDay,
                    selected = selectedPeriod == StatsPeriod.DAY,
                    onClick = { selectedPeriod = StatsPeriod.DAY },
                    modifier = Modifier.weight(1f)
                )
                PeriodTabButton(
                    label = strings.periodWeek,
                    selected = selectedPeriod == StatsPeriod.WEEK,
                    onClick = { selectedPeriod = StatsPeriod.WEEK },
                    modifier = Modifier.weight(1f)
                )
                PeriodTabButton(
                    label = strings.periodMonth,
                    selected = selectedPeriod == StatsPeriod.MONTH,
                    onClick = { selectedPeriod = StatsPeriod.MONTH },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Bar Chart Card (matching `.stats-hero` in HTML with concise 3-word subtitle)
        item(key = "usage_chart") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(FoxifyColors.BgSurface)
                    .border(1.dp, FoxifyColors.BorderSubtle, RoundedCornerShape(18.dp))
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = strings.localUsageSubtitle,
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = FoxifyI18n.formatBytes(periodTotalBytes),
                    style = MaterialTheme.typography.headlineLarge.copy(
                        color = FoxifyColors.TextPrimary,
                        fontFeatureSettings = "tnum"
                    )
                )
                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.Bottom
                ) {
                    for (bar in activeBars) {
                        val ratio = if (bar.bytes <= 0L) 0.05f
                        else (bar.bytes.toFloat() / maxBarBytes.toFloat()).coerceIn(0.08f, 1f)
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Bottom
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(18.dp)
                                    .fillMaxHeight(ratio * 0.80f)
                                    .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                                    .background(
                                        if (bar.isCurrent) FoxifyColors.Accent
                                        else FoxifyColors.BgHover
                                    )
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = if (strings.isFa) bar.labelFa else bar.labelEn,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = if (bar.isCurrent) FoxifyColors.TextPrimary else FoxifyColors.TextMuted
                                )
                            )
                        }
                    }
                }
            }
        }

        // 4 Local Usage Summary Cards
        item(key = "usage_totals") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    UsageMetricTile(
                        label = strings.usageToday,
                        value = FoxifyI18n.formatBytes(usage.todayBytes),
                        modifier = Modifier.weight(1f)
                    )
                    UsageMetricTile(
                        label = strings.usageWeek,
                        value = FoxifyI18n.formatBytes(usage.weekBytes),
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    UsageMetricTile(
                        label = strings.usageMonth,
                        value = FoxifyI18n.formatBytes(usage.monthBytes),
                        modifier = Modifier.weight(1f)
                    )
                    UsageMetricTile(
                        label = strings.usageTotal,
                        value = FoxifyI18n.formatBytes(usage.totalBytes),
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Sanitized Activity Log Header & Actions with Tabler `copy` & `trash`
        item(key = "log_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = strings.activityLogTitle,
                    style = MaterialTheme.typography.titleMedium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(FoxifyColors.BgSurface)
                            .border(1.dp, FoxifyColors.BorderStrong, RoundedCornerShape(8.dp))
                            .clickable {
                                val text = logs.joinToString("\n") { entry ->
                                    "[${timeFormatter.format(Date(entry.timestampEpochMs))}] [${entry.level}] [${entry.category}] ${entry.message}"
                                }
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("Foxify Logs", text))
                                Toast.makeText(context, strings.logsCopiedToast, Toast.LENGTH_SHORT).show()
                            }
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TablerIcon(
                            icon = TablerIcons.Copy,
                            tint = FoxifyColors.TextPrimary,
                            size = 13.dp
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = strings.copyLogsBtn,
                            style = MaterialTheme.typography.labelSmall.copy(color = FoxifyColors.TextPrimary)
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(FoxifyColors.BgSurface)
                            .border(1.dp, FoxifyColors.BorderStrong, RoundedCornerShape(8.dp))
                            .clickable { onClearLogs() }
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TablerIcon(
                            icon = TablerIcons.Trash,
                            tint = FoxifyColors.Danger,
                            size = 13.dp
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = strings.clearLogsBtn,
                            style = MaterialTheme.typography.labelSmall.copy(color = FoxifyColors.Danger)
                        )
                    }
                }
            }
        }

        if (logs.isEmpty()) {
            item(key = "logs_empty") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(FoxifyColors.BgSurface)
                        .border(1.dp, FoxifyColors.BorderSubtle, RoundedCornerShape(16.dp))
                        .padding(16.dp)
                ) {
                    Text(
                        text = strings.noLogsYet,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        } else {
            items(logs, key = { it.id }) { entry ->
                val levelColor = when (entry.level) {
                    LogLevel.SUCCESS -> FoxifyColors.Success
                    LogLevel.WARN -> FoxifyColors.Warning
                    LogLevel.ERROR -> FoxifyColors.Danger
                    LogLevel.INFO -> FoxifyColors.Accent
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(FoxifyColors.BgSurface)
                        .border(1.dp, FoxifyColors.BorderSubtle, RoundedCornerShape(14.dp))
                        .padding(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        FoxifyStatusTag(text = entry.category, color = levelColor)
                        Text(
                            text = timeFormatter.format(Date(entry.timestampEpochMs)),
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = entry.message.trimEnd('.'),
                        style = MaterialTheme.typography.bodyMedium.copy(color = FoxifyColors.TextPrimary)
                    )
                }
            }
        }
    }
}

@Composable
private fun PeriodTabButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) FoxifyColors.BgElevated else FoxifyColors.BgSurface)
            .clickable { onClick() }
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                color = if (selected) FoxifyColors.Accent else FoxifyColors.TextSecondary,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            )
        )
    }
}

@Composable
private fun UsageMetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(FoxifyColors.BgSurface)
            .border(1.dp, FoxifyColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge.copy(
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum"
            )
        )
    }
}
