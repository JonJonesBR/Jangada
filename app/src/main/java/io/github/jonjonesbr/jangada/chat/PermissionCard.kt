package io.github.jonjonesbr.jangada.chat

import android.content.Context
import io.github.jonjonesbr.jangada.R

/**
 * O que o cartão de um pedido de permissão mostra: opções, textos e risco. A tela do celular, o aviso
 * e o painel do computador usam esta mesma regra, para não oferecerem coisas diferentes no mesmo pedido.
 */
object PermissionCard {

    /** Texto de uma opção: um recurso traduzido (com [arg], quando ele pede) ou o nome dado pelo agente. */
    data class Label(val res: Int?, val arg: String? = null, val plain: String = "") {
        fun resolve(context: Context): String = when {
            res == null -> plain
            arg != null -> context.getString(res, arg)
            else -> context.getString(res)
        }
    }

    private fun isPlan(item: ChatItem.Permission) = item.toolName == ChatEngine.PLAN_TOOL

    /** Texto do botão. "Sempre permitir" diz o que libera; só o Claude Code (com ferramenta) muda. */
    fun label(item: ChatItem.Permission, option: PermissionOption): Label = when (option.kind) {
        PermissionOption.Kind.ALLOW_ONCE -> Label(
            when {
                isPlan(item) -> R.string.chat_plan_approve
                item.questions.isNotEmpty() -> R.string.chat_question_answer
                else -> R.string.chat_allow
            },
        )
        PermissionOption.Kind.REJECT_ONCE -> Label(
            when {
                isPlan(item) -> R.string.chat_plan_keep
                item.questions.isNotEmpty() -> R.string.chat_question_skip
                else -> R.string.chat_deny
            },
        )
        PermissionOption.Kind.ALLOW_ALWAYS -> when {
            ChatEngine.isShellTool(item.toolName) -> Label(R.string.chat_allow_always_command)
            item.toolName.isNotEmpty() -> Label(R.string.chat_allow_always_tool, item.title)
            else -> Label(R.string.chat_allow_always)
        }
        PermissionOption.Kind.REJECT_ALWAYS -> Label(R.string.chat_deny_always)
        // Tipo desconhecido: o nome que o agente deu (o app não sabe o que a opção faz).
        PermissionOption.Kind.OTHER -> Label(null, plain = option.label.ifEmpty { option.id })
    }

    /** Motivo de risco, traduzido (linha "⚠ Alto risco: …"). */
    fun riskLabel(reason: PermissionRisk.Reason): Int = when (reason) {
        PermissionRisk.Reason.PUSH -> R.string.chat_risk_push
        PermissionRisk.Reason.MERGE -> R.string.chat_risk_merge
        PermissionRisk.Reason.TAG -> R.string.chat_risk_tag
        PermissionRisk.Reason.RELEASE -> R.string.chat_risk_release
        PermissionRisk.Reason.API -> R.string.chat_risk_api
        PermissionRisk.Reason.WORKFLOW -> R.string.chat_risk_workflow
        PermissionRisk.Reason.DELETE -> R.string.chat_risk_delete
        PermissionRisk.Reason.OUTSIDE -> R.string.chat_risk_outside
        PermissionRisk.Reason.SHELL_PIPE -> R.string.chat_risk_shell_pipe
    }

    /** Risco do pedido no projeto [project]. Plano e pergunta não rodam nada: nunca são de alto risco. */
    fun risk(item: ChatItem.Permission, project: String?): PermissionRisk.Analysis {
        if (isPlan(item) || item.questions.isNotEmpty()) return PermissionRisk.Analysis(emptyList(), emptyList())
        val command = item.summary.ifBlank { item.title }
        // Edição/escrita não traz cwd: o próprio comando é o caminho do arquivo (vale para "fora do projeto").
        return PermissionRisk.analyze(command, PermissionRisk.workPath(item.workdir, item.toolName, command), project)
    }

    /**
     * Opções que viram botão, com Permitir e Recusar na frente. "Sempre" some no ACP ([acp]) e em alto
     * risco. Tipo fora do protocolo também: no ACP ele pode liberar amplo (allow_session), e em alto
     * risco não passaria pela confirmação.
     */
    fun offered(item: ChatItem.Permission, acp: Boolean, high: Boolean): List<PermissionOption> =
        item.options.filter { option ->
            when (option.kind) {
                PermissionOption.Kind.ALLOW_ONCE, PermissionOption.Kind.REJECT_ONCE, PermissionOption.Kind.REJECT_ALWAYS -> true
                PermissionOption.Kind.ALLOW_ALWAYS, PermissionOption.Kind.OTHER -> !acp && !high
            }
        }.sortedBy { option ->
            when (option.kind) {
                PermissionOption.Kind.ALLOW_ONCE -> 0
                PermissionOption.Kind.REJECT_ONCE -> 1
                else -> 2
            }
        }
}
