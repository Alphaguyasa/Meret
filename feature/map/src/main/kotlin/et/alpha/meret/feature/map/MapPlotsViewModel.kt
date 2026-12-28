package et.alpha.meret.feature.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import et.alpha.meret.core.data.measure.PlotRepository
import et.alpha.meret.core.model.geo.LatLng
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** The outlines of the saved plots, for the map. A plot appears as soon as Room has it. */
@HiltViewModel
class MapPlotsViewModel
    @Inject
    constructor(
        repository: PlotRepository,
    ) : ViewModel() {
        val rings: StateFlow<List<List<LatLng>>> =
            repository
                .observePlots()
                .map { plots -> plots.map { it.vertices } }
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                    initialValue = emptyList(),
                )

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }
