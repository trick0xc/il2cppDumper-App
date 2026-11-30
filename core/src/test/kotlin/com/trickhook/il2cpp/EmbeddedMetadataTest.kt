package com.trickhook.il2cpp

import com.trickhook.il2cpp.io.ArrayByteSource
import com.trickhook.il2cpp.metadata.EmbeddedMetadata
import com.trickhook.il2cpp.metadata.Metadata
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class EmbeddedMetadataTest {

    /** Um metadata de mentira: cabecalho de [pairs] pares e secoes logo depois. */
    private fun fakeMetadata(version: Int = 29, pairs: Int = 30, sectionSize: Int = 64): ByteArray {
        val header = 8 + pairs * 8
        val total = header + pairs * sectionSize
        val buffer = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(0xFAB11BAF.toInt())
        buffer.putInt(version)
        for (i in 0 until pairs) {
            buffer.putInt(header + i * sectionSize)
            buffer.putInt(sectionSize)
        }
        val random = Random(7)
        while (buffer.hasRemaining()) buffer.put(random.nextInt().toByte())
        return buffer.array()
    }

    private fun host(size: Int, seed: Int = 1): ByteArray {
        val bytes = Random(seed).nextBytes(size)
        // Ruido nao pode ter um magic valido por acaso.
        return bytes
    }

    private fun embed(into: ByteArray, at: Int, blob: ByteArray): ByteArray {
        blob.copyInto(into, at)
        return into
    }

    @Test
    fun findsPlainMetadataInsideAHost() {
        val blob = fakeMetadata()
        val file = embed(host(200_000), 12_345, blob)
        val found = assertNotNull(EmbeddedMetadata.find(ArrayByteSource(file)))
        assertEquals(12_345L, found.offset)
        assertEquals(blob.size.toLong(), found.length)
        assertEquals(29, found.version)
        assertEquals(0, found.xorKey)
    }

    @Test
    fun findsXorObfuscatedMetadata() {
        val key = 0x5A
        val blob = fakeMetadata(version = 24).map { (it.toInt() xor key).toByte() }.toByteArray()
        val file = embed(host(100_000), 777, blob)
        val found = assertNotNull(EmbeddedMetadata.find(ArrayByteSource(file)))
        assertEquals(777L, found.offset)
        assertEquals(key, found.xorKey)
        assertEquals(24, found.version)
    }

    @Test
    fun findsMetadataAcrossTheScanChunkBoundary() {
        val blob = fakeMetadata()
        val at = (1 shl 20) - 2
        val file = embed(host(at + blob.size + 1000), at, blob)
        assertEquals(at.toLong(), assertNotNull(EmbeddedMetadata.find(ArrayByteSource(file))).offset)
    }

    @Test
    fun ignoresAMagicWithoutAValidHeader() {
        val file = host(50_000)
        // Magic e versao certos, mas secoes saindo do arquivo.
        val bogus = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0xFAB11BAF.toInt()).putInt(29).putInt(248).putInt(0x7FFFFFFF).array()
        bogus.copyInto(file, 1000)
        assertNull(EmbeddedMetadata.find(ArrayByteSource(file)))
    }

    @Test
    fun picksTheLargestWhenThereAreSeveral() {
        val small = fakeMetadata(sectionSize = 16)
        val large = fakeMetadata(sectionSize = 256)
        val file = host(300_000)
        embed(file, 500, small)
        embed(file, 100_000, large)
        val found = assertNotNull(EmbeddedMetadata.find(ArrayByteSource(file)))
        assertEquals(100_000L, found.offset)
        assertEquals(1, found.alternatives)
    }

    @Test
    fun rejectsUnsupportedVersions() {
        val file = embed(host(50_000), 64, fakeMetadata(version = 40))
        assertNull(EmbeddedMetadata.find(ArrayByteSource(file)))
    }

    @Test
    fun realMetadataIsFoundWhenEmbedded() {
        val path = TestData.path("arm64/global-metadata.dat")
        val real = java.io.File(path).readBytes()
        val file = ByteArray(real.size + 40_000)
        Random(3).nextBytes(file)
        real.copyInto(file, 20_000)
        val found = assertNotNull(EmbeddedMetadata.find(ArrayByteSource(file)))
        assertEquals(20_000L, found.offset)
        // O fim da secao mais distante pode ficar antes do fim do arquivo (padding).
        assert(found.length <= real.size)
        val carved = file.copyOfRange(20_000, 20_000 + found.length.toInt())
        Metadata(carved)
    }
}
