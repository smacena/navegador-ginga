package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Incremento 0.3.5: arrastar dentro da janela incorporada
 * (episodio Epic 29/12/2026, botao abaixo da area visivel),
 * clique sensivel liberado pelo interruptor da sessao (submit
 * continua confirmando sempre) e diagnostico local (checklist
 * + IP 100.x da tailnet). Logica pura; despacho no WebView,
 * servico em primeiro plano e notificacao sao conferidos por
 * inspecao/compilacao — so o aparelho prova.
 */
class Incremento035Test {

    // ----------------------------------------------------- arrastar

    @Test
    fun arrastarEComandoPermitidoEFerramentaManualContinuaFora() {
        assertTrue(Logic.comandoPermitido("arrastar"))
        assertFalse(Logic.comandoPermitido("salvar_pdf"))
        assertFalse(Logic.comandoPermitido("scraping"))
        assertFalse(Logic.comandoPermitido("encerrar_sessao"))
    }

    @Test
    fun arrastarInterruptorDesligadoExigeConfirmacao() {
        assertEquals(
            Logic.DecisaoArrastar.CONFIRMAR,
            Logic.decidirArrastar(
                sessaoValida = true, interruptorLigado = false,
                x1 = 500.0, y1 = 800.0, x2 = 500.0, y2 = 300.0,
                duracaoMs = 350,
            ),
        )
    }

    @Test
    fun arrastarInterruptorLigadoExecutaSemConfirmarCadaUm() {
        assertEquals(
            Logic.DecisaoArrastar.EXECUTAR,
            Logic.decidirArrastar(
                sessaoValida = true, interruptorLigado = true,
                x1 = 500.0, y1 = 800.0, x2 = 500.0, y2 = 300.0,
                duracaoMs = 350,
            ),
        )
    }

    @Test
    fun arrastarSessaoVencidaRecusaMesmoComInterruptorLigado() {
        assertEquals(
            Logic.DecisaoArrastar.RECUSAR_SESSAO,
            Logic.decidirArrastar(
                sessaoValida = false, interruptorLigado = true,
                x1 = 500.0, y1 = 800.0, x2 = 500.0, y2 = 300.0,
                duracaoMs = 350,
            ),
        )
    }

    @Test
    fun arrastarCoordenadaForaRecusa() {
        for ((x1, y1, x2, y2) in listOf(
            listOf(-1.0, 500.0, 500.0, 300.0),
            listOf(500.0, 500.0, 1000.1, 300.0),
            listOf(500.0, Double.NaN, 500.0, 300.0),
            listOf(500.0, 500.0, 500.0, Double.POSITIVE_INFINITY),
        )) {
            assertEquals(
                Logic.DecisaoArrastar.RECUSAR_COORDENADA,
                Logic.decidirArrastar(
                    sessaoValida = true, interruptorLigado = true,
                    x1 = x1, y1 = y1, x2 = x2, y2 = y2, duracaoMs = 350,
                ),
            )
        }
        // Bordas sao validas: 0 e 1000 caem no primeiro/ultimo
        // pixel do WebView, nunca na interface nativa.
        assertEquals(
            Logic.DecisaoArrastar.EXECUTAR,
            Logic.decidirArrastar(
                sessaoValida = true, interruptorLigado = true,
                x1 = 0.0, y1 = 1000.0, x2 = 1000.0, y2 = 0.0,
                duracaoMs = 350,
            ),
        )
    }

    @Test
    fun arrastarInicioIgualAoFimRecusa() {
        // Seria pressao longa disfarcada; para isso existe tocar.
        assertEquals(
            Logic.DecisaoArrastar.RECUSAR_COORDENADA,
            Logic.decidirArrastar(
                sessaoValida = true, interruptorLigado = true,
                x1 = 500.0, y1 = 500.0, x2 = 500.0, y2 = 500.0,
                duracaoMs = 350,
            ),
        )
        assertEquals(
            Logic.DecisaoArrastar.RECUSAR_COORDENADA,
            Logic.decidirArrastar(
                sessaoValida = true, interruptorLigado = true,
                x1 = 500.0, y1 = 500.0, x2 = 500.4, y2 = 500.4,
                duracaoMs = 350,
            ),
        )
    }

