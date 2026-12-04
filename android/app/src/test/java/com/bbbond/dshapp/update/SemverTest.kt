package com.bbbond.dshapp.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/// 版本比较：tag 与 versionName 都按 semver 比；解析失败返回 null 交给调用方转成可读失败原因。
class SemverTest {
    @Test
    fun parsesVersionNameAndTagForms() {
        assertEquals(Semver(0, 6, 14), Semver.parse("v0.6.14"))
        assertEquals(Semver(0, 6, 14), Semver.parse("V0.6.14"))
        assertEquals(Semver(0, 6, 14), Semver.parse("  0.6.14  "))
        assertEquals(Semver(1, 2, 0), Semver.parse("1.2"))
        assertEquals(Semver(3, 0, 0), Semver.parse("3"))
        assertEquals(Semver(1, 2, 3, listOf("beta", "2")), Semver.parse("1.2.3-beta.2"))
        assertEquals("1.2.3", Semver.parse("1.2.3+build.5")!!.display())
        assertEquals("0.6.14", Semver.parse("v0.6.14")!!.display())
    }

    @Test
    fun rejectsMalformedVersions() {
        listOf(
            null, "", "   ", "v", "latest", "1.x.0", "1.2.3.4", "-1.0.0", "1..0",
            "1.2.3-", "1.2.3-beta..1", "1.2.3-beta!", "未知",
        ).forEach { raw ->
            assertNull("应拒绝: $raw", Semver.parse(raw))
        }
    }

    @Test
    fun newerCoreNumbersWin() {
        assertTrue(Semver.parse("0.6.14")!! > Semver.parse("0.6.13")!!)
        assertTrue(Semver.parse("0.7.0")!! > Semver.parse("0.6.99")!!)
        assertTrue(Semver.parse("1.0.0")!! > Semver.parse("0.9.9")!!)
        assertEquals(0, Semver.parse("v0.6.13")!!.compareTo(Semver.parse("0.6.13")!!))
        assertTrue(Semver.parse("0.6.13")!! < Semver.parse("0.6.14")!!)
    }

    @Test
    fun prereleaseIsLowerThanRelease() {
        assertTrue(Semver.parse("0.6.14-rc.1")!! < Semver.parse("0.6.14")!!)
        assertTrue(Semver.parse("1.0.0-alpha.2")!! < Semver.parse("1.0.0-alpha.10")!!)
        assertTrue(Semver.parse("1.0.0-alpha")!! < Semver.parse("1.0.0-alpha.1")!!)
        assertTrue(Semver.parse("1.0.0-alpha.1")!! < Semver.parse("1.0.0-beta")!!)
    }
}
