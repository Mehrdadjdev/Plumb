package dev.plumb.app.data.layout

import android.content.Context
import dev.plumb.app.domain.model.SavedLayout

/** Keeps the last layout so it is back on the walls after a relaunch. */
interface LayoutRepository {
    fun load(): SavedLayout?
    fun save(layout: SavedLayout)
}

/** Stores the layout in app-private SharedPreferences. Nothing leaves the device. */
class PrefsLayoutRepository(context: Context) : LayoutRepository {
    private val prefs = context.applicationContext.getSharedPreferences("plumb_layout", Context.MODE_PRIVATE)

    override fun load(): SavedLayout? = SavedLayout.decode(prefs.getString(KEY, null))

    override fun save(layout: SavedLayout) {
        prefs.edit().putString(KEY, layout.encode()).apply()
    }

    private companion object {
        const val KEY = "layout_v1"
    }
}

/** No-op store for previews and tests. */
object NoLayoutRepository : LayoutRepository {
    override fun load(): SavedLayout? = null
    override fun save(layout: SavedLayout) = Unit
}
