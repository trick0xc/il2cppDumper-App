package com.dhg0x.il2cpp.unity.texture

/**
 * BC7 (BPTC), o mesmo algoritmo e as mesmas tabelas de particao do bimg /
 * texture2ddecoder (licenca MIT, K0lb3 e Branimir Karadzic), conferido bloco a
 * bloco contra o texture2ddecoder 1.0.6.
 */
internal object Bc7Decoder {

    // numSubsets, partitionBits, rotationBits, indexSelectionBits, colorBits, alphaBits,
    // endpointPBits, sharedPBits, indexBits0, indexBits1
    private val MODES = arrayOf(
        intArrayOf(3, 4, 0, 0, 4, 0, 1, 0, 3, 0),
        intArrayOf(2, 6, 0, 0, 6, 0, 0, 1, 3, 0),
        intArrayOf(3, 6, 0, 0, 5, 0, 0, 0, 2, 0),
        intArrayOf(2, 6, 0, 0, 7, 0, 1, 0, 2, 0),
        intArrayOf(1, 0, 2, 1, 5, 6, 0, 0, 2, 3),
        intArrayOf(1, 0, 2, 0, 7, 8, 0, 0, 2, 2),
        intArrayOf(1, 0, 0, 0, 7, 7, 1, 0, 4, 0),
        intArrayOf(2, 6, 0, 0, 5, 5, 1, 0, 2, 0)
    )

    private val FACTORS = arrayOf(
        intArrayOf(0, 21, 43, 64),
        intArrayOf(0, 9, 18, 27, 37, 46, 55, 64),
        intArrayOf(0, 4, 9, 13, 17, 21, 26, 30, 34, 38, 43, 47, 51, 55, 60, 64)
    )

    private val P2 = intArrayOf(
        0xCCCC, 0x8888, 0xEEEE, 0xECC8, 0xC880, 0xFEEC, 0xFEC8, 0xEC80,
        0xC800, 0xFFEC, 0xFE80, 0xE800, 0xFFE8, 0xFF00, 0xFFF0, 0xF000,
        0xF710, 0x008E, 0x7100, 0x08CE, 0x008C, 0x7310, 0x3100, 0x8CCE,
        0x088C, 0x3110, 0x6666, 0x366C, 0x17E8, 0x0FF0, 0x718E, 0x399C,
        0xAAAA, 0xF0F0, 0x5A5A, 0x33CC, 0x3C3C, 0x55AA, 0x9696, 0xA55A,
        0x73CE, 0x13C8, 0x324C, 0x3BDC, 0x6996, 0xC33C, 0x9966, 0x0660,
        0x0272, 0x04E4, 0x4E40, 0x2720, 0xC936, 0x936C, 0x39C6, 0x639C,
        0x9336, 0x9CC6, 0x817E, 0xE718, 0xCCF0, 0x0FCC, 0x7744, 0xEE22,
    )

    private val A2 = intArrayOf(
        15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15,
        15, 2, 8, 2, 2, 8, 8, 15, 2, 8, 2, 2, 8, 8, 2, 2,
        15, 15, 6, 8, 2, 8, 15, 15, 2, 8, 2, 2, 2, 15, 15, 6,
        6, 2, 6, 8, 15, 15, 2, 2, 15, 15, 15, 15, 15, 2, 2, 15,
    )

    private val P3 = longArrayOf(
        0xAA685050L, 0x6A5A5040L, 0x5A5A4200L, 0x5450A0A8L,
        0xA5A50000L, 0xA0A05050L, 0x5555A0A0L, 0x5A5A5050L,
        0xAA550000L, 0xAA555500L, 0xAAAA5500L, 0x90909090L,
        0x94949494L, 0xA4A4A4A4L, 0xA9A59450L, 0x2A0A4250L,
        0xA5945040L, 0x0A425054L, 0xA5A5A500L, 0x55A0A0A0L,
        0xA8A85454L, 0x6A6A4040L, 0xA4A45000L, 0x1A1A0500L,
        0x0050A4A4L, 0xAAA59090L, 0x14696914L, 0x69691400L,
        0xA08585A0L, 0xAA821414L, 0x50A4A450L, 0x6A5A0200L,
        0xA9A58000L, 0x5090A0A8L, 0xA8A09050L, 0x24242424L,
        0x00AA5500L, 0x24924924L, 0x24499224L, 0x50A50A50L,
        0x500AA550L, 0xAAAA4444L, 0x66660000L, 0xA5A0A5A0L,
        0x50A050A0L, 0x69286928L, 0x44AAAA44L, 0x66666600L,
        0xAA444444L, 0x54A854A8L, 0x95809580L, 0x96969600L,
        0xA85454A8L, 0x80959580L, 0xAA141414L, 0x96960000L,
        0xAAAA1414L, 0xA05050A0L, 0xA0A5A5A0L, 0x96000000L,
        0x40804080L, 0xA9A8A9A8L, 0xAAAAAA44L, 0x2A4A5254L,
    )

