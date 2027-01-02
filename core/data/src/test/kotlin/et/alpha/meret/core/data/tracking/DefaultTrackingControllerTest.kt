package et.alpha.meret.core.data.tracking

import android.database.sqlite.SQLiteFullException
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import et.alpha.meret.core.common.dispatcher.DispatcherProvider
import et.alpha.meret.core.common.result.AppError
import et.alpha.meret.core.common.result.AppResult
import et.alpha.meret.core.common.result.errorOrNull
import et.alpha.meret.core.common.telemetry.NoOpTelemetry
import et.alpha.meret.core.common.time.SystemTimeProvider
import et.alpha.meret.core.common.time.TimeProvider
import et.alpha.meret.core.common.uuid.UuidV7Generator
import et.alpha.meret.core.database.MeretDatabase
import et.alpha.meret.core.database.dao.TrackDao
import et.alpha.meret.core.database.dao.TrackPointDao
import et.alpha.meret.core.database.entity.TrackEntity
import et.alpha.meret.core.database.entity.TrackPointEntity
import et.alpha.meret.core.datastore.TrackingConfigStore
import et.alpha.meret.core.datastore.TrackingSessionStore
import et.alpha.meret.core.location.EngineCapabilities
import et.alpha.meret.core.location.EngineKind
import et.alpha.meret.core.location.LocationEngine
import et.alpha.meret.core.location.RawFix
import et.alpha.meret.core.model.LocationProvider
import et.alpha.meret.core.model.TrackStatus
import et.alpha.meret.core.model.TrackingConfig
import et.alpha.meret.core.model.TrackingSession
import et.alpha.meret.core.model.geo.LatLng
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.Executors

/**
 * The controller against real Room (in memory), a real preferences file and a fake engine.
 *
 * "Process death" is a second controller built on the same database and stores with a fresh
 * engine, which is what a restarted service gets. `runBlocking` on real threads for the same
 * reason as `TrackRecorderTest`: Room's executor is invisible to virtual time.
 */
@RunWith(RobolectricTestRunner::class)
class DefaultTrackingControllerTest {
    @get:Rule
    val temporaryFolder: TemporaryFolder = TemporaryFolder()

    private lateinit var database: MeretDatabase
    private lateinit var thread: ExecutorCoroutineDispatcher
    private lateinit var dataStoreScope: CoroutineScope
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var sessionStore: TrackingSessionStore
    private lateinit var configStore: TrackingConfigStore

    @Before
    fun setUp() {
        database =
            Room
                .inMemoryDatabaseBuilder(
                    ApplicationProvider.getApplicationContext(),
                    MeretDatabase::class.java,
                ).allowMainThreadQueries()
                .build()
        thread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        // Its own scope, cancelled after each test: DataStore's default scope is never ended,
        // so each test would leave a live instance on its file behind (run 12's CI hang).
        dataStoreScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        dataStore =
            PreferenceDataStoreFactory.create(
                scope = dataStoreScope,
                produceFile = { File(temporaryFolder.root, "meret.preferences_pb") },
            )
        sessionStore = TrackingSessionStore(dataStore)
        configStore = TrackingConfigStore(dataStore)
        runBlocking {
            database.trackDao().upsertTrack(track(TRACK_ID))
            // One fix per batch, so every emitted fix is in Room by the time it is counted.
            configStore.set(TrackingConfig(writeBatchSize = 1))
        }
    }

    @After
    fun tearDown() {
        dataStoreScope.cancel()
        thread.close()
        database.close()
    }

    @Test
    fun `start persists the session, runs the engine and records its fixes`() = runBlocking<Unit> {
        val engine = FakeEngine()
        val controller = controller(engine)

        val result = controller.start(TRACK_ID)

        assertThat(result).isEqualTo(AppResult.Success(Unit))
        assertThat(controller.state.value)
            .isEqualTo(TrackingState.Recording(TRACK_ID, isPaused = false))
        assertThat(engine.isRunning).isTrue()
        assertThat(sessionStore.session.first()?.trackId).isEqualTo(TRACK_ID)
        assertThat(status()).isEqualTo(TrackStatus.ACTIVE)

        engine.emit(fixes(count = 3))
        awaitPointCount(3)
    }

