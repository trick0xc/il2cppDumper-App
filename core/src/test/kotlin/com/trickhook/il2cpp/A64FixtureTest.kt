package com.trickhook.il2cpp

import com.trickhook.il2cpp.arm64.AnalyzerOpenResult
import com.trickhook.il2cpp.arm64.Il2CppSymbols
import com.trickhook.il2cpp.arm64.ListingWriter
import com.trickhook.il2cpp.arm64.MethodAnalyzer
import com.trickhook.il2cpp.arm64.SlotTable
import com.trickhook.il2cpp.elf.ElfImage
import com.trickhook.il2cpp.il2cpp.Il2CppBinary
import com.trickhook.il2cpp.il2cpp.Il2CppExecutor
import com.trickhook.il2cpp.metadata.Metadata
import com.trickhook.il2cpp.protector.FFProtector
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.io.StringWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The analysis against the real Free Fire arm64 fixture used by ScriptWriterTest.
 * Skipped (not failed) when the fixture is not on disk.
 */
class A64FixtureTest {

    @Test
    fun namesAndSlotsAgreeWithScriptWriterCounts() {
        val analyzer = analyzer
        var methods = 0
        for (entry in 0 until analyzer.functions.entryCount) {
            val kind = analyzer.functions.entryKind(entry)
            if (kind == Il2CppSymbols.KIND_METHOD || kind == Il2CppSymbols.KIND_GENERIC_METHOD) methods++
        }
        val byUsage = IntArray(7)
        for (slot in 0 until analyzer.slots.size) byUsage[analyzer.slots.usage(slot)]++
        println("functions ${analyzer.functions.functionCount} distinct bodies, $methods method entries")
        println("slots ${byUsage.toList()}")
        // ScriptWriterTest's reference counts for the same image.
        assertEquals(403993, methods, "ScriptMethod count")
        assertEquals(50985, byUsage[SlotTable.USAGE_STRING_LITERAL], "ScriptString count")
        assertEquals(38260, byUsage[SlotTable.USAGE_TYPE_INFO], "ScriptTypeInfo count")
        assertEquals(9167, byUsage[SlotTable.USAGE_IL2CPP_TYPE] + byUsage[SlotTable.USAGE_FIELD_INFO], "ScriptMetadata count")
        assertEquals(
            105725,
            byUsage[SlotTable.USAGE_METHOD_DEF] + byUsage[SlotTable.USAGE_METHOD_REF],
            "ScriptMetadataMethod count"
        )
    }

    @Test
    fun indexesBuildAndAnswer() {
        val analyzer = analyzer
        val runtime = Runtime.getRuntime()
        System.gc()
        val before = runtime.totalMemory() - runtime.freeMemory()
        var started = System.nanoTime()
        analyzer.prepareCallIndex()
        val callMs = (System.nanoTime() - started) / 1_000_000
        started = System.nanoTime()
        analyzer.prepareDataIndex()
        val dataMs = (System.nanoTime() - started) / 1_000_000
        System.gc()
        val after = runtime.totalMemory() - runtime.freeMemory()
        println("call index $callMs ms, data index $dataMs ms, retained ~${(after - before) / (1 shl 20)} MB")

        val found = analyzer.findMethods("\$\$Awake", limit = 5)
        assertTrue(found.isNotEmpty())
        val references = analyzer.stringReferences("", limit = 20)
        assertTrue(references.isNotEmpty(), "no code references any string literal")
        val sample = references.first()
        val listing = analyzer.disassemble(sample.site.siteAddress)
        val line = listing.lines.first { it.address == sample.site.siteAddress }
        assertEquals(SlotTable.quote(sample.literal), line.comment)

        val out = StringWriter()
        ListingWriter(analyzer).write(out, listing, analyzer.callersOf(listing.method!!.address))
        println(out.toString().lines().take(40).joinToString("\n"))
    }

    companion object {
        const val LIBRARY_PATH = "C:/Users/danie/Desktop/dump/arm64/libil2cpp.so"
        const val METADATA_PATH = "C:/Users/danie/Desktop/dump/arm64/global-metadata.dat"

        val analyzer: MethodAnalyzer by lazy {
            val library = File(LIBRARY_PATH)
            val metadataFile = File(METADATA_PATH)
            assumeTrue(library.exists() && metadataFile.exists(), "fixture missing at $LIBRARY_PATH")
            val elf = ElfImage.parse(FFProtector.tryUnpack(library.readBytes()).data)
            elf.applyRelocations()
            val metadata = Metadata(metadataFile.readBytes())
            val executor = Il2CppExecutor(metadata, Il2CppBinary.load(elf, metadata))
            val started = System.nanoTime()
            val result = MethodAnalyzer.open(executor)
            println("analyzer opened in ${(System.nanoTime() - started) / 1_000_000} ms")
            assertIs<AnalyzerOpenResult.Ready>(result).analyzer
        }
    }
}
