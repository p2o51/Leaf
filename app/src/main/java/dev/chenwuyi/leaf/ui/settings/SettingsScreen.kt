package dev.chenwuyi.leaf.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chenwuyi.leaf.BuildConfig
import dev.chenwuyi.leaf.CrashLog
import dev.chenwuyi.leaf.data.notion.NotionCredential
import dev.chenwuyi.leaf.data.settings.Connection
import dev.chenwuyi.leaf.data.settings.ReadingFont
import dev.chenwuyi.leaf.data.settings.ThemeMode
import dev.chenwuyi.leaf.data.sync.SyncStatus
import dev.chenwuyi.leaf.data.sync.Unsent
import dev.chenwuyi.leaf.ui.theme.GoogleSansFlex

/**
 * A quiet tool page laid out like Sheaf's settings: back in a bar, 设置 set large at the top (the bar
 * takes the title over once it scrolls away), then labelled groups of segmented rows, each row's value
 * at its end. Notion, 外观, 按住说 and 关于.
 */
@Composable
fun SettingsScreen(vm: SettingsViewModel, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val connection by vm.connection.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val step by vm.step.collectAsStateWithLifecycle()
    val question by vm.question.collectAsStateWithLifecycle()
    question?.let { UnsentDialog(it, vm) }
    val scroll = rememberScrollState()
    val handoff = with(LocalDensity.current) { 12.dp.toPx() to 36.dp.toPx() }
    // The page lies over home rather than replacing it; without a pointer handler of its own, a tap on
    // anything that is not a control (the bar's empty middle) fell through to home's search bar below.
    Column(modifier.fillMaxSize().pointerInput(Unit) {}.background(MaterialTheme.colorScheme.surface).statusBarsPadding()) {
        Row(Modifier.padding(horizontal = 8.dp).column(bleed = 8.dp).padding(end = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回") }
            Spacer(Modifier.width(4.dp))
            Text(
                "设置",
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    // Follows the scroll position itself, as in Sheaf, so there is no timed motion here.
                    .graphicsLayer { alpha = ((scroll.value - handoff.first) / handoff.second).coerceIn(0f, 1f) }
                    .clearAndSetSemantics {},
            )
        }
        Column(Modifier.fillMaxSize().imePadding().verticalScroll(scroll).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp)) {
            Column(Modifier.column()) {
                Text("设置", style = MaterialTheme.typography.displaySmall, modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 4.dp).semantics { heading() })
                NotionGroup(vm, connection, status, step)
                AppearanceGroup(vm)
                VoiceGroup(vm)
                AboutGroup()
            }
        }
    }
}

// On wide windows the page keeps one centred 720dp column, as Sheaf's settings do.
private val ContentMaxWidth = 720.dp

private fun Modifier.column(bleed: Dp = 0.dp): Modifier =
    fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = ContentMaxWidth + bleed * 2).fillMaxWidth()

