package com.pycher

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pycher.data.settings.Settings
import com.pycher.ui.navigation.PycherApp
import com.pycher.ui.theme.PycherTheme

// FragmentActivity (extends ComponentActivity, so Compose setContent still works) — required by BiometricPrompt.
class MainActivity : FragmentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val settingsFlow = (application as PycherApplication).container.settings.settings

        setContent {
            val settings by settingsFlow.collectAsStateWithLifecycle(initialValue = Settings())
            PycherTheme(themeMode = settings.themeMode) {
                PycherApp()
            }
        }
    }
}
