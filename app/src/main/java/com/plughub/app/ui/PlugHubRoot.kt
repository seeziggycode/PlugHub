package com.plughub.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.plughub.app.control.ControllerEvent
import com.plughub.app.control.DeviceController
import com.plughub.app.data.DeviceRepository
import com.plughub.app.data.SettingsRepository
import com.plughub.app.ui.screens.CredentialsScreen
import com.plughub.app.ui.screens.DeviceScreen
import com.plughub.app.ui.screens.DiagnosticsScreen
import com.plughub.app.ui.screens.DiscoverScreen
import com.plughub.app.ui.screens.GenericHttpScreen
import com.plughub.app.ui.screens.HomeScreen
import com.plughub.app.ui.screens.ManualAddScreen
import com.plughub.app.ui.screens.OnboardingScreen
import com.plughub.app.ui.screens.ProvisionScreen
import com.plughub.app.ui.screens.SceneEditScreen
import com.plughub.app.ui.screens.ScenesScreen
import com.plughub.app.ui.screens.SettingsScreen
import com.plughub.app.ui.screens.TuyaGuideScreen
import com.plughub.app.ui.screens.TuyaKeysScreen
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Shared snackbar so failures from any screen (and background commands) are visible. */
val LocalSnackbar = staticCompositionLocalOf { SnackbarHostState() }

object Routes {
    const val ONBOARDING = "onboarding"
    const val HOME = "home"
    const val DISCOVER = "discover"
    const val DEVICE = "device/{id}"
    const val CREDENTIALS = "credentials/{id}"
    const val DIAGNOSTICS = "diagnostics?id={id}"
    const val TUYA_KEYS = "tuya_keys"
    const val TUYA_GUIDE = "tuya_guide"
    const val MANUAL = "manual?host={host}"
    const val GENERIC = "generic?host={host}"
    const val SCENES = "scenes"
    const val SCENE_EDIT = "scene/{id}"
    const val SETTINGS = "settings"
    const val PROVISION = "provision"

    fun device(id: String) = "device/${android.net.Uri.encode(id)}"
    fun credentials(id: String) = "credentials/${android.net.Uri.encode(id)}"
    fun diagnostics(id: String?) = if (id == null) "diagnostics" else "diagnostics?id=${android.net.Uri.encode(id)}"
    fun manual(host: String? = null) = if (host == null) "manual" else "manual?host=$host"
    fun generic(host: String? = null) = if (host == null) "generic" else "generic?host=$host"
    fun scene(id: Long) = "scene/$id"
}

@HiltViewModel
class RootViewModel @Inject constructor(
    settings: SettingsRepository,
    val controller: DeviceController,
    private val repo: DeviceRepository,
) : ViewModel() {
    /** null while loading, so we don't flash onboarding. */
    val onboardingDone = settings.settings.map { it.onboardingDone }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        // Demo devices appear/disappear with the demo-mode switch.
        viewModelScope.launch {
            settings.settings.map { it.demoMode }.collect { demo -> if (demo) repo.seedDemo() else repo.clearDemo() }
        }
    }
}

@Composable
fun PlugHubRoot(vm: RootViewModel = hiltViewModel()) {
    val done by vm.onboardingDone.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val nav = rememberNavController()

    LaunchedEffect(Unit) {
        vm.controller.events.collect { e ->
            when (e) {
                is ControllerEvent.CommandFailed -> {
                    val r = snackbar.showSnackbar(e.message, actionLabel = if (e.retry != null) "Try again" else null, withDismissAction = true, duration = SnackbarDuration.Long)
                    if (r == SnackbarResult.ActionPerformed) e.retry?.invoke()
                }
                is ControllerEvent.Info -> snackbar.showSnackbar(e.message)
            }
        }
    }

    val start = when (done) {
        null -> return
        true -> Routes.HOME
        false -> Routes.ONBOARDING
    }
    CompositionLocalProvider(LocalSnackbar provides snackbar) {
        Box(Modifier.fillMaxSize()) {
            AppNavHost(nav, start)
        }
    }
}

