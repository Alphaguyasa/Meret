package et.alpha.meret.feature.measure

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import et.alpha.meret.core.data.measure.TimadSize
import et.alpha.meret.core.designsystem.component.EmptyState
import et.alpha.meret.core.designsystem.component.PinGlyph
import et.alpha.meret.core.designsystem.theme.MeretTheme
import et.alpha.meret.core.designsystem.theme.Sizes
import et.alpha.meret.core.designsystem.theme.Spacing
import et.alpha.meret.core.model.MeasurementMethod
import et.alpha.meret.core.model.SavedPlot
import et.alpha.meret.core.model.TrackNames
import et.alpha.meret.core.model.geo.LatLng

/** What the list of plots can ask for. */
data class PlotListActions(
    val onBack: () -> Unit,
    val onShowOnMap: (SavedPlot) -> Unit,
    val onRename: (plotId: String, name: String) -> Unit,
    val onDelete: (plotId: String) -> Unit,
    val onShareAll: () -> Unit,
    val onTimadSize: (hectares: Double) -> Unit,
)

/**
 * The saved plots, newest first: name or date, area, perimeter. A tap shows the plot on the
 * map. The size of a timad is set here, next to the figures it changes.
 */
@Composable
fun PlotListScreen(
    state: PlotListUiState,
    actions: PlotListActions,
    modifier: Modifier = Modifier,
) {
    var renamingId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    var sizingTimad by rememberSaveable { mutableStateOf(false) }
    val plots = state.plots

    Column(modifier.fillMaxSize()) {
        TextButton(onClick = actions.onBack, modifier = Modifier.padding(start = Spacing.xs)) {
            Text(stringResource(R.string.plots_back))
        }
        Text(
            text = stringResource(R.string.plots_title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(horizontal = Spacing.md),
        )
        TimadRow(state.hectaresPerTimad, onChange = { sizingTimad = true })
        when {
            plots == null -> {
                Unit
            }

            plots.isEmpty() -> {
                EmptyState(
                    title = stringResource(R.string.plots_empty_title),
                    body = stringResource(R.string.plots_empty_body),
                    icon = { PinGlyph(it, tint = MaterialTheme.colorScheme.outline) },
                )
            }

            else -> {
                OutlinedButton(
                    onClick = actions.onShareAll,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.md, vertical = Spacing.xs)
                            .heightIn(min = Sizes.touchTargetMin),
                ) { Text(stringResource(R.string.plots_share)) }
                LazyColumn(Modifier.weight(1f)) {
                    items(plots, key = { it.id }) { plot ->
                        PlotRow(
                            plot = plot,
                            hectaresPerTimad = state.hectaresPerTimad,
                            onOpen = { actions.onShowOnMap(plot) },
                            onRename = { renamingId = plot.id },
                            onDelete = { deletingId = plot.id },
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    plots?.firstOrNull { it.id == renamingId }?.let { plot ->
        RenameDialog(
            name = plot.name,
            onSave = {
                renamingId = null
                actions.onRename(plot.id, it)
            },
            onDismiss = { renamingId = null },
        )
    }
    deletingId?.let { plotId ->
        DeleteDialog(
            onConfirm = {
                deletingId = null
                actions.onDelete(plotId)
            },
            onDismiss = { deletingId = null },
        )
    }
    if (sizingTimad) {
        TimadDialog(
            hectares = state.hectaresPerTimad,
            onSave = {
                sizingTimad = false
                actions.onTimadSize(it)
            },
            onDismiss = { sizingTimad = false },
        )
    }
}

@Composable
private fun TimadRow(
    hectares: Double,
    onChange: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = Spacing.md, end = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.plots_timad_size, formatTimadSize(hectares)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onChange) { Text(stringResource(R.string.plots_timad_change)) }
    }
}

@Composable
private fun PlotRow(
    plot: SavedPlot,
    hectaresPerTimad: Double,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val recorded = recordedText(plot.recordedAtMillis)
    Column(Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(
                    onClickLabel = stringResource(R.string.plots_show_on_map),
                    onClick = onOpen,
                ).padding(horizontal = Spacing.md)
                .padding(top = Spacing.sm),
        ) {
            Text(
                text = plot.name.ifEmpty { recorded },
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = areaText(plot.areaSquareMetres, hectaresPerTimad),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = perimeterText(plot.perimeterMetres, plot.vertices.size),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (plot.name.isNotEmpty()) {
                Text(
                    text = recorded,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(Modifier.padding(horizontal = Spacing.xs)) {
            TextButton(onClick = onRename) { Text(stringResource(R.string.plots_rename)) }
            TextButton(onClick = onDelete) { Text(stringResource(R.string.plots_delete)) }
        }
    }
}

@Composable
private fun RenameDialog(
    name: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var typed by rememberSaveable { mutableStateOf(name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.plots_rename)) },
        text = {
            OutlinedTextField(
                value = typed,
                onValueChange = {
                    // A paste longer than the limit is refused whole rather than cut.
                    if (it.codePointCount(0, it.length) <= TrackNames.MAX_LENGTH) typed = it
                },
                label = { Text(stringResource(R.string.measure_name_label)) },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(typed) }) { Text(stringResource(R.string.measure_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.measure_cancel)) }
        },
    )
}

@Composable
private fun DeleteDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.plots_delete_title)) },
        text = { Text(stringResource(R.string.plots_delete_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.plots_delete)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.measure_cancel)) }
        },
    )
}

@Composable
private fun TimadDialog(
    hectares: Double,
    onSave: (Double) -> Unit,
    onDismiss: () -> Unit,
) {
    var typed by rememberSaveable { mutableStateOf(formatTimadSize(hectares)) }
    val size = parseTimadSize(typed)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.plots_timad_title)) },
        text = {
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = it },
                label = { Text(stringResource(R.string.plots_timad_label)) },
                supportingText = {
                    Text(
                        stringResource(
                            R.string.plots_timad_hint,
                            formatTimadSize(TimadSize.ALLOWED.start),
                            formatTimadSize(TimadSize.ALLOWED.endInclusive),
                        ),
                    )
                },
                isError = size == null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
        },
        confirmButton = {
            TextButton(onClick = { size?.let(onSave) }, enabled = size != null) {
                Text(stringResource(R.string.measure_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.measure_cancel)) }
        },
    )
}

@Preview(showBackground = true, widthDp = 390, heightDp = 700)
@Composable
private fun ListPreview() {
    val plot =
        SavedPlot(
            id = "a",
            name = "Abebe, lower field",
            vertices = listOf(LatLng(9.03, 38.74), LatLng(9.03, 38.75), LatLng(9.04, 38.75)),
            areaSquareMetres = 12_400.0,
            perimeterMetres = 470.0,
            method = MeasurementMethod.WALKED,
            recordedAtMillis = 1_761_800_000_000L,
        )
    MeretTheme {
        PlotListScreen(
            state = PlotListUiState(plots = listOf(plot, plot.copy(id = "b", name = ""))),
            actions = PlotListActions({}, {}, { _, _ -> }, {}, {}, {}),
        )
    }
}
