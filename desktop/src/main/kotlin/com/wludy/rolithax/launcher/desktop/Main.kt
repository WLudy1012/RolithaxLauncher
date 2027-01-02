package com.wludy.rolithax.launcher.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.wludy.rolithax.launcher.shared.DaemonInstance
import com.wludy.rolithax.launcher.shared.DaemonFile
import com.wludy.rolithax.launcher.shared.DaemonResourceTask
import com.wludy.rolithax.launcher.shared.DaemonUser
import com.wludy.rolithax.launcher.shared.DaemonProfile
import com.wludy.rolithax.launcher.data.resources.ResourceCartEntry
import com.wludy.rolithax.launcher.data.resources.ResourceIssue
import com.wludy.rolithax.launcher.data.resources.ResourceProject
import com.wludy.rolithax.launcher.shared.ResourceCenterV2Client
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

fun main() = application {
    var closeRequested by remember { mutableStateOf(false) }
    val initialSize = remember { initialDesktopSize() }
    Window(
        onCloseRequest = { closeRequested = true },
        title = "Rolithax Launcher",
        icon = painterResource("rolithax_app.png"),
        state = rememberWindowState(size = initialSize),
    ) {
        LaunchedEffect(window, initialSize) {
            window.minimumSize = java.awt.Dimension(initialSize.width.value.toInt().coerceAtMost(820), initialSize.height.value.toInt().coerceAtMost(560))
        }
        RolithaxWindowsTheme {
            Surface(Modifier.fillMaxSize()) { DesktopApp(closeRequested, { closeRequested = false }, ::exitApplication) }
        }
    }
}

@Composable
private fun DesktopApp(closeRequested: Boolean, onCancelClose: () -> Unit, onExit: () -> Unit) {
    val scope = rememberCoroutineScope()
    val controller = remember(scope) { DesktopController(scope) }
    var pendingUpdate by remember { mutableStateOf<DesktopUpdater.Update?>(null) }
    var updateBusy by remember { mutableStateOf(false) }
    var updateMessage by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        pendingUpdate = runCatching { withContext(Dispatchers.IO) { DesktopUpdater.checkForUpdate() } }.getOrNull()
    }
    DisposableEffect(controller) { onDispose { controller.close() } }
    LaunchedEffect(controller) { controller.loadSaved() }
    val state = controller.state
    val unsaved = state.editingPath != null && state.fileContent != state.originalFileContent || state.settingsInstance != null && state.settingsText != state.originalSettingsText
    var exitPrompt by remember { mutableStateOf(false) }
    LaunchedEffect(closeRequested, unsaved, state.transferring) {
        if (!closeRequested) {
            exitPrompt = false
        } else if (!exitPrompt) {
            if (!unsaved && !state.transferring) onExit() else exitPrompt = true
        }
    }
    if (closeRequested && exitPrompt) AlertDialog(
        onDismissRequest = onCancelClose,
        title = { Text("退出 Rolithax？") },
        text = {
            Text(
                when {
                    state.transferring -> "文件传输仍在进行，退出会中断传输。未保存的编辑也会丢失。"
                    unsaved -> "存在未保存的文件或实例配置，退出会丢失这些修改。"
                    else -> "文件传输已结束。确定仍要退出吗？"
                },
            )
        },
        confirmButton = { WindowsTextButton(onClick = onExit) { Text("退出") } },
        dismissButton = { WindowsTextButton(onClick = onCancelClose) { Text("继续管理") } },
    )
    DesktopContent(
        state = controller.state,
        onConnect = controller::connect,
        onSelect = controller::select,
        onRemove = controller::remove,
        onRefresh = controller::refresh,
        onAction = controller::action,
        onBrowseFiles = controller::browseFiles,
        onOpenFile = controller::openFile,
        onEditContent = controller::editContent,
        onSaveFile = controller::saveFile,
        onCloseFiles = controller::closeFiles,
        onCloseEditor = controller::closeEditor,
        onOpenConsole = controller::openConsole,
        onSendCommand = controller::sendCommand,
        onCloseConsole = controller::closeConsole,
        onOpenDetails = controller::openDetails,
        onCloseDetails = controller::closeDetails,
        onDeleteInstance = controller::deleteInstance,
        onOpenSettings = controller::openSettings,
        onEditSettings = controller::editSettings,
        onSaveSettings = controller::saveSettings,
        onCloseSettings = controller::closeSettings,
        onOpenUsers = controller::openUsers,
        onCreateUser = controller::createUser,
        onUpdateUser = controller::updateUser,
        onDeleteUser = controller::deleteUser,
        onCloseUsers = controller::closeUsers,
        onCreateInstance = controller::createInstance,
        onOpenPlugins = controller::openPlugins,
        onChangePlugin = controller::changePlugin,
        onClosePlugins = controller::closePlugins,
        onOpenResources = controller::openResources,
        onSearchResources = controller::searchResources,
        onResourceQueryChange = controller::updateResourceQuery,
        onResourceProviderChange = controller::updateResourceProvider,
        onResourceTypeChange = controller::updateResourceType,
        onResourceTargetChange = controller::updateResourceTarget,
        onOpenResource = controller::openResource,
        onCloseResource = controller::closeResource,
        onAddToResourceCart = controller::addToResourceCart,
        onRemoveFromResourceCart = controller::removeFromResourceCart,
        onResolveResourceCart = controller::resolveResourceCart,
        onConfirmResourceInstall = controller::confirmResourceInstall,
        onDismissResourceResolution = controller::dismissResourceResolution,
        onRefreshResourceTask = controller::refreshResourceTask,
        onCloseResources = controller::closeResources,
        onCancelCreation = controller::cancelCreation,
        onCloseCreation = controller::closeCreation,
        onCreateAdvanced = controller::createAdvanced,
        onAgreeEula = controller::agreeEulaAndStart,
        onDismissEula = controller::dismissEula,
        onCancelResourceTask = controller::cancelResourceTask,
        onUploadFile = controller::uploadFile,
        onDownloadFile = controller::downloadFile,
        onCancelTransfer = controller::cancelTransfer,
        onConnectSaved = controller::connectSaved,
        onRemoveSaved = controller::removeSaved,
        onOpenCoreChooser = controller::openCoreChooser,
        onChooseCore = controller::chooseCore,
        onChooseCoreVersion = controller::chooseCoreVersion,
        onChooseCoreBuild = controller::chooseCoreBuild,
        onCreateOnline = controller::createOnline,
        onCloseCoreChooser = controller::closeCoreChooser,
        onChooseCoreJava = controller::chooseCoreJava,
        onCleanupOrphan = controller::cleanupOrphan,
        onOpenProfile = controller::openProfile,
        onCreateDirectory = controller::createDirectory,
        onRenameFile = controller::renameRemoteFile,
        onDeleteFile = controller::deleteRemoteFile,
    )
    controller.state.profile?.let { profile ->
        ProfileDialog(profile, controller.state.busy, controller.state.error, controller::saveProfile, controller::closeProfile)
    }
    pendingUpdate?.let { update ->
        AlertDialog(
            onDismissRequest = { if (!updateBusy) pendingUpdate = null },
            title = { Text("发现新版本 v${update.version}") },
            text = {
                Column {
                    Text("当前 ${DesktopUpdater.currentVersion} → 新版本 ${update.version}")
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                        Text(trimUpdateNotes(update.notes))
                    }
                    updateMessage?.let { message ->
                        Spacer(Modifier.height(8.dp))
                        Text(message)
                    }
                }
            },
            confirmButton = {
                WindowsButton(
                    onClick = {
                        if (updateBusy) return@WindowsButton
                        updateBusy = true
                        updateMessage = null
                        scope.launch {
                            try {
                                val file = withContext(Dispatchers.IO) { DesktopUpdater.download(update) }
                                updateMessage = "已下载并校验：${file.absolutePath}\n解压后替换安装目录并重启即可完成更新。"
                                runCatching { java.awt.Desktop.getDesktop().open(file.parentFile) }
                            } catch (error: Exception) {
                                updateMessage = "更新下载失败：${error.message ?: "未知错误"}"
                            } finally {
                                updateBusy = false
                            }
                        }
                    },
                    enabled = !updateBusy,
                ) { Text(if (updateBusy) "下载中…" else "下载更新") }
            },
            dismissButton = {
                WindowsTextButton(onClick = { pendingUpdate = null }, enabled = !updateBusy) { Text("稍后") }
            },
        )
    }
}

