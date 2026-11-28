package com.ainoise.dsp

import kotlin.math.exp

internal class AdaptationControllerImpl : AdaptationController {
    private var drive = 0f

    override fun update(snapshot: AmbientSnapshot, dtSeconds: Float, settings: AdaptationSettings): Float {
        val span = (settings.loudDb - settings.quietDb).coerceAtLeast(1e-3f)
        val target = ((snapshot.levelDb - settings.quietDb) / span).coerceIn(0f, 1f) * settings.sensitivity.coerceIn(0f, 1f)
        val tau = if (target > drive) settings.attackSeconds else settings.releaseSeconds
        drive = if (tau <= 1e-4f || dtSeconds <= 0f) {
            if (dtSeconds <= 0f) drive else target
        } else {
            drive + (target - drive) * (1f - exp(-dtSeconds / tau))
        }
        drive = drive.coerceIn(0f, 1f)
        return drive
    }

    override fun apply(base: Mix, snapshot: AmbientSnapshot, settings: AdaptationSettings): Mix {
        if (!settings.enabled) return base
        val toneAmount = (0.5f * snapshot.midShare + snapshot.highShare).coerceIn(0f, 1f)
        val layers = base.layers.map { l ->
            if (!l.adaptive) {
                l
            } else {
                val match = l.type.lowAffinity * snapshot.lowShare +
                    l.type.midAffinity * snapshot.midShare +
                    l.type.highAffinity * snapshot.highShare
                val d = (drive * (0.6f + 1.2f * match)).coerceIn(0f, 1f)
                l.copy(
                    volume = l.volumeRange.lerp(d),
                    intensity = l.intensityRange.lerp(d),
                    tone = l.toneRange.lerp(toneAmount),
                )
            }
        }
        return base.copy(layers = layers)
    }

    override fun reset() {
        drive = 0f
    }
}
