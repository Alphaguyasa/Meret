package et.alpha.meret.feature.measure

import com.google.common.truth.Truth.assertThat
import et.alpha.meret.core.common.dispatcher.DispatcherProvider
import et.alpha.meret.core.common.result.AppError
import et.alpha.meret.core.common.result.AppResult
import et.alpha.meret.core.data.measure.PlotRepository
import et.alpha.meret.core.model.MeasurementMethod
import et.alpha.meret.core.model.SavedPlot
import et.alpha.meret.core.model.geo.LatLng
import et.alpha.meret.core.model.geo.PlotsGeoJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlotListViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val plots = FakePlots()
    private val timad = FakeTimadSize()
    private val export = FakeExport()
    private val viewModel by lazy {
        PlotListViewModel(plots, timad, export, TestDispatchers(dispatcher))
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `the list follows Room, and the timad size its setting`() = runTest(dispatcher) {
        backgroundScope.launch { viewModel.uiState.collect {} }
        assertThat(viewModel.uiState.value.plots).isEmpty()

        plots.saved.value = listOf(PLOT)
        viewModel.onTimadSize(0.5)

        assertThat(viewModel.uiState.value).isEqualTo(PlotListUiState(listOf(PLOT), 0.5))
    }

    @Test
    fun `rename and delete reach the repository`() = runTest(dispatcher) {
        viewModel.onRename("m-1", "Lower field")
        viewModel.onDelete("m-1")

        assertThat(plots.calls).containsExactly("rename m-1 Lower field", "discard m-1").inOrder()
    }

    @Test
    fun `sharing writes every plot to one file and offers it`() = runTest(dispatcher) {
        plots.saved.value = listOf(PLOT, PLOT.copy(id = "m-2"))
        val events = mutableListOf<PlotListEvent>()
        backgroundScope.launch { viewModel.events.collect { events += it } }

        viewModel.onShareAll()

        assertThat(export.written).containsExactly(PlotsGeoJson.encode(plots.saved.value))
        assertThat(events).containsExactly(PlotListEvent.Share("content://meret-plots.geojson"))
    }

    @Test
    fun `with nothing saved there is nothing to share`() = runTest(dispatcher) {
        viewModel.onShareAll()

        assertThat(export.written).isEmpty()
    }

    @Test
    fun `a file that cannot be written is reported`() = runTest(dispatcher) {
        plots.saved.value = listOf(PLOT)
        export.failing = true
        val events = mutableListOf<PlotListEvent>()
        backgroundScope.launch { viewModel.events.collect { events += it } }

        viewModel.onShareAll()

        assertThat(events).containsExactly(PlotListEvent.StorageFailed)
    }

    @Test
    fun `a timad size is read with a point or a comma, within what a timad can be`() {
        assertThat(parseTimadSize(" 0.25 ")).isEqualTo(0.25)
        assertThat(parseTimadSize("0,5")).isEqualTo(0.5)
        listOf("", "abc", "0", "-1", "25", "NaN").forEach {
            assertThat(parseTimadSize(it)).isNull()
        }
    }

    @Test
    fun `a timad size reads back as it is shown`() {
        listOf(0.05, 0.25, 1.0, 2.0).forEach {
            assertThat(parseTimadSize(formatTimadSize(it))).isEqualTo(it)
        }
        assertThat(formatTimadSize(1.0)).isEqualTo("1")
    }

    private class FakePlots : PlotRepository {
        val saved = MutableStateFlow<List<SavedPlot>>(emptyList())
        val calls = mutableListOf<String>()

        override fun observePlots() = saved

        override suspend fun rename(
            plotId: String,
            name: String,
        ): AppResult<Unit> {
            calls += "rename $plotId $name"
            return AppResult.Success(Unit)
        }

        override suspend fun discard(plotId: String): AppResult<Unit> {
            calls += "discard $plotId"
            return AppResult.Success(Unit)
        }
    }

    private class FakeExport : PlotExport {
        val written = mutableListOf<String>()
        var failing = false

        override suspend fun write(
            fileName: String,
            text: String,
        ): AppResult<String> {
            if (failing) {
                return AppResult.Failure(AppError.Storage(AppError.Storage.Kind.WriteFailed, null))
            }
            written += text
            return AppResult.Success("content://$fileName")
        }
    }

    private class TestDispatchers(
        dispatcher: CoroutineDispatcher,
    ) : DispatcherProvider {
        override val default = dispatcher
        override val io = dispatcher
        override val main = dispatcher
        override val mainImmediate = dispatcher
    }

    private companion object {
        val PLOT =
            SavedPlot(
                id = "m-1",
                name = "North field",
                vertices = listOf(LatLng(9.03, 38.74), LatLng(9.03, 38.75), LatLng(9.04, 38.75)),
                areaSquareMetres = 12_400.0,
                perimeterMetres = 470.0,
                method = MeasurementMethod.TAPPED,
                recordedAtMillis = 1_761_800_000_000L,
            )
    }
}
