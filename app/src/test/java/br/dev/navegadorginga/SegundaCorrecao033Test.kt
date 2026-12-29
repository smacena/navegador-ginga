package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Segunda correcao pos-re-auditoria da 0.3.3: efeito postado na
 * UI thread sem orfao (cancelamento/sessao/prazo rechecados
 * dentro do runnable), tetos do saneamento da leitura contra
 * pagina hostil que adultera a propria serializacao e dica de
 * janela incorporada com contagem truncada e zero visiveis.
 * Logica pura; servidor e WebView sao conferidos por compilacao
 * e harness de integracao.
 */
class SegundaCorrecao033Test {

    // ------------------------------------------ efeito sem orfao

    @Test
    fun efeitoExecutaComSessaoVivaEPrazoFolgado() {
        assertNull(
            Logic.recusaEfeito(
                cancelado = false, sessaoValida = true,
                deadlineMs = 1_000_000, agoraMs = 0,
            )
        )
    }

    @Test
    fun efeitoCanceladoNaoExecutaDepoisDaFalha() {
        // Espera estourou e a falha ja foi respondida: o runnable
        // atrasado nao submete clique/digitacao/envio/loadUrl.
        assertEquals(
            Logic.RecusaEfeito.CANCELADO,
            Logic.recusaEfeito(
                cancelado = true, sessaoValida = true,
                deadlineMs = 1_000_000, agoraMs = 0,
            ),
        )
    }

    @Test
    fun efeitoComSessaoEncerradaNaoExecuta() {
        assertEquals(
            Logic.RecusaEfeito.SESSAO_ENCERRADA,
            Logic.recusaEfeito(
                cancelado = false, sessaoValida = false,
                deadlineMs = 1_000_000, agoraMs = 0,
            ),
        )
    }

    @Test
    fun efeitoAposPrazoUtilNaoExecuta() {
        // Deadline em 20 s, margem de 5 s: aos 15 s o efeito ja
        // nao comeca (responder 504 de acao executada convidaria
        // o cliente a repetir e duplicar).
        assertNull(
            Logic.recusaEfeito(
                cancelado = false, sessaoValida = true,
                deadlineMs = 20_000, agoraMs = 14_999,
            )
        )
        assertEquals(
            Logic.RecusaEfeito.PRAZO_ESGOTADO,
            Logic.recusaEfeito(
                cancelado = false, sessaoValida = true,
                deadlineMs = 20_000, agoraMs = 15_000,
            ),
        )
    }

    @Test
    fun esperaDoEfeitoNaoCruzaDeadline() {
        // A espera do avaliarJs/postagem usa o mesmo teto: 15 s
        // pedidos com deadline em 8 s esperam so 3 s.
        assertEquals(
            3_000L,
            Logic.esperaAteDeadlineMs(15_000, 8_000, 0),
        )
        assertEquals(0L, Logic.esperaAteDeadlineMs(15_000, 5_000, 0))
    }

    // ------------------------------------- tetos da leitura

    @Test
    fun textoDaPaginaTemTetoESinalizaTruncamento() {
        val (inteiro, truncouInteiro) =
            Logic.limitarTextoPagina("abc", 6_000)
        assertEquals("abc", inteiro)
        assertFalse(truncouInteiro)
        val (cortado, truncou) =
            Logic.limitarTextoPagina("x".repeat(50_000), 6_000)
        assertEquals(6_000, cortado.length)
        assertTrue(truncou)
    }

    @Test
    fun elementosDaPaginaTemTetoESinalizamTruncamento() {
        assertEquals(80, Logic.MAX_ELEMENTOS_PAGINA)
        assertFalse(Logic.elementosPaginaTruncados(80, false))
        assertFalse(Logic.elementosPaginaTruncados(3, false))
        // Pagina hostil devolveu mais que o teto do JS.
        assertTrue(Logic.elementosPaginaTruncados(81, false))
        assertTrue(Logic.elementosPaginaTruncados(5_000, false))
        // Ja truncado no JS continua sinalizado.
        assertTrue(Logic.elementosPaginaTruncados(10, true))
    }

    @Test
    fun respostaJsGiganteEhRecusadaPeloTamanhoAntesDeDesembrulhar() {
        // Prova da logica de recusa (nao so da constante): o
        // callback do evaluateJavascript confere valor.length com
        // esta funcao e so desembrulha se passar. Leitura legitima
        // (30 mil de texto + 80 elementos) fica muito abaixo.
        assertFalse(Logic.respostaJsGrandeDemais(null))
        assertFalse(Logic.respostaJsGrandeDemais(0))
        assertFalse(Logic.respostaJsGrandeDemais(40_000))
        assertFalse(
            Logic.respostaJsGrandeDemais(Logic.MAX_RESPOSTA_JS_CHARS)
        )
        assertTrue(
            Logic.respostaJsGrandeDemais(Logic.MAX_RESPOSTA_JS_CHARS + 1)
        )
        assertTrue(Logic.respostaJsGrandeDemais(50_000_000))
        // Teto proprio das ferramentas manuais tambem vale.
        assertFalse(Logic.respostaJsGrandeDemais(2_000_000, 4_500_000))
        assertTrue(Logic.respostaJsGrandeDemais(4_500_001, 4_500_000))
    }

    // ------------------------------- dica com contagem truncada

    @Test
    fun dicaComContagemTruncadaEZeroVisiveis() {
        // Nenhuma visivel ate o teto de varredura, mas pode haver
        // alem dele: a dica sai mesmo assim.
        val dica = Logic.dicaJanelasIncorporadas(
            0, 0, contagemTruncada = true,
        )
        assertNotNull(dica)
        assertTrue(dica!!.contains("teto de varredura"))
        assertTrue(dica.contains("captura"))
        assertTrue(dica.contains("tocar"))
    }

    @Test
    fun dicaTruncadaZeroVisiveisModoRapidoMandaAbrirNaVisivel() {
        val dica = Logic.dicaJanelasIncorporadas(
            0, 0, modoRapido = true, contagemTruncada = true,
        )
        assertNotNull(dica)
        assertTrue(dica!!.contains("aba visivel"))
        assertTrue(dica.contains("Abra a pagina na aba visivel"))
    }

    @Test
    fun semJanelaEContagemCompletaNaoTemDica() {
        assertNull(Logic.dicaJanelasIncorporadas(0, 0))
        assertNull(
            Logic.dicaJanelasIncorporadas(0, 0, modoRapido = true)
        )
    }
}
