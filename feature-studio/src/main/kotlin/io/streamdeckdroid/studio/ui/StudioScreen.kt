package io.streamdeckdroid.studio.ui

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.streamdeckdroid.accounts.Platform
import io.streamdeckdroid.chat.ChatChannel
import io.streamdeckdroid.chat.ChatChannels
import io.streamdeckdroid.chat.ChatMessage
import io.streamdeckdroid.chat.ConnectorState
import io.streamdeckdroid.chat.WebChatConfig
import io.streamdeckdroid.chat.WebSlot
import io.streamdeckdroid.chat.android.platformIcon
import io.streamdeckdroid.media.AudioSourceId
import io.streamdeckdroid.media.DefaultScenes
import io.streamdeckdroid.media.EngineState
import io.streamdeckdroid.media.LayerKind
import io.streamdeckdroid.media.Preset
import io.streamdeckdroid.media.TargetState
import io.streamdeckdroid.studio.StudioViewModel

private val TABS = listOf("Chat", "Chat web", "Alertas", "Cuentas", "Audio", "Ajustes")

@Composable
fun StudioScreen(
    onManageAccounts: () -> Unit,
    recommended: Preset? = null,
    recommendedKbps: Int = 0,
    vm: StudioViewModel = hiltViewModel(),
) {
    LaunchedEffect(recommended, recommendedKbps) {
        if (recommended != null && recommendedKbps > 0) vm.suggestPreset(recommended, recommendedKbps)
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    // movableContentOf conserva la misma superficie al girar el teléfono.
    val preview = remember(vm) { movableContentOf<Modifier> { Preview(vm, it) } }

    val panel: @Composable ColumnScope.() -> Unit = {
        ScrollableTabRow(selectedTabIndex = tab, edgePadding = 0.dp) {
            TABS.forEachIndexed { i, title -> Tab(tab == i, onClick = { tab = i }, text = { Text(title, maxLines = 1) }) }
        }
        val body = Modifier.weight(1f).fillMaxWidth().padding(8.dp)
        when (tab) {
            0 -> ChatPanel(vm, body)
            1 -> Scrolling(body) { WebOverlayPanel(vm, WebSlot.CHAT) }
            2 -> key(WebSlot.ALERTS) { Scrolling(body) { WebOverlayPanel(vm, WebSlot.ALERTS) } }
            3 -> Scrolling(body) { AccountsPanel(vm, onManageAccounts) }
            4 -> Scrolling(body) { AudioPanel(vm) }
            else -> Scrolling(body) { SettingsPanel(vm) }
        }
    }

    val state by vm.ui.collectAsStateWithLifecycle()
    val vertical = state.prefs.vertical

    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        if (maxWidth > maxHeight) {
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1.7f).fillMaxHeight().padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        preview(if (vertical) Modifier.aspectRatio(9f / 16f, matchHeightConstraintsFirst = true) else Modifier.aspectRatio(16f / 9f))
                    }
                    Controls(vm)
                }
                Column(Modifier.weight(1f).fillMaxHeight(), content = panel)
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (vertical) {
                        Box(Modifier.fillMaxWidth().height(300.dp), contentAlignment = Alignment.Center) {
                            preview(Modifier.aspectRatio(9f / 16f, matchHeightConstraintsFirst = true))
                        }
                    } else {
                        preview(Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                    }
                    Controls(vm)
                }
                panel()
            }
        }
    }
}

