package com.dhg0x.il2cpp

import com.dhg0x.il2cpp.elf.ElfImage
import com.dhg0x.il2cpp.io.ArrayByteSource
import com.dhg0x.il2cpp.io.ByteSource
import com.dhg0x.il2cpp.io.MappedByteSource
import com.dhg0x.il2cpp.standoff.StandoffMetadata
import com.dhg0x.il2cpp.standoff.StandoffProfile
import com.dhg0x.il2cpp.standoff.StandoffSolver
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * O solucionador deduz o layout sem perfil. Alem do libunity.so real, o teste
 * reembaralha o metadata de proposito (cabecalho, ordem das secoes e ordem dos
 * campos de cada struct, como uma atualizacao do jogo faria) e confere que o
 * perfil deduzido converte para o mesmo metadata.
 */
class StandoffSolverTest {

    private fun library(): File {
        val file = File(TestData.path("standoff/libunity.so"))
        if (!file.isFile) throw java.io.FileNotFoundException(file.path)
        return file
    }

    @Test
    fun solvesTheShippedLayoutWithoutAProfile() {
        MappedByteSource.readOnly(library()).use { host ->
            val elf = ElfImage.parse(host)
            val rodata = elf.sectionNamed(".rodata")!!
            val base = StandoffMetadata.locate(host, rodata.offset, rodata.offset + rodata.size)
            val expected = StandoffMetadata.convert(host, base).metadata

            val solved = StandoffSolver.solve(host, base)
            assertSameMetadata(expected, StandoffMetadata.convert(host, base, profile = solved).metadata)

            val started = System.nanoTime()
            val found = assertNotNull(StandoffSolver.find(host, rodata.offset, rodata.offset + rodata.size) { println(it) })
            println("find no libunity.so: ${(System.nanoTime() - started) / 1_000_000} ms")
            assertEquals(base, found.base)
        }
    }

    @Test
    fun recoversReshuffledLayouts() {
        MappedByteSource.readOnly(library()).use { host ->
            val elf = ElfImage.parse(host)
            val rodata = elf.sectionNamed(".rodata")!!
            val base = StandoffMetadata.locate(host, rodata.offset, rodata.offset + rodata.size)
            val expected = StandoffMetadata.convert(host, base).metadata
            val failed = ArrayList<String>()
            for (seed in SEEDS) {
                val shuffled = ArrayByteSource(reshuffle(host, base, Random(seed)))
                val found = StandoffSolver.find(shuffled, 0, shuffled.size)
                val ok = found != null && found.base == PAD.toLong() && runCatching {
                    assertSameMetadata(expected, StandoffMetadata.convert(shuffled, found.base, profile = found.profile).metadata, "seed $seed")
                }.onFailure { println("seed $seed: ${it.message}") }.isSuccess
                if (!ok) {
                    failed += "seed $seed"
                    println("seed $seed: " + runCatching { StandoffSolver.solve(shuffled, PAD.toLong()) }.exceptionOrNull())
                }
            }
            assertTrue(failed.isEmpty(), "nao deduziu: $failed")
        }
    }

    private val PAD = 0x1000
    private val SEEDS = 1..16

    /** O blob em [base] com cabecalho, secoes e campos em ordem aleatoria. */
    private fun reshuffle(host: ByteSource, base: Long, random: Random): ByteArray {
        val profile = StandoffProfile.DEFAULT
        val n = profile.headerSize / 4
        val d = LongArray(n) { host.uint32At(base + 4L * it) }
        fun dword(pos: Int) = d[pos / 4]
        val real = profile.sections.withIndex().filter { it.value.off >= 0 }
        val starts = real.associate { it.index to dword(it.value.off) }
        val sorted = starts.values.distinct().sorted()
        val extent = real.associate { (i, s) ->
            val bytes = when {
                s.size >= 0 -> dword(s.size)
                s.elem > 0 && s.count >= 0 -> dword(s.count) * s.elem
                else -> sorted.first { it > starts.getValue(i) } - starts.getValue(i)
            }
            i to bytes
        }

        // Ordem nova das secoes (a sem tamanho nem contagem nao pode ser a ultima).
        val order = real.map { it.index }.shuffled(random).toMutableList()
        val sizeless = real.first { it.value.size < 0 && it.value.count < 0 }.index
        if (order.last() == sizeless) { order.remove(sizeless); order.add(0, sizeless) }
        val newStart = HashMap<Int, Long>()
        var pos = profile.headerSize.toLong()
        for (i in order) {
            newStart[i] = pos
            pos = (pos + extent.getValue(i) + 3) and 3L.inv()
        }
        val out = ByteArray(PAD + pos.toInt())
        random.nextBytes(out, 0, PAD)
        val buffer = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)

