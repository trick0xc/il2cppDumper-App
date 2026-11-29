package com.trickhook.il2cpp.arm64

import com.trickhook.il2cpp.elf.ElfImage
import com.trickhook.il2cpp.il2cpp.Il2CppExecutor

/** A named code address. [address] is in the image's address space; [rva] is what IDA / Frida offsets use. */
data class MethodRef(
    val address: Long,
    val rva: Long,
    val name: String,
    /** How many other names share this exact body (identical code folding, shared generics). */
    val aliases: Int
)

/** One instruction of a listing. [comment] is only set for what was actually resolved. */
class ListingLine(
    val instruction: A64Instruction,
    val comment: String?
) {
    val address: Long get() = instruction.address
    val word: Int get() = instruction.word
    val text: String get() = instruction.text
}

class Disassembly(
    /** The method the listing starts in, null when [start] is not inside a known method. */
    val method: MethodRef?,
    val start: Long,
    val endExclusive: Long,
    /** True when the listing stopped at the instruction cap before the method's end. */
    val truncated: Boolean,
    /** Why these bytes cannot be trusted (packed / encrypted code), or null. */
    val unreliableReason: String?,
    val lines: List<ListingLine>
)

/** A place in the code: the method that contains it and the instruction address. */
data class CodeSite(val method: MethodRef, val siteAddress: Long)

data class StringReference(
    val literal: String,
    val slotAddress: Long,
    val site: CodeSite
)

/** Outcome of [MethodAnalyzer.open]. */
sealed class AnalyzerOpenResult {
    class Ready(val analyzer: MethodAnalyzer) : AnalyzerOpenResult()

    /** The image cannot be analysed; [reason] is user facing. */
    class Unsupported(val reason: String) : AnalyzerOpenResult()
}

/** Called while an index is built; [done] of [total] functions scanned. */
fun interface ScanProgress {
    fun update(done: Int, total: Int)
}

/**
 * Cpp2IL-lite: disassembly, annotation and cross references over the methods of
 * an arm64 IL2CPP library.
 *
 * - [disassemble] decodes one method body (from its start to the next known code
 *   address, at most [maxInstructions]) and annotates calls with method / import
 *   names and ADRP based accesses with the string literal, TypeInfo, MethodInfo,
 *   FieldInfo or symbol they resolve to. Nothing that was not resolved is
 *   annotated: a load through `this` or any other runtime pointer stays bare.
 * - [callersOf] answers from a call index built once, on first use (or by
 *   [prepareCallIndex]); [stringReferences] and [referencesTo] from a data
 *   reference index built the same way. Both indexes are primitive arrays in CSR
 *   form: about 8 bytes per call site / data reference, nothing per instruction.
 *
 * Code bytes are read through the image's [com.trickhook.il2cpp.io.ByteSource]
 * one word at a time, so a mapped library is never copied onto the heap.
 */
