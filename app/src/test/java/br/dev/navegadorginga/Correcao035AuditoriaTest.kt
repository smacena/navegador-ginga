package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Correcao dos achados da auditoria da 0.3.5 (medias M1-M4,
 * baixas B1-B3; B4 e texto do README). Logica pura: o JS que
 * recalcula o retrato no clique/digitacao, o alarme do sistema
 * e o gesto no WebView sao conferidos por inspecao/compilacao
 * — so o aparelho prova.
 */
class Correcao035AuditoriaTest {

    // ------------------------------------- M1 retrato do clique

    private fun retratoBotaoInocente() = Logic.RetratoClique(
        rotulos = listOf("Ver detalhes"),
        href = "",
        tipo = "button",
        identidade = "detalhes",
        acaoEfetiva = "",
        metodoEfetivo = "",
    )

    @Test
    fun mutacaoButtonParaSubmitMudaRetratoEConfirmaSempre() {
        val esperado = retratoBotaoInocente()
        assertFalse(Logic.cliqueSensivelRetrato(esperado))
        // Mutacao entre resolver e clicar: type=submit +
        // formaction. O retrato muda (JS aborta, inclusive no
        // caminho delegado) e a nova classificacao e submit:
        // confirma sempre, interruptor nao libera.
        val mutado = esperado.copy(
            tipo = "submit",
            acaoEfetiva = "https://exemplo.com/enviar",
            metodoEfetivo = "post",
        )
        assertTrue(Logic.retratoCliqueMudou(esperado, mutado))
        assertTrue(Logic.ehSubmitClique(mutado.tipo, mutado.acaoEfetiva))
        assertTrue(
            Logic.cliquePrecisaConfirmacao(
                sensivel = Logic.cliqueSensivelRetrato(mutado),
                ehSubmitFormulario = Logic.ehSubmitClique(
                    mutado.tipo, mutado.acaoEfetiva,
                ),
                interruptorLigado = true,
            )
        )
    }

    @Test
    fun mutacaoAriaLabelHrefEIdentidadeMudaRetrato() {
        val esperado = retratoBotaoInocente()
        // aria-label virando sensivel entra em rotulos.
        assertTrue(
            Logic.retratoCliqueMudou(
                esperado,
                esperado.copy(rotulos = listOf("Ver detalhes", "Comprar")),
            )
        )
        assertTrue(
            Logic.cliqueSensivelRetrato(
                esperado.copy(rotulos = listOf("Ver detalhes", "Comprar"))
            )
        )
        // href virando destino sensivel.
        assertTrue(
            Logic.retratoCliqueMudou(
                esperado,
                esperado.copy(href = "https://exemplo.com/checkout"),
            )
        )
        // id/name/class virando sensivel.
        assertTrue(
            Logic.retratoCliqueMudou(
                esperado, esperado.copy(identidade = "btn-comprar"),
            )
        )
        // Destino do submit mudando com o mesmo tipo.
        val submit = esperado.copy(
            tipo = "submit",
            acaoEfetiva = "https://exemplo.com/a",
            metodoEfetivo = "post",
        )
        assertTrue(
            Logic.retratoCliqueMudou(
                submit,
                submit.copy(acaoEfetiva = "https://exemplo.com/b"),
            )
        )
        assertTrue(
            Logic.retratoCliqueMudou(
                submit, submit.copy(metodoEfetivo = "get"),
            )
        )
    }

    @Test
    fun retratoIgualNaoMudaEOrdemDeRotulosNaoImporta() {
        val esperado = retratoBotaoInocente()
            .copy(rotulos = listOf("Ver", "Detalhes"))
        assertFalse(Logic.retratoCliqueMudou(esperado, esperado))
        assertFalse(
            Logic.retratoCliqueMudou(
                esperado,
                esperado.copy(rotulos = listOf("Detalhes", "Ver")),
            )
        )
    }

    // -------------------------------------- M1 retrato do campo

    @Test
    fun mutacaoDeCampoParaSensivelMudaRetrato() {
        val esperado = Logic.RetratoCampo(
            tipo = "text", autocomplete = "", nome = "busca",
            placeholder = "Buscar", aria = "", label = "",
            rotulo = "Buscar",
        )
        assertFalse(Logic.campoSensivelRetrato(esperado))
        for (mutado in listOf(
            esperado.copy(tipo = "password"),
            esperado.copy(autocomplete = "one-time-code"),
            esperado.copy(autocomplete = "cc-number"),
            esperado.copy(nome = "codigoVerificacao"),
            esperado.copy(placeholder = "Codigo"),
            esperado.copy(aria = "Senha"),
            esperado.copy(label = "Digite seu CPF"),
            esperado.copy(rotulo = "Token"),
        )) {
            assertTrue(Logic.retratoCampoMudou(esperado, mutado))
            assertTrue(Logic.campoSensivelRetrato(mutado))
        }
        assertFalse(Logic.retratoCampoMudou(esperado, esperado))
    }

