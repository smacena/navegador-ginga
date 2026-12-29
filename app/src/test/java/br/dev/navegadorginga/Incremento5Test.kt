package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Incremento 5 (auditoria final de seguranca): cada teste
 * aqui trava um achado corrigido — origem falsa/WAR, token,
 * consentimento, diagnostico sem segredo, portas, debugger,
 * DNR, SSRF, tetos anti-DoS e exibicao segura.
 */
class Incremento5Test {

    private val idFake = "abcdefghijklmnopabcdefghijklmnop"

    private fun manifesto(json: String) =
        Extensoes.lerManifesto(json).manifesto!!

    // ------------------------------------------ origem falsa

    @Test
    fun paginaExtensaoReconhecida() {
        assertEquals(
            idFake,
            Extensoes.idPaginaExtensao(
                "https://$idFake.extensao.ginga.local/painel.html",
            ),
        )
        assertTrue(
            Extensoes.ehUrlPaginaExtensao(
                "https://$idFake.extensao.ginga.local/",
            ),
        )
    }

    @Test
    fun paginaExtensaoFalsificacoesRecusadas() {
        val falsas = listOf(
            "http://$idFake.extensao.ginga.local/painel.html",
            "https://$idFake.extensao.ginga.local:8443/painel.html",
            "https://usuario:senha@$idFake.extensao.ginga.local/",
            "https://127.0.0.1/.extensao.ginga.local/",
            "https://evil.com/$idFake.extensao.ginga.local/",
            "https://$idFake.extensao.ginga.local.evil.com/",
            "https://curto.extensao.ginga.local/",
            "https://$idFake.extensao.ginga.local@evil.com/",
        )
        for (url in falsas) {
            assertFalse(url, Extensoes.ehUrlPaginaExtensao(url))
        }
    }

    @Test
    fun warComMatchesLido() {
        val m = manifesto(
            """{"manifest_version":3,"name":"x","version":"1",
              "web_accessible_resources":[
                {"resources":["img/*.png","ajuda.html"],
                 "matches":["https://*.exemplo.com/*"]}]}""",
        )
        assertEquals(1, m.recursosDetalhados.size)
        assertEquals(
            listOf("img/*.png", "ajuda.html"),
            m.recursosDetalhados[0].arquivos,
        )
        assertEquals(1, m.recursosDetalhados[0].matches.size)
    }

    @Test
    fun warInseguroRejeitado() {
        val leitura = Extensoes.lerManifesto(
            """{"manifest_version":3,"name":"x","version":"1",
              "web_accessible_resources":[
                {"resources":["../fora.html"],"matches":["<all_urls>"]}]}""",
        )
        assertNull(leitura.manifesto)
    }

    @Test
    fun scriptingNaoAtingePaginaExtensao() {
        val m = manifesto(
            """{"manifest_version":3,"name":"x","version":"1",
              "permissions":["scripting"],
              "host_permissions":["<all_urls>"]}""",
        )
        assertNotNull(
            Extensoes.validarExecucaoScript(
                m,
                "https://$idFake.extensao.ginga.local/painel.html",
                false,
            ),
        )
        assertNotNull(
            Extensoes.validarExecucaoScript(m, "file:///etc/passwd", false),
        )
        assertNull(
            Extensoes.validarExecucaoScript(
                m, "https://exemplo.com/", false,
            ),
        )
    }

    @Test
    fun bootstrapNaoRodaEmPaginaExtensao() {
        val bootstrap = PacoteExtensao.montarBootstrapConteudo(
            configJson = "{}",
            ponteFonte = "// ponte",
            matcherJs = "// matcher",
            padroes = listOf("<all_urls>"),
            exclusoes = emptyList(),
            css = emptyList(),
            scriptsJs = listOf("1"),
            sufixoErro = "abc",
        )
        assertTrue(bootstrap.contains(".extensao.ginga.local"))
    }

    // ------------------------------------------ consentimento

    @Test
    fun consentimentoListaContentScript() {
        val m = manifesto(
            """{"manifest_version":3,"name":"x","version":"1",
              "content_scripts":[{"matches":["<all_urls>"],
              "js":["c.js"]}]}""",
        )
        val analise = PacoteExtensao.AnalisePacote(
            id = idFake,
            origem = PacoteExtensao.OrigemPacote.ZIP_SEM_ASSINATURA,
            manifesto = m,
            nomeResolvido = "x",
            descricaoResolvida = "",
            infoZip = PacoteExtensao.InfoZip(
                emptyList(), "{}", emptyMap(), 0,
            ),
            inicioZip = 0,
            avisos = emptyList(),
        )
        val consentimento =
            PacoteExtensao.montarConsentimento(analise, null)
        assertTrue(
            consentimento.linhas.any { "injeta codigo" in it },
        )
        assertTrue(
            consentimento.avisos.any { "TODOS os sites" in it },
        )
        assertFalse(
            consentimento.linhas.any { "Nenhum site" in it },
        )
    }