@Composable
private fun AppNavHost(nav: NavHostController, start: String) {
    val back: () -> Unit = { nav.popBackStack() }
    NavHost(navController = nav, startDestination = start) {
        composable(Routes.ONBOARDING) {
            OnboardingScreen(onFinished = { findPlugs ->
                nav.navigate(Routes.HOME) { popUpTo(Routes.ONBOARDING) { inclusive = true } }
                if (findPlugs) nav.navigate(Routes.DISCOVER)
            })
        }
        composable(Routes.HOME) {
            HomeScreen(
                onOpenDevice = { nav.navigate(Routes.device(it)) },
                onFind = { nav.navigate(Routes.DISCOVER) },
                onScenes = { nav.navigate(Routes.SCENES) },
                onSettings = { nav.navigate(Routes.SETTINGS) },
            )
        }
        composable(Routes.DISCOVER) {
            DiscoverScreen(
                onBack = back,
                onOpenDevice = { nav.navigate(Routes.device(it)) { popUpTo(Routes.HOME) } },
                onTuyaKeys = { nav.navigate(Routes.TUYA_KEYS) },
                onManual = { nav.navigate(Routes.manual(it)) },
                onGeneric = { nav.navigate(Routes.generic(it)) },
                onProvision = { nav.navigate(Routes.PROVISION) },
                onTuyaGuide = { nav.navigate(Routes.TUYA_GUIDE) },
            )
        }
        composable(Routes.DEVICE, arguments = listOf(navArgument("id") { type = NavType.StringType })) {
            DeviceScreen(
                onBack = back,
                onCredentials = { nav.navigate(Routes.credentials(it)) },
                onDiagnostics = { nav.navigate(Routes.diagnostics(it)) },
                onTuyaKeys = { nav.navigate(Routes.TUYA_KEYS) },
            )
        }
        composable(Routes.CREDENTIALS, arguments = listOf(navArgument("id") { type = NavType.StringType })) {
            CredentialsScreen(onBack = back, onTuyaKeys = { nav.navigate(Routes.TUYA_KEYS) })
        }
        composable(Routes.DIAGNOSTICS, arguments = listOf(navArgument("id") { type = NavType.StringType; nullable = true; defaultValue = null })) {
            DiagnosticsScreen(onBack = back)
        }
        composable(Routes.TUYA_KEYS) {
            TuyaKeysScreen(onBack = back, onGuide = { nav.navigate(Routes.TUYA_GUIDE) }, onDone = { nav.popBackStack(Routes.HOME, inclusive = false) })
        }
        composable(Routes.TUYA_GUIDE) { TuyaGuideScreen(onBack = back, onImport = { nav.navigate(Routes.TUYA_KEYS) }) }
        composable(Routes.MANUAL, arguments = listOf(navArgument("host") { type = NavType.StringType; nullable = true; defaultValue = null })) {
            ManualAddScreen(onBack = back, onAdded = { nav.navigate(Routes.device(it)) { popUpTo(Routes.HOME) } }, onGeneric = { nav.navigate(Routes.generic(it)) }, onTuyaKeys = { nav.navigate(Routes.TUYA_KEYS) })
        }
        composable(Routes.GENERIC, arguments = listOf(navArgument("host") { type = NavType.StringType; nullable = true; defaultValue = null })) {
            GenericHttpScreen(onBack = back, onAdded = { nav.navigate(Routes.device(it)) { popUpTo(Routes.HOME) } })
        }
        composable(Routes.SCENES) {
            ScenesScreen(onBack = back, onEdit = { nav.navigate(Routes.scene(it)) })
        }
        composable(Routes.SCENE_EDIT, arguments = listOf(navArgument("id") { type = NavType.LongType })) {
            SceneEditScreen(onBack = back)
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(
                onBack = back,
                onDiagnostics = { nav.navigate(Routes.diagnostics(null)) },
                onProvision = { nav.navigate(Routes.PROVISION) },
                onTuyaKeys = { nav.navigate(Routes.TUYA_KEYS) },
            )
        }
        composable(Routes.PROVISION) {
            ProvisionScreen(onBack = back, onFind = { nav.navigate(Routes.DISCOVER) { popUpTo(Routes.HOME) } }, onTuyaGuide = { nav.navigate(Routes.TUYA_GUIDE) })
        }
    }
}
