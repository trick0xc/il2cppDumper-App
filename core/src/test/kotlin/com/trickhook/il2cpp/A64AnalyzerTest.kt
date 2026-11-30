package com.trickhook.il2cpp

import com.trickhook.il2cpp.arm64.A64Decoder
import com.trickhook.il2cpp.arm64.AnalyzerOpenResult
import com.trickhook.il2cpp.arm64.FunctionTable
import com.trickhook.il2cpp.arm64.ImportTable
import com.trickhook.il2cpp.arm64.ListingWriter
import com.trickhook.il2cpp.arm64.MethodAnalyzer
import com.trickhook.il2cpp.arm64.SlotTable
import com.trickhook.il2cpp.elf.ElfImage
import java.io.StringWriter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class A64AnalyzerTest {

    /**
     * Synthetic program, assembled with GNU as and linked at .text = 0x10000,
     * .data = 0x21000 (see the listing in each comment). Data slots:
     * slotStr = 0x21010, slotType = 0x21018, slotStr2 = 0x22020.
     */
    private val program = longArrayOf(
        // A @ 0x10000
        0xa9bf7bfd, // stp x29, x30, [sp, #-0x10]!
        0xb0000088, // adrp x8, 0x21000
        0xf9400900, // ldr x0, [x8, #0x10]          -> slotStr
        0x9400000b, // bl 0x10038 <B>
        0xb0000089, // adrp x9, 0x21000
        0x91006129, // add x9, x9, #0x18            -> slotType
        0xf9400121, // ldr x1, [x9]                 -> slotType (ADRP+ADD+LDR)
        0xb4000060, // cbz x0, 0x10028
        0xd000008a, // adrp x10, 0x22000
        0x14000002, // b 0x1002c
        0xb000008a, // adrp x10, 0x21000            (other path, other page)
        0xf9401142, // ldr x2, [x10, #0x20]         paths disagree: unresolved
        0xa8c17bfd, // ldp x29, x30, [sp], #0x10
        0x14000005, // b 0x10048 <C>                tail call
        // B @ 0x10038
        0xb0000088, // adrp x8, 0x21000
        0x94000003, // bl 0x10048 <C>               clobbers x8
        0xf9400900, // ldr x0, [x8, #0x10]          unresolved
        0xd65f03c0, // ret
        // C @ 0x10048
        0xd0000093, // adrp x19, 0x22000
        0x97fffffb, // bl 0x10038 <B>               x19 is callee saved
        0xf9401260, // ldr x0, [x19, #0x20]         -> slotStr2
        0xaa0003f3, // mov x19, x0
        0xf9400661, // ldr x1, [x19, #0x8]          unresolved (runtime pointer)
        0xd65f03c0, // ret
        // D @ 0x10060
        0xb0000094, // adrp x20, 0x21000
        0xf9400e80, // ldr x0, [x20, #0x18]         loop head, back edge agrees -> slotType
        0x71000421, // subs w1, w1, #0x1
        0x54ffffc1, // b.ne 0x10064
        0x97ffffe4, // bl 0x10000 <A>
        0xd65f03c0, // ret
        // E @ 0x10078
        0xb0000095, // adrp x21, 0x21000
        0xf9400ea0, // ldr x0, [x21, #0x18]         back edge overwrote x21: unresolved
        0xaa0003f5, // mov x21, x0
        0xb5ffffc0, // cbnz x0, 0x1007c
        0xd65f03c0, // ret
        // PLT style stub @ 0x1008c
        0xb0000090, // adrp x16, 0x21000
        0xf9401611, // ldr x17, [x16, #0x28]
        0x9100a210, // add x16, x16, #0x28
        0xd61f0220 // br x17
    )

    private val names = mapOf(
        0x10000L to "Game.Player\$\$Awake",
        0x10038L to "Game.Player\$\$Update",
        0x10048L to "Game.Enemy\$\$Attack",
        0x10060L to "Game.Enemy\$\$Loop",
        0x10078L to "Game.Enemy\$\$Spin"
    )

    private val slotTable = SlotTable.of(
        mapOf(
            0x21010L to (SlotTable.USAGE_STRING_LITERAL to "Hello\nWorld"),
            0x21018L to (SlotTable.USAGE_TYPE_INFO to "Game.Player_TypeInfo"),
            0x22020L to (SlotTable.USAGE_STRING_LITERAL to "Attack!")
        )
    )

    private fun analyzer(): MethodAnalyzer {
        val elf = ElfImage.parse(SyntheticElf.arm64(0x10000L, program.map { it.toInt() }.toIntArray(), 0x21000L, 0x2000))
        val result = MethodAnalyzer.open(elf, FunctionTable.ofNames(names), slotTable)
        return assertIs<AnalyzerOpenResult.Ready>(result).analyzer
    }

    private fun comments(address: Long): Map<Long, String?> =
        analyzer().disassemble(address).lines.associate { it.address to it.comment }

    @Test
    fun adrpPairsResolveToSlots() {
        val a = comments(0x10000L)
        assertEquals("\"Hello\\nWorld\"", a[0x10008L])
        assertEquals("Game.Player\$\$Update", a[0x1000cL])
        assertEquals("Game.Player_TypeInfo", a[0x10014L])
        assertEquals("Game.Player_TypeInfo", a[0x10018L])
        assertNull(a[0x1002cL], "conflicting paths must not be resolved")
        assertEquals("Game.Enemy\$\$Attack", a[0x10034L])
        assertNull(a[0x10024L], "a local branch is not annotated")
        // Only lines that resolved something carry a comment.
        assertEquals(setOf(0x10008L, 0x1000cL, 0x10014L, 0x10018L, 0x10034L), a.filterValues { it != null }.keys)
    }

    @Test
    fun registerTrackingRespectsCallsLoopsAndOverwrites() {
        assertNull(comments(0x10038L)[0x10040L], "x8 is caller saved, the bl clobbers it")
        val c = comments(0x10048L)
        assertEquals("\"Attack!\"", c[0x10050L])
        assertNull(c[0x10058L])
        assertEquals("Game.Player_TypeInfo", comments(0x10060L)[0x10064L])
        assertNull(comments(0x10078L)[0x1007cL])
    }

    @Test
    fun bodiesEndAtTheNextKnownMethod() {
        val analyzer = analyzer()
        val a = analyzer.disassemble(0x10010L) // inside A: lists A from its start
        assertEquals(0x10000L, a.start)
        assertEquals(0x10038L, a.endExclusive)
        assertEquals(14, a.lines.size)
        assertEquals("Game.Player\$\$Awake", a.method?.name)
        assertEquals("bl 0x10038", a.lines[3].text)
    }

    @Test
    fun callersIncludeTailCalls() {
        val analyzer = analyzer()
        fun callers(address: Long) = analyzer.callersOf(address).map { it.method.name to it.siteAddress }
        assertEquals(
            listOf("Game.Player\$\$Awake" to 0x1000cL, "Game.Enemy\$\$Attack" to 0x1004cL),
            callers(0x10038L)
        )
        assertEquals(
            listOf("Game.Player\$\$Awake" to 0x10034L, "Game.Player\$\$Update" to 0x1003cL),
            callers(0x10048L)
        )
        assertEquals(listOf("Game.Enemy\$\$Loop" to 0x10070L), callers(0x10000L))
        assertEquals(emptyList(), callers(0x10060L))
        assertEquals(emptyList(), callers(0x10004L), "not a method start")
    }

    @Test
    fun stringAndSlotReferences() {
        val analyzer = analyzer()
        val hello = analyzer.stringReferences("hello", ignoreCase = true)
        assertEquals(listOf(0x10008L), hello.map { it.site.siteAddress })
        assertEquals("Hello\nWorld", hello.single().literal)
        assertEquals(emptyList(), analyzer.stringReferences("hello"))
        assertEquals(listOf(0x10050L), analyzer.stringReferences("Attack!", exact = true).map { it.site.siteAddress })
        assertEquals(
            listOf(0x10014L, 0x10018L, 0x10064L),
            analyzer.referencesTo(0x21018L).map { it.siteAddress }
        )
    }

    @Test
    fun searchByName() {
        val analyzer = analyzer()
        assertEquals(listOf(0x10048L, 0x10060L, 0x10078L), analyzer.findMethods("enemy$$").map { it.address })
        assertEquals(listOf("Game.Player\$\$Update"), analyzer.findMethods("UPDATE").map { it.name })
        assertEquals(1, analyzer.findMethods("game", limit = 1).size)
    }

    @Test
    fun pltStubIsRecognised() {
        val elf = ElfImage.parse(SyntheticElf.arm64(0x10000L, program.map { it.toInt() }.toIntArray(), 0x21000L, 0x2000))
        val imports = ImportTable(com.trickhook.il2cpp.arm64.CodeImage(elf))
        assertEquals(0x21028L, imports.pltSlot(0x1008cL))
        assertEquals(-1L, imports.pltSlot(0x10000L))
    }

    @Test
    fun listingWriterOutput() {
        val analyzer = analyzer()
        val out = StringWriter()
        ListingWriter(analyzer).writeMethods(out, listOf(0x10038L), withCallers = true)
        val text = out.toString()
        assertTrue(text.startsWith("; Game.Player\$\$Update\n"), text)
        assertTrue(text.contains(";   0x1000c  Game.Player\$\$Awake\n"), text)
        assertTrue(text.contains("0x0001003c  94000003  bl 0x10048"), text)
        assertTrue(text.lines().any { it.startsWith("0x0001003c") && it.endsWith("; Game.Enemy\$\$Attack") }, text)
        assertTrue(text.lines().any { it.startsWith("0x00010040") && !it.contains(";") }, text)
    }

    @Test
    fun thirtyTwoBitImagesAreRefused() {
        val result = MethodAnalyzer.open(ElfImage.parse(SyntheticElf.arm32()), FunctionTable.ofNames(emptyMap()))
        val refused = assertIs<AnalyzerOpenResult.Unsupported>(result)
        assertTrue(refused.reason.contains("arm64"), refused.reason)
    }

    /**
     * The call index against a brute force count over a larger random program:
     * 20 000 functions of 16 words, with random BL / B / B.cond / ADRP mixed in.
     */
    @Test
    fun callIndexMatchesBruteForce() {
        val functionCount = 20_000
        val wordsPer = 16
        val base = 0x400000L
        val random = java.util.Random(7)
        val words = IntArray(functionCount * wordsPer)
        val nameMap = HashMap<Long, String>()
        for (f in 0 until functionCount) nameMap[base + f * wordsPer * 4L] = "F$f"
        for (i in words.indices) {
            val pc = base + i * 4L
            words[i] = when (random.nextInt(8)) {
                0, 1 -> encodeBranch(pc, base + random.nextInt(functionCount) * wordsPer * 4L, link = true)
                2 -> encodeBranch(pc, base + random.nextInt(functionCount) * wordsPer * 4L, link = false)
                3 -> encodeBranch(pc, base + random.nextInt(words.size) * 4L, link = true) // mid-body: ignored
                else -> 0xd503201f.toInt() // nop
            }
        }
        val elf = ElfImage.parse(SyntheticElf.arm64(base, words, 0x10000000L, 0x1000))
        val analyzer = assertIs<AnalyzerOpenResult.Ready>(
            MethodAnalyzer.open(elf, FunctionTable.ofNames(nameMap), SlotTable.EMPTY)
        ).analyzer
        val started = System.nanoTime()
        analyzer.prepareCallIndex()
        println("call index over ${words.size} words: ${(System.nanoTime() - started) / 1_000_000} ms")

        val expected = HashMap<Long, MutableList<Long>>()
        for (i in words.indices) {
            val pc = base + i * 4L
            val insn = A64Decoder.decode(words[i], pc)
            if (!insn.isDirectBranch) continue
            val caller = (i / wordsPer).toLong()
            val callerStart = base + caller * wordsPer * 4L
            val target = insn.target
            if ((target - base) % (wordsPer * 4L) != 0L) continue
            val isCall = insn.mnemonic == "bl"
            if (!isCall && target == callerStart) continue
            expected.getOrPut(target) { ArrayList() } += pc
        }
        for (f in 0 until functionCount step 97) {
            val address = base + f * wordsPer * 4L
            val actual = analyzer.callersOf(address).map { it.siteAddress }
            assertEquals(expected[address].orEmpty(), actual, "callers of F$f")
        }
    }

    private fun encodeBranch(pc: Long, target: Long, link: Boolean): Int {
        val delta = (target - pc) shr 2
        if (delta < -(1L shl 25) || delta >= (1L shl 25)) fail("branch out of range")
        return (if (link) 0x94000000.toInt() else 0x14000000) or (delta.toInt() and 0x3FFFFFF)
    }
}

