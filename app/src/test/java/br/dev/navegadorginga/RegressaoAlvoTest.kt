package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Suite de regressao do alvo (incremento 5): o contrato
 * publico conhecido da extensao oficial do Muse (listagem
 * consultada em 2026-12-29, sem baixar pacote). Rodar tudo
 * num comando: ~/workspace/ng-test.sh e, para a ponte,
 * node app/src/test/node/ponte-teste.js (ver
 * docs/REGRESSAO-EXTENSAO.md). Se uma versao nova da
 * extensao pedir permissao/site/API fora daqui, o app avisa
 * no consentimento e no diagnostico em vez de quebrar em
 * silencio — estes testes travam esse comportamento.
 */
class RegressaoAlvoTest {

    private val manifestoOficialConhecido = """
        {
          "manifest_version": 3,
          "name": "Muse from Meta",
          "version": "2.1.125",
          "description": "alvo conhecido",
          "permissions": ["debugger","scripting","tabs","tabGroups",
            "webNavigation","sidePanel","nativeMessaging",
            "declarativeNetRequest","storage","alarms","contextMenus"],
          "optional_permissions": ["management"],
          "host_permissions": ["http://*/*","https://*/*",
            "https://muse.ai/*"],
          "background": {"service_worker": "background.js"},
          "side_panel": {"default_path": "painel.html"},
          "minimum_chrome_version": "137"
        }
    """.trimIndent()

    private fun manifesto(json: String = manifestoOficialConhecido) =
        Extensoes.lerManifesto(json).manifesto!!

    @Test
    fun alvoPermissoesDeclaradas() {
        assertEquals(
            setOf(
                "debugger", "scripting", "tabs", "tabGroups",
                "webNavigation", "sidePanel", "nativeMessaging",
                "declarativeNetRequest", "storage", "alarms",
                "contextMenus",
            ),
            Extensoes.PERMISSOES_ALVO,
        )
        assertEquals(setOf("management"), Extensoes.PERMISSOES_ALVO_OPCIONAIS)
        assertEquals(
            listOf("http://*/*", "https://*/*", "https://muse.ai/*"),
            Extensoes.HOSTS_ALVO,
        )
    }

    @Test
    fun alvoConhecidoSemAvisos() {
        assertTrue(
            Extensoes.avisosForaDoAlvo(manifesto()).isEmpty(),
        )
    }

    @Test
    fun alvoTodasPermissoesTemApi() {
        val cobertura = Extensoes.coberturaAlvo()
        for (permissao in Extensoes.PERMISSOES_ALVO +
            Extensoes.PERMISSOES_ALVO_OPCIONAIS) {
            assertTrue(
                "$permissao sem API",
                cobertura[permissao] != Extensoes.Suporte.AUSENTE,
            )
        }
    }

    @Test
    fun alvoApisEssenciaisDespacham() {
        val m = manifesto()
        val essenciais = listOf(
            "debugger.attach", "debugger.detach",
            "debugger.sendCommand", "debugger.getTargets",
            "scripting.executeScript", "scripting.insertCSS",
            "tabs.query", "tabs.create", "tabs.update",
            "tabs.remove", "tabs.captureVisibleTab",
            "tabs.sendMessage", "tabs.connect",
            "tabGroups.query", "sidePanel.open",
            "sidePanel.setOptions", "storage.local.get",
            "storage.local.set", "alarms.create",
            "contextMenus.create",
            "declarativeNetRequest.updateDynamicRules",
            "webNavigation.getAllFrames", "runtime.sendMessage",
            "runtime.connect", "runtime.getURL",
        )
        for (api in essenciais) {
            assertNull(api, Extensoes.erroDespacho(m, api))
        }
        // management e opcional e nao concedida: erro claro.
        assertTrue(
            Extensoes.erroDespacho(m, "management.getSelf")
                ?.contains("management") == true,
        )
    }

    @Test
    fun alvoNativeMessagingErroHonesto() {
        // Declarada pelo alvo, sem host no Android: despacha
        // (porta fecha com erro), nunca finge companheiro.
        val info = Extensoes.APIS.first {
            it.api == "runtime.connectNative"
        }
        assertEquals(Extensoes.Suporte.PARCIAL, info.suporte)
        assertTrue(info.nota.contains("sem host"))
        assertNull(
            Extensoes.erroDespacho(manifesto(), "runtime.connectNative"),
        )
    }

