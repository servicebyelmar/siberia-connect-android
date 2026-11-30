package com.v2ray.ang.ui.sc

import android.content.Context
import com.v2ray.ang.core.CoreConfigManager
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/**
 * «Свои»: короткие ограниченные проверки штатных адресов сервиса. Узлы берутся из подписки этого ТВ (то есть из каталога,
 * доступного устройству и тарифу). Замер идёт через ядро (реальный запрос через узел), не TCP-пинг. Не более двух замеров
 * одновременно и не дольше [BUDGET_MS] в сумме.
 */
object ScSvoiProbe {
    private const val BUDGET_MS = 12_000L
    private val ctlUrls get() = listOf(ScActivity.PRIMARY_HOST, ScActivity.FALLBACK_HOST).filter { it.isNotBlank() }
        .map { "https://$it/app/api/v1/svoi/ctl" }

    suspend fun probe(ctx: Context): ScSvoiProbeResult {
        val sub = ScVpn.ourSub() ?: return ScSvoiProbeResult(null, emptyList())
        val list = MmkvManager.decodeServerList(sub.guid)
        val sel = MmkvManager.getSelectServer()
        runCatching { CoreNativeManager.initCoreEnv(ctx.applicationContext) }
        val url = SettingsManager.getDelayTestUrl()
        val res = HashMap<String, Long>()
        val gate = Semaphore(2)
        withTimeoutOrNull(BUDGET_MS) {
            coroutineScope {
                list.map { g ->
                    async(Dispatchers.IO) {
                        gate.withPermit {
                            val cfg = CoreConfigManager.getV2rayConfig4Speedtest(ctx, g)
                            val ms = if (cfg.status) CoreNativeManager.measureOutboundDelay(cfg.content, url) else -1L
                            synchronized(res) { res[g] = ms }
                        }
                    }
                }.awaitAll()
            }
        }
        var cur: ScSvoiEntry? = null
        val cands = ArrayList<ScSvoiEntry>()
        for (g in list) {
            val name = MmkvManager.decodeServerConfig(g)?.remarks.orEmpty().trim().take(80)
            if (name.isEmpty()) continue
            val ms = synchronized(res) { res[g] }
            val e = ScSvoiEntry(name, (ms ?: -1L) > 0L, maxOf(ms ?: 0L, 0L), if ((ms ?: -1L) > 0L) "" else if (ms == null) "timeout" else "other")
            if (g == sel) cur = e else cands.add(e)
        }
        return ScSvoiProbeResult(cur, cands)
    }

    /** Внешний адрес, который видит контрольный адрес сервиса. proxy == null — в обход туннеля (приложение не идёт через свой VPN). */
    fun egress(url: String, proxy: Proxy?): String? = try {
        val c = (if (proxy == null) URL(url).openConnection() else URL(url).openConnection(proxy)) as HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 6000; c.setRequestProperty("Cache-Control", "no-cache")
        try {
            if (c.responseCode == 200) JSONObject(c.inputStream.bufferedReader().readText()).optString("ip").takeIf { it.isNotBlank() } else null
        } finally { c.disconnect() }
    } catch (e: Exception) { null }

    fun directEgress(): String? = ctlUrls.firstNotNullOfOrNull { egress(it, null) }

    /** Через локальный SOCKS ядра: если один адрес сервиса пошёл напрямую по правилам маршрутизации, пробуем второй. */
    fun tunnelEgress(direct: String?): String? {
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", SettingsManager.getSocksPort()))
        var last: String? = null
        for (u in ctlUrls) {
            val ip = egress(u, proxy) ?: continue
            if (ip != direct) return ip
            last = ip
        }
        return last
    }
}
