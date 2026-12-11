package com.samable.ccw_mobile.modeck.cast

import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.TimeUnit
import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import android.util.Xml
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser

data class DlnaRenderer(val udn: String, val name: String, val controlUrl: String)

/** 一次搜索的完整结果（含诊断信息，用于空结果时提示） */
data class SsdpResult(
    val renderers: List<DlnaRenderer>,
    val responses: Int,
    val locations: Int,
    val interfaceName: String?,
    val unicastHosts: Int,
)

/**
 * SSDP 搜索局域网 DLNA 渲染设备（MediaRenderer），解析描述 XML 取 friendlyName
 * 与 AVTransport controlURL。
 * 两段式搜索：
 * ① 组播 M-SEARCH（标准方式，部分路由器/省电策略会过滤组播）；
 * ② 子网单播扫描（对 254 个地址逐个发单播 M-SEARCH，绕过组播过滤，投屏 App 常用兜底）。
 */
object SsdpDiscovery {
    private const val TAG = "ModeckCast"
    private const val SSDP_ADDR = "239.255.255.250"
    private const val SSDP_PORT = 1900
    private const val MAX_DEVICE_XML = 24
    private val http = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()

    /** 后台线程搜索，窗口结束后主线程回调一次结果 */
    fun search(context: Context, windowMs: Long, onResult: (SsdpResult) -> Unit) {
        Thread {
            val renderers = LinkedHashMap<String, DlnaRenderer>()
            var responses = 0
            val locations = HashSet<String>()
            var ifaceName: String? = null
            var unicastHosts = 0
            val lock = try {
                (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                    .createMulticastLock("modeck-ssdp")
                    .apply { setReferenceCounted(false); acquire() }
            } catch (e: Exception) { null }
            Log.d(TAG, "SSDP search start, multicastLock=${lock != null}")
            try {
                val socket = MulticastSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(0))
                    timeToLive = 4
                    soTimeout = 200
                }
                // 双卡+流量场景组播可能走蜂窝口，显式绑到有局域网 IP 的网卡
                val iface = NetworkInterface.getNetworkInterfaces().asSequence()
                    .firstOrNull { nif ->
                        nif.isUp && !nif.isLoopback &&
                            nif.inetAddresses.toList().any { it is Inet4Address && it.isSiteLocalAddress }
                    }
                if (iface != null) {
                    socket.networkInterface = iface
                    ifaceName = iface.name
                    Log.d(TAG, "SSDP via interface $ifaceName")
                } else {
                    Log.d(TAG, "SSDP: no site-local IPv4 interface (WiFi off?)")
                }
                val group = InetAddress.getByName(SSDP_ADDR)
                socket.joinGroup(group)
                // 部分电视只应答特定 ST，三种并发搜
                val queries = listOf(
                    "ssdp:all",
                    "upnp:rootdevice",
                    "urn:schemas-upnp-org:device:MediaRenderer:1",
                ).map { st ->
                    (
                        "M-SEARCH * HTTP/1.1\r\n" +
                            "HOST: $SSDP_ADDR:$SSDP_PORT\r\n" +
                            "MAN: \"ssdp:discover\"\r\n" +
                            "MX: 2\r\n" +
                            "ST: $st\r\n\r\n"
                        ).toByteArray(Charsets.US_ASCII)
                }
                fun drain(ms: Long) {
                    val end = System.currentTimeMillis() + ms
                    val buf = ByteArray(4096)
                    while (System.currentTimeMillis() < end) {
                        val packet = DatagramPacket(buf, buf.size)
                        try { socket.receive(packet) } catch (e: SocketTimeoutException) { break }
                        responses++
                        val text = String(packet.data, 0, packet.length, Charsets.ISO_8859_1)
                        val location = headerValue(text, "LOCATION") ?: continue
                        if (locations.add(location)) {
                            Log.d(TAG, "SSDP response: $location")
                        }
                    }
                }
                val deadline = System.currentTimeMillis() + windowMs
                while (System.currentTimeMillis() < deadline) {
                    queries.forEach { socket.send(DatagramPacket(it, it.size, group, SSDP_PORT)) }
                    drain(400)
                }
                // ② 子网单播扫描：组播被过滤时的兜底（对每台设备发单播 M-SEARCH，应答仍是单播回包）
                val ip = iface?.inetAddresses?.toList()?.filterIsInstance<Inet4Address>()?.firstOrNull()
                if (ip != null) {
                    val b = ip.address
                    val prefix = "${b[0].toInt() and 0xFF}.${b[1].toInt() and 0xFF}.${b[2].toInt() and 0xFF}."
                    Log.d(TAG, "unicast sweep ${prefix}1-254")
                    var sent = 0
                    for (host in 1..254) {
                        if (System.currentTimeMillis() > deadline) { break }
                        val target = InetAddress.getByName(prefix + host)
                        for (q in queries) {
                            socket.send(DatagramPacket(q, q.size, target, SSDP_PORT))
                        }
                        sent++
                        if (sent % 32 == 0) { drain(120) }
                    }
                    unicastHosts = sent
                    Log.d(TAG, "unicast sweep done: $sent hosts")
                }
                drain(300)
                socket.close()
                Log.d(TAG, "SSDP done: responses=$responses locations=${locations.size}")
                for (loc in locations.take(MAX_DEVICE_XML)) {
                    parseRenderer(loc)?.let { renderer ->
                        Log.d(TAG, "DLNA renderer: ${renderer.name} (${renderer.controlUrl})")
                        renderers.putIfAbsent(renderer.udn, renderer)
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "SSDP search error", e)
            } finally {
                try { lock?.release() } catch (e: Exception) {}
            }
            Log.d(TAG, "SSDP result: ${renderers.size} renderer(s)")
            onResult(SsdpResult(renderers.values.toList(), responses, locations.size, ifaceName, unicastHosts))
        }.start()
    }

    private fun headerValue(text: String, name: String): String? =
        text.lineSequence()
            .firstOrNull { it.startsWith(name, ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.takeIf { it.isNotEmpty() }

    private fun parseRenderer(location: String): DlnaRenderer? {
        val xml = try {
            http.newCall(
                Request.Builder().url(location)
                    .header("USER-AGENT", "Android MoDeck/1.0 UPnP/1.0")
                    .build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) { return null }
                resp.body?.string() ?: return null
            }
        } catch (e: Exception) { return null }
        var friendly: String? = null
        var udn: String? = null
        var controlUrl: String? = null
        var inAvTransport = false
        var tagName = ""
        try {
            val parser = Xml.newPullParser()
            parser.setInput(xml.reader())
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> tagName = parser.name ?: ""
                    XmlPullParser.END_TAG -> tagName = ""
                    XmlPullParser.TEXT -> {
                        val text = parser.text?.trim().orEmpty()
                        if (text.isNotEmpty()) {
                            when (tagName) {
                                "friendlyName" -> if (friendly == null) { friendly = text }
                                "UDN" -> if (udn == null) { udn = text }
                                "serviceType" -> inAvTransport = text.contains("AVTransport")
                                "controlURL" -> if (inAvTransport && controlUrl.isNullOrBlank()) { controlUrl = text }
                            }
                        }
                    }
                }
                event = parser.next()
            }
        } catch (e: Exception) { return null }
        val cu = controlUrl?.takeIf { it.isNotBlank() } ?: return null
        val abs = try { URL(URL(location), cu).toString() } catch (e: Exception) { cu }
        return DlnaRenderer(udn ?: abs, friendly ?: "DLNA 设备", abs)
    }
}
