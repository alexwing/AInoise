package com.ainoise.app.data

import com.ainoise.dsp.Presets
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

// En los tests JVM los ids de R valen 0: solo se comprueba que cada clave de fábrica tiene recurso (los tipos de sonido
// van en un `when` exhaustivo, que el compilador ya verifica).
class MixLabelsTest {
    @Test
    fun everyFactoryMixHasATextResource() {
        Presets.all.forEach { assertNotNull("sin texto: ${it.name}", factoryMixNameRes(it.name)) }
    }

    @Test
    fun userMixNamesHaveNoResource() {
        assertNull(factoryMixNameRes("Mi mezcla"))
    }
}
