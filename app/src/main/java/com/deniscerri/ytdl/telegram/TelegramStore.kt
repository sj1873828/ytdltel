package com.deniscerri.ytdl.telegram

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom

// Ajustes de Telegram e índice local, con los mismos campos que el JSON
// de pho (telegram_db.dart) para que el histórico sea intercambiable.
// Los secretos viven en SecureStore; el resto en preferencias privadas.
// Las previews viven en almacenamiento interno privado, unidas a
// chat+mensaje: telegram_previews/tg_<chatId>_<messageId>.jpg.
object TelegramSettings {

    private fun prefs(context: Context) =
        context.getSharedPreferences("ytdltel_telegram", Context.MODE_PRIVATE)

    fun apiId(context: Context): String = SecureStore.get(context, "tg_api_id")
    fun apiHash(context: Context): String = SecureStore.get(context, "tg_api_hash")
    fun phone(context: Context): String = SecureStore.get(context, "tg_phone")
    fun botToken(context: Context): String = SecureStore.get(context, "tg_bot_token")
    fun encryptionPassword(context: Context): String =
        SecureStore.get(context, "encryption_password")

    fun saveClient(context: Context, apiId: String, apiHash: String, phone: String) {
        SecureStore.put(context, "tg_api_id", apiId.trim())
        SecureStore.put(context, "tg_api_hash", apiHash.trim())
        SecureStore.put(context, "tg_phone", normalizePhone(phone))
    }

    fun saveBot(context: Context, token: String, chatId: String, topicId: String) {
        SecureStore.put(context, "tg_bot_token", token.trim())
        prefs(context).edit()
            .putString("tg_bot_chat_id", chatId.trim())
            .putString("tg_topic_id", topicId.trim())
            .apply()
    }

    fun saveEncryptionPassword(context: Context, password: String) =
        SecureStore.put(context, "encryption_password", password)

    fun botChatId(context: Context): String =
        prefs(context).getString("tg_bot_chat_id", "") ?: ""

    fun topicId(context: Context): Long? =
        prefs(context).getString("tg_topic_id", "")?.toLongOrNull()

    // Canales de destino guardados (1.9.2.8): lista ordenada en
    // ajustes; el primero es el canal por defecto y el activo es
    // al que se sube y cuya galería/wdcat se muestra. El destino
    // único anterior pasa a ser el primer canal, sin perder nada.
    data class SavedChannel(val chatId: Long, val title: String)

