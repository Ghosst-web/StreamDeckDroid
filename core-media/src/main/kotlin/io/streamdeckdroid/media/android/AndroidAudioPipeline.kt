package io.streamdeckdroid.media.android

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Process
import io.streamdeckdroid.media.AudioMixer
import io.streamdeckdroid.media.AudioPipeline
import io.streamdeckdroid.media.AudioSettings
import io.streamdeckdroid.media.AudioSourceId
import io.streamdeckdroid.media.EncodedPacket
import io.streamdeckdroid.media.PacketSink
import io.streamdeckdroid.media.StreamConfig
import io.streamdeckdroid.media.TrackType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val SAMPLES = 1024 // una trama AAC-LC

/** AudioRecord (micro + captura interna) -> mezcla mono -> AAC-LC, en un único hilo de audio. */
class AndroidAudioPipeline(
    private val clock: SessionClock,
    private val projection: () -> MediaProjection?,
) : AudioPipeline {
    private val _levels = MutableStateFlow(emptyMap<AudioSourceId, Float>())
    override val levels = _levels.asStateFlow()
    @Volatile private var settings = AudioSettings()
    @Volatile private var running = false
    private var worker: Thread? = null

    override fun update(settings: AudioSettings) { this.settings = settings }

    override fun start(config: StreamConfig, sink: PacketSink) {
        stop()
        running = true
        worker = Thread({
            // Una llamada u otra app pueden quitar el micrófono: se reintenta mientras dure el directo.
            while (running) {
                runCatching { loop(config, sink) }
                if (running) runCatching { Thread.sleep(500) }
            }
        }, "audio").apply { start() }
    }

    override fun stop() {
        running = false
        worker?.join(1_000)
        worker = null
        _levels.value = emptyMap()
    }

    /** Requiere RECORD_AUDIO concedido. */
    @SuppressLint("MissingPermission")
    private fun loop(config: StreamConfig, sink: PacketSink) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val rate = config.sampleRate
        val format = AudioFormat.Builder().setSampleRate(rate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val bufferSize = maxOf(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), SAMPLES * 4)

        val mic = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC)
            .setAudioFormat(format).setBufferSizeInBytes(bufferSize).build()
        val suppressor = if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(mic.audioSessionId) else null

        // La captura interna exige API 29, consentimiento de MediaProjection y que la otra app lo permita.
        val token = projection()
        val internal = if (Build.VERSION.SDK_INT >= 29 && token != null) runCatching {
            val capture = AudioPlaybackCaptureConfiguration.Builder(token)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .build()
            AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(bufferSize)
                .setAudioPlaybackCaptureConfig(capture).build()
        }.getOrNull() else null

        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        encoder.configure(
            MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, config.audioKbps * 1000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, SAMPLES * 2)
            },
            null, null, MediaCodec.CONFIGURE_FLAG_ENCODE,
        )

        var monitor: AudioTrack? = null
        val micPcm = ShortArray(SAMPLES) // buffers reutilizados: sin GC en el bucle
        val internalPcm = ShortArray(SAMPLES)
        val mixed = ShortArray(SAMPLES)
        val info = MediaCodec.BufferInfo()
        try {
            encoder.start()
            mic.startRecording()
            internal?.startRecording()
            while (running) {
                val s = settings
                val read = mic.read(micPcm, 0, SAMPLES)
                if (read <= 0) break
                mixed.fill(0)
                if (s.noiseSuppression) AudioMixer.gate(micPcm, read)
                suppressor?.setEnabled(s.noiseSuppression)
                val micPeak = AudioMixer.mixInto(mixed, micPcm, read, if (s.micMuted) 0f else s.micGain)

                if (s.monitor) {
                    // USAGE_ASSISTANCE_SONIFICATION queda fuera de la captura interna: evita eco digital.
                    val track = monitor ?: monitorTrack(rate, bufferSize).also { monitor = it; it.play() }
                    track.write(mixed, 0, read, AudioTrack.WRITE_NON_BLOCKING)
                } else {
                    monitor?.release()
                    monitor = null
                }

                var internalPeak = 0f
                if (internal != null) {
                    val n = internal.read(internalPcm, 0, read)
                    if (n > 0) internalPeak = AudioMixer.mixInto(mixed, internalPcm, n, if (s.internalMuted) 0f else s.internalGain)
                }
                _levels.value = mapOf(AudioSourceId.MIC to micPeak, AudioSourceId.INTERNAL to internalPeak)

                val input = encoder.dequeueInputBuffer(10_000)
                if (input >= 0) {
                    val buffer = encoder.getInputBuffer(input)!!
                    buffer.clear()
                    buffer.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer().put(mixed, 0, read)
                    encoder.queueInputBuffer(input, 0, read * 2, clock.nowUs(), 0)
                }
                drain(encoder, info, sink)
            }
        } finally {
            monitor?.release()
            suppressor?.release()
            listOfNotNull(mic, internal).forEach { runCatching { it.stop() }; it.release() }
            runCatching { encoder.stop() }
            encoder.release()
        }
    }

    private fun drain(encoder: MediaCodec, info: MediaCodec.BufferInfo, sink: PacketSink) {
        while (true) {
            val index = encoder.dequeueOutputBuffer(info, 0)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
            if (index < 0) return
            val buffer = encoder.getOutputBuffer(index)
            if (buffer != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                val data = ByteArray(info.size)
                buffer.position(info.offset)
                buffer.get(data)
                sink.onPacket(EncodedPacket(TrackType.AUDIO, data, info.presentationTimeUs))
            }
            encoder.releaseOutputBuffer(index, false)
        }
    }

    private fun monitorTrack(rate: Int, size: Int) = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(size)
        .build()
}
