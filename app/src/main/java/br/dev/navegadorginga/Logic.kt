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
     *
     * Lei de Postel (0.3.4): o app arruma a entrada baguncada em vez
     * de devolver erro — espacos em volta dos pontos, virgula no
     * lugar do ponto no dominio, esquema escrito torto
     * ("https//", "https:/"), ponto final, TLD digitado errado dos
     * jeitos obvios (.con/.cmo/.ocm/.vom viram .com) e espaco no
     * caminho vira %20. Correcao so quando e segura: texto com
     * cara de busca continua busca, e truque de userinfo (com ou
     * sem esquema) nao abre o host escondido: na barra vira
     * busca; em comando remoto (postel=false) bloqueia (vazio).
     */
    fun normalizarEndereco(entrada: String, postel: Boolean = true): String {
        // Zero-width e afins de copiar/colar saem; espaco repetido
        // vira um so.
        var texto = entrada.replace(Regex("[\\u200B-\\u200D\\uFEFF]"), "")
            .trim().replace(Regex("\\s+"), " ")
        if (texto.isEmpty()) return "about:blank"
        // Esquema torto: "https//x", "https:/x", "https: //x",
        // "https:\\\\x" viram "https://x" antes de qualquer decisao.
        if (postel) {
            texto = texto.replace(
                Regex("(?i)^(https?)\\s*:\\s*[/\\\\]{0,2}\\s*"), "$1://",
            ).replace(Regex("(?i)^(https?)//"), "$1://")
        }
        val minusculo = texto.lowercase()
        // Esquema nao diferencia maiusculas: "HTTPS://..." e URL, nao busca.
        if (minusculo.startsWith("http://") || minusculo.startsWith("https://")) {
            val esquema = minusculo.substringBefore("://")
            val restoBruto = texto.substring(esquema.length + 3)
            val restoArrumado = if (postel) arrumarAutoridade(restoBruto) else restoBruto
            // Espaco so no caminho vira %20; na autoridade o
            // arrumarAutoridade ja tirou os de volta dos pontos.
            val corte = restoArrumado.indexOfFirst {
                it == '/' || it == '?' || it == '#'
            }.let { if (it < 0) restoArrumado.length else it }
            val resto = restoArrumado.substring(0, corte) +
                restoArrumado.substring(corte).replace(" ", "%20")
            // Sem truque de userinfo: "https://banco.com@evil.com"
            // nao pode parecer banco.com e abrir evil.com nem
            // abrir o host escondido em silencio. Na barra vira
            // busca (como sem esquema); em comando remoto
            // (postel=false) devolve vazio e quem chama bloqueia
            // — sem vazar o texto para o buscador.
            val autoridadeBruta = restoBruto.substringBefore('/')
                .substringBefore('?').substringBefore('#')
            if (autoridadeBruta.contains('@')) {
                return if (postel) {
                    "https://duckduckgo.com/?q=" +
                        java.net.URLEncoder.encode(texto, "UTF-8")
                } else {
                    ""
                }
            }
            // Host irreconhecivel (underscore etc.): vazio, e quem
            // chama bloqueia. Nunca devolve a forma crua.
            val base = urlSemUserinfoFragmento("$esquema://$resto")
            // Fragmento e rota SPA legitima na barra: preserva
            // (a limpeza de fragmento vale para registro/fonte).
            val fragmento = resto.substringAfter('#', "")
            return if (base.isNotEmpty() && fragmento.isNotEmpty()) {
                "$base#$fragmento"
            } else {
                base
            }
        }
        if (minusculo.startsWith("about:")) return minusculo
        val arrumado = if (postel) arrumarAutoridade(texto) else texto
        // Autoridade com "@" sem esquema ("banco.com@evil.com") e
        // truque visual: vira busca, nunca abre o host escondido.
        val autoridade = arrumado.substringBefore('/').substringBefore('?')
            .substringBefore('#')
        // Espaco so e aceito no caminho (depois da primeira "/"):
        // "exemplo.com/minha pagina" e URL; "g1 globo" e busca.
        val espacoSoNoCaminho = !autoridade.contains(' ') &&
            (!arrumado.contains(' ') ||
                arrumado.indexOf('/') in 1 until arrumado.indexOf(' '))
        // Correcao Postel com espaco/virgula so vira dominio se o
        // rotulo final for TLD conhecido: "hello,world" e "1,5"
        // continuam busca, nao URL inventada.
        val autoridadeOriginal = texto.substringBefore('/')
            .substringBefore('?').substringBefore('#')
        val houveCorrecao = postel && (autoridadeOriginal.contains(',') ||
            Regex("\\s\\.|\\.\\s").containsMatchIn(autoridadeOriginal))
        val tldConhecido = autoridade.substringBefore(':')
            .substringAfterLast('.').lowercase() in TLDS_CONHECIDOS
        val pareceDominio = espacoSoNoCaminho && !autoridade.contains('@') &&
            (autoridade.lowercase().startsWith("localhost") ||
                (autoridade.contains('.') && (!houveCorrecao || tldConhecido)))
        return if (pareceDominio) {
            "https://" + arrumado.replace(" ", "%20")
        } else {
            "https://duckduckgo.com/?q=" + java.net.URLEncoder.encode(texto, "UTF-8")
        }
    }

    /**
     * Arruma so a autoridade (host[:porta]) de um endereco digitado:
     * espacos em volta dos pontos somem, virgula entre rotulos vira
     * ponto, ponto repetido colapsa, ponto final sai e TLD obvio
     * digitado errado (.con/.cmo/.ocm/.vom) vira .com. Caminho,
     * query e fragmento passam intactos. Autoridade com "@" ou com
     * espaco no meio nao e mexida (quem decide busca/bloqueio e o
     * chamador, com a forma original visivel).
     */
    private val TLDS_CONHECIDOS = setOf(
        "com", "br", "net", "org", "io", "dev", "app", "co", "me",
        "info", "edu", "gov", "xyz", "site", "online", "tech", "ai",
        "gg", "tv", "cc", "mil", "jus", "leg", "mp", "tc",
        "uk", "pt", "es", "shop", "news", "store", "blog", "de",
        "fr", "it", "jp", "cn", "au", "ca", "mx", "ar", "cl", "pe",
    )

    private fun arrumarAutoridade(texto: String): String {
        val corte = texto.indexOfFirst { it == '/' || it == '?' || it == '#' }
            .let { if (it < 0) texto.length else it }
        var autoridade = texto.substring(0, corte)
        val resto = texto.substring(corte)
        if (autoridade.contains('@')) return texto
        autoridade = autoridade.replace(Regex("\\s*\\.\\s*"), ".")
        // Virgula vira ponto so sem espaco na autoridade:
        // "www,exemplo.com" e dominio torto; "receita, bolo" e busca.
        if (!autoridade.contains(' ')) {
            autoridade = autoridade.replace(',', '.')
        }
        autoridade = autoridade.replace(Regex("\\.{2,}"), ".")
            .trim('.')
        // Porta no fim nao entra na correcao de TLD.
        val host = autoridade.substringBefore(':')
        val porta = autoridade.substring(host.length)
        val rotulos = host.split('.')
        val hostArrumado = if (rotulos.size >= 2 &&
            rotulos.last().lowercase() in setOf("con", "cmo", "ocm", "vom")
        ) {
            (rotulos.dropLast(1) + "com").joinToString(".")
        } else {
            host
        }
        return hostArrumado + porta + resto
    }

    // ------------------------------------------ validacao na hora

    /**
     * Estado de um campo para validacao na hora (regra 3): mensagem
     * curta em pt-BR e se pode confirmar. Puro, testavel; a UI so
     * mostra e pinta a borda.
     */
    data class EstadoCampo(val valido: Boolean, val mensagem: String)

    /** Tempo de sessao digitado: valida enquanto digita. */
    fun validarTempoSessao(
        horasTexto: String, minutosTexto: String, semPrazo: Boolean,
    ): EstadoCampo {
        if (semPrazo) return EstadoCampo(true, "Sessao ate voce desligar.")
        val horas = horasTexto.trim()
        val minutos = minutosTexto.trim()
        if (horas.isEmpty() && minutos.isEmpty()) {
            return EstadoCampo(false, "Digite horas ou minutos.")
        }
        if (horas.startsWith("-") || minutos.startsWith("-")) {
            return EstadoCampo(false, "Sem numero negativo.")
        }
        fun numero(texto: String, rotulo: String): Pair<Long?, EstadoCampo?> {
            if (texto.isEmpty()) return 0L to null
            if (texto.any { it == '.' || it == ',' }) {
                return null to EstadoCampo(false, "$rotulo: so numero inteiro.")
            }
            val valor = texto.toLongOrNull()
                ?: return null to EstadoCampo(false, "$rotulo: numero grande demais.")
            return valor to null
        }
        val (h, erroH) = numero(horas, "Horas")
        if (erroH != null) return erroH
        val (m, erroM) = numero(minutos, "Minutos")
        if (erroM != null) return erroM
        val total = minutosDigitadosValidos(h ?: 0L, m ?: 0L)
            ?: return EstadoCampo(
                false,
                if ((h ?: 0L) == 0L && (m ?: 0L) == 0L) {
                    "Mais que zero: a sessao precisa de um tempo."
                } else {
                    "Maximo de 30 dias."
                },
            )
        return EstadoCampo(true, "Sessao de ${rotuloDuracao(total)}.")
    }

    /**
     * Seletor CSS digitado: vazio, longo demais ou com colchete/
     * parenteses/aspas abertos sao apontados na hora. Nao tenta
     * ser um parser CSS completo — quem valida de verdade e o
     * querySelectorAll; aqui e so o erro obvio, cedo.
     */
    fun validarSeletorCss(seletor: String): EstadoCampo {
        val texto = seletor.trim()
        if (texto.isEmpty()) return EstadoCampo(false, "Digite um seletor.")
        if (texto.length > 500) {
            return EstadoCampo(false, "Longo demais (maximo 500 caracteres).")
        }
        var colchetes = 0
        var parenteses = 0
        var aspas: Char? = null
        var anterior = ' '
        var barrasSeguidas = 0
        var anteriorEscapado = false
        var repetidoForaDeAspas = false
        for (c in texto) {
            val escapado = barrasSeguidas % 2 == 1
            if (aspas == null && !escapado && !anteriorEscapado &&
                ((c == '.' && anterior == '.') || (c == ',' && anterior == ','))
            ) {
                repetidoForaDeAspas = true
            }
            if (aspas != null) {
                if (c == aspas && !escapado) aspas = null
            } else if (escapado) {
                // Caractere escapado (\\], \\(, \\) nao abre nem fecha.
            } else when (c) {
                '"', '\'' -> aspas = c
                '[' -> colchetes++
                ']' -> colchetes--
                '(' -> parenteses++
                ')' -> parenteses--
            }
            if (colchetes < 0) return EstadoCampo(false, "Fecha colchete sem abrir: confira o ].")
            if (parenteses < 0) return EstadoCampo(false, "Fecha parenteses sem abrir: confira o ).")
            anteriorEscapado = escapado
            barrasSeguidas = if (c == '\\') barrasSeguidas + 1 else 0
            anterior = c
        }
        if (aspas != null) return EstadoCampo(false, "Aspas abertas: feche a aspa.")
        if (colchetes > 0) return EstadoCampo(false, "Colchete aberto: falta o ].")
        if (parenteses > 0) return EstadoCampo(false, "Parenteses aberto: falta o ).")
        if (texto.last() in ">+~,") {
            return EstadoCampo(false, "Seletor termina em combinador: falta o elemento.")
        }
        if (repetidoForaDeAspas) {
            return EstadoCampo(false, "Ponto ou virgula repetido: confira.")
        }
        return EstadoCampo(true, "Pronto para extrair.")
    }

    // ------------------------------------- espera honesta (regras 2/9)

    /**
     * Rotulo de espera com prazo honesto: tempo decorrido de
     * verdade, sem percentual inventado. "Gerando PDF… 3 s".
     */
    fun rotuloEspera(etapa: String, decorridoMs: Long): String {
        val segundos = (decorridoMs.coerceAtLeast(0) / 1000).toInt()
        return if (segundos <= 0) "$etapa…" else "$etapa… $segundos s"
    }

    /**
     * Rotulo de carregamento de pagina: host + percentual que o
     * WebView reportou (dado real dele, nao inventado), e depois
     * de 15 s avisa que esta demorando. Percentual fora de 0..100
     * e cortado; 100 some (quem chama esconde o chip).
     */
    fun rotuloCarregando(host: String?, percentual: Int, decorridoMs: Long): String {
        val nome = host?.takeIf { it.isNotBlank() } ?: "pagina"
        val pct = percentual.coerceIn(0, 100)
        val base = "Carregando $nome · $pct%"
        return if (decorridoMs >= 15_000) {
            "$base — demorando, da para parar"
        } else {
            base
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
        // Controles, bidi e zero-width fora: registro nao e
        // forjado nem esconde texto (auditoria 5).
        val limpa = mensagem.map { c ->
            if (c.code < 0x20 || c.code == 0x7f ||
                c in '\u200B'..'\u200F' || c in '\u202A'..'\u202E' ||
                c in '\u2066'..'\u2069' || c == '\uFEFF'
            ) {
                ' '
            } else {
                c
            }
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
        minutos >= 24 * 60 -> {
            val dias = minutos / (24 * 60)
            val resto = minutos % (24 * 60)
            when {
                resto == 0 -> "$dias dia(s)"
                resto % 60 == 0 -> "$dias dia(s) e ${resto / 60} h"
                resto < 60 -> "$dias dia(s) e $resto min"
                else -> "$dias dia(s), ${resto / 60} h e ${resto % 60} min"
            }
        }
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
         * Interruptor de delegacao da sessao ("Permitir acoes na
         * pagina sem confirmar cada uma"), escolhido pelo Sandro
         * na tela. Nome do campo e historico (nasceu na 0.3.3 so
         * para toques em janela incorporada); desde a 0.3.5 o
         * escopo e: tocar, arrastar e clique sensivel por
         * nome/id dentro da pagina executam sem confirmacao
         * individual — a autorizacao e a sessao aberta por ele
         * mais este interruptor ligado. Desligado por padrao,
         * vale so nesta sessao: fechar ou vencer desliga, e
         * sessao nova comeca desligada (nunca persiste entre
         * sessoes nem em disco). Ligar NAO libera enviar
         * formulario (inclui clicar em botao submit), download,
         * digitacao sensivel, permissao de site nem ferramenta
         * manual: essas confirmacoes/negacoes continuam sempre.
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

    /**
     * Instante (elapsedRealtime) do alarme inexacto que fecha a
     * sessao no vencimento mesmo com a CPU dormindo (Doze): o
     * tique de 1 s em Handler nao roda com a CPU dormindo, e sem
     * alarme o servico/notificacao ficavam alem do prazo. Null
     * sem prazo (nada para vencer) ou restante desconhecido.
     * Alarme inexacto (setAndAllowWhileIdle, sem permissao nova,
     * sem exact alarm, sem wake lock) pode atrasar minutos em
     * Doze profundo — residual declarado; comando ja recusa por
     * prazo vencido mesmo antes do fechamento formal.
     */
    fun instanteAlarmeVencimentoMs(
        agoraElapsedMs: Long,
        restanteMs: Long,
        semPrazo: Boolean,
    ): Long? =
        if (semPrazo || restanteMs < 0) null
        else agoraElapsedMs + restanteMs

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
                // Userinfo (usuario:senha@) fora: phishing e
                // credencial em URL nao entram por nenhum portao
                // (manual, extensao, painel, DNR, download).
                uri.userInfo == null &&
                uri.host != null &&
                (uri.port == -1 || uri.port in 1..65535) &&
                !hostPrivadoOuLocal(uri.host)
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Decisao de navegacao (bug real 0.8.0, pagina oficial da
     * extensao no S22): shouldOverrideUrlLoading recebe tambem
     * navegacao de SUBFRAME (iframe). Tratar iframe como frame
     * principal sequestrava a aba: host frio era segurado para
     * DNS e depois carregado com loadUrl, que so carrega no
     * topo — a aba saia da loja para a URL do iframe, gerava
     * novos subframes e entrava em tempestade de navegacao,
     * com toast de bloqueio repetido para data:/blob:/intent:
     * de iframe. Subframe nunca segura, nunca carrega no topo
     * e nunca avisa na tela: http/https publico e os esquemas
     * inertes do proprio documento (data:, blob:, about:)
     * seguem no iframe (a barreira SSRF/DNS/DNR continua na
     * interceptacao de cada pedido); o resto e bloqueado em
     * silencio, so com registro.
     */
    /**
     * Subframe documento (iframe) vs subrecurso: so o
     * documento emoldurado cai no regime WAR; script/style
     * da propria pagina privilegiada segue normal. Sem
     * Sec-Fetch-Dest, fail-closed (trata como documento).
     */
    fun cabecalho(
        cabecalhos: Map<String, String>?,
        nome: String,
    ): String? = cabecalhos?.entries?.firstOrNull {
        it.key.equals(nome, ignoreCase = true)
    }?.value

    fun ehDocumentoEmoldurado(
        framePrincipal: Boolean,
        secFetchDest: String?,
    ): Boolean {
        if (framePrincipal) return false
        // Allowlist de subrecurso: object/embed/frame/
        // fencedframe e qualquer destino desconhecido caem
        // no regime WAR (fail-closed).
        return secFetchDest !in setOf(
            "script", "style", "image", "font", "empty",
            "worker", "sharedworker", "serviceworker",
            "audio", "video", "track", "manifest", "json",
        )
    }

    enum class DecisaoNavegacao {
        /** Deixa o WebView carregar (retorna false). */
        PERMITIR,
        /** Frame principal de host frio: segurar e validar DNS. */
        SEGURAR_DNS,
        /** Bloquear avisando na tela (frame principal). */
        BLOQUEAR_AVISO,
        /** Bloquear em silencio, so registro (subframe). */
        BLOQUEAR_SILENCIOSO,
    }

    fun decidirNavegacao(
        url: String,
        framePrincipal: Boolean,
        cachePositivo: Boolean,
    ): DecisaoNavegacao {
        val limpa = url.trim()
        if (limpa == "about:blank") return DecisaoNavegacao.PERMITIR
        if (!framePrincipal) {
            val esquema = limpa.substringBefore(':', "")
                .lowercase()
            return when {
                esquema in setOf("data", "blob", "about") ->
                    DecisaoNavegacao.PERMITIR
                urlPermitida(limpa) -> DecisaoNavegacao.PERMITIR
                else -> DecisaoNavegacao.BLOQUEAR_SILENCIOSO
            }
        }
        if (!urlPermitida(limpa)) {
            return DecisaoNavegacao.BLOQUEAR_AVISO
        }
        return if (cachePositivo) {
            DecisaoNavegacao.PERMITIR
        } else {
            DecisaoNavegacao.SEGURAR_DNS
        }
    }

    /**
     * Nome de download seguro: sem caminho, sem nome oculto
     * (.bashrc), sem so pontos/espacos, com teto. O
     * DownloadManager recebe isto, nunca o nome cru do site.
     */
    fun nomeDownloadSeguro(bruto: String?): String {
        var nome = (bruto ?: "")
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('.', ' ', '_')
            .take(120)
            .trim('.', ' ')
        if (nome.isEmpty()) nome = "download"
        return nome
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
            // Resgate/biblioteca e aceite: "Adicionar a biblioteca"
            // e "Aceito" sao o passo sensivel do episodio Epic;
            // com a delegacao ligada andam sem confirmar, sem ela
            // confirmam (0.3.5).
            "adicionar", "adicione", "aceito", "aceita",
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
        "captura", "esperar", "enviar", "tocar", "arrastar",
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
        ESQUELETO_VISIVEL(
            "esqueleto_visivel",
            "pagina ainda coberta pelo esqueleto de carregamento; " +
                "espere pintar e tente de novo, nada tocado",
        ),
    }

    fun recusaToque(
        dialogoAberto: Boolean,
        activityPausada: Boolean,
        pontoSobTeclado: Boolean,
        telaCheia: Boolean,
        esqueletoVisivel: Boolean = false,
    ): RecusaToque? = when {
        telaCheia -> RecusaToque.TELA_CHEIA
        dialogoAberto -> RecusaToque.DIALOGO_ABERTO
        activityPausada -> RecusaToque.ACTIVITY_PAUSADA
        // Esqueleto cobre a pagina: gesto despachado direto no
        // WebView atravessaria a cobertura e agiria as cegas
        // sobre pagina que ele nao esta vendo. Recusa com
        // erro_tipo proprio enquanto visivel (a confirmacao na
        // tela esconde o esqueleto antes de perguntar, entao o
        // caminho confirmado nao e barrado por isto na entrada).
        esqueletoVisivel -> RecusaToque.ESQUELETO_VISIVEL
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

    // -------------------------------------------------------- arrastar

    /**
     * Arrastar por coordenadas normalizadas (x1/y1 -> x2/y2, 0 a
     * 1000 relativos a area visivel do WebView da aba ativa).
     * Nasceu do episodio Epic de 29/12/2026: o botao dentro da
     * janela incorporada estava abaixo da area visivel dela e
     * precisava rolar DENTRO da janela — tocar nao arrasta, e o
     * `rolar` (JS) rola a pagina principal, nao a janela. Mesmo
     * regime do tocar: gesto despachado SOMENTE no WebView
     * (DOWN/MOVE interpolado/UP), nunca na interface nativa;
     * interruptor da sessao ligado executa sem confirmar,
     * desligado confirma na tela com a descricao do gesto.
     */
    const val ARRASTAR_DURACAO_PADRAO_MS = 350L
    const val ARRASTAR_DURACAO_MIN_MS = 100L
    const val ARRASTAR_DURACAO_MAX_MS = 2_000L

    /**
     * Deslocamento minimo real do arrastar (magnitude em
     * unidades normalizadas 0..1000): abaixo disto e pressao
     * longa disfarcada (dx=1 em 2000 ms segurava o dedo no
     * lugar), nao arrastar. 24/1000 da tela ainda permite
     * rolagem curta legitima (ex.: dy=30) e recusa o gesto
     * parado; para apertar um ponto existe o tocar.
     */
    const val ARRASTAR_DISTANCIA_MINIMA = 24.0

    fun duracaoArrastarValida(duracaoMs: Long): Boolean =
        duracaoMs in ARRASTAR_DURACAO_MIN_MS..ARRASTAR_DURACAO_MAX_MS

    enum class DecisaoArrastar {
        EXECUTAR, CONFIRMAR,
        RECUSAR_SESSAO, RECUSAR_COORDENADA, RECUSAR_DURACAO,
    }

    /**
     * Deslocamento abaixo de [ARRASTAR_DISTANCIA_MINIMA] nao e
     * arrastar (seria pressao longa disfarcada): recusa como
     * coordenada invalida e manda usar tocar ou arrastar mais.
     */
    fun decidirArrastar(
        sessaoValida: Boolean,
        interruptorLigado: Boolean,
        x1: Double,
        y1: Double,
        x2: Double,
        y2: Double,
        duracaoMs: Long,
    ): DecisaoArrastar = when {
        !coordenadaToqueValida(x1, y1) || !coordenadaToqueValida(x2, y2) ||
            kotlin.math.hypot(x2 - x1, y2 - y1) <
                ARRASTAR_DISTANCIA_MINIMA ->
            DecisaoArrastar.RECUSAR_COORDENADA
        !duracaoArrastarValida(duracaoMs) ->
            DecisaoArrastar.RECUSAR_DURACAO
        !sessaoValida -> DecisaoArrastar.RECUSAR_SESSAO
        interruptorLigado -> DecisaoArrastar.EXECUTAR
        else -> DecisaoArrastar.CONFIRMAR
    }

    /** Um passo do arrastar: atraso desde o DOWN e ponto normalizado. */
    data class PassoArrastar(val atrasoMs: Long, val x: Double, val y: Double)

    /**
     * Passos MOVE interpolados entre inicio e fim (o DOWN e o
     * inicio, no atraso 0; o ultimo passo e o fim exato, no
     * atraso da duracao, onde o UP acontece). Passo a cada
     * ~16 ms, teto de 125 passos: gesto bounded, sem inundar o
     * WebView de eventos. Todos os pontos ficam dentro de
     * 0..1000 se inicio/fim estiverem (interpolacao linear de
     * pontos validos), e o pixel continua clampado por
     * toqueParaPixel: o gesto nao vaza para a interface nativa.
     */
    fun passosArrastar(
        x1: Double,
        y1: Double,
        x2: Double,
        y2: Double,
        duracaoMs: Long,
    ): List<PassoArrastar> {
        val duracao = duracaoMs.coerceIn(
            ARRASTAR_DURACAO_MIN_MS, ARRASTAR_DURACAO_MAX_MS,
        )
        val passos = (duracao / 16).toInt().coerceIn(2, 125)
        return (1..passos).map { i ->
            val fracao = i.toDouble() / passos
            PassoArrastar(
                atrasoMs = duracao * i / passos,
                x = x1 + (x2 - x1) * fracao,
                y = y1 + (y2 - y1) * fracao,
            )
        }
    }

    /**
     * O arrastar inteiro (duracao + margem de resposta) cabe no
     * prazo util do comando? Comecar um gesto que o cliente vai
     * ver como 504 convida a repetir o arrastar. Deadline
     * Long.MAX_VALUE = sem deadline, cabe.
     */
    fun arrastarCabeNoPrazo(
        duracaoMs: Long,
        deadlineMs: Long,
        agoraMs: Long,
        margemMs: Long = CONFIRMACAO_MARGEM_MS,
    ): Boolean =
        deadlineMs == Long.MAX_VALUE ||
            agoraMs + duracaoMs + margemMs <= deadlineMs

    // ------------------------------------------- clique sensivel (0.3.5)

    /**
     * Clique sensivel precisa de confirmacao na tela? Desde a
     * 0.3.5, com o interruptor da sessao ligado, clique sensivel
     * por nome/id DENTRO da pagina (Obter, Adicionar, Aceito...)
     * NAO pede confirmacao individual: a autorizacao e a sessao
     * aberta pelo Sandro mais o interruptor. Botao submit (ou
     * input de imagem) e enviar formulario disfarcado de clique:
     * confirma SEMPRE, interruptor nao libera — igual ao
     * comando enviar, ao download e a digitacao sensivel, que
     * nao passam por esta funcao e continuam confirmando.
     * Clique nao sensivel nunca confirmou e continua nao
     * confirmando.
     */
    fun cliquePrecisaConfirmacao(
        sensivel: Boolean,
        ehSubmitFormulario: Boolean,
        interruptorLigado: Boolean,
    ): Boolean =
        ehSubmitFormulario || (sensivel && !interruptorLigado)

    /**
     * Retrato do elemento no instante da resolucao: TODOS os
     * campos que entram na classificacao sensivel/submit e no
     * destino. O JS do clique confirmado recalcula o retrato no
     * mesmo instante do clique e aborta se qualquer campo
     * mudou — mutacao entre resolver e clicar (type=button
     * virando type=submit+formaction, aria-label/href virando
     * sensivel) nao fura o "submit confirma SEMPRE" nem a
     * delegacao: aborta e manda reler, e a proxima tentativa
     * classifica o elemento novo (submit confirma). Igualdade
     * exata e fail-closed: mudanca inocente tambem aborta.
     */
    data class RetratoClique(
        val rotulos: List<String>,
        val href: String,
        val tipo: String,
        val identidade: String,
        val acaoEfetiva: String,
        val metodoEfetivo: String,
    )

    /** Submit pelo tipo ou pelo destino efetivo resolvido. */
    fun ehSubmitClique(tipo: String, acaoEfetiva: String): Boolean =
        tipo == "submit" || tipo == "image" || acaoEfetiva.isNotBlank()

    fun cliqueSensivelRetrato(retrato: RetratoClique): Boolean =
        retrato.rotulos.ifEmpty { listOf("") }
            .any { cliqueSensivel(it) } ||
            (retrato.identidade.isNotBlank() &&
                cliqueSensivel(retrato.identidade)) ||
            cliqueSensivel(destinoParaConfirmacao(retrato.href)) ||
            cliqueSensivel(destinoParaConfirmacao(retrato.acaoEfetiva)) ||
            ehSubmitClique(retrato.tipo, retrato.acaoEfetiva)

    /** Retrato mudou (rotulos comparados como conjunto)? */
    fun retratoCliqueMudou(
        esperado: RetratoClique,
        atual: RetratoClique,
    ): Boolean =
        esperado.copy(rotulos = esperado.rotulos.toSet().sorted()) !=
            atual.copy(rotulos = atual.rotulos.toSet().sorted())

    /**
     * Retrato do campo de digitacao na resolucao: todos os
     * campos da classificacao sensivel. O JS da digitacao
     * confirmada recalcula e aborta se mudou — autocomplete/
     * nome/rotulo virando sensivel entre resolver e digitar
     * nao recebe valor sem confirmacao.
     */
    data class RetratoCampo(
        val tipo: String,
        val autocomplete: String,
        val nome: String,
        val placeholder: String,
        val aria: String,
        val label: String,
        val rotulo: String,
    )

    fun campoSensivelRetrato(retrato: RetratoCampo): Boolean =
        campoSensivel(
            retrato.tipo, retrato.autocomplete, retrato.nome,
            listOf(
                retrato.rotulo, retrato.placeholder,
                retrato.aria, retrato.label,
            ).joinToString(" "),
        )

    fun retratoCampoMudou(
        esperado: RetratoCampo,
        atual: RetratoCampo,
    ): Boolean = esperado != atual

    // --------------------------------- diagnostico local (checklist)

    /**
     * Ha endereco IPv4 da faixa da tailnet (100.64.0.0/10) entre
     * os enderecos locais enumerados? E o sinal local de que a
     * interface do Tailscale esta de pe neste aparelho. Nao
     * prova que o Muse alcanca a porta (ACL, rede e o outro
     * lado nao sao detectaveis daqui) — so que a interface
     * existe. IPv6 da tailnet nao conta aqui: o Tailscale no
     * Android atribui o 100.x, e e ele que o guia usa.
     */
    fun temIpTailnetV4(enderecos: List<String>): Boolean =
        enderecos.any { !it.contains(':') && ipNaFaixaTailscale(it) }

    /** Primeiro endereco 100.x da lista, para mostrar na tela dele. */
    fun ipTailnetV4(enderecos: List<String>): String? =
        enderecos.firstOrNull { !it.contains(':') && ipNaFaixaTailscale(it) }

    /** mm:ss abaixo de 1 h; h:mm:ss acima (sem "90:00"). */
    fun formatarRestanteSegundos(segundos: Long): String {
        val s = segundos.coerceAtLeast(0)
        return if (s >= 3600) {
            String.format(
                java.util.Locale.ROOT, "%d:%02d:%02d",
                s / 3600, (s % 3600) / 60, s % 60,
            )
        } else {
            String.format(java.util.Locale.ROOT, "%02d:%02d", s / 60, s % 60)
        }
    }

    /**
     * Item do checklist de diagnostico: ok = true/false, ou null
     * quando nao da para saber localmente (a tela diz isso em
     * vez de afirmar). So entra o que o aparelho sabe de si.
     */
    data class ItemChecklist(
        val rotulo: String,
        val ok: Boolean?,
        val detalhe: String,
    )

    /**
     * Estado detectavel da notificacao da sessao: permissao do
     * app E importancia do canal (canal bloqueado nas
     * configuracoes esconde o aviso mesmo com permissao).
     * DESCONHECIDO quando nao deu para ler — o checklist diz
     * isso em vez de afirmar visivel ou escondida.
     */
    enum class EstadoNotificacao {
        VISIVEL, SEM_PERMISSAO, CANAL_BLOQUEADO, DESCONHECIDO,
    }

    fun checklistControle(
        sessaoAberta: Boolean,
        semPrazo: Boolean,
        restanteMs: Long?,
        interruptorLigado: Boolean,
        ipTailnetPresente: Boolean?,
        ipTailnetTexto: String? = null,
        servicoAtivo: Boolean,
        estadoNotificacao: EstadoNotificacao,
    ): List<ItemChecklist> {
        val itens = mutableListOf<ItemChecklist>()
        itens.add(
            if (!sessaoAberta) {
                ItemChecklist(
                    "Sessao de controle", false,
                    "fechada — ligue o interruptor Controle do Ginga",
                )
            } else if (semPrazo) {
                ItemChecklist(
                    "Sessao de controle", true,
                    "aberta, sem prazo (ate voce desligar)",
                )
            } else {
                ItemChecklist(
                    "Sessao de controle", true,
                    "aberta, restam " +
                        formatarRestanteSegundos((restanteMs ?: 0L) / 1000),
                )
            }
        )
        itens.add(
            if (interruptorLigado) {
                ItemChecklist(
                    "Delegacao sem confirmar", true,
                    "ligada nesta sessao (toque, arrastar e clique " +
                        "sensivel na pagina andam sozinhos)",
                )
            } else {
                ItemChecklist(
                    "Delegacao sem confirmar", false,
                    "desligada — cada acao sensivel pede confirmacao",
                )
            }
        )
        itens.add(
            when (ipTailnetPresente) {
                null -> ItemChecklist(
                    "Tailscale (endereco 100.x)", null,
                    "nao deu para enumerar as interfaces daqui",
                )
                true -> ItemChecklist(
                    "Tailscale (endereco 100.x)", true,
                    "interface presente" +
                        (ipTailnetTexto?.let { " ($it)" } ?: "") +
                        " — nao prova que o outro lado alcanca",
                )
                false -> ItemChecklist(
                    "Tailscale (endereco 100.x)", false,
                    "nenhum endereco 100.x: o Tailscale parece " +
                        "desligado neste aparelho",
                )
            }
        )
        itens.add(
            if (servicoAtivo) {
                ItemChecklist(
                    "Servico da sessao", true,
                    "ativo (segura o app vivo com a sessao aberta)",
                )
            } else if (sessaoAberta) {
                ItemChecklist(
                    "Servico da sessao", false,
                    "sessao aberta sem servico: o Android pode " +
                        "suspender o app em segundo plano",
                )
            } else {
                ItemChecklist(
                    "Servico da sessao", false,
                    "parado (sobe so com a sessao aberta)",
                )
            }
        )
        // Texto condicionado ao servico de pe: sem sessao/servico
        // nao ha notificacao nenhuma para afirmar visivel, e
        // "o servico roda" so vale com ele ativo.
        itens.add(
            when (estadoNotificacao) {
                EstadoNotificacao.DESCONHECIDO -> ItemChecklist(
                    "Notificacao da sessao", null,
                    "nao deu para saber daqui",
                )
                EstadoNotificacao.VISIVEL -> ItemChecklist(
                    "Notificacao da sessao", true,
                    if (servicoAtivo) {
                        "visivel na gaveta, com o botao Encerrar"
                    } else {
                        "permitida (permissao e canal ok); aparece " +
                            "na gaveta, com Encerrar, quando a " +
                            "sessao abrir e o servico subir"
                    },
                )
                EstadoNotificacao.SEM_PERMISSAO -> ItemChecklist(
                    "Notificacao da sessao", false,
                    "sem permissao de notificacao: " +
                        (if (servicoAtivo) {
                            "o servico roda, mas o aviso fica so " +
                                "em \"Apps ativos\"; "
                        } else {
                            "quando a sessao abrir, o aviso fica " +
                                "so em \"Apps ativos\"; "
                        }) +
                        "para ver na gaveta com Encerrar, ative " +
                        "as notificacoes do app nas configuracoes",
                )
                EstadoNotificacao.CANAL_BLOQUEADO -> ItemChecklist(
                    "Notificacao da sessao", false,
                    "canal de notificacao bloqueado nas " +
                        "configuracoes: " +
                        (if (servicoAtivo) {
                            "o servico roda, mas o aviso nao " +
                                "aparece na gaveta; "
                        } else {
                            "quando a sessao abrir, o aviso nao " +
                                "aparece na gaveta; "
                        }) +
                        "desbloqueie o canal \"Controle do " +
                        "Ginga\" nas notificacoes do app",
                )
            }
        )
        return itens
    }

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
                    "(abrir) e so entao use captura, tocar e arrastar (x/y de 0 a 1000)."
            } else {
                "Use captura para ver, tocar (x/y de 0 a 1000) e arrastar dentro dela."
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
                "(abrir) e so entao use captura, tocar e arrastar (x/y de 0 a 1000)."
        } else {
            "Use captura para ver, tocar (x/y de 0 a 1000) e arrastar dentro dela."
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
         * Move a aba para o indice pedido (-1 = fim), como
         * chrome.tabs.move. Retorna (de, para) ou null.
         */
        fun mover(id: Long, novoIndice: Int): Pair<Int, Int>? {
            val de = ids.indexOf(id)
            if (de < 0) return null
            ids.removeAt(de)
            val para = if (novoIndice < 0) {
                ids.size
            } else {
                novoIndice.coerceIn(0, ids.size)
            }
            ids.add(para, id)
            return de to para
        }

        /** Reordena para a lista dada (mesmo conjunto de ids). */
        fun reordenar(novaOrdem: List<Long>): Boolean {
            if (novaOrdem.size != ids.size ||
                novaOrdem.toSet() != ids.toSet()
            ) {
                return false
            }
            ids.clear()
            ids.addAll(novaOrdem)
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

        /**
         * Remove sem substituta (0.8.2): desfaz o abrir() quando
         * o WebView da aba nao nasce (provedor quebrado). Pode
         * deixar zero abas: a tela de recuperacao ocupa o lugar
         * ate ele mandar tentar de novo. Retorna false se o id
         * nao existia.
         */
        fun remover(id: Long): Boolean {
            val indice = ids.indexOf(id)
            if (indice < 0) return false
            ids.removeAt(indice)
            if (ativaId == id) {
                ativaId = if (ids.isEmpty()) {
                    -1L
                } else {
                    ids[minOf(indice, ids.size - 1)]
                }
            }
            return true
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

    // ------------------------------------------------------- arranque
    //
    // Correcao 0.8.2: a 0.8.1 instalada do zero no S22 fechava ao
    // abrir, sem explicacao. Sem logcat, a causa pontual nao e
    // deterministica daqui (o suspeito maior e o provedor
    // WebView do aparelho, que o proprio Android culpou no crash
    // anterior: criar o primeiro WebView pode lancar
    // MissingWebViewPackageException ou matar o processo). O
    // defeito a eliminar e fechar em silencio: cada etapa do
    // arranque falha isolada, com tela legivel e saida, e um
    // contador de arranques seguidos sem estabilizar liga o
    // modo seguro (sem WebView nem hospedeiro ate ele mandar
    // tentar), para loop de crash nativo tambem ter saida.

    /** Etapa do arranque que pode falhar isolada. */
    enum class EtapaArranque(val rotulo: String) {
        INTERFACE("montar a tela"),
        WEBVIEW("criar a pagina (WebView)"),
        HOSPEDEIRO("ligar as extensoes"),
        REGISTRO("carregar o registro"),
        INTENT("abrir o link recebido"),
    }

    /** Falha de arranque saneada: sem caminho, sem segredo. */
    data class FalhaArranque(
        val etapa: EtapaArranque,
        val tipoErro: String,
        val detalhe: String,
    ) {
        /** O provedor WebView do aparelho e o suspeito? */
        val suspeitaWebView: Boolean
            get() = tipoErro.contains("WebView", ignoreCase = true) ||
                detalhe.contains("webview", ignoreCase = true) ||
                etapa == EtapaArranque.WEBVIEW
    }

    /**
     * Saneia a falha para tela/registro: so o nome simples da
     * excecao e a mensagem limpa e tetada (sem quebra de linha,
     * sem caminho de arquivo do aparelho).
     */
    fun falhaArranque(
        etapa: EtapaArranque,
        tipoErro: String?,
        mensagem: String?,
    ): FalhaArranque {
        val tipo = (tipoErro ?: "Erro")
            .substringAfterLast('.')
            .filter { it.isLetterOrDigit() || it == '_' || it == '$' }
            .take(60)
            .ifBlank { "Erro" }
        val detalhe = limparMensagemRegistro(mensagem ?: "")
            .replace(Regex("/[^\\s]*"), "[caminho]")
            .replace(
                Regex(
                    "(?i)(token|senha|password|secret|chave)" +
                        "\\s*[:=]\\s*\\S+",
                ),
                "$1=[oculto]",
            )
            .replace(Regex("[\\w.+-]+@[\\w-]+\\.[\\w.]+"), "[email]")
            .take(200)
        return FalhaArranque(etapa, tipo, detalhe)
    }

    /** Titulo da tela de erro de arranque, em pt-BR direto. */
    fun tituloErroArranque(falha: FalhaArranque): String =
        if (falha.suspeitaWebView) {
            "O WebView do aparelho nao respondeu"
        } else {
            "O navegador tropecou ao abrir"
        }

    /**
     * Texto da tela de erro: o que falhou, o que isso significa
     * e o que ele pode fazer. Nunca promete o que nao sabe.
     */
    fun textoErroArranque(falha: FalhaArranque): String {
        val base = "Falhou ao ${falha.etapa.rotulo} " +
            "(${falha.tipoErro}" +
            (if (falha.detalhe.isBlank()) "" else ": ${falha.detalhe}") +
            ")."
        val explicacao = if (falha.suspeitaWebView) {
            " O navegador usa o motor WebView do Android; " +
                "quando ele esta quebrado ou no meio de uma " +
                "atualizacao, a pagina nao nasce. Atualizar o " +
                "Android System WebView (ou o Chrome, que faz " +
                "esse papel em muitos aparelhos) na Play Store " +
                "e reiniciar o aparelho costuma resolver."
        } else {
            " Nada foi apagado ainda: perfil e logins " +
                "continuam onde estavam."
        }
        return base + explicacao
    }

    /**
     * Arranques seguidos sem estabilizar a partir dos quais o
     * proximo abre em modo seguro. 2 = ele ja viu fechar duas
     * vezes; a terceira abertura mostra a tela de recuperacao
     * em vez de repetir o fechamento.
     */
    const val ARRANQUES_PARA_MODO_SEGURO = 2

    fun modoSeguroArranque(falhasSeguidas: Int): Boolean =
        falhasSeguidas >= ARRANQUES_PARA_MODO_SEGURO

    /**
     * Contador de arranques seguidos: incrementa ao abrir,
     * zera quando a tela estabiliza. Valor guardado corrompido
     * (negativo/absurdo) volta a zero em vez de travar o app
     * em modo seguro para sempre.
     */
    fun contadorArranqueValido(guardado: Int): Int = when {
        guardado < 0 -> 0
        guardado > 100 -> 100
        else -> guardado
    }

    fun proximoContadorArranque(guardado: Int): Int =
        contadorArranqueValido(guardado) + 1

    /**
     * O que o modo seguro desliga: WebView (nao nasce ate ele
     * tocar em tentar), hospedeiro/extensoes e link recebido.
     * A tela, o registro e o controle manual continuam.
     */
    enum class ModoArranque { NORMAL, SEGURO }

    fun modoArranque(falhasSeguidas: Int): ModoArranque =
        if (modoSeguroArranque(falhasSeguidas)) {
            ModoArranque.SEGURO
        } else {
            ModoArranque.NORMAL
        }

    // ----------------------------------------------------------
    // Arranque nativo primeiro (0.8.3). A 0.8.2 fechava ao
    // abrir no S22 e voltava o dialogo do Android culpando o
    // WebView, sem a tela de recuperacao: a primeira WebView
    // nascia dentro de montarInterface(), antes de qualquer
    // tela poder aparecer, e a morte era nativa (fora do
    // try/catch Kotlin). Pior: o modo seguro so ligava na
    // terceira abertura (limiar 2), entao ele via fechar de
    // novo antes de qualquer saida.
    //
    // Redesenho: a primeira tela e 100% nativa (casca sem
    // WebView), o diagnostico do provedor vem do
    // PackageManager sem criar WebView, e a primeira WebView
    // so nasce depois, em etapa isolada, com uma marca
    // persistida (commit) gravada ANTES da criacao e limpa
    // depois do sucesso. Se o processo morrer criando, a
    // marca fica: o proximo arranque abre direto na
    // recuperacao nativa e NAO tenta sozinho de novo. Uma
    // morte basta; nao precisa fechar tres vezes.

    /** Decisao do arranque quanto a primeira WebView. */
    enum class DecisaoArranqueWebView {
        /** Casca nativa primeiro; criar a WebView em seguida. */
        CRIAR_APOS_CASCA,

        /** Morreu criando na vez passada: recuperacao, sem tentar. */
        RECUPERACAO_MARCA_MORTE,

        /** Arranques seguidos sem estabilizar: modo seguro. */
        RECUPERACAO_MODO_SEGURO,
    }

    fun decisaoArranqueWebView(
        marcaMorteCriacao: Boolean,
        falhasSeguidas: Int,
    ): DecisaoArranqueWebView = when {
        marcaMorteCriacao ->
            DecisaoArranqueWebView.RECUPERACAO_MARCA_MORTE
        modoSeguroArranque(falhasSeguidas) ->
            DecisaoArranqueWebView.RECUPERACAO_MODO_SEGURO
        else -> DecisaoArranqueWebView.CRIAR_APOS_CASCA
    }

    /**
     * Diagnostico do provedor WebView para a tela de
     * recuperacao, saneado: pacote e versao como o
     * PackageManager contou, sem caminho nem segredo. Nulo
     * vira "nao identificado", nunca inventa versao.
     */
    fun diagnosticoProvedorWebView(
        pacote: String?,
        versao: String?,
    ): String {
        val pacoteLimpo = (pacote ?: "")
            .filter { it.isLetterOrDigit() || it == '.' || it == '_' }
            .take(80)
        val versaoLimpa = (versao ?: "")
            .filter {
                it.isLetterOrDigit() || it in "._-+ "
            }
            .trim()
            .take(40)
        return when {
            pacoteLimpo.isBlank() ->
                "Provedor WebView: nenhum pacote candidato " +
                    "encontrado sem criar pagina. Pode estar " +
                    "quebrado, desativado ou fora da lista " +
                    "conhecida."
            versaoLimpa.isBlank() ->
                "Pacote candidato a provedor: $pacoteLimpo " +
                    "(versao nao informada)."
            else ->
                "Pacote candidato a provedor: $pacoteLimpo, " +
                    "versao $versaoLimpa."
        }
    }

    /**
     * Guia de conserto do provedor, em ordem, pt-BR direto.
     * O ultimo passo e o dialogo do sistema que ele vinha
     * cancelando: aceitar so como ultimo recurso, sabendo o
     * que acontece (volta a versao de fabrica do WebView;
     * depois atualiza de novo pela Play Store).
     */
    fun guiaConsertoWebView(): String =
        "Para consertar o motor, nesta ordem:\n" +
            "1. Atualize o Android System WebView e o " +
            "Chrome na Play Store.\n" +
            "2. Reinicie o aparelho e abra o navegador " +
            "de novo.\n" +
            "3. Se continuar, limpe o cache do WebView: " +
            "Configuracoes do aparelho, Apps, Android " +
            "System WebView, Armazenamento, Limpar cache " +
            "(nao limpe os dados).\n" +
            "4. Ultimo recurso: se o Android mostrar de " +
            "novo o aviso \"Desinstalar as atualizacoes " +
            "do WebView?\", aceitar volta o motor para a " +
            "versao de fabrica e costuma destravar; " +
            "depois atualize o WebView na Play Store " +
            "para nao ficar na versao antiga. Ate aqui " +
            "voce tocou Cancelar, que era o certo " +
            "enquanto havia outro caminho."
}
