package com.v2ray.ang.ui.sc

import java.net.URI

/**
 * Политика доверия к содержимому WebView (мост SCNative отдаёт ключ подписки, идентификатор устройства, управление VPN).
 * Чистая логика без Android-классов — проверяется тестами на JVM. Принцип: мост доступен ТОЛЬКО странице, чей фактический
 * адрес — https и точно совпадает с одним из наших серверов; всё остальное — не доверяется.
 */
object ScWebPolicy {
    /** Служебный адрес, который приложение само обслуживает из APK (ролики волка); сети он не касается. */
    const val ASSET_HOST = "sc-assets.local"

    /** Схемы, которые разрешено передавать внешним приложениям из страницы. */
    private val EXTERNAL_SCHEMES = setOf("https", "http", "tg", "mailto", "market")

    /** Вид запроса «документ во фрейме»: Chromium ставит такой Accept у навигаций (включая iframe), у скриптов/картинок/XHR его нет. */
    private val SUBFRAME_DESTS = setOf("iframe", "frame", "embed", "object", "fencedframe")

    private data class Parsed(val scheme: String, val authority: String)

    private fun parse(url: String?): Parsed? {
        if (url.isNullOrBlank() || url.length > 4096) return null
        val u = try { URI(url) } catch (e: Exception) { return null }
        val scheme = u.scheme?.lowercase() ?: return null
        val auth = u.rawAuthority ?: return null
        if (u.rawUserInfo != null) return null                 // https://наш@чужой — не наш
        return Parsed(scheme, auth)
    }

    /** Доверенная страница для моста: https и authority (хост[:порт]) ТОЧНО совпадает с нашим; регистр хоста не нормализуем — чужое не пропускаем. */
    fun isTrustedPage(url: String?, authorities: Collection<String>): Boolean {
        val p = parse(url) ?: return false
        return p.scheme == "https" && p.authority in authorities
    }

    /** Можно ли открыть адрес внутри WebView (навигация): только доверенные страницы. */
    fun isTrustedNavigation(url: String?, authorities: Collection<String>): Boolean = isTrustedPage(url, authorities)

    /** Свои сервисные адреса приложения (ролики из APK): https + служебный хост. */
    fun isOwnAssetUrl(url: String?): Boolean { val p = parse(url) ?: return false; return p.scheme == "https" && p.authority == ASSET_HOST }

    /** Передача адреса другому приложению: только безопасные схемы (без file:, content:, intent:, javascript: и т. п.). */
    fun isExternalAllowed(url: String?): Boolean {
        if (url.isNullOrBlank() || url.length > 4096) return false
        val scheme = try { URI(url).scheme?.lowercase() } catch (e: Exception) { null } ?: return false      // mailto: не имеет authority
        return scheme in EXTERNAL_SCHEMES
    }

    /** Это запрос документа в фрейме (не главная навигация и не ресурс)? Эвристика по заголовкам — на устройстве не проверена. */
    fun isSubframeDocument(isMainFrame: Boolean, accept: String?, secFetchDest: String?): Boolean {
        if (isMainFrame) return false
        if (secFetchDest != null && secFetchDest.lowercase() in SUBFRAME_DESTS) return true
        return accept != null && accept.contains("application/xhtml+xml", ignoreCase = true)
    }

    /** Блокировать ли запрос: документ во фрейме с чужого адреса (защита от чужого iframe внутри нашей страницы). */
    fun shouldBlockFrameRequest(url: String?, isMainFrame: Boolean, accept: String?, secFetchDest: String?, authorities: Collection<String>): Boolean =
        isSubframeDocument(isMainFrame, accept, secFetchDest) && !isTrustedPage(url, authorities) && !isOwnAssetUrl(url)
}
