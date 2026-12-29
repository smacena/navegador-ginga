package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes da rodada pos-auditoria 0.2.1: formas nao-canonicas de IP,
 * clique sensivel EN/PT com fronteira de palavra, registro sem
 * path/newline, sessao com geracao e overflow, Markdown com cerca,
 * href com teto/esquema e lista fechada de comandos.
 */
class AuditoriaTest {

    @Test
    fun ssrfFormasNaoCanonicasRecusadas() {
        for (url in listOf(
            "http://2130706433/admin",
            "http://0x7f000001/admin",
            "http://0177.0.0.1/admin",
            "http://127.1/admin",
            "http://3232235521/", // 192.168.0.1 em decimal
            "https://localhost./x",
            "https://roteador.local./",
            "https://foo.localhost./",
            "http://[0:0:0:0:0:0:0:1]/",
            "http://[::ffff:7f00:1]/",
            "http://[::ffff:127.0.0.1]/",
            "http://[::127.0.0.1]/",
            "http://[64:ff9b::a9fe:a9fe]/", // NAT64 -> 169.254.169.254
            "http://[2001:db8::1]/",
            "http://0.0.0.1/",
            "http://[fd7a:115c:a1e0::1]/",
        )) {
            assertFalse(url, Logic.urlPermitida(url))
        }
        assertTrue(Logic.urlPermitida("https://exemplo.com/pagina"))
        assertTrue(Logic.urlPermitida("https://8.8.8.8/"))
        assertFalse(Logic.hostPrivadoOuLocal("exemplo.com"))
        assertTrue(Logic.hostPrivadoOuLocal("0177.0.0.1"))
    }

    @Test
    fun faixaTailscaleIpv6() {
        assertTrue(Logic.ipNaFaixaTailscale("fd7a:115c:a1e0::1"))
        assertTrue(Logic.ipNaFaixaTailscale("fd7a:115c:a1e0:ab12::5"))
        assertFalse(Logic.ipNaFaixaTailscale("fd7a:115c:a1e1::1"))
        assertFalse(Logic.ipNaFaixaTailscale("fd00::1"))
        assertTrue(Logic.ipNaFaixaTailscale("::ffff:6440:1")) // 100.64.0.1
        assertTrue(Logic.ipNaFaixaTailscale("100.100.5.9"))
        assertFalse(Logic.ipNaFaixaTailscale("100.100.1"))
    }

    @Test
    fun cliqueSensivelInglesPortuguesEFronteiras() {
        for (texto in listOf(
            "Buy now", "Pay", "Purchase", "Place order", "Delete account",
            "Remove", "Send message", "Confirm", "Subscribe", "Withdraw",
            "Checkout", "Submit", "Allow", "Accept", "Authorize",
            "Sign in", "Login", "Confirmar", "Aceitar", "Autorizar",
            "Concordo", "Resgatar", "Obter", "Instalar", "Remover",
            "Cancelar assinatura", "Publicar", "Sacar", "Entrar",
            "Pagar com Pix", "Comprar agora",
        )) {
            assertTrue(texto, Logic.cliqueSensivel(texto))
        }
        // Fronteira de palavra: substring boba nao casa.
        assertFalse(Logic.cliqueSensivel("Pixel 9 Pro"))
        assertFalse(Logic.cliqueSensivel("Paper plane"))
        assertFalse(Logic.cliqueSensivel("Ler mais"))
        assertFalse(Logic.cliqueSensivel("Ver precos"))
        assertFalse(Logic.cliqueSensivel("Sendero da mata"))
    }

    @Test
    fun rotuloExatoNormalizado() {
        assertTrue(Logic.rotulosIguais("Salvar página", "salvar pagina"))
        assertTrue(Logic.rotulosIguais("  Comprar   agora ", "comprar agora"))
        assertFalse(Logic.rotulosIguais("Comprar", "Comprar agora"))
        assertFalse(Logic.rotulosIguais("", ""))
    }

    @Test
    fun registroSoHostSemPathNemNewline() {
        assertEquals(
            "exemplo.com",
            Logic.urlParaRegistro("https://exemplo.com/reset/token-secreto?x=1"),
        )
        assertEquals("", Logic.urlParaRegistro("about:blank"))
        val limpa = Logic.limparMensagemRegistro("linha1\nlinha2\r\n" + "x".repeat(300))
        assertFalse(limpa.contains("\n"))
        assertFalse(limpa.contains("\r"))
        assertTrue(limpa.length <= 120)
    }

