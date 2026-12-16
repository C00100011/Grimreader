package com.vdelaar.mylibby

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.vdelaar.mylibby.core.datastore.ThemeMode
import com.vdelaar.mylibby.ui.navigation.AppNavHost
import com.vdelaar.mylibby.ui.reader.readium.ReadiumFragmentFactory
import com.vdelaar.mylibby.ui.reader.readium.removeRestoredReadium
import com.vdelaar.mylibby.ui.theme.MyLibbyTheme

/** A book opened from outside the app ("Open with MyLibby"); the nav host opens it in the reader. */
object OpenRequests {
    val pending = kotlinx.coroutines.flow.MutableStateFlow<Long?>(null)
    /** The year of a recap opened from its notification. */
    val recap = kotlinx.coroutines.flow.MutableStateFlow<Int?>(null)
}

/** Screens that must not follow the device theme (onboarding is always light). */
object ThemeOverride {
    val forceLight = kotlinx.coroutines.flow.MutableStateFlow(false)
}

/** Hardware volume keys can turn pages; the reader registers a handler here. TODO: doesnt seem to be working */
object VolumeKeys {
    var handler: ((up: Boolean) -> Boolean)? = null
}

class MainActivity : androidx.fragment.app.FragmentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        val app = newBase.applicationContext as? MyLibbyApp
        val tag = runCatching { app?.container?.settings?.app?.value?.language }.getOrNull() ?: "system"
        super.attachBaseContext(com.vdelaar.mylibby.core.AppLanguage.wrap(newBase, tag))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Edge-to-edge without androidx.activity's enableEdgeToEdge(), which still calls the
        // setStatusBarColor/setNavigationBarColor/SHORT_EDGES APIs Play flags as deprecated.
        // Transparent bars and the cutout mode come from Theme.MyLibby.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Before super.onCreate, which restores an open Readium book's fragment and can't build it by itself.
        supportFragmentManager.fragmentFactory = ReadiumFragmentFactory()
        super.onCreate(savedInstanceState)
        supportFragmentManager.removeRestoredReadium()
        val container = (application as MyLibbyApp).container
        handleOpenIntent(intent)
        setContent {
            val app by container.settings.app.collectAsStateWithLifecycle()
            val forceLight by ThemeOverride.forceLight.collectAsStateWithLifecycle()
            val dark = when {
                forceLight || !app.onboardingDone -> false
                else -> app.themeMode.isDark(isSystemInDarkTheme())
            }
            androidx.compose.runtime.DisposableEffect(dark) {
                val controller = WindowInsetsControllerCompat(window, window.decorView)
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
                onDispose { }
            }
            LocalNetworkPrompt()
            MyLibbyTheme(darkTheme = dark, dynamicColor = app.dynamicColor) {
                AppNavHost()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        com.vdelaar.mylibby.core.network.LocalNetwork.uiVisible = true
    }

    override fun onPause() {
        com.vdelaar.mylibby.core.network.LocalNetwork.uiVisible = false
        super.onPause()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleOpenIntent(intent)
    }

    /** Imports a book file handed to us by another app and asks the UI to open it. */
    private fun handleOpenIntent(intent: android.content.Intent?) {
        // Single sign-on redirect from the browser.
        if (intent?.action == android.content.Intent.ACTION_VIEW && intent.data?.scheme == "grimmory") {
            val redirect = intent.data!!
            intent.action = null
            val container = (application as MyLibbyApp).container
            lifecycleScope.launch { container.auth.completeOidc(redirect) }
            return
        }
        intent?.getIntExtra(com.vdelaar.mylibby.notifications.Notifications.EXTRA_RECAP_YEAR, 0)?.takeIf { it > 0 }?.let { year ->
            intent.removeExtra(com.vdelaar.mylibby.notifications.Notifications.EXTRA_RECAP_YEAR)
            OpenRequests.recap.value = year
            return
        }
        val uri: android.net.Uri = when (intent?.action) {
            android.content.Intent.ACTION_VIEW -> intent.data
            android.content.Intent.ACTION_SEND -> androidx.core.content.IntentCompat.getParcelableExtra(intent, android.content.Intent.EXTRA_STREAM, android.net.Uri::class.java)
            else -> null
        } ?: return
        intent?.action = null // don't import again on configuration changes
        val container = (application as MyLibbyApp).container
        lifecycleScope.launch {
            runCatching { container.localBooks.import(uri) }
                .onSuccess { OpenRequests.pending.value = it.id }
                .onFailure {
                    android.widget.Toast.makeText(this@MainActivity, getString(R.string.import_failed, it.message ?: "?"), android.widget.Toast.LENGTH_LONG).show()
                }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val h = VolumeKeys.handler
        if (h != null && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (h(keyCode == KeyEvent.KEYCODE_VOLUME_UP)) return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (VolumeKeys.handler != null && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) return true
        return super.onKeyUp(keyCode, event)
    }
}

/** Shows the "Nearby devices" dialog when a request to a home-network server needs it (Android 17+). */
@androidx.compose.runtime.Composable
private fun LocalNetworkPrompt() {
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {
        com.vdelaar.mylibby.core.network.LocalNetwork.answered(it)
    }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        com.vdelaar.mylibby.core.network.LocalNetwork.asks.collect { launcher.launch(com.vdelaar.mylibby.core.network.LocalNetwork.PERMISSION) }
    }
}
