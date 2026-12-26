package com.deniscerri.ytdl.telegram

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException

// Lectura en streaming de un vídeo/audio guardado en Telegram, sin
// descargar el archivo entero: a TDLib se le piden solo los rangos de
// los bloques de 1 MiB que el reproductor necesita (downloadFile con
// offset/limit). Si el archivo va cifrado en WDF2 cada bloque se
// descifra bajo demanda; si va en claro se lee el rango tal cual. En
// ambos casos hay seek y una caché pequeña de bloques. TDLib mantiene
// una sola ventana contigua de descarga por archivo: al buscar fuera
// de la ventana se reapunta a ese punto y lo anterior puede
// liberarse, por eso la caché ayuda al volver atrás.
interface TelegramStreamReader {
    val plainSize: Long
    val chunkSize: Int
    fun plainChunk(index: Long): ByteArray

    // Lee [length] bytes en claro desde [offset], cruzando bloques
    // internos si hace falta. Lo usa el lector multiparte para pedir
    // a cada trozo solo el rango que toca.
    fun readAt(offset: Long, length: Int): ByteArray {
        require(offset in 0 until plainSize && length > 0) {
            "rango fuera del archivo: $offset+$length de $plainSize"
        }
        val wanted = minOf(length.toLong(), plainSize - offset).toInt()
        val out = ByteArray(wanted)
        var done = 0
        while (done < wanted) {
            val position = offset + done
            val index = position / chunkSize
            val chunk = plainChunk(index)
            val within = (position - index * chunkSize).toInt()
            val count = minOf(wanted - done, chunk.size - within)
            chunk.copyInto(out, done, within, within + count)
            done += count
        }
        return out
    }
}

// Archivo subido partido en trozos (mensajes separados en Telegram):
// se reproduce como un solo archivo. Cada bloque de lectura de
// 1 MiB se compone pidiendo a cada trozo afectado solo su rango
// (descifrando si el trozo va en WDF2, por rangos de TDLib si va en
// claro), así el seek cruza trozos sin descargar el total. Los
// lectores de trozo se crean bajo demanda con [openPart].
class MultiPartTelegramStreamReader(
    private val parts: List<TelegramPart>,
    override val plainSize: Long,
    private val openPart: (TelegramPart) -> TelegramStreamReader
) : TelegramStreamReader {

    override val chunkSize: Int get() = WdfCrypto.WDF2_CHUNK_SIZE

    private val starts: LongArray = LongArray(parts.size).also { array ->
        var acc = 0L
        parts.forEachIndexed { i, part -> array[i] = acc; acc += part.size }
    }
    private val readers = arrayOfNulls<TelegramStreamReader>(parts.size)
    private val cache = ChunkCache()
    private val lock = Any()

    private fun readerFor(partIndex: Int): TelegramStreamReader {
        readers[partIndex]?.let { return it }
        val reader = openPart(parts[partIndex])
        readers[partIndex] = reader
        return reader
    }

    override fun readAt(offset: Long, length: Int): ByteArray {
        require(offset in 0 until plainSize && length > 0) {
            "rango fuera del archivo: $offset+$length de $plainSize"
        }
        val wanted = minOf(length.toLong(), plainSize - offset).toInt()
        val out = ByteArray(wanted)
        synchronized(lock) {
            var done = 0
            while (done < wanted) {
                val position = offset + done
                var partIndex = starts.indexOfLast { it <= position }
                if (partIndex < 0) partIndex = 0
                val within = position - starts[partIndex]
                val available = parts[partIndex].size - within
                require(available > 0) { "trozo ${partIndex + 1} vacío en el índice" }
                val count = minOf((wanted - done).toLong(), available).toInt()
                val bytes = readerFor(partIndex).readAt(within, count)
                bytes.copyInto(out, done, 0, count)
                done += count
            }
        }
        return out
    }

    override fun plainChunk(index: Long): ByteArray {
        cache.get(index)?.let { return it }
        val offset = index * chunkSize
        require(offset in 0 until plainSize) { "bloque fuera de rango: $index" }
        val length = minOf(chunkSize.toLong(), plainSize - offset).toInt()
        val chunk = readAt(offset, length)
        cache.put(index, chunk)
        return chunk
    }
}

