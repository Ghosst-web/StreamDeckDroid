package io.streamdeckdroid.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.streamdeckdroid.accounts.AccountRepository
import io.streamdeckdroid.accounts.Destination
import io.streamdeckdroid.accounts.Platform
import io.streamdeckdroid.accounts.PlatformAdapters
import io.streamdeckdroid.chat.android.platformIcon
import java.util.UUID
import kotlinx.coroutines.launch

/** Borrador de una plataforma. Solo en memoria: la clave no se persiste en claro. */
private data class Draft(val name: String = "", val server: String = "", val key: String = "", val vertical: Boolean? = null) {
    val empty get() = name.isBlank() && key.isBlank() && server.isBlank()
}

/** Todas las plataformas en una pantalla; se guardan de una sola vez. */
@Composable
fun AccountsForm(accounts: AccountRepository, destinations: List<Destination>) {
    val scope = rememberCoroutineScope()
    val drafts = remember { mutableStateMapOf<Platform, Draft>() }
    val open = remember { mutableStateMapOf<Platform, Boolean>() }
    var message by remember { mutableStateOf<String?>(null) }

    Text("Mis cuentas", style = MaterialTheme.typography.headlineSmall)
    Text("Toca cada plataforma, llena sus datos y pulsa Guardar una sola vez.")
    Platform.entries.forEach { p ->
        val draft = drafts[p] ?: Draft()
        val defaultServer = PlatformAdapters.of(p).defaultServerUrl
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth().clickable { open[p] = open[p] != true },
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    platformIcon(p)?.let { Image(painterResource(it), contentDescription = null, Modifier.size(32.dp)) }
                    Text(p.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Text(if (open[p] == true) "Cerrar" else "Agregar", color = MaterialTheme.colorScheme.primary)
                }
                destinations.filter { it.platform == p }.forEach { d ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("✓ ${d.name}", Modifier.weight(1f))
                        TextButton(onClick = { scope.launch { accounts.delete(d.id) } }) { Text("Borrar") }
                    }
                }
                if (open[p] == true) {
                    val vertical = draft.vertical ?: (p == Platform.TIKTOK)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!vertical, { drafts[p] = draft.copy(vertical = false) }, { Text("Horizontal") })
                        FilterChip(vertical, { drafts[p] = draft.copy(vertical = true) }, { Text("Vertical") })
                    }
                    OutlinedTextField(draft.name, { drafts[p] = draft.copy(name = it) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Usuario del canal") })
                    if (defaultServer == null) {
                        OutlinedTextField(draft.server, { drafts[p] = draft.copy(server = it) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Servidor (rtmp, rtmps, srt)") })
                    }
                    OutlinedTextField(
                        draft.key, { drafts[p] = draft.copy(key = it) }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Clave de emisión") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
            }
        }
    }
    message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Button(
        onClick = {
            scope.launch {
                val errors = mutableListOf<String>()
                drafts.toMap().filterValues { !it.empty }.forEach { (p, d) ->
                    val server = PlatformAdapters.of(p).defaultServerUrl ?: d.server.trim()
                    try {
                        accounts.save(Destination(UUID.randomUUID().toString(), d.name.trim(), p, server, d.key.trim(), vertical = d.vertical ?: (p == Platform.TIKTOK)))
                        drafts.remove(p)
                        open.remove(p)
                    } catch (e: IllegalArgumentException) {
                        errors += "${p.label}: ${e.message}"
                    }
                }
                message = errors.joinToString("\n").ifEmpty { null }
            }
        },
        modifier = Modifier.fillMaxWidth(),
        enabled = drafts.values.any { !it.empty },
    ) { Text("Guardar") }
}
