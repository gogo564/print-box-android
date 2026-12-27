package com.gogo564.printbox

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL

/// 局域网发现：先 mDNS 找 CUPS 广播的 _ipp._tcp，再退化为整段扫描 8080/1180。
/// 判定标准是 GET /api/version 返回带 version 字段的 JSON（cups-web 的公开接口）。
object Discovery {

    private val SCAN_PORTS = intArrayOf(8080, 1180, 631)

    suspend fun find(ctx: Context, onProgress: (String) -> Unit): List<String> {
        withContext(Dispatchers.Main) { onProgress("正在通过 mDNS 搜索打印服务…") }

        val found = LinkedHashMap<String, String>()
        for (ip in mdnsHosts(ctx)) {
            val hit = probeHost(ip, SCAN_PORTS) ?: continue
            found[hit.first] = hit.second
        }
        if (found.isNotEmpty()) return found.keys.toList()

        withContext(Dispatchers.Main) { onProgress("正在扫描局域网（约 10 秒）…") }
        val myIp = localIpv4() ?: return emptyList()
        val prefix = myIp.substringBeforeLast('.')
        val hosts = (1..254).map { "$prefix.$it" }.filter { it != myIp }

        val results = coroutineScope {
            val sem = Semaphore(48)
            hosts.map { host ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        val hit = probeHost(host, intArrayOf(8080, 1180))
                        hit?.first
                    }
                }
            }.awaitAll().filterNotNull()
        }
        for (u in results) found[u] = ""
        return found.keys.toList()
    }

    private suspend fun mdnsHosts(ctx: Context): List<String> = withContext(Dispatchers.IO) {
        val ips = java.util.Collections.synchronizedList(ArrayList<String>())
        val nsd = ctx.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
            ?: return@withContext emptyList()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                try {
                    nsd.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            serviceInfo.host?.hostAddress?.let { ips.add(it) }
                        }
                    })
                } catch (_: Exception) {
                }
            }

            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        try {
            nsd.discoverServices("_ipp._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
            delay(2600)
            nsd.stopServiceDiscovery(listener)
        } catch (_: Exception) {
        }
        ips.toList()
    }

    /// 命中返回 (baseUrl, version)
    private fun probeHost(host: String, ports: IntArray): Pair<String, String>? {
        for (p in ports) {
            val v = probe(host, p) ?: continue
            return "http://$host:$p" to v
        }
        return null
    }

    private fun probe(host: String, port: Int, timeoutMs: Int = 700): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("http://$host:$port/api/version").openConnection() as HttpURLConnection)
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.requestMethod = "GET"
            conn.useCaches = false
            if (conn.responseCode != 200) return null
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            if (!text.contains("version")) return null
            try {
                JSONObject(text).optString("version", "")
            } catch (e: Exception) {
                ""
            }
        } catch (e: Exception) {
            null
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun localIpv4(): String? {
        try {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && addr.isSiteLocalAddress) {
                        val host = addr.hostAddress ?: continue
                        if (host.startsWith("10.42.")) continue
                        return host
                    }
                }
            }
        } catch (_: Exception) {
        }
        return null
    }
}