    @Test
    fun `start on a track with no row fails and opens nothing`() = runBlocking<Unit> {
        val engine = FakeEngine()
        val controller = controller(engine)

        val result = controller.start("no-such-track")

        assertThat(result.errorOrNull()).isInstanceOf(AppError.Storage::class.java)
        assertThat(controller.state.value).isEqualTo(TrackingState.Idle)
        assertThat(engine.isRunning).isFalse()
        assertThat(sessionStore.session.first()).isNull()
    }

    @Test
    fun `start while recording another track is a conflict`() = runBlocking<Unit> {
        database.trackDao().upsertTrack(track(OTHER_TRACK_ID))
        val controller = controller(FakeEngine())
        controller.start(TRACK_ID)

        val again = controller.start(TRACK_ID)
        val other = controller.start(OTHER_TRACK_ID)

        assertThat(again).isEqualTo(AppResult.Success(Unit))
        assertThat(other.errorOrNull()).isInstanceOf(AppError.Conflict::class.java)
        assertThat(sessionStore.session.first()?.trackId).isEqualTo(TRACK_ID)
    }

    @Test
    fun `pause stops the engine and resume restarts it on the same track`() = runBlocking<Unit> {
        val engine = FakeEngine()
        val controller = controller(engine)
        controller.start(TRACK_ID)

        controller.pause()

        assertThat(engine.isRunning).isFalse()
        assertThat(controller.state.value)
            .isEqualTo(TrackingState.Recording(TRACK_ID, isPaused = true))
        assertThat(sessionStore.session.first()?.isPaused).isTrue()
        assertThat(status()).isEqualTo(TrackStatus.PAUSED)

        controller.resume()

        assertThat(engine.isRunning).isTrue()
        assertThat(controller.state.value)
            .isEqualTo(TrackingState.Recording(TRACK_ID, isPaused = false))
        assertThat(sessionStore.session.first()?.isPaused).isFalse()
        assertThat(status()).isEqualTo(TrackStatus.ACTIVE)
    }

    @Test
    fun `the live line follows the recording and goes when it stops`() = runBlocking<Unit> {
        val engine = FakeEngine()
        val controller = controller(engine)
        assertThat(controller.activeLine.first()).isNull()

        controller.start(TRACK_ID)
        engine.emit(fixes(count = 5))
        awaitPointCount(5)
        val line =
            withTimeout(TIMEOUT_MS) {
                controller.activeLine.first { (it?.segments?.singleOrNull()?.size ?: 0) >= 2 }
            }

        // A walk north from the base point, in one segment.
        val segment = checkNotNull(line).segments.single()
        assertThat(segment.first().latitude).isWithin(LINE_TOLERANCE_DEGREES).of(BASE_LATITUDE)
        assertThat(segment.last().latitude).isGreaterThan(segment.first().latitude)

        controller.stop()
        assertThat(controller.activeLine.first()).isNull()
        assertThat(database.trackPointDao().countPoints(TRACK_ID)).isEqualTo(5)
    }

    @Test
    fun `stop completes the track, keeps its points and clears the session`() = runBlocking<Unit> {
        val engine = FakeEngine()
        val controller = controller(engine)
        controller.start(TRACK_ID)
        engine.emit(fixes(count = 4))
        awaitPointCount(4)

        controller.stop()

        assertThat(engine.isRunning).isFalse()
        assertThat(database.trackPointDao().countPoints(TRACK_ID)).isEqualTo(4)
        val track = checkNotNull(database.trackDao().getTrack(TRACK_ID))
        assertThat(track.status).isEqualTo(TrackStatus.COMPLETED)
        assertThat(track.endedAt).isNotNull()
        assertThat(sessionStore.session.first()).isNull()
        assertThat(controller.state.value).isEqualTo(TrackingState.Idle)
    }

