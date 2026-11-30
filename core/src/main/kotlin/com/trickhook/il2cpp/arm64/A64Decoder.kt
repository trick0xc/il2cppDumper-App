package com.trickhook.il2cpp.arm64

import com.trickhook.il2cpp.arm64.A64Instruction.Companion.CALL_CLOBBERED
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.EXTEND_LSL_INDEX
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.FPR_B
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.FPR_D
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.FPR_H
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.FPR_Q
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.FPR_S
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.GPR_64
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.GPR_SP
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_ADD_IMM
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_ADR
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_ADRP
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_BRANCH
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_CALL
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_COND_BRANCH
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_INDIRECT_BRANCH
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_INDIRECT_CALL
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_LOAD
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_LOAD_LITERAL
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_OTHER
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_RETURN
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_STORE
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_TRAP
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.MEM_BASE_ONLY
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.MEM_OFFSET
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.MEM_POST
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.MEM_PRE
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.MEM_REGISTER
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.OP_COND
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.OP_DEC
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.OP_EXTEND
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.OP_FIMM
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.OP_FPR
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.OP_FZERO
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.OP_GPR
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.OP_IMM
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.OP_LABEL
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.OP_MEM
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.OP_MSL
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.OP_SHIFT
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.OP_SIMD64
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.OP_UIMM
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.OP_VEC
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.OP_VELEM

/**
 * Table free AArch64 decoder for the subset of A64 that IL2CPP output actually
 * uses: branches, PC relative addressing, integer data processing, loads and
 * stores in every addressing mode, scalar floating point and the handful of
 * AdvSIMD moves compilers emit for struct copies and zeroing.
 *
 * Anything outside that subset, and every unallocated encoding, comes back as
 * `.word 0x........` with [A64Instruction.KIND_UNKNOWN]. It never throws.
 *
 * Text follows `llvm-objdump -d` (LLVM 18): preferred aliases, hex immediates,
 * absolute branch targets. The test corpus under `src/test/resources/arm64`
 * was produced by that tool and is the reference for every form decoded here.
 */
object A64Decoder {

    fun decode(word: Int, address: Long): A64Instruction = decode(word, address, A64Instruction())

    fun decode(word: Int, address: Long, out: A64Instruction): A64Instruction {
        out.reset(word, address)
        val decoded = try {
            when ((word ushr 25) and 0xF) {
                0b1000, 0b1001 -> dataProcessingImmediate(word, address, out)
                0b1010, 0b1011 -> branchesAndSystem(word, address, out)
                0b0100, 0b0110, 0b1100, 0b1110 -> loadsAndStores(word, address, out)
                0b0101, 0b1101 -> dataProcessingRegister(word, out)
                0b0111, 0b1111 -> simdAndFp(word, out)
                0b0000 -> permanentlyUndefined(word, out)
                else -> false
            }
        } catch (_: RuntimeException) {
            false
        }
        if (!decoded) out.setUnknown()
        return out
    }

    // ---------------------------------------------------------------- helpers

    private fun bits(word: Int, high: Int, low: Int): Int =
        (word ushr low) and ((1 shl (high - low + 1)) - 1)

    private fun bit(word: Int, at: Int): Int = (word ushr at) and 1

    private fun signExtend(value: Long, width: Int): Long = (value shl (64 - width)) shr (64 - width)

    private fun A64Instruction.gpr(reg: Int, is64: Boolean, sp: Boolean = false) =
        add(OP_GPR, reg, (if (is64) GPR_64 else 0) or (if (sp) GPR_SP else 0), 0L)

    private fun A64Instruction.fpr(reg: Int, size: Int) = add(OP_FPR, reg, size, 0L)

    private fun A64Instruction.imm(value: Long) = add(OP_IMM, 0, 0, value)

    private fun A64Instruction.uimm(value: Long) = add(OP_UIMM, 0, 0, value)

    private fun A64Instruction.dec(value: Long) = add(OP_DEC, 0, 0, value)

    private fun A64Instruction.shift(type: Int, amount: Int) = add(OP_SHIFT, 0, type, amount.toLong())

    private fun A64Instruction.cond(code: Int) = add(OP_COND, 0, code and 15, 0L)

    private fun A64Instruction.label(value: Long) {
        add(OP_LABEL, 0, 0, value)
        target = value
        hasTarget = true
    }

    private fun A64Instruction.set(name: String, type: Int) {
        mnemonic = name
        kind = type
    }

    private fun A64Instruction.writes(reg: Int) {
        if (reg in 0..30) writeMask = writeMask or (1 shl reg)
    }

    private fun A64Instruction.memory(mode: Int, base: Int, offset: Long) {
        memMode = mode
        rn = base
        immediate = offset
        add(OP_MEM, 0, 0, 0L)
    }

    private fun permanentlyUndefined(word: Int, out: A64Instruction): Boolean {
        if (word ushr 16 != 0) return false
        out.set("udf", KIND_TRAP)
        out.imm((word and 0xFFFF).toLong())
        return true
    }

    // ------------------------------------------------- data processing, immediate

    private fun dataProcessingImmediate(word: Int, pc: Long, out: A64Instruction): Boolean =
        when (bits(word, 25, 23)) {
            0, 1 -> pcRelative(word, pc, out)
            2 -> addSubImmediate(word, out)
            4 -> logicalImmediate(word, out)
            5 -> moveWide(word, out)
            6 -> bitfield(word, out)
            7 -> extract(word, out)
            else -> false
        }

    private fun pcRelative(word: Int, pc: Long, out: A64Instruction): Boolean {
        val rd = word and 31
        val raw = (bits(word, 23, 5).toLong() shl 2) or bits(word, 30, 29).toLong()
        val offset = signExtend(raw, 21)
        if (word < 0) {
            out.set("adrp", KIND_ADRP)
            out.gpr(rd, true)
            out.label((pc and 0xFFFL.inv()) + (offset shl 12))
        } else {
            out.set("adr", KIND_ADR)
            out.gpr(rd, true)
            out.label(pc + offset)
        }
        out.rd = rd
        out.writes(rd)
        return true
    }

    private fun addSubImmediate(word: Int, out: A64Instruction): Boolean {
        val sf = bit(word, 31) == 1
        val subtract = bit(word, 30) == 1
        val setFlags = bit(word, 29) == 1
        val shifted = bit(word, 22) == 1
        val imm12 = bits(word, 21, 10).toLong()
        val rn = bits(word, 9, 5)
        val rd = word and 31
        if (!subtract && !setFlags && !shifted && imm12 == 0L && (rd == 31 || rn == 31)) {
            out.set("mov", KIND_ADD_IMM)
            out.gpr(rd, sf, true)
            out.gpr(rn, sf, true)
        } else if (setFlags && rd == 31) {
            out.set(if (subtract) "cmp" else "cmn", KIND_OTHER)
            out.gpr(rn, sf, true)
            out.imm(imm12)
            if (shifted) out.shift(0, 12)
        } else {
            val name = when {
                subtract && setFlags -> "subs"
                subtract -> "sub"
                setFlags -> "adds"
                else -> "add"
            }
            out.set(name, if (!subtract && !setFlags) KIND_ADD_IMM else KIND_OTHER)
            out.gpr(rd, sf, !setFlags)
            out.gpr(rn, sf, true)
            out.imm(imm12)
            if (shifted) out.shift(0, 12)
        }
        out.rd = rd
        out.rn = rn
        out.immediate = if (shifted) imm12 shl 12 else imm12
        if (!(setFlags && rd == 31)) out.writes(rd)
        if (!sf && out.kind == KIND_ADD_IMM) out.kind = KIND_OTHER
        return true
    }

    /** ARM ARM `DecodeBitMasks`, immediate form. Returns null for reserved encodings. */
    internal fun decodeBitMasks(n: Int, imms: Int, immr: Int, width: Int): Long? {
        val combined = (n shl 6) or (imms.inv() and 0x3F)
        if (combined == 0) return null
        val length = 31 - Integer.numberOfLeadingZeros(combined)
        if (length < 1) return null
        val levels = (1 shl length) - 1
        if (imms and levels == levels) return null
        val s = imms and levels
        val r = immr and levels
        val element = 1 shl length
        if (element > width) return null
        val ones = if (s + 1 == 64) -1L else (1L shl (s + 1)) - 1L
        val elementMask = if (element == 64) -1L else (1L shl element) - 1L
        val rotated = if (r == 0) ones else ((ones ushr r) or (ones shl (element - r))) and elementMask
        var result = 0L
        var at = 0
        while (at < width) {
            result = result or (rotated shl at)
            at += element
        }
        return if (width == 32) result and 0xFFFFFFFFL else result
    }

