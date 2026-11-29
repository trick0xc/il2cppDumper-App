package com.trickhook.il2cpp.unity

import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * Random access to a blob that may be far larger than the heap: an APK entry
 * stored without compression, a temp file, a decompressed bundle stream. Only
 * the bytes asked for are ever copied onto the heap.
 *
 * Implementations must be safe to read from one thread at a time; the file
 * backed one uses positional reads and is safe from several.
 */
interface RandomData : Closeable {
    val size: Long
    val name: String

    /** Reads up to [len] bytes at [pos]; returns how many were read (less only at the end). */
    fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int

    override fun close() {}
}

fun RandomData.readFully(pos: Long, dst: ByteArray, off: Int = 0, len: Int = dst.size - off) {
    var done = 0
    while (done < len) {
        val n = read(pos + done, dst, off + done, len - done)
        if (n <= 0) throw EOFException("$name: fim inesperado em ${pos + done} (tamanho $size)")
        done += n
    }
}

fun RandomData.bytes(pos: Long, len: Int): ByteArray {
    require(len >= 0) { "tamanho negativo $len" }
    if (pos < 0 || pos + len > size) throw EOFException("$name: leitura fora do arquivo ($pos+$len > $size)")
    val out = ByteArray(len)
    readFully(pos, out, 0, len)
    return out
}

/** Copies [len] bytes at [pos] to [out] in 64 KB steps. */
fun RandomData.copyTo(pos: Long, len: Long, out: java.io.OutputStream) {
    val buf = ByteArray(minOf(len, 1L shl 16).toInt().coerceAtLeast(1))
    var done = 0L
    while (done < len) {
        val step = minOf(buf.size.toLong(), len - done).toInt()
        readFully(pos + done, buf, 0, step)
        out.write(buf, 0, step)
        done += step
    }
}

fun RandomData.slice(start: Long, length: Long, name: String = this.name): RandomData =
    SliceData(this, start, length, name)

fun RandomData.inputStream(start: Long = 0L, length: Long = size - start): InputStream =
    RandomDataInputStream(this, start, length)

class ArrayData(
    private val data: ByteArray,
    private val offset: Int = 0,
    private val length: Int = data.size - offset,
    override val name: String = "memoria"
) : RandomData {
    override val size: Long get() = length.toLong()

    override fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
        if (pos >= length) return -1
        val n = minOf(len.toLong(), length - pos).toInt()
        System.arraycopy(data, offset + pos.toInt(), dst, off, n)
        return n
    }
}

/** A file read with positional reads; nothing is mapped and nothing is cached. */
class FileData(val file: File, override val name: String = file.name, private val deleteOnClose: Boolean = false) : RandomData {
    private val handle = RandomAccessFile(file, "r")
    private val channel = handle.channel
    override val size: Long = handle.length()

    override fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
        if (pos >= size) return -1
        val buffer = ByteBuffer.wrap(dst, off, minOf(len.toLong(), size - pos).toInt())
        var total = 0
        while (buffer.hasRemaining()) {
            val n = channel.read(buffer, pos + total)
            if (n <= 0) break
            total += n
        }
        return if (total == 0) -1 else total
    }

    override fun close() {
        runCatching { handle.close() }
        if (deleteOnClose) file.delete()
    }
}

class SliceData(
    private val base: RandomData,
    private val start: Long,
    private val length: Long,
    override val name: String
) : RandomData {
    init {
        if (start < 0 || length < 0 || start + length > base.size) {
            throw IOException("$name: fatia $start+$length fora de ${base.name} (${base.size})")
        }
    }

    override val size: Long get() = length

    override fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
        if (pos >= length) return -1
        val n = minOf(len.toLong(), length - pos).toInt()
        return base.read(start + pos, dst, off, n)
    }
}

/** `name.split0`, `name.split1`, ... read as one file. */
class ConcatData(private val parts: List<RandomData>, override val name: String) : RandomData {
    private val starts = LongArray(parts.size + 1).also { arr ->
        for (i in parts.indices) arr[i + 1] = arr[i] + parts[i].size
    }
    override val size: Long get() = starts[parts.size]

    override fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
        if (pos >= size) return -1
        var index = java.util.Arrays.binarySearch(starts, pos)
        if (index < 0) index = -index - 2
        while (index < parts.size && starts[index + 1] <= pos) index++
        val part = parts[index]
        val local = pos - starts[index]
        val n = minOf(len.toLong(), part.size - local).toInt()
        return part.read(local, dst, off, n)
    }

    override fun close() {
        parts.forEach { runCatching { it.close() } }
    }
}

private class RandomDataInputStream(
    private val data: RandomData,
    private var pos: Long,
    length: Long
) : InputStream() {
    private val end = pos + length
    private val one = ByteArray(1)

    override fun read(): Int = if (read(one, 0, 1) <= 0) -1 else one[0].toInt() and 0xFF

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (pos >= end) return -1
        val n = data.read(pos, b, off, minOf(len.toLong(), end - pos).toInt())
        if (n <= 0) return -1
        pos += n
        return n
    }

    override fun skip(n: Long): Long {
        val step = minOf(n, end - pos).coerceAtLeast(0)
        pos += step
        return step
    }

    override fun available(): Int = minOf(end - pos, Int.MAX_VALUE.toLong()).toInt()
}
