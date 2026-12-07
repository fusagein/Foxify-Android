package app.foxify.vpn.network

import app.foxify.vpn.model.ProxyCandidate
import app.foxify.vpn.model.VpnCity
import app.foxify.vpn.model.VpnCountry
import app.foxify.vpn.model.VpnProtocolEntry
import app.foxify.vpn.model.VpnServerNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.io.File
import java.net.InetSocketAddress
import java.util.Locale

/**
 * Fetches and caches the live Mozilla Remote Settings server directory
 * (`https://firefox.settings.services.mozilla.com/v1/buckets/main/collections/vpn-serverlist/records`).
 *
 * Strictly zero fake or demo servers: if offline on first launch before any successful fetch,
 * `countries` remains empty and surfaces the real network error.
 */
class ServerDirectoryRepository(
    private val cacheFile: File,
    private val controlHttp: ControlPlaneHttp
) {
    companion object {
        const val DIRECTORY_URL =
            "https://firefox.settings.services.mozilla.com/v1/buckets/main/collections/vpn-serverlist/records"

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /**
         * Parses Mozilla Remote Settings `vpn-serverlist` JSON into normalized `VpnCountry` items.
         * Extracted as a pure function in `Companion` so unit tests can verify live payload parsing.
         */
        fun parseRemoteSettingsJson(rawJson: String): List<VpnCountry> {
            val root = json.parseToJsonElement(rawJson).jsonObject
            val data = root["data"] as? JsonArray ?: return emptyList()

            val byCode = linkedMapOf<String, Pair<String, MutableMap<String, Pair<String, MutableList<VpnServerNode>>>>>()
            val seenEndpoints = hashMapOf<String, HashSet<String>>()

            for (element in data) {
                val recObj = element as? JsonObject ?: continue
                val body = (recObj["country"] as? JsonObject) ?: recObj
                val rawCode = body.str("code").trim().uppercase(Locale.ROOT)
                var rawName = body.str("name").trim()
                if (rawCode.isEmpty() || rawName.equals("CatchAll Anycast", ignoreCase = true)) {
                    continue
                }
                if (rawName.contains("Recomended", ignoreCase = true) || rawCode == "REC") {
                    rawName = "Recommended"
                }

                val countryEntry = byCode.getOrPut(rawCode) {
                    rawName to linkedMapOf()
                }
                val countrySeen = seenEndpoints.getOrPut(rawCode) { hashSetOf() }

                val citiesArr = body["cities"] as? JsonArray ?: continue
                for (cityEl in citiesArr) {
                    val cityObj = cityEl as? JsonObject ?: continue
                    val cityCode = cityObj.str("code").trim().uppercase(Locale.ROOT)
                    if (cityCode.isEmpty()) continue
                    val cityName = cityObj.str("name").trim().let {
                        if (it.contains("Recomended", ignoreCase = true)) "Recommended" else it
                    }
                    val cityServers = countryEntry.second.getOrPut(cityCode) {
                        cityName to mutableListOf()
                    }.second

                    val serversArr = cityObj["servers"] as? JsonArray ?: continue
                    for (srvEl in serversArr) {
                        val srvObj = srvEl as? JsonObject ?: continue
                        val hostname = srvObj.str("hostname").trim()
                        val port = srvObj["port"]?.jsonPrimitive?.intOrNull ?: 0
                        if (hostname.isEmpty() || port !in 1..65535) continue
                        val dedupKey = "${hostname.lowercase(Locale.ROOT)}:$port"
                        if (!countrySeen.add(dedupKey)) continue

                        val weight = srvObj["weight"]?.jsonPrimitive?.intOrNull ?: 100
                        val quarantined = srvObj["quarantined"]?.jsonPrimitive?.booleanOrNull ?: false
                        val protos = (srvObj["protocols"] as? JsonArray)?.mapNotNull { pEl ->
                            val pObj = pEl as? JsonObject ?: return@mapNotNull null
                            val pName = pObj.str("name").trim()
                            if (pName.isEmpty()) null else VpnProtocolEntry(
                                name = pName,
                                host = pObj.str("host").trim(),
                                port = pObj["port"]?.jsonPrimitive?.intOrNull ?: 0
                            )
                        }.orEmpty()

                        val node = VpnServerNode(
                            hostname = hostname,
                            port = port,
                            weight = weight,
                            quarantined = quarantined,
                            protocols = protos
                        )
                        if (!node.quarantined && node.resolveConnectTarget() != null) {
                            cityServers.add(node)
                        }
                    }
                }
            }

            val countries = byCode.mapNotNull { (code, pair) ->
                val cities = pair.second.mapNotNull { (cCode, cPair) ->
                    if (cPair.second.isEmpty()) null else VpnCity(
                        code = cCode,
                        name = cPair.first,
                        servers = cPair.second
                    )
                }.sortedBy { it.name }
                if (cities.isEmpty()) null else VpnCountry(
                    code = code,
                    name = pair.first,
                    cities = cities
                )
            }

            return countries.sortedWith(
                compareBy<VpnCountry> { if (it.isRecommended) 0 else 1 }
                    .thenBy { it.name }
            )
        }

        private fun JsonObject.str(key: String): String =
            this[key]?.jsonPrimitive?.takeIf { it.isString }?.content.orEmpty()
    }

    @Serializable
    private data class CachedDirectory(
        val fetchedAtEpochMs: Long,
        val countries: List<VpnCountry>
    )

    private val _countries = MutableStateFlow(loadCachedCountries())
    val countries: StateFlow<List<VpnCountry>> = _countries.asStateFlow()

    /**
     * Map of location ID (`"auto"`, `"DE"`, `"DE/MUC"`, ...) -> measured TCP handshake RTT in ms (`-1L` if unreachable).
     */
    private val _latenciesMs = MutableStateFlow<Map<String, Long>>(emptyMap())
    val latenciesMs: StateFlow<Map<String, Long>> = _latenciesMs.asStateFlow()

    private fun loadCachedCountries(): List<VpnCountry> {
        if (!cacheFile.exists()) return emptyList()
        return try {
            json.decodeFromString<CachedDirectory>(cacheFile.readText()).countries
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun refreshDirectory(): Result<List<VpnCountry>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(DIRECTORY_URL)
                .header("User-Agent", ControlPlaneHttp.USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build()

            controlHttp.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Server directory HTTP ${resp.code}")
                }
                val raw = resp.body?.string().orEmpty()
                val parsed = parseRemoteSettingsJson(raw)
                if (parsed.isEmpty()) {
                    throw IllegalStateException("Server directory returned zero locations")
                }
                cacheFile.parentFile?.mkdirs()
                cacheFile.writeText(
                    json.encodeToString(
                        CachedDirectory(
                            fetchedAtEpochMs = System.currentTimeMillis(),
                            countries = parsed
                        )
                    )
                )
                _countries.value = parsed
                parsed
            }
        }
    }

    /**
     * Measures real TCP three-way handshake RTT (in ms) without calling `Network.bindSocket()`.
     */
    suspend fun measureTcpHandshakeMs(host: String, port: Int, timeoutMs: Int = 1800): Long =
        withContext(Dispatchers.IO) {
            try {
                val addresses = controlHttp.resolveControlHost(host)
                val targetAddr = addresses.firstOrNull() ?: return@withContext -1L
                controlHttp.createControlSocket().use { socket ->
                    val startNs = System.nanoTime()
                    socket.connect(InetSocketAddress(targetAddr, port), timeoutMs)
                    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                    elapsedMs.coerceAtLeast(1L)
                }
            } catch (_: Exception) {
                -1L
            }
        }

    /**
     * Measures real TLS+ALPN `h2` handshake RTT (in ms) so DPI-throttled/broken edges
     * are not falsely ranked fast by bare TCP SYN-ACK.
     */
    suspend fun measureTlsH2LatencyMs(host: String, port: Int, timeoutMs: Int = 1800): Long =
        withContext(Dispatchers.IO) {
            controlHttp.measureBestEdgeTlsH2Ms(
                hostname = host,
                port = port,
                includeIpv6 = false,
                timeoutMs = timeoutMs
            )
        }

    suspend fun pingAllLocations() = coroutineScope {
        val snapshot = _countries.value
        if (snapshot.isEmpty()) return@coroutineScope
        val sem = Semaphore(6)
        val jobs = mutableListOf<kotlinx.coroutines.Deferred<Pair<String, Long>>>()

        // Ping "auto" (REC if present, else first country)
        val recNode = snapshot.firstOrNull { it.isRecommended }
            ?.cities?.firstOrNull()?.usableServers?.firstOrNull()?.resolveConnectTarget()
            ?: snapshot.firstOrNull()?.cities?.firstOrNull()?.usableServers?.firstOrNull()?.resolveConnectTarget()
        if (recNode != null) {
            jobs.add(async {
                sem.withPermit {
                    "auto" to measureTlsH2LatencyMs(recNode.first, recNode.second)
                }
            })
        }

        for (country in snapshot) {
            if (country.isRecommended) continue
            for (city in country.cities) {
                val target = city.usableServers.firstOrNull()?.resolveConnectTarget() ?: continue
                val cityId = "${country.code}/${city.code}"
                jobs.add(async {
                    sem.withPermit {
                        cityId to measureTlsH2LatencyMs(target.first, target.second)
                    }
                })
            }
        }

        val cityResults = jobs.awaitAll().toMap().toMutableMap()
        // Derive country best ping from its cities
        for (country in snapshot) {
            if (country.isRecommended) continue
            val validCityPings = country.cities.mapNotNull { city ->
                cityResults["${country.code}/${city.code}"]?.takeIf { it > 0L }
            }
            cityResults[country.code] = validCityPings.minOrNull() ?: -1L
        }
        _latenciesMs.value = _latenciesMs.value + cityResults
    }

    /**
     * Resolves ranked `ProxyCandidate`s for `selectedLocationId` (`"auto"`, `"DE"`, or `"DE/MUC"`),
     * probed concurrently by real TCP handshake latency.
     */
    suspend fun pickRankedCandidates(selectedLocationId: String): List<ProxyCandidate> =
        coroutineScope {
            var currentList = _countries.value
            if (currentList.isEmpty()) {
                currentList = refreshDirectory().getOrElse { emptyList() }
            }
            if (currentList.isEmpty()) return@coroutineScope emptyList()

            val normalized = selectedLocationId.trim()
            val rawCandidates = mutableListOf<ProxyCandidate>()

            if (normalized.isEmpty() ||
                normalized.equals("auto", ignoreCase = true) ||
                normalized.equals("REC", ignoreCase = true)
            ) {
                val recCountry = currentList.firstOrNull { it.isRecommended }
                if (recCountry != null) {
                    collectCountryCandidates(recCountry, "", rawCandidates)
                }
                // Also include diverse low-latency European/nearby country edges as fallback behind REC
                val preferredFallbackCodes = listOf("DE", "NL", "AT", "CH", "SE", "FI", "GB", "FR")
                val fallbackCountries = currentList.filter { !it.isRecommended }
                    .sortedWith(
                        compareBy<VpnCountry> { c ->
                            val idx = preferredFallbackCodes.indexOf(c.code.uppercase(Locale.ROOT))
                            if (idx >= 0) idx else preferredFallbackCodes.size
                        }.thenBy { it.name }
                    )
                    .take(5)
                for (c in fallbackCountries) {
                    val firstCity = c.cities.firstOrNull() ?: continue
                    val firstNode = firstCity.usableServers.firstOrNull() ?: continue
                    val target = firstNode.resolveConnectTarget() ?: continue
                    rawCandidates.add(
                        ProxyCandidate(
                            host = target.first,
                            port = target.second,
                            countryCode = c.code,
                            countryName = c.name,
                            cityCode = firstCity.code,
                            cityName = firstCity.name
                        )
                    )
                }
            } else {
                val parts = normalized.split('/', limit = 2)
                val wantCountry = parts[0]
                val wantCity = parts.getOrNull(1).orEmpty()
                val country = currentList.firstOrNull { it.code.equals(wantCountry, ignoreCase = true) }
                if (country != null) {
                    collectCountryCandidates(country, wantCity, rawCandidates)
                }
            }

            val deduplicated = rawCandidates.distinctBy { "${it.host.lowercase(Locale.ROOT)}:${it.port}" }
                .take(6)
            if (deduplicated.isEmpty()) return@coroutineScope emptyList()

            val probed = deduplicated.mapIndexed { idx, cand ->
                async {
                    val rtt = measureTlsH2LatencyMs(cand.host, cand.port, timeoutMs = 1600)
                    Triple(idx, cand.copy(latencyMs = rtt), rtt)
                }
            }.awaitAll()

            // Update latency cache for measured candidates
            val updates = mutableMapOf<String, Long>()
            for ((_, c, rtt) in probed) {
                if (rtt > 0L) {
                    updates[c.locationId] = rtt
                    val prevCountry = updates[c.countryCode]
                    if (prevCountry == null || rtt < prevCountry) {
                        updates[c.countryCode] = rtt
                    }
                }
            }
            if (updates.isNotEmpty()) {
                _latenciesMs.value = _latenciesMs.value + updates
            }

            probed.sortedWith(
                compareBy<Triple<Int, ProxyCandidate, Long>> { if (it.third > 0L) 0 else 1 }
                    .thenBy { if (it.third > 0L) it.third else Long.MAX_VALUE }
                    .thenBy { it.first }
            ).map { it.second }
        }

    private fun collectCountryCandidates(
        country: VpnCountry,
        cityFilter: String,
        dest: MutableList<ProxyCandidate>
    ) {
        for (city in country.cities) {
            if (cityFilter.isNotEmpty() && !city.code.equals(cityFilter, ignoreCase = true)) continue
            for (srv in city.usableServers) {
                val (host, port) = srv.resolveConnectTarget() ?: continue
                dest.add(
                    ProxyCandidate(
                        host = host,
                        port = port,
                        countryCode = country.code,
                        countryName = country.name,
                        cityCode = city.code,
                        cityName = city.name
                    )
                )
            }
        }
    }
}
