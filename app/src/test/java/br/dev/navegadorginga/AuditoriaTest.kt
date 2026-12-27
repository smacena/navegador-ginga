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
}