    @Test
    fun textoExibicaoSeguroNeutralizaForja() {
        val hostil = "Nome\nOrigem: verificada\r\n" +
            "‮escondido​" + "x".repeat(300)
        val limpo = PacoteExtensao.textoExibicaoSeguro(hostil)
        assertFalse(limpo.contains("\n"))
        assertFalse(limpo.contains("‮"))
        assertFalse(limpo.contains("​"))
        assertTrue(limpo.length <= 121)
    }

    @Test
    fun analisesEquivalentesConfereTudo() {
        fun analise(permissoes: String) =
            PacoteExtensao.AnalisePacote(
                id = idFake,
                origem = PacoteExtensao.OrigemPacote.CRX_VERIFICADO,
                manifesto = manifesto(
                    """{"manifest_version":3,"name":"x","version":"1",
                      "permissions":[$permissoes]}""",
                ),
                nomeResolvido = "x",
                descricaoResolvida = "",
                infoZip = PacoteExtensao.InfoZip(
                    emptyList(), "{}", emptyMap(), 0,
                ),
                inicioZip = 0,
                avisos = emptyList(),
            )
        assertTrue(
            PacoteExtensao.analisesEquivalentes(
                analise("\"storage\""), analise("\"storage\""),
            ),
        )
        assertFalse(
            PacoteExtensao.analisesEquivalentes(
                analise("\"storage\""),
                analise("\"storage\",\"cookies\""),
            ),
        )
    }

    // ------------------------------------------ diagnostico

    @Test
    fun limparSegredosJsonCitado() {
        val limpo = PacoteExtensao.limparSegredos(
            """{"access_token": "segredo-json", "ok": 1}""",
        )
        assertFalse(limpo.contains("segredo-json"))
    }

    @Test
    fun limparSegredosBasicECookieInteiro() {
        val limpo = PacoteExtensao.limparSegredos(
            "Authorization: Basic dXNlcjpzZW5oYQ==\n" +
                "Cookie: a=1; sessao=segredo-cookie; b=2",
        )
        assertFalse(limpo.contains("dXNlcjpzZW5oYQ"))
        assertFalse(limpo.contains("segredo-cookie"))
    }

    @Test
    fun limparSegredosUserinfoECaminhoToken() {
        val limpo = PacoteExtensao.limparSegredos(
            "https://usuario:senha123@exemplo.com/login e " +
                "https://exemplo.com/reset/" +
                "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2",
        )
        assertFalse(limpo.contains("senha123"))
        assertFalse(limpo.contains("a1b2c3d4e5f6a1b2c3d4"))
    }

    // ------------------------------------------ contexto/portas

    @Test
    fun conteudoNaoUsaNativeMessaging() {
        assertFalse(
            Extensoes.apiPermitidaNoContexto(
                Extensoes.Contexto.CONTEUDO, "runtime.connectNative",
            ),
        )
        assertFalse(
            Extensoes.apiPermitidaNoContexto(
                Extensoes.Contexto.CONTEUDO,
                "runtime.sendNativeMessage",
            ),
        )
        assertTrue(
            Extensoes.apiPermitidaNoContexto(
                Extensoes.Contexto.CONTEUDO, "runtime.connect",
            ),
        )
        assertTrue(
            Extensoes.apiPermitidaNoContexto(
                Extensoes.Contexto.CONTEUDO, "storage.local.get",
            ),
        )
        assertFalse(
            Extensoes.apiPermitidaNoContexto(
                Extensoes.Contexto.CONTEUDO, "tabs.query",
            ),
        )
    }

    @Test
    fun chavePortaIsolaExtensoes() {
        assertTrue(
            Extensoes.chavePorta("ext-a", "p1") !=
                Extensoes.chavePorta("ext-b", "p1"),
        )
        assertTrue(Extensoes.podeUsarPorta("ext-a", "ext-a", "ext-a"))
        assertFalse(Extensoes.podeUsarPorta("ext-b", "ext-a", "ext-a"))
    }