// Ventana de descarga de TDLib para un archivo: apunta con unos
// bloques de adelanto y espera a que lo descargado cubra el rango
// pedido para leerlo del disco local.
private class TelegramRangeDownloader(
    private val fileId: Int,
    private val fileSize: Long
) {
    private var windowStart = -1L
    private var windowEnd = -1L
    private var completedLocally = false

    fun downloadRange(offset: Long, length: Int): ByteArray {
        val neededEnd = offset + length
        val deadline = System.currentTimeMillis() + RANGE_TIMEOUT_MS
        var lastRequest = 0L
        while (true) {
            val state = TdTelegram.fileState(fileId)
            val local = state.local
            val path = local?.path?.takeIf { it.isNotEmpty() }
            if (local != null && path != null && java.io.File(path).isFile) {
                if (local.isDownloadingCompleted) {
                    completedLocally = true
                    return TdTelegram.readLocalRange(path, offset, length)
                }
                val coveredFrom = local.downloadOffset
                val coveredTo = local.downloadOffset + local.downloadedPrefixSize
                if (coveredFrom <= offset && coveredTo >= neededEnd) {
                    return TdTelegram.readLocalRange(path, offset, length)
                }
            }
            if (System.currentTimeMillis() > deadline) {
                throw IOException(
                    "Telegram: el rango $offset..$neededEnd no " +
                        "llegó en ${RANGE_TIMEOUT_MS / 1000} s"
                )
            }
            val aimed = !completedLocally && windowStart in 0..offset &&
                windowEnd >= neededEnd
            val inactive = local == null || !local.isDownloadingActive
            if (!aimed || (inactive &&
                    System.currentTimeMillis() - lastRequest > 2_000)
            ) {
                // Adelanto: la ventana sigue descargando unos bloques
                // por delante mientras se reproduce el actual.
                val limit = if (fileSize > offset) {
                    minOf(
                        fileSize - offset,
                        maxOf(length.toLong(), PREFETCH_BYTES)
                    )
                } else {
                    length.toLong()
                }
                TdTelegram.startDownloadRange(fileId, offset, limit)
                windowStart = offset
                windowEnd = offset + limit
                lastRequest = System.currentTimeMillis()
            }
            Thread.sleep(120)
        }
    }

    private companion object {
        const val RANGE_TIMEOUT_MS = 180_000L
        const val PREFETCH_BYTES = 4L * (WdfCrypto.WDF2_CHUNK_SIZE + 16)
    }
}

// Caché pequeña de bloques ya leídos (8 MiB como máximo).
private class ChunkCache {
    private val cache = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<Long, ByteArray>
        ): Boolean = size > 8
    }

    fun get(index: Long): ByteArray? = synchronized(cache) { cache[index] }

    fun put(index: Long, chunk: ByteArray) {
        synchronized(cache) { cache[index] = chunk }
    }
}

