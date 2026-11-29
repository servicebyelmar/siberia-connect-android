package com.v2ray.ang.handler

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.telephony.TelephonyManager
import java.net.InetAddress
import java.security.MessageDigest

/**
 * 1.5.0: «Автовыбор» помнит, через какой сервер в этой сети уже прошёл трафик.
 *
 * Сеть различаем без новых разрешений: тип подключения плюс шлюз и подсеть (Wi-Fi/Ethernet) или оператор SIM (мобильная сеть).
 * Название Wi-Fi не используем — для него нужно разрешение на геолокацию. Если сеть определить нельзя — null, и действует
 * прежний алгоритм; общей записи «для неизвестных сетей» нет.
 *
 * В истории хранится GUID сервера (а не позиция в списке). Запись делается только после подтверждения трафика через туннель.
 */
object ScNodeMemory {
    private const val PREFIX = "sc_node_for_"
    private const val MAX_NETWORKS = 20
    private const val INDEX = "sc_node_nets"

    /** Ключ сети по данным системы; null — определить нельзя. Чистая функция: проверяется тестами. */
    fun keyOf(kind: String, gateway: String?, prefix: String?, operator: String?): String? {
        val raw = when (kind) {
            "wifi", "eth" -> if (gateway.isNullOrBlank() || prefix.isNullOrBlank()) return null else "$kind|$gateway|$prefix"
            "cell" -> if (operator.isNullOrBlank()) return null else "cell|$operator"
            else -> return null
        }
        return kind + "-" + MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
            .take(6).joinToString("") { "%02x".format(it) }
    }

    /** Текущая физическая сеть (VPN-интерфейс пропускаем). */
    fun currentKey(ctx: Context): String? = runCatching {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.allNetworks.firstOrNull { n ->
            val c = cm.getNetworkCapabilities(n) ?: return@firstOrNull false
            c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } ?: return null
        val caps = cm.getNetworkCapabilities(net) ?: return null
        val lp = cm.getLinkProperties(net)
        val kind = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "eth"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
            else -> return null
        }
        if (kind == "cell") {
            val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            return keyOf(kind, null, null, tm?.networkOperator?.takeIf { it.length >= 5 } ?: tm?.simOperator?.takeIf { it.length >= 5 })
        }
        val gw = lp?.routes?.firstOrNull { it.isDefaultRoute && it.gateway != null }?.gateway?.hostAddress
        val addr = lp?.linkAddresses?.firstOrNull { it.address.address.size == 4 } ?: lp?.linkAddresses?.firstOrNull()
        val prefix = addr?.let { subnet(it.address, it.prefixLength) }
        keyOf(kind, gw, prefix, null)
    }.getOrNull()

    private fun subnet(a: InetAddress, len: Int): String {
        val b = a.address.copyOf()
        var bits = len
        for (i in b.indices) {
            val keep = bits.coerceIn(0, 8)
            b[i] = (b[i].toInt() and (0xFF shl (8 - keep)) and 0xFF).toByte()
            bits -= 8
        }
        return InetAddress.getByAddress(b).hostAddress + "/" + len
    }

    /** Запись сети: GUID сервера и его название. GUID меняется при каждом обновлении подписки, название остаётся. */
    data class Saved(val guid: String, val remarks: String)

    private const val SEP = ""

    fun recall(key: String?): Saved? {
        if (key == null) return null
        val v = MmkvManager.decodeSettingsString(PREFIX + key)?.takeIf { it.isNotBlank() } ?: return null
        val i = v.indexOf(SEP)
        return if (i < 0) Saved(v, "") else Saved(v.substring(0, i), v.substring(i + 1))
    }

    /** Сервер из текущего списка по записи: сначала по GUID, затем по названию (только единственное совпадение). null — такого сервера уже нет. Чистая функция. */
    fun resolve(saved: Saved?, guids: List<String>, remarksOf: (String) -> String?): String? {
        if (saved == null) return null
        if (saved.guid in guids) return saved.guid
        if (saved.remarks.isEmpty()) return null
        // GUID сменился: по названию — только при единственном совпадении; одноимённых несколько — обычный автовыбор
        val same = guids.filter { remarksOf(it) == saved.remarks }
        return if (same.size == 1) same[0] else null
    }

    /** Запоминаем рабочий сервер для сети; список сетей ограничен — старые записи вытесняются. */
    fun remember(key: String?, guid: String, remarks: String?) {
        if (key == null || guid.isBlank()) return
        MmkvManager.encodeSettings(PREFIX + key, guid + SEP + (remarks ?: ""))
        val order = (MmkvManager.decodeSettingsString(INDEX).orEmpty().split(',').filter { it.isNotBlank() && it != key } + key)
        val drop = order.dropLast(MAX_NETWORKS)
        drop.forEach { MmkvManager.encodeSettings(PREFIX + it, null as String?) }
        MmkvManager.encodeSettings(INDEX, order.takeLast(MAX_NETWORKS).joinToString(","))
    }

    /** Сервер больше не работает или пропал из подписки — запись для этой сети удаляем. */
    fun forget(key: String?) {
        if (key == null) return
        MmkvManager.encodeSettings(PREFIX + key, null as String?)
    }
}
