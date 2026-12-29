package br.dev.navegadorginga

import java.net.URI
import java.text.Normalizer

/**
 * Logica pura (sem Android), testavel em CI: faixa de rede do
 * Tailscale, normalizacao de endereco, prazo/geracao de sessao,
 * redacao do registro, SSRF (formas nao-canonicas de IP incluidas)
 * e clique sensivel. O nucleo Rust tem regras espelhadas; aqui elas
 * ficam como rede de seguranca se a biblioteca nativa nao carregar.
 */
object Logic {

    // ------------------------------------------------------ Tailscale

    /**
     * Faixas que o Tailscale usa na tailnet: 100.64.0.0/10 (IPv4) e
     * fd7a:115c:a1e0::/48 (IPv6). IPv4 mapeado em IPv6
     * (::ffff:100.64.0.1 ou ::ffff:6440:1) conta como o IPv4.
     */
    fun ipNaFaixaTailscale(ip: String): Boolean {
        val limpo = ip.trim().lowercase().removeSurrounding("[", "]")
            .substringBefore('%')
        if (limpo.contains(':')) {
            val grupos = expandirIpv6(limpo) ?: return false
            // Mapeado ::ffff:a.b.c.d
            if (grupos[0] == 0 && grupos[1] == 0 && grupos[2] == 0 &&
                grupos[3] == 0 && grupos[4] == 0 && grupos[5] == 0xffff
            ) {
                return grupos[6] shr 8 == 100 && (grupos[6] and 0xff) in 64..127
            }
            return grupos[0] == 0xfd7a && grupos[1] == 0x115c && grupos[2] == 0xa1e0
        }
        val octetos = ipv4Canonico(limpo) ?: return false
        return octetos[0] == 100 && octetos[1] in 64..127
    }

    /** IPv4 decimal canonico (sem zero a esquerda), ou null. */
    private fun ipv4Canonico(texto: String): IntArray? {
        val partes = texto.split(".")
        if (partes.size != 4) return null
        val octetos = IntArray(4)
        for ((i, parte) in partes.withIndex()) {
            if (parte.isEmpty() || parte.length > 3) return null
            if (!parte.all { it.isDigit() }) return null
            if (parte.length > 1 && parte[0] == '0') return null
            val valor = parte.toIntOrNull() ?: return null
            if (valor !in 0..255) return null
            octetos[i] = valor
        }
        return octetos
    }

    /**
     * Expande IPv6 para 8 grupos de 16 bits, incluindo IPv4 embutido
     * no fim (::ffff:127.0.0.1, ::127.0.0.1). Null se invalido.
     */
    private fun expandirIpv6(texto: String): IntArray? {
        var resto = texto
        var gruposFinais: IntArray? = null
        if (resto.contains('.')) {
            val ultimoDoisPontos = resto.lastIndexOf(':')
            if (ultimoDoisPontos < 0) return null
            val v4 = ipv4Canonico(resto.substring(ultimoDoisPontos + 1)) ?: return null
            gruposFinais = intArrayOf((v4[0] shl 8) or v4[1], (v4[2] shl 8) or v4[3])
            val prefixo = resto.substring(0, ultimoDoisPontos)
            // "::127.0.0.1" -> "::"; "1::127.0.0.1" -> "1::";
            // "1:2:3:4:5:6:127.0.0.1" -> "1:2:3:4:5:6"
            resto = if (prefixo.endsWith(":")) prefixo + ":" else prefixo
        }
        val totalEsperado = if (gruposFinais != null) 6 else 8
        val grupos = IntArray(8)
        fun lerGrupos(trecho: String): List<Int>? {
            if (trecho.isEmpty()) return emptyList()
            val lista = mutableListOf<Int>()
            for (parte in trecho.split(":")) {
                if (parte.isEmpty() || parte.length > 4) return null
                val valor = parte.toIntOrNull(16) ?: return null
                lista.add(valor)
            }
            return lista
        }
        val indiceDuplo = resto.indexOf("::")
        if (indiceDuplo >= 0) {
            if (resto.indexOf("::", indiceDuplo + 2) >= 0) return null
            val esquerda = lerGrupos(resto.substring(0, indiceDuplo)) ?: return null
            val direita = lerGrupos(resto.substring(indiceDuplo + 2)) ?: return null
            if (esquerda.size + direita.size > totalEsperado) return null
            esquerda.forEachIndexed { i, v -> grupos[i] = v }
            direita.forEachIndexed { i, v ->
                grupos[totalEsperado - direita.size + i] = v
            }
        } else {
            val todos = lerGrupos(resto) ?: return null
            if (todos.size != totalEsperado) return null
            todos.forEachIndexed { i, v -> grupos[i] = v }
        }
        if (gruposFinais != null) {
            grupos[6] = gruposFinais[0]
            grupos[7] = gruposFinais[1]
        }
        return grupos
    }

    // ------------------------------------------------------- endereco

    /**
     * Transforma o que foi digitado na barra em URL: completa esquema,
     * e o que nao parece dominio vira busca.
     */
    fun normalizarEndereco(entrada: String): String {
        val texto = entrada.trim()
        if (texto.isEmpty()) return "about:blank"
        val minusculo = texto.lowercase()
        // Esquema nao diferencia maiusculas: "HTTPS://..." e URL, nao busca.
        if (minusculo.startsWith("http://") || minusculo.startsWith("https://")) {
            val esquema = minusculo.substringBefore("://")
            val resto = texto.substring(esquema.length + 3)
            // Sem truque de userinfo: "https://banco.com@evil.com"
            // nao pode parecer banco.com e abrir evil.com; o
            // userinfo sai e sobra o host de verdade.
            // Host irreconhecivel (underscore etc.): vazio, e quem
            // chama bloqueia. Nunca devolve a forma crua.
            return urlSemUserinfoFragmento("$esquema://$resto")
        }
        if (minusculo.startsWith("about:")) return minusculo
        // Autoridade com "@" sem esquema ("banco.com@evil.com") e
        // truque visual: vira busca, nunca abre o host escondido.
        val autoridade = texto.substringBefore('/').substringBefore('?')
            .substringBefore('#')
        val pareceDominio = !texto.contains(' ') && !autoridade.contains('@') &&
            (texto.contains('.') || minusculo.startsWith("localhost"))
        return if (pareceDominio) {
            "https://$texto"
        } else {
            "https://duckduckgo.com/?q=" + java.net.URLEncoder.encode(texto, "UTF-8")
        }
    }

    /**
     * Primeira URL http/https dentro de um texto compartilhado, ou
     * null. Texto sem link nao vira busca nem abre nada (SEND).
     */
    fun extrairUrlHttpDoTexto(texto: String?): String? {
        if (texto.isNullOrBlank()) return null
        val achado = Regex("(?i)https?://[^\\s<>\"']+").find(texto) ?: return null
        // Pontuacao final da frase nao faz parte do endereco.
        val url = achado.value.trimEnd('.', ',', ';', ':', ')', ']', '}', '!', '?')
        return url.takeIf { urlPermitida(it) }
    }

