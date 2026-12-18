package io.github.igorcv88.relapseguard

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * B14 — Administrador de dispositivo mínimo (políticas vazias) para proteção contra desinstalação
 * acidental ou impulsiva nas interfaces convencionais, sem conflitar com Knox ou Pasta Segura.
 * A remoção autorizada ocorre via `Enforcer.prepareUninstallAsync()` após carência de 48 h ou A07.
 */
class GuardAdminReceiver : DeviceAdminReceiver() {
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence =
        "Desativar fora do fluxo de carência de 48 h ou da pessoa de confiança mantém as restrições ativas e registra degradação da proteção."

    override fun onDisabled(context: Context, intent: Intent) {
        super.onDisabled(context, intent)
        Enforcer.get(context).onAdminDisabledAsync()
    }

    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        Enforcer.get(context).reconcileAsync("admin-enabled")
    }

    companion object {
        fun componentName(context: Context) = ComponentName(context, GuardAdminReceiver::class.java)
        fun componentFlat(pkg: String) = "$pkg/${GuardAdminReceiver::class.java.name}"
    }
}
