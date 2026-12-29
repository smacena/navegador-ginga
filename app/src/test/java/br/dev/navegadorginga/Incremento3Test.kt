package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Incremento 3 (0.6.0): CDP confiavel + comportamento tipo PC.
 * Matrizes de mouse/teclado, mapeamento aba->alvo sem
 * ambiguidade, params CDP validados/normalizados, timeout e
 * reconexao simulados, menus de contexto, webNavigation SPA,
 * abas/grupos/janelas.
 */
class Incremento3Test {

    private fun alvo(
        id: String, url: String, titulo: String, tipo: String = "page",
    ): Map<String, Any?> = mapOf(
        "id" to id, "type" to tipo, "url" to url, "title" to titulo,
        "webSocketDebuggerUrl" to "ws://localhost/devtools/page/$id",
    )

    // -------------------------------------------- alvo CDP

    @Test
    fun marcadorDesambiguaDuasAbasMesmaUrlETitulo() {
        val alvos = listOf(
            alvo("A", "https://exemplo.com/", "Mesmo"),
            alvo("B", "https://exemplo.com/", "ginga-marcador-xyz"),
            alvo("C", "https://exemplo.com/", "Mesmo"),
        )
        // Sem marcador: ambiguo, nao chuta.
        assertNull(
            Extensoes.Debugger.escolherAlvo(
                alvos, "https://exemplo.com/", "Mesmo",
            )
        )
        val achado = Extensoes.Debugger
            .escolherAlvoPorMarcador(alvos, "ginga-marcador-xyz")
        assertEquals("B", achado?.get("id"))
    }

    @Test
    fun marcadorAusenteOuDuplicadoNaoChuta() {
        val alvos = listOf(
            alvo("A", "https://a.com/", "M"),
            alvo("B", "https://b.com/", "M"),
            alvo("C", "https://c.com/", "outro", tipo = "other"),
        )
        assertNull(
            Extensoes.Debugger.escolherAlvoPorMarcador(alvos, "M")
        )
        assertNull(
            Extensoes.Debugger.escolherAlvoPorMarcador(alvos, "nada")
        )
        assertNull(
            Extensoes.Debugger.escolherAlvoPorMarcador(alvos, "")
        )
    }

    @Test
    fun alvoPorIdTargetId() {
        val alvos = listOf(alvo("A", "https://a.com/", "A"))
        assertEquals(
            "A",
            Extensoes.Debugger.escolherAlvoPorId(alvos, "A")?.get("id"),
        )
        assertNull(Extensoes.Debugger.escolherAlvoPorId(alvos, "Z"))
        assertNull(Extensoes.Debugger.escolherAlvoPorId(alvos, ""))
    }

    @Test
    fun versaoDebugger() {
        assertTrue(Extensoes.Debugger.versaoDebuggerValida("1.3"))
        assertTrue(Extensoes.Debugger.versaoDebuggerValida("1"))
        assertTrue(Extensoes.Debugger.versaoDebuggerValida(null))
        assertFalse(Extensoes.Debugger.versaoDebuggerValida("x"))
        assertFalse(Extensoes.Debugger.versaoDebuggerValida("9.9"))
        assertFalse(Extensoes.Debugger.versaoDebuggerValida("1.2.3"))
    }

    @Test
    fun prazosPorMetodo() {
        assertEquals(
            10_000L,
            Extensoes.Debugger.prazoCdpMs("Input.dispatchMouseEvent"),
        )
        assertEquals(
            30_000L,
            Extensoes.Debugger.prazoCdpMs("Page.captureScreenshot"),
        )
        assertEquals(
            10_000L, Extensoes.Debugger.prazoCdpMs("Network.enable"),
        )
        assertTrue(
            Extensoes.Debugger.prazoCdpMs("Runtime.evaluate") > 0
        )
    }

    // -------------------------------------------- params CDP

    private fun preparar(
        metodo: String, params: Map<String, Any?>?,
    ) = Extensoes.Debugger.prepararParamsCdp(metodo, params)

    @Test
    fun mouseHoverMove() {
        val (params, erro) = preparar(
            "Input.dispatchMouseEvent",
            mapOf("type" to "mouseMoved", "x" to 10.0, "y" to 20.0),
        )
        assertNull(erro)
        assertEquals("none", params?.get("button"))
        assertEquals(0, params?.get("clickCount"))
        assertEquals(0, params?.get("buttons"))
        assertEquals("mouse", params?.get("pointerType"))
    }

