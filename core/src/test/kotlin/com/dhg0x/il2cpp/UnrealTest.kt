package com.dhg0x.il2cpp

import com.dhg0x.il2cpp.elf.ElfImage
import com.dhg0x.il2cpp.io.MappedByteSource
import com.dhg0x.il2cpp.unreal.UnrealImage
import com.dhg0x.il2cpp.unreal.UnrealReflection
import com.dhg0x.il2cpp.unreal.UnrealSdkWriter
import java.io.File
import java.io.StringWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** libUE4.so de um jogo Unreal Engine 4.22 (arm64, sem simbolos). */
class UnrealTest {

    @Test
    fun versionSupportNotes() {
        assertEquals(null, UnrealReflection.support("4.22"))
        assertTrue(UnrealReflection.support("4.19")!!.contains("antes do 4.22"))
        assertTrue(UnrealReflection.support("4.26")!!.contains("4.22"))
        assertTrue(UnrealReflection.support("5.3")!!.startsWith("UE5.3"))
        val ue5 = com.dhg0x.il2cpp.io.ArrayByteSource("xx++UE5+Release-5.3\u0000".toByteArray())
        assertEquals("5.3", UnrealReflection.engineVersion(ue5))
    }

    @Test
    fun readsReflectionTablesStatically() {
        val file = File(TestData.path("unreal/libUE4.so"))
        if (!file.isFile) throw java.io.FileNotFoundException(file.path)
        val staged = File.createTempFile("unreal", ".so")
        try {
            file.copyTo(staged, overwrite = true)
            MappedByteSource.privateMap(staged).use { host ->
                val elf = ElfImage.parse(host)
                elf.applyRelocations()
                val image = UnrealImage(elf)
                assertEquals("4.22", UnrealReflection.engineVersion(image, host))
                val reflection = UnrealReflection.read(image)
                val byName = reflection.types.associateBy { it.name }

                val actor = byName.getValue("AActor")
                assertEquals("/Script/Engine", actor.packageName)
                assertEquals("UObject", actor.superName)
                assertEquals(0x330, actor.size)
                val hidden = actor.properties.first { it.name == "bHidden" }
                assertEquals(0x80, hidden.offset)
                assertEquals(1, hidden.bitMask)
                assertEquals("USceneComponent*", actor.properties.first { it.name == "RootComponent" }.typeName)
                assertEquals("TArray<FName>", actor.properties.first { it.name == "Tags" }.typeName)

                val vector = byName.getValue("FVector")
                assertEquals(listOf("X" to 0, "Y" to 4, "Z" to 8), vector.properties.map { it.name to it.offset })

                val mode = byName.getValue("EMovementMode")
                assertEquals(1L, mode.enumerators.first { it.first == "MOVE_Walking" }.second)

                val movement = byName.getValue("UCharacterMovementComponent")
                assertEquals("UPawnMovementComponent", movement.superName)
                assertEquals(0x1DC, movement.properties.first { it.name == "MaxWalkSpeed" }.offset)
                val setMode = movement.functions.first { it.name == "SetMovementMode" }
                assertEquals(listOf("NewMovementMode", "NewCustomMode"), setMode.parameters.map { it.name })
                assertTrue(setMode.nativeAddress != 0L)

                val out = StringWriter()
                UnrealSdkWriter(reflection, "4.22").write(out)
                val sdk = out.toString()
                File(System.getProperty("java.io.tmpdir"), "unreal-sdk.h").writeText(sdk)
                assertTrue("class AActor : public UObject" in sdk)
                assertTrue("bool bHidden : 1; // 0x80" in sdk)

                val json = StringWriter()
                com.dhg0x.il2cpp.scripts.AnalysisScripts.writeUnrealScriptJson(reflection, json)
                assertTrue("\"Name\": \"UCharacterMovementComponent$\$SetMovementMode\"" in json.toString())
                val scripts = File(System.getProperty("java.io.tmpdir"), "unreal-scripts").apply { mkdirs() }
                val written = com.dhg0x.il2cpp.scripts.AnalysisScripts.writeTo(scripts, "libUE4.so")
                assertEquals(3, written.size)
                assertTrue("const LIB = \"libUE4.so\";" in File(scripts, "frida_hooks.js").readText())
            }
        } finally {
            staged.delete()
        }
    }
}
