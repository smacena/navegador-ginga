package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {

    @Test
    fun faixaTailscaleAceita100_64a100_127() {
        assertTrue(Logic.ipNaFaixaTailscale("100.64.0.1"))
        assertTrue(Logic.ipNaFaixaTailscale("100.100.5.9"))
        assertTrue(Logic.ipNaFaixaTailscale("100.127.255.254"))
    }

    @Test
    fun faixaTailscaleRecusaForaEInvalido() {
        assertFalse(Logic.ipNaFaixaTailscale("100.63.0.1"))
        assertFalse(Logic.ipNaFaixaTailscale("100.128.0.1"))
        assertFalse(Logic.ipNaFaixaTailscale("192.168.0.10"))
        assertFalse(Logic.ipNaFaixaTailscale("10.0.0.5"))
        assertFalse(Logic.ipNaFaixaTailscale("100.100.1"))
        assertFalse(Logic.ipNaFaixaTailscale("100.100.1.999"))
        assertFalse(Logic.ipNaFaixaTailscale(""))
    }

    @Test
    fun normalizarEnderecoCompletaDominioEBusca() {
        assertEquals("https://exemplo.com", Logic.normalizarEndereco("exemplo.com"))
        assertEquals(
            "https://exemplo.com/pagina",
            Logic.normalizarEndereco("https://exemplo.com/pagina"),
        )
        assertTrue(
            Logic.normalizarEndereco("receita de bolo")
                .startsWith("https://duckduckgo.com/?q=")
        )
        assertEquals("about:blank", Logic.normalizarEndereco("  "))
    }

    @Test
    fun registroNaoGuardaQueryDaUrl() {
        assertEquals(
            "exemplo.com", // so o host: token pode morar no caminho
            Logic.urlParaRegistro("https://exemplo.com/login?token=segredo#x"),
        )
    }

    @Test
    fun sessaoExpiraERenova() {
        val sessao = Logic.Sessao(duracaoMs = 1_000)
        assertFalse(sessao.ativa(0))
        sessao.abrir(10_000)
        assertTrue(sessao.ativa(10_500))
        assertFalse(sessao.ativa(11_001))
        sessao.renovar(20_000)
        assertTrue(sessao.ativa(20_900))
        sessao.fechar()
        assertFalse(sessao.ativa(20_100))
    }

    @Test
    fun ssrfBloqueiaPrivadoLocalETailnet() {
        assertFalse(Logic.urlPermitida("http://127.0.0.1/admin"))
        assertFalse(Logic.urlPermitida("http://192.168.0.1/"))
        assertFalse(Logic.urlPermitida("http://100.100.1.2:8770/cmd"))
        assertFalse(Logic.urlPermitida("https://localhost/x"))
        assertFalse(Logic.urlPermitida("https://roteador.local/"))
        assertFalse(Logic.urlPermitida("file:///etc/passwd"))
        assertFalse(Logic.urlPermitida("javascript:alert(1)"))
        assertTrue(Logic.urlPermitida("https://exemplo.com/pagina"))
        assertTrue(Logic.ipNaFaixaTailscale("::ffff:100.100.1.2"))
    }

    @Test
    fun cliqueSensivelELimites() {
        assertTrue(Logic.cliqueSensivel("Finalizar compra"))
        assertTrue(Logic.cliqueSensivel("Pagar com Pix"))
        assertFalse(Logic.cliqueSensivel("Ler mais"))
        assertEquals(30_000, Logic.limitarMax(999_999))
        assertEquals(60_000L, Logic.limitarTimeoutMs(999_999))
    }

    @Test
    fun rastreadorEMidiaDoModo2() {
        assertTrue(Logic.ehRastreador("www.google-analytics.com"))
        assertTrue(Logic.ehRastreador("doubleclick.net"))
        assertFalse(Logic.ehRastreador("exemplo.com"))
        assertFalse(Logic.ehRastreador(null))
        assertTrue(Logic.ehMidiaOuFonte("https://x.com/foto.JPG?v=2"))
        assertTrue(Logic.ehMidiaOuFonte("https://x.com/fonte.woff2"))
        assertFalse(Logic.ehMidiaOuFonte("https://x.com/pagina.html"))
    }

    @Test
    fun duracoesEscolhidasExpiramNoPrazo() {
        val sessao = Logic.Sessao()
        sessao.definirDuracao(15, 0)
        assertTrue(sessao.ativa(14 * 60_000L))
        assertFalse(sessao.ativa(15 * 60_000L + 1))
        assertEquals(15, sessao.duracaoMin)
        assertEquals("15 min", Logic.rotuloDuracao(15))
        assertEquals("1 h", Logic.rotuloDuracao(60))
        assertEquals("4 h", Logic.rotuloDuracao(240))
    }

    @Test
    fun estenderReduzirEEncerrar() {
        val sessao = Logic.Sessao()
        sessao.definirDuracao(15, 0)
        // Estende: novo prazo conta de agora.
        sessao.definirDuracao(120, 10 * 60_000L)
        assertTrue(sessao.ativa(100 * 60_000L))
        // Reduz: vence antes do prazo anterior.
        sessao.definirDuracao(15, 10 * 60_000L)
        assertFalse(sessao.ativa(26 * 60_000L))
        // Encerra na hora.
        sessao.definirDuracao(60, 0)
        sessao.fechar()
        assertFalse(sessao.ativa(0))
        assertFalse(sessao.semPrazo)
    }

    @Test
    fun ateEuDesligarNaoExpira() {
        val sessao = Logic.Sessao()
        sessao.definirDuracao(Logic.SESSAO_SEM_PRAZO, 0)
        assertTrue(sessao.semPrazo)
        assertTrue(sessao.ativa(365L * 24 * 60 * 60_000L))
        assertEquals(-1L, sessao.restanteMs(0))
        assertEquals("ate eu desligar", Logic.rotuloDuracao(Logic.SESSAO_SEM_PRAZO))
        sessao.fechar()
        assertFalse(sessao.ativa(0))
    }

    @Test
    fun tempoLivreExatoSemValoresPreDefinidos() {
        val sessao = Logic.Sessao()
        sessao.definirDuracao(7, 0)
        assertTrue(sessao.ativa(6 * 60_000L))
        assertFalse(sessao.ativa(7 * 60_000L + 1))
        sessao.definirDuracao(83, 0) // 1 h 23 min
        assertTrue(sessao.ativa(82 * 60_000L))
        assertFalse(sessao.ativa(83 * 60_000L + 1))
        assertEquals("7 min", Logic.rotuloDuracao(7))
        assertEquals("1 h 23 min", Logic.rotuloDuracao(83))
    }

    @Test
    fun tempoInvalidoRecusado() {
        assertFalse(Logic.duracaoValida(0))
        assertFalse(Logic.duracaoValida(-5))
        assertFalse(Logic.duracaoValida(Logic.SESSAO_MAX_MIN + 1))
        assertTrue(Logic.duracaoValida(1))
        assertTrue(Logic.duracaoValida(Logic.SESSAO_MAX_MIN))
    }

    @Test
    fun estenderSomaAoQueResta() {
        val sessao = Logic.Sessao()
        sessao.definirDuracao(10, 0)
        sessao.estender(5, 8 * 60_000L) // restavam 2, vira 7 a partir de agora
        assertTrue(sessao.ativa(14 * 60_000L))
        assertFalse(sessao.ativa(15 * 60_000L + 1))
    }
}
