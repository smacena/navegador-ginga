package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Incremento 0.3.3: toque em janela incorporada (episodio Epic),
 * interruptor por sessao, desfechos de confirmacao sempre em JSON
 * e sinalizacao de iframes na leitura. Logica pura; o despacho no
 * WebView e a UI sao conferidos por inspecao/compilacao.
 */
class ToqueTest {

    // -------------------------------------------------- coordenadas

    @Test
    fun coordenadaForaDeZeroMilERecusada() {
        assertFalse(Logic.coordenadaToqueValida(-1.0, 500.0))
        assertFalse(Logic.coordenadaToqueValida(500.0, -0.1))
        assertFalse(Logic.coordenadaToqueValida(1000.1, 500.0))
        assertFalse(Logic.coordenadaToqueValida(500.0, 1001.0))
        assertFalse(Logic.coordenadaToqueValida(Double.NaN, 500.0))
        assertFalse(Logic.coordenadaToqueValida(500.0, Double.POSITIVE_INFINITY))
        assertFalse(Logic.coordenadaToqueValida(Double.NEGATIVE_INFINITY, 0.0))
    }

    @Test
    fun coordenadaNasBordasEValida() {
        assertTrue(Logic.coordenadaToqueValida(0.0, 0.0))
        assertTrue(Logic.coordenadaToqueValida(1000.0, 1000.0))
        assertTrue(Logic.coordenadaToqueValida(500.5, 499.5))
    }

    @Test
    fun pixelDoToqueNuncaSaiDoWebView() {
        // 0 -> primeiro pixel, 1000 -> ultimo pixel, nunca fora:
        // barra/menu/ferramentas nativas ficam fora do alcance.
        assertEquals(0f, Logic.toqueParaPixel(0.0, 1080), 0.001f)
        assertEquals(1079f, Logic.toqueParaPixel(1000.0, 1080), 0.001f)
        assertEquals(539.5f, Logic.toqueParaPixel(500.0, 1080), 0.001f)
        for (tamanho in listOf(1, 2, 100, 1080, 2400)) {
            var n = 0.0
            while (n <= 1000.0) {
                val px = Logic.toqueParaPixel(n, tamanho)
                assertTrue("px=$px tamanho=$tamanho", px >= 0f && px <= tamanho - 1f)
                n += 37.0
            }
        }
        // Mesmo com entrada absurda (defesa em profundidade), clampa.
        assertEquals(1079f, Logic.toqueParaPixel(5000.0, 1080), 0.001f)
        assertEquals(0f, Logic.toqueParaPixel(-50.0, 1080), 0.001f)
        assertEquals(0f, Logic.toqueParaPixel(500.0, 0), 0.001f)
    }

    // ------------------------------------------------------ decisao

    @Test
    fun interruptorDesligadoExigeConfirmacao() {
        assertEquals(
            Logic.DecisaoToque.CONFIRMAR,
            Logic.decidirToque(
                sessaoValida = true, interruptorLigado = false, x = 500.0, y = 500.0,
            ),
        )
    }

    @Test
    fun interruptorLigadoExecutaSemConfirmarCadaUm() {
        assertEquals(
            Logic.DecisaoToque.EXECUTAR,
            Logic.decidirToque(
                sessaoValida = true, interruptorLigado = true, x = 500.0, y = 500.0,
            ),
        )
    }

    @Test
    fun sessaoVencidaRecusaMesmoComInterruptorLigado() {
        assertEquals(
            Logic.DecisaoToque.RECUSAR_SESSAO,
            Logic.decidirToque(
                sessaoValida = false, interruptorLigado = true, x = 500.0, y = 500.0,
            ),
        )
        assertEquals(
            Logic.DecisaoToque.RECUSAR_COORDENADA,
            Logic.decidirToque(
                sessaoValida = true, interruptorLigado = true, x = 1001.0, y = 500.0,
            ),
        )
    }

    @Test
    fun tocarEComandoPermitidoEFerramentaManualContinuaFora() {
        assertTrue(Logic.comandoPermitido("tocar"))
        assertFalse(Logic.comandoPermitido("salvar_pdf"))
        assertFalse(Logic.comandoPermitido("scraping"))
    }

    // ------------------------------------------- interruptor sessao

    @Test
    fun interruptorNasceDesligadoENaoLigaSemSessao() {
        val sessao = Logic.Sessao()
        assertFalse(sessao.toquesIncorporadosPermitidos)
        assertFalse(sessao.definirToquesIncorporados(true, agoraMs = 1_000))
        assertFalse(sessao.toquesIncorporadosPermitidos)
    }

