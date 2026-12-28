package et.alpha.meret.feature.measure

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import et.alpha.meret.core.common.dispatcher.DispatcherProvider
import et.alpha.meret.core.common.result.AppResult
import et.alpha.meret.core.data.measure.PlotRepository
import et.alpha.meret.core.data.measure.TimadSize
import et.alpha.meret.core.model.SavedPlot
import et.alpha.meret.core.model.geo.PlotsGeoJson
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** The saved plots, newest first; null [plots] until Room has been read. */
data class PlotListUiState(
    val plots: List<SavedPlot>? = null,
    val hectaresPerTimad: Double = TimadSize.DEFAULT_HECTARES,
)

sealed interface PlotListEvent {
    /** The export is written: offer [uri] to other apps. */
    data class Share(
        val uri: String,
    ) : PlotListEvent

    /** The phone could not write; nothing was changed. */
    data object StorageFailed : PlotListEvent
}

/** The saved plots: naming, deleting and sharing them, and the size of a timad. */
@HiltViewModel
class PlotListViewModel
    @Inject
    constructor(
        private val plots: PlotRepository,
        private val timad: TimadSize,
        private val export: PlotExport,
        private val dispatchers: DispatcherProvider,
    ) : ViewModel() {
        private val eventChannel = Channel<PlotListEvent>(Channel.BUFFERED)
        private var exporting = false

        val events: Flow<PlotListEvent> = eventChannel.receiveAsFlow()

        val uiState: StateFlow<PlotListUiState> =
            combine(plots.observePlots(), timad.hectares) { saved, hectaresPerTimad ->
                PlotListUiState(saved, hectaresPerTimad)
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = PlotListUiState(),
            )

        fun onRename(
            plotId: String,
            name: String,
        ) {
            viewModelScope.launch { report(plots.rename(plotId, name)) }
        }

        fun onDelete(plotId: String) {
            viewModelScope.launch { report(plots.discard(plotId)) }
        }

        fun onTimadSize(hectares: Double) {
            viewModelScope.launch { report(timad.set(hectares)) }
        }

        /** Writes every plot to one GeoJSON file and offers it to other apps. */
        fun onShareAll() {
            if (exporting) return
            exporting = true
            viewModelScope.launch {
                val all = plots.observePlots().first()
                if (all.isNotEmpty()) {
                    val text = withContext(dispatchers.default) { PlotsGeoJson.encode(all) }
                    when (val written = export.write(FILE_NAME, text)) {
                        is AppResult.Success -> {
                            eventChannel.send(PlotListEvent.Share(written.value))
                        }

                        is AppResult.Failure -> {
                            eventChannel.send(PlotListEvent.StorageFailed)
                        }
                    }
                }
                exporting = false
            }
        }

        private suspend fun report(result: AppResult<Unit>) {
            if (result is AppResult.Failure) eventChannel.send(PlotListEvent.StorageFailed)
        }

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
            const val FILE_NAME = "meret-plots.geojson"
        }
    }

/** [text] as hectares, with a point or a comma; null when no timad is that size. */
internal fun parseTimadSize(text: String): Double? = text
    .trim()
    .replace(',', '.')
    .toDoubleOrNull()
    ?.takeIf { it in TimadSize.ALLOWED }

/** `0.25`, `0.5`, `1`: as short as the number allows, which [parseTimadSize] reads back. */
internal fun formatTimadSize(hectares: Double): String = hectares.toString().removeSuffix(".0")
