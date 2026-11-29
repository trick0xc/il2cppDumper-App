package com.trickhook.il2cpp.unity

import java.io.ByteArrayOutputStream

/** Byte writer for building synthetic Unity files in tests. */
class Bytes(var bigEndian: Boolean = false) {
    private val out = ByteArrayOutputStream()
    val size: Int get() = out.size()

    fun u8(v: Int) = apply { out.write(v and 0xFF) }
    fun bool(v: Boolean) = u8(if (v) 1 else 0)
    fun i16(v: Int) = apply {
        if (bigEndian) { u8(v ushr 8); u8(v) } else { u8(v); u8(v ushr 8) }
    }
    fun i32(v: Int) = apply {
        if (bigEndian) { u8(v ushr 24); u8(v ushr 16); u8(v ushr 8); u8(v) }
        else { u8(v); u8(v ushr 8); u8(v ushr 16); u8(v ushr 24) }
    }
    fun i64(v: Long) = apply {
        if (bigEndian) { i32((v ushr 32).toInt()); i32(v.toInt()) } else { i32(v.toInt()); i32((v ushr 32).toInt()) }
    }
    fun f32(v: Float) = i32(java.lang.Float.floatToIntBits(v))
    fun bytes(b: ByteArray) = apply { out.write(b) }
    fun cstr(s: String) = apply { out.write(s.toByteArray(Charsets.UTF_8)); out.write(0) }
    fun align(n: Int, base: Int = 0) = apply { while ((size - base) % n != 0) out.write(0) }
    fun alignedString(s: String) = apply {
        val b = s.toByteArray(Charsets.UTF_8)
        i32(b.size); bytes(b); align(4)
    }
    fun toByteArray(): ByteArray = out.toByteArray()
}

/** Type tree node shorthand for tests. */
fun node(type: String, name: String, size: Int = -1, align: Boolean = false, vararg children: TypeTreeNode): TypeTreeNode {
    val n = TypeTreeNode(type, name, size, metaFlag = if (align) TypeTreeNode.ALIGN_FLAG else 0)
    children.forEach { n.add(it) }
    return n
}

fun stringNode(name: String) = node(
    "string", name, -1, false,
    TypeTreeNode("Array", "Array", -1, typeFlags = 1, metaFlag = TypeTreeNode.ALIGN_FLAG)
        .add(TypeTreeNode("int", "size", 4)).add(TypeTreeNode("char", "data", 1))
)

fun arrayNode(name: String, element: TypeTreeNode, align: Boolean = true) = node(
    "vector", name, -1, false,
    TypeTreeNode("Array", "Array", -1, typeFlags = 1, metaFlag = if (align) TypeTreeNode.ALIGN_FLAG else 0)
        .add(TypeTreeNode("int", "size", 4)).add(element)
)

fun bytesNode(name: String) = arrayNode(name, TypeTreeNode("UInt8", "data", 1))

class TestObject(val pathId: Long, val classId: Int, val data: ByteArray, val scriptId: Boolean = false)

/**
 * Writes a SerializedFile (v17 or v22, also v9-v21 paths that matter here).
 * One type entry per distinct class id; [trees] maps class id → type tree.
 */
