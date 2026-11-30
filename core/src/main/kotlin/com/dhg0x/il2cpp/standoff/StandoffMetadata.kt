package com.dhg0x.il2cpp.standoff

import com.dhg0x.il2cpp.io.ByteSource
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Metadata do Standoff 2 (Axlebolt): IL2CPP do Unity 6000.3, metadata v39,
 * embutido no .rodata do libunity.so e embaralhado.
 *
 * O que muda em relacao ao v39 normal:
 *  - nao ha magic nem versao; os 95 dwords do cabecalho (31 secoes de
 *    offset/size/count mais 2 de lixo) estao em ordem trocada, dword a dword;
 *  - as secoes no arquivo tambem estao fora da ordem padrao;
 *  - os campos de cada struct estao em outra ordem (continuam compactados,
 *    sem padding, com a largura do v39: alguns indices em 2 bytes).
 *
 * As posicoes abaixo foram tiradas dos dados desta build e sao conferidas
 * na carga (tokens, nomes, somas de contagens); se o jogo atualizar e o
 * embaralhamento mudar, a conferencia falha com uma mensagem clara em vez de
 * gerar um dump errado.
 *
 * A saida e um global-metadata.dat v31 padrao, que o resto do dumper ja le:
 * indices alargados para 4 bytes, cabecalho com pares offset/size, tamanho de
 * volta nas string literals e elementTypeIndex reconstruido para enums.
 */
object StandoffMetadata {

    /** Tamanho do cabecalho embaralhado (95 dwords). */
    const val HEADER_SIZE = 0x17C

    class LayoutMismatch(message: String) : IllegalStateException(message)

    /** Uma secao: onde o cabecalho guarda offset/count/size e o tamanho do elemento (0 = bytes). */
    private class Sec(val name: String, val off: Int, val count: Int, val size: Int, val elem: Int)

    // Na ordem do cabecalho v31. -1 = este cabecalho nao guarda o valor.
    private val SECTIONS = listOf(
        Sec("stringLiteral", 0x008, 0x148, 0x15C, 4),
        Sec("stringLiteralData", 0x090, -1, -1, 0),
        Sec("string", 0x0C8, -1, 0x060, 0),
        Sec("events", 0x09C, 0x174, 0x100, 24),
        Sec("properties", 0x0A4, 0x0AC, 0x144, 20),
        Sec("methods", 0x12C, 0x150, 0x0B4, 32),
        Sec("parameterDefaultValues", 0x08C, 0x020, 0x044, 12),
        Sec("fieldDefaultValues", 0x130, 0x14C, 0x040, 12),
        Sec("fieldAndParameterDefaultValueData", 0x028, -1, 0x00C, 0),
        Sec("fieldMarshaledSizes", 0x03C, 0x110, 0x160, 12),
        Sec("parameters", 0x164, 0x05C, 0x000, 12),
        Sec("fields", 0x158, 0x13C, 0x120, 12),
        Sec("genericParameters", 0x010, 0x124, 0x170, 14),
        Sec("genericParameterConstraints", 0x0B8, 0x0BC, 0x004, 4),
        Sec("genericContainers", 0x0E8, 0x168, 0x094, 16),
        Sec("nestedTypes", 0x104, 0x0E4, 0x0F4, 4),
        Sec("interfaces", 0x07C, 0x0D8, 0x0F0, 4),
        Sec("vtableMethods", 0x06C, 0x0EC, 0x128, 4),
        Sec("interfaceOffsets", 0x0D4, 0x11C, 0x04C, 8),
        Sec("typeDefinitions", 0x178, 0x024, 0x070, 82),
        Sec("images", 0x0F8, 0x074, 0x084, 36),
        Sec("assemblies", 0x080, 0x0FC, 0x0A8, 68),
        Sec("fieldRefs", 0x108, 0x01C, 0x0C4, 8),
        Sec("referencedAssemblies", 0x114, 0x0C0, 0x0B0, 4),
        Sec("attributeData", 0x018, -1, 0x038, 0),
        Sec("attributeDataRange", 0x098, 0x10C, 0x034, 8),
        Sec("unresolvedVirtualCallParameterTypes", 0x154, 0x078, -1, 4),
        Sec("unresolvedVirtualCallParameterRanges", 0x0DC, 0x058, -1, 8),
        Sec("windowsRuntimeTypeNames", -1, -1, -1, 8),
        Sec("windowsRuntimeStrings", -1, -1, -1, 0),
        Sec("exportedTypeDefinitions", 0x014, 0x0E0, 0x054, 4)
    )

