package com.dhg0x.il2cpp

import com.dhg0x.il2cpp.elf.ElfImage
import com.dhg0x.il2cpp.il2cpp.Il2CppBinary
import com.dhg0x.il2cpp.il2cpp.Il2CppExecutor
import com.dhg0x.il2cpp.io.MappedByteSource
import com.dhg0x.il2cpp.metadata.Metadata
import com.dhg0x.il2cpp.output.DumpOptions
import com.dhg0x.il2cpp.output.DumpWriter
import com.dhg0x.il2cpp.standoff.StandoffBinary
import com.dhg0x.il2cpp.standoff.StandoffMetadata
import java.io.File
import java.io.StringWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** O libunity.so do Standoff 2 (Unity 6000.3, metadata v39 embaralhado). */
class StandoffTest {

    private fun library(): File {
        val file = File(TestData.path("standoff/libunity.so"))
        if (!file.isFile) throw java.io.FileNotFoundException(file.path)
        return file
    }

    @Test
    fun convertsTheEmbeddedMetadataToStandardV31() {
        MappedByteSource.readOnly(library()).use { host ->
            val elf = ElfImage.parse(host)
            val rodata = elf.sectionNamed(".rodata")!!
            val base = StandoffMetadata.locate(host, rodata.offset, rodata.offset + rodata.size)
            assertTrue(base > 0, "blob nao achado")
            val converted = StandoffMetadata.convert(host, base)
            // Um perfil lido do JSON converte exatamente igual ao embutido.
            val viaJson = com.dhg0x.il2cpp.standoff.StandoffProfile.fromJson(com.dhg0x.il2cpp.standoff.StandoffProfile.DEFAULT.toJson())
            assertTrue(converted.metadata.contentEquals(StandoffMetadata.convert(host, base, profile = viaJson).metadata))
            // E o diagnostico acha o cabecalho certo como primeiro candidato.
            val report = java.io.StringWriter()
            com.dhg0x.il2cpp.standoff.StandoffDiagnostics.write(host, rodata.offset, rodata.offset + rodata.size, report)
            assertTrue("== candidato em +0x${base.toString(16)}" in report.toString(), report.toString().take(300))
            val metadata = Metadata(converted.metadata)
            assertEquals(31.0, metadata.version)
            assertEquals(36015, metadata.typeDefs.size)
            assertEquals(196507, metadata.methodDefs.size)
            assertEquals(487, metadata.imageDefs.size)
            val names = metadata.imageDefs.map { metadata.getString(it.nameIndex) }
            assertTrue("Assembly-CSharp.dll" in names, names.take(10).toString())
        }
    }

    @Test
    fun dumpsClassesWithMethodAddresses() {
        val staged = File.createTempFile("standoff", ".so")
        try {
            library().copyTo(staged, overwrite = true)
            MappedByteSource.privateMap(staged).use { host ->
                val elf = ElfImage.parse(host)
                val rodata = elf.sectionNamed(".rodata")!!
                val base = StandoffMetadata.locate(host, rodata.offset, rodata.offset + rodata.size)
                val metadata = Metadata(StandoffMetadata.convert(host, base).metadata)
                elf.applyRelocations()
                val (code, meta) = StandoffBinary.locateRegistrations(elf, metadata)
                val binary = Il2CppBinary.load(elf, metadata, code, meta, StandoffBinary)
                assertEquals(487, binary.codeGenModules.size)
                val executor = Il2CppExecutor(metadata, binary)
                val out = StringWriter()
                DumpWriter(executor, DumpOptions()).write(out)
                val dump = out.toString()
                File(System.getProperty("java.io.tmpdir"), "standoff-dump.cs").writeText(dump)
                assertTrue("class Object" in dump)
                assertTrue("// RVA: 0x" in dump)
                assertTrue("// Namespace: Axlebolt" in dump, "sem tipos da Axlebolt")
                assertTrue("public const KeyCode None = 0;" in dump, "constantes de enum sem valor")

                val nowhere = java.io.Writer.nullWriter()
                com.dhg0x.il2cpp.output.ScriptWriter(executor).writeScript(nowhere)
                val literals = StringWriter()
                com.dhg0x.il2cpp.output.ScriptWriter(executor).writeStringLiterals(literals)
                assertTrue(literals.toString().length > 1000)
                com.dhg0x.il2cpp.output.HeaderWriter(executor).write(nowhere)
                var assemblies = 0
                com.dhg0x.il2cpp.output.DummyDllWriter(executor).writeAssemblies(
                    open = { assemblies++; java.io.OutputStream.nullOutputStream() },
                    discard = { }
                )
                assertEquals(487, assemblies)
            }
        } finally {
            staged.delete()
        }
    }
}
