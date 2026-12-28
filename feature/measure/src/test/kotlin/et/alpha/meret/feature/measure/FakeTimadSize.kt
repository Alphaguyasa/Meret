package et.alpha.meret.feature.measure

import et.alpha.meret.core.common.result.AppResult
import et.alpha.meret.core.data.measure.TimadSize
import kotlinx.coroutines.flow.MutableStateFlow

internal class FakeTimadSize : TimadSize {
    override val hectares = MutableStateFlow(TimadSize.DEFAULT_HECTARES)

    override suspend fun set(hectares: Double): AppResult<Unit> {
        this.hectares.value = hectares
        return AppResult.Success(Unit)
    }
}
