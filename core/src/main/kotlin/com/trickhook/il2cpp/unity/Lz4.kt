package com.trickhook.il2cpp.unity

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * LZ4 block format decoder (not the frame format): the sequences Unity writes
 * for LZ4 and LZ4HC bundle blocks. Each sequence is a token (high nibble
 * literal length, low nibble match length - 4), optional length extension
 * bytes of 255, the literals, then a 2 byte little endian offset and an
 * optional match length extension. The last sequence has literals only.
 */
object Lz4 {

    fun decompress(src: ByteArray, dstSize: Int): ByteArray {
        val dst = ByteArray(dstSize)
        val written = decompress(src, 0, src.size, dst, 0, dstSize)
        if (written != dstSize) throw IOException("lz4: esperado $dstSize bytes, obtido $written")
        return dst
    }

    /** Returns the number of bytes written to [dst]. Throws on malformed input, never overruns. */
    fun decompress(src: ByteArray, srcOff: Int, srcLen: Int, dst: ByteArray, dstOff: Int, dstLen: Int): Int {
        var ip = srcOff
        val ipEnd = srcOff + srcLen
        var op = dstOff
        val opEnd = dstOff + dstLen
        if (srcLen == 0) return 0
        while (ip < ipEnd) {
            val token = src[ip++].toInt() and 0xFF
            var literal = token ushr 4
            if (literal == 15) {
                while (true) {
                    if (ip >= ipEnd) throw IOException("lz4: fim no tamanho dos literais")
                    val b = src[ip++].toInt() and 0xFF
                    literal += b
                    if (b != 255) break
                }
            }
            if (literal > 0) {
                if (ip + literal > ipEnd) throw IOException("lz4: literais passam do fim da entrada")
                if (op + literal > opEnd) throw IOException("lz4: literais passam do fim da saida")
                System.arraycopy(src, ip, dst, op, literal)
                ip += literal
                op += literal
            }
            if (ip >= ipEnd) break // last sequence
            if (ip + 2 > ipEnd) throw IOException("lz4: offset truncado")
            val offset = (src[ip].toInt() and 0xFF) or ((src[ip + 1].toInt() and 0xFF) shl 8)
            ip += 2
            if (offset == 0 || op - offset < dstOff) throw IOException("lz4: offset invalido $offset")
            var match = (token and 15)
            if (match == 15) {
                while (true) {
                    if (ip >= ipEnd) throw IOException("lz4: fim no tamanho do match")
                    val b = src[ip++].toInt() and 0xFF
                    match += b
                    if (b != 255) break
                }
            }
            match += 4
            if (op + match > opEnd) throw IOException("lz4: match passa do fim da saida")
            var from = op - offset
            if (offset >= match) {
                System.arraycopy(dst, from, dst, op, match)
                op += match
            } else {
                repeat(match) { dst[op++] = dst[from++] }
            }
        }
        return op - dstOff
    }

    /**
     * Streams an LZ4 block of [srcLen] bytes from [input] to [output], keeping
     * only a window on the heap. For blocks too big to hold in memory.
     */
    fun decompressStream(input: InputStream, srcLen: Long, output: OutputStream, dstLen: Long) {
        val src = CountingInput(input, srcLen)
        val window = StreamWindow(output)
        while (!src.done) {
            val token = src.next()
            var literal = (token ushr 4).toLong()
            if (literal == 15L) {
                while (true) {
                    val b = src.next()
                    literal += b
                    if (b != 255) break
                }
            }
            while (literal > 0) {
                window.put(src.next().toByte())
                literal--
            }
            if (src.done) break
            val offset = src.next() or (src.next() shl 8)
            if (offset == 0) throw IOException("lz4: offset invalido 0")
            var match = (token and 15).toLong()
            if (match == 15L) {
                while (true) {
                    val b = src.next()
                    match += b
                    if (b != 255) break
                }
            }
            match += 4
            window.copyMatch(offset, match)
        }
        window.flush()
        if (window.total != dstLen) throw IOException("lz4: esperado $dstLen bytes, obtido ${window.total}")
    }

    private class CountingInput(input: InputStream, private val length: Long) {
        private val stream = java.io.BufferedInputStream(input, 1 shl 16)
        private var read = 0L
        val done: Boolean get() = read >= length

        fun next(): Int {
            if (read >= length) throw IOException("lz4: entrada truncada")
            val b = stream.read()
            if (b < 0) throw IOException("lz4: entrada truncada")
            read++
            return b
        }
    }

    private class StreamWindow(private val out: OutputStream) {
        private val buf = ByteArray(WINDOW * 16)
        private var pos = 0
        private var flushedBase = 0L // total bytes before buf[0]
        val total: Long get() = flushedBase + pos

        fun put(b: Byte) {
            if (pos == buf.size) slide()
            buf[pos++] = b
        }

        fun copyMatch(offset: Int, length: Long) {
            if (offset > pos) throw IOException("lz4: offset $offset antes do inicio")
            var left = length
            while (left > 0) {
                if (pos == buf.size) slide()
                buf[pos] = buf[pos - offset]
                pos++
                left--
            }
        }

        private fun slide() {
            val keep = WINDOW
            out.write(buf, 0, pos - keep)
            System.arraycopy(buf, pos - keep, buf, 0, keep)
            flushedBase += (pos - keep)
            pos = keep
        }

        fun flush() {
            out.write(buf, 0, pos)
            flushedBase += pos
            pos = 0
            out.flush()
        }

        companion object {
            const val WINDOW = 1 shl 16
        }
    }
}
