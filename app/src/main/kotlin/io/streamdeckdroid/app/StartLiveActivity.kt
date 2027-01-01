package io.streamdeckdroid.app

import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Pantalla invisible para "Iniciar" desde el botón flotante: Android solo deja
 * usar cámara y micrófono si el servicio arranca con algo de la app a la vista.
 */
@AndroidEntryPoint
class StartLiveActivity : ComponentActivity() {
    @Inject lateinit var session: AndroidSessionController
    private var started = false

    override fun onResume() {
        super.onResume()
        if (started) return
        started = true
        session.startFromControls()
        // Un instante de margen para que el servicio pase a primer plano.
        Handler(Looper.getMainLooper()).postDelayed({ finish() }, 700)
    }
}
