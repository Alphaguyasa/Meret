package et.alpha.meret.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import et.alpha.meret.core.designsystem.theme.MeretTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The recording's figures on a 360 dp phone, at the font sizes workers set. Native graphics, so
 * that the text is measured with a real font.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class TrackingBarLargeTextTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `every figure and the expand button fit at the normal size`() = assertAllFit(fontScale = 1f)

    @Test
    fun `every figure and the expand button fit at a large size`() = assertAllFit(fontScale = 1.3f)

    @Test
    fun `every figure and the expand button fit at the largest size`() =
        assertAllFit(fontScale = 2f)

    private fun assertAllFit(fontScale: Float) {
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                MeretTheme {
                    Box(Modifier.requiredWidth(PHONE_WIDTH).testTag(PHONE)) {
                        TrackingBar(STATS, expanded = true, onToggleExpanded = {})
                    }
                }
            }
        }
        val phone = compose.onNodeWithTag(PHONE).getUnclippedBoundsInRoot()
        val figures =
            listOf("01:42:07", "14.82", "11,204", "13").map { value ->
                value to compose.onNode(hasContentDescription(value, substring = true))
            }
        figures.forEach { (value, node) ->
            val bounds = node.getUnclippedBoundsInRoot()
            // A figure squeezed thinner than this has lost digits or broken over two lines.
            assertThat((bounds.right - bounds.left).value).isAtLeast(value.length * 6f * fontScale)
            assertThat(bounds.right.value).isAtMost(phone.right.value)
        }
        val button = compose.onNode(hasClickAction()).getUnclippedBoundsInRoot()
        assertThat((button.right - button.left).value).isAtLeast(MIN_TOUCH_TARGET)
        assertThat(button.right.value).isAtMost(phone.right.value)
    }

    private companion object {
        const val PHONE = "phone"
        const val MIN_TOUCH_TARGET = 48f
        val PHONE_WIDTH = 360.dp
        val STATS =
            TrackingStats(
                state = RecordingState.Recording,
                duration = "01:42:07",
                distance = "14.82",
                distanceUnit = "km",
                pointCount = "11,204",
                segmentCount = "13",
                accuracy = "4",
            )
    }
}
