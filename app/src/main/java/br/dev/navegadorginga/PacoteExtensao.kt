package br.dev.navegadorginga

import java.io.ByteArrayInputStream
import java.io.File
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PSSParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * Instalador de pacote de extensao (incremento 2): logica pura,
 * testavel na JVM, sem Android.
 *
 * O canal e oficial e manual: o app NAO baixa pacote da loja por
 * conta propria nem contorna a distribuicao. O Sandro obtem o
 * arquivo pelo canal oficial (https://muse.ai/chrome-extension
 * leva a instalacao no Chrome; de la ele traz o .crx) e escolhe o
 * arquivo no seletor do Android. Aqui o pacote e conferido sem
 * ser modificado: CRX3 tem a assinatura verificada (pacote
 * adulterado e recusado), ZIP entra sem assinatura e o
 * consentimento avisa isso em letras claras.
 *
 * Seguranca do instalador e o coracao deste incremento: pacote
 * hostil nao escapa da pasta (zip-slip), nao estoura o aparelho
 * (tetos de tamanho/quantidade/ratio contra zip bomb), nao traz
 * executavel nativo nem link simbolico, e nada e instalado sem a
 * tela de consentimento em pt-BR que ele confirma.
 */
object PacoteExtensao {

    const val TETO_PACOTE_BYTES = 50 * 1024 * 1024
    const val TETO_HEADER_CRX = 8 * 1024 * 1024
    const val TETO_ENTRADAS = 5_000
    const val TETO_TOTAL_EXTRAIDO = 100L * 1024 * 1024
    const val TETO_ARQUIVO_BYTES = 50L * 1024 * 1024
    const val TETO_MANIFESTO_BYTES = 1024 * 1024
    const val RATIO_MAXIMO = 100L
    const val URL_OFICIAL = "https://muse.ai/chrome-extension"

    class Resultado<T>(val valor: T?, val erro: String?) {
        val ok: Boolean get() = erro == null && valor != null
        companion object {
            fun <T> sucesso(valor: T) = Resultado(valor, null)
            fun <T> falha(erro: String) = Resultado<T>(null, erro)
        }
    }

    // ---------------------------------------------------------- CRX3

    data class ProvaCrx(
        val tipo: String, // "rsa" ou "ecdsa"
        val chavePublica: ByteArray,
        val assinatura: ByteArray,
    )

    data class CrxAnalisado(
        val id: String,
        val crxId: ByteArray,
        val provas: List<ProvaCrx>,
        val inicioZip: Int,
    )

    /**
     * Le e VERIFICA um CRX3: magic Cr24, versao 3, header
     * protobuf (CrxFileHeader), ZIP apos 12+N. Toda prova
     * (RSA/ECDSA SHA-256 sobre "CRX3 SignedData\0" + tamanho LE
     * + signed_header_data + zip) precisa verificar, e ao menos
     * uma chave precisa derivar o crx_id assinado. Qualquer
     * desvio recusa o pacote inteiro.
     */
    fun analisarCrx(bytes: ByteArray): Resultado<CrxAnalisado> {
        if (bytes.size > TETO_PACOTE_BYTES) {
            return Resultado.falha("Pacote grande demais (teto de 50 MB).")
        }
        if (bytes.size < 12) return Resultado.falha("Arquivo curto demais para ser CRX.")
        if (!(bytes[0] == 'C'.code.toByte() && bytes[1] == 'r'.code.toByte() &&
                bytes[2] == '2'.code.toByte() && bytes[3] == '4'.code.toByte())
        ) {
            return Resultado.falha("Nao e um pacote CRX (magic Cr24 ausente).")
        }
        val versao = lerLe32(bytes, 4)
        if (versao != 3L) {
            return Resultado.falha(
                "Versao de CRX nao suportada: $versao (so CRX3)."
            )
        }
        val tamanhoHeader = lerLe32(bytes, 8)
        if (tamanhoHeader <= 0 || tamanhoHeader > TETO_HEADER_CRX) {
            return Resultado.falha("Header CRX com tamanho invalido.")
        }
        val inicioZip = 12 + tamanhoHeader.toInt()
        if (bytes.size - inicioZip < 4) {
            return Resultado.falha("CRX sem o ZIP depois do header.")
        }
        val header = bytes.copyOfRange(12, inicioZip)
        // O verificador do Chromium recusa header contendo
        // marcadores de fim de ZIP: sem isso, um leitor de ZIP
        // poderia enxergar outro arquivo dentro do header.
        for (marcador in listOf(
            byteArrayOf(0x50, 0x4B, 0x05, 0x06),
            byteArrayOf(0x50, 0x4B, 0x06, 0x07),
            byteArrayOf(0x50, 0x4B, 0x06, 0x06),
        )) {
            if (contemSequencia(header, marcador)) {
                return Resultado.falha("Header CRX contem marcador de ZIP; recusado.")
            }
        }
        if (!(bytes[inicioZip] == 0x50.toByte() &&
                bytes[inicioZip + 1] == 0x4B.toByte() &&
                bytes[inicioZip + 2] == 0x03.toByte() &&
                bytes[inicioZip + 3] == 0x04.toByte())
        ) {
            return Resultado.falha("Depois do header CRX nao ha um ZIP.")
        }

        val provas = mutableListOf<ProvaCrx>()
        var signedHeaderData: ByteArray? = null
        val leitor = LeitorProtobuf(header)
        try {
            while (!leitor.fim()) {
                val (campo, fio) = leitor.etiqueta()
                when {
                    campo == 2 || campo == 3 -> {
                        if (fio != 2) throw ErroFormato("prova com fio invalido")
                        val sub = leitor.bytes()
                        provas += lerProva(
                            if (campo == 2) "rsa" else "ecdsa", sub,
                        )
                        if (provas.size > 64) {
                            throw ErroFormato("provas demais no header")
                        }
                    }
                    campo == 10000 -> {
                        if (fio != 2) throw ErroFormato("signed_header_data invalido")
                        if (signedHeaderData != null) {
                            throw ErroFormato("signed_header_data duplicado")
                        }
                        signedHeaderData = leitor.bytes()
                    }
                    else -> leitor.pular(fio)
                }
            }
        } catch (e: ErroFormato) {
            return Resultado.falha("Header CRX invalido: ${e.message}")
        }
        val assinado = signedHeaderData
            ?: return Resultado.falha("CRX sem signed_header_data.")
        if (provas.isEmpty()) {
            return Resultado.falha("CRX sem prova de assinatura.")
        }
        val crxId = try {
            lerCrxId(assinado)
        } catch (e: ErroFormato) {
            return Resultado.falha("SignedData invalido: ${e.message}")
        }

        // Bytes que toda prova assina, exatamente como o formato
        // define: contexto + tamanho LE + signed data + zip.
        val contexto = "CRX3 SignedData\u0000".toByteArray(Charsets.UTF_8)
        val dadosAssinados = ByteArray(
            contexto.size + 4 + assinado.size + (bytes.size - inicioZip)
        )
        contexto.copyInto(dadosAssinados, 0)
        escreverLe32(dadosAssinados, contexto.size, assinado.size)
        assinado.copyInto(dadosAssinados, contexto.size + 4)
        bytes.copyInto(
            dadosAssinados, contexto.size + 4 + assinado.size, inicioZip,
        )

        var chaveDoId = false
        for (prova in provas) {
            val chave = lerChavePublica(prova)
                ?: return Resultado.falha(
                    "Chave publica ${prova.tipo.uppercase()} invalida no CRX."
                )
            if (!verificarAssinatura(prova, chave, dadosAssinados)) {
                return Resultado.falha(
                    "Assinatura do pacote nao confere: arquivo " +
                        "adulterado ou corrompido. Instalacao recusada."
                )
            }
            val resumo = MessageDigest.getInstance("SHA-256")
                .digest(prova.chavePublica)
            if (resumo.copyOfRange(0, 16).contentEquals(crxId)) {
                chaveDoId = true
            }
        }
        if (!chaveDoId) {
            return Resultado.falha(
                "Nenhuma chave do pacote corresponde ao ID assinado."
            )
        }
        return Resultado.sucesso(
            CrxAnalisado(idDeCrxId(crxId), crxId, provas, inicioZip)
        )
    }