    @Test
    fun mouseCliquesBotoes() {
        for ((botao, bits) in listOf(
            "left" to 1, "right" to 2, "middle" to 4,
            "back" to 8, "forward" to 16,
        )) {
            val (params, erro) = preparar(
                "Input.dispatchMouseEvent",
                mapOf(
                    "type" to "mousePressed", "x" to 1.0, "y" to 2.0,
                    "button" to botao,
                ),
            )
            assertNull("$botao: $erro", erro)
            assertEquals(botao, bits, params?.get("buttons"))
            assertEquals(1, params?.get("clickCount"))
        }
        val (soltar, _) = preparar(
            "Input.dispatchMouseEvent",
            mapOf(
                "type" to "mouseReleased", "x" to 1.0, "y" to 2.0,
                "button" to "left",
            ),
        )
        assertEquals(0, soltar?.get("buttons"))
    }

    @Test
    fun mouseDuploERoda() {
        val (duplo, erroDuplo) = preparar(
            "Input.dispatchMouseEvent",
            mapOf(
                "type" to "mousePressed", "x" to 5.0, "y" to 5.0,
                "button" to "left", "clickCount" to 2.0,
            ),
        )
        assertNull(erroDuplo)
        assertEquals(2.0, duplo?.get("clickCount"))
        val (roda, erroRoda) = preparar(
            "Input.dispatchMouseEvent",
            mapOf(
                "type" to "mouseWheel", "x" to 5.0, "y" to 5.0,
                "deltaY" to -240.0,
            ),
        )
        assertNull(erroRoda)
        assertEquals(-240.0, roda?.get("deltaY"))
        assertEquals(0.0, roda?.get("deltaX"))
    }

    @Test
    fun mouseInvalidoRecusaComErroClaro() {
        val casos = listOf(
            mapOf<String, Any?>("x" to 1.0, "y" to 1.0),
            mapOf("type" to "voar", "x" to 1.0, "y" to 1.0),
            mapOf("type" to "mouseMoved", "y" to 1.0),
            mapOf(
                "type" to "mouseMoved", "x" to Double.NaN, "y" to 1.0,
            ),
            mapOf(
                "type" to "mousePressed", "x" to 1.0, "y" to 1.0,
                "button" to "quinto",
            ),
            mapOf(
                "type" to "mousePressed", "x" to 1.0, "y" to 1.0,
                "clickCount" to 9.0,
            ),
            mapOf(
                "type" to "mouseMoved", "x" to 1.0, "y" to 1.0,
                "modifiers" to 99.0,
            ),
        )
        for (caso in casos) {
            val (params, erro) =
                preparar("Input.dispatchMouseEvent", caso)
            assertNull("params devia ser null: $caso", params)
            assertNotNull("erro devia existir: $caso", erro)
        }
    }

    @Test
    fun teclaCompletaKeyCodeVk() {
        val (params, erro) = preparar(
            "Input.dispatchKeyEvent",
            mapOf("type" to "keyDown", "key" to "Enter"),
        )
        assertNull(erro)
        assertEquals("Enter", params?.get("code"))
        assertEquals(13, params?.get("windowsVirtualKeyCode"))
        val (letra, _) = preparar(
            "Input.dispatchKeyEvent",
            mapOf(
                "type" to "keyDown", "code" to "KeyT",
                "modifiers" to 2.0,
            ),
        )
        assertEquals("t", letra?.get("key"))
        assertEquals(84, letra?.get("windowsVirtualKeyCode"))
    }

    @Test
    fun teclaCharEUnicode() {
        val (params, erro) = preparar(
            "Input.dispatchKeyEvent",
            mapOf("type" to "char", "key" to "ç"),
        )
        assertNull(erro)
        assertEquals("ç", params?.get("text"))
        assertEquals("ç", params?.get("unmodifiedText"))
        val (texto, erroTexto) = preparar(
            "Input.insertText", mapOf("text" to "olá 😀 mundo"),
        )
        assertNull(erroTexto)
        assertEquals("olá 😀 mundo", texto?.get("text"))
        val (_, erroGrande) = preparar(
            "Input.insertText",
            mapOf("text" to "x".repeat(100_001)),
        )
        assertNotNull(erroGrande)
    }

    @Test
    fun teclaInvalidaRecusa() {
        for (caso in listOf(
            mapOf<String, Any?>("key" to "a"),
            mapOf("type" to "apertar", "key" to "a"),
            mapOf("type" to "keyDown"),
            mapOf(
                "type" to "keyDown", "key" to "a",
                "windowsVirtualKeyCode" to 999.0,
            ),
            mapOf(
                "type" to "keyDown", "key" to "a",
                "modifiers" to -1.0,
            ),
        )) {
            val (params, erro) =
                preparar("Input.dispatchKeyEvent", caso)
            assertNull(params)
            assertNotNull(erro)
        }
    }

