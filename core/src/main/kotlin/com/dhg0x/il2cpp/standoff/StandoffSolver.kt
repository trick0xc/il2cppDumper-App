package com.dhg0x.il2cpp.standoff

import com.dhg0x.il2cpp.io.ByteSource

/**
 * Deduz o perfil do Standoff 2 direto dos dados, sem perfil conhecido.
 *
 * Quando o jogo atualiza e reembaralha o metadata, as posicoes no cabecalho e a
 * ordem dos campos de cada struct mudam, mas o conteudo continua o mesmo tipo
 * de coisa. Entao:
 *
 *  - Cabecalho: as secoes ficam coladas umas nas outras, entao os offsets do
 *    cabecalho formam uma cadeia em que cada inicio + tamanho (um dword do
 *    proprio cabecalho, ou contagem x tamanho do registro) da o proximo inicio.
 *    A cadeia mais longa e a das secoes de verdade.
 *  - Qual secao e qual: o tamanho do registro (82 = tipos, 32 = metodos...), as
 *    somas das contagens nos tipos e metodos (que apontam as tabelas de 12, 8 e
 *    4 bytes) e o conteudo (o blob de strings tem "<Module>").
 *  - Campos de cada struct: tokens tem a tabela no byte alto, nomes apontam para
 *    inicio de string, pares inicio/contagem cobrem a tabela de destino sem
 *    buracos, indices de tipo/container ficam abaixo da contagem certa. O que
 *    sobra e encaixado testando todas as ordens possiveis e ficando com a de
 *    maior pontuacao.
 *
 * O resultado e conferido pelo mesmo [StandoffMetadata.verify] dos perfis
 * conhecidos antes de ser usado. Alguns campos das assemblies (versao, hash,
 * cultura) nao tem como ser distinguidos com certeza e nao afetam o dump.
 */
object StandoffSolver {

    class Unsolved(message: String) : IllegalStateException(message)

    class Found(val base: Long, val profile: StandoffProfile)

    /** Campos que nao sao u32 (v39 do Standoff); o resto tem 4 bytes. */
    internal val WIDTHS: Map<String, Map<String, Int>> = mapOf(
        "methods" to mapOf("declaringType" to 2, "genericContainer" to 2, "flags" to 2, "iflags" to 2, "slot" to 2, "parameterCount" to 2),
        "typeDefinitions" to mapOf(
            "genericContainer" to 2, "methodCount" to 2, "propertyCount" to 2, "fieldCount" to 2, "eventCount" to 2,
            "nestedCount" to 2, "vtableCount" to 2, "interfacesCount" to 2, "interfaceOffsetsCount" to 2
        ),
        "genericParameters" to mapOf("owner" to 2, "constraintsStart" to 2, "constraintsCount" to 2, "num" to 2, "flags" to 2),
        "images" to mapOf("typeStart" to 2, "exportedTypeStart" to 2),
        "assemblies" to mapOf("publicKeyToken" to 8)
    )

    /** Para testes: recebe o passo a passo da deducao. */
    internal var debug: ((String) -> Unit)? = null

    internal fun width(struct: String, field: String): Int = WIDTHS[struct]?.get(field) ?: 4

    /** Campos que a deducao nao garante (nao entram no dump de classes). */
    internal val UNCERTAIN: Map<String, Set<String>> = mapOf(
        "assemblies" to setOf("hashAlg", "hashLen", "flags", "major", "minor", "build", "revision", "culture", "publicKeyToken", "publicKey")
    )

    /**
     * Procura cabecalhos candidatos entre [from] e [until] e devolve o primeiro
     * cujo perfil deduzido passa na conferencia, ou null.
     */
    fun find(
        host: ByteSource,
        from: Long,
        until: Long,
        checkCancelled: () -> Unit = {},
        log: (String) -> Unit = {}
    ): Found? {
        val candidates = headerCandidates(host, from, until, checkCancelled)
        if (candidates.isEmpty()) log("solucionador: nenhum cabecalho candidato")
        for ((base, dwords) in candidates) {
            checkCancelled()
            val profile = try {
                solve(host, base, dwords)
            } catch (e: Unsolved) {
                log("solucionador: candidato +0x${base.toString(16)}: ${e.message}")
                continue
            } catch (e: StandoffMetadata.LayoutMismatch) {
                log("solucionador: candidato +0x${base.toString(16)}: ${e.message}")
                continue
            }
            try {
                StandoffMetadata.verify(host, base, profile)
                return Found(base, profile)
            } catch (e: StandoffMetadata.LayoutMismatch) {
                log("solucionador: perfil deduzido em +0x${base.toString(16)} nao conferiu: ${e.message}")
            }
        }
        return null
    }

    /** Deduz o perfil do blob em [base] com um cabecalho de [dwords] dwords. */
    fun solve(host: ByteSource, base: Long, dwords: Int = 95): StandoffProfile {
        val first = try {
            return Session(host, base, dwords, emptySet()).solve()
        } catch (e: Unsolved) {
            e
        }
        // Duas cadeias empatam quando uma secao sem tamanho vem antes de um valor
        // solto: tenta de novo tirando cada inicio que veio depois de um passo sem explicacao.
        val header = readHeader(host, base, dwords) ?: throw first
        val doubtful = header.nodes.zipWithNext().filter { (a, _) -> !a.sized }.map { it.second.off }
        val rest = header.nodes.drop(1).map { it.off }.filter { it !in doubtful }
        for (v in doubtful + rest) {
            try {
                return Session(host, base, dwords, setOf(v)).solve()
            } catch (_: Unsolved) {
            } catch (_: StandoffMetadata.LayoutMismatch) {
            }
        }
        throw first
    }

    // ---------------------------------------------------------------- cabecalho

    private val ELEMS = longArrayOf(1, 4, 8, 12, 14, 16, 20, 24, 32, 36, 68, 82)
    private const val MIN_DWORDS = 64
    private const val MAX_DWORDS = 160
    private const val MAX_BLOB = 1L shl 30
    private const val MIN_EXPLAINED = 60L

    /** Folga entre o fim de uma secao e o inicio da proxima (alinhamento). */
    private const val SLACK = 8

    /** Uma secao da cadeia: inicio, bytes e onde estao seu tamanho e contagens no cabecalho. */
    private class Node(val off: Long, val bytes: Long, val sizePos: Int, val counts: Map<Int, Int>, val sized: Boolean) {
        var role = -1
    }

    private class Header(val dwords: LongArray, val headerSize: Long, val nodes: List<Node>, val explained: Long)

