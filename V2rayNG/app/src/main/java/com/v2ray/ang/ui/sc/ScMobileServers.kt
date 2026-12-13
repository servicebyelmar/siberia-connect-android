package com.v2ray.ang.ui.sc

/** A denial delivered as a profile is never a node, a successful refresh, or a retry signal. */
internal object ScMobileServers {
    data class Node(val host: String?, val remarks: String)
    data class Snapshot(val ids: List<String> = emptyList(), val denied: Boolean = false) {
        fun canAutoSelect(guid: String, auto: Boolean, generation: Int, current: Int): Boolean =
            auto && generation == current && guid in ids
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
