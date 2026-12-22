package com.deniscerri.ytdl.telegram

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

// Cifrado WDF1 idéntico al de la app Flutter (pho), para que ambas lean
// los mismos archivos: cabecera "WDF1" + sal (16) + nonce (12) +
// AES-256-GCM(cifrado‖tag 16). Clave PBKDF2-HMAC-SHA256, 120.000
// iteraciones, 32 bytes. AAD fija "wdFotos-telegram-v1".
object WdfCrypto {

    private const val ITERATIONS = 120_000
    private val MAGIC = "WDF1".toByteArray(Charsets.UTF_8)
    private val AAD = "wdFotos-telegram-v1".toByteArray(Charsets.UTF_8)
    private val random = SecureRandom()

    fun isWdf1(head: ByteArray): Boolean =
        head.size >= 4 && MAGIC.indices.all { head[it] == MAGIC[it] }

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
