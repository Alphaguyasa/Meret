package et.alpha.meret.core.model.geo

import et.alpha.meret.core.model.SavedPlot
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

/**
 * Saved plots as a GeoJSON file (RFC 7946) that QGIS, Google Earth or a web map opens: one
 * Polygon per plot, longitude first, with its name, area and perimeter as properties.
 */
public object PlotsGeoJson {
    /** The media type of the file. */
    public const val MIME_TYPE: String = "application/geo+json"

    private const val SQUARE_METRES_PER_HECTARE = 10_000.0

    public fun encode(plots: List<SavedPlot>): String = buildJsonObject {
        put("type", "FeatureCollection")
        put("features", JsonArray(plots.map(::feature)))
    }.toString()

    private fun feature(plot: SavedPlot): JsonObject = buildJsonObject {
        put("type", "Feature")
        put("id", plot.id)
        put(
            "geometry",
            buildJsonObject {
                put("type", "Polygon")
                put("coordinates", JsonArray(listOf(ring(plot.vertices))))
            },
        )
        put(
            "properties",
            buildJsonObject {
                put("name", plot.name)
                put("area_m2", plot.areaSquareMetres)
                put("area_ha", plot.areaSquareMetres / SQUARE_METRES_PER_HECTARE)
                put("perimeter_m", plot.perimeterMetres)
                put("method", plot.method.wireName)
                put("recorded_at", Instant.ofEpochMilli(plot.recordedAtMillis).toString())
            },
        )
    }

    /** Closed, and counter-clockwise, as the RFC asks of an outer ring. */
    private fun ring(vertices: List<LatLng>): JsonArray {
        val ordered = if (isClockwise(vertices)) vertices.asReversed() else vertices
        return JsonArray((ordered + ordered.first()).map(::position))
    }

    /** From the signed area in degrees: only its sign matters, so no projection is needed. */
    private fun isClockwise(vertices: List<LatLng>): Boolean {
        val following = vertices.drop(1) + vertices.first()
        val doubledArea =
            vertices.zip(following).sumOf { (from, to) ->
                from.longitude * to.latitude - to.longitude * from.latitude
            }
        return doubledArea < 0.0
    }

    private fun position(point: LatLng): JsonArray =
        JsonArray(listOf(JsonPrimitive(point.longitude), JsonPrimitive(point.latitude)))
}