    private class ErroFormato(mensagem: String) : Exception(mensagem)

    /** Leitor protobuf minimo e estrito (sem grupos, sem lixo). */
    private class LeitorProtobuf(private val dados: ByteArray) {
        private var pos = 0
        fun fim(): Boolean = pos >= dados.size

        fun varint(): Long {
            var resultado = 0L
            var deslocamento = 0
            while (true) {
                if (pos >= dados.size) throw ErroFormato("varint cortado")
                val b = dados[pos++].toInt() and 0xFF
                if (deslocamento == 63 && b > 1) {
                    throw ErroFormato("varint grande demais")
                }
                resultado = resultado or ((b and 0x7F).toLong() shl deslocamento)
                if (b and 0x80 == 0) return resultado
                deslocamento += 7
                if (deslocamento > 63) throw ErroFormato("varint longo demais")
            }
        }

        fun etiqueta(): Pair<Int, Int> {
            val bruto = varint()
            // Campo protobuf maximo: 2^29 - 1. Sem isto, tag
            // gigante truncaria para um campo conhecido.
            if (bruto < 0 || bruto > ((536870911L shl 3) or 7)) {
                throw ErroFormato("etiqueta protobuf invalida")
            }
            val campo = (bruto ushr 3).toInt()
            val fio = (bruto and 7).toInt()
            if (campo <= 0) throw ErroFormato("campo protobuf invalido")
            return campo to fio
        }

        fun bytes(): ByteArray {
            val tamanho = varint()
            if (tamanho < 0 || tamanho > dados.size - pos) {
                throw ErroFormato("campo de bytes cortado")
            }
            val saida = dados.copyOfRange(pos, pos + tamanho.toInt())
            pos += tamanho.toInt()
            return saida
        }

        fun pular(fio: Int) {
            when (fio) {
                0 -> varint()
                1 -> avancar(8)
                2 -> bytes()
                5 -> avancar(4)
                else -> throw ErroFormato("tipo de fio protobuf nao aceito: $fio")
            }
        }

        private fun avancar(n: Int) {
            if (n > dados.size - pos) throw ErroFormato("campo cortado")
            pos += n
        }
    }

    private fun lerProva(tipo: String, sub: ByteArray): ProvaCrx {
        var chave: ByteArray? = null
        var assinatura: ByteArray? = null
        val leitor = LeitorProtobuf(sub)
        while (!leitor.fim()) {
            val (campo, fio) = leitor.etiqueta()
            when (campo) {
                1 -> {
                    if (fio != 2 || chave != null) {
                        throw ErroFormato("public_key invalida")
                    }
                    chave = leitor.bytes()
                }
                2 -> {
                    if (fio != 2 || assinatura != null) {
                        throw ErroFormato("signature invalida")
                    }
                    assinatura = leitor.bytes()
                }
                else -> leitor.pular(fio)
            }
        }
        val c = chave ?: throw ErroFormato("prova sem chave publica")
        val s = assinatura ?: throw ErroFormato("prova sem assinatura")
        if (c.isEmpty() || c.size > 4096 || s.isEmpty() || s.size > 4096) {
            throw ErroFormato("chave/assinatura com tamanho invalido")
        }
        return ProvaCrx(tipo, c, s)
    }

    private fun lerCrxId(signedHeaderData: ByteArray): ByteArray {
        var crxId: ByteArray? = null
        val leitor = LeitorProtobuf(signedHeaderData)
        while (!leitor.fim()) {
            val (campo, fio) = leitor.etiqueta()
            if (campo == 1) {
                if (fio != 2 || crxId != null) {
                    throw ErroFormato("crx_id invalido")
                }
                crxId = leitor.bytes()
            } else {
                leitor.pular(fio)
            }
        }
        val id = crxId ?: throw ErroFormato("crx_id ausente")
        if (id.size != 16) throw ErroFormato("crx_id deve ter 16 bytes")
        return id
    }

    private fun lerChavePublica(prova: ProvaCrx): PublicKey? {
        return try {
        val fabrica = KeyFactory.getInstance(
            if (prova.tipo == "rsa") "RSA" else "EC"
        )
        val chave = fabrica.generatePublic(
            X509EncodedKeySpec(prova.chavePublica)
        )
        when (prova.tipo) {
            "rsa" -> {
                val rsa = chave as? RSAPublicKey ?: return null
                val bits = rsa.modulus.bitLength()
                if (bits !in 2048..8192) return null // loja usa 2048+
                if (rsa.publicExponent < java.math.BigInteger.valueOf(3) ||
                    !rsa.publicExponent.testBit(0)
                ) {
                    return null
                }
                chave
            }
            else -> {
                val ec = chave as? ECPublicKey ?: return null
                val bits = ec.params.curve.field.fieldSize
                if (bits !in setOf(256, 384, 521)) return null
                chave
            }
        }
        } catch (e: Exception) {
            null
        }
    }

    private fun verificarAssinatura(
        prova: ProvaCrx,
        chave: PublicKey,
        dados: ByteArray,
    ): Boolean {
        if (prova.tipo == "ecdsa") {
            return try {
                Signature.getInstance("SHA256withECDSA").apply {
                    initVerify(chave)
                    update(dados)
                }.verify(prova.assinatura)
            } catch (e: Exception) {
                false
            }
        }
        // RSA: o verificador do Chromium usa PKCS#1 v1.5 com
        // SHA-256 (o comentario "PSS" do .proto nao e o que ele
        // verifica). Aceitamos tambem PSS/SHA-256/MGF1-SHA-256
        // com sal de 32 bytes: os dois esquemas sao seguros e
        // forjar qualquer um exige a chave privada; pacote
        // adulterado falha nos dois.
        try {
            if (Signature.getInstance("SHA256withRSA").apply {
                    initVerify(chave)
                    update(dados)
                }.verify(prova.assinatura)
            ) {
                return true
            }
        } catch (e: Exception) {
            // tenta PSS abaixo
        }
        return try {
            // Nome do algoritmo varia por plataforma/versao.
            val assinatura = try {
                Signature.getInstance("RSASSA-PSS")
            } catch (e: Exception) {
                Signature.getInstance("SHA256withRSA/PSS")
            }
            assinatura.apply {
                setParameter(
                    PSSParameterSpec(
                        "SHA-256", "MGF1",
                        MGF1ParameterSpec.SHA256, 32, 1,
                    )
                )
                initVerify(chave)
                update(dados)
            }.verify(prova.assinatura)
        } catch (e: Exception) {
            false
        }
    }

    /** ID no formato Chrome a partir dos 16 bytes do crx_id. */
    fun idDeCrxId(crxId: ByteArray): String {
        val sb = StringBuilder()
        for (b in crxId) {
            val v = b.toInt() and 0xFF
            sb.append('a' + (v shr 4))
            sb.append('a' + (v and 0x0F))
        }
        return sb.toString()
    }

    private fun lerLe32(bytes: ByteArray, pos: Int): Long =
        (bytes[pos].toLong() and 0xFF) or
            ((bytes[pos + 1].toLong() and 0xFF) shl 8) or
            ((bytes[pos + 2].toLong() and 0xFF) shl 16) or
            ((bytes[pos + 3].toLong() and 0xFF) shl 24)

