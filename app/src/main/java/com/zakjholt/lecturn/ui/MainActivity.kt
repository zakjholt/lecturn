package com.zakjholt.lecturn.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemColors
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.zakjholt.lecturn.Graph
import com.zakjholt.lecturn.reader.openBook
import com.zakjholt.lecturn.ui.catalogs.CatalogsScreen
import com.zakjholt.lecturn.ui.grimmory.GrimmoryScreen
import com.zakjholt.lecturn.ui.library.LibraryScreen
import com.zakjholt.lecturn.ui.opds.OpdsScreen
import com.zakjholt.lecturn.ui.theme.LecturnTheme
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleViewIntent(intent)
        setContent { LecturnTheme { AppNav() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleViewIntent(intent)
    }

    private fun handleViewIntent(intent: Intent?) {
        val uri: Uri = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data ?: return
        lifecycleScope.launch {
            runCatching { Graph.library.import(uri) }
                .onSuccess { openBook(this@MainActivity, it) }
                .onFailure { Toast.makeText(this@MainActivity, it.message ?: "Couldn't open file", Toast.LENGTH_LONG).show() }
        }
    }
}

@androidx.compose.runtime.Composable
private fun navColors(): NavigationBarItemColors = NavigationBarItemDefaults.colors(
    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
    selectedIconColor = MaterialTheme.colorScheme.primary,
    selectedTextColor = MaterialTheme.colorScheme.onSurface,
    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
)

private object Routes {
    const val LIBRARY = "library"
    const val CATALOGS = "catalogs"
    const val OPDS = "opds/{serverId}?url={url}"
    const val GRIMMORY = "grimmory/{serverId}"

    fun opds(serverId: String, url: String? = null) =
        "opds/$serverId" + (url?.let { "?url=" + Uri.encode(it) } ?: "")

    fun grimmory(serverId: String) = "grimmory/$serverId"
}

@androidx.compose.runtime.Composable
private fun AppNav() {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    val topLevel = route == Routes.LIBRARY || route == Routes.CATALOGS

    fun goTopLevel(dest: String) {
        nav.navigate(dest) {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        bottomBar = {
            if (topLevel) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    NavigationBarItem(
                        selected = route == Routes.LIBRARY,
                        onClick = { goTopLevel(Routes.LIBRARY) },
                        icon = { Icon(Icons.AutoMirrored.Outlined.LibraryBooks, null) },
                        label = { Text("Library") },
                        colors = navColors(),
                    )
                    NavigationBarItem(
                        selected = route == Routes.CATALOGS,
                        onClick = { goTopLevel(Routes.CATALOGS) },
                        icon = { Icon(Icons.Outlined.TravelExplore, null) },
                        label = { Text("Catalogs") },
                        colors = navColors(),
                    )
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = nav,
            startDestination = Routes.LIBRARY,
            modifier = Modifier.padding(bottom = if (topLevel) padding.calculateBottomPadding() else 0.dp),
        ) {
            composable(Routes.LIBRARY) {
                LibraryScreen(onBrowseCatalogs = { goTopLevel(Routes.CATALOGS) })
            }
            composable(Routes.CATALOGS) {
                CatalogsScreen(
                    onOpen = { server ->
                        when (server.type) {
                            com.zakjholt.lecturn.data.ServerType.OPDS -> nav.navigate(Routes.opds(server.id))
                            com.zakjholt.lecturn.data.ServerType.GRIMMORY -> nav.navigate(Routes.grimmory(server.id))
                        }
                    },
                )
            }
            composable(
                Routes.OPDS,
                arguments = listOf(
                    navArgument("serverId") { type = NavType.StringType },
                    navArgument("url") { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
            ) { entry ->
                val serverId = entry.arguments?.getString("serverId").orEmpty()
                val url = entry.arguments?.getString("url")
                OpdsScreen(
                    serverId = serverId,
                    url = url,
                    onBack = { nav.popBackStack() },
                    onNavigate = { nav.navigate(Routes.opds(serverId, it)) },
                )
            }
            composable(Routes.GRIMMORY, arguments = listOf(navArgument("serverId") { type = NavType.StringType })) { entry ->
                GrimmoryScreen(
                    serverId = entry.arguments?.getString("serverId").orEmpty(),
                    onBack = { nav.popBackStack() },
                )
            }
        }
    }
}
