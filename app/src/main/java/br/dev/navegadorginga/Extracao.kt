package br.dev.navegadorginga

import java.text.Normalizer
import java.util.Locale

/**
 * Ferramentas manuais do Sandro (menu ☰): modo leitura e scraping
 * feito por ele, sobre a pagina ja aberta no WebView.
 *
 * Nada aqui e alcancavel pelo servidor de controle: sao funcoes
 * puras chamadas so pelos botoes do menu, apos o toque fisico dele.
 * A limpeza roda em Kotlin puro (sem Android) para ser testavel em
 * JUnit com paginas de exemplo: fora menu, cabecalho, rodape,
 * anuncio e banner; dentro titulo, texto, listas, tabelas e codigo.
 */
object Extracao {

    /** Bloco de conteudo limpo: titulo, paragrafo, lista, codigo... */
    data class Bloco(val tipo: String, val texto: String)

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
        "audio", "map",
    )

    /** Classes/ids tipicos de anuncio, banner e navegacao. */
    private val padraoLixo = Regex(
        "(?i)(advert|adsbygoogle|cookie|popup|newsletter|sidebar|" +
            "breadcrumb|pagination|paywall|recommend|" +
            "(^|[-_ \"'])(banner|modal|menu|nav|social|share|related|" +
            "promo|toolbar|footer|header)([-_ \"']|$))"
    )

    /**
     * Extrai os blocos de conteudo principal do HTML da pagina.
     * Heuristica simples e previsivel: se houver <article> ou <main>
     * com texto de verdade, o conteudo vem dele; senao, do corpo
     * inteiro ja sem as partes de navegacao/anuncio.
     */
    fun blocosDeLeitura(htmlBruto: String): List<Bloco> {
        val inicio = System.nanoTime()
        var html = htmlBruto.take(2_000_000)
        html = html.replace(Regex("(?s)<!--.*?-->"), " ")
        for (tag in tagsRemoverComConteudo) {
            // HTML hostil nao trava a ferramenta: passadas de regex
            // param no prazo e o resto da limpeza segue com o que ha.
            if (System.nanoTime() - inicio > 10_000_000_000L) break
            html = html.replace(
                Regex("(?is)<$tag\\b[^>]*>.*?</$tag\\s*>"), " "
            )
            html = html.replace(Regex("(?is)<$tag\\b[^>]*/>"), " ")
        }
        html = removerElementosLixo(html)

        val principal = trechoPrincipal(html)
        val fonte = if (principal != null && textoVisivel(principal).length >= 200) {
            principal
        } else {
            html
        }
        val blocos = extrairBlocos(fonte)
        // O <title> fica no <head>, fora do <main>/<article>: sem
        // isto o PDF limpo e o JSON perdiam o titulo da pagina.
        if (blocos.none { it.tipo == "titulo" }) {
            val titulo = Regex("(?is)<title[^>]*>(.*?)</title\\s*>")
                .find(htmlBruto)?.groupValues?.get(1)?.let { textoVisivel(it) }
            if (!titulo.isNullOrBlank()) {
                return listOf(Bloco("titulo", titulo)) + blocos
            }
        }
        return blocos
    }

    /** Maior <article>/<main> da pagina, se existir. */
    private fun trechoPrincipal(html: String): String? {
        var melhor: String? = null
        for (tag in listOf("article", "main")) {
            val regex = Regex("(?is)<$tag\\b[^>]*>(.*?)</$tag\\s*>")
            for (m in regex.findAll(html)) {
                val trecho = m.groupValues[1]
                if (melhor == null || trecho.length > melhor.length) {
                    melhor = trecho
                }
            }
            if (melhor != null) return melhor
        }
        return null
    }

    /**
     * Remove elementos cujo class/id cheira a anuncio/banner/menu.
     * So remove ate o fechamento da mesma tag (sem aninhamento
     * perfeito); o resto da limpeza cobre o que sobrar.
     */
    private fun removerElementosLixo(html: String): String {
        var resultado = html
        val abertura = Regex(
            "(?is)<(div|section|span|ul|ol|table|p)\\b[^>]*" +
                "(?:class|id)\\s*=\\s*[\"'][^\"']*[\"'][^>]*>"
        )
        // Varias passadas: cada uma tira os elementos de lixo de fora.
        repeat(3) {
            val sb = StringBuilder()
            var pos = 0
            var mudou = false
            for (m in abertura.findAll(resultado)) {
                if (m.range.first < pos) continue
                val tag = m.groupValues[1].lowercase()
                val atributos = m.value
                val ehLixo = padraoLixo.containsMatchIn(atributos)
                if (!ehLixo) continue
                val fechamento = resultado.indexOf("</$tag", m.range.last + 1, true)
                if (fechamento < 0) continue
                val fim = resultado.indexOf('>', fechamento)
                if (fim < 0) continue
                sb.append(resultado, pos, m.range.first)
                sb.append(' ')
                pos = fim + 1
                mudou = true
            }
            if (!mudou) return resultado
            sb.append(resultado, pos, resultado.length)
            resultado = sb.toString()
        }
        return resultado
    }

    private fun extrairBlocos(html: String): List<Bloco> {
        val blocos = mutableListOf<Bloco>()
        // Titulo da pagina entra como primeiro bloco, se houver.
        val titulo = Regex("(?is)<title[^>]*>(.*?)</title\\s*>")
            .find(html)?.groupValues?.get(1)?.let { textoVisivel(it) }
        if (!titulo.isNullOrBlank()) blocos.add(Bloco("titulo", titulo))

        val padrao = Regex(
            "(?is)<(h[1-6]|p|li|pre|blockquote|tr|dt|dd|figcaption)\\b[^>]*>(.*?)</\\1\\s*>"
        )
        // Trechos ja consumidos por bloco maior (citacao, codigo,
        // linha de tabela): o <p> de dentro nao entra de novo.
        val consumidos = mutableListOf<IntRange>()
        for (m in padrao.findAll(html)) {
            if (consumidos.any { m.range.first in it }) continue
            val tag = m.groupValues[1].lowercase()
            val interno = m.groupValues[2]
            if (tag == "pre" || tag == "blockquote" || tag == "tr") {
                consumidos.add(m.range)
            }
            when {
                tag == "pre" -> {
                    val codigo = decodificarEntidades(
                        interno.replace(Regex("(?is)<br\\s*/?>"), "\n")
                            .replace(Regex("(?s)<[^>]+>"), "")
                    ).trim('\n', ' ', '\t')
                    if (codigo.isNotBlank()) blocos.add(Bloco("codigo", codigo))
                }
                tag == "tr" -> {
                    val celulas = Regex("(?is)<t[dh]\\b[^>]*>(.*?)</t[dh]\\s*>")
                        .findAll(interno)
                        .map { textoVisivel(it.groupValues[1]) }
                        .filter { it.isNotBlank() }
                        .toList()
                    if (celulas.isNotEmpty()) {
                        blocos.add(Bloco("tabela", celulas.joinToString(" | ")))
                    }
                }
                else -> {
                    val texto = textoVisivel(interno)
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
            if (blocos.size >= 2_000) break
        }
        return blocos
    }

    /** Texto visivel de um trecho de HTML, espacos colapsados. */
    fun textoVisivel(html: String): String {
        val semTags = html
            .replace(Regex("(?is)<br\\s*/?>"), " ")
            .replace(Regex("(?s)<[^>]+>"), " ")
        return decodificarEntidades(semTags)
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun decodificarEntidades(texto: String): String {
        var resultado = texto
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
        resultado = Regex("&#(\\d+);").replace(resultado) { m ->
            val codigo = m.groupValues[1].toIntOrNull()
            if (codigo != null && codigo in 32..0x10FFFF) {
                String(Character.toChars(codigo))
            } else {
                " "
            }
        }
        resultado = Regex("&#[xX]([0-9a-fA-F]+);").replace(resultado) { m ->
            val codigo = m.groupValues[1].toIntOrNull(16)
            if (codigo != null && codigo in 32..0x10FFFF) {
                String(Character.toChars(codigo))
            } else {
                " "
            }
        }
        return resultado
    }

    // ------------------------------------------------------ saidas

    /**
     * Markdown simples dos blocos, para o "Salvar texto da pagina".
     * Codigo vai em cerca mais longa que qualquer sequencia de
     * crases dentro dele (senao o bloco fecha no meio e o resto
     * vira Markdown/HTML ativo); texto comum escapa "<tag".
     * Fonte sem query/fragmento/userinfo.
     */
    fun blocosParaMarkdown(blocos: List<Bloco>, url: String): String {
        fun escaparHtml(texto: String): String =
            texto.replace(Regex("<(?=[A-Za-z/!])"), "&lt;")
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
            val texto = escaparHtml(bloco.texto)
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
    fun linksDaPagina(html: String, urlBase: String): List<Pair<String, String>> {
        val vistos = LinkedHashSet<String>()
        val links = mutableListOf<Pair<String, String>>()
        val padrao = Regex("(?is)<a\\b[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a\\s*>")
        for (m in padrao.findAll(html.take(2_000_000))) {
            val hrefBruto = decodificarEntidades(m.groupValues[1]).trim()
            val resolvido = resolverLink(urlBase, hrefBruto) ?: continue
            if (!vistos.add(resolvido)) continue
            val texto = textoVisivel(m.groupValues[2]).ifBlank { resolvido }
            links.add(texto to resolvido)
            if (links.size >= 500) break
        }
        return links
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
                    .takeIf { it.length <= 2_048 }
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
    fun tabelasDaPagina(htmlBruto: String): List<List<List<String>>> {
        val html = htmlBruto.take(2_000_000)
        val tabelas = mutableListOf<List<List<String>>>()
        val padraoTabela = Regex("(?is)<table\\b[^>]*>(.*?)</table\\s*>")
        val padraoLinha = Regex("(?is)<tr\\b[^>]*>(.*?)</tr\\s*>")
        val padraoCelula = Regex("(?is)<t[dh]\\b[^>]*>(.*?)</t[dh]\\s*>")
        for (t in padraoTabela.findAll(html)) {
            val linhas = mutableListOf<List<String>>()
            for (l in padraoLinha.findAll(t.groupValues[1])) {
                val celulas = padraoCelula.findAll(l.groupValues[1])
                    .map { textoVisivel(it.groupValues[1]).take(2_000) }
                    .take(MAX_COLUNAS_TABELA).toList()
                if (celulas.isNotEmpty()) linhas.add(celulas)
                if (linhas.size >= MAX_LINHAS_TABELA) break
            }
            if (linhas.isNotEmpty()) tabelas.add(linhas)
            if (tabelas.size >= MAX_TABELAS) break
        }
        return tabelas
    }

    /** CSV com escape RFC 4180: aspas dobradas, campo citado se preciso. */
    fun tabelaParaCsv(linhas: List<List<String>>): String {
        fun campo(valor: String): String {
            // Neutraliza formula de planilha (=, +, -, @ no inicio).
            val seguro = if (valor.isNotEmpty() && valor[0] in "=+-@\t\r") {
                "'$valor"
            } else {
                valor
            }
            return if (seguro.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
                "\"" + seguro.replace("\"", "\"\"") + "\""
            } else {
                seguro
            }
        }
        return linhas.joinToString("\r\n") { linha ->
            linha.joinToString(",") { campo(it) }
        } + "\r\n"
    }

    /** Imagens da pagina (alt + URL resolvida), sem repetir URL. */
    fun imagensDaPagina(htmlBruto: String, urlBase: String): List<Pair<String, String>> {
        val html = htmlBruto.take(2_000_000)
        val vistos = LinkedHashSet<String>()
        val imagens = mutableListOf<Pair<String, String>>()
        val padraoImg = Regex("(?is)<img\\b([^>]*)>")
        fun atributo(attrs: String, nome: String): String {
            val m = Regex("(?is)\\b$nome\\s*=\\s*[\"']([^\"']*)[\"']").find(attrs)
            return decodificarEntidades(m?.groupValues?.get(1).orEmpty()).trim()
        }
        for (m in padraoImg.findAll(html)) {
            val attrs = m.groupValues[1]
            var fonte = atributo(attrs, "src")
            if (fonte.isBlank()) fonte = atributo(attrs, "data-src")
            if (fonte.isBlank()) {
                val srcset = atributo(attrs, "srcset")
                fonte = srcset.substringBefore(',').trim().substringBefore(' ')
            }
            val resolvida = resolverLink(urlBase, fonte) ?: continue
            if (!vistos.add(resolvida)) continue
            imagens.add(atributo(attrs, "alt").take(300) to resolvida)
            if (imagens.size >= MAX_IMAGENS) break
        }
        return imagens
    }

    /** Metadados <meta name/property=... content=...>, qualquer ordem. */
    fun metadadosDaPagina(htmlBruto: String): Map<String, String> {
        val html = htmlBruto.take(2_000_000)
        val meta = LinkedHashMap<String, String>()
        val padrao = Regex("(?is)<meta\\b([^>]*)>")
        fun atributo(attrs: String, nome: String): String {
            val m = Regex("(?is)\\b$nome\\s*=\\s*[\"']([^\"']*)[\"']").find(attrs)
            return decodificarEntidades(m?.groupValues?.get(1).orEmpty()).trim()
        }
        for (m in padrao.findAll(html)) {
            val attrs = m.groupValues[1]
            val chave = atributo(attrs, "name").ifBlank { atributo(attrs, "property") }
                .lowercase()
            val valor = atributo(attrs, "content")
            if (chave.isBlank() || valor.isBlank()) continue
            if (chave == "description" || chave.startsWith("og:") ||
                chave.startsWith("twitter:") || chave == "author" || chave == "keywords"
            ) {
                meta.putIfAbsent(chave, valor.take(1_000))
            }
            if (meta.size >= 40) break
        }
        return meta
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
     */
    fun dadosDaPaginaJson(html: String, url: String): String {
        val blocos = blocosDeLeitura(html)
        val titulo = blocos.firstOrNull { it.tipo == "titulo" }?.texto.orEmpty()
        val listaLinks = linksDaPagina(html, url)
        val listaImagens = imagensDaPagina(html, url)
        val listaTabelas = tabelasDaPagina(html)
        // Truncamento sinalizado, nao silencioso.
        val limites = mutableListOf<String>()
        if (listaLinks.size >= 500) limites.add("links")
        if (listaImagens.size >= MAX_IMAGENS) limites.add("imagens")
        if (listaTabelas.size >= MAX_TABELAS) limites.add("tabelas")
        if (blocos.size >= 2_000) limites.add("blocos")
        val titulos = blocos.filter { it.tipo.startsWith("h") }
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
        val meta = metadadosDaPagina(html).entries.joinToString(",\n    ") {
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
