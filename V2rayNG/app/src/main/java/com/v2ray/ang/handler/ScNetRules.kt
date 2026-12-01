package com.v2ray.ang.handler

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import android.telephony.TelephonyManager
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.ui.sc.ScActivity
import com.v2ray.ang.ui.sc.ScNetRulesPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * netrules_v1 (клиентская часть): «живые» правила обхода и карта сети по операторам.
 *
 *  - правила (GET /app/api/v1/netrules): списки доменов и приложений, обновляемые на сервере без выпуска новой версии;
 *  - замеры (POST /app/api/v1/netprobe): чем закончилась проверка узлов у этого оператора — только счётчики, без личных данных;
 *  - совет (GET /app/api/v1/netadvice): какие узлы у этого оператора сегодня работают лучше всего.
 *
 * ВСЁ за флагом сборки BuildConfig.NETRULES (в обычной сборке выключено — приложение ведёт себя как раньше, ни одного запроса)
 * и удалённым рубильником с сервера (flags). Любая ошибка сети/разбора молча игнорируется: зашитые списки и прежние алгоритмы остаются.
 * Ничего здесь не блокирует подключение: запросы идут в фоне, с короткими таймаутами; совет берётся из кэша или параллельно с замером узлов.
 */
object ScNetRules {
    private const val TAG = "ScNetRules"
    private const val PREFS = "sc_netrules"
    private const val K_JSON = "rules_json"
    private const val K_ETAG = "rules_etag"
    private const val K_PROBE_AT = "probe_at"

    // SECURITY: подмена допустима только в отладочной/эмуляторной сборке; в релизе всегда значение флага сборки
    private val hooksOn: Boolean get() = BuildConfig.DEBUG || BuildConfig.E2E_HOOKS
    private val local: Boolean get() = (if (hooksOn) testLocal else null) ?: BuildConfig.NETRULES

    // только для тестов: подмена флага сборки и адресов сервера
    @Volatile internal var testLocal: Boolean? = null
    @Volatile internal var testBases: List<String>? = null

    private fun bases(): List<String> = (if (hooksOn) testBases else null) ?: listOf(ScActivity.PRIMARY_HOST, ScActivity.FALLBACK_HOST).map { "https://$it/app/api/v1/" }

    internal fun resetForTest() { memJson = null; memRules = null; memFlags = null; advice = null; builtinSizes = 0 to 0 }

    @Volatile private var memJson: String? = null
    @Volatile private var memRules: ScNetRulesPolicy.Rules? = null
    @Volatile private var memFlags: ScNetRulesPolicy.Flags? = null
    @Volatile private var advice: Triple<String, Long, ScNetRulesPolicy.Advice?>? = null     // (сеть, когда получен, совет)

    /** Диагностика в logcat (уровень info): без токенов, адресов и данных пользователя. */
    private fun note(msg: String) { runCatching { Log.i(TAG, msg) } }

    private fun sp(ctx: Context): SharedPreferences = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ───────────── флаги и правила ─────────────

    private fun flags(ctx: Context): ScNetRulesPolicy.Flags? {
        if (!local) return null
        loadCache(ctx)
        return memFlags
    }

    fun rulesOn(ctx: Context): Boolean = local && ScNetRulesPolicy.on(true, flags(ctx)?.rules)
    fun probeOn(ctx: Context): Boolean = local && ScNetRulesPolicy.on(true, flags(ctx)?.probe)
    fun adviceOn(ctx: Context): Boolean = local && ScNetRulesPolicy.on(true, flags(ctx)?.advice)

    /** Разбирает ответ сервера; null — ответ не годится (тогда остаются прежние правила). */
    private fun parse(text: String, builtinDirect: Int, builtinNeedVpn: Int): Pair<ScNetRulesPolicy.Rules, ScNetRulesPolicy.Flags>? = try {
        val j = JSONObject(text)
        if (!j.optBoolean("ok")) null else {
            fun list(k: String): List<String> = j.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            val f = j.optJSONObject("flags")
            val flags = ScNetRulesPolicy.Flags(
                rules = f?.optBoolean("rules", true) ?: true,
                probe = f?.optBoolean("probe", true) ?: true,
                advice = f?.optBoolean("advice", true) ?: true,
            )
            val rules = ScNetRulesPolicy.Rules(
                ScNetRulesPolicy.cleanDomains(list("domains")),
                ScNetRulesPolicy.cleanPackages(list("direct_apps")),
                ScNetRulesPolicy.cleanPackages(list("need_vpn")),
            )
            if (ScNetRulesPolicy.accept(rules, builtinDirect, builtinNeedVpn)) rules to flags else null
        }
    } catch (e: Exception) {
        null
    }

