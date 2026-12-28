package br.dev.navegadorginga

import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Ferramentas manuais do Sandro (menu ☰): modo leitura e scraping
 * feito por ele, sobre a pagina ja aberta no WebView.
 *
 * Nada aqui e alcancavel pelo servidor de controle: sao funcoes
 * puras chamadas so pelos botoes do menu, apos o toque fisico dele.
 * A limpeza roda em Kotlin puro (sem Android) para ser testavel em
 * JUnit com paginas de exemplo: fora menu, cabecalho, rodape,
 * anuncio e banner; dentro titulo, texto, listas, tabelas e codigo.
 *
 * HTML hostil nao trava a ferramenta: toda passada de regex roda
 * sobre um CharSequence com prazo de verdade (o motor de regex le
 * via charAt e a leitura lanca depois do deadline), ha teto de
 * aninhamento antes das passadas caras, teto de varredura em cada
 * extrator e o resultado parcial volta em vez de travar.
 */
object Extracao {

    /** Bloco de conteudo limpo: titulo, paragrafo, lista, codigo... */
    data class Bloco(val tipo: String, val texto: String)

    // --------------------------------------------------------- prazo

    /** Prazo de uma extracao inteira; depois dele, volta o parcial. */
    const val PRAZO_EXTRACAO_MS = 3_000L

    internal class PrazoEsgotado : RuntimeException()

    internal fun prazoDaquiA(ms: Long): Long =
        System.nanoTime() + ms * 1_000_000L

    /**
     * CharSequence que lanca [PrazoEsgotado] quando o motor de
     * regex continua lendo depois do deadline. Sem isto, regex
     * sobre HTML hostil (tag sem fechamento repetida dezenas de
     * milhares de vezes) e quadratica e o "prazo" entre passadas
     * nunca chega. A conferencia e a cada 4096 leituras para nao
     * pagar nanoTime por caractere.
     */
    internal class TextoComPrazo(
        private val base: CharSequence,
        private val deadlineNanos: Long,
        private val leituras: AtomicLong = AtomicLong(0),
    ) : CharSequence {
        override val length: Int get() = base.length

        override fun get(index: Int): Char {
            if (leituras.incrementAndGet() % 4096L == 0L &&
                System.nanoTime() > deadlineNanos
            ) {
                throw PrazoEsgotado()
            }
            return base[index]
        }

        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
            TextoComPrazo(base.subSequence(startIndex, endIndex), deadlineNanos, leituras)

        override fun toString(): String = base.toString()
    }

    internal fun comPrazo(texto: String, deadlineNanos: Long): CharSequence =
        TextoComPrazo(texto, deadlineNanos)

    private fun conferirPrazo(deadlineNanos: Long) {
        if (System.nanoTime() > deadlineNanos) throw PrazoEsgotado()
    }

    // ------------------------------------------------------- nomes

