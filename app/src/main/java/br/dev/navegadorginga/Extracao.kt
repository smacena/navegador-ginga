package br.dev.navegadorginga

import java.text.Normalizer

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
        var html = htmlBruto.take(2_000_000)
        html = html.replace(Regex("(?s)<!--.*?-->"), " ")
        for (tag in tagsRemoverComConteudo) {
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
        return extrairBlocos(fonte)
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

    /** Markdown simples dos blocos, para o "Salvar texto da pagina". */
    fun blocosParaMarkdown(blocos: List<Bloco>, url: String): String {
        val sb = StringBuilder()
        for (bloco in blocos) {
            when (bloco.tipo) {
                "titulo" -> sb.append("# ").append(bloco.texto).append("\n\n")
                "h1" -> sb.append("# ").append(bloco.texto).append("\n\n")
                "h2" -> sb.append("## ").append(bloco.texto).append("\n\n")
                "h3" -> sb.append("### ").append(bloco.texto).append("\n\n")
                "h4", "h5", "h6" -> sb.append("#### ").append(bloco.texto).append("\n\n")
                "item" -> sb.append("- ").append(bloco.texto).append("\n")
                "codigo" -> sb.append("```\n").append(bloco.texto).append("\n```\n\n")
                "citacao" -> sb.append("> ").append(bloco.texto).append("\n\n")
                "tabela" -> sb.append(bloco.texto).append("\n")
                else -> sb.append(bloco.texto).append("\n\n")
            }
        }
        if (url.isNotBlank()) {
            sb.append("\nFonte: ").append(url).append('\n')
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
        return try {
            val uri = java.net.URI(base).resolve(href)
            if (uri.scheme == "http" || uri.scheme == "https") {
                uri.toString()
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }
    }
}
