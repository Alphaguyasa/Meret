package et.alpha.meret.core.data.location

import et.alpha.meret.core.data.tracking.TrackingController
import et.alpha.meret.core.data.tracking.TrackingState
import et.alpha.meret.core.location.LocationEngine
import et.alpha.meret.core.location.LocationSwitch
import et.alpha.meret.core.location.PreviewLocationSource
import et.alpha.meret.core.location.RawFix
import et.alpha.meret.core.model.geo.DevicePosition
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.transformLatest
import javax.inject.Inject

/** Where the phone is, for the map's location puck. */
public interface DevicePositionRepository {
    /**
     * The platform's cached fix first (stale, or null when there is none or no permission),
     * then every live fix the engine delivers. Fixes with an unusable position or accuracy
     * are skipped; they still reach the track as recorded, this only decides what is drawn.
     *
     * Live fixes come from the recording's engine while a track records unpaused, and from
     * the map-only [PreviewLocationSource] otherwise (idle, or paused). The preview request
     * is registered only while this flow is collected and removed the moment a recording
     * starts, so the two never run at once. This never starts or stops the engine: the
     * recording owns it.
     *
     * When the preview falls silent for [SIGNAL_LOST_MS], its last fix comes once more as not
     * live: it asks for a fix every second, also from a phone that lies still, so the signal
     * is gone (location switched off, a building, a gorge). Without this the map went on
     * showing "±4 m", and a waypoint was saved where the worker had been minutes before. The
     * recording's engine has a minimum distance instead and is silent while the worker stands,
     * so its silence says nothing. With the phone's location switched off no fix can come at
     * all, recording or not, and the last one is marked at once.
     */
    public fun observePosition(): Flow<DevicePosition?>
}

public class DefaultDevicePositionRepository
    @Inject
    constructor(
        private val engine: LocationEngine,
        private val preview: PreviewLocationSource,
        private val tracking: TrackingController,
        private val locationSwitch: LocationSwitch,
    ) : DevicePositionRepository {
        @OptIn(ExperimentalCoroutinesApi::class) // flatMapLatest
        override fun observePosition(): Flow<DevicePosition?> = flow {
            var last = cachedFix()?.toDevicePosition(isLive = false)
            emit(last)
            emitAll(
                combine(
                    tracking.state.map { it.isEngineRunning() },
                    locationSwitch.isOn(),
                    ::Pair,
                ).distinctUntilChanged()
                    .flatMapLatest { (isRecording, isOn) ->
                        when {
                            !isOn -> noLongerLive(last)
                            isRecording -> recordedPositions()
                            else -> previewPositions()
                        }
                    }.onEach { last = it },
            )
        }

        private fun noLongerLive(last: DevicePosition?): Flow<DevicePosition> =
            if (last?.isLive == true) flowOf(last.copy(isLive = false)) else emptyFlow()

        private fun recordedPositions(): Flow<DevicePosition> =
            engine.fixes.filter { it.isDrawable() }.map { it.toDevicePosition(isLive = true) }

        @OptIn(ExperimentalCoroutinesApi::class) // transformLatest
        private fun previewPositions(): Flow<DevicePosition> =
            previewFixes().filter { it.isDrawable() }.transformLatest { fix ->
                emit(fix.toDevicePosition(isLive = true))
                delay(SIGNAL_LOST_MS)
                emit(fix.toDevicePosition(isLive = false))
            }

        private fun previewFixes(): Flow<RawFix> = preview.previewFixes().catch { error ->
            // No location permission: the cached fix, if any, stays on screen, grey.
            if (error !is SecurityException) throw error
        }

        private suspend fun cachedFix(): RawFix? = try {
            engine.lastKnown()?.takeIf { it.isDrawable() }
        } catch (_: SecurityException) {
            // No location permission yet: no puck, and the onboarding flow asks for it.
            null
        }
    }

/** Twenty fixes missed in a row: more than trees or a pocket cost, less than a street walked. */
private const val SIGNAL_LOST_MS = 20_000L

/** Paused stops the engine, so a paused recording gets the preview like an idle one. */
private fun TrackingState.isEngineRunning(): Boolean = this is TrackingState.Recording && !isPaused

private fun RawFix.isDrawable(): Boolean =
    position.isValid && accuracyMetres.isFinite() && accuracyMetres >= 0.0

private fun RawFix.toDevicePosition(isLive: Boolean): DevicePosition = DevicePosition(
    position = position,
    accuracyMetres = accuracyMetres,
    isLive = isLive,
    altitudeMetres = altitudeMetres,
)