    @Test
    fun `reopen after stop continues the same track in a new segment`() = runBlocking<Unit> {
        val engine = FakeEngine()
        val controller = controller(engine)
        val walk = fixes(count = 6)
        controller.start(TRACK_ID)
        engine.emit(walk.take(3))
        awaitPointCount(3)
        controller.stop()

        val result = controller.reopen(TRACK_ID)

        assertThat(result).isEqualTo(AppResult.Success(Unit))
        assertThat(engine.isRunning).isTrue()
        assertThat(controller.state.value)
            .isEqualTo(TrackingState.Recording(TRACK_ID, isPaused = false))
        val reopened = checkNotNull(database.trackDao().getTrack(TRACK_ID))
        assertThat(reopened.status).isEqualTo(TrackStatus.ACTIVE)
        assertThat(reopened.endedAt).isNull()
        assertThat(sessionStore.session.first()?.trackId).isEqualTo(TRACK_ID)

        engine.emit(walk.drop(3))
        awaitPointCount(6)
        val points = database.trackPointDao().getPoints(TRACK_ID).sortedBy { it.seq }
        assertThat(points.map { it.seq }).containsExactly(0, 1, 2, 3, 4, 5).inOrder()
        assertThat(points.map { it.segmentIndex }.distinct()).containsExactly(0, 1).inOrder()
        val segments =
            withTimeout(TIMEOUT_MS) { controller.activeSegmentCount.first { it == 2 } }
        assertThat(segments).isEqualTo(2)
    }

    @Test
    fun `only the track stopped last can be reopened, and only while idle`() = runBlocking<Unit> {
        database.trackDao().upsertTrack(track(OTHER_TRACK_ID).copy(status = TrackStatus.COMPLETED))
        val engine = FakeEngine()
        val controller = controller(engine)

        assertThat(controller.reopen(OTHER_TRACK_ID).errorOrNull())
            .isInstanceOf(AppError.Conflict::class.java)

        controller.start(TRACK_ID)
        controller.stop()
        controller.start(OTHER_TRACK_ID)

        assertThat(controller.reopen(TRACK_ID).errorOrNull())
            .isInstanceOf(AppError.Conflict::class.java)
        assertThat(database.trackDao().getTrack(TRACK_ID)?.status)
            .isEqualTo(TrackStatus.COMPLETED)
    }

    @Test
    fun `a track deleted after its stop is not reopened`() = runBlocking<Unit> {
        val engine = FakeEngine()
        val controller = controller(engine)
        controller.start(TRACK_ID)
        controller.stop()
        database.trackDao().discardTrack(TRACK_ID, updatedAt = BASE_MILLIS)

        val result = controller.reopen(TRACK_ID)

        assertThat(result.errorOrNull()).isInstanceOf(AppError.Storage::class.java)
        assertThat(engine.isRunning).isFalse()
        assertThat(controller.state.value).isEqualTo(TrackingState.Idle)
        assertThat(status()).isEqualTo(TrackStatus.DISCARDED)
    }

    @Test
    fun `segment count is null while idle and counts the recording's segments`() =
        runBlocking<Unit> {
            val engine = FakeEngine()
            val controller = controller(engine)
            assertThat(controller.activeSegmentCount.first()).isNull()

            controller.start(TRACK_ID)
            engine.emit(fixes(count = 2))
            awaitPointCount(2)

            val segments =
                withTimeout(TIMEOUT_MS) { controller.activeSegmentCount.first { it == 1 } }
            assertThat(segments).isEqualTo(1)
            controller.stop()
            assertThat(controller.activeSegmentCount.first()).isNull()
        }

