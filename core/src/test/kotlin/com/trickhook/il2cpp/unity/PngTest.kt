package com.trickhook.il2cpp.unity

import com.trickhook.il2cpp.unity.texture.PngWriter
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Inflater
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Independent PNG reader for the tests: checks chunk CRCs, inflates IDAT, undoes filter 0 only. */
object PngTestUtil {
    class Image(val width: Int, val height: Int, val rgba: ByteArray, val chunks: List<String>)

    private fun be32(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or
        ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)

    fun decode(png: ByteArray): Image {
        assertContentEquals(PngWriter.SIGNATURE, png.copyOfRange(0, 8))
        var p = 8
        var width = 0
        var height = 0
        val idat = ByteArrayOutputStream()
        val chunks = ArrayList<String>()
        while (p < png.size) {
            val len = be32(png, p)
            val type = String(png, p + 4, 4, Charsets.US_ASCII)
            val crc = CRC32().apply { update(png, p + 4, 4 + len) }.value.toInt()
            assertEquals(crc, be32(png, p + 8 + len), "CRC do chunk $type")
            chunks += type
            when (type) {
                "IHDR" -> {
                    width = be32(png, p + 8)
                    height = be32(png, p + 12)
                    assertEquals(8, png[p + 16].toInt()) // bit depth
                    assertEquals(6, png[p + 17].toInt()) // RGBA
                    assertEquals(0, png[p + 20].toInt()) // no interlace
                }
                "IDAT" -> idat.write(png, p + 8, len)
            }
            p += 12 + len
        }
        assertEquals("IEND", chunks.last())
        val inflater = Inflater()
        inflater.setInput(idat.toByteArray())
        val raw = ByteArray(height * (1 + width * 4))
        var n = 0
        while (n < raw.size && !inflater.finished()) n += inflater.inflate(raw, n, raw.size - n)
        assertEquals(raw.size, n)
        assertTrue(inflater.finished())
        val rgba = ByteArray(width * height * 4)
        for (y in 0 until height) {
            assertEquals(0, raw[y * (1 + width * 4)].toInt(), "filtro da linha $y")
            System.arraycopy(raw, y * (1 + width * 4) + 1, rgba, y * width * 4, width * 4)
        }
        return Image(width, height, rgba, chunks)
    }
}

class PngTest {

    @Test
    fun encodesPixelForPixel() {
        val rnd = Random(3)
        for ((w, h) in listOf(1 to 1, 3 to 2, 17 to 5, 300 to 260)) {
            val rgba = ByteArray(w * h * 4) { rnd.nextInt(256).toByte() }
            val out = ByteArrayOutputStream()
            PngWriter.write(out, w, h, rgba)
            val img = PngTestUtil.decode(out.toByteArray())
            assertEquals(w, img.width)
            assertEquals(h, img.height)
            assertContentEquals(rgba, img.rgba)
            assertEquals("IHDR", img.chunks.first())
            if (w == 300) assertTrue(img.chunks.count { it == "IDAT" } > 1, "IDAT em pedacos de 64 KB")
        }
    }
}
