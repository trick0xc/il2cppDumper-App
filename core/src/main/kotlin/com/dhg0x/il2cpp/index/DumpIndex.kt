package com.dhg0x.il2cpp.index

import java.io.BufferedReader
import java.io.File
import java.io.Writer

/**
 * Indice de um dump: uma linha por tipo, campo, metodo, propriedade ou valor de
 * enum, com o dono, o nome, o detalhe (tipo ou assinatura) e o valor (offset,
 * RVA ou valor da constante). Sai do dump.cs (IL2CPP) ou do SDK.h (Unreal)
 * lendo linha a linha, sem carregar o arquivo.
 *
 * Formato do arquivo: campos separados por tab, na ordem de [Entry].
 */
object DumpIndex {

    enum class Kind(val code: Char) {
        TYPE('T'), FIELD('F'), METHOD('M'), PROPERTY('P'), VALUE('V');

        companion object {
            fun of(code: Char) = entries.firstOrNull { it.code == code }
        }
    }

    data class Entry(
        val kind: Kind,
        /** Tipo dono (com namespace/pacote); para TYPE, o proprio tipo. */
        val owner: String,
        val name: String,
        val detail: String,
        /** "0x1C", "RVA 0x6942BE8", "= 8" ou vazio. */
        val value: String
    ) {
        /** Chave para comparar versoes: metodos sobrecarregados se distinguem pela assinatura. */
        val key: String get() = if (kind == Kind.METHOD) "$owner|M|$name|$detail" else "$owner|${kind.code}|$name"

        fun toLine(): String = listOf(kind.code.toString(), owner, name, detail, value).joinToString("\t") { it.replace('\t', ' ') }

        companion object {
            fun parse(line: String): Entry? {
                val parts = line.split('\t')
                if (parts.size < 5) return null
                val kind = Kind.of(parts[0].firstOrNull() ?: return null) ?: return null
                return Entry(kind, parts[1], parts[2], parts[3], parts[4])
            }
        }
    }

    private val il2cppType = Regex("""^(?:\[.*]\s*)?(?:(?:public|private|protected|internal|static|sealed|abstract|readonly|ref|unsafe)\s+)*(class|struct|enum|interface)\s+(.+?)(?:\s+:\s+([^/{]+?))?\s*(?://.*)?$""")
    private val il2cppField = Regex("""^\t(.+?)\s+([^\s;=]+)(?:\s*=\s*([^;]+))?;\s*(?://\s*(0x[0-9A-Fa-f]+))?.*$""")
    private val il2cppMethod = Regex("""^\t(.+?)\s+([^\s(<]+(?:<[^(]*>)?)\((.*)\)\s*\{\s*}\s*$""")
    private val il2cppProperty = Regex("""^\t(.+?)\s+([^\s{]+)\s*\{\s*(?:get;|set;|\s)+}\s*$""")
    private val rva = Regex("""RVA:\s*(0x[0-9A-Fa-f]+|-1)""")

    private val sdkType = Regex("""^(class|struct)\s+(\w+)(?:\s*:\s*public\s+(\w+))?\s*$""")
    private val sdkEnum = Regex("""^enum class\s+(\w+)""")
    private val sdkField = Regex("""^\t(.+?)\s+(\w+)(\[\d+])?(?:\s*:\s*1)?;\s*//\s*(0x[0-9A-Fa-f]+)""")
    private val sdkMethod = Regex("""^\t(.+?)\s+(\w+)\((.*)\);\s*$""")
    private val sdkValue = Regex("""^\t(\w+)\s*=\s*(-?\d+),\s*$""")

