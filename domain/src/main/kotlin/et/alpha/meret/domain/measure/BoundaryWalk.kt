package et.alpha.meret.domain.measure

import et.alpha.meret.core.common.result.AppResult
import et.alpha.meret.core.model.geo.LatLng
import kotlinx.coroutines.flow.Flow

/**
 * Walking a plot's boundary: while [isWalking], the recording's fixes add corners to the
 * [MeasureRingDraft]. That it is on is persisted, so a recording restored after the process
 * was killed goes on adding corners.
 *
 * While it is on, change the ring through this, not through the draft.
 */
public interface BoundaryWalk {
    public val isWalking: Flow<Boolean>

    /**
     * Starts adding corners, after those the draft already holds. [ownTrackId] is the track
     * opened only for this walk; null keeps what is stored, which for a new walk is none.
     */
    public suspend fun start(ownTrackId: String?): AppResult<Unit>

    /** The plot as walked, without the corners that came back onto the first one. */
    public suspend fun corners(): List<LatLng>

    /** Takes back the last corner. */
    public suspend fun undo(): AppResult<Unit>

    /** Stops adding corners and forgets the ring. Returns the walk's own track, if any. */
    public suspend fun end(): AppResult<String?>
}