    fun savedChannels(context: Context): List<SavedChannel> {
        val raw = prefs(context).getString("tg_saved_channels", "") ?: ""
        val list = mutableListOf<SavedChannel>()
        if (raw.isNotEmpty()) {
            try {
                val array = JSONArray(raw)
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val id = item.optLong("chatId", 0L)
                    if (id != 0L && list.none { it.chatId == id }) {
                        list.add(SavedChannel(id, item.optString("title")))
                    }
                }
            } catch (e: Exception) {
            }
        }
        if (list.isEmpty()) {
            val legacyId = prefs(context).getLong("tg_target_chat_id", 0L)
            if (legacyId != 0L) {
                list.add(
                    SavedChannel(
                        legacyId,
                        prefs(context)
                            .getString("tg_target_chat_title", "") ?: ""
                    )
                )
            }
        }
        return list
    }

    private fun storeChannels(context: Context, channels: List<SavedChannel>) {
        val array = JSONArray()
        channels.forEach {
            array.put(
                JSONObject().put("chatId", it.chatId).put("title", it.title)
            )
        }
        prefs(context).edit()
            .putString("tg_saved_channels", array.toString()).apply()
    }

    // Canal activo: el elegido en la pestaña Telegram; si no se ha
    // cambiado nada, el primero guardado (por defecto).
    fun targetChatId(context: Context): Long {
        val active = prefs(context).getLong("tg_target_chat_id", 0L)
        val channels = savedChannels(context)
        return when {
            channels.any { it.chatId == active } -> active
            channels.isNotEmpty() -> channels.first().chatId
            else -> active
        }
    }

    fun targetChatTitle(context: Context): String {
        val active = targetChatId(context)
        return savedChannels(context)
            .firstOrNull { it.chatId == active }?.title
            ?: prefs(context).getString("tg_target_chat_title", "") ?: ""
    }

    // Añade el canal a los guardados (si ya estaba, actualiza su
    // nombre) y lo deja activo: la primera selección desde
    // Telegram es la lenta; después cambiar es instantáneo.
    fun saveTarget(context: Context, chatId: Long, title: String) {
        if (chatId != 0L) {
            val channels = savedChannels(context).toMutableList()
            val index = channels.indexOfFirst { it.chatId == chatId }
            if (index >= 0) {
                channels[index] = SavedChannel(chatId, title)
            } else {
                channels.add(SavedChannel(chatId, title))
            }
            storeChannels(context, channels)
        }
        prefs(context).edit()
            .putLong("tg_target_chat_id", chatId)
            .putString("tg_target_chat_title", title)
            .apply()
    }

    // Quita un canal de los guardados (no borra nada en Telegram).
    // Si era el activo, pasa a activo el primero que quede.
    fun removeSavedChannel(context: Context, chatId: Long) {
        val channels = savedChannels(context)
            .filter { it.chatId != chatId }
        storeChannels(context, channels)
        if (prefs(context).getLong("tg_target_chat_id", 0L) == chatId) {
            val next = channels.firstOrNull()
            prefs(context).edit()
                .putLong("tg_target_chat_id", next?.chatId ?: 0L)
                .putString("tg_target_chat_title", next?.title ?: "")
                .apply()
        }
    }

    // Hace un canal el primero (por defecto) y lo deja activo.
    fun setDefaultChannel(context: Context, chatId: Long) {
        val channels = savedChannels(context).toMutableList()
        val index = channels.indexOfFirst { it.chatId == chatId }
        if (index < 0) return
        val channel = channels.removeAt(index)
        channels.add(0, channel)
        storeChannels(context, channels)
        saveTarget(context, channel.chatId, channel.title)
    }

    // ¿Pertenece una ficha al canal activo? Las fichas antiguas sin
    // chatId son del primer canal (o del chat del bot).
    fun isActiveChannelEntry(context: Context, chatId: Long?): Boolean {
        val active = targetChatId(context)
        if (active == 0L) return true
        if (chatId != null && chatId != 0L) return chatId == active
        val first = savedChannels(context).firstOrNull()?.chatId
        val bot = botChatId(context).toLongOrNull()
        return active == first || active == bot
    }

    // Segundo de captura para la preview si no hay imagen oficial
    // (1.9.2.8): por defecto 30, ya escrito en ajustes.
    fun previewSecond(context: Context): Int =
        prefs(context).getInt("tg_preview_second", 30).coerceIn(0, 86400)

    fun savePreviewSecond(context: Context, value: Int): Boolean {
        if (value !in 0..86400) return false
        prefs(context).edit().putInt("tg_preview_second", value).apply()
        return true
    }

    fun encryptByDefault(context: Context): Boolean =
        prefs(context).getBoolean("tg_encrypt", true)

    fun saveEncryptByDefault(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("tg_encrypt", value).apply()
    }

    // Tamaño de troceo al subir a Telegram, en MB (1 MB = 1048576
    // bytes): por defecto 1, ya preescrito en ajustes. Si el archivo
    // supera ese tamaño se sube partido en mensajes separados de ese
    // tamaño (el último puede ser menor); si no lo supera, un solo
    // archivo como siempre. Mínimo 1 y máximo 1900 (bajo el límite
    // de 2 GB de Telegram); un valor inválido vuelve a 1.
    fun chunkSizeMb(context: Context): Int =
        prefs(context).getInt("tg_chunk_mb", 1).coerceIn(1, 1900)

    fun saveChunkSizeMb(context: Context, value: Int): Boolean {
        if (value !in 1..1900) return false
        prefs(context).edit().putInt("tg_chunk_mb", value).apply()
        return true
    }

    // Fichas borradas en local cuyo borrado en wdcat aún no se pudo
    // subir (sin sesión, sin red…): se reintenta en la siguiente
    // sincronización del catálogo, para no resucitarlas al leerlo.
    // Borrados pendientes por canal («chatId|id»): al cambiar de
    // canal no se aplican al wdcat de otro. Los antiguos sin canal
    // se aplican al canal activo, como hasta ahora.
    private fun pendingRaw(context: Context): Set<String> =
        prefs(context).getStringSet("tg_wdcat_pending_deletes", emptySet())
            ?: emptySet()

    fun pendingWdcatDeletes(context: Context): Set<String> {
        val active = targetChatId(context)
        return pendingRaw(context).mapNotNull { item ->
            val sep = item.indexOf('|')
            if (sep < 0) {
                item
            } else if (item.substring(0, sep).toLongOrNull() == active) {
                item.substring(sep + 1)
            } else {
                null
            }
        }.toSet()
    }

    fun addPendingWdcatDelete(context: Context, id: String, chatId: Long) {
        val key = if (chatId != 0L) "$chatId|$id" else id
        prefs(context).edit().putStringSet(
            "tg_wdcat_pending_deletes", pendingRaw(context) + key
        ).apply()
    }

    fun clearPendingWdcatDeletes(context: Context) {
        val active = targetChatId(context)
        val rest = pendingRaw(context).filter { item ->
            val sep = item.indexOf('|')
            sep >= 0 && item.substring(0, sep).toLongOrNull() != active
        }.toSet()
        prefs(context).edit()
            .putStringSet("tg_wdcat_pending_deletes", rest).apply()
    }

    // Copia wdcat en WebDAV (1.9.2.7): si hay URL configurada, cada
    // actualización del catálogo guarda también el wdcat.bin cifrado
    // ahí; sin configurar, no molesta. Contraseña en SecureStore.
    fun wdcatWebdavUrl(context: Context): String =
        prefs(context).getString("tg_wdcat_webdav_url", "") ?: ""

    fun wdcatWebdavUser(context: Context): String =
        prefs(context).getString("tg_wdcat_webdav_user", "") ?: ""

    fun wdcatWebdavPassword(context: Context): String =
        SecureStore.get(context, "tg_wdcat_webdav_password")

    fun saveWdcatWebdav(
        context: Context, url: String, user: String, password: String
    ) {
        prefs(context).edit()
            .putString("tg_wdcat_webdav_url", url.trim())
            .putString("tg_wdcat_webdav_user", user.trim())
            .apply()
        SecureStore.put(context, "tg_wdcat_webdav_password", password)
    }

    // «La primera imagen es la portada» al sincronizar en abierto:
    // una imagen agrupa los archivos que vienen a continuación.
    fun coverFirstSync(context: Context): Boolean =
        prefs(context).getBoolean("tg_cover_first_sync", false)

    fun saveCoverFirstSync(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("tg_cover_first_sync", value).apply()
    }

    // Nombres de listas de reproducción cacheados en local (viven
    // en wdcat; esto permite pintarlas sin descargar el catálogo).
    // Nombres de listas por canal («chatId|id»): cada canal tiene
    // sus listas en su wdcat. Los antiguos sin canal son del
    // primer canal.
    private fun playlistNamesRaw(context: Context): JSONObject {
        val raw = prefs(context).getString("tg_playlist_names", "") ?: ""
        if (raw.isEmpty()) return JSONObject()
        return try {
            JSONObject(raw)
        } catch (e: Exception) {
            JSONObject()
        }
    }

    fun playlistNames(context: Context): Map<String, String> {
        val json = playlistNamesRaw(context)
        val active = targetChatId(context)
        val first = savedChannels(context).firstOrNull()?.chatId
        val result = mutableMapOf<String, String>()
        json.keys().forEach { key ->
            val sep = key.indexOf('|')
            if (sep < 0) {
                if (active == first || active == 0L) {
                    result[key] = json.optString(key)
                }
            } else if (key.substring(0, sep).toLongOrNull() == active) {
                result[key.substring(sep + 1)] = json.optString(key)
            }
        }
        return result
    }

    fun savePlaylistName(context: Context, id: String, name: String) {
        val json = playlistNamesRaw(context)
        json.put("${targetChatId(context)}|$id", name)
        prefs(context).edit()
            .putString("tg_playlist_names", json.toString()).apply()
    }

    fun removePlaylistName(context: Context, id: String) {
        val json = playlistNamesRaw(context)
        json.remove("${targetChatId(context)}|$id")
        json.remove(id)
        prefs(context).edit()
            .putString("tg_playlist_names", json.toString()).apply()
    }

    fun clientConfigured(context: Context): Boolean =
        apiId(context).isNotEmpty() && apiHash(context).isNotEmpty() &&
            phone(context).isNotEmpty()

    fun botConfigured(context: Context): Boolean =
        botToken(context).isNotEmpty() && botChatId(context).isNotEmpty()

    fun configured(context: Context): Boolean =
        clientConfigured(context) || botConfigured(context)

    fun deviceId(context: Context): String {
        val prefs = prefs(context)
        var id = prefs.getString("wd_device_id", "") ?: ""
        if (id.isEmpty()) {
            val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
            id = bytes.joinToString("") { "%02x".format(it) }
            prefs.edit().putString("wd_device_id", id).apply()
        }
        return id
    }

    fun deviceName(): String = Build.MODEL ?: "Android"

    // Como en pho: número español de 9 dígitos sin prefijo -> +34.
    fun normalizePhone(raw: String): String {
        val phone = raw.trim().replace(" ", "")
        if (phone.startsWith("+")) return phone
        val digits = phone.filter { it.isDigit() }
        return if (digits.length == 9) "+34$digits" else "+$digits"
    }

    fun opaqueName(): String {
        val bytes = ByteArray(12).also { SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) } + ".bin"
    }
}

