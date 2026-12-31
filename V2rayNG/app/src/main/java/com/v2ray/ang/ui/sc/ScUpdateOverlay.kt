package com.v2ray.ang.ui.sc

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.ui.compose.SiberiaColors

/**
 * Заставка обновления поверх главного экрана: «Проверяю обновления…», загрузка с прогрессом и кнопкой «Позже»,
 * подсказки про разрешение и подтверждение установки, сообщение об ошибке. Фаза Hidden — экрана нет.
 * 1.7.2: при обязательном обновлении (state.forced) кнопок «Позже»/«Продолжить» нет — вместо них «Установить»/«Повторить»
 * и запасной путь «Скачать в браузере». При сбое и в Required есть «Сообщить об ошибке» — чат поддержки с кодом сбоя.
 */
@Composable
fun ScUpdateOverlay(
    state: ScUpdateUiState,
    onLater: () -> Unit,
    onContinue: () -> Unit,
    onRetry: () -> Unit = {},
    onBrowser: () -> Unit = {},
    onReport: () -> Unit = {},
) {
    if (state.phase == UpdatePhase.Hidden || state.phase == UpdatePhase.Available) return
    Box(
        Modifier
            .fillMaxSize()
            .background(SiberiaColors.Bg)
            // экран перекрывает WebView: касания не должны проходить к нему, пока идёт проверка или загрузка
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (state.phase) {
                UpdatePhase.Checking -> {
                    CircularProgressIndicator(color = SiberiaColors.Accent)
                    Text(stringResource(R.string.sc_upd_checking), color = SiberiaColors.Text, style = MaterialTheme.typography.titleMedium)
                }
                UpdatePhase.Downloading -> {
                    Text(
                        stringResource(R.string.sc_upd_downloading, state.version),
                        color = SiberiaColors.Text, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                    )
                    LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth(), color = SiberiaColors.Accent)
                    Text(stringResource(R.string.sc_upd_progress, state.progress), color = SiberiaColors.Muted)
                    if (state.forced) Text(stringResource(R.string.sc_upd_required_note), color = SiberiaColors.Muted, textAlign = TextAlign.Center)
                    else OutlinedButton(onClick = onLater) { Text(stringResource(R.string.sc_upd_later)) }
                }
                UpdatePhase.NeedPermission -> {
                    Text(stringResource(R.string.sc_upd_permission), color = SiberiaColors.Text, textAlign = TextAlign.Center)
                    if (!state.forced) OutlinedButton(onClick = onLater) { Text(stringResource(R.string.sc_upd_later)) }
                }
                UpdatePhase.InstallerOpen -> {
                    Text(stringResource(R.string.sc_upd_install), color = SiberiaColors.Text, textAlign = TextAlign.Center)
                    if (!state.forced) OutlinedButton(onClick = onLater) { Text(stringResource(R.string.sc_upd_later)) }
                }
                UpdatePhase.Required -> {
                    Text(stringResource(R.string.sc_upd_required), color = SiberiaColors.Text, textAlign = TextAlign.Center)
                    Button(onClick = onRetry) { Text(stringResource(R.string.sc_upd_install_btn)) }
                    OutlinedButton(onClick = onBrowser) { Text(stringResource(R.string.sc_upd_browser)) }
                    OutlinedButton(onClick = onReport) { Text(stringResource(R.string.sc_upd_report)) }
                }
                UpdatePhase.Failed -> {
                    val msg = when (state.error) {
                        UpdateError.Corrupt -> R.string.sc_upd_err_corrupt
                        UpdateError.Rejected -> R.string.sc_upd_err_rejected
                        UpdateError.InstallerMissing -> R.string.sc_upd_err_installer
                        else -> R.string.sc_upd_err_network
                    }
                    Text(stringResource(msg), color = SiberiaColors.Err, textAlign = TextAlign.Center)
                    if (state.forced) {
                        Button(onClick = onRetry) { Text(stringResource(R.string.sc_upd_retry)) }
                        OutlinedButton(onClick = onBrowser) { Text(stringResource(R.string.sc_upd_browser)) }
                    } else Button(onClick = onContinue) { Text(stringResource(R.string.sc_upd_continue)) }
                    OutlinedButton(onClick = onReport) { Text(stringResource(R.string.sc_upd_report)) }
                }
                UpdatePhase.Hidden -> Unit
            }
        }
    }
}
