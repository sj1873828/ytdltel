package com.deniscerri.ytdl.telegram

import android.content.Context
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class TelegramChatChoice(
    val id: Long,
    val title: String,
    val kind: String
)

data class TelegramSent(
    val messageId: Long,
    val chatId: Long,
    val fileId: String?,
    val fileUniqueId: String?
)

data class TelegramHistoryMessage(
    val chatId: Long,
    val messageId: Long,
    val date: Int,
    val fileName: String,
    val fileSize: Long,
    val mimeType: String,
    val isPhoto: Boolean,
    val fileId: Int = 0,
    // 1.9.2.7 sincronizar en abierto: texto del mensaje, duración
    // si es vídeo/audio y miniatura de Telegram si la hay.
    val caption: String = "",
    val durationSec: Long? = null,
    val thumbFileId: Int = 0,
    val artist: String? = null
)

// Archivo de Telegram localizado por chat+mensaje, listo para pedir
// rangos cifrados a TDLib sin descargar el archivo entero.
data class TelegramFileRef(
    val fileId: Int,
    val size: Long
)

// Cliente de cuenta de Telegram con TDLib nativo (libtdjni, solo
// arm64-v8a). La app entra como el propio usuario —teléfono, código y
// 2FA— y puede subir documentos de hasta 2 GB. La sesión vive en el
// directorio privado de la app; api_id/api_hash/teléfono solo en
// SecureStore. Sin telemetría: TDLib solo habla con Telegram.
object TdTelegram {

    const val MAX_FILE_BYTES = 2L * 1024 * 1024 * 1024

    // closed | waitParameters | waitPhone | waitCode | waitPassword |
    // ready | loggingOut | error
    @Volatile
    var authState: String = "closed"
        private set

    @Volatile
    var lastError: String = ""
        private set

    private var client: Client? = null
    private var appContext: Context? = null
    private val listeners = mutableListOf<() -> Unit>()
    private val sendWaiters = ConcurrentHashMap<Long, CompletableFuture<TdApi.Message>>()
    private val earlyResults = ConcurrentHashMap<Long, TdApi.Message>()
    private val earlyErrors = ConcurrentHashMap<Long, String>()

    val isAuthorized: Boolean get() = authState == "ready"
    val isStarted: Boolean get() = client != null

    fun addListener(listener: () -> Unit) {
        synchronized(listeners) { if (!listeners.contains(listener)) listeners.add(listener) }
    }

    private fun notifyListeners() {
        val copy = synchronized(listeners) { listeners.toList() }
        copy.forEach { try { it() } catch (e: Exception) { } }
    }

    @Synchronized
    fun start(context: Context) {
        if (client != null) return
        appContext = context.applicationContext
        if (!TelegramSettings.clientConfigured(context)) {
            authState = "closed"
            return
        }
        try {
            Client.setLogMessageHandler(1) { _, _ -> }
            client = Client.create(
                { update -> onUpdate(update) },
                { e -> onClientError(e) },
                { e -> onClientError(e) }
            )
        } catch (e: Throwable) {
            lastError = e.message ?: e.toString()
            authState = "error"
            notifyListeners()
        }
    }

    private fun onClientError(e: Throwable) {
        lastError = e.message ?: e.toString()
        TelegramIndex.recordError(lastError)
        notifyListeners()
    }

    private fun onUpdate(update: TdApi.Object) {
        when (update) {
            is TdApi.UpdateAuthorizationState -> onAuthState(update.authorizationState)
            is TdApi.UpdateMessageSendSucceeded -> {
                val waiter = sendWaiters.remove(update.oldMessageId)
                if (waiter != null) waiter.complete(update.message)
                else earlyResults[update.oldMessageId] = update.message
            }
            is TdApi.UpdateMessageSendFailed -> {
                val message = update.error?.message ?: "envío fallido"
                val waiter = sendWaiters.remove(update.oldMessageId)
                if (waiter != null) {
                    waiter.completeExceptionally(Exception("Telegram: $message"))
                } else {
                    earlyErrors[update.oldMessageId] = message
                }
            }
        }
    }

