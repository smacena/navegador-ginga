package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Incremento 1 do hospedeiro de extensoes (2026-12-29): alvo
 * unico e a extensao oficial do Muse funcionando 100%, nao
 * compatibilidade generica. Estes testes cobrem a logica pura
 * das APIs que as permissoes publicas dela exigem: debugger,
 * scripting, tabs, tabGroups, webNavigation, sidePanel,
 * nativeMessaging, declarativeNetRequest, storage, alarms,
 * contextMenus (+ management opcional), mais manifesto, match
 * patterns, mensagens e mouse/teclado de PC.
 */
class ExtensoesTest {

    // ---------------------------------------------------------- JSON

    @Test
    fun jsonValoresBasicos() {
        assertEquals(null, Extensoes.Json.analisar("null"))
        assertEquals(true, Extensoes.Json.analisar("true"))
        assertEquals(false, Extensoes.Json.analisar("false"))
        assertEquals(42.0, Extensoes.Json.analisar("42"))
        assertEquals(-1.5, Extensoes.Json.analisar("-1.5"))
        assertEquals("oi", Extensoes.Json.analisar("\"oi\""))
    }

    @Test
    fun jsonObjetoAninhado() {
        val mapa = Extensoes.Json.analisarObjeto(
            """{"a":1,"b":[true,null,"x"],"c":{"d":2.5}}"""
        )
        assertEquals(1.0, mapa["a"])
        assertEquals(listOf(true, null, "x"), mapa["b"])
        assertEquals(mapOf("d" to 2.5), mapa["c"])
    }

    @Test
    fun jsonEscapes() {
        assertEquals("a\"b\\c\nd", Extensoes.Json.analisar("\"a\\\"b\\\\c\\nd\""))
        assertEquals("çã", Extensoes.Json.analisar("\"\\u00e7\\u00e3\""))
        assertEquals("\uD83D\uDE00", Extensoes.Json.analisar("\"\\ud83d\\ude00\""))
    }

    @Test
    fun jsonIdaEVolta() {
        val original = mapOf(
            "nome" to "Muse",
            "versao" to 2.0,
            "lista" to listOf(1.0, "dois", false, null),
            "aninhado" to mapOf("x" to listOf(mapOf("y" to "z"))),
        )
        val texto = Extensoes.Json.escrever(original)
        assertEquals(original, Extensoes.Json.analisar(texto))
    }

    @Test
    fun jsonEscreverEscapaControle() {
        assertEquals("\"a\\u0001b\"", Extensoes.Json.escrever("a\u0001b"))
        assertEquals("\"a\\nb\"", Extensoes.Json.escrever("a\nb"))
        assertEquals("null", Extensoes.Json.escrever(Double.NaN))
    }

    @Test
    fun jsonInvalidoRejeitado() {
        val invalidos = listOf(
            "", "{", "[1,]", "{'a':1}", "{\"a\":}", "tru", "01",
            "1.", ".5", "\"sem fechar", "{\"a\":1} lixo", "[1 2]",
            "{\"a\" 1}", "\"\\x\"", "nul", "--1", "1e", "+1",
        )
        for (invalido in invalidos) {
            try {
                Extensoes.Json.analisar(invalido)
                fail("deveria rejeitar: $invalido")
            } catch (e: Extensoes.Json.ErroJson) {
                // esperado
            }
        }
    }

    @Test
    fun jsonProfundidadeLimitada() {
        val fundo = "[".repeat(100) + "]".repeat(100)
        try {
            Extensoes.Json.analisar(fundo)
            fail("deveria rejeitar profundidade")
        } catch (e: Extensoes.Json.ErroJson) {
            // esperado
        }
    }

    @Test
    fun jsonNumeros() {
        assertEquals(1000.0, Extensoes.Json.analisar("1e3"))
        assertEquals(0.001, Extensoes.Json.analisar("1E-3"))
        assertEquals(0.0, Extensoes.Json.analisar("0"))
        assertEquals("42", Extensoes.Json.escrever(42.0))
        assertEquals("4.5", Extensoes.Json.escrever(4.5))
    }

    // ------------------------------------------------- match patterns

