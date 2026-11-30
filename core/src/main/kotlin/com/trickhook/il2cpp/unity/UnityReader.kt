package com.trickhook.il2cpp.unity

import java.io.EOFException

/**
 * Cursor over a [RandomData] window `[start, end)` with a small read buffer.
 * Positions are absolute in the underlying data. Alignment is relative to
 * [alignBase] (the start of the object or the start of the file).
 */
class UnityReader(
    val data: RandomData,
    val start: Long = 0L,
    val end: Long = data.size,
    var bigEndian: Boolean = false,
    var alignBase: Long = start
) {
    var position: Long = start

    private val buffer = ByteArray(minOf(BUFFER.toLong(), maxOf(16L, end - start)).toInt())
    private var bufStart = 0L
    private var bufLen = 0

    val remaining: Long get() = end - position

    fun seek(pos: Long) {
        position = pos
    }

    fun skip(n: Long) {
        need(n)
        position += n
    }

    fun align(n: Int = 4) {
        val rel = position - alignBase
        val mod = (rel % n).toInt()
        if (mod != 0) position = minOf(position + (n - mod), end)
    }

    private fun need(n: Long) {
        if (n < 0 || position + n > end) {
            throw EOFException("${data.name}: leitura de $n bytes em $position passa do fim ($end)")
        }
    }

    private fun fill(n: Int) {
        need(n.toLong())
        if (position >= bufStart && position + n <= bufStart + bufLen) return
        bufStart = position
        val want = minOf(buffer.size.toLong(), end - position).toInt()
        data.readFully(position, buffer, 0, want)
        bufLen = want
    }

    fun u8(): Int {
        fill(1)
        val v = buffer[(position - bufStart).toInt()].toInt() and 0xFF
        position++
        return v
    }

    fun i8(): Int = u8().toByte().toInt()

    fun bool(): Boolean = u8() != 0

    fun i16(): Int {
        fill(2)
        val p = (position - bufStart).toInt()
        val a = buffer[p].toInt() and 0xFF
        val b = buffer[p + 1].toInt() and 0xFF
        position += 2
        return (if (bigEndian) (a shl 8) or b else (b shl 8) or a).toShort().toInt()
    }

    fun u16(): Int = i16() and 0xFFFF

    fun i32(): Int {
        fill(4)
        val p = (position - bufStart).toInt()
        val a = buffer[p].toInt() and 0xFF
        val b = buffer[p + 1].toInt() and 0xFF
        val c = buffer[p + 2].toInt() and 0xFF
        val d = buffer[p + 3].toInt() and 0xFF
        position += 4
        return if (bigEndian) (a shl 24) or (b shl 16) or (c shl 8) or d
        else (d shl 24) or (c shl 16) or (b shl 8) or a
    }

    fun u32(): Long = i32().toLong() and 0xFFFFFFFFL

    fun i64(): Long {
        val first = i32().toLong() and 0xFFFFFFFFL
        val second = i32().toLong() and 0xFFFFFFFFL
        return if (bigEndian) (first shl 32) or second else (second shl 32) or first
    }

    fun f32(): Float = java.lang.Float.intBitsToFloat(i32())

    fun f64(): Double = java.lang.Double.longBitsToDouble(i64())

    fun bytes(n: Int): ByteArray {
        need(n.toLong())
        val out = ByteArray(n)
        if (n <= buffer.size) {
            if (n > 0) {
                fill(n)
                System.arraycopy(buffer, (position - bufStart).toInt(), out, 0, n)
            }
        } else {
            data.readFully(position, out, 0, n)
        }
        position += n
        return out
    }

    /** Null terminated UTF-8 string, at most [limit] bytes. */
    fun cstring(limit: Int = 1 shl 16): String {
        val out = java.io.ByteArrayOutputStream()
        var count = 0
        while (true) {
            if (position >= end) break
            val b = u8()
            if (b == 0) break
            out.write(b)
            if (++count > limit) throw IllegalStateException("${data.name}: string sem terminador em $position")
        }
        return out.toString("UTF-8")
    }

    /** Int32 length, bytes, then align to 4. */
    fun alignedString(maxLength: Int = 1 shl 24): String {
        val len = i32()
        if (len < 0 || len > maxLength || len > remaining) {
            throw IllegalStateException("${data.name}: tamanho de string invalido $len em ${position - 4}")
        }
        val s = String(bytes(len), Charsets.UTF_8)
        align(4)
        return s
    }

    companion object {
        const val BUFFER = 1 shl 15
    }
}