    @Test
    fun screenshotValidacao() {
        val (ok, erro) = preparar(
            "Page.captureScreenshot", mapOf("format" to "jpeg", "quality" to 80.0),
        )
        assertNull(erro)
        assertEquals("jpeg", ok?.get("format"))
        val (padrao, _) = preparar("Page.captureScreenshot", null)
        assertEquals("png", padrao?.get("format"))
        for (caso in listOf(
            mapOf<String, Any?>("format" to "bmp"),
            mapOf("quality" to 101.0),
            mapOf(
                "clip" to mapOf(
                    "x" to 0.0, "y" to 0.0,
                    "width" to -5.0, "height" to 10.0,
                ),
            ),
        )) {
            val (params, erroCaso) =
                preparar("Page.captureScreenshot", caso)
            assertNull(params)
            assertNotNull(erroCaso)
        }
    }

    @Test
    fun navegarSoHttpHttps() {
        assertNull(
            preparar(
                "Page.navigate",
                mapOf("url" to "https://exemplo.com/"),
            ).second
        )
        assertNull(
            preparar(
                "Page.navigate", mapOf("url" to "about:blank"),
            ).second
        )
        for (url in listOf(
            "file:///etc/passwd", "javascript:alert(1)",
            "data:text/html,oi", "chrome://settings", "",
        )) {
            assertNotNull(
                url,
                preparar("Page.navigate", mapOf("url" to url)).second,
            )
        }
    }

    @Test
    fun evaluateEEmulationValidacao() {
        assertNull(
            preparar(
                "Runtime.evaluate",
                mapOf("expression" to "1+1", "returnByValue" to true),
            ).second
        )
        assertNotNull(preparar("Runtime.evaluate", emptyMap()).second)
        assertNull(
            preparar(
                "Emulation.setDeviceMetricsOverride",
                mapOf(
                    "width" to 1280.0, "height" to 800.0,
                    "deviceScaleFactor" to 1.0, "mobile" to false,
                ),
            ).second
        )
        assertNotNull(
            preparar(
                "Emulation.setDeviceMetricsOverride",
                mapOf("width" to 99999.0),
            ).second
        )
        // Dominio conhecido sem validacao especifica passa.
        assertNull(
            preparar("Network.enable", emptyMap()).second
        )
        assertNull(
            preparar("DOM.getDocument", mapOf("depth" to -1.0)).second
        )
        assertNull(
            preparar("Accessibility.getFullAXTree", null).second
        )
    }

    @Test
    fun metodosAutomacaoDominioPermitido() {
        for (metodo in listOf(
            "Input.dispatchMouseEvent", "Input.dispatchKeyEvent",
            "Input.insertText", "Page.captureScreenshot",
            "Page.navigate", "Page.reload", "Runtime.evaluate",
            "DOM.getDocument", "DOM.querySelector",
            "Accessibility.getFullAXTree",
            "Emulation.setDeviceMetricsOverride",
            "Emulation.setUserAgentOverride",
            "Network.enable", "Page.enable", "Runtime.enable",
            "Target.setAutoAttach", "Target.getTargets",
        )) {
            assertTrue(metodo, Extensoes.Debugger.metodoPermitido(metodo))
        }
        assertFalse(Extensoes.Debugger.metodoPermitido("Inventado.x"))
        assertFalse(Extensoes.Debugger.metodoPermitido("semPonto"))
    }

    // --------------------------------- registro/timeout/reconexao

    @Test
    fun registroComandosPrazoEVencidos() {
        val registro = Extensoes.Debugger.RegistroComandos()
        val idMouse = registro.registrar(
            "Input.dispatchMouseEvent", 1_000,
        )!!
        val idFoto = registro.registrar(
            "Page.captureScreenshot", 1_000,
        )!!
        assertTrue(idFoto > idMouse)
        assertEquals(2, registro.quantidade())
        // Mouse vence em 10 s; foto ainda nao.
        val vencidos = registro.vencidos(11_500)
        assertEquals(listOf(idMouse), vencidos.map { it.first })
        assertEquals(1, registro.quantidade())
        // Resposta tardia do vencido nao vale de novo.
        assertFalse(registro.responder(idMouse))
        assertTrue(registro.responder(idFoto))
        assertFalse(registro.responder(idFoto)) // duplicada
    }

