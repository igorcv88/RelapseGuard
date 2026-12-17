package io.github.igorcv88.relapseguard.lab

import android.app.Activity
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

/**
 * Tela estática; não lê dados, não usa rede, não pede permissões. A variante ".social" mostra um
 * cabeçalho com o nome sintético recebido no extra "profile" (como a barra de um perfil) e um
 * campo de busca, para os testes do detector. Ela grava em files/diag (legível só pelo app e por
 * root) o próprio estado: em primeiro plano, foco do campo e tamanho do texto, nunca o texto, e o
 * ciclo de vida (contadores de create/start/resume/pause/stop, foco de janela, último evento e
 * erro de inicialização) para o harness distinguir falha de abertura de falha do detector.
 */
class LabActivity : Activity() {
    private var foreground = false
    private var focus = false
    private var textLen = 0
    private var window = false
    private var error = 0
    private var last = "none"
    private val counts = linkedMapOf("created" to 0, "started" to 0, "resumed" to 0, "paused" to 0, "stopped" to 0)

    private fun b(v: Boolean) = if (v) 1 else 0

    private fun diag(event: String? = null) {
        if (event != null) {
            counts[event]?.let { counts[event] = it + 1 }
            last = event
        }
        val life = counts.entries.joinToString(" ") { "${it.key}=${it.value}" }
        runCatching {
            File(filesDir, "diag").writeText(
                "foreground=${b(foreground)} focus=${b(focus)} text_len=$textLen $life window=${b(window)} error=$error last=$last\n",
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        diag("created")
        try {
            build()
        } catch (e: RuntimeException) {
            error = 1
            last = "error_" + e.javaClass.simpleName
            diag()
            throw e
        }
    }

    private fun build() {
        if (!packageName.endsWith(".social")) {
            setContentView(TextView(this).apply { text = "RelapseGuard lab fixture: $packageName" })
            return
        }
        val profile = intent.getStringExtra("profile")
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(32, 48, 32, 32)
                addView(TextView(context).apply {
                    text = profile ?: "lab social"
                    textSize = 22f
                    gravity = Gravity.START
                })
                addView(EditText(context).apply {
                    hint = "Buscar"
                    isSingleLine = true
                    setOnFocusChangeListener { _, has -> focus = has; diag() }
                    addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                        override fun afterTextChanged(s: Editable?) { textLen = s?.length ?: 0; diag() }
                    })
                    if (intent.getBooleanExtra("search", false)) requestFocus()
                })
                addView(TextView(context).apply { text = "Conteúdo sintético de laboratório." })
            },
        )
    }

    override fun onStart() {
        super.onStart()
        diag("started")
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        diag("resumed")
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        window = hasFocus
        diag(if (hasFocus) "window_focus" else "window_blur")
    }

    override fun onPause() {
        foreground = false
        diag("paused")
        super.onPause()
    }

    override fun onStop() {
        diag("stopped")
        super.onStop()
    }
}
