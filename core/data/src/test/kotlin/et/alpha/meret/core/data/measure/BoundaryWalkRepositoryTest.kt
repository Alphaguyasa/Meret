package et.alpha.meret.core.data.measure

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.google.common.truth.Truth.assertThat
import et.alpha.meret.core.common.result.AppResult
import et.alpha.meret.core.location.filter.MotionState
import et.alpha.meret.core.location.filter.ProcessedFix
import et.alpha.meret.core.model.LocationProvider
import et.alpha.meret.core.model.TrackPoint
import et.alpha.meret.core.model.geo.LatLng
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Against a real preferences file, so a killed process can be played by opening it again. */
class BoundaryWalkRepositoryTest {
    @get:Rule
    val temporaryFolder: TemporaryFolder = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()
    private val file: File by lazy { temporaryFolder.newFile("walk.preferences_pb") }

    @After
    fun tearDown() {
        runBlocking { closeStores() }
    }

    @Test
    fun `fixes add no corners until a walk is started`() = runBlocking<Unit> {
        val phone = open()

        phone.walk.onProcessed(fix(0.0))

        assertThat(phone.walk.isWalking.first()).isFalse()
        assertThat(phone.draft.vertices.first()).isEmpty()
    }

    @Test
    fun `while walking, each fix far enough from the last adds a corner`() = runBlocking<Unit> {
        val phone = open()

        phone.walk.start(ownTrackId = null)
        listOf(0.0, 1.0, 5.0, 10.0).forEach { phone.walk.onProcessed(fix(it)) }

        assertThat(phone.walk.isWalking.first()).isTrue()
        assertThat(phone.draft.vertices.first())
            .containsExactly(north(0.0), north(5.0), north(10.0))
            .inOrder()
        assertThat(phone.walk.corners()).isEqualTo(phone.draft.vertices.first())
    }

    /** The service comes back on its own; no screen is open to start the walk again. */
    @Test
    fun `a walk goes on after the process was killed`() = runBlocking<Unit> {
        val before = open()
        before.walk.start(ownTrackId = "track-1")
        before.walk.onProcessed(fix(0.0))
        before.walk.onProcessed(fix(5.0))
        closeStores()

        val after = open()
        after.walk.onProcessed(fix(10.0))

        assertThat(after.draft.vertices.first())
            .containsExactly(north(0.0), north(5.0), north(10.0))
            .inOrder()
        assertThat(after.walk.end()).isEqualTo(AppResult.Success("track-1"))
    }

    @Test
    fun `undo takes back the last corner, and the walk goes on from there`() = runBlocking<Unit> {
        val phone = open()
        phone.walk.start(ownTrackId = null)
        phone.walk.onProcessed(fix(0.0))
        phone.walk.onProcessed(fix(5.0))

        phone.walk.undo()
        phone.walk.onProcessed(fix(20.0))

        assertThat(phone.draft.vertices.first())
            .containsExactly(north(0.0), north(20.0))
            .inOrder()
    }

    @Test
    fun `ending forgets the ring and stops adding corners`() = runBlocking<Unit> {
        val phone = open()
        phone.walk.start(ownTrackId = null)
        phone.walk.onProcessed(fix(0.0))

        val ended = phone.walk.end()
        phone.walk.onProcessed(fix(5.0))

        assertThat(ended).isEqualTo(AppResult.Success(null))
        assertThat(phone.walk.isWalking.first()).isFalse()
        assertThat(phone.draft.vertices.first()).isEmpty()
    }

    /** Carrying on after a pause must not forget which track the walk opened. */
    @Test
    fun `starting again without a track keeps the walk's own`() = runBlocking<Unit> {
        val phone = open()
        phone.walk.start(ownTrackId = "track-1")
        phone.walk.onProcessed(fix(0.0))

        phone.walk.start(ownTrackId = null)

        assertThat(phone.draft.vertices.first()).containsExactly(north(0.0))
        assertThat(phone.walk.end()).isEqualTo(AppResult.Success("track-1"))
        phone.walk.start(ownTrackId = null)
        assertThat(phone.walk.end()).isEqualTo(AppResult.Success(null))
    }

    private class Phone(
        val walk: BoundaryWalkRepository,
        val draft: MeasureRingDraftRepository,
    )

    private fun open(): Phone {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        scopes += scope
        val dataStore: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
        val draft = MeasureRingDraftRepository(dataStore)
        return Phone(BoundaryWalkRepository(dataStore, PerimeterWalkFactory(draft)), draft)
    }

    private suspend fun closeStores() {
        scopes.forEach { it.coroutineContext.job.cancelAndJoin() }
        scopes.clear()
    }

    private fun fix(metresNorth: Double): ProcessedFix = ProcessedFix(
        point =
            TrackPoint(
                id = "p",
                trackId = "t",
                seq = 0,
                position = north(metresNorth),
                accuracyMeters = 4.0,
                provider = LocationProvider.REPLAY,
                recordedAt = 0L,
                elapsedRealtimeNanos = 0L,
                filteredPosition = north(metresNorth),
                isOutlier = false,
            ),
        rejectionReason = null,
        stepMetres = 0.0,
        totalDistanceMetres = 0.0,
        movingDurationMillis = 0L,
        motionState = MotionState.MOVING,
        startedNewSegment = false,
    )

    private fun north(metres: Double): LatLng =
        LatLng(START.latitude + metres * METRES_TO_DEGREES, START.longitude)

    private companion object {
        val START = LatLng(8.9806, 38.7578)
        const val METRES_TO_DEGREES = 1.0 / 111_320.0
    }
}
