package io.streamdeckdroid.media.android

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import io.streamdeckdroid.media.EncodedPacket
import io.streamdeckdroid.media.EncoderPipeline
import io.streamdeckdroid.media.PacketSink
import io.streamdeckdroid.media.RenderTarget
import io.streamdeckdroid.media.StreamConfig
import io.streamdeckdroid.media.TrackType
import io.streamdeckdroid.media.VideoCodec
import io.streamdeckdroid.media.VideoFormatInfo

/** H.264/HEVC por hardware con entrada Surface. La salida se atiende en un hilo propio. */
class MediaCodecEncoderPipeline(private val clock: SessionClock) : EncoderPipeline {
    private var codec: MediaCodec? = null
    private var surface: SurfaceTarget? = null
    private var thread: HandlerThread? = null
    @Volatile private var sink: PacketSink? = null

    override fun prepare(config: StreamConfig): RenderTarget {
        stop()
        clock.reset()
        val mime = mimeOf(config.codec)
        val format = MediaFormat.createVideoFormat(mime, config.width, config.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, config.videoKbps * 1000)
            setInteger(MediaFormat.KEY_FRAME_RATE, config.fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, config.keyframeSeconds)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
        }
        val encoder = MediaCodec.createEncoderByType(mime)
        codec = encoder
        val handlerThread = HandlerThread("video-encoder").apply { start() }
        thread = handlerThread
        encoder.setCallback(callback(config.codec), Handler(handlerThread.looper)) // antes de configure()
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        return SurfaceTarget(encoder.createInputSurface()).also { surface = it }
    }

    override fun start(sink: PacketSink) {
        this.sink = sink
        checkNotNull(codec) { "prepare() primero" }.start()
    }

    override fun setVideoBitrate(kbps: Int) = parameter(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, kbps * 1000)

    override fun requestKeyframe() = parameter(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)

    private fun parameter(key: String, value: Int) {
        runCatching { codec?.setParameters(Bundle().apply { putInt(key, value) }) }
    }

    override fun stop() {
        sink = null
        codec?.let { runCatching { it.stop() }; it.release() }
        surface?.surface?.release()
        thread?.quitSafely()
        codec = null
        surface = null
        thread = null
    }

    private fun callback(videoCodec: VideoCodec) = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit // entrada por Surface

        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
            val csd0 = format.getByteBuffer("csd-0")?.let { b -> ByteArray(b.remaining()).also(b::get) } ?: return
            val info = if (videoCodec == VideoCodec.HEVC) {
                // En HEVC csd-0 trae VPS, SPS y PPS juntos.
                val units = AnnexB.split(csd0)
                if (units.size < 3) return
                VideoFormatInfo(sps = units[1], pps = units[2], vps = units[0])
            } else {
                val pps = format.getByteBuffer("csd-1")?.let { b -> ByteArray(b.remaining()).also(b::get) }
                VideoFormatInfo(csd0, pps)
            }
            sink?.onVideoFormat(info)
        }

        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            runCatching {
                val buffer = codec.getOutputBuffer(index)
                val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                if (buffer != null && info.size > 0 && !isConfig) {
                    val data = ByteArray(info.size)
                    buffer.position(info.offset)
                    buffer.get(data)
                    val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                    sink?.onPacket(EncodedPacket(TrackType.VIDEO, data, clock.rebase(info.presentationTimeUs), key))
                }
                codec.releaseOutputBuffer(index, false) // devolver cuanto antes
            }
        }

        override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) = Unit
    }

    companion object {
        fun mimeOf(codec: VideoCodec) =
            if (codec == VideoCodec.H264) MediaFormat.MIMETYPE_VIDEO_AVC else MediaFormat.MIMETYPE_VIDEO_HEVC

        /** ¿Hay un codificador que declare soportar este tamaño y fps? No garantiza el rendimiento sostenido. */
        fun supports(width: Int, height: Int, fps: Int, codec: VideoCodec = VideoCodec.H264): Boolean {
            val mime = mimeOf(codec)
            return MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(mime, true) } &&
                    info.getCapabilitiesForType(mime).videoCapabilities?.areSizeAndRateSupported(width, height, fps.toDouble()) == true
            }
        }
    }
}