    private fun casa(padrao: String, url: String): Boolean =
        Extensoes.PadraoMatch.analisar(padrao)?.casa(url) ?: false

    @Test
    fun matchTodosOsSites() {
        assertTrue(casa("<all_urls>", "https://exemplo.com/pagina"))
        assertTrue(casa("<all_urls>", "http://a.b.c/x?y=1"))
        assertFalse(casa("<all_urls>", "chrome://extensions"))
    }

    @Test
    fun matchEsquemaCuringa() {
        assertTrue(casa("*://exemplo.com/*", "http://exemplo.com/"))
        assertTrue(casa("*://exemplo.com/*", "https://exemplo.com/"))
        assertFalse(casa("*://exemplo.com/*", "ftp://exemplo.com/"))
        assertTrue(casa("https://exemplo.com/*", "https://exemplo.com/a"))
        assertFalse(casa("https://exemplo.com/*", "http://exemplo.com/a"))
    }

    @Test
    fun matchHostExatoESubdominio() {
        assertTrue(casa("https://exemplo.com/*", "https://exemplo.com/"))
        assertFalse(casa("https://exemplo.com/*", "https://www.exemplo.com/"))
        assertTrue(casa("https://*.exemplo.com/*", "https://exemplo.com/"))
        assertTrue(casa("https://*.exemplo.com/*", "https://www.exemplo.com/"))
        assertTrue(casa("https://*.exemplo.com/*", "https://a.b.exemplo.com/x"))
        assertFalse(casa("https://*.exemplo.com/*", "https://exemplo.com.br/"))
        assertFalse(casa("https://*.exemplo.com/*", "https://falsoexemplo.com/"))
    }

    @Test
    fun matchHostCuringaECaminho() {
        assertTrue(casa("https://*/*", "https://qualquer.com/abc"))
        assertTrue(casa("https://exemplo.com/foo*", "https://exemplo.com/foobar"))
        assertTrue(casa("https://exemplo.com/foo*", "https://exemplo.com/foo/bar"))
        assertFalse(casa("https://exemplo.com/foo*", "https://exemplo.com/bar"))
        assertTrue(casa("https://exemplo.com/*/fim", "https://exemplo.com/a/b/fim"))
        assertFalse(casa("https://exemplo.com/*/fim", "https://exemplo.com/a/b/meio"))
    }

    @Test
    fun matchQueryNaoAtrapalha() {
        assertTrue(casa("https://exemplo.com/p*", "https://exemplo.com/pagina?x=1"))
        assertTrue(casa("*://*/*", "https://exemplo.com/"))
    }

    @Test
    fun matchInvalidoRejeitado() {
        val invalidos = listOf(
            "", "exemplo.com", "https://exemplo.com", "://exemplo.com/*",
            "gopher://exemplo.com/*", "https://*exemplo.com/*",
            "https://exemplo..com/*", "https://.exemplo.com/*",
            "https://-exemplo.com/*", "https://exemplo.com./*",
        )
        for (invalido in invalidos) {
            assertNull(
                "deveria rejeitar: $invalido",
                Extensoes.PadraoMatch.analisar(invalido),
            )
        }
    }

    @Test
    fun matchLocalhostEFile() {
        assertTrue(casa("http://localhost/*", "http://localhost/pagina"))
        assertTrue(casa("file:///home/*", "file:///home/sandro/x.html"))
        assertFalse(casa("file:///home/*", "file:///etc/passwd"))
    }

    @Test
    fun curingaCasamento() {
        assertTrue(Extensoes.PadraoMatch.casaCuringa("*", "qualquer"))
        assertTrue(Extensoes.PadraoMatch.casaCuringa("a*c", "abc"))
        assertTrue(Extensoes.PadraoMatch.casaCuringa("a*c", "ac"))
        assertFalse(Extensoes.PadraoMatch.casaCuringa("a*c", "ab"))
        assertTrue(Extensoes.PadraoMatch.casaCuringa("/*", "/"))
        assertFalse(Extensoes.PadraoMatch.casaCuringa("/a", "/ab"))
    }

    // ------------------------------------------------------ manifesto

