package br.dev.navegadorginga

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.io.File
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Hospedeiro de extensoes MV3 sobre WebView (incremento 1).
 *
 * Desenho (ver docs/EXTENSAO-MUSE.md):
 * - Fundo da extensao roda numa WebView oculta com origem falsa
 *   https://<id>.extensao.ginga.local/ servida dos arquivos do
 *   pacote por shouldInterceptRequest. Nao e service worker de
 *   verdade: e emulacao com chrome.* injetado antes do script.
 * - Content scripts sao injetados no frame principal, mundo
 *   principal (WebView sem AndroidX nao tem isolated world nem
 *   document_start fiel). Limite declarado.
 * - Ponte JS<->Kotlin com token por injecao em clausura; pagina
 *   nao le o token, mas compartilha o mundo com o content
 *   script. Risco documentado e auditado.
 * - chrome.debugger fala CDP com a propria WebView pelo socket
 *   DevTools, SOMENTE se o Sandro ligar a depuracao na tela de
 *   extensoes (desligada por padrao: o socket e acessivel a
 *   qualquer app do aparelho enquanto ligado).
 * - nativeMessaging nao tem host no Android: a porta fecha com
 *   o mesmo erro que o Chrome da sem host instalado. Nao
 *   fingimos ser o programa companheiro de ninguem.
 */
