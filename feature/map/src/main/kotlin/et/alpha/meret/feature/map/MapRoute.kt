package et.alpha.meret.feature.map

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import et.alpha.meret.core.designsystem.component.TrackingStats
import et.alpha.meret.core.designsystem.format.formatDistance
import et.alpha.meret.core.designsystem.format.formatDuration
import et.alpha.meret.core.maps.view.OfflineMap
import et.alpha.meret.core.maps.view.rememberOfflineMapController
import et.alpha.meret.core.model.geo.LatLng
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt
import et.alpha.meret.core.designsystem.R as DesignR

/**
 * Owns the map's view models (the recording, earlier tracks, waypoints and saved plots) and puts the
 * offline map under the screen's controls. The phone's position goes to the map as the
 * location puck; the recentre button turns follow mode on. The record button starts, pauses
 * and resumes a track, and a long-press stops it; the track being recorded is drawn under the
 * puck, and finished tracks around the area on screen under that. Saved waypoints are drawn
 * over the lines, clustered where they crowd. For a few seconds after a long-press stop, a
 * snackbar offers to resume the same track, in case the stop was a mistake.
 *
 * The «Add waypoint» button shows [waypointSheet] over the map until the sheet calls its
 * `onDismiss`. The sheet lives in `:feature:waypoint`, which this module may not see; the
 * app passes it in.
 *
 * [focus] is something to show, such as a waypoint picked in the Waypoints tab or a track
 * opened from its detail screen: the map centres on it or fits it, stops following the user,
 * and calls [onFocused] so the request is not replayed. It comes from the app for the same
 * reason the sheet does.
 *
 * The «Measure» button shows [measureMode] over the map, for the same reason again; it reads
 * the point under the cross, draws its ring through the two functions it is given, and leaves
 * by calling the third.
 */
