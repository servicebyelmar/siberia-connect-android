package com.v2ray.ang.handler

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.v2ray.ang.ui.sc.ScNetRulesPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * netrules_v1, клиентская часть: настоящие HTTP-запросы к локальному серверу.
 * Главное, что проверяется: функция выключена — ни одного запроса; сервер недоступен или ответил ерунду — остаются зашитые списки;
 * рубильник с сервера работает; кэш переживает перезапуск; замеры и совет уходят с токеном и в нужном формате.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScNetRulesTest {
    private data class Req(val method: String, val path: String, val headers: Map<String, String>, val body: String)

    private val sockets = mutableListOf<java.net.ServerSocket>()
    private val seen = CopyOnWriteArrayList<Req>()
    private lateinit var ctx: Context

    private val builtinDirect = (1..10).map { "ru.builtin.d$it" }.toSet()
    private val builtinNeed = (1..10).map { "com.builtin.n$it" }.toSet()

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences("sc_netrules", Context.MODE_PRIVATE).edit().clear().commit()
        ScNetRules.resetForTest()
        ScNetRules.testLocal = true
        ScNetRules.setBuiltin(builtinDirect.size, builtinNeed.size)
    }

    @After
    fun tearDown() {
        sockets.forEach { runCatching { it.close() } }
        ScNetRules.testLocal = null
        ScNetRules.testBases = null
        ScNetRules.resetForTest()
    }

    /** Мини-сервер: handler получает запрос и отдаёт (код, заголовки, тело). Возвращает адрес «базы» API. */
    private fun server(handler: (Req) -> Triple<Int, Map<String, String>, String>): String {
        val ss = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        sockets.add(ss)
        Thread {
            while (!ss.isClosed) {
                val s = try { ss.accept() } catch (_: Exception) { break }
                Thread {
                    try {
                        val inp = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        val (method, path) = inp.readLine().split(" ").let { it[0] to it[1] }
                        val headers = HashMap<String, String>()
                        while (true) {
                            val l = inp.readLine().orEmpty()
                            if (l.isEmpty()) break
                            headers[l.substringBefore(":").trim().lowercase()] = l.substringAfter(":").trim()
                        }
                        val len = headers["content-length"]?.toIntOrNull() ?: 0
                        val body = if (len > 0) CharArray(len).also { inp.read(it, 0, len) }.concatToString() else ""
                        val req = Req(method, path.removePrefix("/app/api/v1/"), headers, body)
                        seen.add(req)
                        val (code, hdr, text) = handler(req)
                        val data = text.toByteArray()
                        val extra = hdr.entries.joinToString("") { "${it.key}: ${it.value}\r\n" }
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 $code X\r\nContent-Type: application/json\r\n${extra}Content-Length: ${data.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(data); out.flush()
                    } catch (_: Exception) {
                    } finally { runCatching { s.close() } }
                }.start()
            }
        }.start()
        return "http://127.0.0.1:${ss.localPort}/app/api/v1/"
    }

    private fun rulesJson(
        d: Int = 12, n: Int = 12, domains: List<String> = listOf("newbank.ru"),
        flags: String = """{"rules":true,"probe":true,"advice":true}""", ok: Boolean = true,
    ): String {
        fun arr(l: List<String>) = l.joinToString(",") { "\"$it\"" }
        return """{"ok":$ok,"v":3,"flags":$flags,"domains":[${arr(domains)}],"direct_apps":[${arr((1..d).map { "ru.remote.d$it" })}],"need_vpn":[${arr((1..n).map { "com.remote.n$it" })}]}"""
    }

    private fun use(vararg bases: String) { ScNetRules.testBases = bases.toList() }

    // ───────────── выключено ─────────────

    @Test
    fun disabledBuild_makesNoRequestsAndKeepsBuiltin() {
        use(server { Triple(200, emptyMap(), rulesJson()) })
        ScNetRules.testLocal = false
        assertFalse(ScNetRules.refresh(ctx))
        assertEquals(builtinDirect, ScNetRules.directApps(ctx, builtinDirect))
        assertEquals(builtinNeed, ScNetRules.needVpn(ctx, builtinNeed))
        assertTrue(ScNetRules.domains(ctx).isEmpty())
        val base = "[\n {\"remarks\":\"A\",\"outboundTag\":\"direct\"}\n]"
        assertEquals(base, ScNetRules.smartRules(ctx, base))
        assertEquals("", ScNetRules.domainsMark(ctx))
        ScNetRules.report(ctx, "tok", listOf(ScNetRulesPolicy.Probe("h.x", 443, true, 100)), true)
        assertNull(ScNetRules.fetchAdvice(ctx, "tok", "k", true))
        Thread.sleep(300)
        assertEquals(0, seen.size)      // ни одного запроса
    }

    // ───────────── правила ─────────────

    @Test
    fun goodRules_areAcceptedAndUsed() {
        use(server { Triple(200, mapOf("ETag" to "\"abc\""), rulesJson()) })
        assertTrue(ScNetRules.refresh(ctx))
        assertEquals((1..12).map { "ru.remote.d$it" }.toSet(), ScNetRules.directApps(ctx, builtinDirect))
        assertEquals((1..12).map { "com.remote.n$it" }.toSet(), ScNetRules.needVpn(ctx, builtinNeed))
        assertEquals(listOf("newbank.ru"), ScNetRules.domains(ctx))
        assertTrue(ScNetRules.smartRules(ctx, "[\n {\"remarks\":\"A\",\"outboundTag\":\"direct\"}\n]").contains("domain:newbank.ru"))
        assertFalse(ScNetRules.refresh(ctx).also { })      // те же правила второй раз — «не изменились»
    }

    @Test
    fun notModified_keepsCacheAndSendsETag() {
        use(server { r -> if (r.headers["if-none-match"] == "\"abc\"") Triple(304, mapOf("ETag" to "\"abc\""), "") else Triple(200, mapOf("ETag" to "\"abc\""), rulesJson()) })
        assertTrue(ScNetRules.refresh(ctx))
        assertFalse(ScNetRules.refresh(ctx))
        assertEquals("\"abc\"", seen.last().headers["if-none-match"])
        assertEquals(12, ScNetRules.directApps(ctx, builtinDirect).size)      // правила остались
    }

    @Test
    fun brokenOrSuspiciousAnswers_keepBuiltin() {
        val answers: List<Triple<Int, Map<String, String>, String>> = listOf(
            Triple(200, emptyMap<String, String>(), "это не json"),
            Triple(200, emptyMap(), rulesJson(ok = false)),
            Triple(200, emptyMap(), rulesJson(d = 2, n = 12)),                 // слишком короткий список приложений
            Triple(200, emptyMap(), rulesJson(d = 12, n = 1)),
            Triple(200, emptyMap(), rulesJson(d = 0, n = 0)),
            Triple(500, emptyMap(), "oops"),
            Triple(404, emptyMap(), "{}"),
        )
        for (a in answers) {
            ScNetRules.resetForTest(); ScNetRules.setBuiltin(builtinDirect.size, builtinNeed.size)
            ctx.getSharedPreferences("sc_netrules", Context.MODE_PRIVATE).edit().clear().commit()
            use(server { a })
            assertFalse("ответ ${a.first}/${a.third.take(20)}", ScNetRules.refresh(ctx))
            assertEquals(builtinDirect, ScNetRules.directApps(ctx, builtinDirect))
            assertEquals(builtinNeed, ScNetRules.needVpn(ctx, builtinNeed))
            assertTrue(ScNetRules.domains(ctx).isEmpty())
        }
    }

    @Test
    fun unreachableServer_keepsBuiltin_andFallsBackToSecondAddress() {
        val dead = java.net.ServerSocket(0).use { "http://127.0.0.1:${it.localPort}/app/api/v1/" }      // порт закрыт
        use(dead)
        assertFalse(ScNetRules.refresh(ctx))
        assertEquals(builtinDirect, ScNetRules.directApps(ctx, builtinDirect))
        use(dead, server { Triple(200, emptyMap(), rulesJson()) })        // первый адрес мёртв — второй отвечает
        assertTrue(ScNetRules.refresh(ctx))
        assertEquals(12, ScNetRules.directApps(ctx, builtinDirect).size)
    }

    @Test
    fun remoteKillSwitch_returnsBuiltinLists() {
        use(server { Triple(200, emptyMap(), rulesJson(flags = """{"rules":false,"probe":true,"advice":true}""")) })
        ScNetRules.refresh(ctx)
        assertFalse(ScNetRules.rulesOn(ctx))
        assertEquals(builtinDirect, ScNetRules.directApps(ctx, builtinDirect))
        assertTrue(ScNetRules.domains(ctx).isEmpty())
        assertTrue(ScNetRules.probeOn(ctx))
    }

    @Test
    fun cacheSurvivesRestartWithoutServer() {
        use(server { Triple(200, emptyMap(), rulesJson()) })
        assertTrue(ScNetRules.refresh(ctx))
        ScNetRules.resetForTest()                                   // «перезапуск приложения»: память пуста
        use(java.net.ServerSocket(0).use { "http://127.0.0.1:${it.localPort}/app/api/v1/" })      // сервера нет
        assertEquals(12, ScNetRules.directApps(ctx, builtinDirect).size)
        assertEquals(listOf("newbank.ru"), ScNetRules.domains(ctx))
    }

    // ───────────── замеры и совет ─────────────

    @Test
    fun probe_isSentWithTokenAndExpectedShape() {
        use(server { Triple(200, emptyMap(), """{"ok":true,"accepted":2}""") })
        val probes = listOf(ScNetRulesPolicy.Probe("a.example", 443, true, 250), ScNetRulesPolicy.Probe("a.example", 8443, false, 0))
        assertEquals(2, ScNetRules.sendNow(ctx, "tok123", probes, true))
        val r = seen.single()
        assertEquals("POST", r.method)
        assertEquals("netprobe", r.path)
        assertEquals("tok123", r.headers["x-app-token"])
        assertTrue(r.body.contains("\"direct\":true"))
        assertTrue(r.body.contains("\"h\":\"a.example\"") && r.body.contains("\"p\":8443") && r.body.contains("\"ok\":false"))
        assertFalse(r.body.contains("tok123"))                       // токена нет в теле
    }

    @Test
    fun probe_serverErrorsAreHarmless() {
        use(server { Triple(401, emptyMap(), "{}") })
        assertNull(ScNetRules.sendNow(ctx, "bad", listOf(ScNetRulesPolicy.Probe("a", 1, true, 1)), true))
        assertEquals(1, seen.size)                                    // на 401 не долбим повторно
    }

    @Test
    fun probe_remoteSwitchOffStopsReporting() {
        use(server { Triple(200, emptyMap(), rulesJson(flags = """{"rules":true,"probe":false,"advice":true}""")) })
        ScNetRules.refresh(ctx)
        seen.clear()
        ScNetRules.report(ctx, "tok", listOf(ScNetRulesPolicy.Probe("a", 1, true, 1)), true)
        Thread.sleep(300)
        assertEquals(0, seen.size)
    }

    @Test
    fun advice_isParsedCachedAndOnlyForDirectRequests() {
        use(server { Triple(200, emptyMap(), """{"ok":true,"net":"МТС","state":"ok","best":["A.example:443"],"avoid":["a.example:8443"]}""") })
        val adv = ScNetRules.fetchAdvice(ctx, "tok", "cell-1", true)
        assertNotNull(adv)
        assertEquals(setOf("a.example:443"), adv!!.best)
        assertEquals(setOf("a.example:8443"), adv.avoid)
        assertEquals("tok", seen.single().headers["x-app-token"])
        assertEquals(adv, ScNetRules.fetchAdvice(ctx, "tok", "cell-1", true))
        assertEquals(1, seen.size)                                    // второй раз — из кэша
        assertEquals(adv, ScNetRules.cachedAdvice(ctx, "cell-1"))
        assertNull(ScNetRules.cachedAdvice(ctx, "other-net"))         // другая сеть — советы не переносятся
        assertNull(ScNetRules.fetchAdvice(ctx, "tok", "cell-1", false))      // запрос через туннель — оператора не знаем, не спрашиваем
        assertEquals(1, seen.size)
    }

    @Test
    fun advice_failureMeansNoAdvice() {
        use(server { Triple(500, emptyMap(), "x") })
        assertNull(ScNetRules.fetchAdvice(ctx, "tok", "k", true))
        use(server { Triple(200, emptyMap(), "не json") })
        ScNetRules.resetForTest()
        assertNull(ScNetRules.fetchAdvice(ctx, "tok", "k2", true))
        assertNull(ScNetRules.fetchAdvice(ctx, "", "k2", true))        // нет токена — не спрашиваем
    }
}
