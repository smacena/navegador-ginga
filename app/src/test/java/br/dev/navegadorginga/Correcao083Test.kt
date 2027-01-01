package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Correcao 0.8.3 — a 0.8.2 fechava ao abrir no S22 e voltava
 * o dialogo do Android culpando o WebView, sem a tela de
 * recuperacao: a primeira WebView nascia dentro de
 * montarInterface(), antes de qualquer tela, e a morte era
 * nativa. Estes testes travam a logica pura do arranque
 * nativo primeiro: marca de morte manda na decisao (uma
 * morte basta), diagnostico do provedor saneado e guia de
 * conserto completo. A fiacao Android (casca, commit da
 * marca, hospedeiro adiado) a compilacao cobre; o aparelho
 * prova o resto.
 */
class Correcao083Test {

    @Test
    fun arranqueLimpoCriaAposCasca() {
        assertEquals(
            Logic.DecisaoArranqueWebView.CRIAR_APOS_CASCA,
            Logic.decisaoArranqueWebView(
                marcaMorteCriacao = false, falhasSeguidas = 0,
            ),
        )
        assertEquals(
            Logic.DecisaoArranqueWebView.CRIAR_APOS_CASCA,
            Logic.decisaoArranqueWebView(
                marcaMorteCriacao = false, falhasSeguidas = 1,
            ),
        )
    }

    @Test
    fun marcaDeMorteUmaVezBasta() {
        // Sem esperar fechar tres vezes: marca presente com
        // contador zerado ja abre na recuperacao.
        assertEquals(
            Logic.DecisaoArranqueWebView.RECUPERACAO_MARCA_MORTE,
            Logic.decisaoArranqueWebView(
                marcaMorteCriacao = true, falhasSeguidas = 0,
            ),
        )
    }

    @Test
    fun marcaDeMorteVenceContador() {
        assertEquals(
            Logic.DecisaoArranqueWebView.RECUPERACAO_MARCA_MORTE,
            Logic.decisaoArranqueWebView(
                marcaMorteCriacao = true, falhasSeguidas = 99,
            ),
        )
    }

    @Test
    fun contadorSegueComoSegundaRede() {
        assertEquals(
            Logic.DecisaoArranqueWebView.RECUPERACAO_MODO_SEGURO,
            Logic.decisaoArranqueWebView(
                marcaMorteCriacao = false,
                falhasSeguidas = Logic.ARRANQUES_PARA_MODO_SEGURO,
            ),
        )
    }

    @Test
    fun diagnosticoComPacoteEVersao() {
        val texto = Logic.diagnosticoProvedorWebView(
            "com.google.android.webview", "131.0.6778.39",
        )
        assertTrue(texto.contains("com.google.android.webview"))
        assertTrue(texto.contains("131.0.6778.39"))
    }

    @Test
    fun diagnosticoSemProvedorNaoInventa() {
        val texto = Logic.diagnosticoProvedorWebView(null, null)
        assertTrue(texto.contains("nenhum pacote candidato"))
        assertFalse(texto.contains("versao 1"))
    }

    @Test
    fun diagnosticoSaneiaEntradaHostil() {
        val texto = Logic.diagnosticoProvedorWebView(
            "com.evil\n/data/user/0/x", "1.0; rm -rf /",
        )
        assertFalse(texto.contains("\n"))
        assertFalse(texto.contains("/data/"))
        assertFalse(texto.contains(";"))
    }

    @Test
    fun guiaCobreOrdemCompletaEAvisoDoSistema() {
        val guia = Logic.guiaConsertoWebView()
        assertTrue(guia.contains("Play Store"))
        assertTrue(guia.contains("Reinicie o aparelho"))
        assertTrue(guia.contains("Limpar cache"))
        assertTrue(
            guia.contains("Desinstalar as atualizacoes"),
        )
        assertTrue(guia.contains("Ultimo recurso"))
        assertTrue(guia.contains("Cancelar"))
        // Ordem: atualizar antes de reiniciar, cache antes
        // do ultimo recurso.
        assertTrue(
            guia.indexOf("Play Store") <
                guia.indexOf("Reinicie"),
        )
        assertTrue(
            guia.indexOf("Limpar cache") <
                guia.indexOf("Ultimo recurso"),
        )
    }
}
