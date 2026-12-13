package com.v2ray.ang.ui.sc

import android.content.SharedPreferences
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * 1.6.0 «Свои»: помощь близкому на Android TV. Протокол: запрос → предложение помощника → согласие на экране ТВ →
 * ОДНА попытка применения → проверка трафика через туннель → итог обоим. Всё общение с сервером — /app/api/v1/svoi/tv/…
 * (сессия этого ТВ). Приложение не идёт через свой VPN (addDisallowedApplication), поэтому «API доступен» ничего не говорит о
 * туннеле: туннель проверяется отдельным запросом через локальный SOCKS ядра (см. [ScSvoiDevice.tunnelEgress]).
 * Ключи, домены, трафик и адреса на сервер не отправляются — только имена узлов и результат (ok / время ответа / причина).
 */
object ScSvoiNet {
    enum class Diag { NO_NETWORK, API_DOWN, VPN_OFF, TUNNEL_OK, TUNNEL_BROKEN }

    /** При потере связи не забываем место, но явное отключение или снятие места имеет приоритет над кэшем. */
    fun organizer(status: JSONObject?, cached: String): String {
        if (status == null) return cached
        val seat = status.optJSONObject("svoi") ?: return ""
        if (seat.has("commands") && !seat.optBoolean("commands")) return ""
        return (seat.opt("org_name") as? String)?.trim().orEmpty()
    }

    /** Туннель подтверждён, только если внешний адрес через SOCKS ядра получен и отличается от адреса в обход туннеля. */
    fun verifyTunnel(directEgress: String?, tunnelEgress: String?): Boolean =
        !directEgress.isNullOrBlank() && !tunnelEgress.isNullOrBlank() && directEgress != tunnelEgress

    fun diagnose(wifiUp: Boolean, apiOk: Boolean, vpnRunning: Boolean, tunnelVerified: Boolean): Diag = when {
        !wifiUp -> Diag.NO_NETWORK
        !apiOk -> Diag.API_DOWN
        !vpnRunning -> Diag.VPN_OFF
        tunnelVerified -> Diag.TUNNEL_OK
        else -> Diag.TUNNEL_BROKEN
    }

    /** Итог по правилам ТЗ; «прежнее работает» — только если возврат выполнен и проверен отдельно. */
    fun decide(newTunnelOk: Boolean, rolledBack: Boolean, prevTunnelOk: Boolean): String = when {
        newTunnelOk -> "restored"
        rolledBack && prevTunnelOk -> "kept_prev"
        else -> "unknown"
    }

    fun outcomeText(o: String?): String = when (o) {
        "restored" -> "Соединение восстановлено"
        "kept_prev" -> "Не удалось переключить, прежнее соединение работает"
        "closed" -> "Запрос закрыт. Итог не подтверждён."
        else -> "Связь подтвердить не удалось"
    }

    fun vpnStateOf(d: Diag): String = when (d) {
        Diag.TUNNEL_OK -> "connected"
        Diag.TUNNEL_BROKEN -> "no_traffic"
        else -> "disconnected"
    }

    fun netStateOf(d: Diag, curNodeOk: Boolean?): String = when {
        d == Diag.TUNNEL_BROKEN -> "tunnel_broken"
        d == Diag.TUNNEL_OK -> "ok"
        curNodeOk == false -> "node_refused"
        else -> "unknown"
    }
}

data class ScSvoiEntry(val name: String, val ok: Boolean, val ms: Long, val why: String = "") {
    fun json(): JSONObject = JSONObject().put("name", name).put("ok", ok).put("ms", ms).put("why", why)
}

data class ScSvoiProbeResult(val cur: ScSvoiEntry?, val cands: List<ScSvoiEntry>) {
    fun json(): JSONObject = JSONObject().put("cur", cur?.json() ?: JSONObject.NULL)
        .put("cands", JSONArray().also { a -> cands.forEach { a.put(it.json()) } })
}

/** Всё, что зависит от устройства (ядро, сеть, выбор сервера). В тестах подменяется. */
interface ScSvoiDevice {
    fun wifiUp(): Boolean
    fun running(): Boolean
    suspend fun probe(): ScSvoiProbeResult
    /** (guid выбранного сервера, включён ли «Авто») */
    fun selection(): Pair<String?, Boolean>
    fun selectByName(name: String): Boolean
    fun restoreSelection(guid: String?, auto: Boolean)
    /** Название выбранного сервера сейчас. */
    fun selectedName(): String?
    /** Перезапустить/запустить VPN и дождаться запуска. false — не поднялся. */
    suspend fun restartVpn(): Boolean
    /** Внешний адрес в обход туннеля (заодно проверка достижимости API). null — API недоступен. */
    suspend fun directEgress(): String?
    /** Внешний адрес через локальный SOCKS ядра. null — запрос через туннель не прошёл. */
    suspend fun tunnelEgress(): String?
}