    private const val S_STRING_LITERAL = 0
    private const val S_STRING_LITERAL_DATA = 1
    private const val S_STRING = 2
    private const val S_EVENTS = 3
    private const val S_PROPERTIES = 4
    private const val S_METHODS = 5
    private const val S_PARAM_DEFAULTS = 6
    private const val S_FIELD_DEFAULTS = 7
    private const val S_MARSHALED = 9
    private const val S_PARAMETERS = 10
    private const val S_FIELDS = 11
    private const val S_GENERIC_PARAMS = 12
    private const val S_GENERIC_CONTAINERS = 14
    private const val S_INTERFACE_OFFSETS = 18
    private const val S_TYPE_DEFS = 19
    private const val S_IMAGES = 20
    private const val S_ASSEMBLIES = 21
    private const val S_FIELD_REFS = 22
    private const val S_ATTR_RANGES = 25
    private const val S_UNRESOLVED_RANGES = 27

    /** Uma secao lida do blob: inicio relativo ao blob, bytes e quantidade. */
    private class Found(val offset: Long, val bytes: Long, val count: Int)

    class Converted(
        val metadata: ByteArray,
        /** Onde o blob comeca no arquivo hospedeiro. */
        val blobOffset: Long,
        val blobSize: Long,
        val notes: List<String>
    )

    /**
     * Acha o blob dentro do [host] (o libunity.so inteiro) procurando um cabecalho
     * cujo layout feche. Devolve o offset no arquivo ou -1.
     */
    fun locate(host: ByteSource, from: Long = 0L, until: Long = host.size, checkCancelled: () -> Unit = {}): Long {
        var at = from and 3L.inv()
        val end = until - HEADER_SIZE
        var tick = 0
        while (at < end) {
            if (++tick and 0xFFFFF == 0) checkCancelled()
            // A primeira secao no arquivo comeca logo apos o cabecalho.
            if (host.int32At(at + 0x0A4) == HEADER_SIZE && headerLooksRight(host, at)) return at
            at += 4
        }
        return -1L
    }

    private fun headerLooksRight(host: ByteSource, base: Long): Boolean = runCatching {
        readSections(host, base)
        true
    }.getOrDefault(false)

    private fun readSections(host: ByteSource, base: Long): List<Found> {
        fun dword(pos: Int): Long = host.uint32At(base + pos)
        val limit = host.size - base
        val starts = SECTIONS.map { if (it.off < 0) -1L else dword(it.off) }
        // Fim de cada secao = o proximo inicio no arquivo, para as que nao guardam o tamanho.
        val sortedStarts = starts.filter { it >= 0 }.distinct().sorted()
        val result = ArrayList<Found>(SECTIONS.size)
        for ((index, sec) in SECTIONS.withIndex()) {
            if (sec.off < 0) {
                result += Found(0L, 0L, 0)
                continue
            }
            val start = starts[index]
            if (start < HEADER_SIZE || start > limit) throw LayoutMismatch("${sec.name}: offset 0x${start.toString(16)} fora do blob")
            val count = if (sec.count >= 0) dword(sec.count) else -1L
            var bytes = if (sec.size >= 0) dword(sec.size) else -1L
            if (bytes < 0 && sec.elem > 0 && count >= 0) bytes = count * sec.elem
            if (bytes < 0) {
                val next = sortedStarts.firstOrNull { it > start } ?: throw LayoutMismatch("${sec.name}: sem tamanho")
                bytes = next - start
            }
            if (sec.elem > 0) {
                if (count < 0 || count * sec.elem != bytes) {
                    throw LayoutMismatch("${sec.name}: $count x ${sec.elem} != $bytes bytes")
                }
            }
            if (start + bytes > limit) throw LayoutMismatch("${sec.name}: passa do fim do arquivo")
            result += Found(start, bytes, if (count >= 0) count.toInt() else bytes.toInt())
        }
        // Os valores que esta build tem e sao estruturais.
        if (result[S_TYPE_DEFS].count <= 0 || result[S_METHODS].count <= 0) throw LayoutMismatch("sem tipos ou metodos")
        return result
    }

