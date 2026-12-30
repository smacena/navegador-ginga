package br.dev.navegadorginga

/**
 * Logica pura do ciclo de vida do fundo das extensoes
 * (incremento 4: fundo vivo com o app minimizado, bateria,
 * Doze, morte de processo, service worker emulado que dorme
 * e acorda por evento).
 *
 * Nada aqui toca Android: o HospedeiroExtensoes e o
 * ExtensaoService executam as decisoes; esta camada decide,
 * para poder ser testada em centenas de casos sem aparelho.
 *
 * Semantica combinada (declarada tambem no README e na
 * notificacao):
 * - Extensao ligada com service_worker = fundo precisa viver
 *   minimizado: servico em primeiro plano proprio da extensao
 *   (separado do servico da sessao de controle; parar um nao
 *   para o outro), notificacao visivel em pt-BR com acao de
 *   parar, START_NOT_STICKY (processo morto nao ressuscita
 *   sozinho; so reabrir o app religa).
 * - Parar pela notificacao encerra os fundos e o servico ate
 *   ele reabrir o app; as extensoes continuam "ligadas" no
 *   registro. Fechar o app (voltar ate sair ou tirar dos
 *   recentes) tambem encerra. Minimizar nao encerra.
 * - Fundo ocioso de verdade dorme (como o service worker do
 *   MV3) e acorda por evento (alarme, mensagem, aba, menu);
 *   porta longa aberta e sessao de depuracao seguram vivo.
 * - Nenhuma permissao nova: so as ja declaradas
 *   (FOREGROUND_SERVICE, FOREGROUND_SERVICE_SPECIAL_USE,
 *   POST_NOTIFICATIONS declarada sem pedir em runtime).
 *   Alarme do Android inexacto (setAndAllowWhileIdle), sem
 *   exact alarm e sem wake lock.
 */
object CicloVida {

    /** Onde o app esta, do ponto de vista do fundo. */
    enum class EstadoApp { VISIVEL, MINIMIZADO, TELA_DESLIGADA }

    /** Onde o fundo de uma extensao esta. */
    enum class EstadoFundo {
        DESLIGADO, // extensao desligada ou sem service_worker
        LIGANDO, // WebView criada, pagina ainda carregando
        VIVO, // fundo de pe, respondendo
        DORMINDO, // ocioso: WebView destruida, acorda por evento
        PARADO_PELO_USUARIO, // parou pela notificacao/fechou
    }

    /** Teto do polling de manutencao por estado (anti busy-loop). */
    const val TETO_POLLING_VISIVEL_MS = 20_000L
    const val TETO_POLLING_MINIMIZADO_MS = 5 * 60_000L
    const val TETO_POLLING_TELA_DESLIGADA_MS = 15 * 60_000L

    /** Piso do atraso de manutencao: nunca busy-loop. */
    const val ATRASO_MINIMO_MANUTENCAO_MS = 250L

    /**
     * Fundo sem atividade da ponte, sem porta longa e sem
     * sessao de depuracao, com o app fora da tela, dorme apos
     * este tempo. Bem mais conservador que os ~30 s do MV3:
     * nao enxergamos o trafego do WebSocket da extensao com o
     * servidor dela (o Chrome estende a vida do service
     * worker com atividade de WebSocket; nos nao vemos essa
     * atividade), entao dormir cedo cortaria a conexao dela
     * em silencio. 30 min sem nenhum sinal visivel ao
     * hospedeiro e o compromisso; acordar por evento religa e
     * a extensao reconecta pelo caminho normal dela.
     */
    const val OCIOSO_PARA_DORMIR_MS = 30 * 60_000L

    /** Alarme tao perto assim segura o fundo acordado. */
    const val ALARME_PERTO_SEGURA_MS = 10 * 60_000L

    /**
     * Teto de vida continua do fundo: passado isto, reinicia
     * limpo (onSuspend, WebView nova, storage/alarmes/DNR
     * restaurados do disco) num momento ocioso, sem porta
     * longa nem sessao de depuracao. Evita vazamento lento de
     * memoria do renderer virar morte sem aviso.
     */
    const val TETO_VIDA_FUNDO_MS = 12 * 60 * 60_000L
    const val OCIOSO_PARA_REINICIAR_MS = 5 * 60_000L

