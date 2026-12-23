package io.github.igorcv88.relapseguard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Parcel
import android.os.UserHandle
import android.os.Looper
import android.util.Log
import io.github.igorcv88.relapseguard.core.FlowStatus

/**
 * PolicyWatchdog orientado a eventos, independente da UI. Roda enquanto houver restrição:
 * sessão LOCKED, bloqueio permanente (política) ou placeholders instalados. Reage a liberação,
 * instalação, substituição, alteração e remoção de pacotes, reconciliando com debounce. Sem
 * wakelock e sem polling: o fallback periódico é o alarme do [Scheduler]. Exceção: enquanto o root
 * estiver ausente, o [Enforcer] sonda o retorno dele, pois nenhum evento o anuncia.
 * `directBootAware`: sobe já no LOCKED_BOOT_COMPLETED, antes do desbloqueio.
 *
 * Perfis: com INTERACT_ACROSS_USERS concedida via root, recebe eventos de todos os usuários
 * (inclusive 150). Sem ela, só do usuário 0, e o alarme cobre os demais.
 */
class WatchdogService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val reconcile = Runnable {
        EventStats.debounceFired()
        Enforcer.get(this).reconcileAsync("watchdog")
    }
    private var registered = false
    private var guard: DetectorGuard? = null
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            EventStats.received(intent.action)
            handler.removeCallbacks(reconcile)
            handler.postDelayed(reconcile, DEBOUNCE_MS)
        }
    }

    private val sessions = object : PackageInstaller.SessionCallback() {
        private fun check(id: Int) = Enforcer.get(this@WatchdogService).inspectInstallSessionAsync(id)
        override fun onCreated(sessionId: Int) = check(sessionId)
        override fun onBadgingChanged(sessionId: Int) = check(sessionId)
        override fun onActiveChanged(sessionId: Int, active: Boolean) = check(sessionId)
        override fun onProgressChanged(sessionId: Int, progress: Float) = Unit
        override fun onFinished(sessionId: Int, success: Boolean) = Unit
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val unsuspended = IntentFilter(Intent.ACTION_PACKAGES_UNSUSPENDED)
        val packages = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED)
            addDataScheme("package")
        }
        // Os dois filtros vão para o mesmo receptor; uma falha parcial desfaz tudo e usa o registro comum.
        allUsersActive = crossUser(this) && registerAllUsers(unsuspended) && registerAllUsers(packages)
        if (!allUsersActive) {
            runCatching { unregisterReceiver(receiver) }
            registerReceiver(receiver, unsuspended, RECEIVER_EXPORTED)
            registerReceiver(receiver, packages, RECEIVER_EXPORTED)
        }
        registered = true
        guard = DetectorGuard(this).also { it.start() }
        packageManager.packageInstaller.registerSessionCallback(sessions, handler)
        EventStats.mode = if (allUsersActive) "all_users" else "own_user"
        EventStats.registeredAtElapsed = android.os.SystemClock.elapsedRealtime()
    }

    /**
     * `registerReceiverAsUser(…, UserHandle.ALL, …)` não faz parte do SDK público; é chamado por
     * reflexão e só funciona com INTERACT_ACROSS_USERS. Qualquer falha cai no registro comum.
     */
    private fun registerAllUsers(filter: IntentFilter): Boolean = try {
        val all = Parcel.obtain().run {
            writeInt(USER_ALL)
            setDataPosition(0)
            UserHandle.readFromParcel(this).also { recycle() }
        }
        val m = Context::class.java.getMethod(
            "registerReceiverAsUser",
            BroadcastReceiver::class.java, UserHandle::class.java, IntentFilter::class.java,
            String::class.java, Handler::class.java, Int::class.javaPrimitiveType,
        )
        m.invoke(this, receiver, all, filter, null, null, RECEIVER_EXPORTED)
        true
    } catch (e: ReflectiveOperationException) {
        Log.w("RelapseGuard", "all-users receiver unavailable: ${e.javaClass.simpleName}")
        false
    } catch (e: SecurityException) {
        Log.w("RelapseGuard", "all-users receiver denied: ${e.javaClass.simpleName}")
        false
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val mode = intent?.getStringExtra(EXTRA_MODE)
        val remaining = intent?.getLongExtra(EXTRA_REMAINING, 0L) ?: 0L
        val test = intent?.getStringExtra(EXTRA_TEST)
        val rootMissing = intent?.getBooleanExtra(EXTRA_ROOT_MISSING, false) ?: false
        try {
            startForeground(NOTIFICATION_ID, notification(mode, remaining, test, rootMissing), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (e: IllegalStateException) {
            // Início em segundo plano negado pelo sistema: o alarme periódico continua cobrindo.
            Log.w("RelapseGuard", "watchdog not started: ${e.javaClass.simpleName}")
            EventStats.watchdogDenied.incrementAndGet()
            running = false
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        EventStats.watchdogStarts.incrementAndGet()
        // Reinício pelo sistema (START_STICKY entrega intent nula): reconcilia para recalcular o modo.
        if (intent == null) {
            EventStats.watchdogRestarts.incrementAndGet()
            Enforcer.get(this).reconcileAsync("watchdog-restart")
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        guard?.stop()
        if (registered) {
            unregisterReceiver(receiver)
            packageManager.packageInstaller.unregisterSessionCallback(sessions)
        }
        allUsersActive = false
        EventStats.mode = "not_registered"
        handler.removeCallbacks(reconcile)
        super.onDestroy()
    }

    private fun notification(mode: String?, remainingMs: Long, test: String?, rootMissing: Boolean): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Proteção ativa", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setOngoing(true)
            .setContentIntent(open)
        when {
            mode == MODE_SESSION && test != null -> b.setContentTitle("RelapseGuard · teste").setContentText("App de teste restrito")
            mode == MODE_SESSION -> b.setContentTitle("RelapseGuard · proteção ativa").setContentText("Serviços bloqueados até o fim da sessão")
            mode == MODE_SYNC -> b.setContentTitle("RelapseGuard · coordenado").setContentText("Aguardando gatilhos de outros dispositivos")
            mode == MODE_DETECTOR -> b.setContentTitle("RelapseGuard · detector").setContentText("Ativo só enquanto o Instagram está aberto")
            else -> b.setContentTitle("RelapseGuard · bloqueio permanente").setContentText("Restrições da política mantidas")
        }
        // Suspensões já aplicadas persistem sem root, mas regras web e correções não: não afirmar cobertura.
        if (rootMissing) b.setContentText("Sem root: aguardando o retorno para reaplicar as restrições")
        if (mode == MODE_SESSION) {
            b.setWhen(System.currentTimeMillis() + remainingMs).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
        }
        return b.build()
    }

    companion object {
        private const val CHANNEL = "protection"
        private const val NOTIFICATION_ID = 1
        private const val DEBOUNCE_MS = 1_500L
        private const val EXTRA_REMAINING = "remaining_ms"
        private const val EXTRA_TEST = "test"
        private const val EXTRA_MODE = "mode"
        private const val EXTRA_ROOT_MISSING = "root_missing"
        private const val MODE_SESSION = "session"
        private const val MODE_PERMANENT = "permanent"
        private const val MODE_SYNC = "sync"
        private const val MODE_DETECTOR = "detector"
        private const val USER_ALL = -1
        private const val INTERACT_ACROSS_USERS = "android.permission.INTERACT_ACROSS_USERS"

        /** Verdadeiro quando o watchdog em execução recebe eventos de todos os perfis. */
        @Volatile var allUsersActive = false
            private set

        /** Verdadeiro entre o startForeground aceito e o fim do serviço. */
        @Volatile var running = false
            private set

        fun crossUser(context: Context) = context.checkSelfPermission(INTERACT_ACROSS_USERS) == PackageManager.PERMISSION_GRANTED

        private fun modeFor(flow: FlowStatus, placeholders: Boolean, coordinator: Boolean, detector: Boolean) = when {
            flow is FlowStatus.Locked -> MODE_SESSION
            flow.blocked.isNotEmpty() || placeholders -> MODE_PERMANENT
            coordinator -> MODE_SYNC
            detector -> MODE_DETECTOR
            else -> null
        }

        /**
         * Sobe o serviço antes do trabalho root, sem nunca pará-lo. A permissão de iniciar em segundo
         * plano dada por boot ou alarme dura segundos; esperar os comandos root podia esgotá-la.
         */
        @Suppress("LongParameterList")
        fun ensureStarted(
            context: Context, flow: FlowStatus, testPackage: String?, placeholders: Boolean,
            coordinator: Boolean, detector: Boolean, rootMissing: Boolean,
        ) {
            if (!running && modeFor(flow, placeholders, coordinator, detector) != null) {
                sync(context, flow, testPackage, placeholders, coordinator, detector, rootMissing)
            }
        }

        @Suppress("LongParameterList")
        fun sync(
            context: Context, flow: FlowStatus, testPackage: String?, placeholders: Boolean,
            coordinator: Boolean, detector: Boolean, rootMissing: Boolean,
        ) {
            val intent = Intent(context, WatchdogService::class.java)
            val mode = modeFor(flow, placeholders, coordinator, detector)
            if (mode == null) {
                context.stopService(intent)
                return
            }
            intent.putExtra(EXTRA_MODE, mode).putExtra(EXTRA_TEST, testPackage).putExtra(EXTRA_ROOT_MISSING, rootMissing)
            if (flow is FlowStatus.Locked) intent.putExtra(EXTRA_REMAINING, flow.remainingMs)
            try {
                context.startForegroundService(intent)
            } catch (e: IllegalStateException) {
                EventStats.watchdogDenied.incrementAndGet()
                Log.w("RelapseGuard", "watchdog start denied: ${e.javaClass.simpleName}")
            }
        }

        /** Reinicia para registrar receptores com o novo alcance de perfis. */
        fun restart(context: Context) {
            context.stopService(Intent(context, WatchdogService::class.java))
        }
    }
}
