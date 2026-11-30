package com.dhg0x.il2cpp

import com.dhg0x.il2cpp.standoff.StandoffProfile
import kotlin.test.Test
import kotlin.test.assertEquals

class StandoffProfileTest {
    @Test
    fun jsonRoundTripKeepsEveryPosition() {
        val original = StandoffProfile.DEFAULT
        val parsed = StandoffProfile.fromJson(original.toJson())
        assertEquals(original.name, parsed.name)
        assertEquals(original.headerSize, parsed.headerSize)
        assertEquals(original.anchor, parsed.anchor)
        assertEquals(original.sections.map { listOf(it.name, it.off, it.count, it.size, it.elem) },
            parsed.sections.map { listOf(it.name, it.off, it.count, it.size, it.elem) })
        assertEquals(original.fields, parsed.fields)
        assertEquals(original.toJson(), parsed.toJson())
    }
}
