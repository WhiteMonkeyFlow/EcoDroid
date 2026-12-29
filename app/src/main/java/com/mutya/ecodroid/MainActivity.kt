package com.mutya.ecodroid

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import com.mutya.ecodroid.ui.EcoDroidTheme
import com.mutya.ecodroid.ui.MainScreen

class MainActivity : ComponentActivity() {
    private val autoConnectTrigger = mutableIntStateOf(0)
    private val openSettingsOnLaunch = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            EcoDroidTheme {
                MainScreen(
                    autoConnectToken = autoConnectTrigger.intValue,
                    initialOpenSettings = openSettingsOnLaunch.value,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_AUTO_CONNECT, false) == true) {
            autoConnectTrigger.intValue += 1
            intent.removeExtra(EXTRA_AUTO_CONNECT)
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_SETTINGS, false) == true) {
            openSettingsOnLaunch.value = true
            intent.removeExtra(EXTRA_OPEN_SETTINGS)
        }
    }

    companion object {
        const val EXTRA_AUTO_CONNECT = "com.mutya.ecodroid.AUTO_CONNECT"
        const val EXTRA_OPEN_SETTINGS = "com.mutya.ecodroid.OPEN_SETTINGS"
    }
}
