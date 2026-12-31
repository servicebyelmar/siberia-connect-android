package com.v2ray.ang.ui.sc

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.v2ray.ang.R
import com.v2ray.ang.ui.compose.SiberiaColors

/** Тёмный фон и жёлтый акцент экрана входа — как в приложении Windows. */
val ScAuthBg = Color(0xFF1A1A1A)
private val ScAuthField = Color(0xFF2A2A2A)
private val ScAuthLine = Color(0xFF2C2C2C)
private val ScAuthMuted = Color(0xFF9E9E9E)
private val ScAuthAccent = Color(0xFFF4E61E)
private val ScAuthInk = Color(0xFF141414)
private const val PRIVACY_URL = "https://sibir-cloud-api.site/privacy"
private const val ACCOUNT_URL = "https://sibir-cloud-api.site/account"

/**
 * Экран входа в стиле Sota: крупный знак, «Вход по ключу доступа», поле ключа с показом/скрытием,
 * условия и подсказки, кнопки «Продолжить» и «Войти через Telegram» (QR-код быстрого входа).
 */
@Composable
fun ScAuthContent(
    st: ScActivationUiState,
    onCodeChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onRefreshPair: () -> Unit,
    onResumePair: () -> Unit,
    onPausePair: () -> Unit,
) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> onResumePair()
                Lifecycle.Event.ON_STOP -> onPausePair()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs); onPausePair() }
    }
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var help by rememberSaveable { mutableStateOf(false) }
    var qr by rememberSaveable { mutableStateOf(false) }
    var shown by rememberSaveable { mutableStateOf(false) }
    val err = st.error ?: if (st.networkError) stringResource(R.string.sc_act_network) else null
    val open: (String) -> Unit = { url ->
        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    val link = SpanStyle(color = ScAuthAccent, fontWeight = FontWeight.Bold, textDecoration = TextDecoration.Underline)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ScAuthBg)
            .padding(horizontal = 22.dp)
            .padding(top = 26.dp, bottom = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_wolf_foreground),
                contentDescription = stringResource(R.string.app_name),
                modifier = Modifier.size(104.dp),
            )
            Spacer(Modifier.height(22.dp))
            Text(
                stringResource(R.string.sc_auth_title),
                fontSize = 26.sp,
                lineHeight = 31.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.sc_auth_subtitle),
                fontSize = 15.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.Medium,
                color = ScAuthMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
            Spacer(Modifier.height(26.dp))
            OutlinedTextField(
                value = st.code,
                onValueChange = onCodeChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(stringResource(R.string.sc_auth_key_placeholder), color = Color(0xFF9A9A9A), fontSize = 16.sp) },
                singleLine = true,
                isError = err != null,
                enabled = !st.busy,
                visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { shown = !shown }) {
                        Text(
                            if (shown) "🙈" else "👁",
                            fontSize = 20.sp,
                            color = Color(0xFFEDEDED),
                        )
                    }
                },
                textStyle = TextStyle(color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = ScAuthField,
                    unfocusedContainerColor = ScAuthField,
                    disabledContainerColor = Color(0xFF232323),
                    focusedBorderColor = ScAuthAccent,
                    unfocusedBorderColor = ScAuthLine,
                    disabledBorderColor = ScAuthLine,
                    errorBorderColor = SiberiaColors.Err,
                    cursorColor = ScAuthAccent,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    disabledTextColor = Color(0xFF808080),
                    errorTextColor = Color.White,
                ),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { onSubmit() }),
            )
            err?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = SiberiaColors.Err, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            }
            st.waitMessage?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = ScAuthAccent, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(24.dp))
            Text(
                buildAnnotatedString {
                    append(stringResource(R.string.sc_auth_consent_a))
                    withStyle(link) { append(stringResource(R.string.sc_auth_consent_link)) }
                },
                fontSize = 13.5.sp,
                lineHeight = 19.sp,
                color = ScAuthMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { open(PRIVACY_URL) }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                buildAnnotatedString {
                    append(stringResource(R.string.sc_auth_hint_a))
                    withStyle(link) { append("sibir-cloud-api.site") }
                    append(stringResource(R.string.sc_auth_hint_b))
                    withStyle(link) { append("@SibirConnectBot") }
                },
                fontSize = 13.5.sp,
                lineHeight = 20.sp,
                color = ScAuthMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { open(ACCOUNT_URL) }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.sc_auth_help),
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                modifier = Modifier
                    .clickable { help = true }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        FocusButton(
            onClick = onSubmit,
            enabled = !st.busy && st.code.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(54.dp),
        ) {
            Text(
                stringResource(if (st.busy) R.string.sc_act_checking else R.string.sc_auth_go),
                fontSize = 17.sp,
                fontWeight = FontWeight.ExtraBold,
            )
        }
        Spacer(Modifier.height(10.dp))
        FocusButton(
            onClick = { qr = true },
            primary = false,
            modifier = Modifier.fillMaxWidth().height(54.dp),
        ) {
            Text(
                "✈  " + stringResource(R.string.sc_auth_tg),
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
    if (help) HelpDialog { help = false }
    if (qr) {
        AlertDialog(
            onDismissRequest = { qr = false },
            containerColor = Color(0xFF242424),
            title = {
                Text(
                    stringResource(R.string.sc_auth_qr_title),
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = { QrBlock(st, onRefreshPair, Modifier.fillMaxWidth()) },
            confirmButton = {
                FocusButton(onClick = { qr = false }) {
                    Text(stringResource(R.string.sc_auth_help_close), fontWeight = FontWeight.Bold)
                }
            },
        )
    }
}

@Composable
private fun Card(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .background(Color(0xFF242424), RoundedCornerShape(18.dp))
            .border(1.dp, Color(0xFF333333), RoundedCornerShape(18.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content,
    )
}

@Composable
private fun QrBlock(st: ScActivationUiState, onRefresh: () -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    Card(modifier) {
        val qrDesc = stringResource(R.string.sc_auth_qr_desc)
        Box(
            Modifier.size(232.dp).background(Color.White, RoundedCornerShape(16.dp)).padding(8.dp),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = st.pairQr
            if (bmp != null && st.pair == PairPhase.Waiting) {
                Image(bmp.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxWidth().semantics { contentDescription = qrDesc })
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    when (st.pair) {
                        PairPhase.Loading -> Text(stringResource(R.string.sc_auth_loading), color = Color(0xFF10151A))
                        PairPhase.Expired -> Text(stringResource(R.string.sc_auth_expired), color = Color(0xFF8A7A4A))
                        PairPhase.Error -> Text(stringResource(R.string.sc_auth_pair_error), color = Color(0xFFB0606A))
                        PairPhase.Waiting -> Unit
                    }
                    if (st.pair != PairPhase.Loading) {
                        FocusButton(onClick = onRefresh) { Text(stringResource(R.string.sc_auth_refresh)) }
                    }
                }
            }
        }
        Text(
            stringResource(R.string.sc_auth_qr_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xFFBDBDBD),
            textAlign = TextAlign.Center,
        )
        if (st.pairUserCode.isNotEmpty() && st.pair == PairPhase.Waiting) {
            Text(stringResource(R.string.sc_auth_code_caption), style = MaterialTheme.typography.bodySmall, color = Color(0xFFBDBDBD))
            Text(
                st.pairUserCode,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 3.sp,
                color = ScAuthAccent,
            )
            Text(stringResource(R.string.sc_auth_waiting), style = MaterialTheme.typography.bodySmall, color = Color(0xFFBDBDBD))
            if (st.pairUrl.startsWith("https://")) {
                FocusButton(onClick = {
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(st.pairUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }, primary = false) { Text(stringResource(R.string.sc_auth_open), fontWeight = FontWeight.Bold) }
            }
        }
    }
}

/** Окно «Подробнее»: «Назад» (и пульт, и жест) закрывает окно — это штатное поведение AlertDialog, активити не затрагивается. */
@Composable
private fun HelpDialog(onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Color(0xFF242424),
        title = { Text(stringResource(R.string.sc_auth_help_title), color = Color.White, fontWeight = FontWeight.Bold) },
        text = { Text(stringResource(R.string.sc_auth_help_body), color = Color(0xFFD6D6D6)) },
        confirmButton = { FocusButton(onClick = onClose) { Text(stringResource(R.string.sc_auth_help_close), fontWeight = FontWeight.Bold) } },
    )
}

/** Кнопка с заметной рамкой фокуса для пульта ТВ (D-pad) и клавиатуры. */
@Composable
private fun FocusButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = true,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    val src = remember { MutableInteractionSource() }
    val focused by src.collectIsFocusedAsState()
    val m = modifier.then(if (focused) Modifier.border(2.dp, ScAuthAccent, RoundedCornerShape(16.dp)) else Modifier)
    Button(
        onClick = onClick,
        modifier = m,
        enabled = enabled,
        interactionSource = src,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) ScAuthAccent else Color(0xFF2A2A2A),
            contentColor = if (primary) ScAuthInk else Color.White,
            disabledContainerColor = if (primary) Color(0xFF3A3620) else Color(0xFF232323),
            disabledContentColor = if (primary) Color(0xFF8A8566) else Color(0xFF777777),
        ),
        content = content,
    )
}