    private fun isMovzValue(value: Long, width: Int): Boolean {
        var shift = 0
        while (shift <= width - 16) {
            if (value and (0xFFFFL shl shift).inv() == 0L) return true
            shift += 16
        }
        return false
    }

    private fun widthMask(value: Long, width: Int) = if (width == 32) value and 0xFFFFFFFFL else value

    private fun signedInWidth(value: Long, width: Int) = if (width == 32) signExtend(value, 32) else value

    private fun logicalImmediate(word: Int, out: A64Instruction): Boolean {
        val sf = bit(word, 31) == 1
        val opc = bits(word, 30, 29)
        val n = bit(word, 22)
        if (!sf && n == 1) return false
        val width = if (sf) 64 else 32
        val value = decodeBitMasks(n, bits(word, 15, 10), bits(word, 21, 16), width) ?: return false
        val rn = bits(word, 9, 5)
        val rd = word and 31
        when {
            opc == 3 && rd == 31 -> {
                out.set("tst", KIND_OTHER)
                out.gpr(rn, sf)
                out.uimm(value)
            }
            opc == 1 && rn == 31 &&
                !isMovzValue(value, width) && !isMovzValue(widthMask(value.inv(), width), width) -> {
                out.set("mov", KIND_OTHER)
                out.gpr(rd, sf, true)
                out.imm(signedInWidth(value, width))
                out.writes(rd)
            }
            else -> {
                out.set(LOGICAL_NAMES[opc * 2], KIND_OTHER)
                out.gpr(rd, sf, opc != 3)
                out.gpr(rn, sf)
                out.uimm(value)
                out.writes(rd)
            }
        }
        return true
    }

    private fun moveWide(word: Int, out: A64Instruction): Boolean {
        val sf = bit(word, 31) == 1
        val opc = bits(word, 30, 29)
        val hw = bits(word, 22, 21)
        if (opc == 1 || (!sf && hw >= 2)) return false
        val width = if (sf) 64 else 32
        val imm16 = bits(word, 20, 5).toLong()
        val shift = hw * 16
        val rd = word and 31
        out.writes(rd)
        when (opc) {
            2 -> if (!(imm16 == 0L && hw != 0)) {
                out.set("mov", KIND_OTHER)
                out.gpr(rd, sf)
                out.imm(signedInWidth(imm16 shl shift, width))
                return true
            }
            0 -> {
                val value = widthMask((imm16 shl shift).inv(), width)
                if (!(imm16 == 0L && hw != 0) && !isMovzValue(value, width)) {
                    out.set("mov", KIND_OTHER)
                    out.gpr(rd, sf)
                    out.imm(signedInWidth(value, width))
                    return true
                }
            }
        }
        out.set(if (opc == 0) "movn" else if (opc == 2) "movz" else "movk", KIND_OTHER)
        out.gpr(rd, sf)
        out.uimm(imm16)
        if (hw != 0) out.shift(0, shift)
        return true
    }

    private fun bitfield(word: Int, out: A64Instruction): Boolean {
        val sf = bit(word, 31) == 1
        val opc = bits(word, 30, 29)
        val n = bit(word, 22)
        val immr = bits(word, 21, 16)
        val imms = bits(word, 15, 10)
        if (opc == 3 || n != (if (sf) 1 else 0)) return false
        if (!sf && (immr >= 32 || imms >= 32)) return false
        val size = if (sf) 64 else 32
        val rn = bits(word, 9, 5)
        val rd = word and 31
        out.writes(rd)
        out.kind = KIND_OTHER
        fun three(name: String, shift: Int) {
            out.mnemonic = name
            out.gpr(rd, sf)
            out.gpr(rn, sf)
            out.dec(shift.toLong())
        }
        fun four(name: String, a: Int, b: Int) {
            out.mnemonic = name
            out.gpr(rd, sf)
            out.gpr(rn, sf)
            out.dec(a.toLong())
            out.dec(b.toLong())
        }
        if (opc == 1) {
            // BFM: BFC, BFI, BFXIL.
            if (imms < immr) {
                four("bfi", (size - immr) % size, imms + 1)
            } else {
                four("bfxil", immr, imms - immr + 1)
            }
            return true
        }
        val signed = opc == 0
        if (immr == 0) {
            val extend = when (imms) {
                7 -> if (signed) "sxtb" else if (!sf) "uxtb" else null
                15 -> if (signed) "sxth" else if (!sf) "uxth" else null
                31 -> if (signed && sf) "sxtw" else null
                else -> null
            }
            if (extend != null) {
                out.mnemonic = extend
                out.gpr(rd, sf)
                out.gpr(rn, false)
                return true
            }
        }
        if (!signed && imms != size - 1 && imms + 1 == immr) {
            three("lsl", size - 1 - imms)
            return true
        }
        if (imms == size - 1) {
            three(if (signed) "asr" else "lsr", immr)
            return true
        }
        if (immr > imms) {
            four(if (signed) "sbfiz" else "ubfiz", size - immr, imms + 1)
        } else {
            four(if (signed) "sbfx" else "ubfx", immr, imms - immr + 1)
        }
        return true
    }

    private fun extract(word: Int, out: A64Instruction): Boolean {
        val sf = bit(word, 31) == 1
        if (bits(word, 30, 29) != 0 || bit(word, 21) != 0) return false
        if (bit(word, 22) != (if (sf) 1 else 0)) return false
        val imms = bits(word, 15, 10)
        if (!sf && imms >= 32) return false
        val rm = bits(word, 20, 16)
        val rn = bits(word, 9, 5)
        val rd = word and 31
        out.writes(rd)
        if (rn == rm) {
            out.set("ror", KIND_OTHER)
            out.gpr(rd, sf)
            out.gpr(rn, sf)
        } else {
            out.set("extr", KIND_OTHER)
            out.gpr(rd, sf)
            out.gpr(rn, sf)
            out.gpr(rm, sf)
        }
        out.imm(imms.toLong())
        return true
    }

    // --------------------------------------------------- branches, exceptions, system

    private fun branchesAndSystem(word: Int, pc: Long, out: A64Instruction): Boolean {
        val top6 = bits(word, 31, 26)
        if (top6 == 0b000101 || top6 == 0b100101) {
            val call = top6 == 0b100101
            out.set(if (call) "bl" else "b", if (call) KIND_CALL else KIND_BRANCH)
            out.label(pc + (signExtend(bits(word, 25, 0).toLong(), 26) shl 2))
            if (call) out.writeMask = CALL_CLOBBERED
            return true
        }
        when (bits(word, 30, 25)) {
            0b011010 -> {
                val sf = bit(word, 31) == 1
                out.set(if (bit(word, 24) == 1) "cbnz" else "cbz", KIND_COND_BRANCH)
                out.gpr(word and 31, sf)
                out.label(pc + (signExtend(bits(word, 23, 5).toLong(), 19) shl 2))
                return true
            }
            0b011011 -> {
                val b5 = bit(word, 31)
                out.set(if (bit(word, 24) == 1) "tbnz" else "tbz", KIND_COND_BRANCH)
                out.gpr(word and 31, b5 == 1)
                out.imm(((b5 shl 5) or bits(word, 23, 19)).toLong())
                out.label(pc + (signExtend(bits(word, 18, 5).toLong(), 14) shl 2))
                return true
            }
        }
        val top8 = bits(word, 31, 24)
        if (top8 == 0b01010100) {
            if (bit(word, 4) != 0) return false
            out.set(CONDITIONAL_BRANCHES[word and 15], KIND_COND_BRANCH)
            out.label(pc + (signExtend(bits(word, 23, 5).toLong(), 19) shl 2))
            return true
        }
        if (top8 == 0b11010100) return exception(word, out)
        if (bits(word, 31, 22) == 0b1101010100) return system(word, out)
        if (bits(word, 31, 25) == 0b1101011) return branchRegister(word, out)
        return false
    }

