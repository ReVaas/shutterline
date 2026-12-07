package dev.revaas.shutterline

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.revaas.shutterline.ui.ShutterlineApp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { ShutterlineApp(controller) }
    }

    // "Only while Shutterline is open" location mode keys off this.
    override fun onStart() {
        super.onStart()
        controller.appVisible.value = true
    }

    override fun onStop() {
        controller.appVisible.value = false
        super.onStop()
    }
}
