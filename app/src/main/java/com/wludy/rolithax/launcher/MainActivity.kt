package com.wludy.rolithax.launcher

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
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
            val settingsState by app.container.settings.collectAsStateWithLifecycle()
            val readFailed by app.container.startupSettings.readFailed.collectAsStateWithLifecycle()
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
            val navController = rememberNavController()
            val canNavigate = storageReady && settings.disclaimerAccepted
            LaunchedEffect(canNavigate, settings.onboarded, pendingRef.value) {
                val ref = pendingRef.value
                if (ref != null && canNavigate && settings.onboarded) {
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
                    if (canNavigate) {
                        AppNavHost(settings = settings, navController = navController)
                        if (settings.onboarded) {
                            UpdateHost()
                            CrashReportDialog()
                        }
                    }
                    if (readFailed) {
                        AlertDialog(
                            onDismissRequest = {},
                            title = { Text("无法读取应用设置") },
                            text = { Text("原有设置已保留。请检查设备存储空间后重试。") },
                            confirmButton = {
                                TextButton(onClick = app.container.startupSettings::retry) { Text("重试") }
                            },
                            dismissButton = {
                                TextButton(onClick = { finish() }) { Text("退出") }
                            },
                        )
                    } else if (settingsState != null && !settings.disclaimerAccepted) {
                        DisclaimerDialog(onAccept = app.container.settingsStore::acceptDisclaimer)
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