// Un trozo de un archivo subido partido a Telegram: mensaje propio
// en el destino, en orden. size = bytes en claro de este trozo;
// remoteSize = bytes del archivo tal como está en Telegram (con
// cabecera/tags si va cifrado). format: "WDF2"/"WDF1" si va cifrado,
// null si va en claro (.partNNN).
data class TelegramPart(
    val messageId: Long,
    val fileId: String?,
    val fileUniqueId: String?,
    val remoteName: String,
    val size: Long,
    val remoteSize: Long,
    val format: String?
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("messageId", messageId)
        put("fileId", fileId ?: JSONObject.NULL)
        put("fileUniqueId", fileUniqueId ?: JSONObject.NULL)
        put("remoteName", remoteName)
        put("size", size)
        put("remoteSize", remoteSize)
        put("format", format ?: JSONObject.NULL)
    }

    companion object {
        fun fromJson(j: JSONObject): TelegramPart = TelegramPart(
            messageId = j.optLong("messageId"),
            fileId = if (j.isNull("fileId")) null
                else j.optString("fileId").takeIf { it.isNotEmpty() },
            fileUniqueId = if (j.isNull("fileUniqueId")) null
                else j.optString("fileUniqueId").takeIf { it.isNotEmpty() },
            remoteName = j.optString("remoteName"),
            size = j.optLong("size"),
            remoteSize = j.optLong("remoteSize"),
            format = if (j.isNull("format")) null
                else j.optString("format").takeIf { it.isNotEmpty() }
        )
    }
}

