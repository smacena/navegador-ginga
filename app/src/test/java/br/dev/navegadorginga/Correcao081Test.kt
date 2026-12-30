package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Correcao 0.8.1 — crash real no S22 ao tocar "Pagina
 * oficial": navegacao de subframe (iframe da loja) era
 * tratada como frame principal, segurada para DNS e depois
 * carregada no topo com loadUrl, em tempestade de
 * navegacao com toast repetido. Estes testes travam a
 * decisao pura, a pagina restrita da loja e o backoff do
 * renderer.
 */
class Correcao081Test {

    // ------------------------- subframe nunca sequestra

    @Test
    fun subframeHttpsFrioPermiteSemSegurar() {
        assertEquals(
            Logic.DecisaoNavegacao.PERMITIR,
            Logic.decidirNavegacao(
                "https://accounts.google.com/gsi/iframe",
                framePrincipal = false, cachePositivo = false,
            ),
        )
    }

    @Test
    fun subframeEsquemasInertesPermite() {
        for (url in listOf(
            "data:text/html,<p>oi</p>",
            "blob:https://chromewebstore.google.com/abc",
            "about:blank",
            "about:srcdoc",
        )) {
            assertEquals(
                url, Logic.DecisaoNavegacao.PERMITIR,
                Logic.decidirNavegacao(
                    url, framePrincipal = false,
                    cachePositivo = false,
                ),
            )
        }
    }

    @Test
    fun subframePerigosoBloqueiaSilencioso() {
        for (url in listOf(
            "intent://scan#Intent;scheme=zxing;end",
            "market://details?id=com.android.chrome",
            "chrome://extensions",
            "file:///etc/passwd",
            "https://127.0.0.1/admin",
            "https://192.168.0.1/",
            "https://usuario:senha@example.com/",
            "javascript:alert(1)",
        )) {
            assertEquals(
                url, Logic.DecisaoNavegacao.BLOQUEAR_SILENCIOSO,
                Logic.decidirNavegacao(
                    url, framePrincipal = false,
                    cachePositivo = false,
                ),
            )
        }
    }

    // ------------------------- frame principal igual antes

    @Test
    fun principalHttpsFrioSeguraParaDns() {
        assertEquals(
            Logic.DecisaoNavegacao.SEGURAR_DNS,
            Logic.decidirNavegacao(
                "https://muse.ai/chrome-extension",
                framePrincipal = true, cachePositivo = false,
            ),
        )
    }

    @Test
    fun principalCachePositivoPermite() {
        assertEquals(
            Logic.DecisaoNavegacao.PERMITIR,
            Logic.decidirNavegacao(
                "https://chromewebstore.google.com/detail/x",
                framePrincipal = true, cachePositivo = true,
            ),
        )
    }

    @Test
    fun principalPerigosoBloqueiaComAviso() {
        for (url in listOf(
            "intent://scan#Intent;scheme=zxing;end",
            "data:text/html,<p>oi</p>",
            "https://10.0.0.5/",
        )) {
            assertEquals(
                url, Logic.DecisaoNavegacao.BLOQUEAR_AVISO,
                Logic.decidirNavegacao(
                    url, framePrincipal = true,
                    cachePositivo = false,
                ),
            )
        }
    }

    // ------------------------- loja e pagina restrita

    @Test
    fun lojaEhPaginaRestrita() {
        assertTrue(
            Extensoes.paginaRestrita(
                "https://chromewebstore.google.com/detail/" +
                    "muse-from-meta/abc",
            ),
        )
        assertTrue(
            Extensoes.paginaRestrita(
                "https://chrome.google.com/webstore/detail/x",
            ),
        )
        assertFalse(
            Extensoes.paginaRestrita("https://muse.ai/"),
        )
        assertFalse(
            Extensoes.paginaRestrita(
                "https://chrome.google.com/outra-coisa",
            ),
        )
        assertFalse(
            Extensoes.paginaRestrita(
                "https://chromewebstore.google.com.evil.com/",
            ),
        )
        assertTrue(
            Extensoes.paginaRestrita(
                "https://chromewebstore.google.com./detail/x",
            ),
        )
        assertFalse(
            Extensoes.paginaRestrita(
                "https://chrome.google.com/webstoreXYZ",
            ),
        )
    }

    @Test
    fun contentScriptNaoEntraNaLoja() {
        val manifesto = Extensoes.lerManifesto(
            """
            {
              "manifest_version": 3,
              "name": "Teste",
              "version": "1.0",
              "host_permissions": ["https://*/*"],
              "content_scripts": [{
                "matches": ["https://*/*"],
                "js": ["content.js"],
                "run_at": "document_idle"
              }]
            }
            """.trimIndent(),
        ).manifesto!!
        assertTrue(
            manifesto.scriptsPara(
                "https://chromewebstore.google.com/detail/x",
                "document_idle",
            ).isEmpty(),
        )
        assertEquals(
            1,
            manifesto.scriptsPara(
                "https://example.com/", "document_idle",
            ).size,
        )
    }

    @Test
    fun scriptingNaLojaRecusadoComoChrome() {
        val manifesto = Extensoes.lerManifesto(
            """
            {
              "manifest_version": 3,
              "name": "Teste",
              "version": "1.0",
              "permissions": ["scripting"],
              "host_permissions": ["https://*/*"]
            }
            """.trimIndent(),
        ).manifesto!!
        val erro = Extensoes.validarExecucaoScript(
            manifesto,
            "https://chromewebstore.google.com/detail/x",
            activeTabConcedida = false,
        )
        assertEquals(
            "The extensions gallery cannot be scripted.", erro,
        )
        assertNull(
            Extensoes.validarExecucaoScript(
                manifesto, "https://example.com/",
                activeTabConcedida = false,
            ),
        )
    }

    // ------------------------- backoff do renderer

    @Test
    fun religarRendererTemBackoffETeto() {
        assertEquals(350L, CicloVida.atrasoReligarRenderer(1))
        assertEquals(2_000L, CicloVida.atrasoReligarRenderer(2))
        assertEquals(10_000L, CicloVida.atrasoReligarRenderer(3))
        assertEquals(60_000L, CicloVida.atrasoReligarRenderer(4))
        assertEquals(300_000L, CicloVida.atrasoReligarRenderer(5))
        assertNull(CicloVida.atrasoReligarRenderer(6))
        assertNull(CicloVida.atrasoReligarRenderer(100))
    }

    @Test
    fun documentoEmolduradoVsSubrecurso() {
        assertTrue(Logic.ehDocumentoEmoldurado(false, "iframe"))
        assertTrue(Logic.ehDocumentoEmoldurado(false, null))
        assertFalse(Logic.ehDocumentoEmoldurado(false, "script"))
        assertFalse(Logic.ehDocumentoEmoldurado(false, "style"))
        assertFalse(Logic.ehDocumentoEmoldurado(true, "document"))
        assertTrue(Logic.ehDocumentoEmoldurado(false, "object"))
        assertTrue(Logic.ehDocumentoEmoldurado(false, "embed"))
        assertTrue(Logic.ehDocumentoEmoldurado(false, "frame"))
        assertTrue(Logic.ehDocumentoEmoldurado(false, "fencedframe"))
        assertFalse(Logic.ehDocumentoEmoldurado(false, "empty"))
        assertEquals(
            "iframe",
            Logic.cabecalho(
                mapOf("sec-fetch-dest" to "iframe"),
                "Sec-Fetch-Dest",
            ),
        )
    }
}