    /**
     * So o host, sem caminho/query/fragmento: o registro nao guarda
     * segredo de URL (token pode morar no caminho). Teto de 120.
     */
    fun urlParaRegistro(url: String?): String {
        if (url.isNullOrBlank()) return ""
        return try {
            val host = URI(url).host ?: return ""
            limparMensagemRegistro(host)
        } catch (e: Exception) {
            ""
        }
    }

    /** Host + caminho sem query/fragmento, para a confirmacao de envio. */
    fun destinoParaConfirmacao(url: String?): String {
        if (url.isNullOrBlank()) return "(destino desconhecido)"
        return try {
            val uri = URI(url)
            val host = uri.host ?: return "(destino desconhecido)"
            // rawPath: %2F continua %2F, nao vira separador falso.
            limparMensagemRegistro(host + (uri.rawPath ?: ""))
        } catch (e: Exception) {
            "(destino desconhecido)"
        }
    }

    /**
     * URL sem userinfo e sem fragmento (query mantida), fail-closed:
     * host que o URI nao reconhece (underscore etc.) devolve vazio,
     * nunca a URL crua com userinfo/fragmento. rawPath/rawQuery
     * preservam %2F e %26 como vieram.
     */
    fun urlSemUserinfoFragmento(url: String): String {
        if (url == "about:blank") return url
        return try {
            val uri = URI(url)
            val esquema = uri.scheme?.lowercase() ?: return ""
            if (esquema != "http" && esquema != "https") return ""
            val host = uri.host ?: return ""
            val hostTexto = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
            val porta = if (uri.port == -1) "" else ":${uri.port}"
            val caminho = uri.rawPath.orEmpty()
            val consulta = uri.rawQuery?.let { "?$it" }.orEmpty()
            "$esquema://$hostTexto$porta$caminho$consulta".take(2_048)
        } catch (e: Exception) {
            ""
        }
    }

    /** Fonte para arquivos salvos: esquema://host[:porta]/caminho, sem query. */
    fun urlParaFonte(url: String?): String {
        if (url.isNullOrBlank()) return ""
        return try {
            val uri = URI(url)
            val esquema = uri.scheme?.lowercase() ?: return ""
            if (esquema != "http" && esquema != "https") return ""
            val host = uri.host ?: return ""
            val hostTexto = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
            val porta = if (uri.port == -1) "" else ":${uri.port}"
            "$esquema://$hostTexto$porta${uri.rawPath.orEmpty()}".take(2_048)
        } catch (e: Exception) {
            ""
        }
    }

    /** href/src que pode voltar ao chamador: http/https e teto de tamanho. */
    fun hrefPermitido(href: String?): Boolean {
        if (href.isNullOrBlank() || href.length > 2_048) return false
        if (href.any { it.code < 0x20 || it.code == 0x7f }) return false
        val minusculo = href.lowercase()
        return minusculo.startsWith("http://") || minusculo.startsWith("https://")
    }

    /** Mensagem de registro: uma linha so, sem controle, teto ~120. */
    fun limparMensagemRegistro(mensagem: String): String {
        val limpa = mensagem.map { c ->
            if (c.code < 0x20 || c.code == 0x7f) ' ' else c
        }.joinToString("").replace(Regex(" {2,}"), " ").trim()
        return if (limpa.length <= 120) limpa else limpa.take(117) + "..."
    }

    // --------------------------------------------------------- sessao

    const val SESSAO_SEM_PRAZO = -1
    const val SESSAO_PADRAO_MIN = 30
    // Sanidade tecnica apenas: ate 30 dias. Quem escolhe e o Sandro,
    // sem valores pre-definidos.
    const val SESSAO_MAX_MIN = 30 * 24 * 60

    fun duracaoValida(minutos: Int): Boolean = minutos in 1..SESSAO_MAX_MIN

    /** Horas/minutos digitados, em Long: sem overflow de horas*60. */
    fun minutosDigitadosValidos(horas: Long, minutos: Long): Int? {
        if (horas < 0 || minutos < 0) return null
        if (horas > SESSAO_MAX_MIN || minutos > SESSAO_MAX_MIN) return null
        val total = horas * 60 + minutos
        return if (total in 1..SESSAO_MAX_MIN.toLong()) total.toInt() else null
    }

    fun rotuloDuracao(minutos: Int): String = when {
        minutos == SESSAO_SEM_PRAZO -> "ate eu desligar"
        minutos < 60 -> "$minutos min"
        minutos % 60 == 0 -> "${minutos / 60} h"
        else -> "${minutos / 60} h ${minutos % 60} min"
    }

    /**
     * Sessao de controle: prazo escolhido pelo Sandro, ou sem prazo.
     * Thread-safe (servidor, UI e relogio leem/escrevem). A geracao
     * (epoch) muda ao fechar e ao abrir sessao nova: comando ou lote
     * da geracao antiga nao continua numa sessao nova, e dialogo de
     * confirmacao pendente nao ressuscita sessao vencida.
     */
    class Sessao(private val duracaoMs: Long = 30 * 60 * 1000L) {
        @Volatile var expiraEmMs: Long = 0L
            private set
        @Volatile var semPrazo: Boolean = false
            private set
        @Volatile var duracaoMin: Int = SESSAO_PADRAO_MIN
            private set
        @Volatile var geracao: Long = 0L
            private set

        /**
         * Interruptor "Permitir toques em janelas incorporadas sem
         * confirmar cada um", escolhido pelo Sandro na tela.
         * Desligado por padrao, vale so nesta sessao: fechar ou
         * vencer desliga, e sessao nova comeca desligada (nunca
         * persiste entre sessoes nem em disco). Ligar nao libera
         * enviar formulario, download, digitacao sensivel nem
         * ferramenta manual: essas confirmacoes continuam.
         */
        @Volatile var toquesIncorporadosPermitidos: Boolean = false
            private set

        /** So o toque fisico dele na tela chama isto, com a sessao viva. */
        @Synchronized
        fun definirToquesIncorporados(ligado: Boolean, agoraMs: Long): Boolean {
            if (!ativaInterna(agoraMs)) {
                toquesIncorporadosPermitidos = false
                return false
            }
            toquesIncorporadosPermitidos = ligado
            return true
        }

        @Synchronized
        fun abrir(agoraMs: Long) {
            if (!ativaInterna(agoraMs)) {
                geracao++
                toquesIncorporadosPermitidos = false
            }
            semPrazo = false
            expiraEmMs = agoraMs + duracaoMs
        }

        /** Abre (ou muda) a sessao para a duracao escolhida, a partir de agora. */
        @Synchronized
        fun definirDuracao(minutos: Int, agoraMs: Long) {
            // Sessao nova (estava fechada/vencida) = geracao nova e
            // interruptor de toques desligado de novo. Trocar o
            // tempo com a sessao aberta mantem geracao e interruptor:
            // comando em andamento nao morre por ajuste de prazo.
            if (!ativaInterna(agoraMs)) {
                geracao++
                toquesIncorporadosPermitidos = false
            }
            duracaoMin = minutos
            if (minutos == SESSAO_SEM_PRAZO) {
                semPrazo = true
                expiraEmMs = Long.MAX_VALUE
            } else {
                semPrazo = false
                expiraEmMs = agoraMs + minutos.coerceIn(1, SESSAO_MAX_MIN) * 60_000L
            }
        }