    private val manifestoAlvo = """
        {
          "manifest_version": 3,
          "name": "Extensao de teste",
          "version": "1.2.3",
          "description": "teste",
          "permissions": ["debugger","scripting","tabs","tabGroups",
            "webNavigation","sidePanel","nativeMessaging",
            "declarativeNetRequest","storage","alarms","contextMenus"],
          "optional_permissions": ["management"],
          "host_permissions": ["http://*/*","https://*/*"],
          "background": {"service_worker": "background.js"},
          "content_scripts": [{
            "matches": ["https://*.exemplo.com/*"],
            "exclude_matches": ["https://privado.exemplo.com/*"],
            "js": ["content.js"],
            "run_at": "document_idle",
            "all_frames": false
          }],
          "side_panel": {"default_path": "painel.html"},
          "action": {"default_popup": "popup.html", "default_title": "Teste"},
          "minimum_chrome_version": "137"
        }
    """.trimIndent()

    @Test
    fun manifestoAlvoLido() {
        val leitura = Extensoes.lerManifesto(manifestoAlvo)
        assertTrue(leitura.erros.toString(), leitura.erros.isEmpty())
        val m = leitura.manifesto!!
        assertEquals("Extensao de teste", m.nome)
        assertEquals("1.2.3", m.versao)
        assertEquals("background.js", m.serviceWorker)
        assertEquals("painel.html", m.paginaPainelLateral)
        assertEquals("popup.html", m.popupAcao)
        assertEquals("137", m.chromeMinimo)
        assertEquals(Extensoes.PERMISSOES_ALVO, m.permissoes)
        assertTrue(m.podeAcessar("https://qualquer.site/pagina"))
        assertTrue(m.podeAcessar("http://a.b/"))
    }

    @Test
    fun manifestoScriptsConteudo() {
        val m = Extensoes.lerManifesto(manifestoAlvo).manifesto!!
        assertEquals(1, m.scriptsPara("https://www.exemplo.com/x", "document_idle").size)
        assertEquals(0, m.scriptsPara("https://privado.exemplo.com/x", "document_idle").size)
        assertEquals(0, m.scriptsPara("https://outro.com/x", "document_idle").size)
        assertEquals(0, m.scriptsPara("https://www.exemplo.com/x", "document_start").size)
    }

    @Test
    fun manifestoInvalidoRejeitado() {
        val casos = listOf(
            """{"manifest_version":2,"name":"x","version":"1"}""",
            """{"manifest_version":3,"version":"1"}""",
            """{"manifest_version":3,"name":"x"}""",
            """{"manifest_version":3,"name":"x","version":"1..2"}""",
            """{"manifest_version":3,"name":"x","version":"01.2"}""",
            """{"manifest_version":3,"name":"x","version":"1.2.3.4.5"}""",
            """{"manifest_version":3,"name":"x","version":"70000"}""",
            """{"manifest_version":3,"name":"x","version":"1","host_permissions":["invalido"]}""",
            """{"manifest_version":3,"name":"x","version":"1","background":{"service_worker":"../fora.js"}}""",
            """{"manifest_version":3,"name":"x","version":"1","content_scripts":[{"matches":["https://a.com/*"],"js":["/abs.js"]}]}""",
            """{"manifest_version":3,"name":"x","version":"1","content_scripts":[{"matches":["https://a.com/*"],"js":["c.js"],"run_at":"cedo"}]}""",
            "nao e json",
        )
        for (caso in casos) {
            val leitura = Extensoes.lerManifesto(caso)
            assertNull("deveria rejeitar: $caso", leitura.manifesto)
            assertTrue(leitura.erros.isNotEmpty())
        }
    }

    @Test
    fun manifestoPermissaoDesconhecidaAvisa() {
        val leitura = Extensoes.lerManifesto(
            """{"manifest_version":3,"name":"x","version":"1","permissions":["storage","inventada"]}"""
        )
        assertNotNull(leitura.manifesto)
        assertTrue(leitura.avisos.any { "inventada" in it })
    }

    @Test
    fun versoesValidas() {
        for (v in listOf("1", "1.0", "2.1.125", "0.0.0.1", "65535")) {
            assertTrue(v, Extensoes.versaoValida(v))
        }
        for (v in listOf("", "1.", ".1", "a", "1.a", "65536", "01")) {
            assertFalse(v, Extensoes.versaoValida(v))
        }
    }

