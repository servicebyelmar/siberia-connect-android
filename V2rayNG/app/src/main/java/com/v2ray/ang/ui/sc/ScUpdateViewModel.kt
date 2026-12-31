package com.v2ray.ang.ui.sc

import android.app.Application
import android.os.Build
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.ScUpdater
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/** Required (1.7.2) — обновление обязательное, а установщик закрыли без установки: ждём «Установить» или «Скачать в браузере». */
enum class UpdatePhase { Hidden, Checking, Available, Downloading, NeedPermission, InstallerOpen, Required, Failed }

enum class UpdateError { Network, Corrupt, Rejected, InstallerMissing }

data class ScUpdateUiState(
    val phase: UpdatePhase = UpdatePhase.Hidden,
    val version: String = "",
    val progress: Int = 0,
    val notes: String = "",
    val error: UpdateError? = null,
    /** 1.7.2: версия ниже минимальной из канала — без «Позже» и «Продолжить». */
    val forced: Boolean = false,
    /** Короткая техническая причина сбоя для отчёта в поддержку (в интерфейсе не показывается). */
    val detail: String = "",
)

/** Что активность должна сделать сама (нужны системные вызовы). */
sealed interface ScUpdateEffect {
    data class Install(val file: File) : ScUpdateEffect
    data object OpenInstallSettings : ScUpdateEffect
    /** 1.7.2: запасной путь — скачать APK системным браузером/загрузчиком (докачивает сам) и поставить вручную. */
    data class OpenBrowser(val url: String) : ScUpdateEffect
    /** «Сообщить об ошибке»: текст диагностики в буфер обмена и чат @SibirHelpBot с кодом сбоя в `?start=`. */
    data class Report(val url: String, val clipboard: String) : ScUpdateEffect
}

/** Сеть, файлы и пакетный менеджер — за интерфейсом, чтобы порядок шагов проверялся тестами без устройства. */
interface ScUpdateBackend {
    val installedCode: Int
    fun fetch(budgetMs: Long): ScUpdater.Meta?
    fun download(meta: ScUpdater.Meta, onProgress: (Int) -> Unit, cancelled: () -> Boolean): ScUpdater.Download
    fun verify(file: File, meta: ScUpdater.Meta): String?
    fun canInstall(): Boolean
    fun cleanup()
    fun cleanupInstalled()
    fun discard(file: File)
}

/**
 * 1.5.0: проверка обновления при запуске (на заставке) и в фоне.
 * Порядок: проверка канала (не дольше [GATE_BUDGET_MS]) → если версия выше, скачиваем и проверяем пакет → штатный установщик Android.
 * «Позже», ошибка или отмена установки запоминаются на весь сеанс: ту же версию в этом запуске повторно не предлагаем.
 * 1.7.2: скачанный и проверенный пакет НЕ удаляется ни при «Позже», ни при отмене установки — в следующий раз установщик откроется
 * сразу, без повторной загрузки 75 МБ (файлы убирает [ScUpdateBackend.cleanup], когда версия уже установлена). Недокачанный файл
 * докачивается. Если в канале есть `min` и установленная версия ниже — обновление обязательное: «Позже» нет, вместо выхода в
 * приложение — «Установить» / «Повторить» и «Скачать в браузере».
 */
