package com.dhg0x.il2cpp.standoff

import com.dhg0x.il2cpp.io.ByteSource
import java.io.Writer

/**
 * Relatorio para montar um perfil novo quando o embaralhamento muda: acha
 * cabecalhos candidatos (95 dwords com muitos offsets plausiveis), lista os
 * dwords, os intervalos entre offsets que casam com algum tamanho do proprio
 * cabecalho e amostras de cada secao candidata.
 */
object StandoffDiagnostics {

    fun write(host: ByteSource, from: Long, until: Long, out: Writer, headerDwords: Int = 95) {
        out.write("# il2cppdumper - diagnostico do metadata do Standoff 2\n")
        out.write("# Nenhum perfil conhecido validou. Mande este arquivo para montar o perfil novo.\n\n")
        val candidates = candidates(host, from, until, headerDwords).take(3)
        if (candidates.isEmpty()) {
            out.write("Nenhum cabecalho candidato no intervalo 0x${from.toString(16)}..0x${until.toString(16)}.\n")
            return
        }
        for ((base, score) in candidates) {
            out.write("== candidato em +0x${base.toString(16)} (score $score)\n")
            val dwords = LongArray(headerDwords) { host.uint32At(base + 4L * it) }
            for (i in dwords.indices) {
                out.write(String.format("  +0x%03X  0x%08X  %d\n", i * 4, dwords[i], dwords[i]))
            }
            val headerSize = 4L * headerDwords
            val limit = minOf(host.size - base, 0x8000000L)
            val offsets = dwords.filter { it in headerSize until limit && it % 2 == 0L }.distinct().sorted()
            val values = dwords.toSet()
            out.write("\n  offsets candidatos e intervalo ate o proximo (= tamanho se aparecer no cabecalho):\n")
            for ((index, offset) in offsets.withIndex()) {
                val next = offsets.getOrNull(index + 1) ?: continue
                val gap = next - offset
                val matches = listOf(gap, gap - 1, gap - 2, gap - 3).firstOrNull { it in values }
                val divisors = dwords.filter { it in 1..gap && gap % it == 0L && gap / it in 1..128 }.map { "${it}x${gap / it}" }
                out.write(String.format("  0x%08X  gap 0x%X%s  %s\n", offset, gap,
                    if (matches != null) "  (tamanho no cabecalho)" else "", divisors.take(4).joinToString(" ")))
                val sample = ByteArray(48)
                host.copyOut(base + offset, sample, 0, sample.size)
                out.write("              " + sample.joinToString(" ") { String.format("%02x", it) } + "\n")
            }
            out.write("\n")
        }
    }

    /**
     * Quantos offsets o do cabecalho tem um tamanho s, tambem no cabecalho, com
     * o + s (alinhado a 4) igual a outro offset: as secoes ficam coladas umas nas
     * outras. Uma tabela ordenada qualquer (que tambem pode comecar com o tamanho
     * do cabecalho) nao fecha essa conta e fica de fora.
     */
    private fun chainScore(dwords: LongArray, headerSize: Long, limit: Long): Int {
        val sorted = dwords.toList().zipWithNext().count { (a, b) -> b >= a }
        if (sorted > dwords.size * 8 / 10) return 0
        val offsets = dwords.filter { it in headerSize until limit }.toHashSet()
        val sizes = dwords.filter { it in 4 until limit }.toHashSet()
        var score = 0
        for (o in offsets) {
            if (sizes.any { s -> (o + s + 3 and 3L.inv()) in offsets }) score++
        }
        return score
    }

    /** Bases cujo cabecalho parece uma cadeia de secoes coladas. */
    private fun candidates(host: ByteSource, from: Long, until: Long, headerDwords: Int): List<Pair<Long, Int>> {
        val headerSize = 4L * headerDwords
        val hits = ArrayList<Pair<Long, Int>>()
        var at = from and 3L.inv()
        while (at + headerSize < until) {
            // A primeira secao comeca logo apos o cabecalho: algum dword vale headerSize.
            if (host.uint32At(at) == headerSize) {
                for (k in 0 until headerDwords) {
                    val base = at - 4L * k
                    if (base < from) break
                    val score = chainScore(LongArray(headerDwords) { host.uint32At(base + 4L * it) }, headerSize, minOf(host.size - base, 0x8000000L))
                    if (score >= 8) hits += base to score
                }
            }
            at += 4
        }
        return hits.sortedByDescending { it.second }.distinctBy { it.first }
    }
}