    @Test
    fun caminhosSeguros() {
        for (c in listOf("background.js", "js/content.js", "painel.html")) {
            assertTrue(c, Extensoes.caminhoSeguro(c))
        }
        for (c in listOf("../x.js", "/x.js", "a/../../x", "https://e.com/x.js",
            "a\\b.js", "", "a//b.js")) {
            assertFalse(c, Extensoes.caminhoSeguro(c))
        }
    }

    @Test
    fun idFormatoChrome() {
        val id = Extensoes.idDaExtensao("teste")
        assertEquals(32, id.length)
        assertTrue(Extensoes.idValido(id))
        assertEquals(id, Extensoes.idDaExtensao("teste"))
        assertFalse(Extensoes.idValido("jnakhhjmpmoohbjgfccbccfoifnmbdjd".drop(1)))
        assertTrue(Extensoes.idValido("jnakhhjmpmoohbjgfccbccfoifnmbdjd"))
    }

    // -------------------------------------------------------- storage

    @Test
    fun storageGetSetRemove() {
        val area = Extensoes.AreaStorage("local")
        assertNull(area.set(mapOf("a" to 1.0, "b" to "dois")))
        assertEquals(mapOf("a" to 1.0), area.get("a"))
        assertEquals(mapOf("a" to 1.0, "b" to "dois"), area.get(null))
        assertEquals(mapOf("a" to 1.0), area.get(listOf("a", "zzz")))
        assertEquals(
            mapOf("a" to 1.0, "zzz" to "padrao"),
            area.get(mapOf("a" to 0.0, "zzz" to "padrao")),
        )
        assertEquals(listOf("a"), area.remove("a"))
        assertEquals(emptyList<String>(), area.remove("a"))
        assertEquals(listOf("b"), area.clear())
        assertTrue(area.get(null).isEmpty())
    }

    @Test
    fun storageCotas() {
        val sync = Extensoes.AreaStorage("sync")
        val grande = "x".repeat(9000)
        assertNotNull(sync.set(mapOf("k" to grande)))
        val local = Extensoes.AreaStorage("local")
        assertNull(local.set(mapOf("k" to grande)))
        assertTrue(local.tamanhoBytes() > 9000)
    }

    @Test
    fun storageInstantaneoRestaurar() {
        val area = Extensoes.AreaStorage("session")
        area.set(mapOf("x" to listOf(1.0, 2.0)))
        val copia = Extensoes.AreaStorage("session")
        copia.restaurar(area.instantaneo())
        assertEquals(area.get(null), copia.get(null))
    }

    // --------------------------------------------------------- alarms

    @Test
    fun alarmesCriarEVencer() {
        val alarmes = Extensoes.Alarmes()
        val agora = 1_000_000L
        alarmes.criar("um", agora, null, 1.0, null)
        assertEquals(agora + 60_000, alarmes.get("um")!!.quandoMs)
        assertTrue(alarmes.vencidos(agora + 59_000).isEmpty())
        assertEquals(1, alarmes.vencidos(agora + 60_000).size)
        assertNull(alarmes.get("um"))
    }

    @Test
    fun alarmesPeriodicoReagenda() {
        val alarmes = Extensoes.Alarmes()
        alarmes.criar("repete", 0, null, null, 1.0)
        val vencidos = alarmes.vencidos(10 * 60_000)
        assertEquals(1, vencidos.size)
        assertEquals(11 * 60_000L, alarmes.get("repete")!!.quandoMs)
    }

    @Test
    fun alarmesMinimoTrintaSegundos() {
        val alarmes = Extensoes.Alarmes()
        val alarme = alarmes.criar("curto", 0, null, 0.01, 0.01)
        assertEquals(30_000L, alarme.quandoMs)
        assertEquals(0.5, alarme.periodoMinutos)
    }

    @Test
    fun alarmesLimpar() {
        val alarmes = Extensoes.Alarmes()
        alarmes.criar("a", 0, 1000, null, null)
        alarmes.criar("b", 0, 2000, null, null)
        assertEquals(1000L, alarmes.proximoVencimentoMs())
        assertTrue(alarmes.limpar("a"))
        assertFalse(alarmes.limpar("a"))
        assertTrue(alarmes.limparTodos())
        assertFalse(alarmes.limparTodos())
    }