    /**
     * Cada dword do cabecalho tem um papel so. Se a cadeia usou como inicio de
     * secao um valor que e o unico tamanho que explica outro passo da cadeia,
     * esse valor era um tamanho (caiu dentro do blob por acaso): sai da lista de
     * inicios e a cadeia e refeita.
     */
    private fun readHeader(host: ByteSource, base: Long, n: Int, initial: Set<Long> = emptySet()): Header? {
        val banned = HashSet<Long>(initial)
        repeat(8) {
            val header = readHeaderOnce(host, base, n, banned) ?: return null
            val d = header.dwords
            val offsets = header.nodes.map { it.off }.toHashSet()
            var changed = false
            for (k in 0 until header.nodes.size - 1) {
                val u = header.nodes[k].off
                val w = header.nodes[k + 1].off
                val gap = w - u
                val exact = d.filter { it in 1..gap && gap - it < SLACK }
                if (exact.isNotEmpty() && exact.all { it in offsets && it != u && it != w }) {
                    // O tamanho do cabecalho e sempre o primeiro inicio: nunca sai.
                    for (v in exact) if (v != 4L * n && banned.add(v)) changed = true
                }
            }
            if (!changed) return header
        }
        return readHeaderOnce(host, base, n, banned)
    }

    private fun readHeaderOnce(host: ByteSource, base: Long, n: Int, banned: Set<Long>): Header? {
        val h = 4L * n
        if (base < 0 || base + h > host.size) return null
        val d = LongArray(n) { host.uint32At(base + 4L * it) }
        val limit = minOf(host.size - base, MAX_BLOB)
        val values = d.filter { it in h until limit && it !in banned }.distinct().sorted()
        if (values.size < 8 || values[0] != h) { debug?.invoke("cabecalho: ${values.size} valores, primeiro ${values.firstOrNull()} (h=$h)"); return null }
        val sizes = d.filter { it in 1 until limit }.distinct().toLongArray()

        /** 2 = o gap e um dword do cabecalho (tamanho); 1 = contagem x registro; 0 = nada. */
        java.util.Arrays.sort(sizes)
        fun anyIn(lo: Long, hi: Long): Boolean {
            if (hi < lo) return false
            var i = java.util.Arrays.binarySearch(sizes, lo)
            if (i < 0) i = -i - 1
            return i < sizes.size && sizes[i] <= hi
        }
        fun explain(u: Long, v: Long): Int {
            val gap = v - u
            if (anyIn(gap - SLACK + 1, gap)) return 2
            for (e in ELEMS) {
                if (e == 1L) continue
                // x * e em [gap - SLACK + 1, gap]
                val lo = (gap - SLACK + 1 + e - 1) / e
                if (anyIn(maxOf(1L, lo), gap / e)) return 1
            }
            return 0
        }

        // Cadeia com mais passos explicados por um tamanho do proprio cabecalho.
        // Passo sem explicacao (secao sem tamanho) custa caro: senao contagens
        // pequenas, explicadas umas pelas outras ao acaso, viram desvios.
        val m = values.size
        val best = LongArray(m) { Long.MIN_VALUE }
        val prev = IntArray(m) { -1 }
        val stepExplained = BooleanArray(m)
        best[0] = 0
        for (j in 1 until m) for (i in 0 until j) {
            if (best[i] == Long.MIN_VALUE) continue
            val how = explain(values[i], values[j])
            val ok = how > 0
            val score = best[i] + when (how) { 2 -> 4; 1 -> 2; else -> -6 }
            if (score > best[j]) {
                best[j] = score
                prev[j] = i
                stepExplained[j] = ok
            }
        }
        var last = 0
        for (j in 0 until m) if (best[j] > best[last]) last = j
        val path = ArrayList<Int>()
        var at = last
        while (at >= 0) { path += at; at = prev[at] }
        path.reverse()
        val explained = best[last]
        // Uma secao sem tamanho perto do fim deixa a ultima de fora (o passo ate
        // ela nao e explicado): entra o primeiro valor depois da cadeia que tem um
        // tamanho com contagem que fecha (o da ultima secao).
        run {
            val lastValue = values[path.last()]
            for ((j, v) in values.withIndex()) {
                if (v <= lastValue) continue
                val fits = d.any { x -> x in 4..(limit - v) && ELEMS.any { e -> e > 1 && x % e == 0L && d.any { it == x / e } } }
                if (fits) { path += j; break }
            }
        }
        val usedPos = HashSet<Int>()
        for (p in path) d.indices.filter { d[it] == values[p] }.forEach { usedPos += it }

        fun countsFor(bytes: Long): Map<Int, Int> {
            val out = HashMap<Int, Int>()
            for (e in ELEMS) {
                if (e == 1L || bytes % e != 0L) continue
                val c = bytes / e
                val pos = d.indices.firstOrNull { d[it] == c && it !in usedPos }
                if (pos != null) out[e.toInt()] = pos
            }
            return out
        }

        val nodes = ArrayList<Node>(path.size)
        for ((k, p) in path.withIndex()) {
            val u = values[p]
            if (k + 1 < path.size) {
                val v = values[path[k + 1]]
                // O tamanho mais justo; empate: o que tem contagem que fecha.
                val sizePos = d.indices.filter { d[it] in 1..(v - u) && v - u - d[it] < SLACK && it !in usedPos }
                    .maxWithOrNull(compareBy<Int>({ d[it] }, { countsFor(d[it]).size }))
                if (sizePos != null) {
                    nodes += Node(u, d[sizePos], sizePos, countsFor(d[sizePos]), true)
                    continue
                }
                // Sem tamanho: contagem x registro.
                var made = false
                for (e in ELEMS) {
                    if (e == 1L) continue
                    val pos = d.indices.firstOrNull { d[it] > 0 && it !in usedPos && d[it] * e <= v - u && v - u - d[it] * e < SLACK }
                    if (pos != null) {
                        nodes += Node(u, d[pos] * e, -1, mapOf(e.toInt() to pos), true)
                        made = true
                        break
                    }
                }
                if (!made) nodes += Node(u, v - u, -1, emptyMap(), false)
            } else {
                // A ultima: um tamanho que ninguem usou, de preferencia com contagem.
                val taken = HashSet(usedPos)
                for (node in nodes) {
                    if (node.sizePos >= 0) taken += node.sizePos
                    taken += node.counts.values
                }
                val options = d.indices.filter { it !in taken && d[it] in 4..(limit - u) }
                var chosen: Node? = null
                for (pos in options) {
                    val bytes = d[pos]
                    val counts = HashMap<Int, Int>()
                    for (e in ELEMS) {
                        if (e == 1L || bytes % e != 0L) continue
                        val c = d.indices.firstOrNull { it !in taken && it != pos && d[it] == bytes / e }
                        if (c != null) counts[e.toInt()] = c
                    }
                    if (counts.isNotEmpty()) { chosen = Node(u, bytes, pos, counts, true); break }
                }
                if (chosen == null) {
                    // So contagem (sem tamanho no cabecalho) e terminando no fim do blob.
                    loop@ for (e in ELEMS) {
                        if (e == 1L) continue
                        for (c in d.indices) {
                            if (c in taken || d[c] <= 0) continue
                            val end = u + d[c] * e
                            if (end <= limit && limit - end < SLACK) {
                                chosen = Node(u, d[c] * e, -1, mapOf(e.toInt() to c), true)
                                break@loop
                            }
                        }
                    }
                }
                if (chosen == null) {
                    // Sem contagem (um blob): o maior tamanho que ainda cabe.
                    val pos = options.maxByOrNull { d[it] } ?: run { debug?.invoke("cabecalho: ultima secao em $u sem tamanho"); return null }
                    // (nada com contagem: blob)
                    chosen = Node(u, d[pos], pos, emptyMap(), true)
                }
                nodes += chosen
            }
        }
        return Header(d, h, nodes, explained)
    }

