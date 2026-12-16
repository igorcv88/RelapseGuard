package io.github.igorcv88.relapseguard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Gatilhos do harness físico, alcançáveis apenas por root (`am broadcast -n`), pois o receptor
 * não é exportado. Só há operações que restringem ou reconciliam: iniciar um teste curto em um
 * pacote não essencial (opcionalmente com um domínio reservado RFC 2606) e forçar reconciliação. Não existe ação que encerre ou reduza restrições.
 */
class HarnessReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val enforcer = Enforcer.get(context)
        val pending = goAsync()
        when (intent.action) {
            ACTION_TEST -> {
                val pkg = intent.getStringExtra("package").orEmpty()
                val minutes = intent.getIntExtra("minutes", 0)
                if (minutes in ALLOWED_MINUTES) {
                    enforcer.startTestAsync(pkg, minutes * 60_000L, intent.getStringExtra("domain"))
                }
                enforcer.reconcileAsync("harness-test") { pending.finish() }
            }
            ACTION_RECONCILE -> enforcer.reconcileAsync("harness") { pending.finish() }
            else -> pending.finish()
        }
    }

    companion object {
        const val ACTION_TEST = "io.github.igorcv88.relapseguard.harness.START_TEST"
        const val ACTION_RECONCILE = "io.github.igorcv88.relapseguard.harness.RECONCILE"
        val ALLOWED_MINUTES = setOf(2, 5, 15)
    }
}
