package dev.revaas.shutterline

import android.app.Application

class ShutterlineApplication : Application() {
    lateinit var controller: CameraController
        private set

    override fun onCreate() {
        super.onCreate()
        controller = CameraController(this)
    }
}

val android.content.Context.controller: CameraController
    get() = (applicationContext as ShutterlineApplication).controller