/** Minimal ELF images for tests: program headers only, no sections or dynamic table. */
object SyntheticElf {

    /** ELF64 AArch64: an R+X segment with [code] at [codeVa], an R+W segment of [dataSize] zero bytes at [dataVa]. */
    fun arm64(codeVa: Long, code: IntArray, dataVa: Long, dataSize: Int): ByteArray {
        val codeOffset = 0x1000
        val codeBytes = code.size * 4
        val dataOffset = (codeOffset + codeBytes + 0xFFF) and 0xFFF.inv()
        val buffer = ByteBuffer.allocate(dataOffset + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(0, 0x7F).put(1, 'E'.code.toByte()).put(2, 'L'.code.toByte()).put(3, 'F'.code.toByte())
        buffer.put(4, 2).put(5, 1).put(6, 1)
        buffer.putShort(16, 3).putShort(18, 183).putInt(20, 1)
        buffer.putLong(24, codeVa).putLong(32, 64L).putLong(40, 0L)
        buffer.putShort(52, 64).putShort(54, 56).putShort(56, 2).putShort(58, 64)
        fun phdr(at: Int, flags: Int, offset: Long, va: Long, size: Long) {
            buffer.putInt(at, 1).putInt(at + 4, flags).putLong(at + 8, offset).putLong(at + 16, va)
                .putLong(at + 24, va).putLong(at + 32, size).putLong(at + 40, size).putLong(at + 48, 0x1000L)
        }
        phdr(64, 5, codeOffset.toLong(), codeVa, codeBytes.toLong())
        phdr(64 + 56, 6, dataOffset.toLong(), dataVa, dataSize.toLong())
        for (i in code.indices) buffer.putInt(codeOffset + i * 4, code[i])
        return buffer.array()
    }

    /** ELF32 ARM with one executable segment. */
    fun arm32(): ByteArray {
        val buffer = ByteBuffer.allocate(0x200).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(0, 0x7F).put(1, 'E'.code.toByte()).put(2, 'L'.code.toByte()).put(3, 'F'.code.toByte())
        buffer.put(4, 1).put(5, 1).put(6, 1)
        buffer.putShort(16, 3).putShort(18, 40).putInt(20, 1)
        buffer.putInt(24, 0x100).putInt(28, 52).putInt(32, 0)
        buffer.putShort(40, 52).putShort(42, 32).putShort(44, 1)
        buffer.putInt(52, 1).putInt(56, 0x100).putInt(60, 0x100).putInt(64, 0x100)
            .putInt(68, 0x100).putInt(72, 0x100).putInt(76, 5).putInt(80, 0x1000)
        return buffer.array()
    }
}
