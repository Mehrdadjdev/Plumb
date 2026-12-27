package dev.plumb.app.data.room

/**
 * The current set of tracked anchors. Incremental events keep it fresh between snapshots;
 * [replaceAll] with the platform's full snapshot is the truth, so anchors whose REMOVED
 * event never arrived (a tracking re-localisation, for example) cannot linger.
 */
class AnchorSet<T>(private val idOf: (T) -> String) {
    private val byId = LinkedHashMap<String, T>()

    @Synchronized fun upsert(item: T): List<T> { byId[idOf(item)] = item; return snapshot() }

    @Synchronized fun remove(id: String): List<T> { byId.remove(id); return snapshot() }

    @Synchronized fun replaceAll(items: List<T>): List<T> {
        byId.clear()
        items.forEach { byId[idOf(it)] = it }
        return snapshot()
    }

    @Synchronized fun clear() = byId.clear()

    @Synchronized fun snapshot(): List<T> = byId.values.toList()
}
