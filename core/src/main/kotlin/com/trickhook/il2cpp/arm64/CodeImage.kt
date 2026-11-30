package com.trickhook.il2cpp.arm64

import com.trickhook.il2cpp.elf.ElfImage

/**
 * Read access to the executable part of an ELF image by virtual address.
 *
 * Words are read straight from [ElfImage.source], one `int32At` at a time, so a
 * mapped 150 MB `.text` never has to be copied onto the heap. Only `PT_LOAD`
 * segments with the execute flag count as code, and only their file backed
 * part: bytes past `p_filesz` do not exist in the file.
 */
class CodeImage(val elf: ElfImage) {

    private val starts: LongArray
    private val ends: LongArray
    private val offsets: LongArray

    init {
        val code = elf.segments.filter { it.type == PT_LOAD && it.flags and PF_X != 0 && it.fileSize > 0L }
            .sortedBy { it.vaddr }
        starts = LongArray(code.size) { code[it].vaddr }
        ends = LongArray(code.size) { code[it].vaddr + code[it].fileSize }
        offsets = LongArray(code.size) { code[it].offset }
    }

    val isArm64: Boolean get() = elf.is64 && elf.machine == EM_AARCH64

    /** Executable ranges as (start, endExclusive) pairs, sorted. */
    val codeRanges: List<LongRange> get() = starts.indices.map { starts[it] until ends[it] }

    private fun segmentOf(address: Long): Int {
        for (index in starts.indices) {
            if (address >= starts[index] && address < ends[index]) return index
        }
        return -1
    }

    fun isCode(address: Long): Boolean = segmentOf(address) >= 0

    /** End (exclusive) of the executable segment holding [address], or -1. */
    fun codeEnd(address: Long): Long {
        val segment = segmentOf(address)
        return if (segment < 0) -1L else ends[segment]
    }

    /** File offset of a code address, or -1 when it is not in an executable segment. */
    fun fileOffset(address: Long): Long {
        val segment = segmentOf(address)
        if (segment < 0) return -1L
        val offset = address - starts[segment] + offsets[segment]
        return if (offset + 4 <= elf.source.size) offset else -1L
    }

    /** The word at [address]. The caller must have checked [isCode] / [fileOffset]. */
    fun wordAtOffset(offset: Long): Int = elf.source.int32At(offset)

    /**
     * Why the bytes of `[address, address + length)` cannot be trusted, or null.
     * A packed library can leave parts of `.text` encrypted; decoding those would
     * produce confident nonsense.
     */
    fun unreliableReason(address: Long, length: Long): String? {
        if (elf.unreliable.isEmpty) return null
        val offset = fileOffset(address)
        if (offset < 0L) return null
        return elf.unreliable.reasonFor(offset, length)
    }

    /** Name of the section holding [address], when the image has section headers. */
    fun sectionName(address: Long): String? {
        for (section in elf.sections) {
            if (section.addr != 0L && address >= section.addr && address < section.addr + section.size) {
                return section.name.ifEmpty { null }
            }
        }
        return null
    }

    companion object {
        const val EM_AARCH64 = 183
        private const val PT_LOAD = 1
        private const val PF_X = 1
    }
}
