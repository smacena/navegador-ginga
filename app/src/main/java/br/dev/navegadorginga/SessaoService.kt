package br.dev.navegadorginga

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Servico em primeiro plano (foreground service) enquanto a
 * sessao de controle esta aberta (0.3.5).
 *
 * Para que: sem ele, sair do app (ou o Android apertar a
 * memoria) suspendia/mortava o processo e a sessao caia junto —
 * o Sandro tinha que manter o app aberto na tela para a
 * automacao andar. Com o servico, o processo fica vivo e o
 * servidor de controle continua respondendo com o app em
 * segundo plano, com notificacao visivel o tempo todo.
 *
 * Limites honestos, por desenho:
 * - O servico NAO abre, nao renova e nao segura a sessao alem do
 *   prazo: quem manda no prazo e Logic.Sessao na MainActivity
 *   (tique de 1 s fecha ao vencer e para este servico; com a
 *   CPU dormindo, o alarme inexacto de vencimento acorda o
 *   processo para fechar — pode atrasar minutos em Doze
 *   profundo, residual declarado).
 *   START_NOT_STICKY: se o processo morrer, o Android nao
 *   ressuscita o servico nem a sessao — sessao nova so com o
 *   toque dele de novo.
 * - Sem wake lock, de proposito: com a tela desligada o
 *   Android pode dormir a CPU (Doze) e o servidor pode demorar
 *   a responder ate o aparelho acordar. Segurar a CPU acordada
 *   a sessao inteira custaria bateria e nao foi pedido.
 * - Tipo specialUse (Android 14+ exige tipo + permissao do
 *   tipo): o caso — servidor de controle de uma sessao que o
 *   dono abre no aparelho — nao e nenhum dos tipos padrao.
 *   dataSync foi descartado: alem de nao ser sincronizacao de
 *   dados, o Android 15 limita dataSync a 6 h por dia em
 *   segundo plano, o que quebraria sessao longa/"ate desligar".
 * - POST_NOTIFICATIONS nao e pedido em runtime (ele reclama de
 *   pedido de permissao, e o servico nao precisa dela para
 *   rodar): no Android 13+, sem a permissao o aviso do servico
 *   nao aparece na gaveta de notificacoes, so em "Apps ativos"
 *   (Task Manager); o servico roda do mesmo jeito. A permissao
 *   esta declarada no manifesto para ele poder ativar nas
 *   configuracoes do app se quiser a notificacao na gaveta com
 *   o botao Encerrar. O checklist no menu mostra esse estado.
 */
class SessaoService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == ACAO_ENCERRAR) {
            // Botao Encerrar da notificacao: quem fecha a sessao
            // e a MainActivity (dona da sessao e do servidor),
            // pelo callback registrado ao abrir. Sem callback
            // (activity ja morreu), a sessao morreu junto; so
            // para o servico.
            val encerrar = aoEncerrar
            parar()
            encerrar?.invoke()
            return START_NOT_STICKY
        }
        val semPrazo = intent?.getBooleanExtra(EXTRA_SEM_PRAZO, false) ?: false
        val restanteMs = intent?.getLongExtra(EXTRA_RESTANTE_MS, -1L) ?: -1L
        try {
            val notificacao = montarNotificacao(semPrazo, restanteMs)
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    ID_NOTIFICACAO, notificacao,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(ID_NOTIFICACAO, notificacao)
            }
            ativo = true
        } catch (e: Exception) {
            // Nao conseguiu subir (permissao do tipo recusada,
            // OEM estranho): nao derruba o app; a sessao segue
            // sem servico e o checklist/status mostram
            // servico_ativo=false. Parar ja tambem e a melhor
            // defesa contra o prazo de startForeground do
            // sistema quando o start veio de startForegroundService.
            ativo = false
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ativo = false
        super.onDestroy()
    }

    private fun parar() {
        ativo = false
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            // ja parado
        }
        stopSelf()
    }

    private fun montarNotificacao(
        semPrazo: Boolean,
        restanteMs: Long,
    ): Notification {
        val gerente = getSystemService(NotificationManager::class.java)
        if (gerente.getNotificationChannel(CANAL) == null) {
            gerente.createNotificationChannel(
                NotificationChannel(
                    CANAL,
                    "Controle do Ginga",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description =
                        "Aviso visivel enquanto a sessao de controle " +
                        "do Ginga esta aberta."
                    setShowBadge(false)
                }
            )
        }
        val abrirApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val encerrar = PendingIntent.getService(
            this, 1,
            Intent(this, SessaoService::class.java).apply {
                action = ACAO_ENCERRAR
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val construtor = Notification.Builder(this, CANAL)
            .setSmallIcon(R.drawable.ic_escudo)
            .setContentTitle("Controle do Ginga ativo")
            .setContentIntent(abrirApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(
                Notification.Action.Builder(
                    null, "Encerrar sessao", encerrar,
                ).build()
            )
        if (semPrazo || restanteMs < 0) {
            construtor.setContentText(
                "Sessao aberta ate voce desligar. " +
                    "Toque para abrir o navegador."
            )
        } else {
            // Contagem regressiva do proprio sistema (cronometro
            // invertido): nao precisa acordar para atualizar o
            // texto a cada segundo.
            construtor
                .setContentText(
                    "Sessao de controle aberta. " +
                        "Toque para abrir o navegador."
                )
                .setWhen(System.currentTimeMillis() + restanteMs)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
        }
        return construtor.build()
    }

    companion object {
        const val CANAL = "controle_ginga"
        private const val ID_NOTIFICACAO = 8770
        const val ACAO_ENCERRAR =
            "br.dev.navegadorginga.ENCERRAR_SESSAO"
        private const val EXTRA_SEM_PRAZO = "sem_prazo"
        private const val EXTRA_RESTANTE_MS = "restante_ms"

        /** Servico de pe agora? Lido pelo checklist e pelo status. */
        @Volatile
        var ativo: Boolean = false
            private set

        /**
         * Como encerrar a sessao de verdade (MainActivity
         * registra ao abrir, limpa ao fechar/destruir). O
         * servico so chama; nao conhece sessao nem servidor.
         */
        @Volatile
        var aoEncerrar: (() -> Unit)? = null

        fun intent(contexto: Context, semPrazo: Boolean, restanteMs: Long): Intent =
            Intent(contexto, SessaoService::class.java).apply {
                putExtra(EXTRA_SEM_PRAZO, semPrazo)
                putExtra(EXTRA_RESTANTE_MS, restanteMs)
            }
    }
}