    /**
     * Cabecalhos possiveis: um dword vale 4*N (a primeira secao comeca logo
     * depois de N dwords) e a janela de N dwords em volta tem muitos valores
     * com cara de offset/tamanho; os que passam sao ordenados pela cadeia.
     */
    internal fun headerCandidates(host: ByteSource, from: Long, until: Long, checkCancelled: () -> Unit): List<Pair<Long, Int>> {
        // O blob de strings de qualquer metadata comeca com "<Module>" perto do
        // inicio: um cabecalho de verdade tem uma secao que o contem.
        val modules = findAll(host, from, until, MODULE_MARKER, checkCancelled)
        if (modules.isEmpty()) return emptyList()
        // Filtro barato antes da cadeia: algum dword do cabecalho aponta para
        // ate 64 KB antes de um "<Module>" (o inicio do blob de strings).
        fun pointsAtModule(base: Long, n: Int): Boolean {
            for (k in 0 until n) {
                val pos = base + 4L * k
                if (pos + 4 > host.size) return false
                val target = base + (host.int32At(pos).toLong() and 0xFFFFFFFFL)
                for (m in modules) if (target <= m && m - target < (1L shl 16)) return true
            }
            return false
        }
        fun holdsModule(base: Long, header: Header): Boolean = header.nodes.any { node ->
            val start = base + node.off
            modules.any { it >= start && it < start + minOf(node.bytes, 1L shl 16) }
        }
        val hits = ArrayList<Triple<Long, Int, Long>>()
        val seen = HashSet<Pair<Long, Int>>()
        var at = (from + 3) and 3L.inv()
        var tick = 0
        while (at + 4 <= until) {
            if (++tick and 0xFFFFF == 0) checkCancelled()
            val v = host.int32At(at).toLong() and 0xFFFFFFFFL
            if (v and 3L == 0L && v >= 4L * MIN_DWORDS && v <= 4L * MAX_DWORDS) {
                val n = (v / 4).toInt()
                val lo = maxOf(from, at - 4L * (n - 1))
                // Janela deslizante: quantos dos n dwords a partir de base sao >= 4n.
                fun big(pos: Long): Int {
                    if (pos < from || pos + 4 > until) return 0
                    val x = host.int32At(pos).toLong() and 0xFFFFFFFFL
                    return if (x >= v && x < MAX_BLOB) 1 else 0
                }
                var base = at
                var count = 0
                for (k in 0 until n) count += big(base + 4L * k)
                while (base >= lo) {
                    if (count >= n * 6 / 10 && pointsAtModule(base, n) && seen.add(base to n)) {
                        val header = readHeader(host, base, n)
                        if (header != null && header.nodes.size >= 12 && header.explained >= MIN_EXPLAINED && holdsModule(base, header)) {
                            hits += Triple(base, n, header.explained)
                        }
                    }
                    base -= 4
                    count += big(base) - big(base + 4L * n)
                }
            }
            at += 4
        }
        // Por base, todos os tamanhos de cabecalho que fecharam (o melhor primeiro);
        // bases vizinhas costumam ser o mesmo cabecalho deslocado: ate 8 por regiao.
        val byBase = hits.groupBy { it.first }.mapValues { (_, list) -> list.sortedByDescending { it.third } }
        val kept = ArrayList<Long>()
        for (base in byBase.keys.sortedByDescending { byBase.getValue(it).first().third }) {
            if (kept.count { kotlin.math.abs(it - base) < 4L * MAX_DWORDS } < 8) kept += base
            if (kept.size == 64) break
        }
        return kept.flatMap { base -> byBase.getValue(base).map { base to it.second } }
    }

    private val MODULE_MARKER = "\u0000<Module>\u0000".toByteArray()

    /** Posicoes (do '<') de [pattern] entre [from] e [until], lendo em blocos. */
    private fun findAll(host: ByteSource, from: Long, until: Long, pattern: ByteArray, checkCancelled: () -> Unit): List<Long> {
        val out = ArrayList<Long>()
        val chunk = ByteArray(1 shl 20)
        var at = maxOf(0L, from)
        val end = minOf(until, host.size)
        while (at < end) {
            checkCancelled()
            val length = minOf(chunk.size.toLong(), end - at).toInt()
            host.copyOut(at, chunk, 0, length)
            var i = 0
            while (i <= length - pattern.size) {
                if (chunk[i] == pattern[0] && chunk[i + 1] == pattern[1]) {
                    var k = 2
                    while (k < pattern.size && chunk[i + k] == pattern[k]) k++
                    if (k == pattern.size) out += at + i + 1
                }
                i++
            }
            if (at + length >= end) break
            at += length - pattern.size
        }
        return out
    }

    // ---------------------------------------------------------------- deducao

    private const val HARD = -1e9

    private class Table(val host: ByteSource, val start: Long, val count: Int, val stride: Int) {
        /** Linhas amostradas: todas, ou 64 blocos de 256 linhas seguidas (para "crescente" valer entre vizinhas). */
        val sample: IntArray = if (count <= 16384) IntArray(count) { it } else IntArray(16384) {
            val block = it / 256
            (block.toLong() * (count - 256) / 63).toInt() + it % 256
        }
        private val cache = HashMap<Int, Col>()

        fun value(row: Int, at: Int, w: Int): Long {
            val pos = start + row.toLong() * stride + at
            return if (w == 2) host.uint16At(pos).toLong() else host.uint32At(pos)
        }

        fun col(at: Int, w: Int): Col = cache.getOrPut(at * 16 + w) { Col(this, at, w) }

        /** Soma da coluna em todas as linhas (contagens). */
        fun sum(at: Int, w: Int): Long {
            var total = 0L
            val neg = negOf(w)
            for (row in 0 until count) {
                val v = value(row, at, w)
                if (v == neg) return -1
                total += v
            }
            return total
        }
    }

    private fun negOf(w: Int): Long = if (w == 2) 0xFFFFL else 0xFFFFFFFFL

    private class Col(t: Table, val at: Int, val w: Int) {
        val values: LongArray = LongArray(t.sample.size) { t.value(t.sample[it], at, w) }
        val neg: Double
        val dist: Double
        val max: Long
        val nondecr: Double
        val zero: Double
        val impl: Double
        val seq: Double
        private val hi = IntArray(256)
        private val nonNeg: Int

