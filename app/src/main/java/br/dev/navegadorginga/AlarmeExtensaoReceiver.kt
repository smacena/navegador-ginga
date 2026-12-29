package br.dev.navegadorginga

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Alarme inexacto do Android para o proximo chrome.alarms da
 * extensao (incremento 4), no mesmo regime do vencimento da
 * sessao: setAndAllowWhileIdle, sem permissao nova, sem exact
 * alarm, sem wake lock.
 *
 * Para que: o polling de manutencao do hospedeiro roda em
 * Handler; com a CPU dormindo (Doze, tela desligada) ele nao
 * roda, e o alarme da extensao so seria entregue quando o
 * aparelho acordasse por outro motivo. Este alarme acorda o
 * processo (que o servico em primeiro plano mantem vivo) no
 * vencimento, entrega o alarme da extensao uma vez e reagenda
 * o proximo.
 *
 * Limites honestos: alarme inexacto pode atrasar minutos em
 * Doze profundo (o sistema agrupa e limita alarmes
 * allow-while-idle), entao a entrega pode passar do horario
 * pedido — nunca duplica e nunca entrega antes. Sem callback
 * (processo novo/activity destruida, ex.: Android matou o
 * processo apesar do servico), nada ressuscita sozinho: o
 * alarme vencido e entregue uma vez, coalescido, quando ele
 * reabrir o app. Reiniciar o aparelho apaga o alarme do
 * Android; reabrir o app reagenda a partir dos alarmes
 * persistidos da extensao.
 */
class AlarmeExtensaoReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action != ACAO_ALARME) return
        aoAcordar?.invoke()
    }

    companion object {
        const val ACAO_ALARME =
            "br.dev.navegadorginga.ALARME_EXTENSAO"

        /**
         * Como entregar/reagendar de verdade (hospedeiro
         * registra ao iniciar, limpa ao encerrar). O receiver
         * so chama; nao conhece extensao nem alarme.
         */
        @Volatile
        var aoAcordar: (() -> Unit)? = null
    }
}
