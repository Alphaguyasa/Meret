package et.alpha.meret.core.data.measure

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import et.alpha.meret.core.common.result.AppError
import et.alpha.meret.core.common.result.AppResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject

/** How many hectares one timad is where this phone is used. The size differs by region. */
public interface TimadSize {
    /** Never outside [ALLOWED]; [DEFAULT_HECTARES] until it is set. */
    public val hectares: Flow<Double>

    /** Refuses a size outside [ALLOWED] with [AppError.Invalid], and keeps the old one. */
    public suspend fun set(hectares: Double): AppResult<Unit>

    public companion object {
        public const val DEFAULT_HECTARES: Double = 0.25

        /** Wide enough for every regional size; a typing slip such as 25 is outside. */
        public val ALLOWED: ClosedFloatingPointRange<Double> = 0.05..2.0

        internal const val FIELD: String = "timad"
    }
}

/** In the preferences file. A stored value that is not a usable size reads as the default. */
public class DataStoreTimadSize
    @Inject
    internal constructor(
        private val dataStore: DataStore<Preferences>,
    ) : TimadSize {
        override val hectares: Flow<Double> =
            dataStore.data
                .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
                .map { it.size() }
                .distinctUntilChanged()

        override suspend fun set(hectares: Double): AppResult<Unit> {
            if (hectares !in TimadSize.ALLOWED) {
                return AppResult.Failure(AppError.Invalid(setOf(TimadSize.FIELD)))
            }
            return try {
                dataStore.edit { it[HECTARES] = hectares }
                AppResult.Success(Unit)
            } catch (e: IOException) {
                AppResult.Failure(AppError.Storage(AppError.Storage.Kind.WriteFailed, e))
            }
        }

        private fun Preferences.size(): Double = runCatching { this[HECTARES] }
            .getOrNull()
            ?.takeIf { it in TimadSize.ALLOWED }
            ?: TimadSize.DEFAULT_HECTARES

        private companion object {
            val HECTARES = doublePreferencesKey("hectares_per_timad")
        }
    }
