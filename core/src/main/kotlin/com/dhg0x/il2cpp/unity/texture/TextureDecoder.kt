package com.dhg0x.il2cpp.unity.texture

import com.dhg0x.il2cpp.unity.RandomData
import com.dhg0x.il2cpp.unity.UnsupportedFormatException
import com.dhg0x.il2cpp.unity.readFully
import java.io.IOException
import java.io.OutputStream

/** Unity `TextureFormat` values. */
object TextureFormat {
    const val Alpha8 = 1
    const val ARGB4444 = 2
    const val RGB24 = 3
    const val RGBA32 = 4
    const val ARGB32 = 5
    const val ARGBFloat = 6
    const val RGB565 = 7
    const val BGR24 = 8
    const val R16 = 9
    const val DXT1 = 10
    const val DXT3 = 11
    const val DXT5 = 12
    const val RGBA4444 = 13
    const val BGRA32 = 14
    const val RHalf = 15
    const val RGHalf = 16
    const val RGBAHalf = 17
    const val RFloat = 18
    const val RGFloat = 19
    const val RGBAFloat = 20
    const val YUY2 = 21
    const val RGB9e5Float = 22
    const val BC6H = 24
    const val BC7 = 25
    const val BC4 = 26
    const val BC5 = 27
    const val DXT1Crunched = 28
    const val DXT5Crunched = 29
    const val PVRTC_RGB2 = 30
    const val PVRTC_RGBA2 = 31
    const val PVRTC_RGB4 = 32
    const val PVRTC_RGBA4 = 33
    const val ETC_RGB4 = 34
    const val ATC_RGB4 = 35
    const val ATC_RGBA8 = 36
    const val EAC_R = 41
    const val EAC_R_SIGNED = 42
    const val EAC_RG = 43
    const val EAC_RG_SIGNED = 44
    const val ETC2_RGB = 45
    const val ETC2_RGBA1 = 46
    const val ETC2_RGBA8 = 47
    const val ASTC_RGB_4x4 = 48
    const val ASTC_RGB_12x12 = 53
    const val ASTC_RGBA_4x4 = 54
    const val ASTC_RGBA_12x12 = 59
    const val ETC_RGB4_3DS = 60
    const val ETC_RGBA8_3DS = 61
    const val RG16 = 62
    const val R8 = 63
    const val ETC_RGB4Crunched = 64
    const val ETC2_RGBA8Crunched = 65
    const val ASTC_HDR_4x4 = 66
    const val ASTC_HDR_12x12 = 71
    const val RG32 = 72
    const val RGB48 = 73
    const val RGBA64 = 74

    private val names = mapOf(
        1 to "Alpha8", 2 to "ARGB4444", 3 to "RGB24", 4 to "RGBA32", 5 to "ARGB32", 6 to "ARGBFloat", 7 to "RGB565",
        8 to "BGR24", 9 to "R16", 10 to "DXT1", 11 to "DXT3", 12 to "DXT5", 13 to "RGBA4444", 14 to "BGRA32",
        15 to "RHalf", 16 to "RGHalf", 17 to "RGBAHalf", 18 to "RFloat", 19 to "RGFloat", 20 to "RGBAFloat",
        21 to "YUY2", 22 to "RGB9e5Float", 24 to "BC6H", 25 to "BC7", 26 to "BC4", 27 to "BC5", 28 to "DXT1Crunched",
        29 to "DXT5Crunched", 30 to "PVRTC_RGB2", 31 to "PVRTC_RGBA2", 32 to "PVRTC_RGB4", 33 to "PVRTC_RGBA4",
        34 to "ETC_RGB4", 35 to "ATC_RGB4", 36 to "ATC_RGBA8", 41 to "EAC_R", 42 to "EAC_R_SIGNED", 43 to "EAC_RG",
        44 to "EAC_RG_SIGNED", 45 to "ETC2_RGB", 46 to "ETC2_RGBA1", 47 to "ETC2_RGBA8", 48 to "ASTC_RGB_4x4",
        49 to "ASTC_RGB_5x5", 50 to "ASTC_RGB_6x6", 51 to "ASTC_RGB_8x8", 52 to "ASTC_RGB_10x10", 53 to "ASTC_RGB_12x12",
        54 to "ASTC_RGBA_4x4", 55 to "ASTC_RGBA_5x5", 56 to "ASTC_RGBA_6x6", 57 to "ASTC_RGBA_8x8",
        58 to "ASTC_RGBA_10x10", 59 to "ASTC_RGBA_12x12", 60 to "ETC_RGB4_3DS", 61 to "ETC_RGBA8_3DS", 62 to "RG16",
        63 to "R8", 64 to "ETC_RGB4Crunched", 65 to "ETC2_RGBA8Crunched", 66 to "ASTC_HDR_4x4", 67 to "ASTC_HDR_5x5",
        68 to "ASTC_HDR_6x6", 69 to "ASTC_HDR_8x8", 70 to "ASTC_HDR_10x10", 71 to "ASTC_HDR_12x12", 72 to "RG32",
        73 to "RGB48", 74 to "RGBA64"
    )