// Troceo real al subir: tamaños en claro de cada trozo y nombre en
// claro de cada parte. Con 1 MB y un archivo de 12 MB salen 12
// trozos; el último puede ser menor. Sin superar el tamaño, un solo
// trozo (se sube como hasta ahora, sin .part).
object TelegramChunking {
    const val MB: Long = 1024L * 1024L

    fun partSizes(totalBytes: Long, chunkMb: Int): List<Long> {
        val chunk = chunkMb.coerceIn(1, 1900) * MB
        if (totalBytes <= chunk) return listOf(totalBytes)
        val sizes = mutableListOf<Long>()
        var remaining = totalBytes
        while (remaining > chunk) {
            sizes.add(chunk)
            remaining -= chunk
        }
        if (remaining > 0) sizes.add(remaining)
        return sizes
    }

    // nombre.mp4.part001, nombre.mp4.part002… (ancho según el total).
    fun partName(originalName: String, index: Int, count: Int): String {
        val safe = originalName.ifEmpty { "archivo" }
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        val width = maxOf(3, count.toString().length)
        return safe + ".part" + (index + 1).toString().padStart(width, '0')
    }
}

data class TelegramEntry(
    val key: String,
    val localId: String,
    val name: String,
    val date: String,
    val uploadedAt: String,
    val deviceId: String,
    val deviceName: String,
    val encrypted: Boolean,
    val topicId: Long?,
    val size: Long,
    val mimeType: String?,
    val originalMessageId: Long?,
    val originalFileId: String?,
    val originalFileUniqueId: String?,
    val previewMessageId: Long?,
    val previewFileId: String?,
    val remoteName: String?,
    val chatId: Long?,
    val chatTitle: String?,
    val thumbFile: String?,
    val viaClient: Boolean?,
    val tags: String = "",
    val userText: String = "",
    // Formato de cifrado del original: "WDF2" (vídeo/audio nuevos,
    // reproducible en streaming), "WDF1" (resto y archivos antiguos) o
    // null si aún no se sabe (índices de wdFotos sin este campo: se
    // detecta por la cabecera al abrirlo). Son claves extra del JSON:
    // wdFotos las ignora al importar y la compatibilidad se mantiene.
    val format: String? = null,
    val streaming: Boolean = false,
    // Troceo real (1.9.2.5): si el archivo se subió partido, la lista
    // de trozos en orden y el tamaño de troceo usado en MB. Vacía en
    // archivos de un solo mensaje (también los antiguos WDF1/WDF2).
    // Claves extra del JSON: wdFotos las ignora al importar.
    val parts: List<TelegramPart> = emptyList(),
    val partSizeMb: Int? = null,
    // Artista y duración si constan en los metadatos del archivo:
    // viajan en la ficha wdcat para que otra app los muestre.
    val artist: String? = null,
    val durationSec: Long? = null,
    // 1.9.2.7: favorito, posición para continuar viendo, listas de
    // reproducción a las que pertenece y grupo de portada (álbum,
    // serie, libro…) del sincronizar en abierto. Claves extra del
    // JSON y de la ficha wdcat; wdFotos las ignora.
    val favorite: Boolean = false,
    val positionSec: Long = 0,
    val playlists: List<String> = emptyList(),
    val groupId: String? = null,
    val groupTitle: String? = null
) {
    val isMultipart: Boolean get() = parts.size > 1

    // En streaming sin descargar entero: WDF2 cifrado por bloques de
    // 1 MiB, o en claro por rangos de 1 MiB de TDLib. El WDF1 antiguo
    // no, porque es un solo bloque GCM.
    val isStreamable: Boolean
        get() = (isVideo || isAudio) &&
            (isMultipart || !encrypted || format == "WDF2" || streaming)

    val isVideo: Boolean
        get() = (mimeType ?: "").startsWith("video/") ||
            name.lowercase().let {
                it.endsWith(".mp4") || it.endsWith(".mov") || it.endsWith(".mkv") ||
                    it.endsWith(".webm") || it.endsWith(".avi") || it.endsWith(".m4v") ||
                    it.endsWith(".3gp") || it.endsWith(".3g2") || it.endsWith(".ts") ||
                    it.endsWith(".m2ts") || it.endsWith(".mts") || it.endsWith(".mpg") ||
                    it.endsWith(".mpeg") || it.endsWith(".wmv") || it.endsWith(".flv") ||
                    it.endsWith(".ogv") || it.endsWith(".f4v") || it.endsWith(".vob") ||
                    it.endsWith(".asf") || it.endsWith(".rm") || it.endsWith(".rmvb") ||
                    it.endsWith(".divx")
            }

    val isImage: Boolean
        get() = (mimeType ?: "").startsWith("image/") ||
            name.lowercase().let {
                it.endsWith(".jpg") || it.endsWith(".jpeg") || it.endsWith(".png") ||
                    it.endsWith(".webp") || it.endsWith(".gif") || it.endsWith(".heic")
            }

    val isAudio: Boolean
        get() = (mimeType ?: "").startsWith("audio/") ||
            name.lowercase().let {
                it.endsWith(".mp3") || it.endsWith(".m4a") || it.endsWith(".opus") ||
                    it.endsWith(".ogg") || it.endsWith(".oga") || it.endsWith(".wav") ||
                    it.endsWith(".flac") || it.endsWith(".aac") || it.endsWith(".mka") ||
                    it.endsWith(".wma") || it.endsWith(".aif") || it.endsWith(".aiff") ||
                    it.endsWith(".amr") || it.endsWith(".awb")
            }

    val fingerprint: String get() = "$name|$date|$size"

    val previewFileName: String
        get() {
            val mid = originalMessageId
            return if (mid != null && mid != 0L) "tg_${chatId ?: 0}_$mid.jpg"
            else "tg_${key.hashCode().toUInt().toString(16)}.jpg"
        }

    fun toJson(): JSONObject = JSONObject().apply {
        put("key", key)
        put("localId", localId)
        put("name", name)
        put("date", date)
        put("uploadedAt", uploadedAt)
        put("deviceId", deviceId)
        put("deviceName", deviceName)
        put("encrypted", encrypted)
        put("topicId", topicId ?: JSONObject.NULL)
        put("size", size)
        put("mimeType", mimeType ?: JSONObject.NULL)
        put("originalMessageId", originalMessageId ?: JSONObject.NULL)
        put("originalFileId", originalFileId ?: JSONObject.NULL)
        put("originalFileUniqueId", originalFileUniqueId ?: JSONObject.NULL)
        put("previewMessageId", previewMessageId ?: JSONObject.NULL)
        put("previewFileId", previewFileId ?: JSONObject.NULL)
        put("remoteName", remoteName ?: JSONObject.NULL)
        put("chatId", chatId ?: JSONObject.NULL)
        put("chatTitle", chatTitle ?: JSONObject.NULL)
        put("thumbFile", thumbFile ?: JSONObject.NULL)
        put("viaClient", viaClient ?: JSONObject.NULL)
        put("tags", tags)
        put("userText", userText)
        put("format", format ?: JSONObject.NULL)
        put("streaming", streaming)
        put("parts", JSONArray().apply { parts.forEach { put(it.toJson()) } })
        put("partSizeMb", partSizeMb ?: JSONObject.NULL)
        put("artist", artist ?: JSONObject.NULL)
        put("durationSec", durationSec ?: JSONObject.NULL)
        put("favorite", favorite)
        put("positionSec", positionSec)
        put("playlists", JSONArray(playlists))
        put("groupId", groupId ?: JSONObject.NULL)
        put("groupTitle", groupTitle ?: JSONObject.NULL)
    }

    companion object {
        fun fromJson(j: JSONObject): TelegramEntry {
            fun longOrNull(name: String): Long? =
                if (j.isNull(name)) null else j.optLong(name).takeIf { j.has(name) }
            fun stringOrNull(name: String): String? =
                if (j.isNull(name)) null else j.optString(name).takeIf { it.isNotEmpty() }
            return TelegramEntry(
                key = j.optString("key"),
                localId = j.optString("localId"),
                name = j.optString("name"),
                date = j.optString("date"),
                uploadedAt = j.optString("uploadedAt"),
                deviceId = j.optString("deviceId"),
                deviceName = j.optString("deviceName"),
                encrypted = j.optBoolean("encrypted"),
                topicId = longOrNull("topicId"),
                size = j.optLong("size"),
                mimeType = stringOrNull("mimeType"),
                originalMessageId = longOrNull("originalMessageId"),
                originalFileId = stringOrNull("originalFileId"),
                originalFileUniqueId = stringOrNull("originalFileUniqueId"),
                previewMessageId = longOrNull("previewMessageId"),
                previewFileId = stringOrNull("previewFileId"),
                remoteName = stringOrNull("remoteName"),
                chatId = longOrNull("chatId"),
                chatTitle = stringOrNull("chatTitle"),
                thumbFile = stringOrNull("thumbFile"),
                viaClient = if (j.isNull("viaClient")) null else j.optBoolean("viaClient"),
                tags = j.optString("tags"),
                userText = j.optString("userText"),
                format = stringOrNull("format"),
                streaming = j.optBoolean("streaming"),
                parts = (j.optJSONArray("parts")?.let { array ->
                    (0 until array.length()).map {
                        TelegramPart.fromJson(array.getJSONObject(it))
                    }
                } ?: emptyList()),
                partSizeMb = if (j.isNull("partSizeMb")) null
                    else j.optInt("partSizeMb").takeIf { it > 0 },
                artist = stringOrNull("artist"),
                durationSec = longOrNull("durationSec"),
                favorite = j.optBoolean("favorite"),
                positionSec = j.optLong("positionSec"),
                playlists = (j.optJSONArray("playlists")?.let { array ->
                    (0 until array.length()).map { array.optString(it) }
                        .filter { it.isNotEmpty() }
                } ?: emptyList()),
                groupId = stringOrNull("groupId"),
                groupTitle = stringOrNull("groupTitle")
            )
        }
    }
}