    /**
     * Heartbeat do hospedeiro no fundo (evaluateJavascript
     * vazio): acorda a thread JS e da chance aos timers e ao
     * keepalive da propria extensao rodarem quando a CPU esta
     * acordada. Nao fingimos ser a extensao nem tocamos no
     * WebSocket dela; e so um empurrao no renderer. Nao conta
     * como atividade para o sono (senao nunca dormiria).
     */
    const val HEARTBEAT_MINIMIZADO_MS = 4 * 60_000L

    /**
     * Teto para o fundo terminar de carregar: passado isto
     * sem onPageFinished, o hospedeiro reinicia o fundo em
     * vez de deixar a fila esperando para sempre.
     */
    const val LIGANDO_TETO_MS = 2 * 60_000L

    /**
     * Atraso para religar o fundo apos morte do renderer
     * (bug 0.8.0): religar em 350 ms sem freio vira ciclo
     * morrer-religar que produz "erros continuos" e pode
     * escalar para o sistema matar o processo. Backoff
     * crescente e teto: depois de 5 mortes seguidas sem o
     * fundo ficar vivo, nao religa sozinho (null) — fica
     * dormindo e acorda por evento/reabertura, com
     * diagnostico. Morte isolada continua religando rapido.
     */
    fun atrasoReligarRenderer(mortesSeguidas: Int): Long? =
        when (mortesSeguidas) {
            1 -> 350L
            2 -> 2_000L
            3 -> 10_000L
            4 -> 60_000L
            5 -> 300_000L
            else -> null
        }

    fun deveReiniciarLigando(
        estado: EstadoFundo,
        ligadoDesdeMs: Long,
        agoraMs: Long,
    ): Boolean =
        estado == EstadoFundo.LIGANDO &&
            agoraMs - ligadoDesdeMs >= LIGANDO_TETO_MS

    /** Capacidade e validade da fila de eventos do fundo dormindo. */
    const val FILA_CAPACIDADE = 64
    const val FILA_VALIDADE_MS = 10 * 60_000L

    /** So quem declara service_worker precisa de fundo vivo. */
    fun precisaFundo(serviceWorker: String?): Boolean =
        !serviceWorker.isNullOrBlank()

    data class DecisaoServico(val manter: Boolean, val motivo: String)

    /**
     * O servico em primeiro plano da extensao fica de pe
     * enquanto houver extensao ligada que precise de fundo,
     * ele nao tiver parado pela notificacao e o app nao
     * estiver encerrando. App visivel ou minimizado nao muda
     * a decisao: subir o servico so ao minimizar esbarraria
     * na restricao do Android 12+ de iniciar servico em
     * primeiro plano com o app ja em segundo plano; ele sobe
     * com o app na tela (abrir o app ou ligar a extensao) e
     * a notificacao honesta fica visivel o tempo todo.
     */
    fun decidirServico(
        quantidadeComFundo: Int,
        paradoPeloUsuario: Boolean,
        encerrando: Boolean,
    ): DecisaoServico = when {
        encerrando ->
            DecisaoServico(false, "app encerrando")
        paradoPeloUsuario ->
            DecisaoServico(false, "parado pelo usuario na notificacao")
        quantidadeComFundo <= 0 ->
            DecisaoServico(false, "nenhuma extensao ligada com fundo")
        else ->
            DecisaoServico(
                true,
                "$quantidadeComFundo extensao(oes) ligada(s) com fundo",
            )
    }

    fun tetoPollingMs(estado: EstadoApp): Long = when (estado) {
        EstadoApp.VISIVEL -> TETO_POLLING_VISIVEL_MS
        EstadoApp.MINIMIZADO -> TETO_POLLING_MINIMIZADO_MS
        EstadoApp.TELA_DESLIGADA -> TETO_POLLING_TELA_DESLIGADA_MS
    }

    /**
     * Atraso ate a proxima manutencao (conferir alarmes,
     * sono, teto de vida, heartbeat): o menor entre o teto do
     * estado e o proximo prazo conhecido (alarme da extensao
     * ou prazo interno), nunca negativo e nunca busy-loop.
     * Prazo vencido = manutencao ja (atraso minimo).
     */
    fun atrasoManutencaoMs(
        estado: EstadoApp,
        agoraMs: Long,
        proximoAlarmeMs: Long?,
        proximoPrazoInternoMs: Long?,
    ): Long {
        var atraso = tetoPollingMs(estado)
        for (prazo in listOfNotNull(proximoAlarmeMs, proximoPrazoInternoMs)) {
            val atePrazo = prazo - agoraMs
            if (atePrazo < atraso) atraso = atePrazo
        }
        return atraso.coerceAtLeast(ATRASO_MINIMO_MANUTENCAO_MS)
    }

