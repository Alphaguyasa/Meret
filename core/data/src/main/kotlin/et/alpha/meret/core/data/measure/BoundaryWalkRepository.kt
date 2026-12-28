package et.alpha.meret.core.data.measure

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import et.alpha.meret.core.common.result.AppError
import et.alpha.meret.core.common.result.AppResult
import et.alpha.meret.core.data.tracking.ProcessedFixListener
import et.alpha.meret.core.location.filter.ProcessedFix
import et.alpha.meret.core.model.geo.LatLng
import et.alpha.meret.domain.measure.BoundaryWalk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one [PerimeterWalk] of the process, between the recording that feeds it and the screen
 * that shows it. A singleton: two would each write their own corners over the other's.
 *
 * The fixes arrive on the recording's coroutine and the commands from the screen, so every
 * call takes the lock. Whether a walk is on lives in the preferences file: the first fix of a
 * restored recording reads it and carries on from the corners in the draft.
 */
@Singleton
public class BoundaryWalkRepository
    @Inject
    internal constructor(
        private val dataStore: DataStore<Preferences>,
        private val walks: PerimeterWalkFactory,
    ) : BoundaryWalk,
        ProcessedFixListener {
        private val mutex = Mutex()
        private var walk: PerimeterWalk? = null
        private var isLoaded = false

        override val isWalking: Flow<Boolean> =
            dataStore.data
                .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
                .map { preferences -> preferences.valueOf(WALKING) == true }
                .distinctUntilChanged()

        /** A corner that could not be written stays in memory, and goes with the next one. */
        override suspend fun onProcessed(fix: ProcessedFix) {
            mutex.withLock { current()?.offer(fix) }
        }

        override suspend fun start(ownTrackId: String?): AppResult<Unit> = mutex.withLock {
            writing {
                dataStore.edit { preferences ->
                    preferences[WALKING] = true
                    if (ownTrackId != null) preferences[OWN_TRACK] = ownTrackId
                }
                if (walk == null) walk = walks.resume()
                isLoaded = true
            }
        }

        override suspend fun corners(): List<LatLng> = mutex.withLock {
            current()?.ring().orEmpty()
        }

        override suspend fun undo(): AppResult<Unit> = mutex.withLock {
            current()?.undo() ?: AppResult.Success(Unit)
        }

        /**
         * The walk is switched off before the ring is forgotten: killed in between, the ring
         * is still on the screen as corners that can be cleared, and no fix adds to it.
         */
        override suspend fun end(): AppResult<String?> = mutex.withLock {
            val ending = current()
            var ownTrackId: String? = null
            val switchedOff =
                writing {
                    dataStore.edit { preferences ->
                        ownTrackId = preferences.valueOf(OWN_TRACK)
                        preferences.remove(WALKING)
                        preferences.remove(OWN_TRACK)
                    }
                }
            when (switchedOff) {
                is AppResult.Failure -> {
                    switchedOff
                }

                is AppResult.Success -> {
                    walk = null
                    ending?.clear()
                    AppResult.Success(ownTrackId)
                }
            }
        }

        private suspend fun current(): PerimeterWalk? {
            if (!isLoaded) {
                if (isWalking.first()) walk = walks.resume()
                isLoaded = true
            }
            return walk
        }

        private suspend fun writing(block: suspend () -> Unit): AppResult<Unit> = try {
            block()
            AppResult.Success(Unit)
        } catch (e: IOException) {
            AppResult.Failure(AppError.Storage(AppError.Storage.Kind.WriteFailed, e))
        }

        /** A value of another type under the key reads as none. */
        private fun <T> Preferences.valueOf(key: Preferences.Key<T>): T? =
            runCatching { this[key] }.getOrNull()

        private companion object {
            val WALKING = booleanPreferencesKey("measure_walking")
            val OWN_TRACK = stringPreferencesKey("measure_walk_own_track")
        }
    }