object TelegramIndex {

    @Volatile
    var entries: List<TelegramEntry> = emptyList()
        private set

    @Volatile
    var lastError: String = ""

    fun recordError(message: String) {
        lastError = message
    }

    private fun indexFile(context: Context): File =
        File(context.filesDir, "telegram_index.json")

    fun previewsDir(context: Context): File =
        File(context.filesDir, "telegram_previews").apply { mkdirs() }

    @Synchronized
    fun load(context: Context): List<TelegramEntry> {
        val file = indexFile(context)
        entries = if (!file.exists()) {
            emptyList()
        } else {
            try {
                val root = JSONObject(file.readText())
                val array = root.optJSONArray("entries") ?: JSONArray()
                (0 until array.length()).map { TelegramEntry.fromJson(array.getJSONObject(it)) }
                    .sortedByDescending { it.uploadedAt }
            } catch (e: Exception) {
                recordError("Índice de Telegram ilegible: ${e.message}")
                emptyList()
            }
        }
        return entries
    }

    @Synchronized
    private fun save(context: Context) {
        val array = JSONArray()
        entries.forEach { array.put(it.toJson()) }
        val root = JSONObject().put("entries", array)
        val tmp = File(context.filesDir, "telegram_index.json.tmp")
        tmp.writeText(root.toString())
        tmp.renameTo(indexFile(context))
    }