    @Test
    fun `starting a track completes the one a killed process left open`() = runBlocking<Unit> {
        val before = FakeEngine()
        controller(before).start(TRACK_ID)
        before.emit(fixes(count = 3))
        awaitPointCount(3)
        val left = checkNotNull(database.trackDao().getTrack(TRACK_ID))
        database.trackDao().upsertTrack(track(OTHER_TRACK_ID))

        val restarted = controller(FakeEngine())
        val result = restarted.start(OTHER_TRACK_ID)

        assertThat(result).isEqualTo(AppResult.Success(Unit))
        val finished = checkNotNull(database.trackDao().getTrack(TRACK_ID))
        assertThat(finished.status).isEqualTo(TrackStatus.COMPLETED)
        assertThat(finished.endedAt).isEqualTo(left.updatedAt)
        assertThat(finished.pointCount).isEqualTo(3)
        assertThat(sessionStore.session.first()?.trackId).isEqualTo(OTHER_TRACK_ID)
    }

    /** Invariant 7: the restarted service continues the same track, not a new one. */
    @Test
    fun `restore after process death continues the same track`() = runBlocking<Unit> {
        val fixes = fixes(count = 5)
        val before = FakeEngine()
        controller(before).start(TRACK_ID)
        before.emit(fixes.take(3))
        awaitPointCount(3)

        val after = FakeEngine()
        val restarted = controller(after)
        val restored = restarted.restore()

        assertThat(restored)
            .isEqualTo(AppResult.Success(TrackingState.Recording(TRACK_ID, isPaused = false)))
        assertThat(after.isRunning).isTrue()
        after.emit(fixes.drop(3))
        awaitPointCount(5)
        val seqs =
            database
                .trackPointDao()
                .getPoints(TRACK_ID)
                .map { it.seq }
                .sorted()
        assertThat(seqs).containsExactly(0, 1, 2, 3, 4).inOrder()
    }

    @Test
    fun `restore of a paused session stays paused with the engine off`() = runBlocking<Unit> {
        sessionStore.start(session().copy(isPaused = true))
        val engine = FakeEngine()
        val controller = controller(engine)

        val restored = controller.restore()

        assertThat(restored)
            .isEqualTo(AppResult.Success(TrackingState.Recording(TRACK_ID, isPaused = true)))
        assertThat(engine.isRunning).isFalse()
    }

    @Test
    fun `restore with no session does nothing`() = runBlocking<Unit> {
        val engine = FakeEngine()

        val restored = controller(engine).restore()

        assertThat(restored).isEqualTo(AppResult.Success(TrackingState.Idle))
        assertThat(engine.isRunning).isFalse()
    }

    @Test
    fun `restore clears a session whose track is already completed`() = runBlocking<Unit> {
        database.trackDao().upsertTrack(track(TRACK_ID).copy(status = TrackStatus.COMPLETED))
        sessionStore.start(session())
        val engine = FakeEngine()

        val restored = controller(engine).restore()

        assertThat(restored).isEqualTo(AppResult.Success(TrackingState.Idle))
        assertThat(engine.isRunning).isFalse()
        assertThat(sessionStore.session.first()).isNull()
    }

    /** A revoked permission must not lose the track: it opens paused, ready to resume. */
    @Test
    fun `a revoked location permission leaves the track open and paused`() = runBlocking<Unit> {
        val engine = FakeEngine(permissionDenied = true)
        val controller = controller(engine)

        val result = controller.start(TRACK_ID)

        assertThat(result.errorOrNull()).isInstanceOf(AppError.Permission::class.java)
        assertThat(controller.state.value)
            .isEqualTo(TrackingState.Recording(TRACK_ID, isPaused = true))
        assertThat(sessionStore.session.first()?.isPaused).isTrue()
        assertThat(status()).isEqualTo(TrackStatus.PAUSED)
    }

