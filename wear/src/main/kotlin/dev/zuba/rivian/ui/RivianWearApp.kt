package dev.zuba.rivian.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import dev.zuba.rivian.AppContainer
import dev.zuba.rivian.Flavor
import dev.zuba.rivian.NavHint
import dev.zuba.rivian.domain.ControlId
import dev.zuba.rivian.domain.SetupState

/** Warnings, errors and notices. Not the accent: it stays amber whatever accent is chosen. */
internal val Amber = Color(0xFFFFB300)
internal val Secondary = Color(0xFFD0CEC6)
internal val Dim = Color(0xFF8A8983)

private object Routes {
    const val DETAILS = "details"
    const val SETUP = "setup"
    const val SETTINGS = "settings"
    const val EXTRA = "extra"
    const val CONNECTIVITY = "connectivity"
    const val DOORS = "doors"
    const val TIRES = "tires"
    const val ACCENT = "accent"
    const val CONFIRM = "confirm/{control}?fromTile={fromTile}"
    fun confirm(control: ControlId, fromTile: Boolean = false) = "confirm/${control.name}?fromTile=$fromTile"
}

@Composable
fun RivianWearApp(container: AppContainer, request: NavRequest) {
    val navController = rememberSwipeDismissableNavController()
    val viewModel: MainViewModel = viewModel { MainViewModel(container) }

    val activity = LocalActivity.current
    // Start from the accent the process already read, so the first frame is not drawn in the default.
    val knownAccent = remember { container.accent.value }
    val accent by container.accents.accent.collectAsStateWithLifecycle(initialValue = knownAccent)

    // Navigation hints only ever move between screens.
    LaunchedEffect(request) {
        val notSetUp = container.repository.cached().setup == SetupState.NOT_CONFIGURED
        val hint = request.hint
        if (hint is NavHint.Confirm && !notSetUp) {
            // A confirmation opened from the tile stands alone, with nothing underneath it:
            // confirming, cancelling or swiping back all return to the tile.
            navController.navigate(Routes.confirm(hint.control, fromTile = true)) {
                popUpTo(navController.graph.id) { inclusive = true }
            }
        } else {
            if (!navController.popBackStack(Routes.DETAILS, inclusive = false)) {
                navController.navigate(Routes.DETAILS) { popUpTo(navController.graph.id) { inclusive = true } }
            }
            if (notSetUp || hint == NavHint.Setup) navController.navigate(Routes.SETUP)
        }
    }

    MaterialTheme(
        colorScheme = MaterialTheme.colorScheme.copy(
            primary = Color(accent.argb),
            onPrimary = Color(accent.onArgb),
            background = Color.Black,
            onBackground = Color.White,
        ),
    ) {
        AppScaffold {
            SwipeDismissableNavHost(navController = navController, startDestination = Routes.DETAILS) {
                composable(Routes.DETAILS) {
                    DetailsScreen(
                        viewModel = viewModel,
                        banner = Flavor.BANNER,
                        onConfirm = { navController.navigate(Routes.confirm(it)) },
                        onSetup = { navController.navigate(Routes.SETUP) },
                        onSettings = { navController.navigate(Routes.SETTINGS) },
                        onConnectivity = { navController.navigate(Routes.CONNECTIVITY) },
                        onDoors = { navController.navigate(Routes.DOORS) },
                        onTires = { navController.navigate(Routes.TIRES) },
                    )
                }
                // Reached only from Details. No intent from outside the app can name one of them.
                composable(Routes.CONNECTIVITY) { ConnectivityScreen(viewModel) }
                composable(Routes.DOORS) { DoorsScreen(viewModel) }
                composable(Routes.TIRES) { TiresScreen(viewModel) }
                composable(
                    route = Routes.CONFIRM,
                    arguments = listOf(navArgument("fromTile") { type = NavType.BoolType; defaultValue = false }),
                ) { entry ->
                    val control = ControlId.entries.firstOrNull { it.name == entry.arguments?.getString("control") }
                    val fromTile = entry.arguments?.getBoolean("fromTile") == true
                    ConfirmScreen(
                        viewModel = viewModel,
                        control = control,
                        // Back to where the user came from: the tile, or the details screen.
                        onDone = { if (fromTile) activity?.finish() else navController.popBackStack() },
                    )
                }
                composable(Routes.SETUP) {
                    SetupScreen(
                        session = container.session,
                        onConnected = {
                            viewModel.refresh()
                            navController.popBackStack(Routes.DETAILS, inclusive = false)
                        },
                    )
                }
                composable(Routes.SETTINGS) {
                    SettingsScreen(
                        container = container,
                        viewModel = viewModel,
                        accent = accent,
                        extraLabel = Flavor.EXTRA_SETTINGS_LABEL,
                        onSetup = { navController.navigate(Routes.SETUP) },
                        onExtra = { navController.navigate(Routes.EXTRA) },
                        onAccent = { navController.navigate(Routes.ACCENT) },
                    )
                }
                // Reached only from Settings. It changes a color and nothing else.
                composable(Routes.ACCENT) { AccentScreen(container.accents) }
                composable(Routes.EXTRA) { Flavor.ExtraSettingsScreen(container) }
            }
        }
    }
}
