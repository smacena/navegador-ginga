package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Incremento 4 (0.7.0): ciclo de vida e bateria. Servico em
 * primeiro plano da extensao, alarme inexacto do Android,
 * polling adaptativo, fundo que dorme/acorda por evento com
 * fila sem duplicar, teto de vida, recuperacao ao reabrir,
 * operacoes fora da tela e custo declarado. Logica pura em
 * CicloVida.kt; servico/receiver/WebView so o S22 prova.
 */
class Incremento4Test {

    private val minuto = 60_000L
    private val hora = 60 * minuto

    private fun situacao(
        estado: CicloVida.EstadoApp = CicloVida.EstadoApp.MINIMIZADO,
        ligadoDesde: Long = 0L,
        ultimaAtividade: Long = 0L,
        portas: Int = 0,
        debugger: Int = 0,
        proximoAlarme: Long? = null,
    ) = CicloVida.SituacaoFundo(
        estado, ligadoDesde, ultimaAtividade, portas, debugger,
        proximoAlarme,
    )

    // --------------------------------------- precisa de fundo

    @Test
    fun soServiceWorkerPrecisaDeFundo() {
        assertTrue(CicloVida.precisaFundo("background.js"))
        assertTrue(CicloVida.precisaFundo("sw/main.js"))
        assertFalse(CicloVida.precisaFundo(null))
        assertFalse(CicloVida.precisaFundo(""))
        assertFalse(CicloVida.precisaFundo("   "))
    }

    // --------------------------------------------- servico

    @Test
    fun servicoMantemComExtensaoLigadaComFundo() {
        val decisao = CicloVida.decidirServico(1, false, false)
        assertTrue(decisao.manter)
        assertTrue(CicloVida.decidirServico(3, false, false).manter)
    }

    @Test
    fun servicoDesceSemTitular() {
        assertFalse(CicloVida.decidirServico(0, false, false).manter)
    }

    @Test
    fun servicoDesceQuandoParadoPelaNotificacao() {
        // Parar na notificacao vence extensao ligada: fundo
        // so volta ao reabrir o app.
        assertFalse(CicloVida.decidirServico(2, true, false).manter)
    }

    @Test
    fun servicoDesceAoEncerrarApp() {
        assertFalse(CicloVida.decidirServico(2, false, true).manter)
        assertFalse(CicloVida.decidirServico(2, true, true).manter)
        assertFalse(CicloVida.decidirServico(0, true, true).manter)
    }

    @Test
    fun semaforoSobeNoPrimeiroEDesceNoUltimo() {
        val semaforo = CicloVida.SemaforoServico()
        assertTrue(semaforo.adquirir())
        assertFalse(semaforo.adquirir())
        assertFalse(semaforo.adquirir())
        assertEquals(3, semaforo.titulares)
        assertFalse(semaforo.liberar())
        assertFalse(semaforo.liberar())
        assertTrue(semaforo.liberar())
        assertEquals(0, semaforo.titulares)
    }

    @Test
    fun semaforoNuncaNegativo() {
        val semaforo = CicloVida.SemaforoServico()
        assertFalse(semaforo.liberar())
        assertEquals(0, semaforo.titulares)
        assertTrue(semaforo.adquirir())
        semaforo.zerar()
        assertEquals(0, semaforo.titulares)
        assertFalse(semaforo.liberar())
        assertTrue(semaforo.adquirir())
    }

    // ---------------------------------- polling adaptativo

    @Test
    fun tetosDePollingPorEstado() {
        assertEquals(
            20_000L,
            CicloVida.tetoPollingMs(CicloVida.EstadoApp.VISIVEL),
        )
        assertEquals(
            5 * minuto,
            CicloVida.tetoPollingMs(CicloVida.EstadoApp.MINIMIZADO),
        )
        assertEquals(
            15 * minuto,
            CicloVida.tetoPollingMs(
                CicloVida.EstadoApp.TELA_DESLIGADA
            ),
        )
    }

