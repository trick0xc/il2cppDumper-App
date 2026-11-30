package com.dhg0x.il2cpp.unreal

import com.dhg0x.il2cpp.elf.ElfImage
import com.dhg0x.il2cpp.io.ByteSource

/**
 * Acesso por endereco virtual a uma lib Unreal (libUE4.so) com as relocacoes
 * aplicadas, e um executor ARM64 minimo para ler os argumentos que o codigo
 * gerado pelo UnrealHeaderTool passa adiante.
 */
class UnrealImage(val elf: ElfImage) {

    private val source: ByteSource = elf.source

    private val text = elf.sectionNamed(".text")?.let { it.addr until it.addr + it.size }
        ?: elf.segments.filter { it.type == 1 && (it.flags and 1) != 0 }.let { s -> s.minOf { it.vaddr } until s.maxOf { it.vaddr + it.memSize } }
    private val rodata = elf.sectionNamed(".rodata")?.let { it.addr until it.addr + it.size } ?: LongRange.EMPTY

    /** Segmentos gravaveis carregados (onde ficam as tabelas de reflexao). */
    val dataRanges: List<LongRange> = elf.segments
        .filter { it.type == 1 && (it.flags and 2) != 0 && it.fileSize > 0 }
        .map { it.vaddr until it.vaddr + it.fileSize }

    fun isCode(va: Long): Boolean = va in text
    fun isRodata(va: Long): Boolean = va in rodata
    fun isData(va: Long): Boolean = dataRanges.any { va in it }
    fun isMapped(va: Long): Boolean = elf.mapVaToOffset(va) >= 0L

    private fun at(va: Long, length: Int): Long {
        val offset = elf.mapVaToOffset(va)
        return if (offset < 0L || offset + length > source.size) -1L else offset
    }

    fun q(va: Long): Long = at(va, 8).let { if (it < 0) 0L else source.int64At(it) }
    fun d(va: Long): Int = at(va, 4).let { if (it < 0) 0 else source.int32At(it) }
    fun u16(va: Long): Int = at(va, 2).let { if (it < 0) 0 else source.uint16At(it) }
    fun u8(va: Long): Int = at(va, 1).let { if (it < 0) 0 else source.uint8At(it) }

    /** String UTF-8 terminada em zero, ou null se nao parece um identificador/texto. */
    fun cstr(va: Long, limit: Int = 256): String? {
        val offset = at(va, 1)
        if (offset < 0) return null
        val bytes = ByteArray(minOf(limit.toLong(), source.size - offset).toInt())
        source.copyOut(offset, bytes, 0, bytes.size)
        val end = bytes.indexOf(0)
        if (end < 0) return null
        return String(bytes, 0, end, Charsets.UTF_8)
    }

    /** String UTF-16 (TCHAR do Android) terminada em zero. */
    fun wstr(va: Long, limit: Int = 256): String? {
        val sb = StringBuilder()
        var p = va
        while (sb.length < limit) {
            if (at(p, 2) < 0) return null
            val c = u16(p)
            if (c == 0) return sb.toString()
            sb.append(c.toChar())
            p += 2
        }
        return null
    }

    fun isIdentifier(text: String?): Boolean =
        !text.isNullOrEmpty() && text.length < 200 && text.all { it.isLetterOrDigit() || it in "_ " }

    /** O que um trecho de codigo deixou nos registradores e na pilha ao chegar num BL. */
    class CallState(val target: Long, val regs: LongArray, val stack: Map<Int, Long>) {
        fun x(n: Int): Long = regs[n]
    }

