package com.v2ray.ang.handler

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Siberia Connect CAMO: the config handed to libcamo.so (same fields as camo_vpn/config.example.json).
 * MMKV-backed import is covered by the emulator check; here — the deterministic JSON the sidecar reads.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CamoManagerTest {

    @Test
    fun sidecarConfig_copiesNodeAndListensOnLoopbackOnly() {
        val node = JSONObject().put("server", "camo.example").put("port", 8444).put("key", "k")
            .put("mode", "camo").put("transport", "ws").put("listen", "0.0.0.0:1080")
        val out = JSONObject(CamoManager.sidecarConfig(node, 20881))
        assertEquals("camo.example", out.getString("server"))
        assertEquals(8444, out.getInt("port"))
        assertEquals("k", out.getString("key"))
        assertEquals("camo", out.getString("mode"))
        assertEquals("ws", out.getString("transport"))
        assertEquals("127.0.0.1:20881", out.getString("listen"))   // never what the server sent
    }

    @Test
    fun sidecarConfig_defaultsWhenServerOmitsOptionalFields() {
        val out = JSONObject(CamoManager.sidecarConfig(JSONObject().put("server", "h").put("key", "k").put("mode", ""), 20880))
        assertEquals(443, out.getInt("port"))
        assertEquals("auto", out.getString("mode"))
        assertEquals("https", out.getString("transport"))
    }
}
