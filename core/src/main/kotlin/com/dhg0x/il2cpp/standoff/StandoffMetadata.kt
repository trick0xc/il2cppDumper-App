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
    val HEADER_SIZE: Int get() = StandoffProfile.DEFAULT.headerSize

    class LayoutMismatch(message: String) : IllegalStateException(message)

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
    fun locate(
        host: ByteSource,
        from: Long = 0L,
        until: Long = host.size,
        checkCancelled: () -> Unit = {},
        profile: StandoffProfile = StandoffProfile.DEFAULT
    ): Long {
        var at = from and 3L.inv()
        val end = until - profile.headerSize
        var tick = 0
        while (at < end) {
            if (++tick and 0xFFFFF == 0) checkCancelled()
            // A primeira secao no arquivo comeca logo apos o cabecalho.
            if (host.int32At(at + profile.anchor) == profile.headerSize && headerLooksRight(host, at, profile)) return at
            at += 4
        }
        return -1L
    }

    private fun headerLooksRight(host: ByteSource, base: Long, profile: StandoffProfile): Boolean = runCatching {
        readSections(host, base, profile)
        true
    }.getOrDefault(false)

    private fun readSections(host: ByteSource, base: Long, profile: StandoffProfile): List<Found> {
        val SECTIONS = profile.sections
        val HEADER_SIZE = profile.headerSize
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

    /** Confere se [profile] fecha com o blob em [base], sem converter; lanca [LayoutMismatch] se nao. */
    fun verify(host: ByteSource, base: Long, profile: StandoffProfile) {
        val sections = readSections(host, base, profile)
        checkWidths(sections)
        validate(Blob(host, base), sections, profile)
    }

    private fun checkWidths(sections: List<Found>) {
        val ioffsets = sections[S_INTERFACE_OFFSETS]
        val typeIndexWidth = if (ioffsets.count > 0) (ioffsets.bytes / ioffsets.count).toInt() - 4 else 4
        val widths = Widths(
            typeDef = indexWidth(sections[S_TYPE_DEFS].count),
            container = indexWidth(sections[S_GENERIC_CONTAINERS].count),
            parameter = indexWidth(sections[S_PARAMETERS].count),
            type = typeIndexWidth
        )
        // As posicoes dos campos valem para estas larguras.
        if (widths != Widths(2, 2, 4, 4)) {
            throw LayoutMismatch("larguras de indice inesperadas: $widths (esta build usa typeDef=2 container=2 parameter=4 type=4)")
        }
    }

    /** Converte o blob em [base] para um global-metadata.dat v31 padrao. */
    fun convert(
        host: ByteSource,
        base: Long,
        checkCancelled: () -> Unit = {},
        profile: StandoffProfile = StandoffProfile.DEFAULT
    ): Converted {
        val sections = readSections(host, base, profile)
        val SECTIONS = profile.sections
        val p = profile
        val notes = ArrayList<String>()
        val blob = Blob(host, base)

        val typeDefCount = sections[S_TYPE_DEFS].count
        checkWidths(sections)
        notes += "metadata v39 do Standoff: ${typeDefCount} tipos, ${sections[S_METHODS].count} metodos, " +
            "${sections[S_FIELDS].count} campos, indices de 2 bytes para tipos e containers"

        validate(blob, sections, p)
        checkCancelled()

        // Monta a saida: cabecalho v31 (0x100) e as secoes na ordem padrao.
        val writers = ArrayList<ByteArray>(SECTIONS.size)
        for ((index, sec) in SECTIONS.withIndex()) {
            checkCancelled()
            val found = sections[index]
            writers += when (index) {
                S_STRING_LITERAL -> convertStringLiterals(blob, found, sections[S_STRING_LITERAL_DATA])
                S_EVENTS -> {
                    val f = p.fields("events", "name", "type", "add", "remove", "raise", "token")
                    records(blob, found, 24) { r, o -> for (x in f) o.i(r.u32(x)) }
                }
                S_PROPERTIES -> {
                    val f = p.fields("properties", "name", "get", "set", "attrs", "token")
                    records(blob, found, 20) { r, o -> for (x in f) o.i(r.u32(x)) }
                }
                S_METHODS -> {
                    val f = p.fields("methods", "name", "declaringType", "returnType", "returnParameterToken", "parameterStart",
                        "genericContainer", "token", "flags", "iflags", "slot", "parameterCount")
                    records(blob, found, 36) { r, o ->
                        o.i(r.u32(f[0])); o.i(r.idx16(f[1])); o.i(r.u32(f[2])); o.i(r.u32(f[3])); o.i(r.u32(f[4]))
                        o.i(r.idx16(f[5])); o.i(r.u32(f[6]))
                        o.h(r.u16(f[7])); o.h(r.u16(f[8])); o.h(r.u16(f[9])); o.h(r.u16(f[10]))
                    }
                }
                S_PARAM_DEFAULTS -> threeInts(blob, found, p.fields("parameterDefaultValues", "parameter", "type", "data"))
                S_FIELD_DEFAULTS -> threeInts(blob, found, p.fields("fieldDefaultValues", "field", "type", "data"))
                S_MARSHALED -> threeInts(blob, found, p.fields("fieldMarshaledSizes", "field", "type", "size"))
                S_PARAMETERS -> threeInts(blob, found, p.fields("parameters", "name", "token", "type"))
                S_FIELDS -> threeInts(blob, found, p.fields("fields", "name", "type", "token"))
                S_GENERIC_PARAMS -> {
                    val f = p.fields("genericParameters", "owner", "name", "constraintsStart", "constraintsCount", "num", "flags")
                    records(blob, found, 16) { r, o ->
                        o.i(r.idx16(f[0])); o.i(r.u32(f[1])); o.h(r.u16(f[2])); o.h(r.u16(f[3])); o.h(r.u16(f[4])); o.h(r.u16(f[5]))
                    }
                }
                S_GENERIC_CONTAINERS -> {
                    val f = p.fields("genericContainers", "owner", "argc", "isMethod", "parameterStart")
                    records(blob, found, 16) { r, o -> for (x in f) o.i(r.u32(x)) }
                }
                S_TYPE_DEFS -> convertTypeDefinitions(blob, found, sections, p)
                S_INTERFACE_OFFSETS -> twoInts(blob, found, p.pairOrDefault("interfaceOffsets", "type", "offset"))
                S_FIELD_REFS -> twoInts(blob, found, p.pairOrDefault("fieldRefs", "type", "field"))
                S_ATTR_RANGES -> twoInts(blob, found, p.pairOrDefault("attributeDataRange", "token", "offset"))
                S_UNRESOLVED_RANGES -> twoInts(blob, found, p.pairOrDefault("unresolvedVirtualCallParameterRanges", "start", "length"))
                S_IMAGES -> {
                    val f = p.fields("images", "name", "assembly", "typeStart", "typeCount", "exportedTypeStart", "exportedTypeCount",
                        "entryPoint", "token", "caStart", "caCount")
                    records(blob, found, 40) { r, o ->
                        o.i(r.u32(f[0])); o.i(r.u32(f[1])); o.i(r.idx16(f[2])); o.i(r.u32(f[3])); o.i(r.idx16(f[4])); o.i(r.u32(f[5]))
                        o.i(r.u32(f[6])); o.i(r.u32(f[7])); o.i(r.u32(f[8])); o.i(r.u32(f[9]))
                    }
                }
                S_ASSEMBLIES -> {
                    val f = p.fields("assemblies", "image", "token", "refStart", "refCount", "name", "culture", "publicKey",
                        "hashAlg", "hashLen", "flags", "major", "minor", "build", "revision", "publicKeyToken")
                    records(blob, found, 64) { r, o ->
                        for (k in 0 until 14) o.i(r.u32(f[k]))
                        o.i(r.u32(f[14])); o.i(r.u32(f[14] + 4))
                    }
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
    private fun convertTypeDefinitions(blob: Blob, found: Found, sections: List<Found>, p: StandoffProfile): ByteArray {
        val fields = sections[S_FIELDS]
        val fieldType = p.field("fields", "type")
        val fieldStride = (fields.bytes / maxOf(1, fields.count)).toInt()
        val f = p.fields(
            "typeDefinitions", "name", "namespace", "byval", "declaring", "parent", "genericContainer", "flags",
            "fieldStart", "methodStart", "eventStart", "propertyStart", "nestedStart", "interfacesStart", "vtableStart",
            "interfaceOffsetsStart", "methodCount", "propertyCount", "fieldCount", "eventCount", "nestedCount",
            "vtableCount", "interfacesCount", "interfaceOffsetsCount", "bitfield", "token"
        )
        return records(blob, found, 88) { r, o ->
            val bitfield = r.u32(f[23])
            val byval = r.u32(f[2])
            val fieldStart = r.u32(f[7]).toInt()
            val fieldCount = r.u16(f[17])
            val isEnum = (bitfield and 2L) != 0L
            val element = if (isEnum && fieldCount > 0 && fieldStart >= 0 && fieldStart < fields.count) {
                blob.u32(fields.offset + fieldStride.toLong() * fieldStart + fieldType)
            } else {
                byval
            }
            o.i(r.u32(f[0])); o.i(r.u32(f[1])); o.i(byval); o.i(r.u32(f[3])); o.i(r.u32(f[4])); o.i(element)
            o.i(r.idx16(f[5])); o.i(r.u32(f[6]))
            for (k in 7..14) o.i(r.u32(f[k]))
            for (k in 15..22) o.h(r.u16(f[k]))
            o.i(bitfield); o.i(r.u32(f[24]))
        }
    }

    private fun twoInts(blob: Blob, found: Found, f: IntArray): ByteArray =
        records(blob, found, 8) { r, o -> o.i(r.u32(f[0])); o.i(r.u32(f[1])) }

    private fun threeInts(blob: Blob, found: Found, f: IntArray): ByteArray =
        records(blob, found, 12) { r, o -> o.i(r.u32(f[0])); o.i(r.u32(f[1])); o.i(r.u32(f[2])) }

    private fun StandoffProfile.fields(struct: String, vararg names: String): IntArray =
        IntArray(names.size) { field(struct, names[it]) }

    /**
     * Confere o layout antes de converter: os tokens tem a tabela certa no byte
     * alto, os nomes apontam para inicio de string e as somas das contagens nos
     * tipos batem com o tamanho das secoes.
     */
    private fun validate(blob: Blob, s: List<Found>, p: StandoffProfile) {
        fun stride(section: Int) = (s[section].bytes / maxOf(1, s[section].count)).toInt()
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
        checkTokens(S_METHODS, stride(S_METHODS), p.field("methods", "token"), 0x06, "methods")
        checkTokens(S_TYPE_DEFS, stride(S_TYPE_DEFS), p.field("typeDefinitions", "token"), 0x02, "typeDefinitions")
        checkTokens(S_FIELDS, stride(S_FIELDS), p.field("fields", "token"), 0x04, "fields")
        checkTokens(S_PARAMETERS, stride(S_PARAMETERS), p.field("parameters", "token"), 0x08, "parameters")
        checkTokens(S_PROPERTIES, stride(S_PROPERTIES), p.field("properties", "token"), 0x17, "properties")
        if (s[S_EVENTS].count > 0) checkTokens(S_EVENTS, stride(S_EVENTS), p.field("events", "token"), 0x14, "events")
        checkTokens(S_ASSEMBLIES, stride(S_ASSEMBLIES), p.field("assemblies", "token"), 0x20, "assemblies")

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
        checkNames(S_METHODS, stride(S_METHODS), p.field("methods", "name"), "methods")
        checkNames(S_TYPE_DEFS, stride(S_TYPE_DEFS), p.field("typeDefinitions", "name"), "typeDefinitions")
        checkNames(S_FIELDS, stride(S_FIELDS), p.field("fields", "name"), "fields")
        checkNames(S_IMAGES, stride(S_IMAGES), p.field("images", "name"), "images")
        checkNames(S_PROPERTIES, stride(S_PROPERTIES), p.field("properties", "name"), "properties")
        checkNames(S_PARAMETERS, stride(S_PARAMETERS), p.field("parameters", "name"), "parameters")
        if (s[S_EVENTS].count > 0) checkNames(S_EVENTS, stride(S_EVENTS), p.field("events", "name"), "events")

        // Soma das contagens por tipo = tamanho da secao.
        val types = s[S_TYPE_DEFS]
        var methods = 0L
        var fields = 0L
        var properties = 0L
        val typeStride = stride(S_TYPE_DEFS).toLong()
        val methodCount = p.field("typeDefinitions", "methodCount")
        val fieldCount = p.field("typeDefinitions", "fieldCount")
        val propertyCount = p.field("typeDefinitions", "propertyCount")
        for (i in 0 until types.count) {
            val row = types.offset + typeStride * i
            methods += blob.u16(row + methodCount)
            fields += blob.u16(row + fieldCount)
            properties += blob.u16(row + propertyCount)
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