    private fun exception(word: Int, out: A64Instruction): Boolean {
        if (bits(word, 4, 2) != 0) return false
        val opc = bits(word, 23, 21)
        val ll = word and 3
        val name = when {
            opc == 0 && ll == 1 -> "svc"
            opc == 0 && ll == 2 -> "hvc"
            opc == 0 && ll == 3 -> "smc"
            opc == 1 && ll == 0 -> "brk"
            opc == 2 && ll == 0 -> "hlt"
            else -> return false
        }
        out.set(name, KIND_TRAP)
        // LLVM prints a zero immediate here as plain "#0" and anything else in hex.
        val value = bits(word, 20, 5).toLong()
        if (value == 0L) out.dec(0L) else out.imm(value)
        if (name == "svc") out.writeMask = 1 // x0 carries the syscall result
        return true
    }

    private fun system(word: Int, out: A64Instruction): Boolean {
        val l = bit(word, 21)
        val op0 = bits(word, 20, 19)
        val op1 = bits(word, 18, 16)
        val crn = bits(word, 15, 12)
        val crm = bits(word, 11, 8)
        val op2 = bits(word, 7, 5)
        val rt = word and 31
        if (l == 0 && op0 == 0 && op1 == 3 && rt == 31) {
            if (crn == 2) {
                val number = (crm shl 3) or op2
                val name = HINTS[number]
                if (name != null) {
                    out.set(name, KIND_OTHER)
                } else {
                    out.set("hint", KIND_OTHER)
                    out.imm(number.toLong())
                }
                return true
            }
            if (crn == 3) {
                when (op2) {
                    2 -> {
                        out.set("clrex", KIND_OTHER)
                        if (crm != 15) out.imm(crm.toLong())
                    }
                    1 -> {
                        if (crm and 3 != 2) return false
                        out.set("dsb", KIND_OTHER)
                        out.addText(NXS_OPTIONS[crm ushr 2])
                    }
                    4, 5 -> {
                        if (op2 == 4 && crm == 12) {
                            out.set("dfb", KIND_OTHER)
                            return true
                        }
                        if (op2 == 4 && crm == 0) {
                            out.set("ssbb", KIND_OTHER)
                            return true
                        }
                        if (op2 == 4 && crm == 4) {
                            out.set("pssbb", KIND_OTHER)
                            return true
                        }
                        out.set(if (op2 == 4) "dsb" else "dmb", KIND_OTHER)
                        val option = BARRIER_OPTIONS[crm]
                        if (option != null) out.addText(option) else out.dec(crm.toLong())
                    }
                    6 -> {
                        out.set("isb", KIND_OTHER)
                        if (crm != 15) out.dec(crm.toLong())
                    }
                    else -> return false
                }
                return true
            }
            return false
        }
        if (op0 >= 2) {
            val name = systemRegisterName(op0, op1, crn, crm, op2, write = l == 0)
            if (l == 1) {
                out.set("mrs", KIND_OTHER)
                out.gpr(rt, true)
                out.addText(name)
                out.writes(rt)
            } else {
                out.set("msr", KIND_OTHER)
                out.addText(name)
                out.gpr(rt, true)
            }
            return true
        }
        return false
    }

    private fun systemRegisterName(op0: Int, op1: Int, crn: Int, crm: Int, op2: Int, write: Boolean): String {
        val key = (op0 shl 14) or (op1 shl 11) or (crn shl 7) or (crm shl 3) or op2
        val known = SYSTEM_REGISTERS[key]
        // LLVM only names a register in the direction it can be accessed.
        return if (known != null && !(write && key in READ_ONLY_REGISTERS)) known
        else "S${op0}_${op1}_C${crn}_C${crm}_$op2"
    }

    private fun branchRegister(word: Int, out: A64Instruction): Boolean {
        val opc = bits(word, 24, 21)
        if (bits(word, 20, 16) != 31 || bits(word, 15, 10) != 0 || (word and 31) != 0) return false
        val rn = bits(word, 9, 5)
        when (opc) {
            0 -> {
                out.set("br", KIND_INDIRECT_BRANCH)
                out.gpr(rn, true)
            }
            1 -> {
                out.set("blr", KIND_INDIRECT_CALL)
                out.gpr(rn, true)
                out.writeMask = CALL_CLOBBERED
            }
            2 -> {
                out.set("ret", KIND_RETURN)
                if (rn != 30) out.gpr(rn, true)
            }
            else -> return false
        }
        out.rn = rn
        return true
    }

    // ------------------------------------------------------------ loads and stores

    private fun loadsAndStores(word: Int, pc: Long, out: A64Instruction): Boolean {
        val group = bits(word, 29, 28)
        val vector = bit(word, 26) == 1
        return when (group) {
            0 -> if (!vector && bits(word, 24, 23) and 2 == 0 && bits(word, 29, 24) == 0b001000) {
                exclusive(word, out)
            } else {
                false
            }
            1 -> if (bit(word, 24) == 0 && bit(word, 25) == 0) literal(word, pc, out) else false
            2 -> pair(word, out)
            else -> register(word, out)
        }
    }

    private fun literal(word: Int, pc: Long, out: A64Instruction): Boolean {
        val opc = bits(word, 31, 30)
        val vector = bit(word, 26) == 1
        val rt = word and 31
        val target = pc + (signExtend(bits(word, 23, 5).toLong(), 19) shl 2)
        if (vector) {
            val size = when (opc) {
                0 -> FPR_S
                1 -> FPR_D
                2 -> FPR_Q
                else -> return false
            }
            out.set("ldr", KIND_LOAD_LITERAL)
            out.fpr(rt, size)
            out.memSize = 4 shl opc
        } else {
            when (opc) {
                0, 1 -> {
                    out.set("ldr", KIND_LOAD_LITERAL)
                    out.gpr(rt, opc == 1)
                    out.memSize = if (opc == 1) 8 else 4
                    out.writes(rt)
                }
                2 -> {
                    out.set("ldrsw", KIND_LOAD_LITERAL)
                    out.gpr(rt, true)
                    out.memSize = 4
                    out.writes(rt)
                }
                else -> {
                    out.set("prfm", KIND_OTHER)
                    addPrefetchOperation(out, rt)
                }
            }
        }
        out.rd = rt
        out.label(target)
        return true
    }

    private fun addPrefetchOperation(out: A64Instruction, rt: Int) {
        val name = PREFETCH_OPERATIONS[rt]
        if (name != null) out.addText(name) else out.imm(rt.toLong())
    }

    private fun pair(word: Int, out: A64Instruction): Boolean {
        val opc = bits(word, 31, 30)
        val vector = bit(word, 26) == 1
        val mode = bits(word, 24, 23)
        val load = bit(word, 22) == 1
        val imm7 = signExtend(bits(word, 21, 15).toLong(), 7)
        val rt2 = bits(word, 14, 10)
        val rn = bits(word, 9, 5)
        val rt = word and 31
        val scale: Int
        val name: String
        if (vector) {
            scale = when (opc) {
                0 -> 2
                1 -> 3
                2 -> 4
                else -> return false
            }
            val size = scale // FPR_S = 2, FPR_D = 3, FPR_Q = 4
            name = if (mode == 0) (if (load) "ldnp" else "stnp") else (if (load) "ldp" else "stp")
            out.mnemonic = name
            out.fpr(rt, size)
            out.fpr(rt2, size)
        } else {
            val wide: Boolean
            when (opc) {
                0 -> {
                    scale = 2
                    wide = false
                    name = if (mode == 0) (if (load) "ldnp" else "stnp") else (if (load) "ldp" else "stp")
                }
                1 -> {
                    if (!load || mode == 0) return false
                    scale = 2
                    wide = true
                    name = "ldpsw"
                }
                2 -> {
                    scale = 3
                    wide = true
                    name = if (mode == 0) (if (load) "ldnp" else "stnp") else (if (load) "ldp" else "stp")
                }
                else -> return false
            }
            out.mnemonic = name
            out.gpr(rt, wide)
            out.gpr(rt2, wide)
            if (load) {
                out.writes(rt)
                out.writes(rt2)
            }
        }
        out.kind = if (load) KIND_LOAD else KIND_STORE
        out.rd = rt
        out.memSize = 1 shl scale
        val offset = imm7 shl scale
        when (mode) {
            0, 2 -> out.memory(MEM_OFFSET, rn, offset)
            1 -> {
                out.memory(MEM_POST, rn, offset)
                out.writes(rn)
            }
            else -> {
                out.memory(MEM_PRE, rn, offset)
                out.writes(rn)
            }
        }
        return true
    }