    @Test
    fun arrastarDuracaoBounded() {
        assertTrue(Logic.duracaoArrastarValida(100))
        assertTrue(Logic.duracaoArrastarValida(350))
        assertTrue(Logic.duracaoArrastarValida(2_000))
        assertFalse(Logic.duracaoArrastarValida(99))
        assertFalse(Logic.duracaoArrastarValida(2_001))
        assertFalse(Logic.duracaoArrastarValida(0))
        assertFalse(Logic.duracaoArrastarValida(-350))
        assertEquals(
            Logic.DecisaoArrastar.RECUSAR_DURACAO,
            Logic.decidirArrastar(
                sessaoValida = true, interruptorLigado = true,
                x1 = 500.0, y1 = 800.0, x2 = 500.0, y2 = 300.0,
                duracaoMs = 60_000,
            ),
        )
    }

    @Test
    fun passosDoArrastarInterpolamSemSairDaPagina() {
        val passos = Logic.passosArrastar(100.0, 900.0, 900.0, 100.0, 350)
        assertTrue(passos.isNotEmpty())
        // Ultimo passo e o fim exato, no atraso da duracao.
        assertEquals(350L, passos.last().atrasoMs)
        assertEquals(900.0, passos.last().x, 0.001)
        assertEquals(100.0, passos.last().y, 0.001)
        // Atrasos crescem e nenhum ponto sai de 0..1000: o gesto
        // nao alcanca barra/menu/ferramentas nativas.
        var atrasoAnterior = 0L
        for (passo in passos) {
            assertTrue(passo.atrasoMs > atrasoAnterior)
            atrasoAnterior = passo.atrasoMs
            assertTrue(passo.x in 0.0..1000.0 && passo.y in 0.0..1000.0)
            // E o pixel continua clampado dentro do WebView.
            val px = Logic.toqueParaPixel(passo.x, 1080)
            val py = Logic.toqueParaPixel(passo.y, 2400)
            assertTrue(px in 0f..1079f && py in 0f..2399f)
        }
        // Duracao maxima nao inunda o WebView de eventos.
        assertTrue(Logic.passosArrastar(0.0, 0.0, 1000.0, 1000.0, 2_000).size <= 125)
        // Duracao minima ainda tem passos de verdade.
        assertTrue(Logic.passosArrastar(0.0, 1000.0, 0.0, 0.0, 100).size >= 2)
    }

    @Test
    fun arrastarInteiroTemQueCaberNoPrazoDoComando() {
        // Deadline folgado: cabe. Sem deadline: cabe.
        assertTrue(Logic.arrastarCabeNoPrazo(350, 1_000_000, 0))
        assertTrue(Logic.arrastarCabeNoPrazo(2_000, Long.MAX_VALUE, 0))
        // Gesto + margem de resposta estoura o deadline: nao comeca.
        assertFalse(Logic.arrastarCabeNoPrazo(2_000, 6_000, 0))
        assertFalse(Logic.arrastarCabeNoPrazo(350, 5_000, 0))
        assertTrue(Logic.arrastarCabeNoPrazo(350, 5_350, 0))
    }

    // ------------------------------------------- clique sensivel

    @Test
    fun cliqueSensivelComInterruptorNaoConfirma() {
        // Obter/Adicionar/Aceito dentro da pagina, sessao +
        // interruptor ligados: anda sozinho.
        assertFalse(
            Logic.cliquePrecisaConfirmacao(
                sensivel = true, ehSubmitFormulario = false,
                interruptorLigado = true,
            )
        )
        assertTrue(Logic.cliqueSensivel("Obter"))
        assertTrue(Logic.cliqueSensivel("Adicionar a biblioteca"))
    }

    @Test
    fun cliqueSensivelSemInterruptorConfirma() {
        assertTrue(
            Logic.cliquePrecisaConfirmacao(
                sensivel = true, ehSubmitFormulario = false,
                interruptorLigado = false,
            )
        )
    }

    @Test
    fun submitConfirmaSempreMesmoComInterruptor() {
        // Enviar formulario disfarcado de clique nao e liberado.
        assertTrue(
            Logic.cliquePrecisaConfirmacao(
                sensivel = true, ehSubmitFormulario = true,
                interruptorLigado = true,
            )
        )
        // Submit de rotulo inocente tambem confirma sempre.
        assertTrue(
            Logic.cliquePrecisaConfirmacao(
                sensivel = false, ehSubmitFormulario = true,
                interruptorLigado = true,
            )
        )
        assertTrue(
            Logic.cliquePrecisaConfirmacao(
                sensivel = false, ehSubmitFormulario = true,
                interruptorLigado = false,
            )
        )
    }

    @Test
    fun cliqueNaoSensivelNuncaConfirmou() {
        assertFalse(
            Logic.cliquePrecisaConfirmacao(
                sensivel = false, ehSubmitFormulario = false,
                interruptorLigado = false,
            )
        )
        assertFalse(
            Logic.cliquePrecisaConfirmacao(
                sensivel = false, ehSubmitFormulario = false,
                interruptorLigado = true,
            )
        )
    }

