package et.alpha.meret.domain.measure

import et.alpha.meret.core.common.result.AppResult
import et.alpha.meret.core.model.geo.LatLng
import et.alpha.meret.domain.tracking.RecordingCommands
import et.alpha.meret.domain.tracking.StartTrackingUseCase
import kotlinx.coroutines.flow.Flow

/**
 * A boundary walk together with the recording that feeds it.
 *
 * The recording's foreground service is what keeps the phone measuring with the screen off.
 * A walk begun while a track is already recording uses that track and leaves it running
 * afterwards; otherwise the walk opens a track of its own and stops it at the end.
 */
public class WalkBoundary(
    private val walk: BoundaryWalk,
    private val startTracking: StartTrackingUseCase,
    private val commands: RecordingCommands,
) {
    public val isWalking: Flow<Boolean> = walk.isWalking

    /**
     * Starts a walk, or carries on with one whose recording was paused or stopped.
     * [recordingTrackId] is the track recording now, null when none is. Call from a user
     * action only, like [RecordingCommands.start].
     */
    public suspend fun start(
        recordingTrackId: String?,
        isPaused: Boolean,
    ): AppResult<Unit> {
        if (recordingTrackId != null) {
            val begun = walk.start(ownTrackId = null)
            if (begun is AppResult.Success && isPaused) commands.resume()
            return begun
        }
        return when (val track = startTracking()) {
            is AppResult.Failure -> {
                track
            }

            is AppResult.Success -> {
                val begun = walk.start(ownTrackId = track.value)
                if (begun is AppResult.Failure) commands.stop()
                begun
            }
        }
    }

    public suspend fun corners(): List<LatLng> = walk.corners()

    public suspend fun undo(): AppResult<Unit> = walk.undo()

    /** Ends the walk, and the recording if the walk opened the one running now. */
    public suspend fun end(recordingTrackId: String?): AppResult<Unit> =
        when (val ended = walk.end()) {
            is AppResult.Failure -> {
                ended
            }

            is AppResult.Success -> {
                if (ended.value != null && ended.value == recordingTrackId) commands.stop()
                AppResult.Success(Unit)
            }
        }
}
