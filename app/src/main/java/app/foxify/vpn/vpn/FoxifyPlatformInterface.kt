package app.foxify.vpn.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.DnsResolver
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import androidx.annotation.RequiresApi
import app.foxify.vpn.data.FoxifyStore
import app.foxify.vpn.model.LogLevel
import app.foxify.vpn.network.ControlPlaneHttp
import io.nekohasekai.libbox.AutoRedirectHandler
import io.nekohasekai.libbox.AutoRedirectSession
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.ExchangeContext
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListener
import io.nekohasekai.libbox.NetworkInterface
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Implements `io.nekohasekai.libbox.PlatformInterface` for Android `VpnService`,
 * strictly adhering to all gomobile/JNI invariants in `sing-box 1.15.0-foxify`.
 */
class FoxifyPlatformInterface(
    private val vpnService: VpnService,
    private val store: FoxifyStore,
    private val controlHttp: ControlPlaneHttp,
    private val onTunOpened: (ParcelFileDescriptor) -> Unit,
    private val onUnderlyingNetworkChanged: ((Network?) -> Unit)? = null
) : PlatformInterface {

    private val connectivityManager =
        vpnService.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val dnsExecutor = Executors.newCachedThreadPool()
    private val syntheticInterfaceIndices = ConcurrentHashMap<String, Int>()
    private val nextSyntheticIndex = AtomicInteger(1000)

    private var defaultNetworkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var lastNotifiedIfKey: String? = null

    private data class PhysicalNetworkCandidate(
        val network: Network,
        val caps: NetworkCapabilities,
        val linkProps: LinkProperties,
        val ifName: String,
        val isActive: Boolean,
        val isValidated: Boolean
    )

    private val androidLocalDnsTransport = object : LocalDNSTransport {
        override fun raw(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

        override fun exchange(ctx: ExchangeContext, message: ByteArray) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                ctx.errnoCode(OsConstants.ENOTSUP)
                return
            }
            val completed = AtomicBoolean(false)
            val cancelSignal = CancellationSignal()
            ctx.onCancel {
                cancelSignal.cancel()
                if (completed.compareAndSet(false, true)) {
                    ctx.errnoCode(OsConstants.ECANCELED)
                }
            }

            val parsedQuery = DnsWireFallback.parseQuery(message)
            val isAddressQuery = parsedQuery != null &&
                (parsedQuery.qtype == DnsWireFallback.TYPE_A || parsedQuery.qtype == DnsWireFallback.TYPE_AAAA)

            // Fast-suppress AAAA queries on IPv4-only mode so local-dns never wastes
            // time querying ISP DNS or DoH for unreachable IPv6 records.
            if (parsedQuery != null &&
                parsedQuery.qtype == DnsWireFallback.TYPE_AAAA &&
                !store.settings.value.ipMode.hasIpv6
            ) {
                val emptyAnswer = DnsWireFallback.buildResponseFromAddresses(message, emptyList())
                if (emptyAnswer != null && completed.compareAndSet(false, true)) {
                    ctx.rawSuccess(emptyAnswer)
                    return
                }
            }

            fun isAcceptableAnswer(answer: ByteArray, callbackRcode: Int): Boolean {
                val packetRcode = DnsWireFallback.extractRcode(answer)
                if (callbackRcode != 0 || packetRcode != 0) return false
                if (isAddressQuery && DnsWireFallback.extractAnswerCount(answer) == 0) return false
                return true
            }

            fun resolveViaSystemAndDohFallback(rawAnswerOnFailure: ByteArray? = null) {
                dnsExecutor.execute {
                    if (completed.get()) return@execute
                    if (parsedQuery != null && isAddressQuery) {
                        val wantV6 = parsedQuery.qtype == DnsWireFallback.TYPE_AAAA
                        // 1. Try system InetAddress with public-IP filtering
                        try {
                            val sysAddrs = InetAddress.getAllByName(parsedQuery.qname)
                                .filter { DnsWireFallback.isValidPublicAddress(it) }
                                .filter { if (wantV6) it is Inet6Address else it !is Inet6Address }
                            if (sysAddrs.isNotEmpty()) {
                                val wire = DnsWireFallback.buildResponseFromAddresses(message, sysAddrs)
                                if (wire != null && completed.compareAndSet(false, true)) {
                                    ctx.rawSuccess(wire)
                                    return@execute
                                }
                            }
                        } catch (_: Exception) {
                        }

                        // 2. Fallback to clean DoH over protected sockets (bypasses poisoned/empty ISP DNS)
                        try {
                            val dohAddrs = controlHttp.resolvePublicAddressesViaDoh(
                                hostname = parsedQuery.qname,
                                includeIpv6 = wantV6
                            ).filter { if (wantV6) it is Inet6Address else it !is Inet6Address }
                            if (dohAddrs.isNotEmpty()) {
                                val wire = DnsWireFallback.buildResponseFromAddresses(message, dohAddrs)
                                if (wire != null && completed.compareAndSet(false, true)) {
                                    ctx.rawSuccess(wire)
                                    return@execute
                                }
                            }
                        } catch (_: Exception) {
                        }
                    }

                    if (rawAnswerOnFailure != null && completed.compareAndSet(false, true)) {
                        ctx.rawSuccess(rawAnswerOnFailure)
                    } else if (completed.compareAndSet(false, true)) {
                        ctx.errnoCode(OsConstants.EHOSTUNREACH)
                    }
                }
            }

            fun queryPhysicalNetworkFallback(rawAnswerOnFailure: ByteArray? = null) {
                val physicalNet = controlHttp.findPhysicalNetworkForMetadata()
                if (physicalNet == null) {
                    resolveViaSystemAndDohFallback(rawAnswerOnFailure)
                    return
                }
                try {
                    Api29DnsResolver.rawQuery(
                        network = physicalNet,
                        message = message,
                        executor = dnsExecutor,
                        cancelSignal = cancelSignal,
                        onAnswer = { answer, rcode ->
                            if (isAcceptableAnswer(answer, rcode)) {
                                if (completed.compareAndSet(false, true)) {
                                    ctx.rawSuccess(answer)
                                }
                            } else {
                                resolveViaSystemAndDohFallback(rawAnswerOnFailure = answer)
                            }
                        },
                        onError = {
                            resolveViaSystemAndDohFallback(rawAnswerOnFailure)
                        }
                    )
                } catch (_: Throwable) {
                    resolveViaSystemAndDohFallback(rawAnswerOnFailure)
                }
            }

            // Use FLAG_NO_CACHE_LOOKUP so stale/poisoned netd entries never cause instant empty results;
            // if the answer has non-zero rcode or 0 address records, fall through to physical network,
            // system resolver, and clean DoH over protected sockets.
            try {
                Api29DnsResolver.rawQuery(
                    network = null,
                    message = message,
                    executor = dnsExecutor,
                    cancelSignal = cancelSignal,
                    onAnswer = { answer, rcode ->
                        if (isAcceptableAnswer(answer, rcode)) {
                            if (completed.compareAndSet(false, true)) {
                                ctx.rawSuccess(answer)
                            }
                        } else {
                            queryPhysicalNetworkFallback(rawAnswerOnFailure = answer)
                        }
                    },
                    onError = {
                        if (cancelSignal.isCanceled) {
                            if (completed.compareAndSet(false, true)) {
                                ctx.errnoCode(OsConstants.ECANCELED)
                            }
                        } else {
                            queryPhysicalNetworkFallback(rawAnswerOnFailure = null)
                        }
                    }
                )
            } catch (_: Throwable) {
                queryPhysicalNetworkFallback(rawAnswerOnFailure = null)
            }
        }

        override fun lookup(ctx: ExchangeContext, network: String, domain: String) {
            dnsExecutor.execute {
                try {
                    val wantV4 = (network.isEmpty() || network.endsWith("4"))
                    val wantV6 = (network.isEmpty() || network.endsWith("6")) &&
                        store.settings.value.ipMode.hasIpv6

                    val sysAddrs = runCatching {
                        InetAddress.getAllByName(domain)
                            .filter { DnsWireFallback.isValidPublicAddress(it) }
                            .filter {
                                val isV6 = it is Inet6Address
                                (isV6 && wantV6) || (!isV6 && wantV4)
                            }
                    }.getOrDefault(emptyList())

                    val resolved = if (sysAddrs.isNotEmpty()) {
                        sysAddrs
                    } else {
                        controlHttp.resolvePublicAddressesViaDoh(
                            hostname = domain,
                            includeIpv6 = wantV6
                        ).filter {
                            val isV6 = it is Inet6Address
                            (isV6 && wantV6) || (!isV6 && wantV4)
                        }
                    }

                    val lines = resolved.mapNotNull { addr ->
                        stripZoneIndex(addr.hostAddress.orEmpty()).takeIf { it.isNotEmpty() }
                    }.distinct()

                    if (lines.isNotEmpty()) {
                        ctx.success(lines.joinToString("\n"))
                    } else {
                        ctx.errnoCode(OsConstants.EHOSTUNREACH)
                    }
                } catch (_: Throwable) {
                    ctx.errnoCode(OsConstants.EHOSTUNREACH)
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private object Api29DnsResolver {
        fun rawQuery(
            network: Network?,
            message: ByteArray,
            executor: java.util.concurrent.Executor,
            cancelSignal: CancellationSignal,
            onAnswer: (ByteArray, Int) -> Unit,
            onError: () -> Unit
        ) {
            DnsResolver.getInstance().rawQuery(
                network,
                message,
                DnsResolver.FLAG_NO_CACHE_LOOKUP,
                executor,
                cancelSignal,
                object : DnsResolver.Callback<ByteArray> {
                    override fun onAnswer(answer: ByteArray, rcode: Int) {
                        onAnswer(answer, rcode)
                    }

                    override fun onError(error: DnsResolver.DnsException) {
                        onError()
                    }
                }
            )
        }
    }

    override fun localDNSTransport(): LocalDNSTransport = androidLocalDnsTransport

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        // SELinux / Android 11+ restricts NETLINK_ROUTE / getifaddrs inside libbox.
        // We bypass libbox auto-detect and explicitly protect the TUN FD.
        // The interface selection is handled by ConnectivityManager.allNetworks + LinkProperties.
        // Note: protect(fd) is still required for the TUN socket.
        if (!vpnService.protect(fd)) {
            store.appendLog(LogLevel.WARN, "TUN", "VpnService.protect(fd) returned false")
        }
    }

    override fun openTun(options: TunOptions): Int {
        val prepareIntent = VpnService.prepare(vpnService)
        if (prepareIntent != null) {
            throw IllegalStateException("VPN permission not granted")
        }

        val builder = vpnService.Builder()
            .setSession("Foxify")
            .setBlocking(false)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        val mtu = options.mtu.takeIf { it in 1280..1500 } ?: 1280
        builder.setMtu(mtu)

        var hasTunV4 = false
        val inet4Iter = options.inet4Address
        while (inet4Iter != null && inet4Iter.hasNext()) {
            val prefix = inet4Iter.next()
            builder.addAddress(prefix.address(), prefix.prefix())
            hasTunV4 = true
        }

        var hasTunV6 = false
        val inet6Iter = options.inet6Address
        while (inet6Iter != null && inet6Iter.hasNext()) {
            val prefix = inet6Iter.next()
            builder.addAddress(prefix.address(), prefix.prefix())
            hasTunV6 = true
        }

        var addedAnyRoute = false
        if (options.autoRoute) {
            val route4 = options.inet4RouteRange
            while (route4 != null && route4.hasNext()) {
                val r = route4.next()
                builder.addRoute(r.address(), r.prefix())
                addedAnyRoute = true
            }

            val route6 = options.inet6RouteRange
            while (route6 != null && route6.hasNext()) {
                val r = route6.next()
                builder.addRoute(r.address(), r.prefix())
                addedAnyRoute = true
            }

            // Explicitly add host /32 or /128 routes for every TUN DNS server AFTER route ranges:
            // when bypassLan is enabled, route_exclude_address excludes 172.16.0.0/12 which
            // otherwise blackholes 172.19.0.2 and prevents system DNS queries from entering TUN.
            val dnsServers = mutableListOf<String>()
            try {
                val dnsIter = options.dnsServerAddress
                while (dnsIter != null && dnsIter.hasNext()) {
                    val dnsAddr = dnsIter.next()?.trim().orEmpty()
                    if (dnsAddr.isNotEmpty()) {
                        dnsServers.add(dnsAddr)
                    }
                }
            } catch (_: Exception) {
            }
            if (dnsServers.isEmpty()) {
                if (hasTunV4) dnsServers.add("172.19.0.2")
                if (hasTunV6) dnsServers.add("fdfe:dcba:9876::2")
            }
            for (dnsAddr in dnsServers.distinct()) {
                runCatching {
                    builder.addDnsServer(dnsAddr)
                    builder.addRoute(dnsAddr, if (dnsAddr.contains(':')) 128 else 32)
                }
            }
        }
        if (!addedAnyRoute) {
            builder.addRoute("0.0.0.0", 0)
        }

        // Always exclude Foxify's own package so control-plane & HTTP/2 CONNECT sockets never loop
        val disallowed = linkedSetOf(vpnService.packageName)
        val exclIter = options.excludePackage
        while (exclIter != null && exclIter.hasNext()) {
            val pkg = exclIter.next()
            if (!pkg.isNullOrBlank()) disallowed.add(pkg)
        }
        for (pkg in disallowed) {
            try {
                builder.addDisallowedApplication(pkg)
            } catch (_: Exception) {
            }
        }

        val pfd = builder.establish()
            ?: throw IllegalStateException("VpnService establish returned null")
        onUnderlyingNetworkChanged?.invoke(collectPhysicalInternetNetworks().firstOrNull()?.network)
        onTunOpened(pfd)
        return pfd.fd
    }

    override fun registerMyInterface(name: String?) {}

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int
    ): ConnectionOwner = ConnectionOwner()

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        closeDefaultInterfaceMonitor(listener)
        lastNotifiedIfKey = null

        notifyBestPhysicalInterface(listener)

        val reqBuilder = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                notifyBestPhysicalInterface(listener)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                notifyBestPhysicalInterface(listener)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                notifyBestPhysicalInterface(listener)
            }

            override fun onLost(network: Network) {
                notifyBestPhysicalInterface(listener)
            }
        }
        defaultNetworkCallback = callback
        try {
            connectivityManager.registerNetworkCallback(reqBuilder.build(), callback)
        } catch (_: Exception) {
        }
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        defaultNetworkCallback?.let { cb ->
            try {
                connectivityManager.unregisterNetworkCallback(cb)
            } catch (_: Exception) {
            }
        }
        defaultNetworkCallback = null
        lastNotifiedIfKey = null
    }

    private fun resolveInterfaceIndex(ifName: String, javaNetIf: java.net.NetworkInterface? = null): Int {
        val resolved = try {
            (javaNetIf ?: java.net.NetworkInterface.getByName(ifName))?.index ?: 0
        } catch (_: Exception) {
            0
        }
        if (resolved > 0) {
            syntheticInterfaceIndices[ifName] = resolved
            return resolved
        }
        return syntheticInterfaceIndices.getOrPut(ifName) {
            nextSyntheticIndex.getAndIncrement()
        }
    }

    @Suppress("DEPRECATION")
    private fun collectPhysicalInternetNetworks(): List<PhysicalNetworkCandidate> {
        val active = try { connectivityManager.activeNetwork } catch (_: Exception) { null }
        val rawNetworks = LinkedHashSet<Network>()
        if (active != null) rawNetworks.add(active)
        try {
            connectivityManager.allNetworks?.forEach { rawNetworks.add(it) }
        } catch (_: Exception) {
        }

        val candidates = mutableListOf<PhysicalNetworkCandidate>()
        for (net in rawNetworks) {
            val caps = try { connectivityManager.getNetworkCapabilities(net) } catch (_: Exception) { null } ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            val lp = try { connectivityManager.getLinkProperties(net) } catch (_: Exception) { null } ?: continue
            val ifName = lp.interfaceName.orEmpty().trim()
            if (ifName.isEmpty() || lp.linkAddresses.isEmpty()) continue
            candidates.add(
                PhysicalNetworkCandidate(
                    network = net,
                    caps = caps,
                    linkProps = lp,
                    ifName = ifName,
                    isActive = net == active,
                    isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                )
            )
        }

        candidates.sortWith(
            compareByDescending<PhysicalNetworkCandidate> { it.isActive }
                .thenByDescending { it.isValidated }
                .thenByDescending {
                    it.caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                        it.caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                }
        )
        return candidates
    }

    private fun notifyBestPhysicalInterface(listener: InterfaceUpdateListener) {
        try {
            val best = collectPhysicalInternetNetworks().firstOrNull()
            if (best == null) {
                if (lastNotifiedIfKey != "none") {
                    lastNotifiedIfKey = "none"
                    onUnderlyingNetworkChanged?.invoke(null)
                    listener.updateDefaultInterface("", -1, false, false)
                }
                return
            }
            val ifIndex = resolveInterfaceIndex(best.ifName)
            val isExpensive = !best.caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            // Only notify sing-box when the physical interface or its index changes;
            // meteredness flips on the same interface must not trigger ResetNetwork().
            val key = "${best.ifName}:$ifIndex"
            if (lastNotifiedIfKey == key) return
            lastNotifiedIfKey = key
            onUnderlyingNetworkChanged?.invoke(best.network)
            listener.updateDefaultInterface(best.ifName, ifIndex, isExpensive, false)
        } catch (_: Exception) {
        }
    }

    override fun startNeighborMonitor(listener: NeighborUpdateListener?) {}

    override fun closeNeighborMonitor(listener: NeighborUpdateListener?) {}

    @Suppress("DEPRECATION")
    override fun getInterfaces(): NetworkInterfaceIterator {
        val result = mutableListOf<NetworkInterface>()
        val seenNames = HashSet<String>()
        try {
            // Android 11+ SELinux restriction blocks `java.net.NetworkInterface.getNetworkInterfaces()`
            // and `getByName(ifName)` (omits rmnet* cellular interfaces or returns index = 0).
            // Synthesize `io.nekohasekai.libbox.NetworkInterface` entries from verified physical
            // `ConnectivityManager` networks so `DefaultInterface` and `InterfaceFinder` always match.
            for (cand in collectPhysicalInternetNetworks()) {
                val ifName = cand.ifName
                if (!seenNames.add(ifName)) continue

                val caps = cand.caps
                val lp = cand.linkProps
                val javaNetIf = try {
                    java.net.NetworkInterface.getByName(ifName)
                } catch (_: Exception) {
                    null
                }

                val boxIf = NetworkInterface()
                boxIf.name = ifName
                boxIf.index = resolveInterfaceIndex(ifName, javaNetIf)

                val lpMtu = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) lp.mtu else 0
                val nifMtu = try { javaNetIf?.mtu ?: 0 } catch (_: Exception) { 0 }
                boxIf.mtu = when {
                    lpMtu > 0 -> lpMtu
                    nifMtu > 0 -> nifMtu
                    else -> 1500
                }

                boxIf.type = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Libbox.InterfaceTypeWIFI
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Libbox.InterfaceTypeCellular
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Libbox.InterfaceTypeEthernet
                    else -> Libbox.InterfaceTypeOther
                }

                var flags = OsConstants.IFF_UP or OsConstants.IFF_RUNNING
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                ) {
                    flags = flags or OsConstants.IFF_MULTICAST
                }
                if (javaNetIf != null) {
                    try {
                        if (javaNetIf.isLoopback) flags = flags or OsConstants.IFF_LOOPBACK
                        if (javaNetIf.isPointToPoint) flags = flags or OsConstants.IFF_POINTOPOINT
                        if (javaNetIf.supportsMulticast()) flags = flags or OsConstants.IFF_MULTICAST
                    } catch (_: Exception) {
                    }
                }
                boxIf.flags = flags

                val cidrs = lp.linkAddresses.mapNotNull { la ->
                    val rawAddr = la.address?.hostAddress ?: return@mapNotNull null
                    val cleanIp = stripZoneIndex(rawAddr)
                    if (cleanIp.isEmpty()) return@mapNotNull null
                    val maxBits = if (la.address is Inet6Address) 128 else 32
                    val prefixLen = la.prefixLength.coerceIn(0, maxBits)
                    "$cleanIp/$prefixLen"
                }.ifEmpty {
                    javaNetIf?.interfaceAddresses?.mapNotNull { ia ->
                        val rawAddr = ia.address?.hostAddress ?: return@mapNotNull null
                        val cleanIp = stripZoneIndex(rawAddr)
                        if (cleanIp.isEmpty()) return@mapNotNull null
                        val maxBits = if (ia.address is Inet6Address) 128 else 32
                        val prefixLen = ia.networkPrefixLength.toInt().coerceIn(0, maxBits)
                        "$cleanIp/$prefixLen"
                    }.orEmpty()
                }
                if (cidrs.isEmpty()) continue
                boxIf.addresses = SimpleStringIterator(cidrs)

                val dnsList = lp.dnsServers.mapNotNull { addr ->
                    addr.hostAddress?.let(::stripZoneIndex)?.takeIf { it.isNotEmpty() }
                }
                if (dnsList.isNotEmpty()) {
                    boxIf.dnsServer = SimpleStringIterator(dnsList)
                }

                val gateways = lp.routes.mapNotNull { route ->
                    val gw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        if (route.isDefaultRoute) route.gateway else null
                    } else {
                        if (route.destination.prefixLength == 0) route.gateway else null
                    }
                    gw?.hostAddress?.let(::stripZoneIndex)?.takeIf { it.isNotEmpty() }
                }
                if (gateways.isNotEmpty()) {
                    boxIf.gateway = SimpleStringIterator(gateways)
                }

                boxIf.metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                result.add(boxIf)
            }

            // Legacy fallback (Android < 11 or non-SELinux-restricted environments)
            if (result.isEmpty()) {
                val enumIfs = try { java.net.NetworkInterface.getNetworkInterfaces() } catch (_: Exception) { null }
                val legacyListIfs = if (enumIfs != null) Collections.list(enumIfs) else emptyList()
                for (nif in legacyListIfs) {
                    val ifName = nif.name.orEmpty()
                    if (ifName.isEmpty() || !seenNames.add(ifName)) continue
                    val boxIf = NetworkInterface()
                    boxIf.name = ifName
                    boxIf.index = resolveInterfaceIndex(ifName, nif)
                    boxIf.mtu = try { nif.mtu.takeIf { it > 0 } ?: 1500 } catch (_: Exception) { 1500 }

                    var flags = 0
                    try {
                        if (nif.isUp) flags = flags or OsConstants.IFF_UP or OsConstants.IFF_RUNNING
                        if (nif.isLoopback) flags = flags or OsConstants.IFF_LOOPBACK
                        if (nif.isPointToPoint) flags = flags or OsConstants.IFF_POINTOPOINT
                        if (nif.supportsMulticast()) flags = flags or OsConstants.IFF_MULTICAST
                    } catch (_: Exception) {
                        flags = OsConstants.IFF_UP or OsConstants.IFF_RUNNING
                    }
                    boxIf.flags = flags

                    val cidrs = nif.interfaceAddresses.mapNotNull { ia ->
                        val rawAddr = ia.address?.hostAddress ?: return@mapNotNull null
                        val cleanIp = stripZoneIndex(rawAddr)
                        if (cleanIp.isEmpty()) return@mapNotNull null
                        val maxBits = if (ia.address is Inet6Address) 128 else 32
                        val prefixLen = ia.networkPrefixLength.toInt().coerceIn(0, maxBits)
                        "$cleanIp/$prefixLen"
                    }
                    boxIf.addresses = SimpleStringIterator(cidrs)
                    result.add(boxIf)
                }
            }
        } catch (_: Exception) {
        }

        return object : NetworkInterfaceIterator {
            private var cursor = 0
            override fun hasNext(): Boolean = cursor < result.size
            override fun next(): NetworkInterface = result[cursor++]
        }
    }

    override fun underNetworkExtension(): Boolean = false

    override fun includeAllNetworks(): Boolean = false

    override fun clearDNSCache() {}

    override fun readWIFIState(): WIFIState? = null

    override fun sendNotification(notification: Notification?) {}

    override fun cancelNotification(tag: String?, id: Int) {}

    override fun usePlatformAutoRedirect(): Boolean = false

    override fun createAutoRedirect(
        options: ByteArray?,
        handler: AutoRedirectHandler?
    ): AutoRedirectSession? = null

    override fun usePlatformBridge(): Boolean = false

    override fun createBridge(options: BridgeOptions?): BridgeSession? = null

    override fun usePlatformShell(): Boolean = false

    override fun checkPlatformShell() {}

    override fun lookupSFTPServer(): String = ""

    override fun lookupUser(name: String?): PlatformUser? = null

    override fun openShellSession(
        user: PlatformUser?,
        command: String?,
        args: StringIterator?,
        workingDir: String?,
        cols: Int,
        rows: Int
    ): ShellSession? = null

    override fun readSystemSSHHostKey(): String = ""

    override fun tailscaleHostname(): String = "foxify-android"



    private fun stripZoneIndex(hostAddress: String): String {
        val pct = hostAddress.indexOf('%')
        return if (pct >= 0) hostAddress.substring(0, pct) else hostAddress
    }

    private class SimpleStringIterator(private val items: List<String>) : StringIterator {
        private var index = 0
        override fun len(): Int = items.size
        override fun hasNext(): Boolean = index < items.size
        override fun next(): String = items[index++]
    }
}