    @Synchronized
    fun upsert(context: Context, entry: TelegramEntry) {
        load(context)
        entries = (entries.filter { it.key != entry.key } + entry)
            .sortedByDescending { it.uploadedAt }
        save(context)
    }

    // Reconstrucción: rellena sin duplicar ni pisar datos conocidos
    // (nombre real, fecha de la foto). Devuelve true si cambió algo.
    @Synchronized
    fun upsertReconstructed(context: Context, entry: TelegramEntry): Boolean {
        load(context)
        val existing = entries.firstOrNull { it.key == entry.key }
        val merged = if (existing == null) {
            entry
        } else {
            existing.copy(
                previewMessageId = existing.previewMessageId ?: entry.previewMessageId,
                remoteName = existing.remoteName ?: entry.remoteName,
                chatId = existing.chatId ?: entry.chatId,
                chatTitle = existing.chatTitle ?: entry.chatTitle,
                thumbFile = existing.thumbFile ?: entry.thumbFile,
                viaClient = existing.viaClient ?: entry.viaClient,
                // La cabecera leída al reconstruir manda sobre lo que
                // se suponía: formato, streaming, cifrado y tamaño real.
                format = entry.format ?: existing.format,
                streaming = entry.streaming || existing.streaming,
                encrypted = if (entry.format != null) entry.encrypted
                else existing.encrypted,
                size = if (entry.format != null) entry.size else existing.size,
                parts = existing.parts,
                partSizeMb = existing.partSizeMb
            )
        }
        if (merged == existing) return false
        entries = (entries.filter { it.key != entry.key } + merged)
            .sortedByDescending { it.uploadedAt }
        save(context)
        return true
    }

