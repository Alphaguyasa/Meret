package et.alpha.meret.core.data.tracking

import android.Manifest
import android.database.SQLException
import et.alpha.meret.core.common.flow.throttleLatest
import et.alpha.meret.core.common.geo.TrackLines
import et.alpha.meret.core.common.result.AppError
import et.alpha.meret.core.common.result.AppResult
import et.alpha.meret.core.common.result.map
import et.alpha.meret.core.common.telemetry.Telemetry
import et.alpha.meret.core.common.time.TimeProvider
import et.alpha.meret.core.database.dao.TrackDao
import et.alpha.meret.core.database.entity.TrackEntity
import et.alpha.meret.core.database.entity.TrackGeometryPoint
import et.alpha.meret.core.database.mapper.toDomain
import et.alpha.meret.core.datastore.TrackingConfigStore
import et.alpha.meret.core.datastore.TrackingSessionStore
import et.alpha.meret.core.location.LocationEngine
import et.alpha.meret.core.model.Track
import et.alpha.meret.core.model.TrackStatus
import et.alpha.meret.core.model.TrackingConfig
import et.alpha.meret.core.model.TrackingSession
import et.alpha.meret.core.model.geo.LatLng
import et.alpha.meret.core.model.geo.TrackLine
import et.alpha.meret.domain.diagnostics.TrackingHealth
import et.alpha.meret.domain.diagnostics.TrackingHealthTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import javax.inject.Inject

/**
 * The production [TrackingController].
 *
 * ## Order of writes
 *
 * Each command is ordered so that a process killed between any two steps resumes, rather than
 * loses, the track:
 *
 * - **start** persists the session before the engine runs, so the first fix already has a
 *   session to come back to.
 * - **stop** stops the engine first (fixes after the recorder's collector is cancelled would be
 *   lost, see [TrackRecording.stop]), writes the last batch, completes the row, and clears the
 *   session last. Killed before the clear, [restore] finds a completed track and clears it.
 *
 * ## A full phone
 *
 * Every write here can be refused, and an exception would close the app and, with the sticky
 * service, close it again at each restart. A refused pause or resume still happens, and is
 * only remembered wrongly; a refused start reports it; a refused stop leaves the track paused
 * with [TrackingState.Recording.isWriteRefused]. See `attempt`.
 *
 * ## Health
 *
 * A [TrackingHealthTracker] watches the same fixes as the recorder, and a ticker polls it once
 * per sampling interval so a gap shows up while it is still open, not only when the next fix
 * ends it. Both run only between [start] (or [restore]) and [stop]; the engine's own
 * transitions mark recording time.
 *
 * ## Scope
 *
 * Recordings run in this object's own scope, not the caller's. The service's scope ends with
 * the service; the recording must end with [stop], which is a different moment when Android
 * destroys and recreates the service around a running process.
 */
