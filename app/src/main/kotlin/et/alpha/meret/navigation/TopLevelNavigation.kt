package et.alpha.meret.navigation

import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController

/**
 * Single-top navigation that pops back to the start destination and restores state.
 *
 * Without `restoreState` a field worker who checks the track list and returns to the map
 * loses their pan position, which on a screen they look at every ninety seconds is
 * infuriating.
 */
internal fun NavHostController.navigateToTopLevel(destination: TopLevelDestination) {
    navigate(destination.route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