/** Escenas, captura y botón de transmisión: siempre visibles. */
@Composable
private fun Controls(vm: StudioViewModel) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val status by vm.engineStatus.collectAsStateWithLifecycle()
    val targets by vm.targets.collectAsStateWithLifecycle()
    val screenActive by vm.screenActive.collectAsStateWithLifecycle()
    val screenError by vm.screenError.collectAsStateWithLifecycle()
    val floating by vm.controlsVisible.collectAsStateWithLifecycle()
    val live = status.state == EngineState.LIVE || status.state == EngineState.STARTING

    ChipRow {
        Text("Vista:", style = MaterialTheme.typography.labelMedium)
        FilterChip(!ui.prefs.vertical, { vm.setVertical(false) }, { Text("Horizontal 16:9") })
        FilterChip(ui.prefs.vertical, { vm.setVertical(true) }, { Text("Vertical 9:16") })
    }
    ChipRow {
        DefaultScenes.all.forEach { scene ->
            FilterChip(ui.scene.id == scene.id, { vm.selectScene(scene) }, { Text(scene.name) })
        }
    }
    val dropped = targets.values.sumOf { it.droppedPackets }
    Text(
        "${status.effectiveFps} FPS · ${status.effectiveKbps} kbps · perdidos $dropped · ${thermalLabel(status.thermalStatus)}",
        style = MaterialTheme.typography.labelMedium,
    )
    (screenError ?: status.error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(
            onClick = { vm.toggleLive(live) },
            modifier = Modifier.weight(1f).height(56.dp),
            colors = ButtonDefaults.buttonColors(containerColor = if (live) Color(0xFFB3261E) else MaterialTheme.colorScheme.primary),
        ) { Text(if (live) "DETENER" else "TRANSMITIR", style = MaterialTheme.typography.titleLarge) }
        if (status.state == EngineState.LIVE) {
            FilledTonalButton(onClick = { vm.setPaused(!status.paused) }) { Text(if (status.paused) "Reanudar" else "Pausar") }
        }
        FilledTonalButton(onClick = { if (screenActive) vm.stopScreen() else vm.requestScreen() }) {
            Text(if (screenActive) "Quitar pantalla" else "Capturar pantalla")
        }
    }
    FilterChip(floating, { vm.setControls(!floating) }, { Text("Botón flotante") })
}

@Composable
private fun WebOverlayPanel(vm: StudioViewModel, slot: WebSlot) {
    val alerts = slot == WebSlot.ALERTS
    val ui by vm.ui.collectAsStateWithLifecycle()
    val web = ui.prefs.web(slot)
    var url by rememberSaveable { mutableStateOf(web.url) }
    val valid = WebChatConfig.isValidUrl(url.trim())

    Text(
        if (alerts) "Alertas de seguidores y donaciones: pega el enlace de tu overlay de StreamElements o Streamlabs, el mismo que usarías en OBS. No lo compartas: es privado."
        else "Pega el enlace de tu chat, igual que en una fuente de navegador de OBS.",
        style = MaterialTheme.typography.labelMedium,
    )
    OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Enlace (https://… o local)") })
    if (url.isNotBlank() && !valid) Text("Enlace no válido: usa https://, o http:// solo para direcciones de tu red.", color = MaterialTheme.colorScheme.error)
    if ("127.0.0.1" in url || "localhost" in url) {
        Text("127.0.0.1 es este mismo teléfono. Si el chat corre en tu PC, cambia ese número por la IP de la PC.", style = MaterialTheme.typography.labelSmall)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { vm.setWebOverlay(slot, web.copy(url = url.trim())) }, enabled = valid && url.trim() != web.url) { Text("Guardar enlace") }
        TextButton(onClick = { vm.reloadWebOverlay(slot) }, enabled = web.active) { Text("Recargar") }
    }
    val saved = WebChatConfig.isValidUrl(web.url)
    ChipRow {
        FilterChip(web.floating, { vm.setWebOverlay(slot, web.copy(floating = !web.floating)) }, { Text("Ventana flotante") }, enabled = saved)
        FilterChip(web.inStream, { vm.setWebOverlay(slot, web.copy(inStream = !web.inStream)) }, { Text("Mostrar en el directo") }, enabled = saved)
    }
    Text(
        "La primera vez, Android pide el permiso «mostrar sobre otras apps»; actívalo y vuelve a tocar el botón. " +
            "Si capturas la pantalla, usa solo una de las dos opciones para que no salga doble.",
        style = MaterialTheme.typography.labelSmall,
    )
    Text("Tamaño")
    Slider(web.size, { vm.setWebOverlay(slot, web.copy(size = it)) }, valueRange = 0.25f..0.9f)
    Text("Letra: ${web.textZoom} %")
    Slider(web.textZoom.toFloat(), { vm.setWebOverlay(slot, web.copy(textZoom = it.toInt())) }, valueRange = 60f..250f)
    Text(if (web.background < 0.02f) "Fondo: transparente" else "Fondo: ${(web.background * 100).toInt()} %")
    Slider(web.background, { vm.setWebOverlay(slot, web.copy(background = it)) })
    Text("Posición en el directo")
    if (alerts) {
        ChipRow {
            FilterChip(!web.middle && !web.bottom, { vm.setWebOverlay(slot, web.copy(middle = false, bottom = false)) }, { Text("Arriba") })
            FilterChip(web.middle, { vm.setWebOverlay(slot, web.copy(middle = true)) }, { Text("Centro") })
            FilterChip(!web.middle && web.bottom, { vm.setWebOverlay(slot, web.copy(middle = false, bottom = true)) }, { Text("Abajo") })
        }
    } else {
        ChipRow {
            FilterChip(!web.right && !web.bottom, { vm.setWebOverlay(slot, web.copy(right = false, bottom = false)) }, { Text("Arriba izq.") })
            FilterChip(web.right && !web.bottom, { vm.setWebOverlay(slot, web.copy(right = true, bottom = false)) }, { Text("Arriba der.") })
            FilterChip(!web.right && web.bottom, { vm.setWebOverlay(slot, web.copy(right = false, bottom = true)) }, { Text("Abajo izq.") })
            FilterChip(web.right && web.bottom, { vm.setWebOverlay(slot, web.copy(right = true, bottom = true)) }, { Text("Abajo der.") })
        }
    }
}