    /** Le um dump.cs (IL2CPP) e escreve o indice em [out]. Devolve quantas entradas. */
    fun fromDumpCs(input: BufferedReader, out: Writer): Int {
        var count = 0
        var namespace = ""
        var owner: String? = null
        var pendingRva = ""
        var isEnum = false
        fun emit(entry: Entry) { out.write(entry.toLine()); out.write("\n"); count++ }
        while (true) {
            val line = input.readLine() ?: break
            when {
                line.startsWith("// Namespace:") -> namespace = line.substringAfter(':').trim()
                !line.startsWith("\t") && line.isNotBlank() && !line.startsWith("//") && !line.startsWith("{") && !line.startsWith("}") -> {
                    val match = il2cppType.find(line) ?: continue
                    val name = match.groupValues[2]
                    owner = if (namespace.isEmpty()) name else "$namespace.$name"
                    isEnum = match.groupValues[1] == "enum"
                    emit(Entry(Kind.TYPE, owner, name, match.groupValues[1] + match.groupValues[3].trim().let { if (it.isEmpty()) "" else " : $it" }, ""))
                    pendingRva = ""
                }
                line == "}" -> owner = null
                owner == null -> {}
                line.startsWith("\t// RVA:") -> pendingRva = rva.find(line)?.groupValues?.get(1)?.let { if (it == "-1") "" else "RVA $it" }.orEmpty()
                line.startsWith("\t//") || line.isBlank() -> {}
                else -> {
                    val method = il2cppMethod.find(line)
                    if (method != null) {
                        emit(Entry(Kind.METHOD, owner!!, method.groupValues[2], "${method.groupValues[1]} (${method.groupValues[3]})", pendingRva))
                        pendingRva = ""
                        continue
                    }
                    val property = il2cppProperty.find(line)
                    if (property != null) {
                        emit(Entry(Kind.PROPERTY, owner!!, property.groupValues[2], property.groupValues[1], ""))
                        continue
                    }
                    val field = il2cppField.find(line) ?: continue
                    val constant = field.groupValues[3].trim()
                    val kind = if (isEnum && constant.isNotEmpty()) Kind.VALUE else Kind.FIELD
                    val value = when {
                        constant.isNotEmpty() -> "= $constant"
                        else -> field.groupValues[4]
                    }
                    emit(Entry(kind, owner!!, field.groupValues[2], field.groupValues[1], value))
                }
            }
        }
        return count
    }

    /** Le um SDK.h (Unreal) e escreve o indice em [out]. */
    fun fromSdk(input: BufferedReader, out: Writer): Int {
        var count = 0
        var pkg = ""
        var owner: String? = null
        var pendingRva = ""
        fun emit(entry: Entry) { out.write(entry.toLine()); out.write("\n"); count++ }
        while (true) {
            val line = input.readLine() ?: break
            when {
                line.startsWith("// Package:") -> pkg = line.substringAfter(':').trim()
                line.startsWith("class ") || line.startsWith("struct ") -> {
                    val match = sdkType.find(line) ?: continue
                    owner = "$pkg.${match.groupValues[2]}"
                    emit(Entry(Kind.TYPE, owner, match.groupValues[2], match.groupValues[1] + match.groupValues[3].let { if (it.isEmpty()) "" else " : $it" }, ""))
                    pendingRva = ""
                }
                line.startsWith("enum class ") -> {
                    val match = sdkEnum.find(line) ?: continue
                    owner = "$pkg.${match.groupValues[1]}"
                    emit(Entry(Kind.TYPE, owner, match.groupValues[1], "enum", ""))
                }
                line == "};" -> owner = null
                owner == null -> {}
                line.startsWith("\t// RVA:") -> pendingRva = rva.find(line)?.groupValues?.get(1)?.let { "RVA $it" }.orEmpty()
                line.startsWith("\t//") || line.isBlank() -> {}
                else -> {
                    val value = sdkValue.find(line)
                    val method = if (value == null) sdkMethod.find(line) else null
                    val field = if (value == null && method == null) sdkField.find(line) else null
                    when {
                        value != null -> emit(Entry(Kind.VALUE, owner!!, value.groupValues[1], "", "= ${value.groupValues[2]}"))
                        method != null -> {
                            emit(Entry(Kind.METHOD, owner!!, method.groupValues[2], "${method.groupValues[1]} (${method.groupValues[3]})", pendingRva))
                            pendingRva = ""
                        }
                        field != null -> emit(Entry(Kind.FIELD, owner!!, field.groupValues[2] + field.groupValues[3], field.groupValues[1], field.groupValues[4]))
                    }
                }
            }
        }
        return count
    }

    /** Indice a partir do arquivo de saida (dump.cs ou SDK.h, pelo nome). */
    fun build(source: File, target: File): Int = source.bufferedReader().use { input ->
        target.bufferedWriter().use { out ->
            if (source.name.endsWith(".h")) fromSdk(input, out) else fromDumpCs(input, out)
        }
    }

