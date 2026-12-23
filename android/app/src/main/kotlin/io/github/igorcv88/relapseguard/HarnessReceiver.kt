package io.github.igorcv88.relapseguard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/**
 * Gatilhos do harness físico, alcançáveis apenas por root (`am broadcast -n`), pois o receptor
 * não é exportado. Só há operações que restringem ou reconciliam: iniciar um teste curto em um
 * pacote não essencial (opcionalmente com um domínio reservado RFC 2606), forçar reconciliação e
 * cadastrar/limpar perfis de TESTE do detector (que só disparam na fixture social de laboratório).
 * Não existe ação que encerre sessões, remova perfis reais ou reduza restrições.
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
            ACTION_ADD_TEST_PROFILE -> {
                intent.getStringExtra("profile")?.let { enforcer.addProfileAsync(it, test = true) }
                enforcer.reconcileAsync("harness-profile") { pending.finish() }
            }
            ACTION_CLEAR_TEST_PROFILES -> {
                enforcer.clearTestProfilesAsync()
                enforcer.reconcileAsync("harness-profile") { pending.finish() }
            }
            ACTION_HOLD_DETECTOR -> {
                val minutes = intent.getIntExtra("minutes", 0).coerceIn(0, MAX_HOLD_MINUTES)
                DetectorStats.holdUntilElapsed = SystemClock.elapsedRealtime() + minutes * 60_000L
                enforcer.reconcileAsync("harness-hold") { pending.finish() }
            }
            else -> pending.finish()
        }
    }

    companion object {
        const val ACTION_TEST = "io.github.igorcv88.relapseguard.harness.START_TEST"
        const val ACTION_RECONCILE = "io.github.igorcv88.relapseguard.harness.RECONCILE"
        const val ACTION_ADD_TEST_PROFILE = "io.github.igorcv88.relapseguard.harness.ADD_TEST_PROFILE"
        const val ACTION_CLEAR_TEST_PROFILES = "io.github.igorcv88.relapseguard.harness.CLEAR_TEST_PROFILES"
        /** Mantém o detector ligado fora dos apps monitorados por até 15 min; 0 encerra. */
        const val ACTION_HOLD_DETECTOR = "io.github.igorcv88.relapseguard.harness.HOLD_DETECTOR"
        private const val MAX_HOLD_MINUTES = 15
        val ALLOWED_MINUTES = setOf(2, 5, 15)
    }
}