    @Test
    fun interruptorLigaNaSessaoEFecharReseta() {
        val sessao = Logic.Sessao()
        sessao.definirDuracao(30, agoraMs = 1_000)
        assertTrue(sessao.definirToquesIncorporados(true, agoraMs = 2_000))
        assertTrue(sessao.toquesIncorporadosPermitidos)
        // Trocar/estender o tempo na mesma sessao mantem a escolha.
        sessao.definirDuracao(60, agoraMs = 3_000)
        assertTrue(sessao.toquesIncorporadosPermitidos)
        sessao.estender(10, agoraMs = 4_000)
        assertTrue(sessao.toquesIncorporadosPermitidos)
        // Fechar reseta; sessao nova comeca desligada.
        sessao.fechar()
        assertFalse(sessao.toquesIncorporadosPermitidos)
        sessao.definirDuracao(30, agoraMs = 5_000)
        assertFalse(sessao.toquesIncorporadosPermitidos)
    }

    @Test
    fun sessaoVencidaResetaInterruptorNaProxima() {
        val sessao = Logic.Sessao()
        sessao.definirDuracao(1, agoraMs = 0) // vence em 60_000
        assertTrue(sessao.definirToquesIncorporados(true, agoraMs = 1_000))
        assertFalse(sessao.ativa(61_000))
        // Venceu: nao da para ligar, e a proxima sessao nasce desligada.
        assertFalse(sessao.definirToquesIncorporados(true, agoraMs = 61_000))
        sessao.definirDuracao(30, agoraMs = 62_000)
        assertTrue(sessao.ativa(62_000))
        assertFalse(sessao.toquesIncorporadosPermitidos)
    }

    // ---------------------------------------------- confirmacao JSON

    @Test
    fun desfechosDeConfirmacaoViramErroJsonLegivel() {
        assertNull(Logic.erroConfirmacao(Logic.ResultadoConfirmacao.APROVADO, "x"))
        val negado = Logic.erroConfirmacao(
            Logic.ResultadoConfirmacao.NEGADO, "toque negado na tela",
        )!!
        assertEquals("toque negado na tela", negado.first)
        assertEquals("confirmacao_negada", negado.second)
        val fila = Logic.erroConfirmacao(Logic.ResultadoConfirmacao.FILA_CHEIA, "x")!!
        assertEquals("fila_confirmacao_cheia", fila.second)
        val prazo = Logic.erroConfirmacao(
            Logic.ResultadoConfirmacao.PRAZO_ESGOTADO, "x",
        )!!
        assertEquals("aguardando_confirmacao", prazo.second)
        assertTrue(prazo.first.contains("nada foi executado"))
        val sessao = Logic.erroConfirmacao(
            Logic.ResultadoConfirmacao.SESSAO_ENCERRADA, "x",
        )!!
        assertEquals("sessao_encerrada", sessao.second)
    }

    @Test
    fun esperaDaConfirmacaoEBoundedPeloDeadline() {
        // Deadline folgado: teto de 60 s.
        assertEquals(60_000L, Logic.esperaConfirmacaoMs(1_000_000, 0))
        // Deadline perto: deadline menos margem de resposta.
        assertEquals(15_000L, Logic.esperaConfirmacaoMs(20_000, 0))
        // Deadline estourado ou dentro da margem: nao pergunta.
        assertEquals(0L, Logic.esperaConfirmacaoMs(4_000, 0))
        assertEquals(0L, Logic.esperaConfirmacaoMs(0, 10_000))
    }

    @Test
    fun corpoDeErroESempreJsonComEscape() {
        assertEquals(
            """{"ok":false,"erro":"falha interna"}""",
            Logic.corpoErroJson("falha interna"),
        )
        assertEquals(
            """{"ok":false,"erro":"fila cheia","erro_tipo":"fila_cheia"}""",
            Logic.corpoErroJson("fila cheia", "fila_cheia"),
        )
        val escapado = Logic.corpoErroJson("aspas \" e quebra\n e barra\\")
        assertEquals(
            """{"ok":false,"erro":"aspas \" e quebra\n e barra\\"}""",
            escapado,
        )
        assertTrue(Logic.corpoErroJson("controle\u0001").contains("\\u0001"))
    }

    // ------------------------------------------- janelas incorporadas

    @Test
    fun leituraSinalizaJanelaIncorporadaComDica() {
        assertNull(Logic.dicaJanelasIncorporadas(0, 0))
        val dica = Logic.dicaJanelasIncorporadas(1, 1)!!
        assertTrue(dica.contains("1 janela(s) incorporada(s)"))
        assertTrue(dica.contains("outra origem"))
        assertTrue(dica.contains("captura"))
        assertTrue(dica.contains("tocar"))
        // Mesma origem tambem nao entra na leitura: sinaliza igual.
        val mesma = Logic.dicaJanelasIncorporadas(2, 0)!!
        assertTrue(mesma.contains("2 janela(s)"))
        assertFalse(mesma.contains("outra origem"))
    }

    @Test
    fun contagemDeJanelasESaneada() {
        assertEquals(0, Logic.limitarContagemJanelas(-3))
        assertEquals(10_000, Logic.limitarContagemJanelas(999_999))
        assertEquals(3, Logic.limitarContagemJanelas(3))
        // Outra origem maior que visiveis nao infla a dica.
        val dica = Logic.dicaJanelasIncorporadas(1, 50)!!
        assertTrue(dica.contains("(1 sem acesso ao conteudo"))
    }
}
