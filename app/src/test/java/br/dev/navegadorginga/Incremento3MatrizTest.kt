package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Matrizes em volume do incremento 3: toda tecla, todo botao,
 * todo contexto de menu, todo metodo CDP da automacao, toda
 * combinacao de modificadores.
 */
class Incremento3MatrizTest {

    @Test
    fun todaTeclaFisicaLetraDigito() {
        val t = Extensoes.TecladoFisico
        for (i in 0..25) {
            assertEquals(
                ('a' + i).toString(), t.tecla(29 + i, 0),
            )
            // Ctrl+letra so vira acao nas de navegador.
            val acao = t.acao(29 + i, t.META_CTRL, 0)
            if (('a' + i) in "twlr") {
                assertNotNull("ctrl+${'a' + i}", acao)
            }
        }
        for (i in 0..9) {
            assertEquals(i.toString(), t.tecla(7 + i, 0))
            assertEquals(
                if (i == 0) "zoom_padrao" else "aba_$i",
                t.acao(7 + i, t.META_CTRL, 0),
            )
        }
        for (n in 1..12) {
            assertEquals("F$n", t.tecla(130 + n, 0))
        }
    }

    @Test
    fun todaCombinacaoModificadoresFisicos() {
        val t = Extensoes.TecladoFisico
        val metas = listOf(
            t.META_SHIFT, t.META_ALT, t.META_CTRL, t.META_META,
        )
        for (mascara in 0 until 16) {
            var meta = 0
            var esperado = 0
            for ((indice, bit) in metas.withIndex()) {
                if (mascara and (1 shl indice) != 0) {
                    meta = meta or bit
                    esperado++
                }
            }
            assertEquals(
                esperado, t.modificadores(meta).size,
            )
        }
    }

    @Test
    fun todoBotaoMouseFisico() {
        val m = Extensoes.MouseFisico
        val gestos = mapOf(
            m.BOTAO_PRIMARIO to Extensoes.MouseFisico.Gesto.IGNORAR,
            m.BOTAO_SECUNDARIO to Extensoes.MouseFisico.Gesto.MENU_CONTEXTO,
            m.BOTAO_MEIO to Extensoes.MouseFisico.Gesto.CLIQUE_MEIO,
            m.BOTAO_VOLTAR to Extensoes.MouseFisico.Gesto.VOLTAR,
            m.BOTAO_AVANCAR to Extensoes.MouseFisico.Gesto.AVANCAR,
        )
        for ((botao, gesto) in gestos) {
            assertEquals(
                gesto, m.gesto(m.ACAO_BOTAO_PRESSIONAR, botao),
            )
            // Soltar nao dispara gesto novo.
            assertEquals(
                Extensoes.MouseFisico.Gesto.IGNORAR,
                m.gesto(m.ACAO_BOTAO_Soltar, botao),
            )
        }
    }

    @Test
    fun todoTipoMouseCdpComTodoBotao() {
        for (tipo in Extensoes.Debugger.TIPOS_MOUSE_CDP) {
            for (botao in Extensoes.Debugger.BOTOES_MOUSE_CDP) {
                val (params, erro) = Extensoes.Debugger
                    .prepararParamsCdp(
                        "Input.dispatchMouseEvent",
                        mapOf(
                            "type" to tipo, "x" to 100.0,
                            "y" to 200.0, "button" to botao,
                            "deltaY" to 120.0,
                        ),
                    )
                assertNull("$tipo/$botao: $erro", erro)
                assertNotNull(params)
            }
        }
    }

    @Test
    fun todaTeclaCdpComTodoModificador() {
        val teclas = listOf(
            "Enter", "Tab", "Escape", "Backspace", "Delete",
            "ArrowLeft", "ArrowRight", "Home", "End", "a", "Z",
            "5", "F5", " ",
        )
        for (tecla in teclas) {
            for (mascara in 0..15) {
                val (params, erro) = Extensoes.Debugger
                    .prepararParamsCdp(
                        "Input.dispatchKeyEvent",
                        mapOf(
                            "type" to "keyDown", "key" to tecla,
                            "modifiers" to mascara.toDouble(),
                        ),
                    )
                assertNull("$tecla/$mascara: $erro", erro)
                assertNotNull(
                    "$tecla sem VK",
                    params?.get("windowsVirtualKeyCode"),
                )
            }
        }
    }

    @Test
    fun todoContextoDeMenu() {
        val m = Extensoes.MenusContexto
        val completo = Extensoes.MenusContexto.ContextoClique(
            urlPagina = "https://exemplo.com/",
            urlLink = "https://exemplo.com/alvo",
            urlMidia = "https://exemplo.com/i.png",
            tipoMidia = "image",
            textoSelecao = "trecho",
            editavel = true,
        )
        for (contexto in m.CONTEXTOS_VALIDOS) {
            val item = mapOf<String, Any?>(
                "id" to "i-$contexto",
                "title" to "Item",
                "contexts" to listOf(contexto),
            )
            assertNull(
                contexto, m.validarCriacao(item, emptySet()),
            )
            val visivel = m.itemVisivel(item, completo)
            // Contextos que o clique completo tem: all, page,
            // frame, selection, link, editable, image.
            assertEquals(
                contexto,
                contexto in setOf(
                    "all", "page", "frame", "selection", "link",
                    "editable", "image",
                ),
                visivel,
            )
        }
    }