    @Test
    fun pollingSemPrazoUsaTetoDoEstado() {
        val agora = 1_000_000L
        assertEquals(
            20_000L,
            CicloVida.atrasoManutencaoMs(
                CicloVida.EstadoApp.VISIVEL, agora, null, null,
            ),
        )
        assertEquals(
            5 * minuto,
            CicloVida.atrasoManutencaoMs(
                CicloVida.EstadoApp.MINIMIZADO, agora, null, null,
            ),
        )
        assertEquals(
            15 * minuto,
            CicloVida.atrasoManutencaoMs(
                CicloVida.EstadoApp.TELA_DESLIGADA, agora, null, null,
            ),
        )
    }

    @Test
    fun pollingAcordaParaAlarmePerto() {
        val agora = 1_000_000L
        // Alarme em 30 s com app minimizado: nao espera 5 min.
        assertEquals(
            30_000L,
            CicloVida.atrasoManutencaoMs(
                CicloVida.EstadoApp.MINIMIZADO,
                agora, agora + 30_000L, null,
            ),
        )
        // Alarme longe nao encurta alem do teto.
        assertEquals(
            5 * minuto,
            CicloVida.atrasoManutencaoMs(
                CicloVida.EstadoApp.MINIMIZADO,
                agora, agora + hora, null,
            ),
        )
    }

    @Test
    fun pollingRespeitaPrazoInternoMaisCedo() {
        val agora = 1_000_000L
        assertEquals(
            60_000L,
            CicloVida.atrasoManutencaoMs(
                CicloVida.EstadoApp.MINIMIZADO,
                agora, agora + 10 * minuto, agora + minuto,
            ),
        )
        assertEquals(
            60_000L,
            CicloVida.atrasoManutencaoMs(
                CicloVida.EstadoApp.MINIMIZADO,
                agora, agora + minuto, agora + 10 * minuto,
            ),
        )
    }

    @Test
    fun pollingNuncaBusyLoop() {
        val agora = 1_000_000L
        // Prazo vencido: manutencao ja, mas com piso.
        assertEquals(
            CicloVida.ATRASO_MINIMO_MANUTENCAO_MS,
            CicloVida.atrasoManutencaoMs(
                CicloVida.EstadoApp.VISIVEL,
                agora, agora - hora, null,
            ),
        )
        assertEquals(
            CicloVida.ATRASO_MINIMO_MANUTENCAO_MS,
            CicloVida.atrasoManutencaoMs(
                CicloVida.EstadoApp.TELA_DESLIGADA,
                agora, agora, agora,
            ),
        )
        assertTrue(CicloVida.ATRASO_MINIMO_MANUTENCAO_MS > 0)
    }

    @Test
    fun heartbeatSoForaDaTela() {
        assertNull(
            CicloVida.intervaloHeartbeatMs(
                CicloVida.EstadoApp.VISIVEL
            )
        )
        assertEquals(
            4 * minuto,
            CicloVida.intervaloHeartbeatMs(
                CicloVida.EstadoApp.MINIMIZADO
            ),
        )
        assertEquals(
            4 * minuto,
            CicloVida.intervaloHeartbeatMs(
                CicloVida.EstadoApp.TELA_DESLIGADA
            ),
        )
    }

    // --------------------------------- alarme do Android

    @Test
    fun alarmeAndroidSemAlarmeDaExtensaoNaoAgenda() {
        assertNull(
            CicloVida.instanteAlarmeAndroidMs(1000L, 2000L, null)
        )
    }

    @Test
    fun alarmeAndroidConverteParedeParaElapsed() {
        // Parede agora 1_000_000, alarme em +10 min, elapsed
        // agora 50_000: dispara em elapsed +10 min.
        assertEquals(
            50_000L + 10 * minuto,
            CicloVida.instanteAlarmeAndroidMs(
                50_000L, 1_000_000L, 1_000_000L + 10 * minuto,
            ),
        )
    }

