package com.dhg0x.il2cpp.standoff

/**
 * Onde o metadata embaralhado do Standoff 2 guarda cada coisa: as posicoes no
 * cabecalho (offset, contagem e tamanho de cada secao, na ordem do v31) e o
 * offset de cada campo dentro dos registros de cada struct.
 *
 * O perfil embutido ([DEFAULT]) e o da build analisada. Se o jogo atualizar e
 * reembaralhar, um perfil novo pode ir num JSON (o mesmo formato de [toJson])
 * sem recompilar o app.
 */
class StandoffProfile(
    val name: String,
    /** Tamanho do cabecalho embaralhado; a primeira secao comeca logo depois. */
    val headerSize: Int,
    /** Posicao no cabecalho cujo valor e [headerSize] (usada para achar o blob rapido). */
    val anchor: Int,
    val sections: List<Section>,
    val fields: Map<String, Map<String, Int>>
) {
    class Section(val name: String, val off: Int, val count: Int, val size: Int, val elem: Int)

    /** Campos de uma struct de dois campos; perfis antigos sem ela ficam na ordem padrao. */
    fun pairOrDefault(struct: String, first: String, second: String): IntArray =
        fields[struct]?.let { intArrayOf(it[first] ?: 0, it[second] ?: 4) } ?: intArrayOf(0, 4)

    fun field(struct: String, name: String): Int =
        fields[struct]?.get(name) ?: throw StandoffMetadata.LayoutMismatch("perfil '${this.name}' sem $struct.$name")

    fun toJson(): String = buildString {
        append("{\n  \"name\": \"").append(name).append("\",\n")
        append("  \"headerSize\": ").append(headerSize).append(",\n")
        append("  \"anchor\": ").append(anchor).append(",\n")
        append("  \"sections\": [\n")
        sections.forEachIndexed { i, s ->
            append("    {\"name\": \"${s.name}\", \"off\": ${s.off}, \"count\": ${s.count}, \"size\": ${s.size}, \"elem\": ${s.elem}}")
            append(if (i < sections.size - 1) ",\n" else "\n")
        }
        append("  ],\n  \"fields\": {\n")
        fields.entries.forEachIndexed { i, (struct, map) ->
            append("    \"$struct\": {")
            append(map.entries.joinToString(", ") { "\"${it.key}\": ${it.value}" })
            append(if (i < fields.size - 1) "},\n" else "}\n")
        }
        append("  }\n}\n")
    }

    companion object {

        /** Le um perfil no formato de [toJson]. */
        fun fromJson(text: String): StandoffProfile {
            @Suppress("UNCHECKED_CAST")
            val root = MiniJson(text).parse() as? Map<String, Any?> ?: throw IllegalArgumentException("perfil: raiz nao e objeto")
            fun int(value: Any?, what: String): Int = (value as? Number)?.toInt() ?: throw IllegalArgumentException("perfil: $what nao e numero")
            val sections = (root["sections"] as? List<*>)?.map { item ->
                val s = item as? Map<*, *> ?: throw IllegalArgumentException("perfil: secao invalida")
                Section(s["name"] as? String ?: "?", int(s["off"], "off"), int(s["count"], "count"), int(s["size"], "size"), int(s["elem"], "elem"))
            } ?: throw IllegalArgumentException("perfil: sem secoes")
            require(sections.size == DEFAULT.sections.size) { "perfil: esperava ${DEFAULT.sections.size} secoes, veio ${sections.size}" }
            val fields = (root["fields"] as? Map<*, *>)?.entries?.associate { (struct, map) ->
                struct as String to (map as Map<*, *>).entries.associate { (k, v) -> k as String to int(v, "$struct.$k") }
            } ?: throw IllegalArgumentException("perfil: sem campos")
            return StandoffProfile(
                root["name"] as? String ?: "perfil", int(root["headerSize"], "headerSize"), int(root["anchor"], "anchor"), sections, fields
            )
        }

        /** Standoff 2 analisado (Unity 6000.3.13f1, metadata v39). */
        val DEFAULT = StandoffProfile(
            name = "standoff2-6000.3.13f1",
            headerSize = 0x17C,
            anchor = 0x0A4,
            sections = listOf(
                Section("stringLiteral", 0x008, 0x148, 0x15C, 4),
                Section("stringLiteralData", 0x090, -1, -1, 0),
                Section("string", 0x0C8, -1, 0x060, 0),
                Section("events", 0x09C, 0x174, 0x100, 24),
                Section("properties", 0x0A4, 0x0AC, 0x144, 20),
                Section("methods", 0x12C, 0x150, 0x0B4, 32),
                Section("parameterDefaultValues", 0x08C, 0x020, 0x044, 12),
                Section("fieldDefaultValues", 0x130, 0x14C, 0x040, 12),
                Section("fieldAndParameterDefaultValueData", 0x028, -1, 0x00C, 0),
                Section("fieldMarshaledSizes", 0x03C, 0x110, 0x160, 12),
                Section("parameters", 0x164, 0x05C, 0x000, 12),
                Section("fields", 0x158, 0x13C, 0x120, 12),
                Section("genericParameters", 0x010, 0x124, 0x170, 14),
                Section("genericParameterConstraints", 0x0B8, 0x0BC, 0x004, 4),
                Section("genericContainers", 0x0E8, 0x168, 0x094, 16),
                Section("nestedTypes", 0x104, 0x0E4, 0x0F4, 4),
                Section("interfaces", 0x07C, 0x0D8, 0x0F0, 4),
                Section("vtableMethods", 0x06C, 0x0EC, 0x128, 4),
                Section("interfaceOffsets", 0x0D4, 0x11C, 0x04C, 8),
                Section("typeDefinitions", 0x178, 0x024, 0x070, 82),
                Section("images", 0x0F8, 0x074, 0x084, 36),
                Section("assemblies", 0x080, 0x0FC, 0x0A8, 68),
                Section("fieldRefs", 0x108, 0x01C, 0x0C4, 8),
                Section("referencedAssemblies", 0x114, 0x0C0, 0x0B0, 4),
                Section("attributeData", 0x018, -1, 0x038, 0),
                Section("attributeDataRange", 0x098, 0x10C, 0x034, 8),
                Section("unresolvedVirtualCallParameterTypes", 0x154, 0x078, -1, 4),
                Section("unresolvedVirtualCallParameterRanges", 0x0DC, 0x058, -1, 8),
                Section("windowsRuntimeTypeNames", -1, -1, -1, 8),
                Section("windowsRuntimeStrings", -1, -1, -1, 0),
                Section("exportedTypeDefinitions", 0x014, 0x0E0, 0x054, 4)
            ),
            fields = mapOf(
                "events" to mapOf("name" to 16, "type" to 4, "add" to 8, "remove" to 12, "raise" to 20, "token" to 0),
                "properties" to mapOf("name" to 4, "get" to 0, "set" to 16, "attrs" to 8, "token" to 12),
                "methods" to mapOf(
                    "name" to 18, "declaringType" to 2, "returnType" to 10, "returnParameterToken" to 6,
                    "parameterStart" to 28, "genericContainer" to 14, "token" to 24,
                    "flags" to 22, "iflags" to 16, "slot" to 0, "parameterCount" to 4
                ),
                "parameterDefaultValues" to mapOf("parameter" to 4, "type" to 8, "data" to 0),
                "fieldDefaultValues" to mapOf("field" to 8, "type" to 4, "data" to 0),
                "fieldMarshaledSizes" to mapOf("field" to 0, "type" to 4, "size" to 8),
                "parameters" to mapOf("name" to 0, "token" to 8, "type" to 4),
                "fields" to mapOf("name" to 0, "type" to 8, "token" to 4),
                "genericParameters" to mapOf(
                    "owner" to 8, "name" to 0, "constraintsStart" to 10, "constraintsCount" to 4, "num" to 6, "flags" to 12
                ),
                "genericContainers" to mapOf("owner" to 12, "argc" to 4, "isMethod" to 0, "parameterStart" to 8),
                "typeDefinitions" to mapOf(
                    "name" to 6, "namespace" to 34, "byval" to 22, "declaring" to 54, "parent" to 26,
                    "genericContainer" to 44, "flags" to 58, "fieldStart" to 18, "methodStart" to 30,
                    "eventStart" to 76, "propertyStart" to 62, "nestedStart" to 66, "interfacesStart" to 10,
                    "vtableStart" to 14, "interfaceOffsetsStart" to 48,
                    "methodCount" to 42, "propertyCount" to 40, "fieldCount" to 0, "eventCount" to 70,
                    "nestedCount" to 52, "vtableCount" to 46, "interfacesCount" to 38, "interfaceOffsetsCount" to 80,
                    "bitfield" to 2, "token" to 72
                ),
                "images" to mapOf(
                    "name" to 0, "assembly" to 26, "typeStart" to 24, "typeCount" to 12, "exportedTypeStart" to 34,
                    "exportedTypeCount" to 16, "entryPoint" to 4, "token" to 20, "caStart" to 30, "caCount" to 8
                ),
                "interfaceOffsets" to mapOf("type" to 0, "offset" to 4),
                "fieldRefs" to mapOf("type" to 0, "field" to 4),
                "attributeDataRange" to mapOf("token" to 0, "offset" to 4),
                "unresolvedVirtualCallParameterRanges" to mapOf("start" to 0, "length" to 4),
                "assemblies" to mapOf(
                    "image" to 64, "token" to 48, "refStart" to 52, "refCount" to 60, "name" to 12, "culture" to 44,
                    "publicKey" to 36, "hashAlg" to 0, "hashLen" to 20, "flags" to 16, "major" to 4, "minor" to 40,
                    "build" to 8, "revision" to 24, "publicKeyToken" to 28
                )
            )
        )
    }
}

