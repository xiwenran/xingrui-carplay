package com.shilapi.xcertplay.airplay

import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AirPlayCryptoTest {
    private val key = ByteArray(32) { (it * 7 + 3).toByte() }

    @Test
    fun openMatchesBouncyCastleWithAndWithoutAad() {
        for (aad in listOf(ByteArray(0), byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))) {
            for (counter in listOf(0L, 1L, 0x0102030405060708L)) {
                val nonce = AirPlayCrypto.nonce64(counter)
                val plain = ByteArray(1500) { (it xor counter.toInt()).toByte() }
                val sealed = bouncyCastleSeal(nonce, plain, aad)
                assertArrayEquals(plain, AirPlayCrypto.chachaOpen(key, nonce, sealed, aad))
            }
        }
    }

    @Test
    fun openRejectsTamperedFramesAndWrongAad() {
        val nonce = AirPlayCrypto.nonce64(9)
        val aad = byteArrayOf(9, 9, 9, 9)
        val sealed = bouncyCastleSeal(nonce, ByteArray(64) { it.toByte() }, aad)
        val tampered = sealed.copyOf().also { it[3] = (it[3].toInt() xor 1).toByte() }
        assertThrows(Exception::class.java) { AirPlayCrypto.chachaOpen(key, nonce, tampered, aad) }
        assertThrows(Exception::class.java) { AirPlayCrypto.chachaOpen(key, nonce, sealed, byteArrayOf(1)) }
        // A failed frame must not poison the reused per-thread cipher.
        assertArrayEquals(ByteArray(64) { it.toByte() }, AirPlayCrypto.chachaOpen(key, nonce, sealed, aad))
    }

    @Test
    fun chaChaOpenerReusesOutputBufferAndSupportsOffsetNoncePath() {
        val opener = AirPlayCrypto.ChaChaOpener(key)
        val output = ByteArray(2048)
        for (counter in listOf(0L, 1L, 42L, 0x0102030405060708L)) {
            val nonce = AirPlayCrypto.nonce64(counter)
            val aad = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x08)
            val plain = ByteArray(512) { ((it * 3) xor counter.toInt()).toByte() }
            val sealed = bouncyCastleSeal(nonce, plain, aad)
            val written = opener.open(counter, sealed, sealed.size, aad, output)
            assertArrayEquals(plain, output.copyOf(written))

            // 音频 0-GC 路径：带偏移量的密文/AAD/输出直写复用数组
            val rtpWire = ByteArray(12 + sealed.size + 8)
            System.arraycopy(aad, 0, rtpWire, 4, 8)
            System.arraycopy(sealed, 0, rtpWire, 12, sealed.size)
            val audioOut = ByteArray(12 + plain.size + 16)
            val audioWritten = opener.openWithNonce(
                nonceBytes = nonce,
                ciphertextAndTag = rtpWire,
                ciphertextOffset = 12,
                ciphertextLength = sealed.size,
                aad = rtpWire,
                aadOffset = 4,
                aadLength = 8,
                output = audioOut,
                outputOffset = 12,
            )
            assertArrayEquals(plain, audioOut.copyOfRange(12, 12 + audioWritten))
        }

        // 篡改密文拒绝后，复用实例状态仍干净可用
        val validNonce = AirPlayCrypto.nonce64(99L)
        val validAad = byteArrayOf(1, 2, 3, 4)
        val validPlain = ByteArray(64) { (it + 5).toByte() }
        val validSealed = bouncyCastleSeal(validNonce, validPlain, validAad)
        val tampered = validSealed.copyOf().also { it[0] = (it[0].toInt() xor 0xff).toByte() }
        assertThrows(Exception::class.java) { opener.open(99L, tampered, tampered.size, validAad, output) }
        val okLen = opener.open(99L, validSealed, validSealed.size, validAad, output)
        assertArrayEquals(validPlain, output.copyOf(okLen))
    }

    private fun bouncyCastleSeal(nonce: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray {
        val cipher = ChaCha20Poly1305()
        cipher.init(true, AEADParameters(KeyParameter(key), 128, nonce, aad))
        val output = ByteArray(cipher.getOutputSize(plain.size))
        val length = cipher.processBytes(plain, 0, plain.size, output, 0)
        cipher.doFinal(output, length)
        return output
    }
}
