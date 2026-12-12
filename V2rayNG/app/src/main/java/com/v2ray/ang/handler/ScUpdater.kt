package com.v2ray.ang.handler

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 1.5.0: обновление приложения при запуске — проверка канала, загрузка и проверка пакета.
 *
 * Канал — version.json рядом с SiberiaConnect.apk (основной адрес и резервный). Формат прежний, поэтому версии 1.3.1–1.4.3
 * продолжают его читать; поле `file` (имя APK конкретной версии) — новое, старые клиенты его игнорируют и берут
 * SiberiaConnect.apk. Здесь нет Android-интерфейса: проверки времени, адресов, размера и контрольной суммы можно
 * тестировать без устройства; проверка пакета и подписи — [verifyPackage].
 */
object ScUpdater {
    const val DEFAULT_FILE = "SiberiaConnect.apk"

    /** Основной адрес раздачи и резервный: с одного из них пользователь с ограниченным доступом обычно дотянется. */
    val HOSTS = listOf("https://sibirapp.duckdns.org/app/dl/", "https://sibir-cloud-api.site/dl/")

    private val SHA256 = Regex("[0-9a-f]{64}")
    private val FILE_NAME = Regex("SiberiaConnect[A-Za-z0-9._-]{0,60}\\.apk")

    /** versionCode на сервере — с префиксом ABI (4000797), у приложения — чистый (797). */
    private const val CODE_MOD = 1_000_000L

    data class Meta(
        val version: String,
        val versionCode: Int,
        val size: Long,
        val sha256: String,
        val file: String,
        val notes: String,
        /** 1.7.2: версия ниже этой (чистый versionCode) обязана обновиться — без «Позже». 0 — обновление по желанию. */
        val minCode: Int = 0,
        /** 1.7.2: пакет только для arm64 (вдвое меньше универсального). null — канал его не предлагает. */
        val arm64: Variant? = null,
    ) {
        val sizeMb: Int get() = (size / 1_048_576L).toInt()
    }

    data class Variant(val file: String, val size: Long, val sha256: String)

    /** Обязательное ли обновление для установленной версии. */
    fun isForced(meta: Meta, installedCode: Int): Boolean = meta.minCode > 0 && installedCode < meta.minCode

    /**
     * Пакет под устройство: на arm64 — вдвое меньший arm64-APK (тот же versionCode и подпись), иначе — универсальный.
     * На медленном мобильном интернете это главное, что решает, скачается ли обновление вообще.
     */
    fun forDevice(meta: Meta, primaryAbi: String?): Meta {
        val v = meta.arm64 ?: return meta
        if (primaryAbi != "arm64-v8a") return meta
        return meta.copy(file = v.file, size = v.size, sha256 = v.sha256)
    }

    /** null — ответ некорректен: нет версии, кода или контрольной суммы (без неё пакет не скачиваем). */
    fun parseMeta(text: String): Meta? {
        val j = try { JSONObject(text) } catch (_: Exception) { return null }
        val version = j.optString("version").trim()
        val code = (j.optLong("versionCode", 0L) % CODE_MOD).toInt()
        val sha = j.optString("sha256").trim().lowercase()
        if (version.isEmpty() || code <= 0 || !SHA256.matches(sha)) return null
        val file = j.optString("file").trim().takeIf { FILE_NAME.matches(it) } ?: DEFAULT_FILE
        val min = (j.optLong("min", 0L) % CODE_MOD).toInt().coerceAtLeast(0)
        val a = j.optJSONObject("arm64")
        val arm64 = a?.let {
            val f = it.optString("file").trim()
            val h = it.optString("sha256").trim().lowercase()
            val sz = it.optLong("size", 0L)
            if (FILE_NAME.matches(f) && SHA256.matches(h) && sz > 0) Variant(f, sz, h) else null
        }
        return Meta(version, code, j.optLong("size", 0L).coerceAtLeast(0L), sha, file, j.optString("notes"), min, arm64)
    }

    fun isNewer(meta: Meta, installedCode: Int): Boolean = meta.versionCode > installedCode