    /**
     * Shape of a single register load or store, packed so the hot path does not
     * allocate: bits 0-3 mnemonic index, bit 4 load, bits 5-7 FP register size + 1
     * (0 = general register), bit 8 64-bit general register, bits 9-11 scale,
     * bit 12 prefetch. -1 for unallocated (size, V, opc) combinations.
     */
    private fun describeAccess(size: Int, vector: Boolean, opc: Int): Int {
        fun pack(name: Int, load: Boolean, fpr: Int, wide: Boolean, scale: Int, prefetch: Boolean = false) =
            name or (if (load) 1 shl 4 else 0) or ((fpr + 1) shl 5) or (if (wide) 1 shl 8 else 0) or
                (scale shl 9) or (if (prefetch) 1 shl 12 else 0)
        if (vector) {
            return when (opc) {
                0, 1 -> pack(if (opc == 1) NAME_LDR else NAME_STR, opc == 1, size, false, size)
                else -> if (size != 0) -1 else pack(if (opc == 3) NAME_LDR else NAME_STR, opc == 3, FPR_Q, false, 4)
            }
        }
        return when (opc) {
            0, 1 -> {
                val load = opc == 1
                val suffix = when (size) {
                    0 -> 1
                    1 -> 2
                    else -> 0
                }
                pack((if (load) NAME_LDR else NAME_STR) + suffix, load, -1, size == 3, size)
            }
            2 -> when (size) {
                0 -> pack(NAME_LDRSB, true, -1, true, 0)
                1 -> pack(NAME_LDRSH, true, -1, true, 1)
                2 -> pack(NAME_LDRSW, true, -1, true, 2)
                else -> pack(NAME_PRFM, false, -1, true, 3, prefetch = true)
            }
            else -> if (size >= 2) -1 else pack(if (size == 0) NAME_LDRSB else NAME_LDRSH, true, -1, false, size)
        }
    }

    private fun register(word: Int, out: A64Instruction): Boolean {
        val size = bits(word, 31, 30)
        val vector = bit(word, 26) == 1
        if (bit(word, 25) != 0) return false
        if (bit(word, 24) == 0 && bit(word, 21) == 1 && bits(word, 11, 10) == 0) {
            return if (vector) false else atomic(word, out)
        }
        val opc = bits(word, 23, 22)
        val rn = bits(word, 9, 5)
        val rt = word and 31
        val access = describeAccess(size, vector, opc)
        if (access < 0) return false
        val nameIndex = access and 15
        val isLoad = access and (1 shl 4) != 0
        val fpr = ((access ushr 5) and 7) - 1
        val wide = access and (1 shl 8) != 0
        val scale = (access ushr 9) and 7
        val prefetch = access and (1 shl 12) != 0

        val unsignedOffset = bit(word, 24) == 1
        var names = PLAIN_NAMES
        val mode: Int
        var offset = 0L
        if (unsignedOffset) {
            mode = MEM_OFFSET
            offset = bits(word, 21, 10).toLong() shl scale
        } else if (bit(word, 21) == 0) {
            offset = signExtend(bits(word, 20, 12).toLong(), 9)
            when (bits(word, 11, 10)) {
                0 -> {
                    mode = MEM_OFFSET
                    names = UNSCALED_NAMES
                }
                1 -> mode = MEM_POST
                2 -> {
                    if (vector || prefetch) return false
                    mode = MEM_OFFSET
                    names = UNPRIVILEGED_NAMES
                }
                else -> mode = MEM_PRE
            }
            if (prefetch && (mode == MEM_POST || mode == MEM_PRE)) return false
        } else {
            if (bits(word, 11, 10) != 2) return false
            val option = bits(word, 15, 13)
            if (option != 2 && option != 3 && option != 6 && option != 7) return false
            mode = MEM_REGISTER
            out.memIndex = bits(word, 20, 16)
            out.memIndex64 = option and 1 == 1
            out.memExtend = if (option == 3) EXTEND_LSL_INDEX else option
            out.memShowAmount = bit(word, 12) == 1
            out.memAmount = scale
        }

        out.mnemonic = names[nameIndex]
        if (prefetch) {
            out.kind = KIND_OTHER
            addPrefetchOperation(out, rt)
        } else {
            out.kind = if (isLoad) KIND_LOAD else KIND_STORE
            if (fpr >= 0) out.fpr(rt, fpr) else out.gpr(rt, wide)
            if (isLoad && fpr < 0) out.writes(rt)
        }
        out.rd = rt
        out.memSize = 1 shl scale
        out.memory(mode, rn, offset)
        if (mode == MEM_PRE || mode == MEM_POST) out.writes(rn)
        return true
    }

    /** LSE atomic memory operations: LD<op>, ST<op> aliases, SWP, and LDAPR. */
    private fun atomic(word: Int, out: A64Instruction): Boolean {
        val size = bits(word, 31, 30)
        val acquire = bit(word, 23) == 1
        val release = bit(word, 22) == 1
        val rs = bits(word, 20, 16)
        val o3 = bit(word, 15)
        val opc = bits(word, 14, 12)
        val rn = bits(word, 9, 5)
        val rt = word and 31
        val wide = size == 3
        val suffix = when (size) {
            0 -> "b"
            1 -> "h"
            else -> ""
        }
        out.rd = rt
        out.memSize = 1 shl size
        if (o3 == 1) {
            if (opc == 0) {
                out.set("swp" + (if (acquire) "a" else "") + (if (release) "l" else "") + suffix, KIND_LOAD)
                out.gpr(rs, wide)
                out.gpr(rt, wide)
                out.writes(rt)
            } else if (opc == 4 && acquire && !release && rs == 31) {
                out.set("ldapr$suffix", KIND_LOAD)
                out.gpr(rt, wide)
                out.writes(rt)
            } else {
                return false
            }
        } else {
            val operation = ATOMIC_OPERATIONS[opc]
            if (rt == 31 && !acquire) {
                out.set("st" + operation + (if (release) "l" else "") + suffix, KIND_STORE)
                out.gpr(rs, wide)
            } else {
                out.set("ld" + operation + (if (acquire) "a" else "") + (if (release) "l" else "") + suffix, KIND_LOAD)
                out.gpr(rs, wide)
                out.gpr(rt, wide)
                out.writes(rt)
            }
        }
        out.memory(MEM_BASE_ONLY, rn, 0L)
        return true
    }

