package dev.plumb.app.data.catalog

import dev.plumb.app.domain.layout.CatalogItem
import dev.plumb.app.domain.layout.Finish
import dev.plumb.app.domain.layout.Mount

/** Source of placeable products. */
interface CatalogRepository {
    val items: List<CatalogItem>
    fun item(id: String): CatalogItem? = items.firstOrNull { it.id == id }
}

/** Bundled demo catalog. Dimensions follow common EU kitchen modules; prices are illustrative. */
class LocalCatalogRepository : CatalogRepository {
    override val items: List<CatalogItem> = listOf(
        CatalogItem("base60", "Base cabinet 60", Mount.FLOOR, 0.60f, 0.80f, 0.58f, 0.10f, 129, Finish.OAK),
        CatalogItem("base80", "Base cabinet 80", Mount.FLOOR, 0.80f, 0.80f, 0.58f, 0.10f, 159, Finish.OAK),
        CatalogItem("wall60", "Wall cabinet 60", Mount.WALL, 0.60f, 0.70f, 0.35f, 1.45f, 95, Finish.WHITE),
        CatalogItem("wall80", "Wall cabinet 80", Mount.WALL, 0.80f, 0.70f, 0.35f, 1.45f, 115, Finish.WHITE),
        CatalogItem("tall60", "Tall unit 60", Mount.FLOOR, 0.60f, 2.10f, 0.58f, 0.10f, 279, Finish.GRAPHITE),
        CatalogItem("shelf120", "Floating shelf 120", Mount.FREE, 1.20f, 0.04f, 0.25f, 1.20f, 49, Finish.OAK),
    )
}