    private fun escreverLe32(bytes: ByteArray, pos: Int, valor: Int) {
        bytes[pos] = (valor and 0xFF).toByte()
        bytes[pos + 1] = ((valor shr 8) and 0xFF).toByte()
        bytes[pos + 2] = ((valor shr 16) and 0xFF).toByte()
        bytes[pos + 3] = ((valor shr 24) and 0xFF).toByte()
    }

    private fun contemSequencia(dados: ByteArray, sequencia: ByteArray): Boolean {
        if (sequencia.isEmpty() || dados.size < sequencia.size) return false
        for (i in 0..dados.size - sequencia.size) {
            var igual = true
            for (j in sequencia.indices) {
                if (dados[i + j] != sequencia[j]) {
                    igual = false
                    break
                }
            }
            if (igual) return true
        }
        return false
    }

    // --------------------------------------------------- ZIP seguro

    data class EntradaZip(
        val nome: String,
        val diretorio: Boolean,
        val tamanho: Long,
        val comprimido: Long,
    )

    data class InfoZip(
        val entradas: List<EntradaZip>,
        val manifestoTexto: String,
        val catalogoI18n: Map<String, String>,
        val totalExtraido: Long,
    )

    private val EXTENSOES_NATIVAS = setOf(
        "so", "dll", "exe", "dylib", "dex", "apk", "elf", "com",
        "bat", "cmd", "msi", "ko", "o", "a", "lib", "sys", "drv",
    )

    /**
     * Nome de entrada seguro dentro da pasta da extensao:
     * relativo, sem .., sem barra invertida, sem absoluto, sem
     * segmento vazio/ponto, sem a pasta reservada do hospedeiro.
     */
    fun nomeEntradaSeguro(nome: String): Boolean {
        if (nome.isBlank() || nome.length > 512) return false
        if (nome.startsWith("/") || nome.startsWith("\\")) return false
        if (nome.contains('\\') || nome.contains('\u0000')) return false
        if (nome.length >= 2 && nome[1] == ':' &&
            nome[0].isLetter()
        ) {
            return false
        }
        val limpo = nome.removeSuffix("/")
        if (limpo.isBlank()) return false
        if (limpo == "__ginga" || limpo.startsWith("__ginga/")) return false
        return limpo.split('/').all {
            it.isNotEmpty() && it != "." && it != ".." && it.length <= 255
        }
    }

    private fun executavelNativo(nome: String, inicio: ByteArray): Boolean {
        val extensao = nome.substringAfterLast('.', "").lowercase()
        if (extensao in EXTENSOES_NATIVAS) return true
        if (inicio.size >= 4) {
            // ELF, Mach-O (32/64, os dois sentidos), dex.
            if (inicio[0] == 0x7F.toByte() && inicio[1] == 'E'.code.toByte() &&
                inicio[2] == 'L'.code.toByte() && inicio[3] == 'F'.code.toByte()
            ) {
                return true
            }
            val magiasMachO = listOf(
                byteArrayOf(0xFE.toByte(), 0xED.toByte(), 0xFA.toByte(), 0xCE.toByte()),
                byteArrayOf(0xCE.toByte(), 0xFA.toByte(), 0xED.toByte(), 0xFE.toByte()),
                byteArrayOf(0xFE.toByte(), 0xED.toByte(), 0xFA.toByte(), 0xCF.toByte()),
                byteArrayOf(0xCF.toByte(), 0xFA.toByte(), 0xED.toByte(), 0xFE.toByte()),
            )
            if (magiasMachO.any { it.contentEquals(inicio.copyOfRange(0, 4)) }) {
                return true
            }
            if (inicio[0] == 'd'.code.toByte() && inicio[1] == 'e'.code.toByte() &&
                inicio[2] == 'x'.code.toByte() && inicio[3] == '\n'.code.toByte()
            ) {
                return true
            }
        }
        // MZ (executavel Windows) no inicio de arquivo sem
        // extensao conhecida tambem nao entra.
        if (inicio.size >= 2 && inicio[0] == 'M'.code.toByte() &&
            inicio[1] == 'Z'.code.toByte() &&
            extensao !in setOf("js", "json", "html", "htm", "css", "txt", "md")
        ) {
            return true
        }
        return false
    }

    /**
     * Metadados do diretorio central do ZIP: e dele que saem
     * tipo Unix (link simbolico nao aparece no ZipInputStream),
     * metodo, criptografia e tamanhos declarados. ZIP64 e
     * multi-disco sao recusados com erro claro (pacote oficial
     * de poucos MB nao usa nenhum dos dois).
     */
    private fun lerDiretorioCentral(
        zip: ByteArray,
    ): Resultado<List<EntradaZip>> {
        // EOCD: assinatura PK\x05\x06 nos ultimos 64 KiB + 22.
        var posEocd = -1
        val inicioBusca = maxOf(0, zip.size - (64 * 1024 + 22))
        for (i in zip.size - 22 downTo inicioBusca) {
            if (zip[i] == 0x50.toByte() && zip[i + 1] == 0x4B.toByte() &&
                zip[i + 2] == 0x05.toByte() && zip[i + 3] == 0x06.toByte()
            ) {
                val comentario = lerLe16(zip, i + 20)
                if (i + 22 + comentario == zip.size) {
                    posEocd = i
                    break
                }
            }
        }
        if (posEocd < 0) return Resultado.falha("ZIP sem diretorio central.")
        val disco = lerLe16(zip, posEocd + 4)
        val discoCentral = lerLe16(zip, posEocd + 6)
        val total = lerLe16(zip, posEocd + 10)
        val tamanhoCentral = lerLe32(zip, posEocd + 12)
        val inicioCentral = lerLe32(zip, posEocd + 16)
        if (disco != 0 || discoCentral != 0) {
            return Resultado.falha("ZIP multi-disco nao suportado.")
        }
        if (total == 0xFFFF || tamanhoCentral == 0xFFFFFFFFL ||
            inicioCentral == 0xFFFFFFFFL
        ) {
            return Resultado.falha(
                "ZIP64 nao suportado; recompacte o pacote sem ZIP64."
            )
        }
        if (total > TETO_ENTRADAS) {
            return Resultado.falha("Pacote com arquivos demais (teto $TETO_ENTRADAS).")
        }
        if (inicioCentral + tamanhoCentral > posEocd) {
            return Resultado.falha("Diretorio central do ZIP fora do arquivo.")
        }
        val entradas = mutableListOf<EntradaZip>()
        var pos = inicioCentral.toInt()
        val fimCentral = pos + tamanhoCentral.toInt()
        repeat(total) {
            if (pos + 46 > fimCentral ||
                !(zip[pos] == 0x50.toByte() && zip[pos + 1] == 0x4B.toByte() &&
                    zip[pos + 2] == 0x01.toByte() && zip[pos + 3] == 0x02.toByte())
            ) {
                return Resultado.falha("Diretorio central do ZIP corrompido.")
            }
            val bandeiras = lerLe16(zip, pos + 8)
            val metodo = lerLe16(zip, pos + 10)
            val comprimido = lerLe32(zip, pos + 20)
            val tamanho = lerLe32(zip, pos + 24)
            val nomeLen = lerLe16(zip, pos + 28)
            val extraLen = lerLe16(zip, pos + 30)
            val comentarioLen = lerLe16(zip, pos + 32)
            val discoInicio = lerLe16(zip, pos + 34)
            val atributosExternos = lerLe32(zip, pos + 38)
            if (pos + 46 + nomeLen + extraLen + comentarioLen > fimCentral) {
                return Resultado.falha("Diretorio central do ZIP corrompido.")
            }
            val nome = String(
                zip, pos + 46, nomeLen, Charsets.UTF_8,
            )
            if (bandeiras and 0x1 != 0) {
                return Resultado.falha("ZIP com arquivo criptografado: $nome")
            }
            if (metodo != 0 && metodo != 8) {
                return Resultado.falha("Metodo de compressao nao suportado em $nome.")
            }
            if (discoInicio != 0) {
                return Resultado.falha("ZIP multi-disco nao suportado.")
            }
            if (comprimido == 0xFFFFFFFFL || tamanho == 0xFFFFFFFFL) {
                return Resultado.falha(
                    "ZIP64 nao suportado; recompacte o pacote sem ZIP64."
                )
            }
            // Tipo Unix nos 16 bits altos dos atributos externos.
            val modoUnix = (atributosExternos ushr 16).toInt() and 0xFFFF
            val tipoUnix = modoUnix and 0xF000
            if (tipoUnix != 0 && tipoUnix != 0x8000 && tipoUnix != 0x4000) {
                return Resultado.falha(
                    "Arquivo especial/link simbolico recusado: $nome"
                )
            }
            if (modoUnix and 0x0C00 != 0) {
                return Resultado.falha("Arquivo com setuid/setgid recusado: $nome")
            }
            entradas += EntradaZip(
                nome = nome,
                diretorio = nome.endsWith("/"),
                tamanho = tamanho,
                comprimido = comprimido,
            )
            pos += 46 + nomeLen + extraLen + comentarioLen
        }
        return Resultado.sucesso(entradas)
    }

