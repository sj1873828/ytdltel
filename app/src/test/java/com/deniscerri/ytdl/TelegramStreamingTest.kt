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