    @Test
    fun registroComandosFecharTodosUmaVez() {
        val registro = Extensoes.Debugger.RegistroComandos()
        registro.registrar("Runtime.evaluate", 0)
        registro.registrar("Network.enable", 0)
        assertEquals(2, registro.fecharTodos().size)
        assertEquals(0, registro.fecharTodos().size)
        assertEquals(0, registro.quantidade())
    }

    @Test
    fun registroComandosTetoPendentes() {
        val registro = Extensoes.Debugger.RegistroComandos()
        repeat(Extensoes.Debugger.MAX_PENDENTES_CDP) {
            assertNotNull(registro.registrar("Runtime.evaluate", 0))
        }
        assertNull(registro.registrar("Runtime.evaluate", 0))
    }

    @Test
    fun politicaReconexao() {
        val r = Extensoes.Debugger.Reconexao
        assertTrue(r.deveTentar(1, depuracaoLigada = true, fechamentoPedido = false))
        assertTrue(r.deveTentar(3, depuracaoLigada = true, fechamentoPedido = false))
        assertFalse(r.deveTentar(4, depuracaoLigada = true, fechamentoPedido = false))
        assertFalse(r.deveTentar(1, depuracaoLigada = false, fechamentoPedido = false))
        assertFalse(r.deveTentar(1, depuracaoLigada = true, fechamentoPedido = true))
        assertTrue(r.esperaMs(1) < r.esperaMs(2))
        assertTrue(r.esperaMs(2) < r.esperaMs(3))
    }

    @Test
    fun limitadorEventos() {
        val limitador = Extensoes.Debugger.LimitadorEventos(3)
        assertTrue(limitador.permitir(0))
        assertTrue(limitador.permitir(100))
        assertTrue(limitador.permitir(200))
        assertFalse(limitador.permitir(300))
        assertEquals(1L, limitador.descartados)
        assertTrue(limitador.permitir(1_100)) // janela nova
    }

    @Test
    fun comandosEnableParaReplay() {
        for (metodo in listOf(
            "Page.enable", "Runtime.enable", "Network.enable",
            "DOM.enable", "Target.setAutoAttach",
        )) {
            assertTrue(metodo, Extensoes.Debugger.ehComandoEnable(metodo))
        }
        for (metodo in listOf(
            "Page.navigate", "Input.dispatchMouseEvent",
            "Network.disable",
        )) {
            assertFalse(metodo, Extensoes.Debugger.ehComandoEnable(metodo))
        }
    }

    // -------------------------------------------- teclas de PC

    @Test
    fun tabelaTeclasLetrasDigitosFuncao() {
        for (c in 'a'..'z') {
            val info = Extensoes.infoTecla(c.toString(), null)!!
            assertEquals("Key" + c.uppercaseChar(), info.code)
            assertEquals(c.uppercaseChar().code, info.virtualKeyCode)
        }
        for (c in '0'..'9') {
            val info = Extensoes.infoTecla(c.toString(), null)!!
            assertEquals("Digit$c", info.code)
        }
        for (n in 1..12) {
            val info = Extensoes.infoTecla("F$n", null)!!
            assertEquals(111 + n, info.virtualKeyCode)
            assertEquals(info, Extensoes.infoTecla(null, "F$n"))
        }
    }

    @Test
    fun tabelaTeclasEspeciais() {
        val esperadas = mapOf(
            "Enter" to 13, "Tab" to 9, "Escape" to 27,
            "Backspace" to 8, "Delete" to 46, "Home" to 36,
            "End" to 35, "PageUp" to 33, "PageDown" to 34,
            "ArrowLeft" to 37, "ArrowUp" to 38,
            "ArrowRight" to 39, "ArrowDown" to 40,
            "Shift" to 16, "Control" to 17, "Alt" to 18,
        )
        for ((tecla, vk) in esperadas) {
            assertEquals(tecla, vk, Extensoes.infoTecla(tecla, null)?.virtualKeyCode)
            assertEquals(
                tecla,
                Extensoes.infoTecla(tecla, null),
                Extensoes.infoTecla(null, tecla),
            )
        }
        assertNull(Extensoes.infoTecla("TeclaInventada", null))
        assertNull(Extensoes.infoTecla(null, null))
    }