    @Test
    fun alarmeAndroidVencidoNaoAgendaNoPassado() {
        val instante = CicloVida.instanteAlarmeAndroidMs(
            50_000L, 1_000_000L, 1_000_000L - hora,
        )
        assertEquals(50_500L, instante)
    }

    @Test
    fun alarmeAndroidLongeAgendaLonge() {
        assertEquals(
            24 * hora,
            CicloVida.instanteAlarmeAndroidMs(
                0L, 0L, 24 * hora,
            ),
        )
    }

    // ------------------------------------------------ sono

    @Test
    fun fundoOciosoMinimizadoDorme() {
        val agora = 31 * minuto
        assertTrue(
            CicloVida.deveDormir(
                situacao(ultimaAtividade = 0L), agora,
            )
        )
        assertTrue(
            CicloVida.deveDormir(
                situacao(
                    estado = CicloVida.EstadoApp.TELA_DESLIGADA,
                    ultimaAtividade = 0L,
                ),
                agora,
            )
        )
    }

    @Test
    fun fundoNaTelaNaoDorme() {
        assertFalse(
            CicloVida.deveDormir(
                situacao(
                    estado = CicloVida.EstadoApp.VISIVEL,
                    ultimaAtividade = 0L,
                ),
                10 * hora,
            )
        )
    }

    @Test
    fun fundoComAtividadeRecenteNaoDorme() {
        assertFalse(
            CicloVida.deveDormir(
                situacao(ultimaAtividade = 10 * minuto),
                10 * minuto + 29 * minuto,
            )
        )
        // Exatamente no limite dorme.
        assertTrue(
            CicloVida.deveDormir(
                situacao(ultimaAtividade = 10 * minuto),
                10 * minuto + CicloVida.OCIOSO_PARA_DORMIR_MS,
            )
        )
    }

    @Test
    fun portaLongaSeguraFundoVivo() {
        assertFalse(
            CicloVida.deveDormir(
                situacao(ultimaAtividade = 0L, portas = 1),
                10 * hora,
            )
        )
    }

    @Test
    fun sessaoDebuggerSeguraFundoVivo() {
        assertFalse(
            CicloVida.deveDormir(
                situacao(ultimaAtividade = 0L, debugger = 1),
                10 * hora,
            )
        )
    }

    @Test
    fun alarmePertoSeguraFundoVivo() {
        val agora = hora
        assertFalse(
            CicloVida.deveDormir(
                situacao(
                    ultimaAtividade = 0L,
                    proximoAlarme = agora + 5 * minuto,
                ),
                agora,
            )
        )
        // Alarme longe nao segura.
        assertTrue(
            CicloVida.deveDormir(
                situacao(
                    ultimaAtividade = 0L,
                    proximoAlarme = agora + 30 * minuto,
                ),
                agora,
            )
        )
        // Alarme vencido nao segura (entrega e dorme depois).
        assertTrue(
            CicloVida.deveDormir(
                situacao(
                    ultimaAtividade = 0L,
                    proximoAlarme = agora - minuto,
                ),
                agora,
            )
        )
    }

    // ------------------------------------------ teto de vida

    @Test
    fun fundoVelhoOciosoReiniciaLimpo() {
        assertTrue(
            CicloVida.deveReiniciarPorTeto(
                situacao(
                    ligadoDesde = 0L,
                    ultimaAtividade = 12 * hora - 10 * minuto,
                ),
                12 * hora,
            )
        )
    }

    @Test
    fun fundoNovoNaoReinicia() {
        assertFalse(
            CicloVida.deveReiniciarPorTeto(
                situacao(ligadoDesde = 0L, ultimaAtividade = 0L),
                11 * hora,
            )
        )
    }

