package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals as assertEq
import org.junit.Assert.assertTrue
import org.junit.Test

class AbasTest {

    @Test
    fun abrirAtivaNovaERespeitaLimite() {
        val abas = Logic.Abas(maximo = 3)
        val a = abas.abrir()!!
        val b = abas.abrir()!!
        assertEquals(b, abas.ativaId)
        assertEquals(2, abas.quantidade)
        abas.abrir()
        assertNull(abas.abrir())
        assertEquals(3, abas.quantidade)
        assertTrue(abas.ativar(a))
        assertEquals(0, abas.indiceAtiva)
        assertFalse(abas.ativar(999L))
    }

    @Test
    fun fecharAtivaAtivaVizinha() {
        val abas = Logic.Abas()
        val a = abas.abrir()!!
        val b = abas.abrir()!!
        val c = abas.abrir()!!
        abas.ativar(b)
        assertEquals(c, abas.fechar(b))
        assertEquals(listOf(a, c), abas.lista)
        // Fechar nao ativa nao troca a ativa.
        assertEquals(c, abas.fechar(a))
        assertEquals(c, abas.ativaId)
    }

    @Test
    fun fecharUltimaDaListaAtivaAnterior() {
        val abas = Logic.Abas()
        val a = abas.abrir()!!
        val b = abas.abrir()!!
        assertEquals(a, abas.fechar(b))
    }

    @Test
    fun fecharUnicaAbreNovaNoLugar() {
        val abas = Logic.Abas()
        val a = abas.abrir()!!
        val nova = abas.fechar(a)
        assertTrue(nova != a)
        assertEquals(1, abas.quantidade)
        assertEquals(nova, abas.ativaId)
    }

    @Test
    fun janelaDeMidiaSoAposToque() {
        assertFalse(Logic.midiaLiberada(0, 1_000))
        assertTrue(Logic.midiaLiberada(1_000, 1_000))
        assertTrue(Logic.midiaLiberada(1_000, 1_000 + Logic.JANELA_MIDIA_MS))
        assertFalse(Logic.midiaLiberada(1_000, 1_001 + Logic.JANELA_MIDIA_MS))
        assertFalse(Logic.midiaLiberada(5_000, 1_000))
    }

    @Test
    fun hostDaUrlParaListaDeAbas() {
        assertEq("g1.globo.com", Logic.hostDaUrl("https://g1.globo.com/x"))
        assertEq("exemplo.com", Logic.hostDaUrl("https://www.exemplo.com/"))
        assertEq("meu_site.com", Logic.hostDaUrl("https://meu_site.com/a"))
        assertNull(Logic.hostDaUrl(""))
        assertNull(Logic.hostDaUrl("about:blank"))
    }
}
