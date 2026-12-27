package com.nuvio.app.features.plugins

import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFails

class AesGcmTest {
    private val random = Random(7)

    @Test
    fun matchesThePlatformCipher() {
        for (keyBytes in listOf(16, 32)) for (ivBytes in listOf(12, 16)) for (size in listOf(0, 1, 16, 33, 4096)) {
            val key = random.nextBytes(keyBytes)
            val iv = random.nextBytes(ivBytes)
            val data = random.nextBytes(size)
            val expected = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
                doFinal(data)
            }
            val encrypted = aesGcmEncrypt(iv, data, blockCipher(key))
            assertContentEquals(expected, encrypted)
            assertContentEquals(data, aesGcmDecrypt(iv, encrypted, blockCipher(key)))
        }
    }

    @Test
    fun changedDataIsRefused() {
        val key = random.nextBytes(16)
        val iv = random.nextBytes(12)
        val encrypted = aesGcmEncrypt(iv, random.nextBytes(40), blockCipher(key))
        encrypted[3] = (encrypted[3] + 1).toByte()
        assertFails { aesGcmDecrypt(iv, encrypted, blockCipher(key)) }
    }

    private fun blockCipher(key: ByteArray): (ByteArray) -> ByteArray = { blocks ->
        Cipher.getInstance("AES/ECB/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
            doFinal(blocks)
        }
    }
}
