package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Terceira correcao pos-re-auditoria da 0.3.3: navegacao segurada
 * por DNS sem orfa (modo 2 e aba visivel), avaliarJs rechecando a
 * aba dentro do runnable, teto da resposta JS antes de
 * desembrulhar, resultado de acao em lista fechada e teto dos
 * mapas de eventos da pagina. Logica pura extraida para Logic;
 * WebView/servidor sao conferidos por compilacao e harness.
 */
class TerceiraCorrecao033Test {

    // ----------------------- navegacao segurada por DNS (geracao)

    @Test
    fun navegacaoNovaCancelaSeguradaAnterior() {
        // Link A segurado esperando DNS; link B (cache positivo,
        // loadUrl direto, qualquer navegacao nova) incrementa a
        // geracao: quando o DNS de A aprova, A nao carrega mais.
        val geracao = Logic.GeracaoNavegacao()
        val seguradaA = geracao.novaNavegacao()
        assertTrue(geracao.aindaVale(seguradaA))
        val navegacaoB = geracao.novaNavegacao()
        assertFalse(geracao.aindaVale(seguradaA))
        assertTrue(geracao.aindaVale(navegacaoB))
    }

    @Test
    fun limparEFecharSessaoInvalidamSeguradaDoModo2() {
        // limparWebViewRapido/fecharSessao chamam invalidar(): a
        // segurada do modo 2 nao carrega depois da limpeza/sessao.
        val geracaoRapida = Logic.GeracaoNavegacao()
        val segurada = geracaoRapida.novaNavegacao()
        geracaoRapida.invalidar()
        assertFalse(geracaoRapida.aindaVale(segurada))
        // Leitura nova depois da limpeza vale normalmente.
        val leituraNova = geracaoRapida.novaNavegacao()
        assertTrue(geracaoRapida.aindaVale(leituraNova))
    }

    @Test
    fun caminhoCachePositivoRechecaGeracaoAoExecutar() {
        // Cache positivo posta na UI thread: entre postar e rodar,
        // outra navegacao pode ter incrementado. A rechecagem no
        // instante de carregar usa a mesma aindaVale do caminho
        // assincrono de DNS.
        val geracao = Logic.GeracaoNavegacao()
        val postada = geracao.novaNavegacao()
        // UI thread ocupada; usuario clica outro link.
        geracao.novaNavegacao()
        assertFalse(geracao.aindaVale(postada))
    }

    // ------------------------- avaliarJs recheca a aba no runnable

    @Test
    fun efeitoComAbaTrocadaNaoExecuta() {
        assertEquals(
            Logic.RecusaEfeito.ABA_TROCOU,
            Logic.recusaEfeito(
                cancelado = false, sessaoValida = true,
                deadlineMs = 1_000_000, agoraMs = 0, abaVale = false,
            ),
        )
        assertNull(
            Logic.recusaEfeito(
                cancelado = false, sessaoValida = true,
                deadlineMs = 1_000_000, agoraMs = 0, abaVale = true,
            )
        )
    }

    @Test
    fun abaAindaValeExigeAtivaEmAbasEMesmoView() {
        assertTrue(Logic.abaAindaVale(3, 3, emAbas = true, mesmoView = true))
        // Trocou de aba.
        assertFalse(Logic.abaAindaVale(3, 4, emAbas = true, mesmoView = true))
        // Fechou a aba.
        assertFalse(Logic.abaAindaVale(3, 3, emAbas = false, mesmoView = true))
        // WebView recriado (processo de renderizacao morreu).
        assertFalse(Logic.abaAindaVale(3, 3, emAbas = true, mesmoView = false))
    }

    // --------------------- resultado de acao em lista fechada

