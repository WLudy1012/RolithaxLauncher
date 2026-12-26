package com.wludy.rolithax.launcher.data.localengine

import java.io.File

internal object LocalConfigFiles {
    private const val MAX_EDITOR_BYTES = 2 * 1024 * 1024

    fun resolve(dir: File, name: String): File {
        require(name == ServerFiles.EULA_NAME || name == ServerFiles.PROPERTIES_NAME) { "该文件无法在此编辑" }
        val file = File(dir.canonicalFile, name)
        check(file == file.canonicalFile && (!file.exists() || file.isFile)) { "配置文件路径无效" }
        return file
    }

    fun read(file: File): String {
        if (!file.exists()) return ""
        require(file.length() <= MAX_EDITOR_BYTES) { "文件超过 2 MB，请使用外部编辑器" }
        return file.readBytes().decodeToString(throwOnInvalidSequence = true)
    }

    fun save(file: File, original: String, content: String) {
        require(content.toByteArray().size <= MAX_EDITOR_BYTES) { "文件超过 2 MB，请使用外部编辑器" }
        check(read(file) == original) { "文件已被其他操作修改，请复制你的改动后重新打开" }
        file.replaceText(content)
    }
}

internal fun File.replaceText(content: String) = replaceContents { it.writeText(content) }

internal inline fun File.replaceContents(write: (File) -> Unit) {
    val directory = requireNotNull(absoluteFile.parentFile).canonicalFile
    val target = File(directory, name)
    require(target == target.canonicalFile && (!target.exists() || target.isFile)) { "目标文件无效：$name" }
    val temporary = File.createTempFile(".rolithax-", ".part", directory)
    try {
        write(temporary)
        check(temporary.renameTo(target)) { "无法写入 $name，原文件已保留" }
    } finally {
        temporary.delete()
    }
}
