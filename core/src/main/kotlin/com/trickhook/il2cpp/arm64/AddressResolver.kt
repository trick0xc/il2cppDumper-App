package com.trickhook.il2cpp.arm64

import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_ADD_IMM
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_ADR
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_ADRP
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_BRANCH
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_COND_BRANCH
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_LOAD
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_LOAD_LITERAL
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.KIND_STORE
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.MEM_OFFSET
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.MEM_POST
import com.trickhook.il2cpp.arm64.A64Instruction.Companion.MEM_PRE

/**
 * Finds the absolute addresses a function computes with ADRP (+ ADD / + LDR /
 * + STR), ADR and literal loads.
 *
 * The analysis is a small constant propagation over general registers: ADRP and
 * ADR define a register, `add xd, xn, #imm` carries a known `xn` forward, and
 * every other write (including a call, which clobbers x0-x18 and x30, and any
 * word that does not decode, which clobbers everything) forgets the register.
 * Control flow is followed through the direct branches inside the function:
 * where paths join, a register stays known only if every incoming path agrees on
 * its value; code reached only through an indirect branch (a jump table) starts
 * with nothing known. If the join states do not settle in a few rounds, joins are
 * treated as unknown, which can only lose resolutions, never invent one.
 *
 * Results are kept in primitive arrays on the instance and the instance is
 * reused, so scanning hundreds of thousands of functions allocates almost
 * nothing. Not thread safe: one resolver per thread.
 */
class AddressResolver(private val code: CodeImage) {

    private val instruction = A64Instruction()

    private var labels = IntArray(64)
    private var labelCount = 0
    private var labelValues = LongArray(64 * 31)
    private var labelMasks = IntArray(64)
    private var labelReached = BooleanArray(64)

    private val values = LongArray(31)
    private var mask = 0

    private var resultIndexArray = IntArray(64)
    private var resultAddressArray = LongArray(64)
    private var resultKindArray = ByteArray(64)

    /** Number of resolved accesses from the last [run]. */
    var resultCount = 0
        private set

    /** Instruction index (from the start of the range) of result [i]. */
    fun resultIndex(i: Int): Int = resultIndexArray[i]

    /** Absolute address computed by result [i]. */
    fun resultAddress(i: Int): Long = resultAddressArray[i]

    /** What produced result [i]: one of the `REF_*` constants. */
    fun resultKind(i: Int): Int = resultKindArray[i].toInt()

    /**
     * Analyses the [count] instructions from [start]. The whole range must be
     * code (see [CodeImage.fileOffset]); returns false and finds nothing if not.
     */
    fun run(start: Long, count: Int): Boolean {
        resultCount = 0
        labelCount = 0
        if (count <= 0) return true
        val base = code.fileOffset(start)
        if (base < 0L || code.fileOffset(start + (count - 1) * 4L) < 0L) return false

        // Pre-scan: branch targets inside the range, and whether anything here
        // can define an address at all.
        var definesAddress = false
        for (index in 0 until count) {
            val pc = start + index * 4L
            A64Decoder.decode(code.wordAtOffset(base + index * 4L), pc, instruction)
            when (instruction.kind) {
                KIND_ADRP, KIND_ADR, KIND_LOAD_LITERAL -> definesAddress = true
                KIND_BRANCH, KIND_COND_BRANCH -> {
                    val target = instruction.target
                    if (target >= start && target < start + count * 4L && (target - start) and 3L == 0L) {
                        addLabel(((target - start) ushr 2).toInt())
                    }
                }
            }
        }
        if (!definesAddress) return true
        sortLabels()

        if (labelCount == 0) {
            pass(start, base, count, useLabels = false)
            return true
        }
        java.util.Arrays.fill(labelReached, 0, labelCount, false)
        for (round in 0 until MAX_ROUNDS) {
            if (!pass(start, base, count, useLabels = true)) return true
        }
        // Did not settle: drop everything at every join.
        pass(start, base, count, useLabels = false)
        return true
    }

    private fun addLabel(index: Int) {
        if (labelCount == labels.size) labels = labels.copyOf(labels.size * 2)
        labels[labelCount++] = index
    }

    private fun sortLabels() {
        if (labelCount == 0) return
        java.util.Arrays.sort(labels, 0, labelCount)
        var unique = 1
        for (i in 1 until labelCount) if (labels[i] != labels[unique - 1]) labels[unique++] = labels[i]
        labelCount = unique
        if (labelMasks.size < labelCount) {
            labelMasks = IntArray(labelCount)
            labelReached = BooleanArray(labelCount)
            labelValues = LongArray(labelCount * 31)
        }
    }

