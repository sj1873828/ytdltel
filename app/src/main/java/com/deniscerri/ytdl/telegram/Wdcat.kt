package com.deniscerri.ytdl.telegram

import org.json.JSONArray
import org.json.JSONObject

// wdcat.bin (1.9.2.6): catálogo neutro y cifrado que vive en el
// propio destino de Telegram, para que cualquier aplicación de Ángel
// (ytdltel, videotel u otra) sepa qué son los trozos .bin del canal
// sin depender del índice local de un teléfono concreto.
//
// Contenedor: cabecera de reconocimiento en claro «WDCAT» + 1 byte
// de versión de formato (1) + 2 bytes de reserva a cero, seguida del
// catálogo JSON cifrado en WDF1 con la misma contraseña y sistema
// que los archivos (PBKDF2-HMAC-SHA256 120.000 iteraciones,
// AES-256-GCM). La cabecera solo dice «esto es un wdcat»; títulos,
// portadas y trozos van cifrados dentro. Nombre visible en el
// destino: exactamente «wdcat.bin». Debe quedar una sola versión
// vigente: al actualizar se sube la nueva y se borra la anterior; si
// quedaran varias, manda la de mayor «revision» interna (y, a igual
// revisión, la más reciente).
//
// Catálogo JSON: {format:"wdcat", version:1, revision:N,
// updatedAt:ISO, entries:[ficha…]}. Ficha: id estable, title,
// artist, type (video/audio/image/other), durationSec, size,
// uploadedAt, encrypted, chunkMb, mimeType, chatId, viaClient,
// format, streaming, originalMessageId, previewMessageId, tags,
// userText, parts (lista ordenada: messageId, fileId, fileUniqueId,
// remoteName, size, remoteSize, format) y portadas embebidas en
// base64: coverSmall (WebP ~320 px, galería) y coverNormal (WebP
// ~720 px, detalle). Sin portada, ambos null. 1.9.2.7 añade a la
// ficha: favorite, positionSec (continuar viendo), playlists
// (ids de lista), groupId/groupTitle (grupo de portada del
// sincronizar en abierto: álbum, serie, libro…) y al catálogo
// playlists:[{id,name,entryIds}] («Favoritos» es la lista
// especial del campo favorite, no necesita entrada propia).
//
// Autor: Ángel
data class WdcatEntry(
    val id: String,
    val title: String,
    val artist: String? = null,
    val type: String = "other",
    val durationSec: Long? = null,
    val size: Long = 0,
    val uploadedAt: String = "",
    val encrypted: Boolean = true,
    val chunkMb: Int? = null,
    val mimeType: String? = null,
    val chatId: Long? = null,
    val viaClient: Boolean? = null,
    val format: String? = null,
    val streaming: Boolean = false,
    val originalMessageId: Long? = null,
    val previewMessageId: Long? = null,
    val tags: String = "",
    val userText: String = "",
    val parts: List<TelegramPart> = emptyList(),
    val coverSmall: String? = null,
    val coverNormal: String? = null,
    val favorite: Boolean = false,
    val positionSec: Long = 0,
    val playlists: List<String> = emptyList(),
    val groupId: String? = null,
    val groupTitle: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("artist", artist ?: JSONObject.NULL)
        put("type", type)
        put("durationSec", durationSec ?: JSONObject.NULL)
        put("size", size)
        put("uploadedAt", uploadedAt)
        put("encrypted", encrypted)
        put("chunkMb", chunkMb ?: JSONObject.NULL)
        put("mimeType", mimeType ?: JSONObject.NULL)
        put("chatId", chatId ?: JSONObject.NULL)
        put("viaClient", viaClient ?: JSONObject.NULL)
        put("format", format ?: JSONObject.NULL)
        put("streaming", streaming)
        put("originalMessageId", originalMessageId ?: JSONObject.NULL)
        put("previewMessageId", previewMessageId ?: JSONObject.NULL)
        put("tags", tags)
        put("userText", userText)
        put("parts", JSONArray().apply { parts.forEach { put(it.toJson()) } })
        put("coverSmall", coverSmall ?: JSONObject.NULL)
        put("coverNormal", coverNormal ?: JSONObject.NULL)
        put("favorite", favorite)
        put("positionSec", positionSec)
        put("playlists", JSONArray(playlists))
        put("groupId", groupId ?: JSONObject.NULL)
        put("groupTitle", groupTitle ?: JSONObject.NULL)
    }

    companion object {
        fun fromJson(j: JSONObject): WdcatEntry {
            fun longOrNull(name: String): Long? =
                if (j.isNull(name)) null else j.optLong(name).takeIf { j.has(name) }
            fun stringOrNull(name: String): String? =
                if (j.isNull(name)) null else j.optString(name).takeIf { it.isNotEmpty() }
            return WdcatEntry(
                id = j.optString("id"),
                title = j.optString("title"),
                artist = stringOrNull("artist"),
                type = j.optString("type", "other"),
                durationSec = longOrNull("durationSec"),
                size = j.optLong("size"),
                uploadedAt = j.optString("uploadedAt"),
                encrypted = j.optBoolean("encrypted", true),
                chunkMb = if (j.isNull("chunkMb")) null
                    else j.optInt("chunkMb").takeIf { it > 0 },
                mimeType = stringOrNull("mimeType"),
                chatId = longOrNull("chatId"),
                viaClient = if (j.isNull("viaClient")) null
                    else j.optBoolean("viaClient"),
                format = stringOrNull("format"),
                streaming = j.optBoolean("streaming"),
                originalMessageId = longOrNull("originalMessageId"),
                previewMessageId = longOrNull("previewMessageId"),
                tags = j.optString("tags"),
                userText = j.optString("userText"),
                parts = (j.optJSONArray("parts")?.let { array ->
                    (0 until array.length()).map {
                        TelegramPart.fromJson(array.getJSONObject(it))
                    }
                } ?: emptyList()),
                coverSmall = stringOrNull("coverSmall"),
                coverNormal = stringOrNull("coverNormal"),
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

// Lista de reproducción del catálogo: nombre visible y fichas en
// orden. «Favoritos» no va aquí: es el campo favorite de la ficha.
data class WdcatPlaylist(
    val id: String,
    val name: String,
    val entryIds: List<String> = emptyList()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("entryIds", JSONArray(entryIds))
    }

    companion object {
        fun fromJson(j: JSONObject): WdcatPlaylist = WdcatPlaylist(
            id = j.optString("id"),
            name = j.optString("name"),
            entryIds = (j.optJSONArray("entryIds")?.let { array ->
                (0 until array.length()).map { array.optString(it) }
                    .filter { it.isNotEmpty() }
            } ?: emptyList())
        )
    }
}

data class WdcatCatalog(
    val revision: Long = 0,
    val updatedAt: String = "",
    val entries: List<WdcatEntry> = emptyList(),
    val playlists: List<WdcatPlaylist> = emptyList()
) {
    // Añade o sustituye la ficha por id, sin duplicar; la revisión
    // sube en cada cambio para resolver versiones repetidas.
    fun upsert(entry: WdcatEntry, nowIso: String): WdcatCatalog = copy(
        revision = revision + 1,
        updatedAt = nowIso,
        entries = (entries.filter { it.id != entry.id } + entry)
            .sortedByDescending { it.uploadedAt }
    )

    fun remove(id: String, nowIso: String): WdcatCatalog =
        if (entries.none { it.id == id }) this else copy(
            revision = revision + 1,
            updatedAt = nowIso,
            entries = entries.filter { it.id != id }
        )

    fun toJson(): JSONObject = JSONObject().apply {
        put("format", "wdcat")
        put("version", Wdcat.FORMAT_VERSION)
        put("revision", revision)
        put("updatedAt", updatedAt)
        put("entries", JSONArray().apply { entries.forEach { put(it.toJson()) } })
        put("playlists", JSONArray().apply {
            playlists.forEach { put(it.toJson()) }
        })
    }

    companion object {
        fun fromJson(j: JSONObject): WdcatCatalog {
            require(j.optString("format") == "wdcat") { "no es un wdcat" }
            val array = j.optJSONArray("entries") ?: JSONArray()
            val lists = j.optJSONArray("playlists") ?: JSONArray()
            return WdcatCatalog(
                revision = j.optLong("revision"),
                updatedAt = j.optString("updatedAt"),
                entries = (0 until array.length())
                    .map { WdcatEntry.fromJson(array.getJSONObject(it)) }
                    .filter { it.id.isNotEmpty() },
                playlists = (0 until lists.length())
                    .map { WdcatPlaylist.fromJson(lists.getJSONObject(it)) }
                    .filter { it.id.isNotEmpty() }
            )
        }

        // Entre varias versiones en el timeline manda la de mayor
        // revisión; a igual revisión, la de updatedAt más reciente.
        fun newest(catalogs: List<WdcatCatalog>): WdcatCatalog? =
            catalogs.maxWithOrNull(
                compareBy<WdcatCatalog> { it.revision }.thenBy { it.updatedAt }
            )
    }
}

object Wdcat {
    const val FILE_NAME = "wdcat.bin"
    const val FORMAT_VERSION = 1
    private val MAGIC = "WDCAT".toByteArray(Charsets.UTF_8)
    private const val HEADER_SIZE = 8

    fun isWdcat(head: ByteArray): Boolean =
        head.size >= HEADER_SIZE &&
            MAGIC.indices.all { head[it] == MAGIC[it] } &&
            head[5].toInt() == FORMAT_VERSION

    fun encode(catalog: WdcatCatalog, password: String): ByteArray {
        require(password.isNotEmpty()) { "wdcat sin contraseña de cifrado" }
        val header = ByteArray(HEADER_SIZE)
        MAGIC.copyInto(header, 0)
        header[5] = FORMAT_VERSION.toByte()
        val body = WdfCrypto.encryptBytes(
            catalog.toJson().toString().toByteArray(Charsets.UTF_8), password
        )
        return header + body
    }

    fun decode(data: ByteArray, password: String): WdcatCatalog {
        require(isWdcat(data)) { "formato wdcat no reconocido" }
        require(password.isNotEmpty()) { "wdcat cifrado sin contraseña" }
        val plain = WdfCrypto.decryptBytes(
            data.copyOfRange(HEADER_SIZE, data.size), password
        )
        return WdcatCatalog.fromJson(JSONObject(String(plain, Charsets.UTF_8)))
    }

    // Ficha desde una entrada del índice local, con las portadas ya
    // extraídas en base64 (o null si no se pudieron sacar).
    fun entryFrom(
        entry: TelegramEntry,
        coverSmall: String?,
        coverNormal: String?
    ): WdcatEntry = WdcatEntry(
        id = entry.key,
        title = entry.name,
        artist = entry.artist,
        type = when {
            entry.isVideo -> "video"
            entry.isAudio -> "audio"
            entry.isImage -> "image"
            else -> "other"
        },
        durationSec = entry.durationSec,
        size = entry.size,
        uploadedAt = entry.uploadedAt,
        encrypted = entry.encrypted,
        chunkMb = entry.partSizeMb,
        mimeType = entry.mimeType,
        chatId = entry.chatId,
        viaClient = entry.viaClient,
        format = entry.format,
        streaming = entry.streaming,
        originalMessageId = entry.originalMessageId,
        previewMessageId = entry.previewMessageId,
        tags = entry.tags,
        userText = entry.userText,
        // Sin trocear, la ficha apunta igualmente a su único mensaje
        // del timeline para poder reproducirlo desde el catálogo.
        parts = entry.parts.ifEmpty {
            val mid = entry.originalMessageId
            if (mid == null || mid == 0L) emptyList() else listOf(
                TelegramPart(
                    messageId = mid,
                    fileId = entry.originalFileId,
                    fileUniqueId = entry.originalFileUniqueId,
                    remoteName = entry.remoteName ?: "",
                    size = entry.size,
                    remoteSize = 0,
                    format = entry.format?.takeIf { it != "PARTS" }
                )
            )
        },
        coverSmall = coverSmall,
        coverNormal = coverNormal,
        favorite = entry.favorite,
        positionSec = entry.positionSec,
        playlists = entry.playlists,
        groupId = entry.groupId,
        groupTitle = entry.groupTitle
    )

    // Entrada local desde una ficha wdcat: así una instalación nueva
    // (o videotel) reconstruye la galería solo con el catálogo.
    fun toTelegramEntry(ficha: WdcatEntry): TelegramEntry = TelegramEntry(
        key = ficha.id,
        localId = "",
        name = ficha.title,
        date = ficha.uploadedAt,
        uploadedAt = ficha.uploadedAt,
        deviceId = "wdcat",
        deviceName = "wdcat",
        encrypted = ficha.encrypted,
        topicId = null,
        size = ficha.size,
        mimeType = ficha.mimeType,
        originalMessageId = ficha.originalMessageId
            ?: ficha.parts.firstOrNull()?.messageId,
        originalFileId = ficha.parts.firstOrNull()?.fileId,
        originalFileUniqueId = ficha.parts.firstOrNull()?.fileUniqueId,
        previewMessageId = ficha.previewMessageId,
        previewFileId = null,
        remoteName = ficha.parts.firstOrNull()?.remoteName,
        chatId = ficha.chatId,
        chatTitle = null,
        thumbFile = null,
        viaClient = ficha.viaClient,
        tags = ficha.tags,
        userText = ficha.userText,
        format = ficha.format,
        streaming = ficha.streaming,
        parts = ficha.parts,
        partSizeMb = ficha.chunkMb,
        artist = ficha.artist,
        durationSec = ficha.durationSec,
        favorite = ficha.favorite,
        positionSec = ficha.positionSec,
        playlists = ficha.playlists,
        groupId = ficha.groupId,
        groupTitle = ficha.groupTitle
    )
}
