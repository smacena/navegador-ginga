package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Matriz de testes do hospedeiro (incremento 1): cada API da
 * tabela, cada dominio CDP, cada cor de grupo, combinacoes de
 * mouse/modificadores e match patterns em volume. O Sandro
 * pediu centenas de testes mirando a extensao oficial; esta
 * matriz e a parte que cresce a cada incremento.
 */
class ExtensoesMatrizTest {

    private val manifestoCompleto = Extensoes.lerManifesto(
        """
        {"manifest_version":3,"name":"Alvo","version":"2.1.125",
         "permissions":["debugger","scripting","tabs","tabGroups",
           "webNavigation","sidePanel","nativeMessaging",
           "declarativeNetRequest","storage","alarms","contextMenus",
           "cookies","identity","downloads","notifications",
           "offscreen","history","bookmarks","management"],
         "optional_permissions":["management"],
         "host_permissions":["http://*/*","https://*/*"]}
        """.trimIndent()
    ).manifesto!!

    private val manifestoVazio = Extensoes.lerManifesto(
        """{"manifest_version":3,"name":"Vazio","version":"1"}"""
    ).manifesto!!

    @Test
    fun todaApiSuportadaDespachaComPermissao() {
        var contadas = 0
        for (api in Extensoes.APIS) {
            if (api.suporte == Extensoes.Suporte.AUSENTE) continue
            assertNull(
                api.api,
                Extensoes.erroDespacho(manifestoCompleto, api.api),
            )
            contadas++
        }
        assertTrue("apis suportadas: $contadas", contadas >= 45)
    }

    @Test
    fun todaApiComPermissaoExigePermissao() {
        var contadas = 0
        for (api in Extensoes.APIS) {
            if (api.permissao == null) continue
            if (api.suporte == Extensoes.Suporte.AUSENTE) continue
            assertNotNull(
                api.api,
                Extensoes.erroDespacho(manifestoVazio, api.api),
            )
            contadas++
        }
        assertTrue(contadas >= 30)
    }

    @Test
    fun todaApiAusenteRespondeErroClaro() {
        for (api in Extensoes.APIS) {
            if (api.suporte != Extensoes.Suporte.AUSENTE) continue
            val erro = Extensoes.erroDespacho(manifestoCompleto, api.api)
            assertNotNull(api.api, erro)
            assertTrue(erro!!.contains("not supported"))
        }
    }

    @Test
    fun todoDominioDebuggerPermitidoMontaComando() {
        var contados = 0
        for (dominio in Extensoes.Debugger.DOMINIOS_PERMITIDOS) {
            val (comando, erro) = Extensoes.Debugger.montarComando(
                1, "$dominio.metodoQualquer", null,
            )
            assertNull(dominio, erro)
            assertNotNull(comando)
            contados++
        }
        assertTrue(contados >= 35)
    }

    @Test
    fun dominiosInventadosRecusados() {
        for (dominio in listOf(
            "Foo", "Bar", "Chrome", "Extension", "Ginga", "Meta",
            "input", "page", "runtime", "",
        )) {
            assertFalse(
                dominio,
                Extensoes.Debugger.metodoPermitido("$dominio.metodo"),
            )
        }
    }

    @Test
    fun metodosCdpDoAlvo() {
        // Metodos que automacao de navegador usa de verdade.
        val metodos = listOf(
            "Input.dispatchMouseEvent", "Input.dispatchKeyEvent",
            "Input.insertText", "Page.captureScreenshot",
            "Page.navigate", "Page.reload", "Runtime.evaluate",
            "Runtime.callFunctionOn", "DOM.getDocument",
            "DOM.querySelector", "Network.enable",
            "Emulation.setDeviceMetricsOverride",
            "Target.getTargets", "Accessibility.getFullAXTree",
        )
        for (metodo in metodos) {
            assertTrue(metodo, Extensoes.Debugger.metodoPermitido(metodo))
        }
    }

    @Test
    fun todasAsCoresDeGrupo() {
        val registro = Extensoes.RegistroAbas()
        val aba = registro.criar("https://a.com/", true)
        val grupo = registro.agrupar(listOf(aba.id), null)!!
        for (cor in Extensoes.CORES_GRUPO) {
            registro.atualizarGrupo(grupo.id, null, cor, null)
            assertEquals(cor, grupo.cor)
        }
        assertEquals(9, Extensoes.CORES_GRUPO.size)
    }