    @Test
    fun mascaraModificadoresIdaEVolta() {
        for (mascara in 0..15) {
            assertEquals(
                mascara,
                Extensoes.mascaraModificadores(
                    Extensoes.nomesModificadores(mascara)
                ),
            )
        }
        assertEquals(2 + 8, Extensoes.mascaraModificadores(setOf("ctrl", "shift")))
        assertEquals(1, Extensoes.mascaraModificadores(setOf("alt")))
        assertEquals(4, Extensoes.mascaraModificadores(setOf("meta")))
    }

    @Test
    fun atalhosPcCompletos() {
        val ctrl = setOf("ctrl")
        assertEquals("nova_aba", Extensoes.acaoAtalho("t", ctrl))
        assertEquals(
            "reabrir_aba",
            Extensoes.acaoAtalho("t", setOf("ctrl", "shift")),
        )
        assertEquals("fechar_aba", Extensoes.acaoAtalho("w", ctrl))
        assertEquals("foco_endereco", Extensoes.acaoAtalho("l", ctrl))
        assertEquals("recarregar", Extensoes.acaoAtalho("r", ctrl))
        assertEquals("proxima_aba", Extensoes.acaoAtalho("Tab", ctrl))
        assertEquals(
            "aba_anterior",
            Extensoes.acaoAtalho("Tab", setOf("ctrl", "shift")),
        )
        for (n in 1..9) {
            assertEquals(
                "aba_$n", Extensoes.acaoAtalho(n.toString(), ctrl),
            )
        }
        assertEquals("zoom_mais", Extensoes.acaoAtalho("+", ctrl))
        assertEquals("zoom_menos", Extensoes.acaoAtalho("-", ctrl))
        assertEquals("zoom_padrao", Extensoes.acaoAtalho("0", ctrl))
        assertEquals(
            "voltar", Extensoes.acaoAtalho("ArrowLeft", setOf("alt")),
        )
        assertEquals(
            "avancar", Extensoes.acaoAtalho("ArrowRight", setOf("alt")),
        )
        assertEquals("cancelar", Extensoes.acaoAtalho("Escape", emptySet()))
        assertNull(Extensoes.acaoAtalho("t", emptySet()))
        assertNull(Extensoes.acaoAtalho("Enter", emptySet()))
    }

    // --------------------------------- mouse/teclado fisicos

    @Test
    fun mouseFisicoGestos() {
        val m = Extensoes.MouseFisico
        assertEquals(
            Extensoes.MouseFisico.Gesto.HOVER, m.gesto(m.ACAO_HOVER_MOVER, 0),
        )
        assertEquals(
            Extensoes.MouseFisico.Gesto.MENU_CONTEXTO,
            m.gesto(m.ACAO_BOTAO_PRESSIONAR, m.BOTAO_SECUNDARIO),
        )
        assertEquals(
            Extensoes.MouseFisico.Gesto.CLIQUE_MEIO,
            m.gesto(m.ACAO_BOTAO_PRESSIONAR, m.BOTAO_MEIO),
        )
        assertEquals(
            Extensoes.MouseFisico.Gesto.VOLTAR,
            m.gesto(m.ACAO_BOTAO_PRESSIONAR, m.BOTAO_VOLTAR),
        )
        assertEquals(
            Extensoes.MouseFisico.Gesto.AVANCAR,
            m.gesto(m.ACAO_BOTAO_PRESSIONAR, m.BOTAO_AVANCAR),
        )
        assertEquals(Extensoes.MouseFisico.Gesto.RODA, m.gesto(m.ACAO_ROLAR, 0))
        assertEquals(Extensoes.MouseFisico.Gesto.IGNORAR, m.gesto(m.ACAO_HOVER_SAIR, 0))
        assertEquals(
            Extensoes.BotaoMouse.DIREITO, m.botaoMouse(m.BOTAO_SECUNDARIO),
        )
        assertEquals(-100.0, m.deltaYDaRoda(1f), 0.001)
        assertEquals(100.0, m.deltaYDaRoda(-1f), 0.001)
    }

    @Test
    fun tooltipComTeto() {
        assertNull(Extensoes.MouseFisico.tituloTooltip(null))
        assertNull(Extensoes.MouseFisico.tituloTooltip("  "))
        assertEquals(
            "Abrir", Extensoes.MouseFisico.tituloTooltip(" Abrir "),
        )
        assertEquals(
            200,
            Extensoes.MouseFisico.tituloTooltip("x".repeat(500))?.length,
        )
    }

    @Test
    fun tecladoFisicoAtalhos() {
        val t = Extensoes.TecladoFisico
        // KEYCODE_T = 48, KEYCODE_W=51, L=40, R=46, TAB=61
        assertEquals("nova_aba", t.acao(48, t.META_CTRL, 0))
        assertEquals(
            "reabrir_aba", t.acao(48, t.META_CTRL or t.META_SHIFT, 0),
        )
        assertEquals("fechar_aba", t.acao(51, t.META_CTRL, 0))
        assertEquals("foco_endereco", t.acao(40, t.META_CTRL, 0))
        assertEquals("recarregar", t.acao(46, t.META_CTRL, 0))
        assertEquals("proxima_aba", t.acao(61, t.META_CTRL, 0))
        assertEquals("recarregar", t.acao(135, 0, 0)) // F5
        assertEquals("cancelar", t.acao(111, 0, 0)) // ESCAPE
        assertNull(t.acao(66, 0, 0)) // ENTER vai para a pagina
        assertNull(t.acao(62, 0, 0)) // SPACE idem
        assertEquals(
            setOf("ctrl", "shift"),
            t.modificadores(t.META_CTRL or t.META_SHIFT),
        )
        assertEquals("ç", t.tecla(9999, 'ç'.code))
    }

    // -------------------------------------------- menus

    private fun itemMenu(
        id: String,
        titulo: String = "Item $id",
        contextos: List<String> = listOf("page"),
        extra: Map<String, Any?> = emptyMap(),
    ): Map<String, Any?> = mapOf(
        "id" to id, "title" to titulo, "contexts" to contextos,
    ) + extra

    @Test
    fun menuValidacaoCriacao() {
        val m = Extensoes.MenusContexto
        assertNull(m.validarCriacao(itemMenu("a"), emptySet()))
        assertNotNull(m.validarCriacao(itemMenu("a"), setOf("a")))
        assertNotNull(
            m.validarCriacao(
                itemMenu("b", contextos = listOf("inventado")),
                emptySet(),
            )
        )
        assertNotNull(
            m.validarCriacao(
                mapOf("id" to "c", "type" to "separator2"),
                emptySet(),
            )
        )
        assertNull(
            m.validarCriacao(
                mapOf("id" to "s", "type" to "separator"),
                emptySet(),
            )
        )
        assertNotNull(
            m.validarCriacao(
                itemMenu("f", extra = mapOf("parentId" to "pai")),
                emptySet(),
            )
        )
        assertNull(
            m.validarCriacao(
                itemMenu("f", extra = mapOf("parentId" to "pai")),
                setOf("pai"),
            )
        )
        assertNotNull(
            m.validarCriacao(
                itemMenu(
                    "g",
                    extra = mapOf(
                        "documentUrlPatterns" to listOf("lixo"),
                    ),
                ),
                emptySet(),
            )
        )
    }

    @Test
    fun menuFiltroPorContexto() {
        val m = Extensoes.MenusContexto
        val itens = listOf(
            itemMenu("pagina"),
            itemMenu("link", contextos = listOf("link")),
            itemMenu("imagem", contextos = listOf("image")),
            itemMenu("selecao", contextos = listOf("selection")),
            itemMenu("editavel", contextos = listOf("editable")),
            itemMenu("tudo", contextos = listOf("all")),
            itemMenu(
                "oculto",
                extra = mapOf("visible" to false),
            ),
        )
        val soPagina = m.montarMenu(
            itens, Extensoes.MenusContexto.ContextoClique("https://exemplo.com/"),
        ).map { it.item["id"] }
        assertEquals(listOf("pagina", "tudo"), soPagina)
        val comLink = m.montarMenu(
            itens,
            Extensoes.MenusContexto.ContextoClique(
                "https://exemplo.com/",
                urlLink = "https://exemplo.com/alvo",
            ),
        ).map { it.item["id"] }
        assertTrue("link" in comLink)
        val completo = m.montarMenu(
            itens,
            Extensoes.MenusContexto.ContextoClique(
                "https://exemplo.com/",
                urlLink = "https://exemplo.com/alvo",
                urlMidia = "https://exemplo.com/i.png",
                tipoMidia = "image",
                textoSelecao = "trecho",
                editavel = true,
            ),
        ).map { it.item["id"] }
        assertEquals(6, completo.size)
        assertFalse("oculto" in completo)
    }

