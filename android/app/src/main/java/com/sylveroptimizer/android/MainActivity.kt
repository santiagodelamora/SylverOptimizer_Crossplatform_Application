package com.sylveroptimizer.android

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.sylveroptimizer.android.services.AppSettingsService
import com.sylveroptimizer.android.services.OptimizerService
import com.sylveroptimizer.android.services.SystemMonitorService
import com.sylveroptimizer.android.ui.SylverOptimizerScreen
import com.sylveroptimizer.android.ui.SylverOptimizerViewModel

class MainActivity : ComponentActivity() {

    // El ViewModel conserva el estado (registro, contadores, historiales) mientras la actividad vive
    private val viewModel: SylverOptimizerViewModel by viewModels {
        viewModelFactory {
            initializer {
                SylverOptimizerViewModel(
                    settingsStore = AppSettingsService(applicationContext),
                    monitor = SystemMonitorService(applicationContext),
                    optimizer = OptimizerService(applicationContext)
                )
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            SylverOptimizerScreen(
                viewModel = viewModel,
                lifecycle = lifecycle,
                onThemeChanged = { theme ->
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                        @Suppress("DEPRECATION")
                        window.statusBarColor = theme.windowBg.toArgb()
                        @Suppress("DEPRECATION")
                        window.navigationBarColor = theme.windowBg.toArgb()
                    }
                    val isLightTheme = theme.id.equals("NordicLight", ignoreCase = true) ||
                        theme.id.equals("LightGray", ignoreCase = true)
                    val controller = WindowCompat.getInsetsController(window, window.decorView)
                    controller.isAppearanceLightStatusBars = isLightTheme
                    controller.isAppearanceLightNavigationBars = isLightTheme
                }
            )
        }
    }
}