    @Test
    fun sessaoGeracaoExpiracaoEOverflow() {
        val sessao = Logic.Sessao()
        sessao.definirDuracao(30, 0)
        val geracao1 = sessao.geracao
        assertTrue(sessao.valida(geracao1, 1_000))
        // Trocar o tempo com a sessao aberta mantem a geracao.
        sessao.definirDuracao(60, 1_000)
        assertEquals(geracao1, sessao.geracao)
        // Fechar invalida a geracao antiga.
        sessao.fechar()
        assertFalse(sessao.valida(geracao1, 1_000))
        // Sessao nova nao revive comando/lote da antiga.
        sessao.definirDuracao(30, 2_000)
        assertFalse(sessao.valida(geracao1, 2_500))
        assertTrue(sessao.valida(sessao.geracao, 2_500))
        // Vencida nao valida nem na propria geracao.
        assertFalse(sessao.valida(sessao.geracao, 2_000 + 31 * 60_000L))
        // Overflow de horas*60 nao passa.
        assertEquals(null, Logic.minutosDigitadosValidos(999_999_999L, 0))
        assertEquals(null, Logic.minutosDigitadosValidos(0, 999_999_999L))
        assertEquals(83, Logic.minutosDigitadosValidos(1, 23))
        assertEquals(null, Logic.minutosDigitadosValidos(0, 0))
        // Estender nao estoura duracaoMin.
        val longa = Logic.Sessao()
        longa.definirDuracao(Logic.SESSAO_MAX_MIN, 0)
        longa.estender(Logic.SESSAO_MAX_MIN, 0)
        assertTrue(longa.duracaoMin <= Logic.SESSAO_MAX_MIN)
    }

    @Test
    fun markdownCercaEHtmlAtivo() {
        val blocos = listOf(
            Extracao.Bloco("titulo", "Titulo <script>alert(1)</script>"),
            Extracao.Bloco("codigo", "antes\n```\nfecha a cerca\n````\ndepois"),
            Extracao.Bloco("paragrafo", "texto <b>negrito</b> comum"),
        )
        val md = Extracao.blocosParaMarkdown(
            blocos, "https://usuario:senha@exemplo.com/p?token=x#frag"
        )
        // Cerca de 5 crases: maior que as 4 de dentro do codigo.
        assertTrue(md.contains("`````\nantes"))
        assertTrue(md.contains("&lt;script>"))
        assertTrue(md.contains("&lt;b>negrito"))
        // Fonte sem query/fragmento/userinfo.
        assertTrue(md.contains("Fonte: https://exemplo.com/p"))
        assertFalse(md.contains("token"))
        assertFalse(md.contains("senha"))
    }

    @Test
    fun hrefTetoEEsquema() {
        assertTrue(Logic.hrefPermitido("https://exemplo.com/p"))
        assertFalse(Logic.hrefPermitido("javascript:alert(1)"))
        assertFalse(Logic.hrefPermitido("data:text/html;base64,AAAA"))
        assertFalse(Logic.hrefPermitido("https://exemplo.com/" + "a".repeat(3_000)))
        assertFalse(Logic.hrefPermitido(null))
        assertEquals(
            "https://exemplo.com/p?x=1",
            Logic.urlSemUserinfoFragmento("https://u:p@exemplo.com/p?x=1#frag"),
        )
        assertEquals(
            "https://exemplo.com/p",
            Logic.urlParaFonte("https://u:p@exemplo.com/p?x=1#frag"),
        )
    }

    @Test
    fun comandoDeFerramentaRejeitadoPelaListaFechada() {
        for (ferramenta in listOf(
            "salvar_pdf", "salvar_texto", "extrair_tabelas", "seletor",
            "listar_imagens", "copiar_links", "encerrar", "renovar",
        )) {
            assertFalse(ferramenta, Logic.comandoPermitido(ferramenta))
        }
        assertTrue(Logic.comandoPermitido("status"))
        assertTrue(Logic.comandoPermitido("clicar"))
    }

    @Test
    fun jsonProfundidadeLimitada() {
        assertTrue(Logic.jsonProfundidadeOk("""{"cmd":"ler"}"""))
        assertTrue(Logic.jsonProfundidadeOk("""{"a":"[[[[nao conta]]]]"}"""))
        assertFalse(Logic.jsonProfundidadeOk("[".repeat(100) + "]".repeat(100)))
        assertFalse(Logic.jsonProfundidadeOk("""{"a":""" + "[".repeat(40) + "]}"))
    }

