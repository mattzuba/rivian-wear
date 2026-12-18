package dev.zuba.rivian

import android.app.Application
import android.content.Context

class RivianApp : Application() {
    /** Built once per process by the active flavor ("demo" now, "live" from Milestone 2). */
    val container: AppContainer by lazy { Flavor.createContainer(this) }

    override fun onCreate() {
        super.onCreate()
        container.start()
    }
}

val Context.container: AppContainer
    get() = (applicationContext as RivianApp).container
