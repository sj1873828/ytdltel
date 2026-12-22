package com.deniscerri.ytdl

import com.deniscerri.ytdl.telegram.WdfCrypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.random.Random

// Formato WDF2 común con wdFotos: cabecera de 44 bytes y bloques de
// 1 MB descifrables en cualquier orden (streaming con seek).
class WdfCryptoV2Test {

    private val password = "contraseña-de-prueba"

    @Test
    fun headerAndRoundTripAcrossChunks() {
        val plain = Random(42).nextBytes(WdfCrypto.WDF2_CHUNK_SIZE + 12345)
        val out = ByteArrayOutputStream()
        WdfCrypto.encryptStreamV2(
            ByteArrayInputStream(plain), out, password, plain.size.toLong()
        )
        val cipher = out.toByteArray()
        assertTrue(WdfCrypto.isWdf2(cipher))
        assertEquals(WdfCrypto.wdf2CipherSize(plain.size.toLong()), cipher.size.toLong())

        val header = WdfCrypto.parseWdf2Header(cipher)
        assertEquals(WdfCrypto.WDF2_CHUNK_SIZE, header.chunkSize)
        assertEquals(plain.size.toLong(), header.plainSize)
        assertEquals(2L, header.chunkCount)
        // Offset cifrado del bloque i: 44 + i*(1048576+16).
        assertEquals(44L, header.cipherChunkOffset(0))
        assertEquals(44L + 1048576 + 16, header.cipherChunkOffset(1))
        // Reserva final de la cabecera a cero, como en wdFotos.
        assertTrue(cipher.copyOfRange(40, 44).all { it == 0.toByte() })

        // Descifrado completo en orden.
        val back = ByteArrayOutputStream()
        WdfCrypto.decryptStreamV2(ByteArrayInputStream(cipher), back, password)
        assertArrayEquals(plain, back.toByteArray())

        // Bloques sueltos en orden inverso, como al buscar en el vídeo.
        val decryptor = WdfCrypto.Wdf2Decryptor(header, password)
        val second = decryptor.decryptChunk(
            1,
            cipher.copyOfRange(
                header.cipherChunkOffset(1).toInt(),
                header.cipherChunkOffset(1).toInt() + header.cipherChunkLength(1)
            )
        )
        assertArrayEquals(plain.copyOfRange(WdfCrypto.WDF2_CHUNK_SIZE, plain.size), second)
        val first = decryptor.decryptChunk(
            0,
            cipher.copyOfRange(44, 44 + header.cipherChunkLength(0))
        )
        assertArrayEquals(plain.copyOfRange(0, WdfCrypto.WDF2_CHUNK_SIZE), first)
    }

    @Test
    fun alternativePlainSizePlacementOnlyWhenSizeMatches() {
        // Robustez al leer como wdFotos: si plainSize en 32..39 no
        // cuadra con el tamaño cifrado, se prueba en 36..43.
        val raw = ByteArray(44)
        "WDF2".toByteArray().copyInto(raw, 0)
        // chunkSize 1048576 en 28..31
        raw[29] = 0x10
        // plainSize alternativo 5 en 36..43; en 32..39 queda 0.
        raw[43] = 5
        val cipherSize = WdfCrypto.wdf2CipherSize(5)
        assertEquals(5L, WdfCrypto.parseWdf2Header(raw, cipherSize).plainSize)
        // Sin tamaño conocido manda la colocación wdFotos (32..39).
        assertEquals(0L, WdfCrypto.parseWdf2Header(raw).plainSize)
    }

    @Test
    fun exactChunkAndEmpty() {
        for (size in listOf(0, 1, WdfCrypto.WDF2_CHUNK_SIZE)) {
            val plain = Random(size).nextBytes(size)
            val out = ByteArrayOutputStream()
            WdfCrypto.encryptStreamV2(
                ByteArrayInputStream(plain), out, password, size.toLong()
            )
            val back = ByteArrayOutputStream()
            WdfCrypto.decryptStreamV2(
                ByteArrayInputStream(out.toByteArray()), back, password
            )
            assertArrayEquals(plain, back.toByteArray())
        }
    }
}
