package et.alpha.meret.core.model

import et.alpha.meret.core.model.geo.BoundingBox
import et.alpha.meret.core.model.geo.LatLng

/** A measured plot as the list, the map and the export need it. An unnamed one has an empty [name]. */
public data class SavedPlot(
    public val id: String,
    public val name: String,
    /** The corners in order, open: the first is not repeated. Never empty. */
    public val vertices: List<LatLng>,
    public val areaSquareMetres: Double,
    public val perimeterMetres: Double,
    public val method: MeasurementMethod,
    public val recordedAtMillis: Long,
) {
    init {
        require(vertices.isNotEmpty()) { "a plot has corners" }
    }

    /** The smallest box around the plot, for showing all of it on the map. */
    public val bounds: BoundingBox
        get() =
            BoundingBox(
                minLatitude = vertices.minOf { it.latitude },
                minLongitude = vertices.minOf { it.longitude },
                maxLatitude = vertices.maxOf { it.latitude },
                maxLongitude = vertices.maxOf { it.longitude },
            )
}