    @Test
    fun campoSensivelSenhaOtpCartao() {
        assertTrue(Logic.campoSensivel("password", "", ""))
        assertTrue(Logic.campoSensivel("text", "one-time-code", "codigo"))
        assertTrue(Logic.campoSensivel("text", "cc-number", ""))
        assertTrue(Logic.campoSensivel("text", "", "senha"))
        assertFalse(Logic.campoSensivel("email", "email", "email"))
        assertFalse(Logic.campoSensivel("text", "", "busca"))
    }

    @Test
    fun seletorTotalRealETruncado() {
        val resultados = listOf(
            Extracao.ResultadoSeletor("p", "item", href = "javascript:alert(1)"),
        )
        val json = Extracao.resultadosSeletorParaJson(
            ".preco", "https://exemplo.com/p?token=x", resultados, totalReal = 350
        )
        assertTrue(json.contains("\"total\": 350"))
        assertTrue(json.contains("\"devolvidos\": 1"))
        assertTrue(json.contains("\"truncado\": true"))
        assertFalse(json.contains("javascript:"))
        assertFalse(json.contains("token"))
        val texto = Extracao.resultadosSeletorParaTexto(".preco", resultados, 350)
        assertTrue(texto.contains("1 de 350"))
        assertTrue(texto.contains("truncado"))
    }
    @Test
    fun destinoParaConfirmacaoSemQueryNemUserinfo() {
        assertEquals(
            "exemplo.com/pagar",
            Logic.destinoParaConfirmacao(
                "https://usuario:senha@exemplo.com/pagar?token=segredo#frag"
            ),
        )
        // %2F preservado, nao vira separador de caminho falso.
        assertEquals(
            "exemplo.com/a%2Fb",
            Logic.destinoParaConfirmacao("https://exemplo.com/a%2Fb?x=1"),
        )
        assertEquals(
            "(destino desconhecido)",
            Logic.destinoParaConfirmacao("https://meu_host.com/pagar"),
        )
        assertEquals("(destino desconhecido)", Logic.destinoParaConfirmacao(null))
        assertEquals("(destino desconhecido)", Logic.destinoParaConfirmacao(""))
    }

    @Test
    fun urlSemUserinfoFragmentoFailClosed() {
        // Host com underscore: vazio, nunca a URL crua com segredo.
        assertEquals(
            "",
            Logic.urlSemUserinfoFragmento("https://u:p@meu_host.com/p?x=1#frag"),
        )
        assertEquals("", Logic.urlSemUserinfoFragmento("sem-esquema.com/p#frag"))
        assertEquals("", Logic.urlSemUserinfoFragmento("javascript:alert(1)"))
        // %2F e %26 preservados no caminho e na query.
        assertEquals(
            "https://exemplo.com/a%2Fb?x=1%26y=2",
            Logic.urlSemUserinfoFragmento("https://u:p@exemplo.com/a%2Fb?x=1%26y=2#frag"),
        )
        // IPv6 volta com colchetes.
        assertEquals(
            "https://[2606:4700:4700::1111]/p?x=1",
            Logic.urlSemUserinfoFragmento("https://u:p@[2606:4700:4700::1111]/p?x=1#frag"),
        )
        assertEquals("about:blank", Logic.urlSemUserinfoFragmento("about:blank"))
    }

    @Test
    fun cliqueSensivelVazioEGenerico() {
        assertTrue(Logic.cliqueSensivel(""))
        assertTrue(Logic.cliqueSensivel("   "))
        for (texto in listOf(
            "Continuar", "OK", "Sim", "Prosseguir", "Avançar",
            "Continue", "Yes", "Proceed", "Next", "Seguinte",
        )) {
            assertTrue(texto, Logic.cliqueSensivel(texto))
        }
        // Generico como parte de palavra maior nao casa.
        assertFalse(Logic.cliqueSensivel("Simples assim"))
        assertFalse(Logic.cliqueSensivel("Ler mais"))
    }

    @Test
    fun campoSensivelRotuloPlaceholderEAria() {
        // Nome inocente, rotulo/placeholder/aria denunciam.
        assertTrue(Logic.campoSensivel("text", "", "campo1", "Codigo de verificacao"))
        assertTrue(Logic.campoSensivel("tel", "", "campo2", "Digite seu CPF"))
        assertTrue(Logic.campoSensivel("text", "", "campo3", "Data de nascimento"))
        assertTrue(Logic.campoSensivel("text", "", "campo4", "Chave Pix"))
        assertTrue(Logic.campoSensivel("number", "", "pin"))
        assertTrue(Logic.campoSensivel("text", "", "tokenAcesso"))
        assertTrue(Logic.campoSensivel("text", "", "codigoVerificacao"))
        assertTrue(Logic.campoSensivel("text", "bday", "campo5"))
        // Fronteira de palavra.
        assertFalse(Logic.campoSensivel("text", "", "pinterest", "Busca no Pinterest"))
        assertFalse(Logic.campoSensivel("text", "", "codec", "Codec de video"))
        assertFalse(Logic.campoSensivel("email", "email", "email", "Seu e-mail"))
    }

