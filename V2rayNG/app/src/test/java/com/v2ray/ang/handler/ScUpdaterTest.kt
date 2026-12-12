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
        val r = ScUpdater.download(m, dir, listOf(s), { progress.add(it) }, pauseMs = 0)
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
        val r = ScUpdater.download(m, dir, listOf(s), pauseMs = 0)
        assertEquals(ScUpdater.Download.Failed(ScUpdater.Reason.DIGEST), r)
        assertTrue(apks().isEmpty())
        assertFalse(File(dir, "dl.part").exists())      // файл с чужой суммой не докачиваем — удалён
    }

    @Test
    fun download_truncated_isRejected() {
        // сервер обещает полный размер, а отдаёт половину и рвёт соединение
        val s = server { Triple(200, body.copyOf(body.size / 2), body.size.toLong()) }
        val m = ScUpdater.parseMeta(metaJson())!!
        val r = ScUpdater.download(m, dir, listOf(s), pauseMs = 0)
        assertEquals(ScUpdater.Download.Failed(ScUpdater.Reason.NETWORK), r)
        assertTrue(apks().isEmpty())                     // установщику ничего не отдано
        assertEquals(body.size / 2L, File(dir, "dl.part").length())   // недокачанное осталось для докачки
    }

    @Test
    fun download_sizeDiffersFromChannel_isRejected() {
        val s = server { Triple(200, body, null) }
        val m = ScUpdater.parseMeta(metaJson(size = body.size + 5L))!!
        assertEquals(ScUpdater.Download.Failed(ScUpdater.Reason.SIZE), ScUpdater.download(m, dir, listOf(s), pauseMs = 0))
    }

    @Test
    fun download_fallsBackToSecondHost() {
        val bad = server { Triple(200, body.copyOf(10), null) }
        val good = server { Triple(200, body, null) }
        val m = ScUpdater.parseMeta(metaJson())!!
        assertTrue(ScUpdater.download(m, dir, listOf(bad, good), pauseMs = 0) is ScUpdater.Download.Ok)
    }

    @Test
    fun download_cancelled_installsNothing_andKeepsPartForResume() {
        val s = server { Triple(200, body, null) }
        val m = ScUpdater.parseMeta(metaJson())!!
        var n = 0
        val r = ScUpdater.download(m, dir, listOf(s), cancelled = { ++n > 3 }, pauseMs = 0)
        assertEquals(ScUpdater.Download.Cancelled, r)
        assertTrue(apks().isEmpty())
    }

    private fun apks() = dir.listFiles().orEmpty().filter { it.name.endsWith(".apk") }

    /** Сервер с поддержкой Range: первый ответ обрывается на [cutAt] байтах, дальше отдаёт остаток кодом 206. */
    private fun rangeServer(cutAt: Int, ranges: MutableList<String?>): String {
        val ss = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        sockets.add(ss)
        var first = true
        Thread {
            while (!ss.isClosed) {
                val s = try { ss.accept() } catch (_: Exception) { break }
                try {
                    val inp = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    inp.readLine()
                    var range: String? = null
                    while (true) {
                        val l = inp.readLine().orEmpty()
                        if (l.isEmpty()) break
                        if (l.startsWith("Range:", true)) range = l.substringAfter(':').trim()
                    }
                    ranges.add(range)
                    val out = s.getOutputStream()
                    val from = range?.let { Regex("bytes=(\\d+)-").find(it)?.groupValues?.get(1)?.toInt() } ?: 0
                    if (from > 0) {
                        val rest = body.copyOfRange(from, body.size)
                        out.write("HTTP/1.1 206 X\r\nContent-Length: ${rest.size}\r\nContent-Range: bytes $from-${body.size - 1}/${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(rest)
                    } else {
                        out.write("HTTP/1.1 200 X\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        out.write(if (first) body.copyOf(cutAt) else body)
                        first = false
                    }
                    out.flush()
                } catch (_: Exception) {
                } finally { runCatching { s.close() } }
            }
        }.start()
        return "http://127.0.0.1:${ss.localPort}/"
    }

    @Test
    fun download_brokenMidway_resumesFromSameByte() {
        val ranges = mutableListOf<String?>()
        val s = rangeServer(cutAt = 120_000, ranges = ranges)
        val m = ScUpdater.parseMeta(metaJson())!!
        val r = ScUpdater.download(m, dir, listOf(s), pauseMs = 0)
        assertTrue(r is ScUpdater.Download.Ok)
        assertEquals(sha, ScUpdater.sha256Of((r as ScUpdater.Download.Ok).file))
        assertEquals(listOf(null, "bytes=120000-"), ranges)     // второй запрос — с места обрыва, а не с нуля
    }

    @Test
    fun download_resumesPartLeftByPreviousLaunch() {
        // прошлый запуск скачал треть того же пакета (sha совпадает) — продолжаем, а не начинаем заново
        File(dir, "dl.part").writeBytes(body.copyOf(100_000))
        File(dir, "dl.part.id").writeText(sha)
        val ranges = mutableListOf<String?>()
        val s = rangeServer(cutAt = body.size, ranges = ranges)
        val r = ScUpdater.download(ScUpdater.parseMeta(metaJson())!!, dir, listOf(s), pauseMs = 0)
        assertTrue(r is ScUpdater.Download.Ok)
        assertEquals(listOf<String?>("bytes=100000-"), ranges)
    }

    @Test
    fun download_partOfAnotherVersion_isDiscarded() {
        File(dir, "dl.part").writeBytes(ByteArray(100_000) { 7 })
        File(dir, "dl.part.id").writeText("b".repeat(64))
        val ranges = mutableListOf<String?>()
        val s = rangeServer(cutAt = body.size, ranges = ranges)
        val r = ScUpdater.download(ScUpdater.parseMeta(metaJson())!!, dir, listOf(s), pauseMs = 0)
        assertTrue(r is ScUpdater.Download.Ok)
        assertEquals(listOf<String?>(null), ranges)
    }

    @Test
    fun download_alreadyDownloadedPackage_isReusedWithoutNetwork() {
        File(dir, "SiberiaConnect-1.5.0.apk").writeBytes(body)
        val r = ScUpdater.download(ScUpdater.parseMeta(metaJson())!!, dir, listOf("http://127.0.0.1:1/"), pauseMs = 0)
        assertTrue(r is ScUpdater.Download.Ok)
    }

    @Test
    fun download_marksVersion_andCleanupKeepsPackageUntilInstalled() {
        val s = server { Triple(200, body, null) }
        val m = ScUpdater.parseMeta(metaJson())!!
        assertTrue(ScUpdater.download(m, dir, listOf(s)) is ScUpdater.Download.Ok)
        assertEquals("797", File(dir, ScUpdater.DOWNLOADED_MARKER).readText())
        // установлена 796 — пакет ещё нужен
        ScUpdater.cleanupInstalled(dir, 796)
        assertTrue(File(dir, m.file).exists())
        // установлена 797 — пакет больше не нужен
        ScUpdater.cleanupInstalled(dir, 797)
        assertFalse(File(dir, m.file).exists())
        assertFalse(File(dir, ScUpdater.DOWNLOADED_MARKER).exists())
    }

    @Test
    fun parse_minAndArm64_andPickForDevice() {
        val j = """{"version":"1.7.2","versionCode":4000807,"size":75000000,"sha256":"$sha","file":"SiberiaConnect-1.7.2.apk","min":4000807,
            "arm64":{"file":"SiberiaConnect-1.7.2-arm64.apk","size":36000000,"sha256":"${"c".repeat(64)}"}}"""
        val m = ScUpdater.parseMeta(j)!!
        assertEquals(807, m.minCode)
        assertTrue(ScUpdater.isForced(m, 806))
        assertFalse(ScUpdater.isForced(m, 807))
        val a = ScUpdater.forDevice(m, "arm64-v8a")
        assertEquals("SiberiaConnect-1.7.2-arm64.apk", a.file)
        assertEquals(36000000L, a.size)
        assertEquals("c".repeat(64), a.sha256)
        assertEquals(807, a.versionCode)
        assertEquals("SiberiaConnect-1.7.2.apk", ScUpdater.forDevice(m, "armeabi-v7a").file)
        assertEquals("SiberiaConnect-1.7.2.apk", ScUpdater.forDevice(m, null).file)
        // старый формат: без min и arm64 — обновление по желанию, универсальный пакет
        val old = ScUpdater.parseMeta(metaJson())!!
        assertFalse(ScUpdater.isForced(old, 1))
        assertEquals(old, ScUpdater.forDevice(old, "arm64-v8a"))
        // вариант с небезопасным именем или без суммы игнорируется
        val bad = ScUpdater.parseMeta(j.replace("SiberiaConnect-1.7.2-arm64.apk", "../x.apk"))!!
        assertNull(bad.arm64)
    }

    // ── 1.7.3: сертификат из блока подписи APK (Android 9–10 не отдают его через getPackageArchiveInfo) ──
    private fun le32(v: Long) = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(v.toInt()).array()
    private fun le64(v: Long) = java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(v).array()
    private fun lp(b: ByteArray) = le32(b.size.toLong()) + b

    private fun fakeApk(cert: ByteArray, id: Long = 0x7109871a): File {
        val signedData = lp(lp(ByteArray(40) { 1 })) + lp(lp(cert)) + lp(ByteArray(0))
        val signer = lp(signedData) + lp(ByteArray(8)) + lp(ByteArray(16))
        val value = lp(lp(signer))
        val pair = le64(value.size + 4L) + le32(id) + value
        val size = pair.size + 24L
        val block = le64(size) + pair + le64(size) + "APK Sig Block 42".toByteArray(Charsets.US_ASCII)
        val head = ByteArray(100) { 7 }                       // «локальные записи zip»
        val cdOffset = head.size + block.size
        val eocd = byteArrayOf(0x50, 0x4b, 0x05, 0x06) + ByteArray(12) + le32(cdOffset.toLong()) + ByteArray(2)
        return File(dir, "fake.apk").apply { writeBytes(head + block + eocd) }
    }

    @Test
    fun signingBlock_v2_certificateHash() {
        val cert = ByteArray(321) { (it * 7).toByte() }
        val want = MessageDigest.getInstance("SHA-256").digest(cert).joinToString("") { "%02x".format(it) }
        assertEquals(setOf(want), ScUpdater.signingBlockCerts(fakeApk(cert)))
        assertEquals(setOf(want), ScUpdater.signingBlockCerts(fakeApk(cert, 0xf05368c0L)))      // схема v3
    }

    @Test
    fun signingBlock_absentOrGarbage_isEmpty() {
        assertTrue(ScUpdater.signingBlockCerts(File(dir, "x.apk").apply { writeBytes(body) }).isEmpty())
        assertTrue(ScUpdater.signingBlockCerts(fakeApk(ByteArray(10), id = 0x12345678)).isEmpty())
    }
}