    @Test
    fun menuPadroesDeUrl() {
        val m = Extensoes.MenusContexto
        val item = itemMenu(
            "soExemplo",
            extra = mapOf(
                "documentUrlPatterns" to
                    listOf("https://*.exemplo.com/*"),
            ),
        )
        assertTrue(
            m.itemVisivel(
                item, Extensoes.MenusContexto.ContextoClique("https://a.exemplo.com/x"),
            )
        )
        assertFalse(
            m.itemVisivel(
                item, Extensoes.MenusContexto.ContextoClique("https://outro.com/x"),
            )
        )
        val itemLink = itemMenu(
            "linkPdf",
            contextos = listOf("link"),
            extra = mapOf(
                "targetUrlPatterns" to listOf("https://*/*.pdf"),
            ),
        )
        assertTrue(
            m.itemVisivel(
                itemLink,
                Extensoes.MenusContexto.ContextoClique(
                    "https://a.com/",
                    urlLink = "https://a.com/doc.pdf",
                ),
            )
        )
        assertFalse(
            m.itemVisivel(
                itemLink,
                Extensoes.MenusContexto.ContextoClique(
                    "https://a.com/",
                    urlLink = "https://a.com/doc.html",
                ),
            )
        )
    }

    @Test
    fun menuArvoreETituloSelecao() {
        val m = Extensoes.MenusContexto
        val itens = listOf(
            itemMenu("pai", titulo = "Muse"),
            itemMenu(
                "filho", titulo = "Perguntar sobre \"%s\"",
                contextos = listOf("selection"),
                extra = mapOf("parentId" to "pai"),
            ),
            itemMenu(
                "neto", titulo = "Neto",
                extra = mapOf("parentId" to "filho"),
            ),
            itemMenu(
                "orfao", titulo = "Orfao",
                extra = mapOf("parentId" to "sumiu"),
            ),
        )
        val menu = m.montarMenu(
            itens,
            Extensoes.MenusContexto.ContextoClique(
                "https://exemplo.com/", textoSelecao = "gatos",
            ),
        )
        assertEquals(
            listOf("pai", "filho", "neto"),
            menu.map { it.item["id"] },
        )
        assertEquals(listOf(0, 1, 2), menu.map { it.profundidade })
        assertEquals("Perguntar sobre \"gatos\"", menu[1].titulo)
    }

    @Test
    fun menuInfoClique() {
        val m = Extensoes.MenusContexto
        val info = m.infoClique(
            itemMenu(
                "x",
                extra = mapOf(
                    "type" to "checkbox", "checked" to false,
                    "parentId" to "pai",
                ),
            ),
            Extensoes.MenusContexto.ContextoClique(
                "https://exemplo.com/pagina",
                urlLink = "https://exemplo.com/alvo",
                textoSelecao = "trecho",
                editavel = true,
                idAba = 7,
            ),
        )
        assertEquals("x", info["menuItemId"])
        assertEquals("pai", info["parentMenuItemId"])
        assertEquals("https://exemplo.com/alvo", info["linkUrl"])
        assertEquals("https://exemplo.com/pagina", info["pageUrl"])
        assertEquals("trecho", info["selectionText"])
        assertEquals(true, info["editable"])
        assertEquals(false, info["wasChecked"])
        assertEquals(true, info["checked"])
    }

    // -------------------------------------------- webNavigation

    @Test
    fun navegacaoSpaEFragmento() {
        val r = Extensoes.RastreadorNavegacao()
        r.comecou("https://exemplo.com/app")
        r.terminou("https://exemplo.com/app")
        assertEquals(
            listOf("onHistoryStateUpdated"),
            r.historicoAtualizado(
                "https://exemplo.com/app/outra", false,
            ),
        )
        assertEquals(
            listOf("onReferenceFragmentUpdated"),
            r.historicoAtualizado(
                "https://exemplo.com/app/outra#secao", false,
            ),
        )
        assertEquals(
            emptyList<String>(),
            r.historicoAtualizado(
                "https://exemplo.com/app/outra#secao", false,
            ),
        )
    }

    @Test
    fun navegacaoDocumentoNaoEhSpa() {
        val r = Extensoes.RastreadorNavegacao()
        r.comecou("https://exemplo.com/a")
        // Durante a carga, historico nao vira history-state.
        assertEquals(
            emptyList<String>(),
            r.historicoAtualizado("https://exemplo.com/b", false),
        )
        r.terminou("https://exemplo.com/b")
        assertEquals(
            emptyList<String>(),
            r.historicoAtualizado("https://exemplo.com/b", true),
        )
    }

    @Test
    fun erroNavegacaoChrome() {
        assertEquals(
            "net::ERR_NAME_NOT_RESOLVED",
            Extensoes.erroNavegacaoChrome(-2),
        )
        assertEquals(
            "net::ERR_TIMED_OUT", Extensoes.erroNavegacaoChrome(-8),
        )
        assertEquals(
            "net::ERR_FAILED", Extensoes.erroNavegacaoChrome(-999),
        )
    }