    private fun exclusive(word: Int, out: A64Instruction): Boolean {
        val size = bits(word, 31, 30)
        val o2 = bit(word, 23)
        val load = bit(word, 22) == 1
        val o1 = bit(word, 21)
        val rs = bits(word, 20, 16)
        val o0 = bit(word, 15)
        val rt2 = bits(word, 14, 10)
        val rn = bits(word, 9, 5)
        val rt = word and 31
        val suffix = when (size) {
            0 -> "b"
            1 -> "h"
            else -> ""
        }
        val wide = size == 3
        out.rd = rt
        out.memSize = 1 shl size
        if (o2 == 0 && o1 == 0) {
            if (rt2 != 31) return false
            if (load) {
                if (rs != 31) return false
                out.set((if (o0 == 1) "ldaxr" else "ldxr") + suffix, KIND_LOAD)
                out.gpr(rt, wide)
                out.writes(rt)
            } else {
                out.set((if (o0 == 1) "stlxr" else "stxr") + suffix, KIND_STORE)
                out.gpr(rs, false)
                out.gpr(rt, wide)
                out.writes(rs)
            }
        } else if (o2 == 0 && o1 == 1) {
            if (size < 2) return false
            if (load) {
                if (rs != 31) return false
                out.set(if (o0 == 1) "ldaxp" else "ldxp", KIND_LOAD)
                out.gpr(rt, wide)
                out.gpr(rt2, wide)
                out.writes(rt)
                out.writes(rt2)
            } else {
                out.set(if (o0 == 1) "stlxp" else "stxp", KIND_STORE)
                out.gpr(rs, false)
                out.gpr(rt, wide)
                out.gpr(rt2, wide)
                out.writes(rs)
            }
        } else if (o2 == 1 && o1 == 1) {
            // CAS family (LSE): cas{a}{l}{b,h} Rs, Rt, [Xn]
            if (rt2 != 31) return false
            out.set("cas" + (if (load) "a" else "") + (if (o0 == 1) "l" else "") + suffix, KIND_LOAD)
            out.gpr(rs, wide)
            out.gpr(rt, wide)
            out.writes(rs)
        } else if (o2 == 1 && o1 == 0) {
            if (rt2 != 31 || rs != 31) return false
            if (load) {
                out.set((if (o0 == 1) "ldar" else "ldlar") + suffix, KIND_LOAD)
                out.writes(rt)
            } else {
                out.set((if (o0 == 1) "stlr" else "stllr") + suffix, KIND_STORE)
            }
            out.gpr(rt, wide)
        } else {
            return false
        }
        out.memory(MEM_BASE_ONLY, rn, 0L)
        return true
    }

    // ------------------------------------------------- data processing, register

    private fun dataProcessingRegister(word: Int, out: A64Instruction): Boolean {
        val op1 = bit(word, 28)
        val op2 = bits(word, 24, 21)
        if (op1 == 0) {
            return when {
                op2 and 8 == 0 -> logicalShifted(word, out)
                op2 and 1 == 0 -> addSubShifted(word, out)
                else -> addSubExtended(word, out)
            }
        }
        return when {
            op2 == 0 -> addSubCarry(word, out)
            op2 == 2 -> conditionalCompare(word, out)
            op2 == 4 -> conditionalSelect(word, out)
            op2 == 6 -> if (bit(word, 30) == 0) twoSource(word, out) else oneSource(word, out)
            op2 and 8 != 0 -> threeSource(word, out)
            else -> false
        }
    }

    private fun logicalShifted(word: Int, out: A64Instruction): Boolean {
        val sf = bit(word, 31) == 1
        val opc = bits(word, 30, 29)
        val shift = bits(word, 23, 22)
        val n = bit(word, 21)
        val rm = bits(word, 20, 16)
        val amount = bits(word, 15, 10)
        val rn = bits(word, 9, 5)
        val rd = word and 31
        if (!sf && amount >= 32) return false
        out.kind = KIND_OTHER
        val plain = shift == 0 && amount == 0
        when {
            opc == 1 && n == 0 && rn == 31 && plain -> {
                out.mnemonic = "mov"
                out.gpr(rd, sf)
                out.gpr(rm, sf)
                out.writes(rd)
                return true
            }
            opc == 1 && n == 1 && rn == 31 -> {
                out.mnemonic = "mvn"
                out.gpr(rd, sf)
                out.gpr(rm, sf)
                out.writes(rd)
            }
            opc == 3 && n == 0 && rd == 31 -> {
                out.mnemonic = "tst"
                out.gpr(rn, sf)
                out.gpr(rm, sf)
            }
            else -> {
                out.mnemonic = LOGICAL_NAMES[opc * 2 + n]
                out.gpr(rd, sf)
                out.gpr(rn, sf)
                out.gpr(rm, sf)
                out.writes(rd)
            }
        }
        if (!plain) out.shift(shift, amount)
        return true
    }

    private fun addSubShifted(word: Int, out: A64Instruction): Boolean {
        val sf = bit(word, 31) == 1
        val subtract = bit(word, 30) == 1
        val setFlags = bit(word, 29) == 1
        val shift = bits(word, 23, 22)
        val rm = bits(word, 20, 16)
        val amount = bits(word, 15, 10)
        val rn = bits(word, 9, 5)
        val rd = word and 31
        if (shift == 3 || (!sf && amount >= 32)) return false
        out.kind = KIND_OTHER
        when {
            setFlags && rd == 31 -> {
                out.mnemonic = if (subtract) "cmp" else "cmn"
                out.gpr(rn, sf)
                out.gpr(rm, sf)
            }
            subtract && rn == 31 -> {
                out.mnemonic = if (setFlags) "negs" else "neg"
                out.gpr(rd, sf)
                out.gpr(rm, sf)
                out.writes(rd)
            }
            else -> {
                out.mnemonic = ADD_SUB_NAMES[(if (subtract) 2 else 0) + (if (setFlags) 1 else 0)]
                out.gpr(rd, sf)
                out.gpr(rn, sf)
                out.gpr(rm, sf)
                out.writes(rd)
            }
        }
        if (!(shift == 0 && amount == 0)) out.shift(shift, amount)
        return true
    }

    private fun addSubExtended(word: Int, out: A64Instruction): Boolean {
        val sf = bit(word, 31) == 1
        val subtract = bit(word, 30) == 1
        val setFlags = bit(word, 29) == 1
        if (bits(word, 23, 22) != 0) return false
        val rm = bits(word, 20, 16)
        val option = bits(word, 15, 13)
        val amount = bits(word, 12, 10)
        if (amount > 4) return false
        val rn = bits(word, 9, 5)
        val rd = word and 31
        out.kind = KIND_OTHER
        val rm64 = sf && (option and 3) == 3
        if (setFlags && rd == 31) {
            out.mnemonic = if (subtract) "cmp" else "cmn"
            out.gpr(rn, sf, true)
        } else {
            out.mnemonic = ADD_SUB_NAMES[(if (subtract) 2 else 0) + (if (setFlags) 1 else 0)]
            out.gpr(rd, sf, !setFlags)
            out.gpr(rn, sf, true)
            out.writes(rd)
        }
        out.gpr(rm, rm64)
        val usesSp = (rn == 31) || (!setFlags && rd == 31)
        val lslForm = if (sf) 3 else 2
        if (usesSp && option == lslForm) {
            if (amount != 0) out.shift(0, amount)
        } else {
            out.add(OP_EXTEND, if (amount != 0) 1 else 0, option, amount.toLong())
        }
        return true
    }

    private fun addSubCarry(word: Int, out: A64Instruction): Boolean {
        if (bits(word, 15, 10) != 0) return false
        val sf = bit(word, 31) == 1
        val subtract = bit(word, 30) == 1
        val setFlags = bit(word, 29) == 1
        val rm = bits(word, 20, 16)
        val rn = bits(word, 9, 5)
        val rd = word and 31
        out.kind = KIND_OTHER
        if (subtract && rn == 31) {
            out.mnemonic = if (setFlags) "ngcs" else "ngc"
            out.gpr(rd, sf)
            out.gpr(rm, sf)
        } else {
            out.mnemonic = CARRY_NAMES[(if (subtract) 2 else 0) + (if (setFlags) 1 else 0)]
            out.gpr(rd, sf)
            out.gpr(rn, sf)
            out.gpr(rm, sf)
        }
        out.writes(rd)
        return true
    }

    private fun conditionalCompare(word: Int, out: A64Instruction): Boolean {
        if (bit(word, 29) != 1 || bit(word, 10) != 0 || bit(word, 4) != 0) return false
        val sf = bit(word, 31) == 1
        out.set(if (bit(word, 30) == 1) "ccmp" else "ccmn", KIND_OTHER)
        out.gpr(bits(word, 9, 5), sf)
        if (bit(word, 11) == 1) out.imm(bits(word, 20, 16).toLong()) else out.gpr(bits(word, 20, 16), sf)
        out.imm((word and 15).toLong())
        out.cond(bits(word, 15, 12))
        return true
    }

