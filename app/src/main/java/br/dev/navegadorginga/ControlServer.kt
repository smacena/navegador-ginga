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
import java.util.concurrent.Semaphore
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
 * sessao nova. Leitura do pedido tem deadline absoluto; comando e
 * lote tem watchdog que fecha o socket no teto e deadline passado
 * a quem executa (esperou na fila alem do teto, e recusado).
 *
 * Conexao que nasce no proprio aparelho nao e a tailnet: remoto
 * igual ao local, ou igual a qualquer endereco proprio do
 * aparelho, e recusado no accept — app local ou pagina aberta no
 * celular nao se passa pelo Ginga conectando no 100.x do proprio
 * celular. Das 4 vagas, no maximo 2 por IP remoto.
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
) {
    // Teto de conexoes simultaneas: sem isso, um processo na tailnet
    // abre threads sem limite e derruba o app (DoS local).
    private val vagas = Semaphore(4)
    private val vagasPorIp = Logic.LimitadorPorIp(tetoPorIp = 2)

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
                        if (!vagasPorIp.adquirir(ipRemoto)) {
                            try { cliente.close() } catch (e: Exception) { }
                            continue
                        }
                        if (!vagas.tryAcquire()) {
                            vagasPorIp.liberar(ipRemoto)
                            try { cliente.close() } catch (e: Exception) { }
                            continue
                        }
                        clientes.add(cliente)
                        thread(isDaemon = true) {
                            try {
                                atender(cliente)
                            } catch (e: Throwable) {
                                // Atender nunca derruba o processo.
                            } finally {
                                clientes.remove(cliente)
                                vagas.release()
                                vagasPorIp.liberar(ipRemoto)
                                try { cliente.close() } catch (e: Exception) { }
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
                        registrar("Servidor de controle parou inesperadamente")
                        try { aoPararInesperado() } catch (e: Throwable) { }
                    }
                }
            }
            return true
        }
    }

    fun parar() {
        val paraFechar: List<Socket>
        synchronized(travaServidor) {
            rodando = false
            try {
                socketServidor?.close()
            } catch (e: Exception) {
                // ja fechado
            }
            socketServidor = null
            synchronized(clientes) {
                paraFechar = clientes.toList()
                clientes.clear()
            }
        }
        // Fecha tambem quem ja estava conectado: comando em andamento
        // nao continua depois da sessao fechada.
        paraFechar.forEach { try { it.close() } catch (e: Exception) { } }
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

    private fun atender(cliente: Socket) {
        // Deadline absoluto da leitura do pedido (slowloris nao segura
        // a vaga para sempre pingando um byte por vez).
        val fimLeitura = System.currentTimeMillis() + 15_000
        try {
            cliente.use { socket ->
                fun restanteLeitura(): Int {
                    val resta = fimLeitura - System.currentTimeMillis()
                    if (resta <= 0) throw SocketTimeoutException("deadline de leitura")
                    return resta.coerceAtMost(30_000).toInt()
                }
                socket.soTimeout = restanteLeitura()
                val saida = socket.getOutputStream()
                fun responder(codigo: Int, corpo: String) {
                    val bytes = corpo.toByteArray(StandardCharsets.UTF_8)
                    val textoCodigo = when (codigo) {
                        200 -> "OK"
                        400 -> "Bad Request"
                        403 -> "Forbidden"
                        404 -> "Not Found"
                        413 -> "Payload Too Large"
                        431 -> "Request Header Fields Too Large"
                        else -> "Internal Server Error"
                    }
                    val cabecalho = "HTTP/1.1 $codigo $textoCodigo\r\n" +
                        "Content-Type: application/json; charset=utf-8\r\n" +
                        "Content-Length: ${bytes.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    saida.write(cabecalho.toByteArray(StandardCharsets.UTF_8))
                    saida.write(bytes)
                    saida.flush()
                }

                // Geracao capturada na chegada; rechecada em toda
                // rota antes de executar, status incluido.
                val geracao = geracaoSessao()
                if (!sessaoValida(geracao)) {
                    responder(403, """{"ok":false,"erro":"sessao de controle fechada"}""")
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

                // Watchdog do comando/lote: no teto, fecha o socket.
                // O comando em si confere a geracao antes de cada
                // efeito; fechar o socket libera a vaga e o cliente.
                val tetoExecucaoMs = if (caminho == "/lote") 300_000L else 180_000L
                val deadlineExecucao = System.currentTimeMillis() + tetoExecucaoMs
                val terminou = AtomicBoolean(false)
                val watchdog = thread(isDaemon = true, name = "ginga-watchdog") {
                    try {
                        Thread.sleep(tetoExecucaoMs)
                        if (!terminou.get()) {
                            try { socket.close() } catch (e: Exception) { }
                        }
                    } catch (e: InterruptedException) {
                        // terminou antes do teto
                    }
                }
                try {
                    when {
                        metodo == "GET" && caminho == "/status" -> {
                            if (!sessaoValida(geracao)) {
                                responder(403, """{"ok":false,"erro":"sessao de controle fechada"}""")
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
                                responder(403, """{"ok":false,"erro":"sessao de controle fechada"}""")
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
                            for (i in 0 until pedidos.length()) {
                                // Sessao vencida/fechada/trocada, socket
                                // fechado (watchdog/cliente sumiu) ou
                                // deadline do lote no meio: para o
                                // resto, nao continua as cegas.
                                if (!sessaoValida(geracao) || socket.isClosed ||
                                    Logic.prazoEstourado(
                                        deadlineExecucao, System.currentTimeMillis(),
                                    )
                                ) break
                                val um = pedidos.optJSONObject(i)
                                if (um == null) {
                                    resultados.put(
                                        JSONObject().put("ok", false)
                                            .put("erro", "item do lote invalido")
                                    )
                                    completos++
                                    continue
                                }
                                val resultado = executar(um, geracao, deadlineExecucao)
                                if (resultado.optBoolean("ok")) algumOk = true
                                resultados.put(resultado)
                                completos++
                            }
                            responder(
                                200,
                                JSONObject()
                                    // Lote em que tudo errou nao e ok.
                                    .put(
                                        "ok",
                                        pedidos.length() > 0 &&
                                            completos == pedidos.length() && algumOk,
                                    )
                                    .put("completos", completos)
                                    .put("total", pedidos.length())
                                    .put("resultados", resultados)
                                    .toString(),
                            )
                        }
                        else -> responder(404, """{"ok":false,"erro":"rota desconhecida"}""")
                    }
                } catch (e: StackOverflowError) {
                    // JSON aninhado demais apesar do teto de profundidade.
                    try {
                        responder(400, """{"ok":false,"erro":"JSON aninhado demais"}""")
                    } catch (ignorado: Exception) { }
                } catch (e: Exception) {
                    // Erro generico ao chamador, sem mensagem interna.
                    try {
                        responder(
                            500,
                            JSONObject().put("ok", false)
                                .put("erro", "falha interna").toString(),
                        )
                    } catch (ignorado: Exception) { }
                } finally {
                    terminou.set(true)
                    watchdog.interrupt()
                }
            }
        } catch (e: SocketTimeoutException) {
            // Deadline de leitura: fecha em silencio.
        } catch (e: IOException) {
            // Cliente sumiu/resetou: nao e erro do app.
        } catch (e: StackOverflowError) {
            // Pilha recuperada ao desenrolar; processo continua.
        } catch (e: Throwable) {
            // Atender nunca derruba o processo.
        }
    }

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
    }
}