    private fun lerLe16(bytes: ByteArray, pos: Int): Int =
        (bytes[pos].toInt() and 0xFF) or
            ((bytes[pos + 1].toInt() and 0xFF) shl 8)

    /**
     * Confere o ZIP inteiro sem extrair: nomes, duplicados,
     * tetos, ratio, manifesto na raiz e catalogo i18n para o
     * nome no consentimento. O conteudo e lido de verdade
     * (CRC conferido pelo ZipInputStream) e cruzado com o
     * diretorio central: divergencia recusa.
     */
    fun analisarZip(zip: ByteArray): Resultado<InfoZip> {
        val central = lerDiretorioCentral(zip)
        if (!central.ok) return Resultado.falha(central.erro!!)
        val entradas = central.valor!!
        val vistos = HashSet<String>()
        var totalExtraido = 0L
        var totalComprimido = 0L
        for (entrada in entradas) {
            if (!nomeEntradaSeguro(entrada.nome)) {
                return Resultado.falha(
                    "Nome de arquivo inseguro no pacote: ${entrada.nome}"
                )
            }
            val chave = entrada.nome.removeSuffix("/").lowercase()
            if (!vistos.add(chave)) {
                return Resultado.falha(
                    "Arquivo duplicado no pacote: ${entrada.nome}"
                )
            }
            if (entrada.tamanho > TETO_ARQUIVO_BYTES) {
                return Resultado.falha(
                    "Arquivo grande demais no pacote: ${entrada.nome}"
                )
            }
            totalExtraido += entrada.tamanho
            totalComprimido += entrada.comprimido
            if (totalExtraido > TETO_TOTAL_EXTRAIDO) {
                return Resultado.falha(
                    "Pacote extraido passaria de 100 MB; recusado."
                )
            }
            if (entrada.tamanho > 1024 * 1024 &&
                entrada.comprimido > 0 &&
                entrada.tamanho / entrada.comprimido > RATIO_MAXIMO
            ) {
                return Resultado.falha(
                    "Compressao suspeita (zip bomb) em ${entrada.nome}."
                )
            }
        }
        if (totalExtraido > 10 * 1024 * 1024 && totalComprimido > 0 &&
            totalExtraido / totalComprimido > RATIO_MAXIMO
        ) {
            return Resultado.falha("Compressao suspeita (zip bomb) no pacote.")
        }
        if (entradas.none { it.nome == "manifest.json" && !it.diretorio }) {
            return Resultado.falha(
                "Pacote sem manifest.json na raiz; nao e extensao MV3."
            )
        }

        // Leitura real do conteudo: CRC, tamanhos reais e os
        // arquivos pequenos que o consentimento precisa.
        var manifestoTexto: String? = null
        val catalogos = mutableMapOf<String, String>()
        val porNome = entradas.associateBy { it.nome }
        var lidas = 0
        val nomesLidos = HashSet<String>()
        try {
            ZipInputStream(ByteArrayInputStream(zip)).use { fluxo ->
                while (true) {
                    val entrada = fluxo.nextEntry ?: break
                    lidas++
                    if (lidas > TETO_ENTRADAS) {
                        return Resultado.falha("Arquivos demais no pacote.")
                    }
                    if (!nomesLidos.add(entrada.name)) {
                        return Resultado.falha(
                            "Arquivo duplicado no ZIP: ${entrada.name}"
                        )
                    }
                    val declarada = porNome[entrada.name]
                        ?: return Resultado.falha(
                            "ZIP divergente do diretorio central: ${entrada.name}"
                        )
                    val guardar = entrada.name == "manifest.json" ||
                        (entrada.name.startsWith("_locales/") &&
                            entrada.name.endsWith("/messages.json"))
                    val tetoGuardar = if (entrada.name == "manifest.json") {
                        TETO_MANIFESTO_BYTES
                    } else {
                        512 * 1024
                    }
                    var total = 0L
                    val inicio = ByteArray(8)
                    var inicioLidos = 0
                    val guardado = if (guardar) {
                        java.io.ByteArrayOutputStream()
                    } else {
                        null
                    }
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val n = fluxo.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > TETO_ARQUIVO_BYTES ||
                            total > declarada.tamanho
                        ) {
                            return Resultado.falha(
                                "Arquivo maior que o declarado: ${entrada.name}"
                            )
                        }
                        if (inicioLidos < inicio.size) {
                            val copiar = minOf(
                                inicio.size - inicioLidos, n,
                            )
                            buffer.copyInto(inicio, inicioLidos, 0, copiar)
                            inicioLidos += copiar
                        }
                        if (guardado != null) {
                            if (guardado.size() + n > tetoGuardar) {
                                return Resultado.falha(
                                    "${entrada.name} grande demais."
                                )
                            }
                            guardado.write(buffer, 0, n)
                        }
                    }
                    if (!entrada.isDirectory && total != declarada.tamanho) {
                        return Resultado.falha(
                            "Tamanho divergente em ${entrada.name}."
                        )
                    }
                    if (!entrada.isDirectory &&
                        executavelNativo(
                            entrada.name,
                            inicio.copyOf(inicioLidos),
                        )
                    ) {
                        return Resultado.falha(
                            "Executavel nativo recusado no pacote: " +
                                entrada.name
                        )
                    }
                    // String(bytes, charset): o toString(Charset)
                    // do ByteArrayOutputStream so existe da API 33
                    // e o minSdk e 26 (NewApi do lint do CI).
                    if (entrada.name == "manifest.json") {
                        manifestoTexto = String(
                            guardado!!.toByteArray(), Charsets.UTF_8,
                        )
                    } else if (guardado != null) {
                        catalogos[entrada.name] = String(
                            guardado.toByteArray(), Charsets.UTF_8,
                        )
                    }
                    fluxo.closeEntry()
                }
            }
        } catch (e: Exception) {
            return Resultado.falha("ZIP corrompido: ${e.message}")
        }
        if (lidas != entradas.size) {
            return Resultado.falha("ZIP divergente do diretorio central.")
        }
        val manifesto = manifestoTexto
            ?: return Resultado.falha("manifest.json ilegivel no pacote.")
        return Resultado.sucesso(
            InfoZip(
                entradas = entradas,
                manifestoTexto = manifesto,
                catalogoI18n = catalogoDoManifesto(manifesto, catalogos),
                totalExtraido = totalExtraido,
            )
        )
    }

    private fun catalogoDoManifesto(
        manifestoTexto: String,
        catalogos: Map<String, String>,
    ): Map<String, String> {
        val localePadrao = try {
            Extensoes.Json.analisarObjeto(manifestoTexto)["default_locale"]
                as? String
        } catch (e: Exception) {
            null
        }
        for (locale in listOfNotNull("pt_BR", localePadrao, "en")) {
            val texto = catalogos["_locales/$locale/messages.json"]
                ?: continue
            val bruto = try {
                Extensoes.Json.analisarObjeto(texto)
            } catch (e: Exception) {
                continue
            }
            return bruto.entries.associate { (chave, valor) ->
                chave to ((valor as? Map<*, *>)?.get("message") as? String ?: "")
            }
        }
        return emptyMap()
    }

    /**
     * Extrai para [destino] (pasta de staging vazia) com
     * contencao canonica por arquivo e tetos contados na
     * escrita, nao so no declarado. Quem chama apaga o staging
     * se algo falhar: instalacao parcial nunca vira instalada.
     */
    fun extrairZipSeguro(
        zip: ByteArray,
        destino: File,
    ): Resultado<List<String>> {
        val analise = analisarZip(zip)
        if (!analise.ok) return Resultado.falha(analise.erro!!)
        destino.mkdirs()
        val raizCanonica = destino.canonicalPath
        val escritos = mutableListOf<String>()
        var total = 0L
        try {
            ZipInputStream(ByteArrayInputStream(zip)).use { fluxo ->
                while (true) {
                    val entrada = fluxo.nextEntry ?: break
                    if (!nomeEntradaSeguro(entrada.name)) {
                        return Resultado.falha(
                            "Nome de arquivo inseguro: ${entrada.name}"
                        )
                    }
                    val alvo = File(destino, entrada.name)
                    val canonico = alvo.canonicalPath
                    if (canonico != raizCanonica &&
                        !canonico.startsWith(raizCanonica + File.separator)
                    ) {
                        return Resultado.falha(
                            "Arquivo escaparia da pasta: ${entrada.name}"
                        )
                    }
                    if (entrada.isDirectory) {
                        alvo.mkdirs()
                        continue
                    }
                    alvo.parentFile?.mkdirs()
                    var doArquivo = 0L
                    alvo.outputStream().use { saida ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            val n = fluxo.read(buffer)
                            if (n < 0) break
                            doArquivo += n
                            total += n
                            if (doArquivo > TETO_ARQUIVO_BYTES ||
                                total > TETO_TOTAL_EXTRAIDO
                            ) {
                                return Resultado.falha(
                                    "Pacote passou do teto ao extrair."
                                )
                            }
                            saida.write(buffer, 0, n)
                        }
                    }
                    escritos += entrada.name
                    fluxo.closeEntry()
                }
            }
        } catch (e: Exception) {
            return Resultado.falha("Falha ao extrair o pacote: ${e.message}")
        }
        return Resultado.sucesso(escritos)
    }

    // --------------------------------------------- pacote completo

    enum class OrigemPacote { CRX_VERIFICADO, ZIP_SEM_ASSINATURA }

    data class AnalisePacote(
        val id: String,
        val origem: OrigemPacote,
        val manifesto: Extensoes.Manifesto,
        val nomeResolvido: String,
        val descricaoResolvida: String,
        val infoZip: InfoZip,
        val inicioZip: Int,
        val avisos: List<String>,
    )

    /**
     * Analise completa do arquivo escolhido: formato pelo
     * conteudo (nao pela extensao do nome), assinatura do CRX,
     * ZIP seguro, manifesto MV3 valido e arquivos referenciados
     * presentes. Nada e escrito no disco aqui.
     */
    fun analisarPacote(bytes: ByteArray): Resultado<AnalisePacote> {
        if (bytes.size > TETO_PACOTE_BYTES) {
            return Resultado.falha("Pacote grande demais (teto de 50 MB).")
        }
        if (bytes.size < 4) return Resultado.falha("Arquivo vazio ou curto demais.")
        val avisos = mutableListOf<String>()
        val ehCrx = bytes[0] == 'C'.code.toByte() &&
            bytes[1] == 'r'.code.toByte() &&
            bytes[2] == '2'.code.toByte() &&
            bytes[3] == '4'.code.toByte()
        var idCrx: String? = null
        var inicioZip = 0
        val origem: OrigemPacote
        if (ehCrx) {
            val crx = analisarCrx(bytes)
            if (!crx.ok) return Resultado.falha(crx.erro!!)
            idCrx = crx.valor!!.id
            inicioZip = crx.valor.inicioZip
            origem = OrigemPacote.CRX_VERIFICADO
        } else if (bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) {
            origem = OrigemPacote.ZIP_SEM_ASSINATURA
            avisos += "ZIP sem assinatura: nao ha como provar quem " +
                "fez este pacote nem se ele foi adulterado."
        } else {
            return Resultado.falha(
                "Formato nao reconhecido: escolha um arquivo .crx " +
                    "(oficial) ou .zip de extensao MV3."
            )
        }
        val zip = bytes.copyOfRange(inicioZip, bytes.size)
        val info = analisarZip(zip)
        if (!info.ok) return Resultado.falha(info.erro!!)
        val leitura = Extensoes.lerManifesto(info.valor!!.manifestoTexto)
        val manifesto = leitura.manifesto ?: return Resultado.falha(
            "Manifesto invalido: " + leitura.erros.joinToString("; ")
        )
        avisos += leitura.avisos

        val presentes = info.valor.entradas
            .filter { !it.diretorio }
            .map { it.nome }
            .toSet()
        val referenciados = mutableListOf<String>()
        manifesto.serviceWorker?.let(referenciados::add)
        manifesto.paginaPainelLateral?.let(referenciados::add)
        manifesto.popupAcao?.let(referenciados::add)
        manifesto.paginaOpcoes?.let(referenciados::add)
        for (script in manifesto.scriptsConteudo) {
            referenciados += script.js
            referenciados += script.css
        }
        manifesto.localePadrao?.let {
            referenciados += "_locales/$it/messages.json"
        }
        val faltando = referenciados.distinct()
            .filter { it !in presentes }
        if (faltando.isNotEmpty()) {
            return Resultado.falha(
                "Pacote incompleto, faltam arquivos do manifesto: " +
                    faltando.joinToString(", ")
            )
        }

        val nomeResolvido = Extensoes.resolverMensagemI18n(
            manifesto.nome, info.valor.catalogoI18n,
        )
        val descricaoResolvida = Extensoes.resolverMensagemI18n(
            manifesto.descricao, info.valor.catalogoI18n,
        )
        val idManifesto = manifesto.chavePublica
            ?.let { Extensoes.idDaChavePublica(it) }
        val id = when {
            idCrx != null -> {
                if (idManifesto != null && idManifesto != idCrx) {
                    avisos += "A chave do manifesto gera outro ID " +
                        "($idManifesto); vale o ID assinado do CRX."
                }
                idCrx
            }
            idManifesto != null -> idManifesto
            else -> Extensoes.idDaExtensao("zip:" + nomeResolvido)
        }
        if (manifesto.chromeMinimo != null) {
            avisos += "A extensao pede Chrome minimo " +
                "${manifesto.chromeMinimo}; aqui o motor e o " +
                "WebView do sistema."
        }
        return Resultado.sucesso(
            AnalisePacote(
                id = id,
                origem = origem,
                manifesto = manifesto,
                nomeResolvido = nomeResolvido,
                descricaoResolvida = descricaoResolvida,
                infoZip = info.valor,
                inicioZip = inicioZip,
                avisos = avisos,
            )
        )
    }

    /**
     * Texto vindo do pacote (nome, descricao, nome de arquivo)
     * pronto para exibir: sem quebras de linha que forjam
     * linhas do consentimento, sem controles/bidi/zero-width
     * que escondem texto, com teto de tamanho (auditoria 5).
     */
    fun textoExibicaoSeguro(texto: String, maximo: Int = 120): String {
        val limpo = texto.filter { c ->
            c >= ' ' && c != '\u007F' &&
                c !in '\u200B'..'\u200F' &&
                c !in '\u202A'..'\u202E' &&
                c !in '\u2066'..'\u2069' &&
                c != '\uFEFF' && c != '\u00AD'
        }.replace(Regex("\\s+"), " ").trim()
        return if (limpo.length > maximo) {
            limpo.take(maximo) + "…"
        } else {
            limpo
        }
    }

    /**
     * A analise consentida e a reanalise dos mesmos bytes
     * conferem em tudo que importa? Defesa em profundidade na
     * instalacao: o que foi consentido e o que entra.
     */
    fun analisesEquivalentes(
        a: AnalisePacote,
        b: AnalisePacote,
    ): Boolean {
        if (a.id != b.id || a.origem != b.origem) return false
        val ma = a.manifesto
        val mb = b.manifesto
        return ma.nome == mb.nome && ma.versao == mb.versao &&
            ma.permissoes == mb.permissoes &&
            ma.permissoesOpcionais == mb.permissoesOpcionais &&
            ma.hostPermissoes.map { it.original } ==
                mb.hostPermissoes.map { it.original } &&
            ma.scriptsConteudo.map {
                it.matches.map { m -> m.original }
            } == mb.scriptsConteudo.map {
                it.matches.map { m -> m.original }
            } &&
            ma.serviceWorker == mb.serviceWorker &&
            ma.chavesNaoSuportadas == mb.chavesNaoSuportadas
    }

    // ------------------------------------------- consentimento

    /** Compara versoes de manifesto (1-4 numeros). */
    fun compararVersoes(a: String, b: String): Int {
        val pa = a.split('.').map { it.toIntOrNull() ?: 0 }
        val pb = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    /** Permissao em linguagem clara para a tela de consentimento. */
    fun descricaoPermissao(permissao: String): String = when (permissao) {
        "debugger" -> "Controlar as paginas como um robo (clicar, " +
            "digitar, tirar foto da tela) pelo protocolo de " +
            "depuracao. So funciona com a depuracao CDP ligada " +
            "por voce na tela de extensoes."
        "scripting" -> "Injetar codigo nas paginas que voce abrir."
        "tabs" -> "Ver e controlar suas abas (abrir, fechar, " +
            "trocar, ler endereco e titulo)."
        "tabGroups" -> "Agrupar abas."
        "webNavigation" -> "Saber quando uma pagina comeca e " +
            "termina de carregar."
        "sidePanel" -> "Mostrar um painel lateral proprio."
        "nativeMessaging" -> "Falar com um programa companheiro " +
            "instalado no aparelho. Aqui nao ha esse programa: " +
            "a conexao fecha com erro, como no Chrome sem ele."
        "declarativeNetRequest" -> "Bloquear ou redirecionar " +
            "pedidos de rede das paginas."
        "storage" -> "Guardar dados proprios no aparelho."
        "alarms" -> "Agendar despertadores proprios."
        "contextMenus" -> "Adicionar itens ao menu de contexto."
        "management" -> "Ver a lista de extensoes instaladas."
        "activeTab" -> "Acessar a aba atual quando voce clicar nela."
        "cookies" -> "Ler e alterar cookies dos sites."
        "history" -> "Ler seu historico de navegacao."
        "downloads" -> "Baixar arquivos."
        "notifications" -> "Mostrar notificacoes."
        "identity" -> "Usar sua conta para login em servicos."
        "offscreen" -> "Criar documentos ocultos de apoio."
        "unlimitedStorage" -> "Guardar dados sem o limite comum."
        "bookmarks" -> "Ler e alterar seus favoritos."
        "browsingData" -> "Apagar dados de navegacao."
        "webRequest" -> "Observar pedidos de rede das paginas."
        "declarativeContent" -> "Reagir ao conteudo das paginas."
        "declarativeNetRequestWithHostAccess" ->
            "Bloquear/redirecionar rede nos sites permitidos."
        "system.display" -> "Ver informacoes da tela."
        else -> "Permissao desconhecida deste hospedeiro " +
            "($permissao): sera ignorada."
    }

    /** Host permitido em linguagem clara. */
    fun descricaoHost(padrao: String): String {
        if (padrao == "<all_urls>" || padrao == "*://*/*" ||
            padrao == "http://*/*" || padrao == "https://*/*"
        ) {
            return "TODOS os sites"
        }
        val semEsquema = padrao.substringAfter("://", padrao)
        val host = semEsquema.substringBefore('/')
        return when {
            host == "*" -> "TODOS os sites"
            host.startsWith("*.") ->
                "${host.removePrefix("*.")} e seus subdominios"
            else -> host
        }
    }

    data class Consentimento(
        val titulo: String,
        val linhas: List<String>,
        val avisos: List<String>,
        val rotuloConfirmar: String,
    )

    /**
     * Texto da tela de consentimento: nome, versao, ID, origem,
     * permissoes e sites em linguagem clara, e o que muda se
     * for atualizacao. Ele confirma ou cancela; cancelar nao
     * escreve nada.
     */
    fun montarConsentimento(
        analise: AnalisePacote,
        versaoInstalada: String?,
        manifestoInstalado: Extensoes.Manifesto? = null,
    ): Consentimento {
        val manifesto = analise.manifesto
        val linhas = mutableListOf<String>()
        linhas += "Nome: ${textoExibicaoSeguro(analise.nomeResolvido)}"
        linhas += "Versao: ${manifesto.versao}"
        linhas += "ID: ${analise.id} (confira se e o esperado)"
        if (analise.descricaoResolvida.isNotBlank()) {
            linhas += "Descricao: " +
                textoExibicaoSeguro(analise.descricaoResolvida, 300)
        }
        linhas += when (analise.origem) {
            OrigemPacote.CRX_VERIFICADO ->
                "Origem: pacote CRX com assinatura verificada " +
                    "(arquivo integro, nao adulterado)."
            OrigemPacote.ZIP_SEM_ASSINATURA ->
                "Origem: ZIP sem assinatura (sem prova de autoria)."
        }
        val avisos = analise.avisos.toMutableList()
        val rotulo = when {
            versaoInstalada == null -> "Instalar"
            compararVersoes(manifesto.versao, versaoInstalada) > 0 -> {
                linhas += "Atualizacao: substitui a versao " +
                    "$versaoInstalada instalada, mantendo os " +
                    "dados guardados pela extensao."
                "Atualizar"
            }
            compararVersoes(manifesto.versao, versaoInstalada) < 0 -> {
                avisos += "Esta versao (${manifesto.versao}) e MENOR " +
                    "que a instalada ($versaoInstalada): e um " +
                    "rebaixamento. Os dados guardados sao mantidos."
                "Rebaixar mesmo assim"
            }
            else -> {
                linhas += "Mesma versao da instalada " +
                    "($versaoInstalada): reinstala o pacote " +
                    "mantendo os dados guardados."
                "Reinstalar"
            }
        }
        linhas += ""
        linhas += "O que ela podera fazer:"
        if (manifesto.permissoes.isEmpty()) {
            linhas += "- Nenhuma permissao especial."
        } else {
            for (permissao in manifesto.permissoes.sorted()) {
                linhas += "- ${descricaoPermissao(permissao)}"
            }
        }
        val hosts = manifesto.hostPermissoes.map { it.original }
        // Content scripts tambem acessam sites: pacote sem
        // host_permissions mas com content script <all_urls>
        // injeta em tudo (auditoria 5; antes dizia "nenhum").
        val hostsConteudo = manifesto.scriptsConteudo
            .flatMap { it.matches.map { m -> m.original } }
            .distinct()
        linhas += ""
        linhas += "Sites que ela podera acessar:"
        if (hosts.isEmpty() && hostsConteudo.isEmpty()) {
            linhas += "- Nenhum site (so as proprias paginas)."
        } else {
            for (host in hosts.distinct()) {
                linhas += "- ${descricaoHost(host)}  ($host)"
            }
            for (host in hostsConteudo) {
                linhas += "- injeta codigo em: " +
                    "${descricaoHost(host)}  ($host)"
            }
            if ((hosts + hostsConteudo).any {
                    descricaoHost(it) == "TODOS os sites"
                }
            ) {
                avisos += "Ela pede acesso a TODOS os sites: pode " +
                    "ler e alterar qualquer pagina que voce abrir " +
                    "neste navegador, inclusive logada."
            }
        }
        // Regressao do alvo: permissao/site/chave que o contrato
        // conhecido nao previa aparece antes de aceitar.
        for (aviso in Extensoes.avisosForaDoAlvo(manifesto)) {
            avisos += "Fora do alvo conhecido: $aviso. Pode " +
                "funcionar parcial ou quebrar; o diagnostico " +
                "mostra o mesmo aviso depois de instalar."
        }
        if (manifestoInstalado != null) {
            val mudancas = Extensoes.mudancasManifesto(
                manifestoInstalado, manifesto,
            )
            if (mudancas.isNotEmpty()) {
                linhas += ""
                linhas += "O que muda em relacao a instalada:"
                for (mudanca in mudancas) linhas += "- $mudanca"
            }
        }
        if (manifesto.permissoesOpcionais.isNotEmpty() ||
            manifesto.hostOpcionais.isNotEmpty()
        ) {
            linhas += ""
            linhas += "Permissoes opcionais declaradas (NAO " +
                "concedidas agora): " +
                (manifesto.permissoesOpcionais +
                    manifesto.hostOpcionais.map { it.original })
                    .joinToString(", ")
        }
        linhas += ""
        linhas += "O pacote nao e modificado. O login, se ela " +
            "pedir, e feito por voce no painel dela; este app " +
            "nao baixa a extensao da loja por conta propria."
        return Consentimento(
            titulo = if (versaoInstalada == null) {
                "Instalar extensao?"
            } else {
                "Substituir extensao instalada?"
            },
            linhas = linhas,
            avisos = avisos,
            rotuloConfirmar = rotulo,
        )
    }

    // --------------------------------- instalacao atomica (disco)

    /**
     * Troca [destino] pelo conteudo de [staging] com rollback:
     * a pasta antiga vira backup, o staging entra no lugar e so
     * entao o backup e apagado. Falha no meio restaura a antiga.
     * Staging e destino sao irmaos (mesmo sistema de arquivos),
     * entao rename nao copia. Retorna erro ou null.
     */
    fun trocarPastaAtomica(staging: File, destino: File): String? {
        if (!staging.isDirectory) return "Pasta de staging inexistente."
        val pai = destino.parentFile ?: return "Destino sem pasta pai."
        pai.mkdirs()
        var backup: File? = null
        if (destino.exists()) {
            backup = File(pai, ".backup-" + destino.name + "-" + UUID.randomUUID())
            if (!destino.renameTo(backup)) {
                return "Nao consegui afastar a versao instalada."
            }
        }
        if (!staging.renameTo(destino)) {
            // Rollback: a versao antiga volta para o lugar.
            if (backup != null && !destino.exists()) {
                backup.renameTo(destino)
            }
            return "Nao consegui concluir a instalacao; " +
                "a versao anterior foi mantida."
        }
        if (backup != null) apagarRecursivo(backup, pai)
        return null
    }

    /**
     * Apaga recursivo so dentro de [raizPermitida]: caminho fora
     * da raiz (ou a propria raiz) nao e apagado. Sem seguir link
     * simbolico para fora: o link e apagado, nao o alvo.
     */
    fun apagarRecursivo(alvo: File, raizPermitida: File): Boolean {
        val raiz = raizPermitida.canonicalPath
        val caminho = alvo.canonicalPath
        if (caminho == raiz ||
            !caminho.startsWith(raiz + File.separator)
        ) {
            return false
        }
        return apagarInterno(alvo)
    }

    private fun apagarInterno(alvo: File): Boolean {
        // Link simbolico: apaga o link, nunca segue para o alvo.
        val ehLink = try {
            java.nio.file.Files.isSymbolicLink(alvo.toPath())
        } catch (e: Exception) {
            false
        }
        if (!ehLink && alvo.isDirectory) {
            alvo.listFiles()?.forEach { apagarInterno(it) }
        }
        return alvo.delete()
    }

    // ---------------------------------------------- diagnostico

    /**
     * Limpa segredo de texto de diagnostico: query/fragmento de
     * URL (token de login mora ali), pares token/senha/cookie,
     * JWT e blocos longos de hex/base64. O diagnostico serve
     * para o teste caixa-preta com a conta dele sem vazar a
     * conta junto.
     */
    fun limparSegredos(texto: String): String {
        var limpo = texto
        // URL: sem userinfo, sem query/fragmento (token mora ali)
        // e sem caminho longo com cara de token.
        limpo = Regex("""https?://[^\s"'<>\\)]+""").replace(limpo) { m ->
            val url = m.value
            val semQuery = url.substringBefore('?').substringBefore('#')
            val semUsuario = semQuery.replace(
                Regex("""^(https?://)[^/@\s]+@"""), "$1[omitido]@",
            )
            val caminho = semUsuario.substringAfter("://", "")
                .substringAfter('/', "")
            val base = if (caminho.length > 40 &&
                caminho.any { it.isDigit() }
            ) {
                semUsuario.substringBefore(
                    "/" + caminho,
                ) + "/[caminho omitido]"
            } else {
                semUsuario
            }
            if (semQuery.length < url.length) "$base?..." else base
        }
        // Authorization/Cookie inteiros, nao so o primeiro par.
        limpo = Regex(
            """(?i)\b(authorization|cookie|set-cookie)\b\s*[:=]\s*""" +
                """("[^"]*"|'[^']*'|[^\n\r]+)"""
        ).replace(limpo) { m ->
            m.value.substringBefore(':').substringBefore('=') +
                "=[omitido]"
        }
        limpo = Regex("""(?i)\b(Bearer|Basic)\s+[A-Za-z0-9._\-+/=]+""")
            .replace(limpo) { m ->
                m.value.substringBefore(' ') + " [omitido]"
            }
        // Pares chave=valor e JSON citado: "access_token": "x".
        limpo = Regex(
            """(?i)["']?\b(access_token|refresh_token|id_token|token|""" +
                """password|senha|secret|api[_-]?key|code|session|""" +
                """auth|credential)\b["']?\s*[:=]\s*""" +
                """("[^"]*"|'[^']*'|[^\s,;"']+)"""
        ).replace(limpo) { m ->
            val chave = m.value.takeWhile { it != ':' && it != '=' }
                .trim().trim('"', '\'')
            "$chave=[omitido]"
        }
        limpo = Regex("""eyJ[A-Za-z0-9_\-]{10,}(\.[A-Za-z0-9_\-]+){1,2}""")
            .replace(limpo, "[jwt omitido]")
        limpo = Regex("""\b[0-9a-fA-F]{48,}\b""")
            .replace(limpo, "[hex omitido]")
        limpo = Regex("""\b[A-Za-z0-9+/]{64,}={0,2}\b""")
            .replace(limpo, "[bloco omitido]")
        // Sem bidi/controles: diagnostico nao forja linha.
        limpo = limpo.filter { c ->
            (c >= ' ' || c == '\n') && c != '\u007F' &&
                c !in '\u202A'..'\u202E' && c !in '\u2066'..'\u2069'
        }
        return limpo.take(500)
    }

    data class EntradaDiagnostico(
        val quandoMs: Long,
        val contexto: String,
        val mensagem: String,
    )

    /**
     * Ultimos erros da extensao (fundo/painel/ponte), com teto e
     * sem segredo. E a tela que ele abre depois do teste de
     * login para ver onde quebrou.
     */
    class RegistroDiagnostico(private val teto: Int = 100) {
        private val entradas = ArrayDeque<EntradaDiagnostico>()

        @Synchronized
        fun registrar(contexto: String, mensagem: String, agoraMs: Long) {
            val limpa = limparSegredos(mensagem)
            // Repeticao imediata nao empurra o resto para fora.
            val ultima = entradas.lastOrNull()
            if (ultima != null && ultima.contexto == contexto &&
                ultima.mensagem == limpa
            ) {
                return
            }
            entradas.addLast(
                EntradaDiagnostico(agoraMs, contexto.take(40), limpa)
            )
            while (entradas.size > teto) entradas.removeFirst()
        }

        @Synchronized
        fun lista(): List<EntradaDiagnostico> = entradas.toList()

        @Synchronized
        fun limpar() = entradas.clear()

        fun paraJson(): String = Extensoes.Json.escrever(
            lista().map {
                mapOf(
                    "t" to it.quandoMs,
                    "c" to it.contexto,
                    "m" to it.mensagem,
                )
            }
        )

        fun restaurarJson(texto: String) {
            val bruto = try {
                Extensoes.Json.analisar(texto, 512 * 1024) as? List<*>
            } catch (e: Exception) {
                null
            } ?: return
            synchronized(this) {
                entradas.clear()
                for (item in bruto.takeLast(teto)) {
                    val mapa = item as? Map<*, *> ?: continue
                    val quando = (mapa["t"] as? Number)?.toLong()
                        ?: continue
                    val contexto = mapa["c"] as? String ?: continue
                    val mensagem = mapa["m"] as? String ?: continue
                    entradas.addLast(
                        EntradaDiagnostico(
                            quando, contexto.take(40),
                            limparSegredos(mensagem),
                        )
                    )
                }
            }
        }
    }

    // ------------------------------- ponte/matcher (bootstrap)

    /**
     * Regras de origem para o AndroidX a partir dos padroes do
     * manifesto. Origem nao tem caminho: quem filtra caminho e
     * o matcher dentro do bootstrap. Host curinga vira "*"
     * (todas as origens) e o matcher segura o resto.
     */
    fun regrasOrigem(padroes: List<Extensoes.PadraoMatch>): Set<String> {
        val regras = mutableSetOf<String>()
        for (padrao in padroes) {
            val original = padrao.original
            if (original == "<all_urls>") {
                regras += "*"
                continue
            }
            val esquema = original.substringBefore("://", "")
            val host = original.substringAfter("://", "")
                .substringBefore('/')
            when {
                esquema == "*" || host == "*" || host.isEmpty() ->
                    regras += "*"
                esquema == "file" -> Unit // content script nao roda em file:
                else -> regras += "$esquema://$host"
            }
        }
        return if (regras.isEmpty()) setOf("*") else regras
    }

    /**
     * Trecho matcher da ponte.js (entre marcadores), reaproveitado
     * no bootstrap de document_start para nao duplicar a regra de
     * casamento entre Kotlin e JS.
     */
    fun extrairMatcherJs(ponteFonte: String): String? {
        val inicio = ponteFonte.indexOf("// INICIO-MATCHER")
        val fim = ponteFonte.indexOf("// FIM-MATCHER")
        if (inicio < 0 || fim <= inicio) return null
        return ponteFonte.substring(inicio, fim)
    }

    /**
     * Bootstrap de content script: so inicializa a ponte e roda
     * os scripts se a URL casa com os padroes (esquema/host/
     * caminho). A config vai como argumento de clausura, nunca
     * em global legivel pela pagina.
     */
    fun montarBootstrapConteudo(
        configJson: String,
        ponteFonte: String,
        matcherJs: String,
        padroes: List<String>,
        exclusoes: List<String>,
        css: List<String>,
        scriptsJs: List<String>,
        sufixoErro: String,
        apenasFramePrincipal: Boolean = true,
    ): String {
        val sb = StringBuilder()
        sb.append("(function(){\n")
        // Content script nunca roda em pagina de extensao,
        // mesmo com matches <all_urls> (auditoria 5).
        sb.append(
            "if(location.hostname.endsWith(" +
                "'.extensao.ginga.local'))return;\n"
        )
        // Nem na Chrome Web Store: o Chrome recusa extensao
        // la mesmo com <all_urls> (regra em
        // Extensoes.paginaRestrita; aqui e o bootstrap
        // registrado no AndroidX, que entra por regra de
        // origem ampla).
        sb.append(
            "if(location.hostname.replace(/\\.+$/,'')===" +
                "'chromewebstore.google.com')return;\n"
        )
        sb.append(
            "if(location.hostname.replace(/\\.+$/,'')===" +
                "'chrome.google.com'&&" +
                "(location.pathname==='/webstore'||" +
                "location.pathname.indexOf('/webstore/')===0))" +
                "return;\n"
        )
        sb.append(matcherJs).append('\n')
        sb.append("var __padroes=")
            .append(Extensoes.Json.escrever(padroes)).append(";\n")
        sb.append("var __exclusoes=")
            .append(Extensoes.Json.escrever(exclusoes)).append(";\n")
        sb.append(
            "if(!__gingaExtCasaAlgum(__padroes,location.href))return;\n"
        )
        sb.append(
            "if(__gingaExtCasaAlgum(__exclusoes,location.href))return;\n"
        )
        if (apenasFramePrincipal) {
            // all_frames falso: iframe nao recebe content script
            // (o AndroidX injeta em qualquer frame da origem).
            sb.append("if(window!==window.top)return;\n")
        }
        sb.append("(function(__gingaExtConfigArg){\n")
        sb.append(ponteFonte).append('\n')
        sb.append("})(").append(configJson).append(");\n")
        for (folha in css) {
            sb.append(
                "(function(){var s=document.createElement('style');" +
                    "s.textContent="
            ).append(Extensoes.Json.escrever(folha))
                .append(
                    ";(document.head||document.documentElement)" +
                        ".appendChild(s);})();\n"
                )
        }
        for (script in scriptsJs) {
            sb.append("(function(){try{\n").append(script)
                .append("\n}catch(e){var f=window[")
                .append(
                    Extensoes.Json.escrever(
                        "__gingaExtReportarErro_$sufixoErro"
                    )
                )
                .append(
                    "];if(f)f(String(e&&e.message||e));" +
                        "else throw e;}})();\n"
                )
        }
        sb.append("})();")
        return sb.toString()
    }
}
