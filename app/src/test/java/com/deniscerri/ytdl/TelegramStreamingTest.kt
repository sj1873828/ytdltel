package com.deniscerri.ytdl

import com.deniscerri.ytdl.telegram.TelegramEntry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Streaming de vídeo/audio de Telegram en bloques/rangos de 1 MiB:
// WDF2 cifrado y claro sí; WDF1 antiguo no. Detección por extensión
// amplia para que ningún vídeo caiga en WDF1 entero al subir.
class TelegramStreamingTest {

    private fun entry(
        name: String,
        encrypted: Boolean,
        format: String? = null,
        streaming: Boolean = false,
        mimeType: String? = null
    ) = TelegramEntry(
        key = "k", localId = "1", name = name, date = "", uploadedAt = "",
        deviceId = "d", deviceName = "d", encrypted = encrypted,
        topicId = null, size = 10, mimeType = mimeType,
        originalMessageId = 1, originalFileId = null,
        originalFileUniqueId = null, previewMessageId = null,
        previewFileId = null, remoteName = "x.bin", chatId = 1,
        chatTitle = null, thumbFile = null, viaClient = true,
        format = format, streaming = streaming
    )

    @Test
    fun plainAndWdf2VideoStreamWdf1DoesNot() {
        assertTrue(entry("video.mp4", encrypted = false).isStreamable)
        assertTrue(
            entry("video.mp4", encrypted = true, format = "WDF2").isStreamable
        )
        assertFalse(
            entry("video.mp4", encrypted = true, format = "WDF1").isStreamable
        )
        assertFalse(entry("foto.jpg", encrypted = false).isStreamable)
    }

    @Test
    fun wideVideoAndAudioExtensionsAreDetected() {
        for (name in listOf(
            "a.ts", "a.m2ts", "a.mpg", "a.wmv", "a.flv", "a.ogv", "a.vob"
        )) {
            assertTrue(name, entry(name, encrypted = false).isVideo)
        }
        for (name in listOf("a.oga", "a.mka", "a.wma", "a.aiff", "a.amr")) {
            assertTrue(name, entry(name, encrypted = false).isAudio)
        }
    }
}

// Troceo real al subir (1.9.2.5): tamaños y nombres de parte.
class TelegramChunkingTest {

    @Test
    fun twelveMbAtOneMbSplitsIntoTwelveParts() {
        val sizes = com.deniscerri.ytdl.telegram.TelegramChunking
            .partSizes(12L * 1024 * 1024, 1)
        org.junit.Assert.assertEquals(12, sizes.size)
        org.junit.Assert.assertTrue(sizes.all { it == 1024L * 1024L })
    }

    @Test
    fun lastPartCanBeSmallerAndSmallFileStaysWhole() {
        val mb = 1024L * 1024L
        org.junit.Assert.assertEquals(
            listOf(10 * mb, 10 * mb, 5 * mb),
            com.deniscerri.ytdl.telegram.TelegramChunking
                .partSizes(25 * mb, 10)
        )
        org.junit.Assert.assertEquals(
            listOf(3 * mb),
            com.deniscerri.ytdl.telegram.TelegramChunking.partSizes(3 * mb, 10)
        )
        org.junit.Assert.assertEquals(
            listOf(100 * mb, 20 * mb),
            com.deniscerri.ytdl.telegram.TelegramChunking
                .partSizes(120 * mb, 100)
        )
    }

    @Test
    fun plainPartNamesAreClear() {
        val chunking = com.deniscerri.ytdl.telegram.TelegramChunking
        org.junit.Assert.assertEquals(
            "video.mp4.part001", chunking.partName("video.mp4", 0, 12)
        )
        org.junit.Assert.assertEquals(
            "video.mp4.part012", chunking.partName("video.mp4", 11, 12)
        )
    }

    @Test
    fun multipartEntryIsStreamable() {
        val part = com.deniscerri.ytdl.telegram.TelegramPart(
            messageId = 7, fileId = "f", fileUniqueId = "u",
            remoteName = "video.mp4.part001", size = 1024, remoteSize = 1024,
            format = null
        )
        val entry = TelegramEntry(
            key = "k", localId = "1", name = "video.mp4", date = "",
            uploadedAt = "", deviceId = "d", deviceName = "d",
            encrypted = false, topicId = null, size = 2048,
            mimeType = "video/mp4", originalMessageId = 7,
            originalFileId = null, originalFileUniqueId = null,
            previewMessageId = null, previewFileId = null,
            remoteName = "video.mp4.part001", chatId = 1, chatTitle = null,
            thumbFile = null, viaClient = true, format = "PARTS",
            streaming = true,
            parts = listOf(part, part.copy(messageId = 8)),
            partSizeMb = 1
        )
        org.junit.Assert.assertTrue(entry.isMultipart)
        org.junit.Assert.assertTrue(entry.isStreamable)
    }
}

// wdcat.bin (1.9.2.6): catálogo cifrado en el destino con fichas,
// portadas y trozos; fusión por id y revisión que resuelve versiones.
class WdcatTest {

