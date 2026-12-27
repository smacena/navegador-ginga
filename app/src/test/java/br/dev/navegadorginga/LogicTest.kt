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
            "exemplo.com/login",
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
}