    /** Heartbeat so fora da tela; visivel nao precisa. */
    fun intervaloHeartbeatMs(estado: EstadoApp): Long? = when (estado) {
        EstadoApp.VISIVEL -> null
        EstadoApp.MINIMIZADO, EstadoApp.TELA_DESLIGADA ->
            HEARTBEAT_MINIMIZADO_MS
    }

    /**
     * Instante (relogio elapsed) do alarme inexacto do Android
     * que acorda o processo para entregar o proximo alarme da
     * extensao, ou null sem alarme. Inexacto de proposito
     * (setAndAllowWhileIdle, sem permissao nova): em Doze
     * profundo o sistema agrupa e pode atrasar minutos — o
     * alarme da extensao e entregue no primeiro acordar, uma
     * vez so, sem duplicar. Nunca agenda no passado.
     */
    fun instanteAlarmeAndroidMs(
        agoraElapsedMs: Long,
        agoraParedeMs: Long,
        proximoAlarmeParedeMs: Long?,
    ): Long? {
        val proximo = proximoAlarmeParedeMs ?: return null
        val alvo = agoraElapsedMs + (proximo - agoraParedeMs)
        return maxOf(alvo, agoraElapsedMs + 500L)
    }

    /** Retrato de um fundo para decidir sono/reinicio. */
    data class SituacaoFundo(
        val estadoApp: EstadoApp,
        val ligadoDesdeMs: Long,
        val ultimaAtividadeMs: Long,
        val portasLongas: Int,
        val sessoesDebugger: Int,
        val proximoAlarmeMs: Long?,
    )

    /**
     * Dorme so ocioso de verdade e fora da tela: sem porta
     * longa (porta aberta segura vivo, como no MV3), sem
     * sessao de depuracao, sem atividade visivel ao
     * hospedeiro ha OCIOSO_PARA_DORMIR_MS e sem alarme perto
     * (acordar so para dormir de novo e churn de bateria).
     */
    fun deveDormir(situacao: SituacaoFundo, agoraMs: Long): Boolean {
        if (situacao.estadoApp == EstadoApp.VISIVEL) return false
        if (situacao.portasLongas > 0) return false
        if (situacao.sessoesDebugger > 0) return false
        if (agoraMs - situacao.ultimaAtividadeMs < OCIOSO_PARA_DORMIR_MS) {
            return false
        }
        val alarme = situacao.proximoAlarmeMs
        if (alarme != null && alarme - agoraMs in 0..ALARME_PERTO_SEGURA_MS) {
            return false
        }
        return true
    }

    /**
     * Reinicio limpo pelo teto de vida: fundo velho demais,
     * num momento ocioso e sem nada segurando (porta/depuracao).
     * Vale tambem com o app visivel se estiver ocioso, para
     * nao reiniciar no meio de uma tarefa.
     */
    fun deveReiniciarPorTeto(
        situacao: SituacaoFundo,
        agoraMs: Long,
    ): Boolean {
        if (situacao.portasLongas > 0) return false
        if (situacao.sessoesDebugger > 0) return false
        if (agoraMs - situacao.ligadoDesdeMs < TETO_VIDA_FUNDO_MS) {
            return false
        }
        return agoraMs - situacao.ultimaAtividadeMs >=
            OCIOSO_PARA_REINICIAR_MS
    }

    /**
     * Evento que acorda o fundo dormindo (como o MV3 acorda o
     * service worker por evento com ouvinte). Eventos gerados
     * pelo proprio hospedeiro no nascimento (onStartup/
     * onInstalled/onSuspend) nao acordam: eles sao o
     * resultado de acordar, nao o gatilho.
     */
    fun eventoAcordaFundo(nomeEvento: String): Boolean = when {
        nomeEvento == "alarms.onAlarm" -> true
        nomeEvento == "runtime.onMessage" -> true
        nomeEvento == "runtime.onConnect" -> true
        nomeEvento == "contextMenus.onClicked" -> true
        nomeEvento == "action.onClicked" -> true
        nomeEvento == "storage.onChanged" -> true
        nomeEvento.startsWith("tabs.") -> true
        nomeEvento.startsWith("tabGroups.") -> true
        nomeEvento.startsWith("webNavigation.") -> true
        nomeEvento.startsWith("windows.") -> true
        nomeEvento.startsWith("debugger.") -> true
        else -> false
    }

