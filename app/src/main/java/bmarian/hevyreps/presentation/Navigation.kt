package bmarian.hevyreps.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.navigation.NavBackStackEntry
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.currentBackStackEntryAsState
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import bmarian.hevyreps.HevyRepsApp
import bmarian.hevyreps.workout.Cursor

@Composable
fun HevyRepsNav(app: HevyRepsApp, openWorkout: Boolean, onOpened: () -> Unit) {
    val nav = rememberSwipeDismissableNavController()
    val start = remember {
        when {
            !app.auth.signedIn -> "signin"
            app.workouts.current.value != null -> "workout"
            else -> "home"
        }
    }
    val entry by nav.currentBackStackEntryAsState()

    LaunchedEffect(openWorkout) {
        if (!openWorkout) return@LaunchedEffect
        if (app.workouts.current.value != null && !nav.popBackStack("workout", inclusive = false)) {
            nav.navigate("workout")
        }
        onOpened()
    }

    fun restart(route: String) = nav.navigate(route) { popUpTo(nav.graph.id) { inclusive = true } }

    fun pick(field: String, c: Cursor) = nav.navigate("pick/$field/${c.ex}/${c.set}")

    KeepScreenOn(app.workouts)
    SwipeDismissableNavHost(
        navController = nav,
        startDestination = start,
        userSwipeEnabled = entry?.destination?.route != "workout",
    ) {
        composable("signin") { SignInScreen(app.auth) { restart("home") } }
        composable("home") {
            HomeScreen(
                app,
                onOpen = { nav.navigate("plan/$it") },
                onResume = { nav.navigate("workout") },
                onSettings = { nav.navigate("settings") },
                onSignedOut = { restart("signin") },
            )
        }
        composable("plan/{key}") {
            PlanScreen(app, it.text("key")) { nav.navigate("workout") { popUpTo("home") } }
        }
        composable("workout") {
            WorkoutScreen(
                app,
                onExercise = { i -> nav.navigate("exercise/$i") },
                onPick = ::pick,
                onFinish = { nav.navigate("finish") },
                onLeave = { if (!nav.popBackStack()) restart("home") },
            )
        }
        composable("exercise/{i}") {
            ExerciseScreen(app, it.number("i"), onSet = { c -> nav.navigate("set/${c.ex}/${c.set}") }) { nav.popBackStack() }
        }
        composable("set/{i}/{j}") {
            SetScreen(app, Cursor(it.number("i"), it.number("j")), onPick = ::pick) { nav.popBackStack() }
        }
        composable("pick/{field}/{i}/{j}") {
            PickScreen(app, it.text("field"), Cursor(it.number("i"), it.number("j"))) { nav.popBackStack() }
        }
        composable("finish") {
            FinishScreen(app, onResume = { nav.popBackStack() }, onHome = { restart("home") })
        }
        composable("settings") { SettingsScreen(app) { restart("signin") } }
    }
}

private fun NavBackStackEntry.text(key: String) = arguments?.getString(key).orEmpty()

private fun NavBackStackEntry.number(key: String) = text(key).toIntOrNull() ?: 0
