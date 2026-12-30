package br.dev.navegadorginga

import java.net.URI
import java.security.MessageDigest

/**
 * Hospedeiro de extensoes MV3 (incremento 1 do projeto "extensao
 * oficial do Muse no nosso navegador", 2026-12-29).
 *
 * Alvo unico, nas palavras do Sandro: nao precisa trabalhar com
 * todas as extensoes, precisa trabalhar com a dele 100% sem
 * erros. As permissoes publicas da listagem oficial (consultadas
 * em espelhos publicos da Chrome Web Store, sem baixar pacote)
 * sao: debugger, scripting, tabs, tabGroups, webNavigation,
 * sidePanel, nativeMessaging, declarativeNetRequest, storage,
 * alarms, contextMenus, host em todos os sites e management
 * opcional. E esse subconjunto que este arquivo modela.
 *
 * Aqui fica so logica pura (sem Android), testavel na JVM:
 * JSON minimo, match patterns, manifesto MV3, permissoes,
 * storage com cotas, alarmes, mensagens/portas, abas e grupos,
 * injecao de content script, traducao chrome.debugger -> CDP,
 * mouse/teclado de PC e a tabela de despacho de APIs com
 * semantica de lastError. O despacho de verdade (WebViews,
 * ponte JS, arquivos) fica em HospedeiroExtensoes.kt.
 *
 * Limites inegociaveis do projeto: nao copiar/descompilar codigo
 * da Meta, nao se passar pela extensao oficial, nao contornar
 * autenticacao. Construimos o hospedeiro generico; a extensao
 * oficial entra pelo canal oficial e o Sandro loga.
 */
object Extensoes {

    // ---------------------------------------------------------- JSON

    /**
     * JSON minimo e seguro: teto de tamanho e de profundidade,
     * sem numeros infinitos, chaves duplicadas ficam com a
     * ultima (como JSON.parse). Valores: Map<String,Any?>,
     * List<Any?>, String, Double, Boolean, null.
     */
    object Json {
        const val TETO_BYTES = 4 * 1024 * 1024
        const val TETO_PROFUNDIDADE = 64

        class ErroJson(mensagem: String) : Exception(mensagem)

        fun analisar(texto: String, teto: Int = TETO_BYTES): Any? {
            if (texto.length > teto) throw ErroJson("JSON grande demais")
            val cursor = Cursor(texto)
            cursor.pularEspacos()
            val valor = cursor.valor(0)
            cursor.pularEspacos()
            if (!cursor.fim()) throw ErroJson("lixo depois do JSON")
            return valor
        }

        fun analisarObjeto(texto: String, teto: Int = TETO_BYTES): Map<String, Any?> {
            val valor = analisar(texto, teto)
            @Suppress("UNCHECKED_CAST")
            return valor as? Map<String, Any?>
                ?: throw ErroJson("esperava objeto JSON")
        }

        fun escrever(valor: Any?): String {
            val sb = StringBuilder()
            escreverEm(sb, valor, 0)
            return sb.toString()
        }

        private fun escreverEm(sb: StringBuilder, valor: Any?, prof: Int) {
            if (prof > TETO_PROFUNDIDADE) throw ErroJson("profundo demais")
            when (valor) {
                null -> sb.append("null")
                is Boolean -> sb.append(if (valor) "true" else "false")
                is Number -> {
                    val d = valor.toDouble()
                    if (d.isNaN() || d.isInfinite()) {
                        sb.append("null")
                    } else if (d == d.toLong().toDouble() &&
                        d >= -9.0e15 && d <= 9.0e15
                    ) {
                        sb.append(d.toLong().toString())
                    } else {
                        sb.append(d.toString())
                    }
                }
                is String -> escreverTexto(sb, valor)
                is Map<*, *> -> {
                    sb.append('{')
                    var primeiro = true
                    for ((chave, item) in valor) {
                        if (!primeiro) sb.append(',')
                        primeiro = false
                        escreverTexto(sb, chave.toString())
                        sb.append(':')
                        escreverEm(sb, item, prof + 1)
                    }
                    sb.append('}')
                }
                is Iterable<*> -> {
                    sb.append('[')
                    var primeiro = true
                    for (item in valor) {
                        if (!primeiro) sb.append(',')
                        primeiro = false
                        escreverEm(sb, item, prof + 1)
                    }
                    sb.append(']')
                }
                is Array<*> -> escreverEm(sb, valor.toList(), prof)
                else -> escreverTexto(sb, valor.toString())
            }
        }

        private fun escreverTexto(sb: StringBuilder, texto: String) {
            sb.append('"')
            for (c in texto) {
                when (c) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    '\b' -> sb.append("\\b")
                    '\u000C' -> sb.append("\\f")
                    // < escapado: JSON embutido em HTML/script nao
                    // fecha a tag nem abre comentario (auditoria 5).
                    '<' -> sb.append("\\u003c")
                    '\u2028' -> sb.append("\\u2028")
                    '\u2029' -> sb.append("\\u2029")
                    else -> if (c < ' ') {
                        sb.append("\\u%04x".format(c.code))
                    } else {
                        sb.append(c)
                    }
                }
            }
            sb.append('"')
        }

        private class Cursor(val texto: String) {
            var pos = 0
            fun fim(): Boolean = pos >= texto.length
            fun pularEspacos() {
                while (pos < texto.length && texto[pos] in " \t\n\r") pos++
            }

            private fun espiar(): Char =
                if (fim()) throw ErroJson("fim inesperado") else texto[pos]

            fun valor(prof: Int): Any? {
                if (prof > TETO_PROFUNDIDADE) throw ErroJson("profundo demais")
                return when (val c = espiar()) {
                    '{' -> objeto(prof)
                    '[' -> lista(prof)
                    '"' -> texto()
                    't' -> literal("true", true)
                    'f' -> literal("false", false)
                    'n' -> literal("null", null)
                    else -> if (c == '-' || c.isDigit()) numero()
                    else throw ErroJson("caractere inesperado: $c")
                }
            }

            private fun literal(esperado: String, valor: Any?): Any? {
                if (!texto.regionMatches(pos, esperado, 0, esperado.length)) {
                    throw ErroJson("literal invalido")
                }
                pos += esperado.length
                return valor
            }

            private fun objeto(prof: Int): Map<String, Any?> {
                pos++ // {
                val mapa = LinkedHashMap<String, Any?>()
                pularEspacos()
                if (!fim() && texto[pos] == '}') {
                    pos++
                    return mapa
                }
                while (true) {
                    pularEspacos()
                    if (fim() || texto[pos] != '"') {
                        throw ErroJson("chave de objeto esperada")
                    }
                    val chave = texto()
                    pularEspacos()
                    if (fim() || texto[pos] != ':') {
                        throw ErroJson("dois pontos esperados")
                    }
                    pos++
                    pularEspacos()
                    mapa[chave] = valor(prof + 1)
                    pularEspacos()
                    when {
                        fim() -> throw ErroJson("objeto nao fechado")
                        texto[pos] == ',' -> pos++
                        texto[pos] == '}' -> {
                            pos++
                            return mapa
                        }
                        else -> throw ErroJson("virgula ou } esperado")
                    }
                }
            }

            private fun lista(prof: Int): List<Any?> {
                pos++ // [
                val itens = mutableListOf<Any?>()
                pularEspacos()
                if (!fim() && texto[pos] == ']') {
                    pos++
                    return itens
                }
                while (true) {
                    pularEspacos()
                    itens += valor(prof + 1)
                    pularEspacos()
                    when {
                        fim() -> throw ErroJson("lista nao fechada")
                        texto[pos] == ',' -> pos++
                        texto[pos] == ']' -> {
                            pos++
                            return itens
                        }
                        else -> throw ErroJson("virgula ou ] esperado")
                    }
                }
            }

            private fun texto(): String {
                pos++ // aspas
                val sb = StringBuilder()
                while (true) {
                    if (fim()) throw ErroJson("texto nao fechado")
                    val c = texto[pos++]
                    when (c) {
                        '"' -> return sb.toString()
                        '\\' -> {
                            if (fim()) throw ErroJson("escape incompleto")
                            when (val e = texto[pos++]) {
                                '"' -> sb.append('"')
                                '\\' -> sb.append('\\')
                                '/' -> sb.append('/')
                                'b' -> sb.append('\b')
                                'f' -> sb.append('\u000C')
                                'n' -> sb.append('\n')
                                'r' -> sb.append('\r')
                                't' -> sb.append('\t')
                                'u' -> {
                                    if (pos + 4 > texto.length) {
                                        throw ErroJson("escape unicode curto")
                                    }
                                    val hex = texto.substring(pos, pos + 4)
                                    val codigo = hex.toIntOrNull(16)
                                        ?: throw ErroJson("escape unicode invalido")
                                    pos += 4
                                    // Par substituto (surrogate pair).
                                    if (codigo in 0xD800..0xDBFF &&
                                        pos + 6 <= texto.length &&
                                        texto[pos] == '\\' && texto[pos + 1] == 'u'
                                    ) {
                                        val hex2 = texto.substring(pos + 2, pos + 6)
                                        val baixo = hex2.toIntOrNull(16)
                                        if (baixo != null && baixo in 0xDC00..0xDFFF) {
                                            pos += 6
                                            sb.append(codigo.toChar())
                                            sb.append(baixo.toChar())
                                        } else {
                                            sb.append(codigo.toChar())
                                        }
                                    } else {
                                        sb.append(codigo.toChar())
                                    }
                                }
                                else -> throw ErroJson("escape invalido: $e")
                            }
                        }
                        else -> {
                            if (c < ' ') throw ErroJson("controle em texto")
                            sb.append(c)
                        }
                    }
                }
            }