    @Test
    fun resultadoAcaoDescartaCampoDesconhecidoEGigante() {
        val saneado = Logic.sanearResultadoAcao(
            mapOf(
                "ok" to true,
                "clicou" to "Comprar",
                // Pagina hostil pendurou campo que nao e da acao.
                "segredo" to "x".repeat(100_000),
                "html" to "<html>".repeat(10_000),
                "valor" to "senha-digitada",
            ),
            "clicou",
        )
        assertTrue(saneado.ok)
        assertEquals("clicou", saneado.detalheChave)
        assertEquals("Comprar", saneado.detalhe)
        assertNull(saneado.erro)
        assertNull(saneado.y)
    }

    @Test
    fun resultadoAcaoTetaErroEDetalheEValidaErroTipo() {
        val saneado = Logic.sanearResultadoAcao(
            mapOf(
                "ok" to false,
                "erro" to "e".repeat(5_000),
                "erro_tipo" to "TIPO HOSTIL com espacos e <script>",
                "campo" to "c".repeat(500),
                "truncado" to true,
            ),
            "campo",
        )
        assertFalse(saneado.ok)
        assertEquals(300, saneado.erro!!.length)
        // erro_tipo fora do formato conhecido nao passa.
        assertNull(saneado.erroTipo)
        assertEquals(80, saneado.detalhe!!.length)
        assertTrue(saneado.truncado)
    }

    @Test
    fun resultadoAcaoDetalheForaDaListaNaoPassa() {
        // Chave de detalhe que nao e clicou/campo/via/y: nada sai,
        // mesmo se o JS devolveu o campo.
        val saneado = Logic.sanearResultadoAcao(
            mapOf("ok" to true, "valor" to "abc", "via" to "botao"),
            "valor",
        )
        assertNull(saneado.detalheChave)
        assertNull(saneado.detalhe)
        // via conhecido passa.
        val envio = Logic.sanearResultadoAcao(
            mapOf("ok" to true, "via" to "botao"),
            "via",
        )
        assertEquals("via", envio.detalheChave)
        assertEquals("botao", envio.detalhe)
    }

    @Test
    fun resultadoRolarYTetadoESemNaN() {
        val rolou = Logic.sanearResultadoAcao(
            mapOf("ok" to true, "y" to 1234.7),
            "y",
        )
        assertEquals(1234L, rolou.y)
        val gigante = Logic.sanearResultadoAcao(
            mapOf("ok" to true, "y" to 1e18),
            "y",
        )
        assertEquals(10_000_000L, gigante.y)
        val nan = Logic.sanearResultadoAcao(
            mapOf("ok" to true, "y" to Double.NaN),
            "y",
        )
        assertNull(nan.y)
        val negativo = Logic.sanearResultadoAcao(
            mapOf("ok" to true, "y" to -50.0),
            "y",
        )
        assertEquals(0L, negativo.y)
    }

    // --------------------------- teto dos eventos da pagina

    @Test
    fun mapaEventosPaginaTemTetoComDespejoDoMaisAntigo() {
        val mapa = mutableMapOf<String, Long>()
        for (i in 0 until Logic.MAX_EVENTOS_PAGINA_CHAVES) {
            Logic.garantirEspacoMapaTetado(mapa, "tipo|host$i.com")
            mapa["tipo|host$i.com"] = i.toLong()
        }
        assertEquals(Logic.MAX_EVENTOS_PAGINA_CHAVES, mapa.size)
        // Chave nova alem do teto: despeja a mais antiga, tamanho
        // continua no teto (nunca cresce sem limite).
        Logic.garantirEspacoMapaTetado(mapa, "tipo|novo.com")
        mapa["tipo|novo.com"] = 999L
        assertEquals(Logic.MAX_EVENTOS_PAGINA_CHAVES, mapa.size)
        assertFalse(mapa.containsKey("tipo|host0.com"))
        assertTrue(mapa.containsKey("tipo|novo.com"))
        // Chave que ja existe nao despeja ninguem.
        Logic.garantirEspacoMapaTetado(mapa, "tipo|novo.com")
        assertEquals(Logic.MAX_EVENTOS_PAGINA_CHAVES, mapa.size)
        assertTrue(mapa.containsKey("tipo|host1.com"))
    }
}
