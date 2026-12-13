package com.wludy.rolithax.launcher.ui.settings

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.wludy.rolithax.launcher.data.ThemeMode
import com.wludy.rolithax.launcher.data.ThemeBrightness
import com.wludy.rolithax.launcher.ui.theme.GlassHost
import com.wludy.rolithax.launcher.ui.theme.GlassSurface
import com.wludy.rolithax.launcher.ui.theme.LocalRolithaxDarkTheme
import com.wludy.rolithax.launcher.ui.theme.PresetColor
import com.wludy.rolithax.launcher.ui.theme.PresetColors
import com.wludy.rolithax.launcher.ui.theme.ThemeConfig
import com.wludy.rolithax.launcher.ui.theme.isRealtimeBlurSupported
import com.wludy.rolithax.launcher.ui.theme.seedColorScheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 外观二级页：界面模式、主题配色与毛玻璃（深浅背景图 / 面板不透明度 / 实时预览 / 一键恢复默认）。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AppearanceScreen(
    onBack: () -> Unit,
    viewModel: SettingsViewModel = viewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val blurSupported = remember { isRealtimeBlurSupported() }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // 透明度草稿：拖动时实时预览，停顿 200ms 再落盘（避免高频写 DataStore）
    var alphaDraft by remember(settings.glassAlpha) { mutableFloatStateOf(settings.glassAlpha) }
    LaunchedEffect(alphaDraft) {
        if (alphaDraft != settings.glassAlpha) {
            delay(200)
            viewModel.setGlassAlpha(alphaDraft)
        }
    }

    // 系统相册选图（Photo Picker，无需存储权限）；深浅两套各一个 launcher
    val lightPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            viewModel.importThemeBackground(dark = false, uri) { path ->
                scope.launch {
                    snackbarHostState.showSnackbar(if (path != null) "浅色背景图已更新" else "背景图导入失败")
                }
            }
        }
    }
    val darkPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            viewModel.importThemeBackground(dark = true, uri) { path ->
                scope.launch {
                    snackbarHostState.showSnackbar(if (path != null) "深色背景图已更新" else "背景图导入失败")
                }
            }
        }
    }

    val previewConfig = ThemeConfig(
        mode = settings.themeMode,
        seedColor = settings.seedColor,
        glassAlpha = alphaDraft,
        lightBackground = settings.lightBackgroundPath,
        darkBackground = settings.darkBackgroundPath,
    )

    Scaffold(
        // 页面透明：透出全局毛玻璃背景层
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("外观") },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            GlassSurface(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("界面模式", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        "可跟随系统，也可以固定使用浅色或深色界面",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.size(8.dp))
                    ThemeOption(
                        title = "跟随系统",
                        subtitle = "自动匹配设备当前外观",
                        selected = settings.themeBrightness == ThemeBrightness.SYSTEM,
                        onClick = { viewModel.setThemeBrightness(ThemeBrightness.SYSTEM) },
                    )
                    ThemeOption(
                        title = "浅色模式",
                        subtitle = "使用明亮背景与深色文字",
                        selected = settings.themeBrightness == ThemeBrightness.LIGHT,
                        onClick = { viewModel.setThemeBrightness(ThemeBrightness.LIGHT) },
                    )
                    ThemeOption(
                        title = "深色模式",
                        subtitle = "使用深色表面并提高文字对比度",
                        selected = settings.themeBrightness == ThemeBrightness.DARK,
                        onClick = { viewModel.setThemeBrightness(ThemeBrightness.DARK) },
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            // ---- 主题颜色 ----
            GlassSurface(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("主题配色", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.size(8.dp))
                    val supportsDynamicColor = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    val usePreset = settings.themeMode == ThemeMode.SEED || !supportsDynamicColor
                    if (supportsDynamicColor) {
                        Column(Modifier.selectableGroup()) {
                            ThemeOption(
                                title = "跟随系统壁纸",
                                subtitle = "使用 Android 的动态配色",
                                selected = !usePreset,
                                onClick = { viewModel.setTheme(ThemeMode.DYNAMIC, settings.seedColor) },
                            )
                            ThemeOption(
                                title = "预设颜色",
                                subtitle = "浅色和深色模式各有一套配色",
                                selected = usePreset,
                                onClick = { viewModel.setTheme(ThemeMode.SEED, settings.seedColor) },
                            )
                        }
                    }
                    if (usePreset) {
                        Spacer(Modifier.size(8.dp))
                        val presets = remember(settings.seedColor) {
                            if (PresetColors.any { it.argb == settings.seedColor }) PresetColors
                            else PresetColors + PresetColor("已保存配色", settings.seedColor)
                        }
                        FlowRow(
                            modifier = Modifier.selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            presets.forEach { preset ->
                                PresetOption(
                                    preset = preset,
                                    selected = settings.seedColor == preset.argb,
                                    onClick = { viewModel.setTheme(ThemeMode.SEED, preset.argb) },
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // ---- 毛玻璃 ----
            GlassSurface(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "毛玻璃",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.size(4.dp))
                    Text(
                        text = if (blurSupported) {
                            "设置背景图后，面板会实时模糊其后方的图片"
                        } else {
                            "当前系统不支持实时模糊（需 Android 12L+），面板将以半透明色叠加在背景图上"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Spacer(Modifier.size(12.dp))
                    GlassPreview(config = previewConfig)

                    Spacer(Modifier.size(12.dp))
                    Text(
                        text = "面板不透明度 ${(alphaDraft * 100).toInt()}%",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Slider(
                        value = alphaDraft,
                        onValueChange = { alphaDraft = it },
                        valueRange = 0.25f..1f,
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 8.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                    )

                    BackgroundRow(
                        title = "浅色模式背景图",
                        configured = settings.lightBackgroundPath.isNotBlank(),
                        onPick = {
                            lightPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                            )
                        },
                        onClear = { viewModel.clearThemeBackground(dark = false) },
                    )
                    BackgroundRow(
                        title = "深色模式背景图",
                        configured = settings.darkBackgroundPath.isNotBlank(),
                        onPick = {
                            darkPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                            )
                        },
                        onClear = { viewModel.clearThemeBackground(dark = true) },
                    )

                    Spacer(Modifier.size(4.dp))
                    TextButton(onClick = viewModel::resetGlassAppearance) {
                        Text("恢复默认外观")
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

/** 毛玻璃实时预览：独立的背景宿主 + 一块面板，与全局效果一致。 */
@Composable
private fun GlassPreview(config: ThemeConfig) {
    val shape = RoundedCornerShape(16.dp)
    GlassHost(
        config = config,
        modifier = Modifier
            .fillMaxWidth()
            .height(150.dp)
            .clip(shape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), shape),
    ) {
        GlassSurface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
                .align(Alignment.Center),
            shape = RoundedCornerShape(14.dp),
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = "毛玻璃预览",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = "面板会以当前透明度叠加在背景上",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 单套背景图设置行：标题 + 状态 + 选择/清除。 */
@Composable
private fun BackgroundRow(
    title: String,
    configured: Boolean,
    onPick: () -> Unit,
    onClear: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = if (configured) "已设置" else "未设置（使用主题色渐变底）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onPick) { Text(if (configured) "更换" else "选择") }
        if (configured) {
            TextButton(onClick = onClear) { Text("清除") }
        }
    }
}

@Composable
private fun ThemeOption(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PresetOption(preset: PresetColor, selected: Boolean, onClick: () -> Unit) {
    val dark = LocalRolithaxDarkTheme.current
    val preview = remember(preset.argb, dark) { seedColorScheme(Color(preset.argb), dark) }
    val shape = MaterialTheme.shapes.medium
    Row(
        modifier = Modifier
            .clip(shape)
            .background(if (selected) preview.primaryContainer else MaterialTheme.colorScheme.surfaceContainer)
            .border(1.dp, if (selected) preview.primary else MaterialTheme.colorScheme.outlineVariant, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(28.dp).clip(CircleShape)) {
            Row(Modifier.fillMaxSize()) {
                Spacer(Modifier.fillMaxSize().weight(2f).background(preview.primary))
                Column(Modifier.fillMaxSize().weight(1f)) {
                    Spacer(Modifier.fillMaxWidth().weight(1f).background(preview.secondary))
                    Spacer(Modifier.fillMaxWidth().weight(1f).background(preview.tertiary))
                }
            }
            if (selected) {
                Icon(
                    Icons.Filled.Check, contentDescription = null, tint = preview.onPrimary,
                    modifier = Modifier.align(Alignment.CenterStart).size(17.dp),
                )
            }
        }
        Text(
            preset.name,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) preview.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        )
    }
}
