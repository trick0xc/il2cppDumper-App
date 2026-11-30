package com.trickhook.il2cpp.arm64

/**
 * One decoded AArch64 instruction.
 *
 * The object is mutable on purpose: [A64Decoder.decode] can refill the same
 * instance for every word of a 150 MB code section without allocating, which is
 * what the cross reference scan does. Callers that keep instructions around (a
 * listing of one method) simply ask for a fresh instance per word.
 *
 * Operands are stored as primitives ([operandKind], [operandReg], [operandAux],
 * [operandValue]) and only turned into text by [text] / [appendText], in the
 * syntax `llvm-objdump` prints (aliases preferred, immediates in hex, no symbol
 * names, absolute branch targets).
 */
class A64Instruction {

    /** Virtual address the instruction was decoded at. PC relative forms use it. */
    var address: Long = 0L
        internal set

    /** The raw little endian word. */
    var word: Int = 0
        internal set

    /** Mnemonic, alias preferred (`mov`, `cmp`, `lsl`...). `.word` when not decoded. */
    var mnemonic: String = WORD
        internal set

    /** Coarse classification for analysis. One of the `KIND_*` constants. */
    var kind: Int = KIND_UNKNOWN
        internal set

    /**
     * Resolved absolute address for branches, ADR/ADRP and literal loads;
     * meaningful only when [hasTarget] is true.
     */
    var target: Long = 0L
        internal set

    var hasTarget: Boolean = false
        internal set

    /**
     * Bit n set means the instruction may write general register n (x0..x30).
     * A call clobbers the caller saved registers; an undecoded word clobbers all
     * of them, because nothing is known about it.
     */
    var writeMask: Int = 0
        internal set

    /** First destination register for [KIND_ADRP], [KIND_ADR], [KIND_ADD_IMM]; Rt for loads and stores. */
    var rd: Int = -1
        internal set

    /** Source register for [KIND_ADD_IMM]; base register for memory accesses. */
    var rn: Int = -1
        internal set

    /** Immediate added by [KIND_ADD_IMM], or the offset of an [MEM_OFFSET] access. */
    var immediate: Long = 0L
        internal set

    /** Addressing mode of a load or store, one of the `MEM_*` constants, or -1. */
    var memMode: Int = -1
        internal set

    /** Access size in bytes of one register of a load or store (0 when unknown). */
    var memSize: Int = 0
        internal set

    // Memory operand detail, used for formatting.
    internal var memIndex: Int = 0
    internal var memIndex64: Boolean = false
    internal var memExtend: Int = 0
    internal var memAmount: Int = 0
    internal var memShowAmount: Boolean = false

    var operandCount: Int = 0
        internal set
    internal val operandKind = IntArray(MAX_OPERANDS)
    internal val operandReg = IntArray(MAX_OPERANDS)
    internal val operandAux = IntArray(MAX_OPERANDS)
    internal val operandValue = LongArray(MAX_OPERANDS)
    internal val operandText = arrayOfNulls<String>(MAX_OPERANDS)

    val isDecoded: Boolean get() = kind != KIND_UNKNOWN

    /** Direct branch or call whose target is known ([B], [BL], B.cond, CBZ, TBZ...). */
    val isDirectBranch: Boolean
        get() = hasTarget && (kind == KIND_BRANCH || kind == KIND_CALL || kind == KIND_COND_BRANCH)

    /** Execution never falls through to the next word. */
    val endsFlow: Boolean
        get() = kind == KIND_BRANCH || kind == KIND_INDIRECT_BRANCH || kind == KIND_RETURN

    internal fun reset(word: Int, address: Long) {
        this.word = word
        this.address = address
        mnemonic = WORD
        kind = KIND_UNKNOWN
        target = 0L
        hasTarget = false
        writeMask = 0
        rd = -1
        rn = -1
        immediate = 0L
        memMode = -1
        memSize = 0
        memIndex = 0
        memIndex64 = false
        memExtend = 0
        memAmount = 0
        memShowAmount = false
        operandCount = 0
    }

    internal fun setUnknown() {
        val keepWord = word
        val keepAddress = address
        reset(keepWord, keepAddress)
        writeMask = ALL_REGISTERS
        add(OP_WORD, 0, 0, keepWord.toLong() and 0xFFFFFFFFL)
    }

