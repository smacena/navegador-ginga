package br.dev.navegadorginga

import java.net.URI

/**
 * Logica pura (sem Android), testavel em CI: faixa de rede do
 * Tailscale, normalizacao de endereco, prazo de sessao e redacao do
 * registro. O nucleo Rust tem a mesma regra de faixa; aqui ela fica
 * como rede de seguranca se a biblioteca nativa nao carregar.
 */
object Logic {

    /** 100.64.0.0/10: faixa que o Tailscale usa na tailnet. */
    fun ipNaFaixaTailscale(ip: String): Boolean {
        val partes = ip.trim().split(".")
        if (partes.size != 4) return false
        val octetos = partes.map { it.toIntOrNull() ?: return false }
        if (octetos.any { it !in 0..255 }) return false
        return octetos[0] == 100 && octetos[1] in 64..127
    }

    /**
     * Transforma o que foi digitado na barra em URL: completa esquema,
     * e o que nao parece dominio vira busca.
     */
    fun normalizarEndereco(entrada: String): String {
        val texto = entrada.trim()
        if (texto.isEmpty()) return "about:blank"
        if (texto.startsWith("http://") || texto.startsWith("https://") ||
            texto.startsWith("about:")
        ) {
            return texto
        }
        val pareceDominio = !texto.contains(' ') &&
            (texto.contains('.') || texto.startsWith("localhost"))
        return if (pareceDominio) {
            "https://$texto"
        } else {
            "https://duckduckgo.com/?q=" + java.net.URLEncoder.encode(texto, "UTF-8")
        }
    }

    /** Host + caminho, sem query/fragmento: o registro nao guarda segredo de URL. */
    fun urlParaRegistro(url: String?): String {
        if (url.isNullOrBlank()) return ""
        return try {
            val uri = URI(url)
            val host = uri.host ?: return url.take(80)
            host + (uri.path ?: "")
        } catch (e: Exception) {
            url.take(80)
        }
    }

    /** Sessao de controle: prazo fixo a partir da abertura/renovacao. */
    class Sessao(private val duracaoMs: Long = 30 * 60 * 1000L) {
        var expiraEmMs: Long = 0L
            private set

        fun abrir(agoraMs: Long) {
            expiraEmMs = agoraMs + duracaoMs
        }

        fun renovar(agoraMs: Long) = abrir(agoraMs)

        fun fechar() {
            expiraEmMs = 0L
        }

        fun ativa(agoraMs: Long): Boolean = expiraEmMs > agoraMs

        fun restanteMs(agoraMs: Long): Long = maxOf(0L, expiraEmMs - agoraMs)
    }

    /** Dominios de rastreadores bloqueados no modo 2 (leitura rapida). */
    private val rastreadores = listOf(
        "google-analytics.com", "googletagmanager.com", "doubleclick.net",
        "facebook.net", "connect.facebook.net", "hotjar.com",
        "mixpanel.com", "segment.io", "amplitude.com", "fullstory.com",
        "clarity.ms", "scorecardresearch.com", "quantserve.com",
        "adsystem.com", "adservice.google.com", "pagead2.googlesyndication.com",
    )

    fun ehRastreador(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val h = host.lowercase()
        return rastreadores.any { h == it || h.endsWith(".$it") }
    }

    /** Extensoes de midia/fonte bloqueadas no modo 2. */
    fun ehMidiaOuFonte(url: String): Boolean {
        val caminho = url.substringBefore('?').lowercase()
        return listOf(
            ".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg", ".ico",
            ".mp4", ".webm", ".mp3", ".ogg", ".woff", ".woff2", ".ttf", ".otf",
        ).any { caminho.endsWith(it) }
    }
}