    /** The batch stays in memory and the recording goes on: no crash, and no point lost. */
    @Test
    fun `a full phone is reported, and the track is written once there is room`() =
        runBlocking<Unit> {
            configStore.set(TrackingConfig(writeBatchSize = 1, writeBatchWindowMillis = RETRY_MS))
            val engine = FakeEngine()
            val points = FullPhonePointDao(database.trackPointDao())
            val controller = controller(engine, pointDao = points)
            controller.start(TRACK_ID)

            points.isFull = true
            engine.emit(fixes(count = 4))
            controller.awaitRecording(isPaused = false, isWriteRefused = true)
            assertThat(database.trackPointDao().countPoints(TRACK_ID)).isEqualTo(0)

            points.isFull = false
            awaitPointCount(4)
            controller.awaitRecording(isPaused = false, isWriteRefused = false)
            val seqs = database.trackPointDao().getPoints(TRACK_ID).map { it.seq }
            assertThat(seqs).containsExactly(0, 1, 2, 3)
        }

    @Test
    fun `a stop the phone refuses leaves the track paused, to be stopped again`() =
        runBlocking<Unit> {
            configStore.set(TrackingConfig(writeBatchSize = 1, writeBatchWindowMillis = NEVER_MS))
            val engine = FakeEngine()
            val points = FullPhonePointDao(database.trackPointDao())
            val controller = controller(engine, pointDao = points)
            controller.start(TRACK_ID)
            points.isFull = true
            engine.emit(fixes(count = 3))
            controller.awaitRecording(isPaused = false, isWriteRefused = true)

            withTimeout(TIMEOUT_MS) { controller.stop() }

            assertThat(engine.isRunning).isFalse()
            controller.awaitRecording(isPaused = true, isWriteRefused = true)
            assertThat(sessionStore.session.first()?.trackId).isEqualTo(TRACK_ID)

            points.isFull = false
            withTimeout(TIMEOUT_MS) { controller.stop() }

            assertThat(controller.state.value).isEqualTo(TrackingState.Idle)
            assertThat(status()).isEqualTo(TrackStatus.COMPLETED)
            assertThat(database.trackPointDao().countPoints(TRACK_ID)).isEqualTo(3)
        }

    @Test
    fun `a recording goes on after a refused stop`() = runBlocking<Unit> {
        configStore.set(TrackingConfig(writeBatchSize = 1, writeBatchWindowMillis = NEVER_MS))
        val walk = fixes(count = 5)
        val engine = FakeEngine()
        val points = FullPhonePointDao(database.trackPointDao())
        val controller = controller(engine, pointDao = points)
        controller.start(TRACK_ID)
        points.isFull = true
        engine.emit(walk.take(3))
        controller.awaitRecording(isPaused = false, isWriteRefused = true)
        withTimeout(TIMEOUT_MS) { controller.stop() }

        points.isFull = false
        controller.resume()
        engine.emit(walk.drop(3))
        controller.pause()

        val rows = database.trackPointDao().getPoints(TRACK_ID).sortedBy { it.seq }
        assertThat(rows.map { it.seq }).containsAtLeast(0, 1, 2).inOrder()
        assertThat(rows.take(3).map { it.segmentIndex }.distinct()).containsExactly(0)
        controller.awaitRecording(isPaused = true, isWriteRefused = false)
    }

    @Test
    fun `a track that cannot be closed stays open and can be stopped again`() = runBlocking<Unit> {
        val engine = FakeEngine()
        val tracks = FullPhoneTrackDao(database.trackDao())
        val controller = controller(engine, trackDao = tracks)
        controller.start(TRACK_ID)
        engine.emit(fixes(count = 2))
        awaitPointCount(2)
        tracks.isFull = true

        controller.stop()
        controller.awaitRecording(isPaused = true, isWriteRefused = true)

        tracks.isFull = false
        controller.stop()
        assertThat(controller.state.value).isEqualTo(TrackingState.Idle)
        assertThat(status()).isEqualTo(TrackStatus.COMPLETED)
        assertThat(database.trackPointDao().countPoints(TRACK_ID)).isEqualTo(2)
    }