class SerializedFileWriter(
    val version: Int,
    val unityVersion: String = "2021.3.5f1",
    val trees: Map<Int, TypeTreeNode> = emptyMap(),
    val enableTypeTree: Boolean = trees.isNotEmpty(),
    val externals: List<String> = emptyList()
) {
    fun write(objects: List<TestObject>): ByteArray {
        val classes = objects.map { it.classId }.distinct()
        val meta = Bytes()
        meta.cstr(unityVersion)
        meta.i32(13) // Android
        if (version >= 13) meta.bool(enableTypeTree)
        meta.i32(classes.size)
        for (cid in classes) {
            meta.i32(cid)
            if (version >= 16) meta.bool(false)
            if (version >= 17) meta.i16(if (cid == 114) 0 else -1)
            if (version >= 13) {
                if (cid == 114) meta.bytes(ByteArray(16) { 0x11 })
                meta.bytes(ByteArray(16) { 0x22 })
            }
            if (enableTypeTree) {
                val tree = trees[cid] ?: node("Unknown", "Base")
                writeBlob(meta, tree)
                if (version >= 21) meta.i32(0)
            }
        }
        // objects
        val headerSize = if (version >= 22) 48 else 20
        val data = Bytes()
        val placed = ArrayList<Pair<TestObject, Int>>()
        for (o in objects) {
            data.align(8)
            placed += o to data.size
            data.bytes(o.data)
        }
        meta.i32(objects.size)
        for ((o, at) in placed) {
            if (version >= 14) {
                meta.align(4, base = -headerSize)
                meta.i64(o.pathId)
            } else meta.i32(o.pathId.toInt())
            if (version >= 22) meta.i64(at.toLong()) else meta.i32(at)
            meta.i32(o.data.size)
            meta.i32(if (version >= 16) classes.indexOf(o.classId) else o.classId)
            if (version < 16) meta.i16(o.classId)
            if (version in 11..16) meta.i16(-1)
            if (version == 15 || version == 16) meta.u8(0)
        }
        if (version >= 11) meta.i32(0) // scripts
        meta.i32(externals.size)
        for (e in externals) {
            meta.cstr("")
            meta.bytes(ByteArray(16))
            meta.i32(0)
            meta.cstr(e)
        }
        if (version >= 20) meta.i32(0)
        meta.cstr("")
        val metaBytes = meta.toByteArray()
        var dataOffset = headerSize + metaBytes.size
        dataOffset = (dataOffset + 15) / 16 * 16
        val fileSize = dataOffset + data.size
        val out = Bytes(bigEndian = true)
        if (version >= 22) {
            out.i32(0); out.i32(0); out.i32(version); out.i32(0)
            out.u8(0); out.u8(0); out.u8(0); out.u8(0)
            out.i32(metaBytes.size); out.i64(fileSize.toLong()); out.i64(dataOffset.toLong()); out.i64(0)
        } else {
            out.i32(metaBytes.size); out.i32(fileSize); out.i32(version); out.i32(dataOffset)
            out.u8(0); out.u8(0); out.u8(0); out.u8(0)
        }
        out.bytes(metaBytes)
        out.align(16)
        out.bytes(data.toByteArray())
        return out.toByteArray()
    }

    private fun writeBlob(meta: Bytes, tree: TypeTreeNode) {
        val flat = tree.flatten()
        val strings = Bytes()
        val local = HashMap<String, Int>()
        fun ref(s: String): Int {
            CommonStrings.offsetOf(s)?.let { return it or 0x80000000.toInt() }
            return local.getOrPut(s) { strings.size.also { strings.cstr(s) } }
        }
        val refs = flat.map { (_, n) -> ref(n.type) to ref(n.name) }
        val stringBytes = strings.toByteArray()
        meta.i32(flat.size)
        meta.i32(stringBytes.size)
        for ((i, pair) in flat.withIndex()) {
            val (level, n) = pair
            meta.i16(1)
            meta.u8(level)
            meta.u8(n.typeFlags)
            meta.i32(refs[i].first)
            meta.i32(refs[i].second)
            meta.i32(n.byteSize)
            meta.i32(i)
            meta.i32(n.metaFlag)
            if (version >= 19) meta.i64(0)
        }
        meta.bytes(stringBytes)
    }
}

/** A minimal greedy LZ4 block compressor (test side only), so decoding is tested against real matches. */
object TestLz4 {
    fun compress(src: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val table = HashMap<Int, Int>()
        var anchor = 0
        var i = 0
        fun len(n: Int) {
            var left = n
            while (left >= 255) { out.write(255); left -= 255 }
            out.write(left)
        }
        fun key(p: Int) = (src[p].toInt() and 0xFF) or ((src[p + 1].toInt() and 0xFF) shl 8) or
            ((src[p + 2].toInt() and 0xFF) shl 16) or ((src[p + 3].toInt() and 0xFF) shl 24)
        val limit = src.size - 12
        while (i < limit) {
            val k = key(i)
            val cand = table[k]
            table[k] = i
            if (cand != null && i - cand <= 65535) {
                var m = 4
                while (i + m < src.size - 5 && src[cand + m] == src[i + m]) m++
                val lit = i - anchor
                val token = (minOf(lit, 15) shl 4) or minOf(m - 4, 15)
                out.write(token)
                if (lit >= 15) len(lit - 15)
                out.write(src, anchor, lit)
                val off = i - cand
                out.write(off and 0xFF); out.write(off ushr 8)
                if (m - 4 >= 15) len(m - 4 - 15)
                i += m
                anchor = i
            } else i++
        }
        val lit = src.size - anchor
        out.write(minOf(lit, 15) shl 4)
        if (lit >= 15) len(lit - 15)
        out.write(src, anchor, lit)
        return out.toByteArray()
    }
}