    // -------------------------------------------- abas/grupos

    @Test
    fun abasMoverEOnMoved() {
        val registro = Extensoes.RegistroAbas()
        val a = registro.criar("https://a.com/", true)
        val b = registro.criar("https://b.com/", false)
        val c = registro.criar("https://c.com/", false)
        val movidas = registro.mover(listOf(a.id), -1)
        assertEquals(1, movidas.size)
        assertEquals(0, movidas[0].second)
        assertEquals(2, movidas[0].third)
        assertEquals(
            listOf(b.id, c.id, a.id), registro.abas.map { it.id },
        )
        assertEquals(listOf(0, 1, 2), registro.abas.map { it.indice })
        // Mover para o mesmo lugar nao gera evento.
        assertTrue(registro.mover(listOf(b.id), 0).isEmpty())
        assertTrue(registro.mover(listOf(999), 0).isEmpty())
    }

    @Test
    fun grupoSomeDisparaRemovido() {
        val registro = Extensoes.RegistroAbas()
        val a = registro.criar("https://a.com/", true)
        val b = registro.criar("https://b.com/", false)
        val grupo = registro.agrupar(listOf(a.id), null)!!
        registro.desagrupar(listOf(a.id))
        assertEquals(
            listOf(grupo.id),
            registro.consumirGruposRemovidos().map { it.id },
        )
        assertTrue(registro.consumirGruposRemovidos().isEmpty())
        val grupo2 = registro.agrupar(listOf(b.id), null)!!
        registro.remover(listOf(b.id))
        assertEquals(
            listOf(grupo2.id),
            registro.consumirGruposRemovidos().map { it.id },
        )
    }

    @Test
    fun moverGrupoInteiro() {
        val registro = Extensoes.RegistroAbas()
        val a = registro.criar("https://a.com/", true)
        val b = registro.criar("https://b.com/", false)
        val c = registro.criar("https://c.com/", false)
        val grupo = registro.agrupar(listOf(a.id, b.id), null)!!
        val (movido, de) = registro.moverGrupo(grupo.id, -1)!!
        assertEquals(grupo.id, movido.id)
        assertEquals(0, de)
        assertEquals(
            listOf(c.id, a.id, b.id), registro.abas.map { it.id },
        )
        assertNull(registro.moverGrupo(999, 0))
    }

    @Test
    fun logicAbasMover() {
        val abas = Logic.Abas()
        val a = abas.abrir()!!
        val b = abas.abrir()!!
        val c = abas.abrir()!!
        assertEquals(0 to 2, abas.mover(a, -1))
        assertEquals(listOf(b, c, a), abas.lista)
        assertEquals(c, abas.ativaId)
        assertNull(abas.mover(999, 0))
        assertEquals(2 to 0, abas.mover(a, 0))
    }

    // -------------------------------------------- janelas

    @Test
    fun janelaDePedidoEMapa() {
        val janela = Extensoes.JanelaInfo.dePedido(
            mapOf(
                "type" to "popup", "width" to 800.0,
                "height" to 600.0, "left" to 10.0, "top" to 20.0,
            )
        )
        assertEquals("popup", janela.tipo)
        assertEquals(800, janela.largura)
        val mapa = janela.paraMapa(listOf(mapOf("id" to 1)))
        assertEquals(1, mapa["id"])
        assertEquals(true, mapa["focused"])
        assertEquals(1, (mapa["tabs"] as List<*>).size)
        val invalida = Extensoes.JanelaInfo.dePedido(
            mapOf("type" to "inventada", "width" to -5.0)
        )
        assertEquals("normal", invalida.tipo)
        assertNull(invalida.largura)
    }

    @Test
    fun apisNovasNaTabela() {
        val tabela = Extensoes.APIS.map { it.api }.toSet()
        for (api in listOf(
            "tabs.move", "tabs.reload", "tabs.goBack",
            "tabs.goForward", "tabGroups.move", "windows.getCurrent",
            "windows.create", "windows.update", "windows.remove",
            "windows.getAll", "windows.get", "windows.getLastFocused",
        )) {
            assertTrue(api, api in tabela)
        }
        // downloads continua ausente de proposito (alvo nao declara).
        val downloads = Extensoes.APIS
            .first { it.api == "downloads.download" }
        assertEquals(Extensoes.Suporte.AUSENTE, downloads.suporte)
    }
}
