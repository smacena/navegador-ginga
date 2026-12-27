package br.dev.navegadorginga

import android.app.Activity
import android.app.AlertDialog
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
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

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
    private val sessao = Logic.Sessao()
    private val relogio = Handler(Looper.getMainLooper())
    private val registro = ArrayDeque<String>()

    @Volatile
    private var carregando = false

    @Volatile
    private var carregandoRapido = false

    private val servidor = ControlServer(
        sessaoAtiva = { sessao.ativa(SystemClock.elapsedRealtime()) },
        executar = { pedido -> executarComando(pedido) },
        registrar = { mensagem -> registrar(mensagem) },
    )

    // ------------------------------------------------------------ UI

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        montarInterface()
        configurarWebView()
        carregarRegistro()
        tratarIntent(intent)
        if (webView.url == null) {
            webView.loadUrl("about:blank")
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        tratarIntent(intent)
    }

    private fun montarInterface() {
        val raiz = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val barra = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun botao(rotulo: String, acao: () -> Unit): Button =
            Button(this).apply {
                text = rotulo
                minWidth = 0
                setPadding(18, 6, 18, 6)
                setOnClickListener { acao() }
            }
        barra.addView(botao("◀") { if (webView.canGoBack()) webView.goBack() })
        barra.addView(botao("▶") { if (webView.canGoForward()) webView.goForward() })
        barra.addView(botao("⟳") { webView.reload() })

        barraEndereco = EditText(this).apply {
            hint = "Endereco ou busca"
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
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
        barra.addView(botao("↗") { compartilhar() })
        barra.addView(botao("☰") { mostrarMenu() })
        raiz.addView(barra)

        val linhaSessao = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16, 4, 16, 4)
        }
        interruptor = Switch(this).apply {
            text = "Controle do Ginga"
            setOnCheckedChangeListener { _, ligado ->
                if (ligado) abrirSessao() else fecharSessao("interruptor desligado")
            }
        }
        linhaSessao.addView(interruptor)
        textoSessao = TextView(this).apply {
            text = "desligado"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(16, 0, 8, 0)
        }
        linhaSessao.addView(textoSessao)
        linhaSessao.addView(botao("Renovar") {
            if (sessao.ativa(SystemClock.elapsedRealtime())) {
                sessao.renovar(SystemClock.elapsedRealtime())
                registrar("Sessao de controle renovada pelo Sandro")
                atualizarTextoSessao()
            }
        })
        raiz.addView(linhaSessao)

        progresso = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        raiz.addView(progresso)

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        raiz.addView(webView)
        setContentView(raiz)
    }

    private fun configurarWebView() {
        val ajustes = webView.settings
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
        ajustes.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        ajustes.safeBrowsingEnabled = true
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

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                carregando = true
                runOnUiThread {
                    progresso.visibility = View.VISIBLE
                    if (!barraEndereco.isFocused) barraEndereco.setText(url.orEmpty())
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                carregando = false
                CookieManager.getInstance().flush()
                runOnUiThread {
                    progresso.visibility = View.GONE
                    if (!barraEndereco.isFocused) barraEndereco.setText(url.orEmpty())
                }
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, novoProgresso: Int) {
                runOnUiThread { progresso.progress = novoProgresso }
            }

            override fun onPermissionRequest(pedido: PermissionRequest) {
                val recursos = pedido.resources.joinToString(", ") { recurso ->
                    when (recurso) {
                        PermissionRequest.RESOURCE_VIDEO_CAPTURE -> "camera"
                        PermissionRequest.RESOURCE_AUDIO_CAPTURE -> "microfone"
                        else -> recurso.substringAfterLast('.')
                    }
                }
                threadConfirmacao(
                    "Um site quer usar: $recursos.\n\n" +
                        "Origem: ${Logic.urlParaRegistro(pedido.origin.toString())}\nPermitir?"
                ) { aprovado ->
                    runOnUiThread {
                        val permitidos = pedido.resources.filter {
                            it == PermissionRequest.RESOURCE_VIDEO_CAPTURE ||
                                it == PermissionRequest.RESOURCE_AUDIO_CAPTURE
                        }.toTypedArray()
                        if (aprovado && permitidos.isNotEmpty()) {
                            pedido.grant(permitidos)
                        } else {
                            pedido.deny()
                        }
                    }
                    registrar(
                        "Permissao de site ($recursos) " +
                            if (aprovado) "permitida" else "negada"
                    )
                }
            }

            override fun onGeolocationPermissionsShowPrompt(
                origem: String,
                callback: GeolocationPermissions.Callback,
            ) {
                threadConfirmacao("O site $origem quer sua localizacao. Permitir?") { aprovado ->
                    callback.invoke(origem, aprovado, false)
                    registrar(
                        "Localizacao para ${Logic.urlParaRegistro(origem)} " +
                            if (aprovado) "permitida" else "negada"
                    )
                }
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
        webView.setDownloadListener { url, agente, disposicao, tipo, _ ->
            if (!Logic.urlPermitida(url)) {
                registrar("Download bloqueado: ${Logic.urlParaRegistro(url)}")
                return@setDownloadListener
            }
            val nome = URLUtil.guessFileName(url, disposicao, tipo)
                .replace(Regex("[^A-Za-z0-9._-]"), "_").take(120)
            threadConfirmacao("Baixar o arquivo \"$nome\"?") { aprovado ->
                if (aprovado) baixar(url, nome, agente)
                registrar("Download de $nome " + if (aprovado) "aprovado" else "negado")
            }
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
            if (url.startsWith("https://")) {
                val cookies = CookieManager.getInstance().getCookie(url)
                if (!cookies.isNullOrBlank()) pedido.addRequestHeader("Cookie", cookies)
            }
            (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(pedido)
        } catch (e: Exception) {
            registrar("Download falhou: ${e.message}")
        }
    }

    private fun abrirEndereco(entrada: String) {
        val url = Logic.normalizarEndereco(entrada)
        webView.loadUrl(url)
        barraEndereco.clearFocus()
    }

    private fun compartilhar() {
        val url = webView.url ?: return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
            putExtra(Intent.EXTRA_SUBJECT, webView.title.orEmpty())
        }
        startActivity(Intent.createChooser(intent, "Compartilhar link"))
    }

    private fun tratarIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString?.let { url ->
                if (Logic.urlPermitida(url)) webView.loadUrl(url)
            }
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let { texto ->
                webView.loadUrl(Logic.normalizarEndereco(texto))
            }
        }
    }

    @Deprecated("onBackPressed")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        servidor.parar()
        sessao.fechar()
        webViewRapido?.destroy()
        webView.destroy()
        super.onDestroy()
    }

    // -------------------------------------------------------- sessao

    private fun abrirSessao() {
        sessao.abrir(SystemClock.elapsedRealtime())
        servidor.iniciar()
        registrar("Sessao de controle aberta (30 min, porta ${ControlServer.PORTA})")
        atualizarTextoSessao()
        relogio.removeCallbacks(tiqueSessao)
        relogio.postDelayed(tiqueSessao, 1000)
    }

    private fun fecharSessao(motivo: String) {
        if (sessao.ativa(SystemClock.elapsedRealtime()) || servidor.estaRodando()) {
            registrar("Sessao de controle fechada: $motivo")
        }
        sessao.fechar()
        servidor.parar()
        relogio.removeCallbacks(tiqueSessao)
        runOnUiThread {
            if (interruptor.isChecked) interruptor.isChecked = false
            textoSessao.text = "desligado"
        }
    }

    private val tiqueSessao = object : Runnable {
        override fun run() {
            if (!sessao.ativa(SystemClock.elapsedRealtime())) {
                fecharSessao("prazo de 30 minutos vencido")
                return
            }
            atualizarTextoSessao()
            relogio.postDelayed(this, 1000)
        }
    }

    private fun atualizarTextoSessao() {
        val restante = sessao.restanteMs(SystemClock.elapsedRealtime()) / 1000
        textoSessao.text = String.format(
            Locale.ROOT, "ligado — restam %02d:%02d (porta %d)",
            restante / 60, restante % 60, ControlServer.PORTA,
        )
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
        val opcoes = arrayOf(
            "Salvar página em PDF",
            "Salvar PDF limpo (leitura)",
            "Salvar texto da página (.md)",
            "Salvar HTML da página",
            "Copiar links da página",
            "Registro de ações do Ginga",
        )
        AlertDialog.Builder(this)
            .setTitle("Menu")
            .setItems(opcoes) { _, indice ->
                when (indice) {
                    0 -> salvarPdfImprimir()
                    1 -> comHtmlDaPagina { html -> salvarPdfLimpo(html) }
                    2 -> comHtmlDaPagina { html -> salvarTexto(html) }
                    3 -> comHtmlDaPagina { html -> salvarHtml(html) }
                    4 -> comHtmlDaPagina { html -> copiarLinks(html) }
                    else -> mostrarRegistro()
                }
            }
            .show()
    }

    /** PDF pelo imprimir do Android: ele escolhe "Salvar como PDF". */
    private fun salvarPdfImprimir() {
        val nome = Extracao.nomeArquivo(webView.title, "pdf")
        try {
            val impressora = getSystemService(PRINT_SERVICE) as PrintManager
            val atributos = PrintAttributes.Builder()
                .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                .build()
            impressora.print(nome, webView.createPrintDocumentAdapter(nome), atributos)
            registrar("Sandro abriu salvar em PDF (imprimir): $nome")
        } catch (e: Exception) {
            avisar("Nao consegui abrir a impressao: ${e.message}")
        }
    }

    /** HTML ja carregado no WebView (com o que o JavaScript montou). */
    private fun comHtmlDaPagina(acao: (String) -> Unit) {
        val script = "JSON.stringify('<!DOCTYPE html>\\n' + " +
            "document.documentElement.outerHTML.slice(0, 2000000))"
        webView.evaluateJavascript(script) { valor ->
            val html = desembrulharJs(valor)
            if (html.isBlank()) {
                avisar("Nao consegui ler o HTML desta pagina")
            } else {
                Thread { acao(html) }.start()
            }
        }
    }

    private fun salvarPdfLimpo(html: String) {
        val blocos = Extracao.blocosDeLeitura(html)
        if (blocos.isEmpty()) {
            avisar("Modo leitura nao achou conteudo nesta pagina")
            return
        }
        val nome = Extracao.nomeArquivo(webView.title, "pdf")
        try {
            val documento = gerarPdfLeitura(blocos, webView.url.orEmpty())
            val destino = salvarEmDownloads(nome, "application/pdf") { saida ->
                documento.writeTo(saida)
            }
            documento.close()
            registrar("Sandro salvou PDF limpo: $nome (${blocos.size} blocos)")
            avisar("PDF limpo salvo em Downloads: $nome")
            if (destino == null) avisar("Salvo na pasta do app: $nome")
        } catch (e: Exception) {
            avisar("Falha ao gerar o PDF limpo: ${e.message}")
        }
    }

    private fun salvarTexto(html: String) {
        val blocos = Extracao.blocosDeLeitura(html)
        if (blocos.isEmpty()) {
            avisar("Nao achei texto de leitura nesta pagina")
            return
        }
        val nome = Extracao.nomeArquivo(webView.title, "md")
        val texto = Extracao.blocosParaMarkdown(blocos, webView.url.orEmpty())
        salvarTextoEmDownloads(nome, "text/markdown", texto)
        registrar("Sandro salvou o texto da pagina: $nome")
    }

    private fun salvarHtml(html: String) {
        val nome = Extracao.nomeArquivo(webView.title, "html")
        salvarTextoEmDownloads(nome, "text/html", html)
        registrar("Sandro salvou o HTML da pagina: $nome")
    }

    private fun copiarLinks(html: String) {
        val links = Extracao.linksDaPagina(html, webView.url.orEmpty())
        if (links.isEmpty()) {
            avisar("Nenhum link http/https nesta pagina")
            return
        }
        val texto = links.joinToString("\n") { (rotulo, endereco) ->
            if (rotulo == endereco) endereco else "$rotulo\n$endereco"
        }
        runOnUiThread {
            val area = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            area.setPrimaryClip(ClipData.newPlainText("Links da pagina", texto))
            avisar("${links.size} links copiados")
        }
        registrar("Sandro copiou ${links.size} links da pagina")
    }

    private fun salvarTextoEmDownloads(nome: String, tipo: String, texto: String) {
        try {
            val destino = salvarEmDownloads(nome, tipo) { saida ->
                saida.write(texto.toByteArray(Charsets.UTF_8))
            }
            avisar(
                if (destino != null) "Salvo em Downloads: $nome"
                else "Salvo na pasta do app: $nome"
            )
        } catch (e: Exception) {
            avisar("Falha ao salvar $nome: ${e.message}")
        }
    }

    /**
     * Salva em Downloads via MediaStore (sem permissao nova). Em
     * Android antigo, cai para a pasta externa do proprio app.
     * Devolve o Uri em Downloads, ou null no caminho reserva.
     */
    private fun salvarEmDownloads(
        nome: String,
        tipo: String,
        escrever: (java.io.OutputStream) -> Unit,
    ): Uri? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val valores = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, nome)
                put(MediaStore.Downloads.MIME_TYPE, tipo)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, valores
            ) ?: throw IllegalStateException("MediaStore recusou o arquivo")
            contentResolver.openOutputStream(uri)?.use(escrever)
                ?: throw IllegalStateException("nao abriu o arquivo para escrever")
            return uri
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
            desenhar("Fonte: $url", 9f, false, false)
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
            for (palavra in paragrafo.split(Regex("\\s+"))) {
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
        val linha = "$hora  $mensagem"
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
                arquivo.readLines().takeLast(200).forEach { registro.addLast(it) }
            }
        } catch (e: Exception) {
            // comeca vazio
        }
    }

    private fun mostrarRegistro() {
        val texto = if (registro.isEmpty()) {
            "Nenhuma acao registrada ainda."
        } else {
            registro.joinToString("\n")
        }
        val rolagem = ScrollView(this).apply {
            addView(TextView(this@MainActivity).apply {
                setPadding(32, 24, 32, 24)
                textSize = 13f
                setText(texto)
            })
        }
        AlertDialog.Builder(this)
            .setTitle("Registro de acoes do Ginga")
            .setView(rolagem)
            .setPositiveButton("Fechar", null)
            .show()
    }

    // ---------------------------------------------- confirmacao tela

    /** Pergunta na tela e espera a resposta (thread do servidor). */
    private val travaConfirmacao = java.util.concurrent.locks.ReentrantLock()

    private fun confirmarNaTela(pergunta: String): Boolean {
        travaConfirmacao.lock()
        try {
            return confirmarNaTelaInterno(pergunta)
        } finally {
            travaConfirmacao.unlock()
        }
    }

    private fun confirmarNaTelaInterno(pergunta: String): Boolean {
        val trava = CountDownLatch(1)
        val resposta = AtomicReference(false)
        runOnUiThread {
            AlertDialog.Builder(this)
                .setTitle("Confirmar acao")
                .setMessage(pergunta)
                .setCancelable(false)
                .setPositiveButton("Sim") { _, _ ->
                    resposta.set(true)
                    trava.countDown()
                }
                .setNegativeButton("Nao") { _, _ -> trava.countDown() }
                .show()
        }
        // Sem resposta em 60s = nao.
        trava.await(60, TimeUnit.SECONDS)
        return resposta.get()
    }

    /** Confirmacao assincrona, para callbacks do WebView. */
    private fun threadConfirmacao(pergunta: String, aoResponder: (Boolean) -> Unit) {
        Thread { aoResponder(confirmarNaTela(pergunta)) }.start()
    }

    // ----------------------------------------------------- comandos

    private fun executarComando(pedido: JSONObject): JSONObject {
        val comando = pedido.optString("cmd")
        return try {
            when (comando) {
                "status" -> status()
                "abrir" -> abrir(pedido)
                "voltar" -> navegar { if (webView.canGoBack()) webView.goBack() }
                "avancar" -> navegar { if (webView.canGoForward()) webView.goForward() }
                "recarregar" -> navegar { webView.reload() }
                "ler" -> lerVisivel(Logic.limitarMax(pedido.optInt("max", 6000)))
                "extrair" -> extrairComEscalada(pedido)
                "ler_rapido" -> lerRapidoComEscalada(pedido)
                "clicar" -> clicar(pedido)
                "digitar" -> digitar(pedido)
                "rolar" -> rolar(pedido)
                "captura" -> captura()
                "esperar" -> esperar(pedido)
                "enviar" -> enviarFormulario()
                "encerrar" -> {
                    registrar("Ginga encerrou a sessao")
                    fecharSessao("encerrada pelo Ginga")
                    JSONObject().put("ok", true).put("sessao", "fechada")
                }
                else -> JSONObject().put("ok", false)
                    .put("erro", "comando desconhecido: $comando")
            }
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("erro", "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun status(): JSONObject {
        val restante = sessao.restanteMs(SystemClock.elapsedRealtime()) / 1000
        return JSONObject()
            .put("ok", true)
            .put("sessao_restante_s", restante)
            .put("url", webView.url.orEmpty())
            .put("titulo", webView.title.orEmpty())
            .put("carregando", carregando)
            .put("nucleo_rust", Core.nativoCarregado())
    }

    private fun abrir(pedido: JSONObject): JSONObject {
        val url = Logic.normalizarEndereco(pedido.optString("url"))
        if (!Logic.urlPermitida(url)) {
            return JSONObject().put("ok", false)
                .put("erro", "URL fora do permitido (so http/https publico)")
        }
        registrar("Ginga abriu ${Logic.urlParaRegistro(url)}")
        runOnUiThread { webView.loadUrl(url) }
        esperarCarregar(Logic.limitarTimeoutMs(pedido.optLong("timeout_ms", 20_000)))
        return JSONObject().put("ok", true).put("modo", 3)
            .put("url", webView.url.orEmpty())
            .put("titulo", webView.title.orEmpty())
            .put("carregando", carregando)
    }

    private fun navegar(acao: () -> Unit): JSONObject {
        runOnUiThread(acao)
        esperarCarregar(15_000)
        registrar("Ginga navegou para ${Logic.urlParaRegistro(webView.url)}")
        return JSONObject().put("ok", true)
            .put("url", webView.url.orEmpty())
            .put("titulo", webView.title.orEmpty())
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
    private fun extrairComEscalada(pedido: JSONObject): JSONObject {
        val url = Logic.normalizarEndereco(pedido.optString("url"))
        val max = Logic.limitarMax(pedido.optInt("max", 6000))
        if (!Logic.urlPermitida(url)) {
            return JSONObject().put("ok", false).put("modo", 1)
                .put("erro", "URL fora do permitido (so http/https publico)")
        }
        registrar("Ginga extraiu (modo 1) ${Logic.urlParaRegistro(url)}")
        val resultado = Core.extrair(url, max)
        if (resultado.optBoolean("ok") || !pedido.optBoolean("escalar", true) ||
            resultado.optString("erro_tipo") == "bloqueio"
        ) {
            return resultado
        }
        val motivo = resultado.optString("erro")
        val modo2 = lerRapido(url, max)
        modo2.put("escalou_de", "modo 1: $motivo")
        return modo2
    }

    /** Modo 2 com subida para o modo 3 se o texto vier vazio. */
    private fun lerRapidoComEscalada(pedido: JSONObject): JSONObject {
        val url = Logic.normalizarEndereco(pedido.optString("url"))
        val max = Logic.limitarMax(pedido.optInt("max", 6000))
        if (!Logic.urlPermitida(url)) {
            return JSONObject().put("ok", false).put("modo", 2)
                .put("erro", "URL fora do permitido (so http/https publico)")
        }
        val resultado = lerRapido(url, max)
        val texto = resultado.optJSONObject("pagina")?.optString("texto").orEmpty()
        if (texto.length >= 120 || !pedido.optBoolean("escalar", true)) {
            return resultado
        }
        registrar("Modo 2 veio vazio; subindo para interacao visivel (modo 3)")
        val abertura = abrir(JSONObject().put("url", url))
        val leitura = lerVisivel(max)
        leitura.put("escalou_de", "modo 2 sem texto")
        leitura.put("abertura", abertura)
        return leitura
    }

    /** Modo 2: WebView fora da tela, sem imagens/midia/fontes/rastreadores. */
    private fun lerRapido(url: String, max: Int): JSONObject {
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
        val pagina = avaliarJs(webViewRapido, JS_EXTRAIR(max))
        return JSONObject().put("ok", true).put("modo", 2)
            .put("url", url).put("pagina", pagina)
    }

    private fun criarWebViewRapido(): WebView {
        val rapido = WebView(this)
        val ajustes = rapido.settings
        ajustes.javaScriptEnabled = true
        ajustes.domStorageEnabled = true
        ajustes.loadsImagesAutomatically = false
        ajustes.blockNetworkImage = true
        ajustes.cacheMode = WebSettings.LOAD_DEFAULT
        ajustes.allowFileAccess = false
        ajustes.allowContentAccess = false
        ajustes.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        ajustes.safeBrowsingEnabled = true
        // Modo 2 le com o perfil (cookies proprios), mas sem cookies
        // de terceiros: menos rastreamento na leitura rapida.
        CookieManager.getInstance().setAcceptThirdPartyCookies(rapido, false)
        rapido.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
        )
        rapido.layout(0, 0, 1080, 1920)
        rapido.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                pedido: WebResourceRequest?,
            ): WebResourceResponse? {
                val urlPedido = pedido?.url?.toString().orEmpty()
                val host = pedido?.url?.host
                return if (Logic.ehRastreador(host) || Logic.ehMidiaOuFonte(urlPedido)) {
                    WebResourceResponse(
                        "text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))
                    )
                } else {
                    null
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                carregandoRapido = false
            }
        }
        return rapido
    }

    /** Modo 3: leitura da pagina visivel, com IDs curtos de elemento. */
    private fun lerVisivel(max: Int): JSONObject {
        registrar("Ginga leu a pagina visivel ${Logic.urlParaRegistro(webView.url)}")
        val pagina = avaliarJs(webView, JS_EXTRAIR(max))
        return JSONObject().put("ok", true).put("modo", 3)
            .put("url", webView.url.orEmpty()).put("pagina", pagina)
    }

    private fun clicar(pedido: JSONObject): JSONObject {
        val id = pedido.optString("id")
        val texto = pedido.optString("texto")
        if (id.isBlank() && texto.isBlank()) {
            return JSONObject().put("ok", false).put("erro", "informe id ou texto do clique")
        }
        if (Logic.cliqueSensivel(texto)) {
            val aprovado = confirmarNaTela(
                "O Ginga quer clicar em \"$texto\" na pagina " +
                    "\"${webView.title.orEmpty()}\".\n\nClicar?"
            )
            registrar("Clique sensivel " + if (aprovado) "aprovado" else "negado")
            if (!aprovado) {
                return JSONObject().put("ok", false).put("erro", "clique negado na tela")
            }
        }
        val script = """
            (function(){
              var alvo = null;
              ${if (id.isNotBlank()) "alvo = (window.__ginga||{})[${JSONObject.quote(id)}];" else ""}
              if (!alvo && ${JSONObject.quote(texto)}) {
                var els = document.querySelectorAll('a,button,[role=button],input[type=submit],input[type=button]');
                for (var i=0;i<els.length;i++){
                  var t=(els[i].innerText||els[i].value||'').trim().toLowerCase();
                  if (t.indexOf(${JSONObject.quote(texto.lowercase())}) >= 0){ alvo=els[i]; break; }
                }
              }
              if (!alvo) return JSON.stringify({ok:false,erro:'elemento nao encontrado'});
              alvo.scrollIntoView({block:'center'});
              alvo.click();
              return JSON.stringify({ok:true,clicou:(alvo.innerText||alvo.value||alvo.tagName).trim().slice(0,80)});
            })()
        """.trimIndent()
        val resultado = avaliarJs(webView, script)
        registrar("Ginga clicou num elemento da pagina")
        esperarCarregar(8_000)
        resultado.put("url", webView.url.orEmpty())
        resultado.put("titulo", webView.title.orEmpty())
        return resultado
    }

    private fun digitar(pedido: JSONObject): JSONObject {
        val id = pedido.optString("id")
        val rotulo = pedido.optString("campo")
        val valor = pedido.optString("valor")
        if (id.isBlank() && rotulo.isBlank()) {
            return JSONObject().put("ok", false).put("erro", "informe id ou campo")
        }
        val script = """
            (function(){
              var alvo = null;
              ${if (id.isNotBlank()) "alvo = (window.__ginga||{})[${JSONObject.quote(id)}];" else ""}
              if (!alvo && ${JSONObject.quote(rotulo)}) {
                var els = document.querySelectorAll('input,textarea,select');
                for (var i=0;i<els.length;i++){
                  var t=((els[i].placeholder||'')+' '+(els[i].name||'')+' '+(els[i].id||'')+' '+(els[i].type||'')).toLowerCase();
                  if (t.indexOf(${JSONObject.quote(rotulo.lowercase())}) >= 0){ alvo=els[i]; break; }
                }
              }
              if (!alvo) return JSON.stringify({ok:false,erro:'campo nao encontrado'});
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
        val resultado = avaliarJs(webView, script)
        // Registro sem o valor digitado: senha nunca entra no log.
        registrar("Ginga digitou no campo ${resultado.optString("campo", rotulo).take(60)}")
        if (pedido.optBoolean("enviar", false) && resultado.optBoolean("ok")) {
            return enviarFormulario().put("digitado", true)
        }
        return resultado
    }

    /** Enviar formulario e acao sensivel: confirma na tela antes. */
    private fun enviarFormulario(): JSONObject {
        val aprovado = confirmarNaTela(
            "O Ginga quer enviar o formulario da pagina " +
                "\"${webView.title.orEmpty()}\" " +
                "(${Logic.urlParaRegistro(webView.url)}).\n\nEnviar?"
        )
        registrar("Envio de formulario " + if (aprovado) "aprovado" else "negado")
        if (!aprovado) {
            return JSONObject().put("ok", false).put("erro", "envio negado na tela")
        }
        val script = """
            (function(){
              var form = document.querySelector('form');
              var botao = document.querySelector('button[type=submit],input[type=submit]');
              if (botao) { botao.click(); return JSON.stringify({ok:true,via:'botao'}); }
              if (form) {
                if (form.requestSubmit) form.requestSubmit(); else form.submit();
                return JSON.stringify({ok:true,via:'form'});
              }
              return JSON.stringify({ok:false,erro:'nenhum formulario na pagina'});
            })()
        """.trimIndent()
        val resultado = avaliarJs(webView, script)
        esperarCarregar(12_000)
        resultado.put("url", webView.url.orEmpty())
        resultado.put("titulo", webView.title.orEmpty())
        return resultado
    }

    private fun rolar(pedido: JSONObject): JSONObject {
        val dy = pedido.optInt("dy", 800).coerceIn(-20_000, 20_000)
        val script = "window.scrollBy(0, $dy); JSON.stringify({ok:true,y:window.scrollY})"
        val resultado = avaliarJs(webView, script)
        registrar("Ginga rolou a pagina")
        return resultado
    }

    private fun esperar(pedido: JSONObject): JSONObject {
        val texto = pedido.optString("texto")
        val id = pedido.optString("id")
        val timeout = Logic.limitarTimeoutMs(pedido.optLong("timeout_ms", 15_000))
        val fim = System.currentTimeMillis() + timeout
        while (System.currentTimeMillis() < fim) {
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
                        .put("url", webView.url.orEmpty())
                        .put("titulo", webView.title.orEmpty())
                }
            }
            Thread.sleep(400)
        }
        return JSONObject().put("ok", false).put("erro", "tempo esgotado esperando")
    }

    private fun captura(): JSONObject {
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
                    JSONObject().put("ok", false).put("erro", "captura: ${e.message}")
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
         * Extracao do DOM com IDs curtos (e1, e2...) guardados em
         * window.__ginga para clicar/digitar depois sem reler tudo.
         */
        fun JS_EXTRAIR(max: Int): String = """
            (function(){
              window.__ginga = {};
              var n = 0;
              function id(el){ n++; var k='e'+n; window.__ginga[k]=el; return k; }
              function rotulo(el){
                return ((el.innerText||el.value||el.placeholder||el.getAttribute('aria-label')||'')
                  .replace(/\s+/g,' ').trim()).slice(0,80);
              }
              var elementos = [];
              var seletor = 'a[href],button,[role=button],input,textarea,select';
              var lista = document.querySelectorAll(seletor);
              for (var i=0;i<lista.length && elementos.length<80;i++){
                var el = lista[i];
                var r = el.getBoundingClientRect();
                if (r.width===0 && r.height===0) continue;
                var item = {id:id(el), tipo:el.tagName.toLowerCase(), texto:rotulo(el)};
                if (el.href) item.href = el.href;
                if (el.type) item.campo = el.type;
                if (el.placeholder) item.dica = el.placeholder.slice(0,60);
                elementos.push(item);
              }
              var texto = document.body ? document.body.innerText.replace(/\n{3,}/g,'\n\n') : '';
              return JSON.stringify({
                titulo: document.title,
                url: location.href,
                texto: texto.slice(0, $max),
                elementos: elementos
              });
            })()
        """.trimIndent()
    }
}