    // --------------------------------------------------- abas/grupos

    @Test
    fun abasCriarAtivarRemover() {
        val registro = Extensoes.RegistroAbas()
        val a = registro.criar("https://a.com/", true)
        val b = registro.criar("https://b.com/", true)
        assertTrue(b.ativa)
        assertFalse(a.ativa)
        assertEquals(b, registro.ativa())
        registro.ativar(a.id)
        assertEquals(a, registro.ativa())
        assertEquals(listOf(a.id), registro.remover(listOf(a.id)))
        assertEquals(b, registro.ativa())
        assertEquals(0, b.indice)
    }

    @Test
    fun abasConsultar() {
        val registro = Extensoes.RegistroAbas()
        registro.criar("https://exemplo.com/um", false)
        val b = registro.criar("https://outro.com/dois", true)
        b.titulo = "Pagina Dois"
        assertEquals(1, registro.consultar(ativa = true).size)
        assertEquals(1, registro.consultar(padraoUrl = "https://*.exemplo.com/*").size)
        assertEquals(1, registro.consultar(tituloContem = "dois").size)
        assertEquals(2, registro.consultar().size)
    }

    @Test
    fun gruposCicloDeVida() {
        val registro = Extensoes.RegistroAbas()
        val a = registro.criar("https://a.com/", true)
        val b = registro.criar("https://b.com/", false)
        val grupo = registro.agrupar(listOf(a.id, b.id), null)!!
        assertEquals(grupo.id, a.grupoId)
        assertEquals(grupo.id, b.grupoId)
        registro.atualizarGrupo(grupo.id, "Muse", "purple", false)
        assertEquals("Muse", grupo.titulo)
        assertEquals("purple", grupo.cor)
        registro.atualizarGrupo(grupo.id, null, "cor-invalida", true)
        assertEquals("purple", grupo.cor)
        assertTrue(grupo.recolhido)
        assertEquals(2, registro.consultar(grupoId = grupo.id).size)
        registro.desagrupar(listOf(a.id, b.id))
        assertEquals(-1, a.grupoId)
        assertTrue(registro.grupos.isEmpty())
    }

    @Test
    fun grupoSomeQuandoUltimaAbaFecha() {
        val registro = Extensoes.RegistroAbas()
        val a = registro.criar("https://a.com/", true)
        registro.agrupar(listOf(a.id), null)
        assertEquals(1, registro.grupos.size)
        registro.remover(listOf(a.id))
        assertTrue(registro.grupos.isEmpty())
    }

    @Test
    fun abaParaMapaFormatoChrome() {
        val registro = Extensoes.RegistroAbas()
        val a = registro.criar("https://a.com/", true)
        val mapa = a.paraMapa()
        assertEquals(a.id, mapa["id"])
        assertEquals(true, mapa["active"])
        assertEquals(-1, mapa["groupId"])
        assertEquals("complete", mapa["status"])
        assertEquals(1, mapa["windowId"])
    }

    // ------------------------------------------------------ mensagens

    @Test
    fun runtimeNaoEntregaParaConteudoNemRemetente() {
        val destinos = Extensoes.Mensagens.destinatariosRuntime(
            Extensoes.Contexto.CONTEUDO
        )
        assertTrue(Extensoes.Contexto.FUNDO in destinos)
        assertFalse(Extensoes.Mensagens.runtimeAlcancaConteudo())
        val doFundo = Extensoes.Mensagens.destinatariosRuntime(
            Extensoes.Contexto.FUNDO
        )
        assertFalse(Extensoes.Contexto.FUNDO in doFundo)
        assertTrue(Extensoes.Contexto.PAINEL in doFundo)
    }

    @Test
    fun portaPostarEDesconectar() {
        val porta = Extensoes.Porta(
            "canal",
            Extensoes.Remetente(Extensoes.Contexto.PAINEL),
        )
        assertNull(porta.postar(mapOf("oi" to 1.0)))
        assertEquals(1, porta.drenar().size)
        assertTrue(porta.drenar().isEmpty())
        porta.desconectar()
        assertNotNull(porta.postar("tarde"))
    }