/** 把 Release 的 Markdown 说明精简为适合弹窗的纯文本。 */
private fun trimUpdateNotes(notes: String): String {
    if (notes.isBlank()) return "本次更新没有提供说明。"
    val builder = StringBuilder()
    var lastBlank = true
    for (raw in notes.lineSequence()) {
        val line = raw.trim()
        if (line.isEmpty()) {
            if (!lastBlank && builder.isNotEmpty()) builder.append('\n')
            lastBlank = true
            continue
        }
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
        builder.appendLine(text)
        lastBlank = false
    }
    return builder.toString().trim().ifEmpty { "本次更新没有提供说明。" }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DesktopContent(
    state: DesktopState,
    onConnect: (String, String, String, Boolean, String) -> Unit,
    onSelect: (Long) -> Unit,
    onRemove: (Long) -> Unit,
    onRefresh: () -> Unit,
    onAction: (DaemonInstance, String) -> Unit,
    onBrowseFiles: (DaemonInstance, String) -> Unit,
    onOpenFile: (DaemonFile) -> Unit,
    onEditContent: (String) -> Unit,
    onSaveFile: () -> Unit,
    onCloseFiles: () -> Unit,
    onCloseEditor: () -> Unit,
    onOpenConsole: (DaemonInstance) -> Unit,
    onSendCommand: (String) -> Unit,
    onCloseConsole: () -> Unit,
    onOpenDetails: (DaemonInstance) -> Unit,
    onCloseDetails: () -> Unit,
    onDeleteInstance: (DaemonInstance, Boolean) -> Unit,
    onOpenSettings: (DaemonInstance) -> Unit,
    onEditSettings: (String) -> Unit,
    onSaveSettings: () -> Unit,
    onCloseSettings: () -> Unit,
    onOpenUsers: () -> Unit,
    onCreateUser: (String, String, String, String, List<String>) -> Unit,
    onUpdateUser: (DaemonUser, String, String, String, List<String>, Boolean) -> Unit,
    onDeleteUser: (DaemonUser) -> Unit,
    onCloseUsers: () -> Unit,
    onCreateInstance: (String, String, String, String, String, String, String) -> Unit,
    onOpenPlugins: (DaemonInstance, String) -> Unit,
    onChangePlugin: (String, String) -> Unit,
    onClosePlugins: () -> Unit,
    onOpenResources: (DaemonInstance) -> Unit,
    onSearchResources: (Boolean) -> Unit,
    onResourceQueryChange: (String) -> Unit,
    onResourceProviderChange: (String) -> Unit,
    onResourceTypeChange: (String) -> Unit,
    onResourceTargetChange: (String, String) -> Unit,
    onOpenResource: (ResourceProject) -> Unit,
    onCloseResource: () -> Unit,
    onAddToResourceCart: (ResourceProject) -> Unit,
    onRemoveFromResourceCart: (ResourceProject) -> Unit,
    onResolveResourceCart: () -> Unit,
    onConfirmResourceInstall: () -> Unit,
    onDismissResourceResolution: () -> Unit,
    onRefreshResourceTask: () -> Unit,
    onCloseResources: () -> Unit,
    onCancelCreation: () -> Unit,
    onCloseCreation: () -> Unit,
    onCreateAdvanced: (String) -> Unit,
    onAgreeEula: () -> Unit,
    onDismissEula: () -> Unit,
    onCancelResourceTask: () -> Unit,
    onUploadFile: (File) -> Unit,
    onDownloadFile: (DaemonFile, File) -> Unit,
    onCancelTransfer: () -> Unit,
    onConnectSaved: (SavedDaemon) -> Unit,
    onRemoveSaved: (SavedDaemon) -> Unit,
    onOpenCoreChooser: () -> Unit,
    onChooseCore: (String) -> Unit,
    onChooseCoreVersion: (String) -> Unit,
    onChooseCoreBuild: (String) -> Unit,
    onCreateOnline: (String, String, String) -> Unit,
    onCloseCoreChooser: () -> Unit,
    onChooseCoreJava: (String) -> Unit,
    onCleanupOrphan: () -> Unit,
    onOpenProfile: () -> Unit,
    onCreateDirectory: (String) -> Unit,
    onRenameFile: (DaemonFile, String) -> Unit,
    onDeleteFile: (DaemonFile) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var allowHttp by remember { mutableStateOf(false) }
    var fingerprint by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf<Pair<DaemonInstance, String>?>(null) }
    val editing = state.editingPath != null || state.settingsInstance != null
    var confirmCancelCreation by remember { mutableStateOf(false) }
    var showAdvancedCreation by remember { mutableStateOf(false) }
    var showCreateInstance by remember { mutableStateOf(false) }
    var deletingInstance by remember { mutableStateOf<DaemonInstance?>(null) }
    var deleteFiles by remember { mutableStateOf(false) }
    var discardSettings by remember { mutableStateOf(false) }
    var showConnect by remember { mutableStateOf(false) }
    var section by remember { mutableStateOf("overview") }
    LaunchedEffect(state.selectedId) { if (state.selectedId != null) section = "overview" }
    var settingsForm by remember(state.settingsInstance?.id) { mutableStateOf(true) }
    var pendingNavigation by remember { mutableStateOf<(() -> Unit)?>(null) }
    val activeInstance = state.resourceInstance ?: state.pluginsInstance ?: state.settingsInstance ?: state.consoleInstance ?: state.fileInstance ?: state.detailInstance
    val dirty = state.editingPath != null && state.fileContent != state.originalFileContent || state.settingsInstance != null && state.settingsText != state.originalSettingsText
    fun closePage() {
        onCloseCoreChooser(); onCloseUsers(); onCloseResources(); onClosePlugins()
        onCloseSettings(); onCloseConsole(); onCloseFiles(); onCloseDetails()
    }
    fun navigate(action: () -> Unit) {
        if (state.busy || state.transferring) return
        // 资源安装任务在后台由插件执行；离开页面前必须完成/取消，避免丢失任务状态与取消入口。
        if (resourceTaskBlocksNavigation(state.resourceInstance != null, state.resourceTask?.status)) {
            onCloseResources()
            return
        }
        if (dirty) pendingNavigation = { closePage(); action() } else { closePage(); action() }
    }
    fun openInstance(instance: DaemonInstance, page: String) = navigate {
        section = "instances"
        when (page) {
            "console" -> onOpenConsole(instance)
            "files" -> onBrowseFiles(instance, "")
            "settings" -> onOpenSettings(instance)
            "plugins" -> onOpenPlugins(instance, "plugins")
            "resources" -> onOpenResources(instance)
            else -> onOpenDetails(instance)
        }
    }
    val selectedTab = when {
        state.consoleInstance != null -> "console"
        state.fileInstance != null -> "files"
        state.settingsInstance != null -> "settings"
        state.pluginsInstance != null -> "plugins"
        state.resourceInstance != null -> "resources"
        else -> "details"
    }
    val title = when {
        activeInstance != null -> activeInstance.name ?: "实例 ${activeInstance.id}"
        state.coreChooser -> "在线创建"
        state.managingUsers -> "用户管理"
        section == "overview" -> "概览"
        section == "connections" -> "Daemon 连接"
        else -> "实例管理"
    }
    Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.width(224.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Image(painterResource("rolithax_app.png"), null, Modifier.size(64.dp))
                Text("Rolithax", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text("远端管理中心", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                WorkspaceNav("概览", WorkspaceIcon.Dashboard, activeInstance == null && !state.coreChooser && !state.managingUsers && section == "overview", !state.busy) { navigate { section = "overview" } }
                WorkspaceNav("实例管理", WorkspaceIcon.Server, activeInstance != null || section == "instances" && !state.coreChooser && !state.managingUsers, state.selectedId != null && !state.busy) { navigate { section = "instances" } }
                WorkspaceNav("新建实例", WorkspaceIcon.Add, state.coreChooser, state.selectedId != null && !state.busy) { navigate(onOpenCoreChooser) }
                WorkspaceNav("用户管理", WorkspaceIcon.Users, state.managingUsers, state.selectedId != null && !state.busy) { navigate(onOpenUsers) }
                HorizontalDivider(Modifier.padding(vertical = 10.dp))
                WorkspaceNav("Daemon 连接", WorkspaceIcon.Server, section == "connections" && activeInstance == null && !state.coreChooser && !state.managingUsers, !state.busy) { navigate { section = "connections" } }
                WorkspaceNav("添加连接", WorkspaceIcon.Add, enabled = !state.busy && !state.transferring) { navigate { showConnect = true } }
            }
            state.connections.firstOrNull { it.id == state.selectedId }?.let { connection ->
                Surface(color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f), shape = RoundedCornerShape(10.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("当前节点", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(connection.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        Text("会话 #${connection.id}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        WindowsTextButton(onClick = { navigate { section = "connections" } }, enabled = !state.busy) { Text("切换节点") }
                    }
                }
            }
            WorkspaceNav("我的账户", WorkspaceIcon.Users, enabled = state.selectedId != null && !state.busy) { onOpenProfile() }
        }
        Column(Modifier.weight(1f).fillMaxHeight().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(state.connections.firstOrNull { it.id == state.selectedId }?.name ?: "未连接 Daemon", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (activeInstance != null) {
                    WorkspaceInstancePicker(state.instances, !state.busy && !state.transferring) { openInstance(it, selectedTab) }
                    WindowsTextButton(onClick = { navigate { section = "instances" } }, enabled = !state.busy) { Text("返回列表") }
                }
                else WindowsOutlinedButton(onClick = onRefresh, enabled = !state.busy && state.selectedId != null && !state.managingUsers && !state.coreChooser && section != "connections") { Text("刷新") }
            }
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            state.error?.let { WorkspaceMessage(it, true) }
            state.notice?.let { WorkspaceMessage(it, false) }
            state.orphanCredentialId?.let { id ->
                WorkspaceMessage("密钥保存异常，待清理标识：$id", true)
                WindowsTextButton(onClick = onCleanupOrphan, enabled = !state.busy) { Text("清理残留密钥") }
            }
            if (state.creationId != null) {
                Text("创建进度  ${state.creationProgress}%  ·  ${state.creationMessage}", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WindowsTextButton(onClick = { confirmCancelCreation = true }, enabled = !state.busy) { Text("取消任务") }
                    WindowsTextButton(onClick = onCloseCreation, enabled = !state.busy) { Text("关闭进度") }
                }
            }
            Surface(modifier = Modifier.weight(1f).fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = if (activeInstance != null || state.managingUsers || state.coreChooser) MaterialTheme.colorScheme.surface else Color.Transparent) {
            Column(Modifier.fillMaxSize().padding(if (activeInstance != null || state.managingUsers || state.coreChooser) 18.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (activeInstance != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusLabel(activeInstance)
                    Spacer(Modifier.weight(1f))
                    WindowsTextButton(onClick = { onAction(activeInstance, "start") }, enabled = !state.busy && activeInstance.status == 0) { Text("启动") }
                    WindowsTextButton(onClick = { confirmation = activeInstance to "stop" }, enabled = !state.busy && activeInstance.status == 2) { Text("停止") }
                    WindowsTextButton(onClick = { confirmation = activeInstance to "restart" }, enabled = !state.busy) { Text("重启") }
                }
                WorkspaceTabs(selectedTab, !state.busy && !state.transferring, { page -> if (page != selectedTab) openInstance(activeInstance, page) })
            }
            if (state.coreChooser) {
                CoreChooserContent(state, onChooseCore, onChooseCoreVersion, onChooseCoreBuild, onCreateOnline, onOpenCoreChooser, onChooseCoreJava)
            } else if (state.managingUsers) {
                UserContent(state, onOpenUsers, onCreateUser, onUpdateUser, onDeleteUser)
            } else if (state.resourceInstance != null) {
                ResourceContent(
                    state = state,
                    onQueryChange = onResourceQueryChange,
                    onProviderChange = onResourceProviderChange,
                    onTypeChange = onResourceTypeChange,
                    onTargetChange = onResourceTargetChange,
                    onSearch = onSearchResources,
                    onOpenResource = onOpenResource,
                    onCloseResource = onCloseResource,
                    onAddToCart = onAddToResourceCart,
                    onRemoveFromCart = onRemoveFromResourceCart,
                    onResolveCart = onResolveResourceCart,
                    onConfirmInstall = onConfirmResourceInstall,
                    onDismissResolution = onDismissResourceResolution,
                    onRefreshTask = onRefreshResourceTask,
                    onCancelTask = onCancelResourceTask,
                )
            } else if (state.pluginsInstance != null) {
                PluginsContent(state, onOpenPlugins, onChangePlugin)
            } else if (state.settingsInstance != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    WindowsTextButton(onClick = { settingsForm = true }) { Text(if (settingsForm) "表单编辑（当前）" else "表单编辑") }
                    WindowsTextButton(onClick = { settingsForm = false }) { Text(if (!settingsForm) "JSON（当前）" else "JSON") }
                }
                if (settingsForm) InstanceSettingsEditor(state.settingsText, onEditSettings, !state.busy, Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()))
                else OutlinedTextField(state.settingsText, onEditSettings, modifier = Modifier.fillMaxWidth().weight(1f), enabled = !state.busy, textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = desktopMonospaceFont))
                WindowsButton(onClick = onSaveSettings, enabled = !state.busy && state.settingsText != state.originalSettingsText) { Text("保存配置") }
            } else if (state.detailInstance != null) {
                InstanceOverview(state, Modifier.weight(1f))
                if (!state.busy && state.instanceInfo == null) WindowsOutlinedButton(onClick = { onOpenDetails(state.detailInstance) }) { Text("重新读取") }
            } else if (state.consoleInstance != null) {
                ConsoleContent(state, onSendCommand)
            } else if (state.fileInstance != null) {
                FileContent(state, onBrowseFiles, onOpenFile, onEditContent, onSaveFile, onCloseEditor, onUploadFile, onDownloadFile, onCancelTransfer, onCreateDirectory, onRenameFile, onDeleteFile)
            } else if (section == "connections") {
                DaemonConnectionsPage(state, { id -> navigate { onSelect(id); section = "overview" } }, { id -> if (id == state.selectedId) navigate { onRemove(id) } else onRemove(id) }, { saved -> navigate { onConnectSaved(saved) } }, onRemoveSaved, { navigate { showConnect = true } }, Modifier.weight(1f))
            } else if (section == "overview") {
                DesktopOverview(state, { navigate { section = "instances" } }, { navigate { showConnect = true } }, { navigate(onOpenCoreChooser) }, Modifier.weight(1f))
            } else if (state.selectedId == null) {
                Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    WorkspaceGlyph(WorkspaceIcon.Server, Modifier.size(36.dp), MaterialTheme.colorScheme.primary)
                    Text("连接你的 Daemon", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text("从左侧选择已保存的连接，或添加一台远端服务器。连接后可管理实例、查看实时日志、编辑配置和传输文件。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    WindowsButton(onClick = { showConnect = true }, enabled = !state.busy) { Text("添加连接") }
                }
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    WindowsButton(onClick = { showCreateInstance = true }, enabled = !state.busy) { Text("新建实例") }
                    WindowsOutlinedButton(onClick = { navigate(onOpenCoreChooser) }, enabled = !state.busy) { Text("在线创建") }
                    WindowsTextButton(onClick = { showAdvancedCreation = true }, enabled = !state.busy) { Text("高级创建") }
                }
                InstanceBrowser(state, ::openInstance, { instance, action -> if (action == "start") onAction(instance, action) else confirmation = instance to action }, { deletingInstance = it; deleteFiles = false }, Modifier.weight(1f))
            }
            }
            }
        }
    }
    pendingNavigation?.let { action -> AlertDialog(
        onDismissRequest = { pendingNavigation = null }, title = { Text("放弃未保存的修改？") },
        text = { Text("切换页面将丢弃尚未保存的文件或配置修改。") },
        confirmButton = { WindowsTextButton(onClick = { pendingNavigation = null; action() }) { Text("放弃并继续") } },
        dismissButton = { WindowsTextButton(onClick = { pendingNavigation = null }) { Text("继续编辑") } },
    ) }
    if (showConnect) AlertDialog(
        onDismissRequest = { showConnect = false; key = "" },
        title = { Text("添加 Daemon 连接") },
        text = {
            Column(Modifier.width(440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("连接保存在本机，API Key 存入系统密钥库。", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(name, { name = it }, modifier = Modifier.fillMaxWidth(), label = { Text("名称（可选）") }, singleLine = true, enabled = !state.busy)
                OutlinedTextField(address, { address = it }, modifier = Modifier.fillMaxWidth(), label = { Text("地址") }, singleLine = true, enabled = !state.busy)
                OutlinedTextField(key, { key = it }, modifier = Modifier.fillMaxWidth(), label = { Text("API Key") }, singleLine = true, enabled = !state.busy, visualTransformation = PasswordVisualTransformation())
                OutlinedTextField(fingerprint, { fingerprint = it }, modifier = Modifier.fillMaxWidth(), label = { Text("证书 SHA-256 指纹（可选）") }, singleLine = true, enabled = !state.busy)
                Text("自签证书请填写通过可信渠道取得的服务器证书指纹。", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(allowHttp, { allowHttp = it }, enabled = !state.busy)
                    Text("允许 HTTP 明文连接")
                }
                if (allowHttp) Text("HTTP 会明文传输 API Key，仅适用于可信网络。", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { WindowsTextButton(onClick = { showConnect = false; onConnect(name, address, key, allowHttp, fingerprint); key = "" }, enabled = !state.busy && !editing) { Text("连接") } },
        dismissButton = { WindowsTextButton(onClick = { showConnect = false; key = "" }) { Text("取消") } },
    )
    if (confirmCancelCreation) AlertDialog(
        onDismissRequest = { confirmCancelCreation = false },
        title = { Text("取消创建任务？") },
        text = { Text("将请求 Daemon 取消创建，已创建的文件会保留。") },
        confirmButton = { WindowsTextButton(onClick = { confirmCancelCreation = false; onCancelCreation() }) { Text("取消创建") } },
        dismissButton = { WindowsTextButton(onClick = { confirmCancelCreation = false }) { Text("返回") } },
    )
    if (showAdvancedCreation) AdvancedCreationDialog(onDismiss = { showAdvancedCreation = false }, onCreate = { onCreateAdvanced(it); showAdvancedCreation = false })
    if (showCreateInstance) CreateInstanceDialog(onDismiss = { showCreateInstance = false }, onCreate = { name, core, min, max, java, args, path ->
        onCreateInstance(name, core, min, max, java, args, path); showCreateInstance = false
    })
    if (discardSettings) AlertDialog(
        onDismissRequest = { discardSettings = false },
        title = { Text("放弃未保存的设置？") },
        confirmButton = { WindowsTextButton(onClick = { discardSettings = false; onCloseSettings() }) { Text("放弃") } },
        dismissButton = { WindowsTextButton(onClick = { discardSettings = false }) { Text("取消") } },
    )
    deletingInstance?.let { instance ->
        AlertDialog(
            onDismissRequest = { deletingInstance = null },
            title = { Text("删除实例") },
            text = { Column {
                Text("确定删除 " + (instance.name ?: "实例 " + instance.id) + "？")
                Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(deleteFiles, { deleteFiles = it }); Text("同时删除实例文件（不可撤销）") }
            } },
            confirmButton = { WindowsTextButton(onClick = { deletingInstance = null; onDeleteInstance(instance, deleteFiles) }) { Text("删除") } },
            dismissButton = { WindowsTextButton(onClick = { deletingInstance = null }) { Text("取消") } },
        )
    }
    if (state.eulaRequired && state.consoleInstance != null) AlertDialog(
        onDismissRequest = onDismissEula,
        title = { Text("需要同意 Minecraft EULA") },
        text = { Text("服务器要求同意 Minecraft EULA 才能启动。确认同意后将再次提交启动请求。") },
        confirmButton = { WindowsTextButton(onClick = onAgreeEula, enabled = !state.busy) { Text("同意并启动") } },
        dismissButton = { WindowsTextButton(onClick = onDismissEula) { Text("取消") } },
    )
    confirmation?.let { (instance, action) ->
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(when (action) { "stop" -> "停止实例"; "forceExit" -> "强制结束实例"; "backup" -> "备份实例"; else -> "重启实例" }) },
            text = { Text(if (action == "forceExit") "强制结束会立即终止服务器进程，可能导致数据丢失。确定继续吗？" else "确定对 ${instance.name ?: "实例 ${instance.id}"} 执行此操作吗？") },
            confirmButton = { WindowsTextButton(onClick = { confirmation = null; onAction(instance, action) }) { Text("确定") } },
            dismissButton = { WindowsTextButton(onClick = { confirmation = null }) { Text("取消") } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.FileContent(
    state: DesktopState,
    onBrowseFiles: (DaemonInstance, String) -> Unit,
    onOpenFile: (DaemonFile) -> Unit,
    onEditContent: (String) -> Unit,
    onSaveFile: () -> Unit,
    onCloseEditor: () -> Unit,
    onUploadFile: (File) -> Unit,
    onDownloadFile: (DaemonFile, File) -> Unit,
    onCancelTransfer: () -> Unit,
    onCreateDirectory: (String) -> Unit,
    onRenameFile: (DaemonFile, String) -> Unit,
    onDeleteFile: (DaemonFile) -> Unit,
) {
    val instance = state.fileInstance ?: return
    val editingPath = state.editingPath
    var confirmDiscard by remember(editingPath) { mutableStateOf(false) }
    var structured by remember(editingPath) { mutableStateOf(editingPath?.substringAfterLast('/')?.equals("server.properties", ignoreCase = true) == true) }
    var pendingUpload by remember { mutableStateOf<File?>(null) }
    var query by remember(state.filePath) { mutableStateOf("") }
    var creatingDirectory by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<DaemonFile?>(null) }
    var deleting by remember { mutableStateOf<DaemonFile?>(null) }
    var newName by remember { mutableStateOf("") }
    if (editingPath != null) {
        Text(editingPath, style = MaterialTheme.typography.titleMedium)
        if (editingPath.substringAfterLast('/').equals("server.properties", ignoreCase = true)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (structured) WindowsButton(onClick = { structured = true }) { Text("结构化") }
                else WindowsOutlinedButton(onClick = { structured = true }) { Text("结构化") }
                if (!structured) WindowsButton(onClick = { structured = false }) { Text("文本") }
                else WindowsOutlinedButton(onClick = { structured = false }) { Text("文本") }
            }
        }
        if (structured) {
            ServerPropertiesEditor(state.fileContent, !state.busy, onEditContent, Modifier.fillMaxWidth().weight(1f))
        } else {
            OutlinedTextField(
                value = state.fileContent,
                onValueChange = onEditContent,
                modifier = Modifier.fillMaxWidth().weight(1f),
                enabled = !state.busy,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WindowsButton(onClick = onSaveFile, enabled = !state.busy) { Text("保存") }
            WindowsOutlinedButton(onClick = { if (state.fileContent != state.originalFileContent) confirmDiscard = true else onCloseEditor() }, enabled = !state.busy) { Text("关闭编辑器") }
        }
        if (confirmDiscard) {
            AlertDialog(
                onDismissRequest = { confirmDiscard = false },
                title = { Text("放弃未保存的修改？") },
                confirmButton = { WindowsTextButton(onClick = { confirmDiscard = false; onCloseEditor() }) { Text("放弃") } },
                dismissButton = { WindowsTextButton(onClick = { confirmDiscard = false }) { Text("取消") } },
            )
        }
    } else {
        Text("/" + state.filePath, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            WindowsOutlinedButton(onClick = { onBrowseFiles(instance, state.filePath.substringBeforeLast('/', "")) }, enabled = !state.busy && state.filePath.isNotEmpty()) { Text("上一级") }
            WindowsOutlinedButton(onClick = { onBrowseFiles(instance, state.filePath) }, enabled = !state.busy) { Text("刷新") }
            WindowsOutlinedButton(onClick = { pendingUpload = selectLocalFile(false) }, enabled = !state.busy) { Text("上传") }
            WindowsOutlinedButton(onClick = { newName = ""; creatingDirectory = true }, enabled = !state.busy && !state.transferring) { Text("新建文件夹") }
        }
        WindowsSearchField(query, { query = it }, "搜索当前目录", Modifier.fillMaxWidth())
        if (state.transferring) WindowsOutlinedButton(onClick = onCancelTransfer) { Text("取消传输") }
        if (!state.busy && state.files.isEmpty() && state.error == null) Text("此目录为空。")
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(state.files.filter { it.name.contains(query, true) }.sortedWith(compareBy<DaemonFile> { it.type != "folder" }.thenBy { it.name.lowercase() }), key = { it.name }) { file ->
                RemoteFileRow(file, !state.busy && !state.transferring, { onOpenFile(file) },
                    { selectLocalFile(true, file.name)?.let { onDownloadFile(file, it) } },
                    { renaming = file; newName = file.name }, { deleting = file })
            }
        }
    }
    if (creatingDirectory || renaming != null) AlertDialog(
        onDismissRequest = { creatingDirectory = false; renaming = null },
        title = { Text(if (creatingDirectory) "新建文件夹" else "重命名") },
        text = { OutlinedTextField(newName, { newName = it }, label = { Text("名称") }, singleLine = true) },
        confirmButton = { WindowsTextButton(onClick = {
            if (creatingDirectory) onCreateDirectory(newName) else renaming?.let { onRenameFile(it, newName) }
            creatingDirectory = false; renaming = null
        }, enabled = newName.isNotBlank() && !state.busy) { Text("确定") } },
        dismissButton = { WindowsTextButton(onClick = { creatingDirectory = false; renaming = null }) { Text("取消") } },
    )
    deleting?.let { file -> AlertDialog(
        onDismissRequest = { deleting = null }, title = { Text("删除“${file.name}”？") },
        text = { Text(if (file.type == "folder") "文件夹及其全部内容将被递归删除，此操作不可撤销。" else "文件将从远端服务器永久删除，此操作不可撤销。") },
        confirmButton = { WindowsTextButton(onClick = { deleting = null; onDeleteFile(file) }, enabled = !state.busy) { Text("删除", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { WindowsTextButton(onClick = { deleting = null }) { Text("取消") } },
    ) }
    pendingUpload?.let { file -> AlertDialog(
        onDismissRequest = { pendingUpload = null },
        title = { Text("上传文件") },
        text = { Text("将上传 " + file.name + "。应用会检查同名文件，但 Daemon 未提供并发覆盖保护，其他客户端同时创建同名文件时仍可能被覆盖。") },
        confirmButton = { WindowsTextButton(onClick = { pendingUpload = null; onUploadFile(file) }) { Text("确认上传") } },
        dismissButton = { WindowsTextButton(onClick = { pendingUpload = null }) { Text("取消") } },
    ) }
}

@Composable
internal fun ColumnScope.ConsoleContent(state: DesktopState, onSendCommand: (String) -> Unit) {
    var command by remember(state.consoleInstance?.id) { mutableStateOf("") }
    var query by remember(state.consoleInstance?.id) { mutableStateOf("") }
    var follow by remember { mutableStateOf(true) }
    var history by remember(state.consoleInstance?.id) { mutableStateOf(emptyList<String>()) }
    var historyIndex by remember(state.consoleInstance?.id) { mutableStateOf(0) }
    val clipboard = LocalClipboardManager.current
    val lines = remember(state.consoleLines, query) { if (query.isBlank()) state.consoleLines else state.consoleLines.filter { it.contains(query, true) } }
    val scroll = rememberLazyListState()
    fun send() {
        if (command.isBlank() || !state.consoleConnected) return
        onSendCommand(command)
        history = (history + command).takeLast(50)
        historyIndex = history.size
        command = ""
    }
    LaunchedEffect(lines, follow, query) {
        if (follow && lines.isNotEmpty()) scroll.scrollToItem(lines.lastIndex)
    }
    Surface(
        modifier = Modifier.weight(1f).fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(6.dp),
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("日志输出", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    if (state.consoleConnected) "● 已连接" else "● 未连接",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (state.consoleConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
                WindowsSearchField(query, { query = it }, "搜索日志", Modifier.width(200.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(follow, { follow = it })
                    Text("跟随输出", style = MaterialTheme.typography.bodyMedium)
                }
                WindowsTextButton(onClick = { clipboard.setText(AnnotatedString(lines.joinToString("\n"))) }, enabled = lines.isNotEmpty()) { Text("复制日志") }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
            SelectionContainer(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize().background(Color(0xFF14161A)).padding(horizontal = 14.dp, vertical = 10.dp), state = scroll) {
                    if (lines.isEmpty()) item { Text(if (query.isNotBlank()) "没有匹配的日志" else "等待服务器输出…", color = Color(0xFF9AA6B4), style = MaterialTheme.typography.bodyMedium) }
                    items(lines) { line -> Text(line, color = Color(0xFFD8DEE9), style = MaterialTheme.typography.bodyMedium, fontFamily = desktopMonospaceFont) }
                }
            }
            }
            Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(command, { command = it }, label = { Text("服务器命令") }, placeholder = { Text("Enter 发送 · ↑↓ 浏览历史") }, singleLine = true, modifier = Modifier.weight(1f).onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) false else when (event.key) {
                        Key.Enter, Key.NumPadEnter -> { send(); true }
                        Key.DirectionUp -> if (history.isNotEmpty()) { historyIndex = (historyIndex - 1).coerceAtLeast(0); command = history[historyIndex]; true } else false
                        Key.DirectionDown -> if (history.isNotEmpty()) { historyIndex = (historyIndex + 1).coerceAtMost(history.size); command = history.getOrNull(historyIndex).orEmpty(); true } else false
                        else -> false
                    }
                }, enabled = state.consoleConnected)
                WindowsButton(onClick = ::send, enabled = state.consoleConnected && command.isNotBlank()) { Text("发送") }
            }
        }
    }
}

@Composable
private fun UserContent(
    state: DesktopState,
    onRefresh: () -> Unit,
    onCreate: (String, String, String, String, List<String>) -> Unit,
    onUpdate: (DaemonUser, String, String, String, List<String>, Boolean) -> Unit,
    onDelete: (DaemonUser) -> Unit,
) {
    var showCreate by remember { mutableStateOf(false) }
    var editingUser by remember { mutableStateOf<DaemonUser?>(null) }
    var deletingUser by remember { mutableStateOf<DaemonUser?>(null) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        WindowsButton(onClick = { showCreate = true }, enabled = !state.busy) { Text("新建用户") }
        WindowsOutlinedButton(onClick = onRefresh, enabled = !state.busy) { Text("刷新") }
    }
    if (!state.busy && state.users.isEmpty() && state.error == null) Text("没有用户。")
    LazyColumn {
        items(state.users) { user ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text((user.name ?: user.username ?: "未知用户") + "  ·  " + (user.role ?: "未知角色"), modifier = Modifier.weight(1f))
                WindowsTextButton(onClick = { editingUser = user }, enabled = !state.busy && user.id != null && user.role?.lowercase() in setOf("user", "admin") && !user.username.orEmpty().equals("MSLX Manger", true) && !user.username.orEmpty().equals("MSLX Manager", true)) { Text("编辑") }
                WindowsTextButton(onClick = { deletingUser = user }, enabled = !state.busy && user.id != null && user.role != "system") { Text("删除") }
            }
        }
    }
    if (showCreate) UserEditor(null, state.userResources, onDismiss = { showCreate = false }, onSave = { username, password, name, role, resources, _ ->
        if (username.isNotBlank() && password.isNotBlank()) { onCreate(username, password, name, role, resources); showCreate = false }
    })
    editingUser?.let { user -> UserEditor(user, state.userResources, onDismiss = { editingUser = null }, onSave = { _, password, name, role, resources, reset ->
        onUpdate(user, name, password, role, resources, reset); editingUser = null
    }) }
    deletingUser?.let { user -> AlertDialog(
        onDismissRequest = { deletingUser = null },
        title = { Text("删除用户") },
        text = { Text("确定删除 " + (user.username ?: user.name ?: "该用户") + "？") },
        confirmButton = { WindowsTextButton(onClick = { deletingUser = null; onDelete(user) }) { Text("删除") } },
        dismissButton = { WindowsTextButton(onClick = { deletingUser = null }) { Text("取消") } },
    ) }
}

@Composable
private fun UserEditor(user: DaemonUser?, options: List<UserResource>, onDismiss: () -> Unit, onSave: (String, String, String, String, List<String>, Boolean) -> Unit) {
    var username by remember(user?.id) { mutableStateOf(user?.username.orEmpty()) }
    var name by remember(user?.id) { mutableStateOf(user?.name.orEmpty()) }
    var password by remember(user?.id) { mutableStateOf("") }
    var admin by remember(user?.id) { mutableStateOf(user?.role.equals("admin", true)) }
    var selected by remember(user?.id) { mutableStateOf(user?.resources.orEmpty()) }
    var resetKey by remember(user?.id) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (user == null) "新建用户" else "编辑用户") },
        text = { Column(Modifier.height(380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(username, { username = it }, label = { Text("用户名") }, singleLine = true, enabled = user == null)
            OutlinedTextField(name, { name = it }, label = { Text("显示名称") }, singleLine = true)
            OutlinedTextField(password, { password = it }, label = { Text(if (user == null) "密码" else "新密码（留空不修改）") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(admin, { admin = it }); Text("管理员") }
            if (user != null) Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(resetKey, { resetKey = it }); Text("重置 API Key（旧 Key 将失效）") }
            if (!admin) {
                Text("资源权限")
                options.forEach { option -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(option.value in selected, { checked -> selected = if (checked) selected + option.value else selected - option.value })
                    Text(option.label)
                } }
            }
        } },
        confirmButton = { WindowsTextButton(onClick = { onSave(username, password, name, if (admin) "admin" else "user", selected.distinct(), resetKey) }, enabled = user != null || username.isNotBlank() && password.isNotBlank()) { Text("保存") } },
        dismissButton = { WindowsTextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun CreateInstanceDialog(onDismiss: () -> Unit, onCreate: (String, String, String, String, String, String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var core by remember { mutableStateOf("server.jar") }
    var min by remember { mutableStateOf("1024") }
    var max by remember { mutableStateOf("4096") }
    var java by remember { mutableStateOf("") }
    var args by remember { mutableStateOf("") }
    var path by remember { mutableStateOf("") }
    val valid = name.isNotBlank() && core.isNotBlank() && (min.toIntOrNull() ?: 0) > 0 && (max.toIntOrNull() ?: 0) >= (min.toIntOrNull() ?: Int.MAX_VALUE)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新建远端实例") },
        text = { Column(Modifier.height(440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("使用 Daemon 主机上已有的服务端核心。创建任务提交后请刷新列表查看结果。")
            OutlinedTextField(name, { name = it }, label = { Text("实例名称") }, singleLine = true)
            OutlinedTextField(core, { core = it }, label = { Text("核心文件名") }, singleLine = true)
            OutlinedTextField(min, { min = it }, label = { Text("最小内存 MB") }, singleLine = true)
            OutlinedTextField(max, { max = it }, label = { Text("最大内存 MB") }, singleLine = true)
            OutlinedTextField(java, { java = it }, label = { Text("Java 路径（可选）") }, singleLine = true)
            OutlinedTextField(args, { args = it }, label = { Text("启动参数（可选）") }, singleLine = true)
            OutlinedTextField(path, { path = it }, label = { Text("远端实例路径（可选）") }, singleLine = true)
        } },
        confirmButton = { WindowsTextButton(onClick = { onCreate(name, core, min, max, java, args, path) }, enabled = valid) { Text("创建") } },
        dismissButton = { WindowsTextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun PluginsContent(state: DesktopState, onOpen: (DaemonInstance, String) -> Unit, onChange: (String, String) -> Unit) {
    val instance = state.pluginsInstance ?: return
    var deleting by remember { mutableStateOf<String?>(null) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        WindowsOutlinedButton(onClick = { onOpen(instance, "plugins") }, enabled = !state.busy) { Text(if (state.pluginsMode == "plugins") "● 插件" else "插件") }
        WindowsOutlinedButton(onClick = { onOpen(instance, "mods") }, enabled = !state.busy) { Text(if (state.pluginsMode == "mods") "● 模组" else "模组") }
        WindowsOutlinedButton(onClick = { onOpen(instance, state.pluginsMode) }, enabled = !state.busy) { Text("刷新") }
    }
    val data = state.pluginsData
    if (data != null) {
        val entries = data.jarFiles.map { it to false } + data.clientJarFiles.map { it to false } + data.disableJarFiles.map { it to true }
        if (entries.isEmpty()) Text("没有插件或模组。")
        LazyColumn {
            items(entries) { (name, disabled) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name + if (disabled) "（已禁用）" else "", modifier = Modifier.weight(1f))
                    WindowsTextButton(onClick = { onChange(name, if (disabled) "enable" else "disable") }, enabled = !state.busy) { Text(if (disabled) "启用" else "禁用") }
                    WindowsTextButton(onClick = { deleting = name }, enabled = !state.busy) { Text("删除") }
                }
            }
        }
    }
    deleting?.let { target -> AlertDialog(
        onDismissRequest = { deleting = null },
        title = { Text("删除插件或模组") },
        text = { Text("确定删除 " + target + "？") },
        confirmButton = { WindowsTextButton(onClick = { deleting = null; onChange(target, "delete") }) { Text("删除") } },
        dismissButton = { WindowsTextButton(onClick = { deleting = null }) { Text("取消") } },
    ) }
}

@Composable
private fun ResourceContent(
    state: DesktopState,
    onQueryChange: (String) -> Unit,
    onProviderChange: (String) -> Unit,
    onTypeChange: (String) -> Unit,
    onTargetChange: (String, String) -> Unit,
    onSearch: (Boolean) -> Unit,
    onOpenResource: (ResourceProject) -> Unit,
    onCloseResource: () -> Unit,
    onAddToCart: (ResourceProject) -> Unit,
    onRemoveFromCart: (ResourceProject) -> Unit,
    onResolveCart: () -> Unit,
    onConfirmInstall: () -> Unit,
    onDismissResolution: () -> Unit,
    onRefreshTask: () -> Unit,
    onCancelTask: () -> Unit,
) {
    val task = state.resourceTask
    val taskRunning = resourceTaskActive(task?.status)
    val targetIssues = remember(state.resourceTargetVersion, state.resourceTargetLoader, state.resourceCart) {
        resourceTargetBlockingIssues(state.resourceTargetVersion, state.resourceTargetLoader, state.resourceCart)
    }
    val resolution = state.resourceResolution
    val canInstall = !state.busy && !state.resourceResolving && !state.resourceInstalling && !taskRunning &&
        resourceResolutionReady(resolution, targetIssues)
    val targetLocked = state.busy || state.resourceSearching || state.resourceResolving || state.resourceInstalling || taskRunning
    val cartMutationLocked = targetLocked || state.resourceDetailLoading
    val detail = state.resourceProject
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ResourceTaskRow(task = task, busy = state.busy, onRefresh = onRefreshTask, onCancel = onCancelTask)
        if (detail != null) {
            ResourceDetailContent(
                state = state,
                project = detail,
                targetIssues = targetIssues,
                locked = targetLocked || state.resourceDetailLoading,
                modifier = Modifier.weight(1f),
                onBack = onCloseResource,
                onRetry = { onOpenResource(detail) },
                onAdd = onAddToCart,
                onRemove = onRemoveFromCart,
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = state.resourceQuery,
                    onValueChange = onQueryChange,
                    label = { Text("搜索资源") },
                    placeholder = { Text("例如：锂、LuckPerms、JEI") },
                    singleLine = true,
                    enabled = !state.busy && !state.resourceSearching,
                    modifier = Modifier.weight(1.6f),
                )
                ResourceDropdown(
                    label = "来源",
                    valueLabel = resourceProviderLabel(state.resourceProviderId),
                    options = listOf(
                        ResourceCenterV2Client.PROVIDER_ALL to "全部来源",
                        ResourceCenterV2Client.PROVIDER_MODRINTH to "Modrinth",
                        ResourceCenterV2Client.PROVIDER_CURSEFORGE to "CurseForge",
                        ResourceCenterV2Client.PROVIDER_MCIM to "MCIM 国内镜像",
                    ),
                    enabled = !state.busy && !state.resourceSearching,
                    onSelect = onProviderChange,
                    modifier = Modifier.weight(0.9f),
                )
                // 仅单独选择 CurseForge 时限制为 mod；MCIM 国内镜像允许 mod/plugin/modpack/datapack。
                val typeOptions = RESOURCE_TYPES
                    .filter { state.resourceProviderId != ResourceCenterV2Client.PROVIDER_CURSEFORGE || it == "mod" }
                    .map { it to resourceTypeLabel(it) }
                ResourceDropdown(
                    label = "类型",
                    valueLabel = resourceTypeLabel(state.resourceType),
                    options = typeOptions,
                    enabled = !state.busy && !state.resourceSearching,
                    onSelect = onTypeChange,
                    modifier = Modifier.weight(0.7f),
                )
                WindowsButton(
                    onClick = { onSearch(false) },
                    enabled = !state.busy && !state.resourceSearching,
                ) { Text(if (state.resourceSearching) "搜索中…" else "搜索") }
            }
            Text(
                resourceProviderDescription(state.resourceProviderId),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = state.resourceTargetVersion,
                    onValueChange = { onTargetChange(it, state.resourceTargetLoader) },
                    label = { Text("目标 Minecraft 版本") },
                    placeholder = { Text("例如 1.21.1") },
                    singleLine = true,
                    enabled = !targetLocked,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = state.resourceTargetLoader,
                    onValueChange = { onTargetChange(state.resourceTargetVersion, it) },
                    label = { Text("加载器") },
                    placeholder = { Text("例如 fabric / paper / vanilla") },
                    singleLine = true,
                    enabled = !targetLocked,
                    modifier = Modifier.weight(1f),
                )
                Text("从实例核心预填，可修改", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                "点击资源进入详情，无需选择版本；安装前自动解析兼容版本、依赖与冲突。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("安装清单 (${state.resourceCart.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (state.resourceCart.isNotEmpty()) {
                    Text(
                        "目标：" + state.resourceTargetVersion.trim().ifBlank { "未填写版本" } + " · " + state.resourceTargetLoader.trim().ifBlank { "未填写加载器" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.weight(1f))
                WindowsOutlinedButton(
                    onClick = onResolveCart,
                    enabled = state.resourceCart.isNotEmpty() && !state.busy && !state.resourceResolving && !state.resourceInstalling && !taskRunning,
                ) { Text(if (state.resourceResolving) "解析中…" else "自动解析") }
                if (resolution != null) {
                    WindowsButton(
                        onClick = onConfirmInstall,
                        enabled = canInstall,
                    ) { Text(if (state.resourceInstalling) "提交中…" else "确认安装") }
                    WindowsTextButton(
                        onClick = onDismissResolution,
                        enabled = !state.busy && !state.resourceResolving && !state.resourceInstalling,
                    ) { Text("取消") }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.resourceCart.isNotEmpty() || resolution != null || state.resourceResolving || state.resourceInstalling) {
                        item(key = "resource-cart") {
                            ResourceCartPanel(state = state, locked = cartMutationLocked, onRemove = onRemoveFromCart)
                        }
                    }
                    item(key = "resource-list-header") {
                        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (state.resourceHasSearched) "搜索结果 (${state.resourceProjects.size})" else "资源列表",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                if (state.resourceProviderId == ResourceCenterV2Client.PROVIDER_MCIM) {
                                    "来源：MCIM 国内镜像（按 Modrinth / CurseForge 归源） · 仅显示服务端可用项"
                                } else {
                                    "来源：Modrinth / CurseForge · 仅显示服务端可用项"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (!state.resourceHasSearched && !state.resourceSearching && state.resourceProjects.isEmpty()) {
                        item(key = "resource-hint") {
                            Text(
                                "输入关键词并点击“搜索”浏览资源；也可以留空关键词直接浏览当前目标版本与加载器下的资源。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else if (state.resourceHasSearched && state.resourceProjects.isEmpty() && state.resourceOffsets.isEmpty() &&
                        !state.resourceSearching && state.error == null) {
                        item(key = "resource-empty") {
                            Text(
                                "没有找到匹配的资源，请调整关键词、来源、类型或目标版本后重试。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    items(state.resourceProjects, key = { resourceProjectKey(it) + ":" + it.type }) { project ->
                        ResourceProjectCard(
                            project = project,
                            inCart = cartContainsResource(state.resourceCart, project),
                            enabled = !state.busy && !state.resourceSearching && !state.resourceDetailLoading,
                            onClick = { onOpenResource(project) },
                        )
                    }
                    if (state.resourceOffsets.isNotEmpty()) {
                        item(key = "resource-load-more") {
                            WindowsButton(onClick = { onSearch(true) }, enabled = !targetLocked && !state.resourceDetailLoading) {
                                Text(if (state.resourceProjects.isEmpty()) "继续扫描兼容资源" else "加载更多资源")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ResourceTaskRow(task: DaemonResourceTask?, busy: Boolean, onRefresh: () -> Unit, onCancel: () -> Unit) {
    if (task == null) return
    val active = resourceTaskActive(task.status)
    val progress = task.progress.coerceIn(0, 100)
    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "安装任务：${resourceTaskStatusLabel(task.status)} $progress%",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                WindowsOutlinedButton(onClick = onRefresh, enabled = !busy) { Text("刷新状态") }
                WindowsOutlinedButton(onClick = onCancel, enabled = !busy && active) { Text("取消安装") }
            }
            if (active || progress > 0) {
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                )
            }
            if (task.message.isNotBlank()) {
                Text(task.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (task.installedFiles.isNotEmpty()) {
                Text("已安装文件：${task.installedFiles.joinToString("、")}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ResourceCartPanel(state: DesktopState, locked: Boolean, onRemove: (ResourceProject) -> Unit) {
    val resolution = state.resourceResolution
    val resolvedByKey = resolution?.entries.orEmpty().associateBy { resourceEntryKey(it) }
    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (state.resourceResolving) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text("正在自动解析兼容版本、依赖与冲突…", style = MaterialTheme.typography.bodyMedium)
                }
            } else if (state.resourceInstalling) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text("正在提交安装任务…", style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (state.resourceCart.isNotEmpty()) {
                Text(
                    if (resolution == null) "待自动解析的清单" else "自动选择的版本（根资源）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                state.resourceCart.forEach { project ->
                    val entry = resolvedByKey[resourceProjectKey(project)]
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(project.name.ifBlank { project.id }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                buildString {
                                    append(resourceProviderLabel(project.providerId))
                                    append(" · ")
                                    append(resourceTypeLabel(project.type))
                                    append(" · ")
                                    append(
                                        when {
                                            entry != null -> "版本 ${resourceVersionLabel(entry)}"
                                            resolution == null -> "版本待自动解析"
                                            else -> "未解析"
                                        },
                                    )
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        WindowsTextButton(onClick = { onRemove(project) }, enabled = !locked) { Text("移除") }
                    }
                }
            }
            if (resolution != null) {
                val autoAdded = resolutionAutoAddedEntries(state.resourceCart, resolution)
                if (autoAdded.isNotEmpty()) {
                    Text("自动补齐的必需依赖 (${autoAdded.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    autoAdded.forEach { entry -> ResolvedEntryRow(entry) }
                }
                if (resolution.issues.isNotEmpty()) {
                    Text("解析说明", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    resolution.issues.forEach { issue -> ResourceIssueRow(issue) }
                }
                when {
                    resolution.blocked -> Text(
                        "解析被阻断，无法安装；请根据以上说明调整清单或目标后重新自动解析。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    resolution.entries.isEmpty() -> Text(
                        "没有可安装的兼容版本，请查看清单说明。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    else -> Text(
                        "以上版本及必需依赖将安装到当前实例；已安装资源的跨项目冲突可能仍需人工确认。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (state.resourceCart.isNotEmpty() && !state.resourceResolving && !state.resourceInstalling) {
                Text(
                    "点击“自动解析”，将按目标实例自动选择兼容版本、补齐必需依赖并检查冲突。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ResolvedEntryRow(entry: ResourceCartEntry) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(entry.project.name.ifBlank { entry.project.id }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                "自动补齐依赖 · ${resourceProviderLabel(entry.providerId)} · ${resourceTypeLabel(entry.project.type)} · 版本 ${resourceVersionLabel(entry)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ResourceIssueRow(issue: ResourceIssue) {
    val color = run {
        val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
        when (issue.severity) {
            ResourceIssue.Severity.BLOCKING -> MaterialTheme.colorScheme.error
            ResourceIssue.Severity.WARNING -> if (dark) Color(0xFFFFB74D) else Color(0xFF9A5B00)
            ResourceIssue.Severity.INFO -> MaterialTheme.colorScheme.primary
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
        Surface(color = color.copy(alpha = 0.14f), shape = RoundedCornerShape(4.dp)) {
            Text(
                issue.severity.name,
                style = MaterialTheme.typography.labelSmall,
                color = color,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        Text(issue.message, style = MaterialTheme.typography.bodySmall, color = color, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun ResourceProjectCard(project: ResourceProject, inCart: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        project.name.ifBlank { project.id },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    ResourceTag(resourceProviderLabel(project.providerId))
                    ResourceTag(resourceTypeLabel(project.type))
                    if (inCart) ResourceTag("已在清单", prominent = true)
                }
                Text(
                    buildString {
                        val author = project.author.trim()
                        if (author.isNotEmpty()) append("作者：").append(author).append(" · ")
                        append(resourceProviderLabel(project.providerId))
                        if (project.downloads > 0) append(" · 下载 ").append(project.downloads)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    project.summary.ifBlank { "该来源未提供摘要。" },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text("查看详情 ›", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun ResourceDetailContent(
    state: DesktopState,
    project: ResourceProject,
    targetIssues: List<ResourceIssue>,
    locked: Boolean,
    modifier: Modifier = Modifier,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onAdd: (ResourceProject) -> Unit,
    onRemove: (ResourceProject) -> Unit,
) {
    val inCart = cartContainsResource(state.resourceCart, project)
    val description = resourceDescriptionText(project.description)
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WindowsOutlinedButton(onClick = onBack, enabled = !state.busy) { Text("← 返回资源列表") }
            Spacer(Modifier.weight(1f))
            if (inCart) {
                WindowsOutlinedButton(onClick = { onRemove(project) }, enabled = !locked) { Text("从安装清单移除") }
            } else {
                WindowsButton(onClick = { onAdd(project) }, enabled = !locked) { Text("加入安装清单") }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                project.name.ifBlank { project.id },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            ResourceTag(resourceProviderLabel(project.providerId), prominent = true)
            ResourceTag(resourceTypeLabel(project.type))
        }
        Text(
            buildString {
                if (project.author.isNotBlank()) append("作者：").append(project.author).append(" · ")
                append("来源：").append(resourceProviderLabel(project.providerId))
                append(" · 类型：").append(resourceTypeLabel(project.type))
                if (project.loaders.isNotEmpty()) append(" · 支持加载器：").append(project.loaders.joinToString(" / "))
                if (project.gameVersions.isNotEmpty()) {
                    append(" · 游戏版本：").append(project.gameVersions.take(6).joinToString(", "))
                    if (project.gameVersions.size > 6) append("…")
                }
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (project.summary.isNotBlank()) Text(project.summary, style = MaterialTheme.typography.bodyLarge)
        Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "安装目标：" + (state.resourceInstance?.name ?: "实例 ${state.resourceInstance?.id ?: ""}"),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    "Minecraft " + state.resourceTargetVersion.trim().ifBlank { "未填写" } + " · 加载器 " + state.resourceTargetLoader.trim().ifBlank { "未填写" },
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (targetIssues.isNotEmpty()) {
                    Text(targetIssues.joinToString(" ") { it.message }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Text(
                    "无需选择版本：加入安装清单后点击“自动解析”，按目标实例自动选择兼容版本、补齐必需依赖并检查冲突。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (inCart) {
            Text("已在安装清单中；版本将在“自动解析”时统一确定，解析完成后再确认安装。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        Text("资源介绍", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        when {
            state.resourceDetailLoading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("正在加载资源详情…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            state.resourceDetailError != null -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(state.resourceDetailError, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                WindowsOutlinedButton(onClick = onRetry, enabled = !state.busy) { Text("重试加载详情") }
            }
            description.isBlank() -> Text(
                "该来源没有提供更多介绍。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> SelectionContainer {
                Text(description, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun ResourceDropdown(
    label: String,
    valueLabel: String,
    options: List<Pair<String, String>>,
    enabled: Boolean,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        WindowsOutlinedButton(onClick = { expanded = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text("$label：$valueLabel", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Text(" ▾")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (value, text) ->
                DropdownMenuItem(
                    text = { Text(text) },
                    onClick = {
                        expanded = false
                        onSelect(value)
                    },
                    enabled = enabled,
                )
            }
        }
    }
}

@Composable
private fun ResourceTag(text: String, prominent: Boolean = false) {
    Surface(
        color = if (prominent) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(4.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = if (prominent) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            maxLines = 1,
        )
    }
}

@Composable
private fun AdvancedCreationDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var content by remember { mutableStateOf("""{
  "name": "",
  "core": "server.jar",
  "minM": 1024,
  "maxM": 4096,
  "dockerImage": "MSLX://DockerImage/Java/25",
  "dockerPorts": "25565:25565",
  "mcdr": false,
  "mcdrPython": "python",
  "mcdrHandler": null,
  "coreUrl": null,
  "coreSha256": null,
  "coreMirrors": [],
  "coreFileKey": null,
  "packageUrl": null,
  "packageSha256": null,
  "packageLocalPath": null,
  "packageFileKey": null
}""") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("高级创建参数") },
        text = { Column { Text("支持 Docker、MCDR、远端核心与整合包。下载 URL 必须同时提供完整 SHA-256。")
            OutlinedTextField(content, { content = it }, modifier = Modifier.fillMaxWidth().height(400.dp))
        } },
        confirmButton = { WindowsTextButton(onClick = { onCreate(content) }) { Text("提交") } },
        dismissButton = { WindowsTextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private fun selectLocalFile(save: Boolean, suggestedName: String = ""): File? {
    val dialog = FileDialog(null as Frame?, if (save) "下载文件" else "选择上传文件", if (save) FileDialog.SAVE else FileDialog.LOAD)
    return try {
        if (save) dialog.file = suggestedName
        dialog.isVisible = true
        val name = dialog.file ?: return null
        val directory = dialog.directory ?: return null
        File(directory, name)
    } finally { dialog.dispose() }
}

@Composable
private fun CoreChooserContent(
    state: DesktopState,
    onCore: (String) -> Unit,
    onVersion: (String) -> Unit,
    onBuild: (String) -> Unit,
    onCreate: (String, String, String) -> Unit,
    onRestart: () -> Unit,
    onChooseJava: (String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var min by remember { mutableStateOf("1024") }
    var max by remember { mutableStateOf("4096") }
    var confirmJava by remember { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Image(painterResource("msl_logo.png"), contentDescription = "MSL Logo", modifier = Modifier.size(32.dp))
        Text("MSLAPI 下载服务由 MSL 开服器提供")
        WindowsTextButton(onClick = { uriHandler.openUri("https://mslmc.cn") }) { Text("MSL 官网") }
    }
    WindowsTextButton(onClick = onRestart, enabled = !state.busy) { Text("重新选择核心") }
    if (state.coreDownload != null) {
        Text("核心：" + state.selectedCore + " 版本：" + state.selectedCoreVersion)
        Text("已取得完整 SHA-256；下载由 Daemon 进行。")
        if (!state.coreIsBedrock) {
            state.coreJavaRecommendation?.let { Text("建议使用 Java " + it) }
            Text("Java 环境：" + state.coreJavaPath.ifBlank { "Daemon 默认" }, style = MaterialTheme.typography.bodySmall)
            if (state.coreJavaOptions.isEmpty()) Text("未获取到 Java 环境，将使用 Daemon 默认设置。", style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth().height(95.dp)) {
                LazyColumn {
                    item { WindowsTextButton(onClick = { onChooseJava("") }, enabled = !state.busy) { Text("Daemon 默认") } }
                    items(state.coreJavaOptions) { java ->
                        WindowsTextButton(onClick = { onChooseJava(java.path) }, enabled = !state.busy && java.path.isNotBlank()) { Text(java.version + "  " + java.path) }
                    }
                }
            }
        }
        OutlinedTextField(name, { name = it }, label = { Text("实例名称") }, singleLine = true, enabled = !state.busy)
        OutlinedTextField(min, { min = it }, label = { Text("最小内存 MB") }, singleLine = true, enabled = !state.busy)
        OutlinedTextField(max, { max = it }, label = { Text("最大内存 MB") }, singleLine = true, enabled = !state.busy)
        val selectedMajor = state.coreJavaOptions.firstOrNull { it.path == state.coreJavaPath }?.let { javaMajor(it.version) }
        val mismatch = !state.coreIsBedrock && selectedMajor != null && state.coreJavaRecommendation != null && selectedMajor != state.coreJavaRecommendation
        WindowsButton(onClick = { if (mismatch) confirmJava = true else onCreate(name, min, max) }, enabled = !state.busy && name.isNotBlank()) { Text("创建实例") }
        if (confirmJava) AlertDialog(
            onDismissRequest = { confirmJava = false },
            title = { Text("Java 版本与建议不同") },
            text = { Text("建议 Java " + state.coreJavaRecommendation + "，当前选择 Java " + selectedMajor + "。仍要继续吗？") },
            confirmButton = { WindowsTextButton(onClick = { confirmJava = false; onCreate(name, min, max) }) { Text("继续") } },
            dismissButton = { WindowsTextButton(onClick = { confirmJava = false }) { Text("取消") } },
        )
    } else if (state.selectedCoreVersion != null) {
        Text("选择构建版本")
        LazyColumn { items(state.coreBuilds.ifEmpty { listOf("latest") }) { build -> WindowsTextButton(onClick = { onBuild(build) }, enabled = !state.busy) { Text(build) } } }
    } else if (state.selectedCore != null) {
        Text("选择游戏版本")
        LazyColumn { items(state.coreVersions) { version -> WindowsTextButton(onClick = { onVersion(version) }, enabled = !state.busy) { Text(version) } } }
    } else {
        Text("选择 Java 或基岩版服务端核心")
        LazyColumn { items(state.coreNames) { core -> WindowsTextButton(onClick = { onCore(core) }, enabled = !state.busy) { Text(core) } } }
    }
}