    private fun conditionalSelect(word: Int, out: A64Instruction): Boolean {
        if (bit(word, 29) != 0 || bit(word, 11) != 0) return false
        val sf = bit(word, 31) == 1
        val op = bit(word, 30)
        val op2 = bit(word, 10)
        val rm = bits(word, 20, 16)
        val cond = bits(word, 15, 12)
        val rn = bits(word, 9, 5)
        val rd = word and 31
        out.kind = KIND_OTHER
        out.writes(rd)
        val aliasable = cond and 0xE != 0xE
        if (aliasable && rn == rm) {
            val inverted = cond xor 1
            if (op2 == 1 && op == 0 && rn == 31) {
                out.mnemonic = "cset"
                out.gpr(rd, sf)
                out.cond(inverted)
                return true
            }
            if (op2 == 0 && op == 1 && rn == 31) {
                out.mnemonic = "csetm"
                out.gpr(rd, sf)
                out.cond(inverted)
                return true
            }
            val name = when {
                op == 0 && op2 == 1 -> "cinc"
                op == 1 && op2 == 0 -> "cinv"
                op == 1 && op2 == 1 -> "cneg"
                else -> null
            }
            if (name != null) {
                out.mnemonic = name
                out.gpr(rd, sf)
                out.gpr(rn, sf)
                out.cond(inverted)
                return true
            }
        }
        out.mnemonic = SELECT_NAMES[op * 2 + op2]
        out.gpr(rd, sf)
        out.gpr(rn, sf)
        out.gpr(rm, sf)
        out.cond(cond)
        return true
    }

    private fun twoSource(word: Int, out: A64Instruction): Boolean {
        if (bit(word, 29) != 0) return false
        val sf = bit(word, 31) == 1
        val name = when (bits(word, 15, 10)) {
            0b000010 -> "udiv"
            0b000011 -> "sdiv"
            0b001000 -> "lsl"
            0b001001 -> "lsr"
            0b001010 -> "asr"
            0b001011 -> "ror"
            else -> return false
        }
        val rd = word and 31
        out.set(name, KIND_OTHER)
        out.gpr(rd, sf)
        out.gpr(bits(word, 9, 5), sf)
        out.gpr(bits(word, 20, 16), sf)
        out.writes(rd)
        return true
    }

    private fun oneSource(word: Int, out: A64Instruction): Boolean {
        if (bit(word, 29) != 0 || bits(word, 20, 16) != 0) return false
        val sf = bit(word, 31) == 1
        val name = when (bits(word, 15, 10)) {
            0 -> "rbit"
            1 -> "rev16"
            2 -> if (sf) "rev32" else "rev"
            3 -> if (sf) "rev" else return false
            4 -> "clz"
            5 -> "cls"
            else -> return false
        }
        val rd = word and 31
        out.set(name, KIND_OTHER)
        out.gpr(rd, sf)
        out.gpr(bits(word, 9, 5), sf)
        out.writes(rd)
        return true
    }

    private fun threeSource(word: Int, out: A64Instruction): Boolean {
        if (bits(word, 30, 29) != 0) return false
        val sf = bit(word, 31) == 1
        val op31 = bits(word, 23, 21)
        val o0 = bit(word, 15)
        val rm = bits(word, 20, 16)
        val ra = bits(word, 14, 10)
        val rn = bits(word, 9, 5)
        val rd = word and 31
        out.kind = KIND_OTHER
        out.writes(rd)
        if (op31 == 0) {
            if (ra == 31) {
                out.mnemonic = if (o0 == 0) "mul" else "mneg"
                out.gpr(rd, sf)
                out.gpr(rn, sf)
                out.gpr(rm, sf)
            } else {
                out.mnemonic = if (o0 == 0) "madd" else "msub"
                out.gpr(rd, sf)
                out.gpr(rn, sf)
                out.gpr(rm, sf)
                out.gpr(ra, sf)
            }
            return true
        }
        if (!sf) return false
        when (op31) {
            1, 5 -> {
                val unsigned = op31 == 5
                if (ra == 31) {
                    out.mnemonic = if (unsigned) (if (o0 == 0) "umull" else "umnegl")
                    else (if (o0 == 0) "smull" else "smnegl")
                    out.gpr(rd, true)
                    out.gpr(rn, false)
                    out.gpr(rm, false)
                } else {
                    out.mnemonic = if (unsigned) (if (o0 == 0) "umaddl" else "umsubl")
                    else (if (o0 == 0) "smaddl" else "smsubl")
                    out.gpr(rd, true)
                    out.gpr(rn, false)
                    out.gpr(rm, false)
                    out.gpr(ra, true)
                }
            }
            2, 6 -> {
                if (o0 != 0) return false
                out.mnemonic = if (op31 == 2) "smulh" else "umulh"
                out.gpr(rd, true)
                out.gpr(rn, true)
                out.gpr(rm, true)
            }
            else -> return false
        }
        return true
    }

    // ------------------------------------------------------------- SIMD and FP

    private fun simdAndFp(word: Int, out: A64Instruction): Boolean {
        if (word and 0x7F20FC00 == 0x1E200000) return fpIntegerConversion(word, out)
        if (word and 0x7F200000 == 0x1E000000) return fpFixedConversion(word, out)
        if (word and 0xFF200000.toInt() == 0x1E200000) return fpScalar(word, out)
        if (word and 0xFF000000.toInt() == 0x1F000000) return fpThreeSource(word, out)
        if (word and 0x9FF80400.toInt() == 0x0F000400) return modifiedImmediate(word, out)
        if (word and 0x9F20FC00.toInt() == 0x0E201C00) return vectorLogical(word, out)
        if (word and 0x9FE08400.toInt() == 0x0E000400) return vectorCopy(word, out)
        return false
    }

    private fun fpSize(ptype: Int): Int = when (ptype) {
        0 -> FPR_S
        1 -> FPR_D
        3 -> FPR_H
        else -> -1
    }

    private fun fpScalar(word: Int, out: A64Instruction): Boolean {
        val size = fpSize(bits(word, 23, 22))
        if (size < 0) return false
        val rm = bits(word, 20, 16)
        val rn = bits(word, 9, 5)
        val rd = word and 31
        out.kind = KIND_OTHER
        when (bits(word, 11, 10)) {
            0 -> {
                if (bit(word, 12) == 1) {
                    // FMOV (scalar, immediate)
                    if (bits(word, 9, 5) != 0) return false
                    out.mnemonic = "fmov"
                    out.fpr(rd, size)
                    out.add(OP_FIMM, 0, 0, java.lang.Double.doubleToRawLongBits(expandFpImmediate(bits(word, 20, 13))))
                    return true
                }
                if (bit(word, 13) == 1) {
                    if (bits(word, 15, 14) != 0) return false
                    val opcode2 = word and 31
                    val name = when (opcode2) {
                        0, 8 -> "fcmp"
                        16, 24 -> "fcmpe"
                        else -> return false
                    }
                    out.mnemonic = name
                    out.fpr(rn, size)
                    if (opcode2 and 8 != 0) {
                        out.add(OP_FZERO, 0, 0, 0L)
                    } else {
                        out.fpr(rm, size)
                    }
                    return true
                }
                if (bit(word, 14) == 1) {
                    val opcode = bits(word, 20, 15)
                    val name = FP_ONE_SOURCE.getOrNull(opcode) ?: return false
                    if (name == "fcvt") {
                        val destination = fpSize(opcode and 3)
                        if (destination < 0 || destination == size) return false
                        out.mnemonic = name
                        out.fpr(rd, destination)
                        out.fpr(rn, size)
                        return true
                    }
                    out.mnemonic = name
                    out.fpr(rd, size)
                    out.fpr(rn, size)
                    return true
                }
                return false
            }
            1 -> {
                out.mnemonic = if (bit(word, 4) == 1) "fccmpe" else "fccmp"
                out.fpr(rn, size)
                out.fpr(rm, size)
                out.imm((word and 15).toLong())
                out.cond(bits(word, 15, 12))
                return true
            }
            2 -> {
                val name = FP_TWO_SOURCE.getOrNull(bits(word, 15, 12)) ?: return false
                out.mnemonic = name
                out.fpr(rd, size)
                out.fpr(rn, size)
                out.fpr(rm, size)
                return true
            }
            else -> {
                out.mnemonic = "fcsel"
                out.fpr(rd, size)
                out.fpr(rn, size)
                out.fpr(rm, size)
                out.cond(bits(word, 15, 12))
                return true
            }
        }
    }

