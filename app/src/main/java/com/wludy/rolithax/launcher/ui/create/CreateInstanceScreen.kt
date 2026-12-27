package com.wludy.rolithax.launcher.ui.create

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wludy.rolithax.launcher.data.ServerRef
import com.wludy.rolithax.launcher.data.localengine.InstanceStorage
import com.wludy.rolithax.launcher.data.localengine.LocalStorage
import com.wludy.rolithax.launcher.ui.RolithaxCard
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.wludy.rolithax.launcher.ui.WorkspaceBar
import com.wludy.rolithax.launcher.ui.WorkspaceBody

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CreateInstanceScreen(
    onBack: () -> Unit,
    onOpenInstances: (String) -> Unit,
    /** 创建完成后打开实例控制台：本机/远程统一用 [ServerRef]（远程带目标 daemonId）。 */
    onOpenServer: (ServerRef) -> Unit,
    viewModel: CreateInstanceViewModel,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showCancelDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.message.collect { snackbarHostState.showSnackbar(it) }
    }

    // 从系统「所有文件访问」授权页回来时重读权限，否则开关会停在旧值
    LifecycleResumeEffect(Unit) {
        viewModel.refreshStorageAccess()
        onPauseOrDispose { }
    }

    val busy = state.creating || state.submitting || state.uploading
    val leave: () -> Unit = {
        if (state.creating) {
            showCancelDialog = true
        } else if (!busy) {
            onBack()
        }
    }
    BackHandler(enabled = busy, onBack = leave)

    val jarLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                val name = queryDisplayName(context, uri)
                viewModel.uploadCore(uri, name)
            }
        }
    }
    val packageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                val name = queryDisplayName(context, uri)
                viewModel.uploadPackage(uri, name)
            }
        }
    }

    Scaffold(
        // 页面透明：透出全局毛玻璃背景层
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        // Dock 已提升至 NavHost 外层；页面 Scaffold 不再自绘底栏
        topBar = {
            WorkspaceBar("新建实例", navigationIcon = {
                IconButton(onClick = leave, enabled = state.creating || !busy) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                }
            })
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        WorkspaceBody(Modifier.padding(innerPadding).imePadding()) {
            when {
                state.success -> SuccessContent(
                    serverId = if (state.target == "local") state.createdDirName else state.createdServerId,
                    isLocal = state.target == "local",
                    onOpenConsole = {
                        // 离开创建页前重置表单，避免下次进入仍停留在成功页/残留旧数据
                        if (state.target == "local") {
                            val dir = state.createdDirName
                            viewModel.reset()
                            onOpenServer(ServerRef.local(dir))
                        } else {
                            val id = state.createdServerId.toLongOrNull() ?: return@SuccessContent
                            viewModel.reset()
                            onOpenServer(ServerRef.remote(state.selectedDaemonId, id))
                        }
                    },
                    onReset = viewModel::reset,
                    onBackToList = {
                        onOpenInstances(if (state.target == "local") ServerRef.LOCAL_DAEMON_ID else state.selectedDaemonId)
                    },
                    modifier = Modifier.fillMaxSize(),
                )

                state.creating -> CreatingContent(
                    instanceName = state.name,
                    progress = state.creationProgress,
                    logs = state.creationLogs,
                    onCancel = { showCancelDialog = true },
                    modifier = Modifier.fillMaxSize(),
                )

                else -> FormContent(
                    state = state,
                    onUpdate = viewModel::update,
                    onTargetChange = viewModel::setTarget,
                    onDaemonChange = viewModel::setDaemon,
                    onSelectLocalRuntime = viewModel::selectLocalRuntime,
                    onSelectStorage = viewModel::selectInstanceStorage,
                    onModeChange = viewModel::setMode,
                    onNext = viewModel::nextStep,
                    onPrev = viewModel::prevStep,
                    onOpenCoreSelector = viewModel::openCoreSelector,
                    onClearCore = viewModel::clearCoreSelection,
                    onRemoveUpload = viewModel::removeUploadedCore,
                    onPickJar = { jarLauncher.launch("application/java-archive") },
                    onPickPackage = { packageLauncher.launch("*/*") },
                    onSubmit = viewModel::submit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    if (state.showPublicStorageRationale) {
        PublicStorageRationaleDialog(
            onOpenSettings = {
                viewModel.openPublicStorageSettings()
                // 个别 ROM 没有按包跳转的入口：失败就退回总页面
                val opened = runCatching {
                    context.startActivity(LocalStorage.publicStorageSettingsIntent(context))
                }.isSuccess || runCatching {
                    context.startActivity(LocalStorage.publicStorageSettingsFallbackIntent())
                }.isSuccess
                if (!opened) scope.launch { snackbarHostState.showSnackbar("未能打开系统授权页，请手动到设置里查找") }
            },
            onUsePrivate = viewModel::dismissWithPrivateStorage,
            onDismiss = viewModel::dismissWithPrivateStorage,
        )
    }

    if (showCancelDialog && state.creating) {
        var cleanupFiles by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showCancelDialog = false },
            title = { Text("取消创建") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("确定取消当前实例创建任务吗？")
                    Row(
                        modifier = Modifier.fillMaxWidth().toggleable(cleanupFiles, role = Role.Checkbox) { cleanupFiles = it }
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.Checkbox(
                            checked = cleanupFiles,
                            onCheckedChange = null,
                        )
                        Text("同时清理已经部署的文件", Modifier.padding(start = 12.dp))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showCancelDialog = false
                    viewModel.cancelCreation(cleanupFiles)
                }) { Text("确认取消") }
            },
            dismissButton = {
                TextButton(onClick = { showCancelDialog = false }) { Text("继续创建") }
            },
        )
    }

    if (state.coreSelectorVisible) {
        // 基岩版模式（mode==3）只展示基岩版分类：全量分类保留在 state，显示时按 mode 过滤
        val visibleCategories = if (state.mode == 3) {
            state.coreCategories.filter { it.key == "bedrock" }
        } else {
            state.coreCategories
        }
        CoreSelectorDialog(
            categories = visibleCategories,
            selectedCategoryKey = state.selectedCategoryKey,
            selectedCoreName = state.selectedCoreName,
            versions = state.coreVersions,
            versionDescription = state.coreVersionDescription,
            builds = state.coreBuilds,
            buildsVisible = state.buildsVisible,
            loadingVersions = state.loadingVersions,
            loading = state.coreSelectorLoading,
            onDismiss = viewModel::closeCoreSelector,
            onSelectCategory = viewModel::selectCategory,
            onSelectCoreName = viewModel::selectCoreName,
            onSelectVersion = viewModel::selectVersion,
            onSelectBuild = viewModel::selectBuild,
        )
    }
}

