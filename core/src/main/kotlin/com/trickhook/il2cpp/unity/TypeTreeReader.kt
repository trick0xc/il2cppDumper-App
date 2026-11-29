package com.trickhook.il2cpp.unity

import java.io.IOException

/**
 * Bytes left in the file instead of being copied to the heap: big image data,
 * audio, text assets. [load] copies them when (and if) they are needed.
 */
class BlobRef(val data: RandomData, val offset: Long, val length: Long) {
    fun load(): ByteArray {
        if (length > Int.MAX_VALUE - 16) throw IOException("blob de $length bytes grande demais")
        return data.bytes(offset, length.toInt())
    }

    fun copyTo(out: java.io.OutputStream) = data.copyTo(offset, length, out)

    override fun toString(): String = "<$length bytes>"
}

/** Marker left where a ManagedReferencesRegistry (SerializeReference data) was not decoded. */
object SkippedReferences {
    override fun toString(): String = "<ManagedReferencesRegistry ignorado>"
}

/**
 * Reads an object generically from its type tree into ordered maps, lists,
 * primitive arrays and boxed primitives. Strings and byte arrays bigger than
 * [inlineLimit] become [BlobRef]s so a 200 MB texture never lands on the heap.
 */
class TypeTreeReader(
    private val inlineLimit: Int = 1 shl 20,
    /** `string` fields kept as raw bytes (TextAsset.m_Script holds binary data in a "string"). */
    private val rawStrings: Set<String> = emptySet()
) {

    private var stopped = false
    private var visited = 0L

    fun read(root: TypeTreeNode, reader: UnityReader): LinkedHashMap<String, Any?> {
        stopped = false
        visited = 0
        val value = readClass(root, reader, 0)
        return value
    }

    /** Reads the children of [node] as class members. */
    fun readClass(node: TypeTreeNode, reader: UnityReader, depth: Int): LinkedHashMap<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        for (child in node.children) {
            if (stopped) break
            if (child.type == "ManagedReferencesRegistry") {
                out[child.name] = SkippedReferences
                stopped = true
                break
            }
            out[child.name] = readValue(child, reader, depth + 1)
        }
        return out
    }

    fun readValue(node: TypeTreeNode, reader: UnityReader, depth: Int): Any? {
        if (depth > MAX_DEPTH) throw IOException("type tree profunda demais em ${node.name}")
        if (++visited > MAX_VALUES) throw IOException("objeto com valores demais (> $MAX_VALUES)")
        var align = node.isAligned
        val value: Any? = when (node.type) {
            "SInt8" -> reader.i8().toByte()
            "UInt8", "char" -> reader.u8()
            "short", "SInt16" -> reader.i16().toShort()
            "unsigned short", "UInt16" -> reader.u16()
            "int", "SInt32" -> reader.i32()
            "unsigned int", "UInt32", "Type*" -> reader.u32()
            "long long", "SInt64" -> reader.i64()
            "unsigned long long", "UInt64", "FileSize" -> reader.i64()
            "float" -> reader.f32()
            "double" -> reader.f64()
            "bool" -> reader.bool()
            "string" -> {
                align = true
                if (node.name in rawStrings) readBytes(reader) else readString(reader)
            }
            "TypelessData" -> readBytes(reader)
            "pair" -> {
                if (node.children.size < 2) throw IOException("pair sem filhos")
                Pair(readValue(node.children[0], reader, depth + 1), readValue(node.children[1], reader, depth + 1))
            }
            "ManagedReferencesRegistry" -> {
                stopped = true
                SkippedReferences
            }
            else -> {
                val arrayNode = when {
                    node.type == "Array" || (node.isArrayFlag && node.children.size >= 2) -> node
                    node.children.isNotEmpty() && (node.children[0].type == "Array" || node.children[0].isArrayFlag) &&
                        node.children[0].children.size >= 2 -> node.children[0]
                    else -> null
                }
                if (arrayNode != null) {
                    if (arrayNode.isAligned) align = true
                    readArray(arrayNode.children[1], reader, depth)
                } else {
                    readClass(node, reader, depth)
                }
            }
        }
        if (align) reader.align(4)
        return value
    }

    private fun readString(reader: UnityReader): Any {
        val len = reader.i32()
        if (len < 0 || len > reader.remaining) throw IOException("tamanho de string invalido $len")
        if (len > inlineLimit) {
            val ref = BlobRef(reader.data, reader.position, len.toLong())
            reader.skip(len.toLong())
            return ref
        }
        return String(reader.bytes(len), Charsets.UTF_8)
    }

    private fun readBytes(reader: UnityReader): Any {
        val len = reader.i32()
        if (len < 0 || len > reader.remaining) throw IOException("tamanho de bytes invalido $len")
        if (len > inlineLimit) {
            val ref = BlobRef(reader.data, reader.position, len.toLong())
            reader.skip(len.toLong())
            return ref
        }
        return reader.bytes(len)
    }

    private fun readArray(element: TypeTreeNode, reader: UnityReader, depth: Int): Any {
        val size = reader.i32()
        if (size < 0) throw IOException("tamanho de array negativo $size")
        val primitiveSize = primitiveSize(element.type)
        if (primitiveSize > 0 && size.toLong() * primitiveSize > reader.remaining) {
            throw IOException("array de $size elementos passa do fim do objeto")
        }
        val minSize = minimumSize(element, 0)
        if (minSize > 0 && size.toLong() * minSize > reader.remaining) {
            throw IOException("array de $size elementos passa do fim do objeto")
        }
        if (!element.isAligned && element.children.isEmpty()) {
            when (element.type) {
                "UInt8", "SInt8", "char" -> {
                    if (size > inlineLimit) {
                        val ref = BlobRef(reader.data, reader.position, size.toLong())
                        reader.skip(size.toLong())
                        return ref
                    }
                    return reader.bytes(size)
                }
                "int", "SInt32", "unsigned int", "UInt32", "Type*" -> {
                    visited += size
                    return IntArray(size) { reader.i32() }
                }
                "float" -> {
                    visited += size
                    return FloatArray(size) { reader.f32() }
                }
                "long long", "SInt64", "unsigned long long", "UInt64", "FileSize" -> {
                    visited += size
                    return LongArray(size) { reader.i64() }
                }
                "short", "SInt16", "unsigned short", "UInt16" -> {
                    visited += size
                    val signed = element.type == "short" || element.type == "SInt16"
                    return IntArray(size) { if (signed) reader.i16() else reader.u16() }
                }
                "double" -> {
                    visited += size
                    return DoubleArray(size) { reader.f64() }
                }
                "bool" -> {
                    visited += size
                    return BooleanArray(size) { reader.bool() }
                }
            }
        }
        val list = ArrayList<Any?>(minOf(size, 4096))
        for (i in 0 until size) {
            if (stopped) break
            list += readValue(element, reader, depth + 1)
        }
        return list
    }

    /** Smallest number of bytes one value of [node] can take; 0 when unknown. */
    private fun minimumSize(node: TypeTreeNode, depth: Int): Long {
        if (depth > 8) return 0
        primitiveSize(node.type).let { if (it > 0) return it.toLong() }
        if (node.type == "string" || node.type == "TypelessData") return 4
        if (node.children.isNotEmpty() && (node.children[0].type == "Array" || node.children[0].isArrayFlag)) return 4
        if (node.type == "Array" || node.isArrayFlag) return 4
        var sum = 0L
        for (c in node.children) sum += minimumSize(c, depth + 1)
        return sum
    }

    companion object {
        const val MAX_DEPTH = 64
        const val MAX_VALUES = 20_000_000L

        fun primitiveSize(type: String): Int = when (type) {
            "SInt8", "UInt8", "char", "bool" -> 1
            "short", "SInt16", "unsigned short", "UInt16" -> 2
            "int", "SInt32", "unsigned int", "UInt32", "Type*", "float" -> 4
            "long long", "SInt64", "unsigned long long", "UInt64", "FileSize", "double" -> 8
            else -> 0
        }
    }
}
