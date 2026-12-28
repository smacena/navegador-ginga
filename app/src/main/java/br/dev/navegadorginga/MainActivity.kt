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
 * Navegador do Ginga: navegador leve do Sandro (abas com WebView do
 * sistema, perfil proprio) com um servidor de controle que so existe
 * durante a sessao de tempo livre que ele abre no interruptor.
 *
 * Tres modos de leitura para o Ginga, do mais leve ao mais completo:
 * 1) extracao em Rust sem navegador; 2) WebView enxuto sem imagens,
 * midia, fontes nem rastreadores; 3) interacao visivel nesta tela.
 */
class MainActivity : Activity() {

    /** Uma aba: WebView proprio (estado preservado ao trocar). */
    private class Aba(val id: Long, var view: WebView) {
        var url: String = ""
        var titulo: String = ""
        var carregando: Boolean = false
        val geracaoNavegacao = AtomicInteger(0)
        var restaurarMidia: Runnable? = null
    }

    // webView aponta sempre para a aba ativa: comandos do Ginga e
    // ferramentas manuais operam sobre ela, sem mudar o protocolo.
    private lateinit var webView: WebView
    private val estadoAbas = Logic.Abas()
    private val abas = mutableListOf<Aba>()
    private var textoAbas: TextView? = null
    private var botaoAbasView: FrameLayout? = null
    @Volatile private var contagemAbasCache = 1
    @Volatile private var indiceAtivaCache = 0
    private var intentTratado = false
    private val abaAtiva: Aba get() = abas.first { it.id == estadoAbas.ativaId }

    // Video em tela cheia (custom view do WebChromeClient).
    private var vistaTelaCheia: View? = null
    private var callbackTelaCheia: WebChromeClient.CustomViewCallback? = null
    private var abaTelaCheia: Aba? = null
    private var pedidoFocoAudio: android.media.AudioFocusRequest? = null

    // Ultimo toque fisico na pagina (janela de midia com som).
    @Volatile private var ultimoToqueMs: Long = 0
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

    // Activity encerrada: dialogo nenhum abre depois (orfao).
    @Volatile private var encerrada = false
    // Dialogos abertos: voltar fecha o dialogo, nao navega atras dele.
    private val dialogosAbertos =
        java.util.Collections.synchronizedSet(mutableSetOf<Dialog>())
    // Referencias para reconstruir cores em onConfigurationChanged
    // sem matar sessao nem pagina.
    private var raizView: LinearLayout? = null
    private var barraSuperior: LinearLayout? = null
    private var linhaSessaoView: LinearLayout? = null
    private var botaoTempo: Button? = null
    private val botoesIcone = mutableListOf<ImageButton>()
    // Navegacao segurada esperando DNS (frame principal): so a
    // ultima pedida carrega quando a validacao aprova.
    private val geracaoNavegacaoSegurada = AtomicInteger(0)
    private val geracaoNavegacaoRapida = AtomicInteger(0)
    private val executorNavegacao = Executors.newFixedThreadPool(2) { fio ->
        Thread(fio, "ginga-navegacao").apply { isDaemon = true }
    }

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
    @Volatile private var abaMapa: Long = -1L

    private val servidor = ControlServer(
        sessaoAtiva = { sessao.ativa(SystemClock.elapsedRealtime()) },
        geracaoSessao = { sessao.geracao },
        sessaoValida = { geracao ->
            sessao.valida(geracao, SystemClock.elapsedRealtime())
        },
        executar = { pedido, geracao, deadline ->
            executarComando(pedido, geracao, deadline)
        },
        registrar = { mensagem -> registrar(mensagem) },
        aoPararInesperado = {
            runOnUiThread {
                avisar("Servidor de controle parou; sessao encerrada")
                fecharSessao("servidor de controle parou inesperadamente")
            }
        },
    )

    private fun sessaoOk(geracao: Long): Boolean =
        sessao.valida(geracao, SystemClock.elapsedRealtime())

    private fun erroSessao(): JSONObject = JSONObject().put("ok", false)
        .put("erro", "sessao de controle encerrada ou trocada")

