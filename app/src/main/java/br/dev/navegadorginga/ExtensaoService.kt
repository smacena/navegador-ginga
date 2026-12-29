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
 * Servico em primeiro plano do fundo das extensoes
 * (incremento 4).
 *
 * Por que um servico proprio, e nao estender o SessaoService:
 * sao ciclos de vida independentes com semantica diferente.
 * A sessao de controle tem prazo escolhido pelo Sandro e
 * morre no vencimento; o fundo da extensao vive enquanto a
 * extensao estiver ligada. Parar a sessao nao pode matar a
 * extensao, parar a extensao nao pode fechar a sessao, e
 * cada notificacao precisa dizer a verdade sobre o que esta
 * rodando. Um servico so com duas razoes misturaria os dois
 * na mesma notificacao e no mesmo botao de parar.
 *
 * Semantica:
 * - Sobe com o app na tela (abrir o app ou ligar extensao com
 *   service_worker), porque o Android 12+ restringe iniciar
 *   servico em primeiro plano com o app ja em segundo plano.
 *   Fica de pe com o app minimizado/tela desligada, com
 *   notificacao visivel em pt-BR e acao Parar.
 * - Parar na notificacao encerra os fundos e este servico
 *   ate ele reabrir o app; as extensoes continuam ligadas no
 *   registro. Quem encerra de verdade e o hospedeiro, pelo
 *   callback registrado; sem callback (processo/activity ja
 *   mortos), so para o servico — nada ressuscita.
 * - START_NOT_STICKY: processo morto nao ressuscita servico
 *   nem fundo sozinho; so reabrir o app religa.
 * - stopWithTask no manifesto: tirar o app dos recentes
 *   encerra o servico (fechar o app fecha o fundo; minimizar
 *   nao fecha).
 * - Tipo specialUse, como o da sessao: hospedar o fundo de
 *   uma extensao que o dono instalou e ligou nao e nenhum
 *   tipo padrao, e dataSync tem teto de 6 h/dia no Android
 *   15, incompativel com fundo ligado o dia todo. Nenhuma
 *   permissao nova alem das ja declaradas.
 * - Sem wake lock: com a tela desligada a CPU pode dormir
 *   (Doze); quem acorda para alarme da extensao e o alarme
 *   inexacto do Android (AlarmeExtensaoReceiver), agrupado
 *   pelo sistema. POST_NOTIFICATIONS nao e pedido em
 *   runtime: sem ela, no Android 13+ o aviso fica em "Apps
 *   ativos" e o servico roda do mesmo jeito.
 */
class ExtensaoService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == ACAO_PARAR) {
            val parar = aoParar
            pararServico()
            parar?.invoke()
            return START_NOT_STICKY
        }
        val nomes = intent?.getStringArrayListExtra(EXTRA_NOMES)
            ?: arrayListOf()
        try {
            val notificacao = montarNotificacao(nomes)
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
            // Nao subiu (restricao de segundo plano, OEM
            // estranho): nao derruba o app; o hospedeiro
            // registra, o diagnostico mostra servico parado e
            // a proxima abertura do app tenta de novo. Parar ja
            // tambem e a defesa contra o prazo de
            // startForeground do sistema.
            ativo = false
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ativo = false
        super.onDestroy()
    }

    private fun pararServico() {
        ativo = false
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            // ja parado
        }
        stopSelf()
    }

    private fun montarNotificacao(nomes: List<String>): Notification {
        val gerente = getSystemService(NotificationManager::class.java)
        if (gerente.getNotificationChannel(CANAL) == null) {
            gerente.createNotificationChannel(
                NotificationChannel(
                    CANAL,
                    "Extensao em segundo plano",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description =
                        "Aviso visivel enquanto o fundo de uma " +
                        "extensao ligada continua trabalhando " +
                        "com o app minimizado."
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
        val parar = PendingIntent.getService(
            this, 1,
            Intent(this, ExtensaoService::class.java).apply {
                action = ACAO_PARAR
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CANAL)
            .setSmallIcon(R.drawable.ic_escudo)
            .setContentTitle(CicloVida.tituloNotificacao(nomes))
            .setContentText(CicloVida.textoNotificacao(nomes))
            .setStyle(
                Notification.BigTextStyle()
                    .bigText(CicloVida.textoNotificacao(nomes))
            )
            .setContentIntent(abrirApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(
                Notification.Action.Builder(null, "Parar", parar)
                    .build()
            )
            .build()
    }

    companion object {
        const val CANAL = "extensao_fundo"
        private const val ID_NOTIFICACAO = 8772
        const val ACAO_PARAR =
            "br.dev.navegadorginga.PARAR_FUNDO_EXTENSAO"
        private const val EXTRA_NOMES = "nomes"

        /** Servico de pe agora? Lido pelo diagnostico/tela. */
        @Volatile
        var ativo: Boolean = false
            private set

        /**
         * Como encerrar os fundos de verdade (hospedeiro
         * registra ao iniciar, limpa ao encerrar). O servico
         * so chama; nao conhece extensao nem WebView.
         */
        @Volatile
        var aoParar: (() -> Unit)? = null

        fun intent(contexto: Context, nomes: List<String>): Intent =
            Intent(contexto, ExtensaoService::class.java).apply {
                putStringArrayListExtra(
                    EXTRA_NOMES, ArrayList(nomes),
                )
            }
    }
}
