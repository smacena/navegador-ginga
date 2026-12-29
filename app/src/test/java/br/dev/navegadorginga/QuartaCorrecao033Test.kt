package br.dev.navegadorginga

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Quarta correcao pos-re-auditoria da 0.3.3: voltar/avancar/
 * recarregar manuais e tentativa bloqueada cancelando a
 * navegacao segurada por DNS, descarga de eventos agregados com
 * um agendamento por chave/janela e invalidacao do modo rapido
 * sob pressao de memoria. Logica pura extraida para Logic;
 * WebView (barra/sistema/menu, onTrimMemory, onDestroy) e o
 * desligarPools sincronizado do servidor sao conferidos por
 * compilacao e harness de ciclo de vida. Limites declarados,
 * sem teste possivel aqui: submit POST e history.back()/SPA nao
 * sao expostos pela API do WebView (nao incrementam a geracao) e
 * visivel() nao confere clip/transform.
 */
class QuartaCorrecao033Test {

    // ----------------- manual cancela a segurada (item 1)

    @Test
    fun voltarAvancarRecarregarManualCancelaSegurada() {
        // Segurada esperando DNS; o Sandro volta/avanca/recarrega
        // na barra, no voltar do sistema/preditivo ou no menu:
        // o helper manual incrementa a geracao sincronamente
        // antes de goBack/goForward/reload, e a segurada nao
        // carrega depois por cima da pagina dele.
        for (acao in listOf("voltar", "avancar", "recarregar")) {
            val geracao = Logic.GeracaoNavegacao()
            val segurada = geracao.novaNavegacao()
            assertTrue(acao, geracao.aindaVale(segurada))
            geracao.novaNavegacao() // incremento do helper manual
            assertFalse(acao, geracao.aindaVale(segurada))
        }
    }

    @Test
    fun seguradaNovaAposManualValeNormalmente() {
        // Cancelar a antiga nao envenena a proxima: link clicado
        // depois do voltar manual segura e carrega normalmente.
        val geracao = Logic.GeracaoNavegacao()
        val antiga = geracao.novaNavegacao()
        geracao.novaNavegacao() // voltar manual
        val nova = geracao.novaNavegacao()
        assertFalse(geracao.aindaVale(antiga))
        assertTrue(geracao.aindaVale(nova))
    }

    // ------------- tentativa bloqueada invalida (item 2)

    @Test
    fun tentativaBloqueadaInvalidaSeguradaDoAlvo() {
        // Endereco digitado bloqueado, comando abrir bloqueado e
        // link externo bloqueado invalidam a segurada da aba
        // ativa; ler_rapido bloqueado invalida a rapida. A
        // intencao era ir para outro lugar: a antiga nao carrega
        // depois como se nada tivesse sido pedido.
        val ativa = Logic.GeracaoNavegacao()
        val seguradaAtiva = ativa.novaNavegacao()
        ativa.invalidar() // invalidarSeguradaAtiva()
        assertFalse(ativa.aindaVale(seguradaAtiva))

        val rapida = Logic.GeracaoNavegacao()
        val seguradaRapida = rapida.novaNavegacao()
        rapida.invalidar() // ler_rapido bloqueado
        assertFalse(rapida.aindaVale(seguradaRapida))
    }

    @Test
    fun invalidarUmAlvoNaoCancelaSeguradaDoOutro() {
        // Bloqueio no modo 2 nao cancela segurada da aba visivel
        // (e vice-versa): cada alvo tem a sua geracao.
        val ativa = Logic.GeracaoNavegacao()
        val rapida = Logic.GeracaoNavegacao()
        val seguradaAtiva = ativa.novaNavegacao()
        val seguradaRapida = rapida.novaNavegacao()
        rapida.invalidar()
        assertTrue(ativa.aindaVale(seguradaAtiva))
        assertFalse(rapida.aindaVale(seguradaRapida))
        ativa.invalidar()
        assertFalse(ativa.aindaVale(seguradaAtiva))
    }

    // -------- descarga de eventos: um agendamento (item 4)

    @Test
    fun descargaDeEventosAgendaSoNoPrimeiroSuprimido() {
        // registrarPagina agenda a descarga so com pendentes==1:
        // o segundo suprimido (e os seguintes) nao criam outro
        // runnable por chave/janela.
        assertTrue(Logic.deveAgendarDescargaEventos(1))
        assertFalse(Logic.deveAgendarDescargaEventos(2))
        assertFalse(Logic.deveAgendarDescargaEventos(3))
        assertFalse(Logic.deveAgendarDescargaEventos(10_000))
        assertFalse(Logic.deveAgendarDescargaEventos(0))
    }

    // ------------- pressao de memoria invalida o rapido

    @Test
    fun trimMemoryInvalidaSeguradaRapidaSemTocarNaAba() {
        // onTrimMemory invalida a geracao rapida antes de
        // destruir o WebView do modo 2: a segurada nao carrega
        // no rapido novo da proxima leitura. A aba visivel nao e
        // afetada pela pressao de memoria do modo 2.
        val ativa = Logic.GeracaoNavegacao()
        val rapida = Logic.GeracaoNavegacao()
        val seguradaAtiva = ativa.novaNavegacao()
        val seguradaRapida = rapida.novaNavegacao()
        rapida.invalidar() // onTrimMemory
        assertFalse(rapida.aindaVale(seguradaRapida))
        assertTrue(ativa.aindaVale(seguradaAtiva))
        // Leitura nova depois do trim vale normalmente.
        val leituraNova = rapida.novaNavegacao()
        assertTrue(rapida.aindaVale(leituraNova))
    }
}