        @Synchronized
        fun renovar(agoraMs: Long) = definirDuracao(duracaoMin, agoraMs)

        /** Estende pelo tempo digitado, somando ao que resta. */
        @Synchronized
        fun estender(minutos: Int, agoraMs: Long) {
            if (semPrazo || minutos <= 0 || !ativaInterna(agoraMs)) return
            val base = maxOf(expiraEmMs, agoraMs)
            expiraEmMs = minOf(
                base + minutos.coerceAtMost(SESSAO_MAX_MIN) * 60_000L,
                agoraMs + SESSAO_MAX_MIN * 60_000L,
            )
            duracaoMin = (duracaoMin.toLong() + minutos)
                .coerceAtMost(SESSAO_MAX_MIN.toLong()).toInt()
        }

        @Synchronized
        fun fechar() {
            expiraEmMs = 0L
            semPrazo = false
            toquesIncorporadosPermitidos = false
            geracao++
        }

        private fun ativaInterna(agoraMs: Long): Boolean =
            semPrazo || expiraEmMs > agoraMs

        fun ativa(agoraMs: Long): Boolean = ativaInterna(agoraMs)

        /** Ativa e ainda na mesma geracao em que o comando comecou. */
        fun valida(geracaoEsperada: Long, agoraMs: Long): Boolean =
            geracao == geracaoEsperada && ativaInterna(agoraMs)

        /** -1 quando sem prazo. */
        fun restanteMs(agoraMs: Long): Long =
            if (semPrazo) -1L else maxOf(0L, expiraEmMs - agoraMs)
    }

