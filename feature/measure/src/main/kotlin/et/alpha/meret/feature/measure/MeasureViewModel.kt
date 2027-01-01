package et.alpha.meret.feature.measure

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import et.alpha.meret.core.common.dispatcher.DispatcherProvider
import et.alpha.meret.core.common.geo.GeoMath
import et.alpha.meret.core.common.result.AppError
import et.alpha.meret.core.common.result.AppResult
import et.alpha.meret.core.data.measure.TimadSize
import et.alpha.meret.core.data.tracking.TrackingController
import et.alpha.meret.core.data.tracking.TrackingState
import et.alpha.meret.core.model.MeasurementMethod
import et.alpha.meret.core.model.geo.LatLng
import et.alpha.meret.domain.measure.MeasureRingDraft
import et.alpha.meret.domain.measure.SaveMeasurementUseCase
import et.alpha.meret.domain.measure.WalkBoundary
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** Whether the corners come from walking the boundary. */
enum class WalkMode {
    /** Corners are tapped on the map. */
    OFF,

    /** The recording is running, and adds corners as the worker walks. */
    WALKING,

    /** A walk is on, but its recording is paused or was stopped: nothing is added. */
    INTERRUPTED,
}

/**
 * What the measuring panel shows. [areaSquareMetres] is 0 until there are three corners, and
 * [perimeterMetres] with two corners is the one side there is, not there and back.
 */
data class MeasureUiState(
    val vertices: List<LatLng> = emptyList(),
    val areaSquareMetres: Double = 0.0,
    val perimeterMetres: Double = 0.0,
    val canSave: Boolean = false,
    /** Tapped corners whose sides cross: [areaSquareMetres] is then no plot's area. */
    val sidesCross: Boolean = false,
    val walk: WalkMode = WalkMode.OFF,
    val hectaresPerTimad: Double = TimadSize.DEFAULT_HECTARES,
) {
    /** Nothing tapped and no walk on: nothing to undo or clear. */
    val isUntouched: Boolean get() = vertices.isEmpty() && walk == WalkMode.OFF
    val canUndo: Boolean get() = vertices.isNotEmpty()
}

sealed interface MeasureEvent {
    /** The plot is in Room. The ring has been forgotten; the panel closes. */
    data object Saved : MeasureEvent

    /** The ring cannot be saved as it stands: too few corners, or corners on one line. */
    data object NotAPlot : MeasureEvent

    /** The phone could not write. Nothing was lost: the ring is as it was. */
    data object StorageFailed : MeasureEvent

    /** The recording a walk needs did not start: no permission, or the system refused. */
    data object WalkNotStarted : MeasureEvent
}

/**
 * The plot being measured, by tapping its corners or by walking its boundary. The ring lives
 * in [MeasureRingDraft], not here, so killing the process mid-plot loses nothing; this class
 * only reads it back. A walk goes on with this screen closed: the recording's service feeds it.
 */
