package io.streamdeckdroid.accounts

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AccountRepositoryTest {
    private fun dest(id: String, key: String = "live_abc") =
        Destination(id, "Canal $id", Platform.TWITCH, "rtmps://live.twitch.tv:443/app", key)

    @Test fun `guarda y recarga con caracteres especiales`() = runBlocking {
        val store = InMemorySecretStore()
        val original = dest("1", "k|ey\nñ").copy(name = "Mi | canal")
        DefaultAccountRepository(store).save(original)
        val reloaded = DefaultAccountRepository(store).apply { load() }
        assertEquals(listOf(original), reloaded.destinations.value)
    }

    @Test fun `actualiza por id, borra y activa uno solo`() = runBlocking {
        val repo = DefaultAccountRepository(InMemorySecretStore())
        repo.save(dest("1")); repo.save(dest("2")); repo.save(dest("1", "nueva"))
        assertEquals(2, repo.destinations.value.size)
        assertEquals("nueva", repo.destinations.value.first().streamKey)
        repo.activateOnly("2")
        assertEquals(listOf("2"), repo.destinations.value.filter { it.enabled }.map { it.id })
        repo.delete("1")
        assertEquals(listOf("2"), repo.destinations.value.map { it.id })
    }

    @Test fun `escrituras concurrentes no se pierden`() = runBlocking {
        val repo = DefaultAccountRepository(InMemorySecretStore())
        coroutineScope { (1..50).map { async { repo.save(dest("$it")) } }.awaitAll() }
        assertEquals(50, repo.destinations.value.size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rechaza destino invalido`() = runBlocking {
        DefaultAccountRepository(InMemorySecretStore()).save(dest("1", ""))
    }

    @Test fun `completa el servidor de Kick`() {
        val kick = Destination("k", "yo", Platform.KICK, "rtmps://abc.global-contribute.live-video.net", "sk_1")
        assertEquals("rtmps://abc.global-contribute.live-video.net:443/app/sk_1", IngestUrl.build(kick))
        assertEquals("rtmps://abc.global-contribute.live-video.net:443/app/sk_1", IngestUrl.build(kick.copy(serverUrl = kick.serverUrl + ":443/app/")))
    }

    @Test fun `valida y construye URLs`() {
        val srt = Destination("s", "SRT", Platform.GENERIC, "srt://host:9000", "")
        assertNull(IngestUrl.validate(srt))
        assertEquals("srt://host:9000", IngestUrl.build(srt))
        assertNotNull(IngestUrl.validate(srt.copy(serverUrl = "srt://host")))
        assertNotNull(IngestUrl.validate(srt.copy(serverUrl = "http://host:1")))
        assertEquals("rtmps://live.twitch.tv:443/app/live_abc", IngestUrl.build(dest("1")))
        assertFalse(dest("1").toString().contains("live_abc"))
    }

    @Test fun `el formato vertical se guarda`() = kotlinx.coroutines.runBlocking {
        val store = InMemorySecretStore()
        val tall = Destination("v", "Vertical", Platform.YOUTUBE, "rtmps://a.rtmps.youtube.com:443/live2", "k", vertical = true)
        DefaultAccountRepository(store).save(tall)
        val again = DefaultAccountRepository(store)
        again.load()
        org.junit.Assert.assertEquals(listOf(tall), again.destinations.value)
    }
}