    /** Converte o blob em [base] para um global-metadata.dat v31 padrao. */
    fun convert(host: ByteSource, base: Long, checkCancelled: () -> Unit = {}): Converted {
        val sections = readSections(host, base)
        val notes = ArrayList<String>()
        val blob = Blob(host, base)

        val typeDefCount = sections[S_TYPE_DEFS].count
        val containerCount = sections[S_GENERIC_CONTAINERS].count
        val parameterCount = sections[S_PARAMETERS].count
        val ioffsets = sections[S_INTERFACE_OFFSETS]
        val typeIndexWidth = if (ioffsets.count > 0) (ioffsets.bytes / ioffsets.count).toInt() - 4 else 4
        val widths = Widths(
            typeDef = indexWidth(typeDefCount),
            container = indexWidth(containerCount),
            parameter = indexWidth(parameterCount),
            type = typeIndexWidth
        )
        // As posicoes dos campos abaixo valem para estas larguras.
        if (widths != Widths(2, 2, 4, 4)) {
            throw LayoutMismatch("larguras de indice inesperadas: $widths (esta build usa typeDef=2 container=2 parameter=4 type=4)")
        }
        notes += "metadata v39 do Standoff: ${typeDefCount} tipos, ${sections[S_METHODS].count} metodos, " +
            "${sections[S_FIELDS].count} campos, indices de 2 bytes para tipos e containers"

        validate(blob, sections)
        checkCancelled()

        // Monta a saida: cabecalho v31 (0x100) e as secoes na ordem padrao.
        val writers = ArrayList<ByteArray>(SECTIONS.size)
        for ((index, sec) in SECTIONS.withIndex()) {
            checkCancelled()
            val found = sections[index]
            writers += when (index) {
                S_STRING_LITERAL -> convertStringLiterals(blob, found, sections[S_STRING_LITERAL_DATA])
                S_EVENTS -> records(blob, found, 24) { r, o ->
                    o.i(r.u32(16)); o.i(r.u32(4)); o.i(r.u32(8)); o.i(r.u32(12)); o.i(r.u32(20)); o.i(r.u32(0))
                }
                S_PROPERTIES -> records(blob, found, 20) { r, o ->
                    o.i(r.u32(4)); o.i(r.u32(0)); o.i(r.u32(16)); o.i(r.u32(8)); o.i(r.u32(12))
                }
                S_METHODS -> records(blob, found, 36) { r, o ->
                    o.i(r.u32(18)); o.i(r.idx16(2)); o.i(r.u32(10)); o.i(r.u32(6)); o.i(r.u32(28))
                    o.i(r.idx16(14)); o.i(r.u32(24))
                    o.h(r.u16(22)); o.h(r.u16(16)); o.h(r.u16(0)); o.h(r.u16(4))
                }
                S_PARAM_DEFAULTS -> records(blob, found, 12) { r, o -> o.i(r.u32(4)); o.i(r.u32(8)); o.i(r.u32(0)) }
                S_FIELD_DEFAULTS -> records(blob, found, 12) { r, o -> o.i(r.u32(8)); o.i(r.u32(4)); o.i(r.u32(0)) }
                S_MARSHALED -> records(blob, found, 12) { r, o -> o.i(r.u32(0)); o.i(r.u32(4)); o.i(r.u32(8)) }
                S_PARAMETERS -> records(blob, found, 12) { r, o -> o.i(r.u32(0)); o.i(r.u32(8)); o.i(r.u32(4)) }
                S_FIELDS -> records(blob, found, 12) { r, o -> o.i(r.u32(0)); o.i(r.u32(8)); o.i(r.u32(4)) }
                S_GENERIC_PARAMS -> records(blob, found, 16) { r, o ->
                    o.i(r.idx16(8)); o.i(r.u32(0)); o.h(r.u16(10)); o.h(r.u16(4)); o.h(r.u16(6)); o.h(r.u16(12))
                }
                S_GENERIC_CONTAINERS -> records(blob, found, 16) { r, o ->
                    o.i(r.u32(12)); o.i(r.u32(4)); o.i(r.u32(0)); o.i(r.u32(8))
                }
                S_TYPE_DEFS -> convertTypeDefinitions(blob, found, sections)
                S_IMAGES -> records(blob, found, 40) { r, o ->
                    o.i(r.u32(0)); o.i(r.u32(26)); o.i(r.idx16(24)); o.i(r.u32(12)); o.i(r.idx16(34)); o.i(r.u32(16))
                    o.i(r.u32(4)); o.i(r.u32(20)); o.i(r.u32(30)); o.i(r.u32(8))
                }
                S_ASSEMBLIES -> records(blob, found, 64) { r, o ->
                    o.i(r.u32(64)); o.i(r.u32(48)); o.i(r.u32(52)); o.i(r.u32(60))
                    // Il2CppAssemblyNameDefinition
                    o.i(r.u32(12)); o.i(r.u32(44)); o.i(r.u32(36)); o.i(r.u32(0)); o.i(r.u32(20)); o.i(r.u32(16))
                    o.i(r.u32(4)); o.i(r.u32(40)); o.i(r.u32(8)); o.i(r.u32(24))
                    o.i(r.u32(28)); o.i(r.u32(32))
                }
                // Estas ja estao na ordem padrao (dois campos de 4 bytes ou um so).
                else -> blob.copy(found.offset, found.bytes)
            }
        }

        val headerSize = 8 + SECTIONS.size * 8
        var total = headerSize.toLong()
        val offsets = LongArray(writers.size)
        for ((index, bytes) in writers.withIndex()) {
            total = (total + 3) and 3L.inv()
            offsets[index] = total
            total += bytes.size
        }
        require(total <= Int.MAX_VALUE) { "metadata convertido grande demais" }
        val out = ByteBuffer.allocate(total.toInt()).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(SANITY)
        out.putInt(31)
        for ((index, bytes) in writers.withIndex()) {
            out.putInt(offsets[index].toInt())
            out.putInt(bytes.size)
        }
        for ((index, bytes) in writers.withIndex()) {
            out.position(offsets[index].toInt())
            out.put(bytes)
        }
        val blobEnd = sections.filter { it.bytes > 0 }.maxOf { it.offset + it.bytes }
        return Converted(out.array(), base, blobEnd, notes)
    }

