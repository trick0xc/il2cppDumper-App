package com.dhg0x.il2cpp.unity

import com.dhg0x.il2cpp.unity.texture.TextureDecoder
import com.dhg0x.il2cpp.unity.texture.TextureFormat
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TextureDecoderTest {

    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    /** Row-major 4x4 RGBA of a single block. */
    private fun block(format: Int, data: ByteArray, w: Int = 4, h: Int = 4) = TextureDecoder.decodeRgba(format, w, h, data)

    private fun px(img: ByteArray, x: Int, y: Int, w: Int = 4) = IntArray(4) { img[(y * w + x) * 4 + it].toInt() and 0xFF }.toList()

    @Test
    fun etc1IndividualMode() {
        // diff bit 0: 4 bit base colours 0x8 -> 0x88 (136) for the left 2x4 sub-block and 0x4 -> 0x44 (68) for the
        // right one (flip 0). Table code words 0 ({2, 8}) and 7 ({47, 183}). Pixel index bits are column-major:
        // pixel (0,0) is bit 0 (msb 1, lsb 1: -8), (1,2) is bit 6 (lsb: +8), (3,1) is bit 13 (msb, lsb: -183).
        val img = block(TextureFormat.ETC_RGB4, b(0x84, 0x84, 0x84, 0x1C, 0x20, 0x01, 0x20, 0x41))
        val expected = arrayOf(
            intArrayOf(128, 138, 115, 115),
            intArrayOf(138, 138, 115, 0),
            intArrayOf(138, 144, 115, 115),
            intArrayOf(138, 138, 115, 115)
        )
        for (y in 0..3) for (x in 0..3) {
            val g = expected[y][x]
            assertEquals(listOf(g, g, g, 255), px(img, x, y), "pixel $x,$y")
        }
    }

    @Test
    fun etc1DifferentialModeFlipped() {
        // diff bit 1: base 5 bit 16 -> 132, delta +1 -> 17 -> 140; flip 1 puts sub-blocks on top / bottom;
        // code words 1 ({5, 17}) and 2 ({9, 29}); all indices 0 -> +5 and +9.
        val data = b(0x81, 0x81, 0x81, 0x2B, 0, 0, 0, 0)
        for (format in listOf(TextureFormat.ETC_RGB4, TextureFormat.ETC2_RGB)) {
            val img = block(format, data)
            for (x in 0..3) {
                assertEquals(listOf(137, 137, 137, 255), px(img, x, 0))
                assertEquals(listOf(137, 137, 137, 255), px(img, x, 1))
                assertEquals(listOf(149, 149, 149, 255), px(img, x, 2))
                assertEquals(listOf(149, 149, 149, 255), px(img, x, 3))
            }
        }
    }

    @Test
    fun etc2AlphaBlock() {
        // EAC alpha: base 200, multiplier 1, table 13 {-1,-2,-3,-10,0,1,2,9}. Indices: pixel (0,0) (most
        // significant 3 bits) = 3 -> 190, everything else 7 -> 209. Colour half as in the differential test.
        val img = block(TextureFormat.ETC2_RGBA8, b(200, 0x1D, 0x7F, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0x81, 0x81, 0x81, 0x2B, 0, 0, 0, 0))
        assertEquals(listOf(137, 137, 137, 190), px(img, 0, 0))
        assertEquals(listOf(137, 137, 137, 209), px(img, 1, 0))
        assertEquals(listOf(149, 149, 149, 209), px(img, 3, 3))
    }

    @Test
    fun bc1FourColourMode() {
        // colour0 0xF800 (pure red) > colour1 0x001F (pure blue): 4 colour mode; c2 = (2c0+c1)/3, c3 = (c0+2c1)/3.
        // Index byte 0xE4 = 0b11_10_01_00 gives c0, c1, c2, c3 across every row.
        val img = block(TextureFormat.DXT1, b(0x00, 0xF8, 0x1F, 0x00, 0xE4, 0xE4, 0xE4, 0xE4))
        for (y in 0..3) {
            assertEquals(listOf(255, 0, 0, 255), px(img, 0, y))
            assertEquals(listOf(0, 0, 255, 255), px(img, 1, y))
            assertEquals(listOf(170, 0, 85, 255), px(img, 2, y))
            assertEquals(listOf(85, 0, 170, 255), px(img, 3, y))
        }
    }

    @Test
    fun bc1ThreeColourMode() {
        // colour0 <= colour1: c2 = (c0+c1)/2, c3 = black.
        val img = block(TextureFormat.DXT1, b(0x1F, 0x00, 0x00, 0xF8, 0xE4, 0xE4, 0xE4, 0xE4))
        assertEquals(listOf(0, 0, 255, 255), px(img, 0, 0))
        assertEquals(listOf(255, 0, 0, 255), px(img, 1, 0))
        assertEquals(listOf(127, 0, 127, 255), px(img, 2, 0))
        assertEquals(listOf(0, 0, 0, 255), px(img, 3, 0))
    }

    @Test
    fun astcVoidExtentIsConstant() {
        // 0x1FC block mode, LDR: RGBA as UNORM16 in bytes 8..15; the decoder takes the high bytes.
        val data = b(0xFC, 0xFD, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0x40, 0x80, 0x10, 0x20, 0x00, 0xFF, 0x00, 0x7F)
        for (format in listOf(54, 59)) { // 4x4 and 12x12
            val size = if (format == 54) 4 else 12
            val img = TextureDecoder.decodeRgba(format, size, size, data)
            for (y in 0 until size) for (x in 0 until size) assertEquals(listOf(0x80, 0x20, 0xFF, 0x7F), px(img, x, y, size))
        }
    }

    @Test
    fun uncompressedFormats() {
        assertEquals(listOf(255, 255, 255, 0x7A), px(TextureDecoder.decodeRgba(TextureFormat.Alpha8, 1, 1, b(0x7A)), 0, 0, 1))
        // ARGB4444 little endian 0x8F2C: a=8, r=F, g=2, b=C
        assertEquals(listOf(0xFF, 0x22, 0xCC, 0x88), px(TextureDecoder.decodeRgba(TextureFormat.ARGB4444, 1, 1, b(0x2C, 0x8F)), 0, 0, 1))
        // RGBA4444 0x8F2C: r=8, g=F, b=2, a=C
        assertEquals(listOf(0x88, 0xFF, 0x22, 0xCC), px(TextureDecoder.decodeRgba(TextureFormat.RGBA4444, 1, 1, b(0x2C, 0x8F)), 0, 0, 1))
        // RGB565 0xF81F: magenta
        assertEquals(listOf(255, 0, 255, 255), px(TextureDecoder.decodeRgba(TextureFormat.RGB565, 1, 1, b(0x1F, 0xF8)), 0, 0, 1))
        assertEquals(listOf(3, 2, 1, 4), px(TextureDecoder.decodeRgba(TextureFormat.BGRA32, 1, 1, b(1, 2, 3, 4)), 0, 0, 1))
        assertEquals(listOf(2, 3, 4, 1), px(TextureDecoder.decodeRgba(TextureFormat.ARGB32, 1, 1, b(1, 2, 3, 4)), 0, 0, 1))
        assertEquals(listOf(0xAB, 0, 0, 255), px(TextureDecoder.decodeRgba(TextureFormat.R16, 1, 1, b(0x12, 0xAB)), 0, 0, 1))
        // RGBAHalf: 1.0 (0x3C00), 0.5 (0x3800), 0 and 2.0 (clamped)
        assertEquals(listOf(255, 128, 0, 255), px(TextureDecoder.decodeRgba(TextureFormat.RGBAHalf, 1, 1, b(0x00, 0x3C, 0x00, 0x38, 0, 0, 0x00, 0x40)), 0, 0, 1))
        assertFailsWith<UnsupportedFormatException> { TextureDecoder.decodeRgba(TextureFormat.ETC2_RGBA8Crunched, 4, 4, ByteArray(16)) }
    }

    @Test
    fun pngIsFlippedAndCropped() {
        // 3x5 RGB24: block rows are single pixels; PNG row 0 must be the last row of the data
        val w = 3
        val h = 5
        val data = ByteArray(w * h * 3) { it.toByte() }
        val out = ByteArrayOutputStream()
        TextureDecoder.toPng(TextureFormat.RGB24, w, h, ArrayData(data), 0, data.size.toLong(), out)
        val img = PngTestUtil.decode(out.toByteArray())
        for (y in 0 until h) for (x in 0 until w) {
            val i = ((h - 1 - y) * w + x) * 3
            assertEquals(listOf(i, i + 1, i + 2, 255), px(img.rgba, x, y, w))
        }
        // ETC 6x6: padded to 2x2 blocks, cropped to 6x6
        val etc = ByteArray(4 * 8) { if (it % 8 == 3) 0x2B else 0x81.toByte() }
        val o2 = ByteArrayOutputStream()
        TextureDecoder.toPng(TextureFormat.ETC_RGB4, 6, 6, ArrayData(etc), 0, etc.size.toLong(), o2)
        assertEquals(6, PngTestUtil.decode(o2.toByteArray()).height)
    }

    // ---------------------------------------------------------------- reference fixtures
    //
    // core/src/test/resources/unity/textures: random blocks (ETC/EAC/BC) decoded by texture2ddecoder 1.0.6
    // (the C++ decoder AssetStudio and UnityPy use), and ASTC images encoded and decoded by ARM's astcenc
    // (astc-encoder-py 0.1.12). `.in` is the compressed data, `.out` the RGBA result in file row order.

    private fun resource(name: String): ByteArray =
        javaClass.getResourceAsStream("/unity/textures/$name")!!.use { it.readBytes() }

    @Test
    fun matchesTexture2DDecoderOnRandomBlocks() {
        val formats = mapOf(
            "ETC_RGB4" to TextureFormat.ETC_RGB4, "ETC2_RGB" to TextureFormat.ETC2_RGB,
            "ETC2_RGBA1" to TextureFormat.ETC2_RGBA1, "ETC2_RGBA8" to TextureFormat.ETC2_RGBA8,
            "EAC_R" to TextureFormat.EAC_R, "EAC_R_SIGNED" to TextureFormat.EAC_R_SIGNED,
            "EAC_RG" to TextureFormat.EAC_RG, "EAC_RG_SIGNED" to TextureFormat.EAC_RG_SIGNED,
            "DXT1" to TextureFormat.DXT1, "DXT5" to TextureFormat.DXT5, "BC4" to TextureFormat.BC4, "BC5" to TextureFormat.BC5,
            // 8 blocos de cada um dos 8 modos do BC7
            "BC7" to TextureFormat.BC7
        )
        for ((name, format) in formats) {
            val got = TextureDecoder.decodeRgba(format, 32, 32, resource("$name.in"))
            assertContentEquals(resource("$name.out"), got, name)
        }
    }

    @Test
    fun astcMatchesReferenceEncoderOutput() {
        for (size in listOf(4, 5, 6, 8, 10, 12)) {
            val w = 3 * size + 1
            val format = TextureFormat.ASTC_RGBA_4x4 + listOf(4, 5, 6, 8, 10, 12).indexOf(size)
            val got = TextureDecoder.decodeRgba(format, w, w, resource("ASTC_${size}x$size.in"))
            // exact against texture2ddecoder, within one step of astcenc (it rounds the UNORM8 conversion differently)
            assertContentEquals(resource("ASTC_${size}x$size.t2d"), got, "ASTC ${size}x$size vs texture2ddecoder")
            val ref = resource("ASTC_${size}x$size.out")
            var worst = 0
            for (i in ref.indices) worst = maxOf(worst, Math.abs((ref[i].toInt() and 0xFF) - (got[i].toInt() and 0xFF)))
            assertTrue(worst <= 1, "ASTC ${size}x$size: diferenca maxima $worst")
        }
    }
}