    // ----------------------------------------------------- rastreador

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
        val h = host.lowercase().trimEnd('.')
        return rastreadores.any { h == it || h.endsWith(".$it") }
    }

    // ------------------------------------------------------------ SSRF

    /**
     * Host literal privado/local/reservado, incluindo formas
     * nao-canonicas que o resolvedor aceita como IP: decimal unico
     * (2130706433), hex (0x7f000001), octal (0177.0.0.1), curto
     * (127.1), ponto final (localhost., roteador.local.) e IPv6
     * expandido/mapeado/compativel ([0:0:0:0:0:0:0:1],
     * [::ffff:7f00:1], [::127.0.0.1]). Host numerico fora da forma
     * canonica e recusado inteiro, mesmo se apontasse para IP
     * publico: forma estranha nao tem uso legitimo aqui.
     */
    fun hostPrivadoOuLocal(host: String?): Boolean {
        if (host.isNullOrBlank()) return true
        val h = host.trim().lowercase().removeSurrounding("[", "]")
            .substringBefore('%').trimEnd('.')
        if (h.isEmpty()) return true
        if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local") ||
            h.endsWith(".internal") || h.endsWith(".home.arpa")
        ) return true
        if (h.contains(':')) {
            val grupos = expandirIpv6(h) ?: return true
            return ipv6PrivadoOuLocal(grupos)
        }
        // Forma numerica (inet_aton): 1 a 4 partes decimal/octal/hex.
        val partes = h.split(".")
        if (partes.size in 1..4 && partes.all { parteNumerica(it) }) {
            val canonico = ipv4Canonico(h)
            if (canonico == null) return true // nao-canonico: recusado
            return ipv4PrivadoOuLocal(canonico)
        }
        return false
    }

    private fun parteNumerica(parte: String): Boolean {
        if (parte.isEmpty()) return false
        return if (parte.startsWith("0x")) {
            parte.length > 2 && parte.substring(2).all {
                it.isDigit() || it in 'a'..'f'
            }
        } else {
            parte.all { it.isDigit() }
        }
    }

    private fun ipv4PrivadoOuLocal(o: IntArray): Boolean =
        o[0] == 0 || o[0] == 10 || o[0] == 127 ||
            (o[0] == 100 && o[1] in 64..127) ||
            (o[0] == 169 && o[1] == 254) ||
            (o[0] == 172 && o[1] in 16..31) ||
            (o[0] == 192 && o[1] == 168) ||
            // 192.0.0.0/24 (atribuicoes IETF) e 192.0.2.0/24
            // (TEST-NET-1); 192.0.1.x e publico. Paridade com o Rust.
            (o[0] == 192 && o[1] == 0 && (o[2] == 0 || o[2] == 2)) ||
            (o[0] == 192 && o[1] == 88 && o[2] == 99) || // 6to4 relay obsoleto
            (o[0] == 198 && o[1] in 18..19) ||
            (o[0] == 198 && o[1] == 51 && o[2] == 100) ||
            (o[0] == 203 && o[1] == 0 && o[2] == 113) ||
            o[0] >= 224

    private fun ipv6PrivadoOuLocal(g: IntArray): Boolean {
        // :: (nao especificado) e ::1 (loopback)
        if (g.all { it == 0 }) return true
        if (g[7] == 1 && g.take(7).all { it == 0 }) return true
        // Mapeado ::ffff:a.b.c.d e compativel ::a.b.c.d
        if (g.take(5).all { it == 0 } && (g[5] == 0xffff || g[5] == 0)) {
            return ipv4PrivadoOuLocal(
                intArrayOf(g[6] shr 8, g[6] and 0xff, g[7] shr 8, g[7] and 0xff)
            )
        }
        // NAT64 local-use 64:ff9b:1::/48: inteiro fora, mesmo com
        // IPv4 publico embutido (nao e faixa global).
        if (g[0] == 0x64 && g[1] == 0xff9b && g[2] == 1) return true
        // NAT64 bem-conhecido 64:ff9b::/96 com IPv4 embutido
        if (g[0] == 0x64 && g[1] == 0xff9b && g[2] == 0) {
            return ipv4PrivadoOuLocal(
                intArrayOf(g[6] shr 8, g[6] and 0xff, g[7] shr 8, g[7] and 0xff)
            )
        }
        // 6to4 2002::/16 com IPv4 privado embutido
        if (g[0] == 0x2002) {
            return ipv4PrivadoOuLocal(
                intArrayOf(g[1] shr 8, g[1] and 0xff, g[2] shr 8, g[2] and 0xff)
            )
        }
        return (g[0] and 0xfe00) == 0xfc00 || // unique-local fc00::/7 (inclui Tailscale)
            (g[0] and 0xffc0) == 0xfe80 || // link-local fe80::/10
            (g[0] and 0xffc0) == 0xfec0 || // site-local fec0::/10 (obsoleto)
            (g[0] and 0xff00) == 0xff00 || // multicast
            (g[0] == 0x2001 && g[1] == 0x0db8) || // documentacao 2001:db8::/32
            (g[0] == 0x2001 && g[1] == 0x0002) || // benchmarking 2001:2::/48
            (g[0] == 0x2001 && g[1] == 0x0000) || // Teredo 2001::/32
            (g[0] == 0x2001 && (g[1] and 0xfff0) == 0x0020) || // ORCHIDv2 2001:20::/28
            (g[0] == 0x5f00) || // SRv6 SIDs 5f00::/16
            (g[0] == 0x0100 && g[1] == 0 && g[2] == 0 && g[3] == 0) // descarte 100::/64
    }

    /** IP literal privado/local/reservado (para conferir DNS). */
    fun ipPrivadoOuLocal(ip: String): Boolean = hostPrivadoOuLocal(ip)

    /** URL que pode abrir: so http/https publico, com host de verdade. */
    fun urlPermitida(url: String): Boolean {
        return try {
            val uri = URI(url)
            (uri.scheme == "http" || uri.scheme == "https") &&
                uri.host != null &&
                (uri.port == -1 || uri.port in 1..65535) &&
                !hostPrivadoOuLocal(uri.host)
        } catch (e: Exception) {
            false
        }
    }

    // ------------------------------------------------- clique sensivel

    /** Sem acento, minusculo, espacos colapsados: comparacao de rotulo. */
    fun normalizarRotulo(texto: String): String =
        Normalizer.normalize(texto.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()

    /** Casamento exato normalizado (nunca substring). */
    fun rotulosIguais(a: String, b: String): Boolean =
        normalizarRotulo(a) == normalizarRotulo(b) && normalizarRotulo(a).isNotEmpty()

    /**
     * Texto de botao que exige confirmacao antes do clique.
     * Fronteira de palavra: "pix" nao casa em "Pixel", "pay" nao
     * casa em "paper". Frases das ferramentas manuais do Sandro
     * entram tambem: elemento da pagina com esse texto nao e
     * acionado sem ele confirmar.
     */
    fun cliqueSensivel(texto: String): Boolean {
        val t = normalizarRotulo(texto)
        // Rotulo vazio confirma: botao sem texto nenhum e justamente
        // o que nao da para julgar sem o Sandro olhar.
        if (t.isEmpty()) return true
        val palavras = t.split(" ").toSet()
        val sensiveis = setOf(
            // Portugues
            "comprar", "compre", "pagar", "pague", "pagamento", "finalizar",
            "finalize", "confirmar", "confirme", "aceitar", "aceite",
            "autorizar", "autorize", "concordo", "resgatar", "resgate",
            "obter", "obtenha", "instalar", "instale", "remover", "remova",
            "cancelar", "cancele", "publicar", "publique", "sacar", "saque",
            "entrar", "entre", "login", "enviar", "envie", "excluir",
            "exclua", "apagar", "apague", "deletar", "delete", "assinar",
            "assine", "contratar", "contrate", "transferir", "transfira",
            "pix", "checkout", "imprimir", "baixar", "download",
            // Genericos: "Continuar/OK/Sim" e onde o passo sensivel
            // costuma se esconder atras de rotulo inocente.
            "continuar", "continue", "ok", "sim", "prosseguir",
            "avancar", "seguinte", "yes", "proceed", "next",
            // Ingles
            "buy", "pay", "payment", "purchase", "checkout", "delete",
            "remove", "send", "confirm", "subscribe", "withdraw",
            "submit", "allow", "accept", "authorize", "authorise",
            "install", "redeem", "publish", "cancel",
        )
        if (palavras.any { it in sensiveis }) return true
        val frases = listOf(
            "place order", "sign in", "log in", "confirmar compra",
            "remover conta", "excluir conta", "salvar pagina em pdf",
            "salvar pdf", "pdf limpo", "salvar texto", "salvar html",
            "copiar links", "web scraping", "extrair tabelas",
            "extrair dados", "extrair por seletor", "listar imagens",
        )
        val cercado = " $t "
        return frases.any { cercado.contains(" $it ") }
    }

    /**
     * Campo cuja digitacao pede confirmacao (senha, OTP, cartao,
     * codigo, documento, nascimento, chave). Alem de tipo/
     * autocomplete/nome/id, recebe rotulo visivel, placeholder e
     * aria-label: campo chamado "campo1" com rotulo "Codigo" nao
     * passa batido. Fronteira de palavra: "pin" nao casa em
     * "pinterest", "code" nao casa em "codec".
     */
    fun campoSensivel(
        tipo: String?,
        autocomplete: String?,
        nomeOuId: String?,
        rotuloOuDica: String? = null,
    ): Boolean {
        val t = tipo.orEmpty().lowercase()
        val auto = autocomplete.orEmpty().lowercase()
        if (t == "password") return true
        if (auto.contains("one-time-code") || auto.contains("cc-") ||
            auto.contains("current-password") || auto.contains("new-password") ||
            auto.contains("bday")
        ) return true
        // camelCase vira palavras: "codigoVerificacao" -> codigo verificacao.
        fun palavrasDe(texto: String?): Set<String> {
            val separado = texto.orEmpty()
                .replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), " ")
            return normalizarRotulo(separado).split(" ").filter { it.isNotEmpty() }.toSet()
        }
        val palavras = palavrasDe(nomeOuId) + palavrasDe(rotuloOuDica)
        return palavras.any {
            it in setOf(
                "senha", "password", "otp", "cvv", "cvc", "cartao", "card",
                "codigo", "code", "token", "pin", "cpf", "nascimento",
                "chave", "birth", "seguranca", "verificacao",
            )
        }
    }

    /**
     * Rotulo guardado da leitura do modo 2 contra o rotulo real na
     * tela visivel (transferencia de ID): igual normalizado, ou o
     * real comeca pelo guardado (a leitura corta em 80 caracteres).
     * Divergiu, a acao recusa em vez de clicar em outro elemento.
     */
    fun rotulosCompativeisTransferencia(guardado: String, real: String): Boolean {
        val g = normalizarRotulo(guardado)
        val r = normalizarRotulo(real)
        if (g.isEmpty() || r.isEmpty()) return g == r
        return r == g || r.startsWith("$g ")
    }

    // ------------------------------------- servidor de controle

    /**
     * Conexao que nasce no proprio aparelho nao e a tailnet: app
     * local ou pagina aberta no celular conectando no 100.x dele
     * mesmo tem remoto igual ao local, ou remoto igual a algum
     * endereco proprio do aparelho. Recusa nos dois casos.
     */
    fun enderecoProprioRecusado(
        remoto: String,
        local: String,
        proprios: Set<String>,
    ): Boolean {
        fun norm(ip: String) = ip.trim().lowercase()
            .removeSurrounding("[", "]").substringBefore('%')
        val r = norm(remoto)
        if (r.isEmpty()) return true
        if (r == norm(local)) return true
        return proprios.any { norm(it) == r }
    }

    /** Teto de conexoes simultaneas por IP remoto (das vagas totais). */
    class LimitadorPorIp(private val tetoPorIp: Int = 2) {
        private val contagem = java.util.concurrent.ConcurrentHashMap<String, Int>()
        private val trava = Any()

        fun adquirir(ip: String): Boolean = synchronized(trava) {
            val atual = contagem[ip] ?: 0
            if (atual >= tetoPorIp) {
                false
            } else {
                contagem[ip] = atual + 1
                true
            }
        }

        fun liberar(ip: String) = synchronized(trava) {
            val atual = (contagem[ip] ?: 1) - 1
            if (atual <= 0) contagem.remove(ip) else contagem[ip] = atual
        }
    }

    /**
     * Vagas de conexao por geracao de sessao. Conexao da sessao
     * anterior que ainda esta terminando (entregando o JSON dela,
     * como deve) nao bloqueia a sessao nova com "fila cheia": o
     * teto vale por geracao, com um teto duro global (o dobro) so
     * para o numero de threads nao crescer sem limite se ele
     * fechar e reabrir varias vezes com conexoes presas no
     * watchdog.
     */
    class LimitadorConexoes(
        private val tetoPorGeracao: Int = 4,
        private val tetoPorIp: Int = 2,
        private val tetoGlobal: Int = 8,
    ) {
        private class Balde {
            var total: Int = 0
            val porIp = mutableMapOf<String, Int>()
        }

        private val baldes = mutableMapOf<Long, Balde>()
        private var totalGlobal: Int = 0
        private val trava = Any()

        fun adquirir(ip: String, geracao: Long): Boolean = synchronized(trava) {
            val balde = baldes.getOrPut(geracao) { Balde() }
            val doIp = balde.porIp[ip] ?: 0
            if (balde.total >= tetoPorGeracao || doIp >= tetoPorIp ||
                totalGlobal >= tetoGlobal
            ) {
                if (balde.total == 0) baldes.remove(geracao)
                false
            } else {
                balde.total++
                balde.porIp[ip] = doIp + 1
                totalGlobal++
                true
            }
        }

        fun liberar(ip: String, geracao: Long) = synchronized(trava) {
            val balde = baldes[geracao] ?: return@synchronized
            if (balde.total <= 0) {
                baldes.remove(geracao)
                return@synchronized
            }
            balde.total--
            totalGlobal = maxOf(0, totalGlobal - 1)
            val doIp = (balde.porIp[ip] ?: 1) - 1
            if (doIp <= 0) balde.porIp.remove(ip) else balde.porIp[ip] = doIp
            if (balde.total == 0) baldes.remove(geracao)
        }
    }

    /** Deadline de comando ja estourou (esperou na fila alem do teto). */
    fun prazoEstourado(deadlineMs: Long, agoraMs: Long): Boolean =
        agoraMs >= deadlineMs

    // ------------------------------------------------------- comandos

    /**
     * Lista fechada de comandos do servidor de controle. As
     * ferramentas manuais do Sandro (PDF, scraping, salvar) nao
     * estao aqui e nunca entram: so o toque fisico dele dispara.
     */
    val comandosPermitidos = setOf(
        "status", "abrir", "voltar", "avancar", "recarregar", "ler",
        "extrair", "ler_rapido", "clicar", "digitar", "rolar",
        "captura", "esperar", "enviar", "tocar",
    )

    // ---------------------------------------------------------- toque

    /**
     * Toque por coordenadas normalizadas (0-1000 nos dois eixos,
     * relativos a area visivel do WebView da aba ativa). Nasceu do
     * episodio Epic (28/12/2026): o modal de checkout R$ 0,00 vive
     * num iframe cross-origin que a leitura nao enxerga e o clique
     * por texto nao alcanca ("elemento nao encontrado"). O toque e
     * despachado SOMENTE no WebView (dispatchTouchEvent dele),
     * nunca na interface nativa: barra, menu e ferramentas manuais
     * ficam fora do alcance por construcao.
     */
    fun coordenadaToqueValida(x: Double, y: Double): Boolean =
        x.isFinite() && y.isFinite() && x in 0.0..1000.0 && y in 0.0..1000.0

    /**
     * Normalizado -> pixel dentro do WebView. 1000 cai no ultimo
     * pixel (tamanho-1), nunca fora: o toque nao vaza para a
     * interface nativa nem nas bordas.
     */
    fun toqueParaPixel(normalizado: Double, tamanhoPx: Int): Float {
        if (tamanhoPx <= 0) return 0f
        val fracao = (normalizado / 1000.0).coerceIn(0.0, 1.0)
        return (fracao * (tamanhoPx - 1)).toFloat()
            .coerceIn(0f, (tamanhoPx - 1).toFloat())
    }

    enum class DecisaoToque { EXECUTAR, CONFIRMAR, RECUSAR_SESSAO, RECUSAR_COORDENADA }

    /**
     * Interruptor da sessao desligado (padrao): cada toque pede
     * confirmacao na tela. Ligado pelo Sandro nesta sessao: executa
     * sem confirmacao individual, com registro. Sessao invalida ou
     * coordenada fora recusam sempre, interruptor nao salva.
     */
    fun decidirToque(
        sessaoValida: Boolean,
        interruptorLigado: Boolean,
        x: Double,
        y: Double,
    ): DecisaoToque = when {
        !coordenadaToqueValida(x, y) -> DecisaoToque.RECUSAR_COORDENADA
        !sessaoValida -> DecisaoToque.RECUSAR_SESSAO
        interruptorLigado -> DecisaoToque.EXECUTAR
        else -> DecisaoToque.CONFIRMAR
    }

    /**
     * Motivo para nao tocar agora mesmo com a decisao tomada:
     * dialogo nativo aberto (menu, abas, tempo) cobre a pagina e o
     * toque cairia as cegas atras dele; Activity pausada nao esta
     * na tela do Sandro; ponto sob o teclado acertaria o teclado
     * ou a pagina deslocada por ele; video em tela cheia nao e a
     * pagina. Cada motivo vira erro_tipo proprio no JSON.
     */
    enum class RecusaToque(val erroTipo: String, val erro: String) {
        DIALOGO_ABERTO(
            "dialogo_aberto",
            "dialogo do app aberto sobre a pagina; nada tocado",
        ),
        ACTIVITY_PAUSADA(
            "activity_pausada",
            "app fora da tela (Activity pausada); nada tocado",
        ),
        TECLADO_ABERTO(
            "teclado_aberto",
            "ponto sob o teclado aberto; feche o teclado e tente de novo",
        ),
        TELA_CHEIA(
            "tela_cheia",
            "video em tela cheia; saia da tela cheia para tocar na pagina",
        ),
    }

    fun recusaToque(
        dialogoAberto: Boolean,
        activityPausada: Boolean,
        pontoSobTeclado: Boolean,
        telaCheia: Boolean,
    ): RecusaToque? = when {
        telaCheia -> RecusaToque.TELA_CHEIA
        dialogoAberto -> RecusaToque.DIALOGO_ABERTO
        activityPausada -> RecusaToque.ACTIVITY_PAUSADA
        pontoSobTeclado -> RecusaToque.TECLADO_ABERTO
        else -> null
    }

    /**
     * O ponto (em pixels do WebView) cai na faixa que o teclado
     * ocupa na janela? Com adjustResize + insets o WebView
     * encolhe e o ponto nao alcanca o teclado; a checagem cobre
     * aparelho/teclado que sobrepoe sem encolher. Sem teclado
     * (altura 0) nunca recusa.
     */
    fun pontoSobTeclado(
        pyPx: Float,
        topoWebViewPx: Int,
        alturaJanelaPx: Int,
        alturaTecladoPx: Int,
    ): Boolean {
        if (alturaTecladoPx <= 0 || alturaJanelaPx <= 0) return false
        val topoTeclado = alturaJanelaPx - alturaTecladoPx
        return topoWebViewPx + pyPx >= topoTeclado
    }

    /**
     * A autorizacao do toque continua valendo no instante do
     * despacho (e de novo antes do UP)? Sessao da mesma geracao
     * viva, pagina a mesma (URL nao trocou desde a decisao/
     * confirmacao) e a base da autorizacao de pe: ou ele
     * confirmou este toque na tela, ou o interruptor da sessao
     * continua ligado. Desligou o interruptor, fechou a sessao
     * ou a pagina navegou no meio: nao toca (e, se o DOWN ja
     * desceu, sobe ACTION_CANCEL em vez de UP).
     */
    fun autorizacaoToqueAindaVale(
        sessaoValida: Boolean,
        confirmadoNaTela: Boolean,
        interruptorLigado: Boolean,
        mesmaPagina: Boolean,
    ): Boolean =
        sessaoValida && mesmaPagina && (confirmadoNaTela || interruptorLigado)

    /**
     * Margem do marcador do toque: centro do anel exatamente no
     * ponto, mesmo nas bordas — margem negativa e permitida, sem
     * empurrar o centro para dentro (anel deslocado marcaria o
     * lugar errado justamente onde o toque e mais duvidoso).
     */
    fun margemMarcadorToque(px: Float, tamanhoPx: Int): Int =
        Math.round(px - tamanhoPx / 2f)

    // ---------------------------------------------- confirmacao na tela

    /**
     * Desfecho da confirmacao, sem colapsar tudo em "nao": quem
     * chamou devolve JSON legivel distinguindo negado, fila cheia,
     * prazo esgotado sem resposta e sessao encerrada. Resposta
     * vazia (curl 52) nao e desfecho aceitavel.
     */
    enum class ResultadoConfirmacao {
        APROVADO, NEGADO, FILA_CHEIA, PRAZO_ESGOTADO, SESSAO_ENCERRADA,
    }

    /** (erro, erro_tipo) para o JSON; null se aprovado. */
    fun erroConfirmacao(
        resultado: ResultadoConfirmacao,
        acaoNegada: String,
    ): Pair<String, String>? = when (resultado) {
        ResultadoConfirmacao.APROVADO -> null
        ResultadoConfirmacao.NEGADO ->
            acaoNegada to "confirmacao_negada"
        ResultadoConfirmacao.FILA_CHEIA ->
            "fila de confirmacao cheia; nada foi executado" to
                "fila_confirmacao_cheia"
        ResultadoConfirmacao.PRAZO_ESGOTADO ->
            ("confirmacao nao respondida dentro do prazo; " +
                "dialogo dispensado e nada foi executado") to
                "aguardando_confirmacao"
        ResultadoConfirmacao.SESSAO_ENCERRADA ->
            "sessao de controle encerrada ou trocada" to "sessao_encerrada"
    }

    const val CONFIRMACAO_MAX_MS = 60_000L
    // Margem para a resposta JSON sair antes do watchdog fechar.
    const val CONFIRMACAO_MARGEM_MS = 5_000L

    /**
     * Quanto a confirmacao pode esperar: no maximo 60 s e nunca
     * alem do deadline do comando menos a margem de resposta.
     * Zero = nao pergunta, devolve prazo esgotado na hora.
     */
    fun esperaConfirmacaoMs(deadlineMs: Long, agoraMs: Long): Long =
        minOf(CONFIRMACAO_MAX_MS, deadlineMs - CONFIRMACAO_MARGEM_MS - agoraMs)
            .coerceAtLeast(0L)

    /**
     * Espera pos-acao (ex.: pagina carregar depois do toque) sem
     * cruzar o deadline do comando menos a margem de resposta:
     * o cliente nao pode receber 504 de um toque que ja
     * aconteceu — ele tentaria de novo e tocaria duas vezes.
     * Deadline Long.MAX_VALUE = sem deadline, vale o timeout.
     */
    fun esperaAteDeadlineMs(
        timeoutMs: Long,
        deadlineMs: Long,
        agoraMs: Long,
        margemMs: Long = CONFIRMACAO_MARGEM_MS,
    ): Long {
        if (deadlineMs == Long.MAX_VALUE) return timeoutMs.coerceAtLeast(0L)
        return minOf(timeoutMs, deadlineMs - margemMs - agoraMs)
            .coerceAtLeast(0L)
    }

    /** Deadline util (com margem de resposta) ja estourou? */
    fun deadlineUtilEstourado(
        deadlineMs: Long,
        agoraMs: Long,
        margemMs: Long = CONFIRMACAO_MARGEM_MS,
    ): Boolean =
        deadlineMs != Long.MAX_VALUE && agoraMs >= deadlineMs - margemMs

    // ------------------------------------- efeito postado na UI thread

    /**
     * Motivo para um efeito postado na UI thread (evaluateJavascript
     * de clique/digitacao/envio/leitura, loadUrl de abrir/navegar/
     * transferir, captura) NAO executar quando o runnable finalmente
     * roda: a espera de quem postou estourou e ele ja respondeu
     * falha (cancelado), a sessao da geracao fechou/trocou, ou o
     * prazo util do comando passou. Sem esta rechecagem dentro do
     * runnable, o efeito acontecia orfao depois da resposta de
     * falha/sessao encerrada — e um retry do cliente duplicava
     * clique sensivel, digitacao ou envio. Null = pode executar.
     * Limite: JS ja submetido ao renderer (evaluateJavascript ja
     * chamado) nao tem como ser recolhido; a trava cobre tudo que
     * ainda nao foi submetido.
     */
    enum class RecusaEfeito {
        CANCELADO, SESSAO_ENCERRADA, PRAZO_ESGOTADO, ABA_TROCOU,
    }

    fun recusaEfeito(
        cancelado: Boolean,
        sessaoValida: Boolean,
        deadlineMs: Long,
        agoraMs: Long,
        abaVale: Boolean = true,
    ): RecusaEfeito? = when {
        cancelado -> RecusaEfeito.CANCELADO
        !sessaoValida -> RecusaEfeito.SESSAO_ENCERRADA
        deadlineUtilEstourado(deadlineMs, agoraMs) ->
            RecusaEfeito.PRAZO_ESGOTADO
        // A aba capturada na decisao nao e mais a ativa (trocou,
        // fechou ou o WebView foi recriado): submeter o JS nela
        // executaria clique/digitacao/envio numa pagina que o
        // Sandro nao esta vendo, orfao da confirmacao.
        !abaVale -> RecusaEfeito.ABA_TROCOU
        else -> null
    }

    /**
     * A aba capturada ainda e a mesma da decisao? Mesma aba ativa,
     * ainda na lista de abas e com o mesmo WebView (processo de
     * renderizacao morto recria o WebView da aba: view nova nao e
     * a pagina que foi lida/confirmada).
     */
    fun abaAindaVale(
        idCapturado: Long,
        idAtiva: Long,
        emAbas: Boolean,
        mesmoView: Boolean,
    ): Boolean = idCapturado == idAtiva && emAbas && mesmoView

    // --------------------------------- navegacao segurada por DNS

    /**
     * Geracao de navegacao de um alvo (aba visivel ou WebView
     * rapido do modo 2): toda navegacao nova incrementa e cancela
     * a segurada anterior que ainda espera o DNS aprovar para
     * carregar. Sem incrementar em TODA navegacao nova — link com
     * host ja no cache positivo, loadUrl direto de comando,
     * limpar o modo 2, fechar a sessao — a segurada antiga
     * carregava depois, orfa, por cima da pagina nova. Quem
     * segura captura a geracao que incrementou e recheca antes de
     * carregar, em todos os caminhos (DNS assincrono e cache
     * positivo postado na UI thread). Voltar/avancar/recarregar
     * manuais (barra, sistema/preditivo, menu) incrementam
     * sincronamente antes de goBack/goForward/reload, e tentativa
     * bloqueada antes de carregar (endereco digitado, comando
     * abrir, ler_rapido, link externo) invalida a segurada do
     * alvo: intencao de ir para outro lugar nao deixa a antiga
     * carregar depois. Limite da API do WebView, declarado:
     * submit POST e history.back()/navegacao SPA da propria
     * pagina nao passam por shouldOverrideUrlLoading nem sao
     * expostos ao app, entao essas navegacoes nao incrementam a
     * geracao e uma segurada anterior ainda pode carregar depois
     * delas.
     */
    class GeracaoNavegacao {
        private val atual = java.util.concurrent.atomic.AtomicInteger(0)

        /** Navegacao nova: cancela a segurada e devolve a geracao dela. */
        fun novaNavegacao(): Int = atual.incrementAndGet()

        /** Invalida a segurada sem navegar (limpar/fechar sessao). */
        fun invalidar() {
            atual.incrementAndGet()
        }

        /** A geracao capturada ainda e a vigente (ninguem navegou depois)? */
        fun aindaVale(geracao: Int): Boolean = atual.get() == geracao
    }

    /**
     * Descarga do contador agregado de eventos da pagina: agenda
     * SO no primeiro evento suprimido da janela (pendentes == 1).
     * Agendar tambem no segundo (o teto antigo era > 2) deixava
     * dois runnables por chave/janela; o segundo acordava com o
     * mapa ja descarregado, mas era trabalho e retencao a toa.
     */
    fun deveAgendarDescargaEventos(pendentes: Int): Boolean =
        pendentes == 1

    // ------------------------------------------- tetos da leitura

    // Teto de elementos da leitura (o JS ja para em 80; pagina
    // hostil que adultera JSON.stringify/slice pode devolver mais,
    // e quem saneia e o Kotlin, sinalizando o truncamento).
    const val MAX_ELEMENTOS_PAGINA = 80

    // Teto da resposta crua do JS de comando: acima disso a pagina
    // adulterou a propria serializacao; a resposta e recusada em
    // vez de parseada sem teto. Leitura legitima (texto ate
    // 30 mil + 80 elementos) fica muito abaixo.
    const val MAX_RESPOSTA_JS_CHARS = 512_000

    /**
     * Resposta crua do JS (a string ainda embrulhada que o
     * evaluateJavascript entrega) grande demais para desembrulhar?
     * O teto e conferido no tamanho ANTES de desembrulhar/parsear:
     * pagina hostil que adultera a serializacao nao faz o app
     * copiar e parsear uma string gigante so para recusar depois.
     * Vale para avaliarJs e avaliarJsTexto (o mesmo callback).
     */
    fun respostaJsGrandeDemais(
        tamanho: Int?,
        teto: Int = MAX_RESPOSTA_JS_CHARS,
    ): Boolean = tamanho != null && tamanho > teto

    // ------------------------------ resultado de acao (lista fechada)

    /**
     * Resultado de acao (clicar/digitar/enviar/rolar) saneado em
     * lista fechada: o JSON que o JS da pagina devolve nao volta
     * ao cliente como veio — pagina hostil podia pendurar campo
     * desconhecido enorme ou dado qualquer na resposta do comando.
     * So ok, erro/erro_tipo tetados, truncado e UM detalhe
     * conhecido da acao (clicou/campo/via, ou y da rolagem).
     */
    data class ResultadoAcaoSaneado(
        val ok: Boolean,
        val erro: String?,
        val erroTipo: String?,
        val truncado: Boolean,
        val detalheChave: String?,
        val detalhe: String?,
        val y: Long?,
    )

    private val detalhesAcaoPermitidos = setOf("clicou", "campo", "via")

    fun sanearResultadoAcao(
        campos: Map<String, Any?>,
        chaveDetalhe: String?,
    ): ResultadoAcaoSaneado {
        val erro = (campos["erro"] as? String)?.take(300)
            ?.takeIf { it.isNotBlank() }
        // erro_tipo so no formato conhecido (minusculas e _):
        // texto livre da pagina nao vira tipo de erro do protocolo.
        val erroTipo = (campos["erro_tipo"] as? String)
            ?.takeIf { it.matches(Regex("[a-z][a-z0-9_]{0,59}")) }
        val detalhe = if (chaveDetalhe in detalhesAcaoPermitidos) {
            (campos[chaveDetalhe] as? String)?.take(80)
                ?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val yBruto = (campos["y"] as? Number)?.toDouble()
        val y = if (chaveDetalhe == "y" && yBruto != null &&
            yBruto.isFinite()
        ) {
            yBruto.toLong().coerceIn(0L, 10_000_000L)
        } else {
            null
        }
        return ResultadoAcaoSaneado(
            ok = campos["ok"] == true,
            erro = erro,
            erroTipo = erroTipo,
            truncado = campos["truncado"] == true,
            detalheChave = if (detalhe != null) chaveDetalhe else null,
            detalhe = detalhe,
            y = y,
        )
    }

    // -------------------------------------- eventos da pagina (teto)

    // Teto de chaves (tipo|host) dos mapas de agregacao de eventos
    // da pagina: host variado em massa nao faz o mapa crescer sem
    // limite na memoria do app.
    const val MAX_EVENTOS_PAGINA_CHAVES = 256

    /**
     * Garante espaco para [chaveNova] num mapa tetado, despejando
     * as chaves mais antigas (ordem de insercao) ate caber. Chave
     * que ja esta no mapa nao despeja ninguem.
     */
    fun <K, V> garantirEspacoMapaTetado(
        mapa: MutableMap<K, V>,
        chaveNova: K,
        teto: Int = MAX_EVENTOS_PAGINA_CHAVES,
    ) {
        if (chaveNova in mapa) return
        while (mapa.size >= teto && mapa.isNotEmpty()) {
            mapa.remove(mapa.keys.first())
        }
    }

    /** Texto da pagina com teto; segundo valor = truncou aqui. */
    fun limitarTextoPagina(texto: String, max: Int): Pair<String, Boolean> {
        val teto = max.coerceAtLeast(0)
        return if (texto.length > teto) {
            texto.take(teto) to true
        } else {
            texto to false
        }
    }

    /** Elementos truncados no saneamento ou ja no JS? */
    fun elementosPaginaTruncados(
        totalRecebido: Int,
        jaTruncadoNoJs: Boolean,
    ): Boolean = jaTruncadoNoJs || totalRecebido > MAX_ELEMENTOS_PAGINA

    // ------------------------------------------- janelas incorporadas

    /** Contagem vinda do JS, saneada: nunca negativa nem absurda. */
    fun limitarContagemJanelas(valor: Int): Int = valor.coerceIn(0, 10_000)

    /**
     * Dica da leitura quando ha iframe/janela incorporada visivel:
     * o conteudo dela nao entra na leitura (sem acesso: outra
     * origem, janela isolada por sandbox, ou ainda sem documento
     * acessivel), entao o caminho e captura + tocar. No modo 2
     * (leitura fora da tela) a dica nao pode mandar tocar nesta
     * leitura: captura e tocar sao sempre da aba visivel, entao
     * ela diz para abrir a pagina na aba visivel antes. Null
     * quando nao ha janela visivel E a contagem foi completa:
     * contagem truncada com zero visiveis ate o teto de varredura
     * ainda gera dica, porque pode haver janela visivel alem do
     * teto que a leitura nao viu.
     */
    fun dicaJanelasIncorporadas(
        visiveis: Int,
        semAcesso: Int,
        modoRapido: Boolean = false,
        contagemTruncada: Boolean = false,
    ): String? {
        val v = limitarContagemJanelas(visiveis)
        if (v == 0) {
            if (!contagemTruncada) return null
            val caminhoTruncada = if (modoRapido) {
                "Esta leitura e fora da tela: captura e tocar sao da aba " +
                    "visivel, nao desta pagina. Abra a pagina na aba visivel " +
                    "(abrir) e so entao use captura + tocar (x/y de 0 a 1000)."
            } else {
                "Use captura para ver e tocar (x/y de 0 a 1000) para tocar nela."
            }
            return "A contagem de janelas incorporadas parou no teto de " +
                "varredura e nenhuma visivel foi vista ate ali; pode haver " +
                "janela visivel alem do teto que a leitura nao enxerga. " +
                caminhoTruncada
        }
        val sem = limitarContagemJanelas(semAcesso).coerceAtMost(v)
        val detalhe = if (sem > 0) {
            " ($sem sem acesso ao conteudo: outra origem ou janela isolada)"
        } else {
            ""
        }
        val truncada = if (contagemTruncada) {
            " A contagem parou no teto de varredura e pode haver mais."
        } else {
            ""
        }
        val caminho = if (modoRapido) {
            "Esta leitura e fora da tela: captura e tocar sao da aba " +
                "visivel, nao desta pagina. Abra a pagina na aba visivel " +
                "(abrir) e so entao use captura + tocar (x/y de 0 a 1000)."
        } else {
            "Use captura para ver e tocar (x/y de 0 a 1000) para tocar nela."
        }
        return "Ha $v janela(s) incorporada(s) visivel(is)$detalhe que a " +
            "leitura nao enxerga por dentro.$truncada $caminho"
    }

    // ---------------------------------------------------- erro JSON

    /**
     * Corpo de erro sempre JSON, mesmo sem org.json (accept lotado,
     * watchdog, excecao): {"ok":false,"erro":...} com escape.
     * Nenhum caminho conhecido fecha a conexao sem corpo para o
     * cliente legitimo.
     */
    fun corpoErroJson(erro: String, erroTipo: String? = null): String {
        fun escapar(texto: String): String = buildString {
            for (c in texto) {
                when (c) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (c.code < 0x20) {
                        append("\\u%04x".format(c.code))
                    } else {
                        append(c)
                    }
                }
            }
        }
        val tipo = if (erroTipo.isNullOrBlank()) {
            ""
        } else {
            ",\"erro_tipo\":\"${escapar(erroTipo)}\""
        }
        return "{\"ok\":false,\"erro\":\"${escapar(erro)}\"$tipo}"
    }

    fun comandoPermitido(comando: String): Boolean = comando in comandosPermitidos

    /**
     * Profundidade de aninhamento do JSON antes do parse: JSON muito
     * aninhado nao pode estourar a pilha do parser.
     */
    fun jsonProfundidadeOk(texto: String, teto: Int = 32): Boolean {
        var profundidade = 0
        var emString = false
        var escapado = false
        for (c in texto) {
            if (emString) {
                when {
                    escapado -> escapado = false
                    c == '\\' -> escapado = true
                    c == '"' -> emString = false
                }
                continue
            }
            when (c) {
                '"' -> emString = true
                '{', '[' -> {
                    profundidade++
                    if (profundidade > teto) return false
                }
                '}', ']' -> profundidade--
            }
        }
        return true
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

    // ---------------------------------------------------------- abas

    const val MAX_ABAS = 10

    /**
     * Estado puro das abas (ids estaveis, ativa, limite): a
     * MainActivity espelha isto com um WebView por aba. Nunca
     * fica sem aba; fechar a ativa ativa a vizinha (a seguinte,
     * ou a anterior se era a ultima); abrir alem do limite
     * recusa sem mexer no estado.
     */
    class Abas(private val maximo: Int = MAX_ABAS) {
        private val ids = mutableListOf<Long>()
        private var proximoId = 1L
        var ativaId: Long = -1L
            private set
        val quantidade: Int get() = ids.size
        val lista: List<Long> get() = ids.toList()
        val indiceAtiva: Int get() = ids.indexOf(ativaId)

        /** Abre aba nova e a ativa; null se bateu no limite. */
        fun abrir(): Long? {
            if (ids.size >= maximo) return null
            val id = proximoId++
            ids.add(id)
            ativaId = id
            return id
        }

        fun ativar(id: Long): Boolean {
            if (id !in ids) return false
            ativaId = id
            return true
        }

        /**
         * Fecha a aba; retorna a que ficou ativa. Fechar a unica
         * aba nao fecha: abre uma nova no lugar (navegador nunca
         * fica sem aba) e retorna o id novo.
         */
        fun fechar(id: Long): Long {
            val indice = ids.indexOf(id)
            if (indice < 0) return ativaId
            ids.removeAt(indice)
            if (ids.isEmpty()) {
                val novo = proximoId++
                ids.add(novo)
                ativaId = novo
                return novo
            }
            if (ativaId == id) {
                ativaId = ids[minOf(indice, ids.size - 1)]
            }
            return ativaId
        }
    }

    // --------------------------------------------------------- midia

    /**
     * Janela de midia apos toque fisico do Sandro na pagina:
     * players como o do G1 chamam play() de forma assincrona
     * (anuncio/carregamento antes), perdem o gesto que o WebView
     * exige e caem para reproducao muda. Dentro da janela apos o
     * toque, play com som e liberado; fora dela, autoplay com som
     * continua barrado.
     */
    const val JANELA_MIDIA_MS = 90_000L

    fun midiaLiberada(ultimoToqueMs: Long, agoraMs: Long): Boolean =
        ultimoToqueMs > 0 && agoraMs >= ultimoToqueMs &&
            agoraMs - ultimoToqueMs <= JANELA_MIDIA_MS

    /** Host legivel para lista de abas; null se nao houver. */
    fun hostDaUrl(url: String): String? {
        if (url.isBlank() || url == "about:blank") return null
        val host = try {
            java.net.URI(url).host
        } catch (e: Exception) {
            null
        } ?: url.substringAfter("://", "")
            .substringBefore('/').substringBefore(':')
            .substringAfter('@').ifBlank { return null }
        return host.lowercase().removePrefix("www.")
    }
}