    /**
     * Executa o codigo a partir de [start] em linha reta (ignorando desvios
     * condicionais, seguindo B incondicional) ate o [nth] BL, e devolve os
     * argumentos. So entende o que o codigo de reflexao usa: ADRP, ADD/SUB imm,
     * MOVZ/MOVK/MOVN, MOV reg, ORR imm, LDR imm, STR/STP no SP.
     */
    fun runToCall(start: Long, nth: Int = 1, maxInstructions: Int = 400): CallState? {
        val regs = LongArray(32)
        val known = BooleanArray(32)
        val stack = HashMap<Int, Long>()
        var pc = start
        var calls = 0
        var steps = 0
        while (steps++ < maxInstructions && isCode(pc)) {
            val w = d(pc)
            when {
                // B (incondicional): segue
                (w and 0xFC000000.toInt()) == 0x14000000 -> {
                    pc += signExtend(w and 0x3FFFFFF, 26) * 4
                    continue
                }
                // BL
                (w and 0xFC000000.toInt()) == 0x94000000.toInt() -> {
                    calls++
                    val target = pc + signExtend(w and 0x3FFFFFF, 26) * 4
                    if (calls == nth) return CallState(target, regs.copyOf(), stack.toMap())
                    // Depois de uma chamada x0-x18 nao valem mais.
                    for (r in 0..18) { known[r] = false; regs[r] = 0 }
                }
                // RET
                w == 0xD65F03C0.toInt() -> return null
                // ADRP
                (w and 0x9F000000.toInt()) == 0x90000000.toInt() -> {
                    val rd = w and 31
                    val imm = ((w ushr 29) and 3).toLong() or (((w ushr 5) and 0x7FFFF).toLong() shl 2)
                    regs[rd] = (pc and 0xFFF.inv().toLong()) + (signExtend(imm.toInt(), 21) shl 12)
                    known[rd] = true
                }
                // ADD/SUB imm (64 e 32)
                (w and 0x1F000000) == 0x11000000 -> {
                    val sub = (w ushr 30) and 1
                    val shift = (w ushr 22) and 1
                    var imm = ((w ushr 10) and 0xFFF).toLong()
                    if (shift == 1) imm = imm shl 12
                    val rn = (w ushr 5) and 31
                    val rd = w and 31
                    if (rn != 31 && rd != 31) {
                        regs[rd] = if (sub == 1) regs[rn] - imm else regs[rn] + imm
                        known[rd] = known[rn]
                    }
                }
                // MOVZ / MOVN / MOVK
                (w and 0x1F800000) == 0x12800000 -> {
                    val opc = (w ushr 29) and 3
                    val is64 = (w ushr 31) == 1
                    val hw = (w ushr 21) and 3
                    val imm = ((w ushr 5) and 0xFFFF).toLong() shl (16 * hw)
                    val rd = w and 31
                    when (opc) {
                        0 -> regs[rd] = imm.inv().let { if (is64) it else it and 0xFFFFFFFFL } // MOVN
                        2 -> regs[rd] = imm // MOVZ
                        3 -> regs[rd] = (regs[rd] and (0xFFFFL shl (16 * hw)).inv()) or imm // MOVK
                    }
                    known[rd] = true
                }
                // ORR imm (orr wd, wzr, #imm)
                (w and 0x1F800000) == 0x12000000 && ((w ushr 29) and 3) == 1 -> {
                    val rn = (w ushr 5) and 31
                    val rd = w and 31
                    val is64 = (w ushr 31) == 1
                    val n = (w ushr 22) and 1
                    val mask = decodeBitMask(n, (w ushr 10) and 0x3F, (w ushr 16) and 0x3F, if (is64) 64 else 32)
                    if (rn == 31 && mask != null) { regs[rd] = mask; known[rd] = true }
                }
                // MOV reg (ORR shifted register com xzr)
                (w and 0x7FE0FFE0) == 0x2A0003E0 -> {
                    val rm = (w ushr 16) and 31
                    val rd = w and 31
                    regs[rd] = if (rm == 31) 0 else regs[rm]
                    known[rd] = rm == 31 || known[rm]
                }
                // LDR Xt, [Xn, #imm] (64 bits, offset sem sinal)
                (w and 0xFFC00000.toInt()) == 0xF9400000.toInt() -> {
                    val rn = (w ushr 5) and 31
                    val rd = w and 31
                    if (rn != 31 && known[rn]) {
                        regs[rd] = q(regs[rn] + ((w ushr 10) and 0xFFF) * 8L)
                        known[rd] = true
                    } else {
                        known[rd] = false
                    }
                }
                // STR Xt, [SP, #imm]
                (w and 0xFFC003E0.toInt()) == 0xF90003E0.toInt() -> {
                    stack[((w ushr 10) and 0xFFF) * 8] = regs[w and 31]
                }
                // STP Xt1, Xt2, [SP, #imm] (offset assinado, sem writeback)
                (w and 0xFFC003E0.toInt()) == 0xA90003E0.toInt() -> {
                    val imm = signExtend((w ushr 15) and 0x7F, 7) * 8
                    stack[imm.toInt()] = regs[w and 31]
                    stack[imm.toInt() + 8] = regs[(w ushr 10) and 31]
                }
            }
            pc += 4
        }
        return null
    }

