package com.trickhook.il2cpp.unity

import java.io.IOException

class SerializedType(
    val classId: Int,
    val isStrippedType: Boolean,
    var scriptTypeIndex: Int,
    val scriptId: ByteArray?,
    val oldTypeHash: ByteArray?,
    val tree: TypeTreeNode?,
    val className: String? = null,
    val namespace: String? = null,
    val assemblyName: String? = null
)

class ObjectInfo(
    val pathId: Long,
    /** Absolute offset of the object in the file. */
    val byteStart: Long,
    val byteSize: Long,
    val typeId: Int,
    val classId: Int,
    val type: SerializedType?,
    val scriptTypeIndex: Int
)

class FileIdentifier(val path: String, val guid: ByteArray?, val type: Int) {
    /** `archive:/CAB-x/CAB-x` and `library/unity default resources` alike reduce to the last path segment. */
    val fileName: String get() = path.substringAfterLast('/').substringAfterLast('\\')
}

/**
 * A Unity SerializedFile (`.assets`, `level0`, `globalgamemanagers`, the CAB
 * files inside bundles), versions 9 to 22. Only the metadata is read here; the
 * object data stays in [data] and is read one object at a time.
 */
class SerializedFile(
    val data: RandomData,
    val name: String,
    fallbackVersion: String? = null
) {
    val version: Int
    val metadataSize: Long
    val fileSize: Long
    val dataOffset: Long
    val bigEndian: Boolean
    val unityVersionString: String
    val unityVersion: UnityVersion
    val targetPlatform: Int
    val enableTypeTree: Boolean
    val types: List<SerializedType>
    val objects: List<ObjectInfo>
    val scriptTypes: List<Pair<Int, Long>>
    val externals: List<FileIdentifier>
    val refTypes: List<SerializedType>
    val bigIdEnabled: Boolean

    private val byPathId: Map<Long, ObjectInfo>

    init {
        val h = UnityReader(data, bigEndian = true, alignBase = 0L)
        var metaSize = h.u32()
        var fSize = h.u32()
        version = h.i32()
        var dOffset = h.u32()
        if (version < MIN_VERSION) throw UnsupportedFormatException("$name: SerializedFile versao $version nao suportada (minimo $MIN_VERSION)")
        if (version > MAX_VERSION) throw UnsupportedFormatException("$name: SerializedFile versao $version nao suportada (maximo $MAX_VERSION)")
        val endian = h.u8()
        h.skip(3)
        if (version >= 22) {
            metaSize = h.u32()
            fSize = h.i64()
            dOffset = h.i64()
            h.i64()
        }
        metadataSize = metaSize
        fileSize = fSize
        dataOffset = dOffset
        bigEndian = endian != 0
        if (fileSize > data.size) throw IOException("$name: SerializedFile declara $fileSize bytes, mas tem ${data.size}")
        if (dataOffset > fileSize) throw IOException("$name: dataOffset $dataOffset alem do fim")

        val r = UnityReader(data, start = 0L, end = minOf(data.size, maxOf(dataOffset, h.position + metadataSize)), bigEndian = bigEndian, alignBase = 0L)
        r.seek(h.position)
        unityVersionString = r.cstring(256)
        var parsed = UnityVersion.parse(unityVersionString)
        if (!parsed.isKnown && fallbackVersion != null) parsed = UnityVersion.parse(fallbackVersion)
        unityVersion = parsed
        targetPlatform = r.i32()
        enableTypeTree = if (version >= 13) r.bool() else true

        val typeCount = r.i32()
        checkCount(typeCount, "tipos")
        types = (0 until typeCount).map { readType(r, isRefType = false) }

        bigIdEnabled = if (version in 7..13) r.i32() != 0 else false

        val objectCount = r.i32()
        checkCount(objectCount, "objetos")
        val objs = ArrayList<ObjectInfo>(objectCount)
        repeat(objectCount) {
            val pathId = when {
                bigIdEnabled -> r.i64()
                version < 14 -> r.i32().toLong()
                else -> {
                    r.align(4)
                    r.i64()
                }
            }
            val start = (if (version >= 22) r.i64() else r.u32()) + dataOffset
            val size = r.u32()
            val typeId = r.i32()
            val classId: Int
            val type: SerializedType?
            if (version < 16) {
                classId = r.u16()
                type = types.firstOrNull { it.classId == typeId }
            } else {
                type = types.getOrNull(typeId)
                classId = type?.classId ?: -1
            }
            if (version < 11) r.u16()
            var scriptIndex = type?.scriptTypeIndex ?: -1
            if (version in 11..16) {
                scriptIndex = r.i16()
                if (type != null) type.scriptTypeIndex = scriptIndex
            }
            if (version == 15 || version == 16) r.u8()
            objs += ObjectInfo(pathId, start, size, typeId, classId, type, scriptIndex)
        }
        objects = objs

        scriptTypes = if (version >= 11) {
            val count = r.i32()
            checkCount(count, "scripts")
            (0 until count).map {
                val index = r.i32()
                val id = if (version < 14) r.i32().toLong() else {
                    r.align(4)
                    r.i64()
                }
                index to id
            }
        } else emptyList()

        val externalCount = r.i32()
        checkCount(externalCount, "externos")
        externals = (0 until externalCount).map {
            if (version >= 6) r.cstring(4096)
            var guid: ByteArray? = null
            var type = 0
            if (version >= 5) {
                guid = r.bytes(16)
                type = r.i32()
            }
            FileIdentifier(r.cstring(4096), guid, type)
        }

        refTypes = if (version >= 20) {
            // Best effort: the ref types are only needed for SerializeReference data.
            runCatching {
                val count = r.i32()
                checkCount(count, "ref types")
                (0 until count).map { readType(r, isRefType = true) }
            }.getOrDefault(emptyList())
        } else emptyList()

        byPathId = objects.associateBy { it.pathId }
    }

    fun objectById(pathId: Long): ObjectInfo? = byPathId[pathId]

    /** A reader over one object's bytes, endianness and alignment set. */
    fun reader(obj: ObjectInfo): UnityReader {
        if (obj.byteStart < 0 || obj.byteStart + obj.byteSize > data.size) {
            throw IOException("$name: objeto ${obj.pathId} fora do arquivo")
        }
        return UnityReader(data, obj.byteStart, obj.byteStart + obj.byteSize, bigEndian, alignBase = obj.byteStart)
    }

    /** The external file a PPtr's fileID points at, or null for this file. */
    fun externalFor(fileId: Int): FileIdentifier? = if (fileId <= 0) null else externals.getOrNull(fileId - 1)

    private fun checkCount(count: Int, what: String) {
        if (count < 0 || count > 50_000_000) throw IOException("$name: contagem de $what invalida ($count)")
    }

    private fun readType(r: UnityReader, isRefType: Boolean): SerializedType {
        val classId = r.i32()
        val stripped = if (version >= 16) r.bool() else false
        val scriptIndex = if (version >= 17) r.i16() else -1
        var scriptId: ByteArray? = null
        var oldHash: ByteArray? = null
        if (version >= 13) {
            if ((isRefType && scriptIndex >= 0) || (version < 16 && classId < 0) || (version >= 16 && classId == 114)) {
                scriptId = r.bytes(16)
            }
            oldHash = r.bytes(16)
        }
        var tree: TypeTreeNode? = null
        var className: String? = null
        var namespace: String? = null
        var assembly: String? = null
        if (enableTypeTree) {
            tree = if (version >= 12 || version == 10) readBlobTree(r) else readLegacyTree(r, 0)
            if (version >= 21) {
                if (isRefType) {
                    className = r.cstring(4096)
                    namespace = r.cstring(4096)
                    assembly = r.cstring(4096)
                } else {
                    val n = r.i32()
                    checkCount(n, "dependencias")
                    r.skip(4L * n)
                }
            }
        }
        return SerializedType(classId, stripped, scriptIndex, scriptId, oldHash, tree, className, namespace, assembly)
    }

    private fun readBlobTree(r: UnityReader): TypeTreeNode? {
        val nodeCount = r.i32()
        val stringSize = r.i32()
        if (nodeCount < 0 || nodeCount > 1_000_000 || stringSize < 0 || stringSize > (64 shl 20)) {
            throw IOException("$name: type tree invalida ($nodeCount nos, $stringSize bytes de strings)")
        }
        val nodeSize = if (version >= 19) 32 else 24
        val raw = r.bytes(nodeCount * nodeSize)
        val strings = r.bytes(stringSize)
        val nr = UnityReader(ArrayData(raw), bigEndian = bigEndian)
        val flat = ArrayList<Pair<Int, TypeTreeNode>>(nodeCount)
        repeat(nodeCount) {
            val ver = nr.u16()
            val level = nr.u8()
            val typeFlags = nr.u8()
            val typeOff = nr.i32()
            val nameOff = nr.i32()
            val byteSize = nr.i32()
            val index = nr.i32()
            val meta = nr.i32()
            if (nodeSize == 32) nr.i64()
            val node = TypeTreeNode(
                type = blobString(strings, typeOff),
                name = blobString(strings, nameOff),
                byteSize = byteSize,
                typeFlags = typeFlags,
                metaFlag = meta,
                version = ver,
                index = index
            )
            flat += level to node
        }
        return TypeTreeNode.fromFlat(flat)
    }

    private fun blobString(buffer: ByteArray, value: Int): String {
        if (value and 0x80000000.toInt() == 0) {
            if (value < 0 || value >= buffer.size) return "?$value"
            var end = value
            while (end < buffer.size && buffer[end].toInt() != 0) end++
            return String(buffer, value, end - value, Charsets.UTF_8)
        }
        val offset = value and 0x7FFFFFFF
        return CommonStrings.get(offset) ?: offset.toString()
    }

    private fun readLegacyTree(r: UnityReader, depth: Int): TypeTreeNode {
        if (depth > 64) throw IOException("$name: type tree legada profunda demais")
        val type = r.cstring(4096)
        val nodeName = r.cstring(4096)
        val byteSize = r.i32()
        if (version == 2) r.i32()
        val index = if (version != 3) r.i32() else -1
        val isArray = r.i32()
        val ver = r.i32()
        val meta = if (version != 3) r.i32() else 0
        val node = TypeTreeNode(type, nodeName, byteSize, isArray, meta, ver, index)
        val childCount = r.i32()
        if (childCount < 0 || childCount > 100_000) throw IOException("$name: filhos invalidos $childCount")
        repeat(childCount) { node.children += readLegacyTree(r, depth + 1) }
        return node
    }

    companion object {
        const val MIN_VERSION = 9
        const val MAX_VERSION = 22

        /**
         * Cheap check on the first 48 bytes: does this look like a SerializedFile
         * of [length] bytes? Returns the version, or -1.
         */
        fun sniff(head: ByteArray, length: Long): Int {
            if (head.size < 20) return -1
            fun be32(o: Int): Long = ((head[o].toLong() and 0xFF) shl 24) or ((head[o + 1].toLong() and 0xFF) shl 16) or
                ((head[o + 2].toLong() and 0xFF) shl 8) or (head[o + 3].toLong() and 0xFF)
            fun be64(o: Int): Long = (be32(o) shl 32) or be32(o + 4)
            val meta = be32(0)
            val size = be32(4)
            val version = be32(8)
            val dataOffset = be32(12)
            val endian = head[16].toInt()
            if (version < 5 || version > 40) return -1
            if (endian != 0 && endian != 1 && version >= 9) return -1
            if (version >= 22) {
                if (head.size < 48) return -1
                val meta22 = be32(20)
                val size22 = be64(24)
                val data22 = be64(32)
                if (size22 != length || data22 > size22 || meta22 > size22 || meta22 == 0L) return -1
                return version.toInt()
            }
            if (size != length || dataOffset > size || meta > size || meta == 0L) return -1
            return version.toInt()
        }
    }
}
