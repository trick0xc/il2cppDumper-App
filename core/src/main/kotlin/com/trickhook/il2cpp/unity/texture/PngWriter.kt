package com.trickhook.il2cpp.unity.texture

import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * Minimal streaming PNG encoder: 8 bit RGBA (colour type 6), no interlace,
 * filter type 0 on every row. Rows are written top to bottom with [writeRow];
 * IDAT chunks are emitted every 64 KB so the image is never held whole.
 */
class PngWriter(private val out: OutputStream, val width: Int, val height: Int, level: Int = 6) : AutoCloseable {

    private val deflater = Deflater(level)
    private val idat = ChunkStream(out)
    private val zip = DeflaterOutputStream(idat, deflater, 1 shl 16)
    private var rows = 0
    private var finished = false

    init {
        require(width > 0 && height > 0) { "imagem vazia ${width}x$height" }
        out.write(SIGNATURE)
        val ihdr = ByteArray(13)
        putInt(ihdr, 0, width)
        putInt(ihdr, 4, height)
        ihdr[8] = 8 // bit depth
        ihdr[9] = 6 // RGBA
        ihdr[10] = 0
        ihdr[11] = 0
        ihdr[12] = 0
        writeChunk(out, "IHDR", ihdr, 0, ihdr.size)
    }

    /** One row of `width * 4` RGBA bytes starting at [offset]. */
    fun writeRow(rgba: ByteArray, offset: Int = 0) {
        check(rows < height) { "linhas demais" }
        zip.write(0)
        zip.write(rgba, offset, width * 4)
        rows++
    }

    fun finish() {
        if (finished) return
        check(rows == height) { "PNG incompleto: $rows de $height linhas" }
        zip.finish()
        idat.flushChunk()
        writeChunk(out, "IEND", ByteArray(0), 0, 0)
        out.flush()
        deflater.end()
        finished = true
    }

    override fun close() {
        if (!finished) deflater.end()
    }

    private class ChunkStream(private val out: OutputStream) : OutputStream() {
        private val buf = ByteArray(1 shl 16)
        private var len = 0

        override fun write(b: Int) {
            if (len == buf.size) flushChunk()
            buf[len++] = b.toByte()
        }

        override fun write(b: ByteArray, off: Int, n: Int) {
            var o = off
            var left = n
            while (left > 0) {
                if (len == buf.size) flushChunk()
                val step = minOf(left, buf.size - len)
                System.arraycopy(b, o, buf, len, step)
                len += step
                o += step
                left -= step
            }
        }

        fun flushChunk() {
            if (len > 0) writeChunk(out, "IDAT", buf, 0, len)
            len = 0
        }
    }

    companion object {
        val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        private fun putInt(b: ByteArray, o: Int, v: Int) {
            b[o] = (v ushr 24).toByte()
            b[o + 1] = (v ushr 16).toByte()
            b[o + 2] = (v ushr 8).toByte()
            b[o + 3] = v.toByte()
        }

        internal fun writeChunk(out: OutputStream, type: String, data: ByteArray, off: Int, len: Int) {
            val header = ByteArray(8)
            putInt(header, 0, len)
            val typeBytes = type.toByteArray(Charsets.US_ASCII)
            System.arraycopy(typeBytes, 0, header, 4, 4)
            out.write(header)
            out.write(data, off, len)
            val crc = CRC32()
            crc.update(typeBytes)
            crc.update(data, off, len)
            val tail = ByteArray(4)
            putInt(tail, 0, crc.value.toInt())
            out.write(tail)
        }

        /** Whole-image convenience: [rgba] is `width * height * 4` bytes, top row first. */
        fun write(out: OutputStream, width: Int, height: Int, rgba: ByteArray) {
            PngWriter(out, width, height).use { png ->
                for (y in 0 until height) png.writeRow(rgba, y * width * 4)
                png.finish()
            }
        }
    }
}
