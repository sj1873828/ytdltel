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
