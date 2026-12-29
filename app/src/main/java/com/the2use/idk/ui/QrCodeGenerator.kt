package com.the2use.idk.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Pure-Kotlin QR Code encoder (Versions 1..4, Byte mode, ECC Level L).
 * Handles URLs up to 78 UTF-8 bytes with zero external dependencies.
 */
object QrCodeGenerator {

    private data class VersionSpec(
        val version: Int,
        val size: Int,
        val dataCodewords: Int,
        val eccCodewords: Int,
        val alignmentCenters: IntArray
    )

    // Single-block ECC Level L tables for Versions 1..4
    private val SPECS = listOf(
        VersionSpec(1, 21, 19, 7, intArrayOf()),
        VersionSpec(2, 25, 34, 10, intArrayOf(6, 18)),
        VersionSpec(3, 29, 55, 15, intArrayOf(6, 22)),
        VersionSpec(4, 33, 80, 20, intArrayOf(6, 26))
    )

    private val GF_EXP = IntArray(512)
    private val GF_LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            GF_EXP[i] = x
            GF_LOG[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) {
            GF_EXP[i] = GF_EXP[i - 255]
        }
    }

    fun encode(text: String): Array<BooleanArray>? {
        val dataBytes = text.toByteArray(Charsets.UTF_8)
        // Byte mode overhead: 4 bits mode + 8 bits len + 4 bits terminator (worst case 2 bytes)
        val spec = SPECS.firstOrNull { dataBytes.size + 2 <= it.dataCodewords } ?: return null

        val codewords = buildCodewords(dataBytes, spec)
        val ecc = reedSolomon(codewords, spec.eccCodewords)
        val allBytes = ByteArray(codewords.size + ecc.size)
        System.arraycopy(codewords, 0, allBytes, 0, codewords.size)
        System.arraycopy(ecc, 0, allBytes, codewords.size, ecc.size)

        val size = spec.size
        val base = Array(size) { BooleanArray(size) }
        val reserved = Array(size) { BooleanArray(size) }

        placeFinder(base, reserved, 0, 0)
        placeFinder(base, reserved, size - 7, 0)
        placeFinder(base, reserved, 0, size - 7)

        // Timing patterns
        for (i in 8 until size - 8) {
            val dark = (i % 2 == 0)
            base[6][i] = dark
            reserved[6][i] = true
            base[i][6] = dark
            reserved[i][6] = true
        }

        // Alignment patterns (skip corners overlapping finder patterns)
        val centers = spec.alignmentCenters
        if (centers.isNotEmpty()) {
            for (r in centers) {
                for (c in centers) {
                    if (reserved[r][c]) continue
                    placeAlignment(base, reserved, r, c)
                }
            }
        }

        // Dark module
        base[4 * spec.version + 9][8] = true
        reserved[4 * spec.version + 9][8] = true

        // Reserve format information areas
        for (i in 0..8) {
            if (i != 6) {
                reserved[8][i] = true
                reserved[i][8] = true
            }
        }
        for (i in size - 8 until size) {
            reserved[8][i] = true
            reserved[i][8] = true
        }

        // Place data bits in zig-zag columns
        val bits = BooleanArray(allBytes.size * 8)
        for (i in allBytes.indices) {
            val b = allBytes[i].toInt() and 0xFF
            for (bit in 0..7) {
                bits[i * 8 + bit] = ((b ushr (7 - bit)) and 1) == 1
            }
        }

        var bitIdx = 0
        var col = size - 1
        var upward = true
        while (col > 0) {
            if (col == 6) col-- // Skip vertical timing pattern
            val rowRange = if (upward) (size - 1 downTo 0) else (0 until size)
            for (row in rowRange) {
                for (dc in 0..1) {
                    val c = col - dc
                    if (!reserved[row][c]) {
                        base[row][c] = if (bitIdx < bits.size) bits[bitIdx++] else false
                    }
                }
            }
            col -= 2
            upward = !upward
        }

        // Choose mask pattern with lowest penalty (evaluate masks 0..7)
        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestMatrix: Array<BooleanArray>? = null
        for (mask in 0..7) {
            val candidate = Array(size) { r -> base[r].copyOf() }
            for (r in 0 until size) {
                for (c in 0 until size) {
                    if (!reserved[r][c] && shouldFlip(mask, r, c)) {
                        candidate[r][c] = !candidate[r][c]
                    }
                }
            }
            writeFormatInfo(candidate, mask)
            val penalty = computePenalty(candidate)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestMask = mask
                bestMatrix = candidate
            }
        }
        bestMatrix?.let { writeFormatInfo(it, bestMask) }
        return bestMatrix
    }

    private fun buildCodewords(data: ByteArray, spec: VersionSpec): ByteArray {
        val bits = ArrayList<Boolean>(spec.dataCodewords * 8)
        // Mode 0100 (Byte)
        appendBits(bits, 0b0100, 4)
        // Length (8 bits for versions 1..9)
        appendBits(bits, data.size, 8)
        data.forEach { b -> appendBits(bits, b.toInt() and 0xFF, 8) }

        val maxBits = spec.dataCodewords * 8
        val termLen = minOf(4, maxBits - bits.size)
        appendBits(bits, 0, termLen)
        while (bits.size % 8 != 0) bits.add(false)

        val out = ByteArray(spec.dataCodewords)
        val byteCount = bits.size / 8
        for (i in 0 until byteCount) {
            var v = 0
            for (b in 0..7) {
                v = (v shl 1) or if (bits[i * 8 + b]) 1 else 0
            }
            out[i] = v.toByte()
        }
        val padBytes = intArrayOf(0xEC, 0x11)
        var p = 0
        for (i in byteCount until spec.dataCodewords) {
            out[i] = padBytes[p % 2].toByte()
            p++
        }
        return out
    }

    private fun appendBits(target: MutableList<Boolean>, value: Int, count: Int) {
        for (i in count - 1 downTo 0) {
            target.add(((value ushr i) and 1) == 1)
        }
    }

    private fun reedSolomon(data: ByteArray, eccLen: Int): ByteArray {
        var gen = intArrayOf(1)
        for (i in 0 until eccLen) {
            val next = IntArray(gen.size + 1)
            val factor = GF_EXP[i]
            for (j in gen.indices) {
                next[j] = next[j] xor gen[j]
                next[j + 1] = next[j + 1] xor gfMul(gen[j], factor)
            }
            gen = next
        }

        val rem = IntArray(eccLen)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor rem[0]
            System.arraycopy(rem, 1, rem, 0, eccLen - 1)
            rem[eccLen - 1] = 0
            if (factor != 0) {
                for (j in 0 until eccLen) {
                    rem[j] = rem[j] xor gfMul(gen[j + 1], factor)
                }
            }
        }
        return ByteArray(eccLen) { rem[it].toByte() }
    }

    private fun gfMul(a: Int, b: Int): Int {
        if (a == 0 || b == 0) return 0
        return GF_EXP[GF_LOG[a] + GF_LOG[b]]
    }

    private fun placeFinder(m: Array<BooleanArray>, res: Array<BooleanArray>, row: Int, col: Int) {
        for (dr in -1..7) {
            for (dc in -1..7) {
                val r = row + dr
                val c = col + dc
                if (r !in m.indices || c !in m.indices) continue
                val inBox = dr in 0..6 && dc in 0..6
                val dark = inBox && (dr == 0 || dr == 6 || dc == 0 || dc == 6 || (dr in 2..4 && dc in 2..4))
                m[r][c] = dark
                res[r][c] = true
            }
        }
    }

    private fun placeAlignment(m: Array<BooleanArray>, res: Array<BooleanArray>, cr: Int, cc: Int) {
        for (dr in -2..2) {
            for (dc in -2..2) {
                val r = cr + dr
                val c = cc + dc
                val dark = maxOf(kotlin.math.abs(dr), kotlin.math.abs(dc)) != 1
                m[r][c] = dark
                res[r][c] = true
            }
        }
    }

    private fun shouldFlip(mask: Int, r: Int, c: Int): Boolean = when (mask) {
        0 -> (r + c) % 2 == 0
        1 -> r % 2 == 0
        2 -> c % 3 == 0
        3 -> (r + c) % 3 == 0
        4 -> ((r / 2) + (c / 3)) % 2 == 0
        5 -> (r * c) % 2 + (r * c) % 3 == 0
        6 -> ((r * c) % 2 + (r * c) % 3) % 2 == 0
        else -> ((r + c) % 2 + (r * c) % 3) % 2 == 0
    }

    private fun writeFormatInfo(m: Array<BooleanArray>, mask: Int) {
        // ECC Level L = 01
        val data = (0b01 shl 3) or mask
        var rem = data shl 10
        val poly = 0b10100110111
        for (i in 14 downTo 10) {
            if (((rem ushr i) and 1) == 1) {
                rem = rem xor (poly shl (i - 10))
            }
        }
        val bits = ((data shl 10) or rem) xor 0b101010000010010
        val size = m.size

        // Around top-left finder
        val topLeftRows = intArrayOf(8, 8, 8, 8, 8, 8, 8, 8, 7, 5, 4, 3, 2, 1, 0)
        val topLeftCols = intArrayOf(0, 1, 2, 3, 4, 5, 7, 8, 8, 8, 8, 8, 8, 8, 8)
        for (i in 0 until 15) {
            val dark = ((bits ushr (14 - i)) and 1) == 1
            m[topLeftRows[i]][topLeftCols[i]] = dark
        }

        // Bottom-left and top-right
        for (i in 0 until 7) {
            val dark = ((bits ushr (14 - i)) and 1) == 1
            m[size - 1 - i][8] = dark
        }
        for (i in 7 until 15) {
            val dark = ((bits ushr (14 - i)) and 1) == 1
            m[8][size - 15 + i] = dark
        }
    }

    private fun computePenalty(m: Array<BooleanArray>): Int {
        var penalty = 0
        val size = m.size
        for (r in 0 until size) {
            var run = 1
            for (c in 1 until size) {
                if (m[r][c] == m[r][c - 1]) {
                    run++
                    if (run == 5) penalty += 3 else if (run > 5) penalty += 1
                } else run = 1
            }
        }
        for (c in 0 until size) {
            var run = 1
            for (r in 1 until size) {
                if (m[r][c] == m[r - 1][c]) {
                    run++
                    if (run == 5) penalty += 3 else if (run > 5) penalty += 1
                } else run = 1
            }
        }
        for (r in 0 until size - 1) {
            for (c in 0 until size - 1) {
                val v = m[r][c]
                if (v == m[r][c + 1] && v == m[r + 1][c] && v == m[r + 1][c + 1]) {
                    penalty += 3
                }
            }
        }
        return penalty
    }
}

@Composable
fun QrCodeView(
    content: String,
    modifier: Modifier = Modifier,
    size: Dp = 188.dp
) {
    val matrix = remember(content) { QrCodeGenerator.encode(content) }
    if (matrix == null) return

    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White)
            .padding(12.dp)
    ) {
        Canvas(modifier = Modifier.size(size - 24.dp)) {
            val modules = matrix.size
            val cellSize = this.size.width / modules
            for (r in 0 until modules) {
                for (c in 0 until modules) {
                    if (matrix[r][c]) {
                        drawRect(
                            color = Color.Black,
                            topLeft = Offset(c * cellSize, r * cellSize),
                            size = Size(cellSize + 0.5f, cellSize + 0.5f)
                        )
                    }
                }
            }
        }
    }
}
