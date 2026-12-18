package com.wludy.rolithax.launcher.ui.settings

import com.wludy.rolithax.launcher.data.model.ServerSettings
import com.wludy.rolithax.launcher.shared.DaemonException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerPropertiesLoaderTest {

    private class FakeRepository : ServerPropertiesRepository {
        var settingsResult: Result<ServerSettings> = Result.success(ServerSettings())
        var readResult: Result<String> = Result.success("")
        var saveResult: Result<String> = Result.success("保存成功")
        var lastReadPath: String? = null
        var saved: Pair<String, String>? = null

        override suspend fun getSettings(instanceId: Long): Result<ServerSettings> = settingsResult

        override suspend fun fileContent(instanceId: Long, path: String): Result<String> {
            lastReadPath = path
            return readResult
        }

        override suspend fun saveFileContent(instanceId: Long, path: String, content: String): Result<String> {
            saved = path to content
            return saveResult
        }
    }

    private fun notFoundError(): Throwable = IllegalStateException(
        "文件不存在",
        DaemonException(
            message = "文件不存在",
            httpStatus = 404,
            businessCode = 404,
            serverMessage = "文件不存在",
        ),
    )

    @Test
    fun readFailureKeepsPreviousValuesDisablesSaveAndNeverWrites() = runBlocking {
        val fake = FakeRepository()
        fake.settingsResult = Result.success(ServerSettings(serverPropertiesPath = "config/server.properties"))
        fake.readResult = Result.success("server-port=25565\nmotd=Welcome\ncustom-key=keep\n")
        val loader = ServerPropertiesLoader(42) { fake }

        loader.load()
        val loaded = loader.state.value
        assertFalse(loaded.loading)
        assertNull(loaded.error)
        assertFalse(loaded.missing)
        assertEquals("config/server.properties", fake.lastReadPath)
        assertEquals("25565", loaded.values["server-port"])
        assertEquals("Welcome", loaded.values["motd"])
        assertEquals("keep", loaded.values["custom-key"])
        assertTrue(loaded.canSave)

        // 读取失败不是 404：保留旧值、显示错误、禁用保存
        fake.readResult = Result.failure(IllegalStateException("Daemon 连接超时"))
        loader.load()
        val failed = loader.state.value
        assertFalse(failed.loading)
        assertFalse("非 404 读取失败不能标记为文件缺失", failed.missing)
        assertNotNull(failed.error)
        assertTrue(failed.error!!.contains("读取 server.properties 失败"))
        assertTrue(failed.error!!.contains("Daemon 连接超时"))
        assertEquals("读取失败必须保留上一次成功读取的值", loaded.values, failed.values)
        assertFalse("读取失败期间必须禁用保存", failed.canSave)

        // 直接调用 save 也不能写盘，避免界面尚未重组时把旧/空数据覆盖原配置
        loader.save()
        assertNull("读取失败期间 save 必须是 no-op", fake.saved)
        assertEquals(loaded.values, loader.state.value.values)
    }

    @Test
    fun retryAfterFailureRecoversFreshContentAndReEnablesSave() = runBlocking {
        val fake = FakeRepository()
        fake.settingsResult = Result.success(ServerSettings(serverPropertiesPath = "config/server.properties"))
        fake.readResult = Result.success("server-port=25565\n")
        val loader = ServerPropertiesLoader(42) { fake }
        loader.load()
        val before = loader.state.value.values

        fake.readResult = Result.failure(IllegalStateException("连接被重置"))
        loader.load()
        assertNotNull(loader.state.value.error)
        assertEquals(before, loader.state.value.values)

        fake.readResult = Result.success("server-port=25570\nmotd=Recovered\n")
        loader.load()
        val recovered = loader.state.value
        assertNull(recovered.error)
        assertFalse(recovered.missing)
        assertFalse(recovered.loading)
        assertEquals("25570", recovered.values["server-port"])
        assertEquals("Recovered", recovered.values["motd"])
        assertTrue(recovered.canSave)

        loader.setValue("motd", "Edited")
        loader.save()
        val saved = fake.saved
        assertNotNull(saved)
        assertEquals("config/server.properties", saved!!.first)
        assertTrue(saved.second.contains("motd=Edited"))
        assertTrue(saved.second.contains("server-port=25570"))
        assertFalse(loader.state.value.missing)
        assertTrue("保存成功后应更新基线时间戳", loader.state.value.savedAt > 0)
    }

    @Test
    fun onlyConfirmed404MarksMissingAndAllowsCreatingFile() = runBlocking {
        val fake = FakeRepository()
        fake.settingsResult = Result.success(ServerSettings(serverPropertiesPath = "custom/server.properties"))
        fake.readResult = Result.failure(notFoundError())
        val loader = ServerPropertiesLoader(42) { fake }

        loader.load()
        val missing = loader.state.value
        assertFalse(missing.loading)
        assertTrue("确认 404 才允许按缺失处理", missing.missing)
        assertNull(missing.error)
        assertTrue(missing.values.isEmpty())
        assertTrue("确认缺失时允许保存以创建文件", missing.canSave)

        loader.setValue("server-port", "25566")
        loader.setValue("motd", "Brand New")
        loader.save()

        val saved = fake.saved
        assertNotNull(saved)
        assertEquals("custom/server.properties", saved!!.first)
        assertEquals("#Minecraft server properties\nmotd=Brand New\nserver-port=25566\n", saved.second)
        val after = loader.state.value
        assertFalse(after.missing)
        assertNull(after.error)
        assertTrue(after.savedAt > 0)
    }

    @Test
    fun non404ErrorsNeverBecomeMissingAndNeverAllowSave() = runBlocking {
        val errors = listOf(
            IllegalStateException("无权限", DaemonException("无权限", httpStatus = 403, businessCode = 403, serverMessage = "无权限")),
            IllegalStateException("读取文件失败: 磁盘错误", DaemonException("读取文件失败: 磁盘错误", httpStatus = 500, businessCode = 500)),
            IllegalStateException("返回数据为空"),
            IllegalStateException("读取失败", DaemonException("文件不存在", httpStatus = null, businessCode = null)),
        )
        errors.forEach { error ->
            val fake = FakeRepository()
            fake.readResult = Result.failure(error)
            val loader = ServerPropertiesLoader(42) { fake }
            loader.load()
            val state = loader.state.value
            assertFalse("HTTP/business 非 404 不能标记 missing: ${error.message}", state.missing)
            assertNotNull("必须展示读取错误: ${error.message}", state.error)
            assertTrue("错误消息应包含原因: ${state.error}", state.error!!.contains(error.message ?: ""))
            assertFalse("读取错误必须禁用保存: ${error.message}", state.canSave)

            loader.setValue("server-port", "1")
            loader.save()
            assertNull("读取错误期间不能写盘: ${error.message}", fake.saved)
        }
    }

    @Test
    fun saveFailureKeepsLoadedValuesAndReportsMessage() = runBlocking {
        val fake = FakeRepository()
        fake.readResult = Result.success("server-port=25565\n")
        fake.saveResult = Result.failure(IllegalStateException("磁盘只读"))
        val loader = ServerPropertiesLoader(42) { fake }
        loader.load()
        loader.setValue("server-port", "12345")
        loader.save()
        val state = loader.state.value
        assertFalse(state.saving)
        assertNull(state.error)
        assertEquals("12345", state.values["server-port"])
        assertEquals(0L, state.savedAt)
    }
}
