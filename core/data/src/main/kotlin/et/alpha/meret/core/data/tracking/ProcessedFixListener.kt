package et.alpha.meret.core.data.tracking

import et.alpha.meret.core.location.filter.ProcessedFix

/**
 * Sees every fix the running recording processes, outliers included, in order, on the
 * recording's own coroutine. It must not throw: an exception ends the recording.
 */
public fun interface ProcessedFixListener {
    public suspend fun onProcessed(fix: ProcessedFix)
}
