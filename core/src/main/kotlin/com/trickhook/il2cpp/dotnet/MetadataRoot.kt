package com.trickhook.il2cpp.dotnet

/**
 * Monta a regiao de metadata: a raiz BSJB, os cabecalhos de stream e os heaps.
 *
 * A ordem das streams e a mesma que o Mono.Cecil grava - #~, #Strings, #US,
 * #GUID, #Blob - e streams vazias sao omitidas, que e o motivo de os DLLs de
 * referencia menores nao terem #US.
 */
object MetadataRoot {

    private const val SIGNATURE = 0x424A5342
    private const val VERSION = "v4.0.30319"

    fun build(
        tables: TableSet,
        strings: StringHeap,
        userStrings: UserStringHeap,
        guids: GuidHeap,
        blobs: BlobHeap
    ): ByteArray = prepare(tables, strings, userStrings, guids, blobs).toByteArray()

    /**
     * Monta o cabecalho e aponta para os heaps sem copia-los: a imagem so e
     * materializada quando [MetadataImage.writeTo] grava no arquivo. Num
     * Assembly-CSharp de 80 MB isso evita duas copias inteiras no heap.
     */
    fun prepare(
        tables: TableSet,
        strings: StringHeap,
        userStrings: UserStringHeap,
        guids: GuidHeap,
        blobs: BlobHeap
    ): MetadataImage {
        // O tamanho do heap decide a largura do indice nas tabelas, entao tem
        // que ser resolvido antes de gravar a stream #~.
        var heapSizes = 0
        if (strings.size >= 0x10000) heapSizes = heapSizes or 0x01
        if (guids.size >= 0x10000) heapSizes = heapSizes or 0x02
        if (blobs.size >= 0x10000) heapSizes = heapSizes or 0x04

        val tableBytes = tables.write(heapSizes)

        val streams = mutableListOf<Pair<String, MetadataImage.Chunk>>()
        streams += "#~" to MetadataImage.Chunk(tableBytes, tableBytes.size, align4(tableBytes.size))
        streams += "#Strings" to strings.chunk(align4(strings.size))
        if (!userStrings.isEmpty) streams += "#US" to userStrings.chunk(align4(userStrings.size))
        if (guids.size > 0) streams += "#GUID" to guids.chunk(guids.size)
        streams += "#Blob" to blobs.chunk(align4(blobs.size))

        val versionBytes = versionField()
        var headerSize = 16 + versionBytes.size + 4
        for ((name, _) in streams) headerSize += 8 + align4(name.length + 1)

        val out = ByteBuffer(headerSize)
        out.u32(SIGNATURE)
        out.u16(1)
        out.u16(1)
        out.u32(0)
        out.u32(versionBytes.size)
        out.bytes(versionBytes)
        out.u16(0)
        out.u16(streams.size)

        var offset = headerSize
        for ((name, body) in streams) {
            out.u32(offset)
            out.u32(body.padded)
            val raw = name.toByteArray(Charsets.US_ASCII)
            out.bytes(raw)
            out.u8(0)
            var written = raw.size + 1
            while (written % 4 != 0) {
                out.u8(0)
                written++
            }
            offset += body.padded
        }
        check(out.size == headerSize) { "cabecalho de metadata saiu com ${out.size}, esperado $headerSize" }
        return MetadataImage(out.toByteArray(), streams.map { it.second })
    }

    private fun align4(value: Int) = (value + 3) and 3.inv()

    private fun versionField(): ByteArray {
        val raw = VERSION.toByteArray(Charsets.US_ASCII)
        return raw.copyOf(align4(raw.size + 1))
    }
}

/** A regiao de metadata pronta para gravar: cabecalho mais pedacos sem copia. */
class MetadataImage(private val header: ByteArray, private val chunks: List<Chunk>) {

    /** [length] bytes validos de [bytes], completados com zero ate [padded]. */
    class Chunk(val bytes: ByteArray, val length: Int, val padded: Int)

    val size: Int = header.size + chunks.sumOf { it.padded }

    fun writeTo(out: java.io.OutputStream) {
        out.write(header)
        for (chunk in chunks) {
            out.write(chunk.bytes, 0, chunk.length)
            writeZeros(out, chunk.padded - chunk.length)
        }
    }

    fun toByteArray(): ByteArray {
        val out = java.io.ByteArrayOutputStream(size)
        writeTo(out)
        return out.toByteArray()
    }

    companion object {
        fun of(bytes: ByteArray) = MetadataImage(bytes, emptyList())

        internal fun writeZeros(out: java.io.OutputStream, count: Int) {
            if (count <= 0) return
            out.write(ByteArray(count))
        }
    }
}
