package et.alpha.meret.core.location.engine

import android.content.Context
import android.content.Intent
import android.location.LocationManager
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlatformLocationSwitchTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val manager = context.getSystemService(LocationManager::class.java)

    @Test
    fun `the setting comes first, then each change, and nothing is left registered`() = runTest {
        set(true)
        PlatformLocationSwitch(context, manager).isOn().test {
            assertThat(awaitItem()).isTrue()

            set(false)
            assertThat(awaitItem()).isFalse()

            set(true)
            assertThat(awaitItem()).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
        val change = Intent(LocationManager.MODE_CHANGED_ACTION)
        assertThat(shadowOf(context as android.app.Application).getReceiversForIntent(change))
            .isEmpty()
    }

    private fun set(isOn: Boolean) {
        shadowOf(manager).setLocationEnabled(isOn)
        context.sendBroadcast(Intent(LocationManager.MODE_CHANGED_ACTION))
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }
}
