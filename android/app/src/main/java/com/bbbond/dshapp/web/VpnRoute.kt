package com.bbbond.dshapp.web

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.bbbond.dshapp.token.UrlNormalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.URI

internal fun ConnectivityManager.activeVpn(): Network? =
    activeNetwork?.takeIf { getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }

/**
 * 解析地址是否被当前 VPN 路由覆盖（纯函数，便于 JVM 单测）：
 * DNS 常常同时返回 A/AAAA 记录，只要求“至少一个地址可达”即可继续探测；
 * 双栈里另一族缺路由并不代表目标不可达（VPN 只下发 IPv4 路由时，AAAA 记录不该拖垮判定）。
 */
internal fun hasRoutableAddress(
    addresses: List<InetAddress>,
    isRouted: (InetAddress) -> Boolean,
): Boolean = addresses.any(isRouted)

/**
 * Use the selected Android network for DNS, route validation and an unauthenticated HTTP probe.
 * 只要 DNS 结果里有一个地址落在当前 VPN 路由内就继续探测；全部未覆盖（含没有解析结果）才算失败。
 */
internal suspend fun awaitVpnRoute(
    manager: ConnectivityManager,
    baseUrl: String,
    previousVpn: Network? = null,
): Network? =
    withContext(Dispatchers.IO) {
        val address = UrlNormalizer.displayAddress(baseUrl) ?: return@withContext null
        val url = URI(address).toURL()
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline) {
            val network = manager.activeVpn()
            if (network != null && network != previousVpn) {
                val reachable = runCatching {
                    val routes = manager.getLinkProperties(network)?.routes.orEmpty()
                    val addresses = network.getAllByName(url.host.removePrefix("[").removeSuffix("]")).toList()
                    if (!hasRoutableAddress(addresses) { ip -> routes.any { it.matches(ip) } }) {
                        return@runCatching false
                    }
                    val request = network.openConnection(url, Proxy.NO_PROXY) as HttpURLConnection
                    try {
                        request.requestMethod = "HEAD"
                        request.instanceFollowRedirects = false
                        request.useCaches = false
                        request.connectTimeout = 2_000
                        request.readTimeout = 2_000
                        request.responseCode in 100..599
                    } finally {
                        request.disconnect()
                    }
                }.getOrDefault(false)
                if (reachable && manager.activeVpn() == network) return@withContext network
            }
            delay(400)
        }
        null
    }

internal object TailscaleClient {
    private const val PACKAGE = "com.tailscale.ipn"
    private const val CONNECT = "com.tailscale.ipn.CONNECT_VPN"

    fun connect(context: Context): Boolean {
        val intent = Intent(CONNECT).setPackage(PACKAGE)
        return if (intent.resolveActivity(context.packageManager) != null) {
            launch(context, intent)
        } else {
            open(context)
        }
    }

    fun open(context: Context): Boolean =
        context.packageManager.getLaunchIntentForPackage(PACKAGE)?.let { launch(context, it) } == true

    private fun launch(context: Context, intent: Intent): Boolean = runCatching {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
}
