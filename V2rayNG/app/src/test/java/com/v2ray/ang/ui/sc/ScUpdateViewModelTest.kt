package com.v2ray.ang.ui.sc

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.v2ray.ang.handler.ScUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Порядок обновления при запуске: нет сети / нет обновления → сразу открываем приложение; есть → скачивание, проверка пакета,
 * системный установщик; «Позже», ошибка и отмена установки не приводят к повторному предложению в том же сеансе.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScUpdateViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private var now = 1_700_000_000_000L

    private class Fake : ScUpdateBackend {
        override var installedCode = 796
        var meta: ScUpdater.Meta? = null
        var fetchCalls = 0
        var downloadCalls = 0
        var downloadResult: ScUpdater.Download = ScUpdater.Download.Ok(File("SiberiaConnect-1.5.0.apk"))
        var onDownload: () -> Unit = {}
        var verifyResult: String? = null
        var verifyError: RuntimeException? = null
        var canInstall = true
        var discarded = 0
        var cleaned = 0
        var staleCleaned = 0
        override fun fetch(budgetMs: Long): ScUpdater.Meta? { fetchCalls++; return meta }
        override fun download(meta: ScUpdater.Meta, onProgress: (Int) -> Unit, cancelled: () -> Boolean): ScUpdater.Download {
            downloadCalls++
            onProgress(50)
            onDownload()
            return if (cancelled()) ScUpdater.Download.Cancelled else downloadResult
        }
        override fun verify(file: File, meta: ScUpdater.Meta) = verifyError?.let { throw it } ?: verifyResult
        override fun canInstall() = canInstall
        override fun cleanup() { cleaned++ }
        override fun cleanupInstalled() { staleCleaned++ }
        override fun discard(file: File) { discarded++ }
    }

    private lateinit var fake: Fake
    private val effects = mutableListOf<ScUpdateEffect>()

    private fun meta(code: Int = 797, min: Int = 0) = ScUpdater.Meta("1.5.0", code, 70_000_000L, "a".repeat(64), "SiberiaConnect-1.5.0.apk", "notes", min)

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        fake = Fake().also { it.meta = meta() }
        effects.clear()
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun vm(): ScUpdateViewModel {
        val v = ScUpdateViewModel(ApplicationProvider.getApplicationContext<Application>(), fake, dispatcher) { now }
        CoroutineScope(dispatcher).launch { v.effects.collect { effects.add(it) } }
        return v
    }

    private fun idle() = dispatcher.scheduler.advanceUntilIdle()

    @Test
    fun noInternet_opensAppAtOnce() {
        fake.meta = null
        val v = vm()
        v.gate(); idle()
        assertEquals(UpdatePhase.Hidden, v.state.value.phase)
        assertEquals(0, fake.downloadCalls)
        assertTrue(effects.isEmpty())
    }

    @Test
    fun upToDate_opensAppWithoutNotice_andCleansOldFiles() {
        fake.installedCode = 797
        val v = vm()
        v.gate(); idle()
        assertEquals(UpdatePhase.Hidden, v.state.value.phase)
        assertEquals(0, fake.downloadCalls)
        assertEquals(1, fake.cleaned)
    }

    @Test
    fun offlineStart_cleansPackageThatIsAlreadyInstalled() {
        fake.meta = null
        val v = vm()
        v.gate(); idle()
        // очистка не зависит от доступности канала: после успешного обновления кэш убирается и офлайн
        assertEquals(1, fake.staleCleaned)
        assertEquals(UpdatePhase.Hidden, v.state.value.phase)
    }

    @Test
    fun newerVersion_downloadsVerifiesAndOpensInstaller() {
        val v = vm()
        v.gate(); idle()
        assertEquals(UpdatePhase.InstallerOpen, v.state.value.phase)
        assertEquals("1.5.0", v.state.value.version)
        assertEquals(1, effects.filterIsInstance<ScUpdateEffect.Install>().size)
    }

    @Test
    fun gateRunsOncePerSession() {
        fake.meta = null
        val v = vm()
        v.gate(); idle()
        v.gate(); idle()
        assertEquals(1, fake.fetchCalls)
    }

    @Test
    fun later_duringDownload_cancelsAndDoesNotOfferSameVersionAgain() {
        val v = vm()
        fake.onDownload = { v.later() }
        v.gate(); idle()
        assertEquals(UpdatePhase.Hidden, v.state.value.phase)
        assertTrue(effects.isEmpty())
        // фоновая проверка позже в этом же сеансе — та же версия не предлагается
        now += 31 * 60_000L
        fake.onDownload = {}
        v.check(); idle()
        assertEquals(1, fake.downloadCalls)
        assertEquals(UpdatePhase.Hidden, v.state.value.phase)
    }

    @Test
    fun manualCheck_offersDeclinedVersionAgain() {
        val v = vm()
        fake.onDownload = { v.later() }
        v.gate(); idle()
        fake.onDownload = {}
        v.manual(); idle()
        assertEquals(2, fake.downloadCalls)
        assertEquals(UpdatePhase.InstallerOpen, v.state.value.phase)
    }

    @Test
    fun rejectedPackage_isDiscarded_neverInstalled_andNotRetried() {
        fake.verifyResult = "подпись не совпала"
        val v = vm()
        v.gate(); idle()
        assertEquals(UpdatePhase.Failed, v.state.value.phase)
        assertEquals(UpdateError.Rejected, v.state.value.error)
        assertEquals(1, fake.discarded)
        assertTrue(effects.isEmpty())
        v.dismissError()
        now += 31 * 60_000L
        v.check(); idle()
        assertEquals(1, fake.downloadCalls)
    }

    @Test
    fun verifyCrash_showsRejectedInsteadOfHangingAt100() {
        fake.verifyError = IllegalStateException("boom")
        val v = vm()
        v.gate(); idle()
        // исключение проверки пакета не оставляет экран на «100%» без установщика
        assertEquals(UpdatePhase.Failed, v.state.value.phase)
        assertEquals(UpdateError.Rejected, v.state.value.error)
        assertEquals(1, fake.discarded)
        assertTrue(effects.isEmpty())
    }

    @Test
    fun interruptedDownload_showsNetworkError_andInstallsNothing() {
        fake.downloadResult = ScUpdater.Download.Failed(ScUpdater.Reason.NETWORK)
        val v = vm()
        v.gate(); idle()
        assertEquals(UpdatePhase.Failed, v.state.value.phase)
        assertEquals(UpdateError.Network, v.state.value.error)
        assertTrue(effects.isEmpty())
    }

    @Test
    fun damagedDownload_showsCorruptError() {
        fake.downloadResult = ScUpdater.Download.Failed(ScUpdater.Reason.DIGEST)
        val v = vm()
        v.gate(); idle()
        assertEquals(UpdateError.Corrupt, v.state.value.error)
    }

    @Test
    fun installCancelledInAndroid_opensCurrentVersion_andDoesNotAskAgain() {
        val v = vm()
        v.gate(); idle()
        assertEquals(UpdatePhase.InstallerOpen, v.state.value.phase)
        v.onResumed()
        assertEquals(UpdatePhase.Hidden, v.state.value.phase)
        // 1.7.2: скачанный пакет не удаляем — установщик мог ещё читать его, и в следующий раз он нужен без новой загрузки
        assertEquals(0, fake.discarded)
        now += 31 * 60_000L
        v.check(); idle()
        assertEquals(1, fake.downloadCalls)
    }

    @Test
    fun missingInstallPermission_continuesWithDownloadedFileAfterSettings() {
        fake.canInstall = false
        val v = vm()
        v.gate(); idle()
        assertEquals(UpdatePhase.NeedPermission, v.state.value.phase)
        assertEquals(ScUpdateEffect.OpenInstallSettings, effects.single())
        // вернулись из настроек с разрешением; файл тот же, заново не качаем
        fake.canInstall = true
        File("SiberiaConnect-1.5.0.apk").writeText("x")
        try {
            v.onResumed(); idle()
            assertEquals(UpdatePhase.InstallerOpen, v.state.value.phase)
            assertEquals(1, effects.filterIsInstance<ScUpdateEffect.Install>().size)
            assertEquals(1, fake.downloadCalls)
        } finally {
            File("SiberiaConnect-1.5.0.apk").delete()
        }
    }

    @Test
    fun permissionRefused_opensCurrentVersion() {
        fake.canInstall = false
        val v = vm()
        v.gate(); idle()
        v.onResumed()
        assertEquals(UpdatePhase.Hidden, v.state.value.phase)
    }

    @Test
    fun backgroundCheck_isThrottled() {
        fake.installedCode = 797
        val v = vm()
        v.check(); idle()
        v.check(); idle()
        assertEquals(1, fake.fetchCalls)
        now += 31 * 60_000L
        v.check(); idle()
        assertEquals(2, fake.fetchCalls)
    }

    @Test
    fun failedBackgroundCheck_retriesSoonerThanSuccessful() {
        fake.meta = null
        val v = vm()
        v.check(); idle()
        now += 3 * 60_000L
        v.check(); idle()
        assertEquals(2, fake.fetchCalls)
    }

    // ── 1.7.2: обязательное обновление (min в канале) ──

    @Test
    fun forced_hasNoLater_andLaterIsIgnored() {
        fake.meta = meta(code = 807, min = 807)
        fake.installedCode = 806
        val v = vm()
        fake.onDownload = { v.later() }
        v.gate(); idle()
        assertTrue(v.state.value.forced)
        assertEquals(UpdatePhase.InstallerOpen, v.state.value.phase)
    }

    @Test
    fun forced_installCancelled_staysOnRequired_andInstallReopensWithoutDownload() {
        fake.meta = meta(code = 807, min = 807)
        fake.installedCode = 806
        val f = File("SiberiaConnect-1.5.0.apk").apply { writeText("x") }
        try {
            val v = vm()
            v.gate(); idle()
            v.onResumed()
            assertEquals(UpdatePhase.Required, v.state.value.phase)
            assertEquals(0, fake.discarded)
            v.retry(); idle()
            assertEquals(UpdatePhase.InstallerOpen, v.state.value.phase)
            assertEquals(2, effects.filterIsInstance<ScUpdateEffect.Install>().size)
            assertEquals(1, fake.downloadCalls)
        } finally { f.delete() }
    }

    @Test
    fun forced_networkError_cannotBeDismissed_butCanRetryOrUseBrowser() {
        fake.meta = meta(code = 807, min = 807)
        fake.installedCode = 806
        fake.downloadResult = ScUpdater.Download.Failed(ScUpdater.Reason.NETWORK)
        val v = vm()
        v.gate(); idle()
        assertEquals(UpdatePhase.Failed, v.state.value.phase)
        assertTrue(v.state.value.forced)
        v.dismissError()
        assertEquals(UpdatePhase.Failed, v.state.value.phase)
        fake.downloadResult = ScUpdater.Download.Ok(File("SiberiaConnect-1.5.0.apk"))
        v.retry(); idle()
        assertEquals(UpdatePhase.InstallerOpen, v.state.value.phase)
        assertEquals(2, fake.downloadCalls)
        v.openBrowser(); idle()
        assertTrue(effects.last() is ScUpdateEffect.OpenBrowser)
    }

    @Test
    fun belowMinButNewerThanMin_isOptional() {
        // канал требует минимум 805, у пользователя 806 — новая 807 предлагается как обычно, с «Позже»
        fake.meta = meta(code = 807, min = 805)
        fake.installedCode = 806
        val v = vm()
        fake.onDownload = { v.later() }
        v.gate(); idle()
        assertEquals(UpdatePhase.Hidden, v.state.value.phase)
    }

    @Test
    fun forced_rejectedPackage_letsUserContinue() {
        fake.meta = meta(code = 807, min = 807)
        fake.installedCode = 806
        fake.verifyResult = "подпись не совпала"
        val v = vm()
        v.gate(); idle()
        assertEquals(UpdatePhase.Failed, v.state.value.phase)
        assertEquals(false, v.state.value.forced)
        v.dismissError()
        assertEquals(UpdatePhase.Hidden, v.state.value.phase)
    }

    // ── «Сообщить об ошибке»: диагностика для поддержки ──

    @Test
    fun failedUpdate_reportSendsCompactPayloadAndDiagnostics() {
        fake.meta = meta(code = 797)
        fake.installedCode = 796
        fake.downloadResult = ScUpdater.Download.Failed(ScUpdater.Reason.NETWORK)
        val v = vm()
        v.gate(); idle()
        assertEquals(UpdatePhase.Failed, v.state.value.phase)
        v.report(); idle()
        val report = effects.filterIsInstance<ScUpdateEffect.Report>().single()
        assertTrue(report.url, report.url.startsWith("https://t.me/SibirHelpBot?start=upd_796_797_N"))
        assertTrue(report.clipboard.contains("796"))
        assertTrue(report.clipboard.contains("797"))
        assertTrue(report.clipboard.contains("download: NETWORK"))
        assertEquals(UpdatePhase.Failed, v.state.value.phase)
    }

    @Test
    fun requiredUpdate_reportMarksForcedAndInstallerClosed() {
        fake.meta = meta(code = 807, min = 807)
        fake.installedCode = 806
        val v = vm()
        v.gate(); idle()
        v.onResumed()
        assertEquals(UpdatePhase.Required, v.state.value.phase)
        v.report(); idle()
        val report = effects.filterIsInstance<ScUpdateEffect.Report>().single()
        assertTrue(report.url, report.url.startsWith("https://t.me/SibirHelpBot?start=upd_806_807_If"))
        assertTrue(report.clipboard.contains("806"))
        assertTrue(report.clipboard.contains("807"))
        assertEquals(UpdatePhase.Required, v.state.value.phase)
    }

    @Test
    fun reportDoesNothingWhileThereIsNoUpdateError() {
        fake.meta = null
        val v = vm()
        v.gate(); idle()
        v.report(); idle()
        assertTrue(effects.isEmpty())
    }
}