        init {
            val n = values.size
            val negValue = negOf(w)
            val set = HashSet<Long>()
            var negs = 0
            var mx = 0L
            var up = 0
            var pairs = 0
            var zeros = 0
            var implOk = 0
            var seqOk = 0
            var last = -1L
            var lastK = -1
            for ((k, v) in values.withIndex()) {
                if (v == t.sample[k].toLong()) seqOk++
                if (v == negValue) { negs++; continue }
                set += v
                if (v > mx) mx = v
                if (v == 0L) zeros++
                if (v and 2L == 0L || v and 1L != 0L) implOk++
                if (w == 4) hi[(v ushr 24).toInt()]++
                // So entre linhas do mesmo bloco seguido (os nulos no meio sao pulados).
                if (lastK >= 0 && t.sample[k] - t.sample[lastK] == k - lastK) { pairs++; if (v >= last) up++ }
                last = v
                lastK = k
            }
            nonNeg = n - negs
            neg = if (n == 0) 0.0 else negs.toDouble() / n
            dist = if (nonNeg == 0) 0.0 else set.size.toDouble() / nonNeg
            max = mx
            nondecr = if (pairs == 0) 1.0 else up.toDouble() / pairs
            zero = if (nonNeg == 0) 0.0 else zeros.toDouble() / nonNeg
            impl = if (nonNeg == 0) 0.0 else implOk.toDouble() / nonNeg
            seq = if (n == 0) 0.0 else seqOk.toDouble() / n
        }

        fun hiFrac(table: Int): Double = if (nonNeg == 0) 0.0 else hi[table].toDouble() / nonNeg
        fun hiNonZero(): Double = if (nonNeg == 0) 0.0 else (nonNeg - hi[0]).toDouble() / nonNeg
        fun frac(test: (Long) -> Boolean): Double = if (values.isEmpty()) 0.0 else values.count(test).toDouble() / values.size
    }

    private class Spec(val name: String, val width: Int, val score: (Col) -> Double)

    private class Session(val host: ByteSource, val base: Long, val dwords: Int, val banned: Set<Long>) {
        private val sectionIndex = StandoffProfile.DEFAULT.sections.withIndex().associate { it.value.name to it.index }
        private lateinit var header: Header
        private val fields = LinkedHashMap<String, Map<String, Int>>()
        private val roleNode = HashMap<String, Node>()
        private var stringStart = 0L
        private var stringBytes = 0L

        fun solve(): StandoffProfile {
            header = readHeader(host, base, dwords, banned) ?: throw Unsolved("cabecalho sem cadeia de secoes")
            if (header.nodes.size < 20) throw Unsolved("so ${header.nodes.size} secoes na cadeia")
            debug?.invoke("cadeia: " + header.nodes.joinToString { "${it.off}+${it.bytes}${it.counts.keys}" })

            assignStrings()
            for ((elem, role) in listOf(
                82 to "typeDefinitions", 32 to "methods", 36 to "images", 68 to "assemblies",
                24 to "events", 20 to "properties", 14 to "genericParameters", 16 to "genericContainers"
            )) {
                val node = free().filter { elem in it.counts }.maxByOrNull { if (it.sizePos >= 0) 1 else 0 }
                    ?: throw Unsolved("nenhuma secao com registros de $elem bytes ($role)")
                assign(node, role)
            }
            solveTypeDefinitions()
            solveMethods()
            solveThreeInts("fields", 0x04)
            solveThreeInts("parameters", 0x08)
            solveDefaults()
            solveProperties()
            solveEvents()
            solveGenericContainers()
            solveGenericParameters()
            solveImages()
            solveAssemblies()
            solvePairs()
            solveRest()
            return build()
        }

        // ----- secoes

        private fun free(): List<Node> = header.nodes.filter { it.role < 0 }

        private fun assign(node: Node, role: String) {
            node.role = sectionIndex.getValue(role)
            roleNode[role] = node
        }

        private fun node(role: String): Node = roleNode[role] ?: throw Unsolved("secao $role nao identificada")

        private fun table(role: String): Table {
            val n = node(role)
            val elem = StandoffProfile.DEFAULT.sections[sectionIndex.getValue(role)].elem
            return Table(host, base + n.off, (n.bytes / elem).toInt(), elem)
        }

        private fun count(role: String): Long = node(role).let { it.bytes / StandoffProfile.DEFAULT.sections[sectionIndex.getValue(role)].elem }

        /** O blob de strings: a secao com "<Module>" mais perto do inicio (outras podem citar o nome mais adiante). */
        private fun assignStrings() {
            val marker = MODULE_MARKER
            var best: Node? = null
            var bestAt = Int.MAX_VALUE
            for (node in header.nodes) {
                val window = minOf(node.bytes, 1L shl 16).toInt()
                if (window < marker.size) continue
                val bytes = ByteArray(window)
                host.copyOut(base + node.off, bytes, 0, window)
                for (i in 0..minOf(window - marker.size, bestAt - 1)) {
                    var k = 0
                    while (k < marker.size && bytes[i + k] == marker[k]) k++
                    if (k == marker.size) { best = node; bestAt = i; break }
                }
            }
            val node = best ?: throw Unsolved("blob de strings (com <Module>) nao encontrado")
            assign(node, "string")
            stringStart = base + node.off
            stringBytes = node.bytes
            debug?.invoke("strings: +${node.off} ${node.bytes} bytes, <Module> em +$bestAt")
        }

        private fun isNameStart(index: Long): Boolean =
            index in 0 until stringBytes && (index == 0L || host.uint8At(stringStart + index - 1) == 0)

        private val strCache = HashMap<Col, Double>()
        private fun strFrac(c: Col): Double = strCache.getOrPut(c) {
            if (c.w != 4 || c.values.isEmpty()) 0.0 else c.values.count { isNameStart(it) }.toDouble() / c.values.size
        }

        // ----- campos

        private fun token(table: Int): (Col) -> Double = { c -> if (c.w == 4 && c.hiFrac(table) >= 0.99 && c.neg == 0.0) 2.0 else HARD }

        private fun name(extra: (Col) -> Double = { 0.0 }): (Col) -> Double = { c -> if (strFrac(c) >= 0.97) 1.0 + extra(c) else HARD }

        /**
         * Pares inicio/contagem: a soma da contagem e o tamanho da tabela de
         * destino e os intervalos, em ordem de inicio, se emendam sem buracos.
         */
        private fun findPair(
            t: Table,
            used: BooleanArray,
            countW: Int,
            startW: Int,
            targets: List<Pair<Long, String>>,
            approx: Boolean = false
        ): Triple<Int, Int, String>? {
            for (ca in 0..t.stride - countW step 2) {
                if ((ca until ca + countW).any { used[it] }) continue
                val sum = t.sum(ca, countW)
                if (sum <= 0) continue
                for ((total, key) in targets) {
                    val match = if (approx) sum <= total && sum * 100 >= total * 98 else sum == total
                    if (!match) continue
                    for (sa in 0..t.stride - startW step 2) {
                        if ((sa until sa + startW).any { used[it] || it in ca until ca + countW }) continue
                        if (contiguous(t, sa, startW, ca, countW, total)) return Triple(ca, sa, key)
                    }
                }
            }
            return null
        }

