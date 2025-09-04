package io.github.gauravyad69.partysync.ui.navigation

import androidx.compose.runtime.*
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.github.gauravyad69.partysync.ui.screens.SimpleHostScreen
import io.github.gauravyad69.partysync.ui.screens.SimpleJoinScreen
import io.github.gauravyad69.partysync.ui.screens.WelcomeScreen

@Composable
fun SimpleNavigation() {
    val navController = rememberNavController()
    
    NavHost(
        navController = navController,
        startDestination = "welcome"
    ) {
        composable("welcome") {
            WelcomeScreen(
                onHostClicked = { navController.navigate("host") },
                onJoinClicked = { navController.navigate("join") }
            )
        }
        
        composable("host") {
            SimpleHostScreen(
                onNavigateToJoin = { navController.navigate("join") }
            )
        }
        
        composable("join") {
            SimpleJoinScreen(
                onNavigateToHost = { navController.navigate("host") }
            )
        }
    }
}