    /**
     * Версия установленного приложения в тех же единицах, что и канал (797, 798…). У собранного APK versionCode с префиксом ABI
     * (4000798), а BuildConfig.VERSION_CODE может отдавать и его — берём остаток от деления в любом случае.
     */
    fun normalizeInstalled(code: Long): Int = (code % CODE_MOD).toInt()

    /** Читает version.json: пробует адреса по очереди и укладывается в [budgetMs] целиком. null — ничего не вышло. */
    fun fetchMeta(
        budgetMs: Long,
        hosts: List<String> = HOSTS,
        now: () -> Long = System::currentTimeMillis,
    ): Meta? {
        val start = now()
        for (host in hosts) {
            val left = budgetMs - (now() - start)
            if (left < 300L) break
            val t = minOf(left, PER_HOST_MS).toInt()
            val t0 = now()
            try {
                val c = URL("${host}version.json?t=${now()}").openConnection() as HttpURLConnection
                c.connectTimeout = t
                c.readTimeout = t
                c.setRequestProperty("Cache-Control", "no-cache")
                try {
                    if (c.responseCode != 200) { Log.i(TAG, "канал $host: ответ ${c.responseCode} за ${now() - t0} мс"); continue }
                    val m = parseMeta(c.inputStream.bufferedReader().use { it.readText().take(MAX_META_CHARS) })
                    Log.i(TAG, "канал $host: " + (m?.let { "версия ${it.version} (${it.versionCode})" } ?: "ответ некорректен") + " за ${now() - t0} мс")
                    if (m != null) return m
                } finally {
                    c.disconnect()
                }
            } catch (e: Exception) {
                Log.i(TAG, "канал $host: ${e.javaClass.simpleName} за ${now() - t0} мс (бюджет ${budgetMs} мс)")
            }
        }
        return null
    }

    sealed interface Download {
        data class Ok(val file: File) : Download
        data object Cancelled : Download
        data class Failed(val reason: Reason) : Download
    }

    enum class Reason { NETWORK, SIZE, DIGEST }

    /**
     * Скачивает пакет в [dir] и отдаёт его только после проверки размера и SHA-256.
     * 1.7.2: прерванная загрузка ДОКАЧИВАЕТСЯ (HTTP Range) — и в этом же вызове (несколько попыток на адрес), и при следующем
     * запуске: недокачанный файл dl.part с отметкой, какой пакет в нём (sha256), остаётся в папке. Раньше обрыв на 57 из 75 МБ
     * означал загрузку с нуля, и на слабом мобильном интернете обновление не ставилось никогда.
     * Уже скачанный и проверенный пакет повторно не качается. Файл с чужой суммой или лишними байтами удаляется.
     */
    fun download(
        meta: Meta,
        dir: File,
        hosts: List<String> = HOSTS,
        onProgress: (Int) -> Unit = {},
        cancelled: () -> Boolean = { false },
        attemptsPerHost: Int = ATTEMPTS_PER_HOST,
        pauseMs: Long = RETRY_PAUSE_MS,
    ): Download = try {
        downloadImpl(meta, dir, hosts, onProgress, cancelled, attemptsPerHost, pauseMs)
    } catch (e: Exception) {
        // диск переполнен, папка недоступна и т.п. — сообщаем об ошибке, а не роняем приложение
        Log.w(TAG, "загрузка: ${e.javaClass.simpleName}: ${e.message}")
        Download.Failed(Reason.NETWORK)
    }

