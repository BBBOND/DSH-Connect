package com.bbbond.dshapp.web

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/// VPN 路由判定（设计 §5.1）：有 VPN 不等于目标可达，但也不要求 DNS 返回的每个地址都被路由覆盖；
/// 双栈中只要一族地址落在当前 VPN 路由内就继续探测，全族缺失才算失败。
class VpnRouteTest {
    private val ipv4 = InetAddress.getByName("192.0.2.9")
    private val ipv6 = InetAddress.getByName("fd7a:115c:a1e0::9")
    private val dualStack = listOf(ipv4, ipv6)

    @Test
    fun dualStackWithOnlyIpv4Routed_isRoutable() {
        // VPN 只下发 IPv4 路由时，AAAA 记录不该拖垮可达判定。
        assertTrue(hasRoutableAddress(dualStack) { it is Inet4Address })
    }

    @Test
    fun dualStackWithOnlyIpv6Routed_isRoutable() {
        assertTrue(hasRoutableAddress(dualStack) { it is Inet6Address })
    }

    @Test
    fun dualStackWithoutAnyRoute_isNotRoutable() {
        assertFalse(hasRoutableAddress(dualStack) { false })
    }

    @Test
    fun emptyAddressList_isNotRoutable() {
        assertFalse(
            hasRoutableAddress(emptyList()) {
                fail("没有解析地址时不应调用路由判定")
                false
            },
        )
    }

    @Test
    fun singleStackRouted_isRoutable() {
        assertTrue(hasRoutableAddress(listOf(ipv4)) { it == ipv4 })
        assertTrue(hasRoutableAddress(listOf(ipv6)) { it == ipv6 })
        assertFalse("单栈地址未被路由覆盖", hasRoutableAddress(listOf(ipv4)) { it == ipv6 })
    }
}