    /** Transicoes validas do fundo; o resto e bug do hospedeiro. */
    fun transicaoValida(de: EstadoFundo, para: EstadoFundo): Boolean {
        if (de == para) return true
        return when (de) {
            EstadoFundo.DESLIGADO -> para in setOf(
                EstadoFundo.LIGANDO, EstadoFundo.PARADO_PELO_USUARIO,
            )
            EstadoFundo.LIGANDO -> para in setOf(
                EstadoFundo.VIVO, EstadoFundo.DESLIGADO,
                EstadoFundo.PARADO_PELO_USUARIO, EstadoFundo.DORMINDO,
            )
            EstadoFundo.VIVO -> para in setOf(
                EstadoFundo.DORMINDO, EstadoFundo.DESLIGADO,
                EstadoFundo.PARADO_PELO_USUARIO, EstadoFundo.LIGANDO,
            )
            EstadoFundo.DORMINDO -> para in setOf(
                EstadoFundo.LIGANDO, EstadoFundo.DESLIGADO,
                EstadoFundo.PARADO_PELO_USUARIO,
            )
            EstadoFundo.PARADO_PELO_USUARIO -> para in setOf(
                EstadoFundo.LIGANDO, EstadoFundo.DESLIGADO,
            )
        }
    }

    /**
     * Fila de entregas para o fundo dormindo/ligando: evento e
     * mensagem esperam o fundo acordar, sem duplicar (mesma
     * chave substitui), sem crescer sem teto (descarta o mais
     * antigo e conta) e sem entregar velharia (validade).
     * Mensagem com resposta usa chave unica, entao nao e
     * deduplicada contra outra; alarme usa o nome, entao o
     * mesmo alarme nao entra duas vezes.
     */
    class Fila<T>(
        private val capacidade: Int = FILA_CAPACIDADE,
        private val validadeMs: Long = FILA_VALIDADE_MS,
    ) {
        private data class Item<T>(
            val chave: String,
            val valor: T,
            val entrouMs: Long,
        )

        private val itens = ArrayDeque<Item<T>>()

        /** Quantos itens caíram por teto/validade (diagnostico). */
        var descartados: Int = 0
            private set

        val tamanho: Int get() = itens.size

        @Synchronized
        fun enfileirar(chave: String, valor: T, agoraMs: Long) {
            itens.removeAll { it.chave == chave }
            while (itens.size >= capacidade && itens.isNotEmpty()) {
                itens.removeFirst()
                descartados++
            }
            if (capacidade > 0) {
                itens.addLast(Item(chave, valor, agoraMs))
            } else {
                descartados++
            }
        }

        /** Tira tudo que ainda vale, na ordem de chegada. */
        @Synchronized
        fun drenar(agoraMs: Long): List<T> {
            val validos = mutableListOf<T>()
            while (itens.isNotEmpty()) {
                val item = itens.removeFirst()
                if (agoraMs - item.entrouMs <= validadeMs) {
                    validos += item.valor
                } else {
                    descartados++
                }
            }
            return validos
        }

        @Synchronized
        fun limpar() {
            itens.clear()
        }
    }

    /**
     * Semaforo de titulares do servico: o servico sobe no
     * primeiro titular e desce quando o ultimo sai. Contagem
     * nunca negativa; liberar sem adquirir nao desce nada.
     */
    class SemaforoServico {
        var titulares: Int = 0
            private set

        /** True se este adquirir e o que deve subir o servico. */
        @Synchronized
        fun adquirir(): Boolean {
            titulares++
            return titulares == 1
        }

        /** True se este liberar e o que deve descer o servico. */
        @Synchronized
        fun liberar(): Boolean {
            if (titulares <= 0) return false
            titulares--
            return titulares == 0
        }

        @Synchronized
        fun zerar() {
            titulares = 0
        }
    }

