package com.deniscerri.ytdl.telegram

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Environment
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class TgUploadFile(
    val file: File,
    val name: String,
    val mimeType: String?,
    val dateAdded: Long
) {
    val sizeBytes: Long get() = file.length()
    val id: String get() = file.absolutePath.hashCode().toUInt().toString(16)
}

data class TelegramUploadResult(
    var uploaded: Int = 0,
    var skipped: Int = 0,
    var failed: Int = 0,
    val errors: MutableList<String> = mutableListOf(),
    // Avisos que no pierden la subida (p. ej. wdcat no actualizado).
    val warnings: MutableList<String> = mutableListOf()
)

// Subida a Telegram como en wdFotos: cuenta cliente (TDLib, hasta
// 2 GB) si la sesión está lista y, si no, Bot API (50 MB por trozo).
// Troceo real (1.9.2.5): si el archivo supera el tamaño de troceo
// de ajustes (MB, por defecto 1) se parte y cada trozo se sube como
// mensaje separado (cifrado con nombre opaco .bin y sin texto, en
// claro como nombre.part001, .part002…); si no lo supera, un solo
// archivo como hasta ahora. La preview pequeña va primero; cifrado
// por defecto (WDF2 en vídeo/audio, WDF1 en el resto) y registro en
// el índice local con la lista de trozos en orden. Tras cada subida
// se actualiza wdcat.bin, el catálogo cifrado en el propio destino
// (excepción expresa de Ángel: solo ese archivo cifrado, con ficha,
// título y portadas pequeña y normal de cada archivo). Un fallo de
// preview nunca
// aborta la subida; un fallo de trozo cancela y limpia lo subido.
object TelegramService {

    private const val MAX_BOT_BYTES = 50L * 1024 * 1024
    private val opaquePattern = Regex("^[0-9a-f]{24}\\.bin$")
    private val videoExts = setOf(
        "mp4", "mov", "mkv", "webm", "avi", "m4v", "3gp", "3g2", "ts",
        "m2ts", "mts", "mpg", "mpeg", "wmv", "flv", "ogv", "f4v", "vob",
        "asf", "rm", "rmvb", "divx"
    )
    private val audioExts = setOf(
        "mp3", "m4a", "opus", "ogg", "oga", "wav", "flac", "aac", "mka",
        "wma", "aif", "aiff", "amr", "awb"
    )

    @Volatile
    private var lastWdcatWarning: String = ""

    private fun isVideoOrAudio(item: TgUploadFile): Boolean {
        val mime = item.mimeType ?: ""
        if (mime.startsWith("video/") || mime.startsWith("audio/")) return true
        val ext = item.name.substringAfterLast('.', "").lowercase()
        return ext in videoExts || ext in audioExts
    }

