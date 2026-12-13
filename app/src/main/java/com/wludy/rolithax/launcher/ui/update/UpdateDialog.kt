package com.wludy.rolithax.launcher.ui.update

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.wludy.rolithax.launcher.data.AppUpdateInfo

/**
 * 全局更新弹窗宿主：挂载在导航根节点外层。
 * - 启动自动检查：发现新版本即弹窗；
 * - 设置页手动检查：结果也通过同一状态弹窗/提示；
 * - 稳定版与测试版均在应用内下载并安装。
 */
@Composable
fun UpdateHost(
    viewModel: UpdateViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    // 启动时自动检查一次（仅首次）
    LaunchedEffect(Unit) {
        viewModel.checkOnLaunch()
    }

    val update = state.update
    if (update != null) {
        UpdateDialog(
            currentVersion = state.currentVersion,
            update = update,
            downloading = state.downloading,
            downloadProgress = state.downloadProgress,
            progressIndeterminate = state.progressIndeterminate,
            onInstall = { viewModel.downloadAndInstall() },
            onInstallLite = { viewModel.downloadAndInstall(lite = true) },
            onCancelDownload = { viewModel.cancelDownload() },
            onSkip = { viewModel.skip() },
        )
    }
}

// 弹窗位于独立窗口，取不到主窗口背景，因此保持 Material 默认容器，不使用玻璃组件。
@Composable
private fun UpdateDialog(
    currentVersion: String,
    update: AppUpdateInfo,
    downloading: Boolean,
    downloadProgress: Float,
    progressIndeterminate: Boolean,
    onInstall: () -> Unit,
    onInstallLite: () -> Unit,
    onCancelDownload: () -> Unit,
    onSkip: () -> Unit,
) {
    AlertDialog(
        // 强制更新时不可通过点击外部/返回键关闭，必须更新后才能继续使用
        onDismissRequest = { if (!update.forceUpdate && !downloading) onSkip() },
        icon = {
            Icon(
                imageVector = Icons.Filled.Build,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = {
            Text(
                text = when {
                    update.forceUpdate -> "必须更新到 v${update.version}"
                    update.beta -> "发现测试版 v${update.version}"
                    else -> "发现新版本 v${update.version}"
                },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        // 长更新日志在弹窗内滚动：限制高度才能保证下方按钮始终留在屏幕内
                        .heightIn(max = 300.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    if (update.forceUpdate) {
                        ForceUpdateBadge()
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "此版本必须更新，否则无法继续使用。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    Text(
                        text = if (currentVersion.isBlank()) "更新内容：" else "当前版本 v$currentVersion → 新版本 v${update.version}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = formatReleaseNotes(update.notes).ifBlank { "暂无说明" },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (update.apkSize > 0) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "APK 大小：${formatSize(update.apkSize)}" +
                                if (update.hasLiteVariant) "（完整版）" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    if (update.embeddedJre) {
                        Text(
                            text = "该安装包内置 JRE，可以离线开服。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        Text(
                            text = "本机开服时可按需下载 JRE。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (update.hasLiteVariant) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "同一版本提供两种包：完整版 ${formatSize(update.apkSize)}（含 JRE）/ 精简版 ${formatSize(update.liteSize)}（不含 JRE，本机开服需联网下载运行时）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                // 下载进度固定在滚动区之外，避免日志滚动时看不到进度
                if (downloading) {
                    val fraction = downloadProgress.coerceIn(0f, 1f)
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "下载中",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.weight(1f))
                        if (!progressIndeterminate) {
                            Text(
                                text = "${(fraction * 100).toInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                textAlign = TextAlign.End,
                                // 固定最小宽度：百分比位数变化时进度条长度不跳动
                                modifier = Modifier.widthIn(min = 44.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    if (progressIndeterminate) {
                        // 服务端未返回 Content-Length 时显示不确定进度，避免长时间停在 0%
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
        confirmButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (update.hasLiteVariant && !downloading) {
                    TextButton(
                        onClick = onInstallLite,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = "精简版 ${formatSize(update.liteSize)}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
                TextButton(
                    onClick = onInstall,
                    enabled = !downloading,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = when {
                            downloading -> "下载中…"
                            update.forceUpdate -> "立即下载并安装"
                            update.hasLiteVariant -> "完整版 ${formatSize(update.apkSize)}"
                            else -> "下载并安装"
                        },
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        },
        dismissButton = {
            if (downloading) {
                TextButton(
                    onClick = onCancelDownload,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("取消下载", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else if (!update.forceUpdate) {
                TextButton(
                    onClick = onSkip,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("跳过", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
    )
}

/**
 * 把 Release 原始 Markdown 精简成适合弹窗阅读的纯文本：
 * 去掉标题/引用/加粗/行内代码标记与表格行、分隔线和链接语法，折叠多余空行。
 * 只做展示兜底，不修改 [com.wludy.rolithax.launcher.data.AppUpdateInfo.notes] 原始内容。
 */
internal fun formatReleaseNotes(markdown: String): String {
    if (markdown.isBlank()) return ""
    val out = StringBuilder()
    var lastBlank = true
    for (rawLine in markdown.lineSequence()) {
        val line = rawLine.trim()
        if (line.isEmpty()) {
            if (!lastBlank && out.isNotEmpty()) out.appendLine()
            lastBlank = true
            continue
        }
        // 表格行、分隔线、HTML 注释不进入弹窗
        if (line.startsWith("|") || line.startsWith("---") || line.startsWith("<!--")) continue
        val text = line
            .replace(Regex("^#{1,6}\\s*"), "")
            .replace(Regex("^>\\s*"), "")
            .replace(Regex("!\\[[^\\]]*\\]\\([^)]*\\)"), "")
            .replace(Regex("\\[([^\\]]+)\\]\\([^)]*\\)"), "$1")
            .replace("**", "")
            .replace("`", "")
            .trim()
        if (text.isEmpty()) continue
        out.appendLine(text)
        lastBlank = false
    }
    return out.toString().trim()
}

/** 强制更新标记：与“可跳过”形成一眼可辨的区别。 */
@Composable
private fun ForceUpdateBadge() {
    val error = MaterialTheme.colorScheme.error
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(error.copy(alpha = 0.14f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.Warning,
            contentDescription = null,
            tint = error,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = "必须更新",
            style = MaterialTheme.typography.labelMedium,
            color = error,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> "${"%.1f".format(bytes / 1024.0 / 1024.0)} MB"
    bytes >= 1024 -> "${bytes / 1024} KB"
    else -> "$bytes B"
}
