package com.trickhook.il2cpp.unity.texture

/**
 * ASTC LDR block decoder for 2D blocks 4x4 to 12x12. A port of the logic in
 * texture2ddecoder's astc.cpp with the illegal-encoding checks of the
 * specification added (they yield the error colour, magenta, instead of
 * reading out of bounds). HDR endpoint modes are not decoded: those blocks
 * come out magenta and are counted in [hdrBlocks].
 *
 * Pixels are 0xAARRGGBB ints.
 */
class AstcDecoder(private val bw: Int, private val bh: Int) {

    var hdrBlocks = 0L
        private set
    var errorBlocks = 0L
        private set

    // per block scratch, reused
    private var width = 0
    private var height = 0
    private var partNum = 0
    private var dualPlane = false
    private var planeSelector = 0
    private var weightRange = 0
    private var weightNum = 0
    private val cem = IntArray(4)
    private var cemRange = 0
    private var endpointValueNum = 0
    private val endpoints = Array(4) { IntArray(8) }
    private val weights = Array(144) { IntArray(2) }
    private val partition = IntArray(144)
    private val seqBits = IntArray(128)
    private val seqNon = IntArray(128)

    init {
        require(bw in 4..12 && bh in 4..12) { "bloco ASTC ${bw}x$bh invalido" }
    }

    fun decodeBlock(buf: ByteArray, o: Int, out: IntArray) {
        val n = bw * bh
        val b0 = u(buf, o)
        val b1 = u(buf, o + 1)
        if (b0 == 0xFC && b1 and 1 == 1) {
            // void extent: constant colour
            val c = if (b1 and 2 != 0) {
                hdrBlocks++
                ERROR
            } else {
                color(u(buf, o + 9), u(buf, o + 11), u(buf, o + 13), u(buf, o + 15))
            }
            java.util.Arrays.fill(out, 0, n, c)
            return
        }
        if (((b0 and 0xC3) == 0xC0 && b1 and 1 == 1) || (b0 and 0xF) == 0) {
            errorBlocks++
            java.util.Arrays.fill(out, 0, n, ERROR)
            return
        }
        if (!decodeBlockParams(buf, o)) {
            errorBlocks++
            java.util.Arrays.fill(out, 0, n, ERROR)
            return
        }
        for (p in 0 until partNum) {
            if (cem[p] in HDR_MODES) {
                hdrBlocks++
                java.util.Arrays.fill(out, 0, n, ERROR)
                return
            }
        }
        decodeEndpoints(buf, o)
        decodeWeights(buf, o)
        if (partNum > 1) selectPartition(buf, o)
        applyColor(out)
    }

    // ------------------------------------------------------------ bit helpers