    private const val SANITY = 0xFAB11BAF.toInt()

    private data class Widths(val typeDef: Int, val container: Int, val parameter: Int, val type: Int)

    private fun indexWidth(count: Int): Int = when {
        count <= 0xFF -> 1
        count <= 0xFFFF -> 2
        else -> 4
    }

    /** v35 tirou o tamanho das literals: sai da diferenca para a proxima. */
    private fun convertStringLiterals(blob: Blob, literals: Found, data: Found): ByteArray {
        val count = literals.count
        val out = Out(count * 8)
        for (i in 0 until count) {
            val start = blob.u32(literals.offset + 4L * i)
            val end = if (i + 1 < count) blob.u32(literals.offset + 4L * (i + 1)) else data.bytes
            out.i(maxOf(0L, end - start).toInt())
            out.i(start.toInt())
        }
        return out.bytes()
    }

    /**
     * Il2CppTypeDefinition. O v35 tirou o elementTypeIndex; o dumper usa ele para o
     * tipo base dos enums, que e o tipo do campo value__ (o primeiro de instancia).
     */
    private fun convertTypeDefinitions(blob: Blob, found: Found, sections: List<Found>): ByteArray {
        val fields = sections[S_FIELDS]
        return records(blob, found, 88) { r, o ->
            val bitfield = r.u32(2)
            val byval = r.u32(22)
            val fieldStart = r.u32(18).toInt()
            val fieldCount = r.u16(0)
            val isEnum = (bitfield and 2L) != 0L
            val element = if (isEnum && fieldCount > 0 && fieldStart >= 0 && fieldStart < fields.count) {
                blob.u32(fields.offset + 12L * fieldStart + 8)
            } else {
                byval
            }
            o.i(r.u32(6)); o.i(r.u32(34)); o.i(byval); o.i(r.u32(54)); o.i(r.u32(26)); o.i(element)
            o.i(r.idx16(44)); o.i(r.u32(58))
            o.i(r.u32(18)); o.i(r.u32(30)); o.i(r.u32(76)); o.i(r.u32(62)); o.i(r.u32(66)); o.i(r.u32(10))
            o.i(r.u32(14)); o.i(r.u32(48))
            o.h(r.u16(42)); o.h(r.u16(40)); o.h(r.u16(0)); o.h(r.u16(70)); o.h(r.u16(52)); o.h(r.u16(46))
            o.h(r.u16(38)); o.h(r.u16(80))
            o.i(bitfield); o.i(r.u32(72))
        }
    }