    @Test
    fun alvoPermissaoNovaAvisa() {
        val novo = manifesto(
            manifestoOficialConhecido.replace(
                "\"contextMenus\"]",
                "\"contextMenus\",\"cookies\",\"inventada\"]",
            ),
        )
        val avisos = Extensoes.avisosForaDoAlvo(novo)
        assertTrue(avisos.any { "cookies" in it })
        assertTrue(avisos.any { "inventada" in it })
        assertTrue(avisos.any { "API sem suporte" in it })
    }

    @Test
    fun alvoSiteNovoAvisa() {
        val novo = manifesto(
            manifestoOficialConhecido.replace(
                "\"https://muse.ai/*\"",
                "\"https://muse.ai/*\",\"https://*.exemplo.com/*\"",
            ),
        )
        assertTrue(
            Extensoes.avisosForaDoAlvo(novo)
                .any { "exemplo.com" in it },
        )
    }

    @Test
    fun alvoChaveNaoSuportadaAvisa() {
        val novo = manifesto(
            manifestoOficialConhecido.replace(
                "\"minimum_chrome_version\": \"137\"",
                "\"minimum_chrome_version\": \"137\"," +
                    "\"devtools_page\": \"dev.html\"," +
                    "\"externally_connectable\": {\"ids\": [\"*\"]}",
            ),
        )
        val avisos = Extensoes.avisosForaDoAlvo(novo)
        assertTrue(avisos.any { "devtools_page" in it })
        assertTrue(avisos.any { "externally_connectable" in it })
    }

    @Test
    fun alvoMudancasDeAtualizacao() {
        val antigo = manifesto()
        val novo = manifesto(
            manifestoOficialConhecido
                .replace("\"2.1.125\"", "\"2.2.0\"")
                .replace(
                    "\"contextMenus\"]",
                    "\"contextMenus\",\"history\"]",
                ),
        )
        val mudancas = Extensoes.mudancasManifesto(antigo, novo)
        assertTrue(mudancas.any { "history" in it && "novo" in it })
    }

    @Test
    fun alvoSemMudancaSemAviso() {
        val m = manifesto()
        assertTrue(Extensoes.mudancasManifesto(m, m).isEmpty())
    }

    @Test
    fun alvoCicloDeVidaDecisoes() {
        // Dormir/acordar/parar/reabrir: decisoes puras do
        // incremento 4 continuam valendo para o alvo.
        assertTrue(CicloVida.eventoAcordaFundo("alarms.onAlarm"))
        assertTrue(CicloVida.eventoAcordaFundo("runtime.onMessage"))
        assertFalse(CicloVida.eventoAcordaFundo("runtime.onSuspend"))
    }

    @Test
    fun alvoConsentimentoMostraForaDoAlvo() {
        val analise = PacoteExtensao.AnalisePacote(
            id = "a".repeat(32),
            origem = PacoteExtensao.OrigemPacote.CRX_VERIFICADO,
            manifesto = manifesto(
                manifestoOficialConhecido.replace(
                    "\"contextMenus\"]",
                    "\"contextMenus\",\"cookies\"]",
                ),
            ),
            nomeResolvido = "Muse from Meta",
            descricaoResolvida = "",
            infoZip = PacoteExtensao.InfoZip(
                entradas = emptyList(),
                manifestoTexto = manifestoOficialConhecido,
                catalogoI18n = emptyMap(),
                totalExtraido = 0,
            ),
            inicioZip = 0,
            avisos = emptyList(),
        )
        val consentimento = PacoteExtensao.montarConsentimento(
            analise, "2.1.125", manifesto(),
        )
        assertTrue(
            consentimento.avisos.any { "cookies" in it },
        )
        assertTrue(
            consentimento.linhas.any { "cookies" in it },
        )
    }

    @Test
    fun alvoDiagnosticoSemSegredo() {
        val registro = PacoteExtensao.RegistroDiagnostico()
        registro.registrar(
            "fundo",
            "falha https://muse.ai/login?code=segredo1 " +
                "Authorization: Bearer <redacted>",
            1,
        )
        val texto = registro.lista().single().mensagem
        assertFalse(texto.contains("segredo1"))
        assertFalse(texto.contains("segredo2"))
        assertNotNull(texto)
    }
}
