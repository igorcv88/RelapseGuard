package io.github.igorcv88.relapseguard

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import android.util.Log
import io.github.igorcv88.relapseguard.core.Now
import io.github.igorcv88.relapseguard.core.PersistedState
import io.github.igorcv88.relapseguard.core.StateCodec
import java.io.File
import java.io.FileNotFoundException
import java.time.DateTimeException
import java.util.UUID

/**
 * Estado em armazenamento protegido por dispositivo (disponível antes do desbloqueio),
 * gravado de forma atômica com cópia espelho validada (`.bak.json`).
 * Falhas de leitura/corrupção nunca derrubam a reconciliação: recuperam do backup ou
 * inicializam em modo de falha fechada (`storageFault = true`) preservando recuperação legítima.
 */
class StateRepository(context: Context) {
    private val dir = context.createDeviceProtectedStorageContext().filesDir
    private val primaryFile = File(dir, "relapseguard-state.json")
    private val backupFile = File(dir, "relapseguard-state.bak.json")
    private val file = AtomicFile(primaryFile)
    private val backup = AtomicFile(backupFile)

    @Volatile var storageRecovered: Boolean = false
        private set
    @Volatile var storageFault: Boolean = false
        private set

    fun hasLocalState(): Boolean = primaryFile.exists() || backupFile.exists()

    @Synchronized
    fun load(): PersistedState {
        val primaryMissing = !primaryFile.exists()
        if (!primaryMissing) {
            runCatching { StateCodec.decode(String(file.readFully(), Charsets.UTF_8)) }
                .onSuccess { return it }
                .onFailure { Log.w(TAG, "primary state unreadable: ${it.javaClass.simpleName}") }
        }
        if (backupFile.exists()) {
            runCatching { StateCodec.decode(String(backup.readFully(), Charsets.UTF_8)) }
                .onSuccess { restored ->
                    storageRecovered = true
                    storageFault = false
                    runCatching { writeAtomic(file, StateCodec.encode(restored)) }
                    return restored
                }
                .onFailure { Log.w(TAG, "backup state unreadable: ${it.javaClass.simpleName}") }
        }
        if (primaryMissing && !backupFile.exists()) {
            return PersistedState(deviceId = UUID.randomUUID().toString()).also(::save)
        }
        // Corrupção total (primário e backup ilegíveis): falha fechada sem crash, preservando recuperação legítima.
        storageFault = true
        return PersistedState(deviceId = UUID.randomUUID().toString())
    }

    @Synchronized
    fun save(state: PersistedState) {
        val raw = StateCodec.encode(state)
        writeAtomic(file, raw)
        runCatching { writeAtomic(backup, raw) }.onFailure { Log.w(TAG, "backup write failed") }
        storageFault = false
    }

    fun backupIntact(): Boolean = backupFile.exists() && runCatching {
        StateCodec.decode(String(backup.readFully(), Charsets.UTF_8))
        true
    }.getOrDefault(false)

    private fun writeAtomic(target: AtomicFile, raw: String) {
        val out = target.startWrite()
        try {
            out.write(raw.toByteArray(Charsets.UTF_8))
            target.finishWrite(out)
        } catch (e: java.io.IOException) {
            target.failWrite(out)
            throw e
        }
    }

    companion object {
        private const val TAG = "RelapseGuard"
    }
}

class DeviceClock(private val context: Context) {
    @Volatile var bootIdSource: String = "unknown"
        private set

    fun now(): Now {
        val kernelId = readKernelBootId()
        bootIdSource = if (kernelId != null) "kernel_boot_id" else "boot_count"
        return Now(
            wallMs = System.currentTimeMillis(),
            elapsedMs = SystemClock.elapsedRealtime(),
            bootId = kernelId ?: ("boot-" + Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)),
            trustedWallMs = try {
                SystemClock.currentNetworkTimeClock().millis()
            } catch (_: DateTimeException) {
                null
            },
        )
    }

    private fun readKernelBootId(): String? = try {
        File("/proc/sys/kernel/random/boot_id").readText().trim().takeIf { it.isNotEmpty() }
    } catch (_: Exception) {
        null
    }
}
