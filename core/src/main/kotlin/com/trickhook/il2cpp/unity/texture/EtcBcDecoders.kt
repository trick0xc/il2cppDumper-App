package com.trickhook.il2cpp.unity.texture

/**
 * ETC1, ETC2 (RGB, punch-through alpha, EAC alpha), EAC R/RG and BC1-BC5
 * block decoders. A port of the reference logic in texture2ddecoder
 * (AssetStudio's Texture2DDecoderNative), which UnityPy also uses.
 *
 * Pixels are 0xAARRGGBB ints; "channel" c addresses bits c*8 (0 = B, 1 = G,
 * 2 = R, 3 = A), as in the C code. Output is 16 pixels in row-major order.
 */
object EtcBcDecoders {

    private val WRITE_ORDER = intArrayOf(0, 4, 8, 12, 1, 5, 9, 13, 2, 6, 10, 14, 3, 7, 11, 15)
    private val WRITE_ORDER_REV = intArrayOf(15, 11, 7, 3, 14, 10, 6, 2, 13, 9, 5, 1, 12, 8, 4, 0)
    private val ETC1_MODIFIER = arrayOf(
        intArrayOf(2, 8), intArrayOf(5, 17), intArrayOf(9, 29), intArrayOf(13, 42),
        intArrayOf(18, 60), intArrayOf(24, 80), intArrayOf(33, 106), intArrayOf(47, 183)
    )
    private val ETC2A_MODIFIER = arrayOf(
        arrayOf(
            intArrayOf(0, 8), intArrayOf(0, 17), intArrayOf(0, 29), intArrayOf(0, 42),
            intArrayOf(0, 60), intArrayOf(0, 80), intArrayOf(0, 106), intArrayOf(0, 183)
        ),
        ETC1_MODIFIER
    )
    private val ETC1_SUBBLOCK = arrayOf(
        intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1, 1, 1),
        intArrayOf(0, 0, 1, 1, 0, 0, 1, 1, 0, 0, 1, 1, 0, 0, 1, 1)
    )
    private val ETC2_DISTANCE = intArrayOf(3, 6, 11, 16, 23, 32, 41, 64)
    private val ETC2_ALPHA_MOD = arrayOf(
        intArrayOf(-3, -6, -9, -15, 2, 5, 8, 14), intArrayOf(-3, -7, -10, -13, 2, 6, 9, 12),
        intArrayOf(-2, -5, -8, -13, 1, 4, 7, 12), intArrayOf(-2, -4, -6, -13, 1, 3, 5, 12),
        intArrayOf(-3, -6, -8, -12, 2, 5, 7, 11), intArrayOf(-3, -7, -9, -11, 2, 6, 8, 10),
        intArrayOf(-4, -7, -8, -11, 3, 6, 7, 10), intArrayOf(-3, -5, -8, -11, 2, 4, 7, 10),
        intArrayOf(-2, -6, -8, -10, 1, 5, 7, 9), intArrayOf(-2, -5, -8, -10, 1, 4, 7, 9),
        intArrayOf(-2, -4, -8, -10, 1, 3, 7, 9), intArrayOf(-2, -5, -7, -10, 1, 4, 6, 9),
        intArrayOf(-3, -4, -7, -10, 2, 3, 6, 9), intArrayOf(-1, -2, -3, -10, 0, 1, 2, 9),
        intArrayOf(-4, -6, -8, -9, 3, 5, 7, 8), intArrayOf(-3, -5, -7, -9, 2, 4, 6, 8)
    )

    private const val TRANSPARENT_MASK = 0x00FFFFFF

    fun color(r: Int, g: Int, b: Int, a: Int): Int = (a shl 24) or (r shl 16) or (g shl 8) or b

    private fun clamp(n: Int): Int = if (n < 0) 0 else if (n > 255) 255 else n

    private fun applyColor(c: IntArray, m: Int): Int = color(clamp(c[0] + m), clamp(c[1] + m), clamp(c[2] + m), 255)

    private fun applyColorAlpha(c: IntArray, m: Int, transparent: Boolean): Int =
        color(clamp(c[0] + m), clamp(c[1] + m), clamp(c[2] + m), if (transparent) 0 else 255)

    private fun rawColor(c: IntArray): Int = color(c[0], c[1], c[2], 255)

    private fun u(d: ByteArray, o: Int): Int = d[o].toInt() and 0xFF

    private fun setChannel(out: IntArray, i: Int, channel: Int, value: Int) {
        val shift = channel * 8
        out[i] = (out[i] and (0xFF shl shift).inv()) or ((value and 0xFF) shl shift)
    }

    // ---------------------------------------------------------------- ETC1

    fun etc1Block(d: ByteArray, o: Int, out: IntArray) {
        val d0 = u(d, o); val d1 = u(d, o + 1); val d2 = u(d, o + 2); val d3 = u(d, o + 3)
        val code = intArrayOf(d3 ushr 5, (d3 ushr 2) and 7)
        val table = ETC1_SUBBLOCK[d3 and 1]
        val c = arrayOf(IntArray(3), IntArray(3))
        if (d3 and 2 != 0) {
            val base = intArrayOf(d0 and 0xF8, d1 and 0xF8, d2 and 0xF8)
            val raw = intArrayOf(d0, d1, d2)
            for (k in 0..2) {
                c[0][k] = base[k]
                c[1][k] = (base[k] + ((raw[k] shl 3) and 0x18) - ((raw[k] shl 3) and 0x20)) and 0xFF
                c[0][k] = c[0][k] or (c[0][k] ushr 5)
                c[1][k] = c[1][k] or (c[1][k] ushr 5)
            }
        } else {
            individual(d0, d1, d2, c)
        }
        var j = (u(d, o + 6) shl 8) or u(d, o + 7)
        var k = (u(d, o + 4) shl 8) or u(d, o + 5)
        for (i in 0 until 16) {
            val s = table[i]
            val m = ETC1_MODIFIER[code[s]][j and 1]
            out[WRITE_ORDER[i]] = applyColor(c[s], if (k and 1 != 0) -m else m)
            j = j ushr 1
            k = k ushr 1
        }
    }

    private fun individual(d0: Int, d1: Int, d2: Int, c: Array<IntArray>) {
        c[0][0] = (d0 and 0xF0) or (d0 ushr 4)
        c[1][0] = ((d0 and 0x0F) or (d0 shl 4)) and 0xFF
        c[0][1] = (d1 and 0xF0) or (d1 ushr 4)
        c[1][1] = ((d1 and 0x0F) or (d1 shl 4)) and 0xFF
        c[0][2] = (d2 and 0xF0) or (d2 ushr 4)
        c[1][2] = ((d2 and 0x0F) or (d2 shl 4)) and 0xFF
    }

    // ---------------------------------------------------------------- ETC2

    /** [punchThrough] selects ETC2_RGBA1 semantics (the "opaque" bit replaces the diff bit). */
    fun etc2Block(d: ByteArray, o: Int, out: IntArray, punchThrough: Boolean = false) {
        val d0 = u(d, o); val d1 = u(d, o + 1); val d2 = u(d, o + 2); val d3 = u(d, o + 3)
        val d4 = u(d, o + 4); val d5 = u(d, o + 5); val d6 = u(d, o + 6); val d7 = u(d, o + 7)
        var j = (d6 shl 8) or d7
        var k = (d4 shl 8) or d5
        val c = arrayOf(IntArray(3), IntArray(3), IntArray(3))
        val opaque = (d3 ushr 1) and 1
        if (!punchThrough && d3 and 2 == 0) {
            // individual
            val code = intArrayOf(d3 ushr 5, (d3 ushr 2) and 7)
            val table = ETC1_SUBBLOCK[d3 and 1]
            individual(d0, d1, d2, c)
            for (i in 0 until 16) {
                val s = table[i]
                val m = ETC1_MODIFIER[code[s]][j and 1]
                out[WRITE_ORDER[i]] = applyColor(c[s], if (k and 1 != 0) -m else m)
                j = j ushr 1; k = k ushr 1
            }
            return
        }
        val r = d0 and 0xF8
        val dr = ((d0 shl 3) and 0x18) - ((d0 shl 3) and 0x20)
        val g = d1 and 0xF8
        val dg = ((d1 shl 3) and 0x18) - ((d1 shl 3) and 0x20)
        val b = d2 and 0xF8
        val db = ((d2 shl 3) and 0x18) - ((d2 shl 3) and 0x20)
        if (r + dr < 0 || r + dr > 255) {
            // T mode
            c[0][0] = ((d0 shl 3) and 0xC0) or ((d0 shl 4) and 0x30) or ((d0 ushr 1) and 0xC) or (d0 and 3)
            c[0][1] = (d1 and 0xF0) or (d1 ushr 4)
            c[0][2] = ((d1 and 0x0F) or (d1 shl 4)) and 0xFF
            c[1][0] = (d2 and 0xF0) or (d2 ushr 4)
            c[1][1] = ((d2 and 0x0F) or (d2 shl 4)) and 0xFF
            c[1][2] = (d3 and 0xF0) or (d3 ushr 4)
            val dist = ETC2_DISTANCE[((d3 ushr 1) and 6) or (d3 and 1)]
            val set = intArrayOf(rawColor(c[0]), applyColor(c[1], dist), rawColor(c[1]), applyColor(c[1], -dist))
            k = k shl 1
            for (i in 0 until 16) {
                val index = (k and 2) or (j and 1)
                var px = set[index]
                if (punchThrough && opaque == 0 && index == 2) px = px and TRANSPARENT_MASK
                out[WRITE_ORDER[i]] = px
                j = j ushr 1; k = k ushr 1
            }
        } else if (g + dg < 0 || g + dg > 255) {
            // H mode
            c[0][0] = ((d0 shl 1) and 0xF0) or ((d0 ushr 3) and 0xF)
            c[0][1] = ((d0 shl 5) and 0xE0) or (d1 and 0x10)
            c[0][1] = c[0][1] or (c[0][1] ushr 4)
            c[0][2] = (d1 and 8) or ((d1 shl 1) and 6) or (d2 ushr 7)
            c[0][2] = (c[0][2] or (c[0][2] shl 4)) and 0xFF
            c[1][0] = ((d2 shl 1) and 0xF0) or ((d2 ushr 3) and 0xF)
            c[1][1] = ((d2 shl 5) and 0xE0) or ((d3 ushr 3) and 0x10)
            c[1][1] = c[1][1] or (c[1][1] ushr 4)
            c[1][2] = ((d3 shl 1) and 0xF0) or ((d3 ushr 3) and 0xF)
            var di = (d3 and 4) or ((d3 shl 1) and 2)
            if (c[0][0] > c[1][0] ||
                (c[0][0] == c[1][0] && (c[0][1] > c[1][1] || (c[0][1] == c[1][1] && c[0][2] >= c[1][2])))
            ) di++
            val dist = ETC2_DISTANCE[di]
            val set = intArrayOf(applyColor(c[0], dist), applyColor(c[0], -dist), applyColor(c[1], dist), applyColor(c[1], -dist))
            k = k shl 1
            for (i in 0 until 16) {
                val index = (k and 2) or (j and 1)
                var px = set[index]
                if (punchThrough && opaque == 0 && index == 2) px = px and TRANSPARENT_MASK
                out[WRITE_ORDER[i]] = px
                j = j ushr 1; k = k ushr 1
            }
        } else if (b + db < 0 || b + db > 255) {
            // planar
            c[0][0] = ((d0 shl 1) and 0xFC) or ((d0 ushr 5) and 3)
            c[0][1] = ((d0 shl 7) and 0x80) or (d1 and 0x7E) or (d0 and 1)
            c[0][2] = ((d1 shl 7) and 0x80) or ((d2 shl 2) and 0x60) or ((d2 shl 3) and 0x18) or ((d3 ushr 5) and 4)
            c[0][2] = c[0][2] or (c[0][2] ushr 6)
            c[1][0] = ((d3 shl 1) and 0xF8) or ((d3 shl 2) and 4) or ((d3 ushr 5) and 3)
            c[1][1] = (d4 and 0xFE) or (d4 ushr 7)
            c[1][2] = ((d4 shl 7) and 0x80) or ((d5 ushr 1) and 0x7C)
            c[1][2] = c[1][2] or (c[1][2] ushr 6)
            c[2][0] = ((d5 shl 5) and 0xE0) or ((d6 ushr 3) and 0x1C) or ((d5 ushr 1) and 3)
            c[2][1] = ((d6 shl 3) and 0xF8) or ((d7 ushr 5) and 0x6) or ((d6 ushr 4) and 1)
            c[2][2] = ((d7 shl 2) or ((d7 ushr 4) and 3)) and 0xFF
            var i = 0
            for (y in 0 until 4) for (x in 0 until 4) {
                val rr = clamp((x * (c[1][0] - c[0][0]) + y * (c[2][0] - c[0][0]) + 4 * c[0][0] + 2) shr 2)
                val gg = clamp((x * (c[1][1] - c[0][1]) + y * (c[2][1] - c[0][1]) + 4 * c[0][1] + 2) shr 2)
                val bb = clamp((x * (c[1][2] - c[0][2]) + y * (c[2][2] - c[0][2]) + 4 * c[0][2] + 2) shr 2)
                out[i++] = color(rr, gg, bb, 255)
            }
        } else {
            // differential
            val code = intArrayOf(d3 ushr 5, (d3 ushr 2) and 7)
            val table = ETC1_SUBBLOCK[d3 and 1]
            c[0][0] = r or (r ushr 5)
            c[0][1] = g or (g ushr 5)
            c[0][2] = b or (b ushr 5)
            c[1][0] = (r + dr).let { it or (it ushr 5) }
            c[1][1] = (g + dg).let { it or (it ushr 5) }
            c[1][2] = (b + db).let { it or (it ushr 5) }
            for (i in 0 until 16) {
                val s = table[i]
                if (punchThrough) {
                    val m = ETC2A_MODIFIER[opaque][code[s]][j and 1]
                    out[WRITE_ORDER[i]] = applyColorAlpha(
                        c[s], if (k and 1 != 0) -m else m,
                        opaque == 0 && (k and 1) != 0 && (j and 1) == 0
                    )
                } else {
                    val m = ETC1_MODIFIER[code[s]][j and 1]
                    out[WRITE_ORDER[i]] = applyColor(c[s], if (k and 1 != 0) -m else m)
                }
                j = j ushr 1; k = k ushr 1
            }
        }
    }

    private fun be64(d: ByteArray, o: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (d[o + i].toLong() and 0xFF)
        return v
    }

    /** ETC2 EAC alpha block: writes channel 3 of [out]. */
    fun etc2AlphaBlock(d: ByteArray, o: Int, out: IntArray) {
        val base = u(d, o)
        val d1 = u(d, o + 1)
        if (d1 and 0xF0 != 0) {
            val multiplier = d1 ushr 4
            val table = ETC2_ALPHA_MOD[d1 and 0xF]
            var l = be64(d, o)
            for (i in 0 until 16) {
                setChannel(out, WRITE_ORDER_REV[i], 3, clamp(base + multiplier * table[(l and 7).toInt()]))
                l = l ushr 3
            }
        } else {
            for (i in 0 until 16) setChannel(out, i, 3, base)
        }
    }

    fun eacBlock(d: ByteArray, o: Int, channel: Int, out: IntArray, signed: Boolean) {
        val base = if (signed) d[o].toInt() else u(d, o)
        var multiplier = (u(d, o + 1) ushr 1) and 0x78
        if (multiplier == 0) multiplier = 1
        val table = ETC2_ALPHA_MOD[u(d, o + 1) and 0xF]
        var l = be64(d, o)
        for (i in 0 until 16) {
            val v = base * 8 + multiplier * table[(l and 7).toInt()] + if (signed) 1023 else 4
            setChannel(out, WRITE_ORDER_REV[i], channel, if (v < 0) 0 else if (v >= 2048) 0xFF else v shr 3)
            l = l ushr 3
        }
    }

    // ---------------------------------------------------------------- BCn

    fun bc1Block(d: ByteArray, o: Int, out: IntArray) {
        val q0 = u(d, o) or (u(d, o + 1) shl 8)
        val q1 = u(d, o + 2) or (u(d, o + 3) shl 8)
        val r0 = ((q0 ushr 8) and 0xF8) or (q0 ushr 13)
        val g0 = ((q0 ushr 3) and 0xFC) or ((q0 ushr 9) and 3)
        val b0 = ((q0 shl 3) and 0xFF) or ((q0 ushr 2) and 7)
        val r1 = ((q1 ushr 8) and 0xF8) or (q1 ushr 13)
        val g1 = ((q1 ushr 3) and 0xFC) or ((q1 ushr 9) and 3)
        val b1 = ((q1 shl 3) and 0xFF) or ((q1 ushr 2) and 7)
        val c = IntArray(4)
        c[0] = color(r0, g0, b0, 255)
        c[1] = color(r1, g1, b1, 255)
        if (q0 > q1) {
            c[2] = color((r0 * 2 + r1) / 3, (g0 * 2 + g1) / 3, (b0 * 2 + b1) / 3, 255)
            c[3] = color((r0 + r1 * 2) / 3, (g0 + g1 * 2) / 3, (b0 + b1 * 2) / 3, 255)
        } else {
            c[2] = color((r0 + r1) / 2, (g0 + g1) / 2, (b0 + b1) / 2, 255)
            c[3] = color(0, 0, 0, 255)
        }
        var bits = (u(d, o + 4) or (u(d, o + 5) shl 8) or (u(d, o + 6) shl 16) or (u(d, o + 7) shl 24)).toLong() and 0xFFFFFFFFL
        for (i in 0 until 16) {
            out[i] = c[(bits and 3).toInt()]
            bits = bits ushr 2
        }
    }

    /** BC3 / BC4 / BC5 interpolated 8 bit channel. */
    fun bc3AlphaBlock(d: ByteArray, o: Int, out: IntArray, channel: Int) {
        val a = IntArray(8)
        a[0] = u(d, o); a[1] = u(d, o + 1)
        if (a[0] > a[1]) {
            a[2] = (a[0] * 6 + a[1]) / 7
            a[3] = (a[0] * 5 + a[1] * 2) / 7
            a[4] = (a[0] * 4 + a[1] * 3) / 7
            a[5] = (a[0] * 3 + a[1] * 4) / 7
            a[6] = (a[0] * 2 + a[1] * 5) / 7
            a[7] = (a[0] + a[1] * 6) / 7
        } else {
            a[2] = (a[0] * 4 + a[1]) / 5
            a[3] = (a[0] * 3 + a[1] * 2) / 5
            a[4] = (a[0] * 2 + a[1] * 3) / 5
            a[5] = (a[0] + a[1] * 4) / 5
            a[6] = 0
            a[7] = 255
        }
        var bits = 0L
        for (i in 7 downTo 2) bits = (bits shl 8) or (d[o + i].toLong() and 0xFF)
        for (i in 0 until 16) {
            setChannel(out, i, channel, a[(bits and 7).toInt()])
            bits = bits ushr 3
        }
    }

    /** BC2 / DXT3: explicit 4 bit alpha. */
    fun bc2AlphaBlock(d: ByteArray, o: Int, out: IntArray) {
        for (i in 0 until 16) {
            val byte = u(d, o + i / 2)
            val nibble = if (i and 1 == 0) byte and 0xF else byte ushr 4
            setChannel(out, i, 3, nibble * 17)
        }
    }
}