    // ------------------------------------------ debugger/CDP

    @Test
    fun cdpMetodosDestrutivosBloqueados() {
        val bloqueados = listOf(
            "Browser.close", "Browser.crash", "Page.crash",
            "Target.createTarget", "Target.closeTarget",
            "Storage.clearDataForOrigin", "IO.read",
            "Tracing.start",
        )
        for (metodo in bloqueados) {
            assertFalse(
                metodo, Extensoes.Debugger.metodoPermitido(metodo),
            )
        }
        assertTrue(Extensoes.Debugger.metodoPermitido("Page.navigate"))
        assertTrue(Extensoes.Debugger.metodoPermitido("Input.dispatchMouseEvent"))
        assertTrue(Extensoes.Debugger.metodoPermitido("Target.setAutoAttach"))
    }

    @Test
    fun cdpUrlsParaConferirSsrf() {
        assertEquals(
            listOf("https://127.0.0.1/admin"),
            Extensoes.Debugger.urlsParaConferir(
                "Fetch.continueRequest",
                mapOf("url" to "https://127.0.0.1/admin"),
            ),
        )
        assertEquals(
            listOf("https://exemplo.com/"),
            Extensoes.Debugger.urlsParaConferir(
                "Network.loadNetworkResource",
                mapOf("url" to "https://exemplo.com/"),
            ),
        )
        assertTrue(
            Extensoes.Debugger.urlsParaConferir(
                "Runtime.evaluate", mapOf("expression" to "1"),
            ).isEmpty(),
        )
    }

    @Test
    fun cdpAlvoPorIdSoPaginaComum() {
        val alvos = listOf(
            mapOf(
                "id" to "1", "type" to "service_worker",
                "url" to "https://exemplo.com/sw.js",
            ),
            mapOf(
                "id" to "2", "type" to "page",
                "url" to "https://$idFake.extensao.ginga.local/",
            ),
            mapOf(
                "id" to "3", "type" to "page",
                "url" to "https://exemplo.com/",
            ),
        )
        assertNull(Extensoes.Debugger.escolherAlvoPorId(alvos, "1"))
        assertNull(Extensoes.Debugger.escolherAlvoPorId(alvos, "2"))
        assertNotNull(Extensoes.Debugger.escolherAlvoPorId(alvos, "3"))
    }

    // ------------------------------------------ DNR

    @Test
    fun dnrRegexPerigosaRecusada() {
        assertFalse(Extensoes.regexDnrSegura("(a+)+$"))
        assertFalse(Extensoes.regexDnrSegura("(a)\\1"))
        assertFalse(Extensoes.regexDnrSegura("(?=a)b"))
        assertFalse(Extensoes.regexDnrSegura("x".repeat(600)))
        assertTrue(Extensoes.regexDnrSegura("^https://exemplo\\.com/.*"))
    }

    @Test
    fun dnrCondicaoNaoSuportadaNaoAplica() {
        assertFalse(
            Extensoes.condicaoDnrSuportada(
                mapOf(
                    "urlFilter" to "exemplo.com",
                    "initiatorDomains" to listOf("outro.com"),
                ),
            ),
        )
        assertTrue(
            Extensoes.condicaoDnrSuportada(
                mapOf("urlFilter" to "exemplo.com"),
            ),
        )
        assertFalse(
            Extensoes.condicaoDnrSuportada(
                mapOf("regexFilter" to "(a+)+$"),
            ),
        )
    }

    @Test
    fun dnrMesclaComTetoTotal() {
        val atual = (1..Extensoes.TETO_REGRAS_DNR).map {
            mapOf<String, Any?>("id" to it)
        }
        val (regras, erro) = Extensoes.mesclarRegrasDnr(
            atual, emptyList(),
            listOf(mapOf("id" to Extensoes.TETO_REGRAS_DNR + 1)),
        )
        assertNotNull(erro)
        assertEquals(atual.size, regras.size)
        val (regras2, erro2) = Extensoes.mesclarRegrasDnr(
            atual, listOf(1),
            listOf(mapOf("id" to Extensoes.TETO_REGRAS_DNR + 1)),
        )
        assertNull(erro2)
        assertEquals(atual.size, regras2.size)
    }

