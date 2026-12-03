package com.bbbond.dshapp.web

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * 只读网络快照。用于工作台非遮挡提示与设置页诊断；
 * 不尝试控制 VPN，也不假设“有 VPN”就等于目标地址可达（设计 §5.1）。
 */
data class NetworkSnapshot(
    val online: Boolean,
    val vpnActive: Boolean,
    val validated: Boolean,
    val metered: Boolean,
) {
    companion object {
        /** 无法读取网络状态时按“未知但不要误报离线”处理。 */
        val Unknown = NetworkSnapshot(online = true, vpnActive = false, validated = false, metered = false)
    }
}

object NetworkStatusReader {
    fun snapshot(context: Context): NetworkSnapshot {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return NetworkSnapshot.Unknown
        val network = manager.activeNetwork ?: return NetworkSnapshot(false, false, false, false)
        val capabilities = manager.getNetworkCapabilities(network)
            ?: return NetworkSnapshot(online = false, vpnActive = false, validated = false, metered = manager.isActiveNetworkMetered)
        val hasInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val vpn = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        return NetworkSnapshot(
            online = hasInternet,
            vpnActive = vpn,
            validated = validated,
            metered = manager.isActiveNetworkMetered,
        )
    }
}