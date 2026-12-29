package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Correcao pos-auditoria da 0.3.3: rechecagem da autorizacao do
 * toque no despacho, recusa com dialogo/pausada/teclado, espera
 * pos-acao sem cruzar o deadline, vagas por geracao de sessao,
 * marcador fiel nas bordas e dica honesta de janelas
 * incorporadas (sem_acesso, modo rapido, contagem truncada).
 * Logica pura; despacho no WebView e servidor sao conferidos
 * por compilacao e harness de integracao.
 */
class Correcao033Test {

    // ------------------------------------------ autorizacao toque

    @Test
    fun autorizacaoValeComConfirmacaoOuInterruptor() {
        assertTrue(
            Logic.autorizacaoToqueAindaVale(
                sessaoValida = true, confirmadoNaTela = true,
                interruptorLigado = false, mesmaPagina = true,
            )
        )
        assertTrue(
            Logic.autorizacaoToqueAindaVale(
                sessaoValida = true, confirmadoNaTela = false,
                interruptorLigado = true, mesmaPagina = true,
            )
        )
    }

    @Test
    fun autorizacaoCaiSeSessaoPaginaOuBaseCair() {
        // Sessao fechou/trocou entre a decisao e o despacho/UP.
        assertFalse(
            Logic.autorizacaoToqueAindaVale(
                sessaoValida = false, confirmadoNaTela = true,
                interruptorLigado = true, mesmaPagina = true,
            )
        )
        // Pagina navegou: host/URL do toque nao e mais o aprovado.
        assertFalse(
            Logic.autorizacaoToqueAindaVale(
                sessaoValida = true, confirmadoNaTela = true,
                interruptorLigado = true, mesmaPagina = false,
            )
        )
        // Interruptor desligado no meio e sem confirmacao deste
        // toque: nao executa.
        assertFalse(
            Logic.autorizacaoToqueAindaVale(
                sessaoValida = true, confirmadoNaTela = false,
                interruptorLigado = false, mesmaPagina = true,
            )
        )
    }

    // ---------------------------------------------------- recusas

    @Test
    fun recusaToqueComDialogoPausadaTecladoTelaCheia() {
        assertNull(
            Logic.recusaToque(
                dialogoAberto = false, activityPausada = false,
                pontoSobTeclado = false, telaCheia = false,
            )
        )
        assertEquals(
            "dialogo_aberto",
            Logic.recusaToque(true, false, false, false)!!.erroTipo,
        )
        assertEquals(
            "activity_pausada",
            Logic.recusaToque(false, true, false, false)!!.erroTipo,
        )
        assertEquals(
            "teclado_aberto",
            Logic.recusaToque(false, false, true, false)!!.erroTipo,
        )
        assertEquals(
            "tela_cheia",
            Logic.recusaToque(false, false, false, true)!!.erroTipo,
        )
    }

    @Test
    fun pontoSobTecladoSoNaFaixaDoTeclado() {
        // Janela 2400, teclado 800 (comeca em 1600), WebView
        // comeca em 200: ponto a 1500 do WebView = 1700 da
        // janela, sob o teclado; a 1000 = 1200, livre.
        assertTrue(Logic.pontoSobTeclado(1500f, 200, 2400, 800))
        assertFalse(Logic.pontoSobTeclado(1000f, 200, 2400, 800))
        // Sem teclado, nunca recusa.
        assertFalse(Logic.pontoSobTeclado(2200f, 200, 2400, 0))
        // Geometria ainda nao medida: nao recusa as cegas.
        assertFalse(Logic.pontoSobTeclado(2200f, 0, 0, 800))
    }

    // ----------------------------------------------------- prazos

    @Test
    fun esperaPosAcaoNaoCruzaDeadlineMenosMargem() {
        // Deadline folgado: vale o timeout pedido.
        assertEquals(
            5_000L,
            Logic.esperaAteDeadlineMs(5_000, 1_000_000, 0),
        )
        // Deadline em 20 s, margem de 5 s: espera no maximo 15 s,
        // mesmo pedindo 60 s — a resposta sai antes do watchdog.
        assertEquals(
            15_000L,
            Logic.esperaAteDeadlineMs(60_000, 20_000, 0),
        )
        // Deadline dentro da margem ou estourado: nao espera.
        assertEquals(0L, Logic.esperaAteDeadlineMs(5_000, 4_000, 0))
        assertEquals(0L, Logic.esperaAteDeadlineMs(5_000, 0, 10_000))
        // Sem deadline: timeout puro.
        assertEquals(
            5_000L,
            Logic.esperaAteDeadlineMs(5_000, Long.MAX_VALUE, 123),
        )
    }

