package et.alpha.meret.core.model.geo

import com.google.common.truth.Truth.assertThat
import et.alpha.meret.core.model.MeasurementMethod
import et.alpha.meret.core.model.SavedPlot
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class PlotsGeoJsonTest {
    private val southWest = LatLng(9.03, 38.74)
    private val southEast = LatLng(9.03, 38.75)
    private val northEast = LatLng(9.04, 38.75)

    private val plot =
        SavedPlot(
            id = "m-1",
            name = "የአበበ \"ማሳ\"",
            vertices = listOf(southWest, southEast, northEast),
            areaSquareMetres = 12_500.0,
            perimeterMetres = 480.5,
            method = MeasurementMethod.WALKED,
            recordedAtMillis = 1_767_225_600_000L,
        )

    private fun features(plots: List<SavedPlot>): List<JsonObject> {
        val file = Json.parseToJsonElement(PlotsGeoJson.encode(plots)).jsonObject
        assertThat(file.getValue("type").jsonPrimitive.content).isEqualTo("FeatureCollection")
        return file.getValue("features").jsonArray.map { it.jsonObject }
    }

    private fun JsonObject.ring(): List<LatLng> = getValue("geometry")
        .jsonObject
        .getValue("coordinates")
        .jsonArray
        .single()
        .jsonArray
        .map { it.jsonArray }
        .map { LatLng(it[1].jsonPrimitive.double, it[0].jsonPrimitive.double) }

    @Test
    fun `no plots is an empty collection`() {
        assertThat(features(emptyList())).isEmpty()
    }

    @Test
    fun `a plot carries its name and figures, whatever is in the name`() {
        val properties = features(listOf(plot)).single().getValue("properties").jsonObject

        assertThat(properties.getValue("name").jsonPrimitive.content).isEqualTo(plot.name)
        assertThat(properties.getValue("area_m2").jsonPrimitive.double).isEqualTo(12_500.0)
        assertThat(properties.getValue("area_ha").jsonPrimitive.double).isEqualTo(1.25)
        assertThat(properties.getValue("perimeter_m").jsonPrimitive.double).isEqualTo(480.5)
        assertThat(properties.getValue("method").jsonPrimitive.content).isEqualTo("walked")
        assertThat(properties.getValue("recorded_at").jsonPrimitive.content)
            .isEqualTo("2026-01-01T00:00:00Z")
    }

    @Test
    fun `the ring is closed and counter-clockwise, whichever way it was walked`() {
        val clockwise = plot.copy(vertices = listOf(northEast, southEast, southWest))

        val rings = features(listOf(plot, clockwise)).map { it.ring() }

        assertThat(rings[0])
            .containsExactly(southWest, southEast, northEast, southWest)
            .inOrder()
        assertThat(rings[1]).isEqualTo(rings[0])
    }

    @Test
    fun `the bounds hold every corner`() {
        assertThat(plot.bounds).isEqualTo(BoundingBox(9.03, 38.74, 9.04, 38.75))
    }
}
