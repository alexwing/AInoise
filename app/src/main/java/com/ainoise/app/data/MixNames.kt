package com.ainoise.app.data

import com.ainoise.dsp.Mix

/**
 * Textos de los nombres propuestos, ya en el idioma del usuario (esta lógica es pura y no usa `Context`):
 * [fallback] si el nombre llega vacío y [withFactorySuffix] para el que choca con uno de fábrica ("Viento" -> "Viento (mía)").
 */
class MixNameTexts(val fallback: String, val withFactorySuffix: (String) -> String)

/**
 * Nombre libre para una mezcla propia. Recorta, rellena si está vacío, evita los [reserved] (fábrica) con
 * el sufijo de [texts] y, si el resultado sigue chocando con [reserved] o [taken], añade " (2)", " (3)"...
 * hasta encontrar uno libre.
 */
fun resolveMixName(raw: String, reserved: Set<String>, taken: Set<String>, texts: MixNameTexts): String {
    var base = raw.trim().ifEmpty { texts.fallback }
    if (base in reserved) base = texts.withFactorySuffix(base)
    var candidate = base
    var i = 2
    while (candidate in reserved || candidate in taken) candidate = "$base ($i)".also { i++ }
    return candidate
}

/** Renombra las mezclas con nombre repetido (o reservado) para que todos sean únicos; conserva el orden. */
fun dedupeMixNames(mixes: List<Mix>, reserved: Set<String>, texts: MixNameTexts): List<Mix> {
    val used = HashSet<String>()
    return mixes.map { m ->
        val name = if (m.name !in reserved && m.name !in used) m.name else resolveMixName(m.name, reserved, used, texts)
        used += name
        if (name == m.name) m else m.copy(name = name)
    }
}