    @Test
    fun fundoVelhoTrabalhandoNaoReinicia() {
        // Atividade ha 1 min: tarefa em andamento nao cai.
        assertFalse(
            CicloVida.deveReiniciarPorTeto(
                situacao(
                    ligadoDesde = 0L,
                    ultimaAtividade = 12 * hora - minuto,
                ),
                12 * hora,
            )
        )
    }

    @Test
    fun portaOuDebuggerImpedemReinicio() {
        val base = situacao(
            ligadoDesde = 0L, ultimaAtividade = 0L, portas = 1,
        )
        assertFalse(
            CicloVida.deveReiniciarPorTeto(base, 24 * hora)
        )
        assertFalse(
            CicloVida.deveReiniciarPorTeto(
                situacao(
                    ligadoDesde = 0L, ultimaAtividade = 0L,
                    debugger = 2,
                ),
                24 * hora,
            )
        )
    }

    @Test
    fun fundoLigandoDemaisReinicia() {
        assertFalse(
            CicloVida.deveReiniciarLigando(
                CicloVida.EstadoFundo.LIGANDO, 0L, minuto,
            )
        )
        assertTrue(
            CicloVida.deveReiniciarLigando(
                CicloVida.EstadoFundo.LIGANDO, 0L,
                CicloVida.LIGANDO_TETO_MS,
            )
        )
        assertFalse(
            CicloVida.deveReiniciarLigando(
                CicloVida.EstadoFundo.VIVO, 0L, 24 * hora,
            )
        )
        assertFalse(
            CicloVida.deveReiniciarLigando(
                CicloVida.EstadoFundo.DORMINDO, 0L, 24 * hora,
            )
        )
    }

    // ---------------------------------------- acordar/evento

    @Test
    fun eventosQueAcordamFundo() {
        for (nome in listOf(
            "alarms.onAlarm", "runtime.onMessage",
            "runtime.onConnect", "contextMenus.onClicked",
            "action.onClicked", "storage.onChanged",
            "tabs.onCreated", "tabs.onUpdated", "tabs.onRemoved",
            "tabGroups.onCreated", "webNavigation.onCompleted",
            "windows.onCreated", "debugger.onEvent",
            "debugger.onDetach",
        )) {
            assertTrue(nome, CicloVida.eventoAcordaFundo(nome))
        }
    }

    @Test
    fun eventosDeNascimentoNaoAcordam() {
        for (nome in listOf(
            "runtime.onStartup", "runtime.onInstalled",
            "runtime.onSuspend", "__novaPorta", "__portaMensagem",
            "desconhecido.onAlgo", "",
        )) {
            assertFalse(nome, CicloVida.eventoAcordaFundo(nome))
        }
    }

    // -------------------------------------------- transicoes

    @Test
    fun transicoesValidasDoFundo() {
        val d = CicloVida.EstadoFundo.DESLIGADO
        val l = CicloVida.EstadoFundo.LIGANDO
        val v = CicloVida.EstadoFundo.VIVO
        val s = CicloVida.EstadoFundo.DORMINDO
        val p = CicloVida.EstadoFundo.PARADO_PELO_USUARIO
        assertTrue(CicloVida.transicaoValida(d, l))
        assertTrue(CicloVida.transicaoValida(l, v))
        assertTrue(CicloVida.transicaoValida(v, s))
        assertTrue(CicloVida.transicaoValida(s, l))
        assertTrue(CicloVida.transicaoValida(v, p))
        assertTrue(CicloVida.transicaoValida(p, l))
        assertTrue(CicloVida.transicaoValida(v, d))
        assertTrue(CicloVida.transicaoValida(v, v))
        assertTrue(CicloVida.transicaoValida(v, l)) // reinicio
    }

