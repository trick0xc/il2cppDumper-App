package com.dhg0x.il2cpp

import com.dhg0x.il2cpp.index.DumpIndex
import java.io.File
import java.io.StringWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DumpIndexTest {

    private val dumpV1 = """
// Namespace: Game
public class Player : MonoBehaviour // TypeDefIndex: 10
{
	// Fields
	public int health; // 0x18
	private float speed; // 0x1C

	// Properties
	public int Health { get; set; }

	// Methods

	// RVA: 0x1000 Offset: 0x1000 VA: 0x1000
	public void TakeDamage(int amount) { }

	// RVA: 0x2000 Offset: 0x2000 VA: 0x2000
	public void Heal(int amount) { }
}

// Namespace: Game
public enum Team // TypeDefIndex: 11
{
	// Fields
	public int value__; // 0x0
	public const Team Red = 0;
	public const Team Blue = 1;
}
""".trimStart()

    private val dumpV2 = dumpV1
        .replace("public int health; // 0x18", "public int health; // 0x20")
        .replace("\t// RVA: 0x2000 Offset: 0x2000 VA: 0x2000\n\tpublic void Heal(int amount) { }\n", "")
        .replace("public const Team Blue = 1;", "public const Team Blue = 1;\n\tpublic const Team Green = 2;")

    private fun index(text: String): File {
        val file = File.createTempFile("index", ".tsv")
        file.bufferedWriter().use { DumpIndex.fromDumpCs(text.reader().buffered(), it) }
        return file
    }

    @Test
    fun indexesTypesFieldsMethodsAndEnumValues() {
        val file = index(dumpV1)
        val entries = file.readLines().mapNotNull(DumpIndex.Entry::parse)
        val player = entries.filter { it.owner == "Game.Player" }
        assertEquals("0x18", player.first { it.name == "health" }.value)
        assertEquals("RVA 0x1000", player.first { it.name == "TakeDamage" }.value)
        assertEquals(DumpIndex.Kind.PROPERTY, player.first { it.name == "Health" }.kind)
        assertEquals("= 1", entries.first { it.owner == "Game.Team" && it.name == "Blue" }.value)
        assertEquals(listOf("Player"), DumpIndex.search(file, "play").map { it.name })
        assertTrue(DumpIndex.members(file, "Game.Player").size >= 5)
        file.delete()
    }

    @Test
    fun diffShowsMovedOffsetsAndAddedOrRemovedMembers() {
        val old = index(dumpV1)
        val new = index(dumpV2)
        val out = StringWriter()
        val summary = DumpIndex.diff(old, new, out)
        assertEquals(1, summary.changedValues)
        assertEquals(1, summary.addedMembers)
        assertEquals(1, summary.removedMembers)
        assertTrue("~ Game.Player.health  0x18 -> 0x20" in out.toString())
        assertTrue("- Game.Player.Heal" in out.toString())
        assertTrue("+ Game.Team.Green" in out.toString())
        old.delete(); new.delete()
    }

    @Test
    fun indexesUnrealSdk() {
        val sdk = """
// Package: /Script/Game

// Class AMan  (0x960 bytes)
class AMan : public ACharacter
{
public:
	int32 Health; // 0x868 (0x4)
	bool bDead : 1; // 0x870 (mascara 0x1)
	AWeapon* Weapons[6]; // 0x758 (0x30)

	// Functions

	// RVA: 0x27E8EB4  Flags: Native
	void Die(int32 Reason);
};

enum class ETeam : uint8
{
	Red = 0,
	Blue = 1,
};
""".trimStart()
        val file = File.createTempFile("sdk", ".tsv")
        file.bufferedWriter().use { DumpIndex.fromSdk(sdk.reader().buffered(), it) }
        val entries = file.readLines().mapNotNull(DumpIndex.Entry::parse)
        assertEquals("0x868", entries.first { it.name == "Health" }.value)
        assertEquals("0x870", entries.first { it.name == "bDead" }.value)
        assertEquals("0x758", entries.first { it.name == "Weapons[6]" }.value)
        assertEquals("RVA 0x27E8EB4", entries.first { it.name == "Die" }.value)
        assertEquals("= 1", entries.first { it.name == "Blue" }.value)
        file.delete()
    }
}
