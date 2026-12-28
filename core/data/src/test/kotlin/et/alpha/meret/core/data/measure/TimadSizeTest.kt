package et.alpha.meret.core.data.measure

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import com.google.common.truth.Truth.assertThat
import et.alpha.meret.core.common.result.AppResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TimadSizeTest {
    @get:Rule
    val temporaryFolder: TemporaryFolder = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val dataStore: DataStore<Preferences> by lazy {
        val file = temporaryFolder.newFile("timad.preferences_pb")
        PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
    }

    @After
    fun tearDown() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
    }

    @Test
    fun `a quarter hectare until it is set, then what was set`() = runBlocking<Unit> {
        val timad = DataStoreTimadSize(dataStore)
        assertThat(timad.hectares.first()).isEqualTo(TimadSize.DEFAULT_HECTARES)

        assertThat(timad.set(0.5)).isEqualTo(AppResult.Success(Unit))

        assertThat(timad.hectares.first()).isEqualTo(0.5)
    }

    @Test
    fun `a size no timad has is refused, and the old one stays`() = runBlocking<Unit> {
        val timad = DataStoreTimadSize(dataStore)
        timad.set(0.2)

        listOf(0.0, -1.0, 25.0, Double.NaN, Double.POSITIVE_INFINITY).forEach {
            assertThat(timad.set(it)).isInstanceOf(AppResult.Failure::class.java)
        }

        assertThat(timad.hectares.first()).isEqualTo(0.2)
    }

    @Test
    fun `a stored size out of range reads as the default`() = runBlocking<Unit> {
        dataStore.edit { it[doublePreferencesKey("hectares_per_timad")] = 40.0 }

        val timad = DataStoreTimadSize(dataStore)

        assertThat(timad.hectares.first()).isEqualTo(TimadSize.DEFAULT_HECTARES)
    }
}