    private fun onAuthState(state: TdApi.AuthorizationState) {
        when (state) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {
                authState = "waitParameters"
                Thread { sendParameters() }.start()
            }
            is TdApi.AuthorizationStateWaitPhoneNumber -> {
                authState = "waitPhone"
                val context = appContext
                if (context != null) {
                    Thread {
                        try {
                            submitPhone(TelegramSettings.phone(context))
                        } catch (e: Exception) {
                            lastError = e.message ?: e.toString()
                            notifyListeners()
                        }
                    }.start()
                }
            }
            is TdApi.AuthorizationStateWaitCode -> authState = "waitCode"
            is TdApi.AuthorizationStateWaitPassword -> authState = "waitPassword"
            is TdApi.AuthorizationStateReady -> {
                authState = "ready"
                lastError = ""
            }
            is TdApi.AuthorizationStateLoggingOut -> authState = "loggingOut"
            is TdApi.AuthorizationStateClosing,
            is TdApi.AuthorizationStateClosed -> {
                authState = "closed"
                synchronized(this) { client = null }
            }
            else -> { }
        }
        notifyListeners()
    }

    private fun sendParameters() {
        val context = appContext ?: return
        try {
            val dir = File(context.filesDir, "tdlib").apply { mkdirs() }
            request(
                TdApi.SetTdlibParameters(
                    false,
                    dir.absolutePath,
                    dir.absolutePath,
                    ByteArray(0),
                    true,
                    true,
                    true,
                    false,
                    TelegramSettings.apiId(context).toIntOrNull() ?: 0,
                    TelegramSettings.apiHash(context),
                    "es",
                    "Android",
                    "",
                    "0.5.0"
                )
            )
        } catch (e: Exception) {
            lastError = e.message ?: e.toString()
            authState = "error"
            notifyListeners()
        }
    }

    // Petición síncrona (llamar fuera del hilo principal).
    fun request(function: TdApi.Function<*>): TdApi.Object {
        val current = client ?: throw Exception("Telegram: cliente no arrancado")
        val future = CompletableFuture<TdApi.Object>()
        current.send(function) { result -> future.complete(result) }
        val result = future.get(2, TimeUnit.MINUTES)
        if (result is TdApi.Error) {
            throw Exception("Telegram: ${result.message ?: result.code}")
        }
        return result
    }

    fun submitPhone(phone: String) {
        request(
            TdApi.SetAuthenticationPhoneNumber(
                TelegramSettings.normalizePhone(phone),
                TdApi.PhoneNumberAuthenticationSettings(
                    false, false, false, false, false, null, emptyArray()
                )
            )
        )
    }

    fun submitCode(code: String) {
        request(TdApi.CheckAuthenticationCode(code.trim()))
    }

    fun submitPassword(password: String) {
        request(TdApi.CheckAuthenticationPassword(password))
    }

    // Cierre limpio para copiar/restaurar la sesión (copia .wdfotos):
    // espera a que TDLib suelte los archivos antes de tocar el dir.
    fun closeClient() {
        val current = client ?: return
        try {
            current.send(TdApi.Close()) { }
        } catch (e: Exception) { }
        val deadline = System.currentTimeMillis() + 15_000
        while (client != null && System.currentTimeMillis() < deadline) {
            Thread.sleep(100)
        }
        synchronized(this) { client = null }
        authState = "closed"
        notifyListeners()
    }

    fun deleteMessages(chatId: Long, messageIds: LongArray) {
        request(TdApi.DeleteMessages(chatId, messageIds, true))
    }

    fun logout() {
        if (isStarted) request(TdApi.LogOut())
    }

    // Arranca y espera a que la sesión esté lista. False si falta
    // código/2FA o hay error.
    fun ensureAuthorized(context: Context, timeoutMs: Long = 20_000): Boolean {
        if (isAuthorized) return true
        start(context)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (isAuthorized) return true
            if (authState == "waitCode" || authState == "waitPassword" ||
                authState == "error" || authState == "closed"
            ) {
                // closed puede ser transitorio al arrancar: se sigue
                // esperando salvo que ni siquiera haya cliente.
                if (authState != "closed" || client == null) return isAuthorized
            }
            Thread.sleep(200)
        }
        return isAuthorized
    }

    private fun savedMessages(): Long {
        val me = request(TdApi.GetMe()) as TdApi.User
        val chat = request(TdApi.CreatePrivateChat(me.id, false)) as TdApi.Chat
        return chat.id
    }

    fun savedMessagesChatId(): Long {
        if (!isAuthorized) throw Exception("Telegram: sesión de cuenta no iniciada")
        return savedMessages()
    }

    // Destino efectivo: el elegido si sigue existiendo; si no, aviso
    // visible, se limpia la elección y se usa Mensajes guardados.
    private fun resolveChatId(context: Context, chatId: Long): Long {
        if (chatId != 0L) {
            try {
                request(TdApi.GetChat(chatId))
                return chatId
            } catch (e: Exception) {
                lastError = "El destino elegido ya no existe en Telegram; " +
                    "se sube a Mensajes guardados. (${e.message})"
                TelegramIndex.recordError(lastError)
                TelegramSettings.saveTarget(context, 0L, "")
                notifyListeners()
            }
        }
        return savedMessages()
    }

    // Chats para elegir destino: Mensajes guardados primero y después
    // la lista principal (50 = últimos usados, rápido; 200 = todos).
    fun listChats(limit: Int): List<TelegramChatChoice> {
        if (!isAuthorized) throw Exception("Telegram: sesión de cuenta no iniciada")
        val effective = limit.coerceIn(1, 500)
        val choices = mutableListOf<TelegramChatChoice>()
        val savedId = savedMessages()
        choices.add(TelegramChatChoice(savedId, "Mensajes guardados", "saved"))
        try {
            request(TdApi.LoadChats(TdApi.ChatListMain(), effective))
        } catch (e: Exception) {
            // 404 = ya están todos cargados; se sigue con GetChats.
        }
        val result = request(TdApi.GetChats(TdApi.ChatListMain(), effective)) as TdApi.Chats
        for (id in result.chatIds ?: LongArray(0)) {
            if (id == savedId) continue
            try {
                val chat = request(TdApi.GetChat(id)) as TdApi.Chat
                val title = chat.title?.trim().orEmpty()
                if (title.isEmpty()) continue
                val kind = when (val type = chat.type) {
                    is TdApi.ChatTypeBasicGroup -> "group"
                    is TdApi.ChatTypeSupergroup -> if (type.isChannel) "channel" else "group"
                    is TdApi.ChatTypeSecret -> continue
                    else -> "private"
                }
                choices.add(TelegramChatChoice(id, title, kind))
            } catch (e: Exception) {
            }
        }
        return choices
    }

    // Sube un documento sin texto en el pie y espera la confirmación;
    // se guarda el id definitivo y el chat real, nunca el temporal.
    fun sendDocument(
        context: Context, file: File, chatId: Long, topicId: Long?
    ): TelegramSent {
        if (!isAuthorized) throw Exception("Telegram: sesión de cuenta no iniciada")
        if (file.length() > MAX_FILE_BYTES) throw Exception("Telegram: archivo mayor de 2 GB")
        val target = resolveChatId(context, chatId)
        val content = TdApi.InputMessageDocument(
            TdApi.InputDocument(TdApi.InputFileLocal(file.absolutePath), null, true),
            TdApi.FormattedText("", emptyArray())
        )
        val topic = if (topicId != null && topicId != 0L) {
            TdApi.MessageTopicThread(topicId)
        } else {
            null
        }
        val sent = request(
            TdApi.SendMessage(target, topic, null, null, null, content)
        ) as TdApi.Message
        val tempId = sent.id
        val message: TdApi.Message = when {
            earlyResults.containsKey(tempId) -> earlyResults.remove(tempId)!!
            earlyErrors.containsKey(tempId) ->
                throw Exception("Telegram: envío fallido ${earlyErrors.remove(tempId)}")
            else -> {
                val waiter = CompletableFuture<TdApi.Message>()
                sendWaiters[tempId] = waiter
                // La confirmación pudo llegar entre la respuesta y el
                // registro de la espera: se recoge igualmente.
                val early = earlyResults.remove(tempId)
                val earlyError = earlyErrors.remove(tempId)
                when {
                    early != null -> {
                        sendWaiters.remove(tempId)
                        early
                    }
                    earlyError != null -> {
                        sendWaiters.remove(tempId)
                        throw Exception("Telegram: envío fallido $earlyError")
                    }
                    else -> try {
                        waiter.get(60, TimeUnit.MINUTES)
                    } catch (e: Exception) {
                        sendWaiters.remove(tempId)
                        throw Exception("Telegram: subida sin confirmar (${e.message})")
                    }
                }
            }
        }
        val doc = (message.content as? TdApi.MessageDocument)?.document?.document
        return TelegramSent(
            messageId = message.id,
            chatId = if (message.chatId != 0L) message.chatId else target,
            fileId = doc?.remote?.id,
            fileUniqueId = doc?.remote?.uniqueId
        )
    }

    private fun fileFromContent(content: TdApi.MessageContent?): TdApi.File? {
        return when (content) {
            is TdApi.MessageDocument -> content.document?.document
            is TdApi.MessagePhoto -> content.photo?.sizes?.lastOrNull()?.photo
            is TdApi.MessageVideo -> content.video?.video
            is TdApi.MessageAnimation -> content.animation?.animation
            is TdApi.MessageAudio -> content.audio?.audio
            else -> null
        }
    }

    // Descarga entera el archivo del mensaje (sin streaming, como en
    // pho) y devuelve la ruta local de TDLib ya completa.
    fun downloadMessageFile(
        chatId: Long, messageId: Long,
        onProgress: ((Long, Long) -> Unit)? = null
    ): String {
        if (!isAuthorized) throw Exception("Telegram: sesión de cuenta no iniciada")
        val effectiveChat = if (chatId != 0L) {
            try {
                request(TdApi.GetChat(chatId))
            } catch (e: Exception) {
            }
            chatId
        } else {
            savedMessages()
        }
        val message = request(TdApi.GetMessage(effectiveChat, messageId)) as TdApi.Message
        val file = fileFromContent(message.content)
            ?: throw Exception("Telegram: el mensaje no contiene un archivo")
        fun completedPath(f: TdApi.File): String? {
            val local = f.local
            val f = local?.path?.let { java.io.File(it) }
            return if (local != null && local.isDownloadingCompleted &&
                f != null && f.isFile && f.length() > 0
            ) {
                local.path
            } else {
                null
            }
        }
        completedPath(file)?.let { return it }
        if (file.local?.isDownloadingCompleted == true) {
            try { request(TdApi.DeleteFile(file.id)) } catch (e: Exception) { }
        }
        val total = if (file.expectedSize > 0) file.expectedSize else file.size
        val started = request(
            TdApi.DownloadFile(file.id, 32, 0, 0, false)
        ) as TdApi.File
        completedPath(started)?.let { return it }
        val deadline = System.currentTimeMillis() + 60L * 60 * 1000
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(1000)
            val current = request(TdApi.GetFile(file.id)) as TdApi.File
            val local = current.local
            if (local != null) {
                onProgress?.invoke(local.downloadedSize, total)
                if (!local.isDownloadingCompleted && !local.isDownloadingActive) {
                    if (!local.canBeDownloaded) {
                        throw Exception("Telegram: la descarga se interrumpió")
                    }
                    request(TdApi.DownloadFile(file.id, 32, 0, 0, false))
                }
            }
            completedPath(current)?.let { return it }
        }
        throw Exception("Telegram: descarga sin completar (60 min)")
    }

    // Localiza el archivo de un mensaje sin descargarlo.
    fun messageFileRef(chatId: Long, messageId: Long): TelegramFileRef {
        if (!isAuthorized) throw Exception("Telegram: sesión de cuenta no iniciada")
        val effectiveChat = if (chatId != 0L) {
            try {
                request(TdApi.GetChat(chatId))
            } catch (e: Exception) {
            }
            chatId
        } else {
            savedMessages()
        }
        val message = request(TdApi.GetMessage(effectiveChat, messageId)) as TdApi.Message
        val file = fileFromContent(message.content)
            ?: throw Exception("Telegram: el mensaje no contiene un archivo")
        val size = if (file.size > 0) file.size else file.expectedSize
        return TelegramFileRef(file.id, size)
    }

    // Estado actual de un archivo en TDLib (ventana de descarga:
    // downloadOffset + downloadedPrefixSize es lo ya legible en disco;
    // TDLib mantiene una sola ventana contigua por archivo).
    fun fileState(fileId: Int): TdApi.File =
        request(TdApi.GetFile(fileId)) as TdApi.File

    // Apunta la ventana de descarga a [offset, offset+limit): TDLib
    // descarga solo esa parte (limit 0 = hasta el final) y libera lo
    // que quede fuera de la ventana al reapuntar.
    fun startDownloadRange(fileId: Int, offset: Long, limit: Long): TdApi.File =
        request(TdApi.DownloadFile(fileId, 32, offset, limit, false)) as TdApi.File

    // Lee bytes ya descargados del archivo local de TDLib. Solo es
    // válido dentro de la ventana descargada o con la descarga completa.
    fun readLocalRange(path: String, offset: Long, length: Int): ByteArray {
        val out = ByteArray(length)
        java.io.RandomAccessFile(path, "r").use { file ->
            file.seek(offset)
            file.readFully(out)
        }
        return out
    }

    // Descarga bloqueante de un rango concreto y devuelve sus bytes:
    // pide a TDLib solo [offset, offset+length) y espera a que la
    // ventana cubra el rango. No descarga el archivo entero salvo que
    // ya estuviera completo en el dispositivo.
    fun downloadFileRange(
        fileId: Int, offset: Long, length: Int, timeoutMs: Long = 120_000
    ): ByteArray {
        if (!isAuthorized) throw Exception("Telegram: sesión de cuenta no iniciada")
        require(offset >= 0 && length > 0) { "rango no válido" }
        val neededEnd = offset + length
        var state = fileState(fileId)
        fun ready(f: TdApi.File): String? {
            val local = f.local ?: return null
            val path = local.path?.takeIf { it.isNotEmpty() } ?: return null
            if (!java.io.File(path).isFile) return null
            val covered = local.isDownloadingCompleted ||
                local.downloadOffset + local.downloadedPrefixSize >= neededEnd &&
                local.downloadOffset <= offset
            return if (covered) path else null
        }
        ready(state)?.let { return readLocalRange(it, offset, length) }
        state = startDownloadRange(fileId, offset, length.toLong())
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastRequest = System.currentTimeMillis()
        while (System.currentTimeMillis() < deadline) {
            ready(state)?.let { return readLocalRange(it, offset, length) }
            val local = state.local
            if (local != null && !local.isDownloadingActive &&
                !local.isDownloadingCompleted && local.canBeDownloaded &&
                System.currentTimeMillis() - lastRequest > 2_000
            ) {
                state = startDownloadRange(fileId, offset, length.toLong())
                lastRequest = System.currentTimeMillis()
            } else {
                Thread.sleep(150)
                state = fileState(fileId)
            }
        }
        throw Exception(
            "Telegram: no se pudo descargar el rango $offset..$neededEnd " +
                "en ${timeoutMs / 1000} s"
        )
    }

    // Miniatura que Telegram ya tiene del mensaje (vídeo, audio,
    // documento, foto): se descarga solo esa imagen pequeña, sin
    // bajar el archivo entero. Null si el mensaje no tiene.
    fun downloadMessageThumbnail(chatId: Long, messageId: Long): ByteArray? {
        if (!isAuthorized) return null
        val effectiveChat = if (chatId != 0L) chatId else savedMessages()
        val message = try {
            request(TdApi.GetMessage(effectiveChat, messageId)) as TdApi.Message
        } catch (e: Exception) {
            return null
        }
        val thumb = when (val content = message.content) {
            is TdApi.MessageVideo -> content.video?.thumbnail?.file
            is TdApi.MessageAnimation -> content.animation?.thumbnail?.file
            is TdApi.MessageAudio -> content.audio?.albumCoverThumbnail?.file
            is TdApi.MessageDocument -> content.document?.thumbnail?.file
            is TdApi.MessagePhoto -> content.photo?.sizes?.firstOrNull()?.photo
            else -> null
        } ?: return null
        return downloadFileBytes(thumb.id)
    }

    // Descarga completa de un archivo TDLib por su id (miniaturas y
    // previews pequeñas), devuelve sus bytes.
    fun downloadFileBytes(fileId: Int): ByteArray? {
        if (!isAuthorized || fileId == 0) return null
        fun ready(f: TdApi.File): ByteArray? {
            val local = f.local ?: return null
            if (!local.isDownloadingCompleted) return null
            val path = local.path?.takeIf { it.isNotEmpty() } ?: return null
            val file = java.io.File(path)
            return if (file.isFile && file.length() > 0) {
                file.readBytes()
            } else {
                null
            }
        }
        var state = try {
            fileState(fileId)
        } catch (e: Exception) {
            return null
        }
        ready(state)?.let { return it }
        try {
            state = request(
                TdApi.DownloadFile(fileId, 32, 0, 0, false)
            ) as TdApi.File
        } catch (e: Exception) {
            return null
        }
        val deadline = System.currentTimeMillis() + 120_000
        while (System.currentTimeMillis() < deadline) {
            ready(state)?.let { return it }
            Thread.sleep(300)
            state = try {
                fileState(fileId)
            } catch (e: Exception) {
                return null
            }
        }
        return null
    }

    // Historial del chat, reciente primero: documentos, fotos,
    // vídeos, audios y animaciones (para wdcat y para sincronizar
    // en abierto lo que ya esté en el canal sin cifrar).
    fun chatHistoryDocuments(
        chatId: Long, fromMessageId: Long = 0, limit: Int = 100
    ): List<TelegramHistoryMessage> {
        if (!isAuthorized) throw Exception("Telegram: sesión de cuenta no iniciada")
        val result = request(
            TdApi.GetChatHistory(chatId, fromMessageId, 0, limit, false)
        ) as TdApi.Messages
        val out = mutableListOf<TelegramHistoryMessage>()
        fun sizeOf(file: TdApi.File?): Long = file?.let {
            if (it.size > 0) it.size else it.expectedSize
        } ?: 0L
        for (message in result.messages ?: emptyArray()) {
            if (message.id == 0L) continue
            val msgChat = if (message.chatId != 0L) message.chatId else chatId
            when (val content = message.content) {
                is TdApi.MessageDocument -> {
                    val doc = content.document
                    out.add(
                        TelegramHistoryMessage(
                            chatId = msgChat,
                            messageId = message.id,
                            date = message.date,
                            fileName = doc?.fileName ?: "",
                            fileSize = sizeOf(doc?.document),
                            mimeType = doc?.mimeType ?: "",
                            isPhoto = false,
                            fileId = doc?.document?.id ?: 0,
                            caption = content.caption?.text ?: "",
                            thumbFileId = doc?.thumbnail?.file?.id ?: 0
                        )
                    )
                }
                is TdApi.MessagePhoto -> {
                    val file = fileFromContent(content)
                    out.add(
                        TelegramHistoryMessage(
                            chatId = msgChat,
                            messageId = message.id,
                            date = message.date,
                            fileName = "",
                            fileSize = sizeOf(file),
                            mimeType = "image/jpeg",
                            isPhoto = true,
                            fileId = file?.id ?: 0,
                            caption = content.caption?.text ?: "",
                            thumbFileId = content.photo?.sizes
                                ?.firstOrNull()?.photo?.id ?: 0
                        )
                    )
                }
                is TdApi.MessageVideo -> {
                    val video = content.video
                    out.add(
                        TelegramHistoryMessage(
                            chatId = msgChat,
                            messageId = message.id,
                            date = message.date,
                            fileName = video?.fileName ?: "",
                            fileSize = sizeOf(video?.video),
                            mimeType = video?.mimeType ?: "video/mp4",
                            isPhoto = false,
                            fileId = video?.video?.id ?: 0,
                            caption = content.caption?.text ?: "",
                            durationSec = video?.duration?.toLong()
                                ?.takeIf { it > 0 },
                            thumbFileId = video?.thumbnail?.file?.id ?: 0
                        )
                    )
                }
                is TdApi.MessageAudio -> {
                    val audio = content.audio
                    out.add(
                        TelegramHistoryMessage(
                            chatId = msgChat,
                            messageId = message.id,
                            date = message.date,
                            fileName = audio?.fileName ?: "",
                            fileSize = sizeOf(audio?.audio),
                            mimeType = audio?.mimeType ?: "audio/mpeg",
                            isPhoto = false,
                            fileId = audio?.audio?.id ?: 0,
                            caption = content.caption?.text ?: "",
                            durationSec = audio?.duration?.toLong()
                                ?.takeIf { it > 0 },
                            thumbFileId = audio?.albumCoverThumbnail
                                ?.file?.id ?: 0,
                            artist = audio?.performer
                                ?.takeIf { it.isNotBlank() }
                        )
                    )
                }
                is TdApi.MessageAnimation -> {
                    val anim = content.animation
                    out.add(
                        TelegramHistoryMessage(
                            chatId = msgChat,
                            messageId = message.id,
                            date = message.date,
                            fileName = anim?.fileName ?: "",
                            fileSize = sizeOf(anim?.animation),
                            mimeType = anim?.mimeType ?: "video/mp4",
                            isPhoto = false,
                            fileId = anim?.animation?.id ?: 0,
                            caption = content.caption?.text ?: "",
                            durationSec = anim?.duration?.toLong()
                                ?.takeIf { it > 0 },
                            thumbFileId = anim?.thumbnail?.file?.id ?: 0
                        )
                    )
                }
                else -> { }
            }
        }
        return out
    }
}
