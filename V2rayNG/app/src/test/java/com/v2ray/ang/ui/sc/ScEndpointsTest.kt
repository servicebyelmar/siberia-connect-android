package com.v2ray.ang.ui.sc

import com.v2ray.ang.BuildConfig
import com.v2ray.ang.handler.ScLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Тесты запускаются дважды: без параметра сборки и с отдельным TV-пакетом стенда. */
class ScEndpointsTest {
    private val isolated = BuildConfig.APPLICATION_ID.endsWith(".svoitest")
    private val local = "http://10.0.2.2:8099"

    @Test
    fun routesMatchPackage() {
        assertEquals(isolated, ScEndpoints.isTest)
        if (isolated) {
            assertTrue(BuildConfig.DEBUG)
            assertEquals("com.siberiaconnect.vpn.tv.svoitest", BuildConfig.APPLICATION_ID)
            assertEquals(local, BuildConfig.SVOI_TEST_BASE)
            assertEquals("$local/app/api/v1/", ScEndpoints.apiV1())
            assertEquals("$local/app/api/v1/svoi/tv/", ScEndpoints.svoiTv())
            assertEquals(listOf("$local/app/api/v1/svoi/ctl"), ScEndpoints.directCtl())
            assertEquals(listOf("http://${ScEndpoints.TEST_TUNNEL_HOST}/app/api/v1/svoi/ctl"), ScEndpoints.tunnelCtl())
            return
        }
        assertEquals("", BuildConfig.SVOI_TEST_BASE)
        assertFalse(ScEndpoints.isTest)
        assertEquals("https://sibirapp.duckdns.org/app/api/v1/", ScEndpoints.apiV1())
        assertEquals("https://sibirapp.duckdns.org/app/api/v1/svoi/tv/", ScEndpoints.svoiTv())
        assertTrue(ScEndpoints.directCtl().all { it.startsWith("https://") && it.endsWith("/app/api/v1/svoi/ctl") })
        assertEquals(ScEndpoints.directCtl(), ScEndpoints.tunnelCtl())
    }

    @Test
    fun lockAndFallbacksNeverCrossEnvironments() {
        val fixture = "$local/sub/test"
        assertEquals(isolated, ScEndpoints.isTestSubUrl(fixture))
        assertEquals(isolated, ScLock.isAllowedSubUrl(fixture))
        assertFalse(ScLock.isAllowedSubUrl("$local/sub/other"))
        assertFalse(ScLock.isAllowedSubUrl("$local/sub/test?redirect=https://example.com"))
        assertFalse(ScLock.isAllowedSubUrl("https://evil.example/sub/abc"))
        assertEquals(!isolated, ScLock.isAllowedSubUrl("https://sibirapp.duckdns.org/x"))
        if (isolated) {
            assertEquals(listOf(fixture), ScLock.subCandidates(fixture))
            for (host in ScLock.ALLOWED_HOSTS + ScLock.SUB_AUTHORITIES) {
                val url = "https://$host/sub/abc"
                assertFalse(ScLock.isAllowedSubUrl(url))
                assertTrue(ScLock.subCandidates(url).isEmpty())
            }
        }
    }
}
