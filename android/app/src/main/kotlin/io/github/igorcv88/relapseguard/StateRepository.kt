package io.github.igorcv88.relapseguard

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import io.github.igorcv88.relapseguard.core.Now
import io.github.igorcv88.relapseguard.core.PersistedState
import io.github.igorcv88.relapseguard.core.StateCodec
import java.io.File
import java.time.DateTimeException
import java.util.UUID

/**
 * Estado em armazenamento protegido por dispositivo (disponível antes do desbloqueio),
 * gravado de forma atômica. Contém só ids técnicos, prazos e pacotes alvo.
 */
class StateRepository(context: Context) {
    private val file = AtomicFile(File(context.createDeviceProtectedStorageContext().filesDir, "relapseguard-state.json"))

    @Synchronized
    fun load(): PersistedState = try {
        StateCodec.decode(String(file.readFully(), Charsets.UTF_8))
    } catch (_: java.io.FileNotFoundException) {
        PersistedState(deviceId = UUID.randomUUID().toString()).also(::save)
    }

    @Synchronized
    fun save(state: PersistedState) {
        val out = file.startWrite()
        try {
            out.write(StateCodec.encode(state).toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (e: java.io.IOException) {
            file.failWrite(out)
            throw e
        }
    }
}

class DeviceClock(private val context: Context) {
    fun now(): Now = Now(
        wallMs = System.currentTimeMillis(),
        elapsedMs = SystemClock.elapsedRealtime(),
        bootId = "boot-" + Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1),
        trustedWallMs = try {
            SystemClock.currentNetworkTimeClock().millis()
        } catch (_: DateTimeException) {
            null
        },
    )
}
