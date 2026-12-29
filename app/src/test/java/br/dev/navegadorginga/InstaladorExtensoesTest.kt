package br.dev.navegadorginga

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PSSParameterSpec
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Incremento 2: instalador de pacote (CRX3 verificado, ZIP
 * seguro, consentimento), diagnostico sem segredo e bootstrap
 * de content script. Chaves de teste geradas aqui; nenhum
 * pacote de terceiro envolvido.
 */
class InstaladorExtensoesTest {

    // ----------------------------------------------------- utilidades

    private fun zipDe(entradas: Map<String, ByteArray>): ByteArray {
        val saida = ByteArrayOutputStream()
        ZipOutputStream(saida).use { zip ->
            for ((nome, conteudo) in entradas) {
                zip.putNextEntry(ZipEntry(nome))
                zip.write(conteudo)
                zip.closeEntry()
            }
        }
        return saida.toByteArray()
    }

    private fun manifesto(
        nome: String = "Eco",
        versao: String = "1.0",
        extra: String = "",
    ): ByteArray = """
        {"manifest_version":3,"name":"$nome","version":"$versao",
         "background":{"service_worker":"fundo.js"}$extra}
    """.trimIndent().toByteArray(Charsets.UTF_8)

    private fun pacoteZip(
        nome: String = "Eco",
        versao: String = "1.0",
        extraManifesto: String = "",
        arquivos: Map<String, ByteArray> = emptyMap(),
    ): ByteArray = zipDe(
        mapOf(
            "manifest.json" to manifesto(nome, versao, extraManifesto),
            "fundo.js" to "// fundo".toByteArray(),
        ) + arquivos
    )

    private fun varint(valor: Long): ByteArray {
        val saida = ByteArrayOutputStream()
        var v = valor
        while (true) {
            val b = (v and 0x7F).toInt()
            v = v ushr 7
            if (v == 0L) {
                saida.write(b)
                break
            }
            saida.write(b or 0x80)
        }
        return saida.toByteArray()
    }

    private fun campoBytes(numero: Int, dados: ByteArray): ByteArray =
        varint((numero.toLong() shl 3) or 2) + varint(dados.size.toLong()) +
            dados