    @Test
    fun csvCitaPontoEVirgulaTabEBom() {
        val csv = Extracao.tabelaParaCsv(
            listOf(listOf("a;b", "c\td", "normal"))
        )
        assertTrue(csv.startsWith("\uFEFF"))
        assertTrue(csv.contains("\"a;b\""))
        assertTrue(csv.contains("\"c\td\""))
        assertTrue(csv.contains(",normal"))
    }

    @Test
    fun entidadeSurrogateExcluida() {
        assertEquals("a b", Extracao.decodificarEntidades("a&#55296;b"))
        assertEquals("a b", Extracao.decodificarEntidades("a&#xD800;b"))
        assertEquals("a b", Extracao.decodificarEntidades("a&#xDFFF;b"))
        // Caractere valido fora do BMP continua entrando.
        assertTrue(Extracao.decodificarEntidades("&#128512;").isNotBlank())
    }

    @Test
    fun normalizarEnderecoMaiusculoESemTruqueUserinfo() {
        assertEquals(
            "https://exemplo.com/pagina",
            Logic.normalizarEndereco("HTTPS://exemplo.com/pagina"),
        )
        assertEquals(
            "https://exemplo.com/pagina",
            Logic.normalizarEndereco("HtTpS://exemplo.com/pagina"),
        )
        // Userinfo com esquema vira busca: nao abre o host
        // escondido (nem em silencio).
        assertTrue(
            Logic.normalizarEndereco("https://banco.com@evil.com/")
                .startsWith("https://duckduckgo.com/?q=")
        )
        // Sem esquema, autoridade com @ vira busca, nao abre escondido.
        assertTrue(
            Logic.normalizarEndereco("banco.com@evil.com")
                .startsWith("https://duckduckgo.com/?q=")
        )
    }

    @Test
    fun extrairUrlDoTextoCompartilhado() {
        assertEquals(
            "https://exemplo.com/pagina",
            Logic.extrairUrlHttpDoTexto("olha isso https://exemplo.com/pagina, muito bom"),
        )
        assertEquals(null, Logic.extrairUrlHttpDoTexto("so um texto comum"))
        assertEquals(null, Logic.extrairUrlHttpDoTexto("http://192.168.0.1/admin"))
        assertEquals(null, Logic.extrairUrlHttpDoTexto(null))
    }

    @Test
    fun enderecoProprioELimitadorPorIp() {
        val proprios = setOf("100.100.1.2", "192.168.0.10", "fd7a:115c:a1e0::1")
        // App local conectando no 100.x do proprio celular.
        assertTrue(Logic.enderecoProprioRecusado("100.100.1.2", "100.100.1.2", proprios))
        assertTrue(Logic.enderecoProprioRecusado("192.168.0.10", "100.100.1.2", proprios))
        assertFalse(Logic.enderecoProprioRecusado("100.100.9.9", "100.100.1.2", proprios))
        val limitador = Logic.LimitadorPorIp(tetoPorIp = 2)
        assertTrue(limitador.adquirir("100.100.9.9"))
        assertTrue(limitador.adquirir("100.100.9.9"))
        assertFalse(limitador.adquirir("100.100.9.9"))
        assertTrue(limitador.adquirir("100.100.9.10"))
        limitador.liberar("100.100.9.9")
        assertTrue(limitador.adquirir("100.100.9.9"))
        assertTrue(Logic.prazoEstourado(1_000, 1_000))
        assertFalse(Logic.prazoEstourado(1_000, 999))
    }

    @Test
    fun transferenciaRotuloDivergenteRecusa() {
        assertTrue(Logic.rotulosCompativeisTransferencia("Comprar", "comprar"))
        assertTrue(
            Logic.rotulosCompativeisTransferencia(
                "a".repeat(80), "a".repeat(80) + " resto",
            )
        )
        assertFalse(Logic.rotulosCompativeisTransferencia("Comprar", "Excluir conta"))
        assertFalse(Logic.rotulosCompativeisTransferencia("", "Comprar"))
        assertTrue(Logic.rotulosCompativeisTransferencia("", ""))
    }