    @Test
    fun todoMetodoCdpDaAutomacaoPrepara() {
        val casos = mapOf<String, Map<String, Any?>?>(
            "Page.enable" to null,
            "Page.reload" to mapOf("ignoreCache" to true),
            "Page.navigate" to mapOf(
                "url" to "https://exemplo.com/",
            ),
            "Page.captureScreenshot" to mapOf(
                "format" to "png", "captureBeyondViewport" to true,
            ),
            "Runtime.enable" to null,
            "Runtime.evaluate" to mapOf(
                "expression" to "document.title",
                "returnByValue" to true,
            ),
            "Network.enable" to null,
            "DOM.enable" to null,
            "DOM.getDocument" to mapOf("depth" to -1.0),
            "Accessibility.enable" to null,
            "Accessibility.getFullAXTree" to null,
            "Emulation.setDeviceMetricsOverride" to mapOf(
                "width" to 1280.0, "height" to 800.0,
                "deviceScaleFactor" to 1.0, "mobile" to false,
            ),
            "Emulation.setUserAgentOverride" to mapOf(
                "userAgent" to "Mozilla/5.0 (X11; Linux x86_64)",
            ),
            "Input.dispatchMouseEvent" to mapOf(
                "type" to "mouseMoved", "x" to 1.0, "y" to 1.0,
            ),
            "Input.dispatchKeyEvent" to mapOf(
                "type" to "keyDown", "key" to "a",
            ),
            "Input.insertText" to mapOf("text" to "texto"),
            "Target.setAutoAttach" to mapOf(
                "autoAttach" to true, "waitForDebuggerOnStart" to false,
            ),
        )
        for ((metodo, params) in casos) {
            assertTrue(
                metodo, Extensoes.Debugger.metodoPermitido(metodo),
            )
            val (prontos, erro) = Extensoes.Debugger
                .prepararParamsCdp(metodo, params)
            assertNull("$metodo: $erro", erro)
            assertNotNull(metodo, prontos)
            val (comando, erroComando) = Extensoes.Debugger
                .montarComando(1, metodo, prontos)
            assertNull("$metodo: $erroComando", erroComando)
            assertNotNull(comando)
        }
    }

    @Test
    fun screenshotTodoFormatoEQualidade() {
        for (formato in listOf("png", "jpeg", "webp")) {
            for (qualidade in listOf(0, 50, 100)) {
                val (_, erro) = Extensoes.Debugger
                    .prepararParamsCdp(
                        "Page.captureScreenshot",
                        mapOf(
                            "format" to formato,
                            "quality" to qualidade.toDouble(),
                        ),
                    )
                assertNull("$formato/$qualidade", erro)
            }
        }
        assertNotNull(
            Extensoes.Debugger.prepararParamsCdp(
                "Page.captureScreenshot",
                mapOf("format" to "gif"),
            ).second
        )
    }

    @Test
    fun abasMuitasMoverEGrupos() {
        val registro = Extensoes.RegistroAbas()
        val ids = (1..10).map {
            registro.criar("https://exemplo.com/$it", it == 1).id
        }
        // Move cada uma para o fim, em ordem: volta ao inicio.
        for (id in ids) registro.mover(listOf(id), -1)
        assertEquals(ids, registro.abas.map { it.id })
        val grupo = registro.agrupar(ids.take(5), null)!!
        assertEquals(5, registro.consultar(grupoId = grupo.id).size)
        registro.moverGrupo(grupo.id, -1)
        assertEquals(
            ids.drop(5) + ids.take(5),
            registro.abas.map { it.id },
        )
        registro.remover(ids.take(5))
        assertEquals(
            listOf(grupo.id),
            registro.consumirGruposRemovidos().map { it.id },
        )
    }

    @Test
    fun navegacaoSpaSequenciaLonga() {
        val r = Extensoes.RastreadorNavegacao()
        r.comecou("https://exemplo.com/")
        r.terminou("https://exemplo.com/")
        var eventos = 0
        for (i in 1..20) {
            eventos += r.historicoAtualizado(
                "https://exemplo.com/pagina$i", false,
            ).size
            eventos += r.historicoAtualizado(
                "https://exemplo.com/pagina$i#secao", false,
            ).size
        }
        assertEquals(40, eventos)
    }

    @Test
    fun menuMuitosItensEArvore() {
        val m = Extensoes.MenusContexto
        val itens = mutableListOf<Map<String, Any?>>()
        itens += mapOf(
            "id" to "pai", "title" to "Pai",
            "contexts" to listOf("all"),
        )
        for (i in 1..20) {
            itens += mapOf(
                "id" to "filho$i", "title" to "Filho $i",
                "contexts" to listOf("all"),
                "parentId" to "pai",
            )
        }
        val menu = m.montarMenu(
            itens, Extensoes.MenusContexto.ContextoClique("https://exemplo.com/"),
        )
        assertEquals(21, menu.size)
        assertEquals(1, menu[1].profundidade)
        assertFalse(menu.any { it.titulo.isBlank() })
    }
}