// Vídeo/audio cifrado WDF2: bloques independientes de 1 MiB con
// AES-256-GCM, descifrados bajo demanda en cualquier orden.
class Wdf2StreamReader(
    fileId: Int,
    private val cipherFileSize: Long,
    password: String,
    preloadedHead: ByteArray? = null
) : TelegramStreamReader {
    private val downloader = TelegramRangeDownloader(fileId, cipherFileSize)
    private val cache = ChunkCache()
    private val lock = Any()

    // Cabecera de 44 bytes (la ventana se apunta con margen para que
    // los primeros bloques ya vengan de camino).
    val header: Wdf2HeaderHolder = run {
        val head = preloadedHead
            ?: downloader.downloadRange(0, WdfCrypto.WDF2_HEADER_SIZE)
        if (!WdfCrypto.isWdf2(head)) {
            throw NotWdf2Exception(
                "El archivo no es WDF2 (cabecera no reconocida); " +
                    "se descarga completo como hasta ahora."
            )
        }
        Wdf2HeaderHolder(WdfCrypto.parseWdf2Header(head, cipherFileSize), password)
    }

    override val plainSize: Long get() = header.header.plainSize
    override val chunkSize: Int get() = header.header.chunkSize

    class NotWdf2Exception(message: String) : Exception(message)

    // Descifrador con clave derivada una vez; envuelto para que la
    // cabecera se lea antes de derivar la clave.
    class Wdf2HeaderHolder(
        val header: WdfCrypto.Wdf2Header,
        password: String
    ) {
        val decryptor = WdfCrypto.Wdf2Decryptor(header, password)
    }

    override fun plainChunk(index: Long): ByteArray {
        cache.get(index)?.let { return it }
        // Un solo rango en vuelo: dos lecturas del extractor no deben
        // pelearse por la única ventana de TDLib.
        synchronized(lock) {
            cache.get(index)?.let { return it }
            val offset = header.header.cipherChunkOffset(index)
            val length = header.header.cipherChunkLength(index)
            val cipherBytes = downloader.downloadRange(offset, length)
            val plain = header.decryptor.decryptChunk(index, cipherBytes)
            cache.put(index, plain)
            return plain
        }
    }
}

// Vídeo/audio en claro: se reproduce pidiendo a TDLib rangos de
// 1 MiB, sin descargar el archivo entero y con seek.
class PlainTelegramStreamReader(
    fileId: Int,
    override val plainSize: Long
) : TelegramStreamReader {
    private val downloader = TelegramRangeDownloader(fileId, plainSize)
    private val cache = ChunkCache()
    private val lock = Any()

    override val chunkSize: Int get() = WdfCrypto.WDF2_CHUNK_SIZE

    override fun plainChunk(index: Long): ByteArray {
        cache.get(index)?.let { return it }
        synchronized(lock) {
            cache.get(index)?.let { return it }
            val offset = index * chunkSize
            require(offset in 0 until plainSize) {
                "bloque fuera de rango: $index"
            }
            val length = minOf(chunkSize.toLong(), plainSize - offset).toInt()
            val chunk = downloader.downloadRange(offset, length)
            cache.put(index, chunk)
            return chunk
        }
    }
}

// DataSource de Media3 sobre el lector por bloques: open/read/close
// con posición en claro; ExoPlayer cierra y reabre en otra posición
// al buscar, y cada lectura toca solo el bloque de 1 MiB que toca.
class Wdf2DataSource(private val reader: TelegramStreamReader) :
    BaseDataSource(true) {

    private var uri: Uri? = null
    private var position = 0L
    private var remaining = 0L

    class Factory(private val reader: TelegramStreamReader) : DataSource.Factory {
        override fun createDataSource(): DataSource = Wdf2DataSource(reader)
    }

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        uri = dataSpec.uri
        position = dataSpec.position
        val available = (reader.plainSize - position).coerceAtLeast(0)
        remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
            available
        } else {
            minOf(dataSpec.length, available)
        }
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0L || position >= reader.plainSize) {
            return C.RESULT_END_OF_INPUT
        }
        val index = position / reader.chunkSize
        val chunk = try {
            reader.plainChunk(index)
        } catch (e: Exception) {
            throw IOException("Streaming Telegram: ${e.message}", e)
        }
        val within = (position - index * reader.chunkSize).toInt()
        val count = minOf(
            length.toLong(),
            remaining,
            (chunk.size - within).toLong()
        ).toInt()
        if (count <= 0) return C.RESULT_END_OF_INPUT
        chunk.copyInto(buffer, offset, within, within + count)
        position += count
        remaining -= count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        transferEnded()
    }
}
