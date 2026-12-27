package br.dev.navegadorginga

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Semaphore
import kotlin.concurrent.thread

/**
 * Servidor de controle embutido, enxuto (so java.net, sem framework).
 *
 * Seguranca, conforme o desenho aprovado: desligado por padrao, so
 * escuta durante a sessao que o Sandro abre no celular, e so aceita
 * conexoes da faixa do Tailscale (100.64.0.0/10). Nao ha token porque
 * ele nao chegaria pelo Tailscale no Android (ver arquitetura).
 *
 * Protocolo: HTTP/1.1 simples.
 *   GET  /status            -> estado da sessao e da pagina
 *   POST /cmd  {"cmd":...}  -> um comando, resposta JSON curta
 *   POST /lote {"cmds":[...]} -> varios comandos, uma ida so
 */
class ControlServer(
    private val porta: Int = PORTA,
    private val sessaoAtiva: () -> Boolean,
    private val executar: (JSONObject) -> JSONObject,
    private val registrar: (String) -> Unit,
) {
    // Teto de conexoes simultaneas: sem isso, um processo na tailnet
    // abre threads sem limite e derruba o app (DoS local).
    private val vagas = Semaphore(4)

    @Volatile
    private var rodando = false
    private var socketServidor: ServerSocket? = null
    private val clientes = java.util.Collections.synchronizedSet(mutableSetOf<Socket>())

    /** Abre a porta na hora: devolve false se nao conseguiu escutar. */
    fun iniciar(): Boolean {
        if (rodando) return true
        val servidor = try {
            ServerSocket(porta)
        } catch (e: Exception) {
            registrar("Servidor de controle nao abriu: ${e.message}")
            return false
        }
        socketServidor = servidor
        rodando = true
        thread(name = "ginga-controle", isDaemon = true) {
            try {
                while (rodando) {
                    val cliente = try {
                        servidor.accept()
                    } catch (e: Exception) {
                        break
                    }
                    if (!vagas.tryAcquire()) {
                        try { cliente.close() } catch (e: Exception) { }
                        continue
                    }
                    clientes.add(cliente)
                    thread(isDaemon = true) {
                        try { atender(cliente) } finally {
                            clientes.remove(cliente)
                            vagas.release()
                        }
                    }
                }
            } finally {
                rodando = false
            }
        }
        return true
    }

    fun parar() {
        rodando = false
        try {
            socketServidor?.close()
        } catch (e: Exception) {
            // ja fechado
        }
        socketServidor = null
        // Fecha tambem quem ja estava conectado: comando em andamento
        // nao continua depois da sessao fechada.
        synchronized(clientes) {
            clientes.forEach { try { it.close() } catch (e: Exception) { } }
            clientes.clear()
        }
    }

    fun estaRodando(): Boolean = rodando

    private fun atender(cliente: Socket) {
        cliente.use { socket ->
            socket.soTimeout = 30_000
            val ipRemoto = socket.inetAddress?.hostAddress.orEmpty()
            val saida = socket.getOutputStream()
            fun responder(codigo: Int, corpo: String) {
                val bytes = corpo.toByteArray(StandardCharsets.UTF_8)
                val cabecalho = "HTTP/1.1 $codigo OK\r\n" +
                    "Content-Type: application/json; charset=utf-8\r\n" +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
                saida.write(cabecalho.toByteArray(StandardCharsets.UTF_8))
                saida.write(bytes)
                saida.flush()
            }

            // Fronteira 1: so a faixa do Tailscale entra.
            if (!Core.ipTailscale(ipRemoto)) {
                registrar("Conexao recusada fora da faixa Tailscale: $ipRemoto")
                responder(403, """{"ok":false,"erro":"fora da faixa Tailscale"}""")
                return
            }
            // Fronteira 2: so durante a sessao aberta pelo Sandro.
            if (!sessaoAtiva()) {
                responder(403, """{"ok":false,"erro":"sessao de controle fechada"}""")
                return
            }

            val entrada = BufferedInputStream(socket.getInputStream())
            fun lerLinha(teto: Int): String? {
                val bytes = ByteArrayOutputStream()
                while (bytes.size() <= teto) {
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
                    tamanhoCorpo = linha.substringAfter(':').trim().toIntOrNull() ?: -1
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
                    val n = entrada.read(buffer, lidos, buffer.size - lidos)
                    if (n < 0) break
                    lidos += n
                }
                String(buffer, 0, lidos, StandardCharsets.UTF_8)
            } else {
                ""
            }

            try {
                when {
                    metodo == "GET" && caminho == "/status" -> {
                        responder(200, executar(JSONObject().put("cmd", "status")).toString())
                    }
                    metodo == "POST" && caminho == "/cmd" -> {
                        if (!sessaoAtiva()) {
                            responder(403, """{"ok":false,"erro":"sessao de controle fechada"}""")
                            return
                        }
                        val pedido = JSONObject(corpo.ifBlank { "{}" })
                        responder(200, executar(pedido).toString())
                    }
                    metodo == "POST" && caminho == "/lote" -> {
                        val pedidos = JSONObject(corpo.ifBlank { "{}" })
                            .optJSONArray("cmds") ?: JSONArray()
                        if (pedidos.length() > 20) {
                            responder(400, """{"ok":false,"erro":"lote com mais de 20 comandos"}""")
                            return
                        }
                        val resultados = JSONArray()
                        for (i in 0 until pedidos.length()) {
                            // Sessao vencida/fechada no meio do lote para o resto.
                            if (!sessaoAtiva()) break
                            val um = pedidos.optJSONObject(i) ?: continue
                            resultados.put(executar(um))
                            // Encerrar sessao no meio do lote para o resto.
                        }
                        responder(
                            200,
                            JSONObject().put("ok", true).put("resultados", resultados).toString()
                        )
                    }
                    else -> responder(404, """{"ok":false,"erro":"rota desconhecida"}""")
                }
            } catch (e: Exception) {
                responder(
                    500,
                    JSONObject().put("ok", false)
                        .put("erro", "falha interna").toString()
                )
            }
        }
    }

    companion object {
        const val PORTA = 8770
    }
}