    /**
     * Nome de arquivo derivado do titulo da pagina, sanitizado:
     * sem acento, sem caractere de caminho, curto, com a extensao.
     */
    fun nomeArquivo(titulo: String?, extensao: String): String {
        val semAcento = Normalizer.normalize(titulo.orEmpty(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
        val limpo = semAcento.lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(60)
            .trim('-')
        val base = limpo.ifBlank { "pagina" }
        val ext = extensao.trim().trimStart('.').lowercase()
            .replace(Regex("[^a-z0-9]"), "")
        return if (ext.isBlank()) base else "$base.$ext"
    }

    // ------------------------------------------------------ limpeza

    private val tagsRemoverComConteudo = listOf(
        "script", "style", "noscript", "svg", "iframe", "form",
        "nav", "header", "footer", "aside", "button", "select",
        "textarea", "input", "object", "embed", "canvas", "video",
        "audio", "map", "template",
    )

    /** Classes/ids tipicos de anuncio, banner e navegacao. */
    private val padraoLixo = Regex(
        "(?i)(advert|adsbygoogle|cookie|popup|newsletter|sidebar|" +
            "breadcrumb|pagination|paywall|recommend|" +
            "(^|[-_ \"'])(banner|modal|menu|nav|social|share|related|" +
            "promo|toolbar|footer|header)([-_ \"']|$))"
    )

    private val regexNomeTag = Regex("^</?([a-zA-Z][a-zA-Z0-9]*)")
    private val regexAtributoOculto = Regex("(?i)\\shidden(?=[\\s=>/])")
    private val regexAriaOculto = Regex("(?i)aria-hidden\\s*=\\s*[\"']?true")
    private val regexEstiloOculto = Regex(
        "(?i)style\\s*=\\s*[\"'][^\"']*" +
            "(display\\s*:\\s*none|visibility\\s*:\\s*hidden)"
    )
    private val tagsVazias = setOf(
        "area", "base", "br", "col", "embed", "hr", "img", "input",
        "link", "meta", "param", "source", "track", "wbr",
    )
    private val tagsConteinerLixo = setOf(
        "div", "section", "span", "ul", "ol", "table", "p",
    )

    /**
     * Extrai os blocos de conteudo principal do HTML da pagina.
     * Heuristica simples e previsivel: se houver <article> ou <main>
     * com texto de verdade, o conteudo vem dele; senao, do corpo
     * inteiro ja sem as partes de navegacao/anuncio.
     */
    fun blocosDeLeitura(htmlBruto: String): List<Bloco> =
        blocosDeLeituraComLimite(htmlBruto, prazoDaquiA(PRAZO_EXTRACAO_MS)).first

    private fun blocosDeLeituraComLimite(
        htmlBruto: String,
        deadline: Long,
    ): Pair<List<Bloco>, Boolean> {
        var html = htmlBruto.take(2_000_000)
        html = try {
            limitarAninhamento(html, deadline)
        } catch (e: PrazoEsgotado) {
            html
        }
        html = try {
            comPrazo(html, deadline).replace(Regex("(?s)<!--.*?-->"), " ")
        } catch (e: PrazoEsgotado) {
            html
        }
        for (tag in tagsRemoverComConteudo) {
            try {
                conferirPrazo(deadline)
                html = comPrazo(html, deadline)
                    .replace(Regex("(?is)<$tag\\b[^>]*>.*?</$tag\\s*>"), " ")
                html = comPrazo(html, deadline)
                    .replace(Regex("(?is)<$tag\\b[^>]*/>"), " ")
            } catch (e: PrazoEsgotado) {
                break
            }
        }
        html = try {
            removerElementos(html, deadline, incluirLixo = true)
        } catch (e: PrazoEsgotado) {
            html
        }

        val principal = trechoPrincipal(html, deadline)
        val fonte = if (principal != null &&
            textoVisivel(principal, deadline).length >= 200
        ) {
            principal
        } else {
            html
        }
        val (blocos, truncado) = extrairBlocos(fonte, deadline)
        // O <title> fica no <head>, fora do <main>/<article>: sem
        // isto o PDF limpo e o JSON perdiam o titulo da pagina.
        if (blocos.none { it.tipo == "titulo" }) {
            val titulo = try {
                Regex("(?is)<title[^>]*>(.*?)</title\\s*>")
                    .find(comPrazo(htmlBruto.take(2_000_000), deadline))
                    ?.groupValues?.get(1)?.let { textoVisivel(it, deadline) }
            } catch (e: PrazoEsgotado) {
                null
            }
            if (!titulo.isNullOrBlank()) {
                return (listOf(Bloco("titulo", titulo)) + blocos) to truncado
            }
        }
        return blocos to truncado
    }

    /**
     * Teto de aninhamento antes das passadas caras: tag de conteiner
     * alem de 200 niveis perde a tag (o texto fica). Dezenas de
     * milhares de <blockquote>/<li> aninhados nao viram regex
     * quadratica nem pilha estourada depois.
     */
    private fun limitarAninhamento(html: String, deadline: Long): String {
        val padrao = Regex(
            "(?is)<(/?)(blockquote|li|ul|ol|div|section|article|main|" +
                "table|thead|tbody|tr|td|th|span|p|a|button|form|select)\\b[^>]*>"
        )
        var profundidade = 0
        var sb: StringBuilder? = null
        var pos = 0
        for (m in padrao.findAll(comPrazo(html, deadline))) {
            val fechamento = m.groupValues[1] == "/"
            val autoFechada = m.value.endsWith("/>")
            val descartar = if (fechamento) {
                val alem = profundidade > 200
                if (profundidade > 0) profundidade--
                alem
            } else if (autoFechada) {
                profundidade > 200
            } else {
                profundidade++
                profundidade > 200
            }
            if (descartar) {
                if (sb == null) sb = StringBuilder(html.length)
                sb.append(html, pos, m.range.first)
                sb.append(' ')
                pos = m.range.last + 1
            }
        }
        if (sb == null) return html
        sb.append(html, pos, html.length)
        return sb.toString()
    }

    /** Maior <article>/<main> da pagina, se existir. */
    private fun trechoPrincipal(html: String, deadline: Long): String? {
        var melhor: String? = null
        for (tag in listOf("article", "main")) {
            val regex = Regex("(?is)<$tag\\b[^>]*>(.*?)</$tag\\s*>")
            try {
                var varridos = 0
                for (m in regex.findAll(comPrazo(html, deadline))) {
                    if (++varridos > 100) break
                    val trecho = m.groupValues[1]
                    if (melhor == null || trecho.length > melhor.length) {
                        melhor = trecho
                    }
                }
            } catch (e: PrazoEsgotado) {
                // segue com o que achou
            }
            if (melhor != null) return melhor
        }
        return null
    }

    /**
     * Remove elementos ocultos (template, [hidden], aria-hidden,
     * display:none/visibility:hidden inline) e, se pedido, os de
     * class/id de anuncio/banner/menu. Limite honesto: oculto por
     * classe externa (CSS da pagina) nao da para saber sem renderizar.
     *
     * Scanner manual linear: acha a abertura, decide pelos
     * atributos e pula ate o fechamento da mesma tag contando
     * aninhamento. Tag sem fechamento nao e tentada de novo
     * (sem isso, mil aberturas sem fechar varrem o resto mil vezes).
     */
    private fun removerElementos(
        htmlBruto: String,
        deadline: Long,
        incluirLixo: Boolean,
    ): String {
        var resultado = htmlBruto
        // Varias passadas para o lixo: cada uma tira os de fora.
        repeat(if (incluirLixo) 3 else 1) {
            val sb = StringBuilder(resultado.length)
            var pos = 0
            var i = 0
            var mudou = false
            var passos = 0
            val semFechamento = mutableSetOf<String>()
            while (i < resultado.length) {
                if (++passos % 4096 == 0) conferirPrazo(deadline)
                val lt = resultado.indexOf('<', i)
                if (lt < 0) break
                val gt = resultado.indexOf('>', lt)
                if (gt < 0) break
                val tagTexto = resultado.substring(lt, gt + 1)
                val nome = regexNomeTag.find(tagTexto)?.groupValues?.get(1)
                    ?.lowercase()
                if (nome == null || tagTexto.startsWith("</")) {
                    i = gt + 1
                    continue
                }
                val autoFechada = tagTexto.endsWith("/>")
                val oculta = nome == "template" ||
                    regexAtributoOculto.containsMatchIn(tagTexto) ||
                    regexAriaOculto.containsMatchIn(tagTexto) ||
                    regexEstiloOculto.containsMatchIn(tagTexto)
                val lixo = incluirLixo && nome in tagsConteinerLixo &&
                    (tagTexto.contains("class", true) ||
                        tagTexto.contains("id", true)) &&
                    padraoLixo.containsMatchIn(tagTexto)
                if (!oculta && !lixo) {
                    i = gt + 1
                    continue
                }
                if (autoFechada || nome in tagsVazias) {
                    sb.append(resultado, pos, lt).append(' ')
                    pos = gt + 1
                    i = pos
                    mudou = true
                    continue
                }
                if (nome in semFechamento) {
                    i = gt + 1
                    continue
                }
                // Fechamento da mesma tag, contando aninhamento.
                var profundidade = 1
                var j = gt + 1
                var fimElemento = -1
                while (j < resultado.length) {
                    if (++passos % 4096 == 0) conferirPrazo(deadline)
                    val lt2 = resultado.indexOf('<', j)
                    if (lt2 < 0) break
                    val gt2 = resultado.indexOf('>', lt2)
                    if (gt2 < 0) break
                    val tag2 = resultado.substring(lt2, gt2 + 1)
                    val nome2 = regexNomeTag.find(tag2)?.groupValues?.get(1)
                        ?.lowercase()
                    if (nome2 == nome) {
                        if (tag2.startsWith("</")) {
                            profundidade--
                            if (profundidade == 0) {
                                fimElemento = gt2
                                break
                            }
                        } else if (!tag2.endsWith("/>")) {
                            profundidade++
                        }
                    }
                    j = gt2 + 1
                }
                if (fimElemento < 0) {
                    semFechamento.add(nome)
                    i = gt + 1
                    continue
                }
                sb.append(resultado, pos, lt).append(' ')
                pos = fimElemento + 1
                i = pos
                mudou = true
            }
            if (!mudou) return resultado
            sb.append(resultado, pos, resultado.length)
            resultado = sb.toString()
        }
        return resultado
    }

    private val regexCelulas = Regex("(?is)<t[dh]\\b[^>]*>(.*?)</t[dh]\\s*>")
    private val regexQuebraLinha = Regex("(?is)<br\\s*/?>")
    private val regexTags = Regex("(?s)<[^>]+>")

    private fun extrairBlocos(
        html: String,
        deadline: Long,
    ): Pair<List<Bloco>, Boolean> {
        val blocos = mutableListOf<Bloco>()
        var truncado = false
        // Titulo da pagina entra como primeiro bloco, se houver.
        val titulo = try {
            Regex("(?is)<title[^>]*>(.*?)</title\\s*>")
                .find(comPrazo(html, deadline))?.groupValues?.get(1)
                ?.let { textoVisivel(it, deadline) }
        } catch (e: PrazoEsgotado) {
            null
        }
        if (!titulo.isNullOrBlank()) blocos.add(Bloco("titulo", titulo))

        val padrao = Regex(
            "(?is)<(h[1-6]|p|li|pre|blockquote|tr|dt|dd|figcaption)\\b[^>]*>(.*?)</\\1\\s*>"
        )
        // Trecho ja consumido por bloco maior: como os casamentos
        // vem em ordem e sem sobreposicao, basta o maior fim visto
        // (monotonico), nao uma lista varrida a cada bloco.
        var consumidoAte = -1
        var varridos = 0
        try {
            val iterador = padrao.findAll(comPrazo(html, deadline)).iterator()
            while (iterador.hasNext()) {
                val m = iterador.next()
                if (++varridos > 30_000) {
                    truncado = true
                    break
                }
                if (m.range.first <= consumidoAte) continue
                val tag = m.groupValues[1].lowercase()
                val interno = m.groupValues[2]
                if (tag == "pre" || tag == "blockquote" || tag == "tr") {
                    consumidoAte = maxOf(consumidoAte, m.range.last)
                }
                when {
                    tag == "pre" -> {
                        val codigo = decodificarEntidades(
                            comPrazo(interno.take(100_000), deadline)
                                .replace(regexQuebraLinha, "\n")
                                .let { comPrazo(it, deadline).replace(regexTags, "") },
                            deadline,
                        ).trim('\n', ' ', '\t')
                        if (codigo.isNotBlank()) {
                            blocos.add(Bloco("codigo", codigo.take(50_000)))
                        }
                    }
                    tag == "tr" -> {
                        val celulas = regexCelulas
                            .findAll(comPrazo(interno, deadline))
                            .take(51)
                            .map { textoVisivel(it.groupValues[1], deadline) }
                            .filter { it.isNotBlank() }
                            .toList()
                        if (celulas.isNotEmpty()) {
                            blocos.add(
                                Bloco("tabela", celulas.joinToString(" | ").take(10_000))
                            )
                        }
                    }
                    else -> {
                        val texto = textoVisivel(interno.take(100_000), deadline)
                            .take(20_000)
                        if (texto.length < 2) continue
                        val tipo = when {
                            tag.startsWith("h") -> "h${tag[1]}"
                            tag == "li" -> "item"
                            tag == "blockquote" -> "citacao"
                            else -> "paragrafo"
                        }
                        // Evita repetir o titulo como h1 identico.
                        if (tipo == "h1" && texto == titulo) continue
                        if (blocos.lastOrNull()?.texto == texto) continue
                        blocos.add(Bloco(tipo, texto))
                    }
                }
                if (blocos.size >= 2_000) {
                    // So e truncamento se ainda havia bloco depois.
                    truncado = try {
                        iterador.hasNext()
                    } catch (e: PrazoEsgotado) {
                        true
                    }
                    break
                }
            }
        } catch (e: PrazoEsgotado) {
            truncado = true
        }
        return blocos to truncado
    }

    /** Texto visivel de um trecho de HTML, espacos colapsados. */
    fun textoVisivel(html: String): String =
        textoVisivel(html, prazoDaquiA(PRAZO_EXTRACAO_MS))

    private fun textoVisivel(html: String, deadline: Long): String {
        val semTags = try {
            comPrazo(html, deadline).replace(regexQuebraLinha, " ")
                .let { comPrazo(it, deadline).replace(regexTags, " ") }
        } catch (e: PrazoEsgotado) {
            html
        }
        return try {
            comPrazo(decodificarEntidades(semTags, deadline), deadline)
                .replace(Regex("\\s+"), " ").trim()
        } catch (e: PrazoEsgotado) {
            semTags.trim()
        }
    }

    fun decodificarEntidades(texto: String): String =
        decodificarEntidades(texto, prazoDaquiA(PRAZO_EXTRACAO_MS))

    private fun decodificarEntidades(texto: String, deadline: Long): String {
        var resultado = texto
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
        resultado = try {
            Regex("&#(\\d+);").replace(comPrazo(resultado, deadline)) { m ->
                val codigo = m.groupValues[1].toIntOrNull()
                // Surrogate solto (D800-DFFF) nao e caractere: fora.
                if (codigo != null && codigo in 32..0x10FFFF &&
                    codigo !in 0xD800..0xDFFF
                ) {
                    String(Character.toChars(codigo))
                } else {
                    " "
                }
            }
        } catch (e: PrazoEsgotado) {
            resultado
        }
        resultado = try {
            Regex("&#[xX]([0-9a-fA-F]+);").replace(comPrazo(resultado, deadline)) { m ->
                val codigo = m.groupValues[1].toIntOrNull(16)
                if (codigo != null && codigo in 32..0x10FFFF &&
                    codigo !in 0xD800..0xDFFF
                ) {
                    String(Character.toChars(codigo))
                } else {
                    " "
                }
            }
        } catch (e: PrazoEsgotado) {
            resultado
        }
        return resultado
    }

    // ------------------------------------------------------ saidas

    /**
     * Markdown simples dos blocos, para o "Salvar texto da pagina".
     * Codigo vai em cerca mais longa que qualquer sequencia de
     * crases dentro dele (senao o bloco fecha no meio e o resto
     * vira Markdown/HTML ativo); texto comum escapa "<tag" e "["
     * (link/imagem embutida da pagina nao vira link no arquivo).
     * Fonte sem query/fragmento/userinfo.
     */
    fun blocosParaMarkdown(blocos: List<Bloco>, url: String): String {
        fun escapar(texto: String): String =
            texto.replace(Regex("<(?=[A-Za-z/!])"), "&lt;")
                .replace("[", "\\[")
        fun cerca(codigo: String): String {
            var maior = 0
            var atual = 0
            for (c in codigo) {
                if (c == '`') { atual++; if (atual > maior) maior = atual }
                else atual = 0
            }
            return "`".repeat(maxOf(3, maior + 1))
        }
        val sb = StringBuilder()
        for (bloco in blocos) {
            val texto = escapar(bloco.texto)
            when (bloco.tipo) {
                "titulo" -> sb.append("# ").append(texto).append("\n\n")
                "h1" -> sb.append("# ").append(texto).append("\n\n")
                "h2" -> sb.append("## ").append(texto).append("\n\n")
                "h3" -> sb.append("### ").append(texto).append("\n\n")
                "h4", "h5", "h6" -> sb.append("#### ").append(texto).append("\n\n")
                "item" -> sb.append("- ").append(texto).append("\n")
                "codigo" -> {
                    val c = cerca(bloco.texto)
                    sb.append(c).append("\n").append(bloco.texto)
                        .append("\n").append(c).append("\n\n")
                }
                "citacao" -> sb.append("> ").append(texto).append("\n\n")
                "tabela" -> sb.append(texto).append("\n")
                else -> sb.append(texto).append("\n\n")
            }
        }
        val fonte = Logic.urlParaFonte(url)
        if (fonte.isNotBlank()) {
            sb.append("\nFonte: ").append(fonte).append('\n')
        }
        return sb.toString().trim() + "\n"
    }

    /** Links da pagina (texto + endereco), sem repetir endereco. */
    fun linksDaPagina(html: String, urlBase: String): List<Pair<String, String>> =
        linksComLimite(html, urlBase, prazoDaquiA(PRAZO_EXTRACAO_MS)).first

    private fun linksComLimite(
        htmlBruto: String,
        urlBase: String,
        deadline: Long,
    ): Pair<List<Pair<String, String>>, Boolean> {
        val html = try {
            removerElementos(htmlBruto.take(2_000_000), deadline, incluirLixo = false)
        } catch (e: PrazoEsgotado) {
            return emptyList<Pair<String, String>>() to true
        }
        val vistos = LinkedHashSet<String>()
        val links = mutableListOf<Pair<String, String>>()
        var truncado = false
        val padrao = Regex("(?is)<a\\b[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a\\s*>")
        try {
            var varridos = 0
            for (m in padrao.findAll(comPrazo(html, deadline))) {
                if (++varridos > 20_000) {
                    truncado = true
                    break
                }
                val hrefBruto = decodificarEntidades(m.groupValues[1], deadline).trim()
                val resolvido = resolverLink(urlBase, hrefBruto) ?: continue
                if (!vistos.add(resolvido)) continue
                if (links.size >= 500) {
                    truncado = true
                    break
                }
                val texto = textoVisivel(m.groupValues[2], deadline)
                    .ifBlank { resolvido }
                links.add(texto to resolvido)
            }
        } catch (e: PrazoEsgotado) {
            truncado = true
        }
        return links to truncado
    }

    private fun resolverLink(base: String, href: String): String? {
        if (href.isBlank() || href.startsWith("#") ||
            href.startsWith("javascript:", true) ||
            href.startsWith("mailto:", true) ||
            href.startsWith("tel:", true) ||
            href.startsWith("data:", true)
        ) {
            return null
        }
        if (href.length > 2_048) return null
        return try {
            val uri = java.net.URI(base).resolve(href)
            if (uri.scheme == "http" || uri.scheme == "https") {
                // Sem userinfo nem fragmento no que sai da pagina.
                Logic.urlSemUserinfoFragmento(uri.toString())
                    .takeIf { it.isNotBlank() && it.length <= 2_048 }
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    // ------------------------------------------- web scraping manual
    //
    // Ferramentas do menu do Sandro sobre a pagina ja aberta.
    // Funcoes puras e testaveis; quem chama e so o toque dele.

    data class ResultadoSeletor(
        val tag: String,
        val texto: String,
        val href: String = "",
        val src: String = "",
    )

    const val MAX_TABELAS = 20
    const val MAX_LINHAS_TABELA = 500
    const val MAX_COLUNAS_TABELA = 50
    const val MAX_IMAGENS = 500
    const val MAX_RESULTADOS_SELETOR = 200

    /** Tabelas da pagina: lista de tabelas, linhas e celulas. */
    fun tabelasDaPagina(htmlBruto: String): List<List<List<String>>> =
        tabelasComLimite(htmlBruto, prazoDaquiA(PRAZO_EXTRACAO_MS)).first

    private fun tabelasComLimite(
        htmlBruto: String,
        deadline: Long,
    ): Pair<List<List<List<String>>>, Boolean> {
        val html = try {
            removerElementos(htmlBruto.take(2_000_000), deadline, incluirLixo = false)
        } catch (e: PrazoEsgotado) {
            return emptyList<List<List<String>>>() to true
        }
        val tabelas = mutableListOf<List<List<String>>>()
        var truncado = false
        val padraoTabela = Regex("(?is)<table\\b[^>]*>(.*?)</table\\s*>")
        val padraoLinha = Regex("(?is)<tr\\b[^>]*>(.*?)</tr\\s*>")
        try {
            val iteradorTabelas = padraoTabela.findAll(comPrazo(html, deadline)).iterator()
            var tabelasVarridas = 0
            while (iteradorTabelas.hasNext()) {
                val t = iteradorTabelas.next()
                if (++tabelasVarridas > 200) {
                    truncado = true
                    break
                }
                val linhas = mutableListOf<List<String>>()
                val iteradorLinhas = padraoLinha
                    .findAll(comPrazo(t.groupValues[1], deadline)).iterator()
                var linhasVarridas = 0
                while (iteradorLinhas.hasNext()) {
                    val l = iteradorLinhas.next()
                    if (++linhasVarridas > 20_000) {
                        truncado = true
                        break
                    }
                    val celulasTodas = regexCelulas
                        .findAll(comPrazo(l.groupValues[1], deadline))
                        .take(MAX_COLUNAS_TABELA + 1)
                        .map { textoVisivel(it.groupValues[1], deadline).take(2_000) }
                        .toList()
                    if (celulasTodas.size > MAX_COLUNAS_TABELA) truncado = true
                    val celulas = celulasTodas.take(MAX_COLUNAS_TABELA)
                    if (celulas.isNotEmpty()) {
                        if (linhas.size >= MAX_LINHAS_TABELA) {
                            truncado = true
                            break
                        }
                        linhas.add(celulas)
                    }
                }
                if (linhas.isNotEmpty()) {
                    if (tabelas.size >= MAX_TABELAS) {
                        truncado = true
                        break
                    }
                    tabelas.add(linhas)
                }
            }
        } catch (e: PrazoEsgotado) {
            truncado = true
        }
        return tabelas to truncado
    }

    /**
     * CSV com escape RFC 4180 e BOM UTF-8 no inicio (Excel em
     * portugues abre acento certo): campo citado se tiver virgula,
     * aspas, quebra, ponto e virgula (separador do Excel pt-BR)
     * ou tabulacao.
     */
    fun tabelaParaCsv(linhas: List<List<String>>): String {
        fun campo(valor: String): String {
            // Neutraliza formula de planilha (=, +, -, @ no inicio).
            val seguro = if (valor.isNotEmpty() && valor[0] in "=+-@\t\r") {
                "'$valor"
            } else {
                valor
            }
            return if (seguro.any {
                    it == ',' || it == '"' || it == '\n' || it == '\r' ||
                        it == ';' || it == '\t'
                }
            ) {
                "\"" + seguro.replace("\"", "\"\"") + "\""
            } else {
                seguro
            }
        }
        return "\uFEFF" + linhas.joinToString("\r\n") { linha ->
            linha.joinToString(",") { campo(it) }
        } + "\r\n"
    }

    // Regex de atributo pre-compilada: compilar por elemento era o
    // custo escondido em pagina com milhares de img/meta.
    private val regexAtributos: Map<String, Regex> =
        listOf("src", "data-src", "srcset", "alt", "name", "property", "content")
            .associateWith { nome ->
                Regex("(?is)\\b$nome\\s*=\\s*[\"']([^\"']*)[\"']")
            }

    private fun atributo(attrs: String, nome: String, deadline: Long): String {
        val regex = regexAtributos[nome] ?: return ""
        val m = try {
            regex.find(comPrazo(attrs, deadline))
        } catch (e: PrazoEsgotado) {
            null
        }
        return decodificarEntidades(m?.groupValues?.get(1).orEmpty(), deadline).trim()
    }

    /** Imagens da pagina (alt + URL resolvida), sem repetir URL. */
    fun imagensDaPagina(htmlBruto: String, urlBase: String): List<Pair<String, String>> =
        imagensComLimite(htmlBruto, urlBase, prazoDaquiA(PRAZO_EXTRACAO_MS)).first

    private fun imagensComLimite(
        htmlBruto: String,
        urlBase: String,
        deadline: Long,
    ): Pair<List<Pair<String, String>>, Boolean> {
        val html = try {
            removerElementos(htmlBruto.take(2_000_000), deadline, incluirLixo = false)
        } catch (e: PrazoEsgotado) {
            return emptyList<Pair<String, String>>() to true
        }
        val vistos = LinkedHashSet<String>()
        val imagens = mutableListOf<Pair<String, String>>()
        var truncado = false
        val padraoImg = Regex("(?is)<img\\b([^>]*)>")
        try {
            var varridas = 0
            for (m in padraoImg.findAll(comPrazo(html, deadline))) {
                if (++varridas > 20_000) {
                    truncado = true
                    break
                }
                val attrs = m.groupValues[1]
                var fonte = atributo(attrs, "src", deadline)
                if (fonte.isBlank()) fonte = atributo(attrs, "data-src", deadline)
                if (fonte.isBlank()) {
                    val srcset = atributo(attrs, "srcset", deadline)
                    fonte = srcset.substringBefore(',').trim().substringBefore(' ')
                }
                val resolvida = resolverLink(urlBase, fonte) ?: continue
                if (!vistos.add(resolvida)) continue
                if (imagens.size >= MAX_IMAGENS) {
                    truncado = true
                    break
                }
                imagens.add(atributo(attrs, "alt", deadline).take(300) to resolvida)
            }
        } catch (e: PrazoEsgotado) {
            truncado = true
        }
        return imagens to truncado
    }

    /** Metadados <meta name/property=... content=...>, qualquer ordem. */
    fun metadadosDaPagina(htmlBruto: String): Map<String, String> =
        metadadosComLimite(htmlBruto, prazoDaquiA(PRAZO_EXTRACAO_MS)).first

    private fun metadadosComLimite(
        htmlBruto: String,
        deadline: Long,
    ): Pair<Map<String, String>, Boolean> {
        val html = htmlBruto.take(2_000_000)
        val meta = LinkedHashMap<String, String>()
        var truncado = false
        val padrao = Regex("(?is)<meta\\b([^>]*)>")
        try {
            var varridos = 0
            for (m in padrao.findAll(comPrazo(html, deadline))) {
                if (++varridos > 20_000) {
                    truncado = true
                    break
                }
                val attrs = m.groupValues[1]
                val chave = atributo(attrs, "name", deadline)
                    .ifBlank { atributo(attrs, "property", deadline) }
                    .lowercase()
                val valor = atributo(attrs, "content", deadline)
                if (chave.isBlank() || valor.isBlank()) continue
                if (chave == "description" || chave.startsWith("og:") ||
                    chave.startsWith("twitter:") || chave == "author" ||
                    chave == "keywords"
                ) {
                    if (chave !in meta) {
                        if (meta.size >= 40) {
                            truncado = true
                            break
                        }
                        meta[chave] = valor.take(1_000)
                    }
                }
            }
        } catch (e: PrazoEsgotado) {
            truncado = true
        }
        return meta to truncado
    }

    fun escaparJson(texto: String): String {
        val sb = StringBuilder()
        for (c in texto) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c.code < 0x20) {
                    sb.append(String.format(Locale.ROOT, "\\u%04x", c.code))
                } else {
                    sb.append(c)
                }
            }
        }
        return sb.toString()
    }

    private fun jsonTexto(texto: String): String = "\"" + escaparJson(texto) + "\""

    /**
     * JSON estruturado da pagina aberta: titulo, URL, metadados,
     * titulos, links, imagens, tabelas e texto principal.
     * `limites_atingidos` so lista o que truncou de verdade
     * (passou do teto), nao o que apenas encostou nele.
     */
    fun dadosDaPaginaJson(html: String, url: String): String {
        // Um prazo so para a extracao inteira, nao um por parte.
        val deadline = prazoDaquiA(PRAZO_EXTRACAO_MS)
        val (blocos, blocosTruncados) = blocosDeLeituraComLimite(html, deadline)
        val tituloBruto = blocos.firstOrNull { it.tipo == "titulo" }?.texto.orEmpty()
        val (listaLinks, linksTruncados) = linksComLimite(html, url, deadline)
        val (listaImagens, imagensTruncadas) = imagensComLimite(html, url, deadline)
        val (listaTabelas, tabelasTruncadas) = tabelasComLimite(html, deadline)
        val (metadados, metadadosTruncados) = metadadosComLimite(html, deadline)
        val limites = mutableListOf<String>()
        if (linksTruncados) limites.add("links")
        if (imagensTruncadas) limites.add("imagens")
        if (tabelasTruncadas) limites.add("tabelas")
        if (blocosTruncados) limites.add("blocos")
        if (metadadosTruncados) limites.add("metadados")
        if (tituloBruto.length > 300) limites.add("titulo")
        val titulo = tituloBruto.take(300)
        val todosTitulos = blocos.filter { it.tipo.startsWith("h") }
        if (todosTitulos.size > 200) limites.add("titulos")
        val titulos = todosTitulos
            .take(200)
            .joinToString(",\n    ") {
                "{\"nivel\": ${it.tipo.removePrefix("h")}, \"texto\": ${jsonTexto(it.texto)}}"
            }
        val links = listaLinks.joinToString(",\n    ") {
            "{\"texto\": ${jsonTexto(it.first)}, \"url\": ${jsonTexto(it.second)}}"
        }
        val imagens = listaImagens.joinToString(",\n    ") {
            "{\"alt\": ${jsonTexto(it.first)}, \"url\": ${jsonTexto(it.second)}}"
        }
        val tabelas = listaTabelas.joinToString(",\n    ") { tabela ->
            "[" + tabela.joinToString(", ") { linha ->
                "[" + linha.joinToString(", ") { jsonTexto(it) } + "]"
            } + "]"
        }
        val meta = metadados.entries.joinToString(",\n    ") {
            "${jsonTexto(it.key)}: ${jsonTexto(it.value)}"
        }
        val textoCompleto = blocos.filter { it.tipo != "titulo" }
            .joinToString("\n") { it.texto }
        if (textoCompleto.length > 30_000) limites.add("texto_principal")
        val textoPrincipal = textoCompleto.take(30_000)
        val limitesJson = limites.joinToString(", ") { jsonTexto(it) }
        return """
        {
          "titulo": ${jsonTexto(titulo)},
          "url": ${jsonTexto(Logic.urlParaFonte(url))},
          "limites_atingidos": [$limitesJson],
          "metadados": {
            $meta
          },
          "titulos": [
            $titulos
          ],
          "links": [
            $links
          ],
          "imagens": [
            $imagens
          ],
          "tabelas": [
            $tabelas
          ],
          "texto_principal": ${jsonTexto(textoPrincipal)}
        }
        """.trimIndent() + "\n"
    }

    /** Saida em texto dos resultados de um seletor CSS. */
    fun resultadosSeletorParaTexto(
        seletor: String,
        resultados: List<ResultadoSeletor>,
        totalReal: Int = resultados.size,
    ): String {
        val sb = StringBuilder()
        sb.append("# Seletor: ").append(seletor).append("\n")
        sb.append("# ").append(resultados.size).append(" de ")
            .append(totalReal).append(" elemento(s)")
        if (totalReal > resultados.size) sb.append(" (truncado no limite)")
        sb.append("\n\n")
        for ((i, r) in resultados.take(MAX_RESULTADOS_SELETOR).withIndex()) {
            sb.append(i + 1).append(". <").append(r.tag).append("> ")
                .append(r.texto.take(2_000)).append("\n")
            if (Logic.hrefPermitido(r.href)) {
                sb.append("   ").append(Logic.urlSemUserinfoFragmento(r.href)).append("\n")
            }
            if (Logic.hrefPermitido(r.src)) {
                sb.append("   ").append(Logic.urlSemUserinfoFragmento(r.src)).append("\n")
            }
        }
        return sb.toString()
    }

    /** Saida em JSON dos resultados de um seletor CSS. */
    fun resultadosSeletorParaJson(
        seletor: String,
        url: String,
        resultados: List<ResultadoSeletor>,
        totalReal: Int = resultados.size,
    ): String {
        val itens = resultados.take(MAX_RESULTADOS_SELETOR).joinToString(",\n    ") { r ->
            val extras = buildString {
                if (Logic.hrefPermitido(r.href)) {
                    append(", \"href\": ${jsonTexto(Logic.urlSemUserinfoFragmento(r.href))}")
                }
                if (Logic.hrefPermitido(r.src)) {
                    append(", \"src\": ${jsonTexto(Logic.urlSemUserinfoFragmento(r.src))}")
                }
            }
            "{\"tag\": ${jsonTexto(r.tag)}, \"texto\": ${jsonTexto(r.texto.take(2_000))}$extras}"
        }
        return """
        {
          "seletor": ${jsonTexto(seletor)},
          "url": ${jsonTexto(Logic.urlParaFonte(url))},
          "total": $totalReal,
          "devolvidos": ${resultados.size},
          "truncado": ${totalReal > resultados.size},
          "resultados": [
            $itens
          ]
        }
        """.trimIndent() + "\n"
    }
}