        // Cabecalho com os dwords em posicoes novas.
        val perm = (0 until n).shuffled(random)
        val newD = LongArray(n)
        for (k in 0 until n) newD[perm[k]] = d[k]
        for ((i, s) in real) newD[perm[s.off / 4]] = newStart.getValue(i)
        for (k in 0 until n) buffer.putInt(PAD + 4 * k, newD[k].toInt())

        // Campos de cada struct em ordem nova, colados.
        val layouts = HashMap<String, List<Triple<Int, Int, Int>>>()
        for ((struct, fields) in profile.fields) {
            val entries = fields.entries.map { (name, at) -> at to StandoffSolver.width(struct, name) }.toMutableList()
            if (struct == "assemblies") entries += 56 to 4
            val shuffled = entries.shuffled(random)
            var at = 0
            layouts[struct] = shuffled.map { (old, w) -> Triple(old, at, w).also { at += w } }
        }
        for (i in order) {
            val s = profile.sections[i]
            val from = base + starts.getValue(i)
            val bytes = extent.getValue(i).toInt()
            val chunk = ByteArray(bytes)
            host.copyOut(from, chunk, 0, bytes)
            val layout = layouts[s.name]
            if (layout != null) {
                val moved = ByteArray(bytes)
                val rows = bytes / s.elem
                for (row in 0 until rows) for ((old, new, w) in layout) {
                    System.arraycopy(chunk, row * s.elem + old, moved, row * s.elem + new, w)
                }
                System.arraycopy(moved, 0, out, PAD + newStart.getValue(i).toInt(), bytes)
            } else {
                System.arraycopy(chunk, 0, out, PAD + newStart.getValue(i).toInt(), bytes)
            }
        }
        return out
    }

    /** Mesmo metadata v31; nas assemblies so os campos que o dump usa. */
    private fun assertSameMetadata(expected: ByteArray, actual: ByteArray, what: String = "") {
        val a = ByteBuffer.wrap(expected).order(ByteOrder.LITTLE_ENDIAN)
        val b = ByteBuffer.wrap(actual).order(ByteOrder.LITTLE_ENDIAN)
        val sections = StandoffProfile.DEFAULT.sections
        for ((index, s) in sections.withIndex()) {
            val offA = a.getInt(8 + index * 8)
            val sizeA = a.getInt(12 + index * 8)
            val offB = b.getInt(8 + index * 8)
            val sizeB = b.getInt(12 + index * 8)
            assertEquals(sizeA, sizeB, "$what ${s.name}: tamanho")
            if (s.name == "assemblies") {
                for (row in 0 until sizeA / 64) for (k in 0 until 5) {
                    assertEquals(a.getInt(offA + row * 64 + 4 * k), b.getInt(offB + row * 64 + 4 * k), "$what assemblies[$row] campo $k")
                }
                continue
            }
            val sliceA = expected.copyOfRange(offA, offA + sizeA)
            val sliceB = actual.copyOfRange(offB, offB + sizeB)
            if (!sliceA.contentEquals(sliceB)) {
                val first = sliceA.indices.first { sliceA[it] != sliceB[it] }
                assertTrue(false, "$what ${s.name}: difere no byte $first")
            }
        }
    }
}
