package io.streamdeckdroid.media.android

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.view.Display
import android.view.Surface
import io.streamdeckdroid.media.LayerKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Cámara (Camera2) y pantalla (MediaProjection) pintando en las texturas del compositor. */
class CaptureController(private val context: Context, private val compositor: GlSceneCompositor) {
    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val cameraManager = context.getSystemService(CameraManager::class.java)

    private var camera: CameraDevice? = null
    private var virtualDisplay: VirtualDisplay? = null
    @Volatile var projection: MediaProjection? = null
        private set
    private var generation = 0
    private val _screenActive = MutableStateFlow(false)
    val screenActive = _screenActive.asStateFlow()
    val screenError = MutableStateFlow<String?>(null)
    private var sensorOrientation = 90

    var facing = CameraCharacteristics.LENS_FACING_BACK

    /** Requiere el permiso CAMERA concedido. */
    @SuppressLint("MissingPermission")
    @Synchronized
    fun startCamera(lensFacing: Int = facing) {
        stopCamera()
        facing = lensFacing
        val id = cameraManager.cameraIdList.firstOrNull {
            cameraManager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == lensFacing
        } ?: return
        sensorOrientation = cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val mine = generation
        compositor.inputSurface(LayerKind.CAMERA, 1280, 720) { surface ->
            updateRotation()
            runCatching {
                cameraManager.openCamera(id, object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        synchronized(this@CaptureController) {
                            if (mine != generation) return device.close()
                            camera = device
                        }
                        preview(device, surface)
                    }
                    override fun onDisconnected(device: CameraDevice) {
                        device.close()
                        reopen(mine)
                    }
                    override fun onError(device: CameraDevice, error: Int) {
                        device.close()
                        reopen(mine)
                    }
                }, handler)
            }.onFailure { reopen(mine) }
        }
    }

    /** Otra app puede tomar la cámara; se reintenta salvo que ya se haya cerrado o cambiado. */
    private fun reopen(attempt: Int) {
        handler.postDelayed({ synchronized(this) { if (attempt == generation) startCamera() } }, 3_000)
    }

    /** La matriz del SurfaceTexture corrige el sensor; falta compensar el giro de la pantalla. */
    fun updateRotation() {
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val degrees = (display?.rotation ?: Surface.ROTATION_0) * 90
        compositor.setRotation(LayerKind.CAMERA, -degrees)
        val portrait = (sensorOrientation + degrees) % 180 != 0
        compositor.setContentAspect(LayerKind.CAMERA, if (portrait) 9f / 16f else 16f / 9f)
    }

    fun switchCamera() = startCamera(
        if (facing == CameraCharacteristics.LENS_FACING_BACK) CameraCharacteristics.LENS_FACING_FRONT
        else CameraCharacteristics.LENS_FACING_BACK,
    )

    @Suppress("DEPRECATION") // SessionConfiguration requiere API 28; minSdk es 26
    private fun preview(device: CameraDevice, surface: Surface) {
        runCatching {
            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply { addTarget(surface) }
            device.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    runCatching { session.setRepeatingRequest(request.build(), null, handler) }
                }
                override fun onConfigureFailed(session: CameraCaptureSession) = Unit
            }, handler)
        }
    }

    @Synchronized
    fun stopCamera() {
        generation++
        camera?.close()
        camera = null
    }

    /** Llamar solo con el servicio ya en primer plano con tipo mediaProjection. */
    @Synchronized
    fun startScreen(newProjection: MediaProjection, side: Int = 1280) {
        stopScreen()
        projection = newProjection
        screenError.value = null
        // Desde Android 14 hay que registrar el callback antes de crear el VirtualDisplay.
        newProjection.registerCallback(object : MediaProjection.Callback() {
            // El aviso de una captura anterior no debe cerrar la nueva.
            override fun onStop() { if (projection === newProjection) stopScreen() }
        }, handler)
        watchScreenShape()
        compositor.inputSurface(LayerKind.SCREEN, side, side) { surface ->
            if (projection !== newProjection) return@inputSurface
            runCatching {
                // Cada consentimiento permite un único VirtualDisplay (Android 14+).
                virtualDisplay = newProjection.createVirtualDisplay(
                    "streamdeck", side, side, context.resources.displayMetrics.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, handler,
                )
            }.onSuccess { _screenActive.value = true }
                .onFailure {
                    screenError.value = "No se pudo capturar la pantalla (${it.javaClass.simpleName})"
                    stopScreen()
                }
        }
    }

    private val displays = context.getSystemService(DisplayManager::class.java)
    private val screenShape = object : DisplayManager.DisplayListener {
        override fun onDisplayChanged(displayId: Int) { if (displayId == Display.DEFAULT_DISPLAY) updateScreenShape() }
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
    }

    /** El juego puede girar el teléfono: el compositor necesita saber la forma real. */
    private fun watchScreenShape() {
        displays.registerDisplayListener(screenShape, handler)
        updateScreenShape()
    }

    @Suppress("DEPRECATION") // getRealSize sirve desde API 26 sin contexto de ventana
    private fun updateScreenShape() {
        val size = android.graphics.Point()
        displays.getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(size)
        if (size.x > 0 && size.y > 0) compositor.setContentAspect(LayerKind.SCREEN, size.x.toFloat() / size.y)
    }

    @Synchronized
    fun stopScreen() {
        runCatching { displays.unregisterDisplayListener(screenShape) }
        virtualDisplay?.release()
        virtualDisplay = null
        _screenActive.value = false
        val old = projection ?: return
        projection = null
        runCatching { old.stop() }
    }

    fun stopAll() {
        stopCamera()
        stopScreen()
    }
}
