package com.gemini.explorer.ui

import android.net.Uri
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.gemini.explorer.ui.screens.DashboardScreen
import com.gemini.explorer.ui.screens.LabScreen
import com.gemini.explorer.ui.screens.ModelDetailScreen
import com.gemini.explorer.ui.screens.ModelListScreen
import com.gemini.explorer.ui.screens.ScoutScreen
import com.gemini.explorer.ui.screens.SettingsScreen

@Composable
fun GeminiExplorerApp(vm: AppViewModel) {
    val nav = rememberNavController()
    val state by vm.state.collectAsState()

    // When a freshly saved key makes Scout start, jump to the Scout screen so progress is visible.
    LaunchedEffect(state.scout.running) {
        if (state.scout.running && nav.currentDestination?.route == "settings") {
            nav.navigate("scout")
        }
    }

    NavHost(
        navController = nav,
        startDestination = "dashboard",
        enterTransition = { fadeIn(tween(180)) },
        exitTransition = { fadeOut(tween(120)) },
        popEnterTransition = { fadeIn(tween(180)) },
        popExitTransition = { fadeOut(tween(120)) }
    ) {
        composable("dashboard") {
            DashboardScreen(
                state = state,
                onScan = { vm.scanModels() },
                onSettings = { nav.navigate("settings") },
                onBrowse = { nav.navigate("models") },
                onScout = { nav.navigate("scout") },
                onLab = { nav.navigate("lab") }
            )
        }
        composable("settings") {
            SettingsScreen(
                state = state,
                onBack = { nav.popBackStack() },
                onSave = { key, label -> vm.saveKey(key, label) },
                onSelect = { vm.selectKey(it) },
                onDelete = { vm.deleteKey(it) },
                onGetKey = { vm.revealKey(it) }
            )
        }
        composable("scout") {
            ScoutScreen(
                state = state,
                onBack = { nav.popBackStack() },
                onStart = { vm.startScout() },
                onStop = { vm.stopScout() },
                onOpen = { nav.navigate("detail/" + Uri.encode(it)) }
            )
        }
        composable("lab") {
            LabScreen(
                state = state,
                onBack = { nav.popBackStack() },
                onRun = { test, name, uri -> vm.runLab(test, name, uri) },
                onStop = { vm.stopLab() },
                onReplay = { vm.replayAudio() }
            )
        }
        composable("models") {
            ModelListScreen(
                state = state,
                onBack = { nav.popBackStack() },
                onRefresh = { vm.scanModels() },
                onOpen = { nav.navigate("detail/" + Uri.encode(it.id)) }
            )
        }
        composable(
            route = "detail/{id}",
            arguments = listOf(navArgument("id") { type = NavType.StringType })
        ) { entry ->
            ModelDetailScreen(
                state = state,
                modelId = entry.arguments?.getString("id").orEmpty(),
                onBack = { nav.popBackStack() },
                onResetTest = { vm.resetTest() },
                onRunTest = { name, prompt -> vm.runTest(name, prompt) }
            )
        }
    }
}