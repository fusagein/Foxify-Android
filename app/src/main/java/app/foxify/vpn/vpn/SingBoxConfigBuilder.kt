package app.foxify.vpn.vpn

import app.foxify.vpn.model.DnsPreset
import app.foxify.vpn.model.FoxifySettings
import app.foxify.vpn.model.ProxyCandidate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URI

/**
 * Deterministic, injection-safe JSON configuration builder for Foxify's bundled
 * `sing-box 1.15.0-foxify` (`libbox.aar`) engine on Android.
 */
object SingBoxConfigBuilder {

    private val IPV4_LAN_CIDRS = listOf(
        "10.0.0.0/8",
        "172.16.0.0/12",
        "192.168.0.0/16",
        "169.254.0.0/16"
    )
    private val IPV6_LAN_CIDRS = listOf(
        "fc00::/7",
        "fe80::/10"
    )

    private val FCM_MTALK_DOMAINS = listOf(
        "mtalk.google.com",
        "alt1-mtalk.google.com",
        "alt2-mtalk.google.com",
        "alt3-mtalk.google.com",
        "alt4-mtalk.google.com",
        "alt5-mtalk.google.com",
        "alt6-mtalk.google.com",
        "alt7-mtalk.google.com",
        "alt8-mtalk.google.com"
    )
    private val FCM_FALLBACK_SUFFIXES = listOf(
        "google.com",
        "googleapis.com",
        "gstatic.com",
        "android.com"
    )
    private val FCM_PORTS = listOf(5228, 5229, 5230)

    data class DohEndpoint(
        val host: String,
        val port: Int,
        val path: String,
        val isIpLiteral: Boolean
    )

    fun validateAndParseDoh(preset: DnsPreset, customDohUrl: String): DohEndpoint? {
        val rawUrl = when (preset) {
            DnsPreset.SYSTEM -> return null
            DnsPreset.CLOUDFLARE -> "https://1.1.1.1/dns-query"
            DnsPreset.GOOGLE -> "https://8.8.8.8/dns-query"
            DnsPreset.QUAD9 -> "https://9.9.9.9/dns-query"
            DnsPreset.CUSTOM_DOH -> customDohUrl.trim()
        }
        require(rawUrl.isNotEmpty()) { "Enter a valid HTTPS DoH URL." }
        val uri = try {
            URI(rawUrl)
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid DoH URL syntax: ${e.message}")
        }
        require(uri.scheme?.equals("https", ignoreCase = true) == true) {
            "Custom DoH URL must use https://"
        }
        require(uri.rawUserInfo.isNullOrEmpty() && uri.rawQuery.isNullOrEmpty() && uri.rawFragment.isNullOrEmpty()) {
            "Custom DoH URL must not contain userinfo, query parameters, or fragments."
        }
        val host = uri.host?.trim('[', ']').orEmpty()
        require(host.isNotEmpty()) { "Custom DoH URL is missing a hostname." }
        val port = if (uri.port > 0) uri.port else 443
        val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/dns-query"
        val isIp = isIpLiteral(host)
        return DohEndpoint(host = host, port = port, path = path, isIpLiteral = isIp)
    }

