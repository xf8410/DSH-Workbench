package io.github.jackwener.dsh.feature.workspace

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DTopBar
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.EmptyNote
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.remote.RemoteConnector
import io.github.jackwener.dsh.core.remote.RemoteEntry
import io.github.jackwener.dsh.core.remote.RemoteWorkspaceController
import io.github.jackwener.dsh.core.remote.SshJschTransport
import io.github.jackwener.dsh.core.remote.SshPins
import io.github.jackwener.dsh.core.remote.WorkspaceTarget
import java.io.File
import kotlinx.coroutines.launch

/**
 * A manual SSH workspace. Nothing connects until 连接 is pressed, the password is never stored, and a
 * host is only trusted after the user approves the exact fingerprint that was shown.
 */
@Composable
fun RemoteWorkspaceScreen(
    title: String,
    host: String,
    directory: String,
    onBack: () -> Unit,
) {
    val c = Dsh.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember(host, directory) {
        RemoteWorkspaceController(
            connector = RemoteConnector(SshJschTransport()),
            pins = SshPins(File(context.noBackupFilesDir, "ssh-pins.json")),
        )
    }
    DisposableEffect(controller) { onDispose { controller.disconnect() } }

    var password by rememberSaveable(host) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var approving by remember { mutableStateOf<RemoteWorkspaceController.State.NeedsApproval?>(null) }
    val state by controller.state.collectAsStateWithLifecycleCompat()
    val target = remember(host, directory) { WorkspaceTarget(host, directory) }

    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                block()
            } finally {
                busy = false
            }
        }
    }

    val connect = {
        run { controller.connect(target, password) }
    }

    val back: () -> Unit = {
        when (val current = state) {
            is RemoteWorkspaceController.State.File -> run { controller.closeFile() }
            is RemoteWorkspaceController.State.Browser -> {
                val root = directory
                if (current.directory == root) onBack() else run { controller.up() }
            }
            else -> {
                controller.disconnect()
                onBack()
            }
        }
    }

    Column(Modifier.fillMaxSize().background(c.bgBase).statusBarsPadding().navigationBarsPadding()) {
        DTopBar(title, back) {
            if (state !is RemoteWorkspaceController.State.Idle) {
                DButton(
                    "断开", { controller.disconnect() },
                    variant = BtnVariant.Ghost, size = BtnSize.Sm,
                )
            }
        }

        when (val current = state) {
            RemoteWorkspaceController.State.Idle, RemoteWorkspaceController.State.Connecting -> Column(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("主机", style = DshType.xs13m, color = c.labelSecondary)
                Text(host, style = DshType.mono13, color = c.labelPrimary)
                Text("目录", style = DshType.xs13m, color = c.labelSecondary)
                Text(directory, style = DshType.mono13, color = c.labelPrimary)
                Text(
                    "口令只在点连接时使用，不保存。第一次连接会显示主机指纹，确认后才会发送口令。",
                    style = DshType.xs13, color = c.labelTertiary,
                )
                DInput(
                    password, { password = it }, Modifier.fillMaxWidth(),
                    placeholder = "SSH 口令", secret = true,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DButton(
                        if (state is RemoteWorkspaceController.State.Connecting) "连接中" else "连接",
                        { connect() },
                        variant = BtnVariant.Primary,
                        enabled = password.isNotEmpty() && !busy,
                    )
                }
            }

            is RemoteWorkspaceController.State.NeedsApproval -> Column(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("首次连接：确认主机指纹", style = DshType.s14m, color = c.labelPrimary)
                Text(current.alias, style = DshType.mono13, color = c.labelSecondary)
                Text(current.pin, style = DshType.mono13, color = c.labelPrimary)
                Text(
                    "只有你确认这台主机时才对。指纹以后变了会直接拒绝，不会再询问。",
                    style = DshType.xs13, color = c.labelTertiary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DButton("取消", { controller.disconnect() }, variant = BtnVariant.Outline)
                    DButton(
                        "确认并连接",
                        { run { controller.approveAndConnect(target, current.pin, password) } },
                        variant = BtnVariant.Primary, enabled = !busy,
                    )
                }
            }

            is RemoteWorkspaceController.State.Browser -> LazyColumn(Modifier.fillMaxSize()) {
                item(key = "dir") {
                    Text(
                        current.directory,
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        style = DshType.tiny10, color = c.labelCaption, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (current.entries.isEmpty()) {
                    item(key = "empty") { EmptyNote("这个目录没有可显示的文件") }
                }
                items(current.entries, key = { it.name }) { entry ->
                    SettingsRow(
                        title = entry.name + if (entry.directory) "/" else "",
                        description = if (entry.directory) "目录" else "${entry.size} B",
                        onClick = { run { controller.open(entry) } },
                        divider = false,
                    )
                }
            }

            is RemoteWorkspaceController.State.File -> Column(Modifier.fillMaxSize()) {
                Text(
                    current.path,
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    style = DshType.tiny10, color = c.labelCaption, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                when {
                    current.text == null -> EmptyNote("这不是 UTF-8 文本（${current.bytes} 字节），不能在这里显示")
                    else -> Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                        Text(
                            "只读显示；保存到远端还没有实现。",
                            style = DshType.xs13, color = c.labelTertiary,
                        )
                        if (current.truncated) {
                            Text(
                                "文件较大，只读了前 ${current.bytes} 字节。",
                                style = DshType.xs13, color = c.labelTertiary,
                            )
                        }
                        Text(current.text, style = DshType.mono13, color = c.labelPrimary)
                    }
                }
            }

            is RemoteWorkspaceController.State.Failed -> Column(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                EmptyNote(current.message)
                DButton("重试连接", { connect() }, variant = BtnVariant.Outline, enabled = !busy)
            }
        }
    }

    approving?.let { shown ->
        DDialog({ approving = null }, "确认主机指纹？", buttons = {
            DButton("取消", { approving = null }, variant = BtnVariant.Outline)
        }) { Text(shown.pin, style = DshType.mono13) }
    }

    if (state is RemoteWorkspaceController.State.Connecting) {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) { Spinner() }
    }
}

/** Local alias so this file does not depend on which lifecycle-compose artifact is on the classpath. */
@Composable
private fun <T> kotlinx.coroutines.flow.StateFlow<T>.collectAsStateWithLifecycleCompat() =
    androidx.lifecycle.compose.collectAsStateWithLifecycle(this)