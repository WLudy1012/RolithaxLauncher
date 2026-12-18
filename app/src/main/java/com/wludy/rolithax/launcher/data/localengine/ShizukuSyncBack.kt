package com.wludy.rolithax.launcher.data.localengine

/**
 * Shizuku 增强模式退出后回同步的远端顶层条目筛选。
 *
 * 不能只回拉固定名单：服务端/插件会在运行期间生成 `config/`、`bukkit.yml`、自定义
 * `level-name` 世界、`usercache.json` 等文件；漏掉它们会在下次 `pushInstance` 覆盖远端
 * 目录时被清空。这里回拉除 JVM staging 暂存目录外的全部顶层条目。
 */
internal object ShizukuSyncBack {
    /** staged 运行时由 ShizukuShellEngine.buildOptions 指定的临时目录，不属于实例数据。 */
    private val EXCLUDED_TOP_LEVEL_NAMES = setOf("tmp", "home", "natives")

    fun selectTopLevelNames(entries: List<String>): List<String> = entries
        .asSequence()
        .filter { it.isNotEmpty() && it != "." && it != ".." && '/' !in it }
        .filterNot { it in EXCLUDED_TOP_LEVEL_NAMES }
        .distinct()
        .toList()
}
