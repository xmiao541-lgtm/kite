package com.kite.proxy.data.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupManagerTest {
    @Test
    fun encryptDecryptRoundTrip() {
        val plain = "{\"version\":1,\"profiles\":[{\"name\":\"测试订阅\",\"content\":\"proxies: []\"}]}"
            .toByteArray(Charsets.UTF_8)
        val blob = BackupManager.encrypt(plain, "correct horse battery staple")
        assertNotEquals(plain.toList(), blob.toList())
        assertTrue(String(blob, 0, 8, Charsets.US_ASCII) == "KITEBAK1")
        val restored = BackupManager.decrypt(blob, "correct horse battery staple")
        assertEquals(plain.toList(), restored.toList())
    }

    @Test(expected = IllegalArgumentException::class)
    fun wrongPasswordFails() {
        val blob = BackupManager.encrypt("secret".toByteArray(Charsets.UTF_8), "right-pass")
        BackupManager.decrypt(blob, "wrong-pass")
    }

    @Test
    fun parsePayloadValidatesVersion() {
        val json = """{"version":1,"createdAt":123,"settings":"{}","profiles":[{"name":"A","url":"https://x","content":"proxies: []","nodeCount":1}]}"""
        val payload = BackupManager.parsePayload(json)
        assertEquals(1, payload.version)
        assertEquals(1, payload.profiles.size)
        assertEquals("A", payload.profiles[0].name)
    }

    @Test(expected = IllegalArgumentException::class)
    fun parsePayloadRejectsUnknownVersion() {
        BackupManager.parsePayload("""{"version":99,"profiles":[]}""")
    }
}