    // --------------------------------------------- diagnostico

    @Test
    fun ipTailnetV4ReconheceSoAFaixa100() {
        assertTrue(Logic.temIpTailnetV4(listOf("192.168.0.10", "100.101.2.3")))
        assertTrue(Logic.temIpTailnetV4(listOf("100.64.0.1")))
        assertTrue(Logic.temIpTailnetV4(listOf("100.127.255.254")))
        assertFalse(Logic.temIpTailnetV4(listOf("100.128.0.1")))
        assertFalse(Logic.temIpTailnetV4(listOf("100.63.0.1")))
        assertFalse(Logic.temIpTailnetV4(listOf("192.168.0.10", "10.0.0.2")))
        assertFalse(Logic.temIpTailnetV4(emptyList()))
        // IPv6 da tailnet nao conta para este sinal (o guia usa
        // o 100.x que o Tailscale atribui no Android).
        assertFalse(Logic.temIpTailnetV4(listOf("fd7a:115c:a1e0::1")))
        assertEquals(
            "100.101.2.3",
            Logic.ipTailnetV4(listOf("192.168.0.10", "100.101.2.3")),
        )
        assertNull(Logic.ipTailnetV4(listOf("192.168.0.10")))
    }

    @Test
    fun checklistSessaoFechadaETailscaleDesligado() {
        val itens = Logic.checklistControle(
            sessaoAberta = false, semPrazo = false, restanteMs = 0,
            interruptorLigado = false,
            ipTailnetPresente = false, ipTailnetTexto = null,
            servicoAtivo = false,
            estadoNotificacao = Logic.EstadoNotificacao.SEM_PERMISSAO,
        )
        assertEquals(5, itens.size)
        assertEquals(false, itens[0].ok)
        assertTrue(itens[0].detalhe.contains("fechada"))
        assertEquals(false, itens[1].ok)
        assertEquals(false, itens[2].ok)
        assertTrue(itens[2].detalhe.contains("parece desligado"))
        assertEquals(false, itens[3].ok)
        assertEquals(false, itens[4].ok)
        assertTrue(itens[4].detalhe.contains("Apps ativos"))
    }

    @Test
    fun checklistSessaoAbertaDelegando() {
        val itens = Logic.checklistControle(
            sessaoAberta = true, semPrazo = false,
            restanteMs = 29 * 60_000L + 30_000L,
            interruptorLigado = true,
            ipTailnetPresente = true, ipTailnetTexto = "100.101.2.3",
            servicoAtivo = true,
            estadoNotificacao = Logic.EstadoNotificacao.VISIVEL,
        )
        assertEquals(true, itens[0].ok)
        assertTrue(itens[0].detalhe.contains("29:30"))
        assertEquals(true, itens[1].ok)
        assertEquals(true, itens[2].ok)
        assertTrue(itens[2].detalhe.contains("100.101.2.3"))
        // Presenca da interface nao vira promessa de alcance.
        assertTrue(itens[2].detalhe.contains("nao prova"))
        assertEquals(true, itens[3].ok)
        assertEquals(true, itens[4].ok)
    }

    @Test
    fun checklistSemPrazoEIncertezaHonesta() {
        val itens = Logic.checklistControle(
            sessaoAberta = true, semPrazo = true, restanteMs = -1,
            interruptorLigado = false,
            ipTailnetPresente = null, ipTailnetTexto = null,
            servicoAtivo = false,
            estadoNotificacao = Logic.EstadoNotificacao.DESCONHECIDO,
        )
        assertTrue(itens[0].detalhe.contains("sem prazo"))
        // Nao deu para enumerar: null, nao afirma desligado.
        assertNull(itens[2].ok)
        assertFalse(itens[2].detalhe.contains("parece desligado"))
        // Sessao aberta sem servico e sinalizado como falta.
        assertEquals(false, itens[3].ok)
        assertTrue(itens[3].detalhe.contains("sem servico"))
        assertNull(itens[4].ok)
    }

    @Test
    fun formatarRestanteSemNoventaMinutos() {
        assertEquals("00:00", Logic.formatarRestanteSegundos(0))
        assertEquals("29:30", Logic.formatarRestanteSegundos(29 * 60 + 30))
        assertEquals("1:00:00", Logic.formatarRestanteSegundos(3600))
        assertEquals("2:03:04", Logic.formatarRestanteSegundos(2 * 3600 + 3 * 60 + 4))
        assertEquals("00:00", Logic.formatarRestanteSegundos(-5))
    }
}