    /** Operacao pedida pela extensao, para decidir fora da tela. */
    enum class Operacao {
        MENSAGEM, ALARME, STORAGE, REDE_DO_FUNDO,
        CAPTURA_ABA_VISIVEL, CAPTURA_CDP, INPUT_CDP,
        RENDERIZACAO, ABRIR_PAINEL,
    }

    enum class Desfecho { EXECUTA, ERRO_CLARO, PAUSA }

    /**
     * O que continua, o que pausa e o que erra claro com o
     * app minimizado/tela desligada:
     * - Fundo, rede, alarmes, mensagens e storage continuam
     *   (e o ponto do servico).
     * - Renderizacao pausa fora da tela (o Android nao
     *   desenha janela escondida; fingir que desenha entrega
     *   imagem velha).
     * - Captura da aba visivel fora da tela erra claro em vez
     *   de entregar bitmap velho/em branco como se fosse a
     *   pagina atual. Captura via CDP com a tela desligada
     *   tambem erra; minimizado tenta (renderer mantido
     *   importante e aba ativa sem pausa com sessao de
     *   depuracao), com o prazo do metodo como cinto.
     * - Input via CDP executa mesmo em aba atras/minimizado
     *   (como no Chrome, o alvo e o renderer); se o renderer
     *   pausado nao responder, o prazo do metodo erra claro.
     * - Abrir painel com a tela desligada pausa ate voltar
     *   (painel e interface para ele; nao acorda a tela).
     */
    fun decidirOperacao(
        operacao: Operacao,
        estado: EstadoApp,
        abaAtras: Boolean,
    ): Desfecho = when (operacao) {
        Operacao.MENSAGEM, Operacao.ALARME, Operacao.STORAGE,
        Operacao.REDE_DO_FUNDO, Operacao.INPUT_CDP ->
            Desfecho.EXECUTA
        Operacao.CAPTURA_ABA_VISIVEL ->
            if (estado == EstadoApp.VISIVEL && !abaAtras) {
                Desfecho.EXECUTA
            } else {
                Desfecho.ERRO_CLARO
            }
        Operacao.CAPTURA_CDP ->
            if (estado == EstadoApp.TELA_DESLIGADA) {
                Desfecho.ERRO_CLARO
            } else {
                Desfecho.EXECUTA
            }
        Operacao.RENDERIZACAO ->
            if (estado == EstadoApp.VISIVEL) {
                Desfecho.EXECUTA
            } else {
                Desfecho.PAUSA
            }
        Operacao.ABRIR_PAINEL ->
            if (estado == EstadoApp.TELA_DESLIGADA) {
                Desfecho.PAUSA
            } else {
                Desfecho.EXECUTA
            }
    }

    /**
     * Aba ativa ao minimizar: pausa como qualquer app fora da
     * tela, exceto quando ha trabalho delegado vivo — sessao
     * de controle aberta (regime da 0.3.5) ou extensao com
     * sessao de depuracao anexada e servico de fundo de pe
     * (a automacao dela continua minimizado; pausar o
     * renderer no meio quebraria clique/screenshot em
     * silencio). Custo de bateria declarado: renderer da aba
     * ativa acordado enquanto a sessao de depuracao viver.
     */
    fun pausarAbaAtivaAoMinimizar(
        sessaoControleAtiva: Boolean,
        depuracaoComSessao: Boolean,
        servicoFundoAtivo: Boolean,
    ): Boolean =
        !(sessaoControleAtiva || (depuracaoComSessao && servicoFundoAtivo))

    /** O que a recuperacao ao reabrir o app faz, sem excecao. */
    data class PlanoRecuperacao(
        val religarFundo: Boolean,
        val dispararOnStartup: Boolean,
        val dispararOnInstalled: Boolean,
        val depuracaoLigada: Boolean,
        val ressuscitarSessoesCdp: Boolean,
        val entregarAlarmesVencidos: Boolean,
        val restaurarStorage: Boolean,
        val restaurarDnr: Boolean,
        val religarServico: Boolean,
    )