@Composable
private fun AccountsPanel(vm: StudioViewModel, onManageAccounts: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val status by vm.engineStatus.collectAsStateWithLifecycle()
    val targets by vm.targets.collectAsStateWithLifecycle()
    val destinations by vm.destinations.collectAsStateWithLifecycle()
    val live = status.state == EngineState.LIVE || status.state == EngineState.STARTING

    Text("Marca a dónde transmitir y el formato de cada cuenta. Puedes tener unas en horizontal y otras en vertical a la vez.", style = MaterialTheme.typography.labelMedium)
    destinations.forEach { d ->
        val target = targets[d.id]
        ChipRow {
            platformIcon(d.platform)?.let { Image(painterResource(it), contentDescription = d.platform.label, Modifier.size(24.dp)) }
            FilterChip(d.enabled, { vm.toggleDestination(d) }, { Text(d.name) }, enabled = status.state != EngineState.STARTING)
            FilterChip(d.vertical, { vm.setDestinationVertical(d, !d.vertical) }, { Text(if (d.vertical) "Vertical" else "Horizontal") }, enabled = !live)
            target?.let { Text("${stateLabel(it.state)} · ${it.sentBytes / 1_000_000} MB") }
        }
        target?.detail?.let { Text(spanishError(it), color = MaterialTheme.colorScheme.error) }
    }
    TextButton(onClick = onManageAccounts, enabled = !live) { Text("Agregar o borrar cuentas") }
    Text("Calidad")
    ChipRow {
        Preset.entries.forEach { p -> FilterChip(ui.preset == p, { vm.selectPreset(p) }, { Text(p.label) }, enabled = !live) }
    }
}

