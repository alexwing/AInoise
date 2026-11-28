package com.ainoise.app

import android.app.Application
import com.ainoise.app.audio.NoiseController

class AInoiseApp : Application() {
    lateinit var controller: NoiseController
        private set

    override fun onCreate() {
        super.onCreate()
        controller = NoiseController(this)
    }
}