    @Volatile private var builtinSizes: Pair<Int, Int> = 0 to 0

    @Synchronized
    private fun loadCache(ctx: Context) {
        if (memJson != null) return
        val txt = sp(ctx).getString(K_JSON, "").orEmpty()
        memJson = txt
        if (txt.isEmpty()) return
        // кэш прошёл проверку при сохранении; размеры зашитых списков известны только вызывающему — поэтому здесь без повторной проверки размера
        runCatching {
            val p = parse(txt, 0, 0)
            memRules = p?.first
            memFlags = p?.second
        }
    }

    /** Приложение сообщает размеры зашитых списков — для проверки «свежие правила не короче зашитых». */
    fun setBuiltin(direct: Int, needVpn: Int) { builtinSizes = direct to needVpn }

    /**
     * Загрузка свежих правил (вызывать из фонового потока). true — правила изменились и их надо применить.
     * Сервер не ответил / ответ не годится — false, прежний кэш и зашитые списки остаются.
     */
    fun refresh(ctx: Context): Boolean {
        if (!local) return false
        loadCache(ctx)
        val etag = sp(ctx).getString(K_ETAG, null)
        for (base in bases()) {
            val r = request(base, "netrules", "GET", null, null, etag) ?: continue
            if (r.first == 304) { note("rules: not modified"); return false }
            if (r.first !in 200..299) continue
            val (d, n) = builtinSizes
            val parsed = parse(r.second, d, n)
            if (parsed == null) { note("rules: answer rejected, builtin lists stay"); return false }      // ответ странный — игнорируем целиком
            val changed = memRules != parsed.first || memFlags != parsed.second
            sp(ctx).edit().putString(K_JSON, r.second).putString(K_ETAG, r.third).apply()
            memJson = r.second
            memRules = parsed.first
            memFlags = parsed.second
            note("rules: accepted direct=${parsed.first.directApps.size} needVpn=${parsed.first.needVpn.size} domains=${parsed.first.domains.size} changed=$changed")
            return changed
        }
        note("rules: server unreachable, builtin lists stay")
        return false
    }

    /** Список приложений «идут напрямую»: серверный (если включено и принят) или зашитый. */
    fun directApps(ctx: Context, builtin: Set<String>): Set<String> {
        if (!rulesOn(ctx)) return builtin
        return ScNetRulesPolicy.effective(builtin, memRules?.directApps)
    }

    /** Список приложений, которым нужен VPN. */
    fun needVpn(ctx: Context, builtin: Set<String>): Set<String> {
        if (!rulesOn(ctx)) return builtin
        return ScNetRulesPolicy.effective(builtin, memRules?.needVpn)
    }

    /** Домены, которые сервер просит пускать напрямую (пусто, если функция выключена). */
    fun domains(ctx: Context): List<String> = if (rulesOn(ctx)) memRules?.domains.orEmpty() else emptyList()

    /** Умные правила движка с добавленными серверными доменами; без них (или при выключенной функции) — ровно исходные. */
    fun smartRules(ctx: Context, base: String): String = ScNetRulesPolicy.withDomainRule(base, domains(ctx))

    fun domainsMark(ctx: Context): String = ScNetRulesPolicy.domainsMark(domains(ctx))

    // ───────────── замеры и совет ─────────────

