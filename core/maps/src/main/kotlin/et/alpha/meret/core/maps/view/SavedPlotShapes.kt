package et.alpha.meret.core.maps.view

import et.alpha.meret.core.model.geo.LatLng
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The saved plots as GeoJSON for one source: a Polygon each, which a fill layer shades and a
 * line layer outlines.
 */
internal object SavedPlotShapes {
    const val SOURCE_ID = "meret-saved-plots"
    const val FILL_LAYER_ID = "meret-saved-plots-fill"
    const val LINE_LAYER_ID = "meret-saved-plots-line"

    private const val MIN_CORNERS = 3

    /** An empty collection for no plots. A ring of fewer than three corners is left out. */
    fun geoJson(rings: List<List<LatLng>>): String = buildJsonObject {
        put("type", "FeatureCollection")
        put("features", JsonArray(rings.filter { it.size >= MIN_CORNERS }.map(::feature)))
    }.toString()

    private fun feature(ring: List<LatLng>): JsonObject = buildJsonObject {
        val closed = (ring + ring.first()).map(::position)
        put("type", "Feature")
        put(
            "geometry",
            buildJsonObject {
                put("type", "Polygon")
                put("coordinates", JsonArray(listOf(JsonArray(closed))))
            },
        )
        put("properties", JsonObject(emptyMap()))
    }

    private fun position(point: LatLng): JsonArray =
        JsonArray(listOf(JsonPrimitive(point.longitude), JsonPrimitive(point.latitude)))
}
