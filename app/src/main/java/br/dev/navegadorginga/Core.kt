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

    /** Reserva em Kotlin: baixa e tira tags na marra. So emergencia. */
    private fun extrairFallback(url: String, maxChars: Int): JSONObject {
        return try {
            val conexao = URL(url).openConnection() as HttpURLConnection
            conexao.connectTimeout = 15_000
            conexao.readTimeout = 15_000
            conexao.setRequestProperty("User-Agent", "NavegadorGinga/0.1")
            val html = conexao.inputStream.bufferedReader().use { it.readText() }
            val titulo = Regex("(?is)<title>(.*?)</title>")
                .find(html)?.groupValues?.get(1)?.trim().orEmpty()
            val texto = html
                .replace(Regex("(?is)<script.*?</script>"), " ")
                .replace(Regex("(?is)<style.*?</style>"), " ")
                .replace(Regex("(?s)<[^>]+>"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(maxChars)
            JSONObject()
                .put("ok", texto.length >= 120)
                .put("modo", 1)
                .put("url", url)
                .put("titulo", titulo)
                .put("texto", texto)
                .put("links", org.json.JSONArray())
                .put("fallback", true)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("modo", 1)
                .put("erro", "rede: ${e.message}")
        }
    }
}
