package com.wludy.rolithax.launcher.data

import android.content.Context
import com.wludy.rolithax.launcher.data.remote.DaemonTls
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** 一个 Daemon 连接配置。 */
data class DaemonConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val baseUrl: String = "",
    val apiKey: String = "",
    /** 允许 http:// 明文连接（勾选并经警告确认后才会保留明文地址）。 */
    val allowHttp: Boolean = false,
    /** 同一逻辑 Daemon 的备用地址；主地址始终保留在 [baseUrl]。 */
    val endpoints: List<String> = emptyList(),
    val trustedCertificates: Map<String, String> = emptyMap(),
    val pairingDeviceId: String? = null,
)

enum class ThemeMode { DYNAMIC, SEED }
enum class ThemeBrightness { SYSTEM, LIGHT, DARK }

/** 默认主题色：硫磺史莱姆黄绿（与 ui.theme.DEFAULT_SEED_COLOR 保持一致）。 */
const val DEFAULT_SEED_COLOR = 0xFF9FA83A

/**
 * 1.7.2 及以前的默认主题色(青蓝 0xFF00838F)。
 * 老版本未写盘时按默认值兜底，因此读到该值且无迁移标记时视为「未自定义」，
 * 一次性升级到 [DEFAULT_SEED_COLOR]；迁移后用户再显式选择青蓝预设不受影响。
 */
private const val LEGACY_DEFAULT_SEED_COLOR = 0xFF00838F

/** 玻璃面板默认不透明度（与 ui.theme.DEFAULT_GLASS_ALPHA 保持一致）。 */
private const val DEFAULT_GLASS_ALPHA = 0.78f

/** 更新渠道：稳定版(默认) / 测试版(Beta)。 */
enum class UpdateChannel { STABLE, BETA }

/** 应用全局设置(主题 + 多 Daemon + 更新渠道 + 引导状态 + 本机开服默认值)。 */
data class AppSettings(
    val daemons: List<DaemonConfig> = emptyList(),
    val activeDaemonId: String? = null,
    val themeMode: ThemeMode = ThemeMode.SEED,
    val themeBrightness: ThemeBrightness = ThemeBrightness.SYSTEM,
    val seedColor: Long = DEFAULT_SEED_COLOR,
    /** 毛玻璃面板不透明度（0.25-1.0，1.0 为不透明）。 */
    val glassAlpha: Float = DEFAULT_GLASS_ALPHA,
    /** 浅色模式自定义背景图路径（filesDir/theme 下）；空串表示未设置。 */
    val lightBackgroundPath: String = "",
    /** 深色模式自定义背景图路径；空串表示未设置。 */
    val darkBackgroundPath: String = "",
    val updateChannel: UpdateChannel = UpdateChannel.STABLE,
    val onboarded: Boolean = false,
    val disclaimerAccepted: Boolean = false,
    // 本机开服默认参数（本地页可临时覆盖）
    val localMinMemMb: Int = 1024,
    val localMaxMemMb: Int = 2048,
    val localJvmArgs: String = "",
    val localKeepAlive: Boolean = true,
    val localKeepScreenOn: Boolean = false,
    val localUseSerialGc: Boolean = true,
    /** 本机开服增强模式：Shizuku 可用时以 shell 权限 exec 真正的 java 子进程（多实例/可重启/跨版本）。 */
    val localUseShizuku: Boolean = false,
    /** Daemon 配置暂时无法读取，此时必须保留原记录。 */
    val daemonDecodeFailed: Boolean = false,
) {
    val activeDaemon: DaemonConfig?
        get() = daemons.firstOrNull { it.id == activeDaemonId }
}

private val Context.settingsDataStore by preferencesDataStore(name = "settings")