        private fun contiguous(t: Table, sa: Int, sw: Int, ca: Int, cw: Int, total: Long): Boolean {
            val keys = LongArray(t.count)
            var n = 0
            val neg = negOf(sw)
            for (row in 0 until t.count) {
                val c = t.value(row, ca, cw)
                if (c == 0L) continue
                val s = t.value(row, sa, sw)
                if (s == neg || s + c > total || c > 0xFFFFF) return false
                keys[n++] = (s shl 20) or c
            }
            if (n == 0) return false
            java.util.Arrays.sort(keys, 0, n)
            var ok = 0
            for (k in 0 until n - 1) {
                val s = keys[k] ushr 20
                val c = keys[k] and 0xFFFFF
                if (keys[k + 1] ushr 20 == s + c) ok++
            }
            return n == 1 || ok * 100 >= (n - 1) * 98
        }

        private fun take(used: BooleanArray, at: Int, w: Int) { for (k in at until at + w) used[k] = true }

        /** Encaixa [specs] no espaco livre: todas as ordens, fica com a de maior pontuacao. */
        private fun place(struct: String, t: Table, used: BooleanArray, specs: List<Spec>): Map<String, Int> {
            val stride = t.stride
            val scores = Array(specs.size) { f ->
                DoubleArray(stride) { at ->
                    val w = specs[f].width
                    if (at + w > stride || at % 2 != 0 || (at until at + w).any { used[it] }) HARD
                    else if (w == 8) {
                        val a = t.col(at, 4)
                        val b = t.col(at + 4, 4)
                        specs[f].score(a) + specs[f].score(b)
                    } else specs[f].score(t.col(at, w))
                }
            }
            val maxScore = DoubleArray(specs.size) { f -> scores[f].maxOrNull() ?: HARD }
            val occupied = used.copyOf()
            val placedAt = IntArray(specs.size) { -1 }
            var best = HARD
            var bestAt: IntArray? = null

            fun dfs(total: Double, remaining: Int) {
                if (remaining == 0) {
                    if (occupied.all { it } && total > best) { best = total; bestAt = placedAt.copyOf() }
                    return
                }
                var bound = total
                for (f in specs.indices) if (placedAt[f] < 0) bound += maxScore[f]
                if (bound <= best) return
                val pos = occupied.indexOfFirst { !it }
                if (pos < 0) return
                val tried = HashSet<String>()
                for (f in specs.indices) {
                    if (placedAt[f] >= 0) continue
                    val w = specs[f].width
                    val s = scores[f][pos]
                    if (s <= HARD / 2) continue
                    if (!tried.add("${specs[f].name}")) continue
                    placedAt[f] = pos
                    for (k in pos until pos + w) occupied[k] = true
                    dfs(total + s, remaining - 1)
                    for (k in pos until pos + w) occupied[k] = false
                    placedAt[f] = -1
                }
            }
            dfs(0.0, specs.size)
            debug?.let { log ->
                for (f in specs.indices) log("$struct.${specs[f].name}: " + scores[f].withIndex().filter { it.value > HARD / 2 }
                    .joinToString { "${it.index}=${"%.3f".format(it.value)}" })
            }
            val result = bestAt ?: throw Unsolved("$struct: nenhuma ordem de campos fecha")
            for (f in specs.indices) take(used, result[f], specs[f].width)
            return specs.indices.associate { specs[it].name to result[it] }
        }

        private fun requireAll(struct: String, map: Map<String, Int>) {
            val expected = StandoffProfile.DEFAULT.fields.getValue(struct).keys
            val missing = expected - map.keys
            if (missing.isNotEmpty()) throw Unsolved("$struct: faltou $missing")
            fields[struct] = expected.associateWith { map.getValue(it) }
        }

        private fun solveTypeDefinitions() {
            val t = table("typeDefinitions")
            val used = BooleanArray(t.stride)
            val map = HashMap<String, Int>()
            fun pair(countName: String, startName: String, targets: List<Pair<Long, String>>): String {
                val hit = findPair(t, used, 2, 4, targets) ?: throw Unsolved("typeDefinitions: par $startName/$countName nao encontrado")
                debug?.invoke("typeDefinitions par $countName@${hit.first} $startName@${hit.second}")
                take(used, hit.first, 2); take(used, hit.second, 4)
                map[countName] = hit.first
                map[startName] = hit.second
                return hit.third
            }
            pair("methodCount", "methodStart", listOf(count("methods") to "methods"))
            pair("propertyCount", "propertyStart", listOf(count("properties") to "properties"))
            pair("eventCount", "eventStart", listOf(count("events") to "events"))
            val fieldNode = pair("fieldCount", "fieldStart", nodesWith(12))
            assign(nodeByKey(fieldNode), "fields")
            val ioNode = pair("interfaceOffsetsCount", "interfaceOffsetsStart", nodesWith(8))
            assign(nodeByKey(ioNode), "interfaceOffsets")
            // As tres tabelas de 4 bytes dos tipos; o conteudo diz qual e qual.
            val typeCount = t.count.toLong()
            repeat(3) {
                val hit = findPair(t, used, 2, 4, nodesWith(4)) ?: throw Unsolved("typeDefinitions: faltam tabelas de 4 bytes dos tipos")
                debug?.invoke("typeDefinitions par 4 bytes count@${hit.first} start@${hit.second}")
                val n = nodeByKey(hit.third)
                val values = Table(host, base + n.off, (n.bytes / 4).toInt(), 4).col(0, 4)
                val role = when {
                    values.hiNonZero() > 0.5 -> "vtableMethods"
                    values.dist > 0.99 && values.max < typeCount -> "nestedTypes"
                    else -> "interfaces"
                }
                if (role in roleNode) throw Unsolved("typeDefinitions: duas tabelas parecem $role")
                assign(n, role)
                val prefix = when (role) { "vtableMethods" -> "vtable"; "nestedTypes" -> "nested"; else -> "interfaces" }
                take(used, hit.first, 2); take(used, hit.second, 4)
                map["${prefix}Count"] = hit.first
                map["${prefix}Start"] = hit.second
            }
            val containers = count("genericContainers")
            map += place("typeDefinitions", t, used, listOf(
                Spec("token", 4, token(0x02)),
                Spec("name", 4, name { it.dist }),
                Spec("namespace", 4, name { 1 - it.dist }),
                Spec("byval", 4) { c -> if (c.neg < 0.01) c.dist else 0.0 },
                Spec("declaring", 4) { c -> if (c.hiFrac(0) > 0.99) c.neg else 0.0 },
                Spec("parent", 4) { c -> if (c.neg > 0 && c.neg < 0.5) 1 - c.dist else 0.3 * (1 - c.dist) },
                Spec("flags", 4) { c -> if (c.neg == 0.0 && c.impl < 0.999) 1 - c.dist else 0.0 },
                Spec("bitfield", 4) { c -> if (c.neg == 0.0 && c.impl >= 0.999) 1.0 else 0.0 },
                Spec("genericContainer", 2) { c -> idx16(c, containers) }
            ))
            requireAll("typeDefinitions", map)
        }

