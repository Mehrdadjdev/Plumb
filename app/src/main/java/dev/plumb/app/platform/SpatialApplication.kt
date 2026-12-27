package dev.plumb.app.platform

import android.app.Application
import com.pico.spatial.ui.foundation.dsl.launch
import dev.plumb.app.mainApp

class SpatialApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        launch(::mainApp)
    }
}
