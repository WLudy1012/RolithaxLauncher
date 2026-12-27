package com.wludy.rolithax.launcher.ui.servers

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountBox
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import coil.compose.SubcomposeAsyncImage
import com.wludy.rolithax.launcher.data.ManagedServer
import com.wludy.rolithax.launcher.data.resources.CURSEFORGE_PROVIDER_ID
import com.wludy.rolithax.launcher.data.resources.MCIM_PROVIDER_ID
import com.wludy.rolithax.launcher.data.resources.ResourceCartEntry
import com.wludy.rolithax.launcher.data.resources.ResourceIssue
import com.wludy.rolithax.launcher.data.resources.ResourceProject
import com.wludy.rolithax.launcher.data.resources.ResourceVersion
import com.wludy.rolithax.launcher.data.resources.cleanResourceDescription
import com.wludy.rolithax.launcher.data.resources.resourceSearchLoaders
import com.wludy.rolithax.launcher.ui.RolithaxCard
import com.wludy.rolithax.launcher.ui.RolithaxEmptyState
import com.wludy.rolithax.launcher.ui.RolithaxSectionHeader
import com.wludy.rolithax.launcher.ui.WorkspaceBar
import com.wludy.rolithax.launcher.ui.WorkspaceBody
import com.wludy.rolithax.launcher.ui.theme.GlassCardShape
import com.wludy.rolithax.launcher.ui.theme.GlassSurface
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.launch

private data class ResourceCategory(val id: String, val label: String)

private val resourceCategories = listOf(
    ResourceCategory("mod", "模组"),
    ResourceCategory("plugin", "插件"),
    ResourceCategory("modpack", "整合包"),
    ResourceCategory("datapack", "数据包"),
)

