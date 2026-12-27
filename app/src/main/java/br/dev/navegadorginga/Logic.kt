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

    const val SESSAO_SEM_PRAZO = -1
    const val SESSAO_PADRAO_MIN = 30
    // Sanidade tecnica apenas: ate 30 dias. Quem escolhe e o Sandro,
    // sem valores pre-definidos.
    const val SESSAO_MAX_MIN = 30 * 24 * 60

    fun duracaoValida(minutos: Int): Boolean = minutos in 1..SESSAO_MAX_MIN

    fun rotuloDuracao(minutos: Int): String = when {
        minutos == SESSAO_SEM_PRAZO -> "ate eu desligar"
        minutos < 60 -> "$minutos min"
        minutos % 60 == 0 -> "${minutos / 60} h"
        else -> "${minutos / 60} h ${minutos % 60} min"
    }

    /** Sessao de controle: prazo escolhido pelo Sandro, ou sem prazo. */
    class Sessao(private val duracaoMs: Long = 30 * 60 * 1000L) {
        var expiraEmMs: Long = 0L
            private set
        var semPrazo: Boolean = false
            private set
        var duracaoMin: Int = SESSAO_PADRAO_MIN
            private set

        fun abrir(agoraMs: Long) {
            semPrazo = false
            expiraEmMs = agoraMs + duracaoMs
        }

        /** Abre (ou muda) a sessao para a duracao escolhida, a partir de agora. */
        fun definirDuracao(minutos: Int, agoraMs: Long) {
            duracaoMin = minutos
            if (minutos == SESSAO_SEM_PRAZO) {
                semPrazo = true
                expiraEmMs = Long.MAX_VALUE
            } else {
                semPrazo = false
                expiraEmMs = agoraMs + minutos.coerceIn(1, SESSAO_MAX_MIN) * 60_000L
            }
        }

        fun renovar(agoraMs: Long) = definirDuracao(duracaoMin, agoraMs)

        /** Estende pelo tempo digitado, somando ao que resta. */
        fun estender(minutos: Int, agoraMs: Long) {
            if (semPrazo || minutos <= 0) return
            val base = maxOf(expiraEmMs, agoraMs)
            expiraEmMs = minOf(
                base + minutos.coerceAtMost(SESSAO_MAX_MIN) * 60_000L,
                agoraMs + SESSAO_MAX_MIN * 60_000L,
            )
            duracaoMin += minutos
        }

        fun fechar() {
            expiraEmMs = 0L
            semPrazo = false
        }

        fun ativa(agoraMs: Long): Boolean = semPrazo || expiraEmMs > agoraMs

        /** -1 quando sem prazo. */
        fun restanteMs(agoraMs: Long): Long =
            if (semPrazo) -1L else maxOf(0L, expiraEmMs - agoraMs)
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

    /** IP literal privado/local/reservado (para conferir DNS). */
    fun ipPrivadoOuLocal(ip: String): Boolean = hostPrivadoOuLocal(ip)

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
            "web scraping", "extrair tabelas", "extrair dados",
            "extrair por seletor", "listar imagens",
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