    fun name(format: Int): String = names[format] ?: "Formato$format"

    private val astcSizes = intArrayOf(4, 5, 6, 8, 10, 12)

    /** Block width, block height and bytes per block; null for formats we do not decode. */
    fun layout(format: Int): IntArray? = when (format) {
        Alpha8, R8 -> intArrayOf(1, 1, 1)
        ARGB4444, RGBA4444, RGB565, R16, RHalf, RG16 -> intArrayOf(1, 1, 2)
        RGB24, BGR24 -> intArrayOf(1, 1, 3)
        RGBA32, ARGB32, BGRA32, RGHalf, RFloat, RGB9e5Float, RG32 -> intArrayOf(1, 1, 4)
        RGB48 -> intArrayOf(1, 1, 6)
        RGBAHalf, RGFloat, RGBA64 -> intArrayOf(1, 1, 8)
        RGBAFloat, ARGBFloat -> intArrayOf(1, 1, 16)
        DXT1, BC4, ETC_RGB4, ETC2_RGB, ETC2_RGBA1, EAC_R, EAC_R_SIGNED -> intArrayOf(4, 4, 8)
        DXT3, DXT5, BC5, BC7, ETC2_RGBA8, EAC_RG, EAC_RG_SIGNED -> intArrayOf(4, 4, 16)
        in ASTC_RGB_4x4..ASTC_RGB_12x12 -> astcSizes[format - ASTC_RGB_4x4].let { intArrayOf(it, it, 16) }
        in ASTC_RGBA_4x4..ASTC_RGBA_12x12 -> astcSizes[format - ASTC_RGBA_4x4].let { intArrayOf(it, it, 16) }
        else -> null
    }

    fun unsupportedReason(format: Int): String = when (format) {
        DXT1Crunched, DXT5Crunched, ETC_RGB4Crunched, ETC2_RGBA8Crunched -> "formato ${name(format)} (crunch) nao suportado"
        in ASTC_HDR_4x4..ASTC_HDR_12x12 -> "formato ${name(format)} (ASTC HDR) nao suportado"
        else -> "formato ${name(format)} nao suportado"
    }

    /** Bytes of the first mip level. */
    fun mip0Size(format: Int, width: Int, height: Int): Long {
        val l = layout(format) ?: return -1
        val bx = (width + l[0] - 1) / l[0]
        val by = (height + l[1] - 1) / l[1]
        return bx.toLong() * by * l[2]
    }
}

class TextureDecodeResult(val notes: List<String>)

/**
 * Decodes the first mip of a Unity texture to PNG, a strip of blocks at a time
 * (bottom-up in the file, flipped to top-down for PNG), so memory is a few rows
 * no matter how big the texture is.
 */
object TextureDecoder {

    fun isSupported(format: Int): Boolean = TextureFormat.layout(format) != null

