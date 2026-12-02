package com.v2ray.ang.ui.sc

import android.content.SharedPreferences
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Резервная копия и восстановление на другом устройстве (модель на JVM): правила применяются к макету каталога данных приложения;
 * восстановленный набор не содержит ни токена, ни ссылки подписки, ни секретов, но сохраняет настройки.
 * НЕ заменяет проверку `bmgr`/переноса устройства на реальном телефоне (матрица T16).
 */
class ScBackupRulesTest {
    private enum class K { SECRET, SETTING, BULK }
    private data class F(val domain: String, val path: String, val kind: K, val what: String)

    // Макет каталога данных (по инвентаризации исходников, отчёт 24). Новое хранилище, которого нет в макете, роняет охранный тест ниже.
    private val LAYOUT = listOf(
        F("sharedpref", "sc_secure.xml", K.SECRET, "токен сессии auth_token, ключ подписки vpn_key, inst_secret, device_uuid"),
        F("sharedpref", "sc_app.xml", K.SETTING, "split_mode, ru_direct, apps_user, since… (секреты из MOVED удаляются при миграции)"),
        F("sharedpref", "sc_netrules.xml", K.SETTING, "кеш правил обхода"),
        F("sharedpref", "sc_dns.xml", K.SETTING, "настройки DNS"),
        F("file", "mmkv/MAIN", K.SECRET, "список серверов и выбранный сервер"), F("file", "mmkv/MAIN.crc", K.SECRET, ""),
        F("file", "mmkv/SERVER_RAW", K.SECRET, "конфиги узлов (UUID, параметры подключения)"), F("file", "mmkv/SERVER_RAW.crc", K.SECRET, ""),
        F("file", "mmkv/PROFILE_FULL_CONFIG", K.SECRET, "полные конфиги"), F("file", "mmkv/PROFILE_FULL_CONFIG.crc", K.SECRET, ""),
        F("file", "mmkv/SERVER_AFF", K.SECRET, "метаданные серверов"), F("file", "mmkv/SERVER_AFF.crc", K.SECRET, ""),
        F("file", "mmkv/SUB", K.SECRET, "ссылки подписок"), F("file", "mmkv/SUB.crc", K.SECRET, ""),
        F("file", "mmkv/sc_cmd_auth", K.SECRET, "секрет команд"), F("file", "mmkv/sc_cmd_auth.crc", K.SECRET, ""),
        F("file", "mmkv/sc_stop_marks", K.SECRET, "метки остановки"), F("file", "mmkv/sc_stop_marks.crc", K.SECRET, ""),
        F("file", "mmkv/SETTING", K.SETTING, "настройки приложения (автозапуск, маршрутизация, DNS)"), F("file", "mmkv/SETTING.crc", K.SETTING, ""),
        F("file", "mmkv/ASSET", K.SETTING, "служебные данные геобаз"), F("file", "mmkv/ASSET.crc", K.SETTING, ""),
        F("file", "sc_cmd_auth.lock", K.SECRET, "файл блокировки секрета"),
        F("root", "app_webview/Default/Local Storage/leveldb/000003.log", K.SECRET, "localStorage: sc_tok (токен сессии), sc_sub (ссылка подписки), sc_gdid, sc_hw"),
        F("root", "app_webview/Default/Cookies", K.SECRET, "cookie кабинета"),
        F("root", "app_webview/Default/IndexedDB/x", K.SECRET, "данные страницы"),
        F("root", "app_assets/geoip.dat", K.BULK, "геобаза ≈23 МБ (скачивается заново)"), F("root", "app_assets/geosite.dat", K.BULK, "геобаза ≈2,3 МБ"),
    )

    private fun file(vararg c: String): File = c.map { File(it) }.first { it.exists() }
    private fun res(name: String) = file("src/main/res/xml/$name", "app/src/main/res/xml/$name")
    private fun src(rel: String) = file("src/main/java/com/v2ray/ang/$rel", "app/src/main/java/com/v2ray/ang/$rel").readText()