    // ------------------------------------------------------ scripting

    @Test
    fun scriptingValidacao() {
        val m = Extensoes.lerManifesto(manifestoAlvo).manifesto!!
        assertNull(Extensoes.validarExecucaoScript(m, "https://a.com/", false))
        assertNotNull(Extensoes.validarExecucaoScript(m, "chrome://extensions", false))
        val semPermissao = Extensoes.lerManifesto(
            """{"manifest_version":3,"name":"x","version":"1"}"""
        ).manifesto!!
        assertNotNull(
            Extensoes.validarExecucaoScript(semPermissao, "https://a.com/", true)
        )
        val semHost = Extensoes.lerManifesto(
            """{"manifest_version":3,"name":"x","version":"1","permissions":["scripting"]}"""
        ).manifesto!!
        assertNotNull(Extensoes.validarExecucaoScript(semHost, "https://a.com/", false))
        assertNull(Extensoes.validarExecucaoScript(semHost, "https://a.com/", true))
    }

    // ------------------------------------------------------- debugger

    @Test
    fun debuggerDominios() {
        assertTrue(Extensoes.Debugger.metodoPermitido("Input.dispatchMouseEvent"))
        assertTrue(Extensoes.Debugger.metodoPermitido("Page.captureScreenshot"))
        assertTrue(Extensoes.Debugger.metodoPermitido("Runtime.evaluate"))
        assertTrue(Extensoes.Debugger.metodoPermitido("Network.enable"))
        assertFalse(Extensoes.Debugger.metodoPermitido("Inventado.metodo"))
        assertFalse(Extensoes.Debugger.metodoPermitido("SemPonto"))
    }

    @Test
    fun debuggerMontarComando() {
        val (comando, erro) = Extensoes.Debugger.montarComando(
            7, "Input.dispatchMouseEvent",
            mapOf("type" to "mousePressed", "x" to 10.0, "y" to 20.0),
        )
        assertNull(erro)
        val mapa = Extensoes.Json.analisarObjeto(comando!!)
        assertEquals(7.0, mapa["id"])
        assertEquals("Input.dispatchMouseEvent", mapa["method"])
        val (nulo, erro2) = Extensoes.Debugger.montarComando(1, "Foo.bar", null)
        assertNull(nulo)
        assertNotNull(erro2)
    }

    @Test
    fun debuggerLerRespostaEEvento() {
        val resposta = Extensoes.Debugger.lerMensagem(
            """{"id":3,"result":{"data":"abc"}}"""
        )!!
        assertEquals(3, resposta.id)
        assertEquals(mapOf("data" to "abc"), resposta.resultado)
        val evento = Extensoes.Debugger.lerMensagem(
            """{"method":"Page.loadEventFired","params":{"timestamp":1.5}}"""
        )!!
        assertEquals("Page.loadEventFired", evento.eventoMetodo)
        val comErro = Extensoes.Debugger.lerMensagem(
            """{"id":4,"error":{"code":-32601,"message":"nao achei"}}"""
        )!!
        assertEquals("nao achei", comErro.erro)
        assertNull(Extensoes.Debugger.lerMensagem("lixo"))
    }

    @Test
    fun debuggerEscolherAlvo() {
        val alvos = listOf(
            mapOf<String, Any?>("type" to "page", "url" to "https://a.com/", "title" to "A"),
            mapOf<String, Any?>("type" to "page", "url" to "https://b.com/", "title" to "B"),
            mapOf<String, Any?>("type" to "other", "url" to "https://a.com/", "title" to "X"),
        )
        assertEquals("A", Extensoes.Debugger.escolherAlvo(alvos, "https://a.com/", "A")!!["title"])
        assertNull(Extensoes.Debugger.escolherAlvo(alvos, "https://c.com/", "C"))
        val ambiguos = listOf(
            mapOf<String, Any?>("type" to "page", "url" to "https://a.com/", "title" to "Mesmo"),
            mapOf<String, Any?>("type" to "page", "url" to "https://a.com/", "title" to "Mesmo"),
        )
        assertNull(Extensoes.Debugger.escolherAlvo(ambiguos, "https://a.com/", "Mesmo"))
    }

