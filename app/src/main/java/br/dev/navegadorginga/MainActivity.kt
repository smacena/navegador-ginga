package br.dev.navegadorginga

import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.MediaStore
import android.os.SystemClock
import android.os.Looper
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import android.app.Dialog
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.view.ViewGroup
import android.view.Window
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock

/**
 * Navegador do Ginga: navegador leve do Sandro (uma aba, WebView do
 * sistema, perfil proprio) com um servidor de controle que so existe
 * durante a sessao de 30 minutos que ele abre no interruptor.
 *
 * Tres modos de leitura para o Ginga, do mais leve ao mais completo:
 * 1) extracao em Rust sem navegador; 2) WebView enxuto sem imagens,
 * midia, fontes nem rastreadores; 3) interacao visivel nesta tela.
 */
class MainActivity : Activity() {

    private lateinit var webView: WebView
    private lateinit var barraEndereco: EditText
    private lateinit var progresso: ProgressBar
    private lateinit var interruptor: Switch
    private lateinit var textoSessao: TextView

    private var webViewRapido: WebView? = null

    // Predictive back (API 33+): callback nativo registrado so
    // enquanto o WebView tem para onde voltar; sem historico, o
    // sistema faz o padrao (fecha, com a animacao dele). Tipo Any
    // para nao referenciar a classe em API < 33.
    private var callbackVoltar: Any? = null
    private var callbackVoltarRegistrado = false
    private lateinit var recipienteWebView: FrameLayout
    private val sessao = Logic.Sessao()

    // Cache da pagina visivel, atualizado so nos callbacks (UI
    // thread): comando e ferramenta nunca leem webView.url/title
    // fora da UI thread.
    @Volatile private var urlAtual: String = ""
    @Volatile private var tituloAtual: String = ""

    // Comandos que tocam WebView/mapa rodam um de cada vez; status
    // le o cache e nao espera na fila.
    private val travaComandos = ReentrantLock()

    // Ferramentas manuais: executor unico com trava "ja rodando".
    private val executorFerramentas = Executors.newSingleThreadExecutor { fio ->
        Thread(fio, "ginga-ferramentas").apply { isDaemon = true }
    }
    private val ferramentaRodando = AtomicBoolean(false)

    // Cache curto de DNS conferido (anti DNS-rebinding nos modos
    // 2/3): host -> (quando vence, publico?).
    private val cacheDns = ConcurrentHashMap<String, Pair<Long, Boolean>>()
    private var ignorarInterruptor = false
    private val relogio = Handler(Looper.getMainLooper())
    private val registro = ArrayDeque<String>()

    @Volatile
    private var carregando = false

    @Volatile
    private var carregandoRapido = false

    // Ultima leitura (modo 2 ou 3): id curto -> rotulo, para o clique
    // sensivel confirmar mesmo quando o comando vem so com o id, e
    // para transferir clique/digitacao do modo 2 para a tela visivel.
    @Volatile private var mapaElementos: Map<String, String> = emptyMap()
    @Volatile private var origemMapa: Int = 3
    @Volatile private var urlMapa: String = ""

    private val servidor = ControlServer(
        sessaoAtiva = { sessao.ativa(SystemClock.elapsedRealtime()) },
        geracaoSessao = { sessao.geracao },
        sessaoValida = { geracao ->
            sessao.valida(geracao, SystemClock.elapsedRealtime())
        },
        executar = { pedido, geracao -> executarComando(pedido, geracao) },
        registrar = { mensagem -> registrar(mensagem) },
    )

    private fun sessaoOk(geracao: Long): Boolean =
        sessao.valida(geracao, SystemClock.elapsedRealtime())

    private fun erroSessao(): JSONObject = JSONObject().put("ok", false)
        .put("erro", "sessao de controle encerrada ou trocada")

    // ------------------------------------------------------------ UI

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        montarInterface()
        configurarWebView()
        carregarRegistro()
        tratarIntent(intent)
        atualizarCallbackVoltar()
        if (urlAtual.isBlank()) {
            webView.loadUrl("about:blank")
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        tratarIntent(intent)
    }


    // ------------------------------------------------- tema / visual
    //
    // Interface programatica leve, sem biblioteca: cores proprias,
    // claro/escuro seguindo o sistema, icones vetoriais proprios.

    private val escuro: Boolean
        get() = (resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private val corFundo get() = if (escuro) 0xFF121417.toInt() else 0xFFF4F6F8.toInt()
    private val corSuperficie get() = if (escuro) 0xFF1D2026.toInt() else 0xFFFFFFFF.toInt()
    private val corTexto get() = if (escuro) 0xFFF2F3F5.toInt() else 0xFF17191D.toInt()
    private val corSuave get() = if (escuro) 0xFFA7ADB8.toInt() else 0xFF5C6572.toInt()
    private val corBorda get() = if (escuro) 0xFF2C3038.toInt() else 0xFFE1E6EC.toInt()
    private val corDestaque get() = if (escuro) 0xFF35C4A5.toInt() else 0xFF0E7C66.toInt()
    private val corDestaqueFundo get() = if (escuro) 0xFF173B33.toInt() else 0xFFE2F2ED.toInt()

    private fun dp(valor: Int): Int =
        (valor * resources.displayMetrics.density).toInt()

    private fun fundoArredondado(cor: Int, raio: Int, borda: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(cor)
            cornerRadius = dp(raio).toFloat()
            if (borda != null) setStroke(dp(1), borda)
        }

    /** Ripple/foco do tema para alvos tocaveis. */
    private fun fundoRipple(): android.graphics.drawable.Drawable? {
        val valor = android.util.TypedValue()
        return if (theme.resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless, valor, true
            )
        ) {
            getDrawable(valor.resourceId)
        } else {
            null
        }
    }

    private fun botaoIcone(icone: Int, descricao: String, acao: () -> Unit): ImageButton =
        ImageButton(this).apply {
            setImageResource(icone)
            setColorFilter(corTexto)
            contentDescription = descricao
            background = fundoRipple()
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            setOnClickListener { acao() }
        }

    private fun textoEstilo(
        texto: String, tamanho: Float, cor: Int, negrito: Boolean = false,
    ): TextView = TextView(this).apply {
        text = texto
        textSize = tamanho
        setTextColor(cor)
        if (negrito) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        includeFontPadding = false
    }