    @Test
    fun transicoesInvalidasDoFundo() {
        val d = CicloVida.EstadoFundo.DESLIGADO
        val v = CicloVida.EstadoFundo.VIVO
        val s = CicloVida.EstadoFundo.DORMINDO
        val p = CicloVida.EstadoFundo.PARADO_PELO_USUARIO
        // Dormindo nao vira vivo sem ligar; parado nao dorme;
        // desligado nao acorda direto.
        assertFalse(CicloVida.transicaoValida(s, v))
        assertFalse(CicloVida.transicaoValida(p, s))
        assertFalse(CicloVida.transicaoValida(p, v))
        assertFalse(CicloVida.transicaoValida(d, v))
        assertFalse(CicloVida.transicaoValida(d, s))
    }

    // ------------------------------------------------- fila

    @Test
    fun filaEntregaNaOrdem() {
        val fila = CicloVida.Fila<String>()
        fila.enfileirar("a", "1", 0L)
        fila.enfileirar("b", "2", 0L)
        fila.enfileirar("c", "3", 0L)
        assertEquals(listOf("1", "2", "3"), fila.drenar(0L))
        assertEquals(0, fila.tamanho)
        assertEquals(emptyList<String>(), fila.drenar(0L))
    }

    @Test
    fun filaDeduplicaPorChave() {
        val fila = CicloVida.Fila<String>()
        fila.enfileirar("alarme:x", "velho", 0L)
        fila.enfileirar("alarme:x", "novo", 0L)
        assertEquals(1, fila.tamanho)
        assertEquals(listOf("novo"), fila.drenar(0L))
    }

    @Test
    fun filaDescartaVelharia() {
        val fila = CicloVida.Fila<String>(validadeMs = minuto)
        fila.enfileirar("a", "velha", 0L)
        fila.enfileirar("b", "nova", 2 * minuto)
        assertEquals(
            listOf("nova"), fila.drenar(2 * minuto + 1),
        )
        assertEquals(1, fila.descartados)
    }

    @Test
    fun filaTemTetoEDescartaMaisAntigo() {
        val fila = CicloVida.Fila<Int>(capacidade = 3)
        for (i in 1..5) fila.enfileirar("k$i", i, 0L)
        assertEquals(3, fila.tamanho)
        assertEquals(2, fila.descartados)
        assertEquals(listOf(3, 4, 5), fila.drenar(0L))
    }

    @Test
    fun filaCapacidadeZeroDescartaTudo() {
        val fila = CicloVida.Fila<String>(capacidade = 0)
        fila.enfileirar("a", "1", 0L)
        assertEquals(0, fila.tamanho)
        assertEquals(1, fila.descartados)
    }

    @Test
    fun filaLimparEsvazia() {
        val fila = CicloVida.Fila<String>()
        fila.enfileirar("a", "1", 0L)
        fila.limpar()
        assertEquals(0, fila.tamanho)
        assertEquals(emptyList<String>(), fila.drenar(0L))
    }

    // --------------------------------- operacoes fora da tela

    @Test
    fun fundoRedeAlarmeMensagemStorageContinuamForaDaTela() {
        for (estado in CicloVida.EstadoApp.values()) {
            for (operacao in listOf(
                CicloVida.Operacao.MENSAGEM,
                CicloVida.Operacao.ALARME,
                CicloVida.Operacao.STORAGE,
                CicloVida.Operacao.REDE_DO_FUNDO,
                CicloVida.Operacao.INPUT_CDP,
            )) {
                assertEquals(
                    "$operacao em $estado",
                    CicloVida.Desfecho.EXECUTA,
                    CicloVida.decidirOperacao(operacao, estado, false),
                )
                assertEquals(
                    "$operacao aba atras em $estado",
                    CicloVida.Desfecho.EXECUTA,
                    CicloVida.decidirOperacao(operacao, estado, true),
                )
            }
        }
    }