    /** ARM ARM `VFPExpandImm` for an 8-bit floating point immediate, as a double. */
    internal fun expandFpImmediate(imm8: Int): Double {
        val sign = if (imm8 and 0x80 != 0) -1.0 else 1.0
        val exponent = ((imm8 ushr 4) and 7).let { if (it >= 4) it - 8 else it } + 1
        val mantissa = 16 + (imm8 and 15)
        return sign * mantissa / 16.0 * Math.pow(2.0, exponent.toDouble())
    }

    private fun fpThreeSource(word: Int, out: A64Instruction): Boolean {
        val size = fpSize(bits(word, 23, 22))
        if (size < 0) return false
        out.set(FP_THREE_SOURCE[bit(word, 21) * 2 + bit(word, 15)], KIND_OTHER)
        out.fpr(word and 31, size)
        out.fpr(bits(word, 9, 5), size)
        out.fpr(bits(word, 20, 16), size)
        out.fpr(bits(word, 14, 10), size)
        return true
    }

    private fun fpIntegerConversion(word: Int, out: A64Instruction): Boolean {
        val sf = bit(word, 31) == 1
        val ptype = bits(word, 23, 22)
        val rmode = bits(word, 20, 19)
        val opcode = bits(word, 18, 16)
        val rn = bits(word, 9, 5)
        val rd = word and 31
        out.kind = KIND_OTHER
        if (opcode >= 6) {
            // FMOV between general and FP registers.
            val toGeneral = opcode == 6
            if (rmode == 1) {
                if (!sf || ptype != 2) return false
                out.mnemonic = "fmov"
                if (toGeneral) {
                    out.gpr(rd, true)
                    out.add(OP_VELEM, rn, 3, 1L)
                    out.writes(rd)
                } else {
                    out.add(OP_VELEM, rd, 3, 1L)
                    out.gpr(rn, true)
                }
                return true
            }
            if (rmode != 0) return false
            val size = when {
                ptype == 3 -> FPR_H
                !sf && ptype == 0 -> FPR_S
                sf && ptype == 1 -> FPR_D
                else -> return false
            }
            out.mnemonic = "fmov"
            if (toGeneral) {
                out.gpr(rd, sf)
                out.fpr(rn, size)
                out.writes(rd)
            } else {
                out.fpr(rd, size)
                out.gpr(rn, sf)
            }
            return true
        }
        val size = fpSize(ptype)
        if (size < 0) return false
        val name = when (opcode) {
            0, 1 -> FP_TO_INT[rmode * 2 + opcode]
            2, 3 -> if (rmode == 0) (if (opcode == 2) "scvtf" else "ucvtf") else return false
            else -> if (rmode == 0) (if (opcode == 4) "fcvtas" else "fcvtau") else return false
        }
        out.mnemonic = name
        if (opcode == 2 || opcode == 3) {
            out.fpr(rd, size)
            out.gpr(rn, sf)
        } else {
            out.gpr(rd, sf)
            out.fpr(rn, size)
            out.writes(rd)
        }
        return true
    }

    private fun fpFixedConversion(word: Int, out: A64Instruction): Boolean {
        val sf = bit(word, 31) == 1
        val size = fpSize(bits(word, 23, 22))
        if (size < 0) return false
        val rmode = bits(word, 20, 19)
        val opcode = bits(word, 18, 16)
        val scale = bits(word, 15, 10)
        if (!sf && scale < 32) return false
        val rn = bits(word, 9, 5)
        val rd = word and 31
        val fbits = 64 - scale
        out.kind = KIND_OTHER
        when {
            rmode == 0 && (opcode == 2 || opcode == 3) -> {
                out.mnemonic = if (opcode == 2) "scvtf" else "ucvtf"
                out.fpr(rd, size)
                out.gpr(rn, sf)
            }
            rmode == 3 && (opcode == 0 || opcode == 1) -> {
                out.mnemonic = if (opcode == 0) "fcvtzs" else "fcvtzu"
                out.gpr(rd, sf)
                out.fpr(rn, size)
                out.writes(rd)
            }
            else -> return false
        }
        out.imm(fbits.toLong())
        return true
    }

    private fun modifiedImmediate(word: Int, out: A64Instruction): Boolean {
        val q = bit(word, 30)
        val op = bit(word, 29)
        val cmode = bits(word, 15, 12)
        val imm8 = (bits(word, 18, 16) shl 5) or bits(word, 9, 5)
        val rd = word and 31
        out.kind = KIND_OTHER
        if (bit(word, 11) != 0) {
            // FMOV (vector, immediate), half precision.
            if (op != 0 || cmode != 15) return false
            out.mnemonic = "fmov"
            out.add(OP_VEC, rd, if (q == 1) 3 else 2, 0L)
            out.add(OP_FIMM, 0, 0, java.lang.Double.doubleToRawLongBits(expandFpImmediate(imm8)))
            return true
        }
        val name = if (op == 0) "movi" else "mvni"
        val bitwise = if (op == 0) "orr" else "bic"
        when {
            cmode and 9 == 1 -> { // 0xx1: ORR / BIC 32-bit
                out.mnemonic = bitwise
                out.add(OP_VEC, rd, if (q == 1) 5 else 4, 0L)
                out.uimm(imm8.toLong())
                val shift = ((cmode ushr 1) and 3) * 8
                if (shift != 0) out.shift(0, shift)
            }
            cmode and 13 == 9 -> { // 10x1: ORR / BIC 16-bit
                out.mnemonic = bitwise
                out.add(OP_VEC, rd, if (q == 1) 3 else 2, 0L)
                out.uimm(imm8.toLong())
                val shift = ((cmode ushr 1) and 1) * 8
                if (shift != 0) out.shift(0, shift)
            }
            cmode and 9 == 0 -> { // 0xx0: 32-bit shifted
                out.mnemonic = name
                out.add(OP_VEC, rd, if (q == 1) 5 else 4, 0L)
                out.uimm(imm8.toLong())
                val shift = ((cmode ushr 1) and 3) * 8
                if (shift != 0) out.shift(0, shift)
            }
            cmode and 13 == 8 -> { // 10x0: 16-bit shifted
                out.mnemonic = name
                out.add(OP_VEC, rd, if (q == 1) 3 else 2, 0L)
                out.uimm(imm8.toLong())
                val shift = ((cmode ushr 1) and 1) * 8
                if (shift != 0) out.shift(0, shift)
            }
            cmode and 14 == 12 -> { // 110x: shifting ones
                out.mnemonic = name
                out.add(OP_VEC, rd, if (q == 1) 5 else 4, 0L)
                out.uimm(imm8.toLong())
                out.add(OP_MSL, 0, 0, if (cmode and 1 == 0) 8L else 16L)
            }
            cmode == 14 && op == 0 -> {
                out.mnemonic = "movi"
                out.add(OP_VEC, rd, if (q == 1) 1 else 0, 0L)
                out.uimm(imm8.toLong())
            }
            cmode == 14 -> {
                var mask = 0L
                for (byte in 0 until 8) if (imm8 and (1 shl byte) != 0) mask = mask or (0xFFL shl (byte * 8))
                out.mnemonic = "movi"
                if (q == 1) out.add(OP_VEC, rd, 7, 0L) else out.fpr(rd, FPR_D)
                out.add(OP_SIMD64, 0, 0, mask)
            }
            cmode == 15 -> {
                if (op == 1 && q == 0) return false
                out.mnemonic = "fmov"
                out.add(OP_VEC, rd, if (op == 1) 7 else if (q == 1) 5 else 4, 0L)
                out.add(OP_FIMM, 0, 0, java.lang.Double.doubleToRawLongBits(expandFpImmediate(imm8)))
            }
            else -> return false
        }
        return true
    }

