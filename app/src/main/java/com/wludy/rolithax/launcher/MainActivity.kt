package com.wludy.rolithax.launcher

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.rememberNavController
import com.wludy.rolithax.launcher.data.AppSettings
import com.wludy.rolithax.launcher.data.ServerRef
import com.wludy.rolithax.launcher.data.ThemeBrightness
import com.wludy.rolithax.launcher.ui.ServerNotificationHelper
import com.wludy.rolithax.launcher.ui.navigation.AppNavHost
import com.wludy.rolithax.launcher.ui.navigation.Routes
import com.wludy.rolithax.launcher.ui.theme.GlassHost
import com.wludy.rolithax.launcher.ui.theme.RolithaxTheme
import com.wludy.rolithax.launcher.ui.theme.ThemeConfig
import com.wludy.rolithax.launcher.ui.update.CrashReportDialog
import com.wludy.rolithax.launcher.ui.update.DisclaimerDialog
import com.wludy.rolithax.launcher.ui.update.UpdateHost
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    /** 通知点击待打开的实例（去主连接：daemonId + instanceId 才能定位）；null 表示无。 */
    private val pendingRef = mutableStateOf<ServerRef?>(null)

    /** 从 Intent 取通知携带的实例定位符（本机实例 instanceId = 目录名，因此按 String 读取）。 */
    private fun intentServerRef(intent: Intent?): ServerRef? {
        val instanceId = intent?.getStringExtra(ServerNotificationHelper.EXTRA_INSTANCE_ID)
        val daemonId = intent?.getStringExtra(ServerNotificationHelper.EXTRA_DAEMON_ID)
        if (instanceId.isNullOrBlank() || daemonId.isNullOrBlank()) return null
        return ServerRef(daemonId, instanceId)
    }

    // lint 的 K2 UAST 会误报下面 produceState 没有赋值（实际在 lambda 内赋值），此处定点抑制
    @Suppress("ProduceStateDoesNotAssignValue")
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        pendingRef.value = intentServerRef(intent)

        val app = application as RolithaxApplication
        setContent {
            // 用 nullable 初始值区分"尚未加载"与"已加载"：免责协议必须等 DataStore
            // 首次真实值落盘后再渲染，避免非初次打开时 disclaimerAccepted 一闪而过。
            val settingsState by app.container.settings.collectAsStateWithLifecycle()
            val storageReady by androidx.compose.runtime.produceState(false, app.container) {
                app.container.localStorageReady.await()
                value = true
            }
            val settings = settingsState ?: AppSettings()
            val darkTheme = when (settings.themeBrightness) {
                ThemeBrightness.SYSTEM -> isSystemInDarkTheme()
                ThemeBrightness.LIGHT -> false
                ThemeBrightness.DARK -> true
            }
            DisposableEffect(darkTheme) {
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
                onDispose { }
            }
            DisposableEffect(settings.localKeepScreenOn) {
                if (settings.localKeepScreenOn) {
                    window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                onDispose { window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            }
            val scope = rememberCoroutineScope()
            val context = LocalContext.current
            val navController = rememberNavController()

            // Android 13+ 请求通知权限（用于服务器启停状态通知）
            val notificationPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission(),
            ) { }
            LaunchedEffect(Unit) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            LaunchedEffect(storageReady, settingsState?.onboarded, pendingRef.value) {
                val ref = pendingRef.value
                if (ref != null && storageReady && settingsState?.onboarded == true) {
                    navController.currentBackStackEntryFlow.first()
                    navController.navigate(Routes.console(ref)) {
                        launchSingleTop = true
                    }
                    pendingRef.value = null
                }
            }

            val themeConfig = ThemeConfig(
                mode = settings.themeMode,
                seedColor = settings.seedColor,
                glassAlpha = settings.glassAlpha,
                lightBackground = settings.lightBackgroundPath,
                darkBackground = settings.darkBackgroundPath,
            )
            RolithaxTheme(darkTheme = darkTheme, themeConfig = themeConfig) {
                // 背景层注册为模糊源：各页面 Scaffold 保持透明，玻璃面板实时模糊其后方背景
                GlassHost(config = themeConfig, modifier = Modifier.fillMaxSize()) {
                    if (settingsState != null && storageReady) {
                        AppNavHost(settings = settings, navController = navController)
                    }
                    // 全局更新弹窗：启动自动检查 + 手动检查结果都走这里
                    UpdateHost()
                    // 崩溃报告弹窗：上次会话发生未捕获异常时展示
                    CrashReportDialog()
                    // 首次开屏免责协议：5 秒后可确认，同意后持久化（仅真实加载后渲染）
                    if (settingsState != null) {
                        DisclaimerDialog(
                            settings = settingsState!!,
                            onAccept = {
                                scope.launch { app.container.settingsStore.acceptDisclaimer() }
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingRef.value = intentServerRef(intent)
    }
}