class ScUpdateViewModel internal constructor(
    app: Application,
    private val backend: ScUpdateBackend,
    private val io: CoroutineDispatcher,
    private val offerFirst: Boolean = false,
    private val clock: () -> Long,
) : AndroidViewModel(app) {

    constructor(app: Application) : this(app, RealBackend(app), Dispatchers.IO, offerFirst = true, clock = System::currentTimeMillis)

    private val _state = MutableStateFlow(ScUpdateUiState())
    val state: StateFlow<ScUpdateUiState> = _state.asStateFlow()

    private val _effects = Channel<ScUpdateEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    private var job: Job? = null
    private var declinedCode = 0
    private var pendingFile: File? = null
    private var currentCode = 0
    private var currentInstalled = 0
    private var currentForced = false
    private var lastTryAt = 0L
    private var lastOkAt = 0L
    private var gateDone = false

    /** Запуск приложения: заставка «Проверяю обновления», не дольше бюджета; одно обращение за сеанс. */
    fun gate() {
        if (gateDone) return
        gateDone = true
        run(showChecking = true, budgetMs = GATE_BUDGET_MS, manual = false)
    }

    /** Фоновая проверка (возврат в приложение, включили VPN): без заставки, пока обновления нет. */
    fun check() {
        val now = clock()
        if (now - lastOkAt < OK_INTERVAL_MS || now - lastTryAt < RETRY_INTERVAL_MS) return
        run(showChecking = false, budgetMs = BACKGROUND_BUDGET_MS, manual = false)
    }

    /** Нажали «Проверить обновление» в кабинете: показываем и ту версию, от которой отказывались. */
    fun manual() = run(showChecking = false, budgetMs = BACKGROUND_BUDGET_MS, manual = true)

    /** Нажали «Обновить» в блокирующем окне: начинаем загрузку и установку. */
    fun accept() {
        if (_state.value.phase != UpdatePhase.Available) return
        hide()
        run(showChecking = false, budgetMs = BACKGROUND_BUDGET_MS, manual = true)
    }

    private fun run(showChecking: Boolean, budgetMs: Long, manual: Boolean) {
        if (job?.isActive == true || _state.value.phase != UpdatePhase.Hidden) return
        lastTryAt = clock()
        job = viewModelScope.launch(io) {
            if (showChecking) _state.value = ScUpdateUiState(UpdatePhase.Checking)
            // сначала убираем пакет, который уже установлен, — даже если сеть недоступна
            backend.cleanupInstalled()
            val meta = backend.fetch(budgetMs)
            if (meta == null) { hide(); return@launch }
            lastOkAt = clock()
            currentInstalled = backend.installedCode
            Log.i("ScUpdater", "версия: установлено $currentInstalled, в канале ${meta.versionCode}, отказ в сеансе $declinedCode")
            if (!ScUpdater.isNewer(meta, currentInstalled)) { backend.cleanup(); hide(); return@launch }
            val forced = ScUpdater.isForced(meta, currentInstalled)
            if (!manual && !forced && meta.versionCode == declinedCode) { hide(); return@launch }
            currentCode = meta.versionCode
            currentForced = forced
            if (offerFirst && !manual && !forced) {
                _state.value = ScUpdateUiState(UpdatePhase.Available, version = meta.version, notes = meta.notes, forced = forced)
                return@launch
            }
            _state.value = ScUpdateUiState(UpdatePhase.Downloading, version = meta.version, notes = meta.notes, forced = forced)
            when (val r = backend.download(meta, { p -> _state.update { it.copy(progress = p) } }, { !isActive })) {
                is ScUpdater.Download.Cancelled -> hide()
                is ScUpdater.Download.Failed -> fail(
                    meta.versionCode,
                    if (r.reason == ScUpdater.Reason.NETWORK) UpdateError.Network else UpdateError.Corrupt,
                    "download: ${r.reason.name}",
                )
                is ScUpdater.Download.Ok -> {
                    // «Позже» мог нажаться, пока шла блокирующая загрузка: после отмены установщик не открываем
                    if (!isActive || _state.value.phase != UpdatePhase.Downloading) return@launch
                    // проверка пакета не должна оставить экран на «100%»: любая ошибка — сообщение, а не зависание
                    val why = runCatching { backend.verify(r.file, meta) }
                        .onFailure { runCatching { LogUtil.e("ScUpdater", "проверка пакета: ${it.javaClass.simpleName}", it) } }
                        .getOrElse { "проверка пакета не удалась: ${it.javaClass.simpleName}" }
                    if (why != null) {
                        backend.discard(r.file)
                        fail(meta.versionCode, UpdateError.Rejected, "verify: $why")
                    } else {
                        pendingFile = r.file
                        install(r.file)
                    }
                }
            }
        }
    }

    private fun install(file: File) {
        if (!backend.canInstall()) {
            _state.update { it.copy(phase = UpdatePhase.NeedPermission) }
            _effects.trySend(ScUpdateEffect.OpenInstallSettings)
            return
        }
        _state.update { it.copy(phase = UpdatePhase.InstallerOpen, progress = 100) }
        _effects.trySend(ScUpdateEffect.Install(file))
    }

    /**
     * «Позже» (или закрыли окно): скачивание прерывается, эту версию в этом сеансе не предлагаем. Недокачанное и скачанное
     * остаётся на диске — в следующий раз докачаем или сразу откроем установщик. При обязательном обновлении «Позже» нет.
     */
    fun later() {
        if (_state.value.phase == UpdatePhase.Hidden || currentForced) return
        job?.cancel()
        if (currentCode > 0) declinedCode = currentCode
        pendingFile = null
        hide()
    }

    /** Системный установщик не открылся. */
    fun installerFailed() {
        if (currentCode > 0 && !currentForced) declinedCode = currentCode
        _state.value = ScUpdateUiState(
            UpdatePhase.Failed,
            error = UpdateError.InstallerMissing,
            forced = currentForced,
            detail = "installer: not opened",
        )
    }

    /**
     * «Установить» / «Повторить» (обязательное обновление): пакет уже скачан — сразу открываем установщик, иначе качаем заново
     * (с места обрыва).
     */
    fun retry() {
        val f = pendingFile
        if (f != null && f.exists()) { install(f); return }
        job?.cancel()
        hide()
        run(showChecking = true, budgetMs = BACKGROUND_BUDGET_MS, manual = true)
    }

    /** «Скачать в браузере»: запасной путь, если установщик внутри приложения не справляется. */
    fun openBrowser() {
        _effects.trySend(ScUpdateEffect.OpenBrowser(ScUpdater.HOSTS.first() + ScUpdater.DEFAULT_FILE))
    }

    /**
     * «Сообщить об ошибке» (фазы Failed и Required): открыть @SibirHelpBot с компактным кодом сбоя в `?start=`,
     * а расширенную диагностику положить в буфер обмена — пользователь вставит её в чат, если захочет.
     * Поддержка не зависит от нашего домена и входа: сломанным может быть как раз сервер обновлений.
     */
    fun report() {
        val st = _state.value
        if (st.phase != UpdatePhase.Failed && st.phase != UpdatePhase.Required) return
        val error = st.error ?: UpdateError.InstallerMissing
        val forced = st.forced || st.phase == UpdatePhase.Required
        val payload = ScUpdateReport.payload(currentInstalled, currentCode, error, forced, Build.VERSION.SDK_INT, Build.MODEL)
        val target = st.version.ifEmpty { "—" }
        viewModelScope.launch(io) {
            val app = getApplication<Application>()
            val lines = mutableListOf(app.getString(R.string.sc_upd_report_title))
            lines += app.getString(R.string.sc_upd_report_ver, BuildConfig.VERSION_NAME, currentInstalled, target, currentCode)
            if (forced) lines += app.getString(R.string.sc_upd_report_forced)
            val err = app.getString(if (st.phase == UpdatePhase.Required) R.string.sc_upd_report_closed else errorText(st.error))
            lines += app.getString(R.string.sc_upd_report_err, err)
            if (st.detail.isNotBlank()) lines += app.getString(R.string.sc_upd_report_detail, st.detail)
            lines += app.getString(
                R.string.sc_upd_report_device,
                Build.MANUFACTURER,
                Build.MODEL,
                Build.VERSION.RELEASE ?: "?",
                Build.VERSION.SDK_INT,
            )
            val freeMb = runCatching { app.cacheDir.usableSpace / (1024L * 1024L) }.getOrDefault(0L)
            lines += app.getString(R.string.sc_upd_report_free, freeMb)
            _effects.trySend(ScUpdateEffect.Report(ScUpdateReport.url(payload), lines.joinToString("\n")))
        }
    }

    private fun errorText(error: UpdateError?): Int = when (error) {
        UpdateError.Corrupt -> R.string.sc_upd_err_corrupt
        UpdateError.Rejected -> R.string.sc_upd_err_rejected
        UpdateError.InstallerMissing -> R.string.sc_upd_err_installer
        else -> R.string.sc_upd_err_network
    }

    /** Вернулись в приложение: из установщика (отмена) или из настроек (разрешение). */
    fun onResumed() {
        when (_state.value.phase) {
            UpdatePhase.InstallerOpen -> {
                // дошли до сюда — установка отменена или не удалась. Файл НЕ удаляем: системный установщик мог ещё читать его,
                // а в следующий раз он пригодится без повторной загрузки.
                if (currentForced) { _state.update { it.copy(phase = UpdatePhase.Required) }; return }
                if (currentCode > 0) declinedCode = currentCode
                pendingFile = null
                hide()
            }
            UpdatePhase.NeedPermission -> {
                val f = pendingFile
                if (f != null && f.exists() && backend.canInstall()) install(f)
                else if (currentForced) _state.update { it.copy(phase = UpdatePhase.Required) }
                else {
                    if (currentCode > 0) declinedCode = currentCode
                    hide()
                }
            }
            else -> Unit
        }
    }

    /** Закрыли сообщение об ошибке. */
    fun dismissError() {
        if (_state.value.phase == UpdatePhase.Failed && !_state.value.forced) hide()
    }

    private fun fail(code: Int, e: UpdateError, detail: String = "") {
        // 1.7.3: пакет отвергнут проверкой — это ошибка нашей стороны (битый релиз, особенность Android), а не пользователя:
        // даже при обязательном обновлении не запираем его на экране «Повторить», а даём «Продолжить» в текущую версию.
        val forced = currentForced && e != UpdateError.Rejected
        if (!forced) declinedCode = code
        _state.value = ScUpdateUiState(UpdatePhase.Failed, error = e, forced = forced, detail = detail)
    }

    private fun hide() {
        _state.value = ScUpdateUiState()
    }

    private class RealBackend(private val app: Application) : ScUpdateBackend {
        // реальный versionCode установленного пакета (с префиксом ABI) приводим к единицам канала: 4000798 → 798
        override val installedCode: Int get() = ScUpdater.normalizeInstalled(
            runCatching { app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode }.getOrDefault(BuildConfig.VERSION_CODE.toLong())
        )
        private val dir get() = File(app.cacheDir, "updates")
        override fun fetch(budgetMs: Long) =
            ScUpdater.fetchMeta(budgetMs)?.let { ScUpdater.forDevice(it, android.os.Build.SUPPORTED_ABIS.firstOrNull()) }
        override fun download(meta: ScUpdater.Meta, onProgress: (Int) -> Unit, cancelled: () -> Boolean) =
            ScUpdater.download(meta, dir, onProgress = onProgress, cancelled = cancelled)
        override fun verify(file: File, meta: ScUpdater.Meta) = ScUpdater.verifyPackage(app, file, meta, installedCode)
        override fun canInstall() =
            android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O || app.packageManager.canRequestPackageInstalls()
        override fun cleanup() { runCatching { dir.deleteRecursively(); File(app.cacheDir, "upd").deleteRecursively() } }
        override fun cleanupInstalled() = ScUpdater.cleanupInstalled(dir, installedCode)
        override fun discard(file: File) { runCatching { file.delete() } }
    }

    companion object {
        const val GATE_BUDGET_MS = 6_000L
        private const val BACKGROUND_BUDGET_MS = 8_000L
        private const val OK_INTERVAL_MS = 30 * 60_000L
        private const val RETRY_INTERVAL_MS = 2 * 60_000L
    }
}
