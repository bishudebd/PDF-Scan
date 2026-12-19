package com.example

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.navigation.PdfScanNavHost
import com.example.ui.theme.PdfScanTheme
import com.example.ui.viewmodel.MainViewModel
import com.example.ui.viewmodel.SettingsViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val container = (application as PdfScanApplication).container

        setContent {
            val mainViewModel: MainViewModel = viewModel(factory = MainViewModel.factory(container))
            val settingsViewModel: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(container))
            val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
            val darkTheme = settings.darkThemeEnabled

            // Keep status & navigation bar icon contrast synced with the in-app theme on
            // Android 15, Android 16, and older supported versions using transparent bars.
            DisposableEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = if (darkTheme) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                    navigationBarStyle = if (darkTheme) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    }
                )
                onDispose {}
            }

            PdfScanTheme(darkTheme = darkTheme) {
                PdfScanNavHost(
                    container = container,
                    mainViewModel = mainViewModel,
                    settingsViewModel = settingsViewModel
                )
            }
        }
    }
}
