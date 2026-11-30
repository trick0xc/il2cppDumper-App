package com.dhg0x.il2cpp.unity

import java.io.IOException
import java.io.Writer
import java.util.Locale

/**
 * Mesh do Unity (lida pelo type tree) para Wavefront OBJ: posicoes, normais,
 * UV0 e um grupo por submesh. Os vertices ficam em streams intercalados; cada
 * canal diz em que stream esta, o offset dentro do vertice, o formato e quantos
 * componentes tem. Como o AssetStudio, inverte o X (Unity e mao esquerda) e a
 * ordem dos triangulos.
 */
internal object MeshObj {

    private const val CHANNEL_POSITION = 0
    private const val CHANNEL_NORMAL = 1
    private const val CHANNEL_UV0 = 4

    private class Channel(val stream: Int, val offset: Int, val format: Int, val dimension: Int)

    /** Formatos de vertice normalizados (o enum novo, 2019+). */
    private const val F_FLOAT32 = 0
    private const val F_FLOAT16 = 1
    private const val F_UNORM8 = 2
    private const val F_SNORM8 = 3
    private const val F_UNORM16 = 4
    private const val F_SNORM16 = 5
    private val SIZES = intArrayOf(4, 2, 1, 1, 2, 2, 1, 1, 2, 2, 4, 4)

    /**
     * Escreve o OBJ. [vertexBytes] sao os bytes do VertexData (inline ou do
     * .resS, conforme o chamador resolveu); [modern] = Unity 2019+ (enum de formato novo).
     */
    fun write(mesh: Map<String, Any?>, vertexBytes: ByteArray, modern: Boolean, out: Writer): Int {
        val compression = (mesh["m_MeshCompression"] as? Number)?.toInt() ?: 0
        if (compression != 0) throw UnsupportedFormatException("mesh comprimida (m_MeshCompression=$compression) nao suportada")
        @Suppress("UNCHECKED_CAST")
        val vertexData = mesh["m_VertexData"] as? Map<String, Any?> ?: throw IOException("Mesh sem m_VertexData")
        val vertexCount = (vertexData["m_VertexCount"] as? Number)?.toInt() ?: throw IOException("Mesh sem m_VertexCount")
        val channels = (vertexData["m_Channels"] as? List<*>)?.map { c ->
            val map = c as Map<*, *>
            Channel(
                (map["stream"] as Number).toInt(), (map["offset"] as Number).toInt(),
                normalizeFormat((map["format"] as Number).toInt(), modern), (map["dimension"] as Number).toInt() and 0xF
            )
        } ?: throw IOException("Mesh sem m_Channels")

        // Cada stream: vertices intercalados, um stream depois do outro, alinhados a 16.
        val streams = (channels.maxOfOrNull { if (it.dimension > 0) it.stream else -1 } ?: -1) + 1
        val strides = IntArray(streams)
        for (c in channels) if (c.dimension > 0) strides[c.stream] += c.dimension * SIZES[c.format]
        val streamStart = IntArray(streams)
        var offset = 0
        for (s in 0 until streams) {
            streamStart[s] = offset
            offset += vertexCount * strides[s]
            offset = (offset + 15) and 15.inv()
        }

        fun component(c: Channel, vertex: Int, k: Int): Float {
            val at = streamStart[c.stream] + vertex * strides[c.stream] + c.offset + k * SIZES[c.format]
            if (at + SIZES[c.format] > vertexBytes.size) return 0f
            return when (c.format) {
                F_FLOAT32 -> java.lang.Float.intBitsToFloat(le32(vertexBytes, at))
                F_FLOAT16 -> halfToFloat(le16(vertexBytes, at))
                F_UNORM8 -> (vertexBytes[at].toInt() and 0xFF) / 255f
                F_SNORM8 -> maxOf(vertexBytes[at] / 127f, -1f)
                F_UNORM16 -> le16(vertexBytes, at) / 65535f
                F_SNORM16 -> maxOf(le16(vertexBytes, at).toShort() / 32767f, -1f)
                else -> le32(vertexBytes, at).toFloat()
            }
        }

        val position = channels.getOrNull(CHANNEL_POSITION)?.takeIf { it.dimension >= 3 }
            ?: throw IOException("Mesh sem posicoes")
        val normal = channels.getOrNull(CHANNEL_NORMAL)?.takeIf { it.dimension >= 3 }
        val uv = channels.getOrNull(CHANNEL_UV0)?.takeIf { it.dimension >= 2 }

        val name = mesh["m_Name"] as? String ?: "mesh"
        out.write("# Mesh $name - $vertexCount vertices (il2cppdumper)\n")
        out.write("o ${name.replace(' ', '_')}\n")
        val sb = StringBuilder(64)
        for (v in 0 until vertexCount) {
            sb.setLength(0)
            sb.append("v ").append(f(-component(position, v, 0))).append(' ')
                .append(f(component(position, v, 1))).append(' ').append(f(component(position, v, 2))).append('\n')
            out.write(sb.toString())
        }
        if (uv != null) for (v in 0 until vertexCount) out.write("vt ${f(component(uv, v, 0))} ${f(component(uv, v, 1))}\n")
        if (normal != null) for (v in 0 until vertexCount) {
            out.write("vn ${f(-component(normal, v, 0))} ${f(component(normal, v, 1))} ${f(component(normal, v, 2))}\n")
        }

        val indexBytes = when (val raw = mesh["m_IndexBuffer"]) {
            is ByteArray -> raw
            is BlobRef -> raw.load()
            else -> ByteArray(0)
        }
        val wide = ((mesh["m_IndexFormat"] as? Number)?.toInt() ?: 0) == 1
        val indexSize = if (wide) 4 else 2
        val subMeshes = (mesh["m_SubMeshes"] as? List<*>).orEmpty()
        var triangles = 0
        for ((s, sub) in subMeshes.withIndex()) {
            val map = sub as? Map<*, *> ?: continue
            val topology = (map["topology"] as? Number)?.toInt() ?: 0
            if (topology != 0) continue // so triangulos
            val firstByte = (map["firstByte"] as? Number)?.toLong() ?: 0L
            val count = (map["indexCount"] as? Number)?.toInt() ?: 0
            val base = (map["baseVertex"] as? Number)?.toInt() ?: 0
            out.write("g ${name.replace(' ', '_')}_$s\n")
            var i = 0
            while (i + 2 < count) {
                val idx = IntArray(3) { k ->
                    val at = (firstByte + (i + k).toLong() * indexSize).toInt()
                    if (at + indexSize > indexBytes.size) return@IntArray -1
                    base + if (wide) le32(indexBytes, at) else le16(indexBytes, at)
                }
                i += 3
                if (idx.any { it < 0 || it >= vertexCount }) continue
                // Ordem invertida por causa do X espelhado.
                out.write("f ${ref(idx[2], uv != null, normal != null)} ${ref(idx[1], uv != null, normal != null)} ${ref(idx[0], uv != null, normal != null)}\n")
                triangles++
            }
        }
        return triangles
    }