    @Test
    fun capturaAbaVisivelForaDaTelaErraClaro() {
        assertEquals(
            CicloVida.Desfecho.EXECUTA,
            CicloVida.decidirOperacao(
                CicloVida.Operacao.CAPTURA_ABA_VISIVEL,
                CicloVida.EstadoApp.VISIVEL, false,
            ),
        )
        assertEquals(
            CicloVida.Desfecho.ERRO_CLARO,
            CicloVida.decidirOperacao(
                CicloVida.Operacao.CAPTURA_ABA_VISIVEL,
                CicloVida.EstadoApp.VISIVEL, true,
            ),
        )
        assertEquals(
            CicloVida.Desfecho.ERRO_CLARO,
            CicloVida.decidirOperacao(
                CicloVida.Operacao.CAPTURA_ABA_VISIVEL,
                CicloVida.EstadoApp.MINIMIZADO, false,
            ),
        )
        assertEquals(
            CicloVida.Desfecho.ERRO_CLARO,
            CicloVida.decidirOperacao(
                CicloVida.Operacao.CAPTURA_ABA_VISIVEL,
                CicloVida.EstadoApp.TELA_DESLIGADA, false,
            ),
        )
    }

    @Test
    fun capturaCdpMinimizadoTentaTelaDesligadaErra() {
        assertEquals(
            CicloVida.Desfecho.EXECUTA,
            CicloVida.decidirOperacao(
                CicloVida.Operacao.CAPTURA_CDP,
                CicloVida.EstadoApp.MINIMIZADO, false,
            ),
        )
        assertEquals(
            CicloVida.Desfecho.ERRO_CLARO,
            CicloVida.decidirOperacao(
                CicloVida.Operacao.CAPTURA_CDP,
                CicloVida.EstadoApp.TELA_DESLIGADA, false,
            ),
        )
    }

    @Test
    fun renderizacaoPausaForaDaTela() {
        assertEquals(
            CicloVida.Desfecho.EXECUTA,
            CicloVida.decidirOperacao(
                CicloVida.Operacao.RENDERIZACAO,
                CicloVida.EstadoApp.VISIVEL, false,
            ),
        )
        assertEquals(
            CicloVida.Desfecho.PAUSA,
            CicloVida.decidirOperacao(
                CicloVida.Operacao.RENDERIZACAO,
                CicloVida.EstadoApp.MINIMIZADO, false,
            ),
        )
        assertEquals(
            CicloVida.Desfecho.PAUSA,
            CicloVida.decidirOperacao(
                CicloVida.Operacao.RENDERIZACAO,
                CicloVida.EstadoApp.TELA_DESLIGADA, false,
            ),
        )
    }

    @Test
    fun abrirPainelTelaDesligadaPausa() {
        assertEquals(
            CicloVida.Desfecho.PAUSA,
            CicloVida.decidirOperacao(
                CicloVida.Operacao.ABRIR_PAINEL,
                CicloVida.EstadoApp.TELA_DESLIGADA, false,
            ),
        )
        assertEquals(
            CicloVida.Desfecho.EXECUTA,
            CicloVida.decidirOperacao(
                CicloVida.Operacao.ABRIR_PAINEL,
                CicloVida.EstadoApp.VISIVEL, false,
            ),
        )
    }

    // -------------------------------------- pausar aba ativa

    @Test
    fun abaAtivaPausaSemTrabalhoDelegado() {
        assertTrue(
            CicloVida.pausarAbaAtivaAoMinimizar(false, false, false)
        )
        // Servico de pe sem sessao de depuracao nao segura a aba.
        assertTrue(
            CicloVida.pausarAbaAtivaAoMinimizar(false, false, true)
        )
        // Sessao de depuracao sem servico tambem nao.
        assertTrue(
            CicloVida.pausarAbaAtivaAoMinimizar(false, true, false)
        )
    }

    @Test
    fun abaAtivaNaoPausaComTrabalhoDelegado() {
        assertFalse(
            CicloVida.pausarAbaAtivaAoMinimizar(true, false, false)
        )
        assertFalse(
            CicloVida.pausarAbaAtivaAoMinimizar(false, true, true)
        )
        assertFalse(
            CicloVida.pausarAbaAtivaAoMinimizar(true, true, true)
        )
    }