    /** (код сети оператора, мобильная ли сеть). Код — только для мобильной сети; для Wi-Fi оператора определяет сервер по IP. */
    private fun netInfo(ctx: Context): Pair<String, Boolean> = runCatching {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        // все рабочие сети без VPN; порядок списка системой не гарантируется, поэтому смотрим на набор целиком
        val caps = cm.allNetworks.mapNotNull { n ->
            cm.getNetworkCapabilities(n)?.takeIf {
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                    it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
        }
        if (caps.isEmpty()) return@runCatching "" to false
        val mobile = ScNetRulesPolicy.isMobile(
            caps.any { it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) },
            caps.any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) },
        )
        if (!mobile) return@runCatching "" to false
        val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val op = tm?.networkOperator?.takeIf { it.length >= 5 } ?: tm?.simOperator?.takeIf { it.length >= 5 }.orEmpty()
        op to true
    }.getOrDefault("" to false)

    /**
     * Отправка замеров (из любого потока: запускает свой фоновый поток и сразу возвращается).
     * [direct] — запрос идёт напрямую, не через наш туннель (только тогда сервер вправе определять оператора по IP).
     */
    fun report(ctx: Context, token: String, probes: List<ScNetRulesPolicy.Probe>, direct: Boolean) {
        if (token.isEmpty() || probes.isEmpty() || !probeOn(ctx)) return
        val app = ctx.applicationContext
        val now = System.currentTimeMillis()
        if (!ScNetRulesPolicy.shouldSend(sp(app).getLong(K_PROBE_AT, 0L), now)) return
        sp(app).edit().putLong(K_PROBE_AT, now).apply()
        Thread { runCatching { sendNow(app, token, probes, direct) } }.apply { isDaemon = true; name = "sc-netprobe" }.start()
    }

    /** Синхронная отправка замеров; возвращает, сколько записей принял сервер (null — не дошло). */
    internal fun sendNow(app: Context, token: String, probes: List<ScNetRulesPolicy.Probe>, direct: Boolean): Int? {
        val (op, mob) = netInfo(app)
        val r = JSONArray()
        probes.forEach { r.put(JSONObject().put("h", it.host).put("p", it.port).put("ok", it.ok).put("ms", it.ms)) }
        val body = JSONObject().put("op", op).put("mob", mob).put("direct", direct).put("r", r)
        for (base in bases()) {
            val res = request(base, "netprobe", "POST", body.toString(), token, null) ?: continue
            if (res.first in 200..299) {
                val n = runCatching { JSONObject(res.second).optInt("accepted", -1) }.getOrDefault(-1)
                note("probe: sent ${probes.size}, accepted $n")
                return n
            }
            note("probe: server answered ${res.first}")
            if (res.first == 401 || res.first == 429) return null      // повторять бессмысленно
        }
        return null
    }

    /** Совет по текущей сети (блокирующий вызов, ждёт не дольше ~3 с на адрес — вызывать параллельно с другой работой). */
    fun fetchAdvice(ctx: Context, token: String, netKey: String?, direct: Boolean): ScNetRulesPolicy.Advice? {
        if (token.isEmpty() || !adviceOn(ctx) || !direct) return null
        val key = netKey.orEmpty()
        val now = System.currentTimeMillis()
        advice?.let { if (it.first == key && ScNetRulesPolicy.fresh(it.second, now)) return it.third }
        val (op, mob) = netInfo(ctx.applicationContext)
        val q = "netadvice?direct=1&mob=${if (mob) 1 else 0}" + if (op.isNotEmpty()) "&op=$op" else ""
        for (base in bases()) {
            val r = request(base, q, "GET", null, token, null, 3000, 3000) ?: continue
            if (r.first == 401 || r.first == 429) break
            if (r.first !in 200..299) continue
            val adv = runCatching {
                val j = JSONObject(r.second)
                fun strs(k: String): Set<String> = j.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it).lowercase() }.toSet() }.orEmpty()
                if (j.optBoolean("ok")) ScNetRulesPolicy.Advice(strs("best"), strs("avoid")) else null
            }.getOrNull()
            advice = Triple(key, now, adv)
            note("advice: best=${adv?.best?.size} avoid=${adv?.avoid?.size}")
            return adv
        }
        return null
    }

    /** Только то, что уже лежит в кэше и не устарело (без сети) — для переключения на запасной узел, когда туннель не работает. */
    fun cachedAdvice(ctx: Context, netKey: String?): ScNetRulesPolicy.Advice? {
        if (!adviceOn(ctx)) return null
        val a = advice ?: return null
        return if (a.first == netKey.orEmpty() && ScNetRulesPolicy.fresh(a.second, System.currentTimeMillis())) a.third else null
    }

    // ───────────── сеть ─────────────

    /** (код ответа, тело, ETag) или null, если связи нет. Токен в журнал не пишется. */
    private fun request(
        base: String, path: String, method: String, body: String?, token: String?, etag: String?,
        connectMs: Int = 4000, readMs: Int = 5000,
    ): Triple<Int, String, String?>? = try {
        val c = URL(base + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = connectMs
        c.readTimeout = readMs
        c.setRequestProperty("User-Agent", "SiberiaConnectAndroid/${BuildConfig.VERSION_NAME}")
        if (!token.isNullOrEmpty()) c.setRequestProperty("X-App-Token", token)
        if (!etag.isNullOrEmpty()) c.setRequestProperty("If-None-Match", etag)
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val text = if (code == 304) "" else (if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        val tag = c.getHeaderField("ETag")
        c.disconnect()
        Triple(code, text, tag)
    } catch (e: Exception) {
        note("${path.substringBefore('?')}: ${e.javaClass.simpleName}")
        null
    }
}
