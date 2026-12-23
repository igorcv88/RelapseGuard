package io.github.igorcv88.relapseguard

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import android.util.Log
import io.github.igorcv88.relapseguard.core.Now
import io.github.igorcv88.relapseguard.core.PersistedState
import io.github.igorcv88.relapseguard.core.StateSlot
import io.github.igorcv88.relapseguard.core.StateStore
import java.io.File
import java.time.DateTimeException
import java.util.UUID

/**
 * Estado em armazenamento protegido por dispositivo (disponível antes do desbloqueio),
 * gravado de forma atômica com cópia espelho validada (`.bak.json`). As regras de recuperação e de
 * falha estão em [StateStore]; aqui ficam só os arquivos.
 */
class StateRepository(context: Context) {
    private val dir = context.createDeviceProtectedStorageContext().filesDir
    private val store = StateStore(
        FileSlot(File(dir, "relapseguard-state.json")),
        FileSlot(File(dir, "relapseguard-state.bak.json")),
        newDeviceId = { UUID.randomUUID().toString() },
        warn = { Log.w(TAG, it) },
    )

    val storageRecovered: Boolean get() = store.recovered
    val storageFault: Boolean get() = store.fault

    fun hasLocalState(): Boolean = store.hasState()
    fun load(): PersistedState = store.load()
    fun save(state: PersistedState) = store.save(state)
    fun restore(state: PersistedState) = store.restore(state)
    fun adoptProvisional() = store.adoptProvisional()
    fun backupIntact(): Boolean = store.backupIntact()

    private class FileSlot(private val target: File) : StateSlot {
        private val atomic = AtomicFile(target)

        override fun exists() = target.exists()

        override fun read() = String(atomic.readFully(), Charsets.UTF_8)

        override fun write(raw: String) {
            val out = atomic.startWrite()
            try {
                out.write(raw.toByteArray(Charsets.UTF_8))
                atomic.finishWrite(out)
            } catch (e: java.io.IOException) {
                atomic.failWrite(out)
                throw e
            }
        }

        override fun setAside() {
            target.copyTo(File(target.path + ".unreadable"), overwrite = true)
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