    private fun downloadImpl(
        meta: Meta,
        dir: File,
        hosts: List<String>,
        onProgress: (Int) -> Unit,
        cancelled: () -> Boolean,
        attemptsPerHost: Int,
        pauseMs: Long,
    ): Download {
        dir.mkdirs()
        // 1.5.3: проверенный пакет из прошлой попытки не качаем заново: установщик мог быть закрыт пользователем,
        // а повторная загрузка 70+ МБ на мобильном интернете часто и выглядит как «зависло на 100%».
        val f = File(dir, meta.file)
        if (f.exists() && (meta.size <= 0 || f.length() == meta.size) && runCatching { sha256Of(f) }.getOrNull() == meta.sha256) {
            Log.i(TAG, "пакет уже скачан и проверен: ${f.name}")
            writeMarker(dir, meta)
            onProgress(100)
            return Download.Ok(f)
        }
        val part = File(dir, "dl.part")
        val tag = File(dir, "dl.part.id")
        if (!part.exists() || runCatching { tag.readText() }.getOrNull() != meta.sha256) {
            part.delete()
            tag.writeText(meta.sha256)
        }
        var reason = Reason.NETWORK
        for (host in hosts) {
            var attempt = 0
            while (attempt < attemptsPerHost) {
                attempt++
                if (cancelled()) return Download.Cancelled
                val before = part.length()
                val r = fetchInto(meta, host, part, onProgress, cancelled)
                if (r == Step.CANCELLED) return Download.Cancelled
                if (r == Step.BAD_SIZE) { resetPart(part, tag, meta); reason = Reason.SIZE; break }
                if (r == Step.HTTP_ERROR) { reason = Reason.NETWORK; break }
                // поток закончился: проверяем, весь ли файл
                val have = part.length()
                if (meta.size > 0 && have < meta.size) {
                    reason = Reason.NETWORK
                    // докачка шла — пробуем ещё раз с того же места, иначе ждём и переходим к следующей попытке/адресу
                    if (have > before) attempt = 0
                    if (cancelled()) return Download.Cancelled
                    sleepQuiet(pauseMs)
                    continue
                }
                if (meta.size > 0 && have != meta.size) { resetPart(part, tag, meta); reason = Reason.SIZE; break }
                if (sha256Of(part) != meta.sha256) { resetPart(part, tag, meta); reason = Reason.DIGEST; break }
                f.delete()
                if (!part.renameTo(f)) { resetPart(part, tag, meta); reason = Reason.NETWORK; break }
                tag.delete()
                writeMarker(dir, meta)
                return Download.Ok(f)
            }
        }
        return Download.Failed(reason)
    }

    /**
     * 1.5.3: запоминает версию скачанного пакета рядом с ним. По этой отметке [cleanupInstalled] удаляет кэш
     * на следующем запуске, уже без обращения к сети.
     */
    private fun writeMarker(dir: File, meta: Meta) {
        runCatching { File(dir, DOWNLOADED_MARKER).writeText(meta.versionCode.toString()) }
            .onFailure { Log.w(TAG, "не удалось запомнить версию пакета: ${it.javaClass.simpleName}") }
    }

    /**
     * 1.5.3: убирает скачанный пакет, когда его версия уже установлена. Проверка идёт при запуске до сети:
     * после успешного обновления 70+ МБ не остаются в кэше навсегда, даже если канал недоступен.
     * Если установленная версия старше отметки, пакет нужен для установки и не трогается.
     */
    fun cleanupInstalled(dir: File, installedCode: Int) {
        val downloaded = runCatching { File(dir, DOWNLOADED_MARKER).readText().trim().toInt() }.getOrNull() ?: return
        if (downloaded > installedCode) return
        Log.i(TAG, "пакет $downloaded уже установлен: удаляю кэш обновлений")
        runCatching { dir.deleteRecursively() }
    }

    private enum class Step { DONE, CANCELLED, BAD_SIZE, HTTP_ERROR }

