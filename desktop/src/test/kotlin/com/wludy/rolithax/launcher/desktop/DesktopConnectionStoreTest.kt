package com.wludy.rolithax.launcher.desktop

import java.nio.file.Files
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DesktopConnectionStoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun metadataDoesNotContainCredentialAndCanBeRestored() {
        val file = temp.root.toPath().resolve("daemons.json")
        val secrets = FakeSecrets()
        val store = DesktopConnectionStore(file, secrets)
        val saved = store.add("测试", "https://example.invalid", false, "", "test-secret-value")
        assertFalse(java.nio.file.Files.readString(file).contains("test-secret-value"))
        assertEquals("test-secret-value", store.password(saved.id))
        assertEquals(saved, store.list().single())
        store.remove(saved.id)
        assertTrue(store.list().isEmpty())
        assertTrue(secrets.values.isEmpty())
    }

    @Test
    fun keyringFailureDoesNotPersistConfiguration() {
        val file = temp.root.toPath().resolve("daemons.json")
        val secrets = FakeSecrets().apply { failPut = true }
        val store = DesktopConnectionStore(file, secrets)
        assertFailsWith<IllegalStateException> { store.add("测试", "https://example.invalid", false, "", "test-secret-value") }
        assertFalse(java.nio.file.Files.exists(file))
        assertTrue(secrets.values.isEmpty())
    }

    @Test
    fun metadataWriteFailureCleansCredential() {
        val file = temp.root.toPath().resolve("daemons.json")
        val secrets = FakeSecrets().apply { onPut = { Files.createDirectory(file) } }
        val store = DesktopConnectionStore(file, secrets)
        assertFailsWith<Exception> { store.add("测试", "https://example.invalid", false, "", "test-secret-value") }
        assertTrue(secrets.values.isEmpty())
    }

    @Test
    fun failedRollbackProvidesOnlyCleanupIdentifier() {
        val file = temp.root.toPath().resolve("daemons.json")
        val secrets = FakeSecrets().apply {
            failDelete = true
            onPut = { Files.createDirectory(file) }
        }
        val store = DesktopConnectionStore(file, secrets)
        val error = assertFailsWith<OrphanedCredentialException> {
            store.add("测试", "https://example.invalid", false, "", "test-secret-value")
        }
        assertFalse(error.message.orEmpty().contains("test-secret-value"))
        assertEquals("test-secret-value", secrets.values[error.credentialId])
        secrets.failDelete = false
        store.cleanupOrphan(error.credentialId)
        assertTrue(secrets.values.isEmpty())
    }

    @Test
    fun keyringDeleteFailureKeepsMetadata() {
        val file = temp.root.toPath().resolve("daemons.json")
        val secrets = FakeSecrets()
        val store = DesktopConnectionStore(file, secrets)
        val saved = store.add("测试", "https://example.invalid", false, "", "test-secret-value")
        secrets.failDelete = true
        assertFailsWith<IllegalStateException> { store.remove(saved.id) }
        assertEquals(saved, store.list().single())
        assertEquals("test-secret-value", store.password(saved.id))
    }

    @Test
    fun removingEntryWhoseCredentialIsMissingStillDeletesMetadata() {
        val file = temp.root.toPath().resolve("daemons.json")
        val secrets = FakeSecrets()
        val store = DesktopConnectionStore(file, secrets)
        val saved = store.add("测试", "https://example.invalid", false, "", "test-secret-value")
        secrets.values.clear()
        store.remove(saved.id)
        assertTrue(store.list().isEmpty())
        assertFalse(java.nio.file.Files.readString(file).contains(saved.id))
    }
    @Test
    fun oversizedMetadataIsRejectedBeforeChangingTheKeyring() {
        val file = temp.root.toPath().resolve("daemons.json")
        val secrets = FakeSecrets()
        val store = DesktopConnectionStore(file, secrets)
        val first = store.add("A", "https://example.invalid", false, "", "first")
        secrets.onPut = { error("不应写入密钥库") }
        assertFailsWith<IllegalArgumentException> {
            store.add("测".repeat(350_000), "https://example.invalid", false, "", "second")
        }
        assertEquals(listOf(first), store.list())
        assertEquals(mapOf(first.id to "first"), secrets.values)
    }

    @Test
    fun duplicatedIdsCannotRemoveAStoredCredential() {
        val file = temp.root.toPath().resolve("daemons.json")
        val secrets = FakeSecrets()
        val store = DesktopConnectionStore(file, secrets)
        val first = store.add("A", "https://example.invalid", false, "", "first")
        val record = Files.readString(file).removeSurrounding("[", "]")
        val duplicate = "[$record,$record]"
        Files.writeString(file, duplicate)
        assertFailsWith<IllegalArgumentException> { store.remove(first.id) }
        assertEquals(duplicate, Files.readString(file))
        assertEquals("first", secrets.values[first.id])
    }

    @Test
    fun removingAnUnknownConnectionDoesNotTouchAnotherCredential() {
        val file = temp.root.toPath().resolve("daemons.json")
        val secrets = FakeSecrets()
        val id = java.util.UUID.randomUUID().toString()
        secrets.put(id, "unrelated")
        DesktopConnectionStore(file, secrets).remove(id)
        assertEquals("unrelated", secrets.get(id))
        assertFalse(Files.exists(file))
    }
}

private class FakeSecrets : DesktopSecrets {
    val values = mutableMapOf<String, String>()
    var failPut = false
    var failDelete = false
    var onPut: () -> Unit = {}
    override fun put(id: String, key: String) {
        if (failPut) error("unavailable")
        values[id] = key
        onPut()
    }
    override fun get(id: String): String = values.getValue(id)
    override fun delete(id: String) { if (failDelete) error("unavailable"); values.remove(id) }
}