    private fun u(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF

    private fun lo64(buf: ByteArray, o: Int): Long {
        var v = 0L
        for (i in 7 downTo 0) v = (v shl 8) or (buf[o + i].toLong() and 0xFF)
        return v
    }

    private fun hi64(buf: ByteArray, o: Int): Long = lo64(buf, o + 8)

    private fun getbits(buf: ByteArray, o: Int, bit: Int, len: Int): Int = getbits64(buf, o, bit, len).toInt()

    /** Bits [bit, bit+len) of the 128 bit little endian block; negative starts shift in zeros. */
    private fun getbits64(buf: ByteArray, o: Int, bit: Int, len: Int): Long {
        if (len < 1) return 0
        val mask = if (len == 64) -1L else (1L shl len) - 1
        val lo = lo64(buf, o)
        val hi = hi64(buf, o)
        return when {
            bit >= 64 -> (hi ushr (bit - 64)) and mask
            bit <= 0 -> (lo shl -bit) and mask
            bit + len <= 64 -> (lo ushr bit) and mask
            else -> ((lo ushr bit) or (hi shl (64 - bit))) and mask
        }
    }

    private fun bitReverse8(c: Int, bits: Int): Int = (Integer.reverse(c) ushr 24 and 0xFF) ushr (8 - bits)

    private fun bitReverse64(d: Long, bits: Int): Long = java.lang.Long.reverse(d) ushr (64 - bits)

    // ------------------------------------------------------------ block mode

    private fun decodeBlockParams(buf: ByteArray, o: Int): Boolean {
        val b0 = u(buf, o)
        val b1 = u(buf, o + 1)
        val u16 = b0 or (b1 shl 8)
        dualPlane = b1 and 4 != 0
        weightRange = ((b0 ushr 4) and 1) or ((b1 shl 2) and 8)
        if (b0 and 3 != 0) {
            weightRange = weightRange or ((b0 shl 1) and 6)
            when (b0 and 0xC) {
                0 -> { width = ((u16 ushr 7) and 3) + 4; height = ((b0 ushr 5) and 3) + 2 }
                4 -> { width = ((u16 ushr 7) and 3) + 8; height = ((b0 ushr 5) and 3) + 2 }
                8 -> { width = ((b0 ushr 5) and 3) + 2; height = ((u16 ushr 7) and 3) + 8 }
                else -> if (b1 and 1 != 0) {
                    width = ((b0 ushr 7) and 1) + 2; height = ((b0 ushr 5) and 3) + 2
                } else {
                    width = ((b0 ushr 5) and 3) + 2; height = ((b0 ushr 7) and 1) + 6
                }
            }
        } else {
            weightRange = weightRange or ((b0 ushr 1) and 6)
            when (u16 and 0x180) {
                0 -> { width = 12; height = ((b0 ushr 5) and 3) + 2 }
                0x80 -> { width = ((b0 ushr 5) and 3) + 2; height = 12 }
                0x100 -> {
                    width = ((b0 ushr 5) and 3) + 6; height = ((b1 ushr 1) and 3) + 6
                    dualPlane = false
                    weightRange = weightRange and 7
                }
                else -> {
                    if (b0 and 0x20 != 0) { width = 10; height = 6 } else { width = 6; height = 10 }
                }
            }
        }
        if (WEIGHT_PREC_A[weightRange] == 0 && WEIGHT_PREC_B[weightRange] == 0) return false
        partNum = ((b1 ushr 3) and 3) + 1
        if (width > bw || height > bh) return false
        weightNum = width * height * if (dualPlane) 2 else 1
        if (weightNum > 64) return false
        if (dualPlane && partNum == 4) return false

        val weightBits = when (WEIGHT_PREC_A[weightRange]) {
            3 -> weightNum * WEIGHT_PREC_B[weightRange] + (weightNum * 8 + 4) / 5
            5 -> weightNum * WEIGHT_PREC_B[weightRange] + (weightNum * 7 + 2) / 3
            else -> weightNum * WEIGHT_PREC_B[weightRange]
        }
        if (weightBits < 24 || weightBits > 96) return false

        var configBits: Int
        var cemBase = 0
        if (partNum == 1) {
            cem[0] = ((u(buf, o + 1) or (u(buf, o + 2) shl 8)) ushr 5) and 0xF
            configBits = 17
        } else {
            cemBase = ((u(buf, o + 2) or (u(buf, o + 3) shl 8)) ushr 7) and 3
            val b3 = u(buf, o + 3)
            if (cemBase == 0) {
                val c = (b3 ushr 1) and 0xF
                for (i in 0 until partNum) cem[i] = c
                configBits = 29
            } else {
                for (i in 0 until partNum) cem[i] = (((b3 ushr (i + 1)) and 1) + cemBase - 1) shl 2
                when (partNum) {
                    2 -> {
                        cem[0] = cem[0] or ((b3 ushr 3) and 3)
                        cem[1] = cem[1] or getbits(buf, o, 126 - weightBits, 2)
                    }
                    3 -> {
                        cem[0] = cem[0] or ((b3 ushr 4) and 1)
                        cem[0] = cem[0] or (getbits(buf, o, 122 - weightBits, 2) and 2)
                        cem[1] = cem[1] or getbits(buf, o, 124 - weightBits, 2)
                        cem[2] = cem[2] or getbits(buf, o, 126 - weightBits, 2)
                    }
                    4 -> for (i in 0 until 4) cem[i] = cem[i] or getbits(buf, o, 120 + i * 2 - weightBits, 2)
                }
                configBits = 25 + partNum * 3
            }
        }
        if (dualPlane) {
            configBits += 2
            planeSelector = getbits(buf, o, if (cemBase != 0) 130 - weightBits - partNum * 3 else 126 - weightBits, 2)
        }
        val remainBits = 128 - configBits - weightBits
        endpointValueNum = 0
        for (i in 0 until partNum) endpointValueNum += ((cem[i] ushr 1) and 6) + 2
        if (endpointValueNum > 18) return false
        cemRange = -1
        for (i in CEM_A.indices) {
            val bits = when (CEM_A[i]) {
                3 -> endpointValueNum * CEM_B[i] + (endpointValueNum * 8 + 4) / 5
                5 -> endpointValueNum * CEM_B[i] + (endpointValueNum * 7 + 2) / 3
                else -> endpointValueNum * CEM_B[i]
            }
            if (bits <= remainBits) {
                cemRange = i
                break
            }
        }
        if (cemRange < 0 || remainBits < (13 * endpointValueNum + 4) / 5) return false
        return true
    }

    // ------------------------------------------------------------ integer sequences

    private fun decodeIntSeq(buf: ByteArray, o: Int, offset: Int, a: Int, b: Int, count: Int, reverse: Boolean) {
        if (count <= 0) return
        var n = 0
        if (a == 3) {
            val mask = (1 shl b) - 1
            val blockCount = (count + 4) / 5
            val lastBlockCount = (count + 4) % 5 + 1
            val blockSize = 8 + 5 * b
            val lastBlockSize = (blockSize * lastBlockCount + 4) / 5
            var p = offset
            for (i in 0 until blockCount) {
                val nowSize = if (i < blockCount - 1) blockSize else lastBlockSize
                val d = if (reverse) bitReverse64(getbits64(buf, o, p - nowSize, nowSize), nowSize)
                else getbits64(buf, o, p, nowSize)
                val x = ((d ushr b) and 3) or ((d ushr (b * 2)) and 0xC) or ((d ushr (b * 3)) and 0x10) or
                    ((d ushr (b * 4)) and 0x60) or ((d ushr (b * 5)) and 0x80)
                var j = 0
                while (j < 5 && n < count) {
                    seqBits[n] = ((d ushr (MT[j] + b * j)) and mask.toLong()).toInt()
                    seqNon[n] = TRITS[j][x.toInt()]
                    j++; n++
                }
                p = if (reverse) p - blockSize else p + blockSize
            }
        } else if (a == 5) {
            val mask = (1 shl b) - 1
            val blockCount = (count + 2) / 3
            val lastBlockCount = (count + 2) % 3 + 1
            val blockSize = 7 + 3 * b
            val lastBlockSize = (blockSize * lastBlockCount + 2) / 3
            var p = offset
            for (i in 0 until blockCount) {
                val nowSize = if (i < blockCount - 1) blockSize else lastBlockSize
                val d = if (reverse) bitReverse64(getbits64(buf, o, p - nowSize, nowSize), nowSize)
                else getbits64(buf, o, p, nowSize)
                val x = ((d ushr b) and 7) or ((d ushr (b * 2)) and 0x18) or ((d ushr (b * 3)) and 0x60)
                var j = 0
                while (j < 3 && n < count) {
                    seqBits[n] = ((d ushr (MQ[j] + b * j)) and mask.toLong()).toInt()
                    seqNon[n] = QUINTS[j][x.toInt()]
                    j++; n++
                }
                p = if (reverse) p - blockSize else p + blockSize
            }
        } else {
            if (reverse) {
                var p = offset - b
                while (n < count) {
                    seqBits[n] = bitReverse8(getbits(buf, o, p, b), b)
                    seqNon[n] = 0
                    n++; p -= b
                }
            } else {
                var p = offset
                while (n < count) {
                    seqBits[n] = getbits(buf, o, p, b)
                    seqNon[n] = 0
                    n++; p += b
                }
            }
        }
    }

    // ------------------------------------------------------------ endpoints

    private fun decodeEndpoints(buf: ByteArray, o: Int) {
        val ev = IntArray(32)
        val ca = CEM_A[cemRange]
        val cb = CEM_B[cemRange]
        decodeIntSeq(buf, o, if (partNum == 1) 17 else 29, ca, cb, endpointValueNum, false)
        when (ca) {
            3 -> {
                val c = TRITS_SCALE[cb]
                for (i in 0 until endpointValueNum) {
                    val a = (seqBits[i] and 1) * 0x1FF
                    val x = seqBits[i] ushr 1
                    val b = when (cb) {
                        1 -> 0
                        2 -> 0b100010110 * x
                        3 -> (x shl 7) or (x shl 2) or x
                        4 -> (x shl 6) or x
                        5 -> (x shl 5) or (x ushr 2)
                        else -> (x shl 4) or (x ushr 4)
                    }
                    ev[i] = (a and 0x80) or (((seqNon[i] * c + b) xor a) ushr 2)
                }
            }
            5 -> {
                val c = QUINTS_SCALE[cb]
                for (i in 0 until endpointValueNum) {
                    val a = (seqBits[i] and 1) * 0x1FF
                    val x = seqBits[i] ushr 1
                    val b = when (cb) {
                        1 -> 0
                        2 -> 0b100001100 * x
                        3 -> (x shl 7) or (x shl 1) or (x ushr 1)
                        4 -> (x shl 6) or (x ushr 1)
                        else -> (x shl 5) or (x ushr 3)
                    }
                    ev[i] = (a and 0x80) or (((seqNon[i] * c + b) xor a) ushr 2)
                }
            }
            else -> for (i in 0 until endpointValueNum) {
                val s = seqBits[i]
                ev[i] = when (cb) {
                    1 -> s * 0xFF
                    2 -> s * 0x55
                    3 -> (s shl 5) or (s shl 2) or (s ushr 1)
                    4 -> (s shl 4) or s
                    5 -> (s shl 3) or (s ushr 2)
                    6 -> (s shl 2) or (s ushr 4)
                    7 -> (s shl 1) or (s ushr 6)
                    else -> s
                }
            }
        }
        var base = 0
        for (p in 0 until partNum) {
            val e = endpoints[p]
            val v = IntArray(8) { ev.getOrElse(base + it) { 0 } }
            when (cem[p]) {
                0 -> set(e, v[0], v[0], v[0], 255, v[1], v[1], v[1], 255)
                1 -> {
                    val l0 = (v[0] ushr 2) or (v[1] and 0xC0)
                    val l1 = clamp(l0 + (v[1] and 0x3F))
                    set(e, l0, l0, l0, 255, l1, l1, l1, 255)
                }
                4 -> set(e, v[0], v[0], v[0], v[2], v[1], v[1], v[1], v[3])
                5 -> {
                    transfer(v, 1, 0); transfer(v, 3, 2)
                    v[1] += v[0]
                    setClamp(e, v[0], v[0], v[0], v[2], v[1], v[1], v[1], v[2] + v[3])
                }
                6 -> set(e, v[0] * v[3] shr 8, v[1] * v[3] shr 8, v[2] * v[3] shr 8, 255, v[0], v[1], v[2], 255)
                8 -> if (v[0] + v[2] + v[4] <= v[1] + v[3] + v[5]) set(e, v[0], v[2], v[4], 255, v[1], v[3], v[5], 255)
                else setBlue(e, v[1], v[3], v[5], 255, v[0], v[2], v[4], 255)
                9 -> {
                    transfer(v, 1, 0); transfer(v, 3, 2); transfer(v, 5, 4)
                    if (v[1] + v[3] + v[5] >= 0) setClamp(e, v[0], v[2], v[4], 255, v[0] + v[1], v[2] + v[3], v[4] + v[5], 255)
                    else setBlueClamp(e, v[0] + v[1], v[2] + v[3], v[4] + v[5], 255, v[0], v[2], v[4], 255)
                }
                10 -> set(e, v[0] * v[3] shr 8, v[1] * v[3] shr 8, v[2] * v[3] shr 8, v[4], v[0], v[1], v[2], v[5])
                12 -> if (v[0] + v[2] + v[4] <= v[1] + v[3] + v[5]) set(e, v[0], v[2], v[4], v[6], v[1], v[3], v[5], v[7])
                else setBlue(e, v[1], v[3], v[5], v[7], v[0], v[2], v[4], v[6])
                13 -> {
                    transfer(v, 1, 0); transfer(v, 3, 2); transfer(v, 5, 4); transfer(v, 7, 6)
                    if (v[1] + v[3] + v[5] >= 0) setClamp(e, v[0], v[2], v[4], v[6], v[0] + v[1], v[2] + v[3], v[4] + v[5], v[6] + v[7])
                    else setBlueClamp(e, v[0] + v[1], v[2] + v[3], v[4] + v[5], v[6] + v[7], v[0], v[2], v[4], v[6])
                }
            }
            base += (cem[p] / 4 + 1) * 2
        }
    }

    /** bit_transfer_signed(a, b) with a = v[ia], b = v[ib]. */
    private fun transfer(v: IntArray, ia: Int, ib: Int) {
        var a = v[ia]
        var b = v[ib]
        b = (b shr 1) or (a and 0x80)
        a = (a shr 1) and 0x3F
        if (a and 0x20 != 0) a -= 0x40
        v[ia] = a
        v[ib] = b
    }

    private fun set(e: IntArray, r1: Int, g1: Int, b1: Int, a1: Int, r2: Int, g2: Int, b2: Int, a2: Int) {
        e[0] = r1; e[1] = g1; e[2] = b1; e[3] = a1; e[4] = r2; e[5] = g2; e[6] = b2; e[7] = a2
    }

    private fun setClamp(e: IntArray, r1: Int, g1: Int, b1: Int, a1: Int, r2: Int, g2: Int, b2: Int, a2: Int) =
        set(e, clamp(r1), clamp(g1), clamp(b1), clamp(a1), clamp(r2), clamp(g2), clamp(b2), clamp(a2))

    private fun setBlue(e: IntArray, r1: Int, g1: Int, b1: Int, a1: Int, r2: Int, g2: Int, b2: Int, a2: Int) =
        set(e, (r1 + b1) shr 1, (g1 + b1) shr 1, b1, a1, (r2 + b2) shr 1, (g2 + b2) shr 1, b2, a2)

    private fun setBlueClamp(e: IntArray, r1: Int, g1: Int, b1: Int, a1: Int, r2: Int, g2: Int, b2: Int, a2: Int) =
        set(
            e, clamp((r1 + b1) shr 1), clamp((g1 + b1) shr 1), clamp(b1), clamp(a1),
            clamp((r2 + b2) shr 1), clamp((g2 + b2) shr 1), clamp(b2), clamp(a2)
        )

    // ------------------------------------------------------------ weights

    private fun decodeWeights(buf: ByteArray, o: Int) {
        val wa = WEIGHT_PREC_A[weightRange]
        val wb = WEIGHT_PREC_B[weightRange]
        decodeIntSeq(buf, o, 128, wa, wb, weightNum, true)
        val wv = IntArray(weightNum)
        if (wa == 0) {
            for (i in 0 until weightNum) {
                val s = seqBits[i]
                wv[i] = when (wb) {
                    1 -> if (s != 0) 63 else 0
                    2 -> (s shl 4) or (s shl 2) or s
                    3 -> (s shl 3) or s
                    4 -> (s shl 2) or (s ushr 2)
                    else -> (s shl 1) or (s ushr 4)
                }
                if (wv[i] > 32) wv[i]++
            }
        } else if (wb == 0) {
            val s = if (wa == 3) 32 else 16
            for (i in 0 until weightNum) wv[i] = seqNon[i] * s
        } else {
            for (i in 0 until weightNum) {
                val bits = seqBits[i]
                val non = seqNon[i]
                wv[i] = if (wa == 3) when (wb) {
                    1 -> non * 50
                    2 -> non * 23 + if (bits and 2 != 0) 0b1000101 else 0
                    else -> non * 11 + (((bits shl 4) or (bits ushr 1)) and 0b1100011)
                } else when (wb) {
                    1 -> non * 28
                    else -> non * 13 + if (bits and 2 != 0) 0b1000010 else 0
                }
                val a = (bits and 1) * 0x7F
                wv[i] = (a and 0x20) or ((wv[i] xor a) ushr 2)
                if (wv[i] > 32) wv[i]++
            }
        }

        val ds = (1024 + bw / 2) / (bw - 1)
        val dt = (1024 + bh / 2) / (bh - 1)
        val pn = if (dualPlane) 2 else 1
        var i = 0
        for (t in 0 until bh) for (s in 0 until bw) {
            val gs = (ds * s * (width - 1) + 32) shr 6
            val gt = (dt * t * (height - 1) + 32) shr 6
            val fs = gs and 0xF
            val ft = gt and 0xF
            val v = (gs shr 4) + (gt shr 4) * width
            val w11 = (fs * ft + 8) shr 4
            val w10 = ft - w11
            val w01 = fs - w11
            val w00 = 16 - fs - ft + w11
            for (p in 0 until pn) {
                val p00 = wv.getOrElse(v * pn + p) { 0 }
                val p01 = wv.getOrElse((v + 1) * pn + p) { 0 }
                val p10 = wv.getOrElse((v + width) * pn + p) { 0 }
                val p11 = wv.getOrElse((v + width + 1) * pn + p) { 0 }
                weights[i][p] = (p00 * w00 + p01 * w01 + p10 * w10 + p11 * w11 + 8) shr 4
            }
            i++
        }
    }

    // ------------------------------------------------------------ partitions

    private fun selectPartition(buf: ByteArray, o: Int) {
        val smallBlock = bw * bh < 31
        val first = u(buf, o) or (u(buf, o + 1) shl 8) or (u(buf, o + 2) shl 16) or (u(buf, o + 3) shl 24)
        val seed = ((first shr 13) and 0x3FF) or ((partNum - 1) shl 10)
        var rnum = seed
        rnum = rnum xor (rnum ushr 15)
        rnum -= rnum shl 17
        rnum += rnum shl 7
        rnum += rnum shl 4
        rnum = rnum xor (rnum ushr 5)
        rnum += rnum shl 16
        rnum = rnum xor (rnum ushr 7)
        rnum = rnum xor (rnum ushr 3)
        rnum = rnum xor (rnum shl 6)
        rnum = rnum xor (rnum ushr 17)
        val seeds = IntArray(8)
        for (i in 0 until 8) {
            seeds[i] = (rnum ushr (i * 4)) and 0xF
            seeds[i] *= seeds[i]
        }
        val sh = intArrayOf(if (seed and 2 != 0) 4 else 5, if (partNum == 3) 6 else 5)
        if (seed and 1 != 0) for (i in 0 until 8) seeds[i] = seeds[i] shr sh[i % 2]
        else for (i in 0 until 8) seeds[i] = seeds[i] shr sh[1 - i % 2]
        var i = 0
        for (t in 0 until bh) for (s in 0 until bw) {
            val x = if (smallBlock) s shl 1 else s
            val y = if (smallBlock) t shl 1 else t
            val a = (seeds[0] * x + seeds[1] * y + (rnum ushr 14)) and 0x3F
            val b = (seeds[2] * x + seeds[3] * y + (rnum ushr 10)) and 0x3F
            val c = if (partNum < 3) 0 else (seeds[4] * x + seeds[5] * y + (rnum ushr 6)) and 0x3F
            val d = if (partNum < 4) 0 else (seeds[6] * x + seeds[7] * y + (rnum ushr 2)) and 0x3F
            partition[i++] = if (a >= b && a >= c && a >= d) 0 else if (b >= c && b >= d) 1 else if (c >= d) 2 else 3
        }
    }

    // ------------------------------------------------------------ output

    private fun selectColor(v0: Int, v1: Int, weight: Int): Int =
        (((((v0 shl 8) or v0) * (64 - weight) + ((v1 shl 8) or v1) * weight + 32) shr 6) * 255 + 32768) / 65536

    private fun applyColor(out: IntArray) {
        val ps = IntArray(4)
        if (dualPlane) ps[planeSelector] = 1
        for (i in 0 until bw * bh) {
            val p = if (partNum > 1) partition[i] else 0
            val e = endpoints[p]
            val w = weights[i]
            val r = selectColor(e[0], e[4], w[ps[0]])
            val g = selectColor(e[1], e[5], w[ps[1]])
            val b = selectColor(e[2], e[6], w[ps[2]])
            val a = selectColor(e[3], e[7], w[ps[3]])
            out[i] = color(r, g, b, a)
        }
    }

    companion object {
        const val ERROR = (0xFF shl 24) or (0xFF shl 16) or 0xFF // opaque magenta

        private val HDR_MODES = setOf(2, 3, 7, 11, 14, 15)

        private fun color(r: Int, g: Int, b: Int, a: Int): Int = (a shl 24) or (r shl 16) or (g shl 8) or b

        private fun clamp(n: Int): Int = if (n < 0) 0 else if (n > 255) 255 else n

        private val WEIGHT_PREC_A = intArrayOf(0, 0, 0, 3, 0, 5, 3, 0, 0, 0, 5, 3, 0, 5, 3, 0)
        private val WEIGHT_PREC_B = intArrayOf(0, 0, 1, 0, 2, 0, 1, 3, 0, 0, 1, 2, 4, 2, 3, 5)
        private val CEM_A = intArrayOf(0, 3, 5, 0, 3, 5, 0, 3, 5, 0, 3, 5, 0, 3, 5, 0, 3, 0, 0)
        private val CEM_B = intArrayOf(8, 6, 5, 7, 5, 4, 6, 4, 3, 5, 3, 2, 4, 2, 1, 3, 1, 2, 1)
        private val MT = intArrayOf(0, 2, 4, 5, 7)
        private val MQ = intArrayOf(0, 3, 5)
        private val TRITS_SCALE = intArrayOf(0, 204, 93, 44, 22, 11, 5)
        private val QUINTS_SCALE = intArrayOf(0, 113, 54, 26, 13, 6)

        /** Trit and quint decoding tables, as in texture2ddecoder (one digit per entry). */
        private val TRITS: Array<IntArray> = arrayOf(
            "0120012101220122012001210122012001200121012201220120012101220121012001210122012201200121012201220120012101220122012001210122012201200121012201220120012101220120012001210122012201200121012201210120012101220122012001210122012201200121012201220120012101220122",
            "0000111022202220000111112221000000001110222022200001111122211110000011102220222000011111222122200000111022202220000111112221222000001110222022200001111122210001000011102220222000011111222111110000111022202220000111112221222100001110222022200001111122212221",
            "0002000200022222111211121112000200020002000222221112111211120002000200020002222211121112111200020002000200022222111211121112222200020002000222221112111211121112000200020002222211121112111211120002000200022222111211121112111200020002000222221112111211122222",
            "0000000000000000000000000000222211111111111111111111111111112222222222222222222222222222222222220000000000000000000000000000222200000000000000000000000000002222111111111111111111111111111122222222222222222222222222222222222211111111111111111111111111112222",
            "0000000000000000000000000000222200000000000000000000000000002222000000000000000000000000000022222222222222222222222222222222222211111111111111111111111111112222111111111111111111111111111122221111111111111111111111111111222222222222222222222222222222222222"
        ).map { row -> IntArray(row.length) { row[it] - '0' } }.toTypedArray()

        private val QUINTS: Array<IntArray> = arrayOf(
            "01234044012341440123424401234344012340400123414101234242012343430123402301234123012342230123432301234001012341010123420101234301",
            "00000444111114442222244433333444000004041111141422222424333334340000040011111411222224223333343300000400111114112222242233333433",
            "00000004000000140000002400000034111111441111114411111144111111442222224422222244222222442222224433333344333333443333334433333344"
        ).map { row -> IntArray(row.length) { row[it] - '0' } }.toTypedArray()
    }
}
