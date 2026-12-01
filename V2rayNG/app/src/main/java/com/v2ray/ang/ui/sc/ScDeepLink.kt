package com.v2ray.ang.ui.sc

import java.net.URI

/**
 * Разбор ссылки входа siberiaconnect://auth?token=… и siberiaconnect://login?c=… (чистая логика — проверяется тестами на JVM).
 * D1 (безопасность): вход по ссылке ВСЕГДА идёт через подтверждение «Войти как …?», в том числе на новой установке без аккаунта:
 * ссылку могли прислать посторонние, и без подтверждения приложение молча входило бы в ЧУЖОЙ аккаунт.
 */
object ScDeepLink {
    private val CODE = Regex("^[A-Za-z0-9_-]{8,64}$")
    private const val SCHEME = "siberiaconnect"
    private val HOSTS = setOf("login", "auth")

    /** Код из ссылки или null: схема и хост фиксированы, код строго из безопасного алфавита нужной длины. Параметр token приоритетнее c. */
    fun parseCode(link: String?): String? {
        if (link.isNullOrBlank() || link.length > 512) return null
        val u = try { URI(link) } catch (e: Exception) { return null }
        if (u.scheme?.lowercase() != SCHEME) return null
        if ((u.host ?: u.rawAuthority)?.lowercase() !in HOSTS) return null
        if (u.rawUserInfo != null) return null
        val params = (u.rawQuery ?: return null).split('&').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }
        val raw = params.firstOrNull { it.first == "token" }?.second ?: params.firstOrNull { it.first == "c" }?.second ?: return null
        return raw.takeIf { CODE.matches(it) }
    }

    /** Адрес кабинета для входа по коду. ВСЕГДА `dl` (с подтверждением); прежнее `dla` (без вопроса) для новой установки отменено. */
    fun homeUrl(primaryHome: String, code: String): String = "$primaryHome&dl=$code"
}