    @Test
    fun `correcting the phone's clock does not move the start of the recording`() =
        runBlocking<Unit> {
            val time = FakeTime(wallMillis = BASE_MILLIS, elapsedMillis = 5_000L)
            val controller = controller(FakeEngine(), time = time)
            assertThat(controller.startedAtElapsedMillis.value).isNull()

            controller.start(TRACK_ID)
            time.wallMillis += A_YEAR_MS
            time.elapsedMillis += 60_000L
            controller.pause()
            controller.resume()
            assertThat(controller.startedAtElapsedMillis.value).isEqualTo(5_000L)

            controller.stop()
            assertThat(controller.startedAtElapsedMillis.value).isNull()
            controller.reopen(TRACK_ID)
            assertThat(controller.startedAtElapsedMillis.value).isEqualTo(5_000L)
        }

    @Test
    fun `after the phone restarted the recording keeps the time it has lasted`() =
        runBlocking<Unit> {
            sessionStore.start(session())
            // An hour into the recording, and ten seconds after the phone came back on.
            val time = FakeTime(wallMillis = BASE_MILLIS + 3_600_000L, elapsedMillis = 10_000L)
            val controller = controller(FakeEngine(), time = time)

            controller.restore()

            assertThat(controller.startedAtElapsedMillis.value).isEqualTo(10_000L - 3_600_000L)
        }

    private suspend fun DefaultTrackingController.awaitRecording(
        isPaused: Boolean,
        isWriteRefused: Boolean,
    ) {
        withTimeout(TIMEOUT_MS) {
            state.first { it == TrackingState.Recording(TRACK_ID, isPaused, isWriteRefused) }
        }
    }

    private fun controller(
        engine: LocationEngine,
        pointDao: TrackPointDao = database.trackPointDao(),
        trackDao: TrackDao = database.trackDao(),
        time: TimeProvider = SystemTimeProvider(),
    ) = DefaultTrackingController(
        engine = engine,
        recorder =
            TrackRecorder(
                trackDao = database.trackDao(),
                trackPointDao = pointDao,
                dispatchers = SingleThreadDispatchers(thread),
                timeProvider = time,
                uuidGenerator = UuidV7Generator(SystemTimeProvider()),
                fixListener = {},
            ),
        sessionStore = sessionStore,
        configStore = configStore,
        trackDao = trackDao,
        telemetry = NoOpTelemetry,
    )

    private suspend fun status(): TrackStatus? = database.trackDao().getTrack(TRACK_ID)?.status

    private suspend fun awaitPointCount(expected: Int) {
        withTimeout(TIMEOUT_MS) {
            while (database.trackPointDao().countPoints(TRACK_ID) < expected) delay(POLL_MS)
        }
    }

    /** A slow, accurate walk north: one fix a second, two metres apart. */
    private fun fixes(count: Int): List<RawFix> = List(count) { index ->
        RawFix(
            position = LatLng(BASE_LATITUDE + index * METRES_TO_DEGREES * 2, BASE_LONGITUDE),
            accuracyMetres = 5.0,
            elapsedRealtimeNanos = BASE_NANOS + index * NANOS_PER_SECOND,
            recordedAtMillis = BASE_MILLIS + index * MILLIS_PER_SECOND,
            provider = LocationProvider.GPS,
        )
    }

    private fun track(id: String) = TrackEntity(
        id = id,
        projectId = "project-1",
        deviceId = "device-1",
        userId = "user-1",
        startedAt = BASE_MILLIS,
        status = TrackStatus.ACTIVE,
        updatedAt = BASE_MILLIS,
    )

    private fun session() = TrackingSession(
        trackId = TRACK_ID,
        startedAtMillis = BASE_MILLIS,
        startedAtElapsedRealtimeNanos = BASE_NANOS,
    )