@Composable
private fun AudioPanel(vm: StudioViewModel) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val levels by vm.levels.collectAsStateWithLifecycle()
    val audio = ui.audio
    Text("Micrófono")
    LinearProgressIndicator(progress = { levels[AudioSourceId.MIC] ?: 0f }, modifier = Modifier.fillMaxWidth())
    Slider(audio.micGain, { vm.updateAudio(audio.copy(micGain = it)) }, valueRange = 0f..2f)
    Text("Sonido del juego")
    LinearProgressIndicator(progress = { levels[AudioSourceId.INTERNAL] ?: 0f }, modifier = Modifier.fillMaxWidth())
    Slider(audio.internalGain, { vm.updateAudio(audio.copy(internalGain = it)) }, valueRange = 0f..2f)
    ChipRow {
        FilterChip(audio.micMuted, { vm.updateAudio(audio.copy(micMuted = !audio.micMuted)) }, { Text("Silenciar micrófono") })
        FilterChip(audio.internalMuted, { vm.updateAudio(audio.copy(internalMuted = !audio.internalMuted)) }, { Text("Silenciar juego") })
    }
    ChipRow {
        FilterChip(audio.noiseSuppression, { vm.updateAudio(audio.copy(noiseSuppression = !audio.noiseSuppression)) }, { Text("Quitar ruido") })
        FilterChip(audio.monitor, { vm.updateAudio(audio.copy(monitor = !audio.monitor)) }, { Text("Escucharme (audífonos)") })
    }
}

@Composable
private fun SettingsPanel(vm: StudioViewModel) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val prefs = ui.prefs
    val style = prefs.overlay
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { vm.setStartImage(it.toString()) }
    }

    Text("Chat en pantalla", style = MaterialTheme.typography.titleMedium)
    ChipRow {
        FilterChip(ui.bubble, { vm.setBubble(!ui.bubble) }, { Text("Burbuja flotante") })
        FilterChip(prefs.burnIn, { vm.setBurnIn(!prefs.burnIn) }, { Text("Chat dentro del directo") })
        FilterChip(style.darkTheme, { vm.setOverlayStyle(style.copy(darkTheme = !style.darkTheme)) }, { Text("Oscuro") })
    }
    Text(if (style.opacity < 0.02f) "Fondo: transparente" else "Fondo: ${(style.opacity * 100).toInt()} %")
    Slider(style.opacity, { vm.setOverlayStyle(style.copy(opacity = it)) })
    Text("Tamaño de letra: ${style.textSize.toInt()}")
    Slider(style.textSize, { vm.setOverlayStyle(style.copy(textSize = it)) }, valueRange = 10f..24f)
    val seconds = style.autoHideMs / 1000
    Text(if (seconds == 0L) "Los mensajes no se borran" else "Cada mensaje dura $seconds segundos")
    Slider(seconds.toFloat(), { vm.setOverlayStyle(style.copy(autoHideMs = it.toLong() * 1000)) }, valueRange = 0f..60f)

    Text("Cámara", style = MaterialTheme.typography.titleMedium)
    Text("En la escena Juego + cámara, arrástrala con el dedo sobre la vista previa.", style = MaterialTheme.typography.labelMedium)
    Text("Tamaño de la cámara")
    Slider(prefs.cameraSize, vm::setCameraSize, valueRange = 0.15f..0.5f)
    TextButton(onClick = vm::switchCamera) { Text("Cambiar cámara frontal / trasera") }
    TextButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
        Text("Cambiar imagen de «Comenzamos»")
    }

    Text("Chat de Kick", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(
        prefs.kickChatroom, vm::setKickChatroom, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("ID de sala (solo si no conecta)") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
    TextButton(onClick = vm::reconnectChat) { Text("Reconectar chat") }
}

@Composable
private fun Scrolling(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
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
    val ui by vm.ui.collectAsStateWithLifecycle()
    val movable = ui.scene.layers.any { it.kind == LayerKind.CAMERA && it.width < 1f }
    Box(modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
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
        if (movable) {
            Box(
                Modifier.fillMaxSize().pointerInput(vm) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        vm.moveCamera(drag.x / size.width, drag.y / size.height)
                    }
                },
            )
        }
    }
}