    private val A3 = arrayOf(
        intArrayOf(
        3, 3, 15, 15, 8, 3, 15, 15, 8, 8, 6, 6, 6, 5, 3, 3,
        3, 3, 8, 15, 3, 3, 6, 10, 5, 8, 8, 6, 8, 5, 15, 15,
        8, 15, 3, 5, 6, 10, 8, 15, 15, 3, 15, 5, 15, 15, 15, 15,
        3, 15, 5, 5, 5, 8, 5, 10, 5, 10, 8, 13, 15, 12, 3, 3,
        ),
        intArrayOf(
        15, 8, 8, 3, 15, 15, 3, 8, 15, 15, 15, 15, 15, 15, 15, 8,
        15, 8, 15, 3, 15, 8, 15, 8, 3, 15, 6, 10, 15, 15, 10, 8,
        15, 3, 15, 10, 10, 8, 9, 10, 6, 15, 8, 15, 3, 6, 6, 8,
        15, 3, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 3, 15, 15, 8,
        )
    )

    /** Bits do bloco (LSB primeiro), como o BitReader do bimg. */
    private class Bits(private val src: ByteArray, private val base: Int) {
        var pos = 0
        fun at(bitPos: Int, count: Int): Int {
            var value = 0L
            val byte = bitPos ushr 3
            for (k in 0 until 4) {
                if (byte + k < 16) value = value or ((src[base + byte + k].toLong() and 0xFF) shl (8 * k))
            }
            return ((value ushr (bitPos and 7)) and ((1L shl count) - 1)).toInt()
        }
        fun read(count: Int): Int = at(pos, count).also { pos += count }
    }

    private fun expand(v: Int, bits: Int): Int {
        val shifted = (v shl (8 - bits)) and 0xFF
        return (shifted or (shifted ushr bits)) and 0xFF
    }

    /** Decodifica um bloco de 16 bytes em [out] (16 pixels ARGB). */
    fun block(src: ByteArray, offset: Int, out: IntArray) {
        val bits = Bits(src, offset)
        var mode = 0
        while (mode < 8 && bits.read(1) == 0) mode++
        if (mode == 8) {
            java.util.Arrays.fill(out, 0)
            return
        }
        val mi = MODES[mode]
        val subsets = mi[0]
        val pBits = if (mi[6] != 0) mi[6] else mi[7]
        val partition = bits.read(mi[1])
        val rotation = bits.read(mi[2])
        val indexSelection = bits.read(mi[3])

        val ep = Array(4) { IntArray(6) }
        for (c in 0 until 3) for (i in 0 until subsets * 2) ep[c][i] = (bits.read(mi[4]) shl pBits) and 0xFF
        if (mi[5] != 0) {
            for (i in 0 until subsets * 2) ep[3][i] = (bits.read(mi[5]) shl pBits) and 0xFF
        } else {
            java.util.Arrays.fill(ep[3], 0xFF)
        }
        if (pBits != 0) {
            for (s in 0 until subsets) {
                val pa = bits.read(pBits)
                val pb = if (mi[7] == 0) bits.read(pBits) else pa
                for (c in 0 until 4) {
                    ep[c][s * 2] = ep[c][s * 2] or pa
                    ep[c][s * 2 + 1] = ep[c][s * 2 + 1] or pb
                }
            }
        }
        val colorBits = mi[4] + pBits
        for (c in 0 until 3) for (i in 0 until subsets * 2) ep[c][i] = expand(ep[c][i], colorBits)
        if (mi[5] != 0) {
            val alphaBits = mi[5] + pBits
            for (i in 0 until subsets * 2) ep[3][i] = expand(ep[3][i], alphaBits)
        }

        val hasSecond = mi[9] != 0
        val f0 = FACTORS[mi[8] - 2]
        val f1 = if (hasSecond) FACTORS[mi[9] - 2] else f0
        var off0 = 0
        var off1 = subsets * (16 * mi[8] - 1)
        for (idx in 0 until 16) {
            var subset = 0
            var anchorIndex = 0
            when (subsets) {
                2 -> {
                    subset = (P2[partition] ushr idx) and 1
                    anchorIndex = if (subset != 0) A2[partition] else 0
                }
                3 -> {
                    subset = ((P3[partition] ushr (2 * idx)) and 3).toInt()
                    anchorIndex = if (subset != 0) A3[subset - 1][partition] else 0
                }
            }
            val anchor = if (idx == anchorIndex) 1 else 0
            val n0 = mi[8] - anchor
            val n1 = if (hasSecond) mi[9] - anchor else 0
            val i0 = bits.at(bits.pos + off0, n0)
            val i1 = if (hasSecond) bits.at(bits.pos + off1, n1) else i0
            off0 += n0
            off1 += n1
            val fc = if (indexSelection == 0) f0[i0] else f1[i1]
            val fa = if (indexSelection == 0) f1[i1] else f0[i0]
            val s = subset * 2
            var r = (ep[0][s] * (64 - fc) + ep[0][s + 1] * fc + 32) ushr 6
            var g = (ep[1][s] * (64 - fc) + ep[1][s + 1] * fc + 32) ushr 6
            var b = (ep[2][s] * (64 - fc) + ep[2][s + 1] * fc + 32) ushr 6
            var a = (ep[3][s] * (64 - fa) + ep[3][s + 1] * fa + 32) ushr 6
            when (rotation) {
                1 -> { val t = a; a = r; r = t }
                2 -> { val t = a; a = g; g = t }
                3 -> { val t = a; a = b; b = t }
            }
            out[idx] = ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
        }
    }
}