    internal fun add(kind: Int, reg: Int, aux: Int, value: Long) {
        val at = operandCount++
        operandKind[at] = kind
        operandReg[at] = reg
        operandAux[at] = aux
        operandValue[at] = value
        operandText[at] = null
    }

    internal fun addText(text: String) {
        add(OP_TEXT, 0, 0, 0L)
        operandText[operandCount - 1] = text
    }

    /** Text as `llvm-objdump` prints it, with a single space after the mnemonic. */
    val text: String get() = StringBuilder(32).also { appendText(it) }.toString()

    override fun toString(): String = text

    fun appendText(out: StringBuilder) {
        out.append(mnemonic)
        for (index in 0 until operandCount) {
            out.append(if (index == 0) " " else ", ")
            appendOperand(out, index)
        }
    }

    private fun appendOperand(out: StringBuilder, index: Int) {
        val reg = operandReg[index]
        val aux = operandAux[index]
        val value = operandValue[index]
        when (operandKind[index]) {
            OP_GPR -> out.append(gprName(reg, aux and GPR_64 != 0, aux and GPR_SP != 0))
            OP_FPR -> out.append(FPR_PREFIX[aux]).append(reg)
            OP_VEC -> out.append('v').append(reg).append(ARRANGEMENTS[aux])
            OP_VELEM -> out.append('v').append(reg).append('.').append(ELEMENT_SUFFIX[aux])
                .append('[').append(value).append(']')
            OP_IMM -> appendHexImmediate(out, value)
            OP_UIMM -> out.append("#0x").append(java.lang.Long.toHexString(value))
            OP_DEC -> out.append('#').append(value)
            OP_SHIFT -> out.append(SHIFT_NAMES[aux]).append(" #").append(value)
            OP_MSL -> out.append("msl #").append(value)
            OP_EXTEND -> {
                out.append(EXTEND_NAMES[aux])
                if (reg != 0) out.append(" #").append(value)
            }
            OP_COND -> out.append(CONDITIONS[aux])
            OP_LABEL -> out.append("0x").append(java.lang.Long.toHexString(value))
            OP_MEM -> appendMemory(out)
            OP_FIMM -> out.append('#').append(formatFloat(java.lang.Double.longBitsToDouble(value)))
            OP_SIMD64 -> out.append('#').append(formatSimd64(value))
            OP_FZERO -> out.append("#0.0")
            OP_TEXT -> out.append(operandText[index])
            OP_WORD -> out.append("0x").append(hex8(value))
        }
    }

    private fun appendMemory(out: StringBuilder) {
        out.append('[').append(gprName(rn, true, true))
        when (memMode) {
            MEM_OFFSET -> {
                if (immediate != 0L) {
                    out.append(", ")
                    appendHexImmediate(out, immediate)
                }
                out.append(']')
            }
            MEM_PRE -> {
                out.append(", ")
                appendHexImmediate(out, immediate)
                out.append("]!")
            }
            MEM_POST -> {
                out.append("], ")
                appendHexImmediate(out, immediate)
            }
            MEM_REGISTER -> {
                out.append(", ").append(gprName(memIndex, memIndex64, false))
                if (memExtend == EXTEND_LSL_INDEX) {
                    if (memShowAmount) out.append(", lsl #").append(memAmount)
                } else {
                    out.append(", ").append(EXTEND_NAMES[memExtend])
                    if (memShowAmount) out.append(" #").append(memAmount)
                }
                out.append(']')
            }
            else -> out.append(']')
        }
    }