    private fun crxIdDe(chavePublica: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(chavePublica)
            .copyOfRange(0, 16)

    private fun dadosAssinados(
        signedHeaderData: ByteArray,
        zip: ByteArray,
    ): ByteArray {
        val contexto = "CRX3 SignedData\u0000".toByteArray(Charsets.UTF_8)
        val tamanho = ByteArray(4)
        for (i in 0..3) {
            tamanho[i] = ((signedHeaderData.size shr (8 * i)) and 0xFF)
                .toByte()
        }
        return contexto + tamanho + signedHeaderData + zip
    }

    private fun montarCrx(
        zip: ByteArray,
        provas: List<Triple<Int, KeyPair, String>>,
        crxId: ByteArray,
    ): ByteArray {
        val signedHeaderData = campoBytes(1, crxId)
        val header = ByteArrayOutputStream()
        for ((campo, par, algoritmo) in provas) {
            val assinatura = when (algoritmo) {
                "pss" -> Signature.getInstance("RSASSA-PSS").apply {
                    setParameter(
                        PSSParameterSpec(
                            "SHA-256", "MGF1",
                            MGF1ParameterSpec.SHA256, 32, 1,
                        )
                    )
                    initSign(par.private)
                    update(dadosAssinados(signedHeaderData, zip))
                }.sign()
                else -> Signature.getInstance(algoritmo).apply {
                    initSign(par.private)
                    update(dadosAssinados(signedHeaderData, zip))
                }.sign()
            }
            val prova = campoBytes(1, par.public.encoded) +
                campoBytes(2, assinatura)
            header.write(campoBytes(campo, prova))
        }
        header.write(campoBytes(10000, signedHeaderData))
        val headerBytes = header.toByteArray()
        val saida = ByteArrayOutputStream()
        saida.write("Cr24".toByteArray(Charsets.UTF_8))
        for (valor in listOf(3, headerBytes.size)) {
            for (i in 0..3) {
                saida.write((valor shr (8 * i)) and 0xFF)
            }
        }
        saida.write(headerBytes)
        saida.write(zip)
        return saida.toByteArray()
    }

    private fun parRsa(bits: Int = 2048): KeyPair =
        KeyPairGenerator.getInstance("RSA").apply {
            initialize(bits)
        }.genKeyPair()

    private fun parEc(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.genKeyPair()

    // ------------------------------------------------------------ CRX

    @Test
    fun crxRsaValidoVerificaEIdConfere() {
        val par = parRsa()
        val zip = pacoteZip()
        val crx = montarCrx(
            zip, listOf(Triple(2, par, "SHA256withRSA")),
            crxIdDe(par.public.encoded),
        )
        val analise = PacoteExtensao.analisarCrx(crx)
        assertTrue(analise.erro ?: "", analise.ok)
        assertEquals(
            PacoteExtensao.idDeCrxId(crxIdDe(par.public.encoded)),
            analise.valor!!.id,
        )
        assertTrue(Extensoes.idValido(analise.valor.id))
    }

    @Test
    fun crxEcdsaValidoVerifica() {
        val par = parEc()
        val crx = montarCrx(
            pacoteZip(), listOf(Triple(3, par, "SHA256withECDSA")),
            crxIdDe(par.public.encoded),
        )
        assertTrue(PacoteExtensao.analisarCrx(crx).ok)
    }

    @Test
    fun crxRsaPssTambemVerifica() {
        val par = parRsa()
        val crx = montarCrx(
            pacoteZip(), listOf(Triple(2, par, "pss")),
            crxIdDe(par.public.encoded),
        )
        assertTrue(PacoteExtensao.analisarCrx(crx).ok)
    }

    @Test
    fun crxAdulteradoNoZipERecusado() {
        val par = parRsa()
        val crx = montarCrx(
            pacoteZip(), listOf(Triple(2, par, "SHA256withRSA")),
            crxIdDe(par.public.encoded),
        )
        val adulterado = crx.copyOf()
        adulterado[adulterado.size - 5] =
            (adulterado[adulterado.size - 5].toInt() xor 1).toByte()
        val analise = PacoteExtensao.analisarCrx(adulterado)
        assertFalse(analise.ok)
        assertTrue(analise.erro!!.contains("Assinatura"))
    }

    @Test
    fun crxIdDeOutraChaveERecusado() {
        val par = parRsa()
        val outro = parRsa()
        val crx = montarCrx(
            pacoteZip(), listOf(Triple(2, par, "SHA256withRSA")),
            crxIdDe(outro.public.encoded),
        )
        assertFalse(PacoteExtensao.analisarCrx(crx).ok)
    }

    @Test
    fun crxDuasProvasUmaRuimRecusa() {
        val bom = parRsa()
        val ruim = parEc()
        val zip = pacoteZip()
        val crx = montarCrx(
            zip,
            listOf(
                Triple(2, bom, "SHA256withRSA"),
                Triple(3, ruim, "SHA256withECDSA"),
            ),
            crxIdDe(bom.public.encoded),
        )
        assertTrue(PacoteExtensao.analisarCrx(crx).ok)
        val adulterado = crx.copyOf()
        adulterado[adulterado.size - 1] =
            (adulterado[adulterado.size - 1].toInt() xor 1).toByte()
        assertFalse(PacoteExtensao.analisarCrx(adulterado).ok)
    }

    @Test
    fun crxMagicEVersaoErradosRecusam() {
        val zip = pacoteZip()
        assertFalse(PacoteExtensao.analisarCrx(zip).ok)
        val par = parRsa()
        val crx = montarCrx(
            zip, listOf(Triple(2, par, "SHA256withRSA")),
            crxIdDe(par.public.encoded),
        )
        val versao2 = crx.copyOf()
        versao2[4] = 2
        assertFalse(PacoteExtensao.analisarCrx(versao2).ok)
    }

    @Test
    fun crxHeaderGiganteRecusa() {
        val falso = ByteArray(64)
        "Cr24".toByteArray().copyInto(falso, 0)
        falso[4] = 3
        // tamanho do header = 0x7FFFFFFF
        for (i in 8..11) falso[i] = 0x7F
        assertFalse(PacoteExtensao.analisarCrx(falso).ok)
    }

    @Test
    fun crxSemProvaRecusa() {
        val zip = pacoteZip()
        val signed = campoBytes(1, ByteArray(16))
        val header = campoBytes(10000, signed)
        val saida = ByteArrayOutputStream()
        saida.write("Cr24".toByteArray())
        for (valor in listOf(3, header.size)) {
            for (i in 0..3) saida.write((valor shr (8 * i)) and 0xFF)
        }
        saida.write(header)
        saida.write(zip)
        assertFalse(PacoteExtensao.analisarCrx(saida.toByteArray()).ok)
    }

    @Test
    fun crxChaveRsaPequenaRecusa() {
        val par = parRsa(512)
        val crx = montarCrx(
            pacoteZip(), listOf(Triple(2, par, "SHA256withRSA")),
            crxIdDe(par.public.encoded),
        )
        assertFalse(PacoteExtensao.analisarCrx(crx).ok)
    }

    @Test
    fun crxCampoDesconhecidoEPulado() {
        val par = parRsa()
        val zip = pacoteZip()
        val crx = montarCrx(
            zip, listOf(Triple(2, par, "SHA256withRSA")),
            crxIdDe(par.public.encoded),
        )
        // Reinsere um campo desconhecido (7, varint) no header:
        // a assinatura nao cobre o header inteiro, so o signed
        // data + zip, entao continua valido (como no Chromium).
        val tamanhoHeader = (crx[8].toInt() and 0xFF) or
            ((crx[9].toInt() and 0xFF) shl 8)
        val header = crx.copyOfRange(12, 12 + tamanhoHeader)
        val novoHeader = header + varint((7L shl 3) or 0) + varint(42)
        val saida = ByteArrayOutputStream()
        saida.write("Cr24".toByteArray())
        for (valor in listOf(3, novoHeader.size)) {
            for (i in 0..3) saida.write((valor shr (8 * i)) and 0xFF)
        }
        saida.write(novoHeader)
        saida.write(crx.copyOfRange(12 + tamanhoHeader, crx.size))
        assertTrue(PacoteExtensao.analisarCrx(saida.toByteArray()).ok)
    }

    // ------------------------------------------------------------ ZIP

    @Test
    fun zipValidoAnalisa() {
        val analise = PacoteExtensao.analisarZip(pacoteZip())
        assertTrue(analise.erro ?: "", analise.ok)
        assertEquals(2, analise.valor!!.entradas.size)
    }

    @Test
    fun zipSlipRecusa() {
        val zip = zipDe(
            mapOf(
                "manifest.json" to manifesto(),
                "../fora.js" to "x".toByteArray(),
            )
        )
        assertFalse(PacoteExtensao.analisarZip(zip).ok)
        assertFalse(PacoteExtensao.nomeEntradaSeguro("../fora.js"))
        assertFalse(PacoteExtensao.nomeEntradaSeguro("/abs.js"))
        assertFalse(PacoteExtensao.nomeEntradaSeguro("a\\b.js"))
        assertFalse(PacoteExtensao.nomeEntradaSeguro("C:/x.js"))
        assertFalse(PacoteExtensao.nomeEntradaSeguro("a//b.js"))
        assertFalse(PacoteExtensao.nomeEntradaSeguro("__ginga/ponte.js"))
        assertTrue(PacoteExtensao.nomeEntradaSeguro("pasta/arquivo.js"))
    }

    @Test
    fun zipDuplicadoRecusa() {
        // ZipOutputStream recusa duplicado; monta na mao via
        // dois zips concatenados nao serve. Usa nomes que so
        // diferem em caixa, que o nosso leitor recusa.
        val zip = zipDe(
            mapOf(
                "manifest.json" to manifesto(),
                "Fundo.js" to "a".toByteArray(),
                "fundo.js" to "b".toByteArray(),
            )
        )
        assertFalse(PacoteExtensao.analisarZip(zip).ok)
    }

    @Test
    fun zipBombRatioRecusa() {
        val zeros = ByteArray(3 * 1024 * 1024)
        val zip = zipDe(
            mapOf(
                "manifest.json" to manifesto(),
                "fundo.js" to zeros,
            )
        )
        val analise = PacoteExtensao.analisarZip(zip)
        assertFalse(analise.ok)
        assertTrue(analise.erro!!.contains("zip bomb"))
    }

    @Test
    fun zipExecutavelNativoRecusa() {
        val so = pacoteZip(
            arquivos = mapOf("lib.so" to byteArrayOf(0x7F, 0x45, 0x4C, 0x46))
        )
        assertFalse(PacoteExtensao.analisarZip(so).ok)
        val elfDisfarcado = pacoteZip(
            arquivos = mapOf(
                "dados.bin" to byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 1, 2)
            )
        )
        assertFalse(PacoteExtensao.analisarZip(elfDisfarcado).ok)
        val wasm = pacoteZip(
            arquivos = mapOf(
                "modulo.wasm" to byteArrayOf(0, 0x61, 0x73, 0x6D, 1, 0)
            )
        )
        assertTrue(PacoteExtensao.analisarZip(wasm).ok)
    }

    @Test
    fun zipSemManifestoNaRaizRecusa() {
        val zip = zipDe(mapOf("sub/manifest.json" to manifesto()))
        assertFalse(PacoteExtensao.analisarZip(zip).ok)
    }

    @Test
    fun zipLinkSimbolicoRecusa() {
        val zip = pacoteZip(
            arquivos = mapOf("atalho" to "/etc/passwd".toByteArray())
        )
        // Remenda os atributos externos da entrada "atalho" no
        // diretorio central para link simbolico Unix.
        val remendado = zip.copyOf()
        var pos = 0
        var achou = false
        while (pos + 46 < remendado.size) {
            if (remendado[pos] == 0x50.toByte() &&
                remendado[pos + 1] == 0x4B.toByte() &&
                remendado[pos + 2] == 0x01.toByte() &&
                remendado[pos + 3] == 0x02.toByte()
            ) {
                val nomeLen = (remendado[pos + 28].toInt() and 0xFF) or
                    ((remendado[pos + 29].toInt() and 0xFF) shl 8)
                val nome = String(
                    remendado, pos + 46, nomeLen, Charsets.UTF_8,
                )
                if (nome == "atalho") {
                    val modo = 0xA1FF // link simbolico 0777
                    remendado[pos + 40] = (modo and 0xFF).toByte()
                    remendado[pos + 41] = ((modo shr 8) and 0xFF).toByte()
                    achou = true
                }
            }
            pos++
        }
        assertTrue(achou)
        assertFalse(PacoteExtensao.analisarZip(remendado).ok)
    }

    @Test
    fun zipCorrompidoRecusa() {
        val zip = pacoteZip()
        val corrompido = zip.copyOf()
        corrompido[40] = (corrompido[40].toInt() xor 0xFF).toByte()
        assertFalse(PacoteExtensao.analisarZip(corrompido).ok)
    }

    // -------------------------------------------------- pacote inteiro

    @Test
    fun pacoteZipOrigemSemAssinaturaComAviso() {
        val analise = PacoteExtensao.analisarPacote(pacoteZip())
        assertTrue(analise.erro ?: "", analise.ok)
        assertEquals(
            PacoteExtensao.OrigemPacote.ZIP_SEM_ASSINATURA,
            analise.valor!!.origem,
        )
        assertTrue(
            analise.valor.avisos.any { it.contains("sem assinatura") }
        )
    }

    @Test
    fun pacoteCrxOrigemVerificada() {
        val par = parRsa()
        val crx = montarCrx(
            pacoteZip(), listOf(Triple(2, par, "SHA256withRSA")),
            crxIdDe(par.public.encoded),
        )
        val analise = PacoteExtensao.analisarPacote(crx)
        assertTrue(analise.erro ?: "", analise.ok)
        assertEquals(
            PacoteExtensao.OrigemPacote.CRX_VERIFICADO,
            analise.valor!!.origem,
        )
    }

    @Test
    fun pacoteArquivoReferenciadoFaltandoRecusa() {
        val zip = zipDe(mapOf("manifest.json" to manifesto()))
        val analise = PacoteExtensao.analisarPacote(zip)
        assertFalse(analise.ok)
        assertTrue(analise.erro!!.contains("fundo.js"))
    }

    @Test
    fun pacoteManifestoInvalidoRecusa() {
        val zip = zipDe(
            mapOf(
                "manifest.json" to
                    """{"manifest_version":2,"name":"X","version":"1"}"""
                        .toByteArray(),
                "fundo.js" to "x".toByteArray(),
            )
        )
        assertFalse(PacoteExtensao.analisarPacote(zip).ok)
    }

    @Test
    fun pacoteFormatoDesconhecidoRecusa() {
        assertFalse(
            PacoteExtensao.analisarPacote("ola".toByteArray()).ok
        )
    }

    @Test
    fun idZipEstavelEntreVersoes() {
        val v1 = PacoteExtensao.analisarPacote(
            pacoteZip(versao = "1.0")
        ).valor!!
        val v2 = PacoteExtensao.analisarPacote(
            pacoteZip(versao = "2.0")
        ).valor!!
        assertEquals(v1.id, v2.id)
    }

    @Test
    fun nomeI18nResolvidoNoConsentimento() {
        val zip = zipDe(
            mapOf(
                "manifest.json" to """
                    {"manifest_version":3,"name":"__MSG_nome__",
                     "version":"1.0","default_locale":"en",
                     "background":{"service_worker":"fundo.js"}}
                """.trimIndent().toByteArray(),
                "fundo.js" to "x".toByteArray(),
                "_locales/en/messages.json" to
                    """{"nome":{"message":"Eco Traduzido"}}"""
                        .toByteArray(),
            )
        )
        val analise = PacoteExtensao.analisarPacote(zip)
        assertTrue(analise.erro ?: "", analise.ok)
        assertEquals("Eco Traduzido", analise.valor!!.nomeResolvido)
    }

    // ---------------------------------------------- consentimento

    @Test
    fun consentimentoListaPermissoesESites() {
        val analise = PacoteExtensao.analisarPacote(
            pacoteZip(
                extraManifesto = """,
                "permissions":["debugger","storage","nativeMessaging"],
                "host_permissions":["https://*/*","http://*/*"],
                "optional_permissions":["management"]""",
            )
        ).valor!!
        val consentimento =
            PacoteExtensao.montarConsentimento(analise, null)
        val texto = consentimento.linhas.joinToString("\n")
        assertTrue(texto.contains("robo"))
        assertTrue(texto.contains("TODOS os sites"))
        assertTrue(texto.contains("NAO"))
        assertTrue(
            consentimento.avisos.any { it.contains("TODOS os sites") }
        )
        assertEquals("Instalar", consentimento.rotuloConfirmar)
    }

    @Test
    fun consentimentoAtualizacaoEDowngrade() {
        val analise = PacoteExtensao.analisarPacote(
            pacoteZip(versao = "2.0")
        ).valor!!
        val atualizacao =
            PacoteExtensao.montarConsentimento(analise, "1.0")
        assertEquals("Atualizar", atualizacao.rotuloConfirmar)
        assertTrue(
            atualizacao.linhas.any { it.contains("mantendo os dados") }
        )
        val downgrade =
            PacoteExtensao.montarConsentimento(analise, "3.0")
        assertTrue(
            downgrade.avisos.any { it.contains("MENOR") }
        )
        val mesma = PacoteExtensao.montarConsentimento(analise, "2.0")
        assertEquals("Reinstalar", mesma.rotuloConfirmar)
    }

    @Test
    fun descricaoPermissaoAlvoCompleta() {
        for (permissao in Extensoes.PERMISSOES_ALVO +
            Extensoes.PERMISSOES_ALVO_OPCIONAIS) {
            val descricao = PacoteExtensao.descricaoPermissao(permissao)
            assertFalse(
                permissao,
                descricao.contains("desconhecida"),
            )
        }
    }

    @Test
    fun descricaoHostClara() {
        assertEquals(
            "TODOS os sites",
            PacoteExtensao.descricaoHost("*://*/*"),
        )
        assertEquals(
            "exemplo.com e seus subdominios",
            PacoteExtensao.descricaoHost("https://*.exemplo.com/*"),
        )
        assertEquals(
            "muse.ai",
            PacoteExtensao.descricaoHost("https://muse.ai/*"),
        )
    }

    @Test
    fun compararVersoesNumerico() {
        assertTrue(PacoteExtensao.compararVersoes("2.0", "1.9") > 0)
        assertTrue(PacoteExtensao.compararVersoes("1.0", "1.0.1") < 0)
        assertEquals(0, PacoteExtensao.compararVersoes("1.0", "1.0.0"))
        assertTrue(
            PacoteExtensao.compararVersoes("2.1.125", "2.1.99") > 0
        )
    }

    // ------------------------------------------------------ disco

    @Test
    fun extrairETrocarAtomicoPreservaDados() {
        val raiz = Files.createTempDirectory("ginga-ext").toFile()
        try {
            val destino = File(raiz, "extensoes/id-teste")
            val dados = File(raiz, "extensoes-dados/id-teste")
            dados.mkdirs()
            File(dados, "storage.json").writeText("""{"login":"ok"}""")

            val staging1 = File(raiz, "extensoes/.staging-1")
            val extracao1 = PacoteExtensao.extrairZipSeguro(
                pacoteZip(versao = "1.0"), staging1,
            )
            assertTrue(extracao1.erro ?: "", extracao1.ok)
            assertNull(
                PacoteExtensao.trocarPastaAtomica(staging1, destino)
            )
            assertTrue(File(destino, "manifest.json").exists())

            // Atualizacao: pacote novo entra, dados intactos.
            val staging2 = File(raiz, "extensoes/.staging-2")
            assertTrue(
                PacoteExtensao.extrairZipSeguro(
                    pacoteZip(versao = "2.0"), staging2,
                ).ok
            )
            assertNull(
                PacoteExtensao.trocarPastaAtomica(staging2, destino)
            )
            assertTrue(
                File(destino, "manifest.json").readText()
                    .contains("2.0")
            )
            assertEquals(
                """{"login":"ok"}""",
                File(dados, "storage.json").readText(),
            )
            // Sem backup esquecido.
            assertFalse(
                File(raiz, "extensoes").listFiles()!!.any {
                    it.name.startsWith(".backup-")
                }
            )
        } finally {
            raiz.deleteRecursively()
        }
    }

    @Test
    fun trocarComStagingInexistenteMantemAntiga() {
        val raiz = Files.createTempDirectory("ginga-ext").toFile()
        try {
            val destino = File(raiz, "extensoes/id")
            destino.mkdirs()
            File(destino, "manifest.json").writeText("{}")
            val erro = PacoteExtensao.trocarPastaAtomica(
                File(raiz, "extensoes/.staging-x"), destino,
            )
            assertNotNull(erro)
            assertTrue(File(destino, "manifest.json").exists())
        } finally {
            raiz.deleteRecursively()
        }
    }

    @Test
    fun apagarRecursivoForaDaRaizRecusa() {
        val raiz = Files.createTempDirectory("ginga-ext").toFile()
        try {
            val fora = File(raiz, "fora.txt")
            fora.writeText("x")
            val permitida = File(raiz, "dentro").apply { mkdirs() }
            assertFalse(
                PacoteExtensao.apagarRecursivo(fora, permitida)
            )
            assertTrue(fora.exists())
            assertFalse(
                PacoteExtensao.apagarRecursivo(permitida, permitida)
            )
            val dentro = File(permitida, "a.txt")
            dentro.writeText("y")
            assertTrue(
                PacoteExtensao.apagarRecursivo(dentro, permitida)
            )
            assertFalse(dentro.exists())
        } finally {
            raiz.deleteRecursively()
        }
    }

    @Test
    fun apagarNaoSegueLinkSimbolico() {
        val raiz = Files.createTempDirectory("ginga-ext").toFile()
        try {
            val alvo = File(raiz, "alvo.txt")
            alvo.writeText("importante")
            val pasta = File(raiz, "pasta").apply { mkdirs() }
            val link = File(pasta, "link")
            Files.createSymbolicLink(link.toPath(), alvo.toPath())
            assertTrue(PacoteExtensao.apagarRecursivo(pasta, raiz))
            assertTrue(alvo.exists())
        } finally {
            raiz.deleteRecursively()
        }
    }

    // ---------------------------------------------- diagnostico

    @Test
    fun limparSegredosRemoveTokenEQuery() {
        val limpo = PacoteExtensao.limparSegredos(
            "falha em https://muse.ai/login?code=abc123&x=1 " +
                "Authorization: Bearer segredo123 " +
                "access_token=xyz789"
        )
        assertFalse(limpo.contains("abc123"))
        assertFalse(limpo.contains("segredo123"))
        assertFalse(limpo.contains("xyz789"))
        assertTrue(limpo.contains("https://muse.ai/login"))
    }

    @Test
    fun limparSegredosRemoveJwtEHex() {
        val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.assinatura"
        val limpo = PacoteExtensao.limparSegredos(
            "jwt $jwt hash " + "a".repeat(64)
        )
        assertFalse(limpo.contains("eyJ"))
        assertFalse(limpo.contains("a".repeat(64)))
    }

    @Test
    fun registroDiagnosticoTetoDedupeEJson() {
        val registro = PacoteExtensao.RegistroDiagnostico(teto = 3)
        registro.registrar("fundo", "erro 1", 1)
        registro.registrar("fundo", "erro 1", 2)
        assertEquals(1, registro.lista().size)
        registro.registrar("fundo", "erro 2", 3)
        registro.registrar("painel", "erro 3", 4)
        registro.registrar("painel", "erro 4", 5)
        assertEquals(3, registro.lista().size)
        assertEquals("erro 2", registro.lista().first().mensagem)
        val restaurado = PacoteExtensao.RegistroDiagnostico(teto = 3)
        restaurado.restaurarJson(registro.paraJson())
        assertEquals(
            registro.lista().map { it.mensagem },
            restaurado.lista().map { it.mensagem },
        )
    }

    // ------------------------------------------- bootstrap/origens

    @Test
    fun regrasOrigemDosPadroes() {
        fun padrao(texto: String) =
            Extensoes.PadraoMatch.analisar(texto)!!
        assertEquals(
            setOf("*"),
            PacoteExtensao.regrasOrigem(listOf(padrao("*://*/*"))),
        )
        assertEquals(
            setOf("https://*.exemplo.com"),
            PacoteExtensao.regrasOrigem(
                listOf(padrao("https://*.exemplo.com/app/*"))
            ),
        )
        assertEquals(
            setOf("*"),
            PacoteExtensao.regrasOrigem(
                listOf(padrao("https://*/*"), padrao("http://*/*"))
            ),
        )
    }

    @Test
    fun bootstrapComGateEConfigEmClausura() {
        val ponte = "// INICIO-MATCHER\nfunction __gingaExtCasaAlgum()" +
            "{return true;}\n// FIM-MATCHER\n// ponte"
        val matcher = PacoteExtensao.extrairMatcherJs(ponte)
        assertNotNull(matcher)
        val bootstrap = PacoteExtensao.montarBootstrapConteudo(
            configJson = """{"token":"T"}""",
            ponteFonte = ponte,
            matcherJs = matcher!!,
            padroes = listOf("https://exemplo.com/*"),
            exclusoes = emptyList(),
            css = listOf("body{color:red}"),
            scriptsJs = listOf("console.log(1)"),
            sufixoErro = "abc",
        )
        assertTrue(bootstrap.contains("__gingaExtCasaAlgum(__padroes"))
        assertTrue(bootstrap.contains("__gingaExtConfigArg"))
        assertFalse(bootstrap.contains("window.__gingaExtConfig="))
        assertTrue(bootstrap.contains("__gingaExtReportarErro_abc"))
    }

    @Test
    fun regrasDnrValidacaoEPersistencia() {
        val regras = Extensoes.validarRegrasDnr(
            listOf(
                mapOf("id" to 1.0, "priority" to 1.0),
                mapOf("id" to 1.0),
                mapOf("id" to -2.0),
                mapOf("semId" to true),
                "lixo",
            )
        )
        assertEquals(1, regras.size)
        val json = Extensoes.regrasDnrParaJson(regras)
        assertEquals(1, Extensoes.regrasDnrDeJson(json).size)
        assertTrue(Extensoes.regrasDnrDeJson("nao-json").isEmpty())
    }
}
