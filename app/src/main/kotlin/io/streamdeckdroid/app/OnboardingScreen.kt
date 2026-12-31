package io.streamdeckdroid.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.streamdeckdroid.accounts.AccountRepository
import io.streamdeckdroid.accounts.Destination
import io.streamdeckdroid.accounts.Platform
import io.streamdeckdroid.accounts.PlatformAdapters
import io.streamdeckdroid.media.PresetSelector
import io.streamdeckdroid.media.StreamConfig
import io.streamdeckdroid.media.android.MediaCodecEncoderPipeline
import java.util.UUID
import kotlinx.coroutines.launch

/** Permisos -> destino -> bitrate. */
@Composable
fun OnboardingScreen(accounts: AccountRepository, permissions: Array<String>, onDone: (StreamConfig) -> Unit) {
    var step by remember { mutableIntStateOf(1) }
    val destinations by accounts.destinations.collectAsState()
    LaunchedEffect(Unit) { accounts.load() }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Paso $step de 3", style = MaterialTheme.typography.labelLarge)
        when (step) {
            1 -> {
                val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { step = 2 }
                Text("Permisos", style = MaterialTheme.typography.headlineSmall)
                Text("Cámara y micrófono para emitir; notificaciones para controlar el directo. La captura de pantalla se pide cada vez.")
                Button(onClick = { launcher.launch(permissions) }, Modifier.fillMaxWidth()) { Text("Conceder") }
            }
            2 -> {
                AccountForm(accounts, destinations)
                Button(onClick = { step = 3 }, Modifier.fillMaxWidth(), enabled = destinations.isNotEmpty()) { Text("Continuar") }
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

@Composable
private fun AccountForm(accounts: AccountRepository, destinations: List<Destination>) {
    val scope = rememberCoroutineScope()
    var platform by remember { mutableStateOf(Platform.TWITCH) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf(PlatformAdapters.of(Platform.TWITCH).defaultServerUrl.orEmpty()) }
    var key by remember { mutableStateOf("") } // no usar rememberSaveable: no persistir la clave en claro
    var error by remember { mutableStateOf<String?>(null) }

    Text("Destinos", style = MaterialTheme.typography.headlineSmall)
    destinations.forEach { d ->
        Row {
            Text("${d.name} (${d.platform.label})", Modifier.weight(1f))
            TextButton(onClick = { scope.launch { accounts.delete(d.id) } }) { Text("Borrar") }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Platform.entries.forEach { p ->
            FilterChip(platform == p, { platform = p; url = PlatformAdapters.of(p).defaultServerUrl.orEmpty() }, { Text(p.label) })
        }
    }
    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(if (platform == Platform.TWITCH) "Nombre del canal" else "Nombre") })
    OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text("Servidor (rtmp, rtmps, srt)") })
    OutlinedTextField(
        key, { key = it }, Modifier.fillMaxWidth(), label = { Text("Clave de emisión") },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    TextButton(onClick = {
        scope.launch {
            try {
                accounts.save(Destination(UUID.randomUUID().toString(), name.trim(), platform, url.trim(), key.trim()))
                name = ""; key = ""; error = null
            } catch (e: IllegalArgumentException) {
                error = e.message
            }
        }
    }) { Text("Guardar destino") }
}