    @Test
    fun conteudoOcultoForaDaLeitura() {
        val html = """
            <html><head><title>Titulo</title></head><body><main>
            <p>Paragrafo visivel com conteudo de verdade para ler.</p>
            <p hidden>segredo hidden</p>
            <div style="display:none"><p>segredo display</p></div>
            <div aria-hidden="true"><p>segredo aria</p></div>
            <template><p>segredo template</p></template>
            <p style="visibility:hidden">segredo visibility</p>
            </main></body></html>
        """.trimIndent()
        val tudo = Extracao.blocosDeLeitura(html).joinToString("\n") { it.texto }
        assertTrue(tudo.contains("visivel com conteudo"))
        assertFalse(tudo.contains("segredo"))
    }

    @Test
    fun markdownEscapaColcheteEImagem() {
        val md = Extracao.blocosParaMarkdown(
            listOf(Extracao.Bloco("paragrafo", "veja [clique](https://evil.com) e ![img](x)")),
            "https://exemplo.com/",
        )
        assertTrue(md.contains("\\[clique]"))
        assertTrue(md.contains("!\\[img]"))
    }

    @Test
    fun limitesAtingidosSoQuandoTruncaDeVerdade() {
        // Exatamente no teto de links nao e truncamento; um a mais e.
        fun paginaComLinks(n: Int): String {
            val sb = StringBuilder("<html><head><title>T</title></head><body>")
            for (i in 1..n) sb.append("<a href=\"/p$i\">link $i</a>")
            sb.append("</body></html>")
            return sb.toString()
        }
        val noTeto = Extracao.dadosDaPaginaJson(paginaComLinks(500), "https://exemplo.com/")
        assertFalse(noTeto.contains("\"limites_atingidos\": [\"links\"]"))
        val passou = Extracao.dadosDaPaginaJson(paginaComLinks(501), "https://exemplo.com/")
        assertTrue(passou.contains("\"limites_atingidos\": [\"links\"]"))
    }

    // ---- HTML hostil: tempo medido, sem travar (auditoria 28/12)

    private fun medirMs(acao: () -> Unit): Long {
        val inicio = System.nanoTime()
        acao()
        return (System.nanoTime() - inicio) / 1_000_000
    }

    @Test
    fun hostilAtributoGiganteSemClassId() {
        val html = "<html><body><div " + "a".repeat(1_000_000) +
            "><p>Texto de verdade depois do atributo gigante aqui.</p></div></body></html>"
        var blocos: List<Extracao.Bloco> = emptyList()
        val ms = medirMs { blocos = Extracao.blocosDeLeitura(html) }
        assertTrue("demorou ${ms}ms", ms < 8_000)
        assertTrue(blocos.any { it.texto.contains("atributo gigante") })
    }

    @Test
    fun hostilBlockquoteAninhadoSemFechar() {
        val html = "<html><body>" + "<blockquote>".repeat(30_000) +
            "texto no fundo do aninhamento hostil</body></html>"
        val ms = medirMs { Extracao.blocosDeLeitura(html) }
        assertTrue("demorou ${ms}ms", ms < 8_000)
    }

    @Test
    fun hostilCemMilLinhasVazias() {
        val html = "<html><body><table>" +
            "<tr><td></td></tr>".repeat(100_000) +
            "</table></body></html>"
        val msBlocos = medirMs { Extracao.blocosDeLeitura(html) }
        assertTrue("blocos demorou ${msBlocos}ms", msBlocos < 8_000)
        val msTabelas = medirMs { Extracao.tabelasDaPagina(html) }
        assertTrue("tabelas demorou ${msTabelas}ms", msTabelas < 8_000)
    }

    @Test
    fun hostilMuitosImgEMeta() {
        val html = "<html><head>" +
            "<meta name=\"x\" content=\"y\">".repeat(50_000) +
            "</head><body>" +
            "<img src=\"data:image/png;base64,AAAA\" alt=\"x\">".repeat(50_000) +
            "</body></html>"
        val msImg = medirMs { Extracao.imagensDaPagina(html, "https://exemplo.com/") }
        assertTrue("imagens demorou ${msImg}ms", msImg < 8_000)
        val msMeta = medirMs { Extracao.metadadosDaPagina(html) }
        assertTrue("metadados demorou ${msMeta}ms", msMeta < 8_000)
    }

    @Test
    fun hostilScriptSemFecharRepetido() {
        val html = "<html><body>" + "<script>".repeat(20_000) +
            "var x = 1;</body></html>"
        val ms = medirMs { Extracao.blocosDeLeitura(html) }
        assertTrue("demorou ${ms}ms", ms < 8_000)
    }
}