public class DefaultTrackingController
    @Inject
    internal constructor(
        private val engine: LocationEngine,
        private val recorder: TrackRecorder,
        private val sessionStore: TrackingSessionStore,
        private val configStore: TrackingConfigStore,
        private val trackDao: TrackDao,
        telemetry: Telemetry,
    ) : TrackingController {
        private val timeProvider = recorder.timeProvider
        private val scope = CoroutineScope(SupervisorJob() + recorder.dispatchers.default)
        private val mutex = Mutex()
        private val mutableState = MutableStateFlow<TrackingState>(TrackingState.Idle)

        private val healthTracker = TrackingHealthTracker(telemetry)
        private val mutableHealth = MutableStateFlow(healthTracker.current)
        private var healthJob: Job? = null
        private var refusalJob: Job? = null

        private var recording: TrackRecording? = null

        /** The track [stop] completed last, the only one [reopen] accepts. Memory only. */
        private var lastStoppedTrackId: String? = null
        private var config: TrackingConfig = TrackingConfig()

        private val mutableStartedAt = MutableStateFlow<Long?>(null)

        /** What [startedAtElapsedMillis] was for [lastStoppedTrackId]. */
        private var lastStartedAt: Long? = null

        override val state: StateFlow<TrackingState> = mutableState.asStateFlow()

        override val activeTrack: Flow<Track?> =
            trackDao.observeActiveTrack().map { it?.toDomain() }

        override val startedAtElapsedMillis: StateFlow<Long?> = mutableStartedAt.asStateFlow()

        @OptIn(ExperimentalCoroutinesApi::class)
        override val activeLine: Flow<TrackLine?> =
            mutableState
                .map { (it as? TrackingState.Recording)?.trackId }
                .distinctUntilChanged()
                .flatMapLatest { trackId ->
                    if (trackId == null) flowOf(null) else lineOf(trackId)
                }

        @OptIn(ExperimentalCoroutinesApi::class)
        override val activeSegmentCount: Flow<Int?> =
            mutableState
                .map { (it as? TrackingState.Recording)?.trackId }
                .distinctUntilChanged()
                .flatMapLatest { trackId ->
                    if (trackId == null) {
                        flowOf(null)
                    } else {
                        recorder.trackPointDao.observeSegmentCount(trackId)
                    }
                }

        override val health: StateFlow<TrackingHealth> = mutableHealth.asStateFlow()

        override suspend fun start(trackId: String): AppResult<Unit> =
            mutex.withLock { startLocked(trackId) }

        override suspend fun restore(): AppResult<TrackingState> =
            mutex.withLock { restoreLocked() }

        override suspend fun interruptedTrackId(): String? = mutex.withLock {
            if (mutableState.value != TrackingState.Idle) return@withLock null
            val trackId = sessionStore.session.first()?.trackId ?: return@withLock null
            trackId.takeIf { trackDao.getTrack(it)?.status?.isOpen() == true }
        }

        override suspend fun pause() {
            mutex.withLock {
                val current = mutableState.value
                if (current is TrackingState.Recording && !current.isPaused) {
                    pauseLocked(current.trackId)
                }
            }
        }

        override suspend fun resume(): AppResult<Unit> = mutex.withLock {
            val current = mutableState.value
            if (current is TrackingState.Recording && current.isPaused) {
                checkNotNull(recording).resume()
                attempt { sessionStore.setPaused(false) }
                val now = timeProvider.nowMillis()
                attempt { trackDao.updateStatus(current.trackId, TrackStatus.ACTIVE, now) }
                startEngine(current.trackId)
            } else {
                AppResult.Success(Unit)
            }
        }

        override suspend fun stop() {
            mutex.withLock {
                val current = mutableState.value
                if (current is TrackingState.Recording) stopLocked(current.trackId)
            }
        }

        override suspend fun reopen(trackId: String): AppResult<Unit> = mutex.withLock {
            val current = mutableState.value
            var reopened = 0
            when {
                current is TrackingState.Recording && current.trackId == trackId -> {
                    AppResult.Success(Unit)
                }

                current is TrackingState.Recording || trackId != lastStoppedTrackId -> {
                    AppResult.Failure(AppError.Conflict(TRACK_ENTITY, trackId))
                }

                !attempt { reopened = trackDao.reopenTrack(trackId, timeProvider.nowMillis()) } -> {
                    AppResult.Failure(AppError.Storage(AppError.Storage.Kind.WriteFailed))
                }

                reopened == 0 -> {
                    lastStoppedTrackId = null
                    AppResult.Failure(AppError.Storage(AppError.Storage.Kind.NotFound))
                }

                else -> {
                    // The recorder picks up the stored seq and segment; the first fix after
                    // this opens a new segment, as after any restart.
                    startLocked(trackId)
                }
            }
        }

        private suspend fun startLocked(trackId: String): AppResult<Unit> {
            val current = mutableState.value
            val track = if (current is TrackingState.Idle) trackDao.getTrack(trackId) else null
            return when {
                current is TrackingState.Recording && current.trackId == trackId -> {
                    AppResult.Success(Unit)
                }

                current is TrackingState.Recording -> {
                    AppResult.Failure(AppError.Conflict(TRACK_ENTITY, current.trackId))
                }

                track == null -> {
                    AppResult.Failure(AppError.Storage(AppError.Storage.Kind.NotFound))
                }

                !attempt { openSession(track) } -> {
                    AppResult.Failure(AppError.Storage(AppError.Storage.Kind.WriteFailed))
                }

                else -> {
                    val isReopened = trackId == lastStoppedTrackId
                    lastStoppedTrackId = null
                    mutableStartedAt.value =
                        lastStartedAt.takeIf { isReopened } ?: timeProvider.elapsedMillis()
                    beginRecording(trackId)
                    startEngine(trackId)
                }
            }
        }

        private suspend fun openSession(track: TrackEntity) {
            finishInterrupted(exceptTrackId = track.id)
            trackDao.updateStatus(track.id, TrackStatus.ACTIVE, timeProvider.nowMillis())
            sessionStore.start(
                TrackingSession(
                    trackId = track.id,
                    startedAtMillis = track.startedAt,
                    startedAtElapsedRealtimeNanos = timeProvider.elapsedRealtimeNanos(),
                ),
            )
        }

        /**
         * Completes the track an earlier process left open, as of its last write. The session
         * is about to become another track's, so nothing could ever resume or end it, and an
         * open track is never drawn on the map.
         */
        private suspend fun finishInterrupted(exceptTrackId: String) {
            val leftId = sessionStore.session.first()?.trackId
            val left = if (leftId == exceptTrackId) null else leftId?.let { trackDao.getTrack(it) }
            if (left == null || !left.status.isOpen()) return
            trackDao.endTrack(
                trackId = left.id,
                status = TrackStatus.COMPLETED,
                endedAt = left.updatedAt,
                updatedAt = timeProvider.nowMillis(),
            )
        }

        private suspend fun restoreLocked(): AppResult<TrackingState> {
            val current = mutableState.value
            val session = if (current is TrackingState.Idle) sessionStore.session.first() else null
            val track = session?.let { trackDao.getTrack(it.trackId) }
            return when {
                current is TrackingState.Recording -> {
                    AppResult.Success(current)
                }

                session == null -> {
                    AppResult.Success(TrackingState.Idle)
                }

                track == null || !track.status.isOpen() -> {
                    // A session with nothing to resume: a finished track, or a row lost with
                    // the database. Keeping it would turn every later start into a resume.
                    attempt { sessionStore.clear() }
                    AppResult.Success(TrackingState.Idle)
                }

                else -> {
                    resumeSession(session).map { mutableState.value }
                }
            }
        }

        private suspend fun resumeSession(session: TrackingSession): AppResult<Unit> {
            // By the date and time, once: the phone may have restarted in between, and the clock
            // that only counts up with it. What the two say from here on no longer matters.
            val soFar = (timeProvider.nowMillis() - session.startedAtMillis).coerceAtLeast(0L)
            mutableStartedAt.value = timeProvider.elapsedMillis() - soFar
            beginRecording(session.trackId)
            return if (session.isPaused) {
                checkNotNull(recording).pause()
                mutableState.value = TrackingState.Recording(session.trackId, isPaused = true)
                AppResult.Success(Unit)
            } else {
                startEngine(session.trackId)
            }
        }

        private suspend fun pauseLocked(trackId: String) {
            engine.stop()
            checkNotNull(recording).pause()
            mutableHealth.value = healthTracker.pause(timeProvider.elapsedRealtimeNanos())
            rememberPaused(trackId)
            mutableState.value =
                TrackingState.Recording(
                    trackId = trackId,
                    isPaused = true,
                    isWriteRefused = checkNotNull(recording).isWriteRefused.value,
                )
        }

        private suspend fun rememberPaused(trackId: String) {
            attempt { sessionStore.setPaused(true) }
            attempt {
                trackDao.updateStatus(trackId, TrackStatus.PAUSED, timeProvider.nowMillis())
            }
        }

        private suspend fun stopLocked(trackId: String) {
            engine.stop()
            val now = timeProvider.nowMillis()
            val isWritten = checkNotNull(recording).stop()
            val isEnded =
                isWritten &&
                    attempt {
                        trackDao.endTrack(
                            trackId = trackId,
                            status = TrackStatus.COMPLETED,
                            endedAt = now,
                            updatedAt = now,
                        )
                    }
            if (!isEnded) {
                // Every point is written but the track is still open: it needs a recording
                // that can be resumed, or stopped again.
                if (isWritten) {
                    beginRecording(trackId)
                    checkNotNull(recording).pause()
                }
                mutableHealth.value = healthTracker.pause(timeProvider.elapsedRealtimeNanos())
                rememberPaused(trackId)
                mutableState.value =
                    TrackingState.Recording(trackId, isPaused = true, isWriteRefused = true)
                return
            }
            recording = null
            refusalJob?.cancel()
            refusalJob = null
            healthJob?.cancel()
            healthJob = null
            mutableHealth.value = healthTracker.end(timeProvider.elapsedRealtimeNanos())
            // Refused, the session points at a finished track, which [restoreLocked] clears.
            attempt { sessionStore.clear() }
            lastStoppedTrackId = trackId
            lastStartedAt = mutableStartedAt.value
            mutableState.value = TrackingState.Idle
            mutableStartedAt.value = null
        }

        /** Subscribes the recorder to the engine's flow. The engine is started separately. */
        private suspend fun beginRecording(trackId: String) {
            config = configStore.config.first()
            val started = recorder.start(scope, trackId, config, engine.fixes)
            recording = started
            refusalJob?.cancel()
            refusalJob =
                // UNDISPATCHED: the value at the start is seen before the command sets its state.
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    started.isWriteRefused.collect { isRefused ->
                        mutableState.update { state ->
                            if (state is TrackingState.Recording) {
                                state.copy(isWriteRefused = isRefused)
                            } else {
                                state
                            }
                        }
                    }
                }
            watchHealth(config.profile.intervalMillis)
        }

        /** Feeds the health tracker every fix, and polls it for a gap still open. */
        private fun watchHealth(samplingIntervalMillis: Long) {
            healthJob?.cancel()
            mutableHealth.value = healthTracker.begin(samplingIntervalMillis)
            // UNDISPATCHED, like the recorder: subscribed to the hot flow before this returns.
            healthJob =
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        engine.fixes.collect { fix ->
                            mutableHealth.value =
                                healthTracker.onFix(
                                    atElapsedNanos = fix.elapsedRealtimeNanos,
                                    accuracyMetres = fix.accuracyMetres,
                                    satellitesUsed = fix.satellitesUsed,
                                )
                        }
                    }
                    while (isActive) {
                        delay(samplingIntervalMillis)
                        mutableHealth.value =
                            healthTracker.tick(timeProvider.elapsedRealtimeNanos())
                    }
                }
        }

        /**
         * Starts the engine, or, if location permission has been revoked, leaves the track
         * paused. Paused rather than stopped: the user can grant the permission and resume
         * into the same track, and nothing already recorded is touched.
         */
        private suspend fun startEngine(trackId: String): AppResult<Unit> = try {
            engine.start(config)
            mutableHealth.value = healthTracker.resume(timeProvider.elapsedRealtimeNanos())
            mutableState.value =
                TrackingState.Recording(
                    trackId = trackId,
                    isPaused = false,
                    isWriteRefused = checkNotNull(recording).isWriteRefused.value,
                )
            AppResult.Success(Unit)
        } catch (denied: SecurityException) {
            pauseLocked(trackId)
            AppResult.Failure(
                AppError.Permission(Manifest.permission.ACCESS_FINE_LOCATION, cause = denied),
            )
        }

        /**
         * Re-read on every batch Room writes, at most every [LINE_REFRESH_MS], and simplified
         * off the main thread. Each read is the whole track, four columns a row: a few
         * thousand rows for a long walk, found through the `(track_id, seq)` index.
         */
        private fun lineOf(trackId: String): Flow<TrackLine> {
            val geometry = recorder.trackPointDao.observeTrackGeometry(trackId)
            return geometry
                .throttleLatest(LINE_REFRESH_MS)
                .map { points -> TrackLines.build(points.map { it.toSegmentPoint() }) }
                .flowOn(recorder.dispatchers.default)
        }

        private companion object {
            const val TRACK_ENTITY = "track"

            /** BUILD_PLAN phase 7: the live line is refreshed every 2 s. */
            const val LINE_REFRESH_MS = 2_000L
        }
    }

/** Runs one write. False when the phone refused it: no space left. */
private suspend fun attempt(write: suspend () -> Unit): Boolean = try {
    write()
    true
} catch (_: SQLException) {
    false
} catch (_: IOException) {
    false
}

private fun TimeProvider.elapsedMillis(): Long = elapsedRealtimeNanos() / NANOS_PER_MILLI

private const val NANOS_PER_MILLI = 1_000_000L

private fun TrackGeometryPoint.toSegmentPoint() =
    TrackLines.SegmentPoint(segmentIndex, LatLng(latitude, longitude))

private fun TrackStatus.isOpen(): Boolean = this == TrackStatus.ACTIVE || this == TrackStatus.PAUSED
