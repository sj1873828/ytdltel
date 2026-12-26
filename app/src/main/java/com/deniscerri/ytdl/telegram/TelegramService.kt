package com.deniscerri.ytdl.telegram

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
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
    val errors: MutableList<String> = mutableListOf()
)

// Subida a Telegram como en wdFotos: cuenta cliente (TDLib, hasta
// 2 GB) si la sesión está lista y, si no, Bot API (50 MB). Todo como
// documento con nombre opaco <24 hex>.bin y sin texto en el pie, la
// preview pequeña primero y el original después; cifrado por defecto
// (WDF2 en vídeo y audio nuevos cifrados, troceados en bloques de
// 1 MiB para poder reproducirlos en streaming; WDF1 en imágenes y
// previews, como hasta ahora; vídeo/audio sin cifrar se reproduce
// igual en streaming pidiendo a TDLib rangos de 1 MiB) y
// registro en el índice local unido a chat+mensaje con su preview
// interna y el formato/streaming marcados. Un fallo de preview nunca
// aborta la subida.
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
        val maxBytes = if (client) TdTelegram.MAX_FILE_BYTES else MAX_BOT_BYTES
        if (item.sizeBytes > maxBytes) {
            throw Exception("archivo mayor de ${if (client) "2 GB" else "50 MB (bot)"}")
        }
        val cacheDir = File(context.cacheDir, "telegram_upload").apply { mkdirs() }
        val remoteName = TelegramSettings.opaqueName()
        val previewRemoteName = TelegramSettings.opaqueName()
        val originalFile = File(cacheDir, remoteName)
        val previewFile = File(cacheDir, previewRemoteName)
        var previewSent: TelegramSent? = null
        var previewJpeg: ByteArray? = null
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
                } catch (e: Exception) {
                    TelegramIndex.recordError(
                        "Preview de «${item.name}» no subida: ${e.message}"
                    )
                    previewSent = null
                }
            }
            // 2) Original como documento opaco. Vídeo y audio nuevos
            // cifrados van troceados en WDF2 (bloques de 1 MiB,
            // streaming con seek); sin cifrar se suben en claro y se
            // reproducen en streaming por rangos de 1 MiB de TDLib,
            // sin descargar el archivo entero. El resto sigue en
            // WDF1 como en wdFotos.
            val media = isVideoOrAudio(item)
            val useWdf2 = encrypt && media
            if (!item.file.isFile) throw Exception("archivo local no disponible")
            val input = item.file.inputStream()
            var copied = 0L
            input.use { stream ->
                originalFile.outputStream().use { out ->
                    if (useWdf2) {
                        val counting = CountingInputStream(stream) { copied += it }
                        WdfCrypto.encryptStreamV2(
                            counting, out, password, item.sizeBytes
                        )
                    } else if (encrypt) {
                        // Se cuenta lo leído envolviendo el flujo.
                        val counting = CountingInputStream(stream) { copied += it }
                        WdfCrypto.encryptStream(counting, out, password)
                    } else {
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            val n = stream.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            copied += n
                        }
                    }
                }
            }
            if (item.sizeBytes > 0 && copied != item.sizeBytes) {
                throw Exception(
                    "el archivo leído ($copied bytes) no coincide con el " +
                        "seleccionado (${item.sizeBytes} bytes); no se sube"
                )
            }
            if (originalFile.length() > maxBytes) {
                throw Exception("archivo mayor de ${if (client) "2 GB" else "50 MB (bot)"}")
            }
            val sent = if (client) {
                TdTelegram.sendDocument(
                    context, originalFile,
                    TelegramSettings.targetChatId(context),
                    TelegramSettings.topicId(context)
                )
            } else {
                botSendDocument(context, originalFile, remoteName)
            }
            // 3) Registro en el índice aunque la preview fallara.
            val chatId = if (client) sent.chatId else null
            val thumbFile = if (previewJpeg != null && chatId != null) {
                try {
                    TelegramIndex.savePreview(context, chatId, sent.messageId, previewJpeg)
                } catch (e: Exception) {
                    null
                }
            } else {
                null
            }
            TelegramIndex.upsert(
                context,
                TelegramEntry(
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
                    originalMessageId = sent.messageId,
                    originalFileId = sent.fileId,
                    originalFileUniqueId = sent.fileUniqueId,
                    previewMessageId = previewSent?.messageId,
                    previewFileId = previewSent?.fileId,
                    remoteName = remoteName,
                    chatId = chatId,
                    chatTitle = TelegramSettings.targetChatTitle(context)
                        .takeIf { it.isNotEmpty() },
                    thumbFile = thumbFile,
                    viaClient = client,
                    format = when {
                        useWdf2 -> "WDF2"
                        encrypt -> "WDF1"
                        else -> null
                    },
                    streaming = media
                )
            )
            return true
        } finally {
            originalFile.delete()
            previewFile.delete()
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

    // Preview JPEG pequeña (320 px) del propio archivo seleccionado:
    // imagen decodificada con muestreo o fotograma del vídeo. El audio
    // no lleva preview.
    private fun makePreview(context: Context, item: TgUploadFile): ByteArray? {
        return try {
            val mime = item.mimeType ?: ""
            val bitmap: Bitmap? = when {
                mime.startsWith("image/") -> {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(item.file.absolutePath, bounds)
                    var sample = 1
                    while (bounds.outWidth / (sample * 2) >= 320 &&
                        bounds.outHeight / (sample * 2) >= 320) sample *= 2
                    BitmapFactory.decodeFile(
                        item.file.absolutePath,
                        BitmapFactory.Options().apply { inSampleSize = sample }
                    )
                }
                mime.startsWith("video/") -> {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(item.file.absolutePath)
                        retriever.getFrameAtTime(0)
                    } finally {
                        retriever.release()
                    }
                }
                else -> null
            }
            bitmap ?: return null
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

    // Borrado de una entrada como en pho: mensaje original y preview,
    // por la vía que la subió primero y la otra de respaldo (ids del
    // bot convertidos <<20 para TDLib). La entrada local se retira
    // siempre; devuelve false si Telegram no confirmó el borrado.
    fun deleteEntry(context: Context, entry: TelegramEntry): Boolean {
        val chatId = entry.chatId ?: TelegramSettings.botChatId(context)
            .toLongOrNull() ?: 0L
        val ids = listOfNotNull(entry.originalMessageId, entry.previewMessageId)
            .filter { it != 0L }
        var confirmed = ids.isEmpty()
        if (ids.isNotEmpty() && chatId != 0L) {
            val fromBot = entry.viaClient == false ||
                (entry.viaClient == null && entry.chatTitle == null)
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
            confirmed = if (fromBot) {
                viaBot() || viaClient(shift = true) || viaClient(shift = false)
            } else {
                viaClient(shift = false) || viaBot()
            }
        }
        TelegramIndex.remove(context, entry.key)
        return confirmed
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
        val path = TdTelegram.downloadMessageFile(
            entry.chatId ?: 0L, tdMessageId, onProgress
        )
        val downloaded = File(path)
        if (!downloaded.isFile || downloaded.length() == 0L) {
            throw Exception("Telegram: el archivo descargado no está en el dispositivo; inténtalo de nuevo.")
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
        val messageId = entry.originalMessageId
            ?: throw Exception("La entrada no tiene mensaje de Telegram.")
        val tdMessageId = if (entry.viaClient == false) messageId shl 20 else messageId
        val chatId = entry.chatId ?: TelegramSettings.botChatId(context)
            .toLongOrNull() ?: 0L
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

    // Marca una entrada en claro como reproducible en streaming por
    // rangos de 1 MiB, corrigiendo el índice si venía de otro sitio.
    private fun markPlainStreaming(context: Context, entry: TelegramEntry) {
        try {
            TelegramIndex.load(context)
            val current = TelegramIndex.entries.firstOrNull { it.key == entry.key }
                ?: return
            if (current.encrypted || current.format != null ||
                !current.streaming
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
        TelegramIndex.load(context)
        val chats = linkedSetOf<Long>()
        val target = TelegramSettings.targetChatId(context)
        if (target != 0L) chats.add(target)
        TelegramSettings.botChatId(context).toLongOrNull()?.let {
            if (it != 0L) chats.add(it)
        }
        TelegramIndex.entries.forEach { entry ->
            entry.chatId?.let { if (it != 0L) chats.add(it) }
        }
        try {
            chats.add(TdTelegram.savedMessagesChatId())
        } catch (e: Exception) {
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
            val candidates = all
                .filter { it.isPhoto || opaquePattern.matches(it.fileName) }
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
        return changed
    }

    private fun normalizeThumb(bytes: ByteArray): ByteArray? {
        if (bytes.isEmpty()) return null
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }
}