    /** Busca em [index]: tipos e membros cujo nome (ou dono) contem [query]. */
    fun search(index: File, query: String, limit: Int = 500, checkCancelled: () -> Unit = {}): List<Entry> {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return emptyList()
        val types = ArrayList<Entry>()
        val members = ArrayList<Entry>()
        index.bufferedReader().useLines { lines ->
            var n = 0
            for (line in lines) {
                if (++n and 0xFFFF == 0) checkCancelled()
                val entry = Entry.parse(line) ?: continue
                if (entry.name.lowercase().contains(needle)) {
                    if (entry.kind == Kind.TYPE) types += entry else if (members.size < limit) members += entry
                }
                if (types.size >= limit) break
            }
        }
        // Tipos primeiro: e o que mais se procura.
        return (types + members).take(limit)
    }

    /** Todos os membros de um tipo, na ordem do dump. */
    fun members(index: File, owner: String): List<Entry> {
        val out = ArrayList<Entry>()
        var seen = false
        index.bufferedReader().useLines { lines ->
            for (line in lines) {
                val entry = Entry.parse(line) ?: continue
                if (entry.owner == owner) {
                    out += entry
                    seen = true
                } else if (seen && entry.kind == Kind.TYPE) {
                    break
                }
            }
        }
        return out
    }

    class DiffSummary(
        val addedTypes: Int,
        val removedTypes: Int,
        val addedMembers: Int,
        val removedMembers: Int,
        val changedValues: Int
    ) {
        val isEmpty: Boolean get() = addedTypes + removedTypes + addedMembers + removedMembers + changedValues == 0
        override fun toString(): String =
            "tipos +$addedTypes -$removedTypes, membros +$addedMembers -$removedMembers, offsets/RVAs mudados $changedValues"
    }

    /**
     * Compara dois indices (versao anterior e atual do mesmo jogo) e escreve o
     * relatorio em [out]: tipos e membros novos ou removidos e valores (offset,
     * RVA, constante) que mudaram.
     */
    fun diff(old: File, new: File, out: Writer, oldLabel: String = old.nameWithoutExtension, newLabel: String = new.nameWithoutExtension): DiffSummary {
        val before = load(old)
        val after = load(new)
        val removed = before.keys - after.keys
        val added = after.keys - before.keys
        val changed = after.keys.intersect(before.keys).filter { before.getValue(it).value != after.getValue(it).value }

        val addedTypes = added.map { after.getValue(it) }.filter { it.kind == Kind.TYPE }
        val removedTypes = removed.map { before.getValue(it) }.filter { it.kind == Kind.TYPE }
        val addedTypeNames = addedTypes.map { it.owner }.toSet()
        val removedTypeNames = removedTypes.map { it.owner }.toSet()
        // Membros de tipos inteiros novos/removidos ja contam no tipo.
        val addedMembers = added.map { after.getValue(it) }.filter { it.kind != Kind.TYPE && it.owner !in addedTypeNames }
        val removedMembers = removed.map { before.getValue(it) }.filter { it.kind != Kind.TYPE && it.owner !in removedTypeNames }
        val summary = DiffSummary(addedTypes.size, removedTypes.size, addedMembers.size, removedMembers.size, changed.size)

        out.write("// Comparacao de dumps: $oldLabel -> $newLabel\n// $summary\n\n")
        fun section(title: String, entries: List<Entry>, render: (Entry) -> String) {
            if (entries.isEmpty()) return
            out.write("== $title (${entries.size})\n")
            for (e in entries.sortedWith(compareBy({ it.owner }, { it.name }))) out.write(render(e) + "\n")
            out.write("\n")
        }
        section("Tipos novos", addedTypes) { "+ ${it.owner}  ${it.detail}" }
        section("Tipos removidos", removedTypes) { "- ${it.owner}  ${it.detail}" }
        section("Membros novos", addedMembers) { "+ ${it.owner}.${it.name}  ${it.detail}  ${it.value}".trimEnd() }
        section("Membros removidos", removedMembers) { "- ${it.owner}.${it.name}  ${it.detail}  ${it.value}".trimEnd() }
        section("Offsets/RVAs/valores que mudaram", changed.map { after.getValue(it) }) { e ->
            "~ ${e.owner}.${e.name}  ${before.getValue(e.key).value} -> ${e.value}"
        }
        return summary
    }

    private fun load(file: File): Map<String, Entry> {
        val map = LinkedHashMap<String, Entry>()
        file.bufferedReader().useLines { lines -> lines.mapNotNull(Entry::parse).forEach { map.putIfAbsent(it.key, it) } }
        return map
    }
}
