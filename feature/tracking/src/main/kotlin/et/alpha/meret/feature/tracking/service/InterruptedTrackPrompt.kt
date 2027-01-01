package et.alpha.meret.feature.tracking.service

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import et.alpha.meret.core.data.tracking.TrackingController
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * When the app is opened with a track still open that nobody is recording, offers to resume it,
 * with the same notification as after a reboot.
 *
 * Android restarts a killed [TrackingService] by itself, but not after "Force stop", and the
 * battery managers of some phones stop apps that way. Without this the recording had ended and
 * nothing said so. If the system's own restart is only late, the service's notification takes
 * the prompt's place.
 */
@Singleton
class InterruptedTrackPrompt
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val controller: TrackingController,
    ) {
        private val isDone = AtomicBoolean(false)

        /** Once per process: a track cannot be left open by a process that is still alive. */
        suspend fun showIfNeeded() {
            if (isDone.compareAndSet(false, true)) ResumeAfterBoot(context, controller).run()
        }
    }
