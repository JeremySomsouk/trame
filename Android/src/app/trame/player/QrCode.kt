package app.trame.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

/**
 * Self-contained ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level M, Versions 1–8).
 */
internal object QrCode {
    private data class Spec(
        val version: Int,
        val size: Int,
        val g1Blocks: Int,
        val g1Data: Int,
        val g2Blocks: Int,
        val g2Data: Int,
        val ecPerBlock: Int,
        val align: IntArray
    ) {
        val totalData get() = g1Blocks * g1Data + g2Blocks * g2Data
        val totalBlocks get() = g1Blocks + g2Blocks
    }

    private val specs = listOf(
        Spec(1, 21, 1, 16, 0, 0, 10, intArrayOf()),
        Spec(2, 25, 1, 28, 0, 0, 16, intArrayOf(6, 18)),
        Spec(3, 29, 1, 44, 0, 0, 26, intArrayOf(6, 22)),
        Spec(4, 33, 2, 32, 0, 0, 18, intArrayOf(6, 26)),
        Spec(5, 37, 2, 43, 0, 0, 24, intArrayOf(6, 30)),
        Spec(6, 41, 4, 27, 0, 0, 16, intArrayOf(6, 34)),
        Spec(7, 45, 4, 31, 0, 0, 18, intArrayOf(6, 22, 38)),
        Spec(8, 49, 2, 38, 2, 39, 22, intArrayOf(6, 24, 42))
    )