    /**
     * Confere o layout antes de converter: os tokens tem a tabela certa no byte
     * alto, os nomes apontam para inicio de string e as somas das contagens nos
     * tipos batem com o tamanho das secoes.
     */
    private fun validate(blob: Blob, s: List<Found>) {
        val strings = s[S_STRING]
        fun isNameStart(index: Long): Boolean =
            index in 0 until strings.bytes && (index == 0L || blob.u8(strings.offset + index - 1) == 0)

        fun checkTokens(section: Int, stride: Int, at: Int, table: Int, what: String) {
            val found = s[section]
            val samples = minOf(found.count, 512)
            for (k in 0 until samples) {
                val i = (k.toLong() * found.count / samples)
                val token = blob.u32(found.offset + i * stride + at)
                if ((token ushr 24).toInt() != table) {
                    throw LayoutMismatch("$what: token 0x${token.toString(16)} no registro $i; o embaralhamento mudou")
                }
            }
        }
        checkTokens(S_METHODS, 32, 24, 0x06, "methods")
        checkTokens(S_TYPE_DEFS, 82, 72, 0x02, "typeDefinitions")
        checkTokens(S_FIELDS, 12, 4, 0x04, "fields")
        checkTokens(S_PARAMETERS, 12, 8, 0x08, "parameters")
        checkTokens(S_PROPERTIES, 20, 12, 0x17, "properties")
        if (s[S_EVENTS].count > 0) checkTokens(S_EVENTS, 24, 0, 0x14, "events")
        checkTokens(S_ASSEMBLIES, 68, 48, 0x20, "assemblies")

        fun checkNames(section: Int, stride: Int, at: Int, what: String) {
            val found = s[section]
            val samples = minOf(found.count, 512)
            var bad = 0
            for (k in 0 until samples) {
                val i = (k.toLong() * found.count / samples)
                if (!isNameStart(blob.u32(found.offset + i * stride + at))) bad++
            }
            if (bad > samples / 50) throw LayoutMismatch("$what: $bad de $samples nomes invalidos; o embaralhamento mudou")
        }
        checkNames(S_METHODS, 32, 18, "methods")
        checkNames(S_TYPE_DEFS, 82, 6, "typeDefinitions")
        checkNames(S_FIELDS, 12, 0, "fields")
        checkNames(S_IMAGES, 36, 0, "images")
        checkNames(S_PROPERTIES, 20, 4, "properties")
        checkNames(S_PARAMETERS, 12, 0, "parameters")
        if (s[S_EVENTS].count > 0) checkNames(S_EVENTS, 24, 16, "events")

        // Soma das contagens por tipo = tamanho da secao.
        val types = s[S_TYPE_DEFS]
        var methods = 0L
        var fields = 0L
        var properties = 0L
        for (i in 0 until types.count) {
            val row = types.offset + 82L * i
            methods += blob.u16(row + 42)
            fields += blob.u16(row + 0)
            properties += blob.u16(row + 40)
        }
        if (methods != s[S_METHODS].count.toLong()) throw LayoutMismatch("soma de method_count $methods != ${s[S_METHODS].count}")
        if (fields != s[S_FIELDS].count.toLong()) throw LayoutMismatch("soma de field_count $fields != ${s[S_FIELDS].count}")
        if (properties != s[S_PROPERTIES].count.toLong()) {
            throw LayoutMismatch("soma de property_count $properties != ${s[S_PROPERTIES].count}")
        }
    }

    private inline fun records(blob: Blob, found: Found, outStride: Int, write: (Row, Out) -> Unit): ByteArray {
        val count = found.count
        val stride = (found.bytes / maxOf(1, count)).toInt()
        val out = Out(count * outStride)
        val row = Row(blob)
        for (i in 0 until count) {
            row.base = found.offset + i.toLong() * stride
            val before = out.position
            write(row, out)
            check(out.position - before == outStride) { "registro de ${out.position - before} bytes, esperado $outStride" }
        }
        return out.bytes()
    }

    private class Blob(val host: ByteSource, val base: Long) {
        fun u8(at: Long): Int = host.uint8At(base + at)
        fun u16(at: Long): Int = host.uint16At(base + at)
        fun u32(at: Long): Long = host.uint32At(base + at)
        fun copy(at: Long, length: Long): ByteArray {
            val out = ByteArray(length.toInt())
            if (length > 0) host.copyOut(base + at, out, 0, out.size)
            return out
        }
    }

    private class Row(private val blob: Blob) {
        var base = 0L
        fun u16(at: Int): Int = blob.u16(base + at)
        fun u32(at: Int): Long = blob.u32(base + at)

        /** Indice de 2 bytes do v39: 0xFFFF e o nulo (-1). */
        fun idx16(at: Int): Long {
            val value = u16(at)
            return if (value == 0xFFFF) -1L else value.toLong()
        }
    }

    private class Out(capacity: Int) {
        private val buffer = ByteBuffer.allocate(capacity).order(ByteOrder.LITTLE_ENDIAN)
        val position: Int get() = buffer.position()
        fun i(value: Long) { buffer.putInt(value.toInt()) }
        fun i(value: Int) { buffer.putInt(value) }
        fun h(value: Int) { buffer.putShort(value.toShort()) }
        fun bytes(): ByteArray = buffer.array()
    }
}