    fun toPng(
        format: Int, width: Int, height: Int,
        data: RandomData, offset: Long, length: Long,
        out: OutputStream, flip: Boolean = true
    ): TextureDecodeResult {
        val layout = TextureFormat.layout(format) ?: throw UnsupportedFormatException(TextureFormat.unsupportedReason(format))
        if (width <= 0 || height <= 0) throw IOException("dimensoes invalidas ${width}x$height")
        val (bw, bh, bytes) = Triple(layout[0], layout[1], layout[2])
        val blocksX = (width + bw - 1) / bw
        val blocksY = (height + bh - 1) / bh
        val rowBytes = blocksX.toLong() * bytes
        val need = rowBytes * blocksY
        if (length < need) throw IOException("dados de imagem truncados: $length de $need bytes")
        if (rowBytes > Int.MAX_VALUE / 2) throw IOException("linha de textura grande demais")
        val src = ByteArray(rowBytes.toInt())
        val strip = ByteArray(width * bh * 4)
        val row = StripDecoder(format, width, bw, bh, bytes)
        val png = PngWriter(out, width, height)
        try {
            val order = if (flip) (blocksY - 1 downTo 0) else (0 until blocksY)
            for (by in order) {
                data.readFully(offset + by * rowBytes, src, 0, src.size)
                row.decode(src, strip)
                val rowsHere = minOf(bh, height - by * bh)
                val ys = if (flip) (rowsHere - 1 downTo 0) else (0 until rowsHere)
                for (y in ys) png.writeRow(strip, y * width * 4)
            }
            png.finish()
        } finally {
            png.close()
        }
        val notes = ArrayList<String>()
        row.astc?.let {
            if (it.hdrBlocks > 0) notes += "${it.hdrBlocks} blocos ASTC HDR nao suportados (magenta)"
            if (it.errorBlocks > 0) notes += "${it.errorBlocks} blocos ASTC invalidos (magenta)"
        }
        return TextureDecodeResult(notes)
    }

    /** Whole image as RGBA bytes in file order (bottom row first), for tests and small images. */
    fun decodeRgba(format: Int, width: Int, height: Int, data: ByteArray): ByteArray {
        val layout = TextureFormat.layout(format) ?: throw UnsupportedFormatException(TextureFormat.unsupportedReason(format))
        val (bw, bh, bytes) = Triple(layout[0], layout[1], layout[2])
        val blocksX = (width + bw - 1) / bw
        val blocksY = (height + bh - 1) / bh
        val rowBytes = blocksX * bytes
        if (data.size < rowBytes * blocksY) throw IOException("dados de imagem truncados")
        val out = ByteArray(width * height * 4)
        val strip = ByteArray(width * bh * 4)
        val src = ByteArray(rowBytes)
        val row = StripDecoder(format, width, bw, bh, bytes)
        for (by in 0 until blocksY) {
            System.arraycopy(data, by * rowBytes, src, 0, rowBytes)
            row.decode(src, strip)
            val rowsHere = minOf(bh, height - by * bh)
            System.arraycopy(strip, 0, out, by * bh * width * 4, rowsHere * width * 4)
        }
        return out
    }

    /** Decodes one row of blocks into `bh` rows of RGBA. */
    private class StripDecoder(val format: Int, val width: Int, val bw: Int, val bh: Int, val bytes: Int) {
        val astc: AstcDecoder? = if (bw > 1 && format in TextureFormat.ASTC_RGB_4x4..TextureFormat.ASTC_RGBA_12x12) AstcDecoder(bw, bh) else null
        private val block = IntArray(bw * bh)

        fun decode(src: ByteArray, strip: ByteArray) {
            if (bw == 1) {
                decodeLinear(src, strip)
                return
            }
            val blocksX = (width + bw - 1) / bw
            for (bx in 0 until blocksX) {
                val o = bx * bytes
                decodeBlock(src, o)
                for (y in 0 until bh) for (x in 0 until bw) {
                    val px = bx * bw + x
                    if (px >= width) continue
                    putArgb(strip, (y * width + px) * 4, block[y * bw + x])
                }
            }
        }