@HiltViewModel
class MeasureViewModel
    @Inject
    constructor(
        private val draft: MeasureRingDraft,
        private val saveMeasurement: SaveMeasurementUseCase,
        private val walkBoundary: WalkBoundary,
        private val tracking: TrackingController,
        timad: TimadSize,
        dispatchers: DispatcherProvider,
    ) : ViewModel() {
        private val eventChannel = Channel<MeasureEvent>(Channel.BUFFERED)
        private var saving = false

        /** From the tap that starts a walk until its recording runs: not an interruption. */
        private val isStartingWalk = MutableStateFlow(false)

        val events: Flow<MeasureEvent> = eventChannel.receiveAsFlow()

        val uiState: StateFlow<MeasureUiState> =
            combine(
                draft.vertices.map(::summarise).flowOn(dispatchers.default),
                walkBoundary.isWalking,
                tracking.state,
                isStartingWalk,
                timad.hectares,
            ) { ring, isWalking, recording, isStarting, hectaresPerTimad ->
                // Not asked of a walk: GPS wandering over its own line crosses it everywhere.
                val sidesCross = !isWalking && GeoMath.sidesCross(ring.vertices)
                ring.copy(
                    canSave = ring.canSave && !sidesCross,
                    sidesCross = sidesCross,
                    walk = walkMode(isWalking, recording, isStarting),
                    hectaresPerTimad = hectaresPerTimad,
                )
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = MeasureUiState(),
            )

        /**
         * Adds a corner at [position], the point under the crosshair; null while there is no
         * map to read it from. Tapping again without moving the map adds nothing.
         */
        fun onAddCorner(position: LatLng?) {
            if (position == null || !position.isValid) return
            change { ring -> if (ring.lastOrNull() == position) ring else ring + position }
        }

        /**
         * Starts a walk, or carries on with an interrupted one. A second tap before the
         * recording has started is ignored: it would open a second track.
         */
        fun onWalk() {
            if (isStartingWalk.value) return
            isStartingWalk.value = true
            viewModelScope.launch {
                val recording = recordingNow()
                val isPaused = recording?.isPaused == true
                val begun = walkBoundary.start(recording?.trackId, isPaused)
                val isRunning = begun is AppResult.Success && awaitRecording()
                isStartingWalk.value = false
                if (!isRunning) eventChannel.send(MeasureEvent.WalkNotStarted)
            }
        }

        fun onUndo() {
            viewModelScope.launch {
                if (walkBoundary.isWalking.first()) {
                    report(walkBoundary.undo())
                } else {
                    report(draft.update { it.dropLast(1) })
                }
            }
        }

        /** Forgets the ring. A walk ends with it. */
        fun onClear() {
            viewModelScope.launch { report(forgetRing()) }
        }

        /** Saves the ring under [name] and, once Room has it, forgets the ring. */
        fun onSave(name: String) {
            if (saving) return
            saving = true
            viewModelScope.launch {
                val result =
                    if (walkBoundary.isWalking.first()) {
                        saveMeasurement(walkBoundary.corners(), MeasurementMethod.WALKED, name)
                    } else {
                        saveMeasurement(draft.vertices.first(), MeasurementMethod.TAPPED, name)
                    }
                when (result) {
                    is AppResult.Success -> {
                        forgetRing()
                        eventChannel.send(MeasureEvent.Saved)
                    }

                    is AppResult.Failure -> {
                        eventChannel.send(eventFor(result.error))
                    }
                }
                saving = false
            }
        }

        private fun change(transform: (List<LatLng>) -> List<LatLng>) {
            viewModelScope.launch { report(draft.update(transform)) }
        }

        private suspend fun report(result: AppResult<Unit>) {
            if (result is AppResult.Failure) eventChannel.send(MeasureEvent.StorageFailed)
        }

        private suspend fun forgetRing(): AppResult<Unit> = if (walkBoundary.isWalking.first()) {
            walkBoundary.end(recordingNow()?.trackId)
        } else {
            draft.update { emptyList() }
        }

        private fun recordingNow(): TrackingState.Recording? =
            tracking.state.value as? TrackingState.Recording

        private suspend fun awaitRecording(): Boolean = withTimeoutOrNull(START_TIMEOUT_MS) {
            tracking.state.first { it is TrackingState.Recording && !it.isPaused }
        } != null

        private fun walkMode(
            isWalking: Boolean,
            recording: TrackingState,
            isStarting: Boolean,
        ): WalkMode = when {
            !isWalking -> WalkMode.OFF
            isStarting -> WalkMode.WALKING
            recording is TrackingState.Recording && !recording.isPaused -> WalkMode.WALKING
            else -> WalkMode.INTERRUPTED
        }

        private fun eventFor(error: AppError): MeasureEvent =
            if (error is AppError.Invalid) MeasureEvent.NotAPlot else MeasureEvent.StorageFailed

        private fun summarise(ring: List<LatLng>): MeasureUiState {
            val closes = ring.size >= SaveMeasurementUseCase.MIN_DISTINCT_VERTICES
            val area = if (closes) GeoMath.ellipsoidalPolygonArea(ring) else 0.0
            return MeasureUiState(
                vertices = ring,
                areaSquareMetres = area,
                perimeterMetres =
                    if (closes) GeoMath.polygonPerimeter(ring) else GeoMath.pathLength(ring),
                canSave =
                    ring.toSet().size >= SaveMeasurementUseCase.MIN_DISTINCT_VERTICES &&
                        area >= SaveMeasurementUseCase.MIN_AREA_SQUARE_METRES,
            )
        }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
            const val START_TIMEOUT_MS = 10_000L
        }
    }
