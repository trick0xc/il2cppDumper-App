package com.trickhook.il2cpp.unity

import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

class ZipEntryInfo(
    val name: String,
    val method: Int,
    val compressedSize: Long,
    val size: Long,
    val localHeaderOffset: Long
) {
    val isStored: Boolean get() = method == 0
    val isDirectory: Boolean get() = name.endsWith("/")
}

/**
 * Central directory of a ZIP (APK, split APK, OBB), Zip64 aware. Stored
 * entries — which is how Unity ships its data in an APK — are read in place
 * through [open] without copying; deflated ones go through [ZipFile].
 */
class ZipIndex(val file: File) : AutoCloseable {

    private val raw = FileData(file)
    val entries: List<ZipEntryInfo>
    private val byName: Map<String, ZipEntryInfo>
    private var zip: ZipFile? = null

    init {
        entries = try {
            readCentralDirectory()
        } catch (e: Throwable) {
            raw.close()
            throw e
        }
        byName = entries.associateBy { it.name }
    }

    operator fun get(name: String): ZipEntryInfo? = byName[name]

    /** Offset of the entry's data in the archive. */
    fun dataOffset(entry: ZipEntryInfo): Long {
        val h = UnityReader(raw, entry.localHeaderOffset, minOf(raw.size, entry.localHeaderOffset + 30))
        if (h.i32() != 0x04034b50) throw IOException("${file.name}: cabecalho local invalido em ${entry.name}")
        h.skip(22)
        val nameLen = h.u16()
        val extraLen = h.u16()
        return entry.localHeaderOffset + 30 + nameLen + extraLen
    }

    /** Stored entries as a slice of the archive; null when the entry is compressed. */
    fun openStored(entry: ZipEntryInfo): RandomData? {
        if (!entry.isStored) return null
        return SliceData(raw, dataOffset(entry), entry.size, entry.name)
    }

    /** Stream of the (inflated) entry content. */
    fun inputStream(entry: ZipEntryInfo): java.io.InputStream {
        if (entry.isStored) return raw.inputStream(dataOffset(entry), entry.size)
        val z = zip ?: ZipFile(file).also { zip = it }
        val ze = z.getEntry(entry.name) ?: throw IOException("${file.name}: ${entry.name} nao encontrado")
        return z.getInputStream(ze)
    }

    /** First [n] bytes of the entry (fewer if it is shorter). */
    fun head(entry: ZipEntryInfo, n: Int): ByteArray {
        val want = minOf(n.toLong(), entry.size).toInt()
        val out = ByteArray(want)
        inputStream(entry).use { s ->
            var done = 0
            while (done < want) {
                val r = s.read(out, done, want - done)
                if (r <= 0) break
                done += r
            }
            return if (done == want) out else out.copyOf(done)
        }
    }

    override fun close() {
        raw.close()
        runCatching { zip?.close() }
        zip = null
    }

    private fun readCentralDirectory(): List<ZipEntryInfo> {
        val size = raw.size
        if (size < 22) throw IOException("${file.name}: pequeno demais para ser ZIP")
        val tailLen = minOf(size, 65_557L).toInt()
        val tail = raw.bytes(size - tailLen, tailLen)
        var eocd = -1
        for (i in tailLen - 22 downTo 0) {
            if (tail[i].toInt() == 0x50 && tail[i + 1].toInt() == 0x4b && tail[i + 2].toInt() == 5 && tail[i + 3].toInt() == 6) {
                eocd = i
                break
            }
        }
        if (eocd < 0) throw IOException("${file.name}: fim do diretorio central nao encontrado (nao e ZIP?)")
        val t = UnityReader(ArrayData(tail), eocd.toLong(), tailLen.toLong())
        t.skip(10)
        var count = t.u16().toLong()
        t.u32() // size
        var cdOffset = t.u32()
        val eocdAbs = size - tailLen + eocd
        if (count == 0xFFFFL || cdOffset == 0xFFFFFFFFL) {
            // Zip64 locator sits 20 bytes before the EOCD.
            val locAt = eocdAbs - 20
            if (locAt >= 0) {
                val loc = UnityReader(raw, locAt, locAt + 20)
                if (loc.i32() == 0x07064b50) {
                    loc.u32()
                    val z64 = loc.i64()
                    val z = UnityReader(raw, z64, minOf(size, z64 + 56))
                    if (z.i32() == 0x06064b50) {
                        z.skip(28)
                        count = z.i64()
                        z.i64()
                        cdOffset = z.i64()
                    }
                }
            }
        }
        val out = ArrayList<ZipEntryInfo>(minOf(count, 1_000_000L).toInt())
        val r = UnityReader(raw, cdOffset, eocdAbs)
        for (i in 0 until count) {
            if (r.i32() != 0x02014b50) throw IOException("${file.name}: entrada $i do diretorio central invalida")
            r.skip(6)
            val method = r.u16()
            r.skip(8)
            var csize = r.u32()
            var usize = r.u32()
            val nameLen = r.u16()
            val extraLen = r.u16()
            val commentLen = r.u16()
            r.skip(8)
            var offset = r.u32()
            val name = String(r.bytes(nameLen), Charsets.UTF_8)
            val extraEnd = r.position + extraLen
            while (r.position + 4 <= extraEnd) {
                val id = r.u16()
                val len = r.u16()
                val next = r.position + len
                if (id == 1) {
                    if (usize == 0xFFFFFFFFL && r.position + 8 <= next) usize = r.i64()
                    if (csize == 0xFFFFFFFFL && r.position + 8 <= next) csize = r.i64()
                    if (offset == 0xFFFFFFFFL && r.position + 8 <= next) offset = r.i64()
                }
                r.seek(next)
            }
            r.seek(extraEnd + commentLen)
            out += ZipEntryInfo(name, method, csize, usize, offset)
        }
        return out
    }

    companion object {
        fun isZip(file: File): Boolean = runCatching {
            file.inputStream().use { s ->
                val b = ByteArray(4)
                s.read(b) == 4 && b[0].toInt() == 0x50 && b[1].toInt() == 0x4b && b[2].toInt() == 3 && b[3].toInt() == 4
            }
        }.getOrDefault(false)
    }
}