        private fun decodeBlock(src: ByteArray, o: Int) {
            val d = EtcBcDecoders
            when (format) {
                TextureFormat.DXT1 -> d.bc1Block(src, o, block)
                TextureFormat.DXT3 -> { d.bc1Block(src, o + 8, block); d.bc2AlphaBlock(src, o, block) }
                TextureFormat.DXT5 -> { d.bc1Block(src, o + 8, block); d.bc3AlphaBlock(src, o, block, 3) }
                TextureFormat.BC4 -> { java.util.Arrays.fill(block, OPAQUE_BLACK); d.bc3AlphaBlock(src, o, block, 2) }
                TextureFormat.BC5 -> {
                    java.util.Arrays.fill(block, OPAQUE_BLACK)
                    d.bc3AlphaBlock(src, o, block, 2)
                    d.bc3AlphaBlock(src, o + 8, block, 1)
                }
                TextureFormat.BC7 -> Bc7Decoder.block(src, o, block)
                TextureFormat.ETC_RGB4 -> d.etc1Block(src, o, block)
                TextureFormat.ETC2_RGB -> d.etc2Block(src, o, block)
                TextureFormat.ETC2_RGBA1 -> d.etc2Block(src, o, block, punchThrough = true)
                TextureFormat.ETC2_RGBA8 -> { d.etc2Block(src, o + 8, block); d.etc2AlphaBlock(src, o, block) }
                TextureFormat.EAC_R, TextureFormat.EAC_R_SIGNED -> {
                    java.util.Arrays.fill(block, OPAQUE_BLACK)
                    d.eacBlock(src, o, 2, block, format == TextureFormat.EAC_R_SIGNED)
                }
                TextureFormat.EAC_RG, TextureFormat.EAC_RG_SIGNED -> {
                    java.util.Arrays.fill(block, OPAQUE_BLACK)
                    val signed = format == TextureFormat.EAC_RG_SIGNED
                    d.eacBlock(src, o, 2, block, signed)
                    d.eacBlock(src, o + 8, 1, block, signed)
                }
                else -> astc!!.decodeBlock(src, o, block)
            }
        }