    // ------------------------------------------------ mouse/teclado PC

    @Test
    fun mouseCdp() {
        val clique = Extensoes.EventoMouse(
            Extensoes.TipoEventoMouse.CLIQUE, 500.0, 500.0,
            Extensoes.BotaoMouse.DIREITO,
            modificadores = setOf("ctrl", "shift"),
        )
        assertEquals("mousePressed", clique.tipoCdp())
        assertEquals("right", clique.botaoCdp())
        assertEquals(1, clique.cliquesCdp())
        assertEquals(2 + 8, clique.modificadoresCdp())
        val duplo = Extensoes.EventoMouse(
            Extensoes.TipoEventoMouse.DUPLO_CLIQUE, 1.0, 1.0,
        )
        assertEquals(2, duplo.cliquesCdp())
        val roda = Extensoes.EventoMouse(
            Extensoes.TipoEventoMouse.RODA, 1.0, 1.0, deltaY = -120.0,
        )
        assertEquals("mouseWheel", roda.tipoCdp())
        assertEquals(0, roda.cliquesCdp())
        assertTrue(clique.dentroDaPagina())
        assertFalse(
            Extensoes.EventoMouse(
                Extensoes.TipoEventoMouse.MOVER, 1001.0, 0.0,
            ).dentroDaPagina()
        )
    }

    @Test
    fun atalhosPc() {
        assertEquals("nova_aba", Extensoes.acaoAtalho("t", setOf("ctrl")))
        assertEquals("fechar_aba", Extensoes.acaoAtalho("w", setOf("meta")))
        assertEquals("recarregar", Extensoes.acaoAtalho("r", setOf("ctrl")))
        assertEquals("recarregar", Extensoes.acaoAtalho("F5", emptySet()))
        assertEquals("foco_endereco", Extensoes.acaoAtalho("l", setOf("ctrl")))
        assertEquals("proxima_aba", Extensoes.acaoAtalho("Tab", setOf("ctrl")))
        assertEquals(
            "aba_anterior",
            Extensoes.acaoAtalho("Tab", setOf("ctrl", "shift")),
        )
        assertEquals("aba_3", Extensoes.acaoAtalho("3", setOf("ctrl")))
        assertNull(Extensoes.acaoAtalho("t", emptySet()))
        assertNull(Extensoes.acaoAtalho("x", setOf("ctrl")))
    }

    // ------------------------------------------------------- despacho

    @Test
    fun despachoPermissoesAlvo() {
        val m = Extensoes.lerManifesto(manifestoAlvo).manifesto!!
        val apisAlvo = listOf(
            "debugger.attach", "debugger.sendCommand", "scripting.executeScript",
            "tabs.query", "tabs.create", "tabs.group", "tabGroups.update",
            "webNavigation.getAllFrames", "sidePanel.open",
            "runtime.connectNative", "declarativeNetRequest.updateDynamicRules",
            "storage.local.get", "alarms.create", "contextMenus.create",
            
        )
        for (api in apisAlvo) {
            assertNull(api, Extensoes.erroDespacho(m, api))
        }
    }

    @Test
    fun despachoSemPermissaoEErros() {
        val m = Extensoes.lerManifesto(
            """{"manifest_version":3,"name":"x","version":"1","permissions":["storage"]}"""
        ).manifesto!!
        assertNull(Extensoes.erroDespacho(m, "storage.local.get"))
        assertNotNull(Extensoes.erroDespacho(m, "debugger.attach"))
        assertNotNull(Extensoes.erroDespacho(m, "tabs.query"))
        assertNotNull(Extensoes.erroDespacho(m, "api.inventada"))
        assertNotNull(Extensoes.erroDespacho(m, "cookies.get"))
    }

    @Test
    fun coberturaAlvoSemAusente() {
        val cobertura = Extensoes.coberturaAlvo()
        for ((permissao, suporte) in cobertura) {
            assertTrue(
                "$permissao ausente",
                suporte != Extensoes.Suporte.AUSENTE,
            )
        }
        assertEquals(
            Extensoes.PERMISSOES_ALVO.size +
                Extensoes.PERMISSOES_ALVO_OPCIONAIS.size,
            cobertura.size,
        )
    }
}
