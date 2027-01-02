package io.streamdeckdroid.accounts

import java.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Almacén cifrado de texto. En Android: KeystoreSecretStore. */
interface SecretStore {
    suspend fun read(key: String): String?
    suspend fun write(key: String, value: String)
}

class InMemorySecretStore : SecretStore {
    private val map = mutableMapOf<String, String>()
    override suspend fun read(key: String) = map[key]
    override suspend fun write(key: String, value: String) { map[key] = value }
}

interface AccountRepository {
    val destinations: StateFlow<List<Destination>>
    suspend fun load()
    /** Crea o actualiza. Lanza IllegalArgumentException si no es válido. */
    suspend fun save(destination: Destination)
    suspend fun delete(id: String)
    suspend fun setEnabled(id: String, enabled: Boolean)
    /** Cambia de canal activo: habilita solo este, sin tocar las escenas. */
    suspend fun activateOnly(id: String)
}

class DefaultAccountRepository(private val store: SecretStore) : AccountRepository {
    private val state = MutableStateFlow<List<Destination>>(emptyList())
    override val destinations = state.asStateFlow()
    private val mutex = Mutex() // evita perder escrituras concurrentes (read-modify-write)

    override suspend fun load() = mutex.withLock {
        state.value = store.read(KEY)?.let(DestinationCodec::decode).orEmpty()
    }

    override suspend fun save(destination: Destination) {
        IngestUrl.validate(destination)?.let { throw IllegalArgumentException(it) }
        mutate { list ->
            if (list.any { it.id == destination.id }) list.map { if (it.id == destination.id) destination else it }
            else list + destination
        }
    }

    override suspend fun delete(id: String) = mutate { list -> list.filterNot { it.id == id } }

    override suspend fun setEnabled(id: String, enabled: Boolean) =
        mutate { list -> list.map { if (it.id == id) it.copy(enabled = enabled) else it } }

    override suspend fun activateOnly(id: String) = mutate { list ->
        if (list.none { it.id == id }) list else list.map { it.copy(enabled = it.id == id) }
    }

    private suspend fun mutate(change: (List<Destination>) -> List<Destination>) = mutex.withLock {
        val next = change(state.value)
        store.write(KEY, DestinationCodec.encode(next)) // persistir antes de publicar
        state.value = next
    }

    private companion object { const val KEY = "destinations.v1" }
}

/** Serialización mínima sin dependencias: campos en Base64, separados por '|'. */
internal object DestinationCodec {
    private fun enc(s: String) = Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))
    private fun dec(s: String) = String(Base64.getDecoder().decode(s), Charsets.UTF_8)

    fun encode(list: List<Destination>): String = list.joinToString("\n") {
        listOf(it.id, it.name, it.platform.name, it.serverUrl, it.streamKey, it.enabled.toString(), it.vertical.toString())
            .joinToString("|", transform = ::enc)
    }

    /** Una línea corrupta se descarta sin perder las demás. */
    fun decode(raw: String): List<Destination> = raw.lineSequence().mapNotNull { line ->
        runCatching {
            val f = line.split('|').map(::dec)
            val platform = Platform.valueOf(f[2])
            // Las cuentas guardadas antes no traen formato: TikTok se asume vertical.
            val vertical = f.getOrNull(6)?.toBoolean() ?: (platform == Platform.TIKTOK)
            Destination(f[0], f[1], platform, f[3], f[4], f[5].toBoolean(), vertical)
        }.getOrNull()
    }.toList()
}