    // ------------------------------------------------------------ UI

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        montarInterface()
        carregarRegistro()
        tratarIntent(intent)
        atualizarCallbackVoltar()
        if (!intentTratado && urlAtual.isBlank()) {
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
            botoesIcone.add(this)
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
        // Mais de 2 botoes empilham na vertical: 4 botoes lado a
        // lado nao cabem no celular (tempo da sessao, seletor).
        val empilhar = botoes.size > 2
        val linhaBotoes = LinearLayout(this).apply {
            orientation = if (empilhar) {
                LinearLayout.VERTICAL
            } else {
                LinearLayout.HORIZONTAL
            }
            gravity = if (empilhar) Gravity.CENTER else Gravity.END or Gravity.CENTER_VERTICAL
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
                layoutParams = if (empilhar) {
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(48)
                    ).apply { topMargin = dp(10) }
                } else {
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)
                    ).apply { leftMargin = dp(10) }
                }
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
        dialogo.setOnDismissListener {
            dialogosAbertos.remove(dialogo)
            relogio.post { atualizarCallbackVoltar() }
        }
        // Barra de navegacao/teclado nao cobre os botoes do dialogo.
        aplicarInsetsInferiores(caixa, dp(16))
        return dialogo
    }

    /** So mostra dialogo com a Activity viva (sem dialogo orfao). */
    private fun mostrarDialogo(dialogo: Dialog) {
        if (encerrada || isFinishing || isDestroyed) return
        dialogosAbertos.add(dialogo)
        dialogo.show()
        atualizarCallbackVoltar()
    }

    /**
     * Insets (targetSdk 36 desenha atras das barras): topo =
     * statusBars, embaixo = navigationBars + ime, o maior dos dois.
     */
    private fun aplicarInsets(raiz: View) {
        raiz.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val tipos = android.view.WindowInsets.Type.statusBars() or
                    android.view.WindowInsets.Type.navigationBars() or
                    android.view.WindowInsets.Type.ime()
                val barras = insets.getInsets(tipos)
                view.setPadding(barras.left, barras.top, barras.right, barras.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(
                    insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom,
                )
            }
            insets
        }
    }

    /** Padding inferior extra = base + navigationBars/ime. */
    private fun aplicarInsetsInferiores(view: View, base: Int) {
        val esquerda = view.paddingLeft
        val topo = view.paddingTop
        val direita = view.paddingRight
        view.setOnApplyWindowInsetsListener { v, insets ->
            val inferior = if (Build.VERSION.SDK_INT >= 30) {
                val tipos = android.view.WindowInsets.Type.navigationBars() or
                    android.view.WindowInsets.Type.ime()
                insets.getInsets(tipos).bottom
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetBottom
            }
            v.setPadding(esquerda, topo, direita, base + inferior)
            insets
        }
    }

    /**
     * Tema/fonte/densidade mudou com configChanges no manifesto:
     * cores da barra/menu sao reconstruidas sem matar sessao nem
     * pagina. Dialogo ja aberto mantem as cores ate reabrir (menu e
     * dialogos novos ja nascem com as cores novas); tamanho de
     * fonte/densidade de view ja criada fica como esta.
     */
    override fun onConfigurationChanged(novaConfig: Configuration) {
        super.onConfigurationChanged(novaConfig)
        raizView?.setBackgroundColor(corFundo)
        barraSuperior?.setBackgroundColor(corSuperficie)
        linhaSessaoView?.setBackgroundColor(corSuperficie)
        if (::barraEndereco.isInitialized) {
            barraEndereco.setTextColor(corTexto)
            barraEndereco.setHintTextColor(corSuave)
            barraEndereco.background = fundoArredondado(corFundo, 24, corBorda)
        }
        if (::interruptor.isInitialized) interruptor.setTextColor(corTexto)
        if (::textoSessao.isInitialized) textoSessao.setTextColor(corSuave)
        botaoTempo?.apply {
            background = fundoArredondado(corSuperficie, 20, corBorda)
            setTextColor(corDestaque)
        }
        if (::progresso.isInitialized) {
            progresso.progressTintList =
                android.content.res.ColorStateList.valueOf(corDestaque)
            progresso.progressBackgroundTintList =
                android.content.res.ColorStateList.valueOf(corBorda)
        }
        botoesIcone.forEach { it.setColorFilter(corTexto) }
        textoAbas?.apply {
            setTextColor(corTexto)
            background = fundoArredondado(corSuperficie, 8, corTexto)
        }
        atualizarTextoSessao()
        atualizarCallbackVoltar()
    }

    private fun montarInterface() {
        val raiz = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(corFundo)
        }
        raizView = raiz
        aplicarInsets(raiz)

        // Barra superior: navegacao, endereco arredondado, acoes.
        val barra = LinearLayout(this).apply {
            barraSuperior = this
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
            // Endereco nao e texto comum: sem autocorrecao/sugestao,
            // e tocar seleciona tudo para digitar por cima.
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_URI or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSelectAllOnFocus(true)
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
        barra.addView(botaoAbas())
        barra.addView(botaoIcone(R.drawable.ic_menu, "Menu") { mostrarMenu() })
        raiz.addView(barra)

        // Linha do controle: interruptor, estado e tempo.
        val linhaSessao = LinearLayout(this).apply {
            linhaSessaoView = this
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
            botaoTempo = this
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
        raiz.addView(recipienteWebView)
        setContentView(raiz)
        criarAba(ativar = true)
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
        @Suppress("DEPRECATION")
        ajustes.saveFormData = false
        // target=_blank/window.open com gesto vira aba nova
        // (onCreateWindow); sem gesto, continua barrado.
        ajustes.javaScriptCanOpenWindowsAutomatically = false
        ajustes.setSupportMultipleWindows(true)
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

    /** Host ja aprovado no cache DNS positivo (ou IP literal publico). */
    private fun hostEmCachePositivo(url: String): Boolean {
        val host = try {
            java.net.URI(url).host?.lowercase()?.trimEnd('.')
        } catch (e: Exception) {
            null
        } ?: return false
        if (Logic.hostPrivadoOuLocal(host)) return false
        if (host.all { it.isDigit() || it == '.' } || host.contains(':')) return true
        val (vence, publico) = cacheDns[host] ?: return false
        return publico && vence > SystemClock.elapsedRealtime()
    }

    private fun bloquearNavegacao(url: String, rapido: Boolean, aba: Aba? = null) {
        registrarPagina("Navegacao bloqueada", url)
        if (rapido) {
            carregandoRapido = false
        } else if (aba == null || aba.id == estadoAbas.ativaId) {
            avisarCurto("Link bloqueado: so http/https publico")
        }
    }

    /**
     * Carrega so depois de validar o DNS do host (fora da UI
     * thread), quando ele ainda nao esta no cache positivo. O
     * loadUrl programatico nao passa por shouldOverrideUrlLoading
     * e, se passasse, o host ja estaria no cache: sem loop.
     * Navegacao mais nova cancela a segurada anterior.
     */
    private fun carregarComDnsValidado(
        url: String, rapido: Boolean, aba: Aba? = null,
    ) {
        // Alvo: modo rapido, aba indicada ou aba ativa. A aba e
        // capturada agora: trocar de aba no meio nao desvia a
        // navegacao segurada para a aba errada.
        val alvo = aba ?: if (::webView.isInitialized && abas.isNotEmpty()) {
            abaAtiva
        } else {
            null
        }
        // Toda navegacao nova cancela a segurada anterior da aba.
        if (!rapido) alvo?.geracaoNavegacao?.incrementAndGet()
        fun carregar() {
            if (rapido) {
                webViewRapido?.loadUrl(url)
            } else if (alvo != null) {
                // Carregar atras nao pode herdar a janela de midia
                // do toque que clicou o link: sem autoplay com som.
                if (alvo.id != estadoAbas.ativaId) {
                    alvo.view.settings.mediaPlaybackRequiresUserGesture = true
                }
                alvo.view.loadUrl(url)
            }
        }
        if (url == "about:blank") {
            runOnUiThread { carregar() }
            return
        }
        if (!Logic.urlPermitida(url)) {
            bloquearNavegacao(url, rapido, aba)
            return
        }
        if (hostEmCachePositivo(url)) {
            runOnUiThread { carregar() }
            return
        }
        val contador = if (rapido) {
            geracaoNavegacaoRapida
        } else {
            alvo?.geracaoNavegacao ?: geracaoNavegacaoSegurada
        }
        val geracao = contador.get()
        executorNavegacao.execute {
            val aprovado = dnsPublicoComCache(url)
            runOnUiThread {
                if (encerrada || geracao != contador.get()) {
                    return@runOnUiThread
                }
                if (aprovado) {
                    // Aba fechada no meio: nao carrega em view morta.
                    if (rapido || alvo == null || alvo in abas) carregar()
                } else {
                    bloquearNavegacao(url, rapido, aba)
                }
            }
        }
    }

    /**
     * Frame principal (link, redirect de documento): host literal
     * nao basta. Fora do cache DNS positivo, a navegacao e segurada
     * (retorna true), o DNS e validado fora da UI thread e so
     * carrega se aprovar; reprovado bloqueia, registra e avisa.
     * Limite da API: redirect de subrecurso nao passa por aqui nem
     * e interceptavel; a barreira e a interceptacao do pedido
     * inicial (shouldInterceptRequest) e o servidor de controle
     * recusar conexao do proprio aparelho.
     */
    private fun decidirNavegacaoPrincipal(
        url: String, rapido: Boolean, aba: Aba? = null,
    ): Boolean {
        if (url == "about:blank") return false
        if (!Logic.urlPermitida(url)) {
            bloquearNavegacao(url, rapido, aba)
            return true
        }
        if (hostEmCachePositivo(url)) return false
        carregarComDnsValidado(url, rapido, aba)
        return true
    }

    private fun respostaBloqueada(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    private fun configurarWebView(aba: Aba) {
        val view = aba.view
        aplicarAjustes(view, rapido = false)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        // Toque fisico abre a janela de midia com som (ver
        // Logic.midiaLiberada); comando remoto nao e toque.
        view.setOnTouchListener { _, evento ->
            if (evento.action == android.view.MotionEvent.ACTION_DOWN) {
                ultimoToqueMs = SystemClock.elapsedRealtime()
                view.settings.mediaPlaybackRequiresUserGesture = false
                aba.restaurarMidia?.let { relogio.removeCallbacks(it) }
                val restaurar = Runnable {
                    if (aba in abas && !Logic.midiaLiberada(
                            ultimoToqueMs, SystemClock.elapsedRealtime()
                        )
                    ) {
                        view.settings.mediaPlaybackRequiresUserGesture = true
                    }
                }
                aba.restaurarMidia = restaurar
                relogio.postDelayed(restaurar, Logic.JANELA_MIDIA_MS + 1_000)
            }
            false
        }

        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                pedido: WebResourceRequest?,
            ): Boolean {
                val url = pedido?.url?.toString().orEmpty()
                // So http/https publico navega; file:, content:,
                // javascript:, intent:, tel:, mailto: e rede interna
                // ficam fora, com DNS validado antes de carregar.
                return decidirNavegacaoPrincipal(url, rapido = false, aba = aba)
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: android.webkit.SslErrorHandler?,
                erro: android.net.http.SslError?,
            ) {
                // Erro de certificado nunca e ignorado.
                handler?.cancel()
                registrarPagina("Erro de certificado; pagina bloqueada", aba.url)
                if (aba.id == estadoAbas.ativaId) {
                    avisarCurto("Erro de certificado; pagina bloqueada")
                }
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
                aba.carregando = true
                aba.url = url.orEmpty()
                if (aba.id == estadoAbas.ativaId) {
                    carregando = true
                    urlAtual = aba.url
                    runOnUiThread {
                        if (aba.id == estadoAbas.ativaId) {
                            progresso.visibility = View.VISIBLE
                            if (!barraEndereco.isFocused) {
                                barraEndereco.setText(aba.url)
                            }
                        }
                    }
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                aba.carregando = false
                aba.url = url.orEmpty()
                aba.titulo = view?.title.orEmpty().take(300)
                CookieManager.getInstance().flush()
                if (aba.id == estadoAbas.ativaId) {
                    carregando = false
                    urlAtual = aba.url
                    tituloAtual = aba.titulo
                    runOnUiThread {
                        atualizarCallbackVoltar()
                        if (aba.id == estadoAbas.ativaId) {
                            progresso.visibility = View.GONE
                            if (!barraEndereco.isFocused) {
                                barraEndereco.setText(aba.url)
                            }
                        }
                    }
                }
            }

            override fun doUpdateVisitedHistory(
                view: WebView?,
                url: String?,
                isReload: Boolean,
            ) {
                if (!url.isNullOrBlank()) {
                    aba.url = url
                    if (aba.id == estadoAbas.ativaId) urlAtual = url
                }
                runOnUiThread { atualizarCallbackVoltar() }
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detalhe: RenderProcessGoneDetail?,
            ): Boolean {
                // Processo de renderizacao morreu: troca o WebView
                // em vez de derrubar o app.
                registrar("Processo da pagina morreu; navegador reaberto")
                runOnUiThread { recriarWebView(aba) }
                return true
            }
        }
        view.webChromeClient = clienteChrome(aba)
        view.setDownloadListener { url, agente, disposicao, tipo, _ ->
            if (!Logic.urlPermitida(url)) {
                registrarPagina("Download bloqueado", url)
                if (aba.id == estadoAbas.ativaId) {
                    avisarCurto("Download bloqueado: so http/https publico")
                }
                return@setDownloadListener
            }
            val nome = URLUtil.guessFileName(url, disposicao, tipo)
                .replace(Regex("[^A-Za-z0-9._-]"), "_").take(120)
            val origem = Logic.urlParaRegistro(url)
            // DNS conferido antes de confirmar/enfileirar, fora da
            // UI thread. Redirect que o DownloadManager seguir
            // depois nao e conferido (dito na confirmacao).
            executorNavegacao.execute {
                if (!dnsPublicoComCache(url)) {
                    registrarPagina("Download bloqueado (DNS interno)", url)
                    if (aba.id == estadoAbas.ativaId) {
                        avisarCurto("Download bloqueado: destino interno")
                    }
                    return@execute
                }
                threadConfirmacao(
                    "Baixar o arquivo \"$nome\"\n\nOrigem: $origem\n\n" +
                        "O Android baixa pelo DownloadManager; se ele " +
                        "seguir um redirect, esse salto nao e conferido." +
                        "\n\nBaixar?"
                ) { aprovado ->
                    if (aprovado) baixar(url, nome, agente)
                    registrar(
                        "Download de $origem " + if (aprovado) "aprovado" else "negado"
                    )
                }
            }
        }
    }

    private fun recriarWebView(aba: Aba) {
        val eraAtiva = aba.id == estadoAbas.ativaId
        try {
            recipienteWebView.removeView(aba.view)
            aba.view.destroy()
        } catch (e: Exception) {
            // segue para o novo
        }
        aba.url = ""
        aba.titulo = ""
        aba.carregando = false
        aba.view = novoWebView()
        configurarWebView(aba)
        if (abaTelaCheia === aba) sairTelaCheia(avisarWebView = true)
        if (eraAtiva) {
            webView = aba.view
            urlAtual = ""
            tituloAtual = ""
            carregando = false
            mapaElementos = emptyMap()
            urlMapa = ""
            abaMapa = -1L
            barraEndereco.setText("")
            progresso.visibility = View.GONE
            recipienteWebView.addView(aba.view)
            aba.view.loadUrl("about:blank")
            atualizarCallbackVoltar()
            avisar("A pagina travou e a aba foi reaberta")
        }
    }

    private fun novoWebView(): WebView = WebView(this).apply {
        layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        )
    }


    // ---------------------------------------------------------- abas

    /** Botao de abas da barra: quadrado com o contador dentro. */
    private fun botaoAbas(): FrameLayout {
        val contador = TextView(this).apply {
            textoAbas = this
            text = "1"
            textSize = 13f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(corTexto)
            background = fundoArredondado(corSuperficie, 8, corTexto)
            layoutParams = FrameLayout.LayoutParams(dp(26), dp(26)).apply {
                gravity = Gravity.CENTER
            }
        }
        return FrameLayout(this).apply {
            botaoAbasView = this
            contentDescription = "Abas: 1"
            isClickable = true
            isFocusable = true
            background = fundoRipple()
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            addView(contador)
            setOnClickListener { mostrarAbas() }
        }
    }

    private fun atualizarContadorAbas() {
        textoAbas?.text = abas.size.toString()
        botaoAbasView?.contentDescription = "Abas: ${abas.size}"
        contagemAbasCache = abas.size
        indiceAtivaCache = estadoAbas.indiceAtiva
    }

    /**
     * Cria aba nova (WebView proprio). Null no limite. Ativar
     * troca a tela para ela; sem ativar, nasce pausada atras.
     */
    private fun criarAba(ativar: Boolean): Aba? {
        val anterior = estadoAbas.ativaId
        val id = estadoAbas.abrir() ?: return null
        val aba = Aba(id, novoWebView())
        abas.add(aba)
        configurarWebView(aba)
        if (ativar) {
            mostrarAba(aba)
        } else {
            // abrir() ativou a nova no estado; sem mostrar, a ativa
            // continua sendo a anterior (estado e tela coerentes).
            if (anterior > 0) estadoAbas.ativar(anterior)
            aba.view.onPause()
        }
        atualizarContadorAbas()
        return aba
    }

    /** Poe a aba na tela e pausa a anterior (sem som vazando). */
    private fun mostrarAba(aba: Aba) {
        if (vistaTelaCheia != null && abaTelaCheia !== aba) {
            sairTelaCheia(avisarWebView = true)
        }
        if (::webView.isInitialized && webView !== aba.view) {
            recipienteWebView.removeView(webView)
            webView.onPause()
        }
        estadoAbas.ativar(aba.id)
        webView = aba.view
        if (aba.view.parent == null) recipienteWebView.addView(aba.view)
        aba.view.onResume()
        urlAtual = aba.url
        tituloAtual = aba.titulo
        carregando = aba.carregando
        // Mapa de elementos era da aba anterior: ids nao atravessam.
        mapaElementos = emptyMap()
        urlMapa = ""
        abaMapa = -1L
        barraEndereco.clearFocus()
        barraEndereco.setText(aba.url)
        progresso.visibility = if (aba.carregando) View.VISIBLE else View.GONE
        atualizarContadorAbas()
        atualizarCallbackVoltar()
    }

    private fun fecharAba(aba: Aba) {
        if (abaTelaCheia === aba) sairTelaCheia(avisarWebView = true)
        aba.restaurarMidia?.let { relogio.removeCallbacks(it) }
        val eraAtiva = aba.id == estadoAbas.ativaId
        val ativaDepois = estadoAbas.fechar(aba.id)
        abas.remove(aba)
        try {
            recipienteWebView.removeView(aba.view)
            aba.view.stopLoading()
            aba.view.destroy()
        } catch (e: Exception) {
            // ja morta
        }
        if (eraAtiva) {
            mapaElementos = emptyMap()
            urlMapa = ""
            abaMapa = -1L
        }
        if (abas.isEmpty()) {
            // Fechou a unica: Logic.Abas ja abriu o id substituto.
            val nova = Aba(ativaDepois, novoWebView())
            abas.add(nova)
            configurarWebView(nova)
            mostrarAba(nova)
            nova.view.loadUrl("about:blank")
        } else if (eraAtiva) {
            mostrarAba(abas.first { it.id == ativaDepois })
        } else {
            atualizarContadorAbas()
            atualizarCallbackVoltar()
        }
    }

    /** Lista de abas: tocar troca, X fecha, botao abre nova. */
    private fun mostrarAbas() {
        val dialogo = Dialog(this)
        dialogo.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val folha = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = fundoArredondado(corSuperficie, 24, corBorda)
            setPadding(dp(20), dp(18), dp(20), dp(14))
        }
        folha.addView(
            textoEstilo("Abas (${abas.size})", 19f, corTexto, negrito = true)
        )
        val lista = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, 0)
        }
        for (aba in abas.toList()) {
            val ativa = aba.id == estadoAbas.ativaId
            val linha = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                minimumHeight = dp(60)
                background = if (ativa) {
                    fundoArredondado(corDestaqueFundo, 14)
                } else {
                    fundoRipple()
                }
                setPadding(dp(12), dp(8), dp(4), dp(8))
                val nome = aba.titulo.ifBlank {
                    Logic.hostDaUrl(aba.url) ?: "Nova aba"
                }
                contentDescription =
                    (if (ativa) "Aba atual: " else "Trocar para a aba: ") + nome
                setOnClickListener {
                    dialogo.dismiss()
                    if (aba in abas) mostrarAba(aba)
                }
            }
            val textos = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                importantForAccessibility =
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                )
            }
            textos.addView(textoEstilo(
                aba.titulo.ifBlank { "Nova aba" }, 16f, corTexto,
                negrito = ativa,
            ).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            textos.addView(textoEstilo(
                Logic.hostDaUrl(aba.url) ?: "pagina em branco", 13f, corSuave
            ).apply {
                setPadding(0, dp(3), 0, 0)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            linha.addView(textos)
            linha.addView(ImageButton(this).apply {
                setImageResource(R.drawable.ic_fechar)
                setColorFilter(corSuave)
                contentDescription = "Fechar aba " + aba.titulo.ifBlank {
                    Logic.hostDaUrl(aba.url) ?: "em branco"
                }
                background = fundoRipple()
                setPadding(dp(12), dp(12), dp(12), dp(12))
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                setOnClickListener {
                    fecharAba(aba)
                    dialogo.dismiss()
                    mostrarAbas()
                }
            })
            lista.addView(linha)
        }
        folha.addView(ScrollView(this).apply {
            addView(lista)
            // Teto de altura: com 10 abas a folha nao estoura a
            // tela nem esconde o "Nova aba" (paisagem/fonte grande).
            val teto = (resources.displayMetrics.heightPixels * 0.55).toInt()
            val estimado = dp(60) * abas.size + dp(12)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                minOf(estimado, teto),
            )
        })
        folha.addView(Button(this).apply {
            text = "Nova aba"
            isAllCaps = false
            textSize = 15f
            minHeight = dp(48)
            background = fundoArredondado(corDestaque, 24)
            setTextColor(if (escuro) 0xFF06231C.toInt() else 0xFFFFFFFF.toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)
            ).apply { topMargin = dp(14) }
            setOnClickListener {
                dialogo.dismiss()
                val nova = criarAba(ativar = true)
                if (nova == null) {
                    avisar("Limite de ${Logic.MAX_ABAS} abas; feche uma antes")
                } else {
                    nova.view.loadUrl("about:blank")
                    barraEndereco.requestFocus()
                }
            }
        })
        aplicarInsetsInferiores(folha, dp(14))
        dialogo.setContentView(folha)
        dialogo.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            setGravity(Gravity.BOTTOM)
        }
        dialogo.setOnDismissListener {
            dialogosAbertos.remove(dialogo)
            relogio.post { atualizarCallbackVoltar() }
        }
        mostrarDialogo(dialogo)
    }

    // ---------------------------------------------- video/tela cheia

    private fun esconderBarrasSistema(esconder: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) {
            val controlador = window.insetsController ?: return
            if (esconder) {
                controlador.systemBarsBehavior =
                    android.view.WindowInsetsController
                        .BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controlador.hide(
                    android.view.WindowInsets.Type.systemBars()
                )
            } else {
                controlador.show(
                    android.view.WindowInsets.Type.systemBars()
                )
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (esconder) {
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            } else {
                View.SYSTEM_UI_FLAG_VISIBLE
            }
        }
    }

    /** Foco de audio para o video nao nascer mudo por disputa. */
    private fun pedirFocoAudio() {
        try {
            val audio = getSystemService(AUDIO_SERVICE)
                as android.media.AudioManager
            val pedido = android.media.AudioFocusRequest.Builder(
                android.media.AudioManager.AUDIOFOCUS_GAIN
            ).setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(
                        android.media.AudioAttributes.CONTENT_TYPE_MOVIE
                    )
                    .build()
            ).build()
            pedidoFocoAudio = pedido
            audio.requestAudioFocus(pedido)
        } catch (e: Exception) {
            // sem foco explicito o WebView ainda toca; nao trava
        }
    }

    private fun sairTelaCheia(avisarWebView: Boolean) {
        val vista = vistaTelaCheia ?: return
        vistaTelaCheia = null
        (vista.parent as? ViewGroup)?.removeView(vista)
        esconderBarrasSistema(false)
        val callback = callbackTelaCheia
        callbackTelaCheia = null
        abaTelaCheia = null
        pedidoFocoAudio?.let { pedido ->
            try {
                (getSystemService(AUDIO_SERVICE)
                    as android.media.AudioManager)
                    .abandonAudioFocusRequest(pedido)
            } catch (e: Exception) {
                // segue sem foco para abandonar
            }
        }
        pedidoFocoAudio = null
        if (avisarWebView) callback?.onCustomViewHidden()
        relogio.post { atualizarCallbackVoltar() }
    }

    private fun clienteChrome(aba: Aba? = null): WebChromeClient =
        object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, novoProgresso: Int) {
            if (aba != null && aba.id == estadoAbas.ativaId) {
                runOnUiThread { progresso.progress = novoProgresso }
            }
        }

        override fun onReceivedTitle(view: WebView?, titulo: String?) {
            if (aba != null) aba.titulo = titulo.orEmpty().take(300)
            if (aba != null && aba.id == estadoAbas.ativaId) {
                tituloAtual = titulo.orEmpty().take(300)
            }
        }

        /** target=_blank/window.open: aba nova, nunca some. */
        override fun onCreateWindow(
            view: WebView?,
            isDialog: Boolean,
            isUserGesture: Boolean,
            resultMsg: android.os.Message?,
        ): Boolean {
            // Popup sem gesto ou de aba atras nao rouba o foco.
            if (aba == null || !isUserGesture ||
                aba.id != estadoAbas.ativaId
            ) {
                return false
            }
            val transporte = resultMsg?.obj as? WebView.WebViewTransport
                ?: return false
            val nova = criarAba(ativar = true) ?: run {
                avisar("Limite de ${Logic.MAX_ABAS} abas; feche uma antes")
                return false
            }
            transporte.webView = nova.view
            resultMsg.sendToTarget()
            return true
        }

        override fun onCloseWindow(view: WebView?) {
            if (aba != null) fecharAba(aba)
        }

        /** Video em tela cheia de verdade (G1 e afins). */
        override fun onShowCustomView(
            vista: View?,
            callback: CustomViewCallback?,
        ) {
            if (vista == null || aba == null) {
                callback?.onCustomViewHidden()
                return
            }
            sairTelaCheia(avisarWebView = true)
            vistaTelaCheia = vista
            callbackTelaCheia = callback
            abaTelaCheia = aba
            // Toque no video em tela cheia renova a janela de
            // midia (pausar/retomar nao volta mudo).
            vista.setOnTouchListener { _, evento ->
                if (evento.action == android.view.MotionEvent.ACTION_DOWN) {
                    ultimoToqueMs = SystemClock.elapsedRealtime()
                    aba.view.settings.mediaPlaybackRequiresUserGesture = false
                }
                false
            }
            vista.setBackgroundColor(Color.BLACK)
            (window.decorView as FrameLayout).addView(
                vista,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
            esconderBarrasSistema(true)
            pedirFocoAudio()
            atualizarCallbackVoltar()
        }

        override fun onHideCustomView() {
            // So a aba dona fecha a propria tela cheia.
            if (aba != null && abaTelaCheia === aba) {
                sairTelaCheia(avisarWebView = false)
            }
        }

        override fun onPermissionRequest(pedido: PermissionRequest) {
            // Sem permissao Android correspondente, conceder nao
            // funcionaria: nega direto e registra (decisao pendente).
            pedido.deny()
            registrarPagina("Permissao de site negada", pedido.origin.toString())
        }

        override fun onGeolocationPermissionsShowPrompt(
            origem: String,
            callback: GeolocationPermissions.Callback,
        ) {
            callback.invoke(origem, false, false)
            registrarPagina("Localizacao negada", origem)
        }

        override fun onJsAlert(
            view: WebView?,
            url: String?,
            mensagem: String?,
            resultado: JsResult?,
        ): Boolean {
            // Alert nao trava a UI: mostra curto (com teto de
            // toasts) e confirma.
            if (aba != null && aba.id == estadoAbas.ativaId) {
                avisarPagina(mensagem.orEmpty().take(200))
            }
            registrarPagina("Alerta da pagina", url)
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
            registrarPagina("Confirmacao da pagina negada", url)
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
            registrarPagina("Prompt da pagina negado", url)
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
            avisarCurto("Endereco bloqueado: so http/https publico")
            registrarPagina("Endereco bloqueado", url)
            return
        }
        carregarComDnsValidado(url, rapido = false)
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

    /** Link de fora nao pisa na pagina aberta: aba nova. */
    private fun abaParaLinkExterno(): Aba? {
        val atual = abaAtiva
        if (atual.url.isBlank() || atual.url == "about:blank") return atual
        val nova = criarAba(ativar = true)
        if (nova == null) {
            avisar("Limite de ${Logic.MAX_ABAS} abas; link nao aberto")
        }
        return nova
    }

    private fun tratarIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString?.let { url ->
                if (Logic.urlPermitida(url)) {
                    abaParaLinkExterno()?.let { destino ->
                        intentTratado = true
                        carregarComDnsValidado(url, rapido = false, aba = destino)
                    }
                } else {
                    registrarPagina("Link externo bloqueado", url)
                    avisarCurto("Link bloqueado: so http/https publico")
                }
            }
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let { texto ->
                // So abre se houver URL http/https no texto; texto
                // comum compartilhado nao vira busca nem navegacao.
                val url = Logic.extrairUrlHttpDoTexto(texto)
                if (url != null) {
                    abaParaLinkExterno()?.let { destino ->
                        intentTratado = true
                        carregarComDnsValidado(url, rapido = false, aba = destino)
                    }
                } else {
                    avisar("Texto compartilhado sem link http/https; nada aberto")
                    registrarPagina("Texto compartilhado sem link", null)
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
        // Com dialogo aberto, voltar fecha o dialogo (confirmacao
        // sensivel vira "Nao"), nunca navega atras dele.
        val podeVoltar = vistaTelaCheia != null ||
            dialogosAbertos.any { it.isShowing } ||
            (::webView.isInitialized && webView.canGoBack())
        if (podeVoltar && !callbackVoltarRegistrado) {
            val callback = OnBackInvokedCallback {
                val dialogo = synchronized(dialogosAbertos) {
                    dialogosAbertos.lastOrNull { it.isShowing }
                }
                if (dialogo == null && vistaTelaCheia != null) {
                    sairTelaCheia(avisarWebView = true)
                    relogio.post { atualizarCallbackVoltar() }
                    return@OnBackInvokedCallback
                }
                if (dialogo != null) {
                    dialogo.cancel()
                    relogio.post { atualizarCallbackVoltar() }
                } else if (::webView.isInitialized && webView.canGoBack()) {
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
        val dialogo = synchronized(dialogosAbertos) {
            dialogosAbertos.lastOrNull { it.isShowing }
        }
        if (dialogo == null && vistaTelaCheia != null) {
            sairTelaCheia(avisarWebView = true)
            return
        }
        if (dialogo != null) {
            dialogo.cancel()
        } else if (webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onTrimMemory(nivel: Int) {
        super.onTrimMemory(nivel)
        // Pressao de memoria: aba atras ja esta pausada; o WebView
        // rapido (modo 2) e descartavel.
        if (nivel >= TRIM_MEMORY_RUNNING_LOW) {
            webViewRapido?.destroy()
            webViewRapido = null
            carregandoRapido = false
        }
    }

    override fun onPause() {
        super.onPause()
        if (::webView.isInitialized) webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) webView.onResume()
    }

    override fun onDestroy() {
        encerrada = true
        cancelarConfirmacaoPendente()
        servidor.parar()
        sessao.fechar()
        executorFerramentas.shutdownNow()
        executorNavegacao.shutdownNow()
        sairTelaCheia(avisarWebView = false)
        webViewRapido?.destroy()
        for (aba in abas) {
            try {
                aba.view.destroy()
            } catch (e: Exception) {
                // segue destruindo as outras
            }
        }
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
            // Sessao venceu com o dialogo aberto: aplicar e abertura
            // nova completa (servidor + tique + interruptor), nunca
            // "extensao" fantasma com a porta fechada.
            val sessaoViva = sessao.ativa(SystemClock.elapsedRealtime())
            when {
                abrir || !sessaoViva -> {
                    if (!abrir) {
                        registrar("Sessao tinha vencido; abrindo sessao nova")
                        ignorarInterruptor = true
                        interruptor.isChecked = true
                        ignorarInterruptor = false
                    }
                    abrirSessao(minutos)
                }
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
        ).also { mostrarDialogo(it) }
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
            if (!servidor.estaRodando()) {
                avisar("Servidor de controle parou; sessao encerrada")
                fecharSessao("servidor de controle parou")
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

    /** mm:ss abaixo de 1 h; h:mm:ss acima (sem "90:00"). */
    private fun formatarRestante(segundos: Long): String =
        if (segundos >= 3600) {
            String.format(
                Locale.ROOT, "%d:%02d:%02d",
                segundos / 3600, (segundos % 3600) / 60, segundos % 60,
            )
        } else {
            String.format(Locale.ROOT, "%02d:%02d", segundos / 60, segundos % 60)
        }

    private fun atualizarTextoSessao() {
        if (!::textoSessao.isInitialized) return
        textoSessao.text = if (sessao.semPrazo) {
            "ligado — sem prazo, ate desligar (porta ${ControlServer.PORTA})"
        } else {
            val restante = sessao.restanteMs(SystemClock.elapsedRealtime()) / 1000
            "ligado — restam ${formatarRestante(restante)} (porta ${ControlServer.PORTA})"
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
            aplicarInsetsInferiores(this, dp(28))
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
                "Controle ligado — restam ${formatarRestante(restante)}"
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
        item(R.drawable.ic_abas, "Abas (${abas.size})",
            "Trocar, fechar ou abrir aba nova") { mostrarAbas() }
        item(R.drawable.ic_compartilhar, "Compartilhar link", "Envia o endereco desta pagina") {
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
        dialogo.setOnDismissListener {
            dialogosAbertos.remove(dialogo)
            relogio.post { atualizarCallbackVoltar() }
        }
        mostrarDialogo(dialogo)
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
        val documento = try {
            gerarPdfLeitura(blocos, Logic.urlParaFonte(foto.url))
        } catch (e: Exception) {
            avisar("Falha ao gerar o PDF limpo")
            return
        }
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

    /**
     * Copia com teto total conservador (Binder nao aguenta MBs):
     * truncou, avisa quem chamou pelo retorno. Rotulo curto e
     * setPrimaryClip protegido.
     */
    private fun copiarParaArea(rotulo: String, texto: String): Boolean {
        val teto = 100_000
        val truncou = texto.length > teto
        val textoFinal = if (truncou) texto.take(teto) + "\n[truncado]" else texto
        runOnUiThread {
            try {
                val area = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                val clip = ClipData.newPlainText(rotulo.take(200), textoFinal)
                if (Build.VERSION.SDK_INT >= 33) {
                    // Nao mostrar o conteudo na previa da area de transferencia.
                    clip.description.extras = android.os.PersistableBundle().apply {
                        putBoolean("android.content.extra.IS_SENSITIVE", true)
                    }
                }
                area.setPrimaryClip(clip)
            } catch (e: Exception) {
                avisar("Nao consegui copiar para a area de transferencia")
            }
        }
        return truncou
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
        val truncou = copiarParaArea("Links da pagina", texto)
        avisar(
            (if (links.size >= 500) "500 links copiados (limite; pode haver mais)"
            else "${links.size} links copiados") +
                if (truncou) " (texto truncado no limite da area de transferencia)" else ""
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
        val truncou = copiarParaArea("Imagens da pagina", texto)
        avisar(
            (if (imagens.size >= Extracao.MAX_IMAGENS) {
                "${imagens.size} imagens copiadas (limite; pode haver mais, sem baixar nenhuma)"
            } else {
                "${imagens.size} imagens copiadas (sem baixar nenhuma)"
            }) + if (truncou) " (texto truncado no limite da area de transferencia)" else ""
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
        ).also { mostrarDialogo(it) }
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
              // Varre alem dos 200 primeiros filtrando oculto na
              // origem, ate juntar 200 visiveis (teto de varredura
              // de 10000 para DOM hostil nao travar).
              for (var i=0;i<lista.length && i<10000 &&
                   resultados.length<${Extracao.MAX_RESULTADOS_SELETOR};i++){
                var el = lista[i];
                var estilo = window.getComputedStyle(el);
                if (estilo.display === 'none' || estilo.visibility === 'hidden') continue;
                if (el.closest && el.closest('[aria-hidden="true"],[hidden],template')) continue;
                if (el.type === 'hidden') continue;
                var r = el.getBoundingClientRect();
                if (r.width===0 && r.height===0) continue;
                // select/option/textarea: texto seria opcoes/valor
                // digitado; so aria-label/title.
                var tag = el.tagName.toLowerCase();
                var textoEl = (tag==='select'||tag==='option'||tag==='textarea')
                  ? ((el.getAttribute('aria-label')||el.title||'')
                      .replace(/\s+/g,' ').trim().slice(0,2000))
                  : (el.innerText||'').replace(/\s+/g,' ').trim().slice(0,2000);
                var item = { tag: tag, texto: textoEl };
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
        try {
            return gerarPdfLeituraInterno(documento, blocos, url)
        } catch (e: Exception) {
            // Documento nao vaza aberto se a geracao falhar no meio.
            try { documento.close() } catch (_: Exception) { }
            throw e
        }
    }

    private fun gerarPdfLeituraInterno(
        documento: PdfDocument,
        blocosBrutos: List<Extracao.Bloco>,
        url: String,
    ): PdfDocument {
        // Tetos de paginas/caracteres: pagina hostil nao vira PDF
        // de milhares de paginas.
        var caracteres = 0
        val blocos = blocosBrutos.takeWhile { bloco ->
            caracteres += bloco.texto.length
            caracteres <= 500_000
        }
        val largura = 595 // A4 em pontos
        val altura = 842
        val margem = 48f
        val larguraTexto = largura - 2 * margem
        var numeroPagina = 0
        var pagina: PdfDocument.Page? = null
        var y = margem

        fun novaPagina() {
            pagina?.let { documento.finishPage(it) }
            if (numeroPagina >= 200) {
                pagina = null
                return
            }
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
                if (pagina == null) return
                if (y + alturaLinha > altura - margem) novaPagina()
                val atual = pagina ?: return
                atual.canvas.drawText(linha, margem, y + tamanho, tinta)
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

    // Teto de toasts vindos da pagina: alert/bloqueio em loop nao
    // vira metralhadora de toast na tela do Sandro.
    @Volatile private var ultimoToastPagina = 0L

    private fun avisarCurto(mensagem: String) {
        val agora = SystemClock.elapsedRealtime()
        if (agora - ultimoToastPagina < 2_000) return
        ultimoToastPagina = agora
        runOnUiThread {
            Toast.makeText(this, mensagem, Toast.LENGTH_SHORT).show()
        }
    }

    private fun avisarPagina(mensagem: String) {
        val agora = SystemClock.elapsedRealtime()
        if (agora - ultimoToastPagina < 4_000) return
        ultimoToastPagina = agora
        runOnUiThread {
            Toast.makeText(this, mensagem, Toast.LENGTH_LONG).show()
        }
    }

    // ------------------------------------------------------ registro

    // Eventos da pagina (alert, permissao negada, bloqueio) tem
    // anel proprio e sao agregados por tipo+host (1/min com
    // contador): pagina hostil nao expulsa as acoes do Ginga do
    // registro nem enche o arquivo.
    private val registroPagina = ArrayDeque<String>()
    private val eventosPaginaPendentes = mutableMapOf<String, Int>()
    private val eventosPaginaUltimaEmissao = mutableMapOf<String, Long>()

    @Synchronized
    private fun registrarPagina(tipo: String, url: String?) {
        val host = Logic.urlParaRegistro(url).ifBlank { "(sem host)" }
        val chave = "$tipo|$host"
        val agora = SystemClock.elapsedRealtime()
        val ultima = eventosPaginaUltimaEmissao[chave] ?: 0L
        val pendentes = (eventosPaginaPendentes[chave] ?: 0) + 1
        if (agora - ultima >= 60_000 || ultima == 0L) {
            eventosPaginaUltimaEmissao[chave] = agora
            eventosPaginaPendentes.remove(chave)
            val hora = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
            val linha = "$hora  " + Logic.limparMensagemRegistro(
                if (pendentes > 1) "$tipo: $host (x$pendentes)" else "$tipo: $host"
            )
            registroPagina.addLast(linha)
            while (registroPagina.size > 50) registroPagina.removeFirst()
        } else {
            if (eventosPaginaPendentes.size > 256) eventosPaginaPendentes.clear()
            eventosPaginaPendentes[chave] = pendentes
            if (pendentes > 2) return
            // Descarrega o contador depois da janela, mesmo sem
            // evento novo (um agendamento por chave/janela).
            relogio.postDelayed({
                synchronized(this) {
                    val total = eventosPaginaPendentes.remove(chave) ?: 0
                    if (total > 0) {
                        eventosPaginaUltimaEmissao[chave] =
                            SystemClock.elapsedRealtime()
                        val hora = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
                            .format(Date())
                        registroPagina.addLast(
                            "$hora  " + Logic.limparMensagemRegistro(
                                "$tipo: $host (x$total)"
                            )
                        )
                        while (registroPagina.size > 50) registroPagina.removeFirst()
                    }
                }
            }, 61_000)
        }
    }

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
        val (copia, copiaPagina) = synchronized(this) {
            registro.toList() to registroPagina.toList()
        }
        val texto = buildString {
            append("Acoes do Ginga:\n")
            append(
                if (copia.isEmpty()) "Nenhuma acao registrada ainda."
                else copia.joinToString("\n")
            )
            if (copiaPagina.isNotEmpty()) {
                append("\n\nEventos da pagina (agregados):\n")
                append(copiaPagina.joinToString("\n"))
            }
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
        ).also { mostrarDialogo(it) }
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

    private fun confirmarNaTela(
        pergunta: String,
        geracao: Long? = null,
        deadlineMs: Long = System.currentTimeMillis() + 70_000,
    ): Boolean {
        if (geracao != null && !sessaoOk(geracao)) return false
        if (confirmacoesNaFila.incrementAndGet() > 3) {
            confirmacoesNaFila.decrementAndGet()
            registrar("Confirmacao recusada: fila cheia")
            return false
        }
        // Espera na fila com teto: passou do deadline do comando,
        // recusa em vez de perguntar tarde demais.
        val esperaMs = deadlineMs - System.currentTimeMillis()
        val travou = try {
            esperaMs > 0 && travaConfirmacao.tryLock(esperaMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            false
        }
        if (!travou) {
            confirmacoesNaFila.decrementAndGet()
            registrar("Confirmacao recusada: prazo do comando esgotado na fila")
            return false
        }
        try {
            if (Logic.prazoEstourado(deadlineMs, System.currentTimeMillis())) {
                return false
            }
            if (geracao != null && !sessaoOk(geracao)) return false
            val pendente = ConfirmacaoPendente()
            confirmacaoAtual = pendente
            runOnUiThread {
                if (encerrada || (geracao != null && !sessaoOk(geracao))) {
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
                    // Voltar durante a confirmacao = "Nao", sem
                    // navegar atras do dialogo.
                    aoCancelar = { pendente.responder(false) },
                )
                dialogo.setCancelable(true)
                dialogo.setCanceledOnTouchOutside(false)
                pendente.dialogo = dialogo
                mostrarDialogo(dialogo)
            }
            // Sem resposta em 60s (ou no deadline) = nao, e o
            // dialogo sai da tela.
            val esperaRespostaMs = minOf(
                60_000L,
                (deadlineMs - System.currentTimeMillis()).coerceAtLeast(0L),
            )
            val respondeu = pendente.trava.await(esperaRespostaMs, TimeUnit.MILLISECONDS)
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

    private fun executarComando(
        pedido: JSONObject,
        geracao: Long,
        deadlineMs: Long = System.currentTimeMillis() + 180_000,
    ): JSONObject {
        val comando = pedido.optString("cmd")
        // Lista fechada: ferramenta manual do Sandro nao e comando.
        if (!Logic.comandoPermitido(comando)) {
            return JSONObject().put("ok", false).put("erro", "comando desconhecido")
        }
        if (comando == "status") {
            // Status le o cache; nao espera na fila dos comandos.
            return if (sessaoOk(geracao)) status() else erroSessao()
        }
        // Fila com teto: esperou alem do deadline do comando,
        // recusa em vez de executar tarde (watchdog ja fechou o
        // socket; executar assim mesmo seria efeito orfao).
        val esperaMs = deadlineMs - System.currentTimeMillis()
        val travou = try {
            esperaMs > 0 && travaComandos.tryLock(esperaMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            false
        }
        if (!travou) {
            return JSONObject().put("ok", false)
                .put("erro", "prazo do comando esgotado esperando na fila")
        }
        try {
            if (!sessaoOk(geracao)) return erroSessao()
            if (Logic.prazoEstourado(deadlineMs, System.currentTimeMillis())) {
                return JSONObject().put("ok", false)
                    .put("erro", "prazo do comando esgotado esperando na fila")
            }
            return when (comando) {
                "abrir" -> abrir(pedido, geracao)
                "voltar" -> navegar(geracao) { if (webView.canGoBack()) webView.goBack() }
                "avancar" -> navegar(geracao) { if (webView.canGoForward()) webView.goForward() }
                "recarregar" -> navegar(geracao) { webView.reload() }
                "ler" -> lerVisivel(Logic.limitarMax(pedido.optInt("max", 6000)), geracao)
                "extrair" -> extrairComEscalada(pedido, geracao)
                "ler_rapido" -> lerRapidoComEscalada(pedido, geracao)
                "clicar" -> clicar(pedido, geracao, deadlineMs)
                "digitar" -> digitar(pedido, geracao, deadlineMs)
                "rolar" -> rolar(pedido, geracao)
                "captura" -> captura(geracao)
                "esperar" -> esperar(pedido, geracao)
                "enviar" -> enviarFormulario(geracao, deadlineMs = deadlineMs)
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
            .put("abas", contagemAbasCache)
            .put("aba_ativa", indiceAtivaCache + 1)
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
        if (pagina.has("erro") || !pagina.has("elementos")) {
            limparMapa()
            return JSONObject().put("ok", false).put("modo", 2)
                .put("erro", pagina.optString("erro", "leitura da pagina falhou"))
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
                return decidirNavegacaoPrincipal(url, rapido = true)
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
        if (pagina.has("erro") || !pagina.has("elementos")) {
            limparMapa()
            return JSONObject().put("ok", false).put("modo", 3)
                .put("erro", pagina.optString("erro", "leitura da pagina falhou"))
        }
        guardarMapa(pagina, 3, urlAtual)
        return JSONObject().put("ok", true).put("modo", 3)
            .put("url", Logic.urlSemUserinfoFragmento(urlAtual))
            .put("pagina", sanitizarPagina(pagina))
    }

    private fun limparMapa() {
        mapaElementos = emptyMap()
        origemMapa = 3
        urlMapa = ""
    }

    /**
     * Id de elemento so vale na aba/url da leitura que o gerou
     * (modo 3). Id de outra aba nao clica em silencio aqui.
     */
    private fun idValidoNaAbaAtiva(id: String): Boolean =
        id.isBlank() || origemMapa == 2 ||
            (id in mapaElementos && urlMapa == urlAtual &&
                abaMapa == estadoAbas.ativaId)

    private fun guardarMapa(pagina: JSONObject, origem: Int, url: String) {
        val elementos = pagina.optJSONArray("elementos")
        if (elementos == null) {
            limparMapa()
            return
        }
        val mapa = mutableMapOf<String, String>()
        for (i in 0 until elementos.length()) {
            val item = elementos.optJSONObject(i) ?: continue
            // Rotulo guardado: texto, ou a dica (placeholder) do
            // campo — e contra ele que a transferencia confere.
            mapa[item.optString("id")] = item.optString("texto")
                .ifBlank { item.optString("dica") }
        }
        mapaElementos = mapa
        origemMapa = origem
        urlMapa = url
        abaMapa = estadoAbas.ativaId
    }

    /**
     * ID vindo da leitura rapida (modo 2) nao existe na pagina
     * visivel: abre a mesma URL na tela e rele para reconstruir os
     * IDs na mesma ordem ANTES de resolver/confirmar o alvo.
     * Devolve false se a sessao caiu ou o destino foi bloqueado.
     */
    /**
     * Resultado da transferencia: [ok] falso = sessao/bloqueio;
     * [rotuloGuardado] nao-nulo = houve transferencia e o rotulo
     * real tem de bater com o da leitura do modo 2.
     */
    private data class Transferencia(val ok: Boolean, val rotuloGuardado: String?)

    private fun prepararIdVisivel(id: String, geracao: Long): Transferencia {
        if (id.isBlank() || origemMapa != 2 || urlMapa.isBlank()) {
            return Transferencia(true, null)
        }
        val guardado = mapaElementos[id].orEmpty()
        if (!Logic.urlPermitida(urlMapa) || !dnsPublicoComCache(urlMapa)) {
            return Transferencia(false, null)
        }
        if (!sessaoOk(geracao)) return Transferencia(false, null)
        if (urlAtual != urlMapa) {
            registrar("Transferindo acao do modo 2 para a tela visivel")
            runOnUiThread { webView.loadUrl(urlMapa) }
            esperarCarregar(20_000)
        }
        if (!sessaoOk(geracao)) return Transferencia(false, null)
        val leitura = lerVisivel(Logic.limitarMax(6000), geracao)
        if (!leitura.optBoolean("ok")) return Transferencia(false, null)
        return Transferencia(sessaoOk(geracao), guardado)
    }

    /**
     * Clique em duas fases, vinculado ao elemento real:
     * 1) resolve o alvo na pagina visivel (transferindo do modo 2
     *    antes, conferindo o rotulo guardado) e le TODOS os
     *    candidatos de rotulo, id/name/class e o destino efetivo
     *    do form se for submit;
     * 2) se sensivel (inclui rotulo vazio e genericos), confirma
     *    sobre o elemento real, mostrando divergencia de formAction;
     * 3) clica no mesmo elemento revalidando rotulo e destino.
     * Limite honesto: pagina hostil pode adulterar o que a
     * confirmacao mostra (o JS le o DOM que ela controla).
     */
    private fun clicar(
        pedido: JSONObject,
        geracao: Long,
        deadlineMs: Long = System.currentTimeMillis() + 180_000,
    ): JSONObject {
        val id = pedido.optString("id").take(20)
        val texto = pedido.optString("texto").take(200)
        if (id.isBlank() && texto.isBlank()) {
            return JSONObject().put("ok", false).put("erro", "informe id ou texto do clique")
        }
        if (!idValidoNaAbaAtiva(id)) {
            return JSONObject().put("ok", false)
                .put("erro", "id nao e desta aba/pagina; releia a pagina")
        }
        val transferencia = prepararIdVisivel(id, geracao)
        if (!transferencia.ok) return erroSessao()
        val abaAlvo = abaAtiva
        val alvo = avaliarJs(abaAlvo.view, JS_RESOLVER_CLIQUE(id, texto))
        if (!alvo.optBoolean("ok")) {
            return JSONObject().put("ok", false)
                .put("erro", alvo.optString("erro", "elemento nao encontrado"))
        }
        val rotuloReal = alvo.optString("rotulo").take(120)
        // ID transferido do modo 2: rotulo real divergiu do
        // guardado, recusa em vez de clicar em outro elemento.
        if (transferencia.rotuloGuardado != null &&
            !Logic.rotulosCompativeisTransferencia(
                transferencia.rotuloGuardado, rotuloReal,
            )
        ) {
            registrar("Clique recusado: elemento mudou desde a leitura rapida")
            return JSONObject().put("ok", false)
                .put("erro", "elemento mudou desde a leitura rapida; releia a pagina")
        }
        val hrefReal = alvo.optString("href")
        val tipoReal = alvo.optString("tipo")
        val candidatos = mutableListOf<String>()
        alvo.optJSONArray("rotulos")?.let { lista ->
            for (i in 0 until lista.length()) candidatos.add(lista.optString(i))
        }
        if (candidatos.isEmpty()) candidatos.add(rotuloReal)
        val acaoEfetiva = alvo.optString("form_acao_efetiva")
        val metodoEfetivo = alvo.optString("form_metodo_efetivo")
        val acaoForm = alvo.optString("form_acao")
        val sensivel = candidatos.any { Logic.cliqueSensivel(it) } ||
            (alvo.optString("identidade").isNotBlank() &&
                Logic.cliqueSensivel(alvo.optString("identidade"))) ||
            Logic.cliqueSensivel(Logic.destinoParaConfirmacao(hrefReal)) ||
            Logic.cliqueSensivel(Logic.destinoParaConfirmacao(acaoEfetiva)) ||
            tipoReal == "submit"
        if (sensivel) {
            val destino = when {
                acaoEfetiva.isNotBlank() -> {
                    val divergencia = if (acaoForm.isNotBlank() &&
                        Logic.destinoParaConfirmacao(acaoForm) !=
                        Logic.destinoParaConfirmacao(acaoEfetiva)
                    ) {
                        "\nAtencao: o botao envia para destino diferente " +
                            "do formulario (${Logic.destinoParaConfirmacao(acaoForm)})."
                    } else {
                        ""
                    }
                    "\nEnvia o formulario (${metodoEfetivo.uppercase()} " +
                        "${Logic.destinoParaConfirmacao(acaoEfetiva)}).$divergencia"
                }
                hrefReal.isNotBlank() ->
                    "\nDestino: ${Logic.destinoParaConfirmacao(hrefReal)}"
                else -> ""
            }
            val aprovado = confirmarNaTela(
                "O Ginga quer clicar em " +
                    "\"${rotuloReal.ifBlank { "(sem rotulo)" }}\" na pagina " +
                    "\"${abaAlvo.titulo.take(120)}\" (${Logic.hostDaUrl(abaAlvo.url) ?: "sem site"}).$destino\n\nClicar?",
                geracao, deadlineMs,
            )
            registrar("Clique sensivel " + if (aprovado) "aprovado" else "negado")
            if (!aprovado) {
                return JSONObject().put("ok", false).put("erro", "clique negado na tela")
            }
        }
        if (!sessaoOk(geracao)) return erroSessao()
        if (abaAlvo.id != estadoAbas.ativaId || abaAlvo !in abas) {
            return JSONObject().put("ok", false)
                .put("erro", "aba trocou durante o clique; nada clicado")
        }
        val resultado = avaliarJs(
            abaAlvo.view,
            JS_CLICAR_CONFIRMADO(id, texto, rotuloReal, acaoEfetiva, metodoEfetivo),
        )
        registrar("Ginga clicou num elemento da pagina")
        esperarCarregar(8_000)
        resultado.put("url", Logic.urlSemUserinfoFragmento(urlAtual))
        resultado.put("titulo", tituloAtual.take(300))
        return resultado
    }

    /**
     * Digitacao em duas fases: resolve o campo real (visivel, busca
     * estrita, rotulo conferido na transferencia do modo 2),
     * confirma se for senha/OTP/cartao/codigo/documento (sem
     * mostrar o valor), e digita revalidando o mesmo campo.
     */
    private fun digitar(
        pedido: JSONObject,
        geracao: Long,
        deadlineMs: Long = System.currentTimeMillis() + 180_000,
    ): JSONObject {
        val id = pedido.optString("id").take(20)
        val rotulo = pedido.optString("campo").take(200)
        val valor = pedido.optString("valor")
        if (id.isBlank() && rotulo.isBlank()) {
            return JSONObject().put("ok", false).put("erro", "informe id ou campo")
        }
        if (valor.length > 10_000) {
            return JSONObject().put("ok", false).put("erro", "valor longo demais")
        }
        if (!idValidoNaAbaAtiva(id)) {
            return JSONObject().put("ok", false)
                .put("erro", "id nao e desta aba/pagina; releia a pagina")
        }
        val transferencia = prepararIdVisivel(id, geracao)
        if (!transferencia.ok) return erroSessao()
        val abaAlvo = abaAtiva
        val campo = avaliarJs(abaAlvo.view, JS_RESOLVER_CAMPO(id, rotulo))
        if (!campo.optBoolean("ok")) {
            return JSONObject().put("ok", false)
                .put("erro", campo.optString("erro", "campo nao encontrado"))
        }
        val tipo = campo.optString("tipo")
        val autocomplete = campo.optString("autocomplete")
        val nomeCampo = campo.optString("nome")
        val rotuloCampo = campo.optString("rotulo").take(80)
            .ifBlank { nomeCampo.take(80) }.ifBlank { tipo }
        if (transferencia.rotuloGuardado != null &&
            !Logic.rotulosCompativeisTransferencia(
                transferencia.rotuloGuardado, rotuloCampo,
            ) &&
            !Logic.rotulosCompativeisTransferencia(
                transferencia.rotuloGuardado, nomeCampo,
            )
        ) {
            registrar("Digitacao recusada: campo mudou desde a leitura rapida")
            return JSONObject().put("ok", false)
                .put("erro", "campo mudou desde a leitura rapida; releia a pagina")
        }
        val dicaCampo = listOf(
            campo.optString("rotulo"), campo.optString("placeholder"),
            campo.optString("aria"), campo.optString("label"),
        ).joinToString(" ")
        if (Logic.campoSensivel(tipo, autocomplete, nomeCampo, dicaCampo)) {
            val aprovado = confirmarNaTela(
                "O Ginga quer digitar no campo sensivel \"$rotuloCampo\" " +
                    "(${tipo.ifBlank { "campo" }}) da pagina " +
                    "\"${abaAlvo.titulo.take(120)}\" (${Logic.hostDaUrl(abaAlvo.url) ?: "sem site"}).\n\nDigitar?",
                geracao, deadlineMs,
            )
            registrar("Digitacao sensivel " + if (aprovado) "aprovada" else "negada")
            if (!aprovado) {
                return JSONObject().put("ok", false)
                    .put("erro", "digitacao negada na tela")
            }
        }
        if (!sessaoOk(geracao)) return erroSessao()
        if (abaAlvo.id != estadoAbas.ativaId || abaAlvo !in abas) {
            return JSONObject().put("ok", false)
                .put("erro", "aba trocou durante a digitacao; nada digitado")
        }
        val resultado = avaliarJs(
            abaAlvo.view, JS_DIGITAR_CONFIRMADO(id, rotulo, tipo, valor)
        )
        // Registro sem o valor digitado: senha nunca entra no log.
        registrar("Ginga digitou num campo da pagina")
        if (pedido.optBoolean("enviar", false) && resultado.optBoolean("ok")) {
            return enviarFormulario(
                geracao, idCampo = id, rotuloCampo = rotulo, deadlineMs = deadlineMs,
            ).put("digitado", true)
        }
        return resultado
    }

    /**
     * Enviar formulario e acao sensivel: resolve o botao submit que
     * sera clicado, le formAction/formMethod EFETIVOS dele (podem
     * divergir do form), confirma sobre eles mostrando a
     * divergencia, e clica revalidando botao e destino.
     */
    private fun enviarFormulario(
        geracao: Long,
        idCampo: String = "",
        rotuloCampo: String = "",
        deadlineMs: Long = System.currentTimeMillis() + 180_000,
    ): JSONObject {
        val abaAlvo = abaAtiva
        val form = avaliarJs(abaAlvo.view, JS_RESOLVER_FORM(idCampo, rotuloCampo))
        if (!form.optBoolean("ok")) {
            return JSONObject().put("ok", false)
                .put("erro", form.optString("erro", "nenhum formulario visivel na pagina"))
        }
        val metodo = form.optString("metodo_efetivo", "get").uppercase()
        val destino = Logic.destinoParaConfirmacao(form.optString("acao_efetiva"))
        val metodoForm = form.optString("metodo", "get").uppercase()
        val destinoForm = Logic.destinoParaConfirmacao(form.optString("acao"))
        val rotuloBotao = form.optString("botao_rotulo").take(80)
        val divergencia = if (destino != destinoForm || metodo != metodoForm) {
            "\nAtencao: o botao envia diferente do formulario " +
                "($metodoForm $destinoForm)."
        } else {
            ""
        }
        val aprovado = confirmarNaTela(
            "O Ginga quer enviar o formulario da pagina " +
                "\"${abaAlvo.titulo.take(120)}\" (${Logic.hostDaUrl(abaAlvo.url) ?: "sem site"})." +
                (if (rotuloBotao.isNotBlank()) "\nBotao: \"$rotuloBotao\"" else "") +
                "\n\nMetodo: $metodo\nDestino: $destino$divergencia\n\nEnviar?",
            geracao, deadlineMs,
        )
        registrar("Envio de formulario " + if (aprovado) "aprovado" else "negado")
        if (!aprovado) {
            return JSONObject().put("ok", false).put("erro", "envio negado na tela")
        }
        if (!sessaoOk(geracao)) return erroSessao()
        if (abaAlvo.id != estadoAbas.ativaId || abaAlvo !in abas) {
            return JSONObject().put("ok", false)
                .put("erro", "aba trocou durante o envio; nada enviado")
        }
        val resultado = avaliarJs(
            abaAlvo.view,
            JS_ENVIAR_CONFIRMADO(
                idCampo, rotuloCampo,
                metodo.lowercase(), form.optString("acao_efetiva"),
                rotuloBotao,
            ),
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
              function rotulos(el){
                // TODOS os candidatos, nao so o primeiro: botao com
                // innerText "Ver" e aria-label "Comprar" e sensivel.
                // select/option/textarea: so aria-label/title, sem
                // vazar opcoes nem valor digitado.
                var tag=el.tagName;
                var cands;
                if(tag==='SELECT'||tag==='OPTION'||tag==='TEXTAREA'){
                  cands=[el.getAttribute ? el.getAttribute('aria-label') : '',
                    el.title];
                } else {
                  cands=[el.innerText,
                    el.getAttribute ? el.getAttribute('aria-label') : '',
                    el.title, el.alt];
                  if(tag==='INPUT' &&
                     ['submit','button','reset','image'].indexOf((el.type||'').toLowerCase())>=0){
                    cands.push(el.value);
                  }
                }
                var saida=[];
                for(var i=0;i<cands.length;i++){
                  var v=(cands[i]||'').replace(/\s+/g,' ').trim().slice(0,120);
                  if(v && saida.indexOf(v)<0) saida.push(v);
                }
                return saida;
              }
              function rotulo(el){
                var lista=rotulos(el);
                return lista.length ? lista[0] : '';
              }
              function visivel(el){
                var e=window.getComputedStyle(el);
                if(e.display==='none'||e.visibility==='hidden') return false;
                if(el.closest && el.closest('[aria-hidden="true"],[hidden],template')){
                  return false;
                }
                var r=el.getBoundingClientRect();
                return r.width>0 && r.height>0;
              }
              function destinoEfetivo(botao, form){
                // formAction/formMethod do botao vencem os do form.
                var acaoAttr=botao && botao.getAttribute
                  ? botao.getAttribute('formaction') : null;
                var metodoAttr=botao && botao.getAttribute
                  ? botao.getAttribute('formmethod') : null;
                var acao=form.action||location.href;
                if(acaoAttr){
                  try { acao=new URL(acaoAttr, location.href).href; }
                  catch(e) { acao=acaoAttr; }
                }
                return {
                  acao: acao.slice(0,2048),
                  metodo: (metodoAttr||form.method||'get').toLowerCase()
                };
              }
              function botaoSubmit(form){
                var botoes=form.querySelectorAll(
                  'button[type=submit],input[type=submit],button:not([type])');
                for(var i=0;i<botoes.length;i++){
                  if(visivel(botoes[i])) return botoes[i];
                }
                return null;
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
                  if(botaoSubmit(f)) return {form:f};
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
              var el=r.el;
              var saida={ok:true, rotulo:rotulo(el), rotulos:rotulos(el),
                href:hrefOk(el), tipo:(el.type||'').toLowerCase(),
                tag:el.tagName.toLowerCase(),
                identidade:(((el.id||'')+' '+(el.name||'')+' '+
                  (typeof el.className==='string'?el.className:''))
                  .replace(/\s+/g,' ').trim()).slice(0,200)};
              // Submit: destino efetivo do botao, nao so o do form.
              if(el.form && ((el.type||'').toLowerCase()==='submit' ||
                 (el.tagName==='BUTTON' && !(el.type||'')))){
                var efetivo=destinoEfetivo(el, el.form);
                saida.form_acao_efetiva=efetivo.acao;
                saida.form_metodo_efetivo=efetivo.metodo;
                saida.form_acao=(el.form.action||location.href).slice(0,2048);
                saida.form_metodo=(el.form.method||'get').toLowerCase();
              }
              return JSON.stringify(saida);
            })()
        """.trimIndent()

        fun JS_CLICAR_CONFIRMADO(
            id: String,
            texto: String,
            rotuloEsperado: String,
            acaoEsperada: String = "",
            metodoEsperado: String = "",
        ): String = """
            (function(){
              $JS_COMUM
              var r=resolverClique(${JSONObject.quote(id)}, ${JSONObject.quote(texto)});
              if(r.erro) return JSON.stringify({ok:false,erro:r.erro});
              if(norm(rotulo(r.el))!==norm(${JSONObject.quote(rotuloEsperado)})){
                return JSON.stringify({ok:false,erro:'elemento mudou desde a confirmacao; releia a pagina'});
              }
              // Submit revalidado: destino efetivo nao pode ter
              // mudado entre a confirmacao e o clique.
              if(${JSONObject.quote(acaoEsperada)} && r.el.form){
                var efetivo=destinoEfetivo(r.el, r.el.form);
                if(efetivo.acao!==${JSONObject.quote(acaoEsperada)} ||
                   efetivo.metodo!==${JSONObject.quote(metodoEsperado)}){
                  return JSON.stringify({ok:false,erro:'destino do envio mudou desde a confirmacao'});
                }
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
              var rotuloLabel='';
              if(el.id){
                var lab=document.querySelector(
                  'label[for="'+CSS.escape(el.id)+'"]');
                if(lab) rotuloLabel=(lab.innerText||'').replace(/\s+/g,' ').trim();
              }
              if(!rotuloLabel && el.closest){
                var lab2=el.closest('label');
                if(lab2) rotuloLabel=(lab2.innerText||'').replace(/\s+/g,' ').trim();
              }
              return JSON.stringify({ok:true,
                tipo:(el.type||el.tagName).toLowerCase(),
                autocomplete:(el.getAttribute('autocomplete')||'').slice(0,60),
                nome:((el.name||'')+' '+(el.id||'')).trim().slice(0,80),
                placeholder:(el.placeholder||'').slice(0,80),
                aria:(el.getAttribute('aria-label')||'').slice(0,80),
                label:rotuloLabel.slice(0,80),
                rotulo:((el.getAttribute('aria-label')||el.placeholder||
                  rotuloLabel||'').replace(/\s+/g,' ').trim()).slice(0,80)});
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
              var botao=botaoSubmit(r.form);
              var efetivo=destinoEfetivo(botao, r.form);
              return JSON.stringify({ok:true,
                metodo:(r.form.method||'get').toLowerCase(),
                acao:(r.form.action||location.href).slice(0,2048),
                metodo_efetivo:efetivo.metodo,
                acao_efetiva:efetivo.acao,
                botao_rotulo:botao ? rotulo(botao).slice(0,80) : ''});
            })()
        """.trimIndent()

        fun JS_ENVIAR_CONFIRMADO(
            idCampo: String,
            textoCampo: String,
            metodoEsperado: String,
            acaoEsperada: String,
            rotuloBotaoEsperado: String = "",
        ): String = """
            (function(){
              $JS_COMUM
              var r=resolverForm(${JSONObject.quote(idCampo)}, ${JSONObject.quote(textoCampo)});
              if(r.erro) return JSON.stringify({ok:false,erro:r.erro});
              var form=r.form;
              var botao=botaoSubmit(form);
              var efetivo=destinoEfetivo(botao, form);
              // Revalida o botao que sera clicado e o destino
              // efetivo confirmado; divergiu, nao envia.
              if(efetivo.metodo!==${JSONObject.quote(metodoEsperado)} ||
                 efetivo.acao!==${JSONObject.quote(acaoEsperada)} ||
                 (botao ? rotulo(botao).slice(0,80) : '')!==
                   ${JSONObject.quote(rotuloBotaoEsperado)}){
                return JSON.stringify({ok:false,erro:'formulario mudou desde a confirmacao'});
              }
              if(botao){
                botao.click();
                return JSON.stringify({ok:true,via:'botao'});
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