class HospedeiroExtensoes(
    private val contexto: Context,
    private val retorno: Retorno,
) {
    interface Retorno {
        /** Abas reais do navegador, no modelo da extensao. */
        fun abasReais(): List<Extensoes.AbaInfo>
        fun criarAbaReal(url: String, ativar: Boolean): Int?
        fun fecharAbasReais(ids: List<Int>)
        fun ativarAbaReal(id: Int)
        fun navegarAbaReal(id: Int, url: String)
        fun webViewDaAba(id: Int): WebView?
        fun abaAtivaId(): Int
        /** Captura da aba visivel em data URL, ou null. */
        fun capturarVisivel(): String?
        /** Abre o painel lateral (HTML da extensao) na tela. */
        fun abrirPainel(
            extensao: ExtensaoInstalada,
            caminho: String,
            tipo: Extensoes.Contexto = Extensoes.Contexto.PAINEL,
        )
        fun registrar(texto: String)
        fun avisar(texto: String)
        /** Mesma decisao da navegacao manual (SSRF/DNS). */
        fun urlPermitidaParaExtensao(url: String): Boolean
    }

    class ExtensaoInstalada(
        val id: String,
        val manifesto: Extensoes.Manifesto,
        val pasta: File,
        var ativa: Boolean,
    ) {
        var nomeResolvido: String = manifesto.nome
        var descricaoResolvida: String = manifesto.descricao
    }

    private val relogio = Handler(Looper.getMainLooper())
    private val executor = Executors.newCachedThreadPool { fio ->
        Thread(fio, "ginga-extensoes").apply { isDaemon = true }
    }
    private val executorStorage =
        Executors.newSingleThreadExecutor { fio ->
            Thread(fio, "ginga-ext-storage").apply { isDaemon = true }
        }
    private val preferencias =
        contexto.getSharedPreferences("extensoes", Context.MODE_PRIVATE)

    val instaladas = mutableListOf<ExtensaoInstalada>()
    private val registroAbas = Extensoes.RegistroAbas()
    private val alarmesPorExtensao = ConcurrentHashMap<String, Extensoes.Alarmes>()
    private val storagePorExtensao =
        ConcurrentHashMap<String, Map<String, Extensoes.AreaStorage>>()
    private val regrasDnr = ConcurrentHashMap<String, MutableList<Map<String, Any?>>>()
    private val regrasSessaoDnr = ConcurrentHashMap<String, MutableList<Map<String, Any?>>>()
    private val menusContexto = ConcurrentHashMap<String, MutableList<Map<String, Any?>>>()
    private var seloAcao: String = ""

    // Contextos vivos: token -> (extensao, contexto, webview, aba)
    private class ContextoVivo(
        val extensaoId: String,
        val contexto: Extensoes.Contexto,
        val webView: WebView,
        val abaId: Int? = null,
        @Volatile var temOuvinteMensagem: Boolean = false,
    )
    private val contextos = ConcurrentHashMap<String, ContextoVivo>()
    private val fundos = ConcurrentHashMap<String, WebView>()
    private val injetadas = ConcurrentHashMap<String, String>() // abaId -> url
    private val respostasMensagem =
        ConcurrentHashMap<String, (Any?, String?) -> Unit>()
    private val scriptsPendentes =
        ConcurrentHashMap<String, (Any?, String?) -> Unit>()
    // idPorta -> (extensaoId, nome, tokenOrigem, tokenDestino?)
    private val portas =
        ConcurrentHashMap<String, Array<String?>>()
    private var recipienteOculto: ViewGroup? = null
    private val instalacaoPendente = ConcurrentHashMap<String, String>()
    private val startupPendente =
        java.util.Collections.newSetFromMap(
            ConcurrentHashMap<String, Boolean>()
        )
    private val caminhoPainelPorExtensao = ConcurrentHashMap<String, String>()
    private val comportamentoPainel = ConcurrentHashMap<String, Boolean>()
    private val acaoGuardada = ConcurrentHashMap<String, Any?>()
    @Volatile private var ponteCache: String? = null
    private val tokensPorWebView =
        java.util.WeakHashMap<WebView, Pair<String, String>>()

    // Depuracao nao persiste entre aberturas do app: nasce
    // desligada sempre, ele liga quando for usar.
    @Volatile private var depuracaoAtual = false
    var depuracaoLigada: Boolean
        get() = depuracaoAtual
        set(valor) {
            depuracaoAtual = valor
            WebView.setWebContentsDebuggingEnabled(valor)
            if (!valor) {
                for ((_, sessao) in sessoesDebugger) sessao.fechar()
                sessoesDebugger.clear()
            }
            retorno.registrar(
                if (valor) {
                    "Extensoes: depuracao CDP LIGADA pelo Sandro " +
                        "(socket acessivel a outros apps enquanto ligada)"
                } else {
                    "Extensoes: depuracao CDP desligada"
                }
            )
        }

    // ---------------------------------------------------- instalacao

    /**
     * Instala a extensao de teste embutida (escrita por nos) na
     * primeira vez e carrega as instaladas do disco. Pacote de
     * terceiro entra em incremento futuro pelo canal oficial,
     * instalado/logado pelo Sandro.
     */
    fun iniciar(recipiente: ViewGroup) {
        recipienteOculto = recipiente
        WebView.setWebContentsDebuggingEnabled(false)
        val raiz = File(contexto.filesDir, "extensoes").apply { mkdirs() }
        instalarEmbutidaSePreciso(raiz)
        for (pasta in raiz.listFiles()?.filter { it.isDirectory } ?: emptyList()) {
            val manifestoArquivo = File(pasta, "manifest.json")
            if (!manifestoArquivo.exists()) continue
            val leitura = Extensoes.lerManifesto(
                manifestoArquivo.readText(Charsets.UTF_8)
            )
            val manifesto = leitura.manifesto ?: continue
            val id = manifesto.chavePublica
                ?.let { Extensoes.idDaChavePublica(it) }
                ?: pasta.name.takeIf { Extensoes.idValido(it) }
                ?: Extensoes.idDaExtensao(manifesto.nome)
            val ativa = preferencias.getBoolean("ativa-$id", true)
            val instalada = ExtensaoInstalada(id, manifesto, pasta, ativa)
            val catalogo = catalogoI18n(instalada)
            instalada.nomeResolvido =
                Extensoes.resolverMensagemI18n(manifesto.nome, catalogo)
            instalada.descricaoResolvida =
                Extensoes.resolverMensagemI18n(
                    manifesto.descricao, catalogo,
                )
            instaladas += instalada
        }
        for (extensao in instaladas.filter { it.ativa }) {
            alarmesDe(extensao.id) // recarrega do disco
            ligarFundo(extensao)
        }
        agendarAlarmes()
    }

    private fun instalarEmbutidaSePreciso(raiz: File) {
        val idTeste = Extensoes.idDaExtensao("Eco de teste (Ginga)")
        val destino = File(raiz, idTeste)
        if (File(destino, "manifest.json").exists()) return
        destino.mkdirs()
        val arquivos = contexto.assets.list("extensoes/teste-eco")
            ?: return
        for (nome in arquivos) {
            contexto.assets.open("extensoes/teste-eco/$nome").use { entrada ->
                File(destino, nome).outputStream().use { saida ->
                    entrada.copyTo(saida)
                }
            }
        }
        retorno.registrar("Extensoes: extensao de teste instalada ($idTeste)")
    }

    fun alternarAtiva(extensao: ExtensaoInstalada, ativa: Boolean) {
        extensao.ativa = ativa
        preferencias.edit().putBoolean("ativa-${extensao.id}", ativa).apply()
        if (ativa) {
            ligarFundo(extensao)
        } else {
            desligarFundo(extensao.id)
            // Regras dinamicas persistem (Chrome mantem, so nao
            // aplica desligada); as de sessao caem.
            regrasSessaoDnr.remove(extensao.id)
            menusContexto.remove(extensao.id)
            alarmesPorExtensao.remove(extensao.id)
            val portasCaidas = portas.entries
                .filter { it.value[0] == extensao.id }
                .map { it.key }
            for (idPorta in portasCaidas) {
                val par = portas[idPorta] ?: continue
                val contexto = par[2]?.let { contextos[it] }
                    ?: par[3]?.let { contextos[it] }
                if (contexto != null) {
                    // desconectarPorta remove do mapa e avisa
                    // o outro extremo.
                    desconectarPorta(idPorta, contexto, null)
                } else {
                    portas.remove(idPorta)
                }
            }
            contextos.entries.removeAll {
                it.value.extensaoId == extensao.id
            }
            synchronized(tokensPorWebView) {
                tokensPorWebView.entries.removeAll {
                    contextos[it.value.first] == null
                }
            }
            for ((_, sessao) in sessoesDebugger) sessao.fechar()
            sessoesDebugger.clear()
        }
        retorno.registrar(
            "Extensoes: ${extensao.manifesto.nome} " +
                if (ativa) "ligada" else "desligada"
        )
    }

    fun encerrar() {
        for ((_, sessao) in sessoesDebugger) sessao.fechar()
        sessoesDebugger.clear()
        for (id in fundos.keys.toList()) desligarFundo(id)
        executor.shutdownNow()
        executorStorage.shutdownNow()
    }

    // --------------------------------------------------------- fundo

    private fun ligarFundo(extensao: ExtensaoInstalada) {
        if (fundos.containsKey(extensao.id)) return
        val webView = novaWebViewExtensao(extensao)
        webView.layoutParams = ViewGroup.LayoutParams(1, 1)
        webView.visibility = View.INVISIBLE
        recipienteOculto?.addView(webView)
        fundos[extensao.id] = webView
        val token = registrarContexto(
            extensao.id, Extensoes.Contexto.FUNDO, webView, null,
        )
        val pagina = paginaFundo(extensao, token)
        webView.loadDataWithBaseURL(
            origem(extensao.id), pagina, "text/html", "utf-8", null,
        )
        // onInstalled quando o fundo terminar de carregar
        // (ver onPageFinished em novaWebViewExtensao).
        val chaveInstalada = "instalada-${extensao.id}-${extensao.manifesto.versao}"
        if (!preferencias.getBoolean(chaveInstalada, false)) {
            instalacaoPendente[extensao.id] = chaveInstalada
        }
        startupPendente.add(extensao.id)
    }

    private fun desligarFundo(id: String) {
        fundos.remove(id)?.let { webView ->
            relogio.post {
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView.destroy()
            }
        }
        contextos.entries.removeAll {
            it.value.extensaoId == id &&
                it.value.contexto == Extensoes.Contexto.FUNDO
        }
    }

    private fun origem(id: String) = "https://$id.extensao.ginga.local/"

    private fun paginaFundo(
        extensao: ExtensaoInstalada,
        token: String,
    ): String {
        val config = configJson(extensao, token, "fundo")
        val script = extensao.manifesto.serviceWorker ?: ""
        val tipo = if (extensao.manifesto.tipoServiceWorker == "module") {
            " type=\"module\""
        } else {
            ""
        }
        // importScripts sincrono via XHR na origem falsa.
        val importScripts = "<script>window.importScripts=function(){" +
            "for(var i=0;i<arguments.length;i++){" +
            "var x=new XMLHttpRequest();" +
            "x.open('GET','/'+arguments[i],false);x.send();" +
            "(0,eval)(x.responseText);}};</script>"
        return """
            <!doctype html><html><head><meta charset="utf-8"></head>
            <body><script>window.__gingaExtConfig=$config;</script>
            <script src="/__ginga/ponte.js"></script>
            $importScripts
            <script$tipo src="/$script"></script>
            </body></html>
        """.trimIndent()
    }

    private fun configJson(
        extensao: ExtensaoInstalada,
        token: String,
        contextoNome: String,
    ): String = Extensoes.Json.escrever(
        mapOf(
            "token" to token,
            "contexto" to contextoNome,
            "id" to extensao.id,
            "manifesto" to extensao.manifesto.bruto,
            "idioma" to "pt-BR",
            "mensagensI18n" to catalogoI18n(extensao),
        )
    ).replace("</", "<\\/")

    private fun catalogoI18n(
        extensao: ExtensaoInstalada,
    ): Map<String, String> {
        val locales = listOfNotNull(
            "pt_BR", extensao.manifesto.localePadrao, "en",
        ).distinct()
        for (locale in locales) {
            val texto = lerArquivoExtensao(
                extensao, "_locales/$locale/messages.json",
            ) ?: continue
            val bruto = try {
                Extensoes.Json.analisarObjeto(texto)
            } catch (e: Exception) {
                continue
            }
            return bruto.entries.associate { (chave, valor) ->
                val mensagem = (valor as? Map<*, *>)
                    ?.get("message") as? String ?: ""
                chave to mensagem
            }
        }
        return emptyMap()
    }

    private fun novaWebViewExtensao(
        extensao: ExtensaoInstalada,
    ): WebView {
        val webView = WebView(contexto)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            // Fundo/painel so falam com a origem falsa e com a
            // rede que a propria extensao chamar (fetch dela).
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?,
            ): WebResourceResponse? {
                val url = request?.url?.toString() ?: return null
                servirArquivoExtensao(extensao, url, view)?.let {
                    return it
                }
                // Fundo/painel nao furam SSRF/DNS: mesma regra
                // da aba para qualquer outro destino http(s).
                if (url.startsWith("http://") ||
                    url.startsWith("https://")
                ) {
                    if (!retorno.urlPermitidaParaExtensao(url)) {
                        return WebResourceResponse(
                            "text/plain", "utf-8", 403, "Forbidden",
                            null, ByteArrayInputStream(ByteArray(0)),
                        )
                    }
                }
                return null
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (fundos[extensao.id] !== view) return
                val chave = instalacaoPendente.remove(extensao.id)
                if (chave != null) {
                    preferencias.edit().putBoolean(chave, true).apply()
                    dispararEvento(
                        extensao.id, Extensoes.Contexto.FUNDO,
                        "runtime.onInstalled",
                        listOf(mapOf("reason" to "install")),
                    )
                }
                if (startupPendente.remove(extensao.id)) {
                    dispararEvento(
                        extensao.id, Extensoes.Contexto.FUNDO,
                        "runtime.onStartup", emptyList(),
                    )
                }
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val url = request?.url?.toString() ?: return true
                // Fundo nao navega para fora da origem falsa.
                return !url.startsWith(origem(extensao.id))
            }
        }
        return webView
    }

    /** Serve arquivo do pacote; null = deixa a rede responder. */
    fun servirArquivoExtensao(
        extensao: ExtensaoInstalada,
        url: String,
        view: WebView? = null,
    ): WebResourceResponse? {
        val uri = try {
            java.net.URI(url)
        } catch (e: Exception) {
            return null
        }
        if (uri.host?.lowercase() !=
            "${extensao.id}.extensao.ginga.local"
        ) {
            return null
        }
        var caminho = (uri.rawPath ?: "/").removePrefix("/")
            .substringBefore('?').substringBefore('#')
        if (caminho.isBlank()) caminho = "index.html"
        if (caminho == "__ginga/ponte.js") {
            val ponte = contexto.assets.open("extensoes/ponte.js")
                .readBytes()
            return WebResourceResponse(
                "text/javascript", "utf-8", ByteArrayInputStream(ponte),
            )
        }
        if (!Extensoes.caminhoSeguro(caminho)) {
            return WebResourceResponse(
                "text/plain", "utf-8", 403, "Forbidden", null,
                ByteArrayInputStream(ByteArray(0)),
            )
        }
        // Aba comum so recebe web_accessible_resources; fundo/
        // painel/popup (WebView registrada) recebem o pacote.
        val ehWebViewExtensao = extensao.ativa && view != null &&
            synchronized(tokensPorWebView) {
                tokensPorWebView.containsKey(view)
            }
        if (!extensao.ativa) {
            return WebResourceResponse(
                "text/plain", "utf-8", 403, "Forbidden", null,
                ByteArrayInputStream(ByteArray(0)),
            )
        }
        if (!ehWebViewExtensao) {
            val acessivel = caminho.endsWith(".html") ||
                extensao.manifesto.recursosAcessiveisWeb
                    .any { padrao ->
                        Extensoes.PadraoMatch.casaCuringa(padrao, caminho)
                    }
            if (!acessivel) {
                return WebResourceResponse(
                    "text/plain", "utf-8", 403, "Forbidden", null,
                    ByteArrayInputStream(ByteArray(0)),
                )
            }
        }
        val arquivo = File(extensao.pasta, caminho)
        // Contencao de verdade: caminho canonico dentro da pasta.
        val canonico = arquivo.canonicalPath
        if (!canonico.startsWith(extensao.pasta.canonicalPath + File.separator) ||
            !arquivo.isFile
        ) {
            return WebResourceResponse(
                "text/plain", "utf-8", 404, "Not Found", null,
                ByteArrayInputStream(ByteArray(0)),
            )
        }
        val mime = when (arquivo.extension.lowercase()) {
            "js", "mjs" -> "text/javascript"
            "html", "htm" -> "text/html"
            "css" -> "text/css"
            "json" -> "application/json"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "svg" -> "image/svg+xml"
            "woff2" -> "font/woff2"
            "woff" -> "font/woff"
            else -> "application/octet-stream"
        }
        // HTML da extensao recebe config + ponte antes de
        // qualquer script dela (painel, popup, opcoes, aba
        // aberta pela propria extensao via tabs.create).
        if (mime == "text/html" && view != null) {
            val registrado = synchronized(tokensPorWebView) {
                tokensPorWebView[view]
            }
            val (token, contextoNome) = registrado ?: run {
                val novo = registrarContexto(
                    extensao.id, Extensoes.Contexto.PAINEL,
                    view, null,
                )
                novo to "painel"
            }
            if (token.isNotEmpty()) {
                val original = arquivo.readText(Charsets.UTF_8)
                val injecao = "<script>window.__gingaExtConfig=" +
                    configJson(extensao, token, contextoNome) +
                    ";</script><script src=\"/__ginga/ponte.js\"></script>"
                val modificado = if (original.contains("<head>", true)) {
                    original.replaceFirst(
                        Regex("(?i)<head>"), "<head>$injecao",
                    )
                } else {
                    injecao + original
                }
                return WebResourceResponse(
                    mime, "utf-8",
                    ByteArrayInputStream(
                        modificado.toByteArray(Charsets.UTF_8)
                    ),
                )
            }
        }
        return WebResourceResponse(
            mime, "utf-8", arquivo.inputStream(),
        )
    }

    fun extensaoPorHost(host: String?): ExtensaoInstalada? {
        if (host == null) return null
        return instaladas.firstOrNull {
            host == "${it.id}.extensao.ginga.local"
        }
    }

    // ------------------------------------------------- content script

    /**
     * Injecao best-effort: document_start ao comecar (scripts da
     * pagina podem ja ter rodado), document_idle ao terminar.
     * Frame principal, mundo principal — limite declarado.
     */
    fun aoCriarAbaManual(abaId: Int, url: String) {
        for (extensao in instaladas.filter { it.ativa }) {
            if (!extensao.manifesto.temPermissao("tabs")) continue
            dispararEvento(
                extensao.id, Extensoes.Contexto.FUNDO,
                "tabs.onCreated",
                listOf(
                    mapOf(
                        "id" to abaId, "windowId" to 1,
                        "active" to false, "url" to url,
                        "title" to "", "status" to "loading",
                    )
                ),
            )
        }
    }

    fun aoComecarPagina(abaId: Int, webView: WebView, url: String) {
        // Navegacao nova revoga token/contexto da pagina antiga.
        contextos.entries.removeAll {
            it.value.contexto == Extensoes.Contexto.CONTEUDO &&
                it.value.abaId == abaId
        }
        injetadas.keys.removeAll { it.startsWith("$abaId:") }
        injetar(abaId, webView, url, "document_start")
        dispararWebNavigation("webNavigation.onBeforeNavigate", abaId, url)
        dispararWebNavigation("webNavigation.onCommitted", abaId, url)
    }

    fun aoTerminarPagina(abaId: Int, webView: WebView, url: String) {
        injetar(abaId, webView, url, "document_end")
        injetar(abaId, webView, url, "document_idle")
        dispararWebNavigation("webNavigation.onCompleted", abaId, url)
        for (extensao in instaladas.filter { it.ativa }) {
            if (!extensao.manifesto.temPermissao("tabs")) continue
            dispararEvento(
                extensao.id, Extensoes.Contexto.FUNDO,
                "tabs.onUpdated",
                listOf(
                    abaId,
                    mapOf("status" to "complete", "url" to url),
                    mapOf(
                        "id" to abaId, "windowId" to 1,
                        "active" to true, "url" to url,
                        "title" to "", "status" to "complete",
                    ),
                ),
            )
        }
    }

    fun aoFecharAba(abaId: Int) {
        contextos.entries.removeAll { it.value.abaId == abaId }
        injetadas.keys.removeAll { it.startsWith("$abaId:") }
        sessoesDebugger.remove(abaId)?.fechar()
        for (extensao in instaladas.filter { it.ativa }) {
            if (!extensao.manifesto.temPermissao("tabs")) continue
            dispararEvento(
                extensao.id, Extensoes.Contexto.FUNDO, "tabs.onRemoved",
                listOf(
                    abaId,
                    mapOf("windowId" to 1, "isWindowClosing" to false),
                ),
            )
        }
    }

    fun aoAtivarAba(abaId: Int) {
        for (extensao in instaladas.filter { it.ativa }) {
            if (!extensao.manifesto.temPermissao("tabs")) continue
            dispararEvento(
                extensao.id, Extensoes.Contexto.FUNDO, "tabs.onActivated",
                listOf(mapOf("tabId" to abaId, "windowId" to 1)),
            )
        }
    }

    fun aoFecharPainel(webView: WebView) {
        contextos.entries.removeAll { it.value.webView === webView }
        tokensPorWebView.remove(webView)
    }

    private fun injetar(
        abaId: Int,
        webView: WebView,
        url: String,
        fase: String,
    ) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        for (extensao in instaladas.filter { it.ativa }) {
            val scripts = extensao.manifesto.scriptsPara(url, fase)
            if (scripts.isEmpty()) continue
            val chave = "$abaId:${extensao.id}:$fase"
            if (injetadas[chave] == url) continue
            injetadas[chave] = url
            val tokenExistente = contextos.entries
                .firstOrNull {
                    it.value.extensaoId == extensao.id &&
                        it.value.contexto ==
                        Extensoes.Contexto.CONTEUDO &&
                        it.value.abaId == abaId &&
                        it.value.webView === webView
                }?.key
            val token = tokenExistente ?: registrarContexto(
                extensao.id, Extensoes.Contexto.CONTEUDO, webView, abaId,
            )
            val ponte = ponteCache ?: lerAssetTexto(
                "extensoes/ponte.js"
            ).also { ponteCache = it }
            val config = configJson(extensao, token, "conteudo")
            val codigo = StringBuilder()
            codigo.append("window.__gingaExtConfig=").append(config)
                .append(";\n").append(ponte).append("\n")
            for (script in scripts) {
                for (arquivo in script.css) {
                    val css = lerArquivoExtensao(extensao, arquivo) ?: continue
                    codigo.append(
                        "(function(){var s=document.createElement('style');" +
                            "s.textContent=" +
                            Extensoes.Json.escrever(css) +
                            ";(document.head||document.documentElement)" +
                            ".appendChild(s);})();\n"
                    )
                }
                for (arquivo in script.js) {
                    val js = lerArquivoExtensao(extensao, arquivo) ?: continue
                    codigo.append("(function(){\n").append(js)
                        .append("\n})();\n")
                }
            }
            relogio.post {
                try {
                    webView.evaluateJavascript(codigo.toString(), null)
                } catch (e: Exception) {
                }
            }
        }
    }

    private fun lerAssetTexto(caminho: String): String =
        contexto.assets.open(caminho).bufferedReader(Charsets.UTF_8)
            .readText()

    private fun lerArquivoExtensao(
        extensao: ExtensaoInstalada,
        caminho: String,
    ): String? {
        if (!Extensoes.caminhoSeguro(caminho)) return null
        val arquivo = File(extensao.pasta, caminho)
        if (!arquivo.canonicalPath.startsWith(
                extensao.pasta.canonicalPath + File.separator
            ) || !arquivo.isFile
        ) {
            return null
        }
        return arquivo.readText(Charsets.UTF_8)
    }

    // --------------------------------------------------------- ponte

    private fun registrarContexto(
        extensaoId: String,
        contextoTipo: Extensoes.Contexto,
        webView: WebView,
        abaId: Int?,
    ): String {
        val token = UUID.randomUUID().toString() + "-" +
            SecureRandom().nextInt(1_000_000)
        contextos[token] = ContextoVivo(extensaoId, contextoTipo, webView, abaId)
        if (contextoTipo != Extensoes.Contexto.CONTEUDO) {
            tokensPorWebView[webView] = token to when (contextoTipo) {
            Extensoes.Contexto.FUNDO -> "fundo"
            Extensoes.Contexto.PAINEL -> "painel"
            Extensoes.Contexto.POPUP -> "popup"
            Extensoes.Contexto.OPCOES -> "opcoes"
                Extensoes.Contexto.CONTEUDO -> "conteudo"
            }
        }
        // A interface so existe com token valido; sem token,
        // chamar() nao faz nada. Nome fixo, segredo no token.
        webView.addJavascriptInterface(Ponte(), "GingaExt")
        return token
    }

    // Interface generica: quem chama se identifica pelo token,
    // entao fases/extensoes na mesma pagina nao se derrubam
    // sobrescrevendo a interface.
    private inner class Ponte {
        @JavascriptInterface
        fun chamar(
            tokenRecebido: String,
            idCallback: Int,
            api: String,
            argsJson: String,
        ) {
            try {
                val vivo = contextos[tokenRecebido] ?: return
                val args = try {
                    Extensoes.Json.analisar(
                        argsJson, 4 * 1024 * 1024,
                    ) as? List<*>
                } catch (e: Exception) {
                    null
                }
                if (args == null) {
                    responder(
                        vivo, idCallback, null,
                        "Invalid arguments.",
                    )
                    return
                }
                despachar(vivo, idCallback, api, args)
            } catch (e: Exception) {
                // Ponte nunca derruba o processo.
            }
        }
    }

    private fun responder(
        vivo: ContextoVivo,
        idCallback: Int,
        resultado: Any?,
        erro: String?,
    ) {
        val resultadoJson = if (resultado == null) {
            "null"
        } else {
            Extensoes.Json.escrever(resultado)
        }
        val js = "window.__gingaExtResponder && " +
            "window.__gingaExtResponder($idCallback," +
            Extensoes.Json.escrever(resultadoJson) + "," +
            Extensoes.Json.escrever(erro) + ");"
        relogio.post {
            try {
                vivo.webView.evaluateJavascript(js, null)
            } catch (e: Exception) {
                // contexto morto: nada a entregar
            }
        }
    }

    private fun dispararEvento(
        extensaoId: String,
        destino: Extensoes.Contexto,
        nome: String,
        dados: List<Any?>,
        abaId: Int? = null,
    ) {
        val js = "window.__gingaExtEvento && window.__gingaExtEvento(" +
            Extensoes.Json.escrever(nome) + "," +
            Extensoes.Json.escrever(Extensoes.Json.escrever(dados)) + ");"
        for (vivo in contextos.values) {
            if (vivo.extensaoId != extensaoId) continue
            if (vivo.contexto != destino) continue
            if (abaId != null && vivo.abaId != abaId) continue
            relogio.post {
                try {
                    vivo.webView.evaluateJavascript(js, null)
                } catch (e: Exception) {
                    // contexto morto
                }
            }
        }
    }

    private fun dispararWebNavigation(nome: String, abaId: Int, url: String) {
        for (extensao in instaladas.filter { it.ativa }) {
            if (!extensao.manifesto.temPermissao("webNavigation")) continue
            dispararEvento(
                extensao.id, Extensoes.Contexto.FUNDO, nome,
                listOf(
                    mapOf(
                        "tabId" to abaId,
                        "url" to url,
                        "frameId" to 0,
                        "timeStamp" to System.currentTimeMillis(),
                    )
                ),
            )
        }
    }

    // ------------------------------------------------------ despacho

    private fun despachar(
        vivo: ContextoVivo,
        idCallback: Int,
        api: String,
        args: List<*>,
    ) {
        val extensao = instaladas.firstOrNull { it.id == vivo.extensaoId }
        if (extensao == null || !extensao.ativa) {
            responder(vivo, idCallback, null, "Extension not active")
            return
        }
        // APIs internas da ponte (portas/respostas).
        when (api) {
            "__ouvintes" -> {
                vivo.temOuvinteMensagem =
                    (args.getOrNull(0) as? Number)?.toInt()
                        ?.let { it > 0 } ?: false
                return
            }
            "__scriptResultado" -> {
                val idScript = args.getOrNull(0) as? String
                    ?: return
                val responder = scriptsPendentes.remove(idScript)
                    ?: return
                responder(
                    args.getOrNull(1),
                    args.getOrNull(2) as? String,
                )
                return
            }
            "__responderMensagem" -> {
                val idMensagem = args.getOrNull(0) as? String
                val resposta = args.getOrNull(1)
                if (idMensagem != null) {
                    val semOuvinte = (resposta as? Map<*, *>)
                    ?.get("__semOuvinte") == true
                respostasMensagem.remove(idMensagem)?.invoke(
                    if (semOuvinte) null else resposta,
                    if (semOuvinte) {
                        Extensoes.Mensagens.ERRO_SEM_OUVINTE
                    } else {
                        null
                    },
                )
                }
                return
            }
            "__portaPostar" -> {
                val idPorta = args.getOrNull(0) as? String ?: return
                entregarPorta(idPorta, args.getOrNull(1), vivo)
                return
            }
            "__portaDesconectar" -> {
                val idPorta = args.getOrNull(0) as? String ?: return
                desconectarPorta(idPorta, vivo, null)
                return
            }
        }

        if (!Extensoes.apiPermitidaNoContexto(vivo.contexto, api)) {
            responder(
                vivo, idCallback, null,
                "API not available in content scripts: $api",
            )
            return
        }
        if (api.startsWith("debugger.") || api == "tabs.create" ||
            api == "scripting.executeScript" ||
            api == "tabs.captureVisibleTab"
        ) {
            retorno.registrar(
                "Extensoes: ${extensao.manifesto.nome} chamou $api"
            )
        }
        val erroPermissao = Extensoes.erroDespacho(extensao.manifesto, api)
        if (erroPermissao != null) {
            responder(vivo, idCallback, null, erroPermissao)
            return
        }

        fun ok(resultado: Any?) = responder(vivo, idCallback, resultado, null)
        fun erro(mensagem: String) = responder(vivo, idCallback, null, mensagem)
        fun mapa(indice: Int): Map<String, Any?> =
            (args.getOrNull(indice) as? Map<*, *>)
                ?.entries?.associate { it.key.toString() to it.value }
                ?: emptyMap()
        fun texto(indice: Int): String? = args.getOrNull(indice) as? String
        fun numero(indice: Int): Int? =
            (args.getOrNull(indice) as? Number)?.toInt()

        when (api) {
            // runtime
            "runtime.sendMessage" -> enviarMensagemRuntime(
                extensao, vivo, args.getOrNull(0),
            ) { resultado, falha ->
                if (falha != null) erro(falha) else ok(resultado)
            }
            "runtime.connect" -> {
                val idPorta = texto(0) ?: return erro("port id missing")
                val nome = texto(1) ?: ""
                val tokenFundo = contextos.entries.firstOrNull {
                    it.value.extensaoId == extensao.id &&
                        it.value.contexto == Extensoes.Contexto.FUNDO
                }?.key
                portas[idPorta] = arrayOf(
                    extensao.id, nome, tokenDe(vivo), tokenFundo,
                )
                dispararEvento(
                    extensao.id, Extensoes.Contexto.FUNDO, "__novaPorta",
                    listOf(
                        idPorta, nome,
                        remetenteMapa(extensao, vivo),
                    ),
                )
                ok(null)
            }
            "runtime.connectNative" -> {
                val idPorta = texto(0) ?: return erro("port id missing")
                // Sem host nativo no Android: mesmo desfecho do
                // Chrome sem o programa companheiro instalado.
                relogio.postDelayed({
                    dispararEvento(
                        extensao.id, vivo.contexto, "__portaDesconectada",
                        listOf(
                            idPorta,
                            "Specified native messaging host not found.",
                        ),
                        vivo.abaId,
                    )
                }, 50)
                ok(null)
            }
            "runtime.sendNativeMessage" ->
                erro("Specified native messaging host not found.")
            "runtime.reload" -> {
                desligarFundo(extensao.id)
                relogio.postDelayed({ ligarFundo(extensao) }, 200)
                ok(null)
            }
            "runtime.openOptionsPage" -> {
                val pagina = extensao.manifesto.paginaOpcoes
                if (pagina == null) {
                    erro("No options page")
                } else {
                    relogio.post {
                        retorno.abrirPainel(
                            extensao, pagina,
                            Extensoes.Contexto.OPCOES,
                        )
                    }
                    ok(null)
                }
            }

            // tabs
            "tabs.query" -> {
                val consulta = mapa(0)
                val ativas = consulta["active"] as? Boolean
                val grupo = (consulta["groupId"] as? Number)?.toInt()
                val padrao = consulta["url"] as? String
                val titulo = consulta["title"] as? String
                sincronizarAbas()
                ok(
                    registroAbas.consultar(ativas, grupo, padrao, titulo)
                        .map { it.paraMapa() }
                )
            }
            "tabs.create" -> {
                val propriedades = mapa(0)
                val url = propriedades["url"] as? String ?: "about:blank"
                val ativar = propriedades["active"] as? Boolean ?: true
                val paginaPropria = url.startsWith(origem(extensao.id))
                if (!paginaPropria && url != "about:blank" &&
                    !retorno.urlPermitidaParaExtensao(url)
                ) {
                    return erro("Invalid URL: $url")
                }
                relogio.post {
                    val id = retorno.criarAbaReal(url, ativar)
                    if (id == null) {
                        erro("Could not create tab")
                    } else {
                        sincronizarAbas()
                        val aba = registroAbas.get(id)
                        // onCreated sai pelo caminho unico de
                        // criar aba (aoCriarAbaManual).
                        ok(
                            (aba?.paraMapa() ?: mapOf("id" to id)) +
                                ("url" to url)
                        )
                    }
                }
            }
            "tabs.remove" -> {
                val ids = when (val bruto = args.getOrNull(0)) {
                    is Number -> listOf(bruto.toInt())
                    is List<*> -> bruto.mapNotNull {
                        (it as? Number)?.toInt()
                    }
                    else -> emptyList()
                }
                sincronizarAbas()
                val inexistentes = ids.filter {
                    registroAbas.get(it) == null
                }
                if (inexistentes.isNotEmpty()) {
                    return erro(
                        "No tab with id: ${inexistentes.first()}"
                    )
                }
                relogio.post {
                    // onRemoved sai pelo caminho unico de
                    // fechar aba (aoFecharAba).
                    retorno.fecharAbasReais(ids)
                    sincronizarAbas()
                    ok(null)
                }
            }
            "tabs.update" -> {
                // update(propriedades) ou update(id, propriedades)
                val id = if (args.getOrNull(0) is Number) {
                    numero(0)
                } else {
                    retorno.abaAtivaId()
                }
                val propriedades = if (args.getOrNull(0) is Number) {
                    mapa(1)
                } else {
                    mapa(0)
                }
                if (id == null) return erro("No tab with id")
                val novaUrl = propriedades["url"] as? String
                if (novaUrl != null &&
                    !novaUrl.startsWith(origem(extensao.id)) &&
                    !retorno.urlPermitidaParaExtensao(novaUrl)
                ) {
                    return erro("Invalid URL: $novaUrl")
                }
                relogio.post {
                    novaUrl?.let { retorno.navegarAbaReal(id, it) }
                    if (propriedades["active"] as? Boolean == true) {
                        retorno.ativarAbaReal(id)
                    }
                    sincronizarAbas()
                    ok(registroAbas.get(id)?.paraMapa())
                }
            }
            "tabs.get" -> {
                sincronizarAbas()
                val aba = numero(0)?.let { registroAbas.get(it) }
                if (aba == null) erro("No tab with id: ${numero(0)}")
                else ok(aba.paraMapa())
            }
            "tabs.getCurrent" -> {
                sincronizarAbas()
                ok(
                    vivo.abaId?.let { registroAbas.get(it)?.paraMapa() }
                )
            }
            "tabs.sendMessage" -> {
                val idAba = numero(0) ?: return erro("tab id missing")
                enviarMensagemAba(extensao, vivo, idAba, args.getOrNull(1)) {
                    resultado, falha ->
                    if (falha != null) erro(falha) else ok(resultado)
                }
            }
            "tabs.connect" -> {
                val idPorta = texto(0) ?: return erro("port id missing")
                val idAba = numero(1) ?: return erro("tab id missing")
                val nome = texto(2) ?: ""
                val tokenDestino = contextos.entries.firstOrNull {
                    it.value.extensaoId == extensao.id &&
                        it.value.contexto ==
                        Extensoes.Contexto.CONTEUDO &&
                        it.value.abaId == idAba
                }?.key
                portas[idPorta] = arrayOf(
                    extensao.id, nome, tokenDe(vivo), tokenDestino,
                )
                dispararEvento(
                    extensao.id, Extensoes.Contexto.CONTEUDO, "__novaPorta",
                    listOf(idPorta, nome, remetenteMapa(extensao, vivo)),
                    idAba,
                )
                ok(null)
            }
            "tabs.captureVisibleTab" -> {
                sincronizarAbas()
                val ativa = registroAbas.ativa()
                if (ativa == null ||
                    !extensao.manifesto.podeAcessar(ativa.url)
                ) {
                    return erro(
                        "Cannot capture tab without host permission"
                    )
                }
                relogio.post {
                    val captura = retorno.capturarVisivel()
                    if (captura == null) {
                        erro("Failed to capture tab")
                    } else {
                        ok(captura)
                    }
                }
            }
            "tabs.group" -> {
                val opcoes = mapa(0)
                val ids = when (val bruto = opcoes["tabIds"]) {
                    is Number -> listOf(bruto.toInt())
                    is List<*> -> bruto.mapNotNull {
                        (it as? Number)?.toInt()
                    }
                    else -> emptyList()
                }
                val grupoId = (opcoes["groupId"] as? Number)?.toInt()
                sincronizarAbas()
                val grupo = registroAbas.agrupar(ids, grupoId)
                if (grupo == null) {
                    erro("No group with id: $grupoId")
                } else {
                    ok(grupo.id)
                    dispararEvento(
                        extensao.id, Extensoes.Contexto.FUNDO,
                        "tabGroups.onCreated", listOf(grupo.paraMapa()),
                    )
                }
            }
            "tabs.ungroup" -> {
                val ids = when (val bruto = args.getOrNull(0)) {
                    is Number -> listOf(bruto.toInt())
                    is List<*> -> bruto.mapNotNull {
                        (it as? Number)?.toInt()
                    }
                    else -> emptyList()
                }
                registroAbas.desagrupar(ids)
                ok(null)
            }
            "tabGroups.query" -> {
                val consulta = mapa(0)
                val titulo = consulta["title"] as? String
                ok(
                    registroAbas.grupos
                        .filter { titulo == null || it.titulo == titulo }
                        .map { it.paraMapa() }
                )
            }
            "tabGroups.get" -> {
                val grupo = registroAbas.grupos
                    .firstOrNull { it.id == numero(0) }
                if (grupo == null) erro("No group with id: ${numero(0)}")
                else ok(grupo.paraMapa())
            }
            "tabGroups.update" -> {
                val propriedades = mapa(1)
                val grupo = numero(0)?.let {
                    registroAbas.atualizarGrupo(
                        it,
                        propriedades["title"] as? String,
                        propriedades["color"] as? String,
                        propriedades["collapsed"] as? Boolean,
                    )
                }
                if (grupo == null) {
                    erro("No group with id: ${numero(0)}")
                } else {
                    ok(grupo.paraMapa())
                    dispararEvento(
                        extensao.id, Extensoes.Contexto.FUNDO,
                        "tabGroups.onUpdated", listOf(grupo.paraMapa()),
                    )
                }
            }

            // scripting
            "scripting.executeScript" -> executarScript(
                extensao, vivo, mapa(0),
            ) { resultado, falha ->
                if (falha != null) erro(falha) else ok(resultado)
            }
            "scripting.insertCSS", "scripting.removeCSS" -> {
                val injecao = mapa(0)
                val alvo = injecao["target"] as? Map<*, *>
                val idAba = (alvo?.get("tabId") as? Number)?.toInt()
                    ?: retorno.abaAtivaId()
                var css = injecao["css"] as? String ?: ""
                val arquivosCss = (injecao["files"] as? List<*>)
                    ?.mapNotNull { it as? String } ?: emptyList()
                for (arquivo in arquivosCss) {
                    val conteudo = lerArquivoExtensao(
                        extensao, arquivo,
                    ) ?: return erro(
                        "Could not load file: $arquivo"
                    )
                    css += conteudo + "\n"
                }
                sincronizarAbas()
                val urlAlvo = registroAbas.get(idAba)?.url ?: ""
                if (!extensao.manifesto.podeAcessar(urlAlvo)) {
                    return erro(
                        "Cannot access contents of url \"$urlAlvo\""
                    )
                }
                val webView = retorno.webViewDaAba(idAba)
                if (webView == null) {
                    erro("No tab with id: $idAba")
                } else {
                    val js = if (api == "scripting.insertCSS") {
                        "(function(){var s=document.createElement('style');" +
                            "s.setAttribute('data-ginga-ext-css','${extensao.id}');" +
                            "s.textContent=" + Extensoes.Json.escrever(css) +
                            ";(document.head||document.documentElement)" +
                            ".appendChild(s);})();"
                    } else {
                        "document.querySelectorAll(" +
                            "'style[data-ginga-ext-css=\"${extensao.id}\"]')" +
                            ".forEach(function(s){s.remove();});"
                    }
                    relogio.post {
                        try {
                            webView.evaluateJavascript(js, null)
                        } catch (e: Exception) {
                        }
                    }
                    ok(null)
                }
            }

            // storage
            else -> {
                if (api.startsWith("storage.")) {
                    despacharStorage(extensao, vivo, api, args, ::ok, ::erro)
                } else {
                    despacharResto(
                        extensao, vivo, api, args, ::ok, ::erro,
                        ::mapa, ::texto, ::numero,
                    )
                }
            }
        }
    }

    private fun despacharResto(
        extensao: ExtensaoInstalada,
        vivo: ContextoVivo,
        api: String,
        args: List<*>,
        ok: (Any?) -> Unit,
        erro: (String) -> Unit,
        mapa: (Int) -> Map<String, Any?>,
        texto: (Int) -> String?,
        numero: (Int) -> Int?,
    ) {
        when (api) {
            "alarms.create" -> {
                val (nome, opcoes) = if (args.getOrNull(0) is String) {
                    texto(0)!! to mapa(1)
                } else {
                    "" to mapa(0)
                }
                val alarmes = alarmesDe(extensao.id)
                alarmes.criar(
                    nome,
                    System.currentTimeMillis(),
                    (opcoes["when"] as? Number)?.toLong(),
                    (opcoes["delayInMinutes"] as? Number)?.toDouble(),
                    (opcoes["periodInMinutes"] as? Number)?.toDouble(),
                )
                persistirAlarmes(extensao.id)
                ok(null)
            }
            "alarms.get" -> {
                val alarme = alarmesDe(extensao.id).get(texto(0) ?: "")
                ok(alarme?.let { alarmeMapa(it) })
            }
            "alarms.getAll" -> ok(
                alarmesDe(extensao.id).todos().map { alarmeMapa(it) }
            )
            "alarms.clear" -> {
                val existia = alarmesDe(extensao.id)
                    .limpar(texto(0) ?: "")
                persistirAlarmes(extensao.id)
                ok(existia)
            }
            "alarms.clearAll" -> {
                val existia = alarmesDe(extensao.id).limparTodos()
                persistirAlarmes(extensao.id)
                ok(existia)
            }

            "sidePanel.setOptions" -> {
                (mapa(0)["path"] as? String)?.let {
                    caminhoPainelPorExtensao[extensao.id] = it
                }
                ok(null)
            }
            "sidePanel.getOptions" -> ok(
                mapOf(
                    "path" to (caminhoPainelPorExtensao[extensao.id]
                        ?: extensao.manifesto.paginaPainelLateral),
                    "enabled" to (
                        caminhoPainelPorExtensao[extensao.id] != null ||
                            extensao.manifesto.paginaPainelLateral != null
                        ),
                )
            )
            "sidePanel.open" -> {
                val caminho = caminhoPainelPorExtensao[extensao.id]
                    ?: extensao.manifesto.paginaPainelLateral
                if (caminho == null) {
                    erro("No side panel page")
                } else {
                    relogio.post { retorno.abrirPainel(extensao, caminho) }
                    ok(null)
                }
            }
            "sidePanel.setPanelBehavior" -> {
                comportamentoPainel[extensao.id] =
                    mapa(0)["openPanelOnActionClick"] == true
                ok(null)
            }
            "sidePanel.getPanelBehavior" -> ok(
                mapOf(
                    "openPanelOnActionClick" to
                        (comportamentoPainel[extensao.id] ?: true)
                )
            )

            "action.setBadgeText" -> {
                seloAcao = mapa(0)["text"] as? String ?: ""
                ok(null)
            }
            "action.setBadgeBackgroundColor", "action.setTitle",
            "action.setPopup" -> {
                acaoGuardada["${extensao.id}:$api"] = mapa(0)
                ok(null)
            }

            "webNavigation.getFrame" -> {
                val detalhes = mapa(0)
                val idAba = (detalhes["tabId"] as? Number)?.toInt()
                sincronizarAbas()
                val aba = idAba?.let { registroAbas.get(it) }
                ok(
                    aba?.let {
                        mapOf(
                            "frameId" to 0,
                            "parentFrameId" to -1,
                            "url" to it.url,
                        )
                    }
                )
            }
            "webNavigation.getAllFrames" -> {
                val detalhes = mapa(0)
                val idAba = (detalhes["tabId"] as? Number)?.toInt()
                sincronizarAbas()
                val aba = idAba?.let { registroAbas.get(it) }
                ok(
                    if (aba == null) null else listOf(
                        mapOf(
                            "frameId" to 0,
                            "parentFrameId" to -1,
                            "url" to aba.url,
                        )
                    )
                )
            }

            "contextMenus.create" -> {
                val propriedades = mapa(0)
                val lista = menusContexto.getOrPut(extensao.id) {
                    mutableListOf()
                }
                val id = propriedades["id"] as? String
                    ?: "menu-${lista.size + 1}"
                lista.removeAll { it["id"] == id }
                lista += propriedades + ("id" to id)
                ok(id)
            }
            "contextMenus.update" -> {
                val id = texto(0)
                val lista = menusContexto[extensao.id]
                val indice = lista?.indexOfFirst { it["id"] == id } ?: -1
                if (lista == null || indice < 0) {
                    erro("No menu item with id: $id")
                } else {
                    lista[indice] = lista[indice] + mapa(1)
                    ok(null)
                }
            }
            "contextMenus.remove" -> {
                val removido = menusContexto[extensao.id]
                    ?.removeAll { it["id"] == texto(0) } ?: false
                if (removido) ok(null)
                else erro("No menu item with id: ${texto(0)}")
            }
            "contextMenus.removeAll" -> {
                menusContexto[extensao.id]?.clear()
                ok(null)
            }

            "declarativeNetRequest.updateDynamicRules" -> {
                val opcoes = mapa(0)
                val remover = (opcoes["removeRuleIds"] as? List<*>)
                    ?.mapNotNull { (it as? Number)?.toInt() } ?: emptyList()
                val adicionar = (opcoes["addRules"] as? List<*>)
                    ?.mapNotNull { regra ->
                        (regra as? Map<*, *>)?.entries
                            ?.associate { it.key.toString() to it.value }
                    } ?: emptyList()
                val lista = regrasDnr.getOrPut(extensao.id) {
                    mutableListOf()
                }
                lista.removeAll {
                    (it["id"] as? Number)?.toInt() in remover
                }
                lista += adicionar
                ok(null)
            }
            "declarativeNetRequest.getDynamicRules" ->
                ok(regrasDnr[extensao.id] ?: emptyList<Any?>())
            "declarativeNetRequest.updateSessionRules" -> {
                val opcoes = mapa(0)
                val remover = (opcoes["removeRuleIds"] as? List<*>)
                    ?.mapNotNull { (it as? Number)?.toInt() } ?: emptyList()
                val adicionar = (opcoes["addRules"] as? List<*>)
                    ?.mapNotNull { regra ->
                        (regra as? Map<*, *>)?.entries
                            ?.associate { it.key.toString() to it.value }
                    } ?: emptyList()
                val lista = regrasSessaoDnr.getOrPut(extensao.id) {
                    mutableListOf()
                }
                lista.removeAll {
                    (it["id"] as? Number)?.toInt() in remover
                }
                lista += adicionar
                ok(null)
            }
            "declarativeNetRequest.getSessionRules" ->
                ok(regrasSessaoDnr[extensao.id] ?: emptyList<Any?>())

            "management.getSelf" -> ok(infoExtensao(extensao))
            "management.getAll" -> ok(instaladas.map { infoExtensao(it) })

            "permissions.contains" -> {
                val pedido = mapa(0)
                val permissoes = (pedido["permissions"] as? List<*>)
                    ?.mapNotNull { it as? String } ?: emptyList()
                ok(permissoes.all { extensao.manifesto.temPermissao(it) })
            }
            "permissions.getAll" -> ok(
                mapOf(
                    "permissions" to extensao.manifesto.permissoes.toList(),
                    "origins" to extensao.manifesto.hostPermissoes
                        .map { it.original },
                )
            )
            "permissions.request" -> {
                // Sem UI de concessao neste incremento: concede so
                // o que o manifesto ja declarou.
                val pedido = mapa(0)
                val permissoes = (pedido["permissions"] as? List<*>)
                    ?.mapNotNull { it as? String } ?: emptyList()
                val origens = (pedido["origins"] as? List<*>)
                    ?.mapNotNull { it as? String } ?: emptyList()
                // Sem UI de concessao: pedir o que nao tem
                // resolve false, nao finge concessao.
                ok(
                    origens.isEmpty() && permissoes.all {
                        extensao.manifesto.temPermissao(it)
                    }
                )
            }
            "permissions.remove" -> ok(false)

            "debugger.attach" -> {
                val alvo = mapa(0)
                if (alvo["targetId"] != null) {
                    return erro(
                        "targetId nao suportado neste hospedeiro; " +
                            "use tabId"
                    )
                }
                val idAba = (alvo["tabId"] as? Number)?.toInt()
                    ?: retorno.abaAtivaId()
                conectarDebugger(extensao, idAba) { falha ->
                    if (falha != null) erro(falha) else ok(null)
                }
            }
            "debugger.detach" -> {
                val alvo = mapa(0)
                if (alvo["targetId"] != null) {
                    return erro(
                        "targetId nao suportado neste hospedeiro; " +
                            "use tabId"
                    )
                }
                val idAba = (alvo["tabId"] as? Number)?.toInt()
                    ?: retorno.abaAtivaId()
                sessoesDebugger.remove(idAba)?.fechar()
                dispararEvento(
                    extensao.id, Extensoes.Contexto.FUNDO,
                    "debugger.onDetach",
                    listOf(
                        mapOf("tabId" to idAba),
                        "canceled_by_user",
                    ),
                )
                ok(null)
            }
            "debugger.sendCommand" -> {
                val alvo = mapa(0)
                if (alvo["targetId"] != null) {
                    return erro(
                        "targetId nao suportado neste hospedeiro; " +
                            "use tabId"
                    )
                }
                val idAba = (alvo["tabId"] as? Number)?.toInt()
                    ?: retorno.abaAtivaId()
                val metodo = texto(1) ?: ""
                val params = args.getOrNull(2) as? Map<*, *>
                if (!depuracaoLigada) {
                    return erro("Depuracao CDP desligada no hospedeiro")
                }
                val sessao = sessoesDebugger[idAba]
                if (sessao == null) {
                    erro("Debugger is not attached to the tab with id: $idAba")
                } else {
                    sessao.comando(metodo, params) { resultado, falha ->
                        if (falha != null) erro(falha) else ok(resultado)
                    }
                }
            }
            "debugger.getTargets" -> {
                sincronizarAbas()
                ok(
                    registroAbas.abas.map {
                        mapOf(
                            "id" to it.id.toString(),
                            "type" to "page",
                            "title" to it.titulo,
                            "url" to it.url,
                            "attached" to sessoesDebugger.containsKey(it.id),
                            "tabId" to it.id,
                        )
                    }
                )
            }

            else -> erro("API not supported by this host: $api")
        }
    }

    private fun infoExtensao(extensao: ExtensaoInstalada): Map<String, Any?> =
        mapOf(
            "id" to extensao.id,
            "name" to extensao.nomeResolvido,
            "version" to extensao.manifesto.versao,
            "description" to extensao.descricaoResolvida,
            "enabled" to extensao.ativa,
            "type" to "extension",
            "installType" to "development",
            "mayDisable" to true,
            "permissions" to extensao.manifesto.permissoes.toList(),
            "hostPermissions" to extensao.manifesto.hostPermissoes
                .map { it.original },
        )

    private fun alarmeMapa(alarme: Extensoes.Alarme): Map<String, Any?> =
        mapOf(
            "name" to alarme.nome,
            "scheduledTime" to alarme.quandoMs,
            "periodInMinutes" to alarme.periodoMinutos,
        )

    private fun alarmesDe(id: String): Extensoes.Alarmes =
        alarmesPorExtensao.getOrPut(id) {
            val alarmes = Extensoes.Alarmes()
            val arquivo = File(
                contexto.filesDir, "extensoes-dados/$id/alarmes.json",
            )
            if (arquivo.exists()) {
                try {
                    val lista = Extensoes.Json.analisar(
                        arquivo.readText(Charsets.UTF_8),
                    ) as? List<*> ?: emptyList<Any?>()
                    for (item in lista) {
                        val mapa = item as? Map<*, *> ?: continue
                        val nome = mapa["name"] as? String ?: continue
                        val quando = (mapa["scheduledTime"] as? Number)
                            ?.toLong() ?: continue
                        val periodo =
                            (mapa["periodInMinutes"] as? Number)
                                ?.toDouble()
                        alarmes.criar(
                            nome, quando - 1, quando, null, periodo,
                        )
                    }
                } catch (e: Exception) {
                }
            }
            alarmes
        }

    private fun persistirAlarmes(id: String) {
        val lista = alarmesDe(id).todos().map { alarmeMapa(it) }
        executorStorage.execute {
            val arquivo = File(
                contexto.filesDir, "extensoes-dados/$id/alarmes.json",
            )
            arquivo.parentFile?.mkdirs()
            arquivo.writeText(
                Extensoes.Json.escrever(lista), Charsets.UTF_8,
            )
        }
    }

    private fun agendarAlarmes() {
        relogio.postDelayed(object : Runnable {
            override fun run() {
                val agora = System.currentTimeMillis()
                for ((id, alarmes) in alarmesPorExtensao) {
                    for (alarme in alarmes.vencidos(agora)) {
                        dispararEvento(
                            id, Extensoes.Contexto.FUNDO, "alarms.onAlarm",
                            listOf(alarmeMapa(alarme)),
                        )
                    }
                }
                relogio.postDelayed(this, 20_000)
            }
        }, 20_000)
    }

    // ------------------------------------------------------- storage

    private fun areasDe(id: String): Map<String, Extensoes.AreaStorage> =
        storagePorExtensao.getOrPut(id) {
            val local = Extensoes.AreaStorage("local")
            val arquivo = File(
                contexto.filesDir, "extensoes-dados/$id/storage.json",
            )
            if (arquivo.exists()) {
                try {
                    local.restaurar(
                        Extensoes.Json.analisarObjeto(
                            arquivo.readText(Charsets.UTF_8)
                        )
                    )
                } catch (e: Exception) {
                    retorno.registrar(
                        "Extensoes: storage de $id ilegivel, comecando vazio"
                    )
                }
            }
            val sync = Extensoes.AreaStorage("sync")
            val arquivoSync = File(
                contexto.filesDir, "extensoes-dados/$id/sync.json",
            )
            if (arquivoSync.exists()) {
                try {
                    sync.restaurar(
                        Extensoes.Json.analisarObjeto(
                            arquivoSync.readText(Charsets.UTF_8)
                        )
                    )
                } catch (e: Exception) {
                    // comeca vazio
                }
            }
            mapOf(
                "local" to local,
                "session" to Extensoes.AreaStorage("session"),
                // sync: cotas sync, arquivo proprio, sem
                // sincronizar entre aparelhos.
                "sync" to sync,
            )
        }

    private fun persistirStorage(id: String) {
        val areas = areasDe(id)
        val instantaneos = mapOf(
            "storage.json" to areas["local"]?.instantaneo(),
            "sync.json" to areas["sync"]?.instantaneo(),
        )
        executorStorage.execute {
            for ((nome, dados) in instantaneos) {
                if (dados == null) continue
                val arquivo = File(
                    contexto.filesDir, "extensoes-dados/$id/$nome",
                )
                arquivo.parentFile?.mkdirs()
                val temporario = File(
                    arquivo.parentFile,
                    "$nome.${System.nanoTime()}.tmp",
                )
                temporario.writeText(
                    Extensoes.Json.escrever(dados), Charsets.UTF_8,
                )
                temporario.renameTo(arquivo)
            }
        }
    }

    private fun despacharStorage(
        extensao: ExtensaoInstalada,
        vivo: ContextoVivo,
        api: String,
        args: List<*>,
        ok: (Any?) -> Unit,
        erro: (String) -> Unit,
    ) {
        // storage.<area>.<metodo>
        val partes = api.split('.')
        if (partes.size != 3) return erro("Unknown API: $api")
        val area = areasDe(extensao.id)[partes[1]]
            ?: return erro("Unknown storage area: ${partes[1]}")
        when (partes[2]) {
            "get" -> ok(area.get(args.getOrNull(0)))
            "set" -> {
                val itens = (args.getOrNull(0) as? Map<*, *>)
                    ?.entries?.associate { it.key.toString() to it.value }
                    ?: emptyMap()
                val antes = area.instantaneo()
                val falha = area.set(itens)
                if (falha != null) {
                    erro(falha)
                } else {
                    persistirStorage(extensao.id)
                    notificarStorage(extensao, partes[1], antes, area)
                    ok(null)
                }
            }
            "remove" -> {
                val antes = area.instantaneo()
                area.remove(args.getOrNull(0))
                persistirStorage(extensao.id)
                notificarStorage(extensao, partes[1], antes, area)
                ok(null)
            }
            "clear" -> {
                val antes = area.instantaneo()
                area.clear()
                persistirStorage(extensao.id)
                notificarStorage(extensao, partes[1], antes, area)
                ok(null)
            }
            "getBytesInUse" -> {
                val pedido = args.getOrNull(0)
                if (pedido == null) {
                    ok(area.tamanhoBytes())
                } else {
                    val parcial = area.get(pedido)
                    ok(
                        parcial.entries.sumOf { (chave, valor) ->
                            chave.toByteArray(Charsets.UTF_8).size +
                                Extensoes.Json.escrever(valor)
                                    .toByteArray(Charsets.UTF_8).size
                        }
                    )
                }
            }
            else -> erro("Unknown API: $api")
        }
    }

    private fun notificarStorage(
        extensao: ExtensaoInstalada,
        areaNome: String,
        antes: Map<String, Any?>,
        area: Extensoes.AreaStorage,
    ) {
        val depois = area.instantaneo()
        val mudancas = mutableMapOf<String, Any?>()
        for (chave in antes.keys + depois.keys) {
            if (antes[chave] != depois[chave]) {
                mudancas[chave] = mapOf(
                    "oldValue" to antes[chave],
                    "newValue" to depois[chave],
                )
            }
        }
        if (mudancas.isEmpty()) return
        for (destino in Extensoes.Contexto.values()) {
            dispararEvento(
                extensao.id, destino, "storage.onChanged",
                listOf(mudancas, areaNome),
            )
        }
    }

    // ----------------------------------------------------- mensagens

    private fun remetenteMapa(
        extensao: ExtensaoInstalada,
        vivo: ContextoVivo,
    ): Map<String, Any?> {
        sincronizarAbas()
        val aba = vivo.abaId?.let { registroAbas.get(it) }
        return mapOf(
            "id" to extensao.id,
            "tab" to aba?.paraMapa(),
            "url" to aba?.url,
        )
    }

    private fun enviarMensagemRuntime(
        extensao: ExtensaoInstalada,
        remetente: ContextoVivo,
        mensagem: Any?,
        responder: (Any?, String?) -> Unit,
    ) {
        val destinos = Extensoes.Mensagens
            .destinatariosRuntime(remetente.contexto)
        val vivos = contextos.values.filter {
            it.extensaoId == extensao.id && it.contexto in destinos &&
                it.temOuvinteMensagem
        }
        if (vivos.isEmpty()) {
            responder(null, Extensoes.Mensagens.ERRO_SEM_OUVINTE)
            return
        }
        entregarMensagem(extensao, remetente, vivos, mensagem, responder)
    }

    private fun enviarMensagemAba(
        extensao: ExtensaoInstalada,
        remetente: ContextoVivo,
        idAba: Int,
        mensagem: Any?,
        responder: (Any?, String?) -> Unit,
    ) {
        val vivos = contextos.values.filter {
            it.extensaoId == extensao.id &&
                it.contexto == Extensoes.Contexto.CONTEUDO &&
                it.abaId == idAba && it.temOuvinteMensagem
        }
        if (vivos.isEmpty()) {
            responder(null, Extensoes.Mensagens.ERRO_SEM_OUVINTE)
            return
        }
        entregarMensagem(extensao, remetente, vivos, mensagem, responder)
    }

    private fun entregarMensagem(
        extensao: ExtensaoInstalada,
        remetente: ContextoVivo,
        destinos: List<ContextoVivo>,
        mensagem: Any?,
        responder: (Any?, String?) -> Unit,
    ) {
        val idMensagem = UUID.randomUUID().toString()
        var respondido = false
        respostasMensagem[idMensagem] = { resultado, falha ->
            if (!respondido) {
                respondido = true
                responder(resultado, falha)
            }
        }
        relogio.postDelayed({
            if (!respondido) {
                respondido = true
                respostasMensagem.remove(idMensagem)
                responder(null, Extensoes.Mensagens.ERRO_SEM_OUVINTE)
            }
        }, 30_000)
        val dados = listOf(
            mensagem,
            remetenteMapa(extensao, remetente),
            mapOf("__idMensagem" to idMensagem),
        )
        val js = "window.__gingaExtEvento && window.__gingaExtEvento(" +
            Extensoes.Json.escrever("runtime.onMessage") + "," +
            Extensoes.Json.escrever(Extensoes.Json.escrever(dados)) + ");"
        for (vivo in destinos) {
            relogio.post {
                try {
                    vivo.webView.evaluateJavascript(js, null)
                } catch (e: Exception) {
                }
            }
        }
    }

    private fun tokenDe(vivo: ContextoVivo): String? =
        contextos.entries.firstOrNull { it.value === vivo }?.key

    private fun outroExtremo(
        idPorta: String,
        remetente: ContextoVivo,
    ): List<ContextoVivo> {
        val porta = portas[idPorta] ?: return emptyList()
        val tokenRemetente = tokenDe(remetente)
        val outroToken = if (porta[2] == tokenRemetente) {
            porta[3]
        } else {
            porta[2]
        }
        return contextos.entries
            .filter { it.key == outroToken }
            .map { it.value }
    }

    private fun entregarPorta(
        idPorta: String,
        mensagem: Any?,
        remetente: ContextoVivo,
    ) {
        if (!portas.containsKey(idPorta)) return
        val destino = outroExtremo(idPorta, remetente)
        val dados = listOf(idPorta, mensagem)
        val js = "window.__gingaExtEvento && window.__gingaExtEvento(" +
            Extensoes.Json.escrever("__portaMensagem") + "," +
            Extensoes.Json.escrever(Extensoes.Json.escrever(dados)) + ");"
        for (vivo in destino) {
            relogio.post {
                try {
                    vivo.webView.evaluateJavascript(js, null)
                } catch (e: Exception) {
                }
            }
        }
    }

    private fun desconectarPorta(
        idPorta: String,
        remetente: ContextoVivo,
        erro: String?,
    ) {
        val destino = outroExtremo(idPorta, remetente)
        portas.remove(idPorta)
        val dados = listOf(idPorta, erro)
        val js = "window.__gingaExtEvento && window.__gingaExtEvento(" +
            Extensoes.Json.escrever("__portaDesconectada") + "," +
            Extensoes.Json.escrever(Extensoes.Json.escrever(dados)) + ");"
        for (vivo in destino) {
            relogio.post {
                try {
                    vivo.webView.evaluateJavascript(js, null)
                } catch (e: Exception) {
                }
            }
        }
    }

    // ----------------------------------------------------- scripting

    private fun executarScript(
        extensao: ExtensaoInstalada,
        vivo: ContextoVivo,
        injecao: Map<String, Any?>,
        responder: (Any?, String?) -> Unit,
    ) {
        val alvo = injecao["target"] as? Map<*, *>
        val idAba = (alvo?.get("tabId") as? Number)?.toInt()
            ?: retorno.abaAtivaId()
        sincronizarAbas()
        val aba = registroAbas.get(idAba)
        val url = aba?.url ?: ""
        val falha = Extensoes.validarExecucaoScript(
            extensao.manifesto, url, activeTabConcedida = false,
        )
        if (falha != null) return responder(null, falha)
        val webView = retorno.webViewDaAba(idAba)
            ?: return responder(null, "No tab with id: $idAba")

        val arquivos = (injecao["files"] as? List<*>)
            ?.mapNotNull { it as? String } ?: emptyList()
        val fonteFunc = injecao["__funcFonte"] as? String
        val argumentos = injecao["args"] as? List<*> ?: emptyList<Any?>()
        val codigoArquivos = StringBuilder()
        for (arquivo in arquivos) {
            val js = lerArquivoExtensao(extensao, arquivo)
                ?: return responder(null, "Could not load file: $arquivo")
            codigoArquivos.append(js).append("\n;\n")
        }
        if (fonteFunc == null && codigoArquivos.isEmpty()) {
            return responder(null, "No code to execute")
        }
        val token = tokenDe(vivo) ?: return responder(
            null, "Extension context gone",
        )
        val idScript = "script-" + UUID.randomUUID().toString()
        val expressao = if (fonteFunc != null) {
            "(" + fonteFunc + ").apply(null," +
                Extensoes.Json.escrever(argumentos) + ")"
        } else {
            "undefined"
        }
        val codigo = "(function(){var __id=" +
            Extensoes.Json.escrever(idScript) + ";" +
            "function __enviar(r,e){try{GingaExt.chamar(" +
            Extensoes.Json.escrever(token) +
            ",0,'__scriptResultado',JSON.stringify([__id," +
            "r===undefined?null:r,e||null]));}catch(x){}}" +
            "try{" + codigoArquivos +
            "var __r=" + expressao + ";" +
            "if(__r&&typeof __r.then==='function'){" +
            "__r.then(function(v){__enviar(v,null);}," +
            "function(e){__enviar(null,String(e&&e.message||e));});" +
            "}else{__enviar(__r,null);}}" +
            "catch(e){__enviar(null,String(e&&e.message||e));}})()"
        relogio.postDelayed({
            scriptsPendentes.remove(idScript)?.invoke(
                null, "Script execution timed out.",
            )
        }, 30_000)
        scriptsPendentes[idScript] = { resultado, falha ->
            if (falha != null) {
                responder(null, falha)
            } else {
                responder(
                    listOf(
                        mapOf(
                            "frameId" to 0,
                            "result" to resultado,
                        )
                    ),
                    null,
                )
            }
        }
        relogio.post {
            try {
                webView.evaluateJavascript(codigo, null)
            } catch (e: Exception) {
                scriptsPendentes.remove(idScript)?.invoke(
                    null, "The tab was closed.",
                )
            }
        }
    }

    // ------------------------------------------------------------ DNR

    /**
     * Regras declarativeNetRequest dinamicas: block/redirect de
     * GET via interceptacao. modifyHeaders fiel exigiria refazer
     * a requisicao (quebra POST/cookies) — fora deste incremento.
     */
    fun decidirRequisicao(url: String, metodo: String): DecisaoDnr? {
        if (metodo.uppercase() != "GET") return null
        val idsAtivas = instaladas.filter { it.ativa }
            .map { it.id }.toSet()
        val todas = (regrasDnr.entries
            .filter { it.key in idsAtivas }
            .flatMap { it.value } +
            regrasSessaoDnr.entries
                .filter { it.key in idsAtivas }
                .flatMap { it.value })
            .sortedByDescending {
                (it["priority"] as? Number)?.toInt() ?: 1
            }
        for (regra in todas) {
                val condicao = regra["condition"] as? Map<*, *> ?: continue
                val tipos = (condicao["resourceTypes"] as? List<*>)
                    ?.mapNotNull { it as? String } ?: emptyList()
                if (tipos.isNotEmpty() &&
                    "main_frame" !in tipos && "other" !in tipos
                ) {
                    continue
                }
                val regexFiltro = condicao["regexFilter"] as? String
                if (regexFiltro != null) {
                    val casa = try {
                        Regex(regexFiltro).containsMatchIn(url)
                    } catch (e: Exception) {
                        false
                    }
                    if (!casa) continue
                } else {
                    val filtro = condicao["urlFilter"] as? String
                        ?: continue
                    if (!casaFiltroUrl(filtro, url)) continue
                }
                val acao = regra["action"] as? Map<*, *> ?: continue
                when (acao["type"] as? String) {
                    "block" -> return DecisaoDnr.Bloquear
                    "redirect" -> {
                        val destino = (acao["redirect"] as? Map<*, *>)
                            ?.get("url") as? String
                        if (destino != null) {
                            return DecisaoDnr.Redirecionar(destino)
                        }
                    }
                    "allow" -> return null
                }
        }
        return null
    }

    sealed class DecisaoDnr {
        object Bloquear : DecisaoDnr()
        data class Redirecionar(val url: String) : DecisaoDnr()
    }

    /** urlFilter do DNR: ||dominio, |inicio, fim|, * curinga. */
    fun casaFiltroUrl(filtro: String, url: String): Boolean {
        var padrao = filtro
        if (padrao.startsWith("||")) {
            val resto = padrao.substring(2)
            val dominio = resto.substringBefore('/')
                .substringBefore('*').substringBefore('^')
            val host = try {
                java.net.URI(url).host?.lowercase()
            } catch (e: Exception) {
                null
            } ?: return false
            if (host != dominio && !host.endsWith(".$dominio")) return false
            padrao = "*" + resto.substring(dominio.length)
                .replace("^", "*")
            val caminho = try {
                java.net.URI(url).rawPath ?: "/"
            } catch (e: Exception) {
                "/"
            }
            return Extensoes.PadraoMatch.casaCuringa(padrao, caminho)
        }
        if (padrao.startsWith("|")) {
            return Extensoes.PadraoMatch.casaCuringa(
                padrao.substring(1) + "*", url,
            )
        }
        if (padrao.endsWith("|")) {
            return Extensoes.PadraoMatch.casaCuringa(
                "*" + padrao.dropLast(1), url,
            )
        }
        return Extensoes.PadraoMatch.casaCuringa(
            "*${padrao.replace("^", "*")}*", url,
        )
    }

    // ------------------------------------------------------- debugger

    private val sessoesDebugger = ConcurrentHashMap<Int, SessaoCdp>()

    private fun conectarDebugger(
        extensao: ExtensaoInstalada,
        idAba: Int,
        responder: (String?) -> Unit,
    ) {
        if (!depuracaoLigada) {
            responder(
                "Depuracao CDP desligada no hospedeiro. O Sandro " +
                    "precisa ligar em Menu > Extensoes (o socket " +
                    "fica acessivel a outros apps enquanto ligado)."
            )
            return
        }
        sincronizarAbas()
        val aba = registroAbas.get(idAba)
            ?: return responder("No tab with id: $idAba")
        executor.execute {
            try {
                val alvos = listarAlvosCdp()
                val alvo = Extensoes.Debugger.escolherAlvo(
                    alvos, aba.url, aba.titulo,
                ) ?: throw Exception(
                    "Alvo CDP nao encontrado ou ambiguo para a aba"
                )
                val urlWs = alvo["webSocketDebuggerUrl"] as? String
                    ?: throw Exception("Alvo sem webSocketDebuggerUrl")
                val sessao = SessaoCdp(urlWs) { metodo, params ->
                    dispararEvento(
                        extensao.id, Extensoes.Contexto.FUNDO,
                        "debugger.onEvent",
                        listOf(
                            mapOf("tabId" to idAba),
                            metodo,
                            params,
                        ),
                    )
                }
                sessao.conectar()
                sessoesDebugger.put(idAba, sessao)?.fechar()
                retorno.registrar(
                    "Extensoes: debugger anexado a aba $idAba"
                )
                relogio.post { responder(null) }
            } catch (e: Exception) {
                relogio.post {
                    responder("Failed to attach debugger: ${e.message}")
                }
            }
        }
    }

    /** GET /json no socket DevTools abstrato do proprio processo. */
    private fun listarAlvosCdp(): List<Map<String, Any?>> {
        val socket = LocalSocket()
        socket.soTimeout = 5_000
        socket.connect(
            LocalSocketAddress(
                "webview_devtools_remote_${Process.myPid()}",
                LocalSocketAddress.Namespace.ABSTRACT,
            )
        )
        socket.use { s ->
            s.outputStream.write(
                ("GET /json HTTP/1.1\r\nHost: localhost\r\n" +
                    "Connection: close\r\n\r\n")
                    .toByteArray(Charsets.UTF_8)
            )
            s.outputStream.flush()
            val buffer = ByteArray(1024 * 1024)
            var total = 0
            while (total < buffer.size) {
                val n = s.inputStream.read(
                    buffer, total, buffer.size - total,
                )
                if (n < 0) break
                total += n
            }
            val resposta = buffer.copyOf(total)
                .toString(Charsets.UTF_8)
            val corpo = resposta.substringAfter("\r\n\r\n")
            val lista = Extensoes.Json.analisar(corpo) as? List<*>
                ?: throw Exception("resposta /json inesperada")
            return lista.mapNotNull { item ->
                (item as? Map<*, *>)?.entries
                    ?.associate { it.key.toString() to it.value }
            }
        }
    }

    /**
     * Cliente WebSocket minimo para o CDP local: handshake,
     * frames de texto mascarados (cliente), leitura de frames
     * do servidor, ping/pong. Sem biblioteca externa.
     */
    private inner class SessaoCdp(
        private val urlWs: String,
        private val aoEvento: (String, Any?) -> Unit,
    ) {
        private var socket: LocalSocket? = null
        private val proximoId = java.util.concurrent.atomic.AtomicInteger(1)
        private val pendentes =
            ConcurrentHashMap<Int, (Any?, String?) -> Unit>()
        @Volatile private var aberta = false

        fun conectar() {
            // ws://localhost/devtools/page/<id> no socket abstrato.
            val caminho = urlWs.substringAfter("://")
                .substringAfter('/', "/")
                .let { "/$it" }
            val s = LocalSocket()
            s.soTimeout = 5_000
            s.connect(
                LocalSocketAddress(
                    "webview_devtools_remote_${Process.myPid()}",
                    LocalSocketAddress.Namespace.ABSTRACT,
                )
            )
            socket = s
            val chave = Base64.encodeToString(
                ByteArray(16).also { SecureRandom().nextBytes(it) },
                Base64.NO_WRAP,
            )
            val pedido = "GET $caminho HTTP/1.1\r\n" +
                "Host: localhost\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $chave\r\n" +
                "Sec-WebSocket-Version: 13\r\n\r\n"
            s.outputStream.write(pedido.toByteArray(Charsets.UTF_8))
            s.outputStream.flush()
            val cabecalho = lerCabecalho(s)
            if (!cabecalho.contains("101")) {
                throw Exception("handshake CDP recusado")
            }
            // Timeout era so do handshake; sessao ociosa vive.
            s.soTimeout = 0
            aberta = true
            executor.execute { lerFrames(s) }
        }

        private fun lerCabecalho(s: LocalSocket): String {
            val sb = StringBuilder()
            var anterior = ""
            while (!anterior.endsWith("\r\n\r\n")) {
                val b = s.inputStream.read()
                if (b < 0) break
                sb.append(b.toChar())
                anterior = sb.toString().takeLast(4)
                if (sb.length > 8192) break
            }
            return sb.toString()
        }

        fun comando(
            metodo: String,
            params: Map<*, *>?,
            responder: (Any?, String?) -> Unit,
        ) {
            if (!aberta) {
                responder(null, "Debugger session closed")
                return
            }
            val id = proximoId.getAndIncrement()
            val paramsMapa = params?.entries
                ?.associate { it.key.toString() to it.value }
            val (comando, erro) = Extensoes.Debugger.montarComando(
                id, metodo, paramsMapa,
            )
            if (comando == null) {
                responder(null, erro)
                return
            }
            pendentes[id] = responder
            relogio.postDelayed({
                pendentes.remove(id)?.invoke(
                    null, "CDP command timed out: $metodo",
                )
            }, 30_000)
            executor.execute {
                try {
                    enviarFrame(comando.toByteArray(Charsets.UTF_8))
                } catch (e: Exception) {
                    pendentes.remove(id)?.invoke(
                        null, "CDP send failed: ${e.message}",
                    )
                }
            }
        }

        private fun enviarFrame(dados: ByteArray) {
            val s = socket ?: throw Exception("socket fechado")
            val mascara = ByteArray(4).also { SecureRandom().nextBytes(it) }
            val saida = s.outputStream
            synchronized(saida) {
                saida.write(0x81) // FIN + texto
                when {
                    dados.size < 126 ->
                        saida.write(0x80 or dados.size)
                    dados.size < 65536 -> {
                        saida.write(0x80 or 126)
                        saida.write(dados.size shr 8)
                        saida.write(dados.size and 0xff)
                    }
                    else -> {
                        saida.write(0x80 or 127)
                        for (i in 7 downTo 0) {
                            saida.write(
                                (dados.size.toLong() shr (i * 8)).toInt() and 0xff
                            )
                        }
                    }
                }
                saida.write(mascara)
                for (i in dados.indices) {
                    saida.write(dados[i].toInt() xor mascara[i % 4].toInt())
                }
                saida.flush()
            }
        }

        private fun lerFrames(s: LocalSocket) {
            val entrada = s.inputStream
            val fragmentos = java.io.ByteArrayOutputStream()
            try {
                while (aberta) {
                    val b0 = entrada.read()
                    if (b0 < 0) break
                    val b1 = entrada.read()
                    if (b1 < 0) break
                    val fin = b0 and 0x80 != 0
                    val opcode = b0 and 0x0f
                    var tamanho = (b1 and 0x7f).toLong()
                    if (tamanho == 126L) {
                        tamanho = ((entrada.read() shl 8) or entrada.read())
                            .toLong()
                    } else if (tamanho == 127L) {
                        tamanho = 0
                        repeat(8) {
                            tamanho = (tamanho shl 8) or entrada.read().toLong()
                        }
                    }
                    if (tamanho < 0 || tamanho > 32 * 1024 * 1024) break
                    val mascarado = b1 and 0x80 != 0
                    val mascara = if (mascarado) {
                        ByteArray(4).also { m ->
                            var l = 0
                            while (l < 4) {
                                val n = entrada.read(m, l, 4 - l)
                                if (n < 0) break
                                l += n
                            }
                        }
                    } else {
                        null
                    }
                    val dados = ByteArray(tamanho.toInt())
                    var lidos = 0
                    while (lidos < dados.size) {
                        val n = entrada.read(dados, lidos, dados.size - lidos)
                        if (n < 0) break
                        lidos += n
                    }
                    if (lidos < dados.size) break
                    if (mascara != null) {
                        for (i in dados.indices) {
                            dados[i] = (dados[i].toInt() xor
                                mascara[i % 4].toInt()).toByte()
                        }
                    }
                    when (opcode) {
                        0x9 -> enviarFrameControle(0x8A, dados)
                        0x8 -> break
                        0x1, 0x0 -> {
                            fragmentos.write(dados)
                            if (fin) {
                                tratarMensagem(
                                    fragmentos.toByteArray()
                                        .toString(Charsets.UTF_8)
                                )
                                fragmentos.reset()
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                // sessao caiu; pendentes recebem erro abaixo
            } finally {
                aberta = false
                for ((_, responder) in pendentes) {
                    responder(null, "Debugger session closed")
                }
                pendentes.clear()
            }
        }

        private fun enviarFrameControle(opcode: Int, dados: ByteArray) {
            val s = socket ?: return
            val mascara = ByteArray(4).also {
                SecureRandom().nextBytes(it)
            }
            synchronized(s.outputStream) {
                s.outputStream.write(opcode)
                s.outputStream.write(0x80 or dados.size.coerceAtMost(125))
                s.outputStream.write(mascara)
                for (i in 0 until dados.size.coerceAtMost(125)) {
                    s.outputStream.write(
                        dados[i].toInt() xor mascara[i % 4].toInt()
                    )
                }
                s.outputStream.flush()
            }
        }

        private fun tratarMensagem(texto: String) {
            val mensagem = Extensoes.Debugger.lerMensagem(texto) ?: return
            if (mensagem.id != null) {
                pendentes.remove(mensagem.id)?.invoke(
                    mensagem.resultado, mensagem.erro,
                )
            } else if (mensagem.eventoMetodo != null) {
                aoEvento(mensagem.eventoMetodo, mensagem.eventoParams)
            }
        }

        fun fechar() {
            aberta = false
            try {
                socket?.close()
            } catch (e: Exception) {
                // ja fechado
            }
        }
    }

    // --------------------------------------------------------- abas

    /** Espelha as abas reais no registro (grupos preservados). */
    private fun sincronizarAbas() {
        val reais = retorno.abasReais()
        val gruposPorAba = registroAbas.abas.associate {
            it.id to it.grupoId
        }
        registroAbas.abas.clear()
        registroAbas.abas.addAll(reais)
        for (aba in registroAbas.abas) {
            aba.grupoId = gruposPorAba[aba.id] ?: aba.grupoId
        }
    }

    /** Clique no botao da extensao (action.onClicked). */
    fun clicarAcao(extensao: ExtensaoInstalada) {
        if (!extensao.ativa) {
            retorno.avisar("Extensao desligada")
            return
        }
        sincronizarAbas()
        val ativa = registroAbas.ativa()
        val popup = extensao.manifesto.popupAcao
        if (popup != null) {
            // Com popup, o Chrome nao dispara onClicked.
            retorno.abrirPainel(
                extensao, popup, Extensoes.Contexto.POPUP,
            )
            return
        }
        dispararEvento(
            extensao.id, Extensoes.Contexto.FUNDO, "action.onClicked",
            listOf(ativa?.paraMapa()),
        )
        val painel = caminhoPainelPorExtensao[extensao.id]
            ?: extensao.manifesto.paginaPainelLateral
        if (painel != null) {
            retorno.abrirPainel(extensao, painel)
        }
    }

    fun seloAtual(): String = seloAcao

    /** WebView de painel/popup com a ponte instalada. */
    fun webViewParaPagina(
        extensao: ExtensaoInstalada,
        caminho: String,
        contextoTipo: Extensoes.Contexto,
    ): WebView {
        val webView = novaWebViewExtensao(extensao)
        val token = registrarContexto(
            extensao.id, contextoTipo, webView, null,
        )
        // Ponte injetada ao servir o HTML (servirArquivoExtensao).
        webView.loadUrl(origem(extensao.id) + caminho)
        return webView
    }
}