    /** One forward walk. Returns true when some join state changed. */
    private fun pass(start: Long, base: Long, count: Int, useLabels: Boolean): Boolean {
        resultCount = 0
        mask = 0
        var reachable = true
        var cursor = 0
        var changed = false
        for (index in 0 until count) {
            if (cursor < labelCount && labels[cursor] == index) {
                val label = cursor++
                if (!useLabels) {
                    mask = 0
                } else if (labelReached[label]) {
                    if (reachable) meetWithLabel(label) else copyFromLabel(label)
                } else if (!reachable) {
                    mask = 0
                }
            } else if (!reachable) {
                mask = 0
            }
            val pc = start + index * 4L
            A64Decoder.decode(code.wordAtOffset(base + index * 4L), pc, instruction)
            step(index)
            if (useLabels && (instruction.kind == KIND_BRANCH || instruction.kind == KIND_COND_BRANCH)) {
                val target = instruction.target
                if (target >= start && target < start + count * 4L && (target - start) and 3L == 0L) {
                    val label = java.util.Arrays.binarySearch(labels, 0, labelCount, ((target - start) ushr 2).toInt())
                    if (label >= 0 && mergeIntoLabel(label)) changed = true
                }
            }
            reachable = !instruction.endsFlow
        }
        return changed
    }

    private fun known(reg: Int): Boolean = reg in 0..30 && (mask ushr reg) and 1 == 1

    /** Records what [instruction] resolves under the current state, then applies its effect. */
    private fun step(index: Int) {
        val insn = instruction
        var defines = -1
        var defined = 0L
        when (insn.kind) {
            KIND_ADRP -> {
                defines = insn.rd
                defined = insn.target
            }
            KIND_ADR -> {
                record(index, insn.target, REF_ADR)
                defines = insn.rd
                defined = insn.target
            }
            KIND_ADD_IMM -> if (known(insn.rn)) {
                val address = values[insn.rn] + insn.immediate
                record(index, address, REF_ADD)
                defines = insn.rd
                defined = address
            }
            KIND_LOAD, KIND_STORE -> if (known(insn.rn)) {
                val reference = if (insn.kind == KIND_LOAD) REF_LOAD else REF_STORE
                when (insn.memMode) {
                    MEM_OFFSET, MEM_PRE -> record(index, values[insn.rn] + insn.immediate, reference)
                    MEM_POST -> record(index, values[insn.rn], reference)
                }
            }
            KIND_LOAD_LITERAL -> record(index, insn.target, REF_LITERAL)
        }
        mask = mask and insn.writeMask.inv()
        if (defines in 0..30) {
            values[defines] = defined
            mask = mask or (1 shl defines)
        }
    }

    private fun record(index: Int, address: Long, kind: Int) {
        if (resultCount == resultIndexArray.size) {
            val grown = resultIndexArray.size * 2
            resultIndexArray = resultIndexArray.copyOf(grown)
            resultAddressArray = resultAddressArray.copyOf(grown)
            resultKindArray = resultKindArray.copyOf(grown)
        }
        resultIndexArray[resultCount] = index
        resultAddressArray[resultCount] = address
        resultKindArray[resultCount] = kind.toByte()
        resultCount++
    }

    private fun agreeing(label: Int): Int {
        val both = mask and labelMasks[label]
        var agree = 0
        var bits = both
        val at = label * 31
        while (bits != 0) {
            val reg = Integer.numberOfTrailingZeros(bits)
            bits = bits and (bits - 1)
            if (values[reg] == labelValues[at + reg]) agree = agree or (1 shl reg)
        }
        return agree
    }

    private fun meetWithLabel(label: Int) {
        mask = agreeing(label)
    }

    private fun copyFromLabel(label: Int) {
        mask = labelMasks[label]
        System.arraycopy(labelValues, label * 31, values, 0, 31)
    }

    private fun mergeIntoLabel(label: Int): Boolean {
        if (!labelReached[label]) {
            labelReached[label] = true
            labelMasks[label] = mask
            System.arraycopy(values, 0, labelValues, label * 31, 31)
            return true
        }
        val merged = agreeing(label)
        if (merged == labelMasks[label]) return false
        labelMasks[label] = merged
        return true
    }

    companion object {
        const val REF_ADD = 1
        const val REF_LOAD = 2
        const val REF_STORE = 3
        const val REF_ADR = 4
        const val REF_LITERAL = 5

        private const val MAX_ROUNDS = 8
    }
}
