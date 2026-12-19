package io.github.igorcv88.relapseguard

import android.os.IBinder
import java.lang.reflect.InvocationTargetException

/**
 * B14 — Helper efêmero invocado pelo [RootGateway] via `app_process` para consultar ou alterar
 * a flag nativa `blockUninstall` do `PackageManagerService` por nome simbólico estável
 * (`IPackageManager.setBlockUninstallForUser` / `getBlockUninstallForUser`), sem números de
 * transação Binder e sem Device Owner.
 */
object PmUninstallBlockHelper {
    private val PKG = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

    @JvmStatic
    fun main(args: Array<String>) {
        try {
            if (args.size < 3) {
                println("@@err supported=false reason=usage")
                return
            }
            val op = args[0]
            val pkg = args[1]
            val userId = args[2].toIntOrNull()
            if (!PKG.matches(pkg) || userId == null || userId < 0) {
                println("@@err supported=false reason=invalid_args")
                return
            }
            val pm = getPackageManager()
            val getM = pm.javaClass.getMethod("getBlockUninstallForUser", String::class.java, Int::class.javaPrimitiveType)
            when (op) {
                "get" -> {
                    val cur = getM.invoke(pm, pkg, userId) as Boolean
                    println("@@ok supported=true blocked=$cur")
                }
                "set" -> {
                    if (args.size < 4) {
                        println("@@err supported=false reason=missing_bool")
                        return
                    }
                    val target = args[3].toBooleanStrictOrNull()
                    if (target == null) {
                        println("@@err supported=false reason=invalid_bool")
                        return
                    }
                    val setM = pm.javaClass.getMethod(
                        "setBlockUninstallForUser",
                        String::class.java,
                        Boolean::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType,
                    )
                    setM.invoke(pm, pkg, target, userId)
                    val verified = getM.invoke(pm, pkg, userId) as Boolean
                    println("@@ok supported=true blocked=$verified")
                }
                else -> println("@@err supported=false reason=unknown_op")
            }
        } catch (e: InvocationTargetException) {
            val cause = e.targetException ?: e
            println("@@err supported=false reason=${cause.javaClass.simpleName}:${sanitize(cause.message)}")
        } catch (e: Throwable) {
            println("@@err supported=false reason=${e.javaClass.simpleName}:${sanitize(e.message)}")
        }
    }

    private fun getPackageManager(): Any {
        val sm = Class.forName("android.os.ServiceManager")
        val binder = sm.getMethod("getService", String::class.java).invoke(null, "package") as? IBinder
            ?: error("package binder null")
        val stub = Class.forName("android.content.pm.IPackageManager\$Stub")
        return stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            ?: error("IPackageManager null")
    }

    private fun sanitize(msg: String?): String =
        msg.orEmpty().replace('\n', ' ').replace('\r', ' ').take(120)
}
