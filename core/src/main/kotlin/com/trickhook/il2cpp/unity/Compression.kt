package com.trickhook.il2cpp.unity

import org.tukaani.xz.LZMAInputStream
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** The compression kinds of a UnityFS block (`flags & 0x3F`). */
object Compression {
    const val NONE = 0
    const val LZMA = 1
    const val LZ4 = 2
    const val LZ4HC = 3
    const val LZHAM = 4

    fun name(type: Int): String = when (type) {
        NONE -> "nenhuma"
        LZMA -> "LZMA"
        LZ4 -> "LZ4"
        LZ4HC -> "LZ4HC"
        LZHAM -> "LZHAM"
        else -> "desconhecida($type)"
    }

    fun toArray(type: Int, compressed: ByteArray, outSize: Int): ByteArray = when (type) {
        NONE -> {
            if (compressed.size < outSize) throw IOException("bloco sem compressao truncado")
            if (compressed.size == outSize) compressed else compressed.copyOf(outSize)
        }
        LZ4, LZ4HC -> Lz4.decompress(compressed, outSize)
        LZMA -> {
            val out = ByteArray(outSize)
            DataInputStream(lzmaStream(ByteArrayInputStream(compressed), outSize.toLong())).use { it.readFully(out) }
            out
        }
        else -> throw IOException("compressao ${name(type)} nao suportada")
    }

    /** Streams one block to [out] without holding it on the heap. */
    fun toStream(type: Int, input: InputStream, compressedSize: Long, out: OutputStream, outSize: Long) {
        when (type) {
            NONE -> copy(input, out, outSize)
            LZ4, LZ4HC -> Lz4.decompressStream(input, compressedSize, out, outSize)
            LZMA -> lzmaStream(input, outSize).use { copy(it, out, outSize) }
            else -> throw IOException("compressao ${name(type)} nao suportada")
        }
    }

    /** Unity LZMA: 5 header bytes (properties, little endian dictionary size), then the raw stream. */
    private fun lzmaStream(input: InputStream, outSize: Long): InputStream {
        val header = ByteArray(5)
        DataInputStream(input).readFully(header)
        val props = header[0]
        val dict = (header[1].toInt() and 0xFF) or ((header[2].toInt() and 0xFF) shl 8) or
            ((header[3].toInt() and 0xFF) shl 16) or ((header[4].toInt() and 0xFF) shl 24)
        val dictSize = if (dict < 0 || dict > (1 shl 30)) 1 shl 30 else dict
        return LZMAInputStream(input, outSize, props, dictSize)
    }

    private fun copy(input: InputStream, out: OutputStream, size: Long) {
        val buf = ByteArray(1 shl 16)
        var left = size
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n <= 0) throw IOException("fim inesperado ao descomprimir (faltam $left bytes)")
            out.write(buf, 0, n)
            left -= n
        }
    }
}
