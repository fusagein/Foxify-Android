package app.foxify.vpn.ui.screens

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.foxify.vpn.data.FlagCatalog
import app.foxify.vpn.model.FoxifySettings
import app.foxify.vpn.model.ServerSortMode
import app.foxify.vpn.model.VpnCountry
import app.foxify.vpn.ui.components.FlagBadge
import app.foxify.vpn.ui.components.FoxifyStatusTag
import app.foxify.vpn.ui.components.TablerIcon
import app.foxify.vpn.ui.components.TablerIcons
import app.foxify.vpn.ui.i18n.FoxifyStrings
import app.foxify.vpn.ui.theme.FoxifyColors

@Composable
fun ServersScreen(
    settings: FoxifySettings,
    countries: List<VpnCountry>,
    latenciesMs: Map<String, Long>,
    isRefreshing: Boolean,
    isPinging: Boolean,
    strings: FoxifyStrings,
    onSelectLocation: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onSortChange: (ServerSortMode) -> Unit,
    onRefreshDirectory: () -> Unit,
    onPingAll: () -> Unit,
    contentPadding: PaddingValues
) {
    var searchQuery by remember { mutableStateOf("") }
    val expandedCountries = remember { mutableStateMapOf<String, Boolean>() }

    val realCountries = remember(countries) {
        countries.filter { !it.isRecommended }
    }

    val filteredCountries = remember(realCountries, searchQuery, settings.serverSortMode, latenciesMs, strings.isFa) {
        val q = searchQuery.trim()
        val matching = if (q.isEmpty()) {
            realCountries
        } else {
            realCountries.filter { c ->
                val faName = FlagCatalog.localizedCountryName(c.code, c.name, isPersian = true)
                c.name.contains(q, ignoreCase = true) ||
                    faName.contains(q, ignoreCase = true) ||
                    c.code.contains(q, ignoreCase = true) ||
                    c.cities.any { city -> city.name.contains(q, ignoreCase = true) }
            }
        }
        when (settings.serverSortMode) {
            ServerSortMode.NAME -> matching.sortedBy {
                FlagCatalog.localizedCountryName(it.code, it.name, strings.isFa)
            }
            ServerSortMode.PING -> matching.sortedWith(
                compareBy<VpnCountry> {
                    val p = latenciesMs[it.code] ?: -1L
                    if (p > 0L) p else Long.MAX_VALUE
                }.thenBy {
                    FlagCatalog.localizedCountryName(it.code, it.name, strings.isFa)
                }
            )
        }
    }

    val favoriteCountries = remember(filteredCountries, settings.favoriteLocationIds) {
        filteredCountries.filter { c ->
            settings.favoriteLocationIds.contains(c.code) ||
                c.cities.any { city -> settings.favoriteLocationIds.contains("${c.code}/${city.code}") }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .padding(horizontal = 20.dp)
    ) {
        Spacer(modifier = Modifier.height(8.dp))

        // Screen Title
        Text(
            text = strings.serversTitle,
            style = MaterialTheme.typography.headlineMedium
        )

        Spacer(modifier = Modifier.height(12.dp))

        // Search Box with Tabler `search` & `x` icons
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(FoxifyColors.BgSurface)
                .border(1.dp, FoxifyColors.BorderStrong, RoundedCornerShape(14.dp))
                .padding(horizontal = 13.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TablerIcon(
                icon = TablerIcons.Search,
                tint = FoxifyColors.TextSecondary,
                size = 17.dp
            )
            Spacer(modifier = Modifier.width(9.dp))
            Box(modifier = Modifier.weight(1f)) {
                if (searchQuery.isEmpty()) {
                    Text(
                        text = strings.searchPlaceholder,
                        style = MaterialTheme.typography.bodyLarge.copy(color = FoxifyColors.TextMuted)
                    )
                }
                BasicTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = FoxifyColors.TextPrimary),
                    cursorBrush = SolidColor(FoxifyColors.Accent),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (searchQuery.isNotEmpty()) {
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { searchQuery = "" }
                        .padding(2.dp)
                ) {
                    TablerIcon(
                        icon = TablerIcons.X,
                        tint = FoxifyColors.TextSecondary,
                        size = 15.dp
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Single Action Row: Sort Toggle + Ping + Refresh aligned together
        val nextSortMode = if (settings.serverSortMode == ServerSortMode.PING) {
            ServerSortMode.NAME
        } else {
            ServerSortMode.PING
        }
        val currentSortLabel = if (settings.serverSortMode == ServerSortMode.PING) {
            strings.sortByPing
        } else {
            strings.sortByName
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SortChip(
                text = currentSortLabel,
                selected = true,
                onClick = { onSortChange(nextSortMode) },
                modifier = Modifier.weight(1f)
            )
            SmallActionChip(
                icon = TablerIcons.Activity,
                label = if (isPinging) "…" else strings.pingAllBtn,
                accent = true,
                onClick = onPingAll,
                modifier = Modifier.weight(1f)
            )
            SmallActionChip(
                icon = TablerIcons.Refresh,
                label = if (isRefreshing) "…" else strings.refreshServersBtn,
                accent = false,
                onClick = onRefreshDirectory,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            // Fastest server ("auto") row
            item(key = "auto_row") {
                val isSelected = settings.selectedLocationId.equals("auto", ignoreCase = true)
                val autoPing = latenciesMs["auto"]
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (isSelected) FoxifyColors.AccentSubtle else FoxifyColors.BgSurface)
                        .border(
                            1.dp,
                            if (isSelected) FoxifyColors.Accent else FoxifyColors.BorderSubtle,
                            RoundedCornerShape(16.dp)
                        )
                        .clickable { onSelectLocation("auto") }
                        .padding(horizontal = 14.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FlagBadge(countryCode = "REC", size = 34.dp)
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = strings.fastestAvailableTitle,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = strings.fastestAvailableSub,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    PingBadge(ms = autoPing)
                }
            }

            // Favorites Section
            if (favoriteCountries.isNotEmpty()) {
                item(key = "fav_header") {
                    Text(
                        text = strings.favoritesHeader,
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = FoxifyColors.Accent,
                            fontWeight = FontWeight.SemiBold
                        ),
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                items(favoriteCountries, key = { "fav_${it.code}" }) { country ->
                    CountryCardItem(
                        country = country,
                        selectedLocationId = settings.selectedLocationId,
                        favorites = settings.favoriteLocationIds,
                        latenciesMs = latenciesMs,
                        expanded = expandedCountries["fav_${country.code}"] == true,
                        onToggleExpand = {
                            expandedCountries["fav_${country.code}"] =
                                !(expandedCountries["fav_${country.code}"] ?: false)
                        },
                        strings = strings,
                        onSelectLocation = onSelectLocation,
                        onToggleFavorite = onToggleFavorite
                    )
                }
            }

            // All Mozilla Directory Countries
            item(key = "all_header") {
                Text(
                    text = "${strings.allLocationsHeader} (${filteredCountries.size})",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            if (filteredCountries.isEmpty()) {
                item(key = "empty_notice") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(FoxifyColors.BgSurface)
                            .border(1.dp, FoxifyColors.BorderSubtle, RoundedCornerShape(16.dp))
                            .padding(18.dp)
                    ) {
                        Text(
                            text = strings.emptyServersMessage,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            } else {
                items(filteredCountries, key = { "all_${it.code}" }) { country ->
                    CountryCardItem(
                        country = country,
                        selectedLocationId = settings.selectedLocationId,
                        favorites = settings.favoriteLocationIds,
                        latenciesMs = latenciesMs,
                        expanded = expandedCountries[country.code] == true,
                        onToggleExpand = {
                            expandedCountries[country.code] = !(expandedCountries[country.code] ?: false)
                        },
                        strings = strings,
                        onSelectLocation = onSelectLocation,
                        onToggleFavorite = onToggleFavorite
                    )
                }
            }
        }
    }
}

@Composable
private fun CountryCardItem(
    country: VpnCountry,
    selectedLocationId: String,
    favorites: Set<String>,
    latenciesMs: Map<String, Long>,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    strings: FoxifyStrings,
    onSelectLocation: (String) -> Unit,
    onToggleFavorite: (String) -> Unit
) {
    val countrySelected = selectedLocationId.equals(country.code, ignoreCase = true) ||
        selectedLocationId.startsWith("${country.code}/", ignoreCase = true)
    val isFav = favorites.contains(country.code)
    val localizedName = FlagCatalog.localizedCountryName(country.code, country.name, strings.isFa)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (countrySelected) FoxifyColors.AccentSubtle else FoxifyColors.BgSurface)
            .border(
                1.dp,
                if (countrySelected) FoxifyColors.Accent else FoxifyColors.BorderSubtle,
                RoundedCornerShape(16.dp)
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onSelectLocation(country.code) }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FlagBadge(countryCode = country.code, size = 34.dp)
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = localizedName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${country.usableServerCount} ${strings.serversCountSuffix}",
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            PingBadge(ms = latenciesMs[country.code])
            Spacer(modifier = Modifier.width(8.dp))

            // Authentic Tabler Star (filled/outline)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onToggleFavorite(country.code) }
                    .padding(6.dp)
            ) {
                TablerIcon(
                    icon = if (isFav) TablerIcons.StarFilled else TablerIcons.Star,
                    tint = if (isFav) FoxifyColors.Warning else FoxifyColors.TextSecondary,
                    size = 18.dp
                )
            }

            // Authentic Tabler Chevron (up/down)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onToggleExpand() }
                    .padding(6.dp)
            ) {
                TablerIcon(
                    icon = if (expanded) TablerIcons.ChevronUp else TablerIcons.ChevronDown,
                    tint = FoxifyColors.TextSecondary,
                    size = 17.dp
                )
            }
        }

        if (expanded) {
            for (city in country.cities) {
                val cityId = "${country.code}/${city.code}"
                val citySelected = selectedLocationId.equals(cityId, ignoreCase = true)
                val cityFav = favorites.contains(cityId)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (citySelected) FoxifyColors.BgHover else FoxifyColors.BgElevated.copy(alpha = 0.65f))
                        .clickable { onSelectLocation(cityId) }
                        .padding(start = 52.dp, end = 14.dp, top = 9.dp, bottom = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = city.name,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontWeight = if (citySelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (citySelected) FoxifyColors.Accent else FoxifyColors.TextPrimary
                            )
                        )
                        Text(
                            text = "${city.usableServers.size} ${strings.serversCountSuffix}",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    PingBadge(ms = latenciesMs[cityId])
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onToggleFavorite(cityId) }
                            .padding(4.dp)
                    ) {
                        TablerIcon(
                            icon = if (cityFav) TablerIcons.StarFilled else TablerIcons.Star,
                            tint = if (cityFav) FoxifyColors.Warning else FoxifyColors.TextMuted,
                            size = 16.dp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PingBadge(ms: Long?) {
    if (ms == null || ms <= 0L) {
        Text(
            text = "—",
            style = MaterialTheme.typography.labelMedium.copy(
                color = FoxifyColors.TextMuted,
                fontFeatureSettings = "tnum"
            )
        )
    } else {
        val color = when {
            ms < 90L -> FoxifyColors.Success
            ms < 200L -> FoxifyColors.Warning
            else -> FoxifyColors.Accent
        }
        FoxifyStatusTag(text = "${ms} ms", color = color)
    }
}

@Composable
private fun SmallActionChip(
    icon: ImageVector,
    label: String,
    accent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val contentColor = if (accent) FoxifyColors.Accent else FoxifyColors.TextPrimary
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (accent) FoxifyColors.AccentSubtle else FoxifyColors.BgSurface)
            .border(
                1.dp,
                if (accent) FoxifyColors.Accent.copy(alpha = 0.45f) else FoxifyColors.BorderStrong,
                RoundedCornerShape(12.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        TablerIcon(icon = icon, tint = contentColor, size = 17.dp)
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyLarge.copy(
                color = contentColor,
                fontWeight = FontWeight.SemiBold
            )
        )
    }
}

@Composable
private fun SortChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val fgColor = if (selected) FoxifyColors.TextPrimary else FoxifyColors.TextSecondary
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) FoxifyColors.Accent else FoxifyColors.BgSurface)
            .border(1.dp, FoxifyColors.BorderStrong, RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        TablerIcon(icon = TablerIcons.ArrowsSort, tint = fgColor, size = 16.dp)
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyLarge.copy(
                color = fgColor,
                fontWeight = FontWeight.SemiBold
            )
        )
    }
}