    // ------------------------------------------- M2 alarme

    @Test
    fun alarmeDeVencimentoSoComPrazo() {
        assertEquals(
            1_000_000L,
            Logic.instanteAlarmeVencimentoMs(
                agoraElapsedMs = 400_000, restanteMs = 600_000,
                semPrazo = false,
            ),
        )
        // Sem prazo: nada para vencer, sem alarme.
        assertNull(
            Logic.instanteAlarmeVencimentoMs(400_000, -1, semPrazo = true)
        )
        // Restante desconhecido: sem alarme inventado.
        assertNull(
            Logic.instanteAlarmeVencimentoMs(400_000, -1, semPrazo = false)
        )
        // Vencendo agora: alarme imediato.
        assertEquals(
            400_000L,
            Logic.instanteAlarmeVencimentoMs(400_000, 0, semPrazo = false),
        )
    }

    // ------------------------------------ M4 distancia minima

    @Test
    fun arrastarMinimoNaoEPressaoLongaDisfarcada() {
        // O caso da auditoria: dx=1 em 2000 ms segurava o dedo.
        assertEquals(
            Logic.DecisaoArrastar.RECUSAR_COORDENADA,
            Logic.decidirArrastar(
                sessaoValida = true, interruptorLigado = true,
                x1 = 500.0, y1 = 500.0, x2 = 501.0, y2 = 500.0,
                duracaoMs = 2_000,
            ),
        )
        // Abaixo do minimo num eixo so: recusa.
        assertEquals(
            Logic.DecisaoArrastar.RECUSAR_COORDENADA,
            Logic.decidirArrastar(
                sessaoValida = true, interruptorLigado = true,
                x1 = 500.0, y1 = 500.0, x2 = 523.9, y2 = 500.0,
                duracaoMs = 350,
            ),
        )
        // Diagonal abaixo da magnitude minima: recusa.
        assertEquals(
            Logic.DecisaoArrastar.RECUSAR_COORDENADA,
            Logic.decidirArrastar(
                sessaoValida = true, interruptorLigado = true,
                x1 = 500.0, y1 = 500.0, x2 = 516.0, y2 = 516.0,
                duracaoMs = 350,
            ),
        )
    }

    @Test
    fun arrastoCurtoLegitimoDeRolagemContinuaPossivel() {
        // dy=30 (rolagem curta dentro da janela): executa.
        assertEquals(
            Logic.DecisaoArrastar.EXECUTAR,
            Logic.decidirArrastar(
                sessaoValida = true, interruptorLigado = true,
                x1 = 500.0, y1 = 800.0, x2 = 500.0, y2 = 770.0,
                duracaoMs = 350,
            ),
        )
        // Exatamente o minimo num eixo, e diagonal equivalente.
        assertEquals(
            Logic.DecisaoArrastar.EXECUTAR,
            Logic.decidirArrastar(
                sessaoValida = true, interruptorLigado = true,
                x1 = 500.0, y1 = 500.0, x2 = 524.0, y2 = 500.0,
                duracaoMs = 350,
            ),
        )
        assertEquals(
            Logic.DecisaoArrastar.EXECUTAR,
            Logic.decidirArrastar(
                sessaoValida = true, interruptorLigado = true,
                x1 = 500.0, y1 = 500.0, x2 = 517.0, y2 = 517.0,
                duracaoMs = 350,
            ),
        )
        // Com interruptor desligado, curto legitimo confirma.
        assertEquals(
            Logic.DecisaoArrastar.CONFIRMAR,
            Logic.decidirArrastar(
                sessaoValida = true, interruptorLigado = false,
                x1 = 500.0, y1 = 800.0, x2 = 500.0, y2 = 770.0,
                duracaoMs = 350,
            ),
        )
    }

    // ------------------------------------------ B1 userinfo

