package com.ainoise.app.data

import com.ainoise.dsp.Mix
import org.junit.Assert.assertEquals
import org.junit.Test

class MixNamesTest {
    private val reserved = setOf("Lluvia suave", "Viento")
    private val texts = MixNameTexts("Mi mezcla") { "$it (mía)" }

    @Test
    fun freeNameIsKeptTrimmed() {
        assertEquals("Noche", resolveMixName("  Noche ", reserved, emptySet(), texts))
    }

    @Test
    fun blankGetsDefault() {
        assertEquals("Mi mezcla", resolveMixName("   ", reserved, emptySet(), texts))
        assertEquals("Mi mezcla (2)", resolveMixName("", reserved, setOf("Mi mezcla"), texts))
    }

    @Test
    fun factoryNameGetsSuffix() {
        assertEquals("Viento (mía)", resolveMixName("Viento", reserved, emptySet(), texts))
    }

    @Test
    fun suffixLoopsUntilFree() {
        val taken = setOf("Noche", "Noche (2)", "Noche (3)")
        assertEquals("Noche (4)", resolveMixName("Noche", reserved, taken, texts))
    }

    @Test
    fun factorySuffixAlsoLoops() {
        val taken = setOf("Viento (mía)", "Viento (mía) (2)")
        assertEquals("Viento (mía) (3)", resolveMixName("Viento", reserved, taken, texts))
    }

    @Test
    fun dedupeMakesEveryNameUniqueAndKeepsOrder() {
        val mixes = listOf("A", "A", "A (2)", "Viento", "A").map { Mix(it, emptyList()) }
        val out = dedupeMixNames(mixes, reserved, texts).map { it.name }
        assertEquals(out.size, out.toSet().size)
        assertEquals("A", out[0])
        assertEquals(true, out.none { it in reserved })
        assertEquals(mixes.size, out.size)
    }

    @Test
    fun dedupeLeavesUniqueListUntouched() {
        val mixes = listOf("A", "B").map { Mix(it, emptyList()) }
        assertEquals(mixes, dedupeMixNames(mixes, reserved, texts))
    }
}