        private fun decodeLinear(s: ByteArray, out: ByteArray) {
            for (x in 0 until width) {
                val i = x * bytes
                val o = x * 4
                when (format) {
                    TextureFormat.Alpha8 -> put(out, o, 255, 255, 255, u(s, i))
                    TextureFormat.R8 -> put(out, o, u(s, i), 0, 0, 255)
                    TextureFormat.ARGB4444 -> {
                        val v = u16(s, i)
                        put(out, o, n4((v ushr 8) and 0xF), n4((v ushr 4) and 0xF), n4(v and 0xF), n4((v ushr 12) and 0xF))
                    }
                    TextureFormat.RGBA4444 -> {
                        val v = u16(s, i)
                        put(out, o, n4((v ushr 12) and 0xF), n4((v ushr 8) and 0xF), n4((v ushr 4) and 0xF), n4(v and 0xF))
                    }
                    TextureFormat.RGB565 -> {
                        val v = u16(s, i)
                        val r = (v ushr 11) and 0x1F
                        val g = (v ushr 5) and 0x3F
                        val b = v and 0x1F
                        put(out, o, (r shl 3) or (r ushr 2), (g shl 2) or (g ushr 4), (b shl 3) or (b ushr 2), 255)
                    }
                    TextureFormat.R16 -> put(out, o, u(s, i + 1), 0, 0, 255)
                    TextureFormat.RG16 -> put(out, o, u(s, i), u(s, i + 1), 0, 255)
                    TextureFormat.RGB24 -> put(out, o, u(s, i), u(s, i + 1), u(s, i + 2), 255)
                    TextureFormat.BGR24 -> put(out, o, u(s, i + 2), u(s, i + 1), u(s, i), 255)
                    TextureFormat.RGBA32 -> put(out, o, u(s, i), u(s, i + 1), u(s, i + 2), u(s, i + 3))
                    TextureFormat.ARGB32 -> put(out, o, u(s, i + 1), u(s, i + 2), u(s, i + 3), u(s, i))
                    TextureFormat.BGRA32 -> put(out, o, u(s, i + 2), u(s, i + 1), u(s, i), u(s, i + 3))
                    TextureFormat.RHalf -> put(out, o, f8(half(u16(s, i))), 0, 0, 255)
                    TextureFormat.RGHalf -> put(out, o, f8(half(u16(s, i))), f8(half(u16(s, i + 2))), 0, 255)
                    TextureFormat.RGBAHalf -> put(
                        out, o, f8(half(u16(s, i))), f8(half(u16(s, i + 2))),
                        f8(half(u16(s, i + 4))), f8(half(u16(s, i + 6)))
                    )
                    TextureFormat.RFloat -> put(out, o, f8(f32(s, i)), 0, 0, 255)
                    TextureFormat.RGFloat -> put(out, o, f8(f32(s, i)), f8(f32(s, i + 4)), 0, 255)
                    TextureFormat.RGBAFloat -> put(out, o, f8(f32(s, i)), f8(f32(s, i + 4)), f8(f32(s, i + 8)), f8(f32(s, i + 12)))
                    TextureFormat.ARGBFloat -> put(out, o, f8(f32(s, i + 4)), f8(f32(s, i + 8)), f8(f32(s, i + 12)), f8(f32(s, i)))
                    TextureFormat.RG32 -> put(out, o, u(s, i + 1), u(s, i + 3), 0, 255)
                    TextureFormat.RGB48 -> put(out, o, u(s, i + 1), u(s, i + 3), u(s, i + 5), 255)
                    TextureFormat.RGBA64 -> put(out, o, u(s, i + 1), u(s, i + 3), u(s, i + 5), u(s, i + 7))
                    TextureFormat.RGB9e5Float -> {
                        val n = u16(s, i) or (u16(s, i + 2) shl 16)
                        val scale = Math.pow(2.0, ((n ushr 27) and 0x1F) - 24.0)
                        put(
                            out, o, f8((n and 0x1FF) * scale), f8(((n ushr 9) and 0x1FF) * scale),
                            f8(((n ushr 18) and 0x1FF) * scale), 255
                        )
                    }
                    else -> throw UnsupportedFormatException(TextureFormat.unsupportedReason(format))
                }
            }
        }
    }

    private const val OPAQUE_BLACK = 0xFF shl 24

    private fun u(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
    private fun u16(b: ByteArray, i: Int): Int = u(b, i) or (u(b, i + 1) shl 8)
    private fun f32(b: ByteArray, i: Int): Double =
        java.lang.Float.intBitsToFloat(u16(b, i) or (u16(b, i + 2) shl 16)).toDouble()
    private fun n4(v: Int): Int = (v shl 4) or v

    private fun f8(v: Double): Int {
        if (v.isNaN()) return 0
        val r = Math.round(v * 255.0)
        return if (r < 0) 0 else if (r > 255) 255 else r.toInt()
    }

    /** IEEE 754 binary16 to double. */
    fun half(h: Int): Double {
        val sign = if (h and 0x8000 != 0) -1.0 else 1.0
        val exp = (h ushr 10) and 0x1F
        val mant = h and 0x3FF
        return when (exp) {
            0 -> sign * mant * Math.pow(2.0, -24.0)
            31 -> if (mant == 0) sign * Double.POSITIVE_INFINITY else Double.NaN
            else -> sign * (1.0 + mant / 1024.0) * Math.pow(2.0, exp - 15.0)
        }
    }

    private fun put(out: ByteArray, o: Int, r: Int, g: Int, b: Int, a: Int) {
        out[o] = r.toByte()
        out[o + 1] = g.toByte()
        out[o + 2] = b.toByte()
        out[o + 3] = a.toByte()
    }

    private fun putArgb(out: ByteArray, o: Int, argb: Int) {
        out[o] = (argb ushr 16).toByte()
        out[o + 1] = (argb ushr 8).toByte()
        out[o + 2] = argb.toByte()
        out[o + 3] = (argb ushr 24).toByte()
    }
}
