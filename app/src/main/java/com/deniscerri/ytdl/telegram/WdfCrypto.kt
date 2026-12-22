package com.deniscerri.ytdl.telegram

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// Cifrado idéntico al de wdFotos, para que ambas apps lean los mismos
// archivos. WDF1: cabecera "WDF1" + sal (16) + nonce (12) +
// AES-256-GCM(cifrado‖tag 16), AAD fija "wdFotos-telegram-v1"; sigue
// siendo el formato de imágenes, previews y de la copia .wdfotos.
// WDF2 (vídeo y audio nuevos, para streaming): cabecera de 44 bytes
// "WDF2" + sal (16) + noncePrefix (8) + chunkSize u32BE (1048576) +
// plainSize u64BE + 4 bytes de reserva a cero al final (los campos
// suman 40; la reserva va dentro de la cabecera que firma la AAD,
// igual que en wdFotos), y bloques independientes de 1 MB con
// AES-256-GCM: nonce = noncePrefix‖u32BE(i), AAD =
// "wdFotos-telegram-v2"‖cabecera44‖u64BE(i)‖u32BE(longPlana), tag de
// 16 bytes por bloque y offset cifrado 44 + i*(1048576+16). En ambos,
// clave PBKDF2-HMAC-SHA256, 120.000 iteraciones, 32 bytes.
object WdfCrypto {

    private const val ITERATIONS = 120_000
    private val MAGIC = "WDF1".toByteArray(Charsets.UTF_8)
    private val AAD = "wdFotos-telegram-v1".toByteArray(Charsets.UTF_8)
    private val random = SecureRandom()

    fun isWdf1(head: ByteArray): Boolean =
        head.size >= 4 && MAGIC.indices.all { head[it] == MAGIC[it] }

    const val WDF2_HEADER_SIZE = 44
    const val WDF2_CHUNK_SIZE = 1_048_576
    const val WDF2_TAG_SIZE = 16
    private val MAGIC2 = "WDF2".toByteArray(Charsets.UTF_8)
    private val AAD2 = "wdFotos-telegram-v2".toByteArray(Charsets.UTF_8)

    fun isWdf2(head: ByteArray): Boolean =
        head.size >= 4 && MAGIC2.indices.all { head[it] == MAGIC2[it] }

    // Cabecera WDF2 ya interpretada; raw conserva los 44 bytes exactos
    // porque forman parte de la AAD de cada bloque.
    class Wdf2Header(
        val raw: ByteArray,
        val salt: ByteArray,
        val noncePrefix: ByteArray,
        val chunkSize: Int,
        val plainSize: Long
    ) {
        val chunkCount: Long
            get() = if (plainSize == 0L) 0
            else (plainSize + chunkSize - 1) / chunkSize

        val cipherSize: Long
            get() = WDF2_HEADER_SIZE + plainSize + chunkCount * WDF2_TAG_SIZE

        fun plainChunkLength(index: Long): Int {
            require(index in 0 until chunkCount) { "bloque WDF2 fuera de rango" }
            val remaining = plainSize - index * chunkSize
            return minOf(chunkSize.toLong(), remaining).toInt()
        }

        fun cipherChunkOffset(index: Long): Long =
            WDF2_HEADER_SIZE + index * (chunkSize.toLong() + WDF2_TAG_SIZE)

        fun cipherChunkLength(index: Long): Int =
            plainChunkLength(index) + WDF2_TAG_SIZE
    }

    // Colocación escrita siempre: plainSize u64BE en 32..39 y reserva
    // a cero en 40..43, como wdFotos 0.7.0. Al leer, si el tamaño
    // cifrado conocido no cuadra con esa colocación, se prueba por
    // robustez plainSize en 36..43 (igual que wdFotos) y se acepta
    // solo si entonces el tamaño total cuadra exacto. La cabecera
    // cruda de 44 bytes, reserva incluida, sigue siendo la de la AAD.
    fun parseWdf2Header(head: ByteArray, cipherSize: Long = -1): Wdf2Header {
        require(head.size >= WDF2_HEADER_SIZE && isWdf2(head)) {
            "formato WDF2 no reconocido"
        }
        val raw = head.copyOf(WDF2_HEADER_SIZE)
        val chunkSize = u32be(raw, 28)
        require(chunkSize in 1..(16 * 1024 * 1024)) {
            "chunkSize WDF2 no válido: $chunkSize"
        }
        fun headerWith(plainSize: Long) = Wdf2Header(
            raw = raw,
            salt = raw.copyOfRange(4, 20),
            noncePrefix = raw.copyOfRange(20, 28),
            chunkSize = chunkSize.toInt(),
            plainSize = plainSize
        )
        val plainSize = u64be(raw, 32)
        require(plainSize >= 0) { "plainSize WDF2 no válido" }
        val header = headerWith(plainSize)
        if (cipherSize > 0 && header.cipherSize != cipherSize) {
            val alternative = headerWith(u64be(raw, 36))
            if (alternative.plainSize >= 0 &&
                alternative.cipherSize == cipherSize
            ) {
                return alternative
            }
        }
        return header
    }

