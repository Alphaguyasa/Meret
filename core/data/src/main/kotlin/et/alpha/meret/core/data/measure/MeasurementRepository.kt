package et.alpha.meret.core.data.measure

import android.database.SQLException
import et.alpha.meret.core.common.dispatcher.DispatcherProvider
import et.alpha.meret.core.common.result.AppError
import et.alpha.meret.core.common.result.AppResult
import et.alpha.meret.core.common.time.TimeProvider
import et.alpha.meret.core.common.uuid.UuidV7Generator
import et.alpha.meret.core.data.tracking.RoomNewTrackStore
import et.alpha.meret.core.database.dao.MeasurementDao
import et.alpha.meret.core.database.entity.MeasurementEntity
import et.alpha.meret.core.model.MeasurementKind
import et.alpha.meret.core.model.SavedPlot
import et.alpha.meret.core.model.SyncState
import et.alpha.meret.core.model.TrackNames
import et.alpha.meret.core.model.geo.RingGeoJson
import et.alpha.meret.domain.measure.MeasurementStore
import et.alpha.meret.domain.measure.NewMeasurement
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** The saved plots, for the list, the map and the export. */
public interface PlotRepository {
    /** Every plot on this device that has not been deleted, newest first. */
    public fun observePlots(): Flow<List<SavedPlot>>

    /**
     * Names a plot, as [TrackNames.normalise] makes it; blank removes the name. The plot is
     * queued to sync again. No such plot is [AppError.Storage.Kind.NotFound].
     */
    public suspend fun rename(
        plotId: String,
        name: String,
    ): AppResult<Unit>

    /** The user's delete: the plot leaves every list, but its row is kept, like a track's. */
    public suspend fun discard(plotId: String): AppResult<Unit>
}

/**
 * Measurements in Room.
 *
 * Like a track or a waypoint, a measurement saved before sign-in exists goes under
 * [RoomNewTrackStore.LOCAL_PROJECT_ID] and is written `pending`; sync moves it to a real
 * project before upload.
 */
public class MeasurementRepository
    @Inject
    internal constructor(
        private val measurementDao: MeasurementDao,
        private val ids: UuidV7Generator,
        private val time: TimeProvider,
        private val dispatchers: DispatcherProvider,
    ) : MeasurementStore,
        PlotRepository {
        override fun observePlots(): Flow<List<SavedPlot>> = measurementDao
            .observePlots()
            .map { rows -> rows.mapNotNull { it.toSavedPlot() } }
            .flowOn(dispatchers.default)

        override suspend fun rename(
            plotId: String,
            name: String,
        ): AppResult<Unit> = changing {
            measurementDao.renameMeasurement(
                measurementId = plotId,
                name = TrackNames.normalise(name).orEmpty(),
                updatedAt = time.nowMillis(),
            )
        }

        override suspend fun discard(plotId: String): AppResult<Unit> = changing {
            measurementDao.discardMeasurement(plotId, updatedAt = time.nowMillis())
        }

        private suspend fun changing(update: suspend () -> Int): AppResult<Unit> =
            withContext(dispatchers.io) {
                try {
                    if (update() > 0) {
                        AppResult.Success(Unit)
                    } else {
                        AppResult.Failure(AppError.Storage(AppError.Storage.Kind.NotFound))
                    }
                } catch (e: SQLException) {
                    AppResult.Failure(AppError.Storage(AppError.Storage.Kind.WriteFailed, e))
                }
            }

        /** Null for a row whose ring cannot be read: it is kept, but there is nothing to draw. */
        private fun MeasurementEntity.toSavedPlot(): SavedPlot? {
            val ring = RingGeoJson.decode(verticesGeoJson)?.takeIf { it.isNotEmpty() }
            return ring?.let {
                SavedPlot(
                    id = id,
                    name = name,
                    vertices = it,
                    areaSquareMetres = areaSquareMeters ?: 0.0,
                    perimeterMetres = perimeterMeters ?: 0.0,
                    method = method,
                    recordedAtMillis = recordedAt,
                )
            }
        }

        override suspend fun save(measurement: NewMeasurement): AppResult<String> =
            withContext(dispatchers.io) {
                try {
                    val now = time.nowMillis()
                    val row =
                        MeasurementEntity(
                            id = ids.generate(),
                            projectId = RoomNewTrackStore.LOCAL_PROJECT_ID,
                            name = measurement.name,
                            kind = MeasurementKind.AREA,
                            verticesGeoJson = measurement.verticesGeoJson,
                            areaSquareMeters = measurement.areaSquareMetres,
                            perimeterMeters = measurement.perimeterMetres,
                            method = measurement.method,
                            recordedAt = now,
                            updatedAt = now,
                            syncState = SyncState.PENDING,
                        )
                    measurementDao.upsertMeasurement(row)
                    AppResult.Success(row.id)
                } catch (e: SQLException) {
                    AppResult.Failure(AppError.Storage(AppError.Storage.Kind.WriteFailed, e))
                }
            }
    }