    private fun ficha(id: String, title: String) =
        com.deniscerri.ytdl.telegram.WdcatEntry(
            id = id, title = title, artist = "Presuntos Implicados",
            type = "video", durationSec = 210, size = 12_000_000,
            uploadedAt = "2026-12-26T20:00:00.000Z", encrypted = true,
            chunkMb = 1, mimeType = "video/mp4", chatId = 42,
            viaClient = true, format = "PARTS", streaming = true,
            originalMessageId = 100, previewMessageId = 99,
            parts = listOf(
                com.deniscerri.ytdl.telegram.TelegramPart(
                    100, "f1", "u1", "a.bin", 1_000_000, 1_000_060, "WDF2"
                ),
                com.deniscerri.ytdl.telegram.TelegramPart(
                    101, "f2", "u2", "b.bin", 1_000_000, 1_000_060, "WDF2"
                )
            ),
            coverSmall = "cGVxdWVcdA==", coverNormal = "bm9ybWFs"
        )

    @Test
    fun upsertReplacesByIdAndRevisionGrows() {
        val catalog = com.deniscerri.ytdl.telegram.WdcatCatalog()
            .upsert(ficha("a", "Uno"), "2026-12-26T20:00:00.000Z")
            .upsert(ficha("b", "Dos"), "2026-12-26T20:01:00.000Z")
            .upsert(ficha("a", "Uno nuevo"), "2026-12-26T20:02:00.000Z")
        org.junit.Assert.assertEquals(3L, catalog.revision)
        org.junit.Assert.assertEquals(2, catalog.entries.size)
        org.junit.Assert.assertEquals(
            "Uno nuevo", catalog.entries.first { it.id == "a" }.title
        )
        val removed = catalog.remove("a", "2026-12-26T20:03:00.000Z")
        org.junit.Assert.assertEquals(4L, removed.revision)
        org.junit.Assert.assertEquals(1, removed.entries.size)
        org.junit.Assert.assertEquals(
            removed, removed.remove("no-existe", "2026-12-26T20:04:00.000Z")
        )
    }

    @Test
    fun newestRevisionWins() {
        val old = com.deniscerri.ytdl.telegram.WdcatCatalog(
            revision = 2, updatedAt = "2026-12-26T21:00:00.000Z"
        )
        val new = com.deniscerri.ytdl.telegram.WdcatCatalog(
            revision = 5, updatedAt = "2026-12-26T20:00:00.000Z"
        )
        org.junit.Assert.assertEquals(
            new,
            com.deniscerri.ytdl.telegram.WdcatCatalog.newest(listOf(old, new))
        )
    }

    @Test
    fun fichaBecomesGalleryEntryWithPartsAndCovers() {
        val entry = com.deniscerri.ytdl.telegram.Wdcat
            .toTelegramEntry(ficha("a", "Videoclip"))
        org.junit.Assert.assertEquals("Videoclip", entry.name)
        org.junit.Assert.assertTrue(entry.isVideo)
        org.junit.Assert.assertTrue(entry.isMultipart)
        org.junit.Assert.assertTrue(entry.isStreamable)
        org.junit.Assert.assertEquals(2, entry.parts.size)
        org.junit.Assert.assertEquals("Presuntos Implicados", entry.artist)
    }

    @Test
    fun fichaKeepsFavoritePositionPlaylistsAndGroup() {
        val entry = com.deniscerri.ytdl.telegram.Wdcat.toTelegramEntry(
            ficha("a", "Canción").copy(
                favorite = true, positionSec = 42,
                playlists = listOf("lista-1"),
                groupId = "grupo:42:90", groupTitle = "Disco"
            )
        )
        org.junit.Assert.assertTrue(entry.favorite)
        org.junit.Assert.assertEquals(42L, entry.positionSec)
        org.junit.Assert.assertEquals(listOf("lista-1"), entry.playlists)
        org.junit.Assert.assertEquals("Disco", entry.groupTitle)
        val back = com.deniscerri.ytdl.telegram.Wdcat
            .entryFrom(entry, null, null)
        org.junit.Assert.assertTrue(back.favorite)
        org.junit.Assert.assertEquals(42L, back.positionSec)
        org.junit.Assert.assertEquals("grupo:42:90", back.groupId)
    }

    @Test
    fun containerHeaderIsRecognised() {
        val header = byteArrayOf(
            'W'.code.toByte(), 'D'.code.toByte(), 'C'.code.toByte(),
            'A'.code.toByte(), 'T'.code.toByte(), 1, 0, 0
        )
        org.junit.Assert.assertTrue(
            com.deniscerri.ytdl.telegram.Wdcat.isWdcat(header)
        )
        org.junit.Assert.assertFalse(
            com.deniscerri.ytdl.telegram.Wdcat.isWdcat("WDF1xxxx".toByteArray())
        )
        org.junit.Assert.assertEquals(
            "wdcat.bin", com.deniscerri.ytdl.telegram.Wdcat.FILE_NAME
        )
    }
}
