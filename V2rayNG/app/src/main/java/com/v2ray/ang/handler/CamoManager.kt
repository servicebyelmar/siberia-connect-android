package com.v2ray.ang.handler

import android.content.Context
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Siberia Connect CAMO: data owner for CAMO servers (camouflaged tunnel, server side in camo_vpn).
 *
 * The key is issued by the backend only when the user asks (POST /app/api/v1/camo, button in the app) and only with an
 * active subscription. Each CAMO node becomes an ordinary SOCKS profile 127.0.0.1:<port> in its own group (no
 * subscription URL, so SubscriptionUpdater skips it); Xray sends traffic there, and the CAMO client
 * (libcamo.so, started by core/CamoSidecar) carries it to the node. The CAMO settings of a profile, including the
 * secret, live in MMKV next to the other profile data and in a private file the sidecar reads.
 *
 * New ownership because none of the existing owners keeps per-profile sidecar settings: MmkvManager stores only
 * profiles/settings, ScLock only decides what may run.
 */
object CamoManager {
    const val GROUP_NAME = "Siberia Connect CAMO"
    private const val K_GROUP = "sc_camo_group"
    private const val K_NODE = "sc_camo_node_"      // + node id   -> profile GUID
    private const val K_PORT = "sc_camo_port_"      // + node id   -> local SOCKS port (stable per node)
    private const val K_CFG = "sc_camo_cfg_"        // + profile GUID -> CAMO client config JSON
    private const val PORT_BASE = 20880             // loopback only; one port per CAMO node

    /** True if [guid] is a CAMO profile created by [import]. */
    fun isCamo(guid: String?): Boolean =
        !guid.isNullOrEmpty() && !MmkvManager.decodeSettingsString(K_CFG + guid).isNullOrEmpty()

    /** GUID of the CAMO group, or null before the first import. */
    fun groupId(): String? =
        MmkvManager.decodeSettingsString(K_GROUP)?.takeIf { it.isNotEmpty() && MmkvManager.decodeSubscription(it) != null }

    /** CAMO profiles in display order. */
    fun servers(): List<String> = groupId()?.let { MmkvManager.decodeServerList(it) }.orEmpty()

    fun configFile(context: Context, guid: String): File = File(File(context.filesDir, "camo"), "$guid.json")

    /**
     * Applies the backend answer `configs` ([{node, title, config:{server, port, key, mode, transport}}]).
     * Profiles keep their GUID per node across re-imports (selection survives); nodes no longer offered are removed.
     * Runs on a background thread (MMKV + file I/O). Returns the number of CAMO profiles.
     */
    @Synchronized
    fun import(context: Context, configs: JSONArray): Int {
        val group = groupId() ?: newGroup()
        val dir = File(context.filesDir, "camo").apply { mkdirs() }
        val keep = mutableSetOf<String>()
        for (i in 0 until configs.length()) {
            val c = configs.optJSONObject(i) ?: continue
            val node = c.optString("node").filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            val cfg = c.optJSONObject("config") ?: continue
            if (node.isEmpty() || cfg.optString("server").isEmpty() || cfg.optString("key").isEmpty()) continue
            val port = MmkvManager.decodeSettingsString(K_PORT + node)?.toIntOrNull() ?: nextPort().also {
                MmkvManager.encodeSettings(K_PORT + node, it.toString())
            }
            val old = MmkvManager.decodeSettingsString(K_NODE + node)?.takeIf { MmkvManager.decodeServerConfig(it) != null }
            val profile = (old?.let { MmkvManager.decodeServerConfig(it) } ?: ProfileItem.create(EConfigType.SOCKS)).apply {
                subscriptionId = group
                remarks = "🛡 CAMO · " + c.optString("title", node)
                server = "127.0.0.1"
                serverPort = port.toString()
            }
            val guid = MmkvManager.encodeServerConfig(old.orEmpty(), profile)
            val sidecar = sidecarConfig(cfg, port)
            File(dir, "$guid.json").apply {
                writeText(sidecar)
                setReadable(false, false); setReadable(true, true); setWritable(false, false); setWritable(true, true)
            }
            MmkvManager.encodeSettings(K_CFG + guid, sidecar)
            MmkvManager.encodeSettings(K_NODE + node, guid)
            keep.add(guid)
        }
        for (guid in MmkvManager.decodeServerList(group).filter { it !in keep }) {
            MmkvManager.removeServer(guid)
            MmkvManager.encodeSettings(K_CFG + guid, null as String?)
            File(dir, "$guid.json").delete()
        }
        LogUtil.i(AppConfig.TAG, "CAMO: ${keep.size} servers imported")
        return keep.size
    }

    /** Client config for libcamo.so (same fields as camo_vpn/config.example.json); listens on loopback only. */
    internal fun sidecarConfig(cfg: JSONObject, localPort: Int): String = JSONObject()
        .put("server", cfg.optString("server"))
        .put("port", cfg.optInt("port", 443))
        .put("key", cfg.optString("key"))
        .put("mode", cfg.optString("mode", "auto").ifEmpty { "auto" })
        .put("transport", cfg.optString("transport", "https").ifEmpty { "https" })
        .put("listen", "127.0.0.1:$localPort")
        .toString()

    private fun nextPort(): Int {
        val used = MmkvManager.decodeSettingsString(K_PORT + "_last")?.toIntOrNull() ?: (PORT_BASE - 1)
        return (used + 1).also { MmkvManager.encodeSettings(K_PORT + "_last", it.toString()) }
    }

    private fun newGroup(): String {
        val guid = Utils.getUuid()
        MmkvManager.encodeSubscription(guid, SubscriptionItem(remarks = GROUP_NAME))
        MmkvManager.encodeSettings(K_GROUP, guid)
        return guid
    }
}
