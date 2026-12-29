package br.dev.navegadorginga

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Servidor de controle embutido, enxuto (so java.net, sem framework).
 *
 * Seguranca, conforme o desenho aprovado: desligado por padrao, so
 * escuta durante a sessao que o Sandro abre no celular, e so aceita
 * conexoes da faixa do Tailscale (100.64.0.0/10 ou
 * fd7a:115c:a1e0::/48), conferida no accept, antes de vaga/thread,
 * no endereco remoto E no local. Nao ha token porque ele nao
 * chegaria pelo Tailscale no Android (ver arquitetura).
 *
 * Protocolo: HTTP/1.1 simples.
 *   GET  /status            -> estado da sessao e da pagina
 *   POST /cmd  {"cmd":...}  -> um comando, resposta JSON curta
 *   POST /lote {"cmds":[...]} -> varios comandos, uma ida so
 *
 * Cada pedido carrega a geracao da sessao capturada na chegada e
 * recheca antes de executar (todas as rotas, status incluido) e a
 * cada item do lote: lote da geracao antiga nao continua numa
 * sessao nova. A geracao e capturada no accept, nao na thread que
 * atende, e as vagas sao por geracao (conexao da sessao anterior
 * nao bloqueia a nova). Leitura do pedido tem deadline absoluto;
 * comando e lote tem watchdog que responde 504 JSON no teto (e so
 * fecha o socket se foi ele quem respondeu) e deadline passado a
 * quem executa (esperou na fila alem do teto, e recusado).
 *
 * Escrita da resposta tem graca curta: rota que venceu a corrida
 * de resposta e cliente que para de ler nao bloqueia a vaga para
 * sempre — passado o teto de graca sem a escrita terminar, o
 * socket e fechado (a escrita acorda com erro e a vaga libera).
 * Recusa sem vaga (503) nao escreve nem drena na thread do accept:
 * vai para um executor proprio com fila tetada, para cliente
 * lento/hostil nao travar a aceitacao das proximas conexoes.
 *
 * Conexao que nasce no proprio aparelho nao e a tailnet: remoto
 * igual ao local, ou igual a qualquer endereco proprio do
 * aparelho, e recusado no accept — app local ou pagina aberta no
 * celular nao se passa pelo Ginga conectando no 100.x do proprio
 * celular. Das 4 vagas, no maximo 2 por IP remoto.
 *
 * Resposta vazia nao e desfecho (episodio Epic, 28/12/2026: varias
 * chamadas voltaram curl 52 "Empty reply"): para o cliente
 * legitimo (faixa conferida), os caminhos conhecidos — sessao
 * vencida, fila cheia, confirmacao sem resposta, timeout,
 * excecao, watchdog — escrevem corpo JSON {"ok":false,"erro":...}
 * antes de fechar, e o fechamento e suave (shutdownOutput +
 * drenar o nao lido com teto curto) para o RST nao apagar o JSON
 * da recusa. Nao e promessa absoluta: cliente que some, rede que
 * cai ou processo morto ainda podem deixar chamada sem corpo.
 * Unica
 * excecao deliberada: conexao fora da faixa ou do proprio aparelho
 * e fechada em silencio no accept (nao se conversa com quem nao e
 * a tailnet).
 */