    @Synchronized
    fun remove(context: Context, key: String) {
        load(context)
        val entry = entries.firstOrNull { it.key == key }
        entries = entries.filter { it.key != key }
        save(context)
        if (entry != null) {
            try { previewFile(context, entry)?.delete() } catch (e: Exception) { }
            try { coverNormalFile(context, entry)?.delete() } catch (e: Exception) { }
        }
    }

    @Synchronized
    fun replaceAll(context: Context, newEntries: List<TelegramEntry>) {
        entries = newEntries.sortedByDescending { it.uploadedAt }
        save(context)
    }

    fun containsFingerprint(fingerprint: String): Boolean =
        entries.any { it.fingerprint == fingerprint }

    fun previewFile(context: Context, entry: TelegramEntry): File? {
        val name = entry.thumbFile ?: entry.previewFileName
        val file = File(previewsDir(context), name)
        return if (file.exists() && file.length() > 0) file else null
    }

    fun savePreview(
        context: Context, chatId: Long, messageId: Long, jpeg: ByteArray
    ): String {
        val name = "tg_${chatId}_$messageId.jpg"
        File(previewsDir(context), name).writeBytes(jpeg)
        return name
    }

    // Portada normal (~720 px) de la ficha wdcat, guardada en local
    // para el modo Tarjeta (previsualización a todo el ancho). La
    // pequeña sigue siendo la preview de Lista/Galería.
    private fun coverNormalName(entry: TelegramEntry): String =
        "tg_cover_${entry.key.hashCode().toUInt().toString(16)}.webp"

    fun coverNormalFile(context: Context, entry: TelegramEntry): File? {
        val file = File(previewsDir(context), coverNormalName(entry))
        return if (file.exists() && file.length() > 0) file else null
    }

    fun saveCoverNormal(context: Context, entry: TelegramEntry, bytes: ByteArray) {
        if (bytes.isEmpty()) return
        try {
            File(previewsDir(context), coverNormalName(entry)).writeBytes(bytes)
        } catch (e: Exception) {
        }
    }

    @Synchronized
    fun updateTags(context: Context, key: String, tags: String, userText: String) {
        load(context)
        entries = entries.map {
            if (it.key == key) it.copy(tags = tags, userText = userText) else it
        }
        save(context)
    }

    fun countLocalPreviews(context: Context): Int =
        entries.count { previewFile(context, it) != null }
}