    companion object {
        const val WORD = ".word"
        const val MAX_OPERANDS = 6

        const val KIND_UNKNOWN = 0
        const val KIND_OTHER = 1
        const val KIND_BRANCH = 2
        const val KIND_CALL = 3
        const val KIND_COND_BRANCH = 4
        const val KIND_INDIRECT_BRANCH = 5
        const val KIND_INDIRECT_CALL = 6
        const val KIND_RETURN = 7
        const val KIND_ADR = 8
        const val KIND_ADRP = 9
        const val KIND_ADD_IMM = 10
        const val KIND_LOAD = 11
        const val KIND_STORE = 12
        const val KIND_TRAP = 13
        const val KIND_LOAD_LITERAL = 14

        const val MEM_OFFSET = 0
        const val MEM_PRE = 1
        const val MEM_POST = 2
        const val MEM_REGISTER = 3
        const val MEM_BASE_ONLY = 4

        /** x0..x30, i.e. everything but the zero register / SP slot. */
        const val ALL_REGISTERS = 0x7FFFFFFF

        /** x0..x18 and x30: what a call may change under AAPCS64. */
        const val CALL_CLOBBERED = 0x0007FFFF or (1 shl 30)

        internal const val OP_GPR = 1
        internal const val OP_FPR = 2
        internal const val OP_VEC = 3
        internal const val OP_VELEM = 4
        internal const val OP_IMM = 5
        internal const val OP_UIMM = 6
        internal const val OP_DEC = 7
        internal const val OP_SHIFT = 8
        internal const val OP_EXTEND = 9
        internal const val OP_COND = 10
        internal const val OP_LABEL = 11
        internal const val OP_MEM = 12
        internal const val OP_FIMM = 13
        internal const val OP_SIMD64 = 14
        internal const val OP_TEXT = 15
        internal const val OP_WORD = 16
        internal const val OP_FZERO = 17
        internal const val OP_MSL = 18

        internal const val GPR_64 = 1
        internal const val GPR_SP = 2

        internal const val FPR_B = 0
        internal const val FPR_H = 1
        internal const val FPR_S = 2
        internal const val FPR_D = 3
        internal const val FPR_Q = 4

        /** Index into [EXTEND_NAMES] used by register offset addressing for plain `lsl`. */
        internal const val EXTEND_LSL_INDEX = 8

        internal val FPR_PREFIX = charArrayOf('b', 'h', 's', 'd', 'q')
        internal val ARRANGEMENTS = arrayOf(".8b", ".16b", ".4h", ".8h", ".2s", ".4s", ".1d", ".2d")
        internal val ELEMENT_SUFFIX = charArrayOf('b', 'h', 's', 'd')
        internal val SHIFT_NAMES = arrayOf("lsl", "lsr", "asr", "ror")
        internal val EXTEND_NAMES = arrayOf("uxtb", "uxth", "uxtw", "uxtx", "sxtb", "sxth", "sxtw", "sxtx", "lsl")
        val CONDITIONS = arrayOf(
            "eq", "ne", "hs", "lo", "mi", "pl", "vs", "vc",
            "hi", "ls", "ge", "lt", "gt", "le", "al", "nv"
        )

        private val X_NAMES = Array(32) { if (it == 31) "xzr" else "x$it" }
        private val W_NAMES = Array(32) { if (it == 31) "wzr" else "w$it" }

        fun gprName(reg: Int, is64: Boolean, spAllowed: Boolean): String = when {
            reg == 31 && spAllowed -> if (is64) "sp" else "wsp"
            is64 -> X_NAMES[reg and 31]
            else -> W_NAMES[reg and 31]
        }

        internal fun hex8(value: Long): String {
            val digits = java.lang.Long.toHexString(value and 0xFFFFFFFFL)
            return if (digits.length >= 8) digits else "0".repeat(8 - digits.length) + digits
        }

        internal fun appendHexImmediate(out: StringBuilder, value: Long) {
            if (value < 0L) {
                out.append("#-0x")
                // Long.MIN_VALUE has no positive counterpart; print it unsigned.
                out.append(if (value == Long.MIN_VALUE) "8000000000000000" else java.lang.Long.toHexString(-value))
            } else {
                out.append("#0x").append(java.lang.Long.toHexString(value))
            }
        }

        /** `%.8f`, the way LLVM prints floating point immediates. */
        internal fun formatFloat(value: Double): String = String.format(java.util.Locale.ROOT, "%.8f", value)

        /** C's `%#016llx`, which is what LLVM uses for the 64-bit byte mask immediate. */
        internal fun formatSimd64(value: Long): String {
            if (value == 0L) return "0000000000000000"
            val digits = java.lang.Long.toHexString(value)
            val padded = if (digits.length < 14) "0".repeat(14 - digits.length) + digits else digits
            return "0x$padded"
        }
    }
}
