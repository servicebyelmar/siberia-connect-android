package com.v2ray.ang.ui.sc

import com.v2ray.ang.handler.ScLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Релизные сборки (SVOI_TEST_BASE пуст) ходят только на боевые адреса, а замок не принимает тестовые подписки. */
class ScEndpointsTest {
    @Test
    fun releaseBuildUsesProductionEndpointsOnly() {
        assertFalse(ScEndpoints.isTest)
        assertEquals("https://sibirapp.duckdns.org/app/api/v1/", ScEndpoints.apiV1())
        assertEquals("https://sibirapp.duckdns.org/app/api/v1/svoi/tv/", ScEndpoints.svoiTv())
        assertTrue(ScEndpoints.directCtl().all { it.startsWith("https://") && it.endsWith("/app/api/v1/svoi/ctl") })
        assertEquals(ScEndpoints.directCtl(), ScEndpoints.tunnelCtl())
    }

    @Test
    fun lockRejectsTestAndForeignSubscriptionsInReleaseBuild() {
        assertFalse(ScEndpoints.isTestSubUrl("http://10.0.2.2:8099/sub/abc"))
        assertFalse(ScLock.isAllowedSubUrl("http://10.0.2.2:8099/sub/abc"))
        assertFalse(ScLock.isAllowedSubUrl("https://evil.example/sub/abc"))
        assertTrue(ScLock.isAllowedSubUrl("https://sibirapp.duckdns.org/x"))
    }
}
