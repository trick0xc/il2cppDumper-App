package com.trickhook.il2cpp.unity

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

class Lz4Test {

    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun overlappingMatchThenFinalLiterals() {
        // token 0x35: 3 literals "abc", match length 5+4 = 9 at offset 3 (overlaps the output being written)
        // token 0x50: last sequence, 5 literals
        val src = b(0x35, 'a'.code, 'b'.code, 'c'.code, 0x03, 0x00, 0x50, 'X'.code, 'Y'.code, 'Z'.code, 'W'.code, 'V'.code)
        val expected = "abcabcabcabcXYZWV".toByteArray()
        assertContentEquals(expected, Lz4.decompress(src, expected.size))
        val out = ByteArrayOutputStream()
        Lz4.decompressStream(ByteArrayInputStream(src), src.size.toLong(), out, expected.size.toLong())
        assertContentEquals(expected, out.toByteArray())
    }

    @Test
    fun lengthExtensions() {
        // 20 literals: nibble 15 + extension byte 5. Match of 4+15+255+1 = 275 bytes at offset 1 (run of the
        // last literal), extension bytes 255 then 1. Then 5 final literals.
        val literals = ByteArray(20) { ('A'.code + it).toByte() }
        val src = ByteArrayOutputStream().apply {
            write(0xFF); write(5); write(literals)
            write(0x01); write(0x00)
            write(255); write(1)
            write(0x50); write("12345".toByteArray())
        }.toByteArray()
        val expected = literals + ByteArray(275) { literals.last() } + "12345".toByteArray()
        assertContentEquals(expected, Lz4.decompress(src, expected.size))
    }

    @Test
    fun literalOnlyBlock() {
        val src = b(0x40, 1, 2, 3, 4)
        assertContentEquals(b(1, 2, 3, 4), Lz4.decompress(src, 4))
    }

    @Test
    fun rejectsBadOffsetsAndOverruns() {
        assertFailsWith<IOException> { Lz4.decompress(b(0x10, 'a'.code, 0x00, 0x00, 0x00), 10) } // offset 0
        assertFailsWith<IOException> { Lz4.decompress(b(0x10, 'a'.code, 0x05, 0x00, 0x00), 10) } // before start
        assertFailsWith<IOException> { Lz4.decompress(b(0x50, 1, 2, 3, 4, 5), 3) } // output too small
    }

    @Test
    fun roundTripWithTestCompressor() {
        val rnd = Random(7)
        val parts = ArrayList<Byte>()
        repeat(4000) {
            if (rnd.nextInt(4) == 0) repeat(rnd.nextInt(1, 40)) { parts += rnd.nextInt(256).toByte() }
            else "Unity TextAsset m_Script ".toByteArray().forEach { parts += it }
        }
        val raw = parts.toByteArray()
        val packed = TestLz4.compress(raw)
        assert(packed.size < raw.size)
        assertContentEquals(raw, Lz4.decompress(packed, raw.size))
        val out = ByteArrayOutputStream()
        Lz4.decompressStream(ByteArrayInputStream(packed), packed.size.toLong(), out, raw.size.toLong())
        assertContentEquals(raw, out.toByteArray())
    }

    @Test
    fun lzmaBlockThroughCompression() {
        val raw = ByteArray(300_000) { (it % 251).toByte() }
        val packed = BundleWriter.lzma(raw)
        assertContentEquals(raw, Compression.toArray(Compression.LZMA, packed, raw.size))
        val out = ByteArrayOutputStream()
        Compression.toStream(Compression.LZMA, ByteArrayInputStream(packed), packed.size.toLong(), out, raw.size.toLong())
        assertContentEquals(raw, out.toByteArray())
    }
}