    // ------------------------------------------- recuperacao

    @Test
    fun recuperacaoReligaFundoSemDepuracaoNemCdp() {
        val plano = CicloVida.planoRecuperacao(
            extensaoLigada = true,
            precisaDeFundo = true,
            instalacaoPendente = false,
        )
        assertTrue(plano.religarFundo)
        assertTrue(plano.dispararOnStartup)
        assertFalse(plano.dispararOnInstalled)
        // O ponto sensivel: depuracao e sessao CDP nunca
        // ressuscitam sozinhas ao reabrir.
        assertFalse(plano.depuracaoLigada)
        assertFalse(plano.ressuscitarSessoesCdp)
        assertTrue(plano.entregarAlarmesVencidos)
        assertTrue(plano.restaurarStorage)
        assertTrue(plano.restaurarDnr)
        assertTrue(plano.religarServico)
    }

    @Test
    fun recuperacaoOnInstalledSoSePendente() {
        assertTrue(
            CicloVida.planoRecuperacao(true, true, true)
                .dispararOnInstalled
        )
        assertFalse(
            CicloVida.planoRecuperacao(true, false, true)
                .dispararOnInstalled
        )
        assertFalse(
            CicloVida.planoRecuperacao(false, true, true)
                .dispararOnInstalled
        )
    }

    @Test
    fun recuperacaoExtensaoDesligadaNaoReligaNada() {
        val plano = CicloVida.planoRecuperacao(false, true, false)
        assertFalse(plano.religarFundo)
        assertFalse(plano.dispararOnStartup)
        assertFalse(plano.entregarAlarmesVencidos)
        assertFalse(plano.religarServico)
        assertFalse(plano.depuracaoLigada)
        assertFalse(plano.ressuscitarSessoesCdp)
    }

    @Test
    fun recuperacaoSemServiceWorkerNaoSobeServico() {
        val plano = CicloVida.planoRecuperacao(true, false, false)
        assertFalse(plano.religarFundo)
        assertFalse(plano.religarServico)
        // Storage/alarmes/DNR da extensao ligada restauram.
        assertTrue(plano.restaurarStorage)
        assertTrue(plano.entregarAlarmesVencidos)
    }

    @Test
    fun alarmePeriodicoVencidoCoalesceSemRajada() {
        // Processo morto por 2 h com alarme de 30 min: uma
        // entrega, proximo no futuro, sem rajada de atrasados.
        val alarmes = Extensoes.Alarmes()
        alarmes.criar("pulso", 0L, 30 * minuto, null, 30.0)
        val vencidos = alarmes.vencidos(2 * hora + minuto)
        assertEquals(1, vencidos.size)
        val proximo = alarmes.proximoVencimentoMs()!!
        assertTrue(proximo > 2 * hora + minuto)
        assertTrue(proximo <= 2 * hora + 30 * minuto)
        // Segunda conferencia no mesmo instante nao reentrega.
        assertEquals(0, alarmes.vencidos(2 * hora + minuto).size)
    }

    @Test
    fun alarmeUnicoVencidoEntregaUmaVez() {
        val alarmes = Extensoes.Alarmes()
        alarmes.criar("unico", 0L, minuto, null, null)
        assertEquals(1, alarmes.vencidos(10 * minuto).size)
        assertEquals(0, alarmes.vencidos(11 * minuto).size)
        assertNull(alarmes.proximoVencimentoMs())
    }

    // ----------------------------------------------- bateria

