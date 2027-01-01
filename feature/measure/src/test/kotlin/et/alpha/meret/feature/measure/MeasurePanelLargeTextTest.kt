package et.alpha.meret.feature.measure

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import et.alpha.meret.core.designsystem.theme.MeretTheme
import et.alpha.meret.core.model.geo.LatLng
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The measuring panel in the room there is under the cross on a 360 x 800 dp phone. Native
 * graphics, so that the text is measured with a real font.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class MeasurePanelLargeTextTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `fits at the normal size`() = assertUsable(fontScale = 1f)

    @Test
    fun `fits at a large size`() = assertUsable(fontScale = 1.3f)

    @Test
    fun `fits at the largest size`() = assertUsable(fontScale = 2f)

    @Test
    @Config(qualifiers = "am-w360dp-h800dp")
    fun `fits in Amharic at the normal size`() = assertUsable(fontScale = 1f)

    @Test
    @Config(qualifiers = "am-w360dp-h800dp")
    fun `fits in Amharic at the largest size`() = assertUsable(fontScale = 2f)

    private fun assertUsable(fontScale: Float) {
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                MeretTheme {
                    Box(Modifier.requiredWidth(PHONE_WIDTH).heightIn(max = ROOM).testTag(PANEL)) {
                        MeasurePanel(STATE, {}, {}, {}, {}, {}, {}, {})
                    }
                }
            }
        }
        assertNoWordIsBroken()

        val panel = compose.onNodeWithTag(PANEL).getUnclippedBoundsInRoot()
        val buttons = compose.onAllNodes(hasClickAction())
        val count = buttons.fetchSemanticsNodes().size
        assertThat(count).isEqualTo(BUTTONS)
        // Enough of the corner button to press without scrolling, the others within reach.
        val corner = buttons[0].getUnclippedBoundsInRoot()
        assertThat((minOf(corner.bottom, panel.bottom) - corner.top).value)
            .isAtLeast(MIN_TOUCH_TARGET)
        repeat(count) { index ->
            buttons[index].performScrollTo().assertIsDisplayed()
            val bounds = buttons[index].getUnclippedBoundsInRoot()
            assertThat(bounds.bottom.value).isAtMost(panel.bottom.value)
            assertThat(bounds.right.value).isAtMost(panel.right.value)
        }
    }

    private fun assertNoWordIsBroken() {
        val texts = compose.onAllNodes(HAS_LAYOUT, useUnmergedTree = true).fetchSemanticsNodes()
        assertThat(texts).isNotEmpty()
        texts.forEach { node ->
            val results = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
            val layout = results.single()
            val text = layout.layoutInput.text.text
            repeat(layout.lineCount - 1) { line ->
                val end = layout.getLineEnd(line)
                assertWithMessage("\"$text\" broken at $end")
                    .that(text[end - 1].isWhitespace())
                    .isTrue()
            }
        }
    }

    private companion object {
        const val PANEL = "panel"
        const val BUTTONS = 5
        const val MIN_TOUCH_TARGET = 48f
        val PHONE_WIDTH = 360.dp

        /** Half of 800 dp, less half the cross, the tabs and the system's bar. */
        val ROOM = 268.dp
        val HAS_LAYOUT = SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
        val STATE =
            MeasureUiState(
                vertices =
                    listOf(LatLng(9.0, 38.0), LatLng(9.0, 38.001), LatLng(9.001, 38.001)),
                areaSquareMetres = 6_085.0,
                perimeterMetres = 378.0,
                canSave = true,
            )
    }
}