    private fun excludes(f: File, section: String?): Set<Pair<String, String>> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f)
        val root = if (section == null) doc.documentElement else (doc.getElementsByTagName(section).item(0) as Element)
        val n = root.getElementsByTagName("exclude"); return (0 until n.length).map { (n.item(it) as Element).let { e -> e.getAttribute("domain") to e.getAttribute("path") } }.toSet()
    }
    private fun isExcluded(rules: Set<Pair<String, String>>, f: F) = rules.any { (d, p) -> d == f.domain && (f.path == p || f.path.startsWith("$p/")) }

    private val CLOUD get() = excludes(res("sc_data_extraction_rules.xml"), "cloud-backup")
    private val TRANSFER get() = excludes(res("sc_data_extraction_rules.xml"), "device-transfer")
    private val LEGACY get() = excludes(res("sc_backup_rules.xml"), null)

    @Test fun allThreePaths_haveIdenticalRules() { assertEquals(CLOUD, TRANSFER); assertEquals(CLOUD, LEGACY) }

    @Test fun bulkGeoAssets_areExcluded_soTheBackupFitsTheAutoBackupQuota() {
        // Прогон на эмуляторе: копия ≈26 МБ → «Size quota exceeded», резервная копия не создаётся вообще. Геобазы исключены во всех трёх путях.
        for ((name, rules) in listOf("облачная копия" to CLOUD, "перенос устройства" to TRANSFER, "Android 6–11" to LEGACY)) {
            val inBackup = LAYOUT.filter { it.kind == K.BULK && !isExcluded(rules, it) }
            assertTrue(inBackup.isEmpty(), "$name: крупные файлы попали в копию: ${inBackup.map { it.path }}")
        }
    }

    @Test fun restoreOnAnotherDevice_carriesNoSecretsAndKeepsSettings() {
        for ((name, rules) in listOf("облачная копия (Android 12+)" to CLOUD, "перенос устройства" to TRANSFER, "Android 6–11" to LEGACY)) {
            val restored = LAYOUT.filter { !isExcluded(rules, it) }
            val leaked = restored.filter { it.kind == K.SECRET }
            assertTrue(leaked.isEmpty(), "$name: в восстановленный набор попали секреты: ${leaked.map { it.domain + ":" + it.path }}")
            val kept = LAYOUT.filter { it.kind == K.SETTING }
            val lost = kept.filter { isExcluded(rules, it) }
            assertTrue(lost.isEmpty(), "$name: потеряны нужные настройки: ${lost.map { it.path }}")
        }
    }

    // Нет данных входа в восстановленном приложении: модель «после восстановления остались только сохранённые настройки»
    private class MapPrefs(val m: MutableMap<String, Any?> = mutableMapOf()) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = m
        override fun getString(k: String, d: String?) = (m[k] as? String) ?: d
        override fun getStringSet(k: String, d: MutableSet<String>?) = d
        override fun getInt(k: String, d: Int) = (m[k] as? Int) ?: d
        override fun getLong(k: String, d: Long) = (m[k] as? Long) ?: d
        override fun getFloat(k: String, d: Float) = d
        override fun getBoolean(k: String, d: Boolean) = (m[k] as? Boolean) ?: d
        override fun contains(k: String) = m.containsKey(k)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putString(k: String, v: String?) = apply { m[k] = v }
            override fun putStringSet(k: String, v: MutableSet<String>?) = this
            override fun putInt(k: String, v: Int) = apply { m[k] = v }
            override fun putLong(k: String, v: Long) = apply { m[k] = v }
            override fun putFloat(k: String, v: Float) = this
            override fun putBoolean(k: String, v: Boolean) = apply { m[k] = v }
            override fun remove(k: String) = apply { m.remove(k) }
            override fun clear() = apply { m.clear() }
            override fun commit() = true
            override fun apply() {}
        }
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    @Test fun authorizationSessionIsNotTransferred_butSettingsAre() {
        val restoredSecure = LAYOUT.any { it.path == "sc_secure.xml" && !isExcluded(CLOUD, it) }
        val restoredWebview = LAYOUT.any { it.path.startsWith("app_webview") && !isExcluded(CLOUD, it) }
        assertFalse(restoredSecure || restoredWebview, "ни зашифрованный файл входа, ни localStorage WebView не восстанавливаются")
        // «Старое устройство»: вошедший аккаунт. «Новое после восстановления»: только sc_app.xml с настройками.
        val old = MapPrefs(mutableMapOf("auth_token" to "SESSION-TOKEN", "split_mode" to "smart", "ru_direct" to true))
        assertEquals("SESSION-TOKEN", ScAccount(old) { "d" }.token)
        val restored = MapPrefs(mutableMapOf<String, Any?>("split_mode" to old.getString("split_mode", null), "ru_direct" to old.getBoolean("ru_direct", false)))   // только то, что правила оставляют
        val acc = ScAccount(restored) { "d-new" }
        assertEquals("", acc.token, "токен сессии не должен оказаться на новом устройстве")
        assertTrue(acc.replaceable && acc.needsAutoRegister(false), "на новом устройстве приложение запросит вход/зарегистрирует новый пробный аккаунт — как чистая установка")
        assertEquals("smart", restored.getString("split_mode", null)); assertEquals(true, restored.getBoolean("ru_direct", false))     // настройки сохранены
    }

    // Охранный тест: любое новое хранилище в коде должно быть классифицировано (секрет/настройка), иначе тест падает
    @Test fun everyStorageInSourcesIsClassified() {
        val known = setOf("sc_app", "sc_dns", "sc_netrules", "sc_secure", "MAIN", "PROFILE_FULL_CONFIG", "SERVER_RAW", "SERVER_AFF", "SUB", "ASSET", "SETTING", "sc_cmd_auth", "sc_stop_marks", "__default_subscription__")
        val root = file("src/main/java/com/v2ray/ang", "app/src/main/java/com/v2ray/ang")
        val found = mutableSetOf<String>()
        root.walkTopDown().filter { it.extension == "kt" }.forEach { f ->
            val t = f.readText()
            Regex("getSharedPreferences\\(\\s*\"([A-Za-z_0-9]+)\"").findAll(t).forEach { found += it.groupValues[1] }
            Regex("mmkvWithID\\(\\s*\"([A-Za-z_0-9]+)\"").findAll(t).forEach { found += it.groupValues[1] }
            Regex("ID_[A-Z_]+\\s*=\\s*\"([A-Za-z_0-9]+)\"").findAll(t).forEach { found += it.groupValues[1] }
            Regex("private const val (?:FILE|PREFS) = \"([A-Za-z_0-9]+)\"").findAll(t).forEach { found += it.groupValues[1] }
        }
        val interesting = found.filter { it.startsWith("sc_") || it.uppercase() == it }
        val unknown = interesting - known - setOf("ID_AFTER_TEST")
        assertTrue(unknown.filterNot { it == "pref_auto_remove_invalid_after_test" }.isEmpty(), "новое хранилище без классификации: $unknown — добавьте в макет и правила резервного копирования")
        assertTrue(found.containsAll(setOf("sc_app", "sc_secure", "SUB", "SETTING")), "сканер не нашёл базовые хранилища: $found")
    }
}