class BundleFileSpec(val path: String, val data: ByteArray, val flags: Int = 4)

/** Writes a UnityFS bundle. [blockCompression]: 0 none, 1 LZMA, 2 LZ4 (in [blockSize] chunks). */
object BundleWriter {
    fun write(
        files: List<BundleFileSpec>,
        format: Int = 7,
        engine: String = "2021.3.5f1",
        infoCompression: Int = 0,
        blockCompression: Int = 0,
        blockSize: Int = 1 shl 17,
        infoAtEnd: Boolean = false,
        padAfterInfo: Boolean = false
    ): ByteArray {
        val stream = Bytes()
        val nodes = ArrayList<Triple<Long, Long, BundleFileSpec>>()
        for (f in files) {
            nodes += Triple(stream.size.toLong(), f.data.size.toLong(), f)
            stream.bytes(f.data)
        }
        val raw = stream.toByteArray()
        val blocks = ArrayList<Triple<Int, ByteArray, Int>>() // uncompressed size, compressed bytes, flags
        if (blockCompression == 1) {
            blocks += Triple(raw.size, lzma(raw), 1)
        } else {
            var p = 0
            while (p < raw.size || (raw.isEmpty() && blocks.isEmpty())) {
                val n = minOf(blockSize, raw.size - p)
                val chunk = raw.copyOfRange(p, p + n)
                blocks += if (blockCompression == 2) Triple(n, TestLz4.compress(chunk), 2) else Triple(n, chunk, 0)
                p += n
                if (raw.isEmpty()) break
            }
        }
        val info = Bytes(bigEndian = true)
        info.bytes(ByteArray(16))
        info.i32(blocks.size)
        for ((u, c, f) in blocks) { info.i32(u); info.i32(c.size); info.i16(f) }
        info.i32(nodes.size)
        for ((off, size, f) in nodes) { info.i64(off); info.i64(size); info.i32(f.flags); info.cstr(f.path) }
        val infoRaw = info.toByteArray()
        val infoBytes = when (infoCompression) {
            2 -> TestLz4.compress(infoRaw)
            1 -> lzma(infoRaw)
            else -> infoRaw
        }
        var flags = infoCompression or 0x40
        if (infoAtEnd) flags = flags or 0x80
        if (padAfterInfo) flags = flags or 0x200
        val out = Bytes(bigEndian = true)
        out.cstr("UnityFS"); out.i32(format); out.cstr("5.x.x"); out.cstr(engine)
        val sizeAt = out.size
        out.i64(0)
        out.i32(infoBytes.size); out.i32(infoRaw.size); out.i32(flags)
        if (format >= 7) out.align(16)
        if (!infoAtEnd) out.bytes(infoBytes)
        if (padAfterInfo) out.align(16)
        for ((_, c, _) in blocks) out.bytes(c)
        if (infoAtEnd) out.bytes(infoBytes)
        val bytes = out.toByteArray()
        val total = bytes.size.toLong()
        for (i in 0 until 8) bytes[sizeAt + i] = (total ushr (56 - 8 * i)).toByte()
        return bytes
    }

    fun lzma(raw: ByteArray): ByteArray {
        val options = org.tukaani.xz.LZMA2Options()
        options.dictSize = 1 shl 16
        val body = ByteArrayOutputStream()
        val lz = org.tukaani.xz.LZMAOutputStream(body, options, false)
        lz.write(raw)
        lz.finish()
        val props = lz.props
        val head = Bytes()
        head.u8(props)
        head.i32(options.dictSize)
        return head.toByteArray() + body.toByteArray()
    }
}