    /**
     * Para um SetBit de propriedade bool (`obj->bX = true`): o offset do byte e a
     * mascara. O compilador grava o bit de varios jeitos (LDRB/ORR/STRB, LDR W com
     * pre-indice e ORR de um bit alto, MOV #1/STRB para bool inteiro); segue a
     * base em x0, o tamanho de cada carga e a mascara do ORR.
     */
    fun boolBit(function: Long): Pair<Int, Int>? {
        var pc = function
        var base = 0L // quanto x0 ja andou
        val loadOffset = LongArray(32) { -1L }
        val constant = LongArray(32) { -1L }
        var steps = 0
        while (steps++ < 24 && isCode(pc)) {
            val w = d(pc)
            val rt = w and 31
            val rn = (w ushr 5) and 31
            when {
                (w and 0xFC000000.toInt()) == 0x14000000 -> { pc += signExtend(w and 0x3FFFFFF, 26) * 4; continue }
                w == 0xD65F03C0.toInt() -> return null
                // LDR/LDRB/LDRH (offset sem sinal)
                (w and 0x3FC00000) == 0x39400000 -> {
                    val size = 1 shl ((w ushr 30) and 3)
                    if (rn == 0) loadOffset[rt] = base + ((w ushr 10) and 0xFFF) * size.toLong()
                }
                // LDR/LDRB/LDRH com pre/pos-indice
                (w and 0x3FE00400) == 0x38400400 -> {
                    val imm = signExtend((w ushr 12) and 0x1FF, 9)
                    val pre = ((w ushr 11) and 1) == 1
                    if (rn == 0) {
                        if (pre) base += imm
                        loadOffset[rt] = base
                        if (!pre) base += imm
                    }
                }
                // ADD x0, x0, #imm
                (w and 0xFF800000.toInt()) == 0x91000000.toInt() && rn == 0 && rt == 0 -> {
                    var imm = ((w ushr 10) and 0xFFF).toLong()
                    if (((w ushr 22) and 1) == 1) imm = imm shl 12
                    base += imm
                }
                // ORR imm (32 ou 64)
                (w and 0x7F800000) == 0x32000000 -> {
                    val is64 = (w ushr 31) == 1
                    val mask = decodeBitMask((w ushr 22) and 1, (w ushr 10) and 0x3F, (w ushr 16) and 0x3F, if (is64) 64 else 32)
                        ?: return null
                    val from = loadOffset[rn]
                    if (rn != 31 && from >= 0) {
                        val bit = java.lang.Long.numberOfTrailingZeros(mask)
                        return (from + bit / 8).toInt() to (1 shl (bit % 8))
                    }
                    if (rn == 31) constant[rt] = mask
                }
                // MOVZ w
                (w and 0xFF800000.toInt()) == 0x52800000 -> constant[rt] = ((w ushr 5) and 0xFFFF).toLong()
                // STRB wt, [x0, #imm] de uma constante: bool inteiro
                (w and 0xFFC00000.toInt()) == 0x39000000 && rn == 0 && constant[rt] >= 0 -> {
                    return (base + ((w ushr 10) and 0xFFF)).toInt() to 0xFF
                }
            }
            pc += 4
        }
        return null
    }

    companion object {
        fun signExtend(value: Int, bits: Int): Long {
            val shift = 64 - bits
            return (value.toLong() shl shift) shr shift
        }

        fun decodeBitMask(n: Int, imms: Int, immr: Int, width: Int): Long? {
            val len = 31 - Integer.numberOfLeadingZeros((n shl 6) or (imms.inv() and 0x3F))
            if (len < 1) return null
            val size = 1 shl len
            val levels = size - 1
            val s = imms and levels
            val r = immr and levels
            if (s == levels) return null
            var pattern = (1L shl (s + 1)) - 1
            if (r != 0) pattern = ((pattern ushr r) or (pattern shl (size - r))) and (if (size == 64) -1L else (1L shl size) - 1)
            var result = 0L
            var i = 0
            while (i < width) { result = result or (pattern shl i); i += size }
            return if (width == 64) result else result and 0xFFFFFFFFL
        }
    }
}
