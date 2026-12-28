package et.alpha.meret.core.maps.view

import com.google.common.truth.Truth.assertThat
import et.alpha.meret.core.model.geo.LatLng
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class SavedPlotShapesTest {
    private val a = LatLng(9.03, 38.74)
    private val b = LatLng(9.03, 38.75)
    private val c = LatLng(9.04, 38.75)

    private fun rings(plots: List<List<LatLng>>): List<JsonArray> = Json
        .parseToJsonElement(SavedPlotShapes.geoJson(plots))
        .jsonObject
        .getValue("features")
        .jsonArray
        .map { it.jsonObject.getValue("geometry").jsonObject }
        .map {
            it
                .getValue("coordinates")
                .jsonArray
                .single()
                .jsonArray
        }

    @Test
    fun `no plots is an empty collection`() {
        assertThat(rings(emptyList())).isEmpty()
    }

    @Test
    fun `each plot is a closed ring, longitude first`() {
        val drawn = rings(listOf(listOf(a, b, c), listOf(c, b, a)))

        assertThat(drawn).hasSize(2)
        assertThat(drawn[0]).hasSize(4)
        assertThat(drawn[0].first()).isEqualTo(drawn[0].last())
        val corner = drawn[0].first().jsonArray
        assertThat(corner[0].jsonPrimitive.double).isEqualTo(a.longitude)
        assertThat(corner[1].jsonPrimitive.double).isEqualTo(a.latitude)
    }

    @Test
    fun `a ring that is not a shape is left out, not an error`() {
        assertThat(rings(listOf(emptyList(), listOf(a, b)))).isEmpty()
    }
}
