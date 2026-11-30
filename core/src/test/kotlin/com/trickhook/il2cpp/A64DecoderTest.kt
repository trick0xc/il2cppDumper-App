package com.trickhook.il2cpp

import com.trickhook.il2cpp.arm64.A64Decoder
import com.trickhook.il2cpp.arm64.A64Instruction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

class A64DecoderTest {

    private class Row(val address: Long, val word: Int, val text: String)

    private val corpus: List<Row> by lazy {
        val stream = javaClass.getResourceAsStream("/arm64/a64-corpus.txt")
            ?: fail("arm64/a64-corpus.txt missing from test resources")
        stream.bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() && !it.startsWith("#") }.map { line ->
                val parts = line.split('\t')
                Row(parts[0].toLong(16), parts[1].toLong(16).toInt(), parts[2])
            }.toList()
        }
    }

    /**
     * Encodings LLVM knows that the decoder deliberately leaves as `.word`:
     * extensions IL2CPP code does not use (MTE, TME, CPA, GCS, debug state).
     */
    private val notCovered = setOf(
        "stgp", "tcancel", "maddpt", "msubpt", "gcsb", "dfb", "autibsppc",
        "dcps1", "dcps2", "dcps3", "sb", "bfcvt", "fjcvtzs"
    )

    @Test
    fun corpusMatchesLlvmObjdump() {
        assertTrue(corpus.size > 5000, "corpus has only ${corpus.size} rows")
        val failures = ArrayList<String>()
        var decoded = 0
        var fallback = 0
        for (row in corpus) {
            val instruction = A64Decoder.decode(row.word, row.address)
            val actual = instruction.text
            val expected = row.text
            if (expected == "<unknown>") {
                if (instruction.isDecoded) failures += line(row, actual, "LLVM says unallocated")
                continue
            }
            if (actual == expected) {
                decoded++
                continue
            }
            val mnemonic = expected.substringBefore(' ')
            // System register space with op0 = 0 that LLVM prints as a generic msr.
            val genericSystem = expected.startsWith("msr S0_") || mnemonic.startsWith("rcw")
            if (!instruction.isDecoded && (mnemonic in notCovered || genericSystem)) {
                fallback++
                continue
            }
            failures += line(row, actual, expected)
        }
        println("A64 corpus: ${corpus.size} rows, $decoded decoded identically, $fallback left as .word by design")
        if (failures.isNotEmpty()) {
            fail("${failures.size} mismatches:\n" + failures.take(300).joinToString("\n"))
        }
    }

    private fun line(row: Row, actual: String, expected: String) =
        "%x %08x  got [%s]  want [%s]".format(row.address, row.word, actual, expected)

    @Test
    fun handPickedEncodings() {
        fun check(word: Long, address: Long, text: String) =
            assertEquals(text, A64Decoder.decode(word.toInt(), address).text, "word %08x".format(word))
        check(0xa9bf7bfd, 0, "stp x29, x30, [sp, #-0x10]!")
        check(0x910003fd, 0, "mov x29, sp")
        check(0xf9400e68, 0, "ldr x8, [x19, #0x18]")
        check(0x7100051f, 0, "cmp w8, #0x1")
        check(0xaa0103e0, 0, "mov x0, x1")
        check(0x52800020, 0, "mov w0, #0x1")
        check(0x92800000, 0, "mov x0, #-0x1")
        check(0x97fffff8, 0x20, "bl 0x0")
        check(0x94000001, 0x1000, "bl 0x1004")
        check(0x17ffffff, 0x1000, "b 0xffc")
        check(0x54fffee0, 0x24, "b.eq 0x0")
        check(0x34fffec0, 0x28, "cbz w0, 0x0")
        check(0x361ffea0, 0x2c, "tbz w0, #0x3, 0x0")
        check(0x58fffe80, 0x30, "ldr x0, 0x0")
        check(0xd65f03c0, 0, "ret")
        check(0xd61f0220, 0, "br x17")
        check(0xd63f0100, 0, "blr x8")
        check(0xd503201f, 0, "nop")
        check(0xd4207d00, 0, "brk #0x3e8")
        check(0xd4000001, 0, "svc #0")
        check(0xd4001001, 0, "svc #0x80")
        // adrp x8, page of 0x12345000 decoded at 0x10000: imm = (0x12345000 - 0x10000) >> 12
        check(0xb00919a8, 0x10000, "adrp x8, 0x12345000")
        check(0x91000108, 0, "add x8, x8, #0x0")
        check(0x6f00e400, 0, "movi v0.2d, #0000000000000000")
        check(0x1e2e1000, 0, "fmov s0, #1.00000000")
        check(0x9a821020, 0, "csel x0, x1, x2, ne")
        check(0x1a9f17e0, 0, "cset w0, eq")
        check(0x93407c20, 0, "sxtw x0, w1")
        check(0x1e780020, 0, "fcvtzs w0, d1")
        check(0xd37df020, 0, "lsl x0, x1, #3")
        check(0xf8627820, 0, "ldr x0, [x1, x2, lsl #3]")
        check(0x38624820, 0, "ldrb w0, [x1, w2, uxtw]")
        check(0x3d800be0, 0, "str q0, [sp, #0x20]")
    }

    @Test
    fun undecodedWordsNeverThrowAndClobberEverything() {
        val random = java.util.Random(64)
        val reused = A64Instruction()
        repeat(200_000) {
            val word = random.nextInt()
            val instruction = A64Decoder.decode(word, random.nextLong() and 0xFFFFFFFFFFFCL, reused)
            if (!instruction.isDecoded) {
                assertEquals(".word 0x%08x".format(word), instruction.text)
                assertEquals(A64Instruction.ALL_REGISTERS, instruction.writeMask)
            } else {
                assertFalse(instruction.text.isEmpty())
            }
        }
    }

    @Test
    fun semanticFieldsForAnalysis() {
        val adrp = A64Decoder.decode(0xb00919a8.toInt(), 0x10000)
        assertEquals(A64Instruction.KIND_ADRP, adrp.kind)
        assertEquals(8, adrp.rd)
        assertEquals(0x12345000L, adrp.target)

        val add = A64Decoder.decode(0x91006108.toInt(), 0) // add x8, x8, #0x18
        assertEquals(A64Instruction.KIND_ADD_IMM, add.kind)
        assertEquals(8, add.rd)
        assertEquals(8, add.rn)
        assertEquals(0x18L, add.immediate)

        val load = A64Decoder.decode(0xf9400e68.toInt(), 0) // ldr x8, [x19, #0x18]
        assertEquals(A64Instruction.KIND_LOAD, load.kind)
        assertEquals(A64Instruction.MEM_OFFSET, load.memMode)
        assertEquals(19, load.rn)
        assertEquals(0x18L, load.immediate)
        assertEquals(1 shl 8, load.writeMask)

        val call = A64Decoder.decode(0x94000001.toInt(), 0x1000)
        assertEquals(A64Instruction.KIND_CALL, call.kind)
        assertEquals(0x1004L, call.target)
        assertEquals(A64Instruction.CALL_CLOBBERED, call.writeMask)

        val pre = A64Decoder.decode(0xa9bf7bfd.toInt(), 0) // stp x29, x30, [sp, #-0x10]!
        assertEquals(A64Instruction.KIND_STORE, pre.kind)
        assertEquals(A64Instruction.MEM_PRE, pre.memMode)
        assertEquals(-16L, pre.immediate)
        assertEquals(0, pre.writeMask) // sp is not a tracked register
    }
}
