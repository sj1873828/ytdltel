package com.deniscerri.ytdl.telegram

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException

// Lectura en streaming de un vídeo/audio WDF2 guardado en Telegram,
// sin descargar el archivo entero: a TDLib se le piden solo los rangos
// cifrados de los bloques de 1 MB que el reproductor necesita
// (downloadFile con offset/limit), cada bloque se descifra bajo
// demanda y se guarda en una caché pequeña. TDLib mantiene una sola
// ventana contigua de descarga por archivo: al buscar (seek) fuera de
// la ventana se reapunta a ese punto y lo anterior puede liberarse,
// por eso la caché de bloques descifrados ayuda al volver atrás.
class Wdf2StreamReader(
    private val fileId: Int,
    private val cipherFileSize: Long,
    password: String
) {
    // Ventana apuntada en TDLib: [windowStart, windowEnd).
    private var windowStart = -1L
    private var windowEnd = -1L
    private var completedLocally = false

    // Caché pequeña de bloques ya descifrados (8 MB como máximo).
    private val cache = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<Long, ByteArray>
        ): Boolean = size > 8
    }
    private val lock = Any()

    // Cabecera leída con un rango de 44 bytes (la ventana se apunta
    // con margen para que los primeros bloques ya vengan de camino).
    val header: Wdf2HeaderHolder = run {
        val head = downloadCipherRange(0, WdfCrypto.WDF2_HEADER_SIZE)
        if (!WdfCrypto.isWdf2(head)) {
            throw NotWdf2Exception(
                "El archivo no es WDF2 (cabecera no reconocida); " +
                    "se descarga completo como hasta ahora."
            )
        }
        Wdf2HeaderHolder(WdfCrypto.parseWdf2Header(head, cipherFileSize), password)
    }

    val plainSize: Long get() = header.header.plainSize

    class NotWdf2Exception(message: String) : Exception(message)

    // Descifrador con clave derivada una vez; envuelto para que la
    // cabecera se lea antes de derivar la clave.
    class Wdf2HeaderHolder(
        val header: WdfCrypto.Wdf2Header,
        password: String
    ) {
        val decryptor = WdfCrypto.Wdf2Decryptor(header, password)
    }

    fun plainChunk(index: Long): ByteArray {
        synchronized(cache) { cache[index]?.let { return it } }
        // Un solo rango en vuelo: dos lecturas del extractor no deben
        // pelearse por la única ventana de TDLib.
        synchronized(lock) {
            synchronized(cache) { cache[index]?.let { return it } }
            val offset = header.header.cipherChunkOffset(index)
            val length = header.header.cipherChunkLength(index)
            val cipherBytes = downloadCipherRange(offset, length)
            val plain = header.decryptor.decryptChunk(index, cipherBytes)
            synchronized(cache) { cache[index] = plain }
            return plain
        }
    }

    // Pide a TDLib el rango cifrado [offset, offset+length) apuntando
    // la ventana con unos bloques de adelanto, y espera a que la
    // ventana descargada cubra el rango para leerlo del disco local.
    private fun downloadCipherRange(offset: Long, length: Int): ByteArray {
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
                    "Telegram: el rango cifrado $offset..$neededEnd no " +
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
                val limit = if (cipherFileSize > offset) {
                    minOf(
                        cipherFileSize - offset,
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

// DataSource de Media3 sobre el lector WDF2: open/read/close con
// posición en claro; ExoPlayer cierra y reabre en otra posición al
// buscar, y cada lectura descifra solo el bloque que toca.
class Wdf2DataSource(private val reader: Wdf2StreamReader) :
    BaseDataSource(true) {

    private var uri: Uri? = null
    private var position = 0L
    private var remaining = 0L

    class Factory(private val reader: Wdf2StreamReader) : DataSource.Factory {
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
        val header = reader.header.header
        val index = position / header.chunkSize
        val chunk = try {
            reader.plainChunk(index)
        } catch (e: Exception) {
            throw IOException("Streaming WDF2: ${e.message}", e)
        }
        val within = (position - index * header.chunkSize).toInt()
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
