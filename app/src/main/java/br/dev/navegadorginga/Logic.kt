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

        @Synchronized
        fun abrir(agoraMs: Long) {
            if (!ativaInterna(agoraMs)) geracao++
            semPrazo = false
            expiraEmMs = agoraMs + duracaoMs
        }

        /** Abre (ou muda) a sessao para a duracao escolhida, a partir de agora. */
        @Synchronized
        fun definirDuracao(minutos: Int, agoraMs: Long) {
            // Sessao nova (estava fechada/vencida) = geracao nova.
            // Trocar o tempo com a sessao aberta mantem a geracao:
            // comando em andamento nao morre por ajuste de prazo.
            if (!ativaInterna(agoraMs)) geracao++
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
        "captura", "esperar", "enviar",
    )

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
