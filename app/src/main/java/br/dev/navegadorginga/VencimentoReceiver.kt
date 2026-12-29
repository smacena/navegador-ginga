package br.dev.navegadorginga

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Alarme inexacto de vencimento da sessao (correcao M2 da
 * auditoria da 0.3.5).
 *
 * O tique de 1 s da MainActivity roda em Handler: com a CPU
 * dormindo (Doze, tela desligada) ele nao roda, e o servico em
 * primeiro plano + notificacao ficavam alem do prazo que o
 * Sandro escolheu. A MainActivity agenda um alarme inexacto
 * setAndAllowWhileIdle (sem permissao nova, sem exact alarm,
 * sem wake lock) para o instante do vencimento; este receiver
 * acorda o processo e chama o callback registrado, que fecha
 * a sessao se o prazo venceu (ou reagenda, se ele estendeu).
 *
 * Limites honestos: alarme inexacto pode atrasar minutos em
 * Doze profundo (o sistema agrupa e limita alarmes
 * allow-while-idle), entao o fechamento pode passar um pouco
 * do prazo — comando ja recusa por prazo vencido mesmo antes
 * do fechamento formal, e o primeiro sinal de acordar
 * (onResume/tique) fecha tambem. Sem callback (activity
 * destruida/processo novo), a sessao ja morreu junto: nada a
 * fechar, e nada ressuscita sessao.
 */
class VencimentoReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action != ACAO_VENCER) return
        aoVencer?.invoke()
    }

    companion object {
        const val ACAO_VENCER =
            "br.dev.navegadorginga.VENCIMENTO_SESSAO"

        /**
         * Como fechar/reagendar de verdade (MainActivity
         * registra ao abrir a sessao, limpa ao fechar/destruir).
         * O receiver so chama; nao conhece sessao nem servidor.
         */
        @Volatile
        var aoVencer: (() -> Unit)? = null
    }
}
