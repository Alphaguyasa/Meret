package et.alpha.meret.navigation

import android.app.Application
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The bottom bar: every tab leads where it says, whatever was open before. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class TopLevelNavigationTest {
    private val navController =
        NavHostController(RuntimeEnvironment.getApplication()).apply {
            navigatorProvider.addNavigator(ComposeNavigator())
            graph =
                createGraph(startDestination = MAP_ROUTE) {
                    ROUTES.forEach { route -> composable(route) {} }
                }
        }

    private val shown: String? get() = navController.currentDestination?.route

    @Test
    fun `the map tab leads from diagnostics and from the plots to the map`() {
        for (screen in listOf(DIAGNOSTICS_ROUTE, PLOTS_ROUTE)) {
            navController.navigate(screen)
            navController.navigateToTopLevel(TopLevelDestination.Map)
            assertThat(shown).isEqualTo(MAP_ROUTE)
        }
    }

    @Test
    fun `the map tab shows the map after diagnostics were left by another tab`() {
        navController.navigate(DIAGNOSTICS_ROUTE)
        navController.navigateToTopLevel(TopLevelDestination.Waypoints)
        assertThat(shown).isEqualTo(WAYPOINTS_ROUTE)

        navController.navigateToTopLevel(TopLevelDestination.Map)
        assertThat(shown).isEqualTo(MAP_ROUTE)
    }

    @Test
    fun `another tab is found again as it was left`() {
        navController.navigateToTopLevel(TopLevelDestination.Tracks)
        navController.navigate(trackDetailRoute("t1"))
        navController.navigateToTopLevel(TopLevelDestination.Map)
        assertThat(shown).isEqualTo(MAP_ROUTE)

        navController.navigateToTopLevel(TopLevelDestination.Tracks)
        assertThat(shown).isEqualTo(TRACK_DETAIL_ROUTE)
        navController.popBackStack()
        assertThat(shown).isEqualTo(TRACKS_ROUTE)
        navController.popBackStack()
        assertThat(shown).isEqualTo(MAP_ROUTE)
    }

    private companion object {
        val ROUTES =
            listOf(
                MAP_ROUTE,
                TRACKS_ROUTE,
                TRACK_DETAIL_ROUTE,
                WAYPOINTS_ROUTE,
                TILE_PACKS_ROUTE,
                DIAGNOSTICS_ROUTE,
                PLOTS_ROUTE,
            )
    }
}
