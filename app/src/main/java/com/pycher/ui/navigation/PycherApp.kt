package com.pycher.ui.navigation

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.pycher.ui.categories.CategoriesScreen
import com.pycher.ui.multisend.MultisenderScreen
import com.pycher.ui.nft.NftScreen
import com.pycher.ui.settings.AboutScreen
import com.pycher.ui.settings.AppSettingsScreen
import com.pycher.ui.settings.SettingsScreen
import com.pycher.ui.stats.StatisticsScreen
import com.pycher.ui.update.UpdateGate
import com.pycher.ui.wallet.MintScreen
import com.pycher.ui.wallet.WalletScreen

private enum class TopDestination(val route: String, val label: String, val icon: ImageVector) {
    WALLET("wallet", "Wallet", Icons.Outlined.AccountBalanceWallet),
    NFTS("nfts", "NFTs", Icons.Outlined.Image),
    SETTINGS("settings", "More", Icons.Outlined.GridView), // 2×2 grid reads as a "hub" — cleaner than dots or a gear
}

/** Back-stack detail route (not a bottom-bar tab); the bottom NavigationBar is hidden while it shows. */
private const val MINT_ROUTE = "mint"
private const val ABOUT_ROUTE = "about"
private const val APP_SETTINGS_ROUTE = "app_settings"
private const val CATEGORIES_ROUTE = "categories"
private const val STATISTICS_ROUTE = "statistics"
private const val MULTISEND_ROUTE = "multisend"
private val DETAIL_ROUTES = setOf(MINT_ROUTE, ABOUT_ROUTE, APP_SETTINGS_ROUTE, CATEGORIES_ROUTE, STATISTICS_ROUTE, MULTISEND_ROUTE)

@Composable
fun PycherApp() {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination

    Scaffold(
        // The bottom NavigationBar owns the bottom inset; each screen's own TopAppBar owns the status
        // bar. Without this, the outer Scaffold ALSO pads the top, double-insetting every screen.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            // "mint" is a back-stack detail screen that owns the full window (its own TopAppBar); hiding
            // the bottom bar there lets it be dismissed only via its own Close/Cancel affordance.
            if (currentDestination?.route !in DETAIL_ROUTES) {
                val scheme = MaterialTheme.colorScheme
                NavigationBar(containerColor = scheme.surface) {
                    TopDestination.entries.forEach { destination ->
                        val selected = currentDestination?.hierarchy?.any { it.route == destination.route } == true
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                navController.navigate(destination.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(destination.icon, contentDescription = destination.label) },
                            label = { Text(destination.label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.3.sp) },
                            // Monochrome, minimalist: no coloured pill behind the active icon — selection reads purely
                            // as white (active) vs grey (inactive), matching the logo's black/white language.
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = Color.Transparent,
                                selectedIconColor = scheme.onSurface,
                                selectedTextColor = scheme.onSurface,
                                unselectedIconColor = scheme.onSurfaceVariant,
                                unselectedTextColor = scheme.onSurfaceVariant,
                            ),
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = TopDestination.WALLET.route,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable(TopDestination.WALLET.route) {
                WalletScreen(
                    onNavigateToMint = { navController.navigate(MINT_ROUTE) },
                    onNavigateToMultisend = { navController.navigate(MULTISEND_ROUTE) },
                    onNavigateToCategories = { navController.navigate(CATEGORIES_ROUTE) },
                )
            }
            composable(TopDestination.SETTINGS.route) {
                SettingsScreen(
                    onNavigateToSettings = { navController.navigate(APP_SETTINGS_ROUTE) },
                    onNavigateToAbout = { navController.navigate(ABOUT_ROUTE) },
                    onNavigateToCategories = { navController.navigate(CATEGORIES_ROUTE) },
                    onNavigateToStatistics = { navController.navigate(STATISTICS_ROUTE) },
                )
            }
            composable(CATEGORIES_ROUTE) {
                CategoriesScreen(onClose = { navController.popBackStack() })
            }
            composable(STATISTICS_ROUTE) {
                StatisticsScreen(onClose = { navController.popBackStack() })
            }
            composable(APP_SETTINGS_ROUTE) {
                AppSettingsScreen(onClose = { navController.popBackStack() })
            }
            composable(ABOUT_ROUTE) {
                AboutScreen(onClose = { navController.popBackStack() })
            }
            composable(MINT_ROUTE) {
                MintScreen(
                    onClose = { navController.popBackStack() },
                    onCancel = { navController.popBackStack() },
                )
            }
            composable(MULTISEND_ROUTE) {
                MultisenderScreen(onClose = { navController.popBackStack() })
            }
            composable(TopDestination.NFTS.route) {
                NftScreen()
            }
        }
    }

    // In-app self-update prompt — overlays any tab once GitHub offers a newer build.
    UpdateGate()
}