class SettingsStore internal constructor(
    private val store: DataStore<Preferences>,
    private val filesDir: File,
    private val encrypt: (String) -> String? = CryptoManager::encrypt,
    private val decrypt: (String) -> String? = CryptoManager::decrypt,
) {
    constructor(context: Context) : this(context.settingsDataStore, context.filesDir)

    private val gson = Gson()
    private val mutex = Mutex()

    private val migrationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val retryVersion = MutableStateFlow(0)
    private var lastDecoded: Pair<String, DecodedDaemons>? = null

    @Volatile
    private var legacyMigrationAttemptedFor: Int? = null

    @Volatile
    private var legacyBackupCleanupScheduled = false

    private object Keys {
        val DAEMONS = stringPreferencesKey("daemons")
        val CURSEFORGE_API_KEY = stringPreferencesKey("curseforge_api_key")
        /** 旧版本写入的损坏 Daemon JSON 备份；读取时会清除，避免明文长期留存。 */
        val DAEMONS_BACKUP = stringPreferencesKey("daemons_backup_corrupt")
        val ACTIVE_DAEMON = stringPreferencesKey("active_daemon")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val THEME_BRIGHTNESS = stringPreferencesKey("theme_brightness")
        val SEED_COLOR = longPreferencesKey("seed_color")
        /** 主题色迁移标记：置位后老默认青蓝不再被重写为品牌新默认色。 */
        val SEED_COLOR_MIGRATED = booleanPreferencesKey("seed_color_migrated")
        val GLASS_ALPHA = floatPreferencesKey("glass_alpha")
        val BACKGROUND_LIGHT = stringPreferencesKey("background_light")
        val BACKGROUND_DARK = stringPreferencesKey("background_dark")
        val ONBOARDED = booleanPreferencesKey("onboarded")
        val DISCLAIMER_ACCEPTED = booleanPreferencesKey("disclaimer_accepted")
        val UPDATE_CHANNEL = stringPreferencesKey("update_channel")
        val LOCAL_MIN_MEM = intPreferencesKey("local_min_mem")
        val LOCAL_MAX_MEM = intPreferencesKey("local_max_mem")
        val LOCAL_JVM_ARGS = stringPreferencesKey("local_jvm_args")
        val LOCAL_KEEP_ALIVE = booleanPreferencesKey("local_keep_alive")
        val LOCAL_KEEP_SCREEN_ON = booleanPreferencesKey("local_keep_screen_on")
        val LOCAL_USE_SERIAL_GC = booleanPreferencesKey("local_use_serial_gc")
        val LOCAL_USE_SHIZUKU = booleanPreferencesKey("local_use_shizuku")
    }

    val settingsFlow: Flow<AppSettings> = store.data.combine(retryVersion) { prefs, _ ->
        if (prefs.contains(Keys.DAEMONS_BACKUP)) clearLegacyCorruptBackup()
        val rawDaemons = prefs[Keys.DAEMONS]
        val decoded = rawDaemons?.let(::decodeDaemons)
        AppSettings(
            daemons = decoded?.daemons ?: emptyList(),
            activeDaemonId = prefs[Keys.ACTIVE_DAEMON]?.takeIf { it.isNotBlank() },
            themeMode = if (prefs[Keys.THEME_MODE] == "dynamic") ThemeMode.DYNAMIC else ThemeMode.SEED,
            themeBrightness = when (prefs[Keys.THEME_BRIGHTNESS]) {
                "light" -> ThemeBrightness.LIGHT
                "dark" -> ThemeBrightness.DARK
                else -> ThemeBrightness.SYSTEM
            },
            // 老版本默认色(青蓝)在迁移前视为「未自定义」，统一升级为硫磺史莱姆品牌色。
            seedColor = prefs[Keys.SEED_COLOR]?.takeIf {
                it != LEGACY_DEFAULT_SEED_COLOR || prefs[Keys.SEED_COLOR_MIGRATED] == true
            } ?: DEFAULT_SEED_COLOR,
            glassAlpha = prefs[Keys.GLASS_ALPHA] ?: DEFAULT_GLASS_ALPHA,
            lightBackgroundPath = prefs[Keys.BACKGROUND_LIGHT].orEmpty(),
            darkBackgroundPath = prefs[Keys.BACKGROUND_DARK].orEmpty(),
            updateChannel = when (prefs[Keys.UPDATE_CHANNEL]) {
                "beta" -> UpdateChannel.BETA
                else -> UpdateChannel.STABLE
            },
            onboarded = prefs[Keys.ONBOARDED] ?: false,
            disclaimerAccepted = prefs[Keys.DISCLAIMER_ACCEPTED] ?: false,
            localMinMemMb = prefs[Keys.LOCAL_MIN_MEM] ?: 1024,
            localMaxMemMb = prefs[Keys.LOCAL_MAX_MEM] ?: 2048,
            localJvmArgs = prefs[Keys.LOCAL_JVM_ARGS].orEmpty(),
            localKeepAlive = prefs[Keys.LOCAL_KEEP_ALIVE] ?: true,
            localKeepScreenOn = prefs[Keys.LOCAL_KEEP_SCREEN_ON] ?: false,
            localUseSerialGc = prefs[Keys.LOCAL_USE_SERIAL_GC] ?: true,
            localUseShizuku = prefs[Keys.LOCAL_USE_SHIZUKU] ?: false,
            daemonDecodeFailed = decoded?.failed == true,
        )
    }.flowOn(Dispatchers.IO)

    private val curseForgeApiKeyFlow = store.data
        .map { it[Keys.CURSEFORGE_API_KEY] }.distinctUntilChanged()
        .map { it?.takeIf(CryptoManager::isEncrypted)?.let(CryptoManager::decrypt) }
        .flowOn(Dispatchers.IO)

    val curseForgeApiKeyConfigured: Flow<Boolean> = curseForgeApiKeyFlow.map { !it.isNullOrBlank() }.catch { emit(false) }

    suspend fun readCurseForgeApiKey(): String? = curseForgeApiKeyFlow.first()

    suspend fun setCurseForgeApiKey(value: String) = mutex.withLock {
        val key = value.trim()
        require(key.length <= 4096 && key.all { it.code in 33..126 }) { "API Key 包含无效字符或超出长度限制" }
        val encrypted = key.takeUnless(String::isEmpty)?.let {
            withContext(Dispatchers.IO) { CryptoManager.encrypt(it) } ?: error("无法加密 CurseForge API Key")
        }
        store.edit { prefs ->
            if (encrypted == null) prefs.remove(Keys.CURSEFORGE_API_KEY)
            else prefs[Keys.CURSEFORGE_API_KEY] = encrypted
        }
    }

    suspend fun update(transform: (AppSettings) -> AppSettings): Unit = mutex.withLock {
        val previous = settingsFlow.first()
        val next = transform(previous)
        val changed = previous.daemons != next.daemons
        val activeChanged = previous.activeDaemonId != next.activeDaemonId
        check(!previous.daemonDecodeFailed || (!changed && !activeChanged)) {
            "原有连接暂时无法读取，请先在连接管理中重试或清除失效配置"
        }
        val encryptedDaemons = if (changed) withContext(Dispatchers.IO) { encodeDaemons(next.daemons) } else null
        store.edit { prefs ->
            if (encryptedDaemons != null) prefs[Keys.DAEMONS] = encryptedDaemons
            prefs.remove(Keys.DAEMONS_BACKUP)
            if (activeChanged) prefs[Keys.ACTIVE_DAEMON] = next.activeDaemonId.orEmpty()
            prefs[Keys.THEME_MODE] = if (next.themeMode == ThemeMode.SEED) "seed" else "dynamic"
            prefs[Keys.THEME_BRIGHTNESS] = when (next.themeBrightness) {
                ThemeBrightness.SYSTEM -> "system"
                ThemeBrightness.LIGHT -> "light"
                ThemeBrightness.DARK -> "dark"
            }
            prefs[Keys.SEED_COLOR] = next.seedColor
            prefs[Keys.SEED_COLOR_MIGRATED] = true
            prefs[Keys.GLASS_ALPHA] = next.glassAlpha
            prefs[Keys.BACKGROUND_LIGHT] = next.lightBackgroundPath
            prefs[Keys.BACKGROUND_DARK] = next.darkBackgroundPath
            prefs[Keys.ONBOARDED] = next.onboarded
            prefs[Keys.DISCLAIMER_ACCEPTED] = next.disclaimerAccepted
            prefs[Keys.UPDATE_CHANNEL] = when (next.updateChannel) {
                UpdateChannel.BETA -> "beta"
                UpdateChannel.STABLE -> "stable"
            }
            prefs[Keys.LOCAL_MIN_MEM] = next.localMinMemMb
            prefs[Keys.LOCAL_MAX_MEM] = next.localMaxMemMb
            prefs[Keys.LOCAL_JVM_ARGS] = next.localJvmArgs
            prefs[Keys.LOCAL_KEEP_ALIVE] = next.localKeepAlive
            prefs[Keys.LOCAL_KEEP_SCREEN_ON] = next.localKeepScreenOn
            prefs[Keys.LOCAL_USE_SERIAL_GC] = next.localUseSerialGc
            prefs[Keys.LOCAL_USE_SHIZUKU] = next.localUseShizuku
        }
        val obsolete = setOf(previous.lightBackgroundPath, previous.darkBackgroundPath) -
            setOf(next.lightBackgroundPath, next.darkBackgroundPath, "")
        if (obsolete.isNotEmpty()) withContext(Dispatchers.IO + NonCancellable) {
            runCatching {
                val root = File(filesDir, "theme").canonicalFile
                obsolete.map { File(it).canonicalFile }.filter { it.parentFile == root }.forEach { it.delete() }
            }.onFailure { AppLogger.w("Settings", "清理旧背景图失败", it) }
        }
    }

    /**
     * 新增或更新一个 Daemon。
     * 去主连接：只在尚无默认项（首次添加、或默认项已被删）时把该 Daemon 补为默认，
     * 编辑已有 Daemon 不会抢走默认位。
     */
    suspend fun upsertDaemon(config: DaemonConfig) = update { s ->
        val exists = s.daemons.any { it.id == config.id }
        val daemons = if (exists) {
            s.daemons.map { if (it.id == config.id) config else it }
        } else {
            s.daemons + config
        }
        val active = s.activeDaemonId?.takeIf { id -> daemons.any { it.id == id } } ?: config.id
        s.copy(daemons = daemons, activeDaemonId = active)
    }

    suspend fun removeDaemon(id: String) = update { s ->
        val daemons = s.daemons.filter { it.id != id }
        val active = if (s.activeDaemonId == id) daemons.firstOrNull()?.id else s.activeDaemonId
        s.copy(daemons = daemons, activeDaemonId = active)
    }

    suspend fun setActiveDaemon(id: String) = update {
        require(it.daemons.any { daemon -> daemon.id == id }) { "连接已移除" }
        it.copy(activeDaemonId = id)
    }

    suspend fun setTheme(mode: ThemeMode, seedColor: Long) =
        update { it.copy(themeMode = mode, seedColor = seedColor) }

    suspend fun setThemeBrightness(brightness: ThemeBrightness) =
        update { it.copy(themeBrightness = brightness) }

    /** 保存毛玻璃面板不透明度。 */
    suspend fun setGlassAlpha(alpha: Float) = update { it.copy(glassAlpha = alpha) }

    /** 保存自定义背景图路径（[dark] 选择深浅模式槽位）。 */
    suspend fun setThemeBackground(dark: Boolean, path: String) = update {
        if (dark) it.copy(darkBackgroundPath = path) else it.copy(lightBackgroundPath = path)
    }

    /** 恢复毛玻璃默认：清空背景图并回到默认不透明度。 */
    suspend fun resetGlassAppearance() = update {
        it.copy(
            glassAlpha = DEFAULT_GLASS_ALPHA,
            lightBackgroundPath = "",
            darkBackgroundPath = "",
        )
    }

    suspend fun setUpdateChannel(channel: UpdateChannel) =
        update { it.copy(updateChannel = channel) }

    /** 保存本机开服的默认性能参数。 */
    suspend fun setLocalServer(
        minMemMb: Int,
        maxMemMb: Int,
        jvmArgs: String,
        keepAlive: Boolean,
        useSerialGc: Boolean,
        keepScreenOn: Boolean = false,
    ) = update {
        it.copy(
            localMinMemMb = minMemMb,
            localMaxMemMb = maxMemMb,
            localJvmArgs = jvmArgs,
            localKeepAlive = keepAlive,
            localKeepScreenOn = keepScreenOn,
            localUseSerialGc = useSerialGc,
        )
    }

    suspend fun markOnboarded() = update { it.copy(onboarded = true) }

    /** 开关本机开服增强模式（Shizuku exec）。 */
    suspend fun setLocalUseShizuku(enabled: Boolean) = update { it.copy(localUseShizuku = enabled) }

    /** 用户已同意第三方免责声明。 */
    suspend fun acceptDisclaimer() = update { it.copy(disclaimerAccepted = true) }

    private fun encodeDaemons(daemons: List<DaemonConfig>): String {
        validateDaemonRecords(daemons)
        val json = gson.toJson(daemons)
        return encrypt(json)
            ?: throw IllegalStateException("Daemon 配置加密失败，未保存设置")
    }

    private data class DecodedDaemons(val daemons: List<DaemonConfig>, val failed: Boolean)

    /**
     * 新格式加密整个配置；旧格式仅加密 API Key，读取后异步迁移。
     */
    @Synchronized
    private fun decodeDaemons(stored: String): DecodedDaemons {
        lastDecoded?.let { if (it.first == stored) return it.second }
        lastDecoded = null
        val result = decodeStored(stored)
        if (!result.failed && CryptoManager.isEncrypted(stored)) lastDecoded = stored to result
        return result
    }

    private fun decodeStored(stored: String): DecodedDaemons {
        if (stored.isBlank()) return DecodedDaemons(emptyList(), failed = false)
        val encrypted = CryptoManager.isEncrypted(stored)
        val json = if (encrypted) decrypt(stored) ?: return DecodedDaemons(emptyList(), true) else stored
        val parsed = runCatching {
            gson.fromJson<List<DaemonConfig>>(json, object : TypeToken<List<DaemonConfig>>() {}.type)
                ?.also(::validateDaemonRecords)
        }.getOrNull() ?: return DecodedDaemons(emptyList(), failed = true)
        if (encrypted) return DecodedDaemons(parsed, failed = false)

        val migrated = mutableListOf<DaemonConfig>()
        for (daemon in parsed) {
            val key = if (CryptoManager.isEncrypted(daemon.apiKey)) {
                decrypt(daemon.apiKey) ?: return DecodedDaemons(emptyList(), failed = true)
            } else {
                daemon.apiKey
            }
            migrated += daemon.copy(apiKey = key)
        }
        scheduleLegacyDaemonMigration(stored, migrated)
        return DecodedDaemons(migrated, failed = false)
    }

    private fun scheduleLegacyDaemonMigration(stored: String, daemons: List<DaemonConfig>) {
        val fingerprint = stored.hashCode()
        synchronized(this) {
            if (legacyMigrationAttemptedFor == fingerprint) return
            legacyMigrationAttemptedFor = fingerprint
        }
        migrationScope.launch {
            runCatching {
                val encrypted = encodeDaemons(daemons)
                store.edit { prefs ->
                    if (prefs[Keys.DAEMONS] == stored) prefs[Keys.DAEMONS] = encrypted
                    prefs.remove(Keys.DAEMONS_BACKUP)
                }
            }.onFailure {
                AppLogger.e("Settings", "Daemon 配置加密迁移失败；未写入明文替代值")
            }
        }
    }

    fun retryDaemons() {
        retryVersion.update { it + 1 }
    }

    suspend fun clearUnreadableDaemons(): Boolean = mutex.withLock {
        var cleared = false
        store.edit { prefs ->
            val stored = prefs[Keys.DAEMONS] ?: return@edit
            if (decodeDaemons(stored).failed) {
                prefs.remove(Keys.DAEMONS)
                prefs.remove(Keys.ACTIVE_DAEMON)
                prefs.remove(Keys.DAEMONS_BACKUP)
                cleared = true
            }
        }
        retryDaemons()
        cleared
    }

    private fun clearLegacyCorruptBackup() {
        if (legacyBackupCleanupScheduled) return
        legacyBackupCleanupScheduled = true
        migrationScope.launch {
            runCatching {
                store.edit { it.remove(Keys.DAEMONS_BACKUP) }
            }.onFailure { AppLogger.w("Settings", "清理旧版 Daemon 备份失败", it) }
        }
    }
}


internal fun validateDaemonRecords(daemons: List<DaemonConfig>) {
    val ids = mutableSetOf<String>()
    for (config in daemons) {
        require(config.id.isNotBlank() && ids.add(config.id)) { "连接标识无效或重复" }
        require(config.baseUrl.isNotBlank() && config.endpoints.all { it.isNotBlank() }) { "连接地址无效" }
        requireNotNull(config.name)
        requireNotNull(config.apiKey)
        DaemonTls.validate(config.trustedCertificates)
        config.pairingDeviceId?.let { require(UUID.fromString(it).toString() == it) { "配对设备标识无效" } }
    }
}
