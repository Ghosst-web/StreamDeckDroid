package io.streamdeckdroid.media.android

import android.content.Context
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Sondeo cada 5 s: basta para calor y permite que ThermalPolicy mida el tiempo de recuperación. */
class ThermalMonitor(context: Context) {
    private val power = context.getSystemService(PowerManager::class.java)

    fun statuses(): Flow<Int> = flow {
        while (true) {
            emit(if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else 0)
            delay(5_000)
        }
    }
}
