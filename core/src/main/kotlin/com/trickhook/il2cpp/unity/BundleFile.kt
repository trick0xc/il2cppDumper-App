package com.trickhook.il2cpp.unity

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** A format we recognise but deliberately do not parse, so nothing is misread. */
class UnsupportedFormatException(message: String) : IOException(message)

class BundleNode(val offset: Long, val size: Long, val flags: Int, val path: String) {
    val isSerializedFile: Boolean get() = flags and 4 != 0
    override fun toString(): String = "$path ($size bytes, flags 0x${flags.toString(16)})"
}

class BlockInfo(val uncompressedSize: Long, val compressedSize: Long, val flags: Int, val explicitOffset: Long?) {
    val compression: Int get() = flags and 0x3F
}

/**
 * UnityFS asset bundle (formats 6, 7, 8 and the newer 9 with explicit block
 * offsets). The header and the block table are read eagerly; the data blocks
 * are only decompressed when an object inside them is read, see [BlockStream].
 *
 * Everything in the bundle container is big endian.
 */
class UnityFsBundle private constructor(
    val name: String,
    val signature: String,
    val format: Int,
    val versionPlayer: String,
    val versionEngine: String,
    val flags: Int,
    val blocks: List<BlockInfo>,
    val nodes: List<BundleNode>,
    private val stream: BlockStream
) : AutoCloseable {

    val unityVersion: UnityVersion get() = UnityVersion.parse(versionEngine)

    /** The whole decompressed stream, decompressed lazily. */
    val data: RandomData get() = stream

    fun nodeData(node: BundleNode): RandomData = SliceData(stream, node.offset, node.size, node.path)

    val compressionSummary: String
        get() = blocks.map { Compression.name(it.compression) }.distinct().joinToString("/")

    override fun close() = stream.close()

    companion object {
        const val FLAG_COMPRESSION_MASK = 0x3F
        const val FLAG_BLOCKS_AND_DIRECTORY_COMBINED = 0x40
        const val FLAG_BLOCKS_INFO_AT_END = 0x80
        const val FLAG_OLD_WEB_PLUGIN = 0x100
        const val FLAG_BLOCK_INFO_NEEDS_PADDING = 0x200
        const val FLAG_OLD_ENCRYPTION = 0x200
        const val FLAG_NEW_ENCRYPTION = 0x1400

        private val signatures = listOf("UnityFS", "UnityWeb", "UnityRaw", "UnityArchive")

        /** The bundle signature at the start of [head], or null. */
        fun sniff(head: ByteArray): String? {
            for (sig in signatures) {
                val bytes = sig.toByteArray(Charsets.US_ASCII)
                if (head.size > bytes.size && head[bytes.size].toInt() == 0 &&
                    bytes.indices.all { head[it] == bytes[it] }
                ) return sig
            }
            return null
        }

        /**
         * Unity changed the meaning of flag 0x200 in 2020.3.34, 2021.3.2 and
         * 2022.1.1: before, it marked UnityCN encryption; after, it says the
         * data after the block info is padded to 16.
         */
        fun usesNewFlags(version: UnityVersion): Boolean {
            if (!version.isKnown) return true
            return when {
                version.major < 2020 -> false
                version.major == 2020 -> version.atLeast(2020, 3, 34)
                version.major == 2021 -> version.atLeast(2021, 3, 2)
                version.major == 2022 -> version.atLeast(2022, 1, 1)
                else -> true
            }
        }

        fun open(data: RandomData, name: String, cacheDir: File, onLog: (String) -> Unit = {}): UnityFsBundle {
            val r = UnityReader(data, bigEndian = true, alignBase = 0L)
            val signature = r.cstring(32)
            if (signature == "UnityWeb" || signature == "UnityRaw") {
                throw UnsupportedFormatException("$name: formato legado $signature nao suportado")
            }
            if (signature == "UnityArchive") throw UnsupportedFormatException("$name: UnityArchive nao suportado")
            if (signature != "UnityFS") throw IOException("$name: assinatura desconhecida '$signature'")
            val format = r.i32()
            val player = r.cstring(64)
            val engine = r.cstring(64)
            if (format < 6) throw UnsupportedFormatException("$name: UnityFS formato $format nao suportado")
            r.i64() // total size
            val infoCompressed = r.u32()
            val infoUncompressed = r.u32()
            val flags = r.i32()
            val version = UnityVersion.parse(engine)
            val newFlags = usesNewFlags(version)
            if (newFlags && flags and FLAG_NEW_ENCRYPTION != 0 || !newFlags && flags and FLAG_OLD_ENCRYPTION != 0) {
                throw UnsupportedFormatException("$name: bundle criptografado (UnityCN) nao suportado")
            }
            if (format >= 7 || (version.major == 2019 && version.atLeast(2019, 4, 15))) r.align(16)

            val afterHeader = r.position
            val infoBytes: ByteArray
            if (flags and FLAG_BLOCKS_INFO_AT_END != 0) {
                infoBytes = data.bytes(data.size - infoCompressed, infoCompressed.toInt())
            } else {
                infoBytes = r.bytes(infoCompressed.toInt())
            }
            val info = Compression.toArray(flags and FLAG_COMPRESSION_MASK, infoBytes, infoUncompressed.toInt())
            val ir = UnityReader(ArrayData(info, name = "$name blocksInfo"), bigEndian = true)
            ir.skip(16) // uncompressed data hash
            val blockCount = ir.i32()
            if (blockCount < 0 || blockCount > 10_000_000) throw IOException("$name: numero de blocos invalido $blockCount")
            val blocks = ArrayList<BlockInfo>(blockCount)
            repeat(blockCount) {
                val u = ir.u32()
                val c = ir.u32()
                val f = ir.u16()
                val off = if (format >= 9) ir.i64() else null
                blocks += BlockInfo(u, c, f, off)
            }
            val nodeCount = ir.i32()
            if (nodeCount < 0 || nodeCount > 1_000_000) throw IOException("$name: numero de arquivos invalido $nodeCount")
            val nodes = ArrayList<BundleNode>(nodeCount)
            repeat(nodeCount) {
                val off = ir.i64()
                val size = ir.i64()
                val nf = ir.i32()
                val path = ir.cstring(4096)
                nodes += BundleNode(off, size, nf, path)
            }
            var dataStart = if (flags and FLAG_BLOCKS_INFO_AT_END != 0) afterHeader else r.position
            if (newFlags && flags and FLAG_BLOCK_INFO_NEEDS_PADDING != 0) {
                val mod = (dataStart % 16).toInt()
                if (mod != 0) dataStart += 16 - mod
            }
            val stream = BlockStream(data, dataStart, blocks, "$name (dados)", cacheDir)
            for (node in nodes) {
                if (node.offset < 0 || node.size < 0 || node.offset + node.size > stream.size) {
                    stream.close()
                    throw IOException("$name: arquivo interno ${node.path} fora do bundle")
                }
            }
            onLog("$name: UnityFS v$format, Unity $engine, ${blocks.size} blocos (${blocks.map { Compression.name(it.compression) }.distinct().joinToString("/")}), ${nodes.size} arquivos")
            return UnityFsBundle(name, signature, format, player, engine, flags, blocks, nodes, stream)
        }
    }
}

