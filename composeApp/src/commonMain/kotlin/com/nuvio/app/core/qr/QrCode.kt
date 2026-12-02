package com.nuvio.app.core.qr

/** Error correction levels, with the two bits the format information uses for each. */
enum class QrEcc(internal val formatBits: Int) { L(1), M(0), Q(3), H(2) }

/**
 * A QR code symbol (byte mode, versions 1 to 40). Small and dependency free, so a link can be shown as
 * a code on every platform. Based on the well known layout in ISO/IEC 18004.
 */
class QrCode private constructor(
    val version: Int,
    private val ecc: QrEcc,
    dataCodewords: ByteArray,
) {
    val size: Int = version * 4 + 17
    private val modules = Array(size) { BooleanArray(size) }
    private val isFunction = Array(size) { BooleanArray(size) }

    /** True for a dark module. Out-of-range positions are light. */
    operator fun get(x: Int, y: Int): Boolean = x in 0 until size && y in 0 until size && modules[y][x]

    init {
        drawFunctionPatterns()
        drawCodewords(addEccAndInterleave(dataCodewords))
        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        for (mask in 0 until 8) {
            applyMask(mask)
            drawFormatBits(mask)
            val penalty = penalty()
            if (penalty < bestPenalty) { bestMask = mask; bestPenalty = penalty }
            applyMask(mask)
        }
        applyMask(bestMask)
        drawFormatBits(bestMask)
    }

    private fun setFunction(x: Int, y: Int, dark: Boolean) {
        modules[y][x] = dark
        isFunction[y][x] = true
    }

    private fun drawFunctionPatterns() {
        for (i in 0 until size) {
            setFunction(6, i, i % 2 == 0)
            setFunction(i, 6, i % 2 == 0)
        }
        drawFinder(3, 3)
        drawFinder(size - 4, 3)
        drawFinder(3, size - 4)
        val positions = alignmentPositions(version)
        val n = positions.size
        for (i in 0 until n) for (j in 0 until n) {
            if ((i == 0 && j == 0) || (i == 0 && j == n - 1) || (i == n - 1 && j == 0)) continue
            drawAlignment(positions[i], positions[j])
        }
        drawFormatBits(0)
        drawVersion()
    }

    private fun drawFinder(x: Int, y: Int) {
        for (dy in -4..4) for (dx in -4..4) {
            val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
            val xx = x + dx
            val yy = y + dy
            if (xx in 0 until size && yy in 0 until size) setFunction(xx, yy, dist != 2 && dist != 4)
        }
    }

    private fun drawAlignment(x: Int, y: Int) {
        for (dy in -2..2) for (dx in -2..2) {
            setFunction(x + dx, y + dy, maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1)
        }
    }

    private fun drawFormatBits(mask: Int) {
        val data = (ecc.formatBits shl 3) or mask
        var rem = data
        repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * 0x537) }
        val bits = ((data shl 10) or rem) xor 0x5412
        fun bit(i: Int) = ((bits ushr i) and 1) != 0
        for (i in 0..5) setFunction(8, i, bit(i))
        setFunction(8, 7, bit(6))
        setFunction(8, 8, bit(7))
        setFunction(7, 8, bit(8))
        for (i in 9..14) setFunction(14 - i, 8, bit(i))
        for (i in 0..7) setFunction(size - 1 - i, 8, bit(i))
        for (i in 8..14) setFunction(8, size - 15 + i, bit(i))
        setFunction(8, size - 8, true)
    }

    private fun drawVersion() {
        if (version < 7) return
        var rem = version
        repeat(12) { rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25) }
        val bits = (version shl 12) or rem
        for (i in 0 until 18) {
            val dark = ((bits ushr i) and 1) != 0
            val a = size - 11 + i % 3
            val b = i / 3
            setFunction(a, b, dark)
            setFunction(b, a, dark)
        }
    }

    private fun addEccAndInterleave(data: ByteArray): ByteArray {
        val numBlocks = NUM_BLOCKS[ecc.ordinal][version]
        val blockEccLen = ECC_PER_BLOCK[ecc.ordinal][version]
        val rawCodewords = rawDataModules(version) / 8
        val numShortBlocks = numBlocks - rawCodewords % numBlocks
        val shortBlockLen = rawCodewords / numBlocks
        val divisor = rsDivisor(blockEccLen)
        val blocks = ArrayList<ByteArray>()
        var k = 0
        for (i in 0 until numBlocks) {
            val datLen = shortBlockLen - blockEccLen + if (i < numShortBlocks) 0 else 1
            val dat = data.copyOfRange(k, k + datLen)
            k += datLen
            val eccBytes = rsRemainder(dat, divisor)
            // Short blocks get a placeholder so every block lines up for interleaving.
            val padded = if (i < numShortBlocks) dat + ByteArray(1) else dat
            blocks.add(padded + eccBytes)
        }
        val result = ByteArray(rawCodewords)
        var r = 0
        for (i in 0 until blocks[0].size) {
            for (j in blocks.indices) {
                if (i != shortBlockLen - blockEccLen || j >= numShortBlocks) result[r++] = blocks[j][i]
            }
        }
        return result
    }

    private fun drawCodewords(data: ByteArray) {
        var i = 0
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                for (j in 0..1) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vert else vert
                    if (!isFunction[y][x] && i < data.size * 8) {
                        modules[y][x] = ((data[i ushr 3].toInt() ushr (7 - (i and 7))) and 1) != 0
                        i++
                    }
                }
            }
            right -= 2
        }
    }

    private fun applyMask(mask: Int) {
        for (y in 0 until size) for (x in 0 until size) {
            val invert = when (mask) {
                0 -> (x + y) % 2 == 0
                1 -> y % 2 == 0
                2 -> x % 3 == 0
                3 -> (x + y) % 3 == 0
                4 -> (x / 3 + y / 2) % 2 == 0
                5 -> x * y % 2 + x * y % 3 == 0
                6 -> (x * y % 2 + x * y % 3) % 2 == 0
                else -> ((x + y) % 2 + x * y % 3) % 2 == 0
            }
            if (invert && !isFunction[y][x]) modules[y][x] = !modules[y][x]
        }
    }

    // Only picks the mask, so a rough score is enough: runs, 2x2 blocks, finder look-alikes and balance.
    private fun penalty(): Int {
        var result = 0
        for (pass in 0..1) {
            fun at(a: Int, b: Int) = if (pass == 0) modules[a][b] else modules[b][a]
            for (a in 0 until size) {
                var run = 1
                for (b in 1 until size) {
                    if (at(a, b) == at(a, b - 1)) {
                        run++
                        if (run == 5) result += 3 else if (run > 5) result++
                    } else {
                        run = 1
                    }
                }
                for (b in 0..size - 11) {
                    var m1 = true
                    var m2 = true
                    for (t in 0 until 11) {
                        if (at(a, b + t) != FINDER_A[t]) m1 = false
                        if (at(a, b + t) != FINDER_B[t]) m2 = false
                    }
                    if (m1 || m2) result += 40
                }
            }
        }
        var dark = 0
        for (y in 0 until size) for (x in 0 until size) {
            if (modules[y][x]) dark++
            if (x + 1 < size && y + 1 < size) {
                val c = modules[y][x]
                if (c == modules[y][x + 1] && c == modules[y + 1][x] && c == modules[y + 1][x + 1]) result += 3
            }
        }
        val total = size * size
        result += ((kotlin.math.abs(dark * 20 - total * 10) + total - 1) / total - 1) * 10
        return result
    }

    companion object {
        private val FINDER_A = booleanArrayOf(true, false, true, true, true, false, true, false, false, false, false)
        private val FINDER_B = booleanArrayOf(false, false, false, false, true, false, true, true, true, false, true)

        private val ECC_PER_BLOCK = arrayOf(
            intArrayOf(-1, 7, 10, 15, 20, 26, 18, 20, 24, 30, 18, 20, 24, 26, 30, 22, 24, 28, 30, 28, 28, 28, 28, 30, 30, 26, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30),
            intArrayOf(-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26, 26, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28),
            intArrayOf(-1, 13, 22, 18, 26, 18, 24, 18, 22, 20, 24, 28, 26, 24, 20, 30, 24, 28, 28, 26, 30, 28, 30, 30, 30, 30, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30),
            intArrayOf(-1, 17, 28, 22, 16, 22, 28, 26, 26, 24, 28, 24, 28, 22, 24, 24, 30, 28, 28, 26, 28, 30, 24, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30),
        )
        private val NUM_BLOCKS = arrayOf(
            intArrayOf(-1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 4, 4, 4, 4, 4, 6, 6, 6, 6, 7, 8, 8, 9, 9, 10, 12, 12, 12, 13, 14, 15, 16, 17, 18, 19, 19, 20, 21, 22, 24, 25),
            intArrayOf(-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16, 17, 17, 18, 20, 21, 23, 25, 26, 28, 29, 31, 33, 35, 37, 38, 40, 43, 45, 47, 49),
            intArrayOf(-1, 1, 1, 2, 2, 4, 4, 6, 6, 8, 8, 8, 10, 12, 16, 12, 17, 16, 18, 21, 20, 23, 23, 25, 27, 29, 34, 34, 35, 38, 40, 43, 45, 48, 51, 53, 56, 59, 62, 65, 68),
            intArrayOf(-1, 1, 1, 2, 4, 4, 6, 5, 8, 8, 11, 11, 16, 16, 18, 16, 19, 21, 25, 25, 25, 34, 30, 32, 35, 37, 40, 42, 45, 48, 51, 54, 57, 60, 63, 66, 70, 74, 77, 81),
        )

        /** The code for [text] (UTF-8), at [ecc] or the strongest level below it that fits; null when too long. */
        fun encodeText(text: String, ecc: QrEcc = QrEcc.M): QrCode? =
            encodeBytes(text.encodeToByteArray(), ecc)

        fun encodeBytes(data: ByteArray, ecc: QrEcc = QrEcc.M): QrCode? {
            val levels = listOf(ecc, QrEcc.L).distinct()
            for (level in levels) {
                for (version in 1..40) {
                    val capacityBits = dataCodewords(version, level) * 8
                    val used = 4 + (if (version < 10) 8 else 16) + data.size * 8
                    if (used > capacityBits) continue
                    return QrCode(version, level, buildData(data, version, capacityBits))
                }
            }
            return null
        }

        private fun buildData(data: ByteArray, version: Int, capacityBits: Int): ByteArray {
            val bits = ArrayList<Boolean>()
            fun append(value: Int, count: Int) {
                for (i in count - 1 downTo 0) bits.add(((value ushr i) and 1) != 0)
            }
            append(0b0100, 4)
            append(data.size, if (version < 10) 8 else 16)
            data.forEach { append(it.toInt() and 0xFF, 8) }
            append(0, minOf(4, capacityBits - bits.size))
            while (bits.size % 8 != 0) bits.add(false)
            var pad = 0xEC
            while (bits.size < capacityBits) {
                append(pad, 8)
                pad = pad xor (0xEC xor 0x11)
            }
            val out = ByteArray(bits.size / 8)
            for (i in bits.indices) if (bits[i]) out[i ushr 3] = (out[i ushr 3].toInt() or (1 shl (7 - (i and 7)))).toByte()
            return out
        }

        private fun dataCodewords(version: Int, ecc: QrEcc): Int =
            rawDataModules(version) / 8 - ECC_PER_BLOCK[ecc.ordinal][version] * NUM_BLOCKS[ecc.ordinal][version]

        private fun rawDataModules(version: Int): Int {
            var result = (16 * version + 128) * version + 64
            if (version >= 2) {
                val numAlign = version / 7 + 2
                result -= (25 * numAlign - 10) * numAlign - 55
                if (version >= 7) result -= 36
            }
            return result
        }

        private fun alignmentPositions(version: Int): IntArray {
            if (version == 1) return IntArray(0)
            val numAlign = version / 7 + 2
            val step = if (version == 32) 26 else (version * 4 + numAlign * 2 + 1) / (numAlign * 2 - 2) * 2
            val result = IntArray(numAlign)
            result[0] = 6
            var pos = version * 4 + 10
            for (i in numAlign - 1 downTo 1) {
                result[i] = pos
                pos -= step
            }
            return result
        }

        private fun rsDivisor(degree: Int): IntArray {
            val result = IntArray(degree)
            result[degree - 1] = 1
            var root = 1
            repeat(degree) {
                for (j in result.indices) {
                    result[j] = gfMul(result[j], root)
                    if (j + 1 < result.size) result[j] = result[j] xor result[j + 1]
                }
                root = gfMul(root, 0x02)
            }
            return result
        }

        private fun rsRemainder(data: ByteArray, divisor: IntArray): ByteArray {
            val result = IntArray(divisor.size)
            for (b in data) {
                val factor = (b.toInt() and 0xFF) xor result[0]
                for (i in 0 until result.size - 1) result[i] = result[i + 1]
                result[result.size - 1] = 0
                for (i in result.indices) result[i] = result[i] xor gfMul(divisor[i], factor)
            }
            return ByteArray(result.size) { result[it].toByte() }
        }

        private fun gfMul(x: Int, y: Int): Int {
            var z = 0
            for (i in 7 downTo 0) {
                z = (z shl 1) xor ((z ushr 7) * 0x11D)
                z = z xor (((y ushr i) and 1) * x)
            }
            return z
        }
    }
}
