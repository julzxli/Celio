package app.celio

import android.app.Application
import app.celio.core.Hub

class CelioApp : Application() {
    lateinit var hub: Hub
        private set

    override fun onCreate() {
        super.onCreate()
        hub = Hub(this)
    }
}