    /** Dialogo no padrao visual do app (nada de dialogo cru). */
    private fun dialogoPadrao(
        titulo: String,
        mensagem: String? = null,
        conteudo: View? = null,
        botoes: List<Triple<String, Boolean, () -> Unit>>,
        aoCancelar: (() -> Unit)? = null,
    ): Dialog {
        val dialogo = Dialog(this)
        dialogo.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val caixa = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = fundoArredondado(corSuperficie, 20)
            setPadding(dp(24), dp(22), dp(24), dp(16))
        }
        caixa.addView(textoEstilo(titulo, 19f, corTexto, negrito = true))
        if (!mensagem.isNullOrBlank()) {
            caixa.addView(textoEstilo(mensagem, 15f, corSuave).apply {
                setPadding(0, dp(10), 0, 0)
                setLineSpacing(0f, 1.25f)
            })
        }
        if (conteudo != null) {
            caixa.addView(conteudo.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(16) }
            })
        }
        val linhaBotoes = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, dp(20), 0, 0)
        }
        for ((rotulo, principal, acao) in botoes) {
            linhaBotoes.addView(Button(this).apply {
                text = rotulo
                isAllCaps = false
                textSize = 15f
                minHeight = dp(48)
                setPadding(dp(18), 0, dp(18), 0)
                if (principal) {
                    background = fundoArredondado(corDestaque, 24)
                    setTextColor(if (escuro) 0xFF06231C.toInt() else 0xFFFFFFFF.toInt())
                } else {
                    background = fundoArredondado(corSuperficie, 24, corBorda)
                    setTextColor(corTexto)
                }
                val margem = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)
                ).apply { leftMargin = dp(10) }
                layoutParams = margem
                setOnClickListener { dialogo.dismiss(); acao() }
            })
        }
        caixa.addView(linhaBotoes)
        dialogo.setContentView(caixa)
        dialogo.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(
                (resources.displayMetrics.widthPixels * 0.92).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        if (aoCancelar != null) dialogo.setOnCancelListener { aoCancelar() }
        return dialogo
    }

    private fun montarInterface() {
        val raiz = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(corFundo)
        }

        // Barra superior: navegacao, endereco arredondado, acoes.
        val barra = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(corSuperficie)
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }
        barra.addView(botaoIcone(R.drawable.ic_voltar, "Voltar") {
            if (webView.canGoBack()) webView.goBack()
        })
        barra.addView(botaoIcone(R.drawable.ic_avancar, "Avancar") {
            if (webView.canGoForward()) webView.goForward()
        })
        barra.addView(botaoIcone(R.drawable.ic_recarregar, "Recarregar") {
            webView.reload()
        })
        barraEndereco = EditText(this).apply {
            hint = "Endereco ou busca"
            contentDescription = "Endereco ou busca"
            isSingleLine = true
            textSize = 15f
            setTextColor(corTexto)
            setHintTextColor(corSuave)
            background = fundoArredondado(corFundo, 24, corBorda)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            imeOptions = EditorInfo.IME_ACTION_GO
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { leftMargin = dp(4); rightMargin = dp(4) }
            setOnEditorActionListener { _, acao, evento ->
                if (acao == EditorInfo.IME_ACTION_GO ||
                    (evento?.keyCode == KeyEvent.KEYCODE_ENTER &&
                        evento.action == KeyEvent.ACTION_DOWN)
                ) {
                    abrirEndereco(text.toString())
                    true
                } else {
                    false
                }
            }
        }
        barra.addView(barraEndereco)
        barra.addView(botaoIcone(R.drawable.ic_compartilhar, "Compartilhar link") {
            compartilhar()
        })
        barra.addView(botaoIcone(R.drawable.ic_menu, "Menu") { mostrarMenu() })
        raiz.addView(barra)

        // Linha do controle: interruptor, estado e tempo.
        val linhaSessao = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(corSuperficie)
            setPadding(dp(16), dp(2), dp(12), dp(8))
        }
        interruptor = Switch(this).apply {
            text = "Controle do Ginga"
            minHeight = dp(48)
            textSize = 15f
            setTextColor(corTexto)
            setOnCheckedChangeListener { _, ligado ->
                if (ignorarInterruptor) return@setOnCheckedChangeListener
                if (ligado) escolherDuracao(abrir = true)
                else fecharSessao("interruptor desligado")
            }
        }
        linhaSessao.addView(interruptor)
        textoSessao = TextView(this).apply {
            text = "desligado"
            textSize = 14f
            setTextColor(corSuave)
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
            setPadding(dp(12), 0, dp(8), 0)
        }
        linhaSessao.addView(textoSessao)
        linhaSessao.addView(Button(this).apply {
            text = "Tempo"
            isAllCaps = false
            textSize = 14f
            minHeight = dp(48)
            setPadding(dp(16), 0, dp(16), 0)
            background = fundoArredondado(corSuperficie, 20, corBorda)
            setTextColor(corDestaque)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)
            )
            setOnClickListener {
                if (sessao.ativa(SystemClock.elapsedRealtime())) {
                    escolherDuracao(abrir = false)
                } else {
                    avisar("Ligue o Controle do Ginga para escolher o tempo")
                }
            }
        })
        raiz.addView(linhaSessao)

        progresso = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            progressTintList = android.content.res.ColorStateList.valueOf(corDestaque)
            progressBackgroundTintList =
                android.content.res.ColorStateList.valueOf(corBorda)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(3)
            )
        }
        raiz.addView(progresso)

        recipienteWebView = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        recipienteWebView.addView(webView)
        raiz.addView(recipienteWebView)
        setContentView(raiz)
    }

    /** Ajustes explicitos, iguais nos modos 2 e 3. */
    private fun aplicarAjustes(view: WebView, rapido: Boolean) {
        val ajustes = view.settings
        ajustes.javaScriptEnabled = true
        ajustes.domStorageEnabled = true
        ajustes.setSupportZoom(true)
        ajustes.builtInZoomControls = true
        ajustes.displayZoomControls = false
        ajustes.loadWithOverviewMode = true
        ajustes.useWideViewPort = true
        ajustes.mediaPlaybackRequiresUserGesture = true
        ajustes.cacheMode = WebSettings.LOAD_DEFAULT
        ajustes.allowFileAccess = false
        ajustes.allowContentAccess = false
        @Suppress("DEPRECATION")
        ajustes.allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        ajustes.allowUniversalAccessFromFileURLs = false
        ajustes.javaScriptCanOpenWindowsAutomatically = false
        ajustes.setSupportMultipleWindows(false)
        // Sem permissao Android de camera/microfone/localizacao no
        // manifesto, conceder ao site seria ineficaz: nega direto,
        // com registro. Decisao pendente do Sandro (README).
        ajustes.setGeolocationEnabled(false)
        ajustes.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        ajustes.safeBrowsingEnabled = true
        if (rapido) {
            ajustes.loadsImagesAutomatically = false
            ajustes.blockNetworkImage = true
        }
    }

    /**
     * DNS do host nao pode apontar para rede interna (rebinding),
     * com cache curto. Chamado de shouldInterceptRequest (fora da
     * UI thread) e dos comandos programaticos. Limite conhecido:
     * WebSocket nao passa por shouldInterceptRequest e nao e
     * interceptado; a barreira cobre HTTP/HTTPS.
     */
    private fun dnsPublicoComCache(url: String): Boolean {
        val host = try {
            java.net.URI(url).host?.lowercase()?.trimEnd('.')
        } catch (e: Exception) {
            null
        } ?: return false
        if (Logic.hostPrivadoOuLocal(host)) return false
        // IP literal publico ja passou na checagem acima.
        if (host.all { it.isDigit() || it == '.' } || host.contains(':')) return true
        val agora = SystemClock.elapsedRealtime()
        cacheDns[host]?.let { (vence, publico) ->
            if (vence > agora) return publico
        }
        val publico = Core.dnsPublico(url)
        if (cacheDns.size > 256) cacheDns.clear()
        cacheDns[host] = (agora + 60_000) to publico
        return publico
    }

    private fun respostaBloqueada(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    private fun configurarWebView() {
        aplicarAjustes(webView, rapido = false)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                pedido: WebResourceRequest?,
            ): Boolean {
                val url = pedido?.url?.toString().orEmpty()
                // So http/https publico navega; file:, content:,
                // javascript:, intent: e rede interna ficam fora.
                if (url == "about:blank" || Logic.urlPermitida(url)) return false
                registrar("Navegacao bloqueada: ${Logic.urlParaRegistro(url)}")
                return true
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: android.webkit.SslErrorHandler?,
                erro: android.net.http.SslError?,
            ) {
                // Erro de certificado nunca e ignorado.
                handler?.cancel()
                registrar("Erro de certificado; pagina bloqueada")
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                pedido: WebResourceRequest?,
            ): WebResourceResponse? {
                // Pagina publica nao usa o celular como ponte para a
                // rede interna via subrecurso/fetch, nem por DNS que
                // resolve para dentro (rebinding).
                val url = pedido?.url?.toString().orEmpty()
                if (url.startsWith("http") &&
                    (!Logic.urlPermitida(url) || !dnsPublicoComCache(url))
                ) {
                    return respostaBloqueada()
                }
                return null
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                carregando = true
                urlAtual = url.orEmpty()
                runOnUiThread {
                    progresso.visibility = View.VISIBLE
                    if (!barraEndereco.isFocused) barraEndereco.setText(url.orEmpty())
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                carregando = false
                urlAtual = url.orEmpty()
                tituloAtual = view?.title.orEmpty().take(300)
                CookieManager.getInstance().flush()
                runOnUiThread {
                    atualizarCallbackVoltar()
                    progresso.visibility = View.GONE
                    if (!barraEndereco.isFocused) barraEndereco.setText(url.orEmpty())
                }
            }

            override fun doUpdateVisitedHistory(
                view: WebView?,
                url: String?,
                isReload: Boolean,
            ) {
                if (!url.isNullOrBlank()) urlAtual = url
                runOnUiThread { atualizarCallbackVoltar() }
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detalhe: RenderProcessGoneDetail?,
            ): Boolean {
                // Processo de renderizacao morreu: troca o WebView
                // em vez de derrubar o app.
                registrar("Processo da pagina morreu; navegador reaberto")
                runOnUiThread { recriarWebView() }
                return true
            }
        }
        webView.webChromeClient = clienteChrome()
        webView.setDownloadListener { url, agente, disposicao, tipo, _ ->
            if (!Logic.urlPermitida(url)) {
                registrar("Download bloqueado: ${Logic.urlParaRegistro(url)}")
                return@setDownloadListener
            }
            val nome = URLUtil.guessFileName(url, disposicao, tipo)
                .replace(Regex("[^A-Za-z0-9._-]"), "_").take(120)
            val origem = Logic.urlParaRegistro(url)
            threadConfirmacao(
                "Baixar o arquivo \"$nome\"\n\nOrigem: $origem\n\nBaixar?"
            ) { aprovado ->
                if (aprovado) baixar(url, nome, agente)
                registrar("Download de $origem " + if (aprovado) "aprovado" else "negado")
            }
        }
    }

    private fun recriarWebView() {
        try {
            recipienteWebView.removeView(webView)
            webView.destroy()
        } catch (e: Exception) {
            // segue para o novo
        }
        urlAtual = ""
        tituloAtual = ""
        carregando = false
        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        recipienteWebView.addView(webView)
        configurarWebView()
        webView.loadUrl("about:blank")
        atualizarCallbackVoltar()
        avisar("A pagina travou e o navegador foi reaberto")
    }

    private fun clienteChrome(): WebChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, novoProgresso: Int) {
            runOnUiThread { progresso.progress = novoProgresso }
        }

        override fun onReceivedTitle(view: WebView?, titulo: String?) {
            tituloAtual = titulo.orEmpty().take(300)
        }

        override fun onPermissionRequest(pedido: PermissionRequest) {
            // Sem permissao Android correspondente, conceder nao
            // funcionaria: nega direto e registra (decisao pendente).
            pedido.deny()
            registrar(
                "Permissao de site negada: ${Logic.urlParaRegistro(pedido.origin.toString())}"
            )
        }

        override fun onGeolocationPermissionsShowPrompt(
            origem: String,
            callback: GeolocationPermissions.Callback,
        ) {
            callback.invoke(origem, false, false)
            registrar("Localizacao negada: ${Logic.urlParaRegistro(origem)}")
        }

        override fun onJsAlert(
            view: WebView?,
            url: String?,
            mensagem: String?,
            resultado: JsResult?,
        ): Boolean {
            // Alert nao trava a UI: mostra curto e confirma.
            avisar(mensagem.orEmpty().take(200))
            registrar("Alerta da pagina: ${Logic.urlParaRegistro(url)}")
            resultado?.confirm()
            return true
        }

        override fun onJsConfirm(
            view: WebView?,
            url: String?,
            mensagem: String?,
            resultado: JsResult?,
        ): Boolean {
            // Confirm da pagina e negado sem dialogo: quem confirma
            // acao sensivel e o Sandro, no dialogo do app.
            registrar("Confirmacao da pagina negada: ${Logic.urlParaRegistro(url)}")
            resultado?.cancel()
            return true
        }

        override fun onJsPrompt(
            view: WebView?,
            url: String?,
            mensagem: String?,
            padrao: String?,
            resultado: JsPromptResult?,
        ): Boolean {
            registrar("Prompt da pagina negado: ${Logic.urlParaRegistro(url)}")
            resultado?.cancel()
            return true
        }

        override fun onShowFileChooser(
            view: WebView?,
            caminho: ValueCallback<Array<Uri>>?,
            parametros: FileChooserParams?,
        ): Boolean {
            // Upload esta fora do prototipo.
            caminho?.onReceiveValue(null)
            Toast.makeText(
                this@MainActivity,
                "Upload de arquivo ainda nao e suportado",
                Toast.LENGTH_SHORT,
            ).show()
            return true
        }
    }

    private fun baixar(url: String, nome: String, agente: String?) {
        try {
            val pedido = DownloadManager.Request(Uri.parse(url))
                .setTitle(nome)
                .setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, nome)
            if (!agente.isNullOrBlank()) pedido.addRequestHeader("User-Agent", agente)
            // Cookie so em https. Limite: se o DownloadManager
            // seguir redirect https -> http, o cabecalho pode ir
            // junto; nao ha como interceptar esse salto aqui.
            if (url.startsWith("https://")) {
                val cookies = CookieManager.getInstance().getCookie(url)
                if (!cookies.isNullOrBlank()) pedido.addRequestHeader("Cookie", cookies)
            }
            (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(pedido)
        } catch (e: Exception) {
            registrar("Download falhou")
        }
    }

    private fun abrirEndereco(entrada: String) {
        val url = Logic.normalizarEndereco(entrada)
        if (url != "about:blank" && !Logic.urlPermitida(url)) {
            avisar("Endereco bloqueado: so http/https publico")
            registrar("Endereco bloqueado: ${Logic.urlParaRegistro(url)}")
            return
        }
        webView.loadUrl(url)
        barraEndereco.clearFocus()
    }

    private fun compartilhar() {
        val url = urlAtual
        if (url.isBlank() || url == "about:blank") {
            avisar("Abra uma pagina antes de compartilhar")
            return
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
            putExtra(Intent.EXTRA_SUBJECT, tituloAtual)
        }
        startActivity(Intent.createChooser(intent, "Compartilhar link"))
    }

    private fun tratarIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString?.let { url ->
                if (Logic.urlPermitida(url)) {
                    webView.loadUrl(url)
                } else {
                    registrar("Link externo bloqueado: ${Logic.urlParaRegistro(url)}")
                }
            }
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let { texto ->
                // Mesma checagem do VIEW: texto compartilhado nao
                // vira ponte para rede interna nem esquema estranho.
                val url = Logic.normalizarEndereco(texto)
                if (Logic.urlPermitida(url)) {
                    webView.loadUrl(url)
                } else {
                    registrar("Texto compartilhado bloqueado: ${Logic.urlParaRegistro(url)}")
                }
            }
        }
    }

    /**
     * Voltar do sistema, sem AndroidX:
     * - API 33+: OnBackInvokedCallback nativo, registrado apenas
     *   enquanto ha historico no WebView (atualizarCallbackVoltar).
     *   Sem historico nao ha callback e o sistema fecha o app com
     *   a animacao preditiva dele. E o unico caminho no Android 16
     *   (API 36), que nao chama mais onBackPressed nem manda a
     *   tecla de voltar.
     * - API 26-32: onBackPressed abaixo, que o sistema ainda chama
     *   nessas versoes (enableOnBackInvokedCallback so vale de 33+).
     */
    private fun atualizarCallbackVoltar() {
        if (Build.VERSION.SDK_INT < 33) return
        val podeVoltar = ::webView.isInitialized && webView.canGoBack()
        if (podeVoltar && !callbackVoltarRegistrado) {
            val callback = OnBackInvokedCallback {
                if (::webView.isInitialized && webView.canGoBack()) {
                    webView.goBack()
                    // Historico muda de forma assincrona; confere de
                    // novo para desregistrar se chegou ao inicio.
                    relogio.post { atualizarCallbackVoltar() }
                } else {
                    finish()
                }
            }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback,
            )
            callbackVoltar = callback
            callbackVoltarRegistrado = true
        } else if (!podeVoltar && callbackVoltarRegistrado) {
            (callbackVoltar as? OnBackInvokedCallback)?.let {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
            callbackVoltar = null
            callbackVoltarRegistrado = false
        }
    }

    // Suppress pontual e justificado: a migracao foi feita (callback
    // nativo de 33+); este override so e chamado pelo sistema em
    // API 26-32, onde nao existe OnBackInvokedCallback.
    @SuppressLint("GestureBackNavigation")
    @Deprecated("So API 26-32; de 33+ vale o OnBackInvokedCallback")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        cancelarConfirmacaoPendente()
        servidor.parar()
        sessao.fechar()
        executorFerramentas.shutdownNow()
        webViewRapido?.destroy()
        webView.destroy()
        super.onDestroy()
    }

    // -------------------------------------------------------- sessao

    private fun preferenciaDuracao(): Int =
        getSharedPreferences("ginga", MODE_PRIVATE)
            .getInt("duracao_sessao_min", Logic.SESSAO_PADRAO_MIN)

    private fun salvarPreferenciaDuracao(minutos: Int) {
        getSharedPreferences("ginga", MODE_PRIVATE).edit()
            .putInt("duracao_sessao_min", minutos).apply()
    }

    /**
     * Ele escolhe o tempo exato que quiser (horas e minutos livres,
     * ou ate desligar), ao ligar e com a sessao aberta. A ultima
     * escolha vem preenchida como sugestao editavel. So o toque
     * fisico dele chega aqui; comando remoto nao altera o tempo.
     */
    private fun escolherDuracao(abrir: Boolean) {
        val salvo = preferenciaDuracao()
        val minutosSugeridos = if (salvo == Logic.SESSAO_SEM_PRAZO) {
            Logic.SESSAO_PADRAO_MIN
        } else {
            salvo
        }
        val campoHoras = EditText(this).apply {
            hint = "horas"
            textSize = 17f
            setTextColor(corTexto)
            setHintTextColor(corSuave)
            background = fundoArredondado(corFundo, 14, corBorda)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            gravity = Gravity.CENTER
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText((minutosSugeridos / 60).toString())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val campoMinutos = EditText(this).apply {
            hint = "minutos"
            textSize = 17f
            setTextColor(corTexto)
            setHintTextColor(corSuave)
            background = fundoArredondado(corFundo, 14, corBorda)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            gravity = Gravity.CENTER
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText((minutosSugeridos % 60).toString())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        campoHoras.contentDescription = "Horas da sessao"
        campoMinutos.contentDescription = "Minutos da sessao"
        campoHoras.minHeight = dp(48)
        campoMinutos.minHeight = dp(48)
        fun colunaTempo(rotulo: String, campo: EditText): LinearLayout =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                )
                addView(textoEstilo(rotulo, 13f, corSuave, negrito = true).apply {
                    setPadding(dp(4), 0, 0, dp(6))
                })
                campo.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
                addView(campo)
            }
        val linhaTempo = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(colunaTempo("Horas", campoHoras))
            addView(TextView(this@MainActivity).apply {
                text = "  :  "
                setPadding(0, dp(30), 0, 0)
            })
            addView(colunaTempo("Minutos", campoMinutos))
        }
        val semPrazo = CheckBox(this).apply {
            text = "Ate eu desligar (sem prazo)"
            minHeight = dp(48)
            textSize = 15f
            setTextColor(corTexto)
            buttonTintList = android.content.res.ColorStateList.valueOf(corDestaque)
            isChecked = salvo == Logic.SESSAO_SEM_PRAZO
            setPadding(0, dp(14), 0, 0)
        }
        val caixa = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(linhaTempo)
            addView(semPrazo)
        }

        fun minutosDigitados(): Int? {
            if (semPrazo.isChecked) return Logic.SESSAO_SEM_PRAZO
            // Long: "999999999 horas" nao estoura horas*60.
            val horas = campoHoras.text.toString().trim().toLongOrNull() ?: 0L
            val minutos = campoMinutos.text.toString().trim().toLongOrNull() ?: 0L
            return Logic.minutosDigitadosValidos(horas, minutos)
        }
        fun aplicar(estender: Boolean) {
            val minutos = minutosDigitados()
            if (minutos == null) {
                avisar("Tempo invalido: digite mais que zero (maximo 30 dias)")
                if (abrir) {
                    ignorarInterruptor = true
                    interruptor.isChecked = false
                    ignorarInterruptor = false
                    textoSessao.text = "desligado"
                }
                return
            }
            salvarPreferenciaDuracao(minutos)
            when {
                abrir -> abrirSessao(minutos)
                estender && minutos != Logic.SESSAO_SEM_PRAZO -> {
                    sessao.estender(minutos, SystemClock.elapsedRealtime())
                    registrar(
                        "Sandro estendeu a sessao por " + Logic.rotuloDuracao(minutos)
                    )
                    atualizarTextoSessao()
                }
                else -> {
                    sessao.definirDuracao(minutos, SystemClock.elapsedRealtime())
                    registrar(
                        "Sandro trocou o tempo da sessao para " +
                            Logic.rotuloDuracao(minutos)
                    )
                    atualizarTextoSessao()
                }
            }
        }

        val botoes = mutableListOf<Triple<String, Boolean, () -> Unit>>()
        botoes.add(Triple("Cancelar", false) {
            if (abrir) {
                ignorarInterruptor = true
                interruptor.isChecked = false
                ignorarInterruptor = false
                textoSessao.text = "desligado"
            }
        })
        if (!abrir) {
            botoes.add(Triple("Encerrar", false) {
                fecharSessao("encerrada pelo Sandro na tela")
            })
            botoes.add(Triple("Estender", false) { aplicar(true) })
        }
        botoes.add(Triple(if (abrir) "Abrir" else "Aplicar", true) { aplicar(false) })
        dialogoPadrao(
            titulo = if (abrir) "Tempo da sessao de controle" else "Trocar o tempo",
            mensagem = "Digite o tempo exato que voce quer. " +
                "A ultima escolha vem preenchida, mas quem decide e voce.",
            conteudo = caixa,
            botoes = botoes,
            aoCancelar = {
                if (abrir) {
                    ignorarInterruptor = true
                    interruptor.isChecked = false
                    ignorarInterruptor = false
                    textoSessao.text = "desligado"
                }
            },
        ).show()
    }

    private fun abrirSessao(minutos: Int) {
        if (!servidor.iniciar()) {
            avisar("Porta ${ControlServer.PORTA} ocupada; controle nao abriu")
            ignorarInterruptor = true
            interruptor.isChecked = false
            ignorarInterruptor = false
            textoSessao.text = "desligado"
            return
        }
        sessao.definirDuracao(minutos, SystemClock.elapsedRealtime())
        registrar(
            "Sessao de controle aberta pelo Sandro (" +
                Logic.rotuloDuracao(minutos) + ", porta ${ControlServer.PORTA})"
        )
        atualizarTextoSessao()
        relogio.removeCallbacks(tiqueSessao)
        relogio.postDelayed(tiqueSessao, 1000)
    }

    private fun fecharSessao(motivo: String) {
        if (sessao.ativa(SystemClock.elapsedRealtime()) || servidor.estaRodando()) {
            registrar("Sessao de controle fechada: $motivo")
        }
        sessao.fechar() // geracao nova: lote/dialogo antigos morrem
        cancelarConfirmacaoPendente()
        servidor.parar()
        limparWebViewRapido()
        relogio.removeCallbacks(tiqueSessao)
        runOnUiThread {
            if (interruptor.isChecked) {
                ignorarInterruptor = true
                interruptor.isChecked = false
                ignorarInterruptor = false
            }
            textoSessao.text = "desligado"
        }
    }

    private val tiqueSessao = object : Runnable {
        override fun run() {
            if (!sessao.ativa(SystemClock.elapsedRealtime())) {
                fecharSessao("prazo da sessao vencido")
                return
            }
            atualizarTextoSessao()
            relogio.postDelayed(this, 1000)
        }
    }

    /** Modo 2 nao guarda pagina carregada depois da leitura/sessao. */
    private fun limparWebViewRapido() {
        val rapido = webViewRapido ?: return
        runOnUiThread {
            try {
                rapido.stopLoading()
                rapido.loadUrl("about:blank")
            } catch (e: Exception) {
                // ja destruido
            }
            carregandoRapido = false
        }
    }

    private fun atualizarTextoSessao() {
        textoSessao.text = if (sessao.semPrazo) {
            "ligado — sem prazo, ate desligar (porta ${ControlServer.PORTA})"
        } else {
            val restante = sessao.restanteMs(SystemClock.elapsedRealtime()) / 1000
            String.format(
                Locale.ROOT, "ligado — restam %02d:%02d (porta %d)",
                restante / 60, restante % 60, ControlServer.PORTA,
            )
        }
    }

    // ------------------------------------- ferramentas do Sandro
    //
    // Menu manual dele: salvar a pagina em PDF (imprimir comum ou
    // limpo de leitura), texto, HTML e links. So o toque fisico
    // dele nestes itens dispara qualquer uma delas. O servidor de
    // controle nao tem comando para isso, e o clique remoto so
    // clica em elemento da pagina via JS, nunca na interface
    // nativa (sem clique por coordenadas). Um elemento da pagina
    // com texto parecido ainda cai na confirmacao de clique
    // sensivel (Logic.cliqueSensivel).

    private fun mostrarMenu() {
        val dialogo = Dialog(this)
        dialogo.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val folha = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(corSuperficie)
                cornerRadii = floatArrayOf(
                    dp(24).toFloat(), dp(24).toFloat(),
                    dp(24).toFloat(), dp(24).toFloat(), 0f, 0f, 0f, 0f,
                )
            }
            setPadding(dp(20), dp(12), dp(20), dp(28))
        }
        // Alca da folha.
        folha.addView(View(this).apply {
            background = fundoArredondado(corBorda, 3)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(5)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(16)
            }
        })

        // Cabecalho: pagina atual + estado do controle.
        val cabecalho = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titulos = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        titulos.addView(
            textoEstilo(
                tituloAtual.ifBlank { "Navegador do Ginga" },
                18f, corTexto, negrito = true,
            ).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        )
        titulos.addView(
            textoEstilo(
                Logic.urlParaRegistro(urlAtual).ifBlank { "nenhuma pagina aberta" },
                13f, corSuave,
            ).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(3), 0, 0)
            }
        )
        cabecalho.addView(titulos)
        cabecalho.addView(botaoIcone(R.drawable.ic_fechar, "Fechar menu") {
            dialogo.dismiss()
        })
        folha.addView(cabecalho)

        val sessaoAberta = sessao.ativa(SystemClock.elapsedRealtime())
        val estadoControle = when {
            !sessaoAberta -> "Controle do Ginga desligado"
            sessao.semPrazo -> "Controle ligado — ate voce desligar"
            else -> {
                val restante = sessao.restanteMs(SystemClock.elapsedRealtime()) / 1000
                String.format(
                    Locale.ROOT, "Controle ligado — restam %02d:%02d",
                    restante / 60, restante % 60,
                )
            }
        }
        folha.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = fundoArredondado(
                if (sessaoAberta) corDestaqueFundo else corFundo, 14
            )
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16) }
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_escudo)
                setColorFilter(if (sessaoAberta) corDestaque else corSuave)
                contentDescription = null
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
            })
            addView(textoEstilo(estadoControle, 14f, corTexto, negrito = true).apply {
                setPadding(dp(10), 0, 0, 0)
            })
        })

        fun secao(nome: String) {
            folha.addView(
                textoEstilo(nome.uppercase(), 12f, corSuave, negrito = true).apply {
                    letterSpacing = 0.08f
                    setPadding(dp(4), dp(22), 0, dp(6))
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        setAccessibilityHeading(true)
                    }
                }
            )
        }
        fun item(
            icone: Int, titulo: String, subtitulo: String, acao: () -> Unit,
        ) {
            val linha = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                contentDescription = "$titulo. $subtitulo"
                // Papel de botao para o leitor de tela; filhos nao
                // viram alvos duplicados.
                accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: android.view.accessibility.AccessibilityNodeInfo,
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = Button::class.java.name
                    }
                }
                background = fundoRipple()
                minimumHeight = dp(64)
                setPadding(dp(8), dp(10), dp(4), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
                setOnClickListener { dialogo.dismiss(); acao() }
            }
            linha.addView(FrameLayout(this).apply {
                importantForAccessibility =
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                background = fundoArredondado(corDestaqueFundo, 12)
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
                addView(ImageView(this@MainActivity).apply {
                    setImageResource(icone)
                    setColorFilter(corDestaque)
                    contentDescription = null
                    layoutParams = FrameLayout.LayoutParams(dp(22), dp(22)).apply {
                        gravity = Gravity.CENTER
                    }
                })
            })
            val textos = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                ).apply { leftMargin = dp(14) }
            }
            textos.addView(textoEstilo(titulo, 16f, corTexto))
            textos.addView(textoEstilo(subtitulo, 13f, corSuave).apply {
                setPadding(0, dp(3), 0, 0)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            textos.importantForAccessibility =
                View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            linha.addView(textos)
            linha.addView(ImageView(this).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setImageResource(R.drawable.ic_chevron)
                setColorFilter(corSuave)
                contentDescription = null
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
            })
            folha.addView(linha)
            folha.addView(View(this).apply {
                setBackgroundColor(corBorda)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(1)
                ).apply { leftMargin = dp(64) }
            })
        }

        secao("Pagina")
        item(R.drawable.ic_link, "Compartilhar link", "Envia o endereco desta pagina") {
            compartilhar()
        }
        item(R.drawable.ic_recarregar, "Recarregar", "Busca a pagina de novo") {
            webView.reload()
        }

        secao("Salvar para estudar")
        item(R.drawable.ic_livro, "Salvar PDF limpo (leitura)",
            "So o conteudo, A4 em Downloads") {
            comHtmlDaPagina { foto -> salvarPdfLimpo(foto) }
        }
        item(R.drawable.ic_pdf, "Salvar pagina em PDF",
            "Layout original, voce escolhe a pasta") { salvarPdfImprimir() }
        item(R.drawable.ic_texto, "Salvar texto da pagina",
            "Conteudo limpo em Markdown, em Downloads") {
            comHtmlDaPagina { foto -> salvarTexto(foto) }
        }

        secao("Web scraping")
        item(R.drawable.ic_tabela, "Extrair tabelas (CSV)",
            "Cada tabela vira um CSV em Downloads") {
            comHtmlDaPagina { foto -> extrairTabelasCsv(foto) }
        }
        item(R.drawable.ic_json, "Extrair dados da pagina (JSON)",
            "Titulo, metadados, links, imagens e tabelas") {
            comHtmlDaPagina { foto -> extrairDadosJson(foto) }
        }
        item(R.drawable.ic_seletor, "Extrair por seletor CSS",
            "Ex.: .preco, article p, table td") { pedirSeletorCss() }
        item(R.drawable.ic_imagem, "Listar imagens da pagina",
            "URLs copiadas, sem baixar nenhuma") {
            comHtmlDaPagina { foto -> listarImagens(foto) }
        }
        item(R.drawable.ic_codigo, "Salvar HTML da pagina",
            "Codigo ja carregado, em Downloads") {
            comHtmlDaPagina { foto -> salvarHtml(foto) }
        }
        item(R.drawable.ic_copiar, "Copiar links da pagina",
            "Texto e endereco de cada link") {
            comHtmlDaPagina { foto -> copiarLinks(foto) }
        }

        secao("Controle do Ginga")
        item(R.drawable.ic_relogio, "Tempo da sessao",
            if (sessaoAberta) "Trocar, estender ou encerrar"
            else "Ligue o interruptor para abrir") {
            if (sessao.ativa(SystemClock.elapsedRealtime())) {
                escolherDuracao(abrir = false)
            } else {
                avisar("Ligue o Controle do Ginga na barra para abrir a sessao")
            }
        }
        item(R.drawable.ic_registro, "Registro de acoes",
            "Tudo o que o Ginga fez, guardado no aparelho") { mostrarRegistro() }

        val rolagem = ScrollView(this).apply {
            addView(folha)
            isFillViewport = true
        }
        dialogo.setContentView(rolagem)
        dialogo.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            setGravity(Gravity.BOTTOM)
        }
        dialogo.show()
    }

    /** Foto consistente da pagina: HTML + titulo + URL do mesmo instante. */
    private data class Instantaneo(
        val html: String,
        val titulo: String,
        val url: String,
        val truncado: Boolean,
    )

    /**
     * Roda uma ferramenta manual no executor unico, com trava
     * "ja rodando" e toast em qualquer falha. So o toque do Sandro
     * chega aqui; comando remoto nao tem caminho para isto.
     */
    private fun executarFerramenta(nome: String, acao: () -> Unit) {
        if (!ferramentaRodando.compareAndSet(false, true)) {
            avisar("Ja tem uma ferramenta rodando; espera terminar")
            return
        }
        executorFerramentas.execute {
            try {
                acao()
            } catch (e: Throwable) {
                avisar("Falha em $nome")
                registrar("Ferramenta manual falhou: $nome")
            } finally {
                ferramentaRodando.set(false)
            }
        }
    }

    /** PDF pelo imprimir do Android: ele escolhe "Salvar como PDF". */
    private fun salvarPdfImprimir() {
        val nome = Extracao.nomeArquivo(tituloAtual, "pdf")
        try {
            val impressora = getSystemService(PRINT_SERVICE) as PrintManager
            val atributos = PrintAttributes.Builder()
                .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                .build()
            impressora.print(nome, webView.createPrintDocumentAdapter(nome), atributos)
            registrar("Sandro abriu salvar em PDF (imprimir)")
        } catch (e: Exception) {
            avisar("Nao consegui abrir a impressao")
        }
    }

    /**
     * HTML ja carregado no WebView (com o que o JavaScript montou),
     * capturado junto com titulo e URL na UI thread: a ferramenta
     * trabalha sobre uma foto consistente, mesmo se ele navegar
     * no meio. HTML tem teto de 2 MB, sinalizado se truncar.
     */
    private fun comHtmlDaPagina(acao: (Instantaneo) -> Unit) {
        if (ferramentaRodando.get()) {
            avisar("Ja tem uma ferramenta rodando; espera terminar")
            return
        }
        val script = """
            (function(){
              var html = '<!DOCTYPE html>\n' + document.documentElement.outerHTML;
              return JSON.stringify({
                html: html.slice(0, 2000000),
                total: html.length,
                titulo: document.title || '',
                url: location.href || ''
              });
            })()
        """.trimIndent()
        webView.evaluateJavascript(script) { valor ->
            val foto = try {
                val objeto = JSONObject(desembrulharJs(valor))
                Instantaneo(
                    html = objeto.optString("html"),
                    titulo = objeto.optString("titulo").take(300),
                    url = objeto.optString("url"),
                    truncado = objeto.optLong("total") > 2_000_000,
                )
            } catch (e: Exception) {
                null
            }
            if (foto == null || foto.html.isBlank()) {
                avisar("Nao consegui ler o HTML desta pagina")
            } else {
                if (foto.truncado) {
                    avisar("Pagina grande: HTML truncado em 2 MB")
                }
                executarFerramenta("ferramenta da pagina") { acao(foto) }
            }
        }
    }

    private fun salvarPdfLimpo(foto: Instantaneo) {
        val blocos = Extracao.blocosDeLeitura(foto.html)
        if (blocos.isEmpty()) {
            avisar("Modo leitura nao achou conteudo nesta pagina")
            return
        }
        val nome = Extracao.nomeArquivo(foto.titulo, "pdf")
        val documento = gerarPdfLeitura(blocos, Logic.urlParaFonte(foto.url))
        try {
            val destino = salvarEmDownloads(nome, "application/pdf") { saida ->
                documento.writeTo(saida)
            }
            registrar("Sandro salvou PDF limpo (${blocos.size} blocos)")
            avisar(
                if (destino != null) "PDF limpo salvo em Downloads: ${destino.second}"
                else "PDF limpo salvo na pasta do app: $nome"
            )
        } finally {
            documento.close()
        }
    }

    private fun salvarTexto(foto: Instantaneo) {
        val blocos = Extracao.blocosDeLeitura(foto.html)
        if (blocos.isEmpty()) {
            avisar("Nao achei texto de leitura nesta pagina")
            return
        }
        val nome = Extracao.nomeArquivo(foto.titulo, "md")
        val texto = Extracao.blocosParaMarkdown(blocos, foto.url)
        salvarTextoEmDownloads(nome, "text/markdown", texto)
        registrar("Sandro salvou o texto da pagina")
    }

    private fun salvarHtml(foto: Instantaneo) {
        val nome = Extracao.nomeArquivo(foto.titulo, "html")
        salvarTextoEmDownloads(nome, "text/html", foto.html)
        registrar("Sandro salvou o HTML da pagina")
    }

    private fun copiarParaArea(rotulo: String, texto: String) {
        runOnUiThread {
            val area = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText(rotulo, texto)
            if (Build.VERSION.SDK_INT >= 33) {
                // Nao mostrar o conteudo na previa da area de transferencia.
                clip.description.extras = android.os.PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
            }
            area.setPrimaryClip(clip)
        }
    }

    private fun copiarLinks(foto: Instantaneo) {
        val links = Extracao.linksDaPagina(foto.html, foto.url)
        if (links.isEmpty()) {
            avisar("Nenhum link http/https nesta pagina")
            return
        }
        val texto = links.joinToString("\n") { (rotulo, endereco) ->
            if (rotulo == endereco) endereco else "$rotulo\n$endereco"
        }
        copiarParaArea("Links da pagina", texto)
        avisar(
            if (links.size >= 500) "500 links copiados (limite; pode haver mais)"
            else "${links.size} links copiados"
        )
        registrar("Sandro copiou ${links.size} links da pagina")
    }

    // --------------------------------- web scraping manual dele
    //
    // Mesma regra das outras ferramentas: so o toque fisico do
    // Sandro dispara. O servidor de controle nao tem comando para
    // nada disto, e o clique remoto nao alcanca a interface nativa.

    private fun extrairTabelasCsv(foto: Instantaneo) {
        val tabelas = Extracao.tabelasDaPagina(foto.html)
        if (tabelas.isEmpty()) {
            avisar("Nenhuma tabela nesta pagina")
            return
        }
        val base = Extracao.nomeArquivo(foto.titulo, "").removeSuffix(".")
        var salvas = 0
        var falhas = 0
        tabelas.forEachIndexed { i, tabela ->
            // Uma tabela vira "-tabela.csv"; varias, "-tabela-1.csv"...
            val nome = if (tabelas.size == 1) {
                "$base-tabela.csv"
            } else {
                "$base-tabela-${i + 1}.csv"
            }
            try {
                val csv = Extracao.tabelaParaCsv(tabela)
                salvarEmDownloads(nome, "text/csv") { saida ->
                    saida.write(csv.toByteArray(Charsets.UTF_8))
                }
                salvas++
            } catch (e: Exception) {
                falhas++
            }
        }
        registrar("Sandro extraiu $salvas de ${tabelas.size} tabela(s) em CSV")
        avisar(
            when {
                falhas == 0 && tabelas.size >= Extracao.MAX_TABELAS ->
                    "$salvas tabela(s) em CSV salvas (limite; pode haver mais)"
                falhas == 0 -> "$salvas tabela(s) em CSV salvas em Downloads"
                else -> "$salvas de ${tabelas.size} tabela(s) salvas; $falhas falharam"
            }
        )
    }

    private fun extrairDadosJson(foto: Instantaneo) {
        val nome = Extracao.nomeArquivo(foto.titulo, "json")
        val json = Extracao.dadosDaPaginaJson(foto.html, foto.url)
        salvarTextoEmDownloads(nome, "application/json", json)
        registrar("Sandro extraiu os dados da pagina em JSON")
    }

    private fun listarImagens(foto: Instantaneo) {
        val imagens = Extracao.imagensDaPagina(foto.html, foto.url)
        if (imagens.isEmpty()) {
            avisar("Nenhuma imagem nesta pagina")
            return
        }
        val texto = imagens.joinToString("\n") { (alt, url) ->
            if (alt.isBlank()) url else "$alt\n$url"
        }
        copiarParaArea("Imagens da pagina", texto)
        avisar(
            if (imagens.size >= Extracao.MAX_IMAGENS) {
                "${imagens.size} imagens copiadas (limite; pode haver mais, sem baixar nenhuma)"
            } else {
                "${imagens.size} imagens copiadas (sem baixar nenhuma)"
            }
        )
        registrar("Sandro listou ${imagens.size} imagens da pagina")
    }

    private fun pedirSeletorCss() {
        val entrada = EditText(this).apply {
            hint = "Ex.: .preco, article p, table td"
            contentDescription = "Seletor CSS"
            isSingleLine = true
            textSize = 16f
            setTextColor(corTexto)
            setHintTextColor(corSuave)
            background = fundoArredondado(corFundo, 14, corBorda)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            minHeight = dp(48)
        }
        val caixa = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(textoEstilo("Seletor CSS", 13f, corSuave, negrito = true).apply {
                setPadding(dp(4), 0, 0, dp(6))
            })
            addView(entrada)
        }
        dialogoPadrao(
            titulo = "Extrair por seletor CSS",
            mensagem = "Seletor CSS dos elementos da pagina aberta. " +
                "Ate ${Extracao.MAX_RESULTADOS_SELETOR} resultados, em Downloads. " +
                "Valor de campo (senha, codigo) nunca entra.",
            conteudo = caixa,
            botoes = listOf(
                Triple("Cancelar", false) { },
                Triple("Salvar JSON", false) {
                    executarSeletorCss(entrada.text.toString().trim(), json = true)
                },
                Triple("Salvar texto", true) {
                    executarSeletorCss(entrada.text.toString().trim(), json = false)
                },
            ),
        ).show()
    }

    /**
     * O seletor entra como dado (JSONObject.quote), nunca como
     * codigo: querySelectorAll nao executa nada do seletor.
     * Seletor invalido volta como erro claro em portugues.
     * Nunca devolve value de input/textarea (senha/OTP/token),
     * exclui campo oculto e filtra href/src por esquema e teto.
     */
    private fun executarSeletorCss(seletor: String, json: Boolean) {
        if (seletor.isBlank() || seletor.length > 500) {
            avisar("Seletor vazio ou longo demais (maximo 500 caracteres)")
            return
        }
        if (ferramentaRodando.get()) {
            avisar("Ja tem uma ferramenta rodando; espera terminar")
            return
        }
        // Foto de titulo/URL no inicio, na UI thread.
        val tituloFoto = tituloAtual
        val urlFoto = urlAtual
        val script = """
            (function(){
              var lista;
              try { lista = document.querySelectorAll(${JSONObject.quote(seletor)}); }
              catch (e) { return JSON.stringify({erro:'invalido'}); }
              var resultados = [];
              var teto = Math.min(lista.length, ${Extracao.MAX_RESULTADOS_SELETOR});
              for (var i=0;i<teto;i++){
                var el = lista[i];
                var estilo = window.getComputedStyle(el);
                if (estilo.display === 'none' || estilo.visibility === 'hidden') continue;
                if (el.type === 'hidden') continue;
                var r = el.getBoundingClientRect();
                if (r.width===0 && r.height===0) continue;
                var item = {
                  tag: el.tagName.toLowerCase(),
                  texto: (el.innerText||'').replace(/\s+/g,' ').trim().slice(0,2000)
                };
                if (el.href && /^https?:\/\//i.test(el.href)) item.href = el.href.slice(0,2048);
                if (el.src && /^https?:\/\//i.test(el.src)) item.src = el.src.slice(0,2048);
                resultados.push(item);
              }
              return JSON.stringify({total: lista.length, resultados: resultados});
            })()
        """.trimIndent()
        webView.evaluateJavascript(script) { valor ->
            val resposta = try {
                JSONObject(desembrulharJs(valor))
            } catch (e: Exception) {
                avisar("Nao consegui ler o resultado do seletor")
                return@evaluateJavascript
            }
            if (resposta.optString("erro").isNotBlank()) {
                avisar("Seletor CSS invalido. Confira a sintaxe e tente de novo.")
                return@evaluateJavascript
            }
            val totalReal = resposta.optInt("total", 0)
            val itens = resposta.optJSONArray("resultados")
            val resultados = mutableListOf<Extracao.ResultadoSeletor>()
            if (itens != null) {
                for (i in 0 until itens.length()) {
                    val item = itens.optJSONObject(i) ?: continue
                    resultados.add(
                        Extracao.ResultadoSeletor(
                            tag = item.optString("tag"),
                            texto = item.optString("texto"),
                            href = item.optString("href")
                                .takeIf { Logic.hrefPermitido(it) }.orEmpty(),
                            src = item.optString("src")
                                .takeIf { Logic.hrefPermitido(it) }.orEmpty(),
                        )
                    )
                }
            }
            if (resultados.isEmpty()) {
                avisar("Nenhum elemento visivel casa com esse seletor")
                return@evaluateJavascript
            }
            executarFerramenta("seletor CSS") {
                val base = Extracao.nomeArquivo(
                    "$tituloFoto-$seletor", ""
                ).removeSuffix(".")
                if (json) {
                    salvarTextoEmDownloads(
                        "$base.json", "application/json",
                        Extracao.resultadosSeletorParaJson(
                            seletor, urlFoto, resultados, totalReal
                        ),
                    )
                } else {
                    salvarTextoEmDownloads(
                        "$base.md", "text/markdown",
                        Extracao.resultadosSeletorParaTexto(
                            seletor, resultados, totalReal
                        ),
                    )
                }
                if (totalReal > resultados.size) {
                    avisar(
                        "${resultados.size} de $totalReal elementos salvos (truncado no limite)"
                    )
                }
                registrar("Sandro extraiu por seletor CSS (${resultados.size} elementos)")
            }
        }
    }

    private fun salvarTextoEmDownloads(nome: String, tipo: String, texto: String) {
        val destino = salvarEmDownloads(nome, tipo) { saida ->
            saida.write(texto.toByteArray(Charsets.UTF_8))
        }
        avisar(
            if (destino != null) "Salvo em Downloads: ${destino.second}"
            else "Salvo na pasta do app: $nome"
        )
    }

    /**
     * Salva em Downloads via MediaStore (sem permissao nova). Em
     * Android antigo, cai para a pasta externa do proprio app.
     * Devolve (Uri, nome real gravado) — o MediaStore pode
     * renomear em colisao, e o toast mostra o nome de verdade —
     * ou null no caminho reserva.
     */
    private fun salvarEmDownloads(
        nome: String,
        tipo: String,
        escrever: (java.io.OutputStream) -> Unit,
    ): Pair<Uri, String>? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val valores = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, nome)
                put(MediaStore.Downloads.MIME_TYPE, tipo)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, valores
            ) ?: throw IllegalStateException("MediaStore recusou o arquivo")
            try {
                contentResolver.openOutputStream(uri)?.use(escrever)
                    ?: throw IllegalStateException("nao abriu o arquivo para escrever")
                val pronto = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                if (contentResolver.update(uri, pronto, null, null) <= 0) {
                    throw IllegalStateException("MediaStore nao confirmou o arquivo")
                }
            } catch (e: Exception) {
                // Sem arquivo parcial sobrando em Downloads.
                try { contentResolver.delete(uri, null, null) } catch (_: Exception) { }
                throw e
            }
            var nomeReal = nome
            try {
                contentResolver.query(
                    uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        nomeReal = cursor.getString(0) ?: nome
                    }
                }
            } catch (e: Exception) {
                // nome pedido continua valendo
            }
            return uri to nomeReal
        }
        val pasta = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: filesDir
        java.io.FileOutputStream(File(pasta, nome)).use(escrever)
        return null
    }

    /**
     * PDF A4 de leitura: titulo, titulos, paragrafos, listas,
     * tabelas e codigo em fonte mono, paginado, sem menu/anuncio.
     */
    private fun gerarPdfLeitura(
        blocos: List<Extracao.Bloco>,
        url: String,
    ): PdfDocument {
        val documento = PdfDocument()
        val largura = 595 // A4 em pontos
        val altura = 842
        val margem = 48f
        val larguraTexto = largura - 2 * margem
        var numeroPagina = 0
        var pagina: PdfDocument.Page? = null
        var y = margem

        fun novaPagina() {
            pagina?.let { documento.finishPage(it) }
            numeroPagina++
            pagina = documento.startPage(
                PdfDocument.PageInfo.Builder(largura, altura, numeroPagina).create()
            )
            y = margem
        }
        novaPagina()

        fun desenhar(texto: String, tamanho: Float, negrito: Boolean, mono: Boolean) {
            val tinta = Paint().apply {
                color = Color.BLACK
                textSize = tamanho
                typeface = when {
                    mono -> Typeface.MONOSPACE
                    negrito -> Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    else -> Typeface.DEFAULT
                }
            }
            val alturaLinha = tamanho * 1.35f
            for (linha in quebrarLinhas(texto, tinta, larguraTexto, mono)) {
                if (y + alturaLinha > altura - margem) novaPagina()
                pagina!!.canvas.drawText(linha, margem, y + tamanho, tinta)
                y += alturaLinha
            }
        }

        for (bloco in blocos) {
            when (bloco.tipo) {
                "titulo" -> { desenhar(bloco.texto, 20f, true, false); y += 10f }
                "h1" -> { y += 8f; desenhar(bloco.texto, 16f, true, false); y += 6f }
                "h2" -> { y += 8f; desenhar(bloco.texto, 14f, true, false); y += 5f }
                "h3", "h4", "h5", "h6" -> {
                    y += 6f; desenhar(bloco.texto, 12f, true, false); y += 4f
                }
                "item" -> desenhar("•  " + bloco.texto, 11f, false, false)
                "codigo" -> { desenhar(bloco.texto, 9.5f, false, true); y += 6f }
                "citacao" -> { desenhar(bloco.texto, 11f, false, false); y += 6f }
                "tabela" -> desenhar(bloco.texto, 10f, false, false)
                else -> { desenhar(bloco.texto, 11f, false, false); y += 6f }
            }
        }
        if (url.isNotBlank()) {
            y += 12f
            desenhar("Fonte: ${Logic.urlParaFonte(url)}", 9f, false, false)
        }
        pagina?.let { documento.finishPage(it) }
        return documento
    }

    private fun quebrarLinhas(
        texto: String,
        tinta: Paint,
        larguraMax: Float,
        mono: Boolean,
    ): List<String> {
        val linhas = mutableListOf<String>()
        for (paragrafo in texto.split("\n")) {
            if (paragrafo.isBlank()) {
                linhas.add("")
                continue
            }
            if (mono) {
                // Codigo: quebra por caractere, sem juntar palavras.
                var resto = paragrafo
                while (resto.isNotEmpty()) {
                    val cabem = tinta.breakText(resto, true, larguraMax, null)
                        .coerceAtLeast(1)
                    linhas.add(resto.substring(0, cabem))
                    resto = resto.substring(cabem)
                }
                continue
            }
            var linha = ""
            for (palavraBruta in paragrafo.split(Regex("\\s+"))) {
                // Palavra maior que a linha (URL, hash): quebra na marra.
                var palavra = palavraBruta
                while (tinta.measureText(palavra) > larguraMax && palavra.length > 1) {
                    val cabem = tinta.breakText(palavra, true, larguraMax, null)
                        .coerceAtLeast(1)
                    if (linha.isNotEmpty()) { linhas.add(linha); linha = "" }
                    linhas.add(palavra.substring(0, cabem))
                    palavra = palavra.substring(cabem)
                }
                val candidata = if (linha.isEmpty()) palavra else "$linha $palavra"
                if (tinta.measureText(candidata) <= larguraMax || linha.isEmpty()) {
                    linha = candidata
                } else {
                    linhas.add(linha)
                    linha = palavra
                }
            }
            if (linha.isNotEmpty()) linhas.add(linha)
        }
        return linhas
    }

    private fun avisar(mensagem: String) {
        runOnUiThread {
            Toast.makeText(this, mensagem, Toast.LENGTH_LONG).show()
        }
    }

    // ------------------------------------------------------ registro

    @Synchronized
    private fun registrar(mensagem: String) {
        val hora = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        // Uma linha so, sem quebra/controle, teto de ~120: registro
        // nao vira vetor de injecao de linha nem guarda segredo.
        val linha = "$hora  " + Logic.limparMensagemRegistro(mensagem)
        registro.addLast(linha)
        while (registro.size > 200) registro.removeFirst()
        try {
            val arquivo = File(filesDir, "registro.txt")
            if (arquivo.exists() && arquivo.length() > 64_000) {
                arquivo.writeText(registro.joinToString("\n") + "\n")
            } else {
                arquivo.appendText(linha + "\n")
            }
        } catch (e: Exception) {
            // registro em memoria continua valendo
        }
    }

    private fun carregarRegistro() {
        try {
            val arquivo = File(filesDir, "registro.txt")
            if (arquivo.exists()) {
                arquivo.readLines().takeLast(200).forEach {
                    registro.addLast(Logic.limparMensagemRegistro(it))
                }
            }
        } catch (e: Exception) {
            // comeca vazio
        }
    }

    private fun mostrarRegistro() {
        // Copia sob a mesma trava de registrar().
        val copia = synchronized(this) { registro.toList() }
        val texto = if (copia.isEmpty()) {
            "Nenhuma acao registrada ainda."
        } else {
            copia.joinToString("\n")
        }
        val rolagem = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(360)
            )
            addView(TextView(this@MainActivity).apply {
                textSize = 13f
                setTextColor(corTexto)
                setLineSpacing(0f, 1.3f)
                setText(texto)
            })
        }
        dialogoPadrao(
            titulo = "Registro de acoes do Ginga",
            mensagem = "Guardado no aparelho, sem senhas nem valores digitados.",
            conteudo = rolagem,
            botoes = listOf(Triple("Fechar", true) { }),
        ).show()
    }

    // ---------------------------------------------- confirmacao tela

    /**
     * Pergunta na tela e espera a resposta (thread do servidor).
     * Serializada com teto de fila: lote nao empilha dialogos, e
     * pedido alem do teto e negado na hora. Encerrar/expirar a
     * sessao cancela o dialogo pendente; timeout dispensa o dialogo.
     * Com geracao, a resposta so vale se a sessao for a mesma.
     */
    private val travaConfirmacao = ReentrantLock()
    private val confirmacoesNaFila = AtomicInteger(0)

    private class ConfirmacaoPendente {
        val trava = CountDownLatch(1)
        val resposta = AtomicReference(false)
        @Volatile var dialogo: Dialog? = null
        fun responder(valor: Boolean) {
            resposta.set(valor)
            trava.countDown()
        }
        fun cancelar() {
            resposta.set(false)
            trava.countDown()
            dialogo?.let { d ->
                d.setOnDismissListener(null)
            }
        }
    }

    @Volatile
    private var confirmacaoAtual: ConfirmacaoPendente? = null

    private fun cancelarConfirmacaoPendente() {
        val pendente = confirmacaoAtual ?: return
        pendente.cancelar()
        runOnUiThread {
            try { pendente.dialogo?.dismiss() } catch (e: Exception) { }
        }
    }

    private fun confirmarNaTela(pergunta: String, geracao: Long? = null): Boolean {
        if (geracao != null && !sessaoOk(geracao)) return false
        if (confirmacoesNaFila.incrementAndGet() > 3) {
            confirmacoesNaFila.decrementAndGet()
            registrar("Confirmacao recusada: fila cheia")
            return false
        }
        travaConfirmacao.lock()
        try {
            if (geracao != null && !sessaoOk(geracao)) return false
            val pendente = ConfirmacaoPendente()
            confirmacaoAtual = pendente
            runOnUiThread {
                if (geracao != null && !sessaoOk(geracao)) {
                    pendente.responder(false)
                    return@runOnUiThread
                }
                val dialogo = dialogoPadrao(
                    titulo = "Confirmar acao",
                    mensagem = pergunta,
                    botoes = listOf(
                        Triple("Nao", false) { pendente.responder(false) },
                        Triple("Sim", true) { pendente.responder(true) },
                    ),
                )
                dialogo.setCancelable(false)
                pendente.dialogo = dialogo
                dialogo.show()
            }
            // Sem resposta em 60s = nao, e o dialogo sai da tela.
            val respondeu = pendente.trava.await(60, TimeUnit.SECONDS)
            if (!respondeu) {
                runOnUiThread {
                    try { pendente.dialogo?.dismiss() } catch (e: Exception) { }
                }
                return false
            }
            // Sessao trocou/encerrou enquanto esperava: nao vale.
            if (geracao != null && !sessaoOk(geracao)) return false
            return pendente.resposta.get()
        } finally {
            confirmacaoAtual = null
            travaConfirmacao.unlock()
            confirmacoesNaFila.decrementAndGet()
        }
    }

    /** Confirmacao assincrona, para callbacks do WebView. */
    private fun threadConfirmacao(pergunta: String, aoResponder: (Boolean) -> Unit) {
        Thread { aoResponder(confirmarNaTela(pergunta)) }.start()
    }

    // ----------------------------------------------------- comandos

    private fun executarComando(pedido: JSONObject, geracao: Long): JSONObject {
        val comando = pedido.optString("cmd")
        // Lista fechada: ferramenta manual do Sandro nao e comando.
        if (!Logic.comandoPermitido(comando)) {
            return JSONObject().put("ok", false).put("erro", "comando desconhecido")
        }
        if (comando == "status") {
            // Status le o cache; nao espera na fila dos comandos.
            return if (sessaoOk(geracao)) status() else erroSessao()
        }
        travaComandos.lock()
        try {
            if (!sessaoOk(geracao)) return erroSessao()
            return when (comando) {
                "abrir" -> abrir(pedido, geracao)
                "voltar" -> navegar(geracao) { if (webView.canGoBack()) webView.goBack() }
                "avancar" -> navegar(geracao) { if (webView.canGoForward()) webView.goForward() }
                "recarregar" -> navegar(geracao) { webView.reload() }
                "ler" -> lerVisivel(Logic.limitarMax(pedido.optInt("max", 6000)), geracao)
                "extrair" -> extrairComEscalada(pedido, geracao)
                "ler_rapido" -> lerRapidoComEscalada(pedido, geracao)
                "clicar" -> clicar(pedido, geracao)
                "digitar" -> digitar(pedido, geracao)
                "rolar" -> rolar(pedido, geracao)
                "captura" -> captura(geracao)
                "esperar" -> esperar(pedido, geracao)
                "enviar" -> enviarFormulario(geracao)
                else -> JSONObject().put("ok", false).put("erro", "comando desconhecido")
            }
        } catch (e: Exception) {
            // Generico ao chamador, sem mensagem interna.
            registrar("Comando falhou: $comando")
            return JSONObject().put("ok", false).put("erro", "falha interna")
        } finally {
            travaComandos.unlock()
        }
    }

    private fun status(): JSONObject {
        val restanteMs = sessao.restanteMs(SystemClock.elapsedRealtime())
        return JSONObject()
            .put("ok", true)
            .put("sessao_sem_prazo", sessao.semPrazo)
            .put("sessao_restante_s", if (restanteMs < 0) -1 else restanteMs / 1000)
            .put("url", Logic.urlSemUserinfoFragmento(urlAtual))
            .put("titulo", tituloAtual.take(300))
            .put("carregando", carregando)
            .put("nucleo_rust", Core.nativoCarregado())
    }

    private fun abrir(pedido: JSONObject, geracao: Long): JSONObject {
        val url = Logic.normalizarEndereco(pedido.optString("url"))
        if (!Logic.urlPermitida(url) || !dnsPublicoComCache(url)) {
            return JSONObject().put("ok", false).put("erro_tipo", "bloqueio")
                .put("erro", "URL fora do permitido (so http/https publico)")
        }
        if (!sessaoOk(geracao)) return erroSessao()
        registrar("Ginga abriu ${Logic.urlParaRegistro(url)}")
        runOnUiThread { webView.loadUrl(url) }
        esperarCarregar(Logic.limitarTimeoutMs(pedido.optLong("timeout_ms", 20_000)))
        return JSONObject().put("ok", true).put("modo", 3)
            .put("url", Logic.urlSemUserinfoFragmento(urlAtual))
            .put("titulo", tituloAtual.take(300))
            .put("carregando", carregando)
    }

    private fun navegar(geracao: Long, acao: () -> Unit): JSONObject {
        if (!sessaoOk(geracao)) return erroSessao()
        runOnUiThread(acao)
        esperarCarregar(15_000)
        registrar("Ginga navegou para ${Logic.urlParaRegistro(urlAtual)}")
        return JSONObject().put("ok", true)
            .put("url", Logic.urlSemUserinfoFragmento(urlAtual))
            .put("titulo", tituloAtual.take(300))
    }

    private fun esperarCarregar(timeoutMs: Long) {
        val fim = System.currentTimeMillis() + timeoutMs
        // Da um instante para o carregamento comecar.
        Thread.sleep(350)
        while (carregando && System.currentTimeMillis() < fim) {
            Thread.sleep(200)
        }
    }

    /** Modo 1 (Rust) com subida automatica para o modo 2 se falhar. */
    private fun extrairComEscalada(pedido: JSONObject, geracao: Long): JSONObject {
        val url = Logic.normalizarEndereco(pedido.optString("url"))
        val max = Logic.limitarMax(pedido.optInt("max", 6000))
        if (!Logic.urlPermitida(url)) {
            return JSONObject().put("ok", false).put("modo", 1)
                .put("erro_tipo", "bloqueio")
                .put("erro", "URL fora do permitido (so http/https publico)")
        }
        if (!sessaoOk(geracao)) return erroSessao()
        registrar("Ginga extraiu (modo 1) ${Logic.urlParaRegistro(url)}")
        val resultado = Core.extrair(url, max)
        if (resultado.optBoolean("ok") || !pedido.optBoolean("escalar", true) ||
            resultado.optString("erro_tipo") == "bloqueio"
        ) {
            return resultado
        }
        if (!sessaoOk(geracao)) return erroSessao()
        val modo2 = lerRapido(url, max, geracao)
        modo2.put("escalou_de", "modo 1 sem texto")
        return modo2
    }

    /** Modo 2 com subida para o modo 3 se o texto vier vazio. */
    private fun lerRapidoComEscalada(pedido: JSONObject, geracao: Long): JSONObject {
        val url = Logic.normalizarEndereco(pedido.optString("url"))
        val max = Logic.limitarMax(pedido.optInt("max", 6000))
        if (!Logic.urlPermitida(url)) {
            return JSONObject().put("ok", false).put("modo", 2)
                .put("erro_tipo", "bloqueio")
                .put("erro", "URL fora do permitido (so http/https publico)")
        }
        val resultado = lerRapido(url, max, geracao)
        if (!resultado.optBoolean("ok")) return resultado
        val texto = resultado.optJSONObject("pagina")?.optString("texto").orEmpty()
        if (texto.length >= 120 || !pedido.optBoolean("escalar", true)) {
            return resultado
        }
        if (!sessaoOk(geracao)) return erroSessao()
        registrar("Modo 2 veio vazio; subindo para interacao visivel (modo 3)")
        val abertura = abrir(JSONObject().put("url", url), geracao)
        val leitura = lerVisivel(max, geracao)
        leitura.put("escalou_de", "modo 2 sem texto")
        leitura.put("abertura", abertura)
        return leitura
    }

    /** Modo 2: WebView fora da tela, sem imagens/midia/fontes/rastreadores. */
    private fun lerRapido(url: String, max: Int, geracao: Long): JSONObject {
        if (!Logic.urlPermitida(url) || !dnsPublicoComCache(url)) {
            return JSONObject().put("ok", false).put("modo", 2)
                .put("erro_tipo", "bloqueio")
                .put("erro", "URL fora do permitido (so http/https publico)")
        }
        if (!sessaoOk(geracao)) return erroSessao()
        registrar("Ginga leu rapido (modo 2) ${Logic.urlParaRegistro(url)}")
        val trava = CountDownLatch(1)
        runOnUiThread {
            val rapido = webViewRapido ?: criarWebViewRapido().also { webViewRapido = it }
            carregandoRapido = true
            rapido.loadUrl(url)
            trava.countDown()
        }
        trava.await(5, TimeUnit.SECONDS)
        val fim = System.currentTimeMillis() + 25_000
        Thread.sleep(350)
        while (carregandoRapido && System.currentTimeMillis() < fim) {
            Thread.sleep(200)
        }
        val pagina = try {
            avaliarJs(webViewRapido, JS_EXTRAIR(max))
        } finally {
            // Leitura terminou: para e esvazia a pagina do modo 2.
            limparWebViewRapido()
        }
        guardarMapa(pagina, 2, url)
        return JSONObject().put("ok", true).put("modo", 2)
            .put("url", Logic.urlSemUserinfoFragmento(url))
            .put("pagina", sanitizarPagina(pagina))
    }

    private fun criarWebViewRapido(): WebView {
        val rapido = WebView(this)
        aplicarAjustes(rapido, rapido = true)
        // Modo 2 le com o perfil (cookies proprios), mas sem cookies
        // de terceiros: menos rastreamento na leitura rapida.
        CookieManager.getInstance().setAcceptThirdPartyCookies(rapido, false)
        rapido.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
        )
        rapido.layout(0, 0, 1080, 1920)
        rapido.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                pedido: WebResourceRequest?,
            ): Boolean {
                val url = pedido?.url?.toString().orEmpty()
                return !(url == "about:blank" || Logic.urlPermitida(url))
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: android.webkit.SslErrorHandler?,
                erro: android.net.http.SslError?,
            ) {
                handler?.cancel()
                carregandoRapido = false
            }

            override fun onReceivedError(
                view: WebView?,
                pedido: WebResourceRequest?,
                erro: android.webkit.WebResourceError?,
            ) {
                if (pedido?.isForMainFrame == true) carregandoRapido = false
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                pedido: WebResourceRequest?,
            ): WebResourceResponse? {
                val urlPedido = pedido?.url?.toString().orEmpty()
                val host = pedido?.url?.host
                return if (Logic.ehRastreador(host) || Logic.ehMidiaOuFonte(urlPedido) ||
                    (urlPedido.startsWith("http") &&
                        (!Logic.urlPermitida(urlPedido) || !dnsPublicoComCache(urlPedido)))
                ) {
                    respostaBloqueada()
                } else {
                    null
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                carregandoRapido = false
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detalhe: RenderProcessGoneDetail?,
            ): Boolean {
                carregandoRapido = false
                runOnUiThread {
                    try { view?.destroy() } catch (e: Exception) { }
                    if (webViewRapido === view) webViewRapido = null
                }
                return true
            }
        }
        rapido.webChromeClient = clienteChrome()
        return rapido
    }

    /**
     * Teto/esquema no que a leitura devolve: titulo, URL sem
     * userinfo/fragmento, href so http/https com teto. O JS ja
     * nunca devolve value de campo; aqui e o cinto.
     */
    private fun sanitizarPagina(pagina: JSONObject): JSONObject {
        pagina.put("titulo", pagina.optString("titulo").take(300))
        pagina.put("url", Logic.urlSemUserinfoFragmento(pagina.optString("url")))
        val elementos = pagina.optJSONArray("elementos")
        if (elementos != null) {
            for (i in 0 until elementos.length()) {
                val item = elementos.optJSONObject(i) ?: continue
                item.put("texto", item.optString("texto").take(80))
                val href = item.optString("href")
                if (href.isNotBlank()) {
                    if (Logic.hrefPermitido(href)) {
                        item.put("href", Logic.urlSemUserinfoFragmento(href))
                    } else {
                        item.remove("href")
                    }
                }
                item.remove("value")
            }
        }
        return pagina
    }

    /** Modo 3: leitura da pagina visivel, com IDs curtos de elemento. */
    private fun lerVisivel(max: Int, geracao: Long): JSONObject {
        if (!sessaoOk(geracao)) return erroSessao()
        registrar("Ginga leu a pagina visivel ${Logic.urlParaRegistro(urlAtual)}")
        val pagina = avaliarJs(webView, JS_EXTRAIR(max))
        guardarMapa(pagina, 3, urlAtual)
        return JSONObject().put("ok", true).put("modo", 3)
            .put("url", Logic.urlSemUserinfoFragmento(urlAtual))
            .put("pagina", sanitizarPagina(pagina))
    }

    private fun guardarMapa(pagina: JSONObject, origem: Int, url: String) {
        val elementos = pagina.optJSONArray("elementos") ?: return
        val mapa = mutableMapOf<String, String>()
        for (i in 0 until elementos.length()) {
            val item = elementos.optJSONObject(i) ?: continue
            mapa[item.optString("id")] = item.optString("texto")
        }
        mapaElementos = mapa
        origemMapa = origem
        urlMapa = url
    }

    /**
     * ID vindo da leitura rapida (modo 2) nao existe na pagina
     * visivel: abre a mesma URL na tela e rele para reconstruir os
     * IDs na mesma ordem ANTES de resolver/confirmar o alvo.
     * Devolve false se a sessao caiu ou o destino foi bloqueado.
     */
    private fun prepararIdVisivel(id: String, geracao: Long): Boolean {
        if (id.isBlank() || origemMapa != 2 || urlMapa.isBlank()) return true
        if (!Logic.urlPermitida(urlMapa) || !dnsPublicoComCache(urlMapa)) return false
        if (!sessaoOk(geracao)) return false
        if (urlAtual != urlMapa) {
            registrar("Transferindo acao do modo 2 para a tela visivel")
            runOnUiThread { webView.loadUrl(urlMapa) }
            esperarCarregar(20_000)
        }
        if (!sessaoOk(geracao)) return false
        lerVisivel(Logic.limitarMax(6000), geracao)
        return sessaoOk(geracao)
    }

    /**
     * Clique em duas fases, vinculado ao elemento real:
     * 1) resolve o alvo na pagina visivel (transferindo do modo 2
     *    antes) e le rotulo/href/tipo reais;
     * 2) se sensivel, confirma sobre o rotulo real;
     * 3) clica no mesmo elemento revalidando o rotulo.
     * Texto casa exato normalizado, nunca substring. Id fora do
     * mapa nao clica sem leitura fresca; id+texto incoerente recusa.
     */
    private fun clicar(pedido: JSONObject, geracao: Long): JSONObject {
        val id = pedido.optString("id").take(20)
        val texto = pedido.optString("texto").take(200)
        if (id.isBlank() && texto.isBlank()) {
            return JSONObject().put("ok", false).put("erro", "informe id ou texto do clique")
        }
        if (!prepararIdVisivel(id, geracao)) return erroSessao()
        val alvo = avaliarJs(webView, JS_RESOLVER_CLIQUE(id, texto))
        if (!alvo.optBoolean("ok")) {
            return JSONObject().put("ok", false)
                .put("erro", alvo.optString("erro", "elemento nao encontrado"))
        }
        val rotuloReal = alvo.optString("rotulo").take(120)
        val hrefReal = alvo.optString("href")
        val tipoReal = alvo.optString("tipo")
        val sensivel = Logic.cliqueSensivel(rotuloReal) ||
            Logic.cliqueSensivel(Logic.destinoParaConfirmacao(hrefReal)) ||
            tipoReal == "submit"
        if (sensivel) {
            val destino = if (hrefReal.isNotBlank()) {
                "\nDestino: ${Logic.destinoParaConfirmacao(hrefReal)}"
            } else {
                ""
            }
            val aprovado = confirmarNaTela(
                "O Ginga quer clicar em \"$rotuloReal\" na pagina " +
                    "\"${tituloAtual.take(120)}\".$destino\n\nClicar?",
                geracao,
            )
            registrar("Clique sensivel " + if (aprovado) "aprovado" else "negado")
            if (!aprovado) {
                return JSONObject().put("ok", false).put("erro", "clique negado na tela")
            }
        }
        if (!sessaoOk(geracao)) return erroSessao()
        val resultado = avaliarJs(
            webView, JS_CLICAR_CONFIRMADO(id, texto, rotuloReal)
        )
        registrar("Ginga clicou num elemento da pagina")
        esperarCarregar(8_000)
        resultado.put("url", Logic.urlSemUserinfoFragmento(urlAtual))
        resultado.put("titulo", tituloAtual.take(300))
        return resultado
    }

    /**
     * Digitacao em duas fases: resolve o campo real (visivel, busca
     * estrita), confirma se for senha/OTP/cartao (sem mostrar o
     * valor), e digita revalidando o mesmo campo.
     */
    private fun digitar(pedido: JSONObject, geracao: Long): JSONObject {
        val id = pedido.optString("id").take(20)
        val rotulo = pedido.optString("campo").take(200)
        val valor = pedido.optString("valor")
        if (id.isBlank() && rotulo.isBlank()) {
            return JSONObject().put("ok", false).put("erro", "informe id ou campo")
        }
        if (valor.length > 10_000) {
            return JSONObject().put("ok", false).put("erro", "valor longo demais")
        }
        if (!prepararIdVisivel(id, geracao)) return erroSessao()
        val campo = avaliarJs(webView, JS_RESOLVER_CAMPO(id, rotulo))
        if (!campo.optBoolean("ok")) {
            return JSONObject().put("ok", false)
                .put("erro", campo.optString("erro", "campo nao encontrado"))
        }
        val tipo = campo.optString("tipo")
        val autocomplete = campo.optString("autocomplete")
        val nomeCampo = campo.optString("nome")
        val rotuloCampo = campo.optString("rotulo").take(80)
            .ifBlank { nomeCampo.take(80) }.ifBlank { tipo }
        if (Logic.campoSensivel(tipo, autocomplete, nomeCampo)) {
            val aprovado = confirmarNaTela(
                "O Ginga quer digitar no campo sensivel \"$rotuloCampo\" " +
                    "(${tipo.ifBlank { "campo" }}) da pagina " +
                    "\"${tituloAtual.take(120)}\".\n\nDigitar?",
                geracao,
            )
            registrar("Digitacao sensivel " + if (aprovado) "aprovada" else "negada")
            if (!aprovado) {
                return JSONObject().put("ok", false)
                    .put("erro", "digitacao negada na tela")
            }
        }
        if (!sessaoOk(geracao)) return erroSessao()
        val resultado = avaliarJs(
            webView, JS_DIGITAR_CONFIRMADO(id, rotulo, tipo, valor)
        )
        // Registro sem o valor digitado: senha nunca entra no log.
        registrar("Ginga digitou num campo da pagina")
        if (pedido.optBoolean("enviar", false) && resultado.optBoolean("ok")) {
            return enviarFormulario(geracao, idCampo = id, rotuloCampo = rotulo)
                .put("digitado", true)
        }
        return resultado
    }

    /**
     * Enviar formulario e acao sensivel: resolve o form real
     * (visivel, ou o do campo digitado), mostra metodo + destino
     * (host+caminho, sem query), confirma e envia revalidando.
     */
    private fun enviarFormulario(
        geracao: Long,
        idCampo: String = "",
        rotuloCampo: String = "",
    ): JSONObject {
        val form = avaliarJs(webView, JS_RESOLVER_FORM(idCampo, rotuloCampo))
        if (!form.optBoolean("ok")) {
            return JSONObject().put("ok", false)
                .put("erro", form.optString("erro", "nenhum formulario visivel na pagina"))
        }
        val metodo = form.optString("metodo", "get").uppercase()
        val destino = Logic.destinoParaConfirmacao(form.optString("acao"))
        val aprovado = confirmarNaTela(
            "O Ginga quer enviar o formulario da pagina " +
                "\"${tituloAtual.take(120)}\".\n\n" +
                "Metodo: $metodo\nDestino: $destino\n\nEnviar?",
            geracao,
        )
        registrar("Envio de formulario " + if (aprovado) "aprovado" else "negado")
        if (!aprovado) {
            return JSONObject().put("ok", false).put("erro", "envio negado na tela")
        }
        if (!sessaoOk(geracao)) return erroSessao()
        val resultado = avaliarJs(
            webView,
            JS_ENVIAR_CONFIRMADO(idCampo, rotuloCampo, metodo.lowercase(), form.optString("acao")),
        )
        esperarCarregar(12_000)
        resultado.put("url", Logic.urlSemUserinfoFragmento(urlAtual))
        resultado.put("titulo", tituloAtual.take(300))
        return resultado
    }

    private fun rolar(pedido: JSONObject, geracao: Long): JSONObject {
        if (!sessaoOk(geracao)) return erroSessao()
        val dy = pedido.optInt("dy", 800).coerceIn(-20_000, 20_000)
        val script = "window.scrollBy(0, $dy); JSON.stringify({ok:true,y:window.scrollY})"
        val resultado = avaliarJs(webView, script)
        registrar("Ginga rolou a pagina")
        return resultado
    }

    private fun esperar(pedido: JSONObject, geracao: Long): JSONObject {
        val texto = pedido.optString("texto").take(500)
        val id = pedido.optString("id").take(20)
        val timeout = Logic.limitarTimeoutMs(pedido.optLong("timeout_ms", 15_000))
        val fim = System.currentTimeMillis() + timeout
        while (System.currentTimeMillis() < fim) {
            if (!sessaoOk(geracao)) return erroSessao()
            if (!carregando) {
                val script = """
                    (function(){
                      ${if (id.isNotBlank()) "if ((window.__ginga||{})[${JSONObject.quote(id)}]) return 'sim';" else ""}
                      ${if (texto.isNotBlank()) "if (document.body && document.body.innerText.toLowerCase().indexOf(${JSONObject.quote(texto.lowercase())})>=0) return 'sim';" else ""}
                      return 'nao';
                    })()
                """.trimIndent()
                val achou = avaliarJsTexto(webView, script)
                if (achou == "sim" || (texto.isBlank() && id.isBlank())) {
                    return JSONObject().put("ok", true)
                        .put("url", Logic.urlSemUserinfoFragmento(urlAtual))
                        .put("titulo", tituloAtual.take(300))
                }
            }
            Thread.sleep(400)
        }
        return JSONObject().put("ok", false).put("erro", "tempo esgotado esperando")
    }

    private fun captura(geracao: Long): JSONObject {
        if (!sessaoOk(geracao)) return erroSessao()
        registrar("Ginga capturou a tela da pagina")
        val trava = CountDownLatch(1)
        val referencia = AtomicReference<JSONObject>()
        runOnUiThread {
            try {
                val largura = webView.width.coerceAtLeast(1)
                val altura = webView.height.coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(largura, altura, Bitmap.Config.ARGB_8888)
                webView.draw(Canvas(bitmap))
                val escala = 720f / largura
                val menor = if (escala < 1f) {
                    Bitmap.createScaledBitmap(
                        bitmap, 720, (altura * escala).toInt().coerceAtLeast(1), true
                    )
                } else {
                    bitmap
                }
                val bytes = ByteArrayOutputStream()
                menor.compress(Bitmap.CompressFormat.JPEG, 70, bytes)
                referencia.set(
                    JSONObject().put("ok", true)
                        .put("formato", "jpeg-base64")
                        .put("largura", menor.width)
                        .put("altura", menor.height)
                        .put(
                            "imagem",
                            Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
                        )
                )
            } catch (e: Exception) {
                referencia.set(
                    JSONObject().put("ok", false).put("erro", "captura falhou")
                )
            } finally {
                trava.countDown()
            }
        }
        trava.await(15, TimeUnit.SECONDS)
        return referencia.get() ?: JSONObject().put("ok", false).put("erro", "captura demorou")
    }


    // ------------------------------------------------------------ JS

    private fun avaliarJs(view: WebView?, script: String): JSONObject {
        val texto = avaliarJsTexto(view, script)
        return try {
            JSONObject(texto)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("erro", "resposta da pagina ilegivel")
                .put("bruto", texto.take(300))
        }
    }

    private fun avaliarJsTexto(view: WebView?, script: String): String {
        if (view == null) return ""
        val trava = CountDownLatch(1)
        val referencia = AtomicReference("")
        runOnUiThread {
            view.evaluateJavascript(script) { valor ->
                referencia.set(desembrulharJs(valor))
                trava.countDown()
            }
        }
        trava.await(15, TimeUnit.SECONDS)
        return referencia.get()
    }

    /** evaluateJavascript devolve a string entre aspas, escapada. */
    private fun desembrulharJs(valor: String?): String {
        if (valor.isNullOrBlank() || valor == "null") return ""
        return try {
            JSONObject("{\"v\":$valor}").optString("v")
        } catch (e: Exception) {
            valor.trim('"')
        }
    }

    companion object {
        /**
         * Funcoes JS compartilhadas: rotulo real do elemento
         * (innerText/aria-label/title/alt aparados; value so de
         * botao submit/button/reset, nunca de campo de texto,
         * senha ou textarea), visibilidade e normalizacao para
         * casamento exato.
         */
        private const val JS_COMUM = """
              function norm(t){return (t||'').toLowerCase().normalize('NFD')
                .replace(/[\u0300-\u036f]/g,'').replace(/[^a-z0-9]+/g,' ').trim();}
              function rotulo(el){
                var cands=[el.innerText,
                  el.getAttribute ? el.getAttribute('aria-label') : '',
                  el.title, el.alt];
                if(el.tagName==='INPUT' &&
                   ['submit','button','reset','image'].indexOf((el.type||'').toLowerCase())>=0){
                  cands.push(el.value);
                }
                for(var i=0;i<cands.length;i++){
                  var v=(cands[i]||'').replace(/\s+/g,' ').trim();
                  if(v) return v.slice(0,120);
                }
                return '';
              }
              function visivel(el){
                var e=window.getComputedStyle(el);
                if(e.display==='none'||e.visibility==='hidden') return false;
                var r=el.getBoundingClientRect();
                return r.width>0 && r.height>0;
              }
              function hrefOk(el){
                var h=el.href||'';
                return /^https?:\/\//i.test(h) ? h.slice(0,2048) : '';
              }
              function resolverClique(id, texto){
                if(id){
                  var el=(window.__ginga||{})[id];
                  if(!el) return {erro:'id nao esta na leitura atual; releia a pagina'};
                  if(texto && norm(rotulo(el))!==norm(texto)){
                    return {erro:'id e texto nao combinam; releia a pagina'};
                  }
                  if(!visivel(el)) return {erro:'elemento nao esta visivel'};
                  return {el:el};
                }
                var els=document.querySelectorAll(
                  'a,button,[role=button],input[type=submit],input[type=button]');
                var achados=[];
                for(var i=0;i<els.length && i<2000;i++){
                  if(visivel(els[i]) && norm(rotulo(els[i]))===norm(texto)){
                    achados.push(els[i]);
                  }
                }
                if(achados.length===0) return {erro:'elemento nao encontrado'};
                if(achados.length>1){
                  return {erro:'texto ambiguo ('+achados.length+' elementos); use o id da leitura'};
                }
                return {el:achados[0]};
              }
              function nomesCampo(el){
                return [el.placeholder||'', el.name||'', el.id||'',
                  el.getAttribute ? (el.getAttribute('aria-label')||'') : '',
                  el.type||''];
              }
              function resolverCampo(id, texto){
                var el=null;
                if(id){
                  el=(window.__ginga||{})[id];
                  if(!el) return {erro:'id nao esta na leitura atual; releia a pagina'};
                  if(texto){
                    var ok=false, nomes=nomesCampo(el);
                    for(var i=0;i<nomes.length;i++){
                      if(norm(nomes[i])===norm(texto)) ok=true;
                    }
                    if(!ok) return {erro:'id e campo nao combinam; releia a pagina'};
                  }
                } else {
                  var els=document.querySelectorAll('input,textarea,select');
                  var achados=[];
                  for(var j=0;j<els.length && j<2000;j++){
                    var nomes2=nomesCampo(els[j]);
                    for(var k=0;k<nomes2.length;k++){
                      if(norm(nomes2[k])===norm(texto)){ achados.push(els[j]); break; }
                    }
                  }
                  if(achados.length===0) return {erro:'campo nao encontrado'};
                  if(achados.length>1){
                    return {erro:'campo ambiguo ('+achados.length+'); use o id da leitura'};
                  }
                  el=achados[0];
                }
                if(['INPUT','TEXTAREA','SELECT'].indexOf(el.tagName)<0){
                  return {erro:'elemento nao e campo de digitacao'};
                }
                if((el.type||'').toLowerCase()==='hidden'){
                  return {erro:'campo oculto nao recebe digitacao'};
                }
                if(!visivel(el)) return {erro:'campo nao esta visivel'};
                if(el.disabled || el.readOnly) return {erro:'campo desabilitado'};
                return {el:el};
              }
              function resolverForm(idCampo, textoCampo){
                if(idCampo || textoCampo){
                  var campo=resolverCampo(idCampo, textoCampo);
                  if(campo.erro) return campo;
                  if(!campo.el.form) return {erro:'campo nao esta num formulario'};
                  return {form:campo.el.form};
                }
                var forms=document.querySelectorAll('form');
                var primeiroVisivel=null;
                for(var i=0;i<forms.length && i<200;i++){
                  var f=forms[i];
                  var botao=f.querySelector('button[type=submit],input[type=submit]');
                  if(botao && visivel(botao)) return {form:f};
                  if(!primeiroVisivel && visivel(f)) primeiroVisivel=f;
                }
                if(primeiroVisivel) return {form:primeiroVisivel};
                return {erro:'nenhum formulario visivel na pagina'};
              }
        """

        fun JS_RESOLVER_CLIQUE(id: String, texto: String): String = """
            (function(){
              $JS_COMUM
              var r=resolverClique(${JSONObject.quote(id)}, ${JSONObject.quote(texto)});
              if(r.erro) return JSON.stringify({ok:false,erro:r.erro});
              return JSON.stringify({ok:true, rotulo:rotulo(r.el),
                href:hrefOk(r.el), tipo:(r.el.type||'').toLowerCase(),
                tag:r.el.tagName.toLowerCase()});
            })()
        """.trimIndent()

        fun JS_CLICAR_CONFIRMADO(id: String, texto: String, rotuloEsperado: String): String = """
            (function(){
              $JS_COMUM
              var r=resolverClique(${JSONObject.quote(id)}, ${JSONObject.quote(texto)});
              if(r.erro) return JSON.stringify({ok:false,erro:r.erro});
              if(norm(rotulo(r.el))!==norm(${JSONObject.quote(rotuloEsperado)})){
                return JSON.stringify({ok:false,erro:'elemento mudou desde a confirmacao; releia a pagina'});
              }
              r.el.scrollIntoView({block:'center'});
              r.el.click();
              return JSON.stringify({ok:true,clicou:rotulo(r.el).slice(0,80)});
            })()
        """.trimIndent()

        fun JS_RESOLVER_CAMPO(id: String, texto: String): String = """
            (function(){
              $JS_COMUM
              var r=resolverCampo(${JSONObject.quote(id)}, ${JSONObject.quote(texto)});
              if(r.erro) return JSON.stringify({ok:false,erro:r.erro});
              var el=r.el;
              return JSON.stringify({ok:true,
                tipo:(el.type||el.tagName).toLowerCase(),
                autocomplete:(el.getAttribute('autocomplete')||'').slice(0,60),
                nome:((el.name||'')+' '+(el.id||'')).trim().slice(0,80),
                rotulo:((el.getAttribute('aria-label')||el.placeholder||'')
                  .replace(/\s+/g,' ').trim()).slice(0,80)});
            })()
        """.trimIndent()

        fun JS_DIGITAR_CONFIRMADO(
            id: String,
            texto: String,
            tipoEsperado: String,
            valor: String,
        ): String = """
            (function(){
              $JS_COMUM
              var r=resolverCampo(${JSONObject.quote(id)}, ${JSONObject.quote(texto)});
              if(r.erro) return JSON.stringify({ok:false,erro:r.erro});
              var alvo=r.el;
              if((alvo.type||alvo.tagName).toLowerCase()!==${JSONObject.quote(tipoEsperado)}){
                return JSON.stringify({ok:false,erro:'campo mudou desde a resolucao; releia a pagina'});
              }
              alvo.focus();
              var proto = alvo.tagName==='TEXTAREA' ? HTMLTextAreaElement.prototype
                : alvo.tagName==='SELECT' ? HTMLSelectElement.prototype
                : HTMLInputElement.prototype;
              var setter = Object.getOwnPropertyDescriptor(proto, 'value');
              if (setter && setter.set) { setter.set.call(alvo, ${JSONObject.quote(valor)}); }
              else { alvo.value = ${JSONObject.quote(valor)}; }
              alvo.dispatchEvent(new Event('input',{bubbles:true}));
              alvo.dispatchEvent(new Event('change',{bubbles:true}));
              return JSON.stringify({ok:true,campo:(alvo.placeholder||alvo.name||alvo.type||'campo').slice(0,60)});
            })()
        """.trimIndent()

        fun JS_RESOLVER_FORM(idCampo: String, textoCampo: String): String = """
            (function(){
              $JS_COMUM
              var r=resolverForm(${JSONObject.quote(idCampo)}, ${JSONObject.quote(textoCampo)});
              if(r.erro) return JSON.stringify({ok:false,erro:r.erro});
              return JSON.stringify({ok:true,
                metodo:(r.form.method||'get').toLowerCase(),
                acao:(r.form.action||location.href).slice(0,2048)});
            })()
        """.trimIndent()

        fun JS_ENVIAR_CONFIRMADO(
            idCampo: String,
            textoCampo: String,
            metodoEsperado: String,
            acaoEsperada: String,
        ): String = """
            (function(){
              $JS_COMUM
              var r=resolverForm(${JSONObject.quote(idCampo)}, ${JSONObject.quote(textoCampo)});
              if(r.erro) return JSON.stringify({ok:false,erro:r.erro});
              var form=r.form;
              if((form.method||'get').toLowerCase()!==${JSONObject.quote(metodoEsperado)} ||
                 (form.action||location.href)!==${JSONObject.quote(acaoEsperada)}){
                return JSON.stringify({ok:false,erro:'formulario mudou desde a confirmacao'});
              }
              var botoes=form.querySelectorAll('button[type=submit],input[type=submit]');
              for(var i=0;i<botoes.length;i++){
                if(visivel(botoes[i])){
                  botoes[i].click();
                  return JSON.stringify({ok:true,via:'botao'});
                }
              }
              if(form.requestSubmit) form.requestSubmit(); else form.submit();
              return JSON.stringify({ok:true,via:'form'});
            })()
        """.trimIndent()

        /**
         * Extracao do DOM com IDs curtos (e1, e2...) guardados em
         * window.__ginga para clicar/digitar depois sem reler tudo.
         * Nunca devolve value de input/textarea (senha/OTP/token):
         * rotulo vem de innerText/aria-label/title/alt, e value so
         * de botao submit/button. Elemento oculto fica fora; href
         * so http/https com teto.
         */
        fun JS_EXTRAIR(max: Int): String = """
            (function(){
              $JS_COMUM
              window.__ginga = {};
              var n = 0;
              function id(el){ n++; var k='e'+n; window.__ginga[k]=el; return k; }
              var elementos = [];
              var seletor = 'a[href],button,[role=button],input,textarea,select';
              var lista = document.querySelectorAll(seletor);
              for (var i=0;i<lista.length && i<2000 && elementos.length<80;i++){
                var el = lista[i];
                if ((el.type||'').toLowerCase()==='hidden') continue;
                if (!visivel(el)) continue;
                var item = {id:id(el), tipo:el.tagName.toLowerCase(),
                            texto:rotulo(el).slice(0,80)};
                var h = hrefOk(el);
                if (h) item.href = h;
                if (el.type) item.campo = el.type;
                if (el.placeholder) item.dica = el.placeholder.slice(0,60);
                elementos.push(item);
              }
              var texto = document.body ? document.body.innerText.replace(/\n{3,}/g,'\n\n') : '';
              return JSON.stringify({
                titulo: (document.title||'').slice(0,300),
                url: (location.href||'').slice(0,2048),
                texto: texto.slice(0, $max),
                texto_total: texto.length,
                truncado: texto.length > $max,
                elementos: elementos
              });
            })()
        """.trimIndent()
    }
}