    @Test
    fun mouseTodasCombinacoes() {
        var contadas = 0
        for (tipo in Extensoes.TipoEventoMouse.values()) {
            for (botao in Extensoes.BotaoMouse.values()) {
                val evento = Extensoes.EventoMouse(
                    tipo, 500.0, 500.0, botao,
                )
                assertTrue(evento.tipoCdp().isNotEmpty())
                assertTrue(evento.botaoCdp() in setOf("left", "middle", "right"))
                assertTrue(evento.dentroDaPagina())
                contadas++
            }
        }
        assertEquals(18, contadas)
    }

    @Test
    fun modificadoresTodasCombinacoes() {
        val casos = mapOf(
            emptySet<String>() to 0,
            setOf("alt") to 1,
            setOf("ctrl") to 2,
            setOf("meta") to 4,
            setOf("shift") to 8,
            setOf("ctrl", "shift") to 10,
            setOf("alt", "ctrl", "meta", "shift") to 15,
            setOf("command") to 4,
            setOf("control") to 2,
        )
        for ((modificadores, esperado) in casos) {
            val evento = Extensoes.EventoMouse(
                Extensoes.TipoEventoMouse.CLIQUE, 0.0, 0.0,
                modificadores = modificadores,
            )
            assertEquals(
                modificadores.toString(), esperado,
                evento.modificadoresCdp(),
            )
        }
    }

    @Test
    fun matchPatternsEmVolume() {
        val casos = listOf(
            Triple("*://*/*", "https://a.com/", true),
            Triple("*://*/*", "http://b.com/x", true),
            Triple("https://*.google.com/*", "https://mail.google.com/", true),
            Triple("https://*.google.com/*", "https://google.com/", true),
            Triple("https://*.google.com/*", "https://google.com.br/", false),
            Triple("https://muse.ai/*", "https://muse.ai/chat", true),
            Triple("https://muse.ai/*", "https://www.muse.ai/", false),
            Triple("http://*/*", "https://a.com/", false),
            Triple("https://a.com/*", "https://a.com", true),
            Triple("https://a.com/foo/*", "https://a.com/foo/", true),
            Triple("https://a.com/foo/*", "https://a.com/foobar", false),
            Triple("*://*.exemplo.com.br/*", "http://www.exemplo.com.br/", true),
            Triple("<all_urls>", "file:///tmp/x.html", true),
            Triple("<all_urls>", "about:blank", false),
            Triple("https://127.0.0.1/*", "https://127.0.0.1/pagina", true),
        )
        for ((padrao, url, esperado) in casos) {
            val resultado = Extensoes.PadraoMatch.analisar(padrao)
                ?.casa(url) ?: false
            assertEquals("$padrao vs $url", esperado, resultado)
        }
    }

    @Test
    fun permissoesConhecidasCobremAlvo() {
        for (permissao in Extensoes.PERMISSOES_ALVO +
            Extensoes.PERMISSOES_ALVO_OPCIONAIS) {
            assertTrue(
                permissao,
                permissao in Extensoes.PERMISSOES_CONHECIDAS,
            )
        }
    }

    @Test
    fun storageAreasCotas() {
        assertEquals(
            10_485_760L, Extensoes.AreaStorage("local").cotaBytes,
        )
        assertEquals(
            10_485_760L, Extensoes.AreaStorage("session").cotaBytes,
        )
        assertEquals(102_400L, Extensoes.AreaStorage("sync").cotaBytes)
        assertEquals(8_192L, Extensoes.AreaStorage("sync").cotaItemBytes)
        assertEquals(512, Extensoes.AreaStorage("sync").maxItens)
    }

    @Test
    fun storageMuitosItensSync() {
        val sync = Extensoes.AreaStorage("sync")
        val itens = (1..513).associate { "k$it" to 1.0 }
        assertNotNull(sync.set(itens))
        val local = Extensoes.AreaStorage("local")
        assertNull(local.set(itens))
    }

    @Test
    fun alarmesMuitos() {
        val alarmes = Extensoes.Alarmes()
        for (i in 1..50) {
            alarmes.criar("alarme$i", 0, i * 1000L, null, null)
        }
        assertEquals(50, alarmes.todos().size)
        assertEquals(25, alarmes.vencidos(25_000).size)
        assertEquals(25, alarmes.todos().size)
    }

