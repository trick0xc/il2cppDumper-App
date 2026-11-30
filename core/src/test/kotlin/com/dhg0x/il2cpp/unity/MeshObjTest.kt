package com.dhg0x.il2cpp.unity

import java.io.StringWriter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MeshObjTest {

    /** Um triangulo: stream 0 com posicao (3 floats) e UV0 (2 half), indices de 16 bits. */
    @Test
    fun writesPositionsUvsAndFlippedFaces() {
        val stride = 12 + 4
        val vertices = ByteBuffer.allocate(3 * stride).order(ByteOrder.LITTLE_ENDIAN)
        val positions = listOf(floatArrayOf(1f, 0f, 0f), floatArrayOf(0f, 1f, 0f), floatArrayOf(0f, 0f, 1f))
        val halves = listOf(0x0000 to 0x0000, 0x3C00 to 0x0000, 0x0000 to 0x3C00) // 0/1 em half
        for (v in 0 until 3) {
            positions[v].forEach { vertices.putFloat(it) }
            vertices.putShort(halves[v].first.toShort()); vertices.putShort(halves[v].second.toShort())
        }
        val indices = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN).putShort(0).putShort(1).putShort(2).array()
        fun channel(stream: Int, offset: Int, format: Int, dimension: Int) =
            mapOf("stream" to stream, "offset" to offset, "format" to format, "dimension" to dimension)
        val mesh = mapOf(
            "m_Name" to "tri",
            "m_MeshCompression" to 0,
            "m_IndexFormat" to 0,
            "m_IndexBuffer" to indices,
            "m_SubMeshes" to listOf(mapOf("firstByte" to 0, "indexCount" to 3, "topology" to 0, "baseVertex" to 0)),
            "m_VertexData" to mapOf(
                "m_VertexCount" to 3,
                "m_Channels" to listOf(
                    channel(0, 0, 0, 3), // posicao float32 x3
                    channel(0, 0, 0, 0), // normal ausente
                    channel(0, 0, 0, 0), channel(0, 0, 0, 0),
                    channel(0, 12, 1, 2) // UV0 float16 x2
                )
            )
        )
        val out = StringWriter()
        val triangles = MeshObj.write(mesh, vertices.array(), modern = true, out)
        val text = out.toString()
        assertEquals(1, triangles)
        assertTrue("v -1 0 0\n" in text, text)
        assertTrue("vt 1 0\n" in text, text)
        assertTrue("f 3/3 2/2 1/1\n" in text, text)
    }
}
