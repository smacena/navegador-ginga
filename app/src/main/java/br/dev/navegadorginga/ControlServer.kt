package br.dev.navegadorginga

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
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
    @Volatile
    private var rodando = false
    private var socketServidor: ServerSocket? = null

    fun iniciar() {
        if (rodando) return
        rodando = true
        thread(name = "ginga-controle", isDaemon = true) {
            try {
                val servidor = ServerSocket(porta)
                socketServidor = servidor
                while (rodando) {
                    val cliente = try {
                        servidor.accept()
                    } catch (e: Exception) {
                        break
                    }
                    thread(isDaemon = true) { atender(cliente) }
                }
            } catch (e: Exception) {
                registrar("Servidor de controle nao abriu: ${e.message}")
            } finally {
                rodando = false
            }
        }
    }

    fun parar() {
        rodando = false
        try {
            socketServidor?.close()
        } catch (e: Exception) {
            // ja fechado
        }
        socketServidor = null
    }

    fun estaRodando(): Boolean = rodando

    private fun atender(cliente: Socket) {
        cliente.use { socket ->
            socket.soTimeout = 120_000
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

            val leitor = BufferedReader(
                InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8)
            )
            val linhaPedido = leitor.readLine().orEmpty()
            val partes = linhaPedido.split(" ")
            if (partes.size < 2) {
                responder(400, """{"ok":false,"erro":"pedido invalido"}""")
                return
            }
            val metodo = partes[0]
            val caminho = partes[1].substringBefore('?')

            var tamanhoCorpo = 0
            while (true) {
                val linha = leitor.readLine() ?: break
                if (linha.isEmpty()) break
                if (linha.lowercase().startsWith("content-length:")) {
                    tamanhoCorpo = linha.substringAfter(':').trim().toIntOrNull() ?: 0
                }
            }
            val corpo = if (tamanhoCorpo > 0) {
                val buffer = CharArray(tamanhoCorpo.coerceAtMost(200_000))
                var lidos = 0
                while (lidos < buffer.size) {
                    val n = leitor.read(buffer, lidos, buffer.size - lidos)
                    if (n < 0) break
                    lidos += n
                }
                String(buffer, 0, lidos)
            } else {
                ""
            }

            try {
                when {
                    metodo == "GET" && caminho == "/status" -> {
                        responder(200, executar(JSONObject().put("cmd", "status")).toString())
                    }
                    metodo == "POST" && caminho == "/cmd" -> {
                        val pedido = JSONObject(corpo.ifBlank { "{}" })
                        responder(200, executar(pedido).toString())
                    }
                    metodo == "POST" && caminho == "/lote" -> {
                        val pedidos = JSONObject(corpo.ifBlank { "{}" })
                            .optJSONArray("cmds") ?: JSONArray()
                        val resultados = JSONArray()
                        for (i in 0 until pedidos.length()) {
                            val um = pedidos.optJSONObject(i) ?: continue
                            resultados.put(executar(um))
                            // Encerrar sessao no meio do lote para o resto.
                            if (um.optString("cmd") == "encerrar") break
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
                        .put("erro", "falha interna: ${e.message}").toString()
                )
            }
        }
    }

    companion object {
        const val PORTA = 8770
    }
}
