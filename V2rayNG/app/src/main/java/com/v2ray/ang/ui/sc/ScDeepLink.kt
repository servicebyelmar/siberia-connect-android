package com.v2ray.ang.ui.sc

import android.net.Uri

/**
 * Ссылка входа `siberiaconnect://auth?token=…` (и её вариант `…://login?c=…`).
 *
 * Разбор вынесен из Activity: это единственное место, где токен приходит от чужого приложения,
 * поэтому формат проверяется до любой работы с ним, а тест покрывает все ветки.
 */
object ScDeepLink {
    private const val SCHEME = "siberiaconnect"
    private val HOSTS = setOf("auth", "login")

    /**
     * Формат токена сервера: URL-safe base64 (secrets.token_urlsafe). Границы нарочно широкие —
     * длина токенов менялась между версиями сервера, а окончательно решает сервер в [ScAccount.probe].
     */
    private val TOKEN = Regex("^[A-Za-z0-9_-]{8,100}$")

    /** Похоже на серверный токен? */
    fun isToken(value: String): Boolean = TOKEN.matches(value)

    /** Токен из ссылки или null, если ссылка не наша либо токен не похож на серверный. */
    fun parse(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val u = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        if (u.scheme != SCHEME || u.host !in HOSTS) return null
        val t = u.getQueryParameter("token") ?: u.getQueryParameter("c") ?: return null
        return t.takeIf { isToken(it) }
    }
}