/** 资源卡片封面尺寸；所有占位/错误态必须复用同一尺寸，避免列表加载时高度跳动。 */
private val CoverSize = 56.dp
private val CoverShape = RoundedCornerShape(14.dp)
private val TagShape = RoundedCornerShape(8.dp)
private val FilterBarShape = RoundedCornerShape(18.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResourceCenterScreen(
    onOpenCreate: () -> Unit,
    viewModel: ResourceCenterViewModel = viewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val curseForgeKeyConfigured by viewModel.curseForgeApiKeyConfigured.collectAsStateWithLifecycle(initialValue = false)
    val projects = viewModel.projects.collectAsLazyPagingItems()
    val snackbar = remember { androidx.compose.material3.SnackbarHostState() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showBrowseFilters by rememberSaveable { mutableStateOf(false) }
    val detail = state.detailProject

    LaunchedEffect(state.message) {
        state.message?.let { snackbar.showSnackbar(it); viewModel.clearMessage() }
    }
    BackHandler(enabled = detail != null && !state.showCart && !state.showTargetPicker) {
        viewModel.closeDetail()
    }

    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        modifier = Modifier.imePadding(),
        topBar = {
            if (detail != null) {
                WorkspaceBar(
                    title = "资源详情",
                    navigationIcon = {
                        IconButton(onClick = viewModel::closeDetail) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回资源列表")
                        }
                    },
                )
            } else {
                WorkspaceBar("资源中心")
            }
        },
        snackbarHost = { androidx.compose.material3.SnackbarHost(snackbar) },
        bottomBar = {
            when {
                state.installing -> InstallProgressBar(state.installProgress, state.installMessage, viewModel::cancelInstall)
                state.cart.isNotEmpty() -> CartBar(state.cart.size, viewModel::reviewCart)
            }
        },
    ) { padding ->
        WorkspaceBody(Modifier.padding(padding)) {
            if (detail != null) {
                ResourceDetailPage(
                    state = state,
                    project = detail,
                    inCart = state.cart.any { entry ->
                        entry.providerId.equals(detail.providerId, ignoreCase = true) && entry.project.id == detail.id
                    },
                    onRetry = viewModel::retryDetail,
                    onAdd = { viewModel.addProjectToCart(detail) },
                    onRemove = { viewModel.removeFromCart(detail.providerId.orEmpty(), detail.id) },
                    onOpenTarget = viewModel::showTargetPicker,
                )
            } else {
                val refresh = projects.loadState.refresh
                val append = projects.loadState.append
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item("target") {
                        TargetSelector(
                            servers = state.servers,
                            selectedKey = state.selectedServerKey,
                            loading = state.loadingTargets,
                            gameVersion = state.gameVersion,
                            loader = state.loader,
                            onClick = viewModel::showTargetPicker,
                        )
                    }
                    item("provider") {
                        ResourceProviderSelector(
                            providerId = state.providerId,
                            curseForgeKeyConfigured = curseForgeKeyConfigured,
                            onProviderChange = viewModel::setProvider,
                            onSaveCurseForgeKey = viewModel::saveCurseForgeApiKey,
                            onCredentialsChanged = projects::refresh,
                        )
                    }
                    item("filters") {
                        FilterBar(
                            query = state.query,
                            onQueryChange = viewModel::setSearch,
                            serverOnly = state.serverOnly,
                            onServerOnlyChange = viewModel::setServerOnly,
                            category = state.category,
                            onCategoryChange = viewModel::setCategory,
                            providerId = state.providerId,
                            gameVersion = state.browseGameVersion,
                            loader = state.browseLoader,
                            onBrowseFilters = { showBrowseFilters = true },
                        )
                    }
                    if (state.cores.isNotEmpty()) {
                        item("server-cores") { MslApiBanner(state.cores.size, onOpenCreate) }
                    }
                    item("project-heading") {
                        RolithaxSectionHeader(
                            title = when (state.category) {
                                "plugin" -> "插件"
                                "modpack" -> "整合包"
                                "datapack" -> "数据包"
                                else -> "模组"
                            },
                        )
                    }

                    if (projects.itemCount == 0) {
                        item("initial-state") {
                            when {
                                refresh is LoadState.Loading -> LoadingState("正在加载资源")
                                refresh is LoadState.Error -> EmptyState(
                                    title = "资源暂时无法加载",
                                    description = refresh.error.message ?: "检查网络后重试。",
                                    actionLabel = "重试",
                                    onAction = projects::retry,
                                )
                                append is LoadState.Loading -> LoadingState("正在扫描兼容资源")
                                append is LoadState.Error -> EmptyState(
                                    title = "无法继续查找资源",
                                    description = append.error.message ?: "检查网络后重试。",
                                    actionLabel = "重试",
                                    onAction = projects::retry,
                                )
                                !append.endOfPaginationReached -> EmptyState(
                                    title = "首批资源中没有匹配项",
                                    description = "还有资源待检查。",
                                    actionLabel = "继续扫描",
                                    onAction = projects::refresh,
                                )
                                else -> EmptyState(
                                    title = "没有匹配的资源",
                                    description = "可以试试其他关键词、版本或资源类型。",
                                    actionLabel = if (state.query.isNotBlank()) "清除搜索" else null,
                                    onAction = { viewModel.setSearch("") },
                                )
                            }
                        }
                    } else {
                        if (refresh is LoadState.Error) {
                            item("refresh-error") {
                                InlineRefreshError("刷新失败", refresh.error.message ?: "检查网络后重试。", projects::retry)
                            }
                        }
                        items(projects.itemCount, key = projects.itemKey { "${it.providerId}:${it.id}" }) { index ->
                            projects[index]?.let { project ->
                                ResourceRow(project) { viewModel.openProject(project) }
                            }
                        }
                        item("paging-footer") { ListFooter(projects, refresh, append) }
                    }
                }
            }
        }
    }

    if (showBrowseFilters) {
        BrowseFiltersDialog(
            gameVersion = state.browseGameVersion,
            loader = state.browseLoader,
            category = state.category,
            requiresGameVersionForLoader = providerRequiresGameVersionForLoader(state.providerId),
            hasOverrides = state.browseFilters != null,
            onApply = {
                viewModel.setBrowseFilters(it)
                showBrowseFilters = false
            },
            onDismiss = { showBrowseFilters = false },
        )
    }

    if (state.showTargetPicker) {
        ModalBottomSheet(onDismissRequest = viewModel::hideTargetPicker) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text("选择安装目标", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text("云端资源由 Daemon 直接下载，不会经过手机中转；CurseForge 远端安装需 Daemon 插件支持 CurseForge。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                when {
                    state.loadingTargets -> {
                        Box(Modifier.fillMaxWidth().height(100.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                    state.servers.isEmpty() -> EmptyState(
                        title = "还没有可用实例",
                        description = "先创建本地实例或连接 MSLX Daemon。",
                        actionLabel = "创建服务端",
                        onAction = onOpenCreate,
                    )
                    else -> LazyColumn {
                        items(state.servers, key = ManagedServer::key) { server ->
                            TargetRow(server, selected = server.key == state.selectedServerKey) { viewModel.selectServer(server) }
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (state.showCart) {
        val resolvedByKey = state.resolvedCart.associateBy { "${it.providerId.lowercase()}:${it.project.id}" }
        val sharedMods = state.resolvedCart.filter { it.project.type == "mod" && it.project.clientCompatible }
        ModalBottomSheet(onDismissRequest = viewModel::closeCart) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Text("安装清单", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    state.selectedServerKey?.let { key -> state.servers.firstOrNull { it.key == key }?.name }.orEmpty().ifBlank { "请先选择目标实例" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "版本无需手动选择：安装时按目标实例自动解析兼容版本、补齐必需依赖并检查冲突。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                if (state.cart.isEmpty()) {
                    EmptyState(
                        title = "清单还是空的",
                        description = "在资源详情页点击“加入安装清单”，版本会在最后统一解析。",
                    )
                } else {
                    LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        items(state.cart, key = { "${it.providerId}:${it.project.id}" }) { entry ->
                            val resolved = resolvedByKey["${entry.providerId.lowercase()}:${entry.project.id}"]
                            CartRow(
                                project = entry.project,
                                resolvedVersion = resolved?.version,
                                validating = state.validatingCart,
                                installing = state.installing,
                                validated = state.cartValidated,
                            ) { viewModel.removeFromCart(entry.providerId, entry.project.id) }
                        }
                        val autoAdded = state.autoAdded
                        if (autoAdded.isNotEmpty()) {
                            item("auto-added-heading") {
                                Text(
                                    "自动补齐的必需依赖",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
                                )
                            }
                            items(autoAdded, key = { "auto:${it.providerId}:${it.project.id}" }) { entry ->
                                AutoAddedRow(entry)
                            }
                        }
                    }
                    if (state.validatingCart) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text(
                                if (state.installing) "正在解析兼容版本、依赖与冲突，随后自动安装…" else "正在自动解析兼容版本、依赖与冲突…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (state.cartValidated && !state.blocked && sharedMods.isNotEmpty()) {
                        GlassSurface(
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            shape = FilterBarShape,
                        ) {
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "客户端需同步 ${sharedMods.size} 个模组",
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    TextButton(onClick = {
                                        val text = sharedMods.joinToString("\n") { "${it.project.name} ${versionLabel(it.version)}".trim() }
                                        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(
                                            ClipData.newPlainText("客户端同步模组", text),
                                        )
                                        scope.launch { snackbar.showSnackbar("客户端模组清单已复制") }
                                    }) { Text("复制清单") }
                                }
                                Text(
                                    sharedMods.joinToString("、") { it.project.name },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                    state.issues.forEach { issue -> IssueRow(issue) }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = viewModel::closeCart, modifier = Modifier.weight(1f).height(50.dp), enabled = !state.installing) {
                            Text("继续挑选")
                        }
                        Button(
                            onClick = viewModel::installCart,
                            enabled = !state.validatingCart && !state.installing && !state.blocked,
                            modifier = Modifier.weight(1f).height(50.dp),
                        ) {
                            if (state.validatingCart || state.installing) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Text(if (state.cartValidated) "安装到目标" else "自动解析并安装")
                            }
                        }
                    }
                    TextButton(
                        onClick = viewModel::reviewCart,
                        enabled = !state.validatingCart && !state.installing,
                        modifier = Modifier.align(Alignment.End),
                    ) { Text(if (state.cartValidated) "重新自动解析" else "先只检查") }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun ResourceDetailPage(
    state: ResourceCenterUiState,
    project: ResourceProject,
    inCart: Boolean,
    onRetry: () -> Unit,
    onAdd: () -> Unit,
    onRemove: () -> Unit,
    onOpenTarget: () -> Unit,
) {
    val targetName = state.selectedServerKey?.let { key -> state.servers.firstOrNull { it.key == key }?.name }.orEmpty()
    val description = cleanResourceDescription(project.description)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("detail-header") {
            RolithaxCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
                        ProjectCover(project, size = 76.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                project.name,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                listOfNotNull(
                                    project.author.takeIf(String::isNotBlank),
                                    "${compactCount(project.downloads)} 次下载",
                                    providerLabel(project.providerId),
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            ResourceTags(project)
                        }
                    }
                    if (project.summary.isNotBlank()) {
                        Text(project.summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // 主操作固定在详情首屏：长介绍（最多 20,000 字符）不应把加入/移除清单藏到页面底部。
                    if (inCart) {
                        OutlinedButton(onClick = onRemove, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                            Text("从安装清单移除")
                        }
                        Text(
                            "已在清单中；版本会在统一下载时自动解析。",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                        )
                    } else {
                        Button(onClick = onAdd, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                            Text("加入安装清单")
                        }
                    }
                    when {
                        state.detailError != null -> InlineRefreshError("详情加载失败", state.detailError.orEmpty(), onRetry)
                        state.detailLoading -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text("正在加载详情…", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        item("detail-decision") {
            RolithaxCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("自动安装决策", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "无需手动选择版本。安装时会按目标实例自动选择兼容版本，补齐必需依赖并检查版本与文件冲突；存在无法解决的冲突时会停止安装并说明原因。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "安装目标：${targetName.ifBlank { "未选择" }}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        "Minecraft ${state.gameVersion.ifBlank { "未识别" }} · 加载器 ${state.loader.ifBlank { "未识别" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (project.type == "mod" && !project.serverCompatible) {
                        Text(
                            if (project.providerId == CURSEFORGE_PROVIDER_ID) {
                                "CurseForge 项目级标记来自 latestFiles 近似值；安装解析会按文件级 Client/Server 标签判断并回溯可用版本。"
                            } else {
                                "该资源在来源中标记为仅客户端；服务端安装会自动跳过不兼容项或给出阻断说明。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (project.providerId == CURSEFORGE_PROVIDER_ID) {
                        Text(
                            "CurseForge 模组可安装到本机或已更新插件的远端实例；服务端兼容性会按文件标签自动判断。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(onClick = onOpenTarget) { Text("更换目标实例") }
                }
            }
        }
        item("detail-description") {
            RolithaxCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("资源介绍", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    when {
                        description.isNotBlank() -> SelectionContainer {
                            Text(
                                description,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        state.detailLoading -> Text("正在加载资源介绍…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        state.detailError != null -> Text("资源介绍加载失败，可点击上方“重试”。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else -> Text("该来源没有提供更多介绍。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        item("detail-scroll-space") { Spacer(Modifier.height(8.dp)) }
    }
}

/** 列表尾部：分页加载中 / 加载失败 / 到底，并保留 Modrinth 数据署名。 */
@Composable
private fun ListFooter(
    projects: LazyPagingItems<ResourceProject>,
    refresh: LoadState,
    append: LoadState,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when {
            refresh is LoadState.Loading -> ScanningHint("正在刷新资源")
            append is LoadState.Loading -> ScanningHint("正在继续扫描兼容资源")
            append is LoadState.Error -> TextButton(onClick = projects::retry) { Text("加载更多失败，点此重试") }
            refresh is LoadState.NotLoading && append is LoadState.NotLoading && append.endOfPaginationReached -> {
                Text(
                    "已显示 ${projects.itemCount} 项 · 没有更多了",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(
            "资源数据来自 Modrinth、CurseForge 与国内镜像 · 下载自动去重回退",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ScanningHint(text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(vertical = 6.dp),
    ) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ResourceRow(project: ResourceProject, onClick: () -> Unit) {
    RolithaxCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            ProjectCover(project)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    project.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull(
                        project.author.takeIf(String::isNotBlank),
                        "${compactCount(project.downloads)} 次下载",
                        providerLabel(project.providerId),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    project.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                ResourceTags(project)
            }
        }
    }
}

/** 封面：统一的尺寸/圆角/裁剪，缺失或失败时退化为首字母占位。 */
@Composable
private fun ProjectCover(project: ResourceProject, size: Dp = CoverSize) {
    val fallback: @Composable () -> Unit = { CoverFallback(project.name, size) }
    val url = project.iconUrl?.takeIf(String::isNotBlank)
    if (url == null) {
        fallback()
    } else {
        SubcomposeAsyncImage(
            model = url,
            contentDescription = "${project.name} 图标",
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(size).clip(CoverShape),
            loading = { fallback() },
            error = { fallback() },
        )
    }
}

@Composable
private fun CoverFallback(name: String, size: Dp = CoverSize) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CoverShape)
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.trim().take(1).ifBlank { "?" },
            style = if (size > CoverSize) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}

@Composable
private fun ResourceTags(project: ResourceProject) {
    val loaders = project.loaders.take(2)
    // 上游列表顺序因来源而异，展示前两个容易误导；版本多时只显示数量，具体兼容性由安装前解析。
    val versions = if (project.gameVersions.size > 3) listOf("${project.gameVersions.size} 个版本") else project.gameVersions
    // CurseForge 项目级标记只是 latestFiles 近似值，不能当作“仅客户端”结论；由解析阶段按文件标签判断。
    val showClientOnly = !project.serverCompatible &&
        !project.providerId.equals(CURSEFORGE_PROVIDER_ID, ignoreCase = true)
    if (loaders.isEmpty() && versions.isEmpty() && !showClientOnly) return
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 1.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        loaders.forEach { ResourceTag(it.replaceFirstChar(Char::uppercase)) }
        versions.forEach { ResourceTag(it) }
        if (showClientOnly) ResourceTag("仅客户端")
    }
}

@Composable
private fun ResourceTag(text: String) {
    Surface(
        shape = TagShape,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun FilterBar(
    query: String,
    onQueryChange: (String) -> Unit,
    serverOnly: Boolean,
    onServerOnlyChange: (Boolean) -> Unit,
    category: String,
    onCategoryChange: (String) -> Unit,
    providerId: String,
    gameVersion: String,
    loader: String,
    onBrowseFilters: () -> Unit,
) {
    GlassSurface(modifier = Modifier.fillMaxWidth(), shape = FilterBarShape) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    placeholder = { Text("搜索模组、插件或整合包", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    shape = RoundedCornerShape(12.dp),
                )
                if (providerSupportsServerOnlyFilter(providerId)) {
                    FilterChip(
                        selected = serverOnly,
                        onClick = { onServerOnlyChange(!serverOnly) },
                        label = { Text("适配服务端") },
                        shape = TagShape,
                        leadingIcon = if (serverOnly) ({ Icon(Icons.Filled.Check, contentDescription = null, Modifier.size(16.dp)) }) else null,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                resourceCategories.filter { providerSupportsCategory(providerId, it.id) }.forEach { item ->
                    FilterChip(
                        selected = category == item.id,
                        onClick = { onCategoryChange(item.id) },
                        label = { Text(item.label) },
                        shape = TagShape,
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                        ),
                    )
                }
            }
            val filterLabels = listOfNotNull(
                gameVersion.takeIf(String::isNotBlank)?.let { "Minecraft $it" },
                loader.takeIf(String::isNotBlank),
            )
            if (providerId == "all") {
                Text(
                    "“适配服务端”会即时过滤 Modrinth；CurseForge 不按项目级 latestFiles 近似值隐藏，最终在安装解析时按文件级 Client/Server 标签判断。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (providerId == MCIM_PROVIDER_ID) {
                Text(
                    "仅搜索走国内 MCIM 镜像，结果项目仍归属 Modrinth / CurseForge，详情、版本、清单与安装沿用既有链路；CurseForge 仅支持模组。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = onBrowseFilters, modifier = Modifier.fillMaxWidth()) {
                Text(filterLabels.joinToString(" · ").ifBlank { "筛选游戏版本与加载器" })
            }
        }
    }
}

@Composable
private fun BrowseFiltersDialog(
    gameVersion: String,
    loader: String,
    category: String,
    requiresGameVersionForLoader: Boolean,
    hasOverrides: Boolean,
    onApply: (ResourceBrowseFilters?) -> Unit,
    onDismiss: () -> Unit,
) {
    var versionInput by rememberSaveable { mutableStateOf(gameVersion) }
    var loaderInput by rememberSaveable { mutableStateOf(loader) }
    val normalizedLoader = loaderInput.trim().lowercase()
    val supportsLoaders = category != "datapack"
    val loaderError = when {
        !supportsLoaders || normalizedLoader.isEmpty() -> null
        resourceSearchLoaders(category, normalizedLoader).isEmpty() -> "该分类不支持此加载器"
        requiresGameVersionForLoader && versionInput.isBlank() -> "CurseForge 按加载器筛选需要指定游戏版本"
        else -> null
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("游戏版本与加载器") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("只筛选浏览结果。留空不限；版本不在此选择，安装时会按目标实例自动解析。")
                OutlinedTextField(
                    value = versionInput,
                    onValueChange = { versionInput = it.take(40) },
                    label = { Text("Minecraft 版本") },
                    placeholder = { Text("例如 1.21.1") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (supportsLoaders) {
                    OutlinedTextField(
                        value = loaderInput,
                        onValueChange = { loaderInput = it.take(30) },
                        label = { Text("加载器") },
                        placeholder = { Text(if (category == "plugin") "例如 paper" else "例如 fabric") },
                        supportingText = if (loaderError != null) ({ Text(loaderError) }) else null,
                        isError = loaderError != null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (hasOverrides) {
                    TextButton(onClick = { onApply(null) }, modifier = Modifier.align(Alignment.Start)) {
                        Text("跟随目标实例")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onApply(ResourceBrowseFilters(versionInput.trim(), normalizedLoader)) },
                enabled = loaderError == null,
            ) { Text("应用筛选") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 安装目标：整块玻璃卡可点，保留按钮高度的触控区。 */
@Composable
private fun TargetSelector(
    servers: List<ManagedServer>,
    selectedKey: String?,
    loading: Boolean,
    gameVersion: String,
    loader: String,
    onClick: () -> Unit,
) {
    val selected = servers.firstOrNull { it.key == selectedKey }
    RolithaxCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                Icons.Filled.AccountBox,
                contentDescription = null,
                tint = if (selected == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    when {
                        loading -> "正在读取实例"
                        selected == null -> "选择安装目标"
                        else -> "${selected.name} · ${selected.sourceLabel}"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull(gameVersion.takeIf(String::isNotBlank)?.let { "Minecraft $it" }, loader.takeIf(String::isNotBlank))
                        .joinToString(" · ").ifBlank { "本地实例或云端 Daemon" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                "更换",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun TargetRow(server: ManagedServer, selected: Boolean, onClick: () -> Unit) {
    RolithaxCard(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), highlighted = selected) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(server.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${server.sourceLabel} · ${server.detail.ifBlank { "Minecraft 服务端" }}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (selected) Icon(Icons.Filled.Check, contentDescription = "已选择", tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun CartRow(
    project: ResourceProject,
    resolvedVersion: ResourceVersion?,
    validating: Boolean,
    installing: Boolean,
    validated: Boolean,
    onRemove: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(project.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                when {
                    resolvedVersion != null -> "自动选择 ${versionLabel(resolvedVersion)} · ${typeLabel(project.type)}"
                    validating -> "正在解析版本… · ${typeLabel(project.type)}"
                    validated -> "未纳入安装集合，请查看下方说明 · ${typeLabel(project.type)}"
                    else -> "下载时自动解析 · ${typeLabel(project.type)}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (resolvedVersion != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onRemove, enabled = !validating && !installing) {
            Icon(Icons.Filled.Close, contentDescription = "移除 ${project.name}")
        }
    }
}

@Composable
private fun AutoAddedRow(entry: ResourceCartEntry) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.Filled.Check,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.size(8.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(entry.project.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "自动补齐 ${versionLabel(entry.version)} · ${providerLabel(entry.providerId)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun IssueRow(issue: ResourceIssue) {
    val color = when (issue.severity) {
        ResourceIssue.Severity.BLOCKING -> MaterialTheme.colorScheme.error
        ResourceIssue.Severity.WARNING -> MaterialTheme.colorScheme.tertiary
        ResourceIssue.Severity.INFO -> MaterialTheme.colorScheme.primary
    }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(Icons.Filled.Info, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        Text(issue.message, style = MaterialTheme.typography.bodySmall, color = color, modifier = Modifier.weight(1f))
    }
}

/** 贴底购物车条：保留输入/操作条语义，圆角与内边距对齐玻璃面板。 */
@Composable
private fun CartBar(count: Int, onReview: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = FilterBarShape,
        tonalElevation = 3.dp,
        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Filled.ShoppingCart, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text("$count 项待安装", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Button(onClick = onReview, modifier = Modifier.height(48.dp)) { Text("查看并安装") }
        }
    }
}

/** 贴底安装进度条：同 [CartBar] 的贴底风格。 */
@Composable
private fun InstallProgressBar(progress: Float, message: String, onCancel: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = FilterBarShape,
        tonalElevation = 3.dp,
        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(message.ifBlank { "正在安装资源" }, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = onCancel) { Text("取消") }
            }
            LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun MslApiBanner(count: Int, onOpenCreate: () -> Unit) {
    RolithaxCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.AccountBox,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("MSLAPI 服务端核心", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text("${count} 个核心可在新建流程中选择", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = onOpenCreate) { Text("新建服务端") }
        }
    }
}

@Composable
private fun EmptyState(title: String, description: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        RolithaxEmptyState(
            icon = Icons.Filled.Info,
            title = title,
            description = description,
            actionLabel = actionLabel,
            onAction = onAction,
        )
    }
}

@Composable
private fun LoadingState(text: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator()
            Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun InlineRefreshError(title: String, message: String, onRetry: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = GlassCardShape,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                Icons.Filled.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(20.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onErrorContainer)
                Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onClick = onRetry) { Text("重试") }
        }
    }
}

private fun compactCount(value: Long): String {
    val text = when {
        value >= 100_000_000 -> String.format(Locale.getDefault(), "%.1f亿", value / 100_000_000.0)
        value >= 10_000 -> String.format(Locale.getDefault(), "%.1f万", value / 10_000.0)
        value >= 1_000 -> String.format(Locale.getDefault(), "%.1f千", value / 1_000.0)
        else -> NumberFormat.getIntegerInstance(Locale.getDefault()).format(value)
    }
    return text.removeSuffix(".0")
}

private fun typeLabel(type: String): String = when (type) {
    "mod" -> "模组"
    "plugin" -> "插件"
    "modpack" -> "整合包"
    "datapack" -> "数据包"
    else -> type
}

private fun providerLabel(providerId: String?): String = when (providerId?.lowercase()) {
    "curseforge" -> "CurseForge"
    "modrinth" -> "Modrinth"
    MCIM_PROVIDER_ID -> "MCIM 国内镜像"
    else -> ""
}

/** Modrinth 版本号可读；CurseForge 的 number 是 fileId，改用展示名。 */
private fun versionLabel(version: ResourceVersion): String {
    val number = version.number.trim()
    return if (number.any { !it.isDigit() }) number else version.name.ifBlank { number }
}
