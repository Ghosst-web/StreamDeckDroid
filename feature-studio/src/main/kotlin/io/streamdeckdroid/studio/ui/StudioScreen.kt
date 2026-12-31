package io.streamdeckdroid.studio.ui

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalButton
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import io.streamdeckdroid.chat.android.platformIcon
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.streamdeckdroid.chat.ChatMessage
import io.streamdeckdroid.media.AudioSourceId
import io.streamdeckdroid.media.DefaultScenes
import io.streamdeckdroid.media.EngineState
import io.streamdeckdroid.media.Preset
import io.streamdeckdroid.media.TargetState
import io.streamdeckdroid.studio.StudioViewModel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StudioScreen(
    onManageAccounts: () -> Unit,
    recommended: Preset? = null,
    recommendedKbps: Int = 0,
    vm: StudioViewModel = hiltViewModel(),
) {
    LaunchedEffect(recommended, recommendedKbps) {
        if (recommended != null && recommendedKbps > 0) vm.selectPreset(recommended, recommendedKbps)
    }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val status by vm.engineStatus.collectAsStateWithLifecycle()
    val targets by vm.targets.collectAsStateWithLifecycle()
    val destinations by vm.destinations.collectAsStateWithLifecycle()
    val screenActive by vm.screenActive.collectAsStateWithLifecycle()
    val screenError by vm.screenError.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { vm.setStartImage(it.toString()) }
    }
    val live = status.state == EngineState.LIVE || status.state == EngineState.STARTING

    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val wide = maxWidth > maxHeight
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(8.dp)) {
                Preview(vm, Modifier.fillMaxWidth().aspectRatio(16f / 9f))

                // Estado de red y temperatura
                val dropped = targets.values.sumOf { it.droppedPackets }
                Text("${status.effectiveFps} fps · ${status.effectiveKbps} kbps · drops $dropped · ${thermalLabel(status.thermalStatus)}")
                targets.values.forEach { t ->
                    Text("${t.name}: ${stateLabel(t.state)} · ${t.sentBytes / 1_000_000} MB")
                    t.detail?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
                status.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

                Text("Escenas", style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DefaultScenes.all.forEach { scene ->
                        FilterChip(ui.scene.id == scene.id, { vm.selectScene(scene) }, { Text(scene.name) })
                    }
                }

                Button(
                    onClick = { vm.toggleLive(live) },
                    modifier = Modifier.fillMaxWidth().height(72.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = if (live) Color(0xFFB3261E) else MaterialTheme.colorScheme.primary),
                ) { Text(if (live) "DETENER" else "GO LIVE", style = MaterialTheme.typography.headlineMedium) }

                ChipRow {
                    FilledTonalButton(onClick = { if (screenActive) vm.stopScreen() else vm.requestScreen() }) {
                        Text(if (screenActive) "Dejar de capturar" else "Capturar pantalla")
                    }
                    TextButton(onClick = vm::switchCamera) { Text("Girar cámara") }
                    TextButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                        Text("Cambiar imagen")
                    }
                }
                screenError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                ChipRow {
                    Preset.entries.forEach { p ->
                        FilterChip(ui.preset == p, { vm.selectPreset(p) }, { Text(p.label) }, enabled = !live)
                    }
                }
                ChipRow {
                    destinations.forEach { d ->
                        FilterChip(d.enabled, { vm.toggleDestination(d) }, { Text(d.name) }, enabled = !live)
                    }
                    TextButton(onClick = onManageAccounts) { Text("Cuentas") }
                }

                AudioControls(vm)

                ChipRow {
                    FilterChip(ui.burnIn, { vm.setBurnIn(!ui.burnIn) }, { Text("Chat en el directo") })
                    FilterChip(ui.bubble, { vm.setBubble(!ui.bubble) }, { Text("Burbuja") })
                    FilterChip(ui.chatOpen, vm::toggleChat, { Text("Bandeja") })
                }
                if (ui.burnIn) {
                    Text("Opacidad del chat")
                    Slider(ui.overlay.opacity, { vm.setOverlayStyle(ui.overlay.copy(opacity = it)) })
                    ChipRow {
                        FilterChip(ui.overlay.darkTheme, { vm.setOverlayStyle(ui.overlay.copy(darkTheme = !ui.overlay.darkTheme)) }, { Text("Tema oscuro") })
                        FilterChip(ui.overlay.autoHideMs > 0, {
                            vm.setOverlayStyle(ui.overlay.copy(autoHideMs = if (ui.overlay.autoHideMs > 0) 0 else 15_000))
                        }, { Text("Auto-ocultar") })
                    }
                }
                // En vertical la bandeja va debajo; en horizontal, lateral.
                if (ui.chatOpen && !wide) ChatDock(vm, Modifier.fillMaxWidth().height(320.dp))
            }
            if (ui.chatOpen && wide) ResizableDock(vm)
        }
    }
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

