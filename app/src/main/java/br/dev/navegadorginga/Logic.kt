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
        // IPv4 mapeado em IPv6 (::ffff:100.64.0.1) conta como o IPv4.
        val limpo = ip.trim().lowercase().removePrefix("::ffff:")
        val partes = limpo.split(".")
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
            val host = uri.host ?: return url.substringBefore('?').substringBefore('#').take(80)
            host + (uri.path ?: "")
        } catch (e: Exception) {
            url.substringBefore('?').substringBefore('#').take(80)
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

    /**
     * Host literal privado/local/reservado: o navegador nao deve ser
     * usado como ponte para a rede interna (roteador, localhost,
     * outros aparelhos da tailnet). Nomes publicos que resolvem para
     * IP privado sao barrados no nucleo Rust (modo 1); no WebView a
     * barreira e o literal + localhost/.local.
     */
    fun hostPrivadoOuLocal(host: String?): Boolean {
        if (host.isNullOrBlank()) return true
        val h = host.trim().lowercase().removeSurrounding("[", "]")
            .removePrefix("::ffff:")
        if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local") ||
            h.endsWith(".internal") || h.endsWith(".home.arpa")
        ) return true
        if (h.contains(':')) {
            // IPv6: loopback, link-local, unique-local e faixa do Tailscale.
            return h == "::1" || h == "::" || h.startsWith("fe8") || h.startsWith("fe9") ||
                h.startsWith("fea") || h.startsWith("feb") || h.startsWith("fc") ||
                h.startsWith("fd") || h.startsWith("ff")
        }
        val partes = h.split(".")
        if (partes.size != 4) return false
        val o = partes.map { it.toIntOrNull() ?: return false }
        if (o.any { it !in 0..255 }) return true
        return o[0] == 0 || o[0] == 10 || o[0] == 127 ||
            (o[0] == 100 && o[1] in 64..127) ||
            (o[0] == 169 && o[1] == 254) ||
            (o[0] == 172 && o[1] in 16..31) ||
            (o[0] == 192 && o[1] == 168) ||
            (o[0] == 192 && o[1] == 0) ||
            (o[0] == 198 && o[1] in 18..19) ||
            o[0] >= 224
    }

    /** URL que o controle pode abrir: so http/https publico. */
    fun urlPermitida(url: String): Boolean {
        return try {
            val uri = URI(url)
            (uri.scheme == "http" || uri.scheme == "https") &&
                !hostPrivadoOuLocal(uri.host)
        } catch (e: Exception) {
            false
        }
    }

    /** Texto de botao que exige confirmacao antes do clique. */
    fun cliqueSensivel(texto: String): Boolean {
        // Sem acento: "Salvar página" e "salvar pagina" sao o mesmo.
        val t = java.text.Normalizer.normalize(
            texto.lowercase(), java.text.Normalizer.Form.NFD
        ).replace(Regex("\\p{Mn}+"), "")
        return listOf(
            "comprar", "pagar", "finalizar", "confirmar compra", "checkout",
            "enviar", "submit", "excluir", "apagar", "deletar", "remover conta",
            "assinar", "contratar", "transferir", "pix",
            // Ferramentas manuais do Sandro (menu): um elemento da
            // pagina com esse texto nao e acionado sem ele confirmar.
            "salvar pagina em pdf", "salvar pdf", "pdf limpo",
            "salvar texto", "salvar html", "copiar links", "imprimir",
        ).any { t.contains(it) }
    }

    fun limitarMax(valor: Int): Int = valor.coerceIn(200, 30_000)
    fun limitarTimeoutMs(valor: Long): Long = valor.coerceIn(1_000, 60_000)

    /** Extensoes de midia/fonte bloqueadas no modo 2. */
    fun ehMidiaOuFonte(url: String): Boolean {
        val caminho = url.substringBefore('?').lowercase()
        return listOf(
            ".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg", ".ico",
            ".mp4", ".webm", ".mp3", ".ogg", ".woff", ".woff2", ".ttf", ".otf",
        ).any { caminho.endsWith(it) }
    }
}