    fun buildTunnelConfig(
        settings: FoxifySettings,
        candidate: ProxyCandidate,
        proxyPassJwt: String,
        appPackageName: String = "com.foxify.vpn",
        loopbackProbePort: Int = 0,
        loopbackProbePassword: String = "",
        preResolvedEdgeIps: List<String> = emptyList()
    ): String {
        require(candidate.host.isNotBlank() && candidate.port in 1..65535) {
            "Invalid Mozilla HTTP/2 CONNECT edge endpoint."
        }
        require(proxyPassJwt.isNotBlank()) {
            "A valid Mozilla Guardian proxy pass is required."
        }
        val clampedMtu = settings.mtu.coerceIn(1280, 1500)
        val doh = validateAndParseDoh(settings.dnsPreset, settings.customDohUrl)

        val localDnsTag = "local-dns"
        val edgeHostsTag = "edge-hosts"
        val remoteDnsTag = "remote-dns"
        val finalDnsTag = if (doh != null) remoteDnsTag else localDnsTag
        val cleanEdgeIps = preResolvedEdgeIps.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val proxyDomainResolver = if (cleanEdgeIps.isNotEmpty()) edgeHostsTag else localDnsTag

        val root: JsonObject = buildJsonObject {
            put("log", buildJsonObject {
                put("level", "info")
                put("timestamp", true)
            })

            put("certificate", buildJsonObject {
                put("store", "mozilla")
            })

            // DNS
            put("dns", buildJsonObject {
                put("servers", buildJsonArray {
                    add(buildJsonObject {
                        put("type", "local")
                        put("tag", localDnsTag)
                    })
                    if (cleanEdgeIps.isNotEmpty()) {
                        add(buildJsonObject {
                            put("type", "hosts")
                            put("tag", edgeHostsTag)
                            put("predefined", buildJsonObject {
                                put(candidate.host, buildJsonArray {
                                    for (ip in cleanEdgeIps) add(JsonPrimitive(ip))
                                })
                            })
                        })
                    }
                    if (doh != null) {
                        add(buildJsonObject {
                            put("type", "https")
                            put("tag", remoteDnsTag)
                            put("server", doh.host)
                            if (doh.port != 443) {
                                put("server_port", doh.port)
                            }
                            if (doh.path != "/dns-query") {
                                put("path", doh.path)
                            }
                            if (!doh.isIpLiteral) {
                                put("domain_resolver", localDnsTag)
                            }
                            put("detour", "proxy-out")
                        })
                    }
                })
                put("final", finalDnsTag)
                put("disable_cache", false)
                put("cache_capacity", 4096)
                put("timeout", "6s")
                put("optimistic", buildJsonObject {
                    put("enabled", true)
                    put("timeout", "1h")
                })
                if (settings.ipMode.dnsStrategy.isNotEmpty()) {
                    put("strategy", settings.ipMode.dnsStrategy)
                }
            })

            // HTTP clients: used by sing-box router/DNS HTTP requests when outbound detour is active
            put("http_clients", buildJsonArray {
                add(buildJsonObject {
                    put("tag", "default-http-client")
                    put("engine", "go")
                    put("version", 2)
                    put("tls", buildJsonObject {
                        put("utls", buildJsonObject {
                            put("enabled", true)
                            put("fingerprint", "chrome")
                        })
                    })
                })
            })

            // Inbounds: Android VpnService TUN + authenticated loopback probe port
            put("inbounds", buildJsonArray {
                add(buildJsonObject {
                    put("type", "tun")
                    put("tag", "tun-in")
                    put("mtu", clampedMtu)
                    put("auto_route", true)
                    put("strict_route", true)
                    put("dns_mode", "hijack")
                    put("address", buildJsonArray {
                        if (settings.ipMode.hasIpv4) add(JsonPrimitive("172.19.0.1/30"))
                        if (settings.ipMode.hasIpv6) add(JsonPrimitive("fdfe:dcba:9876::1/126"))
                    })
                    put("dns_address", buildJsonArray {
                        if (settings.ipMode.hasIpv4) add(JsonPrimitive("172.19.0.2"))
                        if (settings.ipMode.hasIpv6) add(JsonPrimitive("fdfe:dcba:9876::2"))
                    })
                    if (appPackageName.isNotBlank()) {
                        put("exclude_package", buildJsonArray {
                            add(JsonPrimitive(appPackageName))
                        })
                    }
                    if (settings.bypassLan) {
                        put("route_exclude_address", buildLanCidrArray(settings.ipMode.hasIpv6))
                    }
                    put("platform", buildJsonObject {
                        put("http_proxy", buildJsonObject {
                            put("enabled", false)
                        })
                    })
                })

                if (loopbackProbePort in 1024..65535 && loopbackProbePassword.isNotBlank()) {
                    add(buildJsonObject {
                        put("type", "mixed")
                        put("tag", "loopback-probe-in")
                        put("listen", "127.0.0.1")
                        put("listen_port", loopbackProbePort)
                        put("reuse_addr", true)
                        put("users", buildJsonArray {
                            add(buildJsonObject {
                                put("username", "foxify-probe")
                                put("password", loopbackProbePassword)
                            })
                        })
                    })
                }
            })

            // Outbounds: direct + Mozilla HTTP/2 CONNECT with dynamic bearer token
            put("outbounds", buildJsonArray {
                add(buildJsonObject {
                    put("type", "direct")
                    put("tag", "direct-out")
                })
                add(buildJsonObject {
                    put("type", "http")
                    put("tag", "proxy-out")
                    put("server", candidate.host)
                    put("server_port", candidate.port)
                    put("domain_resolver", proxyDomainResolver)
                    put("connect_timeout", "8s")
                    put("tcp_keep_alive", "25s")
                    put("tcp_keep_alive_interval", "10s")
                    put("version", 2)
                    put("disable_version_fallback", true)
                    put("max_concurrent_streams", 100)
                    put("stream_receive_window", "16 MB")
                    put("connection_receive_window", "32 MB")
                    put("keep_alive_period", "20s")
                    put("idle_timeout", "120s")
                    put("dynamic_bearer_token", true)
                    put("headers", buildJsonObject {
                        put("Proxy-Authorization", "Bearer $proxyPassJwt")
                    })
                    put("tls", buildJsonObject {
                        put("enabled", true)
                        put("server_name", candidate.host)
                        put("utls", buildJsonObject {
                            put("enabled", true)
                            put("fingerprint", "chrome")
                        })
                        if (settings.tlsFragmentEnabled) {
                            put("fragment", true)
                            put("fragment_fallback_delay", "300ms")
                        }
                    })
                })
            })

            // Route rules
            put("route", buildJsonObject {
                put("rules", buildJsonArray {
                    add(buildJsonObject {
                        put("protocol", "dns")
                        put("action", "hijack-dns")
                    })
                    add(buildJsonObject {
                        put("port", 53)
                        put("action", "hijack-dns")
                    })
                    add(buildJsonObject {
                        put("port", 853)
                        put("action", "reject")
                    })
                    if (settings.bypassLan) {
                        add(buildJsonObject {
                            put("ip_cidr", buildLanCidrArray(settings.ipMode.hasIpv6))
                            put("outbound", "direct-out")
                        })
                    }
                    // HTTP/2 CONNECT does not carry UDP; fail-fast non-DNS UDP (e.g. QUIC 443)
                    // so browsers and apps switch immediately to HTTPS over TCP without stalling.
                    add(buildJsonObject {
                        put("network", "udp")
                        put("action", "reject")
                    })
                    if (!settings.ipMode.hasIpv6) {
                        add(buildJsonObject {
                            put("ip_version", 6)
                            put("action", "reject")
                        })
                    }
                    if (!settings.ipMode.hasIpv4) {
                        add(buildJsonObject {
                            put("ip_version", 4)
                            put("action", "reject")
                        })
                    }
                    // Fastly MASQUE proxy returns 502 / stalls on non-443 ports such as Android FCM 5228-5230.
                    add(buildJsonObject {
                        put("domain", buildJsonArray {
                            for (d in FCM_MTALK_DOMAINS) add(JsonPrimitive(d))
                        })
                        put("override_port", 443)
                        put("outbound", "proxy-out")
                    })
                    add(buildJsonObject {
                        put("domain_suffix", buildJsonArray {
                            for (s in FCM_FALLBACK_SUFFIXES) add(JsonPrimitive(s))
                        })
                        put("port", buildJsonArray {
                            for (p in FCM_PORTS) add(JsonPrimitive(p))
                        })
                        put("override_port", 443)
                        put("outbound", "proxy-out")
                    })
                    add(buildJsonObject {
                        put("outbound", "proxy-out")
                    })
                })
                put("final", "proxy-out")
                put("auto_detect_interface", true)
                put("find_process", false)
                put("default_domain_resolver", localDnsTag)
                put("default_http_client", "default-http-client")
            })

            put("experimental", buildJsonObject {
                put("cache_file", buildJsonObject {
                    put("enabled", false)
                })
            })
        }

        return root.toString()
    }

    private fun buildLanCidrArray(includeIpv6: Boolean): JsonArray = buildJsonArray {
        for (cidr in IPV4_LAN_CIDRS) add(JsonPrimitive(cidr))
        if (includeIpv6) {
            for (cidr in IPV6_LAN_CIDRS) add(JsonPrimitive(cidr))
        }
    }

    private fun isIpLiteral(host: String): Boolean {
        if (host.contains(':')) return true // IPv6 literal
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }
    }
}
