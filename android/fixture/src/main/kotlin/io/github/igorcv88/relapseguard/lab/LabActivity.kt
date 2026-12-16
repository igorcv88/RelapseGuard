package io.github.igorcv88.relapseguard.lab

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

/** Tela estática; não lê dados, não usa rede, não pede permissões. */
class LabActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply { text = "RelapseGuard lab fixture: $packageName" })
    }
}
