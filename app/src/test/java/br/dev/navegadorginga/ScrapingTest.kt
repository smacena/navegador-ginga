package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrapingTest {

    private val pagina = """
        <!DOCTYPE html>
        <html><head>
        <title>Precos &amp; Ofertas</title>
        <meta name="description" content="Tabela de precos do mes">
        <meta property="og:title" content="Ofertas de janeiro">
        <meta content="https://exemplo.com/capa.jpg" property="og:image">
        </head><body>
        <main>
        <h1>Precos</h1>
        <h2>Frutas</h2>
        <p>Texto principal da pagina de precos, com conteudo de verdade
           para o modo leitura e para o JSON estruturado da pagina.</p>
        <table>
          <tr><th>Produto</th><th>Preco</th><th>Obs</th></tr>
          <tr><td>Banana, prata</td><td>5,90</td><td>Ele disse "barato"</td></tr>
          <tr><td>=SOMA(A1:A2)</td><td>10</td><td>linha1</td></tr>
        </table>
        <table>
          <tr><td>Solo</td></tr>
        </table>
        <img src="/foto1.jpg" alt="Foto um">
        <img data-src="foto2.png" alt="">
        <img srcset="/foto3.jpg 1x, /foto3@2x.jpg 2x" alt="Foto tres">
        <img src="/foto1.jpg" alt="repetida">
        <img src="data:image/png;base64,AAAA" alt="embutida">
        <a href="/outra">Outra pagina</a>
        </main>
        </body></html>
    """.trimIndent()

    @Test
    fun tabelasExtraidasComCelulas() {
        val tabelas = Extracao.tabelasDaPagina(pagina)
        assertEquals(2, tabelas.size)
        assertEquals(listOf("Produto", "Preco", "Obs"), tabelas[0][0])
        assertEquals("Banana, prata", tabelas[0][1][0])
        assertEquals(listOf("Solo"), tabelas[1][0])
    }

    @Test
    fun csvEscapaVirgulaAspasEFormula() {
        val csv = Extracao.tabelaParaCsv(Extracao.tabelasDaPagina(pagina)[0])
        assertTrue(csv.contains("\"Banana, prata\",\"5,90\",\"Ele disse \"\"barato\"\"\""))
        assertTrue(csv.contains("'=SOMA(A1:A2),10,linha1"))
        assertTrue(csv.endsWith("\r\n"))
        // Quebra de linha dentro da celula fica citada.
        val comQuebra = Extracao.tabelaParaCsv(listOf(listOf("a\nb", "c")))
        assertEquals("\uFEFF\"a\nb\",c\r\n", comQuebra)
    }

    @Test
    fun imagensResolvidasSemRepetirNemDataUri() {
        val imagens = Extracao.imagensDaPagina(pagina, "https://exemplo.com/loja/precos")
        val urls = imagens.map { it.second }
        assertEquals(
            listOf(
                "https://exemplo.com/foto1.jpg",
                "https://exemplo.com/loja/foto2.png",
                "https://exemplo.com/foto3.jpg",
            ),
            urls,
        )
        assertEquals("Foto um", imagens[0].first)
    }

    @Test
    fun jsonEstruturadoComMetadadosTitulosLinksImagensTabelas() {
        val json = Extracao.dadosDaPaginaJson(pagina, "https://exemplo.com/loja/precos")
        assertTrue(json.contains("\"titulo\": \"Precos & Ofertas\""))
        assertTrue(json.contains("\"description\": \"Tabela de precos do mes\""))
        assertTrue(json.contains("\"og:title\": \"Ofertas de janeiro\""))
        assertTrue(json.contains("\"og:image\": \"https://exemplo.com/capa.jpg\""))
        assertTrue(json.contains("{\"nivel\": 1, \"texto\": \"Precos\"}"))
        assertTrue(json.contains("\"url\": \"https://exemplo.com/outra\""))
        assertTrue(json.contains("\"alt\": \"Foto um\""))
        assertTrue(json.contains("[\"Produto\", \"Preco\", \"Obs\"]"))
        assertTrue(json.contains("Texto principal da pagina"))
        // Aspas do conteudo escapadas, JSON nao quebra.
        assertTrue(json.contains("Ele disse \\\"barato\\\""))
    }

    @Test
    fun seletorTextoEJsonComLimite() {
        val resultados = (1..250).map {
            Extracao.ResultadoSeletor("p", "item $it", href = "https://exemplo.com/$it")
        }
        val texto = Extracao.resultadosSeletorParaTexto(".preco", resultados)
        assertTrue(texto.contains("# Seletor: .preco"))
        assertTrue(texto.contains("200. <p> item 200"))
        assertFalse(texto.contains("item 201"))
        val json = Extracao.resultadosSeletorParaJson(
            "article p", "https://exemplo.com/x", resultados.take(2)
        )
        assertTrue(json.contains("\"seletor\": \"article p\""))
        assertTrue(json.contains("\"total\": 2"))
        assertTrue(json.contains("\"href\": \"https://exemplo.com/1\""))
    }

    @Test
    fun escaparJsonControlaAspasBarraEControle() {
        assertEquals("a\\\"b\\\\c\\n", Extracao.escaparJson("a\"b\\c\n"))
    }

    @Test
    fun cliqueEmTextoDeScrapingExigeConfirmacao() {
        assertTrue(Logic.cliqueSensivel("Extrair tabelas (CSV)"))
        assertTrue(Logic.cliqueSensivel("Web scraping"))
        assertTrue(Logic.cliqueSensivel("Listar imagens da página"))
        assertFalse(Logic.cliqueSensivel("Ver precos"))
    }
}
