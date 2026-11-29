package com.v2ray.ang.handler

import android.app.Application
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/** Канал обновлений: разбор version.json, лимит времени проверки, адрес-резерв, размер и SHA-256 скачанного пакета. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScUpdaterTest {
    private val sockets = mutableListOf<java.net.ServerSocket>()
    private lateinit var dir: File

    private val body = ByteArray(300_000) { (it * 31).toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }

    @Before
    fun setUp() { dir = Files.createTempDirectory("scupd").toFile() }

    @After
    fun tearDown() { sockets.forEach { runCatching { it.close() } }; dir.deleteRecursively() }

    /** Минимальный HTTP-сервер на ServerSocket (jdk.httpserver в Android-тестах недоступен). */
    private fun server(handler: (String) -> Triple<Int, ByteArray, Long?>): String {
        val ss = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        sockets.add(ss)
        Thread {
            while (!ss.isClosed) {
                val s = try { ss.accept() } catch (_: Exception) { break }
                Thread {
                    try {
                        val inp = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        val path = inp.readLine().split(" ")[1].substringBefore('?')
                        while (inp.readLine().orEmpty().isNotEmpty()) { /* заголовки запроса */ }
                        val (code, data, declared) = handler(path)
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 $code X\r\nContent-Length: ${declared ?: data.size.toLong()}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(data); out.flush()
                    } catch (_: Exception) {
                    } finally { runCatching { s.close() } }
                }.start()
            }
        }.start()
        return "http://127.0.0.1:${ss.localPort}/"
    }

    private fun metaJson(code: Long = 4000797, sha: String = this.sha, size: Long = body.size.toLong(), file: String? = "SiberiaConnect-1.5.0.apk") =
        """{"version":"1.5.0","versionCode":$code,"size":$size,"sha256":"$sha","notes":"n"${if (file != null) ""","file":"$file"""" else ""}}"""

    @Test
    fun parse_stripsAbiPrefix_andKeepsOldFormatWorking() {
        val m = ScUpdater.parseMeta(metaJson(file = null))!!
        assertEquals(797, m.versionCode)
        assertEquals("SiberiaConnect.apk", m.file)   // старый формат без поля file
        assertEquals("1.5.0", m.version)
    }

    @Test
    fun parse_rejectsIncorrectAnswers() {
        assertNull(ScUpdater.parseMeta("не json"))
        assertNull(ScUpdater.parseMeta("""{"version":"1.5.0","versionCode":4000797}"""))                       // нет суммы
        assertNull(ScUpdater.parseMeta(metaJson(sha = "zz")))
        assertNull(ScUpdater.parseMeta("""{"versionCode":4000797,"sha256":"$sha"}"""))                          // нет версии
        assertNull(ScUpdater.parseMeta(metaJson(code = 0)))
    }

    @Test
    fun parse_ignoresUnsafeFileNames() {
        assertEquals("SiberiaConnect.apk", ScUpdater.parseMeta(metaJson(file = "../../evil.apk"))!!.file)
        assertEquals("SiberiaConnect.apk", ScUpdater.parseMeta(metaJson(file = "http://x/y.apk"))!!.file)
    }

    @Test
    fun isNewer_comparesVersionCodes() {
        val m = ScUpdater.parseMeta(metaJson())!!
        assertTrue(ScUpdater.isNewer(m, 796))
        assertFalse(ScUpdater.isNewer(m, 797))
        assertFalse(ScUpdater.isNewer(m, 800))
    }

    @Test
    fun normalizeInstalled_stripsAbiPrefix() {
        assertEquals(798, ScUpdater.normalizeInstalled(4000798L))
        assertEquals(798, ScUpdater.normalizeInstalled(798L))
        val m = ScUpdater.parseMeta(metaJson(code = 4000799))!!
        assertTrue(ScUpdater.isNewer(m, ScUpdater.normalizeInstalled(4000798L)))    // 1.5.1 новее установленной 1.5.0
        assertFalse(ScUpdater.isNewer(m, ScUpdater.normalizeInstalled(4000799L)))
    }

    @Test
    fun fetch_usesSecondHost_whenFirstIsDown() {
        val dead = server { Triple(503, ByteArray(0), null) }
        val ok = server { Triple(200, metaJson().toByteArray(), null) }
        assertEquals(797, ScUpdater.fetchMeta(4000, listOf(dead, ok))!!.versionCode)
    }

    @Test
    fun fetch_staysWithinBudget_whenServerHangs() {
        val hang = server { Thread.sleep(10_000); Triple(200, ByteArray(0), null) }
        val t0 = System.currentTimeMillis()
        assertNull(ScUpdater.fetchMeta(1200, listOf(hang, hang)))
        assertTrue("проверка заняла ${System.currentTimeMillis() - t0} мс", System.currentTimeMillis() - t0 < 2500)
    }

    @Test
    fun fetch_noServer_returnsNullQuickly() {
        val t0 = System.currentTimeMillis()
        assertNull(ScUpdater.fetchMeta(4000, listOf("http://127.0.0.1:1/")))
        assertTrue(System.currentTimeMillis() - t0 < 4000)
    }

    @Test
    fun fetch_garbageAnswer_isNull() {
        val bad = server { Triple(200, "<html>captive portal</html>".toByteArray(), null) }
        assertNull(ScUpdater.fetchMeta(2000, listOf(bad)))
    }

    @Test
    fun download_ok_checksSizeAndHash_andRenames() {
        val s = server { Triple(200, body, null) }
        val m = ScUpdater.parseMeta(metaJson())!!
        val progress = mutableListOf<Int>()
        val r = ScUpdater.download(m, dir, listOf(s), { progress.add(it) })
        assertTrue(r is ScUpdater.Download.Ok)
        val f = (r as ScUpdater.Download.Ok).file
        assertEquals("SiberiaConnect-1.5.0.apk", f.name)
        assertEquals(sha, ScUpdater.sha256Of(f))
        assertEquals(100, progress.last())
        assertFalse(File(dir, "dl.part").exists())
    }

    @Test
    fun download_wrongHash_isRejected_andNothingIsLeft() {
        val s = server { Triple(200, body, null) }
        val m = ScUpdater.parseMeta(metaJson(sha = "0".repeat(64)))!!
        val r = ScUpdater.download(m, dir, listOf(s))
        assertEquals(ScUpdater.Download.Failed(ScUpdater.Reason.DIGEST), r)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun download_truncated_isRejected() {
        // сервер обещает полный размер, а отдаёт половину и рвёт соединение
        val s = server { Triple(200, body.copyOf(body.size / 2), body.size.toLong()) }
        val m = ScUpdater.parseMeta(metaJson())!!
        val r = ScUpdater.download(m, dir, listOf(s))
        assertTrue(r is ScUpdater.Download.Failed)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun download_sizeDiffersFromChannel_isRejected() {
        val s = server { Triple(200, body, null) }
        val m = ScUpdater.parseMeta(metaJson(size = body.size + 5L))!!
        assertEquals(ScUpdater.Download.Failed(ScUpdater.Reason.SIZE), ScUpdater.download(m, dir, listOf(s)))
    }

    @Test
    fun download_fallsBackToSecondHost() {
        val bad = server { Triple(200, body.copyOf(10), null) }
        val good = server { Triple(200, body, null) }
        val m = ScUpdater.parseMeta(metaJson())!!
        assertTrue(ScUpdater.download(m, dir, listOf(bad, good)) is ScUpdater.Download.Ok)
    }

    @Test
    fun download_cancelled_removesPartialFile() {
        val s = server { Triple(200, body, null) }
        val m = ScUpdater.parseMeta(metaJson())!!
        var n = 0
        val r = ScUpdater.download(m, dir, listOf(s), cancelled = { ++n > 1 })
        assertEquals(ScUpdater.Download.Cancelled, r)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }
}
