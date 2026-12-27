package com.nuvio.app.features.plugins

private const val BLOCK_BYTES = 16
private const val TAG_BYTES = 16

/**
 * AES-GCM on top of plain AES, for iOS, whose public CommonCrypto API has no GCM. [encryptBlocks]
 * encrypts each 16-byte block of its input by itself (AES-ECB without padding). The result is the
 * encrypted data followed by the 16-byte tag.
 */
internal fun aesGcmEncrypt(iv: ByteArray, data: ByteArray, encryptBlocks: (ByteArray) -> ByteArray): ByteArray {
    val gcm = AesGcm(iv, encryptBlocks)
    val encrypted = gcm.applyKeyStream(data)
    return encrypted + gcm.tag(encrypted)
}

/** The reverse of [aesGcmEncrypt]; fails when the tag doesn't fit the data. */
internal fun aesGcmDecrypt(iv: ByteArray, data: ByteArray, encryptBlocks: (ByteArray) -> ByteArray): ByteArray {
    require(data.size >= TAG_BYTES) { "Data too short for GCM decryption" }
    val encrypted = data.copyOfRange(0, data.size - TAG_BYTES)
    val gcm = AesGcm(iv, encryptBlocks)
    val expected = gcm.tag(encrypted)
    var difference = 0
    for (i in 0 until TAG_BYTES) {
        difference = difference or (expected[i].toInt() xor data[encrypted.size + i].toInt())
    }
    check(difference == 0) { "GCM tag verification failed" }
    return gcm.applyKeyStream(encrypted)
}

private class AesGcm(iv: ByteArray, private val encryptBlocks: (ByteArray) -> ByteArray) {
    private val hashKeyHigh: Long
    private val hashKeyLow: Long
    private val firstCounter: ByteArray

    init {
        val hashKey = encryptBlocks(ByteArray(BLOCK_BYTES))
        hashKeyHigh = hashKey.longAt(0)
        hashKeyLow = hashKey.longAt(8)
        firstCounter = if (iv.size == 12) {
            iv.copyOf(BLOCK_BYTES).also { it[BLOCK_BYTES - 1] = 1 }
        } else {
            hash(iv)
        }
    }

    /** Encrypts or decrypts [data]: both combine it with the same key stream. */
    fun applyKeyStream(data: ByteArray): ByteArray {
        if (data.isEmpty()) return data
        val blocks = (data.size + BLOCK_BYTES - 1) / BLOCK_BYTES
        val counters = ByteArray(blocks * BLOCK_BYTES)
        var counter = firstCounter.intAt(12)
        for (block in 0 until blocks) {
            counter++
            firstCounter.copyInto(counters, block * BLOCK_BYTES, 0, 12)
            counters.putInt(block * BLOCK_BYTES + 12, counter)
        }
        val keyStream = encryptBlocks(counters)
        return ByteArray(data.size) { (data[it].toInt() xor keyStream[it].toInt()).toByte() }
    }

    fun tag(encrypted: ByteArray): ByteArray {
        val hash = hash(encrypted)
        val mask = encryptBlocks(firstCounter)
        return ByteArray(TAG_BYTES) { (hash[it].toInt() xor mask[it].toInt()).toByte() }
    }

    /** GHASH of [data], padded with zeros, and of its length in bits. */
    private fun hash(data: ByteArray): ByteArray {
        val padded = data.copyOf((data.size + BLOCK_BYTES - 1) / BLOCK_BYTES * BLOCK_BYTES)
        var high = 0L
        var low = 0L
        fun mix(blockHigh: Long, blockLow: Long) {
            val xHigh = high xor blockHigh
            val xLow = low xor blockLow
            var factorHigh = hashKeyHigh
            var factorLow = hashKeyLow
            high = 0L
            low = 0L
            for (bit in 0 until 128) {
                val isSet = if (bit < 64) (xHigh ushr (63 - bit)) and 1L else (xLow ushr (127 - bit)) and 1L
                if (isSet == 1L) {
                    high = high xor factorHigh
                    low = low xor factorLow
                }
                val carry = factorLow and 1L
                factorLow = (factorLow ushr 1) or (factorHigh shl 63)
                factorHigh = factorHigh ushr 1
                if (carry == 1L) factorHigh = factorHigh xor (0xE1L shl 56)
            }
        }
        for (offset in padded.indices step BLOCK_BYTES) mix(padded.longAt(offset), padded.longAt(offset + 8))
        mix(0L, data.size * 8L)
        return ByteArray(BLOCK_BYTES).also {
            it.putInt(0, (high ushr 32).toInt())
            it.putInt(4, high.toInt())
            it.putInt(8, (low ushr 32).toInt())
            it.putInt(12, low.toInt())
        }
    }
}

private fun ByteArray.intAt(offset: Int): Int =
    (0 until 4).fold(0) { value, i -> (value shl 8) or (this[offset + i].toInt() and 0xFF) }

private fun ByteArray.longAt(offset: Int): Long =
    (intAt(offset).toLong() shl 32) or (intAt(offset + 4).toLong() and 0xFFFFFFFFL)

private fun ByteArray.putInt(offset: Int, value: Int) {
    for (i in 0 until 4) this[offset + i] = (value ushr (24 - 8 * i)).toByte()
}