/**
 * The uncompressed data of a bundle, presented as one [RandomData]. Blocks
 * are decompressed on demand: small ones into a bounded in-memory LRU, big
 * ones (LZMA bundles usually have a single huge block) streamed once to a
 * temp file in the cache directory.
 */
class BlockStream(
    private val source: RandomData,
    dataStart: Long,
    private val blocks: List<BlockInfo>,
    override val name: String,
    private val cacheDir: File
) : RandomData {

    private val uStarts = LongArray(blocks.size + 1)
    private val cStarts = LongArray(blocks.size)
    private val lru = object : LinkedHashMap<Int, ByteArray>(16, 0.75f, true) {}
    private var lruBytes = 0L
    private val spilled = HashMap<Int, FileData>()

    init {
        var c = dataStart
        for (i in blocks.indices) {
            val b = blocks[i]
            uStarts[i + 1] = uStarts[i] + b.uncompressedSize
            cStarts[i] = if (b.explicitOffset != null) dataStart + b.explicitOffset else c
            c = cStarts[i] + b.compressedSize
            if (cStarts[i] + b.compressedSize > source.size) {
                throw IOException("$name: bloco $i passa do fim do arquivo (${cStarts[i]}+${b.compressedSize} > ${source.size})")
            }
        }
    }

    override val size: Long get() = uStarts[blocks.size]

    @Synchronized
    override fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
        if (pos >= size || len == 0) return if (len == 0) 0 else -1
        var index = java.util.Arrays.binarySearch(uStarts, pos)
        if (index < 0) index = -index - 2
        while (index < blocks.size - 1 && uStarts[index + 1] <= pos) index++
        val block = blocks[index]
        val local = pos - uStarts[index]
        val n = minOf(len.toLong(), block.uncompressedSize - local).toInt()
        when {
            block.compression == Compression.NONE ->
                source.readFully(cStarts[index] + local, dst, off, n)
            block.uncompressedSize <= MEMORY_BLOCK -> {
                val bytes = memoryBlock(index)
                System.arraycopy(bytes, local.toInt(), dst, off, n)
            }
            else -> spilledBlock(index).readFully(local, dst, off, n)
        }
        return n
    }

    private fun memoryBlock(index: Int): ByteArray {
        lru[index]?.let { return it }
        val block = blocks[index]
        val compressed = source.bytes(cStarts[index], block.compressedSize.toInt())
        val bytes = try {
            Compression.toArray(block.compression, compressed, block.uncompressedSize.toInt())
        } catch (e: OutOfMemoryError) {
            throw IOException("sem memoria para o bloco $index de $name")
        }
        lru[index] = bytes
        lruBytes += bytes.size
        val it = lru.entries.iterator()
        while (lruBytes > MEMORY_BUDGET && lru.size > 1) {
            val eldest = it.next()
            if (eldest.key == index) continue
            lruBytes -= eldest.value.size
            it.remove()
        }
        return bytes
    }

    private fun spilledBlock(index: Int): FileData {
        spilled[index]?.let { return it }
        val block = blocks[index]
        cacheDir.mkdirs()
        val file = File.createTempFile("bloco", ".bin", cacheDir)
        try {
            BufferedOutputStream(FileOutputStream(file), 1 shl 16).use { out ->
                Compression.toStream(
                    block.compression,
                    source.inputStream(cStarts[index], block.compressedSize),
                    block.compressedSize,
                    out,
                    block.uncompressedSize
                )
            }
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
        val data = FileData(file, "$name bloco $index", deleteOnClose = true)
        spilled[index] = data
        return data
    }

    @Synchronized
    override fun close() {
        lru.clear()
        lruBytes = 0
        spilled.values.forEach { it.close() }
        spilled.clear()
    }

    companion object {
        /** Blocks up to this size are decompressed into memory (Unity's LZ4 chunks are 128 KB). */
        const val MEMORY_BLOCK = 8L shl 20
        const val MEMORY_BUDGET = 32L shl 20
    }
}
