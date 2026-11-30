package com.trickhook.il2cpp.arm64

import com.trickhook.il2cpp.elf.ElfImage

/**
 * Names of imported functions, as seen from the code: GOT slots filled by
 * `R_AARCH64_JUMP_SLOT` / `R_AARCH64_GLOB_DAT` / `R_AARCH64_ABS64` relocations
 * against a named dynamic symbol, and PLT stubs that jump through those slots.
 *
 * Only the classic `DT_RELA` and `DT_JMPREL` tables are read. Lazy binding slots
 * always live in `DT_JMPREL`, so calls into the PLT resolve on every image; a
 * `GLOB_DAT` that only exists in an Android packed (`APS2`) table is not named.
 */
class ImportTable(private val code: CodeImage) {

    private val elf: ElfImage = code.elf

    /** GOT slot address -> symbol name. */
    val gotNames: Map<Long, String> by lazy { readRelocations() }

    private fun readRelocations(): Map<Long, String> {
        val names = HashMap<Long, String>()
        runCatching { readTable(DT_JMPREL, DT_PLTRELSZ, names) }
        runCatching { readTable(DT_RELA, DT_RELASZ, names) }
        return names
    }

    private fun readTable(tableTag: Long, sizeTag: Long, into: MutableMap<Long, String>) {
        val tableVa = elf.dynamicValue(tableTag) ?: return
        val size = elf.dynamicValue(sizeTag) ?: return
        val offset = elf.mapVaToOffset(tableVa)
        if (offset < 0L || size <= 0L) return
        val source = elf.source
        val count = minOf(size, source.size - offset) / RELA_SIZE
        val bias = if (elf.isDumped) elf.imageBase else 0L
        for (index in 0 until count) {
            val at = offset + index * RELA_SIZE
            val info = source.int64At(at + 8)
            val type = info and 0xFFFFFFFFL
            if (type != R_AARCH64_JUMP_SLOT && type != R_AARCH64_GLOB_DAT && type != R_AARCH64_ABS64) continue
            val symbol = (info ushr 32).toInt()
            if (symbol <= 0 || symbol >= elf.symbols.size) continue
            val name = elf.symbols[symbol].name
            if (name.isEmpty()) continue
            into.putIfAbsent(source.int64At(at) + bias, name)
        }
    }

    /**
     * Name of the import a PLT stub at [address] jumps to, or null when the words
     * there are not the canonical `adrp x16 / ldr x17 / add x16 / br x17` stub.
     */
    fun pltTargetName(address: Long): String? {
        val slot = pltSlot(address)
        return if (slot < 0L) null else gotNames[slot]
    }

    /** GOT slot a PLT stub at [address] loads from, or -1. */
    fun pltSlot(address: Long): Long {
        val offset = code.fileOffset(address)
        if (offset < 0L || code.fileOffset(address + 12) < 0L) return -1L
        val probe = A64Instruction()
        A64Decoder.decode(code.wordAtOffset(offset), address, probe)
        if (probe.kind != A64Instruction.KIND_ADRP || probe.rd != 16) return -1L
        val page = probe.target
        A64Decoder.decode(code.wordAtOffset(offset + 4), address + 4, probe)
        if (probe.kind != A64Instruction.KIND_LOAD || probe.rn != 16 || probe.rd != 17 ||
            probe.memMode != A64Instruction.MEM_OFFSET
        ) {
            return -1L
        }
        val slot = page + probe.immediate
        A64Decoder.decode(code.wordAtOffset(offset + 12), address + 12, probe)
        if (probe.kind != A64Instruction.KIND_INDIRECT_BRANCH || probe.rn != 17) return -1L
        return slot
    }

    private companion object {
        const val DT_PLTRELSZ = 2L
        const val DT_RELA = 7L
        const val DT_RELASZ = 8L
        const val DT_JMPREL = 23L
        const val RELA_SIZE = 24L
        const val R_AARCH64_ABS64 = 257L
        const val R_AARCH64_GLOB_DAT = 1025L
        const val R_AARCH64_JUMP_SLOT = 1026L
    }
}