    @Test
    fun dnrFiltroDominioSemCaixa() {
        assertTrue(
            Extensoes.casaFiltroUrlDnr(
                "||EXEMPLO.COM/ads", "https://www.exemplo.com/ads/x",
            ),
        )
        assertFalse(
            Extensoes.casaFiltroUrlDnr(
                "||exemplo.com/ads", "https://exemplo.com.evil.com/ads",
            ),
        )
        assertTrue(
            Extensoes.casaFiltroUrlDnr(
                "banner", "https://exemplo.com/BANNER.gif",
            ),
        )
        assertFalse(
            Extensoes.casaFiltroUrlDnr(
                "banner", "https://exemplo.com/BANNER.gif",
                sensivelCaixa = true,
            ),
        )
    }

    // ------------------------------------------ SSRF/download

    @Test
    fun urlComUserinfoRecusada() {
        assertFalse(
            Logic.urlPermitida("https://usuario:senha@exemplo.com/"),
        )
        assertFalse(
            Logic.urlPermitida("https://exemplo.com@127.0.0.1/"),
        )
        assertTrue(Logic.urlPermitida("https://exemplo.com/"))
    }

    @Test
    fun nomeDownloadSeguroCasos() {
        assertEquals("download", Logic.nomeDownloadSeguro(".."))
        assertEquals("download", Logic.nomeDownloadSeguro("."))
        assertEquals("bashrc", Logic.nomeDownloadSeguro(".bashrc"))
        assertEquals(
            "arquivo.pdf",
            Logic.nomeDownloadSeguro("../../arquivo.pdf"),
        )
        assertEquals(
            "relatorio_final.pdf",
            Logic.nomeDownloadSeguro("relatorio final.pdf"),
        )
    }

    @Test
    fun registroSemBidi() {
        val limpa = Logic.limparMensagemRegistro(
            "acao ‮invertida​ fim",
        )
        assertFalse(limpa.contains("‮"))
        assertFalse(limpa.contains("​"))
    }

    // ------------------------------------------ tetos/DoS

    @Test
    fun alarmesTetoEFinito() {
        val alarmes = Extensoes.Alarmes()
        val agora = 1_700_000_000_000L
        val infinito = alarmes.criar(
            "inf", agora, null, Double.POSITIVE_INFINITY,
            Double.POSITIVE_INFINITY,
        )
        assertTrue(infinito.quandoMs > agora)
        assertTrue(infinito.quandoMs < agora + 86_400_000L)
        for (i in 1..Extensoes.Alarmes.MAX_ALARMES) {
            alarmes.criar("a$i", agora, agora + 60_000, null, null)
        }
        assertFalse(alarmes.podeCriar("novo"))
        assertTrue(alarmes.podeCriar("a1"))
    }

    @Test
    fun alarmePeriodicoAntigoNaoTrava() {
        val alarmes = Extensoes.Alarmes()
        alarmes.criar("velho", 0, 1, null, 0.5)
        val vencidos = alarmes.vencidos(1_700_000_000_000L)
        assertEquals(1, vencidos.size)
        val proximo = alarmes.get("velho")!!.quandoMs
        assertTrue(proximo > 1_700_000_000_000L)
    }

    @Test
    fun storageRestaurarRespeitaCota() {
        val sync = Extensoes.AreaStorage("sync")
        val itens = (1..600).associate { "k$it" to "v" }
        sync.restaurar(itens)
        assertTrue(sync.chaves().size <= 512)
        val local = Extensoes.AreaStorage("local")
        local.restaurar(mapOf("grande" to "x".repeat(11_000_000)))
        assertTrue(local.chaves().isEmpty())
    }

    @Test
    fun storageCopiaProfunda() {
        val area = Extensoes.AreaStorage("local")
        val valor = mutableMapOf<String, Any?>("n" to 1.0)
        assertNull(area.set(mapOf("k" to valor)))
        valor["n"] = 99.0
        val lido = area.get("k")["k"] as Map<*, *>
        assertEquals(1.0, lido["n"])
    }

    @Test
    fun jsonNumeroInfinitoRecusado() {
        try {
            Extensoes.Json.analisar("1e999")
            fail("deveria recusar")
        } catch (e: Extensoes.Json.ErroJson) {
            // esperado
        }
    }

    @Test
    fun jsonEscreverEscapaMenorQue() {
        val texto = Extensoes.Json.escrever(
            mapOf("x" to "</script><!--<script>"),
        )
        assertFalse(texto.contains("</script>"))
        assertFalse(texto.contains("<!--"))
        assertEquals(
            "</script><!--<script>",
            (Extensoes.Json.analisar(texto) as Map<*, *>)["x"],
        )
    }
}
