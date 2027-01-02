package io.streamdeckdroid.media

import io.streamdeckdroid.accounts.Destination
import io.streamdeckdroid.accounts.Platform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaLogicTest {
    private val config = Preset.P720_30.config
    private val format = VideoFormatInfo(byteArrayOf(1), byteArrayOf(2))
    private fun dest(id: String) = Destination(id, id, Platform.GENERIC, "rtmp://localhost/live", "k")
    private fun video(key: Boolean) = EncodedPacket(TrackType.VIDEO, ByteArray(10), 0, key)

    private fun withScope(block: suspend (CoroutineScope) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try { withTimeout(5_000) { block(scope) } } finally { scope.cancel() }
    }

    @Test fun `envia a varios destinos desde un keyframe`() = withScope { scope ->
        val transports = mutableMapOf("a" to FakeTransport(), "b" to FakeTransport(failConnects = 2))
        val manager = MultiTargetManager(scope, { transports.getValue(it.id) }, retryBaseMs = 5)
        manager.add(dest("a"), config); manager.add(dest("b"), config)
        manager.onVideoFormat(format)
        manager.status.first { s -> s.values.all { it.state == TargetState.LIVE } }
        manager.onPacket(video(key = false))
        manager.onPacket(video(key = true))
        manager.onPacket(video(key = false))
        transports.values.forEach { t ->
            while (t.sent.size < 2) delay(5)
            assertEquals(2, t.sent.size)
            assertTrue(t.sent.first().isKeyframe)
        }
    }

    @Test fun `un destino lento no frena a otro y uno caido queda en FAILED`() = withScope { scope ->
        val fast = FakeTransport()
        val transports = mapOf("fast" to fast, "slow" to FakeTransport(sendDelayMs = 10_000), "dead" to FakeTransport(failConnects = 100))
        val manager = MultiTargetManager(scope, { transports.getValue(it.id) }, queueSize = 4, maxRetries = 2, retryBaseMs = 1)
        transports.keys.forEach { manager.add(dest(it), config) }
        manager.onVideoFormat(format)
        manager.status.first { it["fast"]?.state == TargetState.LIVE && it["slow"]?.state == TargetState.LIVE && it["dead"]?.state == TargetState.FAILED }
        repeat(20) { i ->
            manager.onPacket(video(key = true))
            while (fast.sent.size < i + 1) delay(1)
        }
        assertTrue(manager.status.value.getValue("slow").droppedPackets > 0)
        assertEquals(0L, manager.status.value.getValue("fast").droppedPackets)
    }

    @Test fun `preset segun red, SoC y simulcast`() {
        assertEquals(60, PresetSelector.select(20_000, 1, true, true).fps)
        assertEquals(1920, PresetSelector.select(20_000, 1, true, false).width)
        assertEquals(1280, PresetSelector.select(10_000, 3, true, true).width)
        assertTrue(PresetSelector.select(50_000, 1, true, true, capKbps = 3000).videoKbps <= 3000)
    }

    @Test fun `politica termica degrada rapido y recupera despacio`() {
        val policy = ThermalPolicy(recoveryMs = 100)
        assertEquals(0.6f, policy.update(3, 0).bitrateFactor)
        assertEquals(0.6f, policy.update(0, 10).bitrateFactor)
        assertEquals(0.8f, policy.update(0, 110).bitrateFactor)
        assertEquals(1f, policy.update(0, 210).bitrateFactor)
    }

    @Test fun `en vertical se intercambia el tamano y el chat no se deforma`() {
        val tall = config.oriented(true)
        assertEquals(720 to 1280, tall.width to tall.height)
        assertEquals(tall, tall.oriented(true))
        assertEquals(config, tall.oriented(false))
        val chat = DefaultScenes.all.first().oriented(true).layers.first { it.kind == LayerKind.CHAT }
        assertEquals(chat.width * tall.width, chat.height * tall.height, 1f)
    }

    @Test fun `cada destino recibe el video de su formato y el mismo audio`() = withScope { scope ->
        val transports = mapOf("h" to FakeTransport(), "v" to FakeTransport())
        val manager = MultiTargetManager(scope, { transports.getValue(it.id) })
        manager.add(dest("h"), config)
        manager.add(dest("v").copy(vertical = true), config.oriented(true))
        manager.sink(false).onVideoFormat(format)
        manager.sink(true).onVideoFormat(format)
        manager.status.first { s -> s.values.all { it.state == TargetState.LIVE } }
        manager.sink(false).onPacket(EncodedPacket(TrackType.VIDEO, ByteArray(1), 0, true))
        manager.sink(true).onPacket(EncodedPacket(TrackType.VIDEO, ByteArray(2), 0, true))
        manager.onPacket(EncodedPacket(TrackType.AUDIO, ByteArray(3), 0))
        while (transports.values.any { it.sent.size < 2 }) delay(5)
        assertEquals(listOf(1, 3), transports.getValue("h").sent.map { it.data.size })
        assertEquals(listOf(2, 3), transports.getValue("v").sent.map { it.data.size })
    }

    @Test fun `si el servidor no contesta a tiempo se vuelve a intentar`() = withScope { scope ->
        var attempts = 0
        val transport = object : StreamTransport {
            override suspend fun connect(url: String, config: StreamConfig, format: VideoFormatInfo) {
                if (attempts++ == 0) withTimeout(1) { delay(1_000) }
            }
            override suspend fun send(packet: EncodedPacket) = Unit
            override fun close() = Unit
        }
        val manager = MultiTargetManager(scope, { transport }, retryBaseMs = 5)
        manager.add(dest("a"), config)
        manager.onVideoFormat(format)
        manager.status.first { it["a"]?.state == TargetState.LIVE }
        assertEquals(2, attempts)
    }

    @Test fun `la red lenta baja la calidad y luego la recupera`() {
        val policy = NetworkPolicy(stepDownMs = 10, recoveryMs = 100)
        assertEquals(1f, policy.update(false, 0))
        assertEquals(0.8f, policy.update(true, 1))
        assertEquals(0.8f, policy.update(true, 5))
        assertEquals(0.65f, policy.update(true, 11))
        assertEquals(0.65f, policy.update(false, 50))
        assertEquals(0.8f, policy.update(false, 111))
        assertEquals(1f, policy.update(false, 211))
    }

    @Test fun `recorte centrado no deforma`() {
        assertEquals(1f to 1f, CenterCrop.scale(1.5f, 1.5f))
        assertEquals(0.5f to 1f, CenterCrop.scale(2f, 1f))
        assertEquals(1f to 0.5f, CenterCrop.scale(1f, 2f))
    }

    @Test fun `mezcla con saturacion y puerta de ruido`() {
        val out = ShortArray(2)
        AudioMixer.mixInto(out, shortArrayOf(30_000, -30_000), 2, 1f)
        AudioMixer.mixInto(out, shortArrayOf(30_000, -30_000), 2, 1f)
        assertEquals(Short.MAX_VALUE, out[0]); assertEquals(Short.MIN_VALUE, out[1])
        val quiet = shortArrayOf(10, -20).also { AudioMixer.gate(it, 2) }
        assertEquals(0, quiet.sumOf { it.toInt() })
    }

    @Test fun `pausar muestra la pantalla de pausa, silencia y luego restaura`() = withScope { scope ->
        var shown = ""
        var heard = AudioSettings()
        val encoder = object : EncoderPipeline {
            override fun prepare(config: StreamConfig) = object : RenderTarget {}
            override fun start(sink: PacketSink) = Unit
            override fun setVideoBitrate(kbps: Int) = Unit
            override fun requestKeyframe() = Unit
            override fun stop() = Unit
        }
        val compositor = object : SceneCompositor {
            override fun setScene(scene: Scene) { shown = scene.id }
            override fun setEncoderOutput(target: RenderTarget?, config: StreamConfig?, vertical: Boolean) = Unit
            override fun setPreviewOutput(target: RenderTarget?) = Unit
            override fun setFrameRate(fps: Int) = Unit
            override fun setOverlayImage(layerId: String, image: OverlayImage?) = Unit
            override fun release() = Unit
        }
        val audio = object : AudioPipeline {
            override val levels = MutableStateFlow(emptyMap<AudioSourceId, Float>())
            override fun update(settings: AudioSettings) { heard = settings }
            override fun start(config: StreamConfig, sink: PacketSink) = Unit
            override fun stop() = Unit
        }
        val engine = DefaultStreamEngine(encoder, compositor, audio, MultiTargetManager(scope, { FakeTransport() }), verticalEncoder = encoder)
        engine.setPaused(true)
        assertEquals(false, engine.status.value.paused)
        engine.start(config, listOf(dest("a")))
        engine.setPaused(true)
        assertEquals("paused", shown)
        assertTrue(heard.micMuted && heard.internalMuted)
        engine.selectScene(DefaultScenes.all[1])
        engine.updateAudio(AudioSettings(micGain = 0.5f))
        assertEquals("paused", shown)
        assertTrue(heard.micMuted)
        engine.setPaused(false)
        assertEquals(DefaultScenes.all[1].id, shown)
        assertEquals(AudioSettings(micGain = 0.5f), heard)
        engine.setPaused(true)
        engine.stop()
        assertEquals(false, engine.status.value.paused)
        assertEquals(DefaultScenes.all[1].id, shown)
    }

    @Test fun `el motor arranca, aplica calor y para`() = withScope { scope ->
        val calls = mutableListOf<String>()
        val encoder = object : EncoderPipeline {
            override fun prepare(config: StreamConfig) = object : RenderTarget {}
            override fun start(sink: PacketSink) { calls += "start" }
            override fun setVideoBitrate(kbps: Int) { calls += "kbps=$kbps" }
            override fun requestKeyframe() = Unit
            override fun stop() { calls += "stop" }
        }
        val compositor = object : SceneCompositor {
            override fun setScene(scene: Scene) = Unit
            override fun setEncoderOutput(target: RenderTarget?, config: StreamConfig?, vertical: Boolean) = Unit
            override fun setPreviewOutput(target: RenderTarget?) = Unit
            override fun setFrameRate(fps: Int) { calls += "fps=$fps" }
            override fun setOverlayImage(layerId: String, image: OverlayImage?) = Unit
            override fun release() = Unit
        }
        val audio = object : AudioPipeline {
            override val levels = MutableStateFlow(emptyMap<AudioSourceId, Float>())
            override fun update(settings: AudioSettings) = Unit
            override fun start(config: StreamConfig, sink: PacketSink) = Unit
            override fun stop() = Unit
        }
        val engine = DefaultStreamEngine(encoder, compositor, audio, MultiTargetManager(scope, { FakeTransport() }), verticalEncoder = encoder)
        engine.start(config, emptyList())
        assertEquals(EngineState.ERROR, engine.status.value.state)
        engine.start(config, listOf(dest("a")))
        assertEquals(EngineState.LIVE, engine.status.value.state)
        engine.setTargetActive(dest("b"), true)
        assertEquals(setOf("a", "b"), engine.targets.value.keys)
        engine.setTargetActive(dest("a"), false)
        assertEquals(setOf("b"), engine.targets.value.keys)
        engine.onThermalStatus(4, 0)
        assertEquals(24, engine.status.value.effectiveFps)
        assertTrue("kbps=1200" in calls)
        engine.stop()
        assertEquals(EngineState.IDLE, engine.status.value.state)
        assertTrue("stop" in calls)
    }
}
