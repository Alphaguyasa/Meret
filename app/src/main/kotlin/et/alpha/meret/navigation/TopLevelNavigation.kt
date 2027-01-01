package et.alpha.meret.navigation

import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController

/**
 * Opens a tab of the bottom bar.
 *
 * The map lies under every other screen and is never closed, so going to it means going back
 * down to it. `navigate` with `restoreState` did not: what had been opened over the map
 * (diagnostics, the plots) is kept as the map tab's own state, and came back instead of the map.
 *
 * Every other tab is opened over the map, once, and found again as it was left: a field worker
 * who looks at the map from a track's detail returns to that track.
 */
internal fun NavHostController.navigateToTopLevel(destination: TopLevelDestination) {
    val map = graph.findStartDestination().id
    if (destination == TopLevelDestination.Map) {
        popBackStack(map, inclusive = false, saveState = true)
        return
    }
    navigate(destination.route) {
        popUpTo(map) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