class ControlServer(
    private val porta: Int = PORTA,
    private val sessaoAtiva: () -> Boolean,
    private val geracaoSessao: () -> Long = { 0L },
    private val sessaoValida: (Long) -> Boolean = { sessaoAtiva() },
    // (pedido, geracao, deadlineMs em relogio de parede)
    private val executar: (JSONObject, Long, Long) -> JSONObject,
    private val registrar: (String) -> Unit,
    // Injecao so para o harness de integracao (loopback nao e faixa
    // Tailscale); em producao vale a faixa de verdade nos dois lados.
    private val ipNaFaixa: (String) -> Boolean = { Core.ipTailscale(it) },
    // Idem: harness em loopback tem remoto == local por natureza.
    private val recusarEnderecoProprio: Boolean = true,
    // Servidor morreu sozinho (accept falhou de vez): a UI avisa e
    // fecha a sessao em vez de pintar ligado com a porta fechada.
    private val aoPararInesperado: () -> Unit = {},
    // Injecao so para o harness provar graca de escrita e watchdog
    // sem esperar minutos; em producao valem os tetos reais.
    private val gracaEscritaMs: Long = GRACA_ESCRITA_MS,
    private val tetoComandoMs: Long = 180_000L,
    private val tetoLoteMs: Long = 300_000L,
) {
    // Teto de conexoes simultaneas por geracao de sessao (4, no
    // maximo 2 por IP, teto duro global de 8): sem isso, um
    // processo na tailnet abre threads sem limite e derruba o
    // app (DoS local). Por geracao para conexao da sessao
    // anterior, ainda entregando o JSON dela, nao bloquear a
    // sessao nova com "fila cheia" indevido.
    private val vagas = Logic.LimitadorConexoes()

    // Fecha socket cuja escrita de resposta nao terminou na graca
    // (cliente parou de ler): sem isso a thread da rota — ou a da
    // recusa — bloqueia no write sem teto, segurando a vaga.
    // Nasce no iniciar() e desliga no parar(): pool criado na
    // construcao e nunca desligado vazava a thread do agendador
    // (e as do executor de recusas) pela vida do processo, mesmo
    // com a sessao fechada. Tarefa ja agendada/enfileirada ainda
    // roda apos o shutdown (conexao terminando nao perde a graca);
    // o que nao acontece e aceitar tarefa nova com o servidor
    // parado — quem tenta recebe excecao e fecha o socket.
    @Volatile
    private var agendadorFechamento:
        java.util.concurrent.ScheduledExecutorService? = null

    // Recusa 503 fora da thread do accept, com fila tetada:
    // escrever o JSON e drenar o pedido nao lido (ate ~600 ms, ou
    // a graca de escrita) nao pode travar o accept nem acumular
    // threads num scan. Fila cheia: fecha direto (excecao
    // declarada; o cliente legitimo tenta de novo).
    @Volatile
    private var executorRecusas: java.util.concurrent.ThreadPoolExecutor? =
        null

    /** Pools da sessao: criados ao abrir, desligados ao fechar. */
    private fun criarPools() {
        // Pool anterior que ainda nao desligou (morte inesperada
        // com reabertura rapida) desliga aqui, nao vaza.
        try { agendadorFechamento?.shutdown() } catch (e: Exception) { }
        try { executorRecusas?.shutdown() } catch (e: Exception) { }
        agendadorFechamento =
            java.util.concurrent.Executors.newScheduledThreadPool(1) { fio ->
                Thread(fio, "ginga-fechamento").apply { isDaemon = true }
            }
        executorRecusas = java.util.concurrent.ThreadPoolExecutor(
            2, 2, 30, java.util.concurrent.TimeUnit.SECONDS,
            java.util.concurrent.ArrayBlockingQueue(16),
            { fio -> Thread(fio, "ginga-recusa").apply { isDaemon = true } },
            java.util.concurrent.ThreadPoolExecutor.AbortPolicy(),
        )
    }

    private fun desligarPools() {
        // Inteiro sob a trava do servidor: conferir `rodando` fora
        // dela era corrida — parar()/morte inesperada via rodando
        // falso, iniciar() abria sessao nova e criava pools novos,
        // e o desligar atrasado desligava/anulava os pools da
        // sessao nova. Sob a mesma trava do iniciar()/parar(), ou
        // desliga os pools da sessao que acabou, ou ve rodando e
        // nao toca nos da nova.
        synchronized(travaServidor) {
            // Sessao nova ja abriu (reabertura rapida apos morte
            // inesperada): os pools atuais sao dela, nao desliga.
            if (rodando) return
            // shutdown (nao shutdownNow): fechamento ja agendado e
            // recusa ja enfileirada terminam; thread nenhuma fica
            // viva depois que a fila esvazia.
            try { agendadorFechamento?.shutdown() } catch (e: Exception) { }
            try { executorRecusas?.shutdown() } catch (e: Exception) { }
            agendadorFechamento = null
            executorRecusas = null
        }
    }

    /**
     * Agenda o fechamento do socket se a escrita nao terminar na
     * graca. Devolve o futuro para cancelar quando ela termina.
     */
    private fun agendarFechamentoSeEscritaTravar(
        cliente: Socket,
        escritaTerminou: AtomicBoolean,
    ): java.util.concurrent.ScheduledFuture<*>? = try {
        agendadorFechamento?.schedule(
            {
                if (!escritaTerminou.get()) {
                    try { cliente.close() } catch (e: Exception) { }
                }
            },
            gracaEscritaMs, java.util.concurrent.TimeUnit.MILLISECONDS,
        )
    } catch (e: Exception) {
        null
    }

    // Enderecos proprios do aparelho, com cache curto: enumerar
    // NetworkInterface a cada accept seria custo num scan.
    @Volatile private var propriosCache: Set<String> = emptySet()
    @Volatile private var propriosCacheEm: Long = 0

    private fun enderecosProprios(): Set<String> {
        val agora = System.currentTimeMillis()
        if (agora - propriosCacheEm < 10_000 && propriosCacheEm != 0L) {
            return propriosCache
        }
        val enderecos = mutableSetOf<String>()
        try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val rede = interfaces.nextElement()
                val lista = rede.inetAddresses
                while (lista.hasMoreElements()) {
                    lista.nextElement().hostAddress?.let {
                        enderecos.add(it.lowercase().substringBefore('%'))
                    }
                }
            }
        } catch (e: Exception) {
            // Sem enumeracao, a igualdade remoto==local ainda vale.
        }
        propriosCache = enderecos
        propriosCacheEm = agora
        return enderecos
    }

    @Volatile
    private var rodando = false
    private var socketServidor: ServerSocket? = null
    private val clientes = java.util.Collections.synchronizedSet(mutableSetOf<Socket>())
    private val travaServidor = Any()

    // Recusas fora da faixa sao agregadas: registrar cada uma
    // encheria o registro (e o disco) num scan da tailnet.
    private val recusasForaDaFaixa = AtomicLong(0)
    private val ultimoRegistroRecusa = AtomicLong(0)

    /** Abre a porta na hora: devolve false se nao conseguiu escutar. */
    fun iniciar(): Boolean {
        synchronized(travaServidor) {
            if (rodando) return true
            val servidor = try {
                ServerSocket(porta)
            } catch (e: Exception) {
                registrar("Servidor de controle nao abriu (porta ocupada?)")
                return false
            }
            socketServidor = servidor
            rodando = true
            criarPools()
            thread(name = "ginga-controle", isDaemon = true) {
                var falhasAccept = 0
                try {
                    while (rodando) {
                        val cliente = try {
                            servidor.accept()
                        } catch (e: Exception) {
                            // Fechamento intencional (parar) ou morte
                            // do socket: sai. Erro transitorio: retry
                            // com backoff, sem girar em loop quente.
                            if (!rodando || servidor.isClosed) break
                            if (++falhasAccept > 5) break
                            try {
                                Thread.sleep(minOf(100L shl falhasAccept, 2_000L))
                            } catch (interrompido: InterruptedException) {
                                break
                            }
                            continue
                        }
                        falhasAccept = 0
                        // Geracao capturada no accept, nao na thread
                        // que atende: conexao que chegou numa sessao
                        // nao entra na seguinte se a thread demorar
                        // a comecar, e a vaga e da geracao dela.
                        val geracaoAceite = geracaoSessao()
                        // Faixa e origem conferidas ja no accept,
                        // antes de gastar vaga ou thread.
                        val ipRemoto = cliente.inetAddress?.hostAddress.orEmpty()
                        val ipLocal = cliente.localAddress?.hostAddress.orEmpty()
                        val proprio = recusarEnderecoProprio &&
                            (cliente.inetAddress == cliente.localAddress ||
                                Logic.enderecoProprioRecusado(
                                    ipRemoto, ipLocal, enderecosProprios(),
                                ))
                        if (proprio || !ipNaFaixa(ipRemoto) || !ipNaFaixa(ipLocal)) {
                            registrarRecusaAgregada()
                            try { cliente.close() } catch (e: Exception) { }
                            continue
                        }
                        // Faixa conferida mas sem vaga: cliente
                        // legitimo recebe JSON de fila cheia, nao
                        // conexao fechada sem corpo (curl 52). O
                        // pedido dele ainda nao foi lido: fechar
                        // com dado nao lido gera RST e o cliente
                        // perde o JSON — responderEFechar desliga a
                        // escrita e drena a entrada com teto curto.
                        if (!vagas.adquirir(ipRemoto, geracaoAceite)) {
                            // Fora da thread do accept: escrever e
                            // drenar aqui travaria a aceitacao das
                            // proximas conexoes pelo tempo do
                            // cliente mais lento.
                            try {
                                val recusas = executorRecusas
                                    ?: throw IllegalStateException("parado")
                                recusas.execute {
                                    responderEFechar(
                                        cliente, 503,
                                        Logic.corpoErroJson(
                                            "servidor ocupado; tente de novo " +
                                                "em instantes",
                                            "fila_cheia",
                                        ),
                                    )
                                }
                            } catch (e: Exception) {
                                // Fila de recusas cheia: fecha direto.
                                try { cliente.close() } catch (x: Exception) { }
                            }
                            continue
                        }
                        clientes.add(cliente)
                        thread(isDaemon = true) {
                            try {
                                atender(cliente, geracaoAceite)
                            } catch (e: Throwable) {
                                // Atender nunca derruba o processo.
                            } finally {
                                clientes.remove(cliente)
                                vagas.liberar(ipRemoto, geracaoAceite)
                                fecharSuave(cliente)
                            }
                        }
                    }
                } finally {
                    try { servidor.close() } catch (e: Exception) { }
                    val inesperado = synchronized(travaServidor) {
                        if (socketServidor === servidor) {
                            // rodando ainda true aqui = morreu sozinho;
                            // parar() desliga a flag antes de fechar.
                            val morreu = rodando
                            rodando = false
                            socketServidor = null
                            morreu
                        } else {
                            false
                        }
                    }
                    if (inesperado) {
                        desligarPools()
                        registrar("Servidor de controle parou inesperadamente")
                        try { aoPararInesperado() } catch (e: Throwable) { }
                    }
                }
            }
            return true
        }
    }

    fun parar() {
        synchronized(travaServidor) {
            rodando = false
            try {
                socketServidor?.close()
            } catch (e: Exception) {
                // ja fechado
            }
            socketServidor = null
        }
        // Agendador de fechamento e executor de recusas desligam
        // com a sessao (recriados no proximo iniciar): sem isso as
        // threads deles vazavam pela vida do processo.
        desligarPools()
        // Nao fecha os sockets ja conectados: fechar aqui era uma
        // das causas do curl 52 (sessao vencida/fechada no meio de
        // um comando = resposta vazia). Quem ja conectou termina
        // com corpo JSON: a geracao da sessao ja mudou, entao
        // nenhum efeito novo acontece (confirmacao pendente e
        // cancelada, comando na fila recusa, rechecagem antes de
        // cada efeito), e o watchdog de cada conexao garante
        // resposta JSON no teto mesmo se algo travar.
    }

    /**
     * Fecha sem RST: desliga o lado de escrita (o cliente ve o
     * fim da resposta) e drena o que ele ja mandou e nao foi
     * lido, com teto curto de tempo e de bytes, antes de fechar.
     * Fechar socket com dado nao lido no buffer gera RST, e o
     * cliente descarta ate o JSON ja recebido (curl 52 de novo,
     * agora na recusa). Teto curto: cliente que nao fecha nem
     * manda mais nada segura a vaga por no maximo ~600 ms.
     */
    private fun fecharSuave(cliente: Socket) {
        try {
            if (cliente.isClosed) return
            try { cliente.shutdownOutput() } catch (e: Exception) { }
            val fim = System.currentTimeMillis() + 600
            var drenados = 0
            val buffer = ByteArray(8192)
            val entrada = cliente.getInputStream()
            while (drenados < 512_000) {
                val resta = fim - System.currentTimeMillis()
                if (resta <= 0) break
                cliente.soTimeout = resta.toInt().coerceAtLeast(1)
                val n = try {
                    entrada.read(buffer)
                } catch (e: Exception) {
                    break // timeout ou reset: ja deu para o FIN sair
                }
                if (n < 0) break
                drenados += n
            }
        } catch (e: Exception) {
            // Cliente sumiu: nada a fazer.
        } finally {
            try { cliente.close() } catch (e: Exception) { }
        }
    }

    /**
     * Escreve JSON e fecha suave (recusa no accept, ja na faixa).
     * Roda no executor de recusas, nunca na thread do accept, e a
     * escrita tem a mesma graca: cliente que nao le nao segura a
     * thread de recusa para sempre.
     */
    private fun responderEFechar(cliente: Socket, codigo: Int, corpo: String) {
        val escritaTerminou = AtomicBoolean(false)
        val fechamento = agendarFechamentoSeEscritaTravar(
            cliente, escritaTerminou,
        )
        try {
            cliente.soTimeout = 2_000
            val bytes = corpo.toByteArray(StandardCharsets.UTF_8)
            val textoCodigo = when (codigo) {
                503 -> "Service Unavailable"
                else -> "Internal Server Error"
            }
            val cabecalho = "HTTP/1.1 $codigo $textoCodigo\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n"
            val saida = cliente.getOutputStream()
            saida.write(cabecalho.toByteArray(StandardCharsets.UTF_8))
            saida.write(bytes)
            saida.flush()
        } catch (e: Exception) {
            // Cliente sumiu ou graca estourou e o socket fechou.
        } finally {
            escritaTerminou.set(true)
            fechamento?.cancel(false)
            fecharSuave(cliente)
        }
    }

    fun estaRodando(): Boolean = rodando && socketServidor?.isClosed == false

    private fun registrarRecusaAgregada() {
        val total = recusasForaDaFaixa.incrementAndGet()
        val agora = System.currentTimeMillis()
        val ultimo = ultimoRegistroRecusa.get()
        if (agora - ultimo >= 60_000 &&
            ultimoRegistroRecusa.compareAndSet(ultimo, agora)
        ) {
            registrar("Conexoes recusadas fora da faixa Tailscale: $total no total")
        }
    }

    private fun atender(cliente: Socket, geracao: Long) {
        // Deadline absoluto da leitura do pedido (slowloris nao segura
        // a vaga para sempre pingando um byte por vez).
        val fimLeitura = System.currentTimeMillis() + 15_000
        // Uma resposta so por conexao, venha ela da rota, do
        // watchdog ou do catch de excecao: quem chegar primeiro
        // escreve o JSON; os outros viram no-op. E o que garante
        // corpo em todo caminho sem resposta dupla.
        val respondeu = AtomicBoolean(false)
        var responderRef: ((Int, String) -> Unit)? = null
        try {
            run {
                val socket = cliente
                fun restanteLeitura(): Int {
                    val resta = fimLeitura - System.currentTimeMillis()
                    if (resta <= 0) throw SocketTimeoutException("deadline de leitura")
                    return resta.coerceAtMost(30_000).toInt()
                }
                socket.soTimeout = restanteLeitura()
                val saida = socket.getOutputStream()
                // Devolve true so para quem venceu a corrida e
                // escreveu: o watchdog so fecha o socket se foi
                // ele quem respondeu; se a rota ja venceu e esta
                // escrevendo, fechar aqui cortaria o JSON dela.
                fun responder(codigo: Int, corpo: String): Boolean {
                    if (!respondeu.compareAndSet(false, true)) return false
                    // Graca de escrita: quem venceu a corrida mas
                    // trava no write (cliente parou de ler) tem o
                    // socket fechado apos a graca; a vaga libera em
                    // vez de bloquear para sempre. O watchdog nao
                    // precisa fechar neste caso — e nao fecha, para
                    // nao cortar JSON que ainda esta saindo dentro
                    // da graca.
                    val escritaTerminou = AtomicBoolean(false)
                    val fechamento = agendarFechamentoSeEscritaTravar(
                        socket, escritaTerminou,
                    )
                    try {
                    val bytes = corpo.toByteArray(StandardCharsets.UTF_8)
                    val textoCodigo = when (codigo) {
                        200 -> "OK"
                        400 -> "Bad Request"
                        403 -> "Forbidden"
                        404 -> "Not Found"
                        408 -> "Request Timeout"
                        413 -> "Payload Too Large"
                        431 -> "Request Header Fields Too Large"
                        504 -> "Gateway Timeout"
                        else -> "Internal Server Error"
                    }
                    val cabecalho = "HTTP/1.1 $codigo $textoCodigo\r\n" +
                        "Content-Type: application/json; charset=utf-8\r\n" +
                        "Content-Length: ${bytes.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    synchronized(saida) {
                        saida.write(cabecalho.toByteArray(StandardCharsets.UTF_8))
                        saida.write(bytes)
                        saida.flush()
                    }
                    return true
                    } finally {
                        escritaTerminou.set(true)
                        fechamento?.cancel(false)
                    }
                }
                responderRef = { codigo, corpo -> responder(codigo, corpo) }

                // Geracao capturada no accept (parametro);
                // rechecada em toda rota antes de executar,
                // status incluido. Sessao fechada aqui responde
                // 403 JSON e fecha suave: o pedido ainda nao foi
                // lido, e fechar com dado nao lido geraria RST
                // e o cliente perderia ate este JSON.
                if (!sessaoValida(geracao)) {
                    responder(403, erroSessaoFechada())
                    return
                }

                val entrada = BufferedInputStream(socket.getInputStream())
                fun lerLinha(teto: Int): String? {
                    val bytes = ByteArrayOutputStream()
                    while (bytes.size() <= teto) {
                        socket.soTimeout = restanteLeitura()
                        val b = entrada.read()
                        if (b < 0) break
                        if (b == '\n'.code) break
                        if (b != '\r'.code) bytes.write(b)
                    }
                    if (bytes.size() > teto) return null
                    return String(bytes.toByteArray(), StandardCharsets.UTF_8)
                }
                val linhaPedido = lerLinha(8192) ?: run {
                    responder(431, """{"ok":false,"erro":"cabecalhos grandes demais"}""")
                    return
                }
                val partes = linhaPedido.split(" ")
                if (partes.size < 2) {
                    responder(400, """{"ok":false,"erro":"pedido invalido"}""")
                    return
                }
                val metodo = partes[0]
                val caminho = partes[1].substringBefore('?')

                var tamanhoCorpo = 0
                var viuContentLength = false
                var cabecalhoControle = false
                var tipoJson = false
                var linhasCabecalho = 0
                while (true) {
                    val linha = lerLinha(8192) ?: run {
                        responder(431, """{"ok":false,"erro":"cabecalhos grandes demais"}""")
                        return
                    }
                    if (linha.isEmpty()) break
                    if (++linhasCabecalho > 64) {
                        responder(431, """{"ok":false,"erro":"cabecalhos grandes demais"}""")
                        return
                    }
                    val minuscula = linha.lowercase()
                    if (minuscula.startsWith("content-length:")) {
                        // Duplicado e ambiguo (request smuggling): recusa.
                        if (viuContentLength) {
                            responder(400, """{"ok":false,"erro":"content-length duplicado"}""")
                            return
                        }
                        viuContentLength = true
                        tamanhoCorpo = linha.substringAfter(':').trim().toIntOrNull() ?: -1
                    }
                    if (minuscula.startsWith("transfer-encoding:")) {
                        responder(400, """{"ok":false,"erro":"transfer-encoding nao aceito"}""")
                        return
                    }
                    if (minuscula.startsWith("x-ginga-controle:")) cabecalhoControle = true
                    if (minuscula.startsWith("content-type:") &&
                        minuscula.contains("application/json")) tipoJson = true
                }
                // Anti-CSRF/DNS-rebinding: um site aberto no navegador nao
                // consegue mandar cabecalho customizado nem JSON sem
                // preflight CORS (que nao respondemos). So o cliente do
                // Ginga, que manda X-Ginga-Controle, comanda.
                if (!cabecalhoControle || (metodo == "POST" && !tipoJson)) {
                    responder(403, """{"ok":false,"erro":"cabecalho de controle ausente"}""")
                    return
                }
                if (tamanhoCorpo < 0 || tamanhoCorpo > 200_000) {
                    responder(413, """{"ok":false,"erro":"corpo grande demais"}""")
                    return
                }
                // Content-Length e em bytes: ler bytes e decodificar depois,
                // senao valor com acento (multibyte) trava esperando mais.
                val corpo = if (tamanhoCorpo > 0) {
                    val buffer = ByteArray(tamanhoCorpo)
                    var lidos = 0
                    while (lidos < buffer.size) {
                        socket.soTimeout = restanteLeitura()
                        val n = entrada.read(buffer, lidos, buffer.size - lidos)
                        if (n < 0) break
                        lidos += n
                    }
                    if (lidos < buffer.size) {
                        responder(400, """{"ok":false,"erro":"corpo incompleto"}""")
                        return
                    }
                    String(buffer, 0, lidos, StandardCharsets.UTF_8)
                } else {
                    ""
                }

                // Watchdog do comando/lote: no teto, RESPONDE JSON
                // de prazo esgotado e so entao fecha o socket.
                // Fechar sem corpo era o curl 52 do episodio Epic.
                // O comando em si confere a geracao antes de cada
                // efeito; a resposta do watchdog nao executa nada e
                // libera o CLIENTE com um desfecho legivel
                // (resultado do comando: desconhecido). A vaga, nao:
                // ela so libera quando a thread do atender retorna,
                // e comando travado alem do teto segura a vaga dele
                // ate voltar (os tetos internos de cada comando e o
                // teto global de 8 vagas sao o limite disso).
                val tetoExecucaoMs = if (caminho == "/lote") {
                    tetoLoteMs
                } else {
                    tetoComandoMs
                }
                val deadlineExecucao = System.currentTimeMillis() + tetoExecucaoMs
                val terminou = AtomicBoolean(false)
                val watchdog = thread(isDaemon = true, name = "ginga-watchdog") {
                    try {
                        Thread.sleep(tetoExecucaoMs)
                        if (!terminou.get()) {
                            val respondeuWatchdog = try {
                                responder(
                                    504,
                                    Logic.corpoErroJson(
                                        "prazo do comando esgotado no " +
                                            "servidor; resultado desconhecido",
                                        "prazo_esgotado",
                                    ),
                                )
                            } catch (e: Exception) {
                                false // cliente sumiu
                            }
                            // So fecha se foi ele quem respondeu.
                            // Se a rota ja venceu a corrida e esta
                            // escrevendo o JSON dela, fechar aqui
                            // cortaria a resposta no meio; quem
                            // respondeu fecha (fecharSuave no fim
                            // do atender).
                            if (respondeuWatchdog) {
                                try { socket.shutdownOutput() } catch (e: Exception) { }
                                try { socket.close() } catch (e: Exception) { }
                            }
                        }
                    } catch (e: InterruptedException) {
                        // terminou antes do teto
                    }
                }
                try {
                    when {
                        metodo == "GET" && caminho == "/status" -> {
                            if (!sessaoValida(geracao)) {
                                responder(403, erroSessaoFechada())
                                return
                            }
                            responder(
                                200,
                                executar(
                                    JSONObject().put("cmd", "status"),
                                    geracao, deadlineExecucao,
                                ).toString(),
                            )
                        }
                        metodo == "POST" && caminho == "/cmd" -> {
                            if (!sessaoValida(geracao)) {
                                responder(403, erroSessaoFechada())
                                return
                            }
                            val pedido = lerJsonObjeto(corpo) ?: run {
                                responder(400, """{"ok":false,"erro":"JSON invalido"}""")
                                return
                            }
                            responder(
                                200,
                                executar(pedido, geracao, deadlineExecucao).toString(),
                            )
                        }
                        metodo == "POST" && caminho == "/lote" -> {
                            val objeto = lerJsonObjeto(corpo) ?: run {
                                responder(400, """{"ok":false,"erro":"JSON invalido"}""")
                                return
                            }
                            val pedidos = objeto.optJSONArray("cmds") ?: JSONArray()
                            if (pedidos.length() > 20) {
                                responder(400, """{"ok":false,"erro":"lote com mais de 20 comandos"}""")
                                return
                            }
                            val resultados = JSONArray()
                            var completos = 0
                            var algumOk = false
                            var motivoParada: Pair<String, String>? = null
                            for (i in 0 until pedidos.length()) {
                                // Sessao vencida/fechada/trocada, socket
                                // fechado (watchdog/cliente sumiu) ou
                                // deadline do lote no meio: para o
                                // resto, nao continua as cegas — e diz
                                // por que parou, em JSON.
                                if (!sessaoValida(geracao)) {
                                    motivoParada =
                                        "sessao de controle fechada" to
                                            "sessao_encerrada"
                                    break
                                }
                                if (socket.isClosed) {
                                    motivoParada =
                                        "conexao encerrada durante o lote" to
                                            "prazo_esgotado"
                                    break
                                }
                                if (Logic.prazoEstourado(
                                        deadlineExecucao, System.currentTimeMillis(),
                                    )
                                ) {
                                    motivoParada =
                                        "prazo do lote esgotado" to
                                            "prazo_esgotado"
                                    break
                                }
                                val um = pedidos.optJSONObject(i)
                                if (um == null) {
                                    resultados.put(
                                        JSONObject().put("ok", false)
                                            .put("erro", "item do lote invalido")
                                    )
                                    completos++
                                    continue
                                }
                                // Item que explode nao derruba o lote
                                // nem apaga os resultados anteriores.
                                val resultado = try {
                                    executar(um, geracao, deadlineExecucao)
                                } catch (e: Throwable) {
                                    JSONObject().put("ok", false)
                                        .put("erro", "falha interna")
                                        .put("erro_tipo", "falha_interna")
                                }
                                if (resultado.optBoolean("ok")) algumOk = true
                                resultados.put(resultado)
                                completos++
                            }
                            val corpoLote = JSONObject()
                                // Lote em que tudo errou nao e ok.
                                .put(
                                    "ok",
                                    pedidos.length() > 0 &&
                                        completos == pedidos.length() && algumOk,
                                )
                                .put("completos", completos)
                                .put("total", pedidos.length())
                                .put("resultados", resultados)
                            when {
                                pedidos.length() == 0 -> corpoLote
                                    .put("erro", "lote vazio")
                                    .put("erro_tipo", "lote_vazio")
                                motivoParada != null -> corpoLote
                                    .put("erro", motivoParada.first)
                                    .put("erro_tipo", motivoParada.second)
                            }
                            responder(200, corpoLote.toString())
                        }
                        else -> responder(404, """{"ok":false,"erro":"rota desconhecida"}""")
                    }
                } catch (e: StackOverflowError) {
                    // JSON aninhado demais apesar do teto de profundidade.
                    try {
                        responder(400, """{"ok":false,"erro":"JSON aninhado demais"}""")
                    } catch (ignorado: Exception) { }
                } catch (e: Throwable) {
                    // Erro generico ao chamador, sem mensagem interna.
                    // Throwable (nao so Exception): Error nenhum fecha
                    // a conexao sem corpo.
                    try {
                        responder(
                            500,
                            Logic.corpoErroJson("falha interna", "falha_interna"),
                        )
                    } catch (ignorado: Exception) { }
                } finally {
                    terminou.set(true)
                    watchdog.interrupt()
                }
            }
        } catch (e: SocketTimeoutException) {
            // Deadline de leitura do pedido: JSON, nao silencio.
            try {
                responderRef?.invoke(
                    408,
                    Logic.corpoErroJson(
                        "prazo de leitura do pedido esgotado", "prazo_esgotado",
                    ),
                )
            } catch (ignorado: Exception) { }
        } catch (e: IOException) {
            // Cliente sumiu/resetou: tenta o JSON mesmo assim (se o
            // socket ainda aceita), sem derrubar o processo.
            try {
                responderRef?.invoke(
                    500, Logic.corpoErroJson("falha interna", "falha_interna"),
                )
            } catch (ignorado: Exception) { }
        } catch (e: Throwable) {
            // Atender nunca derruba o processo — e nunca fecha sem
            // corpo se ainda der para escrever.
            try {
                responderRef?.invoke(
                    500, Logic.corpoErroJson("falha interna", "falha_interna"),
                )
            } catch (ignorado: Exception) { }
        } finally {
            // Fecha suave sempre: recusa antes de ler o pedido
            // (sessao fechada, cabecalho grande, sem cabecalho de
            // controle) nao pode gerar RST que apague o JSON.
            fecharSuave(cliente)
        }
    }

    private fun erroSessaoFechada(): String =
        Logic.corpoErroJson("sessao de controle fechada", "sessao_encerrada")

    /** Parse com teto de profundidade; null = JSON invalido (400). */
    private fun lerJsonObjeto(corpo: String): JSONObject? {
        val texto = corpo.ifBlank { "{}" }
        if (!Logic.jsonProfundidadeOk(texto)) return null
        return try {
            JSONObject(texto)
        } catch (e: JSONException) {
            null
        } catch (e: StackOverflowError) {
            null
        }
    }

    companion object {
        const val PORTA = 8770

        // Graca para a escrita da resposta terminar antes de o
        // socket ser fechado a forca (cliente que para de ler).
        // JSON de comando e curto; captura (JPEG base64) e a maior
        // resposta e sai em muito menos que isso numa tailnet viva.
        const val GRACA_ESCRITA_MS = 10_000L
    }
}