    @Test
    fun abasMuitasEGrupos() {
        val registro = Extensoes.RegistroAbas()
        val ids = (1..10).map {
            registro.criar("https://site$it.com/", it == 1).id
        }
        val grupo = registro.agrupar(ids.take(5), null)!!
        assertEquals(5, registro.consultar(grupoId = grupo.id).size)
        assertEquals(5, registro.consultar(grupoId = -1).size)
        registro.remover(ids.take(5))
        assertTrue(registro.grupos.isEmpty())
        assertEquals(5, registro.abas.size)
    }

    @Test
    fun nomesDoFioDaPonteEstaoNaTabela() {
        // A1 da auditoria: todo chamar('...') do ponte.js precisa
        // existir na tabela de despacho, senao a API morre com
        // Unknown API. Le o asset real do repo.
        val candidatos = listOf(
            "app/src/main/assets/extensoes/ponte.js",
            "../app/src/main/assets/extensoes/ponte.js",
            "/home/hatch/workspace/navegador-ginga/app/src/main/" +
                "assets/extensoes/ponte.js",
        )
        val ponte = candidatos.map { java.io.File(it) }
            .first { it.exists() }.readText()
        val nomes = Regex("chamar\\('([^']+)'").findAll(ponte)
            .map { it.groupValues[1] }.toSet()
        assertTrue("nomes no fio: $nomes", nomes.size >= 40)
        val tabela = Extensoes.APIS.map { it.api }.toSet()
        for (nome in nomes) {
            if (nome.startsWith("__") || nome == "storage.") continue
            // storage.<area>.<metodo> e montado por concatenacao.
            assertTrue(
                "API do fio fora da tabela: $nome",
                nome in tabela,
            )
        }
        // Areas de storage montadas dinamicamente:
        for (area in listOf("local", "session", "sync")) {
            for (metodo in listOf(
                "get", "set", "remove", "clear", "getBytesInUse",
            )) {
                assertTrue(
                    "storage.$area.$metodo",
                    "storage.$area.$metodo" in tabela,
                )
            }
        }
    }

    @Test
    fun gatingContextoConteudo() {
        assertTrue(
            Extensoes.apiPermitidaNoContexto(
                Extensoes.Contexto.CONTEUDO, "runtime.sendMessage",
            )
        )
        assertTrue(
            Extensoes.apiPermitidaNoContexto(
                Extensoes.Contexto.CONTEUDO, "storage.local.get",
            )
        )
        for (api in listOf(
            "tabs.query", "debugger.attach", "scripting.executeScript",
            "sidePanel.open", "alarms.create",
        )) {
            assertFalse(
                api,
                Extensoes.apiPermitidaNoContexto(
                    Extensoes.Contexto.CONTEUDO, api,
                ),
            )
            assertTrue(
                api,
                Extensoes.apiPermitidaNoContexto(
                    Extensoes.Contexto.FUNDO, api,
                ),
            )
        }
    }

    @Test
    fun idDaChavePublicaFormatoChrome() {
        val chave = java.util.Base64.getEncoder()
            .encodeToString(ByteArray(294) { it.toByte() })
        val id = Extensoes.idDaChavePublica(chave)
        assertNotNull(id)
        assertTrue(Extensoes.idValido(id!!))
        assertEquals(id, Extensoes.idDaChavePublica(chave))
        assertNull(Extensoes.idDaChavePublica("nao-e-base64!!"))
    }

    @Test
    fun i18nResolveMensagem() {
        val catalogo = mapOf("nome" to "Eco")
        assertEquals(
            "Eco",
            Extensoes.resolverMensagemI18n("__MSG_nome__", catalogo),
        )
        assertEquals(
            "__MSG_outro__",
            Extensoes.resolverMensagemI18n("__MSG_outro__", catalogo),
        )
        assertEquals(
            "texto",
            Extensoes.resolverMensagemI18n("texto", catalogo),
        )
    }

    @Test
    fun jsonEstruturasVariadas() {
        val casos = listOf(
            "[]" to emptyList<Any?>(),
            "{}" to emptyMap<String, Any?>(),
            "[1,2,3]" to listOf(1.0, 2.0, 3.0),
            "\"\"" to "",
            "true" to true,
            "{\"a\":[{\"b\":[1]}]}" to mapOf(
                "a" to listOf(mapOf("b" to listOf(1.0)))
            ),
        )
        for ((texto, esperado) in casos) {
            assertEquals(texto, esperado, Extensoes.Json.analisar(texto))
            assertEquals(
                esperado,
                Extensoes.Json.analisar(Extensoes.Json.escrever(esperado)),
            )
        }
    }
}
