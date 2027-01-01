package et.alpha.meret.feature.measure

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import et.alpha.meret.core.designsystem.theme.Elevations
import et.alpha.meret.core.designsystem.theme.Sizes
import et.alpha.meret.core.designsystem.theme.Spacing
import et.alpha.meret.core.model.geo.LatLng

/**
 * Measuring a plot by tapping its corners or walking its boundary, as a panel over the map. The map itself stays with its
 * owner: [cameraCentre] reads the point under the cross, and [showRing] draws the ring, which
 * this route removes from the map when it leaves. [onExit] closes the panel; a ring still in
 * progress stays in its draft, and is back the next time the panel opens. A walk goes on.
 * [onOpenPlots] opens the list of saved plots, offered while nothing is being measured.
 */
@Composable
fun MeasureRoute(
    cameraCentre: () -> LatLng?,
    showRing: (List<LatLng>) -> Unit,
    onExit: () -> Unit,
    onOpenPlots: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: MeasureViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val exit by rememberUpdatedState(onExit)
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.events.collect { event ->
                val message =
                    when (event) {
                        MeasureEvent.Saved -> R.string.measure_saved
                        MeasureEvent.NotAPlot -> R.string.measure_not_a_plot
                        MeasureEvent.StorageFailed -> R.string.measure_storage_failed
                        MeasureEvent.WalkNotStarted -> R.string.measure_walk_not_started
                    }
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                if (event == MeasureEvent.Saved) exit()
            }
        }
    }
    LaunchedEffect(state.vertices) {
        showRing(state.vertices)
    }
    val clearRing by rememberUpdatedState(showRing)
    DisposableEffect(Unit) {
        onDispose { clearRing(emptyList()) }
    }
    MeasurePanel(
        state = state,
        onAddCorner = { viewModel.onAddCorner(cameraCentre()) },
        onWalk = viewModel::onWalk,
        onUndo = viewModel::onUndo,
        onClear = viewModel::onClear,
        onSave = viewModel::onSave,
        onClose = onExit,
        onOpenPlots = onOpenPlots,
        modifier = modifier,
    )
}

/** Scrolls when its owner gives it less height than its words need at a large font. */
@Composable
internal fun MeasurePanel(
    state: MeasureUiState,
    onAddCorner: () -> Unit,
    onWalk: () -> Unit,
    onUndo: () -> Unit,
    onClear: () -> Unit,
    onSave: (String) -> Unit,
    onClose: () -> Unit,
    onOpenPlots: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmingClear by rememberSaveable { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = Spacing.xs),
        shape = MaterialTheme.shapes.medium,
        tonalElevation = Elevations.card,
        shadowElevation = Elevations.card,
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            Readout(state)
            MainActions(
                state = state,
                onAddCorner = onAddCorner,
                onWalk = onWalk,
                onSave = { naming = true },
            )
            // Each as wide as its words: in equal thirds the undo broke inside a word.
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val minor = Modifier.heightIn(min = Sizes.touchTargetMin)
                if (state.isUntouched) {
                    TextButton(onClick = onOpenPlots, modifier = minor) {
                        Text(stringResource(R.string.plots_title))
                    }
                } else {
                    TextButton(onClick = onUndo, enabled = state.canUndo, modifier = minor) {
                        Text(stringResource(R.string.measure_undo))
                    }
                    TextButton(onClick = { confirmingClear = true }, modifier = minor) {
                        Text(stringResource(R.string.measure_clear))
                    }
                }
                TextButton(
                    onClick = onClose,
                    modifier = minor,
                ) { Text(stringResource(R.string.measure_close)) }
            }
        }
    }
    if (confirmingClear) {
        ClearDialog(
            isWalking = state.walk != WalkMode.OFF,
            onConfirm = {
                confirmingClear = false
                onClear()
            },
            onDismiss = { confirmingClear = false },
        )
    }
    if (naming) {
        SaveDialog(
            onConfirm = { name ->
                naming = false
                onSave(name)
            },
            onDismiss = { naming = false },
        )
    }
}

/**
 * What comes next: a corner or a walk while the ring is empty, a corner or a save once it is
 * not, and while walking a save, or a way to carry on when the recording has stopped.
 */
@Composable
private fun MainActions(
    state: MeasureUiState,
    onAddCorner: () -> Unit,
    onWalk: () -> Unit,
    onSave: () -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        val main = Modifier.weight(1f).heightIn(min = Sizes.touchTargetField)
        when {
            state.walk == WalkMode.WALKING -> {
                Button(onClick = onSave, enabled = state.canSave, modifier = main) {
                    Text(stringResource(R.string.measure_finish))
                }
            }

            state.walk == WalkMode.INTERRUPTED -> {
                Button(onClick = onWalk, modifier = main) {
                    Text(stringResource(R.string.measure_walk_continue))
                }
                OutlinedButton(onClick = onSave, enabled = state.canSave, modifier = main) {
                    Text(stringResource(R.string.measure_finish))
                }
            }

            state.vertices.isEmpty() -> {
                Button(onClick = onAddCorner, modifier = main) {
                    Text(stringResource(R.string.measure_add_corner))
                }
                OutlinedButton(onClick = onWalk, modifier = main) {
                    Text(stringResource(R.string.measure_walk))
                }
            }

            else -> {
                Button(onClick = onAddCorner, modifier = main) {
                    Text(stringResource(R.string.measure_add_corner))
                }
                OutlinedButton(onClick = onSave, enabled = state.canSave, modifier = main) {
                    Text(stringResource(R.string.measure_save))
                }
            }
        }
    }
}

/** The live figures. TalkBack reads them out as they change, a corner at a time. */
@Composable
private fun Readout(state: MeasureUiState) {
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        val hint =
            when {
                state.walk == WalkMode.INTERRUPTED -> R.string.measure_walk_interrupted
                state.walk == WalkMode.WALKING -> R.string.measure_walk_hint
                state.vertices.isEmpty() -> R.string.measure_hint
                state.sidesCross -> R.string.measure_sides_cross
                else -> null
            }
        if (hint != null) {
            Text(text = stringResource(hint), style = MaterialTheme.typography.bodyMedium)
        }
        if (state.vertices.isNotEmpty()) {
            if (!state.sidesCross) {
                Text(
                    text = areaText(state.areaSquareMetres, state.hectaresPerTimad),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            Text(
                text = perimeterText(state.perimeterMetres, state.vertices.size),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun ClearDialog(
    isWalking: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.measure_clear_title)) },
        text = {
            Text(
                stringResource(
                    if (isWalking) {
                        R.string.measure_clear_walk_body
                    } else {
                        R.string.measure_clear_body
                    },
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.measure_clear)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.measure_cancel)) }
        },
    )
}

@Composable
private fun SaveDialog(
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.measure_save_title)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.measure_name_label)) },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name) }) {
                Text(stringResource(R.string.measure_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.measure_cancel)) }
        },
    )
}
