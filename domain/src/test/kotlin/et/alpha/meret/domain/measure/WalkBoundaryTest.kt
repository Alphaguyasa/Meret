package et.alpha.meret.domain.measure

import com.google.common.truth.Truth.assertThat
import et.alpha.meret.core.common.result.AppError
import et.alpha.meret.core.common.result.AppResult
import et.alpha.meret.core.model.geo.LatLng
import et.alpha.meret.domain.tracking.NewTrackStore
import et.alpha.meret.domain.tracking.RecordingCommands
import et.alpha.meret.domain.tracking.StartTrackingUseCase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test

class WalkBoundaryTest {
    private val walk = FakeWalk()
    private val commands = FakeCommands()
    private val walkBoundary =
        WalkBoundary(walk, StartTrackingUseCase(FakeTracks(), commands), commands)

    @Test
    fun `with nothing recording, a walk opens its own track and stops it at the end`() = runTest {
        walkBoundary.start(recordingTrackId = null, isPaused = false)
        assertThat(walk.isWalking.value).isTrue()

        walkBoundary.end(recordingTrackId = "new")

        assertThat(commands.sent).containsExactly("start new", "stop").inOrder()
        assertThat(walk.isWalking.value).isFalse()
    }

    @Test
    fun `a track already recording is used and left running`() = runTest {
        walkBoundary.start(recordingTrackId = "mine", isPaused = false)
        walkBoundary.end(recordingTrackId = "mine")

        assertThat(commands.sent).isEmpty()
    }

    @Test
    fun `a paused recording is resumed, or the walk would add nothing`() = runTest {
        walkBoundary.start(recordingTrackId = "mine", isPaused = true)

        assertThat(commands.sent).containsExactly("resume")
    }

    /** The walk's track was stopped by hand and another one started since. */
    @Test
    fun `another recording than the walk's own is not stopped`() = runTest {
        walkBoundary.start(recordingTrackId = null, isPaused = false)
        commands.sent.clear()

        walkBoundary.end(recordingTrackId = "other")

        assertThat(commands.sent).isEmpty()
    }

    @Test
    fun `a refused recording starts no walk`() = runTest {
        commands.refuse = true

        val result = walkBoundary.start(recordingTrackId = null, isPaused = false)

        assertThat(result).isInstanceOf(AppResult.Failure::class.java)
        assertThat(walk.isWalking.value).isFalse()
    }

    @Test
    fun `a walk that cannot be stored stops the track it opened`() = runTest {
        walk.failing = true

        val result = walkBoundary.start(recordingTrackId = null, isPaused = false)

        assertThat(result).isInstanceOf(AppResult.Failure::class.java)
        assertThat(commands.sent).containsExactly("start new", "stop").inOrder()
    }

    private class FakeWalk : BoundaryWalk {
        override val isWalking = MutableStateFlow(false)
        var failing = false
        private var ownTrack: String? = null

        override suspend fun start(ownTrackId: String?): AppResult<Unit> {
            if (failing) {
                return AppResult.Failure(AppError.Storage(AppError.Storage.Kind.WriteFailed, null))
            }
            isWalking.value = true
            ownTrack = ownTrackId ?: ownTrack
            return AppResult.Success(Unit)
        }

        override suspend fun corners(): List<LatLng> = emptyList()

        override suspend fun undo(): AppResult<Unit> = AppResult.Success(Unit)

        override suspend fun end(): AppResult<String?> {
            isWalking.value = false
            return AppResult.Success(ownTrack).also { ownTrack = null }
        }
    }

    private class FakeTracks : NewTrackStore {
        override suspend fun create(): AppResult<String> = AppResult.Success("new")

        override suspend fun discardIfEmpty(trackId: String) = Unit
    }

    private class FakeCommands : RecordingCommands {
        val sent = mutableListOf<String>()
        var refuse = false

        override fun start(trackId: String): AppResult<Unit> {
            if (refuse) return AppResult.Failure(AppError.Unexpected(IllegalStateException()))
            sent += "start $trackId"
            return AppResult.Success(Unit)
        }

        override fun pause() {
            sent += "pause"
        }

        override fun resume() {
            sent += "resume"
        }

        override fun stop() {
            sent += "stop"
        }

        override fun reopen(trackId: String): AppResult<Unit> = error("not used")
    }
}
