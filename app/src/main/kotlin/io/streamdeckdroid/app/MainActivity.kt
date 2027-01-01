package io.streamdeckdroid.app

import android.Manifest
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dagger.hilt.android.AndroidEntryPoint
import io.streamdeckdroid.accounts.AccountRepository
import io.streamdeckdroid.media.EngineState
import io.streamdeckdroid.media.Preset
import io.streamdeckdroid.media.StreamEngine
import io.streamdeckdroid.media.android.CaptureController
import io.streamdeckdroid.studio.ui.StudioScreen
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var session: AndroidSessionController
    @Inject lateinit var capture: CaptureController
    @Inject lateinit var accounts: AccountRepository
    @Inject lateinit var engine: StreamEngine

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val prefs = getSharedPreferences("ui", MODE_PRIVATE)
        setContent {
            MaterialTheme(colorScheme = GussColors) {
                Surface {
                    var onboarding by rememberSaveable { mutableStateOf(!prefs.getBoolean("onboarded", false)) }
                    var editingAccounts by rememberSaveable { mutableStateOf(false) }
                    val projection = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                        val data = result.data
                        if (result.resultCode == RESULT_OK && data != null) StreamingService.startScreen(this, data)
                    }
                    LaunchedEffect(Unit) {
                        session.screenRequests.collect {
                            projection.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
                        }
                    }
                    if (onboarding || editingAccounts) {
                        OnboardingScreen(accounts, requiredPermissions(), accountsOnly = !onboarding) { config ->
                            if (config == null) {
                                editingAccounts = false
                                return@OnboardingScreen
                            }
                            prefs.edit().putBoolean("onboarded", true)
                                .putInt("height", config.height).putInt("fps", config.fps).putInt("kbps", config.videoKbps)
                                .apply()
                            onboarding = false
                            startCameraIfAllowed()
                        }
                    } else {
                        val recommended = Preset.entries
                            .firstOrNull { it.config.height == prefs.getInt("height", 0) && it.config.fps == prefs.getInt("fps", 0) }
                        StudioScreen(
                            onManageAccounts = { editingAccounts = true },
                            recommended = recommended,
                            recommendedKbps = prefs.getInt("kbps", 0),
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        session.appVisible = true
        startCameraIfAllowed()
    }

    override fun onStop() {
        super.onStop()
        session.appVisible = false
        // Sin directo activo se libera la cámara al salir.
        if (!isChangingConfigurations && engine.status.value.state != EngineState.LIVE) capture.stopCamera()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        capture.updateRotation()
    }

    private fun startCameraIfAllowed() {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) capture.startCamera()
    }

    private fun requiredPermissions() = buildList {
        add(Manifest.permission.CAMERA)
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()
}