    @Test
    fun deadlineUtilEstouradoConsideraMargem() {
        assertFalse(Logic.deadlineUtilEstourado(20_000, 0))
        assertFalse(Logic.deadlineUtilEstourado(20_000, 14_999))
        assertTrue(Logic.deadlineUtilEstourado(20_000, 15_000))
        assertFalse(Logic.deadlineUtilEstourado(Long.MAX_VALUE, 999_999))
    }

    // ----------------------------------------------------- marcador

    @Test
    fun marcadorComCentroFielNasBordas() {
        // Anel de 44: centro no ponto, margem negativa na borda
        // em vez de empurrar o anel para dentro.
        assertEquals(-22, Logic.margemMarcadorToque(0f, 44))
        assertEquals(478, Logic.margemMarcadorToque(500f, 44))
        assertEquals(1057, Logic.margemMarcadorToque(1079f, 44))
    }

    // ------------------------------------------- vagas por geracao

    @Test
    fun vagasDaSessaoAnteriorNaoBloqueiamSessaoNova() {
        val vagas = Logic.LimitadorConexoes()
        // Sessao antiga lotada (4 vagas, 2 por IP).
        assertTrue(vagas.adquirir("100.64.0.1", geracao = 1))
        assertTrue(vagas.adquirir("100.64.0.1", geracao = 1))
        assertTrue(vagas.adquirir("100.64.0.2", geracao = 1))
        assertTrue(vagas.adquirir("100.64.0.2", geracao = 1))
        assertFalse(vagas.adquirir("100.64.0.3", geracao = 1))
        // Sessao nova abre sem 503 indevido, mesmo com a antiga
        // ainda terminando de entregar os JSONs dela.
        assertTrue(vagas.adquirir("100.64.0.1", geracao = 2))
        assertTrue(vagas.adquirir("100.64.0.1", geracao = 2))
        // Teto por IP vale dentro da geracao nova.
        assertFalse(vagas.adquirir("100.64.0.1", geracao = 2))
        // Liberar a antiga nao mexe na nova.
        vagas.liberar("100.64.0.1", geracao = 1)
        assertTrue(vagas.adquirir("100.64.0.3", geracao = 1))
        assertFalse(vagas.adquirir("100.64.0.1", geracao = 2))
    }

    @Test
    fun vagasTemTetoGlobalContraReaberturasSeguidas() {
        val vagas = Logic.LimitadorConexoes()
        var geracao = 1L
        var adquiridas = 0
        // Fechar e reabrir sem liberar: o teto global (8) para.
        while (geracao <= 10) {
            if (vagas.adquirir("100.64.0.$geracao", geracao)) adquiridas++
            if (vagas.adquirir("100.64.1.$geracao", geracao)) adquiridas++
            geracao++
        }
        assertEquals(8, adquiridas)
        // Liberar devolve vaga de verdade.
        vagas.liberar("100.64.0.1", geracao = 1)
        assertTrue(vagas.adquirir("100.64.0.9", geracao = 11))
        // Liberar o que nao existe nao infla vaga.
        vagas.liberar("100.64.9.9", geracao = 99)
        assertFalse(vagas.adquirir("100.64.0.10", geracao = 12))
    }

    // -------------------------------------- janelas incorporadas

    @Test
    fun dicaJanelasHonestaSemAcesso() {
        val dica = Logic.dicaJanelasIncorporadas(2, 1)!!
        assertTrue(dica.contains("sem acesso ao conteudo"))
        assertTrue(dica.contains("outra origem ou janela isolada"))
        assertTrue(dica.contains("captura"))
        assertTrue(dica.contains("tocar"))
    }

    @Test
    fun dicaModoRapidoNaoMandaTocarForaDaTela() {
        val dica = Logic.dicaJanelasIncorporadas(
            1, 1, modoRapido = true,
        )!!
        assertTrue(dica.contains("fora da tela"))
        assertTrue(dica.contains("aba visivel"))
        assertTrue(dica.contains("Abra a pagina na aba visivel"))
    }

    @Test
    fun dicaSinalizaContagemTruncada() {
        val dica = Logic.dicaJanelasIncorporadas(
            3, 0, contagemTruncada = true,
        )!!
        assertTrue(dica.contains("teto de varredura"))
        // Zero visiveis com contagem truncada tambem gera dica
        // (segunda correcao): pode haver janela alem do teto.
        assertTrue(
            Logic.dicaJanelasIncorporadas(0, 0, contagemTruncada = true)!!
                .contains("teto de varredura")
        )
    }
}