    /** Один запрос: с начала или с места обрыва (Range). Ошибка сети посреди потока — не ошибка: недокачанное остаётся в [part]. */
    private fun fetchInto(meta: Meta, host: String, part: File, onProgress: (Int) -> Unit, cancelled: () -> Boolean): Step {
        val have = part.length()
        if (meta.size > 0 && have > meta.size) return Step.BAD_SIZE
        if (meta.size > 0 && have == meta.size) return Step.DONE
        var c: HttpURLConnection? = null
        try {
            c = URL("$host${meta.file}?t=${System.currentTimeMillis()}").openConnection() as HttpURLConnection
            c.connectTimeout = 8_000
            c.readTimeout = 20_000
            c.setRequestProperty("Cache-Control", "no-cache")
            if (have > 0) c.setRequestProperty("Range", "bytes=$have-")
            val code = c.responseCode
            Log.i(TAG, "загрузка $host${meta.file} с $have: ответ $code")
            val append = when {
                code == 206 && have > 0 && rangeStart(c.getHeaderField("Content-Range")) == have -> true
                code == 200 -> false
                code == 416 && have > 0 -> return Step.BAD_SIZE       // сервер говорит, что у нас уже больше, чем есть
                else -> return Step.HTTP_ERROR
            }
            // сервер сам называет полный размер файла: не совпал с каналом — это другой файл, а не обрыв (докачивать нечего)
            val declared = if (append) rangeTotal(c.getHeaderField("Content-Range")) else c.contentLengthLong.takeIf { it > 0 }
            if (meta.size > 0 && declared != null && declared != meta.size) return Step.BAD_SIZE
            val total = if (meta.size > 0) meta.size else (c.contentLengthLong.takeIf { it > 0 }?.let { if (append) it + have else it } ?: 0L)
            var done = if (append) have else 0L
            var last = -1
            c.inputStream.use { inp ->
                java.io.FileOutputStream(part, append).use { out ->
                    val buf = ByteArray(65536)
                    while (true) {
                        if (cancelled()) return Step.CANCELLED
                        val n = try { inp.read(buf) } catch (e: java.io.IOException) { Log.i(TAG, "обрыв на $done: ${e.javaClass.simpleName}"); break }
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0 && done > total) return Step.BAD_SIZE
                        if (total > 0) {
                            val p = (done * 100 / total).toInt().coerceIn(0, 100)
                            if (p != last) { last = p; onProgress(p) }
                        }
                    }
                    // файл должен быть полностью записан на диск и закрыт ДО проверки и запуска установщика
                    out.flush()
                    out.fd.sync()
                }
            }
            return Step.DONE
        } catch (e: Exception) {
            Log.i(TAG, "загрузка $host: ${e.javaClass.simpleName}")
            return Step.DONE      // соединение не установилось или порвалось — решит проверка длины (докачка/следующий адрес)
        } finally {
            c?.disconnect()
        }
    }

    private fun rangeStart(h: String?): Long? =
        h?.let { Regex("bytes\\s+(\\d+)-").find(it)?.groupValues?.get(1)?.toLongOrNull() }

    private fun rangeTotal(h: String?): Long? =
        h?.let { Regex("/(\\d+)\\s*$").find(it)?.groupValues?.get(1)?.toLongOrNull() }

    private fun resetPart(part: File, tag: File, meta: Meta) {
        part.delete()
        runCatching { tag.writeText(meta.sha256) }
    }

    private fun sleepQuiet(ms: Long) { if (ms > 0) try { Thread.sleep(ms) } catch (_: InterruptedException) { } }

    fun sha256Of(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { s ->
            val buf = ByteArray(65536)
            while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return hex(md.digest())
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    /**
     * Перед установкой: тот же пакет, версия выше установленной и совпадает с каналом, подпись тем же ключом, что у
     * установленного приложения (иначе Android всё равно откажет, а пользователь потеряет время). null — всё верно,
     * иначе короткая причина для журнала.
     */
    @Suppress("DEPRECATION")
    fun verifyPackage(ctx: Context, file: File, meta: Meta, installedCode: Int): String? {
        val pm = ctx.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val info = pm.getPackageArchiveInfo(file.path, flags) ?: return "файл не читается как APK"
        if (info.packageName != ctx.packageName) return "чужой пакет ${info.packageName}"
        val code = (if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()) % CODE_MOD
        if (code != meta.versionCode.toLong()) return "версия в файле $code не совпала с каналом ${meta.versionCode}"
        if (code <= installedCode) return "версия не выше установленной"
        val mine = certs(pm.getPackageInfo(ctx.packageName, flags))
        val a = archiveCerts(pm, file, info)
        Log.i(TAG, "подпись пакета: ${a.joinToString { it.take(12) }}; установленного: ${mine.joinToString { it.take(12) }}")
        if (a.isEmpty() || a != mine) return "подпись не совпала с установленным приложением"
        return null
    }

    /**
     * 1.7.3: сертификаты СКАЧАННОГО пакета. На Android 9–10 getPackageArchiveInfo(GET_SIGNING_CERTIFICATES) возвращает
     * архив без signingInfo — поэтому 1.5.0–1.7.2 на этих версиях отвергали ЛЮБОЕ обновление («не прошло проверку»).
     * Порядок: signingInfo → старый флаг GET_SIGNATURES → собственный разбор блока подписи APK v2/v3.
     */
    @Suppress("DEPRECATION")
    internal fun archiveCerts(pm: PackageManager, file: File, info: android.content.pm.PackageInfo?): Set<String> {
        certs(info).takeIf { it.isNotEmpty() }?.let { return it }
        runCatching { pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES) }.getOrNull()
            ?.signatures.orEmpty()
            .map { hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }.toSet()
            .takeIf { it.isNotEmpty() }?.let { Log.i(TAG, "подпись архива: через GET_SIGNATURES"); return it }
        return runCatching { signingBlockCerts(file) }.getOrDefault(emptySet())
            .also { if (it.isNotEmpty()) Log.i(TAG, "подпись архива: из блока подписи APK") }
    }

    @Suppress("DEPRECATION")
    private fun certs(info: android.content.pm.PackageInfo?): Set<String> {
        if (info == null) return emptySet()
        val sigs = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
        return sigs.orEmpty().map { hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }.toSet()
    }

    /**
     * SHA-256 сертификата первого подписанта из блока подписи APK (схемы v2 0x7109871a / v3 0xf05368c0), без Android API.
     * Целостность самого файла уже проверена суммой из канала; здесь — только чей это ключ. Пусто — блок не найден.
     */
    internal fun signingBlockCerts(file: File): Set<String> {
        java.io.RandomAccessFile(file, "r").use { f ->
            val len = f.length()
            val tailLen = minOf(len, 65_557L).toInt()
            val tail = ByteArray(tailLen)
            f.seek(len - tailLen); f.readFully(tail)
            var eocd = -1
            for (i in tailLen - 22 downTo 0) {
                if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4b.toByte() && tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()) { eocd = i; break }
            }
            if (eocd < 0) return emptySet()
            val cd = le32(tail, eocd + 16)
            if (cd < 32 || cd > len) return emptySet()
            val foot = ByteArray(24)
            f.seek(cd - 24); f.readFully(foot)
            if (String(foot, 8, 16, Charsets.US_ASCII) != "APK Sig Block 42") return emptySet()
            val size = le64(foot, 0)
            if (size < 24 || size > cd) return emptySet()
            val block = ByteArray((size - 24).toInt())
            f.seek(cd - size - 8 + 8); f.readFully(block)
            var p = 0
            while (p + 12 <= block.size) {
                val l = le64(block, p).toInt()
                val id = le32(block, p + 8).toInt()
                if (l < 4 || p + 8 + l > block.size) return emptySet()
                if (id == 0x7109871a || id == 0xf05368c0.toInt()) {
                    var q = p + 12
                    q += 4                       // длина последовательности подписантов
                    q += 4                       // длина первого подписанта
                    q += 4                       // длина signed data
                    val dl = le32(block, q).toInt(); q += 4 + dl   // дайджесты
                    q += 4                       // длина последовательности сертификатов
                    val c1 = le32(block, q).toInt(); q += 4
                    if (c1 <= 0 || q + c1 > block.size) return emptySet()
                    return setOf(hex(MessageDigest.getInstance("SHA-256").digest(block.copyOfRange(q, q + c1))))
                }
                p += 8 + l
            }
        }
        return emptySet()
    }

    private fun le32(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xff) or ((b[o + 1].toLong() and 0xff) shl 8) or ((b[o + 2].toLong() and 0xff) shl 16) or ((b[o + 3].toLong() and 0xff) shl 24)

    private fun le64(b: ByteArray, o: Int): Long = le32(b, o) or (le32(b, o + 4) shl 32)

    private const val TAG = "ScUpdater"
    internal const val DOWNLOADED_MARKER = "dl.version"
    private const val ATTEMPTS_PER_HOST = 3
    private const val RETRY_PAUSE_MS = 2_500L
    private const val PER_HOST_MS = 4_000L
    private const val MAX_META_CHARS = 16_384
}