    @Test
    fun userinfoComEsquemaViraBuscaNaBarraEBloqueiaEmComando() {
        // Barra (postel): busca, nunca o host escondido.
        for (entrada in listOf(
            "https://banco.com@evil.com/",
            "http://usuario:senha@exemplo.com/pagina",
            "https//banco.com@evil.com/",
        )) {
            assertTrue(
                entrada,
                Logic.normalizarEndereco(entrada)
                    .startsWith("https://duckduckgo.com/?q="),
            )
        }
        // Comando remoto (postel=false): vazio, quem chama
        // bloqueia; sem vazar o texto para o buscador.
        assertEquals(
            "",
            Logic.normalizarEndereco(
                "https://banco.com@evil.com/", postel = false,
            ),
        )
        // @ no caminho/query nao e userinfo: URL normal segue.
        assertEquals(
            "https://exemplo.com/@usuario",
            Logic.normalizarEndereco("https://exemplo.com/@usuario"),
        )
        assertEquals(
            "https://exemplo.com/busca?q=a@b",
            Logic.normalizarEndereco("https://exemplo.com/busca?q=a@b"),
        )
    }

    // ----------------------------------------- B2 checklist

    private fun checklist(
        servicoAtivo: Boolean,
        estado: Logic.EstadoNotificacao,
    ) = Logic.checklistControle(
        sessaoAberta = servicoAtivo, semPrazo = false,
        restanteMs = 60_000, interruptorLigado = false,
        ipTailnetPresente = true, ipTailnetTexto = "100.101.2.3",
        servicoAtivo = servicoAtivo, estadoNotificacao = estado,
    )

    @Test
    fun checklistNotificacaoCanalBloqueadoEDistinto() {
        val item = checklist(
            servicoAtivo = true,
            estado = Logic.EstadoNotificacao.CANAL_BLOQUEADO,
        ).last()
        assertEquals(false, item.ok)
        assertTrue(item.detalhe.contains("canal"))
        assertTrue(item.detalhe.contains("bloqueado"))
        // Com o servico de pe, "o servico roda" e verdade.
        assertTrue(item.detalhe.contains("o servico roda"))
    }

    @Test
    fun checklistNotificacaoTextoCondicionadoAoServico() {
        // Sem servico: nao afirma notificacao visivel nem que
        // o servico roda.
        val visivelSemServico = checklist(
            servicoAtivo = false,
            estado = Logic.EstadoNotificacao.VISIVEL,
        ).last()
        assertEquals(true, visivelSemServico.ok)
        assertFalse(visivelSemServico.detalhe.contains("visivel na gaveta,"))
        assertTrue(visivelSemServico.detalhe.contains("quando a sessao abrir"))

        val semPermissaoSemServico = checklist(
            servicoAtivo = false,
            estado = Logic.EstadoNotificacao.SEM_PERMISSAO,
        ).last()
        assertEquals(false, semPermissaoSemServico.ok)
        assertFalse(semPermissaoSemServico.detalhe.contains("o servico roda"))
        assertTrue(
            semPermissaoSemServico.detalhe.contains("quando a sessao abrir")
        )

        val canalSemServico = checklist(
            servicoAtivo = false,
            estado = Logic.EstadoNotificacao.CANAL_BLOQUEADO,
        ).last()
        assertFalse(canalSemServico.detalhe.contains("o servico roda"))

        // Com servico: visivel na gaveta com Encerrar.
        val visivelComServico = checklist(
            servicoAtivo = true,
            estado = Logic.EstadoNotificacao.VISIVEL,
        ).last()
        assertTrue(visivelComServico.detalhe.contains("visivel na gaveta"))
        assertTrue(visivelComServico.detalhe.contains("Encerrar"))

        // Desconhecido continua null, sem afirmar.
        val desconhecido = checklist(
            servicoAtivo = true,
            estado = Logic.EstadoNotificacao.DESCONHECIDO,
        ).last()
        assertNull(desconhecido.ok)
    }

    // ------------------------------------------ B3 esqueleto

    @Test
    fun gestoComEsqueletoVisivelRecusaComErroTipoProprio() {
        val recusa = Logic.recusaToque(
            dialogoAberto = false, activityPausada = false,
            pontoSobTeclado = false, telaCheia = false,
            esqueletoVisivel = true,
        )
        assertEquals("esqueleto_visivel", recusa!!.erroTipo)
        // Sem esqueleto, nada muda.
        assertNull(
            Logic.recusaToque(
                dialogoAberto = false, activityPausada = false,
                pontoSobTeclado = false, telaCheia = false,
                esqueletoVisivel = false,
            )
        )
        // Prioridades antigas intactas.
        assertEquals(
            "activity_pausada",
            Logic.recusaToque(
                dialogoAberto = false, activityPausada = true,
                pontoSobTeclado = false, telaCheia = false,
                esqueletoVisivel = true,
            )!!.erroTipo,
        )
    }
}