            private fun numero(): Double {
                val inicio = pos
                if (!fim() && texto[pos] == '-') pos++
                if (fim()) throw ErroJson("numero incompleto")
                if (texto[pos] == '0') {
                    pos++
                } else if (texto[pos].isDigit()) {
                    while (!fim() && texto[pos].isDigit()) pos++
                } else {
                    throw ErroJson("numero invalido")
                }
                if (!fim() && texto[pos] == '.') {
                    pos++
                    if (fim() || !texto[pos].isDigit()) {
                        throw ErroJson("fracao invalida")
                    }
                    while (!fim() && texto[pos].isDigit()) pos++
                }
                if (!fim() && (texto[pos] == 'e' || texto[pos] == 'E')) {
                    pos++
                    if (!fim() && (texto[pos] == '+' || texto[pos] == '-')) pos++
                    if (fim() || !texto[pos].isDigit()) {
                        throw ErroJson("expoente invalido")
                    }
                    while (!fim() && texto[pos].isDigit()) pos++
                }
                val numero = texto.substring(inicio, pos).toDoubleOrNull()
                    ?: throw ErroJson("numero invalido")
                // 1e999 vira Infinity no Double; JSON nao tem
                // infinito e o resto do hospedeiro nao espera.
                if (numero.isInfinite() || numero.isNaN()) {
                    throw ErroJson("numero fora da faixa")
                }
                return numero
            }
        }
    }

    // -------------------------------------------------- match pattern

    /**
     * Match pattern do Chrome: <esquema>://<host><caminho> ou
     * <all_urls>. Esquema * = http/https. Host: * , *.dominio
     * (dominio e subdominios) ou dominio exato. Caminho com *
     * como curinga. Query nao entra no casamento (como no
     * Chrome, o pattern casa contra a URL sem query/fragmento
     * na parte do caminho — na pratica o caminho do pattern e
     * comparado ao path da URL).
     */
    class PadraoMatch private constructor(
        val original: String,
        private val esquemas: Set<String>,
        private val hostTipo: Int, // 0 qualquer, 1 exato, 2 sufixo
        private val host: String,
        private val caminho: String,
    ) {
        fun casa(url: String): Boolean {
            val uri = try {
                URI(url)
            } catch (e: Exception) {
                return false
            }
            val esquema = uri.scheme?.lowercase() ?: return false
            if (esquema !in esquemas) return false
            if (hostTipo != 0) {
                val h = uri.host?.lowercase() ?: return false
                val ok = when (hostTipo) {
                    1 -> h == host
                    else -> h == host || h.endsWith(".$host")
                }
                if (!ok) return false
            }
            val path = uri.rawPath?.ifEmpty { "/" } ?: "/"
            return casaCuringa(caminho, path)
        }

        companion object {
            fun analisar(padrao: String): PadraoMatch? {
                val p = padrao.trim()
                if (p == "<all_urls>") {
                    return PadraoMatch(
                        p, setOf("http", "https", "file", "ftp"), 0, "", "/*",
                    )
                }
                val sep = p.indexOf("://")
                if (sep <= 0) return null
                val esquemaBruto = p.substring(0, sep).lowercase()
                val esquemas = when (esquemaBruto) {
                    "*" -> setOf("http", "https")
                    "http", "https", "file", "ftp", "ws", "wss" ->
                        setOf(esquemaBruto)
                    else -> return null
                }
                val resto = p.substring(sep + 3)
                val barra = resto.indexOf('/')
                if (barra < 0) return null // caminho obrigatorio
                val hostBruto = resto.substring(0, barra).lowercase()
                val caminho = resto.substring(barra)
                if (caminho.isEmpty()) return null
                // file:// nao tem host no pattern do Chrome.
                if (esquemaBruto == "file") {
                    if (hostBruto.isNotEmpty()) return null
                    return PadraoMatch(p, esquemas, 0, "", caminho)
                }
                return when {
                    hostBruto == "*" ->
                        PadraoMatch(p, esquemas, 0, "", caminho)
                    hostBruto.startsWith("*.") -> {
                        val dominio = hostBruto.substring(2)
                        if (!dominioValido(dominio)) null
                        else PadraoMatch(p, esquemas, 2, dominio, caminho)
                    }
                    hostBruto.contains('*') -> null
                    dominioValido(hostBruto) || hostBruto == "localhost" ->
                        PadraoMatch(p, esquemas, 1, hostBruto, caminho)
                    else -> null
                }
            }

            private fun dominioValido(dominio: String): Boolean {
                if (dominio.isEmpty() || dominio.length > 253) return false
                if (dominio.startsWith(".") || dominio.endsWith(".")) {
                    return false
                }
                return dominio.split('.').all { rotulo ->
                    rotulo.isNotEmpty() && rotulo.length <= 63 &&
                        !rotulo.startsWith("-") && !rotulo.endsWith("-") &&
                        rotulo.all { it.isLetterOrDigit() || it == '-' }
                }
            }

            /** Curinga * casa qualquer sequencia (inclusive vazia). */
            fun casaCuringa(padrao: String, texto: String): Boolean {
                var pp = 0
                var tt = 0
                var estrela = -1
                var marca = 0
                while (tt < texto.length) {
                    when {
                        pp < padrao.length && padrao[pp] == texto[tt] -> {
                            pp++; tt++
                        }
                        pp < padrao.length && padrao[pp] == '*' -> {
                            estrela = pp++
                            marca = tt
                        }
                        estrela >= 0 -> {
                            pp = estrela + 1
                            tt = ++marca
                        }
                        else -> return false
                    }
                }
                while (pp < padrao.length && padrao[pp] == '*') pp++
                return pp == padrao.length
            }
        }
    }

    // ------------------------------------------------------- manifesto

    data class ScriptConteudo(
        val matches: List<PadraoMatch>,
        val excludeMatches: List<PadraoMatch>,
        val js: List<String>,
        val css: List<String>,
        val runAt: String, // document_start|document_end|document_idle
        val allFrames: Boolean,
        val matchAboutBlank: Boolean,
    ) {
        fun casa(url: String): Boolean =
            matches.any { it.casa(url) } &&
                excludeMatches.none { it.casa(url) }
    }

    /** web_accessible_resources com os matches declarados. */
    data class RecursoAcessivel(
        val arquivos: List<String>,
        val matches: List<PadraoMatch>,
        // Declarado so para outras extensoes (extension_ids
        // sem matches): pagina web nunca recebe.
        val soExtensoes: Boolean = false,
    )

    data class Manifesto(
        val nome: String,
        val versao: String,
        val descricao: String,
        val manifestVersion: Int,
        val permissoes: Set<String>,
        val permissoesOpcionais: Set<String>,
        val hostPermissoes: List<PadraoMatch>,
        val hostOpcionais: List<PadraoMatch>,
        val serviceWorker: String?,
        val tipoServiceWorker: String?,
        val scriptsConteudo: List<ScriptConteudo>,
        val paginaPainelLateral: String?,
        val popupAcao: String?,
        val tituloAcao: String?,
        val paginaOpcoes: String?,
        val recursosAcessiveisWeb: List<String>,
        val recursosDetalhados: List<RecursoAcessivel> = emptyList(),
        val chavesNaoSuportadas: List<String> = emptyList(),
        val chromeMinimo: String?,
        val chavePublica: String?,
        val localePadrao: String?,
        val bruto: Map<String, Any?>,
    ) {
        fun temPermissao(permissao: String): Boolean =
            permissao in permissoes

        fun podeAcessar(url: String): Boolean =
            hostPermissoes.any { it.casa(url) }

        /** Scripts de conteudo que devem injetar nesta URL/fase. */
        fun scriptsPara(url: String, fase: String): List<ScriptConteudo> =
            if (paginaRestrita(url)) {
                emptyList()
            } else {
                scriptsConteudo.filter {
                    it.runAt == fase && it.casa(url)
                }
            }
    }

    /** Resultado da leitura do manifesto: manifesto ou erros. */
    data class LeituraManifesto(
        val manifesto: Manifesto?,
        val erros: List<String>,
        val avisos: List<String>,
    )

    fun lerManifesto(jsonTexto: String): LeituraManifesto {
        val erros = mutableListOf<String>()
        val avisos = mutableListOf<String>()
        val bruto = try {
            Json.analisarObjeto(jsonTexto)
        } catch (e: Json.ErroJson) {
            return LeituraManifesto(null, listOf("manifest.json: ${e.message}"), avisos)
        }
        fun texto(chave: String): String? =
            (bruto[chave] as? String)?.takeIf { it.isNotBlank() }
        fun listaTextos(chave: String): List<String> =
            (bruto[chave] as? List<*>)?.mapNotNull { it as? String }
                ?: emptyList()

        val mv = (bruto["manifest_version"] as? Number)?.toInt()
        if (mv != 3) erros += "manifest_version deve ser 3 (veio $mv)"
        val nome = texto("name")
        if (nome == null) erros += "name obrigatorio"
        val versao = texto("version")
        if (versao == null) erros += "version obrigatoria"
        if (versao != null && !versaoValida(versao)) {
            erros += "version invalida: $versao"
        }

        val permissoes = listaTextos("permissions").toSet()
        val opcionais = listaTextos("optional_permissions").toSet()
        for (p in permissoes + opcionais) {
            if (p !in PERMISSOES_CONHECIDAS) {
                avisos += "permissao desconhecida (ignorada): $p"
            }
        }
        fun padroes(chave: String): List<PadraoMatch> =
            listaTextos(chave).mapNotNull { brutoPadrao ->
                val padrao = PadraoMatch.analisar(brutoPadrao)
                if (padrao == null) erros += "$chave invalido: $brutoPadrao"
                padrao
            }
        val hosts = padroes("host_permissions")
        val hostsOpcionais = padroes("optional_host_permissions")

        val fundo = bruto["background"] as? Map<*, *>
        val serviceWorker = fundo?.get("service_worker") as? String
        val tipoSw = fundo?.get("type") as? String
        if (fundo != null && serviceWorker == null) {
            avisos += "background sem service_worker (MV2 nao suportado)"
        }
        if (serviceWorker != null && !caminhoSeguro(serviceWorker)) {
            erros += "background.service_worker inseguro: $serviceWorker"
        }

        val scripts = mutableListOf<ScriptConteudo>()
        val listaScripts = bruto["content_scripts"] as? List<*> ?: emptyList<Any?>()
        for ((indice, item) in listaScripts.withIndex()) {
            val mapa = item as? Map<*, *> ?: continue
            fun textos(chave: String): List<String> =
                (mapa[chave] as? List<*>)?.mapNotNull { it as? String }
                    ?: emptyList()
            val matches = textos("matches").mapNotNull { brutoPadrao ->
                val padrao = PadraoMatch.analisar(brutoPadrao)
                if (padrao == null) {
                    erros += "content_scripts[$indice].matches invalido: $brutoPadrao"
                }
                padrao
            }
            val excludes = textos("exclude_matches").mapNotNull {
                PadraoMatch.analisar(it)
            }
            val js = textos("js")
            val css = textos("css")
            for (arquivo in js + css) {
                if (!caminhoSeguro(arquivo)) {
                    erros += "content_scripts[$indice] arquivo inseguro: $arquivo"
                }
            }
            val runAt = (mapa["run_at"] as? String) ?: "document_idle"
            if (runAt !in setOf("document_start", "document_end", "document_idle")) {
                erros += "content_scripts[$indice].run_at invalido: $runAt"
            }
            if (matches.isEmpty()) {
                erros += "content_scripts[$indice] sem matches"
            }
            if (js.isEmpty() && css.isEmpty()) {
                erros += "content_scripts[$indice] sem js/css"
            }
            scripts += ScriptConteudo(
                matches = matches,
                excludeMatches = excludes,
                js = js,
                css = css,
                runAt = runAt,
                allFrames = mapa["all_frames"] as? Boolean ?: false,
                matchAboutBlank = mapa["match_about_blank"] as? Boolean ?: false,
            )
        }

        val painel = (bruto["side_panel"] as? Map<*, *>)
            ?.get("default_path") as? String
        val acao = bruto["action"] as? Map<*, *>
        val popup = acao?.get("default_popup") as? String
        val tituloAcao = acao?.get("default_title") as? String
        val opcoes = texto("options_page")
            ?: (bruto["options_ui"] as? Map<*, *>)?.get("page") as? String
        for ((rotulo, caminho) in listOf(
            "side_panel.default_path" to painel,
            "action.default_popup" to popup,
            "options_page" to opcoes,
        )) {
            if (caminho != null && !caminhoSeguro(caminho)) {
                erros += "$rotulo inseguro: $caminho"
            }
        }

        // WAR com matches: aba comum so recebe o arquivo se a
        // URL dela casar os matches declarados (auditoria 5;
        // antes os matches eram descartados e qualquer pagina
        // da extensao abria numa aba comum com ponte).
        val recursos = mutableListOf<String>()
        val detalhados = mutableListOf<RecursoAcessivel>()
        val listaRecursos = bruto["web_accessible_resources"] as? List<*>
            ?: emptyList<Any?>()
        fun recursoSeguro(recurso: String): Boolean =
            caminhoSeguro(recurso.replace("*", "x"))
        for (item in listaRecursos) {
            when (item) {
                is String -> {
                    if (!recursoSeguro(item)) {
                        erros += "web_accessible_resources inseguro: $item"
                    } else {
                        recursos += item
                        detalhados += RecursoAcessivel(
                            listOf(item),
                            listOfNotNull(PadraoMatch.analisar("<all_urls>")),
                        )
                    }
                }
                is Map<*, *> -> {
                    val arquivos = (item["resources"] as? List<*>)
                        ?.mapNotNull { it as? String } ?: emptyList()
                    val matchesWar = (item["matches"] as? List<*>)
                        ?.mapNotNull { it as? String }
                        ?.mapNotNull { PadraoMatch.analisar(it) }
                        ?: emptyList()
                    val validos = arquivos.filter { recurso ->
                        val ok = recursoSeguro(recurso)
                        if (!ok) {
                            erros +=
                                "web_accessible_resources inseguro: $recurso"
                        }
                        ok
                    }
                    recursos += validos
                    if (validos.isNotEmpty()) {
                        val ids = item["extension_ids"] as? List<*>
                        detalhados += RecursoAcessivel(
                            validos, matchesWar,
                            soExtensoes = matchesWar.isEmpty() &&
                                !ids.isNullOrEmpty(),
                        )
                    }
                }
            }
        }
        // Chaves de manifesto que o hospedeiro nao honra: entram
        // no aviso de consentimento/diagnostico em vez de quebrar
        // em silencio quando a extensao atualizar (incremento 5).
        val chavesNaoSuportadas = CHAVES_MANIFESTO_NAO_SUPORTADAS
            .filter { bruto.containsKey(it) }

        if (erros.isNotEmpty()) return LeituraManifesto(null, erros, avisos)
        return LeituraManifesto(
            Manifesto(
                nome = nome!!,
                versao = versao!!,
                descricao = texto("description") ?: "",
                manifestVersion = mv!!,
                permissoes = permissoes,
                permissoesOpcionais = opcionais,
                hostPermissoes = hosts,
                hostOpcionais = hostsOpcionais,
                serviceWorker = serviceWorker,
                tipoServiceWorker = tipoSw,
                scriptsConteudo = scripts,
                paginaPainelLateral = painel,
                popupAcao = popup,
                tituloAcao = tituloAcao,
                paginaOpcoes = opcoes,
                recursosAcessiveisWeb = recursos,
                recursosDetalhados = detalhados,
                chavesNaoSuportadas = chavesNaoSuportadas,
                chromeMinimo = texto("minimum_chrome_version"),
                chavePublica = texto("key"),
                localePadrao = texto("default_locale"),
                bruto = bruto,
            ),
            erros,
            avisos,
        )
    }

    fun versaoValida(versao: String): Boolean {
        val partes = versao.split('.')
        if (partes.size !in 1..4) return false
        return partes.all { parte ->
            parte.isNotEmpty() && parte.all { it.isDigit() } &&
                (parte.toIntOrNull() ?: -1) in 0..65535 &&
                !(parte.length > 1 && parte.startsWith("0"))
        }
    }

    /** Caminho dentro do pacote: sem .., sem absoluto, sem esquema. */
    fun caminhoSeguro(caminho: String): Boolean {
        if (caminho.isBlank() || caminho.length > 512) return false
        if (caminho.startsWith("/") || caminho.startsWith("\\")) return false
        if (caminho.contains('\\') || caminho.contains('\u0000')) return false
        if (caminho.any { it in "\"<>`' " }) return false
        if (caminho.contains("://")) return false
        return caminho.split('/').none { it == ".." || it.isEmpty() }
    }

    /** ID no formato Chrome: 32 letras de a-p derivadas de hash. */
    fun idDaExtensao(chavePublicaOuNome: String): String {
        val resumo = MessageDigest.getInstance("SHA-256")
            .digest(chavePublicaOuNome.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder()
        for (i in 0 until 16) {
            val b = resumo[i].toInt() and 0xff
            sb.append('a' + (b shr 4))
            sb.append('a' + (b and 0x0f))
        }
        return sb.toString()
    }

    /**
     * ID oficial a partir da chave publica do manifesto (campo
     * key, base64 DER): SHA-256 da chave, 16 primeiros bytes em
     * a-p. E assim que o Chrome deriva o id da extensao.
     */
    fun idDaChavePublica(chaveBase64: String): String? {
        val bytes = try {
            java.util.Base64.getDecoder().decode(chaveBase64)
        } catch (e: Exception) {
            return null
        }
        if (bytes.isEmpty()) return null
        val resumo = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder()
        for (i in 0 until 16) {
            val b = resumo[i].toInt() and 0xff
            sb.append('a' + (b shr 4))
            sb.append('a' + (b and 0x0f))
        }
        return sb.toString()
    }

    /** Resolve __MSG_chave__ com o catalogo de mensagens. */
    fun resolverMensagemI18n(
        texto: String,
        catalogo: Map<String, String>,
    ): String {
        if (!texto.startsWith("__MSG_") || !texto.endsWith("__")) {
            return texto
        }
        val chave = texto.removePrefix("__MSG_").removeSuffix("__")
        return catalogo[chave] ?: texto
    }

    fun idValido(id: String): Boolean =
        id.length == 32 && id.all { it in 'a'..'p' }

    /** Permissoes de API que o hospedeiro conhece (MV3). */
    val PERMISSOES_CONHECIDAS = setOf(
        "activeTab", "alarms", "bookmarks", "browsingData",
        "contextMenus", "cookies", "debugger", "declarativeContent",
        "declarativeNetRequest", "declarativeNetRequestWithHostAccess",
        "downloads", "history", "identity", "management",
        "nativeMessaging", "notifications", "offscreen", "scripting",
        "sidePanel", "storage", "system.display", "tabGroups",
        "tabs", "unlimitedStorage", "webNavigation", "webRequest",
    )

    /**
     * Permissoes publicas da extensao-alvo (listagem oficial via
     * espelhos publicos, 2026-12-29). E o contrato do projeto:
     * estas precisam funcionar 100%; o resto e bonus.
     */
    val PERMISSOES_ALVO = setOf(
        "debugger", "scripting", "tabs", "tabGroups", "webNavigation",
        "sidePanel", "nativeMessaging", "declarativeNetRequest",
        "storage", "alarms", "contextMenus",
    )
    val PERMISSOES_ALVO_OPCIONAIS = setOf("management")

    /** Host permissions publicas da extensao-alvo (2026-12-29). */
    val HOSTS_ALVO = listOf(
        "http://*/*", "https://*/*", "https://muse.ai/*",
    )

    /**
     * Chaves de manifesto MV3 que este hospedeiro nao honra.
     * Declaradas = aviso claro no consentimento/diagnostico.
     */
    val CHAVES_MANIFESTO_NAO_SUPORTADAS = listOf(
        "devtools_page", "sandbox", "chrome_url_overrides",
        "externally_connectable", "oauth2", "content_security_policy",
        "declarative_net_request", "commands", "omnibox",
        "page_action", "browser_action", "theme", "tts_engine",
        "file_handlers", "protocol_handlers", "storage",
        "incognito", "cross_origin_embedder_policy",
        "cross_origin_opener_policy",
    )

    /** URL de pagina de extensao na origem falsa do hospedeiro? */
    fun idPaginaExtensao(url: String): String? {
        val uri = try {
            URI(url)
        } catch (e: Exception) {
            return null
        }
        if (uri.scheme?.lowercase() != "https") return null
        if (uri.userInfo != null) return null
        if (uri.port != -1 && uri.port != 443) return null
        val host = uri.host?.lowercase() ?: return null
        val sufixo = ".extensao.ginga.local"
        if (!host.endsWith(sufixo)) return null
        val id = host.removeSuffix(sufixo)
        return if (idValido(id)) id else null
    }

    fun ehUrlPaginaExtensao(url: String): Boolean =
        idPaginaExtensao(url) != null

    /**
     * Pagina onde o Chrome nao deixa extensao nenhuma rodar:
     * a Chrome Web Store (content script e scripting sao
     * recusados la, mesmo com <all_urls>). Injetar a Eco (ou
     * qualquer extensao) na loja era parte do caminho do
     * crash da 0.8.0; aqui a regra e a mesma do Chrome.
     */
    fun paginaRestrita(url: String): Boolean {
        val uri = try {
            URI(url)
        } catch (e: Exception) {
            return false
        }
        val host = uri.host?.lowercase()?.trimEnd('.')
            ?: return false
        if (host == "chromewebstore.google.com") return true
        val caminho = uri.path ?: ""
        return host == "chrome.google.com" &&
            (caminho == "/webstore" ||
                caminho.startsWith("/webstore/"))
    }

    /**
     * Avisos de regressao do alvo: o que esta versao do
     * manifesto pede que o contrato conhecido (listagem
     * publica de 2026-12-29) nao previa ou que o hospedeiro
     * nao suporta. Vazio = dentro do alvo conhecido.
     */
    fun avisosForaDoAlvo(manifesto: Manifesto): List<String> {
        val avisos = mutableListOf<String>()
        val alvo = PERMISSOES_ALVO + PERMISSOES_ALVO_OPCIONAIS
        for (permissao in manifesto.permissoes.sorted()) {
            if (permissao !in alvo) {
                avisos += "permissao fora do alvo conhecido: $permissao" +
                    if (permissao !in PERMISSOES_CONHECIDAS) {
                        " (desconhecida, sera ignorada)"
                    } else {
                        ""
                    }
            }
        }
        for (permissao in manifesto.permissoesOpcionais.sorted()) {
            if (permissao !in alvo) {
                avisos += "permissao opcional fora do alvo: $permissao" +
                    " (nao concedida)"
            }
        }
        for (host in manifesto.hostPermissoes) {
            if (host.original !in HOSTS_ALVO) {
                avisos += "site fora do alvo conhecido: ${host.original}"
            }
        }
        for (chave in manifesto.chavesNaoSuportadas) {
            avisos += "chave de manifesto nao suportada aqui: $chave"
        }
        if (manifesto.tipoServiceWorker == "module") {
            avisos += "background type=module: fundo emulado pode " +
                "nao carregar imports de modulo"
        }
        // API ausente para permissao declarada = quebra certa.
        for (info in APIS) {
            val permissao = info.permissao ?: continue
            if (info.suporte == Suporte.AUSENTE &&
                manifesto.temPermissao(permissao)
            ) {
                avisos += "API sem suporte aqui: ${info.api} (${info.nota})"
            }
        }
        return avisos
    }

    /**
     * Diferencas relevantes entre o manifesto instalado e o
     * novo, para o consentimento de atualizacao avisar antes
     * de o Sandro aceitar (incremento 5).
     */
    fun mudancasManifesto(
        antigo: Manifesto,
        novo: Manifesto,
    ): List<String> {
        val mudancas = mutableListOf<String>()
        fun diferenca(rotulo: String, antes: Set<String>, depois: Set<String>) {
            for (item in (depois - antes).sorted()) {
                mudancas += "$rotulo novo: $item"
            }
            for (item in (antes - depois).sorted()) {
                mudancas += "$rotulo removido: $item"
            }
        }
        diferenca("permissao", antigo.permissoes, novo.permissoes)
        diferenca(
            "permissao opcional",
            antigo.permissoesOpcionais, novo.permissoesOpcionais,
        )
        diferenca(
            "site (host_permissions)",
            antigo.hostPermissoes.map { it.original }.toSet(),
            novo.hostPermissoes.map { it.original }.toSet(),
        )
        diferenca(
            "site de content script",
            antigo.scriptsConteudo
                .flatMap { it.matches.map { m -> m.original } }.toSet(),
            novo.scriptsConteudo
                .flatMap { it.matches.map { m -> m.original } }.toSet(),
        )
        diferenca(
            "chave nao suportada",
            antigo.chavesNaoSuportadas.toSet(),
            novo.chavesNaoSuportadas.toSet(),
        )
        if (antigo.serviceWorker != novo.serviceWorker) {
            mudancas += "service_worker mudou: " +
                "${antigo.serviceWorker} -> ${novo.serviceWorker}"
        }
        return mudancas
    }

    // -------------------------------------------------------- storage

    /**
     * Area de storage (local/session/sync) com cotas do Chrome:
     * local e session 10 MB; sync 100 KB total, 8 KB por item,
     * 512 itens. get aceita null (tudo), texto, lista ou objeto
     * com padroes, como a API real.
     */
    class AreaStorage(val nome: String) {
        private val dados = LinkedHashMap<String, Any?>()

        val cotaBytes: Long = when (nome) {
            "sync" -> 102_400L
            else -> 10_485_760L
        }
        val cotaItemBytes: Long = if (nome == "sync") 8_192L else cotaBytes
        val maxItens: Int = if (nome == "sync") 512 else Int.MAX_VALUE

        @Synchronized
        fun tamanhoBytes(): Long = dados.entries.sumOf { (chave, valor) ->
            chave.toByteArray(Charsets.UTF_8).size +
                Json.escrever(valor).toByteArray(Charsets.UTF_8).size.toLong()
        }

        // Copia profunda via JSON: quem recebe nao muta o que
        // esta guardado (nem fura a cota por referencia).
        private fun copia(valor: Any?): Any? = try {
            Json.analisar(Json.escrever(valor), 16 * 1024 * 1024)
        } catch (e: Exception) {
            null
        }

        @Synchronized
        fun get(pedido: Any?): Map<String, Any?> = when (pedido) {
            null -> dados.mapValues { copia(it.value) }
            is String -> dados[pedido]?.let {
                mapOf(pedido to copia(it))
            } ?: emptyMap()
            is List<*> -> pedido.mapNotNull { it as? String }
                .filter { dados.containsKey(it) }
                .associateWith { copia(dados[it]) }
            is Map<*, *> -> pedido.entries.associate { (chave, padrao) ->
                val k = chave.toString()
                k to if (dados.containsKey(k)) copia(dados[k]) else padrao
            }
            else -> emptyMap()
        }

        /** Null se gravou; texto do erro (lastError) se nao. */
        @Synchronized
        fun set(itens: Map<String, Any?>): String? {
            val novo = LinkedHashMap(dados)
            // Valor fundo demais/nao serializavel vira lastError,
            // nao excecao que mata a resposta (auditoria 5).
            try {
                for ((chave, valor) in itens) {
                    novo[chave] = copia(valor)
                }
            } catch (e: Exception) {
                return "Value could not be serialized."
            }
            if (novo.size > maxItens) {
                return "MAX_ITEMS quota exceeded"
            }
            for ((chave, valor) in itens) {
                val tamanhoItem = chave.toByteArray(Charsets.UTF_8).size +
                    Json.escrever(valor).toByteArray(Charsets.UTF_8).size
                if (tamanhoItem > cotaItemBytes) {
                    return "QUOTA_BYTES_PER_ITEM quota exceeded"
                }
            }
            val total = novo.entries.sumOf { (chave, valor) ->
                chave.toByteArray(Charsets.UTF_8).size +
                    Json.escrever(valor).toByteArray(Charsets.UTF_8).size.toLong()
            }
            if (total > cotaBytes) return "QUOTA_BYTES quota exceeded"
            dados.clear()
            dados.putAll(novo)
            return null
        }

        @Synchronized
        fun remove(chaves: Any?): List<String> {
            val lista = when (chaves) {
                is String -> listOf(chaves)
                is List<*> -> chaves.mapNotNull { it as? String }
                else -> emptyList()
            }
            // remove() do Chrome nao erra por chave ausente.
            return lista.filter { chave ->
                val existia = dados.containsKey(chave)
                dados.remove(chave)
                existia
            }
        }

        @Synchronized
        fun clear(): List<String> {
            val chaves = dados.keys.toList()
            dados.clear()
            return chaves
        }

        @Synchronized
        fun chaves(): Set<String> = dados.keys.toSet()

        @Synchronized
        fun instantaneo(): Map<String, Any?> =
            dados.mapValues { copia(it.value) }

        /**
         * Restaura do disco respeitando cota/contagem: arquivo
         * adulterado ou de versao futura nao estoura a memoria
         * nem a cota (auditoria 5). Ordem de insercao manda.
         */
        @Synchronized
        fun restaurar(itens: Map<String, Any?>) {
            dados.clear()
            var total = 0L
            for ((chave, valor) in itens) {
                if (dados.size >= maxItens) break
                val tamanhoItem = chave.toByteArray(Charsets.UTF_8).size +
                    try {
                        Json.escrever(valor)
                            .toByteArray(Charsets.UTF_8).size
                    } catch (e: Exception) {
                        continue
                    }
                if (tamanhoItem > cotaItemBytes) continue
                if (total + tamanhoItem > cotaBytes) continue
                dados[chave] = copia(valor)
                total += tamanhoItem
            }
        }
    }

    // --------------------------------------------------------- alarms

    data class Alarme(
        val nome: String,
        val quandoMs: Long,
        val periodoMinutos: Double?,
    )

    class Alarmes {
        private val alarmes = LinkedHashMap<String, Alarme>()

        companion object {
            const val MAX_ALARMES = 500
            const val MAX_NOME = 200
        }

        /**
         * chrome.alarms.create: when (epoch ms), delayInMinutes
         * ou periodInMinutes. Minimo de 30 s no MV3 atual.
         */
        fun criar(
            nome: String,
            agoraMs: Long,
            quandoMs: Long?,
            atrasoMinutos: Double?,
            periodoMinutos: Double?,
        ): Alarme {
            // Teto de quantidade/nome e numeros finitos: alarme
            // hostil/bugado nao vira DoS nem tempo saturado. No
            // teto, o alarme novo nao e guardado (o despacho
            // confere podeCriar antes e responde lastError).
            val nomeLimpo = nome.take(MAX_NOME)
            fun minutosValidos(valor: Double?): Double? =
                valor?.takeIf { it.isFinite() && it > 0 }
                    ?.coerceIn(0.5, 525_600.0) // ate 1 ano
            val periodo = minutosValidos(periodoMinutos)
            val atraso = minutosValidos(atrasoMinutos)
            val tetoQuando = agoraMs + 10L * 365 * 24 * 3600 * 1000
            val quando = when {
                quandoMs != null -> quandoMs.coerceAtMost(tetoQuando)
                atraso != null -> agoraMs + (atraso * 60_000).toLong()
                periodo != null -> agoraMs + (periodo * 60_000).toLong()
                else -> agoraMs + 30_000
            }
            val alarme = Alarme(
                nomeLimpo, maxOf(quando, agoraMs + 1), periodo,
            )
            if (nomeLimpo in alarmes || alarmes.size < MAX_ALARMES) {
                alarmes[nomeLimpo] = alarme
            }
            return alarme
        }

        fun podeCriar(nome: String): Boolean =
            nome.take(MAX_NOME) in alarmes || alarmes.size < MAX_ALARMES

        fun get(nome: String): Alarme? = alarmes[nome]
        fun todos(): List<Alarme> = alarmes.values.toList()
        fun limpar(nome: String): Boolean = alarmes.remove(nome) != null
        fun limparTodos(): Boolean {
            val tinha = alarmes.isNotEmpty()
            alarmes.clear()
            return tinha
        }

        /** Alarmes vencidos; periodicos sao reagendados. */
        fun vencidos(agoraMs: Long): List<Alarme> {
            val prontos = alarmes.values.filter { it.quandoMs <= agoraMs }
            for (alarme in prontos) {
                if (alarme.periodoMinutos != null) {
                    // Aritmetica, nao loop: alarme periodico com
                    // quando em 1970 nao trava a manutencao.
                    val passo = maxOf(
                        (alarme.periodoMinutos * 60_000).toLong(), 1L,
                    )
                    val saltos = (agoraMs - alarme.quandoMs) / passo + 1
                    val proximo = alarme.quandoMs + saltos * passo
                    alarmes[alarme.nome] = alarme.copy(quandoMs = proximo)
                } else {
                    alarmes.remove(alarme.nome)
                }
            }
            return prontos
        }

        fun proximoVencimentoMs(): Long? =
            alarmes.values.minOfOrNull { it.quandoMs }
    }

    // ---------------------------------------------- abas e grupos

    data class AbaInfo(
        val id: Int,
        var url: String = "",
        var titulo: String = "",
        var ativa: Boolean = false,
        var grupoId: Int = -1, // chrome.tabGroups.TAB_GROUP_ID_NONE
        var indice: Int = 0,
        var carregando: Boolean = false,
        var fixada: Boolean = false,
        var janelaId: Int = 1,
    ) {
        fun paraMapa(): Map<String, Any?> = mapOf(
            "id" to id,
            "url" to url,
            "title" to titulo,
            "active" to ativa,
            "groupId" to grupoId,
            "index" to indice,
            "status" to if (carregando) "loading" else "complete",
            "pinned" to fixada,
            "windowId" to janelaId,
            "highlighted" to ativa,
            "incognito" to false,
        )
    }

    data class GrupoInfo(
        val id: Int,
        var titulo: String = "",
        var cor: String = "grey",
        var recolhido: Boolean = false,
        var janelaId: Int = 1,
    ) {
        fun paraMapa(): Map<String, Any?> = mapOf(
            "id" to id,
            "title" to titulo,
            "color" to cor,
            "collapsed" to recolhido,
            "windowId" to janelaId,
        )
    }

    val CORES_GRUPO = setOf(
        "grey", "blue", "red", "yellow", "green", "pink", "purple",
        "cyan", "orange",
    )

    class RegistroAbas {
        private var proximoId = 1
        private var proximoGrupoId = 1
        val abas = mutableListOf<AbaInfo>()
        val grupos = mutableListOf<GrupoInfo>()

        fun criar(url: String, ativar: Boolean): AbaInfo {
            val aba = AbaInfo(
                id = proximoId++,
                url = url,
                indice = abas.size,
            )
            abas += aba
            if (ativar || abas.size == 1) ativar(aba.id)
            reindexar()
            return aba
        }

        fun get(id: Int): AbaInfo? = abas.firstOrNull { it.id == id }
        fun ativa(): AbaInfo? = abas.firstOrNull { it.ativa }

        fun ativar(id: Int): AbaInfo? {
            val aba = get(id) ?: return null
            abas.forEach { it.ativa = it.id == id }
            return aba
        }

        fun remover(ids: List<Int>): List<Int> {
            val removidas = mutableListOf<Int>()
            for (id in ids) {
                val aba = get(id) ?: continue
                val eraAtiva = aba.ativa
                abas.remove(aba)
                removidas += id
                if (eraAtiva && abas.isNotEmpty()) {
                    ativar(abas.last().id)
                }
            }
            // Grupo sem abas some, como no Chrome (onRemoved).
            podarGruposVazios()
            reindexar()
            return removidas
        }

        fun consultar(
            ativa: Boolean? = null,
            grupoId: Int? = null,
            padraoUrl: String? = null,
            tituloContem: String? = null,
        ): List<AbaInfo> {
            val padrao = padraoUrl?.let { PadraoMatch.analisar(it) }
            return abas.filter { aba ->
                (ativa == null || aba.ativa == ativa) &&
                    (grupoId == null || aba.grupoId == grupoId) &&
                    (padraoUrl == null ||
                        (padrao != null && padrao.casa(aba.url))) &&
                    (tituloContem == null ||
                        aba.titulo.contains(tituloContem, ignoreCase = true))
            }
        }

        /** chrome.tabs.group: cria grupo ou entra em existente. */
        fun agrupar(idsAbas: List<Int>, grupoId: Int?): GrupoInfo? {
            val alvo = idsAbas.mapNotNull { get(it) }
            if (alvo.isEmpty()) return null
            val grupo = if (grupoId != null && grupoId >= 0) {
                grupos.firstOrNull { it.id == grupoId } ?: return null
            } else {
                GrupoInfo(id = proximoGrupoId++).also { grupos += it }
            }
            alvo.forEach { it.grupoId = grupo.id }
            // Grupo antigo que ficou vazio some (onRemoved).
            podarGruposVazios()
            return grupo
        }

        fun desagrupar(idsAbas: List<Int>): List<Int> {
            val afetadas = idsAbas.mapNotNull { get(it) }
            afetadas.forEach { it.grupoId = -1 }
            podarGruposVazios()
            return afetadas.map { it.id }
        }

        fun atualizarGrupo(
            id: Int,
            titulo: String?,
            cor: String?,
            recolhido: Boolean?,
        ): GrupoInfo? {
            val grupo = grupos.firstOrNull { it.id == id } ?: return null
            if (titulo != null) grupo.titulo = titulo
            if (cor != null && cor in CORES_GRUPO) grupo.cor = cor
            if (recolhido != null) grupo.recolhido = recolhido
            return grupo
        }

        // ---- incremento 3: mover, grupos que somem ----

        /**
         * Grupos removidos pela ultima operacao (fechar aba,
         * desagrupar, mover para outro grupo): alimenta
         * tabGroups.onRemoved. Lido e limpo pelo hospedeiro.
         */
        var gruposRemovidosRecentes: List<GrupoInfo> = emptyList()
            private set

        fun consumirGruposRemovidos(): List<GrupoInfo> {
            val removidos = gruposRemovidosRecentes
            gruposRemovidosRecentes = emptyList()
            return removidos
        }

        /** Remove grupos sem aba e anota para o onRemoved. */
        fun podarGruposVazios(): List<GrupoInfo> {
            val vivos = abas.map { it.grupoId }.toSet()
            val mortos = grupos.filter { it.id !in vivos }
            if (mortos.isNotEmpty()) {
                grupos.removeAll(mortos.toSet())
                gruposRemovidosRecentes =
                    gruposRemovidosRecentes + mortos
            }
            return mortos
        }

        /**
         * chrome.tabs.move: move aba(s) para o indice pedido
         * (-1 = fim). Retorna (aba, de, para) de cada movida,
         * para o tabs.onMoved.
         */
        fun mover(
            idsAbas: List<Int>,
            novoIndice: Int,
        ): List<Triple<AbaInfo, Int, Int>> {
            val movidas = idsAbas.mapNotNull { get(it) }
            if (movidas.isEmpty()) return emptyList()
            // Por id: AbaInfo e data class mutavel, hash muda
            // ao reindexar e a chave sumiria do mapa.
            val de = movidas.associate { it.id to abas.indexOf(it) }
            abas.removeAll(movidas.toSet())
            val destino = if (novoIndice < 0) {
                abas.size
            } else {
                novoIndice.coerceIn(0, abas.size)
            }
            abas.addAll(destino, movidas)
            reindexar()
            return movidas.map {
                Triple(it, de[it.id] ?: -1, abas.indexOf(it))
            }.filter { it.second != it.third }
        }

        /** chrome.tabGroups.move: grupo inteiro para o indice. */
        fun moverGrupo(
            grupoId: Int,
            novoIndice: Int,
        ): Pair<GrupoInfo, Int>? {
            val grupo = grupos.firstOrNull { it.id == grupoId }
                ?: return null
            val doGrupo = abas.filter { it.grupoId == grupoId }
            if (doGrupo.isEmpty()) return null
            val de = abas.indexOf(doGrupo.first())
            mover(doGrupo.map { it.id }, novoIndice)
            return grupo to de
        }

        private fun reindexar() {
            abas.forEachIndexed { indice, aba -> aba.indice = indice }
        }
    }

    // ------------------------------------------- mensagens e portas

    enum class Contexto { FUNDO, CONTEUDO, PAINEL, POPUP, OPCOES }

    data class Remetente(
        val contexto: Contexto,
        val abaId: Int? = null,
        val url: String? = null,
    ) {
        fun paraMapa(idExtensao: String): Map<String, Any?> = mapOf(
            "id" to idExtensao,
            "tab" to abaId?.let { mapOf("id" to it) },
            "url" to url,
        )
    }

    /**
     * Roteamento de runtime.sendMessage / tabs.sendMessage /
     * portas. Regras do Chrome: sendMessage da extensao nao
     * entrega para content scripts (so tabs.sendMessage), nem
     * para o proprio remetente; resposta assincrona exige
     * retorno true no listener (modelado pelo hospedeiro).
     */
    object Mensagens {
        fun destinatariosRuntime(remetente: Contexto): Set<Contexto> =
            setOf(Contexto.FUNDO, Contexto.PAINEL, Contexto.POPUP, Contexto.OPCOES)
                .filter { it != remetente }.toSet()

        fun runtimeAlcancaConteudo(): Boolean = false

        /** Erro classico quando ninguem escuta. */
        const val ERRO_SEM_OUVINTE =
            "Could not establish connection. Receiving end does not exist."

        fun erroPortaFechada(): String =
            "Attempting to use a disconnected port object"
    }

    class Porta(val nome: String, val remetente: Remetente) {
        var aberta: Boolean = true
            private set
        private val fila = mutableListOf<Any?>()

        fun postar(mensagem: Any?): String? {
            if (!aberta) return Mensagens.erroPortaFechada()
            fila += mensagem
            return null
        }

        fun drenar(): List<Any?> {
            val copia = fila.toList()
            fila.clear()
            return copia
        }

        fun desconectar() {
            aberta = false
        }
    }

    // ------------------------------------------------- scripting

    /**
     * Validacao de chrome.scripting.executeScript: exige
     * permissao scripting + host permission da URL (ou
     * activeTab concedida). Retorna erro lastError ou null.
     */
    fun validarExecucaoScript(
        manifesto: Manifesto,
        urlAlvo: String,
        activeTabConcedida: Boolean,
    ): String? {
        if (!manifesto.temPermissao("scripting")) {
            return "The \"scripting\" permission is required."
        }
        if (!manifesto.podeAcessar(urlAlvo) && !activeTabConcedida) {
            return "Cannot access contents of url \"$urlAlvo\". " +
                "Extension manifest must request permission to access this host."
        }
        // Pagina de outra (ou da propria) extensao nunca e alvo
        // de scripting, mesmo com host <all_urls> (auditoria 5).
        if (ehUrlPaginaExtensao(urlAlvo)) {
            return "Cannot access contents of an extension page."
        }
        if (paginaRestrita(urlAlvo)) {
            return "The extensions gallery cannot be scripted."
        }
        val esquema = try {
            URI(urlAlvo).scheme?.lowercase()
        } catch (e: Exception) {
            null
        }
        if (esquema !in setOf("http", "https")) {
            return "Cannot access a chrome:// URL"
        }
        return null
    }

    // ------------------------------------------- debugger / CDP

    /**
     * Traducao chrome.debugger -> CDP cru do WebView.
     * chrome.debugger.sendCommand(alvo, metodo, params) vira
     * {"id":N,"method":metodo,"params":params} no socket
     * DevTools; eventos CDP viram onEvent(alvo, metodo, params).
     * Dominios que o Chrome expoe a extensoes (lista publica da
     * documentacao); fora dela, erro como no Chrome.
     */
    object Debugger {
        val DOMINIOS_PERMITIDOS = setOf(
            "Accessibility", "Animation", "Audits", "Browser",
            "CSS", "CacheStorage", "Cast", "DOM", "DOMDebugger",
            "DOMSnapshot", "DOMStorage", "Database", "Debugger",
            "DeviceOrientation", "Emulation", "Fetch",
            "HeadlessExperimental", "IO", "IndexedDB", "Input",
            "Inspector", "LayerTree", "Log", "Memory", "Network",
            "Overlay", "Page", "Performance", "PerformanceTimeline",
            "Profiler", "Runtime", "Schema", "Security",
            "ServiceWorker", "Storage", "SystemInfo", "Target",
            "Tethering", "Tracing", "WebAudio", "WebAuthn",
        )

        fun dominioDe(metodo: String): String =
            metodo.substringBefore('.')

        /**
         * Metodos destrutivos/fora da aba-alvo recusados mesmo
         * com depuracao ligada (auditoria 5): fechar/derrubar o
         * navegador, criar/fechar alvo (SSRF e aba fantasma),
         * apagar dados de origem, ler handle de IO e tracing
         * global nao fazem parte de automatizar a aba pedida.
         */
        val METODOS_BLOQUEADOS = setOf(
            "Browser.close", "Browser.crash", "Browser.crashGpuProcess",
            "Page.crash", "Target.createTarget",
            "Target.createBrowserContext", "Target.disposeBrowserContext",
            "Target.closeTarget", "Storage.clearDataForOrigin",
            "Storage.clearTrustTokens", "IO.read", "Tracing.start",
            "Memory.forciblyPurgeJavaScriptMemory",
            "HeapProfiler.collectGarbage",
        )

        fun metodoPermitido(metodo: String): Boolean =
            '.' in metodo && dominioDe(metodo) in DOMINIOS_PERMITIDOS &&
                metodo !in METODOS_BLOQUEADOS

        /**
         * URLs dentro de params CDP que precisam passar pelo
         * mesmo portao SSRF/DNS da navegacao (auditoria 5).
         */
        fun urlsParaConferir(
            metodo: String,
            params: Map<String, Any?>?,
        ): List<String> {
            if (params == null) return emptyList()
            val chave = when (metodo) {
                "Page.navigate", "Fetch.continueRequest",
                "Network.loadNetworkResource" -> "url"
                else -> return emptyList()
            }
            return listOfNotNull(params[chave] as? String)
        }

        /** Comando CDP pronto para o socket, ou erro. */
        fun montarComando(
            id: Int,
            metodo: String,
            params: Map<String, Any?>?,
        ): Pair<String?, String?> {
            if (!metodoPermitido(metodo)) {
                return null to
                    "Method \"$metodo\" is not available in the debugger API."
            }
            val comando = LinkedHashMap<String, Any?>()
            comando["id"] = id
            comando["method"] = metodo
            if (params != null) comando["params"] = params
            return Json.escrever(comando) to null
        }

        data class RespostaCdp(
            val id: Int?,
            val resultado: Any?,
            val erro: String?,
            val eventoMetodo: String?,
            val eventoParams: Any?,
        )

        fun lerMensagem(texto: String): RespostaCdp? {
            val mapa = try {
                Json.analisarObjeto(texto, 32 * 1024 * 1024)
            } catch (e: Json.ErroJson) {
                return null
            }
            val id = (mapa["id"] as? Number)?.toInt()
            val erroMapa = mapa["error"] as? Map<*, *>
            val erro = erroMapa?.get("message") as? String
            val metodo = mapa["method"] as? String
            return RespostaCdp(
                id = id,
                resultado = mapa["result"],
                erro = erro,
                eventoMetodo = if (id == null) metodo else null,
                eventoParams = if (id == null) mapa["params"] else null,
            )
        }

        /**
         * Casa alvo do /json do DevTools com a aba pedida.
         * Ambiguidade (duas abas mesma URL) e declarada, nao
         * chutada: retorna null e o hospedeiro reporta.
         */
        fun escolherAlvo(
            alvos: List<Map<String, Any?>>,
            urlAba: String,
            tituloAba: String,
        ): Map<String, Any?>? {
            val paginas = alvos.filter { it["type"] == "page" }
            val porUrl = paginas.filter { it["url"] == urlAba }
            if (porUrl.size == 1) return porUrl[0]
            if (porUrl.isEmpty()) return null
            val porTitulo = porUrl.filter { it["title"] == tituloAba }
            return if (porTitulo.size == 1) porTitulo[0] else null
        }

        // ---- incremento 3: CDP confiavel ----

        /**
         * Alvo pelo marcador temporario de titulo: o hospedeiro
         * poe um titulo unico na aba pedida (via JS, restaurado
         * depois) e o /json mostra qual alvo e ela, mesmo com
         * duas abas na mesma URL e mesmo titulo. Sem marcador
         * unico, null (nunca chuta).
         */
        fun escolherAlvoPorMarcador(
            alvos: List<Map<String, Any?>>,
            marcador: String,
        ): Map<String, Any?>? {
            if (marcador.isBlank()) return null
            val achados = alvos.filter {
                it["type"] == "page" && it["title"] == marcador
            }
            return if (achados.size == 1) achados[0] else null
        }

        /** Alvo pelo id do /json (debugger com targetId). */
        fun escolherAlvoPorId(
            alvos: List<Map<String, Any?>>,
            targetId: String,
        ): Map<String, Any?>? {
            if (targetId.isBlank() || targetId.length > 200) return null
            // So pagina comum: fundo/painel de extensao e
            // service worker nunca sao alvo de attach.
            return alvos.firstOrNull {
                it["id"] == targetId && it["type"] == "page" &&
                    !ehUrlPaginaExtensao(it["url"] as? String ?: "")
            }
        }

        /** requiredVersion do attach: "1.3" e afins; lixo recusa. */
        fun versaoDebuggerValida(versao: String?): Boolean {
            if (versao == null) return true // Chrome exige; alvo manda
            val partes = versao.split('.')
            if (partes.size !in 1..2) return false
            val maior = partes[0].toIntOrNull() ?: return false
            val menor = if (partes.size == 2) {
                partes[1].toIntOrNull() ?: return false
            } else {
                0
            }
            return maior in 0..2 && menor in 0..99
        }

        /** Prazo por metodo: entrada responde rapido ou falha. */
        fun prazoCdpMs(metodo: String): Long = when {
            metodo.startsWith("Input.") -> 10_000
            metodo == "Page.captureScreenshot" -> 30_000
            metodo == "Page.navigate" -> 15_000
            metodo == "Runtime.evaluate" -> 30_000
            metodo.endsWith(".enable") || metodo.endsWith(".disable") ->
                10_000
            else -> 30_000
        }

        /** Teto de comandos pendentes por sessao (anti-rajada). */
        const val MAX_PENDENTES_CDP = 200
        /** Teto do JSON de params de um comando. */
        const val MAX_PARAMS_CDP_BYTES = 8 * 1024 * 1024
        /** Teto de texto de Input.insertText de uma vez. */
        const val MAX_TEXTO_INSERIR = 100_000

        private fun numeroFinito(valor: Any?): Double? =
            (valor as? Number)?.toDouble()
                ?.takeIf { !it.isNaN() && !it.isInfinite() }

        /**
         * Valida e normaliza params dos metodos que a automacao
         * usa. Retorna (params prontos, null) ou (null, erro
         * lastError). Metodo fora da lista conhecida passa com
         * os params como vieram (dominio ja conferido), exceto
         * teto de tamanho. Normalizar = preencher o que o
         * Chromium preencheria (clickCount, buttons, tecla) para
         * a pagina enxergar gesto de PC completo.
         */
        fun prepararParamsCdp(
            metodo: String,
            params: Map<String, Any?>?,
        ): Pair<Map<String, Any?>?, String?> {
            val entrada = params ?: emptyMap()
            if (Json.escrever(entrada).length > MAX_PARAMS_CDP_BYTES) {
                return null to "CDP params too large: $metodo"
            }
            val saida = LinkedHashMap(entrada)
            when (metodo) {
                "Input.dispatchMouseEvent" -> {
                    val tipo = entrada["type"] as? String
                        ?: return null to
                            "Input.dispatchMouseEvent: type obrigatorio"
                    if (tipo !in TIPOS_MOUSE_CDP) {
                        return null to
                            "Input.dispatchMouseEvent: type invalido: $tipo"
                    }
                    for (eixo in listOf("x", "y")) {
                        val v = numeroFinito(entrada[eixo])
                            ?: return null to
                                "Input.dispatchMouseEvent: $eixo invalido"
                        if (v < -10_000 || v > 100_000) {
                            return null to
                                "Input.dispatchMouseEvent: $eixo fora da pagina"
                        }
                    }
                    val botao = entrada["button"] as? String ?: "none"
                    if (botao !in BOTOES_MOUSE_CDP) {
                        return null to
                            "Input.dispatchMouseEvent: button invalido: $botao"
                    }
                    saida["button"] = botao
                    val cliques = (entrada["clickCount"] as? Number)
                        ?.toInt()
                    if (cliques != null && cliques !in 0..3) {
                        return null to
                            "Input.dispatchMouseEvent: clickCount invalido"
                    }
                    if (cliques == null) {
                        saida["clickCount"] = when (tipo) {
                            "mousePressed", "mouseReleased" -> 1
                            else -> 0
                        }
                    }
                    // buttons: bitmask do gesto (left1 right2 middle4
                    // back8 forward16), como o Chromium manda.
                    if (entrada["buttons"] == null) {
                        saida["buttons"] = when {
                            tipo == "mouseReleased" -> 0
                            botao == "left" -> 1
                            botao == "right" -> 2
                            botao == "middle" -> 4
                            botao == "back" -> 8
                            botao == "forward" -> 16
                            else -> 0
                        }
                    }
                    if (entrada["pointerType"] == null) {
                        saida["pointerType"] = "mouse"
                    }
                    if (tipo == "mouseWheel") {
                        for (delta in listOf("deltaX", "deltaY")) {
                            val v = numeroFinito(entrada[delta]) ?: 0.0
                            if (v < -100_000 || v > 100_000) {
                                return null to
                                    "Input.dispatchMouseEvent: $delta invalido"
                            }
                            saida[delta] = v
                        }
                    }
                    validarModificadores(entrada)?.let {
                        return null to it
                    }
                }
                "Input.dispatchKeyEvent" -> {
                    val tipo = entrada["type"] as? String
                        ?: return null to
                            "Input.dispatchKeyEvent: type obrigatorio"
                    if (tipo !in TIPOS_TECLA_CDP) {
                        return null to
                            "Input.dispatchKeyEvent: type invalido: $tipo"
                    }
                    validarModificadores(entrada)?.let {
                        return null to it
                    }
                    val tecla = entrada["key"] as? String
                    val codigo = entrada["code"] as? String
                    val texto = entrada["text"] as? String
                    if (tecla == null && codigo == null &&
                        texto == null &&
                        entrada["windowsVirtualKeyCode"] == null
                    ) {
                        return null to
                            "Input.dispatchKeyEvent: key/code/text obrigatorio"
                    }
                    if (texto != null && texto.length > 1_000) {
                        return null to
                            "Input.dispatchKeyEvent: text grande demais"
                    }
                    // Completa key/code/VK a partir do que veio,
                    // para atalho e campo enxergarem tecla de PC.
                    val info = infoTecla(tecla, codigo)
                    if (info != null) {
                        if (tecla == null) saida["key"] = info.key
                        if (codigo == null) saida["code"] = info.code
                        if (entrada["windowsVirtualKeyCode"] == null) {
                            saida["windowsVirtualKeyCode"] =
                                info.virtualKeyCode
                        }
                        if (entrada["nativeVirtualKeyCode"] == null) {
                            saida["nativeVirtualKeyCode"] =
                                info.virtualKeyCode
                        }
                    }
                    val vk = (saida["windowsVirtualKeyCode"] as? Number)
                        ?.toInt()
                    if (vk != null && vk !in 0..255) {
                        return null to
                            "Input.dispatchKeyEvent: virtualKeyCode invalido"
                    }
                    if (tipo == "char" && texto == null && tecla != null &&
                        tecla.length == 1
                    ) {
                        saida["text"] = tecla
                        saida["unmodifiedText"] = tecla
                    }
                    if (texto != null &&
                        entrada["unmodifiedText"] == null
                    ) {
                        saida["unmodifiedText"] = texto
                    }
                }
                "Input.insertText" -> {
                    val texto = entrada["text"] as? String
                        ?: return null to "Input.insertText: text obrigatorio"
                    if (texto.length > MAX_TEXTO_INSERIR) {
                        return null to "Input.insertText: text grande demais"
                    }
                }
                "Page.captureScreenshot" -> {
                    val formato = entrada["format"] as? String ?: "png"
                    if (formato !in setOf("png", "jpeg", "webp")) {
                        return null to
                            "Page.captureScreenshot: format invalido: $formato"
                    }
                    saida["format"] = formato
                    val qualidade = (entrada["quality"] as? Number)
                        ?.toInt()
                    if (qualidade != null && qualidade !in 0..100) {
                        return null to
                            "Page.captureScreenshot: quality invalida"
                    }
                    val clip = entrada["clip"] as? Map<*, *>
                    if (clip != null) {
                        for (campo in listOf("x", "y", "width", "height")) {
                            val v = numeroFinito(clip[campo])
                                ?: return null to
                                    "Page.captureScreenshot: clip.$campo invalido"
                            if (v < 0 || v > 100_000) {
                                return null to
                                    "Page.captureScreenshot: clip fora da pagina"
                            }
                        }
                    }
                }
                "Page.navigate" -> {
                    val url = entrada["url"] as? String
                        ?: return null to "Page.navigate: url obrigatoria"
                    val esquema = try {
                        URI(url).scheme?.lowercase()
                    } catch (e: Exception) {
                        null
                    }
                    // CDP nao vira atalho para file:/javascript:/
                    // rede interna: mesmo portao da navegacao manual
                    // (o hospedeiro confere DNS/SSRF em cima disto).
                    if (esquema !in setOf("http", "https") &&
                        url != "about:blank"
                    ) {
                        return null to
                            "Page.navigate: esquema nao permitido"
                    }
                }
                "Runtime.evaluate", "Runtime.callFunctionOn" -> {
                    val expressao = (entrada["expression"] as? String)
                        ?: (entrada["functionDeclaration"] as? String)
                    if (expressao == null) {
                        return null to "$metodo: expression obrigatoria"
                    }
                    if (expressao.length > 1_000_000) {
                        return null to "$metodo: expression grande demais"
                    }
                }
                "Emulation.setDeviceMetricsOverride" -> {
                    for (campo in listOf("width", "height")) {
                        val v = (entrada[campo] as? Number)?.toInt()
                        if (v != null && v !in 0..10_000) {
                            return null to
                                "Emulation.setDeviceMetricsOverride: $campo invalido"
                        }
                    }
                    val escala = numeroFinito(entrada["deviceScaleFactor"])
                    if (escala != null && (escala <= 0 || escala > 10)) {
                        return null to
                            "Emulation.setDeviceMetricsOverride: escala invalida"
                    }
                }
                "Emulation.setUserAgentOverride" -> {
                    val ua = entrada["userAgent"] as? String
                    if (ua != null && ua.length > 1_000) {
                        return null to
                            "Emulation.setUserAgentOverride: userAgent grande demais"
                    }
                }
            }
            return saida to null
        }

        private fun validarModificadores(
            entrada: Map<String, Any?>,
        ): String? {
            val mascara = (entrada["modifiers"] as? Number)?.toInt()
                ?: return null
            return if (mascara in 0..15) {
                null
            } else {
                "modifiers invalido: $mascara (Alt1 Ctrl2 Meta4 Shift8)"
            }
        }

        val TIPOS_MOUSE_CDP = setOf(
            "mouseMoved", "mousePressed", "mouseReleased", "mouseWheel",
        )
        val BOTOES_MOUSE_CDP = setOf(
            "none", "left", "middle", "right", "back", "forward",
        )
        val TIPOS_TECLA_CDP = setOf("keyDown", "keyUp", "rawKeyDown", "char")

        /** Dominios cujo enable e repetido apos reconexao do socket. */
        fun ehComandoEnable(metodo: String): Boolean =
            metodo.endsWith(".enable") ||
                metodo == "Target.setAutoAttach" ||
                metodo == "Page.setLifecycleEventsEnabled"

        /**
         * Registro puro de comandos pendentes: prazo, resposta
         * unica (duplicada/tardia ignorada), fechamento responde
         * todos uma vez so. O hospedeiro pluga socket e relogio.
         */
        class RegistroComandos {
            private data class Pendente(
                val metodo: String,
                val prazoMs: Long,
            )

            private val pendentes = LinkedHashMap<Int, Pendente>()
            private var proximoId = 1

            @Synchronized
            fun registrar(metodo: String, agoraMs: Long): Int? {
                if (pendentes.size >= MAX_PENDENTES_CDP) return null
                val id = proximoId++
                pendentes[id] = Pendente(
                    metodo, agoraMs + prazoCdpMs(metodo),
                )
                return id
            }

            /** True se era pendente (resposta vale); duplicada, false. */
            @Synchronized
            fun responder(id: Int): Boolean =
                pendentes.remove(id) != null

            @Synchronized
            fun metodoDe(id: Int): String? = pendentes[id]?.metodo

            /** Ids vencidos ate agora (removidos do registro). */
            @Synchronized
            fun vencidos(agoraMs: Long): List<Pair<Int, String>> {
                val vencidos = pendentes.entries
                    .filter { it.value.prazoMs <= agoraMs }
                    .map { it.key to it.value.metodo }
                vencidos.forEach { pendentes.remove(it.first) }
                return vencidos
            }

            @Synchronized
            fun fecharTodos(): List<Pair<Int, String>> {
                val todos = pendentes.entries
                    .map { it.key to it.value.metodo }
                pendentes.clear()
                return todos
            }

            @Synchronized
            fun quantidade(): Int = pendentes.size
        }

        /**
         * Politica de reconexao do socket CDP: poucas tentativas
         * com espera crescente; desistiu = onDetach honesto.
         */
        object Reconexao {
            const val MAX_TENTATIVAS = 3
            fun esperaMs(tentativa: Int): Long = when (tentativa) {
                1 -> 250
                2 -> 750
                else -> 2_000
            }
            fun deveTentar(
                tentativa: Int,
                depuracaoLigada: Boolean,
                fechamentoPedido: Boolean,
            ): Boolean =
                depuracaoLigada && !fechamentoPedido &&
                    tentativa in 1..MAX_TENTATIVAS
        }

        /**
         * Teto de eventos CDP por segundo entregues a extensao:
         * Network em pagina pesada nao inunda a ponte. Excedente
         * e contado (diagnostico), nao enfileirado sem fim.
         */
        class LimitadorEventos(private val tetoPorSegundo: Int = 500) {
            private var janelaMs = 0L
            private var contagem = 0
            var descartados: Long = 0
                private set

            @Synchronized
            fun permitir(agoraMs: Long): Boolean {
                if (agoraMs - janelaMs >= 1_000) {
                    janelaMs = agoraMs
                    contagem = 0
                }
                if (contagem >= tetoPorSegundo) {
                    descartados++
                    return false
                }
                contagem++
                return true
            }
        }
    }

    // ------------------------------------------ teclas de PC

    data class InfoTecla(
        val key: String,
        val code: String,
        val virtualKeyCode: Int,
    )

    /**
     * Tabela tecla de PC (KeyboardEvent.key/code + VK do
     * Windows, que e o que o CDP espera). Letras e digitos sao
     * gerados; o resto e tabela. E o que faz Ctrl+T, Enter,
     * setas e F5 chegarem a pagina como num PC.
     */
    fun infoTecla(key: String?, code: String?): InfoTecla? {
        if (key != null) {
            TECLAS_POR_KEY[key]?.let { return it }
            if (key.length == 1) {
                val c = key[0]
                when {
                    c in 'a'..'z' || c in 'A'..'Z' -> return InfoTecla(
                        key, "Key" + c.uppercaseChar(),
                        c.uppercaseChar().code,
                    )
                    c in '0'..'9' -> return InfoTecla(
                        key, "Digit$c", c.code,
                    )
                    c == ' ' -> return InfoTecla(" ", "Space", 32)
                }
            }
        }
        if (code != null) {
            TECLAS_POR_CODE[code]?.let { return it }
            if (code.length == 4 && code.startsWith("Key")) {
                val c = code[3]
                if (c in 'A'..'Z') {
                    return InfoTecla(
                        c.lowercaseChar().toString(), code, c.code,
                    )
                }
            }
            if (code.length == 6 && code.startsWith("Digit")) {
                val c = code[5]
                if (c in '0'..'9') {
                    return InfoTecla(c.toString(), code, c.code)
                }
            }
            if (code.startsWith("F")) {
                val n = code.drop(1).toIntOrNull()
                if (n != null && n in 1..12) {
                    return InfoTecla("F$n", code, 111 + n)
                }
            }
        }
        return null
    }

    private val TECLAS_POR_KEY: Map<String, InfoTecla> = listOf(
        InfoTecla("Enter", "Enter", 13),
        InfoTecla("Tab", "Tab", 9),
        InfoTecla("Escape", "Escape", 27),
        InfoTecla("Backspace", "Backspace", 8),
        InfoTecla("Delete", "Delete", 46),
        InfoTecla("Insert", "Insert", 45),
        InfoTecla("Home", "Home", 36),
        InfoTecla("End", "End", 35),
        InfoTecla("PageUp", "PageUp", 33),
        InfoTecla("PageDown", "PageDown", 34),
        InfoTecla("ArrowLeft", "ArrowLeft", 37),
        InfoTecla("ArrowUp", "ArrowUp", 38),
        InfoTecla("ArrowRight", "ArrowRight", 39),
        InfoTecla("ArrowDown", "ArrowDown", 40),
        InfoTecla("Shift", "ShiftLeft", 16),
        InfoTecla("Control", "ControlLeft", 17),
        InfoTecla("Alt", "AltLeft", 18),
        InfoTecla("Meta", "MetaLeft", 91),
        InfoTecla("CapsLock", "CapsLock", 20),
        InfoTecla("NumLock", "NumLock", 144),
        InfoTecla("ScrollLock", "ScrollLock", 145),
        InfoTecla("Pause", "Pause", 19),
        InfoTecla("ContextMenu", "ContextMenu", 93),
        InfoTecla(" ", "Space", 32),
        InfoTecla("-", "Minus", 189),
        InfoTecla("=", "Equal", 187),
        InfoTecla("[", "BracketLeft", 219),
        InfoTecla("]", "BracketRight", 221),
        InfoTecla("\\", "Backslash", 220),
        InfoTecla(";", "Semicolon", 186),
        InfoTecla("'", "Quote", 222),
        InfoTecla("`", "Backquote", 192),
        InfoTecla(",", "Comma", 188),
        InfoTecla(".", "Period", 190),
        InfoTecla("/", "Slash", 191),
        InfoTecla("+", "Equal", 187),
        InfoTecla("_", "Minus", 189),
    ).associateBy { it.key } + (1..12).associate {
        "F$it" to InfoTecla("F$it", "F$it", 111 + it)
    }

    private val TECLAS_POR_CODE: Map<String, InfoTecla> =
        TECLAS_POR_KEY.values.associateBy { it.code } + mapOf(
            "ShiftRight" to InfoTecla("Shift", "ShiftRight", 16),
            "ControlRight" to InfoTecla("Control", "ControlRight", 17),
            "AltRight" to InfoTecla("Alt", "AltRight", 18),
            "MetaRight" to InfoTecla("Meta", "MetaRight", 92),
            "NumpadEnter" to InfoTecla("Enter", "NumpadEnter", 13),
            "Space" to InfoTecla(" ", "Space", 32),
            "Shift" to InfoTecla("Shift", "ShiftLeft", 16),
            "Control" to InfoTecla("Control", "ControlLeft", 17),
            "Alt" to InfoTecla("Alt", "AltLeft", 18),
            "Meta" to InfoTecla("Meta", "MetaLeft", 91),
        )

    /** Mascara CDP a partir de nomes (Alt1 Ctrl2 Meta4 Shift8). */
    fun mascaraModificadores(nomes: Set<String>): Int {
        var mascara = 0
        val minusculos = nomes.map { it.lowercase() }.toSet()
        if ("alt" in minusculos) mascara += 1
        if ("ctrl" in minusculos || "control" in minusculos) mascara += 2
        if ("meta" in minusculos || "command" in minusculos) mascara += 4
        if ("shift" in minusculos) mascara += 8
        return mascara
    }

    /** Nomes a partir da mascara CDP. */
    fun nomesModificadores(mascara: Int): Set<String> {
        val nomes = mutableSetOf<String>()
        if (mascara and 1 != 0) nomes += "alt"
        if (mascara and 2 != 0) nomes += "ctrl"
        if (mascara and 4 != 0) nomes += "meta"
        if (mascara and 8 != 0) nomes += "shift"
        return nomes
    }

    // ------------------------------------- mouse/teclado de PC

    /**
     * Comportamento de PC comum pedido pelo Sandro: mouse com
     * hover, clique direito, roda, teclado com atalhos. Modelo
     * puro do gesto que o hospedeiro despacha no WebView (ou
     * via CDP Input, quando o debugger estiver ligado).
     */
    enum class BotaoMouse { ESQUERDO, MEIO, DIREITO }
    enum class TipoEventoMouse {
        MOVER, PRESSIONAR, SOLTAR, CLIQUE, DUPLO_CLIQUE, RODA,
    }

    data class EventoMouse(
        val tipo: TipoEventoMouse,
        val x: Double, // 0..1000 relativo a area da pagina
        val y: Double,
        val botao: BotaoMouse = BotaoMouse.ESQUERDO,
        val deltaY: Double = 0.0,
        val modificadores: Set<String> = emptySet(),
    ) {
        fun dentroDaPagina(): Boolean = x in 0.0..1000.0 && y in 0.0..1000.0

        /** Nome do evento CDP Input.dispatchMouseEvent. */
        fun tipoCdp(): String = when (tipo) {
            TipoEventoMouse.MOVER -> "mouseMoved"
            TipoEventoMouse.PRESSIONAR -> "mousePressed"
            TipoEventoMouse.SOLTAR -> "mouseReleased"
            TipoEventoMouse.CLIQUE -> "mousePressed"
            TipoEventoMouse.DUPLO_CLIQUE -> "mousePressed"
            TipoEventoMouse.RODA -> "mouseWheel"
        }

        fun cliquesCdp(): Int = when (tipo) {
            TipoEventoMouse.DUPLO_CLIQUE -> 2
            TipoEventoMouse.MOVER, TipoEventoMouse.RODA -> 0
            else -> 1
        }

        fun botaoCdp(): String = when (botao) {
            BotaoMouse.ESQUERDO -> "left"
            BotaoMouse.MEIO -> "middle"
            BotaoMouse.DIREITO -> "right"
        }

        /** Mascara de modificadores do CDP: Alt1 Ctrl2 Meta4 Shift8. */
        fun modificadoresCdp(): Int {
            var mascara = 0
            if ("alt" in modificadores) mascara += 1
            if ("ctrl" in modificadores || "control" in modificadores) mascara += 2
            if ("meta" in modificadores || "command" in modificadores) mascara += 4
            if ("shift" in modificadores) mascara += 8
            return mascara
        }
    }

    /** Atalhos de navegador de PC -> acao do hospedeiro. */
    fun acaoAtalho(tecla: String, modificadores: Set<String>): String? {
        val ctrl = "ctrl" in modificadores || "control" in modificadores ||
            "meta" in modificadores || "command" in modificadores
        val shift = "shift" in modificadores
        val alt = "alt" in modificadores
        val t = tecla.lowercase()
        return when {
            // Shift primeiro: Ctrl+Shift+T reabre, nao abre nova
            // (a ordem antiga tornava reabrir_aba inalcancavel).
            ctrl && shift && t == "t" -> "reabrir_aba"
            ctrl && shift && t == "tab" -> "aba_anterior"
            ctrl && t == "t" -> "nova_aba"
            ctrl && t == "w" -> "fechar_aba"
            ctrl && t == "r" -> "recarregar"
            ctrl && t == "l" -> "foco_endereco"
            ctrl && t == "tab" -> "proxima_aba"
            ctrl && t == "pagedown" -> "proxima_aba"
            ctrl && t == "pageup" -> "aba_anterior"
            ctrl && t in setOf("1", "2", "3", "4", "5", "6", "7", "8", "9") ->
                "aba_$t"
            ctrl && (t == "+" || t == "=") -> "zoom_mais"
            ctrl && t == "-" -> "zoom_menos"
            ctrl && t == "0" -> "zoom_padrao"
            alt && t == "arrowleft" -> "voltar"
            alt && t == "arrowright" -> "avancar"
            t == "f5" -> "recarregar"
            t == "f12" -> "ferramentas_desenvolvedor"
            t == "escape" -> "cancelar"
            t == "browserback" -> "voltar"
            t == "browserforward" -> "avancar"
            else -> null
        }
    }

    // ------------------------- mouse fisico (Android -> PC)

    /**
     * Traducao pura dos eventos de mouse fisico do Android
     * (constantes de MotionEvent, passadas como Int para a
     * logica nao depender do Android): hover, roda, botoes
     * primario/secundario/meio/voltar/avancar.
     */
    object MouseFisico {
        // MotionEvent.ACTION_*
        const val ACAO_HOVER_MOVER = 7
        const val ACAO_HOVER_ENTRAR = 9
        const val ACAO_HOVER_SAIR = 10
        const val ACAO_ROLAR = 8
        const val ACAO_BOTAO_PRESSIONAR = 11
        const val ACAO_BOTAO_Soltar = 12
        // MotionEvent.BUTTON_*
        const val BOTAO_PRIMARIO = 1
        const val BOTAO_SECUNDARIO = 2
        const val BOTAO_MEIO = 4
        const val BOTAO_VOLTAR = 8
        const val BOTAO_AVANCAR = 16

        enum class Gesto {
            HOVER, MENU_CONTEXTO, CLIQUE_MEIO, VOLTAR, AVANCAR,
            RODA, IGNORAR,
        }

        fun gesto(acao: Int, botaoAcao: Int): Gesto = when (acao) {
            ACAO_HOVER_MOVER, ACAO_HOVER_ENTRAR -> Gesto.HOVER
            ACAO_ROLAR -> Gesto.RODA
            ACAO_BOTAO_PRESSIONAR -> when (botaoAcao) {
                BOTAO_SECUNDARIO -> Gesto.MENU_CONTEXTO
                BOTAO_MEIO -> Gesto.CLIQUE_MEIO
                BOTAO_VOLTAR -> Gesto.VOLTAR
                BOTAO_AVANCAR -> Gesto.AVANCAR
                else -> Gesto.IGNORAR
            }
            else -> Gesto.IGNORAR
        }

        /**
         * Roda: AXIS_VSCROLL do Android (positivo = roda para
         * cima) vira deltaY de PC/JS (positivo = para baixo),
         * em linhas de 100 como o Chromium. Sinal so o aparelho
         * com mouse confirma; a conversao esta isolada aqui.
         */
        fun deltaYDaRoda(eixoVScroll: Float): Double =
            -eixoVScroll.toDouble() * 100.0

        fun botaoMouse(botaoAcao: Int): BotaoMouse? = when (botaoAcao) {
            BOTAO_PRIMARIO -> BotaoMouse.ESQUERDO
            BOTAO_SECUNDARIO -> BotaoMouse.DIREITO
            BOTAO_MEIO -> BotaoMouse.MEIO
            else -> null
        }

        /**
         * Tooltip de PC: so mostra title nao vazio, curto, apos
         * hover parado; texto da pagina nao vira UI sem teto.
         */
        fun tituloTooltip(bruto: String?): String? =
            bruto?.trim()?.takeIf { it.isNotEmpty() }?.take(200)
    }

    // ------------------------- teclado fisico (Android -> PC)

    /**
     * KeyEvent do Android (keyCode Int) -> tecla de PC +
     * modificadores a partir do metaState. So o subconjunto de
     * teclado fisico comum; o resto cai no caractere Unicode
     * que o proprio Android entrega.
     */
    object TecladoFisico {
        // KeyEvent.META_*_ON
        const val META_SHIFT = 0x01
        const val META_ALT = 0x02
        const val META_CTRL = 0x1000
        const val META_META = 0x10000

        fun modificadores(metaState: Int): Set<String> {
            val nomes = mutableSetOf<String>()
            if (metaState and META_SHIFT != 0 ||
                metaState and 0x40 != 0 || metaState and 0x80 != 0
            ) {
                nomes += "shift"
            }
            if (metaState and META_ALT != 0 ||
                metaState and 0x10 != 0 || metaState and 0x20 != 0
            ) {
                nomes += "alt"
            }
            if (metaState and META_CTRL != 0 ||
                metaState and 0x2000 != 0 || metaState and 0x4000 != 0
            ) {
                nomes += "ctrl"
            }
            if (metaState and META_META != 0 ||
                metaState and 0x20000 != 0 || metaState and 0x40000 != 0
            ) {
                nomes += "meta"
            }
            return nomes
        }

        // KeyEvent.KEYCODE_* -> key de PC
        private val POR_KEYCODE: Map<Int, String> = buildMap {
            // KEYCODE_A..Z = 29..54
            for (i in 0..25) {
                put(29 + i, ('a' + i).toString())
            }
            // KEYCODE_0..9 = 7..16
            for (i in 0..9) put(7 + i, i.toString())
            put(66, "Enter") // ENTER
            put(160, "Enter") // NUMPAD_ENTER
            put(61, "Tab")
            put(111, "Escape")
            put(67, "Backspace")
            put(112, "Delete") // FORWARD_DEL
            put(124, "Insert")
            put(122, "Home") // MOVE_HOME
            put(123, "End") // MOVE_END
            put(92, "PageUp")
            put(93, "PageDown")
            put(21, "ArrowLeft")
            put(19, "ArrowUp")
            put(22, "ArrowRight")
            put(20, "ArrowDown")
            put(62, " ")
            put(69, "-")
            put(70, "=")
            put(71, "[")
            put(72, "]")
            put(73, "\\")
            put(74, ";")
            put(75, "'")
            put(68, "`")
            put(55, ",")
            put(56, ".")
            put(76, "/")
            put(157, "+") // NUMPAD_ADD
            put(59, "Shift") // SHIFT_LEFT
            put(60, "Shift")
            put(113, "Control") // CTRL_LEFT
            put(114, "Control")
            put(57, "Alt") // ALT_LEFT
            put(58, "Alt")
            put(117, "Meta") // META_LEFT
            put(118, "Meta")
            put(115, "CapsLock")
            put(4, "BrowserBack") // BACK
            // KEYCODE_F1..F12 = 131..142
            for (i in 1..12) put(130 + i, "F$i")
        }

        fun tecla(keyCode: Int, unicodeChar: Int): String? =
            POR_KEYCODE[keyCode]
                ?: unicodeChar.takeIf { it > 0 }?.toChar()?.toString()

        /** Acao de navegador para a tecla fisica, ou null. */
        fun acao(
            keyCode: Int,
            metaState: Int,
            unicodeChar: Int,
        ): String? {
            val tecla = tecla(keyCode, unicodeChar) ?: return null
            return acaoAtalho(tecla, modificadores(metaState))
        }
    }

    // ------------------------- menus de contexto

    /**
     * contextMenus de verdade: itens registrados pela extensao,
     * filtrados pelo contexto do clique (pagina/link/imagem/
     * selecao/editavel), arvore pai/filho achatada para a UI e
     * OnClickData no formato do Chrome.
     */
    object MenusContexto {
        val CONTEXTOS_VALIDOS = setOf(
            "all", "page", "frame", "selection", "link", "editable",
            "image", "video", "audio", "launcher", "browser_action",
            "page_action", "action", "tab",
        )
        val TIPOS_VALIDOS = setOf(
            "normal", "checkbox", "radio", "separator",
        )

        data class ContextoClique(
            val urlPagina: String,
            val urlLink: String? = null,
            val urlMidia: String? = null,
            val tipoMidia: String? = null, // image|video|audio
            val textoSelecao: String? = null,
            val editavel: Boolean = false,
            val idAba: Int = -1,
        ) {
            fun contextosPresentes(): Set<String> {
                val presentes = mutableSetOf("all", "page", "frame")
                if (urlLink != null) presentes += "link"
                if (tipoMidia != null) presentes += tipoMidia
                if (!textoSelecao.isNullOrEmpty()) {
                    presentes += "selection"
                }
                if (editavel) presentes += "editable"
                return presentes
            }
        }

        /** Erro de criacao (lastError) ou null; id duplicado erra. */
        fun validarCriacao(
            propriedades: Map<String, Any?>,
            idsExistentes: Set<String>,
        ): String? {
            val id = propriedades["id"] as? String
            if (id != null && id in idsExistentes) {
                return "Cannot create item with duplicate id $id"
            }
            val tipo = propriedades["type"] as? String ?: "normal"
            if (tipo !in TIPOS_VALIDOS) {
                return "Invalid type: $tipo"
            }
            if (tipo != "separator" &&
                (propriedades["title"] as? String).isNullOrBlank()
            ) {
                return "Menu item title is required"
            }
            val contextos = (propriedades["contexts"] as? List<*>)
                ?.mapNotNull { it as? String }
            if (contextos != null) {
                val invalido = contextos.firstOrNull {
                    it !in CONTEXTOS_VALIDOS
                }
                if (invalido != null) {
                    return "Invalid context: $invalido"
                }
            }
            val pai = propriedades["parentId"] as? String
            if (pai != null && pai !in idsExistentes) {
                return "No menu item with id: $pai"
            }
            for (campo in listOf(
                "documentUrlPatterns", "targetUrlPatterns",
            )) {
                val padroes = (propriedades[campo] as? List<*>)
                    ?.mapNotNull { it as? String } ?: continue
                for (padrao in padroes) {
                    if (PadraoMatch.analisar(padrao) == null) {
                        return "Invalid $campo pattern: $padrao"
                    }
                }
            }
            return null
        }

        private fun casaPadroes(
            item: Map<String, Any?>,
            campo: String,
            url: String?,
        ): Boolean {
            val padroes = (item[campo] as? List<*>)
                ?.mapNotNull { it as? String } ?: return true
            if (padroes.isEmpty()) return true
            if (url == null) return false
            return padroes.any {
                PadraoMatch.analisar(it)?.casa(url) == true
            }
        }

        fun itemVisivel(
            item: Map<String, Any?>,
            contexto: ContextoClique,
        ): Boolean {
            if (item["visible"] == false) return false
            val contextos = (item["contexts"] as? List<*>)
                ?.mapNotNull { it as? String }
                ?.takeIf { it.isNotEmpty() }
                ?: listOf("page")
            if (contextos.none { it in contexto.contextosPresentes() }) {
                return false
            }
            if (!casaPadroes(
                    item, "documentUrlPatterns", contexto.urlPagina,
                )
            ) {
                return false
            }
            val alvo = contexto.urlLink ?: contexto.urlMidia
            if (!casaPadroes(item, "targetUrlPatterns", alvo)) {
                return false
            }
            return true
        }

        data class ItemMenu(
            val item: Map<String, Any?>,
            val profundidade: Int,
            val titulo: String,
        )

        /**
         * Arvore achatada na ordem de registro: pai visivel traz
         * filhos visiveis indentados; filho sem pai visivel nao
         * aparece solto (como no Chrome). %s vira a selecao.
         */
        fun montarMenu(
            itens: List<Map<String, Any?>>,
            contexto: ContextoClique,
        ): List<ItemMenu> {
            val visiveis = itens.filter { itemVisivel(it, contexto) }
            val porPai = visiveis.groupBy {
                it["parentId"] as? String
            }
            val resultado = mutableListOf<ItemMenu>()
            fun tituloDe(item: Map<String, Any?>): String {
                val bruto = item["title"] as? String ?: ""
                val selecao = contexto.textoSelecao
                    ?.take(50).orEmpty()
                return bruto.replace("%s", selecao).take(200)
            }
            fun descer(pai: String?, profundidade: Int) {
                if (profundidade > 5) return
                for (item in porPai[pai].orEmpty()) {
                    resultado += ItemMenu(
                        item, profundidade, tituloDe(item),
                    )
                    descer(item["id"] as? String, profundidade + 1)
                }
            }
            descer(null, 0)
            return resultado
        }

        /** OnClickData do chrome.contextMenus.onClicked. */
        fun infoClique(
            item: Map<String, Any?>,
            contexto: ContextoClique,
        ): Map<String, Any?> {
            val tipo = item["type"] as? String ?: "normal"
            val marcado = item["checked"] as? Boolean ?: false
            val info = LinkedHashMap<String, Any?>()
            info["menuItemId"] = item["id"]
            (item["parentId"] as? String)?.let {
                info["parentMenuItemId"] = it
            }
            contexto.tipoMidia?.let { info["mediaType"] = it }
            contexto.urlLink?.let { info["linkUrl"] = it }
            contexto.urlMidia?.let { info["srcUrl"] = it }
            info["pageUrl"] = contexto.urlPagina
            info["frameUrl"] = contexto.urlPagina
            info["frameId"] = 0
            contexto.textoSelecao?.takeIf { it.isNotEmpty() }?.let {
                info["selectionText"] = it.take(10_000)
            }
            info["editable"] = contexto.editavel
            if (tipo == "checkbox" || tipo == "radio") {
                info["wasChecked"] = marcado
                info["checked"] = !marcado
            }
            return info
        }
    }

    // ------------------------- webNavigation (SPA/erro)

    /**
     * Classifica a navegacao de uma aba a partir dos callbacks
     * do WebView: comecou/terminou sao carga de documento;
     * historico atualizado fora de carga e SPA (pushState) ou
     * fragmento. E o que alimenta onHistoryStateUpdated e
     * onReferenceFragmentUpdated, que faltavam.
     */
    class RastreadorNavegacao {
        private var urlAtual: String = ""
        private var carregandoDocumento = false

        fun comecou(url: String) {
            carregandoDocumento = true
            urlAtual = url
        }

        fun terminou(url: String) {
            carregandoDocumento = false
            urlAtual = url
        }

        /**
         * Eventos webNavigation para doUpdateVisitedHistory:
         * lista de nomes (sem prefixo) ou vazia. Recarregar e
         * carga de documento nao sao history-state.
         */
        fun historicoAtualizado(
            url: String,
            recarregando: Boolean,
        ): List<String> {
            val anterior = urlAtual
            urlAtual = url
            if (recarregando || carregandoDocumento) return emptyList()
            if (url == anterior || anterior.isEmpty()) {
                return emptyList()
            }
            return if (semFragmento(url) == semFragmento(anterior)) {
                listOf("onReferenceFragmentUpdated")
            } else {
                listOf("onHistoryStateUpdated")
            }
        }

        private fun semFragmento(url: String): String =
            url.substringBefore('#')

        fun urlConhecida(): String = urlAtual
    }

    /** Codigo de erro do WebView -> erro de rede estilo Chrome. */
    fun erroNavegacaoChrome(codigoAndroid: Int): String =
        when (codigoAndroid) {
            -2 -> "net::ERR_NAME_NOT_RESOLVED" // ERROR_HOST_LOOKUP
            -6 -> "net::ERR_CONNECTION_REFUSED" // ERROR_CONNECT
            -7 -> "net::ERR_CONNECTION_RESET" // ERROR_IO
            -8 -> "net::ERR_TIMED_OUT" // ERROR_TIMEOUT
            -11 -> "net::ERR_CERT_AUTHORITY_INVALID" // ERROR_FAILED_SSL_HANDSHAKE
            -12 -> "net::ERR_INVALID_URL" // ERROR_BAD_URL
            -1 -> "net::ERR_FAILED" // ERROR_UNKNOWN
            else -> "net::ERR_FAILED"
        }

    // ------------------------- janelas (chrome.windows basico)

    /**
     * Janela unica do hospedeiro: chrome.windows basico para a
     * extensao nao quebrar se usar. Criar janela abre aba;
     * tamanho/posicao pedidos sao guardados e devolvidos,
     * mesmo a tela sendo o celular inteiro.
     */
    data class JanelaInfo(
        val id: Int = 1,
        val tipo: String = "normal",
        val estado: String = "maximized",
        val focada: Boolean = true,
        val largura: Int? = null,
        val altura: Int? = null,
        val esquerda: Int? = null,
        val topo: Int? = null,
        val incognito: Boolean = false,
    ) {
        fun paraMapa(abas: List<Map<String, Any?>>? = null):
            Map<String, Any?> {
            val mapa = LinkedHashMap<String, Any?>()
            mapa["id"] = id
            mapa["type"] = tipo
            mapa["state"] = estado
            mapa["focused"] = focada
            mapa["incognito"] = incognito
            mapa["alwaysOnTop"] = false
            largura?.let { mapa["width"] = it }
            altura?.let { mapa["height"] = it }
            esquerda?.let { mapa["left"] = it }
            topo?.let { mapa["top"] = it }
            if (abas != null) mapa["tabs"] = abas
            return mapa
        }

        companion object {
            /** Valida pedido de windows.create/update. */
            fun dePedido(pedido: Map<String, Any?>): JanelaInfo {
                fun inteiro(campo: String, teto: Int): Int? =
                    (pedido[campo] as? Number)?.toInt()
                        ?.takeIf { it in 0..teto }
                val tipo = (pedido["type"] as? String)
                    ?.takeIf { it in setOf("normal", "popup", "panel") }
                    ?: "normal"
                return JanelaInfo(
                    tipo = tipo,
                    largura = inteiro("width", 10_000),
                    altura = inteiro("height", 10_000),
                    esquerda = inteiro("left", 10_000),
                    topo = inteiro("top", 10_000),
                )
            }
        }
    }

    // ------------------------------------- despacho de APIs

    enum class Suporte { TOTAL, PARCIAL, AUSENTE }

    data class ApiInfo(
        val api: String,
        val permissao: String?,
        val suporte: Suporte,
        val nota: String,
    )

    /**
     * Tabela honesta do hospedeiro neste incremento. TOTAL =
     * implementado; PARCIAL = funciona com limite declarado;
     * AUSENTE = responde lastError claro em vez de fingir.
     */
    val APIS: List<ApiInfo> = listOf(
        ApiInfo("runtime.sendMessage", null, Suporte.PARCIAL, "ponte entre contextos; sem ouvinte = lastError"),
        ApiInfo("runtime.connect", null, Suporte.PARCIAL, "portas nomeadas entre contextos"),
        ApiInfo("runtime.getURL", null, Suporte.PARCIAL, "origem https falsa, nao chrome-extension://"),
        ApiInfo("runtime.reload", null, Suporte.PARCIAL, "reinicia o fundo emulado"),
        ApiInfo("runtime.openOptionsPage", null, Suporte.PARCIAL, "abre no painel do hospedeiro"),
        ApiInfo("runtime.connectNative", "nativeMessaging", Suporte.PARCIAL, "sem host nativo no Android: porta fecha com erro, como Chrome sem host"),
        ApiInfo("runtime.sendNativeMessage", "nativeMessaging", Suporte.PARCIAL, "idem connectNative"),
        ApiInfo("tabs.query", "tabs", Suporte.PARCIAL, "filtros active/groupId/url/title"),
        ApiInfo("tabs.create", "tabs", Suporte.PARCIAL, "aba nova; URL validada como navegacao manual"),
        ApiInfo("tabs.remove", "tabs", Suporte.PARCIAL, "fecha aba(s); id inexistente = erro"),
        ApiInfo("tabs.update", "tabs", Suporte.PARCIAL, "url/active; URL validada"),
        ApiInfo("tabs.get", "tabs", Suporte.PARCIAL, ""),
        ApiInfo("tabs.getCurrent", "tabs", Suporte.PARCIAL, "so em content script"),
        ApiInfo("tabs.sendMessage", "tabs", Suporte.PARCIAL, "para content script da aba"),
        ApiInfo("tabs.connect", "tabs", Suporte.PARCIAL, "porta para content script"),
        ApiInfo("tabs.captureVisibleTab", "tabs", Suporte.PARCIAL, "so aba visivel, exige host permission dela"),
        ApiInfo("tabs.group", "tabGroups", Suporte.PARCIAL, "grupos modelados; onCreated/onRemoved disparam"),
        ApiInfo("tabs.ungroup", "tabGroups", Suporte.PARCIAL, ""),
        ApiInfo("tabs.move", "tabs", Suporte.PARCIAL, "reordena abas; onMoved dispara"),
        ApiInfo("tabs.reload", "tabs", Suporte.PARCIAL, ""),
        ApiInfo("tabs.goBack", "tabs", Suporte.PARCIAL, ""),
        ApiInfo("tabs.goForward", "tabs", Suporte.PARCIAL, ""),
        ApiInfo("tabGroups.query", "tabGroups", Suporte.PARCIAL, ""),
        ApiInfo("tabGroups.get", "tabGroups", Suporte.PARCIAL, ""),
        ApiInfo("tabGroups.update", "tabGroups", Suporte.PARCIAL, "titulo/cor/recolhido"),
        ApiInfo("tabGroups.move", "tabGroups", Suporte.PARCIAL, "move o grupo; onMoved dispara"),
        ApiInfo("scripting.executeScript", "scripting", Suporte.PARCIAL, "frame/mundo principal; erro e Promise voltam"),
        ApiInfo("scripting.insertCSS", "scripting", Suporte.PARCIAL, "frame principal, exige host"),
        ApiInfo("scripting.removeCSS", "scripting", Suporte.PARCIAL, "so CSS da propria extensao"),
        ApiInfo("storage.local.get", "storage", Suporte.PARCIAL, "persistente, cota 10 MB"),
        ApiInfo("storage.local.set", "storage", Suporte.PARCIAL, ""),
        ApiInfo("storage.local.remove", "storage", Suporte.PARCIAL, ""),
        ApiInfo("storage.local.clear", "storage", Suporte.PARCIAL, ""),
        ApiInfo("storage.local.getBytesInUse", "storage", Suporte.PARCIAL, ""),
        ApiInfo("storage.session.get", "storage", Suporte.PARCIAL, "memoria da sessao do app"),
        ApiInfo("storage.session.set", "storage", Suporte.PARCIAL, ""),
        ApiInfo("storage.session.remove", "storage", Suporte.PARCIAL, ""),
        ApiInfo("storage.session.clear", "storage", Suporte.PARCIAL, ""),
        ApiInfo("storage.session.getBytesInUse", "storage", Suporte.PARCIAL, ""),
        ApiInfo("storage.sync.get", "storage", Suporte.PARCIAL, "local com cotas sync, sem sincronizar aparelhos"),
        ApiInfo("storage.sync.set", "storage", Suporte.PARCIAL, ""),
        ApiInfo("storage.sync.remove", "storage", Suporte.PARCIAL, ""),
        ApiInfo("storage.sync.clear", "storage", Suporte.PARCIAL, ""),
        ApiInfo("storage.sync.getBytesInUse", "storage", Suporte.PARCIAL, ""),
        ApiInfo("alarms.create", "alarms", Suporte.PARCIAL, "minimo 30 s; persiste em arquivo; nao acorda app fechado"),
        ApiInfo("alarms.get", "alarms", Suporte.PARCIAL, ""),
        ApiInfo("alarms.getAll", "alarms", Suporte.PARCIAL, ""),
        ApiInfo("alarms.clear", "alarms", Suporte.PARCIAL, ""),
        ApiInfo("alarms.clearAll", "alarms", Suporte.PARCIAL, ""),
        ApiInfo("sidePanel.setOptions", "sidePanel", Suporte.PARCIAL, "guarda caminho do painel"),
        ApiInfo("sidePanel.getOptions", "sidePanel", Suporte.PARCIAL, ""),
        ApiInfo("sidePanel.open", "sidePanel", Suporte.PARCIAL, "painel nativo do hospedeiro"),
        ApiInfo("sidePanel.setPanelBehavior", "sidePanel", Suporte.PARCIAL, "guardado; painel e dialogo, nao lateral"),
        ApiInfo("sidePanel.getPanelBehavior", "sidePanel", Suporte.PARCIAL, ""),
        ApiInfo("action.setBadgeText", null, Suporte.PARCIAL, "selo guardado, exibicao pendente"),
        ApiInfo("action.setBadgeBackgroundColor", null, Suporte.PARCIAL, ""),
        ApiInfo("action.setTitle", null, Suporte.PARCIAL, ""),
        ApiInfo("action.setPopup", null, Suporte.PARCIAL, ""),
        ApiInfo("webNavigation.getFrame", "webNavigation", Suporte.PARCIAL, "frame principal"),
        ApiInfo("webNavigation.getAllFrames", "webNavigation", Suporte.PARCIAL, "frame principal"),
        ApiInfo("contextMenus.create", "contextMenus", Suporte.PARCIAL, "menu de clique direito/toque longo; onClicked dispara"),
        ApiInfo("contextMenus.update", "contextMenus", Suporte.PARCIAL, ""),
        ApiInfo("contextMenus.remove", "contextMenus", Suporte.PARCIAL, ""),
        ApiInfo("contextMenus.removeAll", "contextMenus", Suporte.PARCIAL, ""),
        ApiInfo("declarativeNetRequest.updateDynamicRules", "declarativeNetRequest", Suporte.PARCIAL, "block; redirect so frame principal; prioridade"),
        ApiInfo("declarativeNetRequest.getDynamicRules", "declarativeNetRequest", Suporte.PARCIAL, ""),
        ApiInfo("declarativeNetRequest.updateSessionRules", "declarativeNetRequest", Suporte.PARCIAL, "regras de sessao guardadas"),
        ApiInfo("declarativeNetRequest.getSessionRules", "declarativeNetRequest", Suporte.PARCIAL, ""),
        ApiInfo("management.getSelf", "management", Suporte.PARCIAL, "so a propria extensao"),
        ApiInfo("management.getAll", "management", Suporte.PARCIAL, "lista so as instaladas aqui"),
        ApiInfo("permissions.contains", null, Suporte.PARCIAL, ""),
        ApiInfo("permissions.getAll", null, Suporte.PARCIAL, ""),
        ApiInfo("permissions.request", null, Suporte.PARCIAL, "sem UI de concessao: nao concede nova"),
        ApiInfo("permissions.remove", null, Suporte.PARCIAL, ""),
        ApiInfo("debugger.attach", "debugger", Suporte.PARCIAL, "CDP do WebView, so com depuracao ligada por ele; tabId ou targetId; aba certa mesmo com URL repetida"),
        ApiInfo("debugger.detach", "debugger", Suporte.PARCIAL, "so o dono da sessao; onDetach com motivo"),
        ApiInfo("debugger.sendCommand", "debugger", Suporte.PARCIAL, "dominios publicos; params validados/normalizados; prazo por metodo; reconexao com replay de enable"),
        ApiInfo("debugger.getTargets", "debugger", Suporte.PARCIAL, "abas do hospedeiro com targetId conhecido"),
        ApiInfo("windows.getCurrent", null, Suporte.PARCIAL, "janela unica do hospedeiro"),
        ApiInfo("windows.getLastFocused", null, Suporte.PARCIAL, "janela unica"),
        ApiInfo("windows.getAll", null, Suporte.PARCIAL, "janela unica, com abas se pedido"),
        ApiInfo("windows.get", null, Suporte.PARCIAL, ""),
        ApiInfo("windows.create", null, Suporte.PARCIAL, "abre aba na janela unica; tamanho/posicao guardados"),
        ApiInfo("windows.update", null, Suporte.PARCIAL, "foco/tamanho guardados"),
        ApiInfo("windows.remove", null, Suporte.PARCIAL, "fecha as abas; navegador mantem uma em branco"),
        ApiInfo("cookies.get", "cookies", Suporte.AUSENTE, "nao declarado pela extensao-alvo"),
        ApiInfo("identity.launchWebAuthFlow", "identity", Suporte.AUSENTE, "nao declarado pela extensao-alvo"),
        ApiInfo("downloads.download", "downloads", Suporte.AUSENTE, "nao declarado pela extensao-alvo"),
        ApiInfo("notifications.create", "notifications", Suporte.AUSENTE, "nao declarado pela extensao-alvo"),
        ApiInfo("offscreen.createDocument", "offscreen", Suporte.AUSENTE, "nao declarado pela extensao-alvo"),
        ApiInfo("history.search", "history", Suporte.AUSENTE, "nao declarado pela extensao-alvo"),
        ApiInfo("bookmarks.getTree", "bookmarks", Suporte.AUSENTE, "nao declarado pela extensao-alvo"),
    )

    private val apisPorNome = APIS.associateBy { it.api }

    /**
     * Decisao de despacho: API existe? extensao tem permissao?
     * Retorna erro lastError ou null se pode executar.
     */
    fun erroDespacho(manifesto: Manifesto, api: String): String? {
        val info = apisPorNome[api]
            ?: return "Unknown API: $api"
        if (info.suporte == Suporte.AUSENTE) {
            return "API not supported by this host: $api (${info.nota})"
        }
        val permissao = info.permissao
        if (permissao != null && !manifesto.temPermissao(permissao)) {
            return "The \"$permissao\" permission is required."
        }
        return null
    }

    /**
     * Content script no Chrome so enxerga subconjunto de
     * runtime/storage/i18n. O resto e recusado no despacho,
     * mesmo com a permissao no manifesto.
     */
    fun apiPermitidaNoContexto(contexto: Contexto, api: String): Boolean {
        if (contexto != Contexto.CONTEUDO) return true
        // Conjunto exato: prefixo "runtime.connect" deixava
        // connectNative passar para content script (auditoria 5).
        return api in setOf(
            "runtime.sendMessage", "runtime.connect",
            "runtime.getURL", "runtime.id", "runtime.getManifest",
            "runtime.lastError", "i18n.getMessage", "i18n.getUILanguage",
        ) || api.startsWith("storage.")
    }

    /** Chave interna de porta, isolada por extensao. */
    fun chavePorta(extensaoId: String, idPorta: String): String =
        "$extensaoId:$idPorta"

    /** So um dos dois extremos (da mesma extensao) usa a porta. */
    fun podeUsarPorta(
        extensaoId: String,
        origemExtensaoId: String,
        destinoExtensaoId: String?,
    ): Boolean =
        extensaoId == origemExtensaoId ||
            extensaoId == destinoExtensaoId

    // --------------------------------- DNR dinamico persistente

    /** Teto de regras dinamicas guardadas (Chrome: 30 mil). */
    const val TETO_REGRAS_DNR = 30_000

    /**
     * Valida regras DNR vindas do disco ou da extensao: lista de
     * objetos com id numerico, teto de quantidade. Regra torta
     * cai fora em vez de derrubar a leitura inteira.
     */
    fun validarRegrasDnr(bruto: Any?): List<Map<String, Any?>> {
        val lista = bruto as? List<*> ?: return emptyList()
        val regras = mutableListOf<Map<String, Any?>>()
        val ids = HashSet<Int>()
        for (item in lista) {
            if (regras.size >= TETO_REGRAS_DNR) break
            val mapa = (item as? Map<*, *>)?.entries
                ?.associate { it.key.toString() to it.value }
                ?: continue
            val id = (mapa["id"] as? Number)?.toInt() ?: continue
            if (id <= 0 || !ids.add(id)) continue
            regras += mapa
        }
        return regras
    }

    /**
     * Regex DNR segura para o motor Java (backtracking): teto
     * de tamanho, sem backreference, sem lookaround (RE2 do
     * Chrome tambem nao aceita) e sem quantificador aninhado
     * classico (a+)+ que trava a thread de interceptacao.
     */
    fun regexDnrSegura(regex: String): Boolean {
        if (regex.isEmpty() || regex.length > 512) return false
        if (Regex("\\\\[1-9]").containsMatchIn(regex)) return false
        if (regex.contains("(?=") || regex.contains("(?!") ||
            regex.contains("(?<=") || regex.contains("(?<!")
        ) {
            return false
        }
        // Grupo com quantificador dentro, quantificado fora.
        if (Regex("\\([^()]*[+*][^()]*\\)[+*{]").containsMatchIn(regex)) {
            return false
        }
        return try {
            Regex(regex)
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Condicao DNR que sabemos honrar. Regra com condicao fora
     * disto nao e aplicada (antes era ignorada a condicao e a
     * regra valia mais amplo que o declarado — auditoria 5).
     */
    fun condicaoDnrSuportada(condicao: Map<*, *>): Boolean {
        val suportadas = setOf(
            "urlFilter", "regexFilter", "resourceTypes",
            "isUrlFilterCaseSensitive",
        )
        if (condicao.keys.any { it.toString() !in suportadas }) {
            return false
        }
        val regex = condicao["regexFilter"] as? String
        if (regex != null && !regexDnrSegura(regex)) return false
        val filtro = condicao["urlFilter"] as? String
        if (filtro != null && filtro.length > 2048) return false
        return regex != null || filtro != null
    }

    /**
     * Mescla updateDynamicRules/updateSessionRules com teto
     * total: updates repetidos nao passam de TETO_REGRAS_DNR.
     * Retorna (regras, erro); com erro, nada muda.
     */
    fun mesclarRegrasDnr(
        atual: List<Map<String, Any?>>,
        removerIds: List<Int>,
        adicionar: List<Map<String, Any?>>,
    ): Pair<List<Map<String, Any?>>, String?> {
        val idsNovos = adicionar.mapNotNull {
            (it["id"] as? Number)?.toInt()
        }.toSet()
        val resultado = atual.filter {
            val id = (it["id"] as? Number)?.toInt()
            id !in removerIds && id !in idsNovos
        } + adicionar
        if (resultado.size > TETO_REGRAS_DNR) {
            return atual to
                "MAX_NUMBER_OF_DYNAMIC_RULES quota exceeded"
        }
        return resultado to null
    }

    /**
     * urlFilter do DNR: ||dominio, |inicio, fim|, * curinga,
     * ^ separador. Sem isUrlFilterCaseSensitive, o Chrome casa
     * sem diferenciar caixa (inclusive o dominio).
     */
    fun casaFiltroUrlDnr(
        filtro: String,
        url: String,
        sensivelCaixa: Boolean = false,
    ): Boolean {
        val f = if (sensivelCaixa) filtro else filtro.lowercase()
        val u = if (sensivelCaixa) url else url.lowercase()
        if (f.startsWith("||")) {
            val resto = f.substring(2)
            val dominio = resto.substringBefore('/')
                .substringBefore('*').substringBefore('^')
            if (dominio.isEmpty()) return false
            val uri = try {
                URI(u)
            } catch (e: Exception) {
                return false
            }
            val host = uri.host ?: return false
            if (host != dominio && !host.endsWith(".$dominio")) {
                return false
            }
            var padrao = "*" + resto.substring(dominio.length)
                .replace("^", "*")
            // ||dominio/caminho casa o prefixo do caminho.
            if (!padrao.endsWith("*")) padrao += "*"
            return PadraoMatch.casaCuringa(padrao, uri.rawPath ?: "/")
        }
        if (f.startsWith("|")) {
            return PadraoMatch.casaCuringa(f.substring(1) + "*", u)
        }
        if (f.endsWith("|")) {
            return PadraoMatch.casaCuringa("*" + f.dropLast(1), u)
        }
        return PadraoMatch.casaCuringa("*${f.replace("^", "*")}*", u)
    }

    fun regrasDnrParaJson(regras: List<Map<String, Any?>>): String =
        Json.escrever(regras)

    fun regrasDnrDeJson(texto: String): List<Map<String, Any?>> {
        val bruto = try {
            Json.analisar(texto, 8 * 1024 * 1024)
        } catch (e: Exception) {
            return emptyList()
        }
        return validarRegrasDnr(bruto)
    }

    /** Cobertura das permissoes-alvo neste incremento. */
    fun coberturaAlvo(): Map<String, Suporte> {
        val porPermissao = mutableMapOf<String, Suporte>()
        for (permissao in PERMISSOES_ALVO + PERMISSOES_ALVO_OPCIONAIS) {
            val apis = APIS.filter { it.permissao == permissao }
            porPermissao[permissao] = when {
                apis.isEmpty() -> Suporte.AUSENTE
                apis.all { it.suporte == Suporte.TOTAL } -> Suporte.TOTAL
                apis.any { it.suporte != Suporte.AUSENTE } -> Suporte.PARCIAL
                else -> Suporte.AUSENTE
            }
        }
        return porPermissao
    }
}
