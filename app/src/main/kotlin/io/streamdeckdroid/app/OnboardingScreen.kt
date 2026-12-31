package io.streamdeckdroid.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.streamdeckdroid.accounts.AccountRepository
import io.streamdeckdroid.accounts.PlatformAdapters
import io.streamdeckdroid.media.PresetSelector
import io.streamdeckdroid.media.StreamConfig
import io.streamdeckdroid.media.android.MediaCodecEncoderPipeline

/** Permisos -> destino -> bitrate. */
@Composable
fun OnboardingScreen(accounts: AccountRepository, permissions: Array<String>, accountsOnly: Boolean, onDone: (StreamConfig?) -> Unit) {
    var step by remember { mutableIntStateOf(if (accountsOnly) 2 else 1) }
    val destinations by accounts.destinations.collectAsState()
    LaunchedEffect(Unit) { accounts.load() }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!accountsOnly) Text("Paso $step de 3", style = MaterialTheme.typography.labelLarge)
        when (step) {
            1 -> {
                val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { step = 2 }
                Text("Permisos", style = MaterialTheme.typography.headlineSmall)
                Text("Cámara y micrófono para emitir; notificaciones para controlar el directo. La captura de pantalla se pide cada vez.")
                Button(onClick = { launcher.launch(permissions) }, Modifier.fillMaxWidth()) { Text("Conceder") }
            }
            2 -> {
                AccountsForm(accounts, destinations)
                Button(
                    onClick = { if (accountsOnly) onDone(null) else step = 3 },
                    Modifier.fillMaxWidth(),
                    enabled = accountsOnly || destinations.isNotEmpty(),
                ) { Text(if (accountsOnly) "Volver al estudio" else "Continuar") }
            }
            else -> {
                var upload by remember { mutableFloatStateOf(8f) }
                val targets = destinations.count { it.enabled }.coerceAtLeast(1)
                val cap = destinations.filter { it.enabled }.minOfOrNull { PlatformAdapters.of(it.platform).maxVideoKbps } ?: Int.MAX_VALUE
                val config = PresetSelector.select(
                    (upload * 1000).toInt(), targets,
                    MediaCodecEncoderPipeline.supports(1920, 1080, 30),
                    MediaCodecEncoderPipeline.supports(1920, 1080, 60),
                    cap,
                )
                Text("Bitrate", style = MaterialTheme.typography.headlineSmall)
                Text("Mide tu subida con un test de velocidad e indícala. (La medición automática está en el roadmap.)")
                Text("Subida: ${upload.toInt()} Mbps · $targets destino(s)")
                Slider(upload, { upload = it }, valueRange = 2f..50f)
                Text("Recomendado: ${config.height}p${config.fps} a ${config.videoKbps} kbps")
                if (BuildConfig.SIMULATED_TRANSPORT) Text("Esta compilación usa transporte SIMULADO: no se emite nada.", color = MaterialTheme.colorScheme.error)
                Button(onClick = { onDone(config) }, Modifier.fillMaxWidth()) { Text("Ir al estudio") }
            }
        }
    }
}
