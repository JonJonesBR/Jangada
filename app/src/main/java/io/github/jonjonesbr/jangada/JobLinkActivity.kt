package io.github.jonjonesbr.jangada

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Tela sem aparência que recebe os links `jangada://job` (ver [JobDeepLink]). Monta uma intent nova
 * só com o agente e a pasta do link, abre o chat e sai. Link que não se entende abre a tela inicial.
 */
class JobLinkActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val target = JobDeepLink.parse(intent.dataString)
        val home = Intent(this, HomeActivity::class.java)
        if (target == null) {
            startActivity(home)
        } else {
            val chat = Intent(this, ChatActivity::class.java)
                .putExtra(ChatActivity.EXTRA_AGENT_ID, target.agentId)
                .putExtra(ChatActivity.EXTRA_FOLDER, target.folder)
            // App fechado: a tela inicial fica embaixo, para o Voltar levar a ela (como em ReturnActivity).
            if (isTaskRoot) startActivities(arrayOf(home, chat)) else startActivity(chat)
        }
        finish()
        overridePendingTransition(0, 0)
    }
}