    private fun vectorLogical(word: Int, out: A64Instruction): Boolean {
        val q = bit(word, 30)
        val u = bit(word, 29)
        val size = bits(word, 23, 22)
        val rm = bits(word, 20, 16)
        val rn = bits(word, 9, 5)
        val rd = word and 31
        val arrangement = if (q == 1) 1 else 0
        out.kind = KIND_OTHER
        if (u == 0 && size == 2 && rm == rn) {
            out.mnemonic = "mov"
            out.add(OP_VEC, rd, arrangement, 0L)
            out.add(OP_VEC, rn, arrangement, 0L)
            return true
        }
        out.mnemonic = VECTOR_LOGICAL[u * 4 + size]
        out.add(OP_VEC, rd, arrangement, 0L)
        out.add(OP_VEC, rn, arrangement, 0L)
        out.add(OP_VEC, rm, arrangement, 0L)
        return true
    }

    private fun vectorCopy(word: Int, out: A64Instruction): Boolean {
        val q = bit(word, 30)
        val op = bit(word, 29)
        val imm5 = bits(word, 20, 16)
        val imm4 = bits(word, 14, 11)
        val rn = bits(word, 9, 5)
        val rd = word and 31
        val size = Integer.numberOfTrailingZeros(imm5)
        if (size > 3) return false
        val index = (imm5 ushr (size + 1)).toLong()
        out.kind = KIND_OTHER
        if (op == 1) {
            if (q != 1) return false
            out.mnemonic = "mov"
            out.add(OP_VELEM, rd, size, index)
            out.add(OP_VELEM, rn, size, (imm4 ushr size).toLong())
            return true
        }
        when (imm4) {
            0, 1 -> {
                if (size == 3 && q == 0) return false
                out.mnemonic = "dup"
                out.add(OP_VEC, rd, size * 2 + q, 0L)
                if (imm4 == 0) out.add(OP_VELEM, rn, size, index) else out.gpr(rn, size == 3)
            }
            3 -> {
                if (q != 1) return false
                out.mnemonic = "mov"
                out.add(OP_VELEM, rd, size, index)
                out.gpr(rn, size == 3)
            }
            5 -> {
                if (size == 3 || (size == 2 && q == 0)) return false
                out.mnemonic = "smov"
                out.gpr(rd, q == 1)
                out.add(OP_VELEM, rn, size, index)
                out.writes(rd)
            }
            7 -> {
                val wide = q == 1
                if (wide != (size == 3)) return false
                out.mnemonic = if (size >= 2) "mov" else "umov"
                out.gpr(rd, wide)
                out.add(OP_VELEM, rn, size, index)
                out.writes(rd)
            }
            else -> return false
        }
        return true
    }

    // -------------------------------------------------------------------- tables

    private val ATOMIC_OPERATIONS = arrayOf("add", "clr", "eor", "set", "smax", "smin", "umax", "umin")
    private val LOGICAL_NAMES = arrayOf("and", "bic", "orr", "orn", "eor", "eon", "ands", "bics")
    private val ADD_SUB_NAMES = arrayOf("add", "adds", "sub", "subs")
    private val CARRY_NAMES = arrayOf("adc", "adcs", "sbc", "sbcs")
    private val SELECT_NAMES = arrayOf("csel", "csinc", "csinv", "csneg")
    private val VECTOR_LOGICAL = arrayOf("and", "bic", "orr", "orn", "eor", "bsl", "bit", "bif")
    private val FP_TWO_SOURCE = arrayOf(
        "fmul", "fdiv", "fadd", "fsub", "fmax", "fmin", "fmaxnm", "fminnm", "fnmul"
    )
    private val FP_THREE_SOURCE = arrayOf("fmadd", "fmsub", "fnmadd", "fnmsub")
    private val FP_TO_INT = arrayOf(
        "fcvtns", "fcvtnu", "fcvtps", "fcvtpu", "fcvtms", "fcvtmu", "fcvtzs", "fcvtzu"
    )
    private val FP_ONE_SOURCE = arrayOf(
        "fmov", "fabs", "fneg", "fsqrt", "fcvt", "fcvt", null, "fcvt",
        "frintn", "frintp", "frintm", "frintz", "frinta", null, "frintx", "frinti"
    )
    private val CONDITIONAL_BRANCHES = Array(16) { "b." + A64Instruction.CONDITIONS[it] }

    private const val NAME_STR = 0
    private const val NAME_LDR = 3
    private const val NAME_LDRSB = 6
    private const val NAME_LDRSH = 7
    private const val NAME_LDRSW = 8
    private const val NAME_PRFM = 9

    // Index: str, strb, strh, ldr, ldrb, ldrh, ldrsb, ldrsh, ldrsw, prfm
    private val PLAIN_NAMES = arrayOf("str", "strb", "strh", "ldr", "ldrb", "ldrh", "ldrsb", "ldrsh", "ldrsw", "prfm")
    private val UNSCALED_NAMES =
        arrayOf("stur", "sturb", "sturh", "ldur", "ldurb", "ldurh", "ldursb", "ldursh", "ldursw", "prfum")
    private val UNPRIVILEGED_NAMES =
        arrayOf("sttr", "sttrb", "sttrh", "ldtr", "ldtrb", "ldtrh", "ldtrsb", "ldtrsh", "ldtrsw", "prfm")

    private val PREFETCH_OPERATIONS: Array<String?> = Array(32) { rt ->
        val type = rt ushr 3
        val target = (rt ushr 1) and 3
        if (type == 3) null
        else arrayOf("pld", "pli", "pst")[type] + arrayOf("l1", "l2", "l3", "slc")[target] +
            (if (rt and 1 == 0) "keep" else "strm")
    }

    private val NXS_OPTIONS = arrayOf("oshnxs", "nshnxs", "ishnxs", "synxs")

    private val BARRIER_OPTIONS: Array<String?> = arrayOf(
        null, "oshld", "oshst", "osh", null, "nshld", "nshst", "nsh",
        null, "ishld", "ishst", "ish", null, "ld", "st", "sy"
    )

    private val HINTS: Array<String?> = arrayOfNulls<String>(128).also {
        it[0] = "nop"; it[1] = "yield"; it[2] = "wfe"; it[3] = "wfi"; it[4] = "sev"; it[5] = "sevl"
        it[6] = "dgh"; it[7] = "xpaclri"; it[8] = "pacia1716"; it[10] = "pacib1716"
        it[12] = "autia1716"; it[14] = "autib1716"; it[16] = "esb"; it[17] = "psb csync"
        it[18] = "tsb csync"; it[19] = "gcsb dsync"; it[20] = "csdb"; it[24] = "paciaz"; it[25] = "paciasp"
        it[26] = "pacibz"; it[27] = "pacibsp"; it[28] = "autiaz"; it[29] = "autiasp"
        it[30] = "autibz"; it[31] = "autibsp"; it[32] = "bti"; it[34] = "bti c"
        it[36] = "bti j"; it[38] = "bti jc"
    }

    private fun sysKey(op0: Int, op1: Int, crn: Int, crm: Int, op2: Int) =
        (op0 shl 14) or (op1 shl 11) or (crn shl 7) or (crm shl 3) or op2

    private val SYSTEM_REGISTERS: Map<Int, String> = mapOf(
        sysKey(3, 3, 13, 0, 2) to "TPIDR_EL0",
        sysKey(3, 3, 13, 0, 3) to "TPIDRRO_EL0",
        sysKey(3, 3, 13, 0, 5) to "TPIDR2_EL0",
        sysKey(3, 3, 4, 2, 0) to "NZCV",
        sysKey(3, 3, 4, 4, 0) to "FPCR",
        sysKey(3, 3, 4, 4, 1) to "FPSR",
        sysKey(3, 3, 14, 0, 0) to "CNTFRQ_EL0",
        sysKey(3, 3, 14, 0, 1) to "CNTPCT_EL0",
        sysKey(3, 3, 14, 0, 2) to "CNTVCT_EL0",
        sysKey(3, 3, 0, 0, 1) to "CTR_EL0",
        sysKey(3, 3, 0, 0, 7) to "DCZID_EL0",
        sysKey(3, 0, 0, 0, 0) to "MIDR_EL1"
    )

    private val READ_ONLY_REGISTERS: Set<Int> = setOf(
        sysKey(3, 3, 14, 0, 1), sysKey(3, 3, 14, 0, 2), sysKey(3, 3, 0, 0, 1),
        sysKey(3, 3, 0, 0, 7), sysKey(3, 0, 0, 0, 0)
    )
}
