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
 * root) o próprio estado: em primeiro plano, foco do campo e tamanho do texto, nunca o texto.
 */
class LabActivity : Activity() {
    private var foreground = false
    private var focus = false
    private var textLen = 0

    private fun diag() {
        runCatching { File(filesDir, "diag").writeText("foreground=${if (foreground) 1 else 0} focus=${if (focus) 1 else 0} text_len=$textLen\n") }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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

    override fun onResume() {
        super.onResume()
        foreground = true
        diag()
    }

    override fun onPause() {
        foreground = false
        diag()
        super.onPause()
    }
}