        /** Indice de 2 bytes que quase sempre e nulo (0xFFFF) e, quando nao, unico e abaixo de [limit]. */
        private fun idx16(c: Col, limit: Long): Double =
            if (c.neg >= 0.3 && (c.neg == 1.0 || (c.dist >= 0.9 && c.max < limit))) 1.0 else HARD

        private fun nodesWith(elem: Int): List<Pair<Long, String>> =
            free().filter { elem in it.counts }.map { it.bytes / elem to "node:${it.off}" }

        private fun nodeByKey(key: String): Node = header.nodes.first { "node:${it.off}" == key }

        private fun solveMethods() {
            val t = table("methods")
            val used = BooleanArray(t.stride)
            val map = HashMap<String, Int>()
            val hit = findPair(t, used, 2, 4, nodesWith(12)) ?: throw Unsolved("methods: par de parametros nao encontrado")
            assign(nodeByKey(hit.third), "parameters")
            take(used, hit.first, 2); take(used, hit.second, 4)
            map["parameterCount"] = hit.first
            map["parameterStart"] = hit.second
            val types = count("typeDefinitions")
            val containers = count("genericContainers")
            map += place("methods", t, used, listOf(
                Spec("token", 4, token(0x06)),
                Spec("returnParameterToken", 4, token(0x08)),
                Spec("name", 4, name()),
                Spec("returnType", 4) { c -> if (c.neg == 0.0 && c.hiFrac(0) > 0.99) 0.5 else 0.0 },
                Spec("declaringType", 2) { c -> if (c.neg == 0.0 && c.max < types && c.nondecr >= 0.95) 1 + c.nondecr else HARD },
                Spec("genericContainer", 2) { c -> idx16(c, containers) },
                Spec("slot", 2) { c -> c.neg * (1 - c.dist) },
                Spec("iflags", 2) { c -> if (c.neg == 0.0) c.zero else 0.0 },
                Spec("flags", 2) { c -> if (c.neg == 0.0) (1 - c.zero) * (1 - c.dist) else 0.0 }
            ))
            requireAll("methods", map)
        }

        private fun solveThreeInts(role: String, table: Int) {
            val t = table(role)
            val map = place(role, t, BooleanArray(t.stride), listOf(
                Spec("token", 4, token(table)),
                Spec("name", 4, name()),
                Spec("type", 4) { c -> if (c.neg == 0.0) 0.5 else 0.0 }
            ))
            requireAll(role, map)
        }

        /** Tipo de cada linha de fields/parameters, para conferir as referencias. */
        private fun typesOf(role: String): (Long) -> Long {
            val t = table(role)
            val at = fields.getValue(role).getValue("type")
            return { index -> if (index in 0 until t.count) t.value(index.toInt(), at, 4) else -1L }
        }

        private fun solveDefaults() {
            val fieldCount = count("fields")
            val paramCount = count("parameters")
            val fieldType = typesOf("fields")
            val paramType = typesOf("parameters")
            val candidates = free().filter { 12 in it.counts }
            if (candidates.size < 3) throw Unsolved("faltam tabelas de 12 bytes (valores padrao e marshaling)")
            val roles = listOf("fieldDefaultValues", "parameterDefaultValues", "fieldMarshaledSizes")
            // Para cada tabela e papel: melhor ordem (indice, tipo, terceiro) e sua nota.
            class Fit(val score: Double, val order: IntArray)
            fun fit(node: Node, role: String): Fit {
                val t = Table(host, base + node.off, (node.bytes / 12).toInt(), 12)
                var best = Fit(HARD, intArrayOf(0, 4, 8))
                for (perm in PERMS3) {
                    val idx = t.col(perm[0], 4)
                    val type = t.col(perm[1], 4)
                    val third = t.col(perm[2], 4)
                    val limit = if (role == "parameterDefaultValues") paramCount else fieldCount
                    if (idx.neg > 0 || idx.max >= limit || idx.nondecr < 0.98 || type.neg > 0) continue
                    val ref = if (role == "parameterDefaultValues") paramType else fieldType
                    var cross = 0
                    for ((k, row) in t.sample.withIndex()) if (ref(idx.values[k]) == t.value(row, perm[1], 4)) cross++
                    val crossFrac = if (t.sample.isEmpty()) 0.0 else cross.toDouble() / t.sample.size
                    val thirdScore = when (role) {
                        "fieldMarshaledSizes" -> if (third.dist < 0.1 && third.max < 0x100) 1.0 else 0.0
                        else -> if (third.dist > 0.9) 1.0 else 0.0
                    }
                    // Indices de tipo sao grandes; tamanhos e offsets pequenos ficam no terceiro.
                    val score = crossFrac + thirdScore + (1 - type.dist) + if (type.max >= 0x100) 0.5 else 0.0
                    if (score > best.score) best = Fit(score, perm)
                }
                return best
            }
            var bestTotal = HARD
            var bestPlan: List<Pair<Node, Fit>>? = null
            for (a in candidates) for (b in candidates) for (c in candidates) {
                if (a === b || b === c || a === c) continue
                val plan = listOf(a to fit(a, roles[0]), b to fit(b, roles[1]), c to fit(c, roles[2]))
                val total = plan.sumOf { it.second.score }
                if (total > bestTotal) { bestTotal = total; bestPlan = plan }
            }
            val plan = bestPlan?.takeIf { bestTotal > 0 } ?: throw Unsolved("valores padrao: nenhuma combinacao fecha")
            val names = mapOf(
                "fieldDefaultValues" to listOf("field", "type", "data"),
                "parameterDefaultValues" to listOf("parameter", "type", "data"),
                "fieldMarshaledSizes" to listOf("field", "type", "size")
            )
            for ((i, entry) in plan.withIndex()) {
                val role = roles[i]
                assign(entry.first, role)
                val order = entry.second.order
                requireAll(role, names.getValue(role).withIndex().associate { it.value to order[it.index] })
            }
        }

        private fun solveProperties() {
            val t = table("properties")
            val map = place("properties", t, BooleanArray(t.stride), listOf(
                Spec("token", 4, token(0x17)),
                Spec("name", 4, name()),
                Spec("get", 4) { c -> if (c.max < 0x10000) (1 - c.neg) * (1 - c.zero) else 0.0 },
                Spec("set", 4) { c -> if (c.max < 0x10000) c.neg else 0.0 },
                Spec("attrs", 4) { c -> c.zero * (1 - c.neg) }
            ))
            requireAll("properties", map)
        }

