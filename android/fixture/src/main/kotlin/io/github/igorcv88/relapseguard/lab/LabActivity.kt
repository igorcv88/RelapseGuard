package io.github.igorcv88.relapseguard.lab

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Tela estática; não lê dados, não usa rede, não pede permissões. A variante ".social" mostra um
 * cabeçalho com o nome sintético recebido no extra "profile" (como a barra de um perfil) e um
 * campo de busca, para os testes do detector.
 */
class LabActivity : Activity() {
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
                    if (intent.getBooleanExtra("search", false)) requestFocus()
                })
                addView(TextView(context).apply { text = "Conteúdo sintético de laboratório." })
            },
        )
    }
}
