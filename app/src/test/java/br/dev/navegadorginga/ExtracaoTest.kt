package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtracaoTest {

    private val paginaExemplo = """
        <!DOCTYPE html>
        <html><head><title>Guia de SQL &amp; Python</title>
        <style>body{color:red}</style><script>alert(1)</script></head>
        <body>
        <header><p>Logo do site e busca</p></header>
        <nav><ul><li>Inicio</li><li>Cursos</li></ul></nav>
        <div class="cookie-banner"><p>Aceite os cookies para continuar</p></div>
        <div class="adsbygoogle"><p>Compre agora o curso milagroso</p></div>
        <article>
          <h1>Guia de SQL &amp; Python</h1>
          <p>Este paragrafo explica como consultar um banco de dados
             relacional usando Python, passo a passo e sem pressa.</p>
          <h2>Primeira consulta</h2>
          <p>Use o cursor para executar a consulta e ler as linhas
             devolvidas pelo banco, uma de cada vez ou todas juntas.</p>
          <pre><code>cursor.execute("SELECT nome FROM alunos")
        for linha in cursor:
            print(linha)</code></pre>
          <ul>
            <li>Conectar no banco</li>
            <li>Executar a consulta</li>
          </ul>
          <table>
            <tr><th>Coluna</th><th>Tipo</th></tr>
            <tr><td>nome</td><td>texto</td></tr>
          </table>
          <p>Veja tambem <a href="/guia/python">o guia de Python</a> e
             <a href="https://exemplo.com/sql">a referencia de SQL</a>.</p>
        </article>
        <aside><p>Artigos relacionados que voce nao pediu</p></aside>
        <footer><p>Copyright e links do rodape</p></footer>
        </body></html>
    """.trimIndent()

    @Test
    fun leituraTiraMenuAnuncioERodapeEMantemConteudo() {
        val blocos = Extracao.blocosDeLeitura(paginaExemplo)
        val tudo = blocos.joinToString("\n") { it.texto }
        // Dentro: conteudo principal.
        assertTrue(tudo.contains("Guia de SQL & Python"))
        assertTrue(tudo.contains("consultar um banco de dados"))
        assertTrue(tudo.contains("Primeira consulta"))
        assertTrue(tudo.contains("SELECT nome FROM alunos"))
        assertTrue(tudo.contains("Conectar no banco"))
        assertTrue(tudo.contains("nome | texto"))
        // Fora: menu, cabecalho, anuncio, banner, lateral, rodape.
        assertFalse(tudo.contains("Logo do site"))
        assertFalse(tudo.contains("Inicio"))
        assertFalse(tudo.contains("Aceite os cookies"))
        assertFalse(tudo.contains("curso milagroso"))
        assertFalse(tudo.contains("Artigos relacionados"))
        assertFalse(tudo.contains("Copyright"))
        assertFalse(tudo.contains("alert"))
    }

    @Test
    fun leituraSemArticleUsaCorpoLimpo() {
        val html = """
            <html><head><title>Pagina simples</title></head><body>
            <nav><p>Menu principal do site</p></nav>
            <p>Primeiro paragrafo de verdade, com texto suficiente
               para ser conteudo e nao navegacao do site inteiro.</p>
            <p>Segundo paragrafo, tambem de verdade, fechando a
               pagina simples sem article nem main em volta dele.</p>
            <div class="sidebar"><p>Barra lateral com propaganda</p></div>
            </body></html>
        """.trimIndent()
        val tudo = Extracao.blocosDeLeitura(html).joinToString("\n") { it.texto }
        assertTrue(tudo.contains("Primeiro paragrafo de verdade"))
        assertTrue(tudo.contains("Segundo paragrafo"))
        assertFalse(tudo.contains("Menu principal"))
        assertFalse(tudo.contains("propaganda"))
    }

    @Test
    fun markdownTemTituloCodigoELista() {
        val blocos = Extracao.blocosDeLeitura(paginaExemplo)
        val md = Extracao.blocosParaMarkdown(blocos, "https://exemplo.com/guia")
        assertTrue(md.contains("# Guia de SQL & Python"))
        assertTrue(md.contains("## Primeira consulta"))
        assertTrue(md.contains("```\ncursor.execute"))
        assertTrue(md.contains("- Conectar no banco"))
        assertTrue(md.contains("Fonte: https://exemplo.com/guia"))
    }

    @Test
    fun linksResolvidosSemRepetirNemEsquemaEstranho() {
        val html = paginaExemplo +
            "<a href=\"/guia/python\">repetido</a>" +
            "<a href=\"javascript:void(0)\">clique</a>" +
            "<a href=\"#topo\">topo</a>"
        val links = Extracao.linksDaPagina(html, "https://exemplo.com/guia/sql")
        val enderecos = links.map { it.second }
        assertTrue(enderecos.contains("https://exemplo.com/guia/python"))
        assertTrue(enderecos.contains("https://exemplo.com/sql"))
        assertEquals(enderecos.size, enderecos.toSet().size)
        assertFalse(enderecos.any { it.startsWith("javascript") })
    }

    @Test
    fun nomeArquivoSanitizadoDoTitulo() {
        assertEquals(
            "guia-de-sql-python.pdf",
            Extracao.nomeArquivo("Guia de SQL & Python", "pdf"),
        )
        assertEquals(
            "licao-1-introducao.md",
            Extracao.nomeArquivo("Lição 1: Introdução!", ".md"),
        )
        assertEquals("pagina.html", Extracao.nomeArquivo(null, "html"))
        assertEquals("pagina.pdf", Extracao.nomeArquivo("   ", "pdf"))
        assertFalse(
            Extracao.nomeArquivo("../../etc/passwd", "pdf").contains("/")
        )
        assertTrue(
            Extracao.nomeArquivo("a".repeat(200), "pdf").length <= 64
        )
    }

    @Test
    fun cliqueRemotoEmTextoDeFerramentaExigeConfirmacao() {
        assertTrue(Logic.cliqueSensivel("Salvar página em PDF"))
        assertTrue(Logic.cliqueSensivel("Salvar PDF limpo (leitura)"))
        assertTrue(Logic.cliqueSensivel("Copiar links da página"))
        assertFalse(Logic.cliqueSensivel("Ler mais"))
    }
}
