package com.williamsfyi.powerhub

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Alerts.channels(this)
        CheckWorker.schedule(this)
        setContent { PowerHubTheme { App() } }
    }

    override fun onStart() {
        super.onStart()
        LinkService.uiVisible = true
        LinkService.send(this, LinkService.ACTION_UI_ON)
    }

    override fun onStop() {
        LinkService.uiVisible = false
        LinkService.send(this, LinkService.ACTION_UI_OFF)
        super.onStop()
    }
}

private val Amber = Color(0xFFFFB300)

@Composable
fun PowerHubTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme(primary = Amber, secondary = Color(0xFF90CAF9))
        else -> lightColorScheme(primary = Color(0xFF8A5100), secondary = Color(0xFF1565C0))
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

private enum class Screen { HOME, SETTINGS, ADD }

@Composable
private fun App() {
    val ctx = LocalContext.current
    val store = Store.get(ctx)
    val starter by store.starter.collectAsStateWithLifecycle()
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    var asked by rememberSaveable { mutableStateOf(false) }

    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val blePerms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        asked = true
        if (res.values.all { it }) {
            LinkService.send(ctx, LinkService.ACTION_UI_ON)
            if (Build.VERSION.SDK_INT >= 33) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val needPerms = { blePerms.launch(Ble.permissions()) }
    val openAppSettings = {
        ctx.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(android.net.Uri.fromParts("package", ctx.packageName, null)))
    }

    BackHandler(screen != Screen.HOME) { screen = Screen.HOME }

    when {
        screen == Screen.SETTINGS && starter != null -> SettingsScreen(onBack = { screen = Screen.HOME })
        screen == Screen.ADD || starter == null -> AddScreen(
            canGoBack = starter != null,
            onBack = { screen = Screen.HOME },
            needPerms = needPerms,
            permsDenied = asked && !Ble.hasPermissions(ctx),
            openAppSettings = openAppSettings,
            onAdded = {
                screen = Screen.HOME
                LinkService.send(ctx, LinkService.ACTION_UI_ON)
            },
        )
        else -> HomeScreen(
            onSettings = { screen = Screen.SETTINGS },
            needPerms = needPerms,
        )
    }
}