/** JSON minimo para o perfil (objetos, listas, strings, numeros, true/false/null). */
internal class MiniJson(private val text: String) {
    private var i = 0

    fun parse(): Any? = value().also { skip(); require(i == text.length) { "JSON: sobra depois da posicao $i" } }

    private fun skip() { while (i < text.length && text[i].isWhitespace()) i++ }

    private fun value(): Any? {
        skip()
        require(i < text.length) { "JSON: fim inesperado" }
        return when (text[i]) {
            '{' -> obj()
            '[' -> arr()
            '"' -> str()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> num()
        }
    }

    private fun literal(word: String, result: Any?): Any? {
        require(text.startsWith(word, i)) { "JSON: esperava $word em $i" }
        i += word.length
        return result
    }

    private fun obj(): Map<String, Any?> {
        i++
        val out = LinkedHashMap<String, Any?>()
        skip()
        if (text[i] == '}') { i++; return out }
        while (true) {
            skip()
            val key = str()
            skip(); require(text[i] == ':') { "JSON: esperava ':' em $i" }; i++
            out[key] = value()
            skip()
            when (text[i]) { ',' -> i++; '}' -> { i++; return out }; else -> error("JSON: esperava ',' ou '}' em $i") }
        }
    }

    private fun arr(): List<Any?> {
        i++
        val out = ArrayList<Any?>()
        skip()
        if (text[i] == ']') { i++; return out }
        while (true) {
            out += value()
            skip()
            when (text[i]) { ',' -> i++; ']' -> { i++; return out }; else -> error("JSON: esperava ',' ou ']' em $i") }
        }
    }

    private fun str(): String {
        require(text[i] == '"') { "JSON: esperava string em $i" }
        i++
        val sb = StringBuilder()
        while (text[i] != '"') {
            if (text[i] == '\\') {
                i++
                when (text[i]) {
                    'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'u' -> { sb.append(text.substring(i + 1, i + 5).toInt(16).toChar()); i += 4 }
                    else -> sb.append(text[i])
                }
            } else sb.append(text[i])
            i++
        }
        i++
        return sb.toString()
    }

    private fun num(): Number {
        val start = i
        while (i < text.length && (text[i].isDigit() || text[i] in "-+.eExX" || text[i] in 'a'..'f' || text[i] in 'A'..'F')) i++
        val token = text.substring(start, i)
        return if (token.startsWith("0x") || token.startsWith("0X")) token.substring(2).toLong(16)
        else token.toLongOrNull() ?: token.toDouble()
    }
}