@Composable
private fun NotionGroup(vm: SettingsViewModel, connection: Connection?, status: SyncStatus, step: ConnectStep) {
    if (connection != null) {
        // Sync problems carry instructions (share the database with the integration…), so the row only
        // flags them and the full message goes in a hint below, where it can wrap.
        val problem = (status as? SyncStatus.NeedsAttention)?.message ?: (status as? SyncStatus.Waiting)?.message
        val unsent by vm.unsent.collectAsStateWithLifecycle()
        val signIn = (status as? SyncStatus.NeedsAttention)?.signIn == true
        val pick = step as? ConnectStep.Pick
        val value = when (status) {
            is SyncStatus.NeedsAttention -> "需要处理"
            is SyncStatus.Waiting -> "稍后重试"
            else -> syncLine(connection, status, unsent)
        }
        SettingsSection("Notion") {
            SettingsRow(Icons.Rounded.Storage, connection.databaseName, detail = connection.workspace)
            // Syncing is no use without a working credential, so signing in again takes its place.
            if (signIn) SignInRows(vm, "重新登录", busy = pick?.busy ?: (step as ConnectStep.Token).busy)
            else ActionRow(Icons.Rounded.Sync, "立即同步", value = value, onClick = vm::sync)
            ActionRow(Icons.Rounded.LinkOff, "断开连接", titleColor = MaterialTheme.colorScheme.error, onClick = { vm.disconnect() })
        }
        val failed = (step as? ConnectStep.Token)?.error
        if (failed != null) {
            SettingsHint(failed, MaterialTheme.colorScheme.error)
        } else if (problem != null) {
            SettingsHint(problem, if (status is SyncStatus.NeedsAttention) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // While it is busy the choice is made: signing in again usually goes straight back to the same database.
        if (pick != null && !pick.busy) PickGroup(vm, pick)
        return
    }
    when (step) {
        is ConnectStep.Token -> {
            var useToken by rememberSaveable { mutableStateOf(!vm.signInAvailable) }
            SettingsSection("Notion") { SignInRows(vm, "用 Notion 登录", step.busy, useToken) { useToken = it } }
            if (!useToken) {
                if (step.error != null) SettingsHint(step.error, MaterialTheme.colorScheme.error)
                SettingsHint("在 Notion 的授权页勾上要用的数据库，回来再选一个。凭据只存在这台设备的加密存储里。")
            } else {
                if (step.error != null) SettingsHint(step.error, MaterialTheme.colorScheme.error)
                SettingsHint("在 notion.so/profile/integrations 新建内部集成，在数据库的 ··· › 连接 里选上它，再把密钥贴在这里。密钥只存在这台设备的加密存储里。")
            }
        }
        is ConnectStep.Pick -> PickGroup(vm, step)
    }
}

/** The ways in, as rows of a Notion group: the browser, or a pasted integration token in its place. */
@Composable
private fun SignInRows(
    vm: SettingsViewModel,
    title: String,
    busy: Boolean,
    useToken: Boolean,
    onUseToken: (Boolean) -> Unit,
) {
    if (!useToken) {
        val context = LocalContext.current
        ActionRow(Icons.AutoMirrored.Rounded.Login, title, value = if (busy) "正在连接…" else null, enabled = !busy) {
            openInBrowser(context, vm.signInUrl())
        }
        ActionRow(Icons.Rounded.Key, "改用集成密钥", enabled = !busy) { onUseToken(true) }
    } else {
        var token by rememberSaveable { mutableStateOf("") }
        PanelBlock("集成密钥") {
            SecretField(token, { token = it }, "ntn_…")
            Button(onClick = { vm.discover(token) }, enabled = token.isNotBlank() && !busy) { Text(if (busy) "正在检查…" else "下一步") }
        }
        if (vm.signInAvailable) ActionRow(Icons.AutoMirrored.Rounded.Login, "改用 Notion 登录", enabled = !busy) { onUseToken(false) }
    }
}

@Composable
private fun SignInRows(vm: SettingsViewModel, title: String, busy: Boolean) {
    var useToken by rememberSaveable { mutableStateOf(!vm.signInAvailable) }
    SignInRows(vm, title, busy, useToken) { useToken = it }
}

@Composable
private fun PickGroup(vm: SettingsViewModel, step: ConnectStep.Pick) {
    SettingsSection("选一个数据库 · ${step.workspace}") {
        step.sources.forEach { source ->
            ActionRow(Icons.Rounded.Storage, source.name, value = "${source.properties.size} 个字段", enabled = !step.busy) { vm.connect(source) }
        }
        val again = if (step.credential is NotionCredential.OAuth) "重新登录" else "换一个密钥"
        ActionRow(Icons.AutoMirrored.Rounded.ArrowBack, again, enabled = !step.busy, onClick = vm::back)
    }
    if (step.error != null) SettingsHint(step.error, MaterialTheme.colorScheme.error)
    SettingsHint(if (step.busy) "正在连接…" else "Leaf 会补上缺的字段，并在里面找或新建一行「涂鸦墙」。")
}

/** Asked only when changes Notion does not have would be dropped or would end up in another database. */
@Composable
internal fun UnsentDialog(question: UnsentQuestion, vm: SettingsViewModel) {
    AlertDialog(
        onDismissRequest = vm::keepAsIs,
        title = {
            Text(
                when (question) {
                    is UnsentQuestion.Disconnect -> "${question.count} 处修改还没传到 Notion"
                    is UnsentQuestion.Move -> "${question.count} 处修改还没传到「${question.from}」"
                },
            )
        },
        confirmButton = {
            when (question) {
                is UnsentQuestion.Disconnect -> DropButton("断开并丢弃") { vm.disconnect(question.count) }
                is UnsentQuestion.Move -> {
                    // The dialog lays these out from the end, so the one that loses nothing comes first.
                    TextButton(onClick = { vm.move(question.to, Unsent.Carry) }) { Text("传到新库") }
                    DropButton("丢弃") { vm.move(question.to, Unsent.Discard(question.count)) }
                }
            }
        },
        dismissButton = { TextButton(onClick = vm::keepAsIs) { Text("取消") } },
    )
}

@Composable
private fun DropButton(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text(label) }
}

@Composable
private fun AppearanceGroup(vm: SettingsViewModel) {
    val appearance by vm.appearance.collectAsStateWithLifecycle()
    SettingsSection("外观") {
        ChoiceRow(
            Icons.Rounded.TextFields, "正文字体", ReadingFont.entries, appearance.font, { it.label },
            onPick = { vm.setAppearance(appearance.copy(font = it)) },
            // Each choice is set in the face it picks.
            face = { font -> MaterialTheme.typography.labelLarge.merge(TextStyle(fontFamily = if (font == ReadingFont.Sans) GoogleSansFlex else FontFamily.Serif)) },
        )
        ChoiceRow(Icons.Rounded.DarkMode, "深浅色", ThemeMode.entries, appearance.theme, { it.label }, onPick = { vm.setAppearance(appearance.copy(theme = it)) })
    }
}

@Composable
private fun VoiceGroup(vm: SettingsViewModel) {
    val masked by vm.speechKeyMasked.collectAsStateWithLifecycle()
    val error by vm.speechKeyError.collectAsStateWithLifecycle()
    var text by rememberSaveable { mutableStateOf("") }
    val saved = masked
    SettingsSection("按住说") {
        SettingsRow(Icons.Rounded.Mic, "转写", value = if (saved != null) "ElevenLabs" else "本机识别")
        if (saved != null) {
            SettingsRow(Icons.Rounded.Key, "ElevenLabs 密钥", value = saved)
            ActionRow(Icons.Rounded.LinkOff, "移除密钥", titleColor = MaterialTheme.colorScheme.error, onClick = vm::clearSpeechKey)
        } else {
            PanelBlock("ElevenLabs 密钥") {
                SecretField(text, { text = it }, "sk_…")
                Button(onClick = { vm.saveSpeechKey(text) { text = "" } }, enabled = text.isNotBlank()) { Text("保存") }
            }
        }
    }
    error?.let { SettingsHint(it, MaterialTheme.colorScheme.error) }
    SettingsHint(
        if (saved != null) "按住说直接用 Scribe v2 转写；断网时改用这台设备的系统识别。"
        else "填上 ElevenLabs 的 API 密钥后改用 Scribe v2 转写，中英混说更准。密钥只存在这台设备的加密存储里。",
    )
}

@Composable
private fun AboutGroup() {
    val context = LocalContext.current
    var crash by remember { mutableStateOf(CrashLog.read(context)) }
    SettingsSection("关于") {
        SettingsRow(Icons.Rounded.Info, "版本", value = "${BuildConfig.VERSION_NAME} · ${BuildConfig.GIT_HASH}")
        ActionRow(Icons.Rounded.BugReport, "复制崩溃日志", value = if (crash == null) "没有" else "有一份", enabled = crash != null) {
            crash?.let { copy(context, it) }
            CrashLog.clear(context)
            crash = null
        }
    }
}

private fun openInBrowser(context: Context, url: String) {
    // No browser at all is rare (work profiles, kiosk setups); the token stays as the way in.
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

private fun copy(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("Leaf crash", text))
}
