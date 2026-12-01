package io.github.miuzarte.scrcpyforandroid.services

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileManagerPreloadTest {

    private fun snapshot(address: String, createdAt: Long) = FirstDirectorySnapshot(
        address = address,
        path = "/storage/emulated/0",
        entries = emptyList(),
        createdAt = createdAt,
    )

    @Test
    fun `snapshot is usable for the same device within the ttl`() {
        assertTrue(snapshot("192.168.1.5:5555", 1_000L).isUsableFor("192.168.1.5:5555", 1_000L))
        assertTrue(snapshot("192.168.1.5:5555", 1_000L).isUsableFor("192.168.1.5:5555", 120_999L))
    }

    @Test
    fun `snapshot expires after the ttl`() {
        assertFalse(snapshot("192.168.1.5:5555", 1_000L).isUsableFor("192.168.1.5:5555", 121_001L))
    }

    @Test
    fun `snapshot belongs to the device it was captured from`() {
        assertFalse(snapshot("192.168.1.5:5555", 1_000L).isUsableFor("192.168.1.6:5555", 1_000L))
    }

    @Test
    fun `consume returns nothing when no snapshot was warmed`() {
        assertNull(FileManagerPreload.consume("192.168.1.5:5555", 1_000L))
    }
}