    /**
     * Reabrir o app depois de processo morto, Doze longo ou
     * parada pela notificacao: fundo religa (reabrir e o
     * consentimento), onStartup dispara, onInstalled so se
     * ficou pendente de instalacao/atualizacao, storage e
     * DNR voltam do disco, alarmes vencidos no meio sao
     * entregues uma vez (periodico coalescido, sem rajada de
     * atrasados). Depuracao NUNCA volta ligada e sessao CDP
     * NUNCA ressuscita: depurar e decisao dele a cada abertura.
     */
    fun planoRecuperacao(
        extensaoLigada: Boolean,
        precisaDeFundo: Boolean,
        instalacaoPendente: Boolean,
    ): PlanoRecuperacao {
        val fundo = extensaoLigada && precisaDeFundo
        return PlanoRecuperacao(
            religarFundo = fundo,
            dispararOnStartup = fundo,
            dispararOnInstalled = fundo && instalacaoPendente,
            depuracaoLigada = false,
            ressuscitarSessoesCdp = false,
            entregarAlarmesVencidos = extensaoLigada,
            restaurarStorage = extensaoLigada,
            restaurarDnr = extensaoLigada,
            religarServico = fundo,
        )
    }

    /**
     * Custo de bateria declarado (modelo, nao medicao): quantas
     * manutencoes do hospedeiro por hora no teto do estado e
     * quantas acordadas do Android o alarme periodico mais
     * curto pediria. O custo real dominante e o da propria
     * extensao (WebSocket, timers dela) e o do renderer da
     * aba com sessao de depuracao; so o aparelho mede. Sem
     * busy-loop: manutencao e um Handler com atraso, e com a
     * CPU dormindo ele nem roda (quem acorda e o alarme
     * inexacto, agrupado pelo sistema).
     */
    data class CustoEstimado(
        val manutencoesPorHora: Int,
        val acordadasAndroidPorHora: Int,
        val rotulo: String,
    )

    fun custoEstimado(
        estado: EstadoApp,
        periodoAlarmeMaisCurtoMinutos: Double?,
    ): CustoEstimado {
        val manutencoes = (3_600_000L / tetoPollingMs(estado)).toInt()
        val acordadas = periodoAlarmeMaisCurtoMinutos
            ?.takeIf { it > 0 }
            ?.let { (60.0 / it).toInt().coerceAtLeast(1) }
            ?: 0
        val onde = when (estado) {
            EstadoApp.VISIVEL -> "app na tela"
            EstadoApp.MINIMIZADO -> "app minimizado"
            EstadoApp.TELA_DESLIGADA -> "tela desligada"
        }
        return CustoEstimado(
            manutencoesPorHora = manutencoes,
            acordadasAndroidPorHora = acordadas,
            rotulo = "$onde: ate $manutencoes conferencias/h do " +
                "hospedeiro" +
                if (acordadas > 0) {
                    ", ate $acordadas acordadas/h pedidas ao " +
                        "Android pelo alarme mais curto (o sistema " +
                        "agrupa em Doze)"
                } else {
                    ", nenhuma acordada pedida ao Android"
                } +
                "; sem wake lock e sem busy-loop",
        )
    }

    /** Titulo da notificacao do servico (honesto, pt-BR). */
    fun tituloNotificacao(nomes: List<String>): String = when {
        nomes.isEmpty() -> "Extensao em segundo plano"
        nomes.size == 1 -> "${nomes[0]} em segundo plano"
        else -> "${nomes.size} extensoes em segundo plano"
    }

    /** Texto da notificacao: o que roda e como parar. */
    fun textoNotificacao(nomes: List<String>): String {
        val quem = when {
            nomes.isEmpty() -> "O fundo da extensao continua"
            nomes.size == 1 -> "O fundo de ${nomes[0]} continua"
            else -> "O fundo de ${nomes.joinToString(", ")} continua"
        }
        return "$quem trabalhando com o app minimizado. " +
            "Toque para abrir o navegador; Parar encerra o " +
            "fundo ate voce reabrir o app."
    }

    fun rotuloEstadoApp(estado: EstadoApp): String = when (estado) {
        EstadoApp.VISIVEL -> "app na tela"
        EstadoApp.MINIMIZADO -> "app minimizado"
        EstadoApp.TELA_DESLIGADA -> "tela desligada"
    }

    fun rotuloEstadoFundo(estado: EstadoFundo): String = when (estado) {
        EstadoFundo.DESLIGADO -> "desligado"
        EstadoFundo.LIGANDO -> "ligando"
        EstadoFundo.VIVO -> "vivo"
        EstadoFundo.DORMINDO -> "dormindo (acorda por evento)"
        EstadoFundo.PARADO_PELO_USUARIO ->
            "parado por voce (volta ao reabrir o app)"
    }
}
