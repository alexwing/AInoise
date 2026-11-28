package com.ainoise.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.ainoise.app.ui.AInoiseTheme
import com.ainoise.app.ui.MainScreen

class MainActivity : ComponentActivity() {
    private val controller get() = (application as AInoiseApp).controller

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AInoiseTheme {
                MainScreen()
            }
        }
    }

    // El controlador baja el ritmo del lazo de control y deja de publicar estado de pintado cuando no hay interfaz.
    override fun onStart() {
        super.onStart()
        controller.setUiVisible(true)
    }

    override fun onStop() {
        controller.setUiVisible(false)
        super.onStop()
    }
}