        private fun solveEvents() {
            val t = table("events")
            if (t.count == 0) {
                requireAll("events", StandoffProfile.DEFAULT.fields.getValue("events"))
                return
            }
            val map = place("events", t, BooleanArray(t.stride), listOf(
                Spec("token", 4, token(0x14)),
                Spec("name", 4, name()),
                Spec("type", 4) { c -> if (c.neg == 0.0 && c.max >= 0x1000) 1.0 else 0.2 },
                Spec("add", 4) { c -> if (c.neg == 0.0 && c.max < 0x10000) 1.0 else 0.0 },
                Spec("remove", 4) { c -> if (c.neg == 0.0 && c.max < 0x10000) 1.0 else 0.0 },
                Spec("raise", 4) { c -> c.neg }
            )).toMutableMap()
            // remove costuma ser add + 1.
            val add = map.getValue("add")
            val remove = map.getValue("remove")
            var forward = 0
            var backward = 0
            for (row in 0 until t.count) {
                val a = t.value(row, add, 4)
                val r = t.value(row, remove, 4)
                if (r == a + 1) forward++
                if (a == r + 1) backward++
            }
            if (backward > forward) { map["add"] = remove; map["remove"] = add }
            requireAll("events", map)
        }

        private fun solveGenericContainers() {
            val t = table("genericContainers")
            val used = BooleanArray(t.stride)
            val map = HashMap<String, Int>()
            val hit = findPair(t, used, 4, 4, listOf(count("genericParameters") to "gp"))
                ?: throw Unsolved("genericContainers: par de parametros nao encontrado")
            take(used, hit.first, 4); take(used, hit.second, 4)
            map["argc"] = hit.first
            map["parameterStart"] = hit.second
            map += place("genericContainers", t, used, listOf(
                Spec("owner", 4) { c -> if (c.neg == 0.0) c.dist else HARD },
                Spec("isMethod", 4) { c -> if (c.neg == 0.0 && c.max <= 1) 1.0 else 0.0 }
            ))
            requireAll("genericContainers", map)
        }

        private fun solveGenericParameters() {
            val t = table("genericParameters")
            val used = BooleanArray(t.stride)
            val map = HashMap<String, Int>()
            val hit = findPair(t, used, 2, 2, nodesWith(4)) ?: throw Unsolved("genericParameters: par de restricoes nao encontrado")
            assign(nodeByKey(hit.third), "genericParameterConstraints")
            take(used, hit.first, 2); take(used, hit.second, 2)
            map["constraintsCount"] = hit.first
            map["constraintsStart"] = hit.second
            val containers = count("genericContainers")
            map += place("genericParameters", t, used, listOf(
                Spec("name", 4, name()),
                Spec("owner", 2) { c -> if (c.neg == 0.0 && c.max < containers && c.nondecr >= 0.98) 1 + c.dist else HARD },
                Spec("num", 2) { c -> if (c.neg == 0.0) 0.5 else 0.0 },
                Spec("flags", 2) { c -> if (c.neg == 0.0) 0.5 else 0.0 }
            ))
            // num conta 0, 1, 2... dentro do mesmo dono.
            val owner = map.getValue("owner")
            fun counting(at: Int): Int {
                var ok = 0
                for (row in 1 until t.count) {
                    if (t.value(row, owner, 2) == t.value(row - 1, owner, 2) && t.value(row, at, 2) == t.value(row - 1, at, 2) + 1) ok++
                }
                return ok
            }
            val num = map.getValue("num")
            val flags = map.getValue("flags")
            if (counting(flags) > counting(num)) { map["num"] = flags; map["flags"] = num }
            requireAll("genericParameters", map)
        }

        private fun solveImages() {
            val t = table("images")
            val used = BooleanArray(t.stride)
            val map = HashMap<String, Int>()
            val types = findPair(t, used, 4, 2, listOf(count("typeDefinitions") to "types"))
                ?: throw Unsolved("images: par de tipos nao encontrado")
            take(used, types.first, 4); take(used, types.second, 2)
            map["typeCount"] = types.first
            map["typeStart"] = types.second
            val ca = findPair(t, used, 4, 4, nodesWith(8), approx = true) ?: throw Unsolved("images: par de atributos nao encontrado")
            assign(nodeByKey(ca.third), "attributeDataRange")
            take(used, ca.first, 4); take(used, ca.second, 4)
            map["caCount"] = ca.first
            map["caStart"] = ca.second
            val exported = findPair(t, used, 4, 2, nodesWith(4))
            if (exported != null) {
                assign(nodeByKey(exported.third), "exportedTypeDefinitions")
                take(used, exported.first, 4); take(used, exported.second, 2)
                map["exportedTypeCount"] = exported.first
                map["exportedTypeStart"] = exported.second
            }
            val specs = mutableListOf(
                Spec("name", 4, name { it.dist }),
                Spec("assembly", 4) { c -> c.seq },
                Spec("token", 4) { c -> if (c.neg == 0.0 && c.max <= 1) 1.0 else 0.0 },
                Spec("entryPoint", 4) { c -> c.neg }
            )
            if (exported == null) {
                specs += Spec("exportedTypeCount", 4) { c -> if (c.neg == 0.0) c.zero else 0.0 }
                specs += Spec("exportedTypeStart", 2) { c -> c.neg }
            }
            map += place("images", t, used, specs)
            requireAll("images", map)
        }

        private fun solveAssemblies() {
            val t = table("assemblies")
            val used = BooleanArray(t.stride)
            val map = HashMap<String, Int>()
            val refs = findPair(t, used, 4, 4, nodesWith(4)) ?: throw Unsolved("assemblies: par de referencias nao encontrado")
            assign(nodeByKey(refs.third), "referencedAssemblies")
            take(used, refs.first, 4); take(used, refs.second, 4)
            map["refCount"] = refs.first
            map["refStart"] = refs.second
            // O nome da assembly e o da imagem sem a extensao.
            val images = table("images")
            val imageName = fields.getValue("images").getValue("name")
            val imageNames = (0 until images.count).map { readString(images.value(it, imageName, 4)) }
            val nameMatch = HashMap<Int, Double>()
            // Linha a linha: a assembly i e a da imagem i.
            fun matches(c: Col): Double = nameMatch.getOrPut(c.at) {
                if (c.values.isEmpty()) 0.0
                else c.values.withIndex().count { (k, v) ->
                    val image = imageNames.getOrNull(t.sample[k]) ?: return@count false
                    isNameStart(v) && readString(v).let { image == "$it.dll" || image == "$it.exe" || image == it }
                }.toDouble() / c.values.size
            }
            map += place("assemblies", t, used, listOf(
                Spec("token", 4, token(0x20)),
                Spec("image", 4) { c -> 2 * c.seq },
                Spec("name", 4, name { 2 * matches(it) }),
                Spec("publicKey", 4, name { it.dist * (1 - matches(it)) }),
                Spec("culture", 4, name { 0.5 * (1 - it.dist) }),
                Spec("hashAlg", 4) { c -> c.frac { it == 0x8004L } },
                Spec("hashLen", 4) { c -> 0.2 * c.zero },
                Spec("flags", 4) { c -> if (c.max <= 1) 0.3 else 0.0 },
                Spec("major", 4) { c -> if (c.max < 0x10000) 0.1 else 0.0 },
                Spec("minor", 4) { c -> if (c.max < 0x10000) 0.1 else 0.0 },
                Spec("build", 4) { c -> if (c.max < 0x10000) 0.1 else 0.0 },
                Spec("revision", 4) { c -> if (c.max < 0x10000) 0.1 else 0.0 },
                Spec("publicKeyToken", 8) { c -> 0.5 * c.hiNonZero() },
                // 4 bytes que o v31 nao tem; ficam de fora do perfil.
                Spec("unknown", 4) { 0.0 }
            ))
            requireAll("assemblies", map)
        }