private val MODES = listOf(
    1 to "快速模式",
    2 to "整合包",
    3 to "基岩版",
    4 to "MCDR",
    10 to "自定义",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FormContent(
    state: CreateInstanceUiState,
    onUpdate: ((CreateInstanceUiState) -> CreateInstanceUiState) -> Unit,
    onTargetChange: (String) -> Unit,
    /** 切换目标 Daemon（仅远程目标）。 */
    onDaemonChange: (String) -> Unit,
    onSelectLocalRuntime: (String) -> Unit,
    /** 本机实例存放位置（公共/私有）。 */
    onSelectStorage: (InstanceStorage) -> Unit,
    onModeChange: (Int) -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onOpenCoreSelector: () -> Unit,
    onClearCore: () -> Unit,
    onRemoveUpload: () -> Unit,
    onPickJar: () -> Unit,
    onPickPackage: () -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val steps = wizardSteps(state.mode)
    val current = steps.getOrNull(state.step)
    val isLocal = state.target == "local"
    // 本机目标仅支持 Java 核心：只保留快速/自定义
    val visibleModes = if (isLocal) MODES.filter { (v, _) -> v == 1 || v == 10 } else MODES
    // 只用于把"下一步被拦下"的必填错误显示到字段上；真正的校验仍在 ViewModel
    var nextAttempted by remember(state.step, state.mode, state.target) { mutableStateOf(false) }
    Column(modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
        val targetName = if (isLocal) {
            "本机"
        } else {
            state.availableDaemons.firstOrNull { it.id == state.selectedDaemonId }?.name ?: "选择 Daemon"
        }
        Text(
            text = targetName,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
        StepIndicator(steps, state.step)
        Spacer(Modifier.height(12.dp))

        // 切换步骤时内容淡入淡出动画
        // 注意：weight 必须交给 AnimatedContent 自身（它是外层 Column 的直接子项，
        // ColumnScope.weight 才会被消费）；写在内部的 Column 上会因父级不消费而失效，
        // 导致面板按内容固有高度撑开、把底部“上一步/下一步”按钮挤压变扁。
        AnimatedContent(
            targetState = state.step,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            transitionSpec = {
                (fadeIn(tween(180)) + slideInHorizontally(tween(180)) { it / 8 })
                    .togetherWith(fadeOut(tween(120)) + slideOutHorizontally(tween(120)) { -it / 8 })
            },
            label = "stepContent",
        ) { targetStep ->
            // 必须使用 AnimatedContent 传入的 targetStep（而非外层的 current），
            // 否则退场/入场两个面板会渲染同一份新内容，步骤切换动画失效。
            val paneStep = steps.getOrNull(targetStep)
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (paneStep?.key) {
                    "basic" -> {
                        SectionCard("创建目标") {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("daemon" to "远端 Daemon", "local" to "本机").forEach { (value, label) ->
                                    SelectChip(selected = state.target == value, onClick = { onTargetChange(value) }, label = label)
                                }
                            }
                            if (!isLocal) {
                                if (state.availableDaemons.isEmpty()) {
                                    Text(
                                        if (state.bindingDaemon) "正在读取连接…" else "请在「连接」中添加 Daemon，或选择在本机创建。",
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                } else {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        state.availableDaemons.forEach { daemon ->
                                            SelectChip(
                                                selected = state.selectedDaemonId == daemon.id,
                                                onClick = { onDaemonChange(daemon.id) },
                                                label = daemon.name,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        SectionCard("创建模式") {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                visibleModes.forEach { (value, label) ->
                                    SelectChip(selected = state.mode == value, onClick = { onModeChange(value) }, label = label)
                                }
                            }
                        }
                        BasicStep(state, onUpdate, onSelectStorage, showNameError = nextAttempted && state.name.isBlank())
                    }
                    "core" -> CoreStep(state, onUpdate, onOpenCoreSelector, onClearCore, onRemoveUpload, onPickJar)
                    "package" -> PackageStep(state, onUpdate, onOpenCoreSelector, onClearCore, onPickPackage)
                    "java" -> JavaStep(state, onUpdate, onSelectLocalRuntime)
                    "mcdr" -> McdrStep(state, onUpdate)
                    "resource" -> ResourceStep(state, onUpdate)
                    "confirm" -> ConfirmStep(state)
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        // 核心分类/版本/上传失败只写进 state.error，不显示就是静默失败；放在按钮上方保证任何滚动位置都可见
        if (state.error != null) {
            WizardErrorCard(message = state.error.orEmpty(), onDismiss = { onUpdate { it.copy(error = null) } })
            Spacer(Modifier.height(12.dp))
        }
        // 底部按钮行：固定最小高度；首步没有「上一步」时用等宽占位，
        // 保证主按钮在任何步骤都停在同一位置、同一宽度。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.step > 0) {
                OutlinedButton(onClick = onPrev, enabled = !state.uploading && !state.submitting, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("上一步") }
            } else {
                Spacer(Modifier.weight(1f))
            }
            if (current?.key == "confirm") {
                Button(
                    onClick = onSubmit,
                    enabled = !state.submitting && !state.uploading,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) {
                    if (state.submitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(if (state.submitting) "提交中..." else "确认创建", fontWeight = FontWeight.SemiBold)
                }
            } else {
                Button(
                    enabled = !state.uploading && (isLocal || !state.bindingDaemon),
                    onClick = {
                        nextAttempted = true
                        onNext()
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                ) { Text("下一步") }
            }
        }
    }
}

@Composable
private fun StepIndicator(steps: List<WizardStep>, current: Int) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("步骤 ${current + 1} / ${steps.size}", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            Text(steps.getOrNull(current)?.title.orEmpty(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(8.dp))
        // 分段进度：单条进度条看不出总步数，分段后能直接看到已完成/剩余步骤
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            steps.forEachIndexed { index, _ ->
                Box(
                    Modifier
                        .weight(1f)
                        .height(5.dp)
                        .clip(CircleShape)
                        .background(
                            if (index <= current) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f)
                            },
                        ),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BasicStep(
    state: CreateInstanceUiState,
    onUpdate: ((CreateInstanceUiState) -> CreateInstanceUiState) -> Unit,
    onSelectStorage: (InstanceStorage) -> Unit,
    showNameError: Boolean,
) {
    SectionCard("基本信息") {
        val nameErrorText: (@Composable () -> Unit)? = if (showNameError) {
            { Text("请填写实例名称") }
        } else {
            null
        }
        OutlinedTextField(
            value = state.name,
            onValueChange = { v -> onUpdate { it.copy(name = v) } },
            label = { Text("实例名称") },
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            isError = showNameError,
            supportingText = nameErrorText,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        if (state.target == "local") {
            LocalStoragePicker(state, onSelectStorage)
        } else {
            OutlinedTextField(value = state.path, onValueChange = { v -> onUpdate { it.copy(path = v) } }, label = { Text("实例路径（选填，Daemon 上的绝对路径）") }, placeholder = { Text("例如: /home/user/下载/") }, singleLine = true, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Text("留空时默认创建在 Daemon 数据目录下的 Server 文件夹中", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            Text("常用 Daemon 路径", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("/home/user/下载/", "/home/user/", "/opt/servers/").forEach { path ->
                    SelectChip(selected = state.path == path, onClick = { onUpdate { it.copy(path = path) } }, label = path)
                }
            }
        }
    }
}

/**
 * 本机实例存放位置：默认公共目录（能在文件管理器里直接看到服务端文件），
 * 未拿到「所有文件访问」时点公共会先弹用途说明；系统不支持（Android 11 以下）则直接置灰。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalStoragePicker(
    state: CreateInstanceUiState,
    onSelectStorage: (InstanceStorage) -> Unit,
) {
    Text("实例目录", style = MaterialTheme.typography.labelMedium)
    Spacer(Modifier.height(6.dp))
    // 两个选项文案较长，用 FlowRow 以便窄屏换行而不是被挤出屏幕
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        InstanceStorage.entries.forEach { storage ->
            val blocked = storage == InstanceStorage.PUBLIC && !state.publicStorageSupported
            SelectChip(
                selected = state.localInstanceStorage == storage,
                enabled = !blocked,
                onClick = { onSelectStorage(storage) },
                label = if (storage == InstanceStorage.PUBLIC) "公共目录（推荐）" else "应用私有目录",
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    val preview = when {
        state.localInstanceStorage == InstanceStorage.PUBLIC && state.publicStorageGranted ->
            "服务端文件将落在 ${LocalStorage.publicRoot().path}${File.separator}servers${File.separator}${LocalStorage.sanitizeName(state.name)}，" +
                "可在文件管理器里直接放核心、备份存档；增强模式下启动不再复制文件，更快。"

        state.localInstanceStorage == InstanceStorage.PUBLIC ->
            "需授予「所有文件访问」；未授权时会自动改建到应用私有目录，不影响开服。"

        !state.publicStorageSupported ->
            "当前系统（Android 11 以下）不支持应用访问共享存储根目录，只能用私有目录。"

        else ->
            "服务端文件在应用私有目录（filesDir/rolithax/servers）下，随应用卸载消失，无需任何权限。"
    }
    Text(preview, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (state.localInstanceStorage == InstanceStorage.PUBLIC && !state.publicStorageGranted && state.publicStorageSupported) {
        Spacer(Modifier.height(4.dp))
        TextButton(onClick = { onSelectStorage(InstanceStorage.PUBLIC) }) { Text("去授权「所有文件访问」") }
    }
}

/** 选公共目录但还没授权：先说清用途再去系统页，不给“静默拿权限”。 */
@Composable
private fun PublicStorageRationaleDialog(
    onOpenSettings: () -> Unit,
    onUsePrivate: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("为什么需要「所有文件访问」") },
        text = {
            Text(
                "Rolithax 只会把服务端文件读写在 /storage/emulated/0/Rolithax 下，目的是：\n" +
                    "• 你能用系统文件管理器直接放核心、装插件、备份存档；\n" +
                    "• 增强模式（Shizuku）下直接在公共目录跑，不再复制到系统临时目录，启动明显更快。\n\n" +
                    "该权限不会用于读取其它私人文件；不授权也可直接改用应用私有目录开服。",
            )
        },
        confirmButton = { TextButton(onClick = onOpenSettings) { Text("去系统授权") } },
        dismissButton = { TextButton(onClick = onUsePrivate) { Text("改用私有目录") } },
    )
}


@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CoreStep(
    state: CreateInstanceUiState,
    onUpdate: ((CreateInstanceUiState) -> CreateInstanceUiState) -> Unit,
    onOpenCoreSelector: () -> Unit,
    onClearCore: () -> Unit,
    onRemoveUpload: () -> Unit,
    onPickJar: () -> Unit,
) {
    SectionCard("服务端核心") {
        if (state.mode != 3 && state.target != "local") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("online" to "在线下载", "manual" to "本地上传", "custom" to "自定义文件名").forEach { (value, label) ->
                    SelectChip(selected = state.downloadType == value, onClick = { onUpdate { it.copy(downloadType = value) } }, label = label)
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        if (state.target == "local") {
            Text("本机开服仅支持 MSLAPI 在线核心，下载后经 SHA-256 校验落地到上一步选定的实例目录。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
        }
        if (state.mode == 3) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("online" to "在线下载", "url" to "远程下载", "manual" to "本地上传").forEach { (value, label) ->
                    SelectChip(selected = state.downloadType == value, onClick = { onUpdate { it.copy(downloadType = value) } }, label = label)
                }
            }
            Spacer(Modifier.height(12.dp))
            when (state.downloadType) {
                "online" -> if (state.core.isNotBlank()) {
                    SelectedCoreCard(state.core, onClearCore)
                } else {
                    CorePickerButton(label = "选择基岩版在线核心", onClick = onOpenCoreSelector)
                }
                "url" -> OutlinedTextField(state.coreUrl, { v -> onUpdate { it.copy(coreUrl = v, coreFileKey = "") } }, label = { Text("基岩版核心远程下载地址") }, placeholder = { Text("https://...") }, singleLine = true, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth())
                else -> UploadRow(state.uploading, state.uploadProgress, state.uploadedFileName, state.coreFileKey.isNotBlank(), onPickJar, onRemoveUpload)
            }
        } else when (state.downloadType) {
            "online" -> {
                if (state.core.isNotBlank()) {
                    SelectedCoreCard(state.core, onClearCore)
                } else {
                    CorePickerButton(label = "点击打开服务端核心选择库", onClick = onOpenCoreSelector)
                }
            }
            "manual" -> UploadRow(
                uploading = state.uploading,
                progress = state.uploadProgress,
                fileName = state.uploadedFileName,
                hasKey = state.coreFileKey.isNotBlank(),
                onPick = onPickJar,
                onRemove = onRemoveUpload,
            )
            else -> OutlinedTextField(
                value = state.core,
                onValueChange = { v -> onUpdate { it.copy(core = v) } },
                label = { Text("核心文件名") },
                placeholder = { Text("例如: server.jar") },
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** 打开核心选择库的次级按钮：统一 48dp 触控高度与图标/文字间距。 */
@Composable
private fun CorePickerButton(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Icon(Icons.Filled.Build, contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** 向导错误条：下载/上传类失败没有 Snackbar，只能靠这里告知用户。 */
@Composable
private fun WizardErrorCard(message: String, onDismiss: () -> Unit) {
    RolithaxCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = message,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "关闭提示") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PackageStep(state: CreateInstanceUiState, onUpdate: ((CreateInstanceUiState) -> CreateInstanceUiState) -> Unit, onOpenCoreSelector: () -> Unit, onClearCore: () -> Unit, onPickPackage: () -> Unit) {
    SectionCard("整合包") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("upload" to "本地上传", "url" to "远程下载", "local" to "Daemon 路径").forEach { (value, label) ->
                SelectChip(selected = state.packageType == value, onClick = { onUpdate { it.copy(packageType = value) } }, label = label)
            }
        }
        Spacer(Modifier.height(12.dp))
        when (state.packageType) {
            "upload" -> UploadRow(state.uploading, state.uploadProgress, state.uploadedFileName, state.packageFileKey.isNotBlank(), onPickPackage) { onUpdate { it.copy(packageFileKey = "") } }
            "url" -> OutlinedTextField(state.packageUrl, { v -> onUpdate { it.copy(packageUrl = v) } }, label = { Text("整合包下载地址") }, singleLine = true, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth())
            else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(state.packageLocalPath, { v -> onUpdate { it.copy(packageLocalPath = v) } }, label = { Text("Daemon 上的绝对路径") }, singleLine = true, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("/home/user/下载/", "/home/user/", "/opt/servers/").forEach { path ->
                        SelectChip(selected = state.packageLocalPath == path, onClick = { onUpdate { it.copy(packageLocalPath = path) } }, label = path)
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("可选：同时下载服务端核心", style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(6.dp))
        if (state.core.isNotBlank()) SelectedCoreCard(state.core, onClearCore) else CorePickerButton(label = "选择服务端核心", onClick = onOpenCoreSelector)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JavaStep(
    state: CreateInstanceUiState,
    onUpdate: ((CreateInstanceUiState) -> CreateInstanceUiState) -> Unit,
    onSelectLocalRuntime: (String) -> Unit,
) {
    val recommended = recommendedJavaFor(state.onlineGameVersion)
    if (state.target == "local") {
        SectionCard("Java 运行时（本机）") {
            recommended?.let { Text("当前核心建议使用 Java $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            Spacer(Modifier.height(8.dp))
            if (state.localRuntimes.isEmpty()) {
                Text("当前设备 ABI 无可用本机运行时。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.localRuntimes.forEach { rt ->
                        SelectChip(
                            selected = state.selectedRuntimeId == rt.id,
                            onClick = { onSelectLocalRuntime(rt.id) },
                            label = "${rt.label}${if (rt.installed) "" else " · 未安装"}",
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("未安装的运行时请到「设置 → 本机运行时与开服设置」安装；启动时会自动校验。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }
    var pending by remember { mutableStateOf<PendingJava?>(null) }
    SectionCard("Java 环境") {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                "online" to "在线下载",
                "local" to "电脑上的 Java",
                "env" to "环境变量",
                "custom" to "自定义路径",
                "docker" to "Docker",
            ).forEach { (value, label) ->
                SelectChip(selected = state.javaType == value, onClick = { onUpdate { it.copy(javaType = value) } }, label = label)
            }
        }
        Spacer(Modifier.height(12.dp))
        recommended?.let { Text("当前核心建议使用 Java $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
        Spacer(Modifier.height(8.dp))
        when (state.javaType) {
            "online" -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.onlineJavaVersions.forEach { version ->
                    SelectChip(
                        selected = state.selectedJavaVersion == version,
                        onClick = {
                            // 与建议版本不一致时先确认，再写回选择
                            if (recommended != null && version.toIntOrNull() != recommended) {
                                pending = PendingJava("online", version)
                            } else {
                                onUpdate { it.copy(selectedJavaVersion = version) }
                            }
                        },
                        label = "Java $version",
                    )
                }
            }
            "local" -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.localJavas.forEach { java ->
                    val major = parseJavaMajorVersion(java.version)
                    SelectChip(
                        selected = state.customJavaPath == java.path,
                        onClick = {
                            if (recommended != null && major != recommended) {
                                pending = PendingJava("local", java.version, java.path)
                            } else {
                                onUpdate { it.copy(customJavaPath = java.path) }
                            }
                        },
                        label = "Java ${java.version} (${java.vendor ?: "未知"})",
                    )
                }
            }
            "env" -> Text("将使用系统环境变量中的 java 命令", style = MaterialTheme.typography.bodySmall)
            "custom" -> OutlinedTextField(state.customJavaPath, { v -> onUpdate { it.copy(customJavaPath = v) } }, label = { Text("Java 可执行文件路径") }, singleLine = true, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth())
            "docker" -> if (state.dockerImageType == "preset") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("25", "21", "17", "11", "8").forEach { version ->
                        SelectChip(
                            selected = state.dockerImagePresetVersion == version,
                            onClick = {
                                if (recommended != null && version.toIntOrNull() != recommended) {
                                    pending = PendingJava("docker", version)
                                } else {
                                    onUpdate { it.copy(dockerImagePresetVersion = version) }
                                }
                            },
                            label = "Java $version",
                        )
                    }
                }
            } else {
                OutlinedTextField(state.dockerCustomImage, { v -> onUpdate { it.copy(dockerCustomImage = v) } }, label = { Text("自定义镜像") }, singleLine = true, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth())
            }
        }
    }
    pending?.let { p -> AlertDialog(
        onDismissRequest = { pending = null },
        title = { Text("Java 版本建议") },
        text = { Text("当前服务端版本建议使用 Java ${recommended ?: "对应版本"}，你选择的是 Java ${p.version}。仍要继续吗？") },
        confirmButton = { TextButton(onClick = {
            onUpdate { s ->
                when (p.type) {
                    "local" -> s.copy(customJavaPath = p.localPath.orEmpty())
                    "docker" -> s.copy(dockerImagePresetVersion = p.version)
                    else -> s.copy(selectedJavaVersion = p.version)
                }
            }
            pending = null
        }) { Text("仍然使用") } },
        dismissButton = { TextButton(onClick = { pending = null }) { Text("返回") } },
    ) }
}

/** 暂存的"仍要使用非推荐版本"的选择;本地 Java 额外记录 path,确认时写回 customJavaPath。 */
private data class PendingJava(val type: String, val version: String, val localPath: String? = null)

/** 解析 Java 主版本号:`1.8.0_401` -> 8,`17.0.10` -> 17,`21` -> 21。 */
private val JAVA_MAJOR_VERSION_REGEX = Regex("^(\\d+)(?:\\.(\\d+))?")

private fun parseJavaMajorVersion(version: String): Int? {
    val trimmed = version.trim()
    trimmed.toIntOrNull()?.let { return it }
    val match = JAVA_MAJOR_VERSION_REGEX.find(trimmed) ?: return null
    val first = match.groupValues[1].toIntOrNull() ?: return null
    val second = match.groupValues[2].toIntOrNull()
    return if (first == 1 && second != null) second else first
}


@Composable
private fun McdrStep(state: CreateInstanceUiState, onUpdate: ((CreateInstanceUiState) -> CreateInstanceUiState) -> Unit) {
    SectionCard("MCDR 配置") {
        OutlinedTextField(
            value = state.mcdrPython,
            onValueChange = { v -> onUpdate { it.copy(mcdrPython = v) } },
            label = { Text("Python 可执行文件") },
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = state.mcdrHandler,
            onValueChange = { v -> onUpdate { it.copy(mcdrHandler = v) } },
            label = { Text("Handler（选填，自动推断）") },
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        // 整行可切换：点文字也能开关，且保证 48dp 触控高度
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .toggleable(
                    value = state.mcdrInstall,
                    role = Role.Switch,
                    onValueChange = { v -> onUpdate { it.copy(mcdrInstall = v) } },
                )
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Switch(checked = state.mcdrInstall, onCheckedChange = null)
            Text("自动安装 MCDReforged", modifier = Modifier.padding(start = 12.dp))
        }
    }
}

@Composable
private fun ResourceStep(state: CreateInstanceUiState, onUpdate: ((CreateInstanceUiState) -> CreateInstanceUiState) -> Unit) {
    var minUnit by remember { mutableStateOf("GB") }
    var maxUnit by remember { mutableStateOf("GB") }
    SectionCard("资源配置") {
        MemoryField("最小内存", state.minM, minUnit, state.resetGeneration, { minUnit = it }, { mb -> onUpdate { it.copy(minM = mb) } })
        Spacer(Modifier.height(12.dp))
        MemoryField("最大内存", state.maxM, maxUnit, state.resetGeneration, { maxUnit = it }, { mb -> onUpdate { it.copy(maxM = mb) } })
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = state.args,
            onValueChange = { v -> onUpdate { it.copy(args = v) } },
            label = { Text("JVM 启动参数（选填）") },
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .toggleable(
                    value = state.ignoreEula,
                    role = Role.Switch,
                    onValueChange = { v -> onUpdate { it.copy(ignoreEula = v) } },
                )
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Switch(checked = state.ignoreEula, onCheckedChange = null)
            Text("自动同意 EULA", modifier = Modifier.padding(start = 12.dp))
        }
    }
}

@Composable
private fun ConfirmStep(state: CreateInstanceUiState) {
    val isLocal = state.target == "local"
    SectionCard("确认信息") {
        SummaryRow("创建目标", if (isLocal) "本机" else "远程 Daemon")
        SummaryRow("实例名称", state.name)
        if (isLocal) {
            // 真实落点：选了公共但没拿到权限时，创建会自动改写到私有目录，这里提前说清
            val wantPublic = state.localInstanceStorage == InstanceStorage.PUBLIC
            val path = LocalStorage.previewPath(state.localInstanceStorage, state.name)
            SummaryRow(
                "实例目录",
                if (wantPublic && !state.publicStorageGranted) "$path（未授权，将改建到 ${LocalStorage.previewPath(InstanceStorage.PRIVATE, state.name)}）"
                else "$path（${state.localInstanceStorage.label}）",
            )
        } else {
            SummaryRow("实例路径", state.path.ifBlank { "默认路径（Daemon 数据目录/Server）" })
        }
        if (state.mode == 3) {
            SummaryRow("服务端核心", state.core.ifBlank { "基岩版核心" })
        } else {
            SummaryRow("服务端核心", state.core)
        }
        if (state.mode == 2) {
            val pkg = when {
                state.packageFileKey.isNotBlank() -> "已上传整合包"
                state.packageUrl.isNotBlank() -> "远程下载：${state.packageUrl}"
                state.packageLocalPath.isNotBlank() -> "本机路径：${state.packageLocalPath}"
                else -> "未配置"
            }
            SummaryRow("整合包", pkg)
        }
        if (state.mode != 3) {
            if (isLocal) {
                val rt = state.localRuntimes.firstOrNull { it.id == state.selectedRuntimeId }
                SummaryRow("Java 运行时", rt?.let { "${it.label}${if (it.installed) "（已安装）" else "（未安装）"}" } ?: state.selectedRuntimeId)
            } else {
                SummaryRow("Java 环境", javaDisplay(state))
            }
        }
        if (state.mode == 4) {
            SummaryRow("MCDR Python", state.mcdrPython)
        }
        SummaryRow("最小内存", "${state.minM} MB")
        SummaryRow("最大内存", "${state.maxM} MB")
        SummaryRow("EULA", if (state.ignoreEula) "自动同意" else "手动同意")
        if (state.args.isNotBlank()) {
            SummaryRow("启动参数", state.args)
        }
    }
}

@Composable
private fun SummaryRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Text(label, modifier = Modifier.width(96.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // 路径/URL 可能很长：限行省略，避免把确认卡片撑成一片文字墙
        Text(
            text = value,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun javaDisplay(state: CreateInstanceUiState): String = when (state.javaType) {
    "online" -> "在线下载 Java ${state.selectedJavaVersion}"
    "local", "custom" -> state.customJavaPath.ifBlank { "未指定路径" }
    "env" -> "环境变量 (java)"
    "docker" -> if (state.dockerImageType == "preset") "Docker 镜像 Java ${state.dockerImagePresetVersion}" else state.dockerCustomImage.ifBlank { "Docker 自定义镜像" }
    else -> "未配置"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UploadRow(
    uploading: Boolean,
    progress: Int,
    fileName: String,
    hasKey: Boolean,
    onPick: () -> Unit,
    onRemove: () -> Unit,
) {
    if (uploading) {
        Column(Modifier.fillMaxWidth()) {
            Text("正在上传: $fileName", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
        }
    } else if (hasKey) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(fileName, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = onRemove) { Icon(Icons.Filled.Delete, "移除已选文件") }
        }
    } else {
        OutlinedButton(onClick = onPick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("选择文件并上传")
        }
    }
}

@Composable
private fun SelectedCoreCard(core: String, onClear: () -> Unit) {
    RolithaxCard(highlighted = true) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(core, modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = onClear) { Icon(Icons.Filled.Delete, "移除已选核心") }
        }
    }
}

/** 统一选择项：选中态额外显示对勾，标签单行省略，避免长核心名/长路径把芯片撑变形。 */
@Composable
private fun SelectChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val leading: (@Composable () -> Unit)? = if (selected) {
        {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        }
    } else {
        null
    }
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = leading,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryField(
    label: String,
    valueMb: Int,
    unit: String,
    resetGeneration: Long,
    onUnitChange: (String) -> Unit,
    onValueChange: (Int) -> Unit,
) {
    // 本地文本态：允许清空/输入中间态（如 "1."），只有合法正数才写回父级，
    // 修复"数字仅剩一位时无法删除"的问题
    var text by remember { mutableStateOf(formatMemory(valueMb, unit)) }
    var lastValueMb by remember { mutableIntStateOf(valueMb) }
    // 仅在单位切换或表单明确重置时同步，避免输入小数时被父级数值更新打断
    LaunchedEffect(unit, resetGeneration) {
        text = formatMemory(valueMb, unit)
        lastValueMb = valueMb
    }
    // 覆盖外部的数值修改；用户自身写回的值已提前记录，不会覆盖正在编辑的文本
    LaunchedEffect(valueMb) {
        if (valueMb != lastValueMb) {
            text = formatMemory(valueMb, unit)
            lastValueMb = valueMb
        }
    }
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = text,
                onValueChange = { input ->
                    val filtered = sanitizeMemoryInput(input)
                    text = filtered
                    val num = filtered.toFloatOrNull()
                    if (num != null && num > 0f) {
                        val nextValueMb = if (unit == "GB") (num * 1024).toInt().coerceAtLeast(1) else num.toInt().coerceAtLeast(1)
                        lastValueMb = nextValueMb
                        onValueChange(nextValueMb)
                    }
                },
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            FlowRow(modifier = Modifier.padding(start = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("GB", "MB").forEach { u ->
                    SelectChip(selected = unit == u, onClick = { onUnitChange(u) }, label = u)
                }
            }
        }
    }
}

/** 只保留数字与一个小数点，小数部分最多 2 位（与 [formatMemory] 的精度一致，避免输入回弹）。 */
private fun sanitizeMemoryInput(input: String): String {
    val filtered = input.filter { it.isDigit() || it == '.' }
    val dot = filtered.indexOf('.')
    if (dot < 0) return filtered
    val head = filtered.substring(0, dot + 1)
    val tail = filtered.substring(dot + 1).filter { it.isDigit() }.take(2)
    return head + tail
}

/** MB → 显示文本：GB 模式最多 2 位小数并去掉尾零（1024 → "1"，512 → "0.5"，256 → "0.25"）。 */
private fun formatMemory(valueMb: Int, unit: String): String {
    if (unit != "GB") return valueMb.toString()
    val gb = valueMb / 1024.0
    return String.format(Locale.US, "%.2f", gb).trimEnd('0').trimEnd('.')
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    RolithaxCard {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun CreatingContent(
    instanceName: String,
    progress: Double,
    logs: List<CreationLog>,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 进度条平滑前进动画
    val animatedProgress by animateFloatAsState(
        targetValue = (progress / 100.0).toFloat().coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 400),
        label = "creationProgress",
    )
    Column(modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("正在创建 $instanceName", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(16.dp))
        LinearProgressIndicator(progress = { animatedProgress }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Text("${progress.toInt()}%", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(16.dp))
        // 日志区必须 weight(1f)：否则它会吃掉剩余高度，把「取消创建」按钮挤出屏幕
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            logs.takeLast(20).forEach { log ->
                Text(log.message, style = MaterialTheme.typography.bodySmall, color = if (log.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            }
        }
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) { Text("取消创建") }
    }
}

@Composable
private fun SuccessContent(
    serverId: String,
    isLocal: Boolean,
    onOpenConsole: () -> Unit,
    onReset: () -> Unit,
    onBackToList: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text("🎉 创建成功", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(if (isLocal) "本机实例「$serverId」已创建成功" else "服务器 ($serverId) 已创建成功", style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(24.dp))
        Button(onClick = onOpenConsole, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("进入控制台") }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onBackToList, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("返回实例列表") }
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = onReset, modifier = Modifier.heightIn(min = 48.dp)) { Text("继续创建新实例") }
    }
}

/** 查询 Content URI 的文件显示名（不做读取，避免大文件占用内存）。 */
private suspend fun queryDisplayName(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
    var name = "file"
    runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) name = cursor.getString(idx) ?: name
            }
        }
    }
    name
}