    private class FakeTime(
        var wallMillis: Long,
        var elapsedMillis: Long,
    ) : TimeProvider {
        override fun nowMillis(): Long = wallMillis

        override fun elapsedRealtimeNanos(): Long = elapsedMillis * 1_000_000L
    }

    /** Refuses every batch while [isFull], as SQLite does on a phone with no space left. */
    private class FullPhonePointDao(
        private val real: TrackPointDao,
    ) : TrackPointDao by real {
        @Volatile
        var isFull: Boolean = false

        override suspend fun appendBatch(
            trackId: String,
            points: List<TrackPointEntity>,
            distanceDeltaMeters: Double,
            movingDurationDeltaMillis: Long,
            updatedAt: Long,
        ): Int {
            if (isFull) throw SQLiteFullException("database or disk is full")
            return real.appendBatch(
                trackId,
                points,
                distanceDeltaMeters,
                movingDurationDeltaMillis,
                updatedAt,
            )
        }
    }

    /** Refuses to close or mark a track while [isFull]. */
    private class FullPhoneTrackDao(
        private val real: TrackDao,
    ) : TrackDao by real {
        @Volatile
        var isFull: Boolean = false

        override suspend fun endTrack(
            trackId: String,
            status: TrackStatus,
            endedAt: Long,
            updatedAt: Long,
        ) {
            if (isFull) throw SQLiteFullException("database or disk is full")
            real.endTrack(trackId, status, endedAt, updatedAt)
        }

        override suspend fun updateStatus(
            trackId: String,
            status: TrackStatus,
            updatedAt: Long,
        ) {
            if (isFull) throw SQLiteFullException("database or disk is full")
            real.updateStatus(trackId, status, updatedAt)
        }
    }

    /** Records start/stop and replays fixes on demand. Throws like a real engine on denial. */
    private class FakeEngine(
        private val permissionDenied: Boolean = false,
    ) : LocationEngine {
        private val source = MutableSharedFlow<RawFix>(extraBufferCapacity = 64)

        @Volatile
        var isRunning: Boolean = false
            private set

        override val fixes: Flow<RawFix> = source

        override val capabilities: EngineCapabilities =
            EngineCapabilities(
                kind = EngineKind.REPLAY,
                supportsBatching = false,
                supportsGnssStatus = false,
                reportsSpeed = false,
            )

        override suspend fun start(config: TrackingConfig) {
            if (permissionDenied) throw SecurityException("location permission revoked")
            isRunning = true
        }

        override suspend fun stop() {
            isRunning = false
        }

        override suspend fun lastKnown(): RawFix? = null

        suspend fun emit(fixes: List<RawFix>) {
            fixes.forEach { source.emit(it) }
        }
    }

    private class SingleThreadDispatchers(
        dispatcher: CoroutineDispatcher,
    ) : DispatcherProvider {
        override val default: CoroutineDispatcher = dispatcher
        override val io: CoroutineDispatcher = dispatcher
        override val main: CoroutineDispatcher = dispatcher
        override val mainImmediate: CoroutineDispatcher = dispatcher
    }

    private companion object {
        const val TRACK_ID = "track-1"
        const val OTHER_TRACK_ID = "track-2"

        const val TIMEOUT_MS = 30_000L
        const val POLL_MS = 10L

        /** How often a refused batch is tried again, and a window that never comes round. */
        const val RETRY_MS = 50L
        const val NEVER_MS = 3_600_000L

        /** About a metre: the line is drawn from filtered positions. */
        const val LINE_TOLERANCE_DEGREES = 1e-5

        const val BASE_LATITUDE = 9.0300
        const val BASE_LONGITUDE = 38.7400
        const val METRES_TO_DEGREES = 1.0 / 111_320.0
        const val BASE_NANOS = 3_600_000_000_000L
        const val NANOS_PER_SECOND = 1_000_000_000L
        const val BASE_MILLIS = 1_767_225_600_000L
        const val MILLIS_PER_SECOND = 1_000L
        const val A_YEAR_MS = 31_536_000_000L
    }
}