@Composable
private fun ChatPanel(vm: StudioViewModel, modifier: Modifier) {
    val messages by vm.messages.collectAsStateWithLifecycle()
    val status by vm.chatStatus.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    LaunchedEffect(messages.lastOrNull()?.id) { if (messages.isNotEmpty()) list.scrollToItem(messages.lastIndex) }

    var editing by rememberSaveable { mutableStateOf(false) }

    Column(modifier) {
        TextButton(onClick = { editing = !editing }) { Text(if (editing) "Volver al chat" else "＋ Canales del chat") }
        if (editing) {
            Scrolling(Modifier.weight(1f).fillMaxWidth()) { ChannelsPanel(vm) }
        } else {
            status.filterValues { it != ConnectorState.CONNECTED }.forEach { (name, state) ->
                val retry = state == ConnectorState.RETRYING
                Text(
                    "$name: ${if (retry) "sin conexión, reintentando" else "conectando…"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (retry) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (messages.isEmpty()) Text("Aquí salen los mensajes de tus canales.", style = MaterialTheme.typography.labelMedium)
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list) {
                items(messages, key = { "${it.platform}:${it.id}" }) { ChatLine(it) }
            }
        }
    }
}

@Composable
private fun ChannelsPanel(vm: StudioViewModel) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    var platform by rememberSaveable { mutableStateOf(Platform.TWITCH) }
    var target by rememberSaveable { mutableStateOf("") }
    var room by rememberSaveable { mutableStateOf("") }
    val youTube = platform == Platform.YOUTUBE
    val tikTok = platform == Platform.TIKTOK

    Text("Tus cuentas de Twitch y Kick ya se leen solas. Agrega aquí otros canales.", style = MaterialTheme.typography.labelMedium)
    ui.prefs.channels.forEach { channel ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            platformIcon(channel.platform)?.let { Image(painterResource(it), contentDescription = channel.platform.label, Modifier.size(20.dp)) }
            Text(channel.target, Modifier.weight(1f), maxLines = 1)
            TextButton(onClick = { vm.removeChannel(channel) }) { Text("Quitar") }
        }
    }
    ChipRow {
        listOf(Platform.TWITCH, Platform.KICK, Platform.YOUTUBE, Platform.TIKTOK).forEach { p ->
            FilterChip(platform == p, { platform = p }, { Text(p.label) })
        }
    }
    if (tikTok) {
        Text("TikTok no ofrece una forma oficial de leer su chat, así que esta app todavía no puede mostrarlo.")
        return
    }
    OutlinedTextField(
        target, { target = it }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(if (youTube) "Enlace del directo" else "Usuario del canal") },
    )
    if (platform == Platform.KICK) {
        OutlinedTextField(
            room, { room = it.filter(Char::isDigit) }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("ID de sala (si no conecta)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
    }
    if (youTube) {
        OutlinedTextField(
            ui.prefs.youTubeKey, vm::setYouTubeKey, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Clave de API de YouTube") },
            visualTransformation = PasswordVisualTransformation(),
        )
    }
    val valid = target.isNotBlank() &&
        (!youTube || (ChatChannels.youTubeVideoId(target) != null && ui.prefs.youTubeKey.isNotBlank()))
    Button(
        onClick = {
            vm.addChannel(ChatChannel(platform, target.trim(), if (platform == Platform.KICK) room else ""))
            target = ""
            room = ""
        },
        enabled = valid,
    ) { Text("Agregar canal") }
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

/** La librería de transmisión informa en inglés; se traducen los casos comunes. */
private fun spanishError(reason: String): String {
    val r = reason.lowercase()
    return when {
        "clave rechazada" in r || "auth" in r || "publish" in r -> "El servidor rechazó la clave. Revísala."
        "timed out" in r || "timeout" in r -> "El servidor no respondió. Revisa tu internet y la URL."
        "resolve host" in r || "unknownhost" in r -> "No se encontró el servidor. Revisa la URL."
        "desconectado" in r || "broken pipe" in r || "reset" in r -> "Se cortó la conexión."
        else -> "No se pudo conectar. Detalle: $reason"
    }
}

private fun thermalLabel(status: Int) = when {
    status <= 0 -> "temperatura normal"
    status == 1 -> "tibio"
    status == 2 -> "caliente"
    else -> "sobrecalentado"
}