interface ScSvoiStore {
    fun get(k: String): String
    fun put(k: String, v: String)
    fun putAll(values: Map<String, String>) { values.forEach { (k, v) -> put(k, v) } }
    fun remove(vararg k: String)
}

class ScSvoiPrefsStore(private val p: SharedPreferences) : ScSvoiStore {
    override fun get(k: String) = p.getString(k, "").orEmpty()
    override fun put(k: String, v: String) { p.edit().putString(k, v).apply() }
    override fun putAll(values: Map<String, String>) {
        val editor = p.edit()
        values.forEach { (k, v) -> editor.putString(k, v) }
        editor.apply()
    }
    override fun remove(vararg k: String) { p.edit().also { e -> k.forEach { e.remove(it) } }.apply() }
}

open class ScSvoiApi(private val token: () -> String, private val base: String = ScEndpoints.svoiTv()) {
    data class Resp(val http: Int, val json: JSONObject?) {
        val ok get() = http == 200 && json?.optBoolean("ok") == true
    }

    open fun call(op: String, body: JSONObject = JSONObject()): Resp = try {
        val c = URL(base + op).openConnection() as HttpURLConnection
        if (ScEndpoints.isTest) c.instanceFollowRedirects = false
        c.requestMethod = "POST"; c.connectTimeout = 6000; c.readTimeout = 8000; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("X-App-Token", token())
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        val text = (if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        c.disconnect()
        Resp(code, runCatching { JSONObject(text) }.getOrNull())
    } catch (e: Exception) {
        Resp(0, null)
    }
}

class ScSvoiFlow(
    private val api: ScSvoiApi,
    private val dev: ScSvoiDevice,
    private val store: ScSvoiStore,
    private val pauseMs: (Long) -> Long = { it },
) {
    companion object {
        // Старый и новый экземпляры Activity разделяют одни настройки. Не держим замок во время HTTP.
        private val requestLock = Any()
        const val K_REQ = "req"; const val K_CRID = "crid"; const val K_PHASE = "phase"; const val K_CONSENT = "consent"
        const val K_NODE = "node"; const val K_PREV = "prev_guid"; const val K_PREV_AUTO = "prev_auto"; const val K_PENDING = "pending_report"
    }

    sealed class Create {
        data class Sent(val id: String) : Create()
        object NoNetwork : Create()
        object ApiDown : Create()
        data class Refused(val message: String) : Create()
    }

    data class St(
        val http: Int, val status: String, val node: String, val helper: String, val propId: String, val consentId: String,
        val recheck: Boolean, val outcome: String?, val expiresIn: Int, val active: Boolean, val enabled: Boolean, val present: Boolean,
    )

    fun activeRequestId(): String = store.get(K_REQ)

    fun reportPending() = store.get(K_PENDING).isNotBlank()

    fun needsRecovery() = activeRequestId().isNotBlank() && (reportPending() || store.get(K_PHASE) == "applying")

    private fun isCurrent(id: String) = id.isNotBlank() && id == activeRequestId()

    fun finishIfCurrent(id: String): Boolean = synchronized(requestLock) {
        if (!isCurrent(id)) return false
        reset()
        true
    }

    fun reset() = synchronized(requestLock) {
        store.remove(K_REQ, K_CRID, K_PHASE, K_CONSENT, K_NODE, K_PREV, K_PREV_AUTO, K_PENDING)
    }

    suspend fun create(): Create {
        if (!dev.wifiUp()) return Create.NoNetwork
        val direct = dev.directEgress() ?: return Create.ApiDown
        val running = dev.running()
        val tunnel = if (running) ScSvoiNet.verifyTunnel(direct, dev.tunnelEgress()) else false
        val diag = ScSvoiNet.diagnose(true, true, running, tunnel)
        val probe = dev.probe()
        currentCoroutineContext().ensureActive()
        val crid = synchronized(requestLock) {
            store.get(K_CRID).ifEmpty {
                UUID.randomUUID().toString().replace("-", "").take(32).also { store.put(K_CRID, it) }
            }
        }
        val r = api.call("help", JSONObject().put("client_req_id", crid).put("vpn_state", ScSvoiNet.vpnStateOf(diag))
            .put("net_state", ScSvoiNet.netStateOf(diag, probe.cur?.ok)).put("probe", probe.json()))
        if (r.http == 0 || r.http == 429 || r.http >= 500) return Create.ApiDown
        val id = (r.json?.opt("id") as? String).orEmpty()
        if (r.ok && id.isNotBlank()) synchronized(requestLock) {
            if (store.get(K_CRID) != crid || (activeRequestId().isNotBlank() && !isCurrent(id))) return Create.ApiDown
            store.put(K_REQ, id)
            return Create.Sent(id)
        }
        return Create.Refused(r.json?.optString("error").orEmpty().ifEmpty { "Не удалось отправить запрос" })
    }

    /** Состояние запроса. null — нет связи с сервером (показываем последнее известное). */
    fun state(reqId: String = store.get(K_REQ)): St? {
        val r = api.call("state", JSONObject().put("id", reqId))
        val j = r.json ?: return null
        val terminalError = r.http in setOf(401, 403, 404) && j.opt("ok") == false
        if (!r.ok && !terminalError) return null
        val q = j.optJSONObject("request")
        // Оба сервера явно сигнализируют об отсутствии запроса: request:null либо HTTP 404.
        // Неполный JSON, чужой id, ограничение частоты и 5xx не означают, что запрос закрыт.
        if (reqId.isNotBlank() && !terminalError && q == null && !(j.has("request") && j.isNull("request"))) return null
        if (q != null) {
            if (reqId.isNotBlank() && q.has("id") && q.optString("id") != reqId) return null
            if (q.optString("status") !in setOf("open", "proposed", "accepted", "applying", "done",
                    "declined", "cancelled", "expired", "revoked")) return null
        }
        // Явное отключение команд важнее ещё не закрытого предложения. Неполный ответ не равен отзыву.
        if (q?.optString("status") in setOf("open", "proposed", "accepted", "applying") &&
            (j.opt("active") !is Boolean || j.opt("enabled") !is Boolean)) return null
        return St(r.http, q?.optString("status").orEmpty(), q?.optString("node").orEmpty(), q?.optString("helper").orEmpty(),
            q?.optString("prop_id").orEmpty(), q?.optString("consent_id").orEmpty(), q?.optBoolean("recheck") == true,
            q?.optString("outcome")?.takeIf { it.isNotEmpty() && it != "null" }, q?.optInt("expires_in") ?: 0,
            j.optBoolean("active"), j.optBoolean("enabled"), q != null)
    }

    /** Помощник просит повторить проверку — отправляем свежие измерения. */
    suspend fun reprobe(reqId: String) {
        api.call("probe", JSONObject().put("id", reqId).put("probe", dev.probe().json()))
    }

    fun cancel(reqId: String): Boolean {
        if (!isCurrent(reqId)) return false
        return api.call("cancel", JSONObject().put("id", reqId)).ok && finishIfCurrent(reqId)
    }

    /** Только явное согласие с подтверждённым id разрешает применение. В остальных случаях надо перечитать state. */
    fun consent(reqId: String, propId: String, accept: Boolean): String {
        if (!isCurrent(reqId) || propId.isBlank()) return ""
        val r = api.call("consent", JSONObject().put("id", reqId).put("prop_id", propId).put("decision", if (accept) "accept" else "decline"))
        if (!accept || !r.ok || !isCurrent(reqId)) return ""
        return (r.json?.opt("consent_id") as? String)?.takeIf { it.isNotBlank() }.orEmpty()
    }

    private suspend fun verify(): Boolean {
        val direct = dev.directEgress()
        val tunnel = dev.tunnelEgress()
        return ScSvoiNet.verifyTunnel(direct, tunnel)
    }

    private suspend fun report(reqId: String, consentId: String, outcome: String): String {
        // Сначала сохраняем итог: закрытие экрана или процесса во время HTTP не должно повторять переключение.
        synchronized(requestLock) {
            if (!isCurrent(reqId) || store.get(K_CONSENT) != consentId) return "stale"
            store.put(K_PENDING, "$reqId|$consentId|$outcome")
        }
        repeat(4) { i ->
            currentCoroutineContext().ensureActive()
            if (!isCurrent(reqId)) return "stale"
            val r = api.call("report", JSONObject().put("id", reqId).put("consent_id", consentId).put("outcome", outcome))
            val result = r.json?.optString("outcome")
            // Если доступ отозван во время переключения, сервер закрывает запрос без итога.
            // Именно явные final:true и outcome:null, а не неполный ответ, завершают повтор отчёта.
            if (r.ok && r.json?.opt("final") == true && r.json.has("outcome") && r.json.isNull("outcome")) {
                return if (finishIfCurrent(reqId)) "closed" else "stale"
            }
            if (r.ok && r.json?.optBoolean("final", true) == true && result != null &&
                result in setOf("restored", "kept_prev", "unknown")) {
                return if (finishIfCurrent(reqId)) result else "stale"
            }
            if (r.http in 400..499 && r.http != 429 && r.http != 408) {
                return if (finishIfCurrent(reqId)) "unknown" else "stale"
            }
            if (i < 3) delay(pauseMs(2000L * (i + 1)))
        }
        return if (isCurrent(reqId)) outcome else "stale"
    }

    /**
     * Одна попытка применения. begin → смена узла → проверка трафика через туннель → при неудаче возврат и отдельная проверка.
     * Возвращает итог, "closed" (запрос закрыт без итога) или "stale" — сверить состояние без повтора команды.
     */
    suspend fun apply(reqId: String, consentId: String): String {
        if (!isCurrent(reqId) || consentId.isBlank()) return "stale"
        val b = api.call("apply", JSONObject().put("id", reqId).put("consent_id", consentId))
        currentCoroutineContext().ensureActive()
        val node = (b.json?.opt("node") as? String).orEmpty()
        if (!b.ok || node.isBlank()) return "stale"  // ответ мог потеряться; опрашиваем state, не повторяем apply
        val (prevGuid, prevAuto) = dev.selection()
        synchronized(requestLock) {
            if (!isCurrent(reqId)) return "stale"
            // Фаза и выбор для возврата должны пережить пересоздание экрана одним снимком.
            store.putAll(mapOf(K_CONSENT to consentId, K_NODE to node, K_PREV to prevGuid.orEmpty(),
                K_PREV_AUTO to (if (prevAuto) "1" else "0"), K_PHASE to "applying"))
        }
        var newOk = false
        if (dev.selectByName(node) && dev.restartVpn()) newOk = verify()
        if (newOk) return report(reqId, consentId, ScSvoiNet.decide(true, false, false))
        if (!isCurrent(reqId)) return "stale"
        dev.restoreSelection(prevGuid, prevAuto)
        val back = dev.restartVpn()
        val prevOk = back && verify()
        return report(reqId, consentId, ScSvoiNet.decide(false, back, prevOk))
    }

    /**
     * После перезапуска приложения. Команда НЕ запускается повторно: только проверка текущего состояния и отчёт.
     * Возвращает итог или null, если ничего не восстанавливалось.
     */
    suspend fun recover(): String? {
        val pending = store.get(K_PENDING)
        if (pending.isNotEmpty()) {
            val p = pending.split("|")
            if (p.size == 3 && isCurrent(p[0])) return report(p[0], p[1], p[2]).takeUnless { it == "stale" }
            return null
        }
        if (store.get(K_PHASE) != "applying") return null
        val reqId = store.get(K_REQ); val consent = store.get(K_CONSENT); val node = store.get(K_NODE)
        val prev = store.get(K_PREV); val prevAuto = store.get(K_PREV_AUTO) == "1"
        if (reqId.isBlank() || consent.isBlank()) return null
        val st = state(reqId) ?: return null
        currentCoroutineContext().ensureActive()
        if (!isCurrent(reqId)) return null
        if (st.status != "applying") {
            if (st.status in setOf("open", "proposed", "accepted")) return null
            return if (finishIfCurrent(reqId)) st.outcome else null
        }
        if (!st.enabled || !st.active) return if (finishIfCurrent(reqId)) "closed" else null
        if (st.consentId.isNotBlank() && consent != st.consentId) return null
        val newOk = node.isNotEmpty() && dev.selectedName() == node && dev.running() && verify()
        if (newOk) return report(reqId, consent, "restored")
        if (!isCurrent(reqId)) return null
        dev.restoreSelection(prev.ifEmpty { null }, prevAuto)
        val back = dev.restartVpn()
        return report(reqId, consent, ScSvoiNet.decide(false, back, back && verify()))
    }
}