@Composable
fun MapRoute(
    onOpenDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    waypointSheet: @Composable (onDismiss: () -> Unit) -> Unit = {},
    focus: MapFocus? = null,
    onFocused: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(),
    measureMode: @Composable (
        cameraCentre: () -> LatLng?,
        showRing: (List<LatLng>) -> Unit,
        onExit: () -> Unit,
    ) -> Unit = { _, _, _ -> },
    viewModel: MapViewModel = hiltViewModel(),
    earlierTracksViewModel: EarlierTracksViewModel = hiltViewModel(),
    waypointsViewModel: MapWaypointsViewModel = hiltViewModel(),
    plotsViewModel: MapPlotsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val position by viewModel.position.collectAsStateWithLifecycle()
    val recording by viewModel.recording.collectAsStateWithLifecycle()
    val liveLine by viewModel.liveLine.collectAsStateWithLifecycle()
    val earlierTracks by earlierTracksViewModel.lines.collectAsStateWithLifecycle()
    val waypoints by waypointsViewModel.markers.collectAsStateWithLifecycle()
    val plots by plotsViewModel.rings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val snackbarHost = remember { SnackbarHostState() }
    var addingWaypoint by rememberSaveable { mutableStateOf(false) }
    var measuring by rememberSaveable { mutableStateOf(false) }
    val stoppedText = stringResource(R.string.map_recording_stopped)
    val resumeText = stringResource(R.string.map_recording_resume)
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.events.collect { event ->
                when (event) {
                    MapEvent.RecordingNotStarted -> {
                        val message = R.string.map_recording_not_started
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                    }

                    MapEvent.PhoneFull -> {
                        Toast.makeText(context, R.string.map_phone_full, Toast.LENGTH_LONG).show()
                    }

                    is MapEvent.RecordingStopped -> {
                        launch {
                            // Cancelling showSnackbar takes it down when the window closes.
                            val result =
                                withTimeoutOrNull(UNDO_STOP_WINDOW_MS) {
                                    snackbarHost.showSnackbar(
                                        message = stoppedText,
                                        actionLabel = resumeText,
                                        duration = SnackbarDuration.Indefinite,
                                    )
                                }
                            if (result == SnackbarResult.ActionPerformed) {
                                viewModel.onUndoStop(event.trackId)
                            }
                        }
                    }
                }
            }
        }
    }
    val isWriteRefused = recording?.isWriteRefused == true
    val notSavingText = stringResource(R.string.map_track_not_saving)
    LaunchedEffect(isWriteRefused) {
        // Stays until the phone takes the track again: cancelling takes it down.
        if (isWriteRefused) {
            snackbarHost.showSnackbar(notSavingText, duration = SnackbarDuration.Indefinite)
        }
    }
    val mapController = rememberOfflineMapController()
    LaunchedEffect(mapController, focus) {
        when (focus) {
            null -> {
                return@LaunchedEffect
            }

            is MapFocus.Place -> {
                mapController.centreOn(focus.position)
            }

            is MapFocus.Track -> {
                earlierTracksViewModel.pin(focus.trackId)
                mapController.fitTo(focus.bounds)
            }

            is MapFocus.Area -> {
                mapController.fitTo(focus.bounds)
            }
        }
        onFocused()
    }
    LaunchedEffect(mapController, position) {
        mapController.showPosition(position)
    }
    LaunchedEffect(mapController, liveLine) {
        mapController.showTrackLine(liveLine)
    }
    LaunchedEffect(mapController, earlierTracks) {
        mapController.showEarlierTracks(earlierTracks)
    }
    LaunchedEffect(mapController, waypoints) {
        mapController.showWaypoints(waypoints)
    }
    LaunchedEffect(mapController, plots) {
        mapController.showSavedPlots(plots)
    }
    LaunchedEffect(mapController, earlierTracksViewModel) {
        snapshotFlow { mapController.visibleArea }
            .collect { area -> earlierTracksViewModel.onVisibleAreaChanged(area) }
    }

    val nowElapsed = rememberElapsedMillis(ticking = recording != null)
    val stats = recording?.let { trackingStats(it, nowElapsed) }

    MapScreen(
        state = state.copy(trackingStats = stats),
        onRecordTap = viewModel::onRecordTap,
        onRecordLongPress = viewModel::onRecordLongPress,
        onAddWaypoint = { addingWaypoint = true },
        onRecentreMap = mapController::recentre,
        onOpenSync = {},
        onOpenDiagnostics = onOpenDiagnostics,
        modifier = modifier,
        contentPadding = contentPadding,
        basemap = { packId, mapModifier ->
            OfflineMap(
                packId = packId,
                session = viewModel.mapSession,
                modifier = mapModifier,
                controller = mapController,
            )
        },
        camera = mapController.readout,
        onZoomIn = mapController::zoomIn,
        onZoomOut = mapController::zoomOut,
        onResetNorth = mapController::resetNorth,
        isFollowing = mapController.isFollowing,
        snackbar = { SnackbarHost(snackbarHost) },
        measuring = measuring,
        onMeasure = { measuring = true },
        measurePanel = {
            measureMode(mapController::cameraCentre, mapController::showMeasureRing) {
                measuring = false
            }
        },
    )
    if (addingWaypoint) {
        waypointSheet { addingWaypoint = false }
    }
}

/** Time since the phone started, once a second while [ticking]: the bar's duration. */
@Composable
private fun rememberElapsedMillis(ticking: Boolean): Long {
    val now by produceState(SystemClock.elapsedRealtime(), ticking) {
        value = SystemClock.elapsedRealtime()
        while (ticking) {
            delay(TICK_MS)
            value = SystemClock.elapsedRealtime()
        }
    }
    return now
}

@Composable
private fun trackingStats(
    readout: RecordingReadout,
    nowElapsed: Long,
): TrackingStats {
    val distance = formatDistance(readout.distanceMetres)
    return TrackingStats(
        state = readout.state,
        duration = formatDuration(readout.startedAtElapsedMillis?.let { nowElapsed - it } ?: 0L),
        distance = distance.value,
        distanceUnit =
            stringResource(
                if (distance.inKilometres) {
                    DesignR.string.unit_kilometres
                } else {
                    DesignR.string.unit_metres
                },
            ),
        pointCount = readout.pointCount.toString(),
        segmentCount = readout.segmentCount?.toString() ?: NO_VALUE,
        accuracy = readout.accuracyMetres?.roundToInt()?.toString() ?: NO_VALUE,
    )
}

private const val TICK_MS = 1_000L

/** How long a long-press stop can be undone. Long enough to read, short enough to forget. */
private const val UNDO_STOP_WINDOW_MS = 6_000L

/** A dash, not a word: the same in every language. */
private const val NO_VALUE = "–"