        private fun readString(index: Long): String {
            if (!isNameStart(index)) return ""
            val sb = StringBuilder()
            var at = stringStart + index
            val end = stringStart + stringBytes
            while (at < end && sb.length < 256) {
                val b = host.uint8At(at++)
                if (b == 0) break
                sb.append(b.toChar())
            }
            return sb.toString()
        }

        /** Tabelas de 8 bytes que sobraram: chamadas virtuais nao resolvidas e referencias a campos. */
        private fun solvePairs() {
            val eights = free().filter { 8 in it.counts }
            for (n in eights) {
                val t = Table(host, base + n.off, (n.bytes / 8).toInt(), 8)
                val hit = findPair(t, BooleanArray(8), 4, 4, nodesWith(4)) ?: continue
                assign(n, "unresolvedVirtualCallParameterRanges")
                assign(nodeByKey(hit.third), "unresolvedVirtualCallParameterTypes")
                fields["unresolvedVirtualCallParameterRanges"] = mapOf("start" to hit.second, "length" to hit.first)
                break
            }
            if ("unresolvedVirtualCallParameterRanges" !in roleNode) throw Unsolved("chamadas virtuais nao resolvidas nao identificadas")
            val refs = free().filter { 8 in it.counts }
            if (refs.size != 1) throw Unsolved("esperava 1 tabela de referencias a campos, sobraram ${refs.size}")
            assign(refs[0], "fieldRefs")
            fun twoFields(role: String, specs: List<Spec>) {
                val t = table(role)
                fields[role] = if (t.count == 0) StandoffProfile.DEFAULT.fields.getValue(role)
                else place(role, t, BooleanArray(8), specs)
            }
            twoFields("fieldRefs", listOf(
                Spec("type", 4) { c -> c.nondecr },
                Spec("field", 4) { c -> if (c.max < 0x10000) 1.0 else 0.0 }
            ))
            twoFields("interfaceOffsets", listOf(
                Spec("type", 4) { c -> 0.5 },
                Spec("offset", 4) { c -> if (c.max < 0x10000) 1.0 else 0.0 }
            ))
            twoFields("attributeDataRange", listOf(
                Spec("token", 4) { c -> if (c.hiNonZero() >= 0.99) 2.0 else HARD },
                Spec("offset", 4) { c -> c.nondecr }
            ))
        }

        /** O que sobra: as string literals (4 bytes, crescentes) e os blobs, pelo maior offset que cada um precisa cobrir. */
        private fun solveRest() {
            val literals = free().filter { 4 in it.counts }.filter { n ->
                val c = Table(host, base + n.off, (n.bytes / 4).toInt(), 4).col(0, 4)
                c.nondecr >= 0.999 && c.neg == 0.0
            }
            if (literals.size != 1) throw Unsolved("string literals: ${literals.size} candidatas")
            assign(literals[0], "stringLiteral")
            val blobs = free().toMutableList()
            fun lastValue(role: String, field: String?, elem: Int): Long {
                val n = node(role)
                val rows = (n.bytes / elem).toInt()
                val at = if (field == null) 0 else fields.getValue(role).getValue(field)
                var mx = 0L
                for (row in 0 until rows) {
                    val v = host.uint32At(base + n.off + row.toLong() * elem + at)
                    if (v != 0xFFFFFFFFL && v > mx) mx = v
                }
                return mx
            }
            val defaults = maxOf(lastValue("fieldDefaultValues", "data", 12), lastValue("parameterDefaultValues", "data", 12))
            val sized = listOf("attributeData" to lastValue("attributeDataRange", "offset", 8), "fieldAndParameterDefaultValueData" to defaults)
            // Do maior para o menor: cada um fica com o menor blob que o cobre.
            for ((role, need) in sized.sortedByDescending { it.second }) {
                val n = blobs.filter { it.bytes >= need }.minByOrNull { it.bytes - need }
                    ?: throw Unsolved("$role: nenhum blob cobre o offset $need")
                blobs -= n
                assign(n, role)
            }
            // As literals nao tem tamanho no cabecalho: vao ate a proxima secao
            // identificada (um valor solto no cabecalho pode ter partido o trecho).
            val need = lastValue("stringLiteral", null, 4)
            val starts = header.nodes.filter { it.role >= 0 }.map { it.off }
            fun extent(b: Node) = (starts.filter { it > b.off }.minOrNull() ?: (b.off + b.bytes)) - b.off
            val n = blobs.filter { extent(it) >= need }.minByOrNull { extent(it) - need }
                ?: throw Unsolved("stringLiteralData: nenhum blob cobre o offset $need")
            assign(n, "stringLiteralData")
        }

        private fun build(): StandoffProfile {
            val d = header.dwords
            val sections = StandoffProfile.DEFAULT.sections.map { def ->
                val n = roleNode[def.name] ?: return@map StandoffProfile.Section(def.name, -1, -1, -1, def.elem)
                val off = d.indices.first { d[it] == n.off } * 4
                val count = if (def.elem > 0) n.counts[def.elem]?.times(4) ?: -1 else -1
                val size = if (n.sizePos >= 0) n.sizePos * 4 else -1
                if (def.elem > 0 && count < 0) throw Unsolved("${def.name}: sem contagem no cabecalho")
                StandoffProfile.Section(def.name, off, count, size, def.elem)
            }
            val anchor = d.indices.first { d[it] == header.headerSize } * 4
            val profile = StandoffProfile(
                "deduzido-0x${base.toString(16)}", header.headerSize.toInt(), anchor, sections,
                StandoffProfile.DEFAULT.fields.keys.associateWith { fields[it] ?: throw Unsolved("campos de $it nao deduzidos") }
            )
            return profile
        }
    }

    private val PERMS3 = listOf(
        intArrayOf(0, 4, 8), intArrayOf(0, 8, 4), intArrayOf(4, 0, 8),
        intArrayOf(4, 8, 0), intArrayOf(8, 0, 4), intArrayOf(8, 4, 0)
    )
}