class MethodAnalyzer internal constructor(
    val code: CodeImage,
    val functions: FunctionTable,
    val slots: SlotTable,
    val maxInstructions: Int = DEFAULT_MAX_INSTRUCTIONS
) {

    val elf: ElfImage get() = code.elf

    val imports: ImportTable = ImportTable(code)

    /** Functions skipped by the last index build because their bytes are unreliable. */
    @Volatile
    var skippedUnreliable: Int = 0
        private set

    // ------------------------------------------------------------------ lookup

    fun rva(address: Long): Long = elf.rva(address)

    private fun ref(function: Int): MethodRef {
        val address = functions.starts[function]
        return MethodRef(address, rva(address), functions.functionName(function), functions.aliasCount(function) - 1)
    }

    /** The method whose body starts exactly at [address]. */
    fun methodAt(address: Long): MethodRef? = functions.functionAt(address).takeIf { it >= 0 }?.let { ref(it) }

    /** The method whose body contains [address], or null. */
    fun methodContaining(address: Long): MethodRef? {
        val function = functions.functionContaining(address)
        if (function < 0 || address >= bodyEnd(function)) return null
        return ref(function)
    }

    /** Every name registered at the body starting at [address] (shared bodies have several). */
    fun namesAt(address: Long): List<String> {
        val function = functions.functionAt(address)
        if (function < 0) return emptyList()
        val first = functions.primaryEntry(function)
        return (first until first + functions.aliasCount(function)).map { functions.entryName(it) }
    }

    /**
     * Methods whose full name (`Namespace.Type$$Method`) contains [query],
     * ignoring case, in address order. At most [limit] results.
     */
    fun findMethods(query: String, limit: Int = 50): List<MethodRef> {
        if (query.isEmpty() || limit <= 0) return emptyList()
        val out = ArrayList<MethodRef>()
        for (entry in 0 until functions.entryCount) {
            val name = functions.entryName(entry)
            if (!name.contains(query, ignoreCase = true)) continue
            val address = functions.entryAddress(entry)
            val function = functions.functionAt(address)
            out += MethodRef(address, rva(address), name, functions.aliasCount(function) - 1)
            if (out.size >= limit) break
        }
        return out
    }

    /** End (exclusive) of the body of starts[function]. */
    internal fun bodyEnd(function: Int): Long {
        val start = functions.starts[function]
        val segmentEnd = code.codeEnd(start)
        if (segmentEnd < 0L) return start
        var end = segmentEnd
        val next = functions.nextStart(function)
        if (next in (start + 1) until end) end = next
        val cap = start + maxInstructions.toLong() * 4L
        return minOf(end, cap)
    }

    // ------------------------------------------------------------ disassembly

    /**
     * Disassembles the method containing [address] (from its first instruction),
     * or, when [address] is not inside a known method, from [address] up to the
     * next known code address or the instruction cap.
     */
    fun disassemble(address: Long): Disassembly {
        val function = functions.functionContaining(address)
        if (function >= 0 && address < bodyEnd(function)) {
            val start = functions.starts[function]
            val naturalEnd = naturalEnd(function)
            val end = bodyEnd(function)
            return disassembleRange(start, end, ref(function), truncated = end < naturalEnd)
        }
        if (!code.isCode(address)) {
            return Disassembly(null, address, address, false, null, emptyList())
        }
        val next = if (function + 1 < functions.functionCount) functions.starts[function + 1] else Long.MAX_VALUE
        val natural = minOf(code.codeEnd(address), next)
        val end = minOf(natural, address + maxInstructions.toLong() * 4L)
        return disassembleRange(address and 3L.inv(), end, null, truncated = end < natural)
    }

    private fun naturalEnd(function: Int): Long {
        val start = functions.starts[function]
        val segmentEnd = code.codeEnd(start)
        val next = functions.nextStart(function)
        return if (next in (start + 1) until segmentEnd) next else segmentEnd
    }

    private fun disassembleRange(start: Long, end: Long, method: MethodRef?, truncated: Boolean): Disassembly {
        val count = ((end - start) / 4L).toInt()
        val base = code.fileOffset(start)
        if (count <= 0 || base < 0L) return Disassembly(method, start, start, false, null, emptyList())

        val comments = arrayOfNulls<String>(count)
        val resolver = AddressResolver(code)
        resolver.run(start, count)
        for (i in 0 until resolver.resultCount) {
            val index = resolver.resultIndex(i)
            val description = describeData(resolver.resultAddress(i), resolver.resultKind(i))
            if (description != null && comments[index] == null) comments[index] = description
        }

        val lines = ArrayList<ListingLine>(count)
        for (index in 0 until count) {
            val pc = start + index * 4L
            val instruction = A64Decoder.decode(code.wordAtOffset(base + index * 4L), pc)
            var comment = comments[index]
            if (comment == null && instruction.isDirectBranch) {
                val target = instruction.target
                if (target < start || target >= end) comment = describeCode(target)
            }
            lines += ListingLine(instruction, comment)
        }
        return Disassembly(method, start, end, truncated, code.unreliableReason(start, end - start), lines)
    }

    /** Name for a branch target outside the current body: method, method+offset or import stub. */
    fun describeCode(target: Long): String? {
        val function = functions.functionContaining(target)
        if (function >= 0 && target < bodyEnd(function)) {
            val delta = target - functions.starts[function]
            val name = functions.functionName(function)
            return if (delta == 0L) name else "$name+0x${java.lang.Long.toHexString(delta)}"
        }
        imports.pltTargetName(target)?.let { return "$it@plt" }
        return null
    }

    /**
     * What a resolved data address is: a metadata slot, a GOT entry, a function,
     * or, failing all of those, just the address and the section it is in.
     */
    fun describeData(address: Long, kind: Int = AddressResolver.REF_LOAD): String? {
        val slot = slots.slotAt(address)
        if (slot >= 0) return slots.describe(slot)
        imports.gotNames[address]?.let { return "GOT[$it]" }
        if (code.isCode(address)) {
            val name = describeCode(address)
            // ADD / ADR compute the address itself (a function pointer); a load reads code bytes.
            if (name != null) {
                return if (kind == AddressResolver.REF_ADD || kind == AddressResolver.REF_ADR) "&$name" else name
            }
        }
        val section = code.sectionName(address)
        val hex = "0x" + java.lang.Long.toHexString(rva(address))
        return if (section != null) "$hex ($section)" else hex
    }

    // ------------------------------------------------------------ cross refs

    private class CallIndex(val offsets: IntArray, val callers: IntArray, val sites: IntArray)

    private class DataIndex(val offsets: IntArray, val functions: IntArray, val sites: IntArray)

    private val callIndexLock = Any()
    private val dataIndexLock = Any()

    @Volatile
    private var callIndex: CallIndex? = null

    @Volatile
    private var dataIndex: DataIndex? = null

    val isCallIndexReady: Boolean get() = callIndex != null

    val isDataIndexReady: Boolean get() = dataIndex != null

    /** Builds the call index now (it is otherwise built by the first [callersOf]). */
    fun prepareCallIndex(progress: ScanProgress? = null) {
        if (callIndex != null) return
        synchronized(callIndexLock) {
            if (callIndex == null) callIndex = buildCallIndex(progress)
        }
    }

    /** Builds the data reference index now (otherwise built by the first query). */
    fun prepareDataIndex(progress: ScanProgress? = null) {
        if (dataIndex != null) return
        synchronized(dataIndexLock) {
            if (dataIndex == null) dataIndex = buildDataIndex(progress)
        }
    }

    /**
     * Every `bl` / tail `b` to the method starting at [methodAddress], one entry per
     * call site, in caller address order.
     */
    fun callersOf(methodAddress: Long): List<CodeSite> {
        val target = functions.functionAt(methodAddress)
        if (target < 0) return emptyList()
        prepareCallIndex()
        val index = callIndex!!
        val out = ArrayList<CodeSite>(index.offsets[target + 1] - index.offsets[target])
        for (at in index.offsets[target] until index.offsets[target + 1]) {
            val caller = index.callers[at]
            out += CodeSite(ref(caller), functions.starts[caller] + index.sites[at] * 4L)
        }
        return out
    }

    /** Code sites whose ADRP based access resolves to exactly [dataAddress] (a metadata slot). */
    fun referencesTo(dataAddress: Long): List<CodeSite> {
        val slot = slots.slotAt(dataAddress)
        if (slot < 0) return emptyList()
        prepareDataIndex()
        return sitesOfSlot(slot)
    }

    private fun sitesOfSlot(slot: Int): List<CodeSite> {
        val index = dataIndex!!
        val out = ArrayList<CodeSite>(index.offsets[slot + 1] - index.offsets[slot])
        for (at in index.offsets[slot] until index.offsets[slot + 1]) {
            val function = index.functions[at]
            out += CodeSite(ref(function), functions.starts[function] + index.sites[at] * 4L)
        }
        return out
    }

    /**
     * Code that loads a string literal containing [text] (whole literal when
     * [exact]). At most [limit] results.
     */
    fun stringReferences(
        text: String,
        ignoreCase: Boolean = false,
        exact: Boolean = false,
        limit: Int = 500
    ): List<StringReference> {
        prepareDataIndex()
        val out = ArrayList<StringReference>()
        for (slot in 0 until slots.size) {
            if (slots.usage(slot) != SlotTable.USAGE_STRING_LITERAL) continue
            val literal = slots.literal(slot) ?: continue
            val matches = if (exact) literal.equals(text, ignoreCase) else literal.contains(text, ignoreCase)
            if (!matches) continue
            for (site in sitesOfSlot(slot)) {
                out += StringReference(literal, slots.addresses[slot], site)
                if (out.size >= limit) return out
            }
        }
        return out
    }

    private fun scannable(function: Int, end: Long): Boolean {
        val start = functions.starts[function]
        if (end <= start || code.fileOffset(start) < 0L) return false
        return code.unreliableReason(start, end - start) == null
    }

    private fun buildCallIndex(progress: ScanProgress?): CallIndex {
        val total = functions.functionCount
        val counts = IntArray(total + 1)
        var skipped = 0
        // Pass 1 counts call sites per callee, pass 2 fills them in place. The scan
        // only needs the B / BL opcode bits, so it does not decode anything else.
        for (pass in 0..1) {
            val fill = if (pass == 1) counts.copyOf() else null
            val callers = if (pass == 1) IntArray(counts[total]) else null
            val sites = if (pass == 1) IntArray(counts[total]) else null
            for (function in 0 until total) {
                if (progress != null && function and 0xFFF == 0) progress.update(function + pass * total, total * 2)
                val start = functions.starts[function]
                val end = bodyEnd(function)
                if (!scannable(function, end)) {
                    if (pass == 0 && end > start) skipped++
                    continue
                }
                val base = code.fileOffset(start)
                val words = ((end - start) / 4L).toInt()
                for (i in 0 until words) {
                    val word = code.wordAtOffset(base + i * 4L)
                    if (word and 0x7C000000 != 0x14000000) continue
                    val pc = start + i * 4L
                    val target = pc + (((word shl 6) shr 6).toLong() shl 2)
                    val isCall = word < 0
                    if (!isCall && target >= start && target < end) continue
                    val callee = functions.functionAt(target)
                    if (callee < 0 || (!isCall && callee == function)) continue
                    if (fill == null) {
                        counts[callee]++
                    } else {
                        val at = fill[callee]++
                        callers!![at] = function
                        sites!![at] = i
                    }
                }
            }
            if (pass == 0) {
                // Exclusive prefix sum: counts becomes the offsets array.
                var running = 0
                for (i in 0 until total) {
                    val c = counts[i]
                    counts[i] = running
                    running += c
                }
                counts[total] = running
            } else {
                skippedUnreliable = skipped
                progress?.update(total * 2, total * 2)
                return CallIndex(counts, callers!!, sites!!)
            }
        }
        error("unreachable")
    }

    private fun buildDataIndex(progress: ScanProgress?): DataIndex {
        val total = functions.functionCount
        var slotsOf = IntArray(1024)
        var functionsOf = IntArray(1024)
        var sitesOf = IntArray(1024)
        var size = 0
        val resolver = AddressResolver(code)
        var skipped = 0
        if (slots.size > 0) {
            for (function in 0 until total) {
                if (progress != null && function and 0xFFF == 0) progress.update(function, total)
                val start = functions.starts[function]
                val end = bodyEnd(function)
                if (!scannable(function, end)) {
                    if (end > start) skipped++
                    continue
                }
                if (!resolver.run(start, ((end - start) / 4L).toInt())) continue
                var lastSlot = -1
                var lastSite = -1
                for (i in 0 until resolver.resultCount) {
                    val slot = slots.slotAt(resolver.resultAddress(i))
                    if (slot < 0) continue
                    val site = resolver.resultIndex(i)
                    if (slot == lastSlot && site == lastSite) continue
                    lastSlot = slot
                    lastSite = site
                    if (size == slotsOf.size) {
                        val grown = size + (size ushr 1)
                        slotsOf = slotsOf.copyOf(grown)
                        functionsOf = functionsOf.copyOf(grown)
                        sitesOf = sitesOf.copyOf(grown)
                    }
                    slotsOf[size] = slot
                    functionsOf[size] = function
                    sitesOf[size] = site
                    size++
                }
            }
        }
        // Counting sort by slot into CSR form; entries stay in function order.
        val offsets = IntArray(slots.size + 1)
        for (i in 0 until size) offsets[slotsOf[i] + 1]++
        for (i in 0 until slots.size) offsets[i + 1] += offsets[i]
        val fill = offsets.copyOf()
        val sortedFunctions = IntArray(size)
        val sortedSites = IntArray(size)
        for (i in 0 until size) {
            val at = fill[slotsOf[i]]++
            sortedFunctions[at] = functionsOf[i]
            sortedSites[at] = sitesOf[i]
        }
        skippedUnreliable = maxOf(skippedUnreliable, skipped)
        progress?.update(total, total)
        return DataIndex(offsets, sortedFunctions, sortedSites)
    }

    companion object {
        const val DEFAULT_MAX_INSTRUCTIONS = 20_000

        const val ONLY_ARM64 =
            "Analise de codigo so suporta arm64 (AArch64); esta biblioteca e ARM 32 bits ou outra arquitetura."

        /** Opens the analysis for a loaded IL2CPP image. 32-bit images are refused, not mis-decoded. */
        fun open(executor: Il2CppExecutor, maxInstructions: Int = DEFAULT_MAX_INSTRUCTIONS): AnalyzerOpenResult {
            val elf = executor.binary.elf
            val code = CodeImage(elf)
            unsupportedReason(code)?.let { return AnalyzerOpenResult.Unsupported(it) }
            return AnalyzerOpenResult.Ready(
                MethodAnalyzer(code, Il2CppSymbols.functions(executor, code), Il2CppSymbols.slots(executor), maxInstructions)
            )
        }

        /** Opens the analysis over an arbitrary ELF with caller supplied names (tests, tools). */
        fun open(
            elf: ElfImage,
            functions: FunctionTable,
            slots: SlotTable = SlotTable.EMPTY,
            maxInstructions: Int = DEFAULT_MAX_INSTRUCTIONS
        ): AnalyzerOpenResult {
            val code = CodeImage(elf)
            unsupportedReason(code)?.let { return AnalyzerOpenResult.Unsupported(it) }
            return AnalyzerOpenResult.Ready(MethodAnalyzer(code, functions, slots, maxInstructions))
        }

        private fun unsupportedReason(code: CodeImage): String? = when {
            !code.isArm64 -> "$ONLY_ARM64 (e_machine=${code.elf.machine}, ${if (code.elf.is64) "64" else "32"} bits)"
            code.codeRanges.isEmpty() -> "Nenhum segmento executavel na imagem."
            else -> null
        }
    }
}