    @Test
    fun custoDeclaradoPorEstado() {
        val visivel = CicloVida.custoEstimado(
            CicloVida.EstadoApp.VISIVEL, null,
        )
        assertEquals(180, visivel.manutencoesPorHora)
        assertEquals(0, visivel.acordadasAndroidPorHora)
        val minimizado = CicloVida.custoEstimado(
            CicloVida.EstadoApp.MINIMIZADO, null,
        )
        assertEquals(12, minimizado.manutencoesPorHora)
        val tela = CicloVida.custoEstimado(
            CicloVida.EstadoApp.TELA_DESLIGADA, null,
        )
        assertEquals(4, tela.manutencoesPorHora)
        assertTrue(tela.rotulo.contains("sem wake lock"))
        assertTrue(tela.rotulo.contains("sem busy-loop"))
    }

    @Test
    fun custoContaAcordadasDoAlarmePeriodico() {
        val custo = CicloVida.custoEstimado(
            CicloVida.EstadoApp.TELA_DESLIGADA, 30.0,
        )
        assertEquals(2, custo.acordadasAndroidPorHora)
        val curto = CicloVida.custoEstimado(
            CicloVida.EstadoApp.TELA_DESLIGADA, 0.5,
        )
        assertEquals(120, curto.acordadasAndroidPorHora)
        // Periodo invalido nao inventa acordada.
        assertEquals(
            0,
            CicloVida.custoEstimado(
                CicloVida.EstadoApp.MINIMIZADO, 0.0,
            ).acordadasAndroidPorHora,
        )
        assertEquals(
            0,
            CicloVida.custoEstimado(
                CicloVida.EstadoApp.MINIMIZADO, -5.0,
            ).acordadasAndroidPorHora,
        )
    }

    // ------------------------------------------- notificacao

    @Test
    fun notificacaoHonestaEmPtBr() {
        assertEquals(
            "Muse em segundo plano",
            CicloVida.tituloNotificacao(listOf("Muse")),
        )
        assertEquals(
            "2 extensoes em segundo plano",
            CicloVida.tituloNotificacao(listOf("A", "B")),
        )
        assertEquals(
            "Extensao em segundo plano",
            CicloVida.tituloNotificacao(emptyList()),
        )
        val texto = CicloVida.textoNotificacao(listOf("Muse"))
        assertTrue(texto.contains("Muse"))
        assertTrue(texto.contains("minimizado"))
        assertTrue(texto.contains("Parar"))
        assertTrue(texto.contains("reabrir o app"))
    }

    @Test
    fun rotulosDeEstadoEmPtBr() {
        assertEquals(
            "app na tela",
            CicloVida.rotuloEstadoApp(CicloVida.EstadoApp.VISIVEL),
        )
        assertEquals(
            "app minimizado",
            CicloVida.rotuloEstadoApp(
                CicloVida.EstadoApp.MINIMIZADO
            ),
        )
        assertEquals(
            "tela desligada",
            CicloVida.rotuloEstadoApp(
                CicloVida.EstadoApp.TELA_DESLIGADA
            ),
        )
        for (estado in CicloVida.EstadoFundo.values()) {
            assertTrue(
                CicloVida.rotuloEstadoFundo(estado).isNotBlank()
            )
        }
    }

    // ----------------------------------------- prazos/constantes

    @Test
    fun constantesCoerentes() {
        // Sono bem mais conservador que o MV3 (nao vemos o
        // WebSocket da extensao), teto de vida maior que o
        // sono, fila com validade maior que o prazo de
        // resposta de mensagem (30 s).
        assertTrue(CicloVida.OCIOSO_PARA_DORMIR_MS >= 15 * minuto)
        assertTrue(
            CicloVida.TETO_VIDA_FUNDO_MS >
                CicloVida.OCIOSO_PARA_DORMIR_MS
        )
        assertTrue(CicloVida.FILA_VALIDADE_MS > 30_000L)
        assertTrue(CicloVida.FILA_CAPACIDADE in 1..256)
        assertTrue(
            CicloVida.ALARME_PERTO_SEGURA_MS <
                CicloVida.OCIOSO_PARA_DORMIR_MS
        )
    }
}