    fun encode(text: String): Array<BooleanArray> {
        require(text.isNotEmpty()) { "QR payload must not be empty" }
        val payload = text.toByteArray(Charsets.UTF_8)
        val spec = specs.firstOrNull { payload.size + 2 <= it.totalData }
            ?: throw IllegalArgumentException("QR payload too long (${payload.size} bytes)")

        val bits = ArrayList<Int>(spec.totalData * 8)
        fun pushBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) bits.add((value ushr i) and 1)
        }
        pushBits(0b0100, 4)
        pushBits(payload.size, 8)
        for (b in payload) pushBits(b.toInt() and 0xff, 8)
        val capacityBits = spec.totalData * 8
        val terminator = minOf(4, capacityBits - bits.size)
        pushBits(0, terminator)
        while (bits.size % 8 != 0) bits.add(0)
        var padByte = 0xEC
        while (bits.size < capacityBits) {
            pushBits(padByte, 8)
            padByte = if (padByte == 0xEC) 0x11 else 0xEC
        }

        val dataBytes = ByteArray(spec.totalData) { idx ->
            var v = 0
            for (b in 0 until 8) v = (v shl 1) or bits[idx * 8 + b]
            v.toByte()
        }

        val dataBlocks = ArrayList<ByteArray>(spec.totalBlocks)
        var offset = 0
        repeat(spec.g1Blocks) {
            dataBlocks.add(dataBytes.copyOfRange(offset, offset + spec.g1Data))
            offset += spec.g1Data
        }
        repeat(spec.g2Blocks) {
            dataBlocks.add(dataBytes.copyOfRange(offset, offset + spec.g2Data))
            offset += spec.g2Data
        }

        val gen = rsGenerator(spec.ecPerBlock)
        val ecBlocks = Array(dataBlocks.size) { b -> rsRemainder(dataBlocks[b], gen) }

        val maxDataLen = maxOf(spec.g1Data, spec.g2Data)
        val finalBytes = ArrayList<Int>(spec.totalData + spec.totalBlocks * spec.ecPerBlock)
        for (i in 0 until maxDataLen) {
            for (block in dataBlocks) {
                if (i < block.size) finalBytes.add(block[i].toInt() and 0xff)
            }
        }
        for (i in 0 until spec.ecPerBlock) {
            for (ec in ecBlocks) finalBytes.add(ec[i].toInt() and 0xff)
        }

        val n = spec.size
        val isFunction = Array(n) { BooleanArray(n) }
        val base = Array(n) { BooleanArray(n) }

        fun setFunc(x: Int, y: Int, dark: Boolean) {
            if (x in 0 until n && y in 0 until n) {
                base[y][x] = dark
                isFunction[y][x] = true
            }
        }

        fun drawFinder(cx: Int, cy: Int) {
            for (dy in -4..4) {
                for (dx in -4..4) {
                    val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    setFunc(cx + dx, cy + dy, dist != 2 && dist != 4)
                }
            }
        }
        drawFinder(3, 3)
        drawFinder(n - 4, 3)
        drawFinder(3, n - 4)

        for (i in 0 until n) {
            if (!isFunction[6][i]) setFunc(i, 6, i % 2 == 0)
            if (!isFunction[i][6]) setFunc(6, i, i % 2 == 0)
        }

        val align = spec.align
        for (ay in align) {
            for (ax in align) {
                if ((ax == 6 && ay == 6) || (ax == 6 && ay == n - 7) || (ax == n - 7 && ay == 6)) continue
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                        setFunc(ax + dx, ay + dy, dist != 1)
                    }
                }
            }
        }

        // Reserve format info areas and dark module
        for (i in 0..8) {
            if (i != 6) {
                isFunction[8][i] = true
                isFunction[i][8] = true
            }
        }
        for (i in n - 8 until n) {
            isFunction[8][i] = true
            isFunction[i][8] = true
        }
        setFunc(8, n - 8, true)

        // Place data bits in upward/downward 2-column zig-zag
        var bitIndex = 0
        val totalBits = finalBytes.size * 8
        var right = n - 1
        var upward = true
        while (right >= 1) {
            if (right == 6) right--
            for (step in 0 until n) {
                val y = if (upward) n - 1 - step else step
                for (dx in 0..1) {
                    val x = right - dx
                    if (!isFunction[y][x]) {
                        val dark = if (bitIndex < totalBits) {
                            ((finalBytes[bitIndex ushr 3] ushr (7 - (bitIndex and 7))) and 1) != 0
                        } else false
                        base[y][x] = dark
                        bitIndex++
                    }
                }
            }
            upward = !upward
            right -= 2
        }

        var bestMatrix: Array<BooleanArray>? = null
        var bestPenalty = Int.MAX_VALUE
        for (mask in 0..7) {
            val candidate = Array(n) { y ->
                BooleanArray(n) { x ->
                    val invert = !isFunction[y][x] && when (mask) {
                        0 -> (x + y) % 2 == 0
                        1 -> y % 2 == 0
                        2 -> x % 3 == 0
                        3 -> (x + y) % 3 == 0
                        4 -> ((y / 2) + (x / 3)) % 2 == 0
                        5 -> ((x * y) % 2) + ((x * y) % 3) == 0
                        6 -> (((x * y) % 2) + ((x * y) % 3)) % 2 == 0
                        else -> (((x + y) % 2) + ((x * y) % 3)) % 2 == 0
                    }
                    base[y][x] xor invert
                }
            }
            drawFormatBits(candidate, mask)
            val score = penalty(candidate)
            if (score < bestPenalty) {
                bestPenalty = score
                bestMatrix = candidate
            }
        }
        return bestMatrix!!
    }

    fun toBitmap(text: String, pixelSize: Int = 512): Bitmap {
        val matrix = encode(text)
        val n = matrix.size
        val quiet = 4
        val totalModules = n + quiet * 2
        val modulePx = (pixelSize.coerceAtLeast(totalModules * 4) / totalModules).coerceAtLeast(4)
        val actualSize = modulePx * totalModules
        val bmp = Bitmap.createBitmap(actualSize, actualSize, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply {
            color = Color.BLACK
            style = Paint.Style.FILL
            isAntiAlias = false
        }
        for (y in 0 until n) {
            for (x in 0 until n) {
                if (matrix[y][x]) {
                    val left = (x + quiet) * modulePx.toFloat()
                    val top = (y + quiet) * modulePx.toFloat()
                    canvas.drawRect(left, top, left + modulePx, top + modulePx, paint)
                }
            }
        }
        return bmp
    }

    private fun drawFormatBits(matrix: Array<BooleanArray>, mask: Int) {
        // ECC Level M = 00
        val data = (0b00 shl 3) or mask
        var rem = data
        repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * 0x537) }
        val bits = ((data shl 10) or rem) xor 0x5412
        val n = matrix.size
        for (i in 0..5) matrix[i][8] = ((bits ushr i) and 1) != 0
        matrix[7][8] = ((bits ushr 6) and 1) != 0
        matrix[8][8] = ((bits ushr 7) and 1) != 0
        matrix[8][7] = ((bits ushr 8) and 1) != 0
        for (i in 9..14) matrix[8][14 - i] = ((bits ushr i) and 1) != 0

        for (i in 0..7) matrix[8][n - 1 - i] = ((bits ushr i) and 1) != 0
        for (i in 8..14) matrix[n - 15 + i][8] = ((bits ushr i) and 1) != 0
        matrix[n - 8][8] = true
    }

    private fun penalty(m: Array<BooleanArray>): Int {
        val n = m.size
        var score = 0
        // Rule 1: 5+ adjacent same-color modules
        for (y in 0 until n) {
            var run = 1
            for (x in 1 until n) {
                if (m[y][x] == m[y][x - 1]) {
                    run++
                    if (run == 5) score += 3 else if (run > 5) score += 1
                } else run = 1
            }
        }
        for (x in 0 until n) {
            var run = 1
            for (y in 1 until n) {
                if (m[y][x] == m[y - 1][x]) {
                    run++
                    if (run == 5) score += 3 else if (run > 5) score += 1
                } else run = 1
            }
        }
        // Rule 2: 2x2 blocks
        for (y in 0 until n - 1) {
            for (x in 0 until n - 1) {
                val c = m[y][x]
                if (c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1]) score += 3
            }
        }
        // Rule 3: 1:1:3:1:1 finder-like pattern with 4 light modules on either side
        for (y in 0 until n) {
            var bits = 0
            for (x in 0 until n) {
                bits = ((bits shl 1) and 0x7ff) or (if (m[y][x]) 1 else 0)
                if (x >= 10 && (bits == 0b10111010000 || bits == 0b00001011101)) score += 40
            }
        }
        for (x in 0 until n) {
            var bits = 0
            for (y in 0 until n) {
                bits = ((bits shl 1) and 0x7ff) or (if (m[y][x]) 1 else 0)
                if (y >= 10 && (bits == 0b10111010000 || bits == 0b00001011101)) score += 40
            }
        }
        // Rule 4: dark/light balance
        var dark = 0
        for (row in m) for (cell in row) if (cell) dark++
        val total = n * n
        val k = (kotlin.math.abs(dark * 20 - total * 10) + total - 1) / total - 1
        score += maxOf(0, k) * 10
        return score
    }

    private fun gfMul(a: Int, b: Int): Int {
        var x = a
        var y = b
        var r = 0
        while (y != 0) {
            if ((y and 1) != 0) r = r xor x
            x = x shl 1
            if ((x and 0x100) != 0) x = x xor 0x11d
            y = y ushr 1
        }
        return r
    }

    private fun rsGenerator(degree: Int): IntArray {
        var poly = intArrayOf(1)
        var root = 1
        repeat(degree) {
            val next = IntArray(poly.size + 1)
            for (i in poly.indices) {
                next[i] = next[i] xor poly[i]
                next[i + 1] = next[i + 1] xor gfMul(poly[i], root)
            }
            poly = next
            root = gfMul(root, 2)
        }
        return poly
    }

    private fun rsRemainder(data: ByteArray, gen: IntArray): ByteArray {
        val ecLen = gen.size - 1
        val rem = IntArray(ecLen)
        for (b in data) {
            val factor = (b.toInt() and 0xff) xor rem[0]
            System.arraycopy(rem, 1, rem, 0, ecLen - 1)
            rem[ecLen - 1] = 0
            for (i in 0 until ecLen) {
                rem[i] = rem[i] xor gfMul(gen[i + 1], factor)
            }
        }
        return ByteArray(ecLen) { rem[it].toByte() }
    }
}
