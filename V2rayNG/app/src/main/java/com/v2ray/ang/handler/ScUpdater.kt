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
    ) {
        val sizeMb: Int get() = (size / 1_048_576L).toInt()
    }

    /** null — ответ некорректен: нет версии, кода или контрольной суммы (без неё пакет не скачиваем). */
    fun parseMeta(text: String): Meta? {
        val j = try { JSONObject(text) } catch (_: Exception) { return null }
        val version = j.optString("version").trim()
        val code = (j.optLong("versionCode", 0L) % CODE_MOD).toInt()
        val sha = j.optString("sha256").trim().lowercase()
        if (version.isEmpty() || code <= 0 || !SHA256.matches(sha)) return null
        val file = j.optString("file").trim().takeIf { FILE_NAME.matches(it) } ?: DEFAULT_FILE
        return Meta(version, code, j.optLong("size", 0L).coerceAtLeast(0L), sha, file, j.optString("notes"))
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
     * Скачивает пакет в [dir] как временный файл и переименовывает его только после проверки размера и SHA-256.
     * Недокачанный, укороченный или с чужой суммой файл удаляется; пробуем следующий адрес.
     */
    fun download(
        meta: Meta,
        dir: File,
        hosts: List<String> = HOSTS,
        onProgress: (Int) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): Download {
        dir.mkdirs()
        val part = File(dir, "dl.part")
        var reason = Reason.NETWORK
        for (host in hosts) {
            if (cancelled()) return cleanCancel(part)
            part.delete()
            try {
                val c = URL("$host${meta.file}?t=${System.currentTimeMillis()}").openConnection() as HttpURLConnection
                c.connectTimeout = 8_000
                c.readTimeout = 20_000
                c.setRequestProperty("Cache-Control", "no-cache")
                try {
                    Log.i(TAG, "загрузка $host${meta.file}: ответ ${c.responseCode}")
                    if (c.responseCode != 200) { reason = Reason.NETWORK; continue }
                    val total = c.contentLengthLong.takeIf { it > 0 } ?: meta.size
                    val md = MessageDigest.getInstance("SHA-256")
                    var done = 0L
                    var last = -1
                    c.inputStream.use { inp ->
                        part.outputStream().use { out ->
                            val buf = ByteArray(65536)
                            while (true) {
                                if (cancelled()) return cleanCancel(part)
                                val n = inp.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                md.update(buf, 0, n)
                                done += n
                                if (total > 0) {
                                    val p = (done * 100 / total).toInt().coerceIn(0, 100)
                                    if (p != last) { last = p; onProgress(p) }
                                }
                            }
                        }
                    }
                    if ((meta.size > 0 && done != meta.size) || (total > 0 && done != total)) {
                        part.delete(); reason = Reason.SIZE; continue
                    }
                    if (hex(md.digest()) != meta.sha256) { part.delete(); reason = Reason.DIGEST; continue }
                } finally {
                    c.disconnect()
                }
                val f = File(dir, meta.file)
                f.delete()
                if (!part.renameTo(f)) { part.delete(); reason = Reason.NETWORK; continue }
                return Download.Ok(f)
            } catch (_: Exception) {
                part.delete(); reason = Reason.NETWORK
            }
        }
        return Download.Failed(reason)
    }

    private fun cleanCancel(part: File): Download { part.delete(); return Download.Cancelled }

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
        val mine = pm.getPackageInfo(ctx.packageName, flags)
        val a = certs(info)
        val b = certs(mine)
        if (a.isEmpty() || a != b) return "подпись не совпала с установленным приложением"
        return null
    }

    @Suppress("DEPRECATION")
    private fun certs(info: android.content.pm.PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
        return sigs.orEmpty().map { hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }.toSet()
    }

    private const val TAG = "ScUpdater"
    private const val PER_HOST_MS = 4_000L
    private const val MAX_META_CHARS = 16_384
}