    fun wdf2CipherSize(plainSize: Long): Long {
        val chunks = if (plainSize == 0L) 0
        else (plainSize + WDF2_CHUNK_SIZE - 1) / WDF2_CHUNK_SIZE
        return WDF2_HEADER_SIZE + plainSize + chunks * WDF2_TAG_SIZE
    }

    private fun u32be(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xff) shl 24) or
            ((bytes[offset + 1].toLong() and 0xff) shl 16) or
            ((bytes[offset + 2].toLong() and 0xff) shl 8) or
            (bytes[offset + 3].toLong() and 0xff)

    private fun u64be(bytes: ByteArray, offset: Int): Long =
        (u32be(bytes, offset) shl 32) or u32be(bytes, offset + 4)

    private fun putU32be(out: ByteArray, offset: Int, value: Long) {
        out[offset] = (value ushr 24).toByte()
        out[offset + 1] = (value ushr 16).toByte()
        out[offset + 2] = (value ushr 8).toByte()
        out[offset + 3] = value.toByte()
    }

    private fun putU64be(out: ByteArray, offset: Int, value: Long) {
        putU32be(out, offset, value ushr 32)
        putU32be(out, offset + 4, value)
    }

    private fun wdf2Cipher(
        mode: Int, key: SecretKeySpec, header: Wdf2Header,
        index: Long, plainLength: Int
    ): Cipher {
        val nonce = ByteArray(12)
        header.noncePrefix.copyInto(nonce, 0)
        putU32be(nonce, 8, index)
        val aad = ByteArray(AAD2.size + WDF2_HEADER_SIZE + 8 + 4)
        AAD2.copyInto(aad, 0)
        header.raw.copyInto(aad, AAD2.size)
        putU64be(aad, AAD2.size + WDF2_HEADER_SIZE, index)
        putU32be(aad, AAD2.size + WDF2_HEADER_SIZE + 8, plainLength.toLong())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, key, GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad)
        return cipher
    }

    // Descifrador WDF2 con la clave derivada una sola vez, para leer
    // bloques sueltos en cualquier orden (streaming con seek).
    class Wdf2Decryptor(val header: Wdf2Header, password: String) {
        private val key = key(password, header.salt)

        fun decryptChunk(index: Long, cipherBytes: ByteArray): ByteArray {
            val plainLength = header.plainChunkLength(index)
            require(cipherBytes.size == plainLength + WDF2_TAG_SIZE) {
                "bloque WDF2 $index incompleto: ${cipherBytes.size} bytes"
            }
            return wdf2Cipher(Cipher.DECRYPT_MODE, key, header, index, plainLength)
                .doFinal(cipherBytes)
        }
    }

    // Cifra en WDF2 por bloques de 1 MB. plainSize debe ser el tamaño
    // exacto del flujo de entrada (el del archivo verificado); si el
    // flujo da más o menos bytes se falla en visible y no se sube nada.
    fun encryptStreamV2(
        input: InputStream, output: OutputStream,
        password: String, plainSize: Long
    ) {
        require(plainSize >= 0) { "tamaño no válido para WDF2" }
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val noncePrefix = ByteArray(8).also { random.nextBytes(it) }
        val raw = ByteArray(WDF2_HEADER_SIZE)
        MAGIC2.copyInto(raw, 0)
        salt.copyInto(raw, 4)
        noncePrefix.copyInto(raw, 20)
        putU32be(raw, 28, WDF2_CHUNK_SIZE.toLong())
        putU64be(raw, 32, plainSize)
        val header = Wdf2Header(raw, salt, noncePrefix, WDF2_CHUNK_SIZE, plainSize)
        val key = key(password, salt)
        output.write(raw)
        val buffer = ByteArray(WDF2_CHUNK_SIZE)
        var index = 0L
        var remaining = plainSize
        while (remaining > 0) {
            val wanted = minOf(WDF2_CHUNK_SIZE.toLong(), remaining).toInt()
            readFully(input, buffer, wanted)
            val body = wdf2Cipher(Cipher.ENCRYPT_MODE, key, header, index, wanted)
                .doFinal(buffer, 0, wanted)
            output.write(body)
            remaining -= wanted
            index++
        }
        require(input.read() < 0) {
            "el archivo cambió de tamaño durante el cifrado WDF2"
        }
        output.flush()
    }

    // Descifra un WDF2 completo en orden (descarga entera/compartir).
    fun decryptStreamV2(
        input: InputStream, output: OutputStream, password: String,
        cipherSize: Long = -1
    ) {
        val raw = ByteArray(WDF2_HEADER_SIZE)
        readFully(input, raw, raw.size)
        val header = parseWdf2Header(raw, cipherSize)
        val decryptor = Wdf2Decryptor(header, password)
        for (index in 0 until header.chunkCount) {
            val cipherBytes = ByteArray(header.cipherChunkLength(index))
            readFully(input, cipherBytes, cipherBytes.size)
            output.write(decryptor.decryptChunk(index, cipherBytes))
        }
        output.flush()
    }

    private fun readFully(input: InputStream, buffer: ByteArray, length: Int) {
        var read = 0
        while (read < length) {
            val n = input.read(buffer, read, length - read)
            require(n >= 0) { "archivo truncado" }
            read += n
        }
    }

    // PBKDF2-HMAC-SHA256 a mano: el proveedor de Android no garantiza
    // PBKDF2WithHmacSHA256 en todas las versiones y así el resultado es
    // idéntico al de pho (pointycastle) siempre.
    private fun key(password: String, salt: ByteArray): SecretKeySpec {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(password.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        var u = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
        val out = u.copyOf()
        repeat(ITERATIONS - 1) {
            u = mac.doFinal(u)
            for (i in out.indices) out[i] = (out[i].toInt() xor u[i].toInt()).toByte()
        }
        return SecretKeySpec(out, "AES")
    }

    private fun cipher(mode: Int, password: String, salt: ByteArray, nonce: ByteArray): Cipher {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, key(password, salt), GCMParameterSpec(128, nonce))
        cipher.updateAAD(AAD)
        return cipher
    }

    fun encryptBytes(plain: ByteArray, password: String): ByteArray {
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val nonce = ByteArray(12).also { random.nextBytes(it) }
        val body = cipher(Cipher.ENCRYPT_MODE, password, salt, nonce).doFinal(plain)
        return MAGIC + salt + nonce + body
    }

    fun decryptBytes(data: ByteArray, password: String): ByteArray {
        require(data.size >= 48 && isWdf1(data)) { "formato WDF1 no reconocido" }
        val salt = data.copyOfRange(4, 20)
        val nonce = data.copyOfRange(20, 32)
        return cipher(Cipher.DECRYPT_MODE, password, salt, nonce)
            .doFinal(data.copyOfRange(32, data.size))
    }

    // Cifra por trozos sin cargar el archivo entero en memoria (vídeos
    // de hasta 2 GB por la vía cliente).
    fun encryptStream(input: InputStream, output: OutputStream, password: String) {
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val nonce = ByteArray(12).also { random.nextBytes(it) }
        val cipher = cipher(Cipher.ENCRYPT_MODE, password, salt, nonce)
        output.write(MAGIC)
        output.write(salt)
        output.write(nonce)
        pump(input, output, cipher)
    }

    fun decryptStream(input: InputStream, output: OutputStream, password: String) {
        val header = ByteArray(32)
        var read = 0
        while (read < header.size) {
            val n = input.read(header, read, header.size - read)
            if (n < 0) break
            read += n
        }
        require(read == 32 && isWdf1(header)) { "formato WDF1 no reconocido" }
        val salt = header.copyOfRange(4, 20)
        val nonce = header.copyOfRange(20, 32)
        pump(input, output, cipher(Cipher.DECRYPT_MODE, password, salt, nonce))
    }

    private fun pump(input: InputStream, output: OutputStream, cipher: Cipher) {
        val buffer = ByteArray(256 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (n > 0) cipher.update(buffer, 0, n)?.let { output.write(it) }
        }
        cipher.doFinal()?.let { output.write(it) }
        output.flush()
    }

    fun head(file: File): ByteArray = file.inputStream().use { input ->
        val buffer = ByteArray(48)
        var read = 0
        while (read < buffer.size) {
            val n = input.read(buffer, read, buffer.size - read)
            if (n < 0) break
            read += n
        }
        buffer.copyOf(read)
    }
}