@Composable
private fun Preview(vm: StudioViewModel, modifier: Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            SurfaceView(context).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) = vm.setPreview(holder.surface)
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                    override fun surfaceDestroyed(holder: SurfaceHolder) = vm.setPreview(null)
                })
            }
        },
    )
}

@Composable
private fun AudioControls(vm: StudioViewModel) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val levels by vm.levels.collectAsStateWithLifecycle() // recompone solo esta sección
    val audio = ui.audio
    Text("Micrófono")
    LinearProgressIndicator(progress = { levels[AudioSourceId.MIC] ?: 0f }, modifier = Modifier.fillMaxWidth())
    Slider(audio.micGain, { vm.updateAudio(audio.copy(micGain = it)) }, valueRange = 0f..2f)
    Text("Audio interno")
    LinearProgressIndicator(progress = { levels[AudioSourceId.INTERNAL] ?: 0f }, modifier = Modifier.fillMaxWidth())
    Slider(audio.internalGain, { vm.updateAudio(audio.copy(internalGain = it)) }, valueRange = 0f..2f)
    ChipRow {
        FilterChip(audio.micMuted, { vm.updateAudio(audio.copy(micMuted = !audio.micMuted)) }, { Text("Silenciar micro") })
        FilterChip(audio.internalMuted, { vm.updateAudio(audio.copy(internalMuted = !audio.internalMuted)) }, { Text("Silenciar juego") })
        FilterChip(audio.noiseSuppression, { vm.updateAudio(audio.copy(noiseSuppression = !audio.noiseSuppression)) }, { Text("Supresión") })
        FilterChip(audio.monitor, { vm.updateAudio(audio.copy(monitor = !audio.monitor)) }, { Text("Monitor (auriculares)") })
    }
}

/** Panel lateral cuyo ancho se arrastra desde el asa izquierda. */
@Composable
private fun ResizableDock(vm: StudioViewModel) {
    var width by remember { mutableFloatStateOf(300f) }
    val density = LocalDensity.current.density
    Box(
        Modifier.width(12.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant)
            .pointerInput(density) {
                detectHorizontalDragGestures { _, delta -> width = (width - delta / density).coerceIn(200f, 480f) }
            },
    )
    ChatDock(vm, Modifier.width(width.dp).fillMaxHeight())
}

@Composable
private fun ChatDock(vm: StudioViewModel, modifier: Modifier) {
    val messages by vm.messages.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    var draft by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(messages.lastOrNull()?.id) { if (messages.isNotEmpty()) list.scrollToItem(messages.lastIndex) }

    Surface(modifier, tonalElevation = 2.dp) {
        Column(Modifier.padding(8.dp)) {
            if (messages.isEmpty()) Text("Aquí sale el chat (por ahora solo Twitch).", style = MaterialTheme.typography.labelMedium)
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list) {
                items(messages, key = { "${it.platform}:${it.id}" }) { ChatLine(it) }
            }
            ui.notice?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(draft, { draft = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text("Responder") })
                TextButton(onClick = { vm.sendChat(draft); draft = "" }, enabled = draft.isNotBlank()) { Text("Enviar") }
            }
        }
    }
}

@Composable
private fun ChatLine(m: ChatMessage) {
    Row(Modifier.padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        platformIcon(m.platform)?.let { Image(painterResource(it), contentDescription = m.platform.label, Modifier.size(20.dp)) }
        Text(
            buildAnnotatedString {
                withStyle(SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)) { append(m.author) }
                append("  ")
                append(m.text)
            },
        )
    }
}

private fun stateLabel(state: TargetState) = when (state) {
    TargetState.CONNECTING -> "conectando"
    TargetState.LIVE -> "EN VIVO"
    TargetState.RETRYING -> "reintentando"
    TargetState.FAILED -> "falló"
}

private fun thermalLabel(status: Int) = when {
    status <= 0 -> "temp. normal"
    status == 1 -> "tibio"
    status == 2 -> "caliente"
    else -> "sobrecalentado"
}
