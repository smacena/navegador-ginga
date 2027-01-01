package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Correcao 0.8.2 — a 0.8.1 instalada do zero no S22 fechava
 * ao abrir, sem explicacao. Sem logcat, a causa pontual nao
 * e deterministica daqui; o defeito eliminado e fechar em
 * silencio. Estes testes travam a logica pura do arranque:
 * falha saneada, texto legivel, contador de arranques
 * seguidos e modo seguro. O caminho Android (tela de erro,
 * WebView que nao nasce, hospedeiro isolado) so o aparelho
 * prova; a compilacao e o lint cobrem a fiacao.
 */
class Correcao082Test {

    // ------------------------- falha saneada

    @Test
    fun falhaGuardaEtapaTipoEDetalhe() {
        val falha = Logic.falhaArranque(
            Logic.EtapaArranque.WEBVIEW,
            "android.webkit.WebViewFactory\$MissingWebViewPackageException",
            "Failed to load WebView provider: No WebView installed",
        )
        assertEquals(Logic.EtapaArranque.WEBVIEW, falha.etapa)
        assertEquals(
            "WebViewFactory\$MissingWebViewPackageException",
            falha.tipoErro,
        )
        assertTrue(falha.detalhe.contains("No WebView installed"))
        assertTrue(falha.suspeitaWebView)
    }

    @Test
    fun falhaSemMensagemNaoQuebra() {
        val falha = Logic.falhaArranque(
            Logic.EtapaArranque.INTERFACE, null, null,
        )
        assertEquals("Erro", falha.tipoErro)
        assertEquals("", falha.detalhe)
        assertFalse(falha.suspeitaWebView)
    }

    @Test
    fun falhaNaoVazaCaminhoNemQuebraDeLinha() {
        val falha = Logic.falhaArranque(
            Logic.EtapaArranque.HOSPEDEIRO,
            "java.io.IOException",
            "abrir /data/user/0/br.dev.navegadorginga/files/x\n" +
                "segunda linha",
        )
        assertFalse(falha.detalhe.contains("/data/"))
        assertFalse(falha.detalhe.contains("\n"))
        assertTrue(falha.detalhe.contains("[caminho]"))
    }

    @Test
    fun falhaDetalheTemTeto() {
        val falha = Logic.falhaArranque(
            Logic.EtapaArranque.REGISTRO,
            "RuntimeException",
            "x".repeat(500),
        )
        assertTrue(falha.detalhe.length <= 200)
    }

    @Test
    fun suspeitaWebViewPorEtapaMesmoSemNome() {
        val falha = Logic.falhaArranque(
            Logic.EtapaArranque.WEBVIEW,
            "RuntimeException", "boom",
        )
        assertTrue(falha.suspeitaWebView)
    }

    @Test
    fun suspeitaWebViewPorDetalhe() {
        val falha = Logic.falhaArranque(
            Logic.EtapaArranque.INTERFACE,
            "RuntimeException", "webview provider morreu",
        )
        assertTrue(falha.suspeitaWebView)
    }

    // ------------------------- texto legivel

    @Test
    fun textoWebViewExplicaESugereSaida() {
        val falha = Logic.falhaArranque(
            Logic.EtapaArranque.WEBVIEW,
            "MissingWebViewPackageException", "sem provedor",
        )
        assertEquals(
            "O WebView do aparelho nao respondeu",
            Logic.tituloErroArranque(falha),
        )
        val texto = Logic.textoErroArranque(falha)
        assertTrue(texto.contains("criar a pagina (WebView)"))
        assertTrue(texto.contains("MissingWebViewPackageException"))
        assertTrue(texto.contains("Play Store"))
    }

    @Test
    fun textoGenericoGaranteQueNadaFoiApagado() {
        val falha = Logic.falhaArranque(
            Logic.EtapaArranque.HOSPEDEIRO,
            "IllegalStateException", "estado ruim",
        )
        assertEquals(
            "O navegador tropecou ao abrir",
            Logic.tituloErroArranque(falha),
        )
        val texto = Logic.textoErroArranque(falha)
        assertTrue(texto.contains("ligar as extensoes"))
        assertTrue(texto.contains("Nada foi apagado"))
    }

    // ------------------------- contador e modo seguro

    @Test
    fun instalacaoLimpaAbreNormal() {
        // Estado vazio: nenhum arranque falhado guardado.
        assertEquals(0, Logic.contadorArranqueValido(0))
        assertEquals(
            Logic.ModoArranque.NORMAL, Logic.modoArranque(0),
        )
        assertFalse(Logic.modoSeguroArranque(0))
        assertFalse(Logic.modoSeguroArranque(1))
    }

    @Test
    fun doisArranquesSeguidosLigamModoSeguro() {
        var contador = 0
        contador = Logic.proximoContadorArranque(contador)
        assertEquals(1, contador)
        assertEquals(
            Logic.ModoArranque.NORMAL, Logic.modoArranque(contador),
        )
        contador = Logic.proximoContadorArranque(contador)
        assertEquals(2, contador)
        assertEquals(
            Logic.ModoArranque.SEGURO, Logic.modoArranque(contador),
        )
        assertTrue(Logic.modoSeguroArranque(3))
    }

    @Test
    fun removerAbaSemSubstitutaDesfazAbrir() {
        // WebView nao nasceu: o id aberto some sem substituta,
        // inclusive ficando zero abas (tela de recuperacao).
        val abas = Logic.Abas()
        val id = abas.abrir()!!
        assertTrue(abas.remover(id))
        assertEquals(0, abas.quantidade)
        assertEquals(-1L, abas.ativaId)
        assertFalse(abas.remover(id))
        // E da para abrir de novo depois (tentar outra vez).
        val novo = abas.abrir()!!
        assertEquals(novo, abas.ativaId)
    }

    @Test
    fun removerAtivaEntreVariasPassaParaVizinha() {
        val abas = Logic.Abas()
        val primeira = abas.abrir()!!
        val segunda = abas.abrir()!!
        assertTrue(abas.remover(segunda))
        assertEquals(primeira, abas.ativaId)
        assertEquals(1, abas.quantidade)
    }

    @Test
    fun falhaNaoVazaTokenNemEmail() {
        val falha = Logic.falhaArranque(
            Logic.EtapaArranque.HOSPEDEIRO,
            "RuntimeException",
            "token=abc123 para sandro@exemplo.com",
        )
        assertFalse(falha.detalhe.contains("abc123"))
        assertFalse(falha.detalhe.contains("sandro@"))
    }

    @Test
    fun contadorCorrompidoVoltaAZero() {
        // Estado corrompido nao trava o app em modo seguro
        // para sempre nem estoura o contador.
        assertEquals(0, Logic.contadorArranqueValido(-5))
        assertEquals(100, Logic.contadorArranqueValido(10_000))
        assertEquals(1, Logic.proximoContadorArranque(-5))
        assertEquals(
            Logic.ModoArranque.SEGURO,
            Logic.modoArranque(Logic.contadorArranqueValido(10_000)),
        )
    }
}
