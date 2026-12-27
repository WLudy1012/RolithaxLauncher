package com.wludy.rolithax.launcher.data

import com.google.gson.Gson
import com.wludy.rolithax.launcher.data.localengine.InstanceStorage
import com.wludy.rolithax.launcher.data.localengine.LocalInstancePlacement
import com.wludy.rolithax.launcher.data.localengine.LocalStorage
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class BackupContent(
    val settings: AppSettings,
    val instances: Set<Pair<InstanceStorage, String>>,
    val files: Int,
)

internal class BackupArchive(private val themeDir: File, private val publicGranted: () -> Boolean) {
    private val gson = Gson()

    suspend fun write(
        raw: OutputStream,
        password: CharArray,
        settings: AppSettings,
        instances: List<LocalInstancePlacement>,
    ) {
        validateSettings(settings)
        require(instances.map { it.dirName }.distinct().size == instances.size) { "不同存储位置存在同名实例，无法备份" }
        val salt = ByteArray(SALT_BYTES).also(SecureRandom()::nextBytes)
        val iv = ByteArray(IV_BYTES).also(SecureRandom()::nextBytes)
        writeHeader(raw, salt, iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, deriveKey(password, salt), GCMParameterSpec(TAG_BITS, iv))
        }
        CipherOutputStream(BufferedOutputStream(raw), cipher).use { encrypted ->
            ZipOutputStream(encrypted).use { zip -> writeArchive(zip, settings, instances) }
        }
    }

    private suspend fun writeArchive(zip: ZipOutputStream, settings: AppSettings, instances: List<LocalInstancePlacement>) {
        putText(zip, "manifest.json", gson.toJson(Manifest()), MAX_MANIFEST_BYTES)
        putText(zip, "settings.json", gson.toJson(settings.forTransfer()), MAX_SETTINGS_BYTES)
        var total = 0L
        var count = 2
        val buffer = ByteArray(BUFFER_BYTES)

        suspend fun putFile(name: String, file: File) {
            validateEntry(name)
            require(file.isFile && file.canonicalFile == file) { "备份文件无效：$name" }
            val size = file.length()
            require(size <= MAX_FILE_BYTES && size <= MAX_TOTAL_BYTES - total) { "备份文件过大：$name" }
            checkEntryCount(++count)
            zip.putNextEntry(ZipEntry(name))
            val copied = file.inputStream().use { copyLimited(it, zip, size, buffer) }
            require(copied == size) { "备份期间文件发生变化：$name" }
            total += copied
            zip.closeEntry()
        }

        themeFile(settings.lightBackgroundPath)?.let { putFile("theme/background_light", it) }
        themeFile(settings.darkBackgroundPath)?.let { putFile("theme/background_dark", it) }
        for (instance in instances) {
            val root = instance.dir.canonicalFile
            require(root.isDirectory && LocalStorage.sanitizeName(instance.dirName) == instance.dirName) {
                "实例目录无效，请检查名称：${instance.dirName}"
            }
            val tree = root.walkTopDown().onEnter { dir ->
                require(dir == dir.canonicalFile) { "备份目录不能包含链接" }
                dir.parentFile != root || (dir.name != "logs" && dir.name != "cache" && !dir.name.startsWith(".rolithax-install-"))
            }.onFail { _, error -> throw error }
            for (file in tree) {
                currentCoroutineContext().ensureActive()
                if (!file.isFile || file.name.endsWith(".part")) continue
                val relative = file.relativeTo(root).invariantSeparatorsPath
                putFile("instances/${instance.storage.key}/${instance.dirName}/$relative", file)
            }
        }
    }

    suspend fun read(input: InputStream, password: CharArray, staging: File): BackupContent {
        val buffered = BufferedInputStream(input)
        val header = readHeader(buffered)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, deriveKey(password, header.salt, header.iterations), GCMParameterSpec(TAG_BITS, header.iv))
        }
        var settings: AppSettings? = null
        var manifestRead = false
        var total = 0L
        var entries = 0
        val instances = linkedSetOf<Pair<InstanceStorage, String>>()
        val buffer = ByteArray(BUFFER_BYTES)
        var files = 0
        val seenNames = mutableSetOf<String>()
        val decrypted = DecryptedStream(buffered, cipher, currentCoroutineContext())
        ZipInputStream(decrypted).use { zip ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = zip.nextEntry ?: break
                checkEntryCount(++entries)
                if (entry.isDirectory) {
                    validateEntry(entry.name.removeSuffix("/"))
                    require(zip.read() == -1) { "备份目录包含文件内容" }
                    continue
                }
                val name = validateEntry(entry.name)
                require(seenNames.add(name)) { "备份包含重复路径：$name" }
                when {
                    name == "manifest.json" -> {
                        val text = zip.readLimited(MAX_MANIFEST_BYTES).toString(Charsets.UTF_8)
                        val manifest = gson.fromJson(text, Manifest::class.java)
                        require(manifest?.version == FORMAT_VERSION) { "不支持的备份版本" }
                        manifestRead = true
                    }
                    name == "settings.json" -> {
                        val text = zip.readLimited(MAX_SETTINGS_BYTES).toString(Charsets.UTF_8)
                        settings = requireNotNull(gson.fromJson(text, AppSettings::class.java)) { "备份设置无效" }
                            .also(::validateSettings)
                    }
                    name.startsWith("instances/") -> {
                        val parts = name.split('/')
                        require(parts.size >= 4) { "实例路径格式错误" }
                        val storage = InstanceStorage.entries.singleOrNull { it.key == parts[1] } ?: error("未知存储位置")
                        if (storage == InstanceStorage.PUBLIC) require(publicGranted()) { "当前设备未授予公共目录权限" }
                        val dirName = LocalStorage.sanitizeName(parts[2])
                        require(dirName == parts[2]) { "实例目录名不合法" }
                        val relative = parts.drop(3).joinToString("/")
                        require(relative.isNotBlank()) { "实例文件路径为空" }
                        val out = File(staging, "instances/${storage.key}/$dirName/$relative").canonicalFile
                        val base = File(staging, "instances/${storage.key}/$dirName").canonicalFile
                        require(out.path.startsWith(base.path + File.separator)) { "实例路径越界" }
                        out.parentFile?.mkdirs()
                        total += extract(zip, out, total, buffer)
                        files++
                        instances += storage to dirName
                    }
                    name == "theme/background_light" || name == "theme/background_dark" -> {
                        val out = File(staging, name).canonicalFile
                        val base = File(staging, "theme").canonicalFile
                        require(out.path.startsWith(base.path + File.separator)) { "主题文件路径越界" }
                        out.parentFile?.mkdirs()
                        total += extract(zip, out, total, buffer)
                    }
                    else -> error("未知备份条目：$name")
                }
                zip.closeEntry()
            }
            while (decrypted.read(buffer) != -1) currentCoroutineContext().ensureActive()
        }
        require(manifestRead) { "备份缺少版本清单" }
        require(instances.map { it.second }.distinct().size == instances.size) { "备份中存在跨存储位置的同名实例" }
        return BackupContent(settings?.forTransfer() ?: error("备份缺少设置清单"), instances, files)
    }

    private fun AppSettings.forTransfer() = copy(
        daemons = daemons.map { it.copy(trustedCertificates = emptyMap(), pairingDeviceId = null) },
    )

    private fun validateSettings(settings: AppSettings) {
        require(!settings.daemonDecodeFailed) { "连接配置未能读取，请先在连接管理中重试" }
        validateDaemonRecords(settings.daemons)
        requireNotNull(settings.themeMode)
        requireNotNull(settings.themeBrightness)
        requireNotNull(settings.updateChannel)
        requireNotNull(settings.localJvmArgs)
    }

    private fun themeFile(path: String): File? {
        if (path.isBlank()) return null
        val file = File(path).canonicalFile
        val root = themeDir.canonicalFile
        return file.takeIf { it.isFile && it.path.startsWith(root.path + File.separator) }
    }

    private fun putText(zip: ZipOutputStream, name: String, text: String, limit: Int) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= limit) { "备份清单过大：$name" }
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }

    private suspend fun extract(input: InputStream, out: File, total: Long, buffer: ByteArray): Long {
        require(out.createNewFile()) { "备份文件重复：${out.name}" }
        return out.outputStream().use { copyLimited(input, it, minOf(MAX_FILE_BYTES, MAX_TOTAL_BYTES - total), buffer) }
    }

    private suspend fun copyLimited(input: InputStream, output: OutputStream, limit: Long, buffer: ByteArray): Long {
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            require(total <= limit) { "备份文件超过大小限制" }
            output.write(buffer, 0, read)
        }
        return total
    }

    private fun InputStream.readLimited(limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(BUFFER_BYTES)
        var total = 0
        while (true) {
            val read = read(buffer)
            if (read < 0) break
            total += read
            require(total <= limit) { "备份清单过大" }
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    internal fun checkEntryCount(count: Int) {
        require(count <= MAX_ENTRIES) { "备份条目过多（包含清单最多 $MAX_ENTRIES 项）" }
    }

    internal fun validateEntry(name: String): String {
        require(name.isNotBlank() && name.length <= 240 && !name.startsWith('/') && !name.contains('\\')) { "备份路径不合法" }
        val normalized = name.split('/')
        require(normalized.none { it.isBlank() || it == "." || it == ".." || '\u0000' in it }) { "备份路径越界" }
        require(normalized.size <= 16) { "备份路径层级过深" }
        return name
    }

    // ZIP 结束标记可能早于加密流末尾。读到 EOF 后由 Cipher 完成认证，再提交暂存目录。
    private class DecryptedStream(
        private val source: InputStream,
        private val cipher: Cipher,
        private val context: CoroutineContext,
    ) : InputStream() {
        private val input = ByteArray(BUFFER_BYTES)
        private val single = ByteArray(1)
        private var output = ByteArray(0)
        private var offset = 0
        private var processed = 0L
        private var finished = false

        override fun read(): Int = if (read(single) == -1) -1 else single[0].toInt() and 255

        override fun read(bytes: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (offset == output.size) {
                if (finished) return -1
                context.ensureActive()
                val size = source.read(input)
                if (size < 0) {
                    output = cipher.doFinal()
                    finished = true
                } else {
                    processed += size
                    require(processed <= MAX_ARCHIVE_BYTES) { "备份文件超过大小限制" }
                    output = cipher.update(input, 0, size) ?: continue
                }
                offset = 0
            }
            val count = minOf(len, output.size - offset)
            output.copyInto(bytes, off, offset, offset + count)
            offset += count
            return count
        }
    }

    private fun writeHeader(output: OutputStream, salt: ByteArray, iv: ByteArray) {
        output.write(MAGIC)
        output.write(FORMAT_VERSION)
        output.write(ByteBuffer.allocate(4).putInt(PBKDF2_ITERATIONS).array())
        output.write(salt)
        output.write(iv)
    }

    private fun readHeader(input: InputStream): Header {
        val magic = input.readExact(MAGIC.size)
        require(magic.contentEquals(MAGIC) || magic.contentEquals(LEGACY_MAGIC)) { "不是 Rolithax 加密备份" }
        require(input.read() == FORMAT_VERSION) { "不支持的备份版本" }
        val iterations = ByteBuffer.wrap(input.readExact(4)).int
        require(iterations in 100_000..1_000_000) { "备份参数不安全" }
        val salt = input.readExact(SALT_BYTES)
        val iv = input.readExact(IV_BYTES)
        require(salt.size == SALT_BYTES && iv.size == IV_BYTES) { "备份头部损坏" }
        return Header(salt, iv, iterations)
    }

    private fun InputStream.readExact(size: Int): ByteArray {
        val result = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val read = read(result, offset, size - offset)
            require(read > 0) { "备份头部截断" }
            offset += read
        }
        return result
    }

    private fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int = PBKDF2_ITERATIONS): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        return try {
            SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    private data class Header(val salt: ByteArray, val iv: ByteArray, val iterations: Int)
    private data class Manifest(val version: Int = FORMAT_VERSION, val createdAt: Long = System.currentTimeMillis())

    private companion object {
        const val FORMAT_VERSION = 1
        const val PBKDF2_ITERATIONS = 210_000
        const val TAG_BITS = 128
        const val SALT_BYTES = 16
        const val IV_BYTES = 12
        const val MAX_ENTRIES = 5_000
        const val MAX_FILE_BYTES = 256L * 1024 * 1024
        const val MAX_TOTAL_BYTES = 512L * 1024 * 1024
        const val MAX_ARCHIVE_BYTES = MAX_TOTAL_BYTES + 16L * 1024 * 1024
        const val MAX_MANIFEST_BYTES = 16 * 1024
        const val MAX_SETTINGS_BYTES = 2 * 1024 * 1024
        const val BUFFER_BYTES = 64 * 1024
        // 新旧魔数等长；导入同时接受品牌迁移前生成的 MSLX-BACKUP
        val MAGIC = "RLTX-BACKUP".toByteArray(Charsets.US_ASCII)
        val LEGACY_MAGIC = "MSLX-BACKUP".toByteArray(Charsets.US_ASCII)
    }
}
