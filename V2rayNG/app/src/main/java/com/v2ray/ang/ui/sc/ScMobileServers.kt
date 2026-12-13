package com.v2ray.ang.ui.sc

/** A denial delivered as a profile is never a node, a successful refresh, or a retry signal. */
internal object ScMobileServers {
    data class Node(val host: String?, val remarks: String)
    data class Snapshot(val ids: List<String> = emptyList(), val denied: Boolean = false) {
        fun canAutoSelect(guid: String, auto: Boolean, generation: Int, current: Int): Boolean =
            auto && generation == current && guid in ids
    }

    /** A timeout or an error is not proof that a previous account refusal has been lifted. */
    fun accessAfter(previous: String, reported: String?): String = when (reported) {
        "active", "expired", "blocked", "device_limit", "no_account", "relogin", "device_locked", "rebind_available" -> reported
        else -> previous
    }

    fun read(ids: List<String>, config: (String) -> Node?): Snapshot {
        val usable = mutableListOf<String>()
        var refused = false
        for (guid in ids.distinct()) {
            val node = config(guid) ?: continue
            if (node.host?.trim() == "127.0.0.1" ||
                node.remarks.trim().startsWith("🔒 Ключ не принят", ignoreCase = true)
            ) {
                refused = true
            } else {
                usable.add(guid)
            }
        }
        return Snapshot(usable, denied = refused && usable.isEmpty())
    }
}