    private fun iso(epochSeconds: Long): String {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date(epochSeconds * 1000))
    }

    private fun useClient(context: Context): Boolean {
        if (!TelegramSettings.clientConfigured(context)) return false
        return TdTelegram.ensureAuthorized(context)
    }

    fun uploadItems(
        context: Context,
        items: List<TgUploadFile>,
        onlyNew: Boolean,
        onProgress: (Int, Int, Int) -> Unit
    ): TelegramUploadResult {
        if (!TelegramSettings.configured(context)) {
            throw Exception("Telegram no está configurado: Ajustes → Telegram.")
        }
        val encrypt = TelegramSettings.encryptByDefault(context)
        val password = TelegramSettings.encryptionPassword(context)
        if (encrypt && password.isEmpty()) {
            throw Exception(
                "Cifrado activado sin contraseña: pon la contraseña de cifrado " +
                    "en Ajustes → Telegram. No se sube nada en claro."
            )
        }
        TelegramIndex.load(context)
        val client = useClient(context)
        if (!client && !TelegramSettings.botConfigured(context)) {
            throw Exception(
                "Sesión de Telegram no iniciada: inicia sesión en Ajustes → Telegram."
            )
        }
        val result = TelegramUploadResult()
        lastWdcatWarning = ""
        var done = 0
        for (item in items) {
            try {
                if (uploadOne(context, item, encrypt, password, onlyNew, client)) {
                    result.uploaded++
                } else {
                    result.skipped++
                }
            } catch (e: Exception) {
                result.failed++
                result.errors.add("${item.name}: ${e.message}")
                TelegramIndex.recordError("${item.name}: ${e.message}")
            }
            if (lastWdcatWarning.isNotEmpty()) {
                result.warnings.add(lastWdcatWarning)
                lastWdcatWarning = ""
            }
            done++
            onProgress(done, items.size, result.failed)
        }
        return result
    }

    private fun uploadOne(
        context: Context,
        item: TgUploadFile,
        encrypt: Boolean,
        password: String,
        skipIfKnown: Boolean,
        client: Boolean
    ): Boolean {
        // Archivo verificado fresco por su identificador: se copia desde
        // el URI de MediaStore y se compara el tamaño con el declarado;
        // si no coincide se falla en visible, nunca se sube otro.
        val date = iso(item.dateAdded)
        val fingerprint = "${item.name}|$date|${item.sizeBytes}"
        if (skipIfKnown && TelegramIndex.containsFingerprint(fingerprint)) return false
        if (!item.file.isFile) throw Exception("archivo local no disponible")
        // Troceo real (1.9.2.5): si el archivo supera el tamaño de
        // troceo de ajustes (MB, por defecto 1) se parte y cada trozo
        // se sube como mensaje/archivo separado en el destino. Con
        // 1 MB y un archivo de 12 MB se ven 12 trozos en el canal,
        // no el archivo completo. Si no lo supera, un solo archivo
        // como hasta ahora.
        val chunkMb = TelegramSettings.chunkSizeMb(context)
        val partSizes = TelegramChunking.partSizes(item.sizeBytes, chunkMb)
        val multipart = partSizes.size > 1
        val maxBytes = if (client) TdTelegram.MAX_FILE_BYTES else MAX_BOT_BYTES
        if (partSizes.max() + 1024 * 1024 > maxBytes) {
            throw Exception(
                "trozo de $chunkMb MB mayor que el límite de " +
                    "${if (client) "2 GB" else "50 MB (bot)"}: " +
                    "reduce el tamaño de troceo en Ajustes → Telegram"
            )
        }
        val cacheDir = File(context.cacheDir, "telegram_upload").apply { mkdirs() }
        val previewRemoteName = TelegramSettings.opaqueName()
        val previewFile = File(cacheDir, previewRemoteName)
        var previewSent: TelegramSent? = null
        var previewJpeg: ByteArray? = null
        val sentParts = mutableListOf<TelegramPart>()
        var sentChatId: Long? = null
        try {
            // 1) Preview pequeña desde el archivo verificado.
            previewJpeg = makePreview(context, item)
            if (previewJpeg != null) {
                val payload = if (encrypt) {
                    WdfCrypto.encryptBytes(previewJpeg, password)
                } else {
                    previewJpeg
                }
                try {
                    previewSent = sendPayload(
                        context, client, payload, previewFile, previewRemoteName
                    )
                    if (client) sentChatId = previewSent.chatId
                } catch (e: Exception) {
                    TelegramIndex.recordError(
                        "Preview de «${item.name}» no subida: ${e.message}"
                    )
                    previewSent = null
                }
            }
            // 2) Trozo a trozo. Cifrado: cada trozo con nombre opaco
            // .bin y sin texto (vídeo/audio en WDF2 para streaming,
            // resto en WDF1). En claro y partido: nombre.mp4.part001,
            // .part002… para que en el canal se vea el troceo. En
            // claro sin partir: como hasta ahora.
            val media = isVideoOrAudio(item)
            var offset = 0L
            for ((index, partSize) in partSizes.withIndex()) {
                val remoteName = when {
                    encrypt -> TelegramSettings.opaqueName()
                    multipart -> TelegramChunking.partName(
                        item.name, index, partSizes.size
                    )
                    else -> TelegramSettings.opaqueName()
                }
                val partFile = File(cacheDir, remoteName)
                try {
                    var copied = 0L
                    item.file.inputStream().use { raw ->
                        skipFully(raw, offset)
                        val bounded = BoundedInputStream(raw, partSize)
                        val counting = CountingInputStream(bounded) { copied += it }
                        partFile.outputStream().use { out ->
                            when {
                                encrypt && media -> WdfCrypto.encryptStreamV2(
                                    counting, out, password, partSize
                                )
                                encrypt -> WdfCrypto.encryptStream(
                                    counting, out, password
                                )
                                else -> counting.copyTo(out, 256 * 1024)
                            }
                        }
                    }
                    if (copied != partSize) {
                        throw Exception(
                            "el trozo leído ($copied bytes) no coincide con " +
                                "el esperado ($partSize bytes); no se sube"
                        )
                    }
                    if (partFile.length() > maxBytes) {
                        throw Exception(
                            "trozo mayor de ${if (client) "2 GB" else "50 MB (bot)"}"
                        )
                    }
                    val sent = if (client) {
                        TdTelegram.sendDocument(
                            context, partFile,
                            TelegramSettings.targetChatId(context),
                            TelegramSettings.topicId(context)
                        )
                    } else {
                        botSendDocument(context, partFile, remoteName)
                    }
                    if (client) sentChatId = sent.chatId
                    sentParts.add(
                        TelegramPart(
                            messageId = sent.messageId,
                            fileId = sent.fileId,
                            fileUniqueId = sent.fileUniqueId,
                            remoteName = remoteName,
                            size = partSize,
                            remoteSize = partFile.length(),
                            format = when {
                                encrypt && media -> "WDF2"
                                encrypt -> "WDF1"
                                else -> null
                            }
                        )
                    )
                } catch (e: Exception) {
                    // Sin ficha fantasma: se borran los trozos y la
                    // preview ya subidos y se informa del trozo que
                    // falló; la entrada no entra en el índice.
                    cleanupSent(context, client, sentChatId, sentParts, previewSent)
                    throw Exception(
                        "trozo ${index + 1} de ${partSizes.size}: ${e.message}; " +
                            "subida cancelada y trozos ya subidos borrados"
                    )
                } finally {
                    partFile.delete()
                }
                offset += partSize
            }
            // 3) Registro en el índice aunque la preview fallara, con
            // la lista de trozos en orden si se subió partido.
            val first = sentParts.first()
            val chatId = if (client) sentChatId else null
            val thumbFile = if (previewJpeg != null && chatId != null) {
                try {
                    TelegramIndex.savePreview(context, chatId, first.messageId, previewJpeg)
                } catch (e: Exception) {
                    null
                }
            } else {
                null
            }
            val metadata = mediaMetadata(item)
            val entry = TelegramEntry(
                    key = "${TelegramSettings.deviceId(context)}:${item.id}",
                    localId = item.id,
                    name = item.name,
                    date = date,
                    uploadedAt = iso(System.currentTimeMillis() / 1000),
                    deviceId = TelegramSettings.deviceId(context),
                    deviceName = TelegramSettings.deviceName(),
                    encrypted = encrypt,
                    topicId = TelegramSettings.topicId(context),
                    size = item.sizeBytes,
                    mimeType = item.mimeType,
                    originalMessageId = first.messageId,
                    originalFileId = first.fileId,
                    originalFileUniqueId = first.fileUniqueId,
                    previewMessageId = previewSent?.messageId,
                    previewFileId = previewSent?.fileId,
                    remoteName = first.remoteName,
                    chatId = chatId,
                    chatTitle = TelegramSettings.targetChatTitle(context)
                        .takeIf { it.isNotEmpty() },
                    thumbFile = thumbFile,
                    viaClient = client,
                    format = when {
                        multipart -> "PARTS"
                        encrypt && media -> "WDF2"
                        encrypt -> "WDF1"
                        else -> null
                    },
                    streaming = media,
                    parts = if (multipart) sentParts.toList() else emptyList(),
                    partSizeMb = if (multipart) chunkMb else null,
                    artist = metadata.artist,
                    durationSec = metadata.durationSec
                )
            TelegramIndex.upsert(context, entry)
            // wdcat.bin: ficha con título y portadas pequeña y normal
            // en el catálogo cifrado del destino. Si falla, la subida
            // no se pierde: aviso visible y reintento al conectar o
            // en la siguiente subida.
            try {
                val covers = extractCovers(context, item)
                // Portada normal también en local, para el modo
                // Tarjeta a todo el ancho sin descargar wdcat.
                covers.second?.let { normal ->
                    try {
                        TelegramIndex.saveCoverNormal(
                            context, entry,
                            Base64.decode(normal, Base64.DEFAULT)
                        )
                    } catch (e: Exception) {
                    }
                }
                syncWdcat(context, client) { catalog ->
                    catalog.upsert(
                        Wdcat.entryFrom(
                            entry.copy(
                                chatId = entry.chatId
                                    ?: TelegramSettings.botChatId(context)
                                        .toLongOrNull()
                            ),
                            covers.first, covers.second
                        ),
                        iso(System.currentTimeMillis() / 1000)
                    )
                }
            } catch (e: Exception) {
                lastWdcatWarning =
                    "Subido, pero wdcat.bin no se actualizó: ${e.message}"
                TelegramIndex.recordError(lastWdcatWarning)
            }
            return true
        } finally {
            previewFile.delete()
        }
    }

    private fun skipFully(input: java.io.InputStream, bytes: Long) {
        var remaining = bytes
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped <= 0) {
                if (input.read() < 0) throw Exception("archivo truncado al trocear")
                remaining--
            } else {
                remaining -= skipped
            }
        }
    }

    // Lee como máximo [limit] bytes: el trozo exacto del archivo.
    private class BoundedInputStream(
        private val inner: java.io.InputStream,
        private var remaining: Long
    ) : java.io.InputStream() {
        override fun read(): Int {
            if (remaining <= 0) return -1
            val value = inner.read()
            if (value >= 0) remaining--
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (remaining <= 0) return -1
            val wanted = minOf(length.toLong(), remaining).toInt()
            val n = inner.read(buffer, offset, wanted)
            if (n > 0) remaining -= n
            return n
        }
    }

    // Limpieza tras un fallo a mitad de subida partida: borra de
    // Telegram los trozos y la preview ya enviados, sin dejar una
    // entrada reproducible a medias en el índice.
    private fun cleanupSent(
        context: Context,
        client: Boolean,
        chatId: Long?,
        parts: List<TelegramPart>,
        previewSent: TelegramSent?
    ) {
        val ids = (parts.map { it.messageId } +
            listOfNotNull(previewSent?.messageId)).filter { it != 0L }
        if (ids.isEmpty()) return
        val effectiveChat = chatId ?: TelegramSettings.botChatId(context)
            .toLongOrNull() ?: 0L
        if (effectiveChat == 0L) return
        try {
            deleteMessageIds(context, effectiveChat, ids, fromBot = !client)
        } catch (e: Exception) {
            TelegramIndex.recordError(
                "No se pudieron borrar los trozos ya subidos: ${e.message}"
            )
        }
    }

    private class CountingInputStream(
        private val inner: java.io.InputStream,
        private val onRead: (Int) -> Unit
    ) : java.io.InputStream() {
        override fun read(): Int {
            val value = inner.read()
            if (value >= 0) onRead(1)
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val n = inner.read(buffer, offset, length)
            if (n > 0) onRead(n)
            return n
        }
    }

    private fun sendPayload(
        context: Context,
        client: Boolean,
        payload: ByteArray,
        tmpFile: File,
        remoteName: String
    ): TelegramSent {
        tmpFile.writeBytes(payload)
        return if (client) {
            TdTelegram.sendDocument(
                context, tmpFile,
                TelegramSettings.targetChatId(context),
                TelegramSettings.topicId(context)
            )
        } else {
            botSendDocument(context, tmpFile, remoteName)
        }
    }


    private data class MediaMeta(val artist: String?, val durationSec: Long?)

    // Artista y duración de los metadatos del archivo, si constan.
    private fun mediaMetadata(item: TgUploadFile): MediaMeta {
        if (!isVideoOrAudio(item)) return MediaMeta(null, null)
        return try {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(item.file.absolutePath)
                val artist = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_ARTIST
                )?.takeIf { it.isNotBlank() }
                val durationMs = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION
                )?.toLongOrNull()
                MediaMeta(artist, durationMs?.let { it / 1000 })
            } finally {
                try { retriever.release() } catch (e: Exception) { }
            }
        } catch (e: Exception) {
            MediaMeta(null, null)
        }
    }

    // Imagen representativa del archivo: fotograma o portada
    // embebida del vídeo, carátula embebida del audio, o la propia
    // imagen. Null si no se puede sacar (la ficha va sin portada).
    private fun extractBitmap(context: Context, item: TgUploadFile): Bitmap? {
        val mime = item.mimeType ?: ""
        val ext = item.name.substringAfterLast('.', "").lowercase()
        return try {
            when {
                mime.startsWith("image/") || ext in setOf(
                    "jpg", "jpeg", "png", "webp", "gif", "heic", "heif"
                ) -> {
                    val bounds = BitmapFactory.Options()
                        .apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(item.file.absolutePath, bounds)
                    var sample = 1
                    while (bounds.outWidth / (sample * 2) >= 720 &&
                        bounds.outHeight / (sample * 2) >= 720) sample *= 2
                    BitmapFactory.decodeFile(
                        item.file.absolutePath,
                        BitmapFactory.Options().apply { inSampleSize = sample }
                    )
                }
                isVideoOrAudio(item) -> {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(item.file.absolutePath)
                        val embedded = retriever.embeddedPicture
                        val fromEmbedded = embedded?.let {
                            BitmapFactory.decodeByteArray(it, 0, it.size)
                        }
                        // Sin portada oficial/embebida: captura
                        // en el segundo configurado (30 por
                        // defecto); si el vídeo dura menos, en un
                        // punto válido cercano al final/mitad.
                        fromEmbedded ?: if (mime.startsWith("video/") ||
                            ext in videoExts
                        ) {
                            val durationMs = retriever.extractMetadata(
                                MediaMetadataRetriever
                                    .METADATA_KEY_DURATION
                            )?.toLongOrNull() ?: 0L
                            val wantedMs =
                                TelegramSettings.previewSecond(context) *
                                    1000L
                            val atMs = when {
                                durationMs <= 0L -> wantedMs
                                wantedMs < durationMs -> wantedMs
                                durationMs > 2000L -> durationMs - 1000L
                                else -> durationMs / 2
                            }
                            retriever.getFrameAtTime(
                                atMs * 1000L,
                                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                            ) ?: retriever.getFrameAtTime(
                                (durationMs / 2) * 1000L,
                                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                            ) ?: retriever.getFrameAtTime(0)
                        } else {
                            null
                        }
                    } finally {
                        try { retriever.release() } catch (e: Exception) { }
                    }
                }
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun webpBase64(bitmap: Bitmap, maxSide: Int, quality: Int): String? {
        return try {
            val scaled = scaleToMaxSide(bitmap, maxSide)
            val out = ByteArrayOutputStream()
            val format = if (Build.VERSION.SDK_INT >= 30) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
            }
            if (!scaled.compress(format, quality, out)) return null
            out.toByteArray().takeIf { it.isNotEmpty() }
                ?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
        } catch (e: Exception) {
            null
        }
    }

    // Portadas para la ficha wdcat: pequeña (~320 px, galería) y
    // normal (~720 px, detalle), WebP en base64 dentro del catálogo
    // cifrado.
    private fun extractCovers(
        context: Context, item: TgUploadFile
    ): Pair<String?, String?> {
        val bitmap = extractBitmap(context, item) ?: return null to null
        return webpBase64(bitmap, 320, 70) to webpBase64(bitmap, 720, 80)
    }

    // Preview JPEG pequeña (320 px) del propio archivo seleccionado:
    // imagen decodificada con muestreo o fotograma del vídeo. El audio
    // no lleva preview.
    private fun makePreview(context: Context, item: TgUploadFile): ByteArray? {
        return try {
            val bitmap = extractBitmap(context, item) ?: return null
            val scaled = scaleToMaxSide(bitmap, 320)
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
            out.toByteArray().takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            null
        }
    }

    // Bot API: sendDocument multipart, sin caption, nombre opaco.
    private fun botSendDocument(
        context: Context, file: File, remoteName: String
    ): TelegramSent {
        val token = TelegramSettings.botToken(context)
        val boundary = "wdFotos" + System.currentTimeMillis()
        val url = URL("https://api.telegram.org/bot$token/sendDocument")
        val connection = url.openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.connectTimeout = 30_000
        connection.readTimeout = 5 * 60_000
        connection.setRequestProperty(
            "Content-Type", "multipart/form-data; boundary=$boundary"
        )
        connection.outputStream.use { out ->
            fun field(name: String, value: String) {
                out.write(
                    ("--$boundary\r\nContent-Disposition: form-data; " +
                        "name=\"$name\"\r\n\r\n$value\r\n")
                        .toByteArray(Charsets.UTF_8)
                )
            }
            field("chat_id", TelegramSettings.botChatId(context))
            TelegramSettings.topicId(context)?.let { field("message_thread_id", it.toString()) }
            out.write(
                ("--$boundary\r\nContent-Disposition: form-data; name=\"document\"; " +
                    "filename=\"$remoteName\"\r\nContent-Type: application/octet-stream\r\n\r\n")
                    .toByteArray(Charsets.UTF_8)
            )
            file.inputStream().use { it.copyTo(out) }
            out.write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
        }
        val body = try {
            connection.inputStream.bufferedReader().readText()
        } catch (e: Exception) {
            connection.errorStream?.bufferedReader()?.readText() ?: throw e
        }
        val json = JSONObject(body)
        if (!json.optBoolean("ok")) {
            throw Exception("Telegram (bot): ${json.optString("description", body)}")
        }
        val result = json.optJSONObject("result")
        val document = result?.optJSONObject("document")
        return TelegramSent(
            messageId = result?.optLong("message_id") ?: 0L,
            chatId = 0L,
            fileId = document?.optString("file_id")?.takeIf { it.isNotEmpty() },
            fileUniqueId = document?.optString("file_unique_id")?.takeIf { it.isNotEmpty() }
        )
    }

    // Borrado de una entrada como en pho: trozos (si va partido),
    // mensaje original y preview,
    // por la vía que la subió primero y la otra de respaldo (ids del
    // bot convertidos <<20 para TDLib). La entrada local se retira
    // siempre; devuelve false si Telegram no confirmó el borrado.
    // Borra mensajes de Telegram por la vía que los subió primero y
    // la otra de respaldo (ids del bot convertidos <<20 para TDLib).
    private fun deleteMessageIds(
        context: Context, chatId: Long, ids: List<Long>, fromBot: Boolean
    ): Boolean {
        if (ids.isEmpty() || chatId == 0L) return ids.isEmpty()
        fun viaBot(): Boolean {
            val token = TelegramSettings.botToken(context)
            if (token.isEmpty()) return false
            var ok = true
            for (id in ids) {
                try {
                    val url = URL(
                        "https://api.telegram.org/bot$token/deleteMessage" +
                            "?chat_id=$chatId&message_id=$id"
                    )
                    val connection = url.openConnection() as HttpURLConnection
                    connection.connectTimeout = 30_000
                    connection.readTimeout = 30_000
                    val body = try {
                        connection.inputStream.bufferedReader().readText()
                    } catch (e: Exception) {
                        connection.errorStream?.bufferedReader()?.readText() ?: ""
                    }
                    if (!JSONObject(body).optBoolean("ok")) ok = false
                } catch (e: Exception) {
                    ok = false
                }
            }
            return ok
        }
        fun viaClient(shift: Boolean): Boolean {
            if (!TelegramSettings.clientConfigured(context)) return false
            return try {
                if (!TdTelegram.ensureAuthorized(context)) return false
                val tdIds = ids.map { if (shift) it shl 20 else it }
                    .toLongArray()
                TdTelegram.deleteMessages(chatId, tdIds)
                true
            } catch (e: Exception) {
                false
            }
        }
        return if (fromBot) {
            viaBot() || viaClient(shift = true) || viaClient(shift = false)
        } else {
            viaClient(shift = false) || viaBot()
        }
    }

    fun deleteEntry(context: Context, entry: TelegramEntry): Boolean {
        val chatId = entry.chatId ?: TelegramSettings.botChatId(context)
            .toLongOrNull() ?: 0L
        val ids = (entry.parts.map { it.messageId } +
            listOfNotNull(entry.originalMessageId, entry.previewMessageId))
            .filter { it != 0L }.distinct()
        val fromBot = entry.viaClient == false ||
            (entry.viaClient == null && entry.chatTitle == null)
        val confirmed = ids.isEmpty() || (chatId != 0L &&
            deleteMessageIds(context, chatId, ids, fromBot))
        TelegramIndex.remove(context, entry.key)
        // Quita también su ficha de wdcat; si no se puede subir el
        // catálogo ahora, queda como borrado pendiente y se reintenta
        // en la siguiente sincronización, sin resucitar la ficha.
        try {
            val client = useClient(context)
            val active = TelegramSettings.targetChatId(context)
            if ((client || TelegramSettings.botConfigured(context)) &&
                (chatId == active || chatId == 0L)
            ) {
                syncWdcat(context, client) { catalog ->
                    catalog.remove(
                        entry.key, iso(System.currentTimeMillis() / 1000)
                    )
                }
            } else {
                TelegramSettings.addPendingWdcatDelete(
                    context, entry.key, chatId
                )
            }
        } catch (e: Exception) {
            TelegramSettings.addPendingWdcatDelete(
                context, entry.key, chatId
            )
            TelegramIndex.recordError(
                "Ficha wdcat de «${entry.name}» no retirada todavía: ${e.message}"
            )
        }
        return confirmed
    }


    data class BatchDeleteResult(
        val deleted: Int,
        val failedNames: List<String>
    )

    // Borrado múltiple: por cada seleccionado borra en Telegram todos
    // sus trozos, su preview y el mensaje original; solo si Telegram
    // confirma se quita del índice local y su ficha completa de
    // wdcat (ruta a los trozos y portadas embebidas incluidas). Si
    // uno falla, ese queda en índice y wdcat y los demás sí se
    // borran. wdcat.bin se actualiza y resube una sola vez al final
    // del lote, no una por archivo.
    fun deleteEntries(
        context: Context, entries: List<TelegramEntry>
    ): BatchDeleteResult {
        val deletedKeys = mutableListOf<Pair<String, Long>>()
        val activeChat = TelegramSettings.targetChatId(context)
        val failed = mutableListOf<String>()
        for (entry in entries) {
            val chatId = entry.chatId ?: TelegramSettings.botChatId(context)
                .toLongOrNull() ?: 0L
            val ids = (entry.parts.map { it.messageId } +
                listOfNotNull(entry.originalMessageId, entry.previewMessageId))
                .filter { it != 0L }.distinct()
            val fromBot = entry.viaClient == false ||
                (entry.viaClient == null && entry.chatTitle == null)
            val confirmed = ids.isEmpty() || (chatId != 0L &&
                deleteMessageIds(context, chatId, ids, fromBot))
            if (confirmed) {
                TelegramIndex.remove(context, entry.key)
                deletedKeys.add(entry.key to chatId)
            } else {
                failed.add(entry.name)
                TelegramIndex.recordError(
                    "No se pudo borrar «${entry.name}» de Telegram; " +
                        "queda en el índice y en wdcat"
                )
            }
        }
        if (deletedKeys.isNotEmpty()) {
            try {
                val client = useClient(context)
                if (client || TelegramSettings.botConfigured(context)) {
                    val now = iso(System.currentTimeMillis() / 1000)
                    syncWdcat(context, client) { catalog ->
                        var updated = catalog
                        for ((key, chat) in deletedKeys) {
                            if (chat == activeChat || chat == 0L) {
                                updated = updated.remove(key, now)
                            } else {
                                TelegramSettings.addPendingWdcatDelete(
                                    context, key, chat
                                )
                            }
                        }
                        updated
                    }
                } else {
                    deletedKeys.forEach { (key, chat) ->
                        TelegramSettings.addPendingWdcatDelete(
                            context, key, chat
                        )
                    }
                }
            } catch (e: Exception) {
                deletedKeys.forEach { (key, chat) ->
                    TelegramSettings.addPendingWdcatDelete(
                        context, key, chat
                    )
                }
                TelegramIndex.recordError(
                    "Fichas wdcat del borrado múltiple no retiradas " +
                        "todavía: ${e.message}"
                )
            }
        }
        return BatchDeleteResult(deletedKeys.size, failed)
    }

    fun testBot(context: Context): String {
        val token = TelegramSettings.botToken(context)
        val url = URL("https://api.telegram.org/bot$token/getMe")
        val connection = url.openConnection() as HttpURLConnection
        connection.connectTimeout = 30_000
        connection.readTimeout = 30_000
        val body = connection.inputStream.bufferedReader().readText()
        val json = JSONObject(body)
        if (!json.optBoolean("ok")) {
            throw Exception("Telegram (bot): ${json.optString("description", body)}")
        }
        val result = json.optJSONObject("result")
        return result?.optString("username")?.takeIf { it.isNotEmpty() }
            ?: result?.optString("first_name") ?: ""
    }

    // Descarga el original de una entrada y lo descifra si lleva WDF1.
    // Devuelve un archivo en caché listo para el visor.
    fun downloadEntry(
        context: Context,
        entry: TelegramEntry,
        onProgress: (Long, Long) -> Unit
    ): File {
        if (!useClient(context)) {
            throw Exception("Sesión de Telegram no iniciada: Ajustes → Telegram.")
        }
        val messageId = entry.originalMessageId
            ?: throw Exception("La entrada no tiene mensaje de Telegram.")
        // Entradas del bot: su message_id es de la Bot API; en TDLib va
        // desplazado <<20.
        val tdMessageId = if (entry.viaClient == false) messageId shl 20 else messageId
        // Partido en trozos: no se descarga «el original» (sería solo
        // el primer trozo); se reconstruye uniendo los trozos abajo.
        val downloaded = if (entry.isMultipart) {
            File(context.cacheDir, "telegram_multipart_placeholder")
        } else {
            val path = TdTelegram.downloadMessageFile(
                entry.chatId ?: 0L, tdMessageId, onProgress
            )
            File(path).also {
                if (!it.isFile || it.length() == 0L) {
                    throw Exception("Telegram: el archivo descargado no está en el dispositivo; inténtalo de nuevo.")
                }
            }
        }
        val outDir = File(context.cacheDir, "telegram_open").apply { mkdirs() }
        // Nombre único por mensaje y con la extensión real: si el
        // descifrado queda como .bin o sin extensión, VideoView no
        // reconoce el vídeo y no reproduce. La extensión sale del
        // nombre original o del MIME guardado en el índice.
        var safeName = entry.name.ifEmpty { "telegram" }
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        val imageExts = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif")
        val currentExt = safeName.substringAfterLast('.', "").lowercase()
        val mimeExt = (entry.mimeType ?: "").substringAfter('/', "")
            .substringBefore(';').lowercase()
        val wantedExt = when {
            entry.isVideo && currentExt !in videoExts ->
                if (mimeExt in videoExts) mimeExt else "mp4"
            entry.isAudio && currentExt !in audioExts ->
                if (mimeExt in audioExts) mimeExt else "mp3"
            !entry.isVideo && !entry.isAudio && currentExt !in imageExts ->
                if (mimeExt in imageExts) mimeExt else "jpg"
            else -> null
        }
        if (wantedExt != null) {
            safeName = safeName.substringBeforeLast('.', safeName) + "." + wantedExt
        }
        val outFile = File(outDir, "${messageId}_$safeName")
        if (entry.isMultipart) {
            downloadParts(context, entry, outFile, onProgress)
            ensurePreviewFromDownloaded(context, entry, outFile)
            return outFile
        }
        val head = WdfCrypto.head(downloaded)
        val detectedFormat = when {
            WdfCrypto.isWdf2(head) -> "WDF2"
            WdfCrypto.isWdf1(head) -> "WDF1"
            else -> null
        }
        if (detectedFormat != null) {
            val password = TelegramSettings.encryptionPassword(context)
            if (password.isEmpty()) {
                throw Exception("Archivo cifrado sin contraseña en Ajustes → Telegram.")
            }
            downloaded.inputStream().use { input ->
                outFile.outputStream().use { out ->
                    if (detectedFormat == "WDF2") {
                        WdfCrypto.decryptStreamV2(input, out, password, downloaded.length())
                    } else {
                        WdfCrypto.decryptStream(input, out, password)
                    }
                }
            }
            // La cabecera manda: se marca el formato en el índice
            // aunque viniera de wdFotos sin ese campo.
            markFormat(context, entry, detectedFormat)
        } else {
            downloaded.inputStream().use { input ->
                outFile.outputStream().use { out -> input.copyTo(out) }
            }
        }
        if (!outFile.isFile || outFile.length() == 0L) {
            throw Exception("Telegram: no se pudo preparar el archivo para abrirlo.")
        }
        // Si la entrada no tenía preview, se crea ahora desde el
        // archivo ya descargado/descifrado y queda guardada en la app
        // (índice + telegram_previews), para que la rejilla de Nube la
        // muestre al volver. Un fallo aquí nunca impide abrirlo.
        ensurePreviewFromDownloaded(context, entry, outFile)
        return outFile
    }


    // Reconstruye el archivo original uniendo los trozos en orden,
    // descifrando cada uno si va cifrado (WDF2/WDF1 por su cabecera).
    private fun downloadParts(
        context: Context,
        entry: TelegramEntry,
        outFile: File,
        onProgress: (Long, Long) -> Unit
    ) {
        val password = TelegramSettings.encryptionPassword(context)
        var done = 0L
        outFile.outputStream().use { out ->
            for ((index, part) in entry.parts.withIndex()) {
                val tdId = if (entry.viaClient == false) {
                    part.messageId shl 20
                } else {
                    part.messageId
                }
                val path = TdTelegram.downloadMessageFile(
                    entry.chatId ?: 0L, tdId
                ) { downloadedBytes, _ ->
                    onProgress(done + downloadedBytes, entry.size)
                }
                val partFile = File(path)
                if (!partFile.isFile || partFile.length() == 0L) {
                    throw Exception(
                        "Telegram: el trozo ${index + 1} de " +
                            "${entry.parts.size} no se descargó"
                    )
                }
                val head = WdfCrypto.head(partFile)
                val before = done
                partFile.inputStream().use { input ->
                    when {
                        WdfCrypto.isWdf2(head) -> {
                            if (password.isEmpty()) throw Exception(
                                "Archivo cifrado sin contraseña en Ajustes → Telegram."
                            )
                            WdfCrypto.decryptStreamV2(
                                input, out, password, partFile.length()
                            )
                        }
                        WdfCrypto.isWdf1(head) -> {
                            if (password.isEmpty()) throw Exception(
                                "Archivo cifrado sin contraseña en Ajustes → Telegram."
                            )
                            WdfCrypto.decryptStream(input, out, password)
                        }
                        else -> input.copyTo(out, 256 * 1024)
                    }
                }
                done = before + part.size
                onProgress(done, entry.size)
            }
        }
        if (!outFile.isFile || outFile.length() == 0L ||
            (entry.size > 0 && outFile.length() != entry.size)
        ) {
            throw Exception(
                "Telegram: el archivo reconstruido no coincide con el " +
                    "tamaño del índice (${outFile.length()} de ${entry.size})"
            )
        }
    }

    // Crea y guarda la preview de una entrada de Telegram a partir
    // del archivo descargado (imagen o fotograma del vídeo), solo si
    // todavía no tiene una en el dispositivo. Actualiza el índice y
    // dispara la réplica WebDAV si está configurada.
    private fun ensurePreviewFromDownloaded(
        context: Context, entry: TelegramEntry, file: File
    ) {
        try {
            TelegramIndex.load(context)
            val current = TelegramIndex.entries.firstOrNull { it.key == entry.key }
                ?: entry
            if (TelegramIndex.previewFile(context, current) != null) return
            if (current.isAudio) return
            val bitmap = if (current.isVideo) {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(file.absolutePath)
                    retriever.getFrameAtTime(
                        1_000_000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    ) ?: retriever.getFrameAtTime(
                        0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    )
                } finally {
                    try { retriever.release() } catch (e: Exception) { }
                }
            } else {
                BitmapFactory.decodeFile(file.absolutePath)
            } ?: return
            val scaled = scaleToMaxSide(bitmap, 320)
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
            val jpeg = out.toByteArray()
            if (jpeg.isEmpty()) return
            val messageId = current.originalMessageId ?: return
            val thumbFile = TelegramIndex.savePreview(
                context, current.chatId ?: 0L, messageId, jpeg
            )
            if (current.thumbFile != thumbFile) {
                TelegramIndex.upsert(context, current.copy(thumbFile = thumbFile))
            }
        } catch (e: Exception) {
            TelegramIndex.recordError(
                "Preview de «${entry.name}» no creada al descargar: ${e.message}"
            )
        }
    }

    private fun scaleToMaxSide(bitmap: Bitmap, maxSide: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxSide) return bitmap
        val factor = maxSide.toFloat() / longest
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * factor).toInt().coerceAtLeast(1),
            (bitmap.height * factor).toInt().coerceAtLeast(1),
            true
        )
    }

    // Marca en el índice el formato detectado por la cabecera, sin
    // tocar etiquetas ni el resto de la entrada.
    private fun markFormat(context: Context, entry: TelegramEntry, format: String) {
        try {
            TelegramIndex.load(context)
            val current = TelegramIndex.entries.firstOrNull { it.key == entry.key }
                ?: return
            if (current.isMultipart) return
            val streaming = format == "WDF2"
            if (current.format != format || current.streaming != streaming) {
                TelegramIndex.upsert(
                    context,
                    current.copy(format = format, streaming = streaming)
                )
            }
        } catch (e: Exception) {
        }
    }

    // Prepara el streaming de una entrada de vídeo/audio sin
    // descargar el archivo entero: localiza el archivo en Telegram y
    // lee solo la cabecera (44 bytes). Si es WDF2 devuelve el lector
    // que descifra bloques de 1 MiB bajo demanda; si va en claro
    // devuelve el lector que pide a TDLib rangos de 1 MiB; si es WDF1
    // antiguo lanza Wdf2StreamReader.NotWdf2Exception y el llamante
    // descarga completo como hasta ahora. La cabecera manda aunque el
    // índice dijera otra cosa (entradas de wdFotos o antiguas).
    fun openTelegramStream(
        context: Context, entry: TelegramEntry
    ): TelegramStreamReader {
        if (!useClient(context)) {
            throw Exception("Sesión de Telegram no iniciada: Ajustes → Telegram.")
        }
        val chatId = entry.chatId ?: TelegramSettings.botChatId(context)
            .toLongOrNull() ?: 0L
        if (entry.isMultipart) {
            // Partido en trozos: lector multiparte que pide a cada
            // trozo solo el rango que toca, con seek cruzando trozos.
            val plainSize = if (entry.size > 0) entry.size
                else entry.parts.sumOf { it.size }
            if (plainSize <= 0) {
                throw Exception("Telegram: no se conoce el tamaño del archivo.")
            }
            return MultiPartTelegramStreamReader(entry.parts, plainSize) { part ->
                openPartStream(context, entry, chatId, part)
            }
        }
        val messageId = entry.originalMessageId
            ?: throw Exception("La entrada no tiene mensaje de Telegram.")
        val tdMessageId = if (entry.viaClient == false) messageId shl 20 else messageId
        val ref = TdTelegram.messageFileRef(chatId, tdMessageId)
        if (ref.size <= 0) {
            throw Exception("Telegram: no se conoce el tamaño del archivo.")
        }
        val headLength = minOf(
            WdfCrypto.WDF2_HEADER_SIZE.toLong(), ref.size
        ).toInt()
        val head = TdTelegram.downloadFileRange(
            ref.fileId, 0, headLength, timeoutMs = 60_000
        )
        return when {
            WdfCrypto.isWdf2(head) -> {
                val password = TelegramSettings.encryptionPassword(context)
                if (password.isEmpty()) {
                    throw Exception(
                        "Archivo cifrado sin contraseña en Ajustes → Telegram."
                    )
                }
                val reader = Wdf2StreamReader(ref.fileId, ref.size, password, head)
                markFormat(context, entry, "WDF2")
                reader
            }
            WdfCrypto.isWdf1(head) -> {
                markFormat(context, entry, "WDF1")
                throw Wdf2StreamReader.NotWdf2Exception(
                    "El archivo es WDF1 (formato antiguo); " +
                        "se descarga completo como hasta ahora."
                )
            }
            else -> {
                markPlainStreaming(context, entry)
                PlainTelegramStreamReader(ref.fileId, ref.size)
            }
        }
    }

    // Lector de un trozo suelto: WDF2 descifrando por bloques o en
    // claro por rangos, según su cabecera.
    private fun openPartStream(
        context: Context, entry: TelegramEntry, chatId: Long, part: TelegramPart
    ): TelegramStreamReader {
        val tdId = if (entry.viaClient == false) part.messageId shl 20
            else part.messageId
        val ref = TdTelegram.messageFileRef(chatId, tdId)
        if (ref.size <= 0) {
            throw Exception("Telegram: no se conoce el tamaño de un trozo.")
        }
        val headLength = minOf(
            WdfCrypto.WDF2_HEADER_SIZE.toLong(), ref.size
        ).toInt()
        val head = TdTelegram.downloadFileRange(
            ref.fileId, 0, headLength, timeoutMs = 60_000
        )
        return when {
            WdfCrypto.isWdf2(head) -> {
                val password = TelegramSettings.encryptionPassword(context)
                if (password.isEmpty()) {
                    throw Exception(
                        "Archivo cifrado sin contraseña en Ajustes → Telegram."
                    )
                }
                Wdf2StreamReader(ref.fileId, ref.size, password, head)
            }
            WdfCrypto.isWdf1(head) -> throw Wdf2StreamReader.NotWdf2Exception(
                "Un trozo es WDF1; se descarga completo reconstruyendo."
            )
            else -> PlainTelegramStreamReader(ref.fileId, ref.size)
        }
    }

    // Marca una entrada en claro como reproducible en streaming por
    // rangos de 1 MiB, corrigiendo el índice si venía de otro sitio.
    private fun markPlainStreaming(context: Context, entry: TelegramEntry) {
        try {
            TelegramIndex.load(context)
            val current = TelegramIndex.entries.firstOrNull { it.key == entry.key }
                ?: return
            if (!current.isMultipart && (current.encrypted ||
                    current.format != null || !current.streaming)
            ) {
                TelegramIndex.upsert(
                    context,
                    current.copy(
                        encrypted = false, format = null, streaming = true
                    )
                )
            }
        } catch (e: Exception) {
        }
    }


    // ---- wdcat.bin: catálogo cifrado en el destino de Telegram ----

    private data class RemoteWdcat(
        val catalog: WdcatCatalog,
        val messageIds: List<Long>,
        val chatId: Long
    )

    // Busca wdcat.bin en el timeline del destino (y bot chat si es
    // otro), descarga las versiones que haya y devuelve la vigente:
    // mayor revisión interna. Null si no existe todavía. Necesita
    // sesión de cliente: el bot no puede leer el historial.
    private fun fetchRemoteWdcat(context: Context): RemoteWdcat? {
        val password = TelegramSettings.encryptionPassword(context)
        if (password.isEmpty()) {
            throw Exception("wdcat cifrado sin contraseña en Ajustes → Telegram")
        }
        // Solo el canal activo: cada canal tiene su wdcat.bin y
        // no se mezclan catálogos entre canales. Sin canal elegido
        // se mantiene el comportamiento anterior (bot/guardados).
        val chats = linkedSetOf<Long>()
        val target = TelegramSettings.targetChatId(context)
        if (target != 0L) {
            chats.add(target)
        } else {
            TelegramSettings.botChatId(context).toLongOrNull()?.let {
                if (it != 0L) chats.add(it)
            }
            if (chats.isEmpty()) {
                try {
                    chats.add(TdTelegram.savedMessagesChatId())
                } catch (e: Exception) {
                }
            }
        }
        val found = mutableListOf<Pair<WdcatCatalog, Long>>()
        val allIds = mutableListOf<Long>()
        var foundChat = 0L
        for (chatId in chats) {
            var from = 0L
            for (page in 0 until 10) {
                val batch = TdTelegram.chatHistoryDocuments(chatId, from, 100)
                if (batch.isEmpty()) break
                for (msg in batch) {
                    if (msg.fileName == Wdcat.FILE_NAME) {
                        allIds.add(msg.messageId)
                        foundChat = chatId
                        try {
                            val path = TdTelegram.downloadMessageFile(
                                chatId, msg.messageId
                            )
                            val bytes = File(path).readBytes()
                            if (Wdcat.isWdcat(bytes)) {
                                found.add(Wdcat.decode(bytes, password) to msg.messageId)
                            }
                        } catch (e: Exception) {
                            TelegramIndex.recordError(
                                "wdcat.bin ilegible (mensaje #${msg.messageId}): ${e.message}"
                            )
                        }
                    }
                }
                from = batch.last().messageId
                if (batch.size < 100) break
            }
            if (found.isNotEmpty()) break
        }
        val newest = WdcatCatalog.newest(found.map { it.first }) ?: return null
        return RemoteWdcat(newest, allIds.distinct(), foundChat)
    }

    // Descarga el wdcat vigente, aplica el cambio (incluidos los
    // borrados pendientes), sube la nueva versión como wdcat.bin y
    // borra las anteriores: queda una sola versión reconocible. Si
    // el borrado de las viejas falla, la revisión interna resuelve
    // cuál manda. Sin sesión de cliente (solo bot) se construye el
    // catálogo desde el índice local y se sube, sin poder retirar
    // versiones anteriores del timeline.
    @Synchronized
    fun syncWdcat(
        context: Context,
        client: Boolean,
        mutate: (WdcatCatalog) -> WdcatCatalog
    ) {
        val password = TelegramSettings.encryptionPassword(context)
        if (password.isEmpty()) {
            throw Exception("wdcat cifrado sin contraseña en Ajustes → Telegram")
        }
        val now = iso(System.currentTimeMillis() / 1000)
        var catalog: WdcatCatalog
        var oldIds: List<Long> = emptyList()
        var oldChat = 0L
        if (client) {
            val remote = fetchRemoteWdcat(context)
            catalog = remote?.catalog ?: WdcatCatalog()
            oldIds = remote?.messageIds ?: emptyList()
            oldChat = remote?.chatId ?: 0L
        } else {
            TelegramIndex.load(context)
            catalog = WdcatCatalog(
                entries = TelegramIndex.entries.filter {
                    TelegramSettings.isActiveChannelEntry(context, it.chatId)
                }.map {
                    Wdcat.entryFrom(it, null, null)
                }
            )
        }
        val pending = TelegramSettings.pendingWdcatDeletes(context)
        for (id in pending) catalog = catalog.remove(id, now)
        catalog = mutate(catalog)
        val bytes = Wdcat.encode(catalog, password)
        // Copia en WebDAV si está configurada: el mismo wdcat.bin
        // cifrado, para restaurar si en Telegram no apareciera.
        saveWdcatToWebdav(context, bytes)
        val cacheDir = File(context.cacheDir, "telegram_upload").apply { mkdirs() }
        val file = File(cacheDir, Wdcat.FILE_NAME)
        try {
            file.writeBytes(bytes)
            if (client) {
                TdTelegram.sendDocument(
                    context, file,
                    TelegramSettings.targetChatId(context),
                    TelegramSettings.topicId(context)
                )
            } else {
                botSendDocument(context, file, Wdcat.FILE_NAME)
            }
        } finally {
            file.delete()
        }
        TelegramSettings.clearPendingWdcatDeletes(context)
        if (client && oldIds.isNotEmpty() && oldChat != 0L) {
            try {
                deleteMessageIds(context, oldChat, oldIds, fromBot = false)
            } catch (e: Exception) {
                TelegramIndex.recordError(
                    "wdcat.bin anterior no borrado; manda la revisión " +
                        "${catalog.revision}: ${e.message}"
                )
            }
        }
    }

    // Actualiza la ficha de una entrada ya existente (etiquetas,
    // título visible) en wdcat, conservando sus portadas.
    fun syncWdcatEntry(context: Context, entry: TelegramEntry) {
        // Ficha de otro canal: no tocar el wdcat del activo.
        if (!TelegramSettings.isActiveChannelEntry(context, entry.chatId)) {
            return
        }
        val client = useClient(context)
        if (!client && !TelegramSettings.botConfigured(context)) return
        syncWdcat(context, client) { catalog ->
            val old = catalog.entries.firstOrNull { it.id == entry.key }
            catalog.upsert(
                Wdcat.entryFrom(entry, old?.coverSmall, old?.coverNormal),
                iso(System.currentTimeMillis() / 1000)
            )
        }
    }

    // Al conectar: descarga wdcat.bin del destino y reconstruye o
    // completa la galería aunque el índice local esté vacío. Fusión
    // por id sin duplicar: lo local conserva etiquetas y preview;
    // la ficha aporta título, trozos y portada pequeña, que queda
    // guardada como preview para pintar sin descargar los vídeos.
    // Devuelve cuántas entradas se añadieron o completaron.
    @Synchronized
    fun syncWdcatFromTelegram(context: Context): Int {
        if (!TelegramSettings.clientConfigured(context)) return 0
        if (!useClient(context)) return 0
        val remote = fetchRemoteWdcat(context) ?: return 0
        remote.catalog.playlists.forEach {
            TelegramSettings.savePlaylistName(context, it.id, it.name)
        }
        val pending = TelegramSettings.pendingWdcatDeletes(context)
        TelegramIndex.load(context)
        var changed = 0
        for (ficha in remote.catalog.entries) {
            if (ficha.id in pending) continue
            val fromCat = Wdcat.toTelegramEntry(ficha)
            val existing = TelegramIndex.entries.firstOrNull { it.key == ficha.id }
            var merged = if (existing == null) {
                fromCat
            } else {
                existing.copy(
                    name = if (existing.name.startsWith("Telegram ")) {
                        ficha.title
                    } else {
                        existing.name
                    },
                    size = if (ficha.size > 0) ficha.size else existing.size,
                    mimeType = existing.mimeType ?: ficha.mimeType,
                    encrypted = ficha.encrypted,
                    format = ficha.format ?: existing.format,
                    streaming = ficha.streaming || existing.streaming,
                    parts = if (ficha.parts.isNotEmpty()) ficha.parts
                        else existing.parts,
                    partSizeMb = ficha.chunkMb ?: existing.partSizeMb,
                    previewMessageId = existing.previewMessageId
                        ?: ficha.previewMessageId,
                    chatId = existing.chatId ?: ficha.chatId,
                    artist = existing.artist ?: ficha.artist,
                    durationSec = existing.durationSec ?: ficha.durationSec,
                    favorite = existing.favorite || ficha.favorite,
                    positionSec = maxOf(
                        existing.positionSec, ficha.positionSec
                    ),
                    playlists = (existing.playlists + ficha.playlists)
                        .distinct(),
                    groupId = existing.groupId ?: ficha.groupId,
                    groupTitle = existing.groupTitle ?: ficha.groupTitle
                )
            }
            // Portada pequeña de la ficha como preview local.
            if (TelegramIndex.previewFile(context, merged) == null &&
                ficha.coverSmall != null
            ) {
                try {
                    val bytes = Base64.decode(ficha.coverSmall, Base64.DEFAULT)
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bitmap != null) {
                        val out = ByteArrayOutputStream()
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
                        val jpeg = out.toByteArray()
                        val mid = merged.originalMessageId ?: 0L
                        if (jpeg.isNotEmpty() && mid != 0L) {
                            val thumb = TelegramIndex.savePreview(
                                context, merged.chatId ?: remote.chatId, mid, jpeg
                            )
                            merged = merged.copy(thumbFile = thumb)
                        }
                    }
                } catch (e: Exception) {
                }
            }
            // Portada normal de la ficha en local para el modo
            // Tarjeta; si llega nueva, la galería se repinta.
            if (ficha.coverNormal != null &&
                TelegramIndex.coverNormalFile(context, merged) == null
            ) {
                try {
                    TelegramIndex.saveCoverNormal(
                        context, merged,
                        Base64.decode(ficha.coverNormal, Base64.DEFAULT)
                    )
                    if (TelegramIndex.coverNormalFile(context, merged) != null) {
                        changed++
                    }
                } catch (e: Exception) {
                }
            }
            if (merged != existing) {
                TelegramIndex.upsert(context, merged)
                changed++
            }
        }
        if (pending.isNotEmpty()) {
            try {
                syncWdcat(context, client = true) { it }
            } catch (e: Exception) {
                TelegramIndex.recordError(
                    "Borrados wdcat pendientes no subidos: ${e.message}"
                )
            }
        }
        return changed
    }

    // Reconstruye índice y previews desde el historial del chat destino
    // (y Mensajes guardados): lo subido se reconoce por su nombre opaco
    // y la preview es el mensaje pequeño inmediatamente anterior.
    fun rebuildFromHistory(context: Context): Int {
        if (!TelegramSettings.clientConfigured(context)) {
            TelegramIndex.recordError(
                "Sin cuenta de Telegram configurada: no se puede reconstruir " +
                    "el índice desde el historial."
            )
            return 0
        }
        if (!useClient(context)) {
            TelegramIndex.recordError(
                "Sesión de Telegram no iniciada: inicia sesión en " +
                    "Ajustes → Telegram para ver las previews."
            )
            return 0
        }
        // wdcat primero: si el catálogo existe, la galería se
        // reconstruye desde él con títulos y portadas.
        var wdcatChanged = 0
        try {
            wdcatChanged = syncWdcatFromTelegram(context)
        } catch (e: Exception) {
            TelegramIndex.recordError("wdcat.bin no leído: ${e.message}")
        }
        TelegramIndex.load(context)
        // Solo el canal activo, para no mezclar canales.
        val chats = linkedSetOf<Long>()
        val target = TelegramSettings.targetChatId(context)
        if (target != 0L) {
            chats.add(target)
        } else {
            TelegramSettings.botChatId(context).toLongOrNull()?.let {
                if (it != 0L) chats.add(it)
            }
            try {
                chats.add(TdTelegram.savedMessagesChatId())
            } catch (e: Exception) {
            }
        }
        var changed = 0
        for (chatId in chats) {
            val all = mutableListOf<TelegramHistoryMessage>()
            val seen = mutableSetOf<Long>()
            var from = 0L
            for (page in 0 until 5) {
                val batch = TdTelegram.chatHistoryDocuments(chatId, from, 100)
                val fresh = batch.filter { seen.add(it.messageId) }
                if (fresh.isEmpty()) break
                all.addAll(fresh)
                from = batch.last().messageId
                if (batch.size < 100) break
            }
            val knownIds = TelegramIndex.entries.flatMap { entry ->
                entry.parts.map { it.messageId } +
                    listOfNotNull(entry.originalMessageId, entry.previewMessageId)
            }.toSet()
            val candidates = all
                .filter {
                    it.fileName != Wdcat.FILE_NAME &&
                        (it.isPhoto || opaquePattern.matches(it.fileName)) &&
                        it.messageId !in knownIds
                }
                .sortedBy { it.messageId }
            var i = 0
            while (i < candidates.size) {
                val msg = candidates[i]
                val next = candidates.getOrNull(i + 1)
                val small = msg.isPhoto ||
                    (msg.fileSize in 1..256 * 1024)
                var preview: TelegramHistoryMessage? = null
                val original: TelegramHistoryMessage
                if (small && next != null && !next.isPhoto &&
                    next.fileSize > msg.fileSize &&
                    kotlin.math.abs(next.date - msg.date) <= 600
                ) {
                    preview = msg
                    original = next
                    i += 2
                } else if (small && next == null) {
                    i++
                    continue
                } else {
                    original = msg
                    i++
                }
                val existing = TelegramIndex.entries.firstOrNull { entry ->
                    entry.chatId == chatId && entry.originalMessageId != null &&
                        (entry.originalMessageId == original.messageId ||
                            (entry.originalMessageId shl 20) == original.messageId)
                }
                var encrypted = existing?.encrypted
                    ?: TelegramSettings.encryptByDefault(context)
                var thumbFile: String? = null
                val hasThumb = existing != null &&
                    TelegramIndex.previewFile(context, existing) != null
                if (preview != null && !hasThumb) {
                    try {
                        val path = TdTelegram.downloadMessageFile(
                            chatId, preview.messageId
                        )
                        var bytes = File(path).readBytes()
                        encrypted = WdfCrypto.isWdf1(bytes)
                        if (encrypted) {
                            val password = TelegramSettings.encryptionPassword(context)
                            if (password.isEmpty()) {
                                TelegramIndex.recordError(
                                    "Preview cifrada sin contraseña de cifrado " +
                                        "en ajustes: no se puede mostrar."
                                )
                                bytes = ByteArray(0)
                            } else {
                                bytes = WdfCrypto.decryptBytes(bytes, password)
                            }
                        }
                        val normalized = normalizeThumb(bytes)
                        if (normalized != null) {
                            thumbFile = TelegramIndex.savePreview(
                                context, chatId, original.messageId, normalized
                            )
                        }
                    } catch (e: Exception) {
                        TelegramIndex.recordError(
                            "No se pudo recuperar la preview del mensaje " +
                                "#${original.messageId}: ${e.message}"
                        )
                    }
                }
                val whenSeconds = if (original.date > 0) {
                    original.date.toLong()
                } else {
                    System.currentTimeMillis() / 1000
                }
                // Detección por cabecera con un rango de 44 bytes, sin
                // descargar el original: marca formato/streaming y el
                // tamaño en claro exacto también en entradas que
                // vinieran de wdFotos o de un índice antiguo.
                var format = existing?.format
                var streaming = existing?.streaming ?: false
                var plainSize = if (encrypted && original.fileSize > 48) {
                    original.fileSize - 48
                } else {
                    original.fileSize
                }
                if (format == null && original.fileId != 0 &&
                    original.fileSize > WdfCrypto.WDF2_HEADER_SIZE
                ) {
                    try {
                        val head = TdTelegram.downloadFileRange(
                            original.fileId, 0, WdfCrypto.WDF2_HEADER_SIZE,
                            timeoutMs = 30_000
                        )
                        when {
                            WdfCrypto.isWdf2(head) -> {
                                val header = WdfCrypto.parseWdf2Header(head, original.fileSize)
                                format = "WDF2"
                                streaming = true
                                encrypted = true
                                plainSize = header.plainSize
                            }
                            WdfCrypto.isWdf1(head) -> {
                                format = "WDF1"
                                encrypted = true
                                plainSize = original.fileSize - 48
                            }
                            else -> {
                                encrypted = false
                                plainSize = original.fileSize
                            }
                        }
                    } catch (e: Exception) {
                        // Sin cabecera se deja como estaba: se detectará
                        // al abrirlo. No se aborta la reconstrucción.
                    }
                }
                val entry = TelegramEntry(
                    key = existing?.key ?: "tg:$chatId:${original.messageId}",
                    localId = existing?.localId ?: "",
                    name = existing?.name
                        ?: "Telegram ${iso(whenSeconds).substring(0, 10)}",
                    date = existing?.date ?: iso(whenSeconds),
                    uploadedAt = iso(whenSeconds),
                    deviceId = existing?.deviceId ?: "telegram",
                    deviceName = existing?.deviceName ?: "Telegram",
                    encrypted = encrypted,
                    topicId = existing?.topicId,
                    size = plainSize,
                    mimeType = original.mimeType
                        .takeIf { it.isNotEmpty() && it != "application/octet-stream" }
                        ?: existing?.mimeType,
                    originalMessageId = original.messageId,
                    originalFileId = existing?.originalFileId,
                    originalFileUniqueId = existing?.originalFileUniqueId,
                    previewMessageId = preview?.messageId,
                    previewFileId = existing?.previewFileId,
                    remoteName = original.fileName,
                    chatId = chatId,
                    chatTitle = if (chatId == target) {
                        TelegramSettings.targetChatTitle(context).takeIf { it.isNotEmpty() }
                    } else {
                        existing?.chatTitle
                    },
                    thumbFile = thumbFile,
                    viaClient = true,
                    format = format,
                    streaming = streaming,
                    tags = existing?.tags ?: "",
                    userText = existing?.userText ?: ""
                )
                if (TelegramIndex.upsertReconstructed(context, entry)) changed++
            }
        }
        if (changed > 0) TelegramIndex.lastError = ""
        return changed + wdcatChanged
    }


    // --- 1.9.2.7: título, favorito, posición, listas, portadas,
    // duplicados, WebDAV, sincronizar en abierto y grupo ---

    // Duplicados por nombre+tamaño contra el catálogo local (que
    // refleja wdcat): aviso antes de trocear/subir, sin coste.
    fun findDuplicates(
        context: Context, namesAndSizes: List<Pair<String, Long>>
    ): List<String> {
        TelegramIndex.load(context)
        return namesAndSizes.filter { (name, size) ->
            TelegramIndex.entries.any {
                TelegramSettings.isActiveChannelEntry(context, it.chatId) &&
                    it.name.equals(name, ignoreCase = true) &&
                    it.size == size
            }
        }.map { it.first }
    }

    // Actualiza una entrada en local y en wdcat conservando
    // portadas (renombrar, favorito, posición, listas…).
    private fun updateEntryAndWdcat(
        context: Context, updated: TelegramEntry
    ) {
        TelegramIndex.upsert(context, updated)
        try {
            syncWdcatEntry(context, updated)
        } catch (e: Exception) {
            TelegramIndex.recordError(
                "wdcat.bin no actualizado: ${e.message}"
            )
        }
    }

    fun renameEntry(context: Context, entry: TelegramEntry, title: String) {
        val clean = title.trim()
        if (clean.isEmpty() || clean == entry.name) return
        // Solo título visible (índice + wdcat); el nombre original
        // del archivo en Telegram no se toca.
        updateEntryAndWdcat(context, entry.copy(name = clean))
    }

    fun setFavorite(context: Context, entry: TelegramEntry, favorite: Boolean) {
        updateEntryAndWdcat(context, entry.copy(favorite = favorite))
    }

    // Continuar viendo: se guarda al pausar/cerrar y con moderación
    // durante la reproducción; al terminar se limpia (0).
    fun savePosition(context: Context, entry: TelegramEntry, positionSec: Long) {
        TelegramIndex.load(context)
        val current = TelegramIndex.entries.firstOrNull { it.key == entry.key }
            ?: entry
        if (current.positionSec == positionSec) return
        updateEntryAndWdcat(context, current.copy(positionSec = positionSec))
    }

    // Listas de reproducción en wdcat: crear/renombrar/borrar y
    // añadir/quitar fichas. La ficha guarda también sus listas.
    fun playlists(context: Context): List<WdcatPlaylist> {
        // Desde el índice local se reconstruyen los ids; los nombres
        // viven en wdcat y se cachean en preferencias al sincronizar.
        val names = TelegramSettings.playlistNames(context)
        TelegramIndex.load(context)
        val activeEntries = TelegramIndex.entries.filter {
            TelegramSettings.isActiveChannelEntry(context, it.chatId)
        }
        val ids = activeEntries.flatMap { it.playlists }.distinct()
        return (names.keys + ids).distinct().map { id ->
            WdcatPlaylist(
                id = id,
                name = names[id] ?: id,
                entryIds = activeEntries
                    .filter { id in it.playlists }.map { it.key }
            )
        }.sortedBy { it.name.lowercase() }
    }

    fun savePlaylist(
        context: Context, playlist: WdcatPlaylist?, name: String,
        entryKeys: List<String>
    ) {
        val id = playlist?.id
            ?: "lista-${System.currentTimeMillis().toString(36)}"
        TelegramSettings.savePlaylistName(context, id, name.trim())
        TelegramIndex.load(context)
        val updated = TelegramIndex.entries.filter {
            TelegramSettings.isActiveChannelEntry(context, it.chatId)
        }.map { entry ->
            val inList = entry.key in entryKeys
            val lists = if (inList) {
                (entry.playlists + id).distinct()
            } else {
                entry.playlists - id
            }
            if (lists == entry.playlists) entry
            else entry.copy(playlists = lists)
        }
        updated.filter { it.playlists !=
            TelegramIndex.entries.first { e -> e.key == it.key }.playlists
        }.forEach { TelegramIndex.upsert(context, it) }
        val client = useClient(context)
        if (!client && !TelegramSettings.botConfigured(context)) return
        syncWdcat(context, client) { catalog ->
            var next = catalog.copy(
                playlists = (catalog.playlists.filter { it.id != id } +
                    WdcatPlaylist(id, name.trim(), entryKeys))
                    .sortedBy { it.name.lowercase() }
            )
            for (entry in updated) {
                val old = next.entries.firstOrNull { it.id == entry.key }
                if (old != null && old.playlists != entry.playlists) {
                    next = next.upsert(
                        Wdcat.entryFrom(entry, old.coverSmall, old.coverNormal),
                        iso(System.currentTimeMillis() / 1000)
                    )
                }
            }
            next
        }
    }

    fun deletePlaylist(context: Context, playlist: WdcatPlaylist) {
        TelegramSettings.removePlaylistName(context, playlist.id)
        TelegramIndex.load(context)
        val updated = TelegramIndex.entries
            .filter {
                playlist.id in it.playlists &&
                    TelegramSettings.isActiveChannelEntry(context, it.chatId)
            }
            .map { it.copy(playlists = it.playlists - playlist.id) }
        updated.forEach { TelegramIndex.upsert(context, it) }
        val client = useClient(context)
        if (!client && !TelegramSettings.botConfigured(context)) return
        syncWdcat(context, client) { catalog ->
            var next = catalog.copy(
                playlists = catalog.playlists.filter { it.id != playlist.id }
            )
            for (entry in updated) {
                val old = next.entries.firstOrNull { it.id == entry.key }
                if (old != null) {
                    next = next.upsert(
                        Wdcat.entryFrom(entry, old.coverSmall, old.coverNormal),
                        iso(System.currentTimeMillis() / 1000)
                    )
                }
            }
            next
        }
    }

    // Guarda una imagen como portada pequeña+normal en local y
    // devuelve el par base64 para wdcat.
    private fun storeCovers(
        context: Context, entry: TelegramEntry, bitmap: Bitmap
    ): Pair<String?, String?> {
        val small = webpBase64(bitmap, 320, 70)
        val normal = webpBase64(bitmap, 720, 80)
        val scaled = scaleToMaxSide(bitmap, 320)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
        val jpeg = out.toByteArray()
        val mid = entry.originalMessageId ?: 0L
        if (jpeg.isNotEmpty() && mid != 0L) {
            val thumb = TelegramIndex.savePreview(
                context, entry.chatId ?: 0L, mid, jpeg
            )
            if (entry.thumbFile != thumb) {
                TelegramIndex.upsert(context, entry.copy(thumbFile = thumb))
            }
        }
        normal?.let {
            try {
                TelegramIndex.saveCoverNormal(
                    context, entry, Base64.decode(it, Base64.DEFAULT)
                )
            } catch (e: Exception) {
            }
        }
        return small to normal
    }

    // «Descargar previsualización»: imagen del mensaje preview si
    // existe, miniatura de Telegram del propio mensaje, o fotograma
    // descargando el archivo solo si es pequeño/evitable. Guarda
    // portada pequeña+normal en índice y wdcat.
    fun fetchPreview(
        context: Context, entry: TelegramEntry, updateWdcat: Boolean = true
    ): Boolean {
        if (!useClient(context)) return false
        var bitmap: Bitmap? = null
        // 1) Mensaje preview ya subido.
        val previewId = entry.previewMessageId
        if (bitmap == null && previewId != null && previewId != 0L) {
            try {
                val tdId = if (entry.viaClient == false) {
                    previewId shl 20
                } else {
                    previewId
                }
                val path = TdTelegram.downloadMessageFile(
                    entry.chatId ?: 0L, tdId
                )
                var bytes = File(path).readBytes()
                if (WdfCrypto.isWdf1(bytes)) {
                    val password = TelegramSettings.encryptionPassword(context)
                    if (password.isNotEmpty()) {
                        bytes = WdfCrypto.decryptBytes(bytes, password)
                    }
                }
                bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } catch (e: Exception) {
            }
        }
        // 2) Miniatura de Telegram (sin bajar el archivo entero).
        if (bitmap == null) {
            try {
                val mid = entry.originalMessageId ?: 0L
                if (mid != 0L) {
                    val tdId = if (entry.viaClient == false) mid shl 20 else mid
                    val bytes = TdTelegram.downloadMessageThumbnail(
                        entry.chatId ?: 0L, tdId
                    )
                    if (bytes != null) {
                        bitmap = BitmapFactory.decodeByteArray(
                            bytes, 0, bytes.size
                        )
                    }
                }
            } catch (e: Exception) {
            }
        }
        // 3) Sin imagen oficial: captura en el segundo configurado
        // (30 por defecto) descargando solo si es razonable.
        if (bitmap == null && entry.size in 1..80L * 1024 * 1024) {
            try {
                val file = downloadEntry(context, entry) { _, _ -> }
                bitmap = extractBitmap(
                    context,
                    TgUploadFile(file, entry.name, entry.mimeType, 0)
                )
            } catch (e: Exception) {
            }
        }
        val image = bitmap ?: return false
        TelegramIndex.load(context)
        val current = TelegramIndex.entries.firstOrNull { it.key == entry.key }
            ?: entry
        val covers = storeCovers(context, current, image)
        if (updateWdcat) {
            try {
                val client = useClient(context)
                if (client || TelegramSettings.botConfigured(context)) {
                    syncWdcat(context, client) { catalog ->
                        catalog.upsert(
                            Wdcat.entryFrom(current, covers.first, covers.second),
                            iso(System.currentTimeMillis() / 1000)
                        )
                    }
                }
            } catch (e: Exception) {
                TelegramIndex.recordError(
                    "Portada guardada en local; wdcat no actualizado: " +
                        "${e.message}"
                )
            }
        }
        return true
    }

    // «Completar portadas»: todas las fichas sin imagen de golpe,
    // con progreso; wdcat se actualiza una vez al final.
    fun completeCovers(
        context: Context, onProgress: (Int, Int) -> Unit
    ): Pair<Int, Int> {
        TelegramIndex.load(context)
        val missing = TelegramIndex.entries.filter {
            TelegramSettings.isActiveChannelEntry(context, it.chatId) &&
                TelegramIndex.previewFile(context, it) == null
        }
        var ok = 0
        var failed = 0
        val done = mutableListOf<TelegramEntry>()
        missing.forEachIndexed { index, entry ->
            onProgress(index, missing.size)
            if (fetchPreview(context, entry, updateWdcat = false)) {
                ok++
                done.add(entry)
            } else {
                failed++
            }
        }
        onProgress(missing.size, missing.size)
        if (done.isNotEmpty()) {
            try {
                val client = useClient(context)
                if (client || TelegramSettings.botConfigured(context)) {
                    // Una sola resubida con las portadas nuevas leídas
                    // de local (pequeña desde preview, normal guardada).
                    syncWdcat(context, client) { catalog ->
                        var next = catalog
                        for (entry in done) {
                            val old = next.entries
                                .firstOrNull { it.id == entry.key }
                            val normalFile =
                                TelegramIndex.coverNormalFile(context, entry)
                            val normal = normalFile?.readBytes()?.let {
                                Base64.encodeToString(it, Base64.NO_WRAP)
                            } ?: old?.coverNormal
                            val previewFile =
                                TelegramIndex.previewFile(context, entry)
                            val small = previewFile?.let { file ->
                                BitmapFactory.decodeFile(file.absolutePath)
                                    ?.let { webpBase64(it, 320, 70) }
                            } ?: old?.coverSmall
                            next = next.upsert(
                                Wdcat.entryFrom(entry, small, normal),
                                iso(System.currentTimeMillis() / 1000)
                            )
                        }
                        next
                    }
                }
            } catch (e: Exception) {
                TelegramIndex.recordError(
                    "Portadas completadas en local; wdcat no " +
                        "actualizado: ${e.message}"
                )
            }
        }
        return ok to failed
    }

    // Ruta WebDAV del wdcat del canal activo: el primer canal usa
    // wdcat.bin como siempre; los demás, wdcat-<chatId>.bin, para
    // que las copias de cada canal no se pisen.
    private fun wdcatWebdavTarget(context: Context): String {
        val url = TelegramSettings.wdcatWebdavUrl(context)
        val active = TelegramSettings.targetChatId(context)
        val first = TelegramSettings.savedChannels(context)
            .firstOrNull()?.chatId
        val fileName = if (active == 0L || active == first) {
            Wdcat.FILE_NAME
        } else {
            "wdcat-$active.bin"
        }
        return if (url.endsWith(Wdcat.FILE_NAME)) {
            url.removeSuffix(Wdcat.FILE_NAME) + fileName
        } else {
            url.trimEnd('/') + "/" + fileName
        }
    }

    // Copia wdcat.bin cifrado en WebDAV (PUT con Basic auth).
    private fun saveWdcatToWebdav(context: Context, bytes: ByteArray) {
        val url = TelegramSettings.wdcatWebdavUrl(context)
        if (url.isEmpty()) return
        try {
            val target = wdcatWebdavTarget(context)
            val conn = URL(target).openConnection() as HttpURLConnection
            conn.requestMethod = "PUT"
            conn.doOutput = true
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            val user = TelegramSettings.wdcatWebdavUser(context)
            if (user.isNotEmpty()) {
                val auth = Base64.encodeToString(
                    "$user:${TelegramSettings.wdcatWebdavPassword(context)}"
                        .toByteArray(Charsets.UTF_8),
                    Base64.NO_WRAP
                )
                conn.setRequestProperty("Authorization", "Basic $auth")
            }
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            if (code !in 200..299) {
                TelegramIndex.recordError(
                    "Copia wdcat en WebDAV rechazada (HTTP $code)"
                )
            }
            conn.disconnect()
        } catch (e: Exception) {
            TelegramIndex.recordError(
                "Copia wdcat en WebDAV no guardada: ${e.message}"
            )
        }
    }

    // Restaurar desde la copia WebDAV: fusiona el catálogo en local
    // y lo resube a Telegram (para cuando allí no aparece wdcat).
    fun restoreWdcatFromWebdav(context: Context): Int {
        val url = TelegramSettings.wdcatWebdavUrl(context)
        if (url.isEmpty()) throw Exception("Sin WebDAV de wdcat configurado")
        val target = wdcatWebdavTarget(context)
        val conn = URL(target).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        val user = TelegramSettings.wdcatWebdavUser(context)
        if (user.isNotEmpty()) {
            val auth = Base64.encodeToString(
                "$user:${TelegramSettings.wdcatWebdavPassword(context)}"
                    .toByteArray(Charsets.UTF_8),
                Base64.NO_WRAP
            )
            conn.setRequestProperty("Authorization", "Basic $auth")
        }
        val bytes = conn.inputStream.use { it.readBytes() }
        val code = conn.responseCode
        conn.disconnect()
        if (code !in 200..299) {
            throw Exception("WebDAV respondió HTTP $code al leer wdcat.bin")
        }
        val password = TelegramSettings.encryptionPassword(context)
        val catalog = Wdcat.decode(bytes, password)
        catalog.playlists.forEach {
            TelegramSettings.savePlaylistName(context, it.id, it.name)
        }
        var changed = 0
        for (ficha in catalog.entries) {
            val entry = Wdcat.toTelegramEntry(ficha)
            TelegramIndex.load(context)
            if (TelegramIndex.entries.none { it.key == entry.key }) {
                TelegramIndex.upsert(context, entry)
                changed++
            }
            ficha.coverNormal?.let { normal ->
                try {
                    TelegramIndex.saveCoverNormal(
                        context, entry, Base64.decode(normal, Base64.DEFAULT)
                    )
                } catch (e: Exception) {
                }
            }
            if (ficha.coverSmall != null &&
                TelegramIndex.previewFile(context, entry) == null
            ) {
                try {
                    val raw = Base64.decode(ficha.coverSmall, Base64.DEFAULT)
                    val bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size)
                    if (bitmap != null) storeCovers(context, entry, bitmap)
                } catch (e: Exception) {
                }
            }
        }
        // Resubir a Telegram si hay sesión/bot, para que vuelva a
        // existir wdcat.bin en el timeline.
        try {
            val client = useClient(context)
            if (client || TelegramSettings.botConfigured(context)) {
                syncWdcat(context, client) { current ->
                    var next = current.copy(
                        playlists = (current.playlists + catalog.playlists)
                            .distinctBy { it.id }
                    )
                    for (ficha in catalog.entries) {
                        if (next.entries.none { it.id == ficha.id }) {
                            next = next.upsert(
                                ficha, iso(System.currentTimeMillis() / 1000)
                            )
                        }
                    }
                    next
                }
            }
        } catch (e: Exception) {
            TelegramIndex.recordError(
                "wdcat restaurado en local; no resubido a Telegram: " +
                    "${e.message}"
            )
        }
        return changed
    }

    data class SyncOpenResult(val added: Int, val groups: Int)

    // «Sincronizar» en abierto: recorre el destino y cataloga en
    // wdcat los archivos SIN cifrar que ya estén y no estén
    // catalogados (por mensaje). No toca cifrados .bin, trozos
    // .partNNN ni el propio wdcat.bin. Con «la primera imagen es la
    // portada», una imagen agrupa todo lo que viene a continuación
    // (vídeo, audio, PDF, ebook, documentos…) hasta la siguiente
    // imagen-portada, compartiendo su portada.
    fun syncOpen(
        context: Context, coverFirst: Boolean,
        onProgress: (Int, Int) -> Unit
    ): SyncOpenResult {
        if (!useClient(context)) {
            throw Exception("Sesión de Telegram no iniciada: Ajustes → Telegram.")
        }
        val chatId = TelegramSettings.targetChatId(context)
            .takeIf { it != 0L }
            ?: try {
                TdTelegram.savedMessagesChatId()
            } catch (e: Exception) {
                0L
            }
        if (chatId == 0L) throw Exception("Sin destino de Telegram elegido")
        val all = mutableListOf<TelegramHistoryMessage>()
        val seen = mutableSetOf<Long>()
        var from = 0L
        for (page in 0 until 20) {
            val batch = TdTelegram.chatHistoryDocuments(chatId, from, 100)
            val fresh = batch.filter { seen.add(it.messageId) }
            if (fresh.isEmpty()) break
            all.addAll(fresh)
            from = batch.last().messageId
            if (batch.size < 100) break
        }
        val chronological = all.sortedBy { it.messageId }
        TelegramIndex.load(context)
        val knownIds = TelegramIndex.entries.flatMap { entry ->
            entry.parts.map { it.messageId } +
                listOfNotNull(entry.originalMessageId, entry.previewMessageId)
        }.toSet()
        val partPattern = Regex(".*\\.part\\d+$")
        var added = 0
        var groups = 0
        var groupId: String? = null
        var groupTitle: String? = null
        var groupCovers: Pair<String?, String?> = null to null
        val newEntries = mutableListOf<Pair<TelegramEntry, Pair<String?, String?>>>()
        chronological.forEachIndexed { index, msg ->
            onProgress(index, chronological.size)
            val name = msg.fileName
            val isImage = msg.isPhoto ||
                msg.mimeType.startsWith("image/") ||
                name.substringAfterLast('.', "").lowercase() in
                setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "heif")
            if (coverFirst && isImage &&
                name != Wdcat.FILE_NAME && !opaquePattern.matches(name)
            ) {
                // Nueva portada: abre grupo para lo que sigue.
                groupId = "grupo:$chatId:${msg.messageId}"
                groupTitle = msg.caption.lineSequence().firstOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: name.substringBeforeLast('.', name)
                        .takeIf { it.isNotBlank() }
                    ?: "Grupo ${iso(msg.date.toLong()).substring(0, 10)}"
                groups++
                groupCovers = try {
                    val bytes = if (msg.isPhoto) {
                        val path = TdTelegram.downloadMessageFile(
                            chatId, msg.messageId
                        )
                        File(path).readBytes()
                    } else if (msg.thumbFileId != 0) {
                        TdTelegram.downloadFileBytes(msg.thumbFileId)
                    } else {
                        null
                    }
                    val bitmap = bytes?.let {
                        BitmapFactory.decodeByteArray(it, 0, it.size)
                    }
                    if (bitmap != null) {
                        webpBase64(bitmap, 320, 70) to
                            webpBase64(bitmap, 720, 80)
                    } else {
                        null to null
                    }
                } catch (e: Exception) {
                    null to null
                }
            }
            val skip = name == Wdcat.FILE_NAME ||
                opaquePattern.matches(name) ||
                name.lowercase().endsWith(".bin") ||
                partPattern.matches(name.lowercase()) ||
                msg.messageId in knownIds ||
                newEntries.any { it.first.originalMessageId == msg.messageId }
            if (skip) return@forEachIndexed
            val title = msg.caption.lineSequence().firstOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: name.takeIf { it.isNotBlank() }
                ?: "Telegram ${iso(msg.date.toLong()).substring(0, 10)}"
            val entry = TelegramEntry(
                key = "tg:$chatId:${msg.messageId}",
                localId = "",
                name = title,
                date = iso(msg.date.toLong()),
                uploadedAt = iso(msg.date.toLong()),
                deviceId = "telegram",
                deviceName = "Telegram",
                encrypted = false,
                topicId = null,
                size = msg.fileSize,
                mimeType = msg.mimeType.takeIf { it.isNotEmpty() },
                originalMessageId = msg.messageId,
                originalFileId = null,
                originalFileUniqueId = null,
                previewMessageId = null,
                previewFileId = null,
                remoteName = name.takeIf { it.isNotEmpty() },
                chatId = chatId,
                chatTitle = TelegramSettings.targetChatTitle(context)
                    .takeIf { it.isNotEmpty() },
                thumbFile = null,
                viaClient = true,
                streaming = msg.mimeType.startsWith("video/") ||
                    msg.mimeType.startsWith("audio/"),
                artist = msg.artist,
                durationSec = msg.durationSec,
                groupId = if (coverFirst) groupId else null,
                groupTitle = if (coverFirst) groupTitle else null
            )
            // Portada: la del grupo si lo hay; si no, su miniatura.
            var covers: Pair<String?, String?> =
                if (coverFirst && groupId != null) groupCovers
                else null to null
            if (covers.first == null && msg.thumbFileId != 0) {
                try {
                    val bytes = TdTelegram.downloadFileBytes(msg.thumbFileId)
                    val bitmap = bytes?.let {
                        BitmapFactory.decodeByteArray(it, 0, it.size)
                    }
                    if (bitmap != null) {
                        covers = webpBase64(bitmap, 320, 70) to
                            webpBase64(bitmap, 720, 80)
                    }
                } catch (e: Exception) {
                }
            }
            if (covers.first != null) {
                try {
                    val raw = Base64.decode(covers.first, Base64.DEFAULT)
                    val bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size)
                    if (bitmap != null) storeCovers(context, entry, bitmap)
                } catch (e: Exception) {
                }
            }
            TelegramIndex.upsert(context, entry)
            newEntries.add(entry to covers)
            added++
        }
        onProgress(chronological.size, chronological.size)
        if (newEntries.isNotEmpty()) {
            // Una sola resubida de wdcat con todo lo añadido.
            syncWdcat(context, client = true) { catalog ->
                var next = catalog
                for ((entry, covers) in newEntries) {
                    val old = next.entries.firstOrNull { it.id == entry.key }
                    next = next.upsert(
                        Wdcat.entryFrom(
                            entry,
                            covers.first ?: old?.coverSmall,
                            covers.second ?: old?.coverNormal
                        ),
                        iso(System.currentTimeMillis() / 1000)
                    )
                }
                next
            }
        }
        return SyncOpenResult(added, if (coverFirst) groups else 0)
    }

    // «Descargar grupo»: directorio con el nombre del grupo en el
    // lugar de descarga, con la imagen de portada y todos los
    // archivos del grupo reconstruidos/descifrados.
    fun downloadGroup(
        context: Context, entry: TelegramEntry,
        onProgress: (Int, Int) -> Unit
    ): File {
        val groupId = entry.groupId
            ?: throw Exception("Esta ficha no pertenece a un grupo")
        TelegramIndex.load(context)
        val members = TelegramIndex.entries
            .filter { it.groupId == groupId }
            .sortedBy { it.uploadedAt }
        if (members.isEmpty()) throw Exception("Grupo sin archivos")
        val title = (entry.groupTitle ?: "grupo")
            .replace(Regex("[^A-Za-z0-9._ -]"), "_").trim()
            .ifEmpty { "grupo" }
        val downloads = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_DOWNLOADS
        )
        val base = if (downloads != null &&
            (downloads.exists() || downloads.mkdirs())
        ) {
            downloads
        } else {
            File(context.cacheDir, "telegram_open").apply { mkdirs() }
        }
        val dir = File(base, title).apply { mkdirs() }
        // Imagen de portada del grupo.
        val cover = TelegramIndex.coverNormalFile(context, members.first())
            ?: TelegramIndex.previewFile(context, members.first())
        if (cover != null) {
            try {
                cover.inputStream().use { input ->
                    File(dir, "portada.jpg").outputStream()
                        .use { input.copyTo(it) }
                }
            } catch (e: Exception) {
            }
        }
        members.forEachIndexed { index, member ->
            onProgress(index, members.size)
            val file = downloadEntry(context, member) { _, _ -> }
            val safe = member.name.ifEmpty { "archivo" }
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            var dest = File(dir, safe)
            var n = 1
            while (dest.exists() && dest.length() != member.size) {
                dest = File(dir, "${safe.substringBeforeLast('.')}-${n++}." +
                    safe.substringAfterLast('.', "bin"))
            }
            if (!dest.exists()) {
                file.inputStream().use { input ->
                    dest.outputStream().use { input.copyTo(it) }
                }
            }
        }
        onProgress(members.size, members.size)
        return dir
    }

    private fun normalizeThumb(bytes: ByteArray): ByteArray? {
        if (bytes.isEmpty()) return null
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }
}
