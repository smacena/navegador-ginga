package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regras de percepcao de velocidade (0.3.4): Postel na barra,
 * validacao na hora e espera honesta. So logica pura aqui; a
 * sensacao na mao so o S22 prova.
 */
class VelocidadeTest {

    // ------------------------------------------------------ Postel

    @Test
    fun postelArrumaEspacosEVirgulaNoDominio() {
        assertEquals(
            "https://g1.globo.com",
            Logic.normalizarEndereco("  g1 . globo . com  "),
        )
        assertEquals(
            "https://www.exemplo.com",
            Logic.normalizarEndereco("www,exemplo,com"),
        )
        assertEquals(
            "https://exemplo.com",
            Logic.normalizarEndereco("www..exemplo.com.".removePrefix("www..")),
        )
        assertEquals(
            "https://www.exemplo.com",
            Logic.normalizarEndereco("www..exemplo.com."),
        )
    }

    @Test
    fun postelArrumaEsquemaTorto() {
        assertEquals(
            "https://exemplo.com/pagina",
            Logic.normalizarEndereco("https//exemplo.com/pagina"),
        )
        assertEquals(
            "https://exemplo.com",
            Logic.normalizarEndereco("https:/exemplo.com"),
        )
        assertEquals(
            "http://exemplo.com",
            Logic.normalizarEndereco("http: //exemplo.com"),
        )
    }

    @Test
    fun postelCorrigeTldObvioEEspacoNoCaminho() {
        assertEquals(
            "https://exemplo.com",
            Logic.normalizarEndereco("exemplo.con"),
        )
        assertEquals(
            "https://exemplo.com/minha%20pagina",
            Logic.normalizarEndereco("exemplo.com/minha pagina"),
        )
    }

    @Test
    fun postelNaoTransformaBuscaEmUrlNemAbreTruque() {
        assertTrue(
            Logic.normalizarEndereco("receita, bolo")
                .startsWith("https://duckduckgo.com/?q="),
        )
        assertTrue(
            Logic.normalizarEndereco("g1 globo")
                .startsWith("https://duckduckgo.com/?q="),
        )
        assertTrue(
            Logic.normalizarEndereco("banco.com@evil.com")
                .startsWith("https://duckduckgo.com/?q="),
        )
        // Com esquema, userinfo tambem vira busca: nao abre o
        // host escondido.
        assertTrue(
            Logic.normalizarEndereco("https://banco.com@evil.com/")
                .startsWith("https://duckduckgo.com/?q=")
        )
    }

    @Test
    fun postelNaoInventaDominioDeBusca() {
        for (busca in listOf("1,5", "3,14", "hello,world", "sim,nao",
            "dr . house", "fim. comeco", "g1 . globo")) {
            assertTrue(
                busca,
                Logic.normalizarEndereco(busca)
                    .startsWith("https://duckduckgo.com/?q="),
            )
        }
        // Dominio sem correcao continua dominio, TLD raro incluido.
        assertEquals(
            "https://exemplo.museum",
            Logic.normalizarEndereco("exemplo.museum"),
        )
    }

    @Test
    fun postelFragmentoSpaPreservadoERemotoExato() {
        assertEquals(
            "https://app.exemplo.com/#/rota",
            Logic.normalizarEndereco("https://app.exemplo.com/#/rota"),
        )
        assertEquals(
            "https://exemplo.com/pag#rota",
            Logic.normalizarEndereco("exemplo.com/pag#rota"),
        )
        // Comando remoto nao ganha correcao Postel: endereco exato.
        assertEquals(
            "https://exemplo.con",
            Logic.normalizarEndereco("exemplo.con", postel = false),
        )
    }

    @Test
    fun postelNaoFuraBloqueioDePrivado() {
        // Nunca abre o host privado: vira busca ou e barrado.
        for (entrada in listOf("127,0,0,1", "127 . 0 . 0 . 1",
            "http:127.0.0.1", "127.0.0.1")) {
            val url = Logic.normalizarEndereco(entrada)
            assertTrue(
                entrada,
                url.startsWith("https://duckduckgo.com/?q=") ||
                    !Logic.urlPermitida(url),
            )
        }
    }

    // ---------------------------------------------- validacao na hora

    @Test
    fun validarTempoSessaoNaHora() {
        assertTrue(Logic.validarTempoSessao("0", "30", false).valido)
        assertTrue(Logic.validarTempoSessao("", "", true).valido)
        assertFalse(Logic.validarTempoSessao("", "", false).valido)
        assertFalse(Logic.validarTempoSessao("0", "0", false).valido)
        assertFalse(Logic.validarTempoSessao("99999", "0", false).valido)
        assertTrue(
            Logic.validarTempoSessao("1", "30", false).mensagem
                .contains("1 h 30 min"),
        )
        assertFalse(Logic.validarTempoSessao("-5", "0", false).valido)
        assertTrue(
            Logic.validarTempoSessao("720", "0", false).mensagem
                .contains("30 dia"),
        )
    }

    @Test
    fun validarSeletorCssNaHora() {
        assertTrue(Logic.validarSeletorCss("article p").valido)
        assertTrue(Logic.validarSeletorCss("a[href=\"x\"]").valido)
        assertFalse(Logic.validarSeletorCss("").valido)
        assertFalse(Logic.validarSeletorCss("a[href").valido)
        assertFalse(Logic.validarSeletorCss("div:nth-child(2").valido)
        assertFalse(Logic.validarSeletorCss("a[href=\"x]").valido)
        assertFalse(Logic.validarSeletorCss("p)").valido)
        assertFalse(Logic.validarSeletorCss("div >").valido)
        assertFalse(Logic.validarSeletorCss("..a").valido)
        assertTrue(Logic.validarSeletorCss(".a\\]b").valido)
    }

    // ------------------------------------------------ espera honesta

    @Test
    fun rotulosDeEsperaSemPercentualInventado() {
        assertEquals("Gerando PDF…", Logic.rotuloEspera("Gerando PDF", 200))
        assertEquals("Gerando PDF… 3 s", Logic.rotuloEspera("Gerando PDF", 3_400))
        assertEquals(
            "Carregando g1.globo.com · 42%",
            Logic.rotuloCarregando("g1.globo.com", 42, 2_000),
        )
        assertTrue(
            Logic.rotuloCarregando("g1.globo.com", 42, 20_000)
                .contains("demorando"),
        )
        // Percentual absurdo do WebView e cortado, nao exibido cru.
        assertEquals(
            "Carregando pagina · 100%",
            Logic.rotuloCarregando(null, 250, 0),
        )
    }
}