    private fun ref(index: Int, uv: Boolean, normal: Boolean): String {
        val n = index + 1
        return when {
            uv && normal -> "$n/$n/$n"
            uv -> "$n/$n"
            normal -> "$n//$n"
            else -> "$n"
        }
    }

    /** Formatos do Unity 2017/2018 (Float, Float16, Color, Byte, UInt32) para o enum novo. */
    private fun normalizeFormat(format: Int, modern: Boolean): Int = if (modern) format.coerceIn(0, 11) else when (format) {
        0 -> F_FLOAT32
        1 -> F_FLOAT16
        2 -> F_UNORM8
        3 -> 6 // UInt8
        4 -> 10 // UInt32
        else -> F_FLOAT32
    }

    private fun f(v: Float): String = String.format(Locale.ROOT, "%.6f", v).trimEnd('0').trimEnd('.').ifEmpty { "0" }

    private fun le16(b: ByteArray, at: Int): Int = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or
            ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)

    private fun halfToFloat(h: Int): Float {
        val sign = (h ushr 15) and 1
        val exp = (h ushr 10) and 0x1F
        val mant = h and 0x3FF
        val value = when (exp) {
            0 -> mant / 1024f * Math.pow(2.0, -14.0).toFloat()
            31 -> if (mant == 0) Float.POSITIVE_INFINITY else Float.NaN
            else -> (1 + mant / 1024f) * Math.pow(2.0, (exp - 15).toDouble()).toFloat()
        }
        return if (sign == 1) -value else value
    }
}
