package br.dev.navegadorginga

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Ponte com o nucleo Rust (modo 1). Se a biblioteca nativa nao
 * carregar por qualquer motivo, cai para uma extracao simples em
 * Kotlin — pior, mas o app nao quebra.
 */
object Core {

    private val nativoDisponivel: Boolean = try {
        System.loadLibrary("ginga_core")
        true
    } catch (e: Throwable) {
        false
    }

    fun nativoCarregado(): Boolean = nativoDisponivel

    private external fun nativeExtrair(entradaJson: String): String
    private external fun nativeIpTailscale(ip: String): Boolean

    /** Modo 1: {"url","max"} -> JSON filtrado do nucleo Rust. */
    fun extrair(url: String, maxChars: Int): JSONObject {
        if (nativoDisponivel) {
            return try {
                val pedido = JSONObject().put("url", url).put("max", maxChars)
                JSONObject(nativeExtrair(pedido.toString()))
            } catch (e: Throwable) {
                extrairFallback(url, maxChars)
            }
        }
        return extrairFallback(url, maxChars)
    }

    fun ipTailscale(ip: String): Boolean {
        if (nativoDisponivel) {
            return try {
                nativeIpTailscale(ip)
            } catch (e: Throwable) {
                Logic.ipNaFaixaTailscale(ip)
            }
        }
        return Logic.ipNaFaixaTailscale(ip)
    }

    /** DNS nao pode apontar para rede interna (mesma regra do Rust). */
    private fun dnsPublico(url: String): Boolean {
        return try {
            val host = java.net.URI(url).host ?: return false
            val enderecos = java.net.InetAddress.getAllByName(host)
            enderecos.isNotEmpty() && enderecos.none {
                Logic.ipPrivadoOuLocal(it.hostAddress.orEmpty())
            }
        } catch (e: Exception) {
            false
        }
    }

    /** Reserva em Kotlin: baixa e tira tags na marra. So emergencia. */
    private fun extrairFallback(url: String, maxChars: Int): JSONObject {
        var atual = url
        repeat(6) { salto ->
            if (!Logic.urlPermitida(atual) || !dnsPublico(atual)) {
                return JSONObject().put("ok", false).put("modo", 1)
                    .put("erro_tipo", "bloqueio")
                    .put("erro", "bloqueado: URL fora do permitido")
            }
            try {
                val conexao = URL(atual).openConnection() as HttpURLConnection
                conexao.connectTimeout = 15_000
                conexao.readTimeout = 15_000
                conexao.instanceFollowRedirects = false
                conexao.setRequestProperty("User-Agent", "NavegadorGinga/0.2")
                val status = conexao.responseCode
                if (status in 300..399) {
                    val destino = conexao.getHeaderField("Location")
                    conexao.disconnect()
                    if (destino.isNullOrBlank() || salto == 5) {
                        return JSONObject().put("ok", false).put("modo", 1)
                            .put("erro", "redirect sem destino ou demais")
                    }
                    atual = java.net.URI(atual).resolve(destino).toString()
                    return@repeat
                }
                val tipo = conexao.contentType.orEmpty().lowercase()
                if (tipo.isNotEmpty() && !tipo.contains("html") && !tipo.contains("text")) {
                    conexao.disconnect()
                    return JSONObject().put("ok", false).put("modo", 1)
                        .put("status", status)
                        .put("erro", "conteudo nao e HTML ($tipo); subir para o modo 2")
                }
                // Teto de leitura durante o download, nao depois.
                val bytes = conexao.inputStream.use { entrada ->
                    val saida = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = entrada.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > 2_000_000) break
                        saida.write(buffer, 0, n)
                    }
                    saida.toByteArray()
                }
                val html = String(bytes, Charsets.UTF_8)
                val titulo = Regex("(?is)<title>(.*?)</title>")
                    .find(html)?.groupValues?.get(1)?.trim().orEmpty()
                val texto = html
                    .replace(Regex("(?is)<script.*?</script>"), " ")
                    .replace(Regex("(?is)<style.*?</style>"), " ")
                    .replace(Regex("(?s)<[^>]+>"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .take(maxChars)
                return JSONObject()
                    .put("ok", texto.length >= 120)
                    .put("modo", 1)
                    .put("status", status)
                    .put("url", atual)
                    .put("titulo", titulo)
                    .put("texto", texto)
                    .put("links", org.json.JSONArray())
                    .put("fallback", true)
            } catch (e: Exception) {
                return JSONObject().put("ok", false).put("modo", 1)
                    .put("erro", "rede: ${e.message}")
            }
        }
        return JSONObject().put("ok", false).put("modo", 1)
            .put("erro", "redirects demais")
    }
}
