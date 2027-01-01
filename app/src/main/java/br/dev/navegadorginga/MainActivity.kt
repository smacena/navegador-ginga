package br.dev.navegadorginga

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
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
import android.provider.OpenableColumns
import android.os.SystemClock
import android.os.Looper
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.HttpAuthHandler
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
import android.text.Editable
import android.text.TextWatcher
import android.animation.ObjectAnimator
import android.view.animation.LinearInterpolator
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.app.Dialog
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.view.ViewGroup
import android.view.Window
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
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
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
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
        var percentual: Int = 0
        val geracaoNavegacao = Logic.GeracaoNavegacao()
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
    // Toque remoto (comando tocar) despachado no WebView: nao e
    // toque fisico, nao abre a janela de midia com som.
    private val toqueRemotoEmAndamento = AtomicBoolean(false)
    private lateinit var barraEndereco: EditText
    private lateinit var progresso: ProgressBar
    // Percepcao de velocidade (0.3.4): chip de carregamento com
    // host + percentual real do WebView, esqueleto de pagina nova,
    // banner de etapas das ferramentas e giro do recarregar.
    private var botaoRecarregar: ImageButton? = null
    private var giroRecarregar: ObjectAnimator? = null
    private var chipCarregando: LinearLayout? = null
    private var textoChipCarregando: TextView? = null
    private var esqueleto: LinearLayout? = null
    private var textoEsqueleto: TextView? = null
    private var pulsoEsqueleto: ObjectAnimator? = null
    private var bannerFerramenta: LinearLayout? = null
    private var textoBannerFerramenta: TextView? = null
    @Volatile private var inicioCarregamentoMs: Long = 0L
    @Volatile private var percentualCarregamento: Int = 0
    @Volatile private var hostCarregando: String? = null
    @Volatile private var etapaEspera: String? = null
    @Volatile private var inicioFerramentaMs: Long = 0L
    @Volatile private var etapaFerramenta: String? = null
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

    // Hospedeiro de extensoes MV3 (incremento 1, alvo: extensao
    // oficial do Muse). Fundo emulado + ponte chrome.*.
    private var hospedeiro: HospedeiroExtensoes? = null
    // Comportamento tipo PC (incremento 3): abas fechadas para
    // Ctrl+Shift+T e tooltip de hover do mouse fisico.
    private val abasFechadas = ArrayDeque<String>()
    private var tooltipHover: TextView? = null
    private var hoverPendente: Runnable? = null
    private var hoverX = 0f
    private var hoverY = 0f
    // Paineis de extensao abertos, por id: desligar/desinstalar
    // fecha de verdade.
    private val paineisAbertos =
        mutableMapOf<String, MutableSet<Dialog>>()
    private val codigoSeletorPacote = 7101
    private val sessao = Logic.Sessao()

    // Activity encerrada: dialogo nenhum abre depois (orfao).
    @Volatile private var encerrada = false
    // Activity fora da tela: toque remoto nao acontece as cegas.
    // Nasce pausada; onResume libera, onPause trava de novo.
    @Volatile private var activityPausada = true
    // Teclado (IME) pela altura do inset e geometria da janela,
    // para recusar toque no ponto sob o teclado. Atualizado no
    // listener de insets (UI thread); lido pela thread do comando.
    @Volatile private var alturaTecladoPx = 0
    @Volatile private var topoRecipientePx = 0
    @Volatile private var alturaJanelaPx = 0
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
    private val geracaoNavegacaoSegurada = Logic.GeracaoNavegacao()
    private val geracaoNavegacaoRapida = Logic.GeracaoNavegacao()
    // Fila tetada: pagina que dispara download/navegacao em massa
    // nao acumula tarefas (nem threads de confirmacao) sem limite.
    // Fila cheia recusa a tarefa nova com registro, nao enfileira.
    private val executorNavegacao = ThreadPoolExecutor(
        2, 2, 30, TimeUnit.SECONDS, ArrayBlockingQueue(16),
        { fio -> Thread(fio, "ginga-navegacao").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy(),
    )

    /** Enfileira validacao DNS/download; false = fila cheia. */
    private fun executarNavegacao(tarefa: () -> Unit): Boolean = try {
        executorNavegacao.execute(tarefa)
        true
    } catch (e: RejectedExecutionException) {
        false
    }

    // Confirmacoes assincronas (download): 1 rodando + 2 na fila,
    // o mesmo teto de 3 da fila de confirmacao. Antes cada
    // download criava uma thread nova esperando; em massa, eram
    // threads sem teto. Rejeitado = desfecho FILA_CHEIA.
    private val executorConfirmacoes = ThreadPoolExecutor(
        1, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(2),
        { fio -> Thread(fio, "ginga-confirmacao").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy(),
    )

    // Cache da pagina visivel, atualizado so nos callbacks (UI
    // thread): comando e ferramenta nunca leem webView.url/title
    // fora da UI thread.
    @Volatile private var urlAtual: String = ""
    @Volatile private var tituloAtual: String = ""

    // Comandos que tocam WebView/mapa rodam um de cada vez; status
    // le o cache e nao espera na fila.
    private val travaComandos = ReentrantLock()

    // Ferramentas manuais: executor unico com fila tetada e
    // trava "ja rodando" (a trava ja limitava a 1; a fila tetada
    // e o cinto).
    private val executorFerramentas = ThreadPoolExecutor(
        1, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(1),
        { fio -> Thread(fio, "ginga-ferramentas").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy(),
    )
    // Compressao JPEG da captura da extensao (captureVisibleTab):
    // Bitmap.compress e @WorkerThread, nunca na UI. 1 rodando +
    // 1 na fila; fila cheia recusa com erro claro e recicla o
    // bitmap em vez de acumular bitmaps de tela inteira.
    private val executorCaptura = ThreadPoolExecutor(
        1, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(1),
        { fio -> Thread(fio, "ginga-captura").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy(),
    )
    private val ferramentaRodando = AtomicBoolean(false)
    // Geracao da ferramenta: watchdog do evaluate e callback
    // tardio nao soltam a trava da ferramenta seguinte.
    private val ferramentaGeracao = java.util.concurrent.atomic.AtomicLong(0)
    @Volatile private var inicioEsqueletoMs: Long = 0L
    private val barrasEsqueleto = mutableListOf<View>()
    private var botaoPararChip: Button? = null

    // Cache curto de DNS conferido (anti DNS-rebinding nos modos
    // 2/3): host -> (quando vence, publico?).
    private val cacheDns = ConcurrentHashMap<String, Pair<Long, Boolean>>()
    private var ignorarInterruptor = false
    private val relogio = Handler(Looper.getMainLooper())
    private val redirectsDnrPorAba =
        HashMap<Long, ArrayDeque<Long>>()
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

    // Arranque endurecido (0.8.2): a 0.8.1 instalada do zero
    // fechava ao abrir sem explicacao. Cada etapa falha
    // isolada e vira tela legivel; contador de arranques
    // seguidos sem estabilizar liga o modo seguro (sem
    // WebView nem hospedeiro ate ele mandar tentar).
    @Volatile private var modoSeguroArranque = false
    private var falhaArranqueAtual: Logic.FalhaArranque? = null
    @Volatile private var webViewIndisponivel = false
    private var arranqueConcluido = false
    @Volatile private var marcaPendenteProcesso = false
    private var placeholderArranque: View? = null
    private var telaErroArranque = false
    private val intentsPendentesArranque = mutableListOf<Intent>()
    private var marcaNaoGravouArranque = false
    // Arranque nativo primeiro (0.8.3): a marca de morte e
    // gravada com commit ANTES de criar a primeira WebView do
    // processo e limpa depois do sucesso. Marca presente na
    // abertura = o processo morreu criando a pagina na vez
    // passada (morte nativa, fora do try/catch): abre direto
    // na recuperacao nativa, sem tentar sozinho de novo.
    private var marcaMorteArranque = false
    private var primeiraWebViewDoProcesso = true
    private var semHospedeiroNestaAbertura = false

    /**
     * A aba capturada na decisao ainda vale no instante do efeito?
     * Mesma aba ativa, ainda em abas e mesmo WebView. Rechecado
     * dentro do runnable postado (avaliarJs, loadUrl, captura):
     * trocar/fechar aba ou recriar o WebView entre a decisao e o
     * despacho nao executa o efeito numa pagina que ele nao ve.
     */
    private fun abaAindaVale(aba: Aba, view: WebView): Boolean =
        Logic.abaAindaVale(
            idCapturado = aba.id,
            idAtiva = estadoAbas.ativaId,
            emAbas = aba in abas,
            mesmoView = aba.view === view,
        )

    private fun erroSessao(): JSONObject = JSONObject().put("ok", false)
        .put("erro", "sessao de controle encerrada ou trocada")
        .put("erro_tipo", "sessao_encerrada")

    // ------------------------------------------------------------ UI

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Arranque nativo primeiro (0.8.3): le a marca de
        // morte e o contador ANTES de qualquer WebView. A
        // casca monta sem pagina; a primeira WebView so nasce
        // depois, postada, em etapa isolada com a marca
        // gravada. Marca presente = morreu criando na vez
        // passada: recuperacao nativa direto, sem tentar
        // sozinho. Contador segue como segunda rede.
        val prefs = try {
            getSharedPreferences("ginga", MODE_PRIVATE)
        } catch (e: Exception) {
            null
        }
        val falhasSeguidas = try {
            Logic.contadorArranqueValido(
                prefs?.getInt("arranque-falhas-seguidas", 0) ?: 0,
            )
        } catch (e: Exception) {
            0
        }
        marcaMorteArranque = try {
            prefs?.getBoolean("webview-criacao-pendente", false)
                ?: false
        } catch (e: Exception) {
            false
        }
        val decisao = Logic.decisaoArranqueWebView(
            marcaMorteArranque, falhasSeguidas,
        )
        modoSeguroArranque =
            decisao != Logic.DecisaoArranqueWebView.CRIAR_APOS_CASCA
        try {
            val gravou = prefs?.edit()
                ?.putInt(
                    "arranque-falhas-seguidas",
                    Logic.proximoContadorArranque(falhasSeguidas),
                )
                ?.commit() ?: false
            if (!gravou) {
                falhaArranqueAtual = Logic.falhaArranque(
                    Logic.EtapaArranque.REGISTRO,
                    "CommitArranque",
                    "contador de arranque nao gravou",
                )
            }
        } catch (e: Exception) {
            // Sem contador, o resto do arranque segue igual.
        }

        val interfaceOk = etapaArranque(
            Logic.EtapaArranque.INTERFACE,
        ) {
            montarInterface()
            true
        } ?: false
        if (!interfaceOk) {
            mostrarTelaErroArranque()
            return
        }
        etapaArranque(Logic.EtapaArranque.REGISTRO) {
            carregarRegistro()
        }
        if (modoSeguroArranque) {
            if (intent?.action == Intent.ACTION_VIEW ||
                intent?.action == Intent.ACTION_SEND
            ) {
                enfileirarIntentPendente(intent)
            }
            registrar(
                if (marcaMorteArranque) {
                    "Arranque em recuperacao: processo morreu " +
                        "criando a pagina na abertura anterior"
                } else {
                    "Arranque em modo seguro apos " +
                        "$falhasSeguidas aberturas sem estabilizar"
                },
            )
        } else {
            // Casca nativa ja na tela. A primeira WebView
            // nasce no proximo giro do looper, isolada e com
            // a marca gravada antes; hospedeiro e link so
            // depois dela existir.
            // Depois do primeiro frame desenhado: a casca
            // nativa e vista de verdade antes de a pagina
            // nascer (Handler.post poderia rodar antes do
            // primeiro desenho).
            android.view.Choreographer.getInstance()
                .postFrameCallback {
                    relogio.post {
                        if (!encerrada && !isFinishing &&
                            !isDestroyed
                        ) {
                            criarPrimeiraWebViewArranque()
                        }
                    }
                }
        }
        try {
            atualizarCallbackVoltar()
        } catch (e: Exception) {
            // Voltar do sistema segue o padrao sem callback.
        }
    }

    /**
     * Enfileira link recebido na casca/recuperacao: so
     * VIEW/SEND, sem duplicar o mesmo link e com teto de
     * MAX_ABAS; toque no icone (MAIN) nao vira link guardado.
     */
    private fun enfileirarIntentPendente(intent: Intent): Boolean {
        if (intent.action != Intent.ACTION_VIEW &&
            intent.action != Intent.ACTION_SEND
        ) return false
        val chave = intent.dataString
            ?: intent.getStringExtra(Intent.EXTRA_TEXT)
            ?: return false
        val jaTem = intentsPendentesArranque.any {
            (it.dataString
                ?: it.getStringExtra(Intent.EXTRA_TEXT)) == chave
        }
        if (jaTem) return false
        if (intentsPendentesArranque.size >= Logic.MAX_ABAS) {
            avisar("Muitos links guardados; este nao entrou")
            return false
        }
        intentsPendentesArranque.add(intent)
        return true
    }

    /** A marca ja esta gravada em disco? */
    private fun marcaJaEmDisco(): Boolean = try {
        getSharedPreferences("ginga", MODE_PRIVATE)
            .getBoolean("webview-criacao-pendente", false)
    } catch (e: Exception) {
        false
    }

    /**
     * Grava/limpa a marca de morte com commit (sobrevive a
     * morte). Retorna se gravou: gravar a marca e pre-condicao
     * para criar a pagina (sem marca, morte nativa nao deixa
     * saida); limpar falhando mantem a marca em memoria para
     * retentar, nunca finge que limpou (0.8.4).
     */
    private fun gravarMarcaCriacaoWebView(pendente: Boolean): Boolean {
        val gravou = try {
            getSharedPreferences(
                "ginga", MODE_PRIVATE,
            ).edit()
                .putBoolean("webview-criacao-pendente", pendente)
                .commit()
        } catch (e: Exception) {
            false
        }
        if (gravou) {
            marcaPendenteProcesso = pendente
        } else {
            registrar(
                "Arranque: marca de criacao nao gravou " +
                    "(pendente=$pendente)",
            )
            if (!pendente) {
                // Limpeza falhou: marca segue pendente em
                // memoria e a proxima confirmacao/onDestroy
                // retenta, em vez de recuperar para sempre.
                marcaPendenteProcesso = true
            }
        }
        return gravou
    }

    /**
     * Pagina terminou de carregar com o processo vivo: a
     * marca sai e o contador zera. Antes disso, morte
     * assincrona de renderer/Eco ainda deixa a marca.
     */
    private fun confirmarArranqueEstavel() {
        if (!marcaPendenteProcesso) return
        gravarMarcaCriacaoWebView(false)
        zerarContadorArranque()
    }

    /**
     * Primeira WebView do processo, em etapa isolada: marca
     * gravada antes, limpa depois do sucesso (ou da falha
     * capturada, com o processo vivo). Morte nativa no meio
     * deixa a marca, e a proxima abertura cai na recuperacao
     * sem tentar sozinha. Hospedeiro/Eco e link recebido so
     * depois da pagina existir: extensao nao participa do
     * nascimento da primeira pagina.
     */
    private fun criarPrimeiraWebViewArranque() {
        if (!primeiraWebViewDoProcesso || abas.isNotEmpty()) return
        if (!gravarMarcaCriacaoWebView(true) &&
            !marcaJaEmDisco()
        ) {
            // Sem marca gravada, criar a pagina arrisca morte
            // sem saida: recuperacao explicada em vez disso.
            primeiraWebViewDoProcesso = false
            marcaNaoGravouArranque = true
            mostrarPlaceholderArranque(modoSeguro = false)
            return
        }
        val aba = criarAba(ativar = true)
        primeiraWebViewDoProcesso = false
        if (aba == null) {
            // Falha capturada, processo vivo: marca sai.
            gravarMarcaCriacaoWebView(false)
            mostrarPlaceholderArranque(modoSeguro = false)
            falhaArranqueAtual?.let { falha ->
                registrar(
                    "Arranque: falha ao ${falha.etapa.rotulo} " +
                        "(${falha.tipoErro})",
                )
            }
            return
        }
        concluirArranqueAposWebView(aba)
    }

    /** Hospedeiro, link guardado e estabilizacao pos-pagina. */
    private fun concluirArranqueAposWebView(aba: Aba) {
        if (arranqueConcluido) {
            // Segundo ciclo de recuperacao pos-arranque:
            // trata link guardado, carrega a pagina e agenda
            // a limpeza da marca; hospedeiro ja de pe fica,
            // salvo pedido explicito de abrir sem extensoes.
            if (semHospedeiroNestaAbertura) {
                try { hospedeiro?.encerrar() } catch (e: Exception) { }
                hospedeiro = null
            } else if (hospedeiro == null) {
                // "Tentar abrir normal" depois de um "sem
                // extensoes" que falhou: religa o hospedeiro
                // como no primeiro ciclo.
                val ok = etapaArranque(
                    Logic.EtapaArranque.HOSPEDEIRO,
                ) {
                    iniciarHospedeiroExtensoes()
                    true
                } ?: false
                if (!ok) {
                    try { hospedeiro?.encerrar() }
                    catch (e: Exception) { }
                    hospedeiro = null
                }
            }
            val pendentes2 = intentsPendentesArranque.toList()
            intentsPendentesArranque.clear()
            if (pendentes2.isNotEmpty()) {
                pendentes2.forEachIndexed { indice, pendente2 ->
                    etapaArranque(Logic.EtapaArranque.INTENT) {
                        tratarIntent(
                            pendente2,
                            forcarNovaAba = indice > 0,
                            drenandoFila = true,
                        )
                    }
                }
            } else if (aba.url.isBlank()) {
                etapaArranque(Logic.EtapaArranque.WEBVIEW) {
                    aba.view.loadUrl("about:blank")
                }
            }
            relogio.postDelayed({
                if (!encerrada) confirmarArranqueEstavel()
            }, 10_000)
            return
        }
        arranqueConcluido = true
        if (semHospedeiroNestaAbertura && hospedeiro != null) {
            try { hospedeiro?.encerrar() } catch (e: Exception) { }
            hospedeiro = null
        }
        if (!semHospedeiroNestaAbertura && hospedeiro == null) {
            val hospedeiroOk = etapaArranque(
                Logic.EtapaArranque.HOSPEDEIRO,
            ) {
                iniciarHospedeiroExtensoes()
                true
            } ?: false
            if (!hospedeiroOk) {
                try { hospedeiro?.encerrar() } catch (e: Exception) { }
                hospedeiro = null
                falhaArranqueAtual?.let { falha ->
                    registrar(
                        "Arranque: falha ao ${falha.etapa.rotulo} " +
                            "(${falha.tipoErro})",
                    )
                    relogio.post {
                        try {
                            mostrarDialogoFalhaArranque(falha)
                        } catch (e: Exception) {
                            registrar(
                                "Arranque: dialogo de falha nao abriu",
                            )
                        }
                    }
                }
            }
        }
        val pendentes = intentsPendentesArranque.toList()
        intentsPendentesArranque.clear()
        // Link original da abertura e links recebidos na
        // casca: todos tratados, nenhum descarta o outro; o
        // segundo em diante abre aba nova para nao cancelar
        // a carga do primeiro (0.8.4).
        val intentsAbertura = (listOfNotNull(intent) + pendentes)
            .distinct()
            .filter {
                it.action == Intent.ACTION_VIEW ||
                    it.action == Intent.ACTION_SEND
            }
        intentsAbertura.forEachIndexed { indice, intentDaAbertura ->
            etapaArranque(Logic.EtapaArranque.INTENT) {
                tratarIntent(
                    intentDaAbertura,
                    forcarNovaAba = indice > 0,
                    drenandoFila = true,
                )
            }
        }
        if (!intentTratado && aba.url.isBlank()) {
            etapaArranque(Logic.EtapaArranque.WEBVIEW) {
                aba.view.loadUrl("about:blank")
            }
        }
        // Link original ja tratado nao reabre em recreate.
        setIntent(Intent(Intent.ACTION_MAIN))
        try {
            atualizarCallbackVoltar()
        } catch (e: Exception) { }
        // A marca so sai quando a pagina termina de carregar
        // (onPageFinished) ou, no teto, 10 s depois: morte
        // assincrona de renderer/fundo Eco na subida ainda
        // deixa a marca para a proxima abertura.
        relogio.postDelayed({
            if (!encerrada) confirmarArranqueEstavel()
        }, 10_000)
    }

    /**
     * Diagnostico do provedor sem criar WebView: so
     * PackageManager sobre os pacotes candidatos. Nunca
     * instancia pagina nem carrega o provedor.
     */
    private fun diagnosticoProvedorTexto(): String {
        val linhas = mutableListOf<String>()
        for (pacote in listOf(
            "com.google.android.webview",
            "com.android.webview",
            "com.android.chrome",
            "com.chrome.beta",
            "com.chrome.dev",
            "com.chrome.canary",
        )) {
            val info = try {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(pacote, 0)
            } catch (e: Exception) {
                null
            }
            if (info != null) {
                val estado = try {
                    if (packageManager
                            .getApplicationInfo(pacote, 0)
                            .enabled
                    ) {
                        info.versionName
                    } else {
                        (info.versionName ?: "?") +
                            " (desativado)"
                    }
                } catch (e: Exception) {
                    info.versionName
                }
                linhas += Logic.diagnosticoProvedorWebView(
                    pacote, estado,
                )
            }
        }
        return if (linhas.isEmpty()) {
            Logic.diagnosticoProvedorWebView(null, null)
        } else {
            linhas.joinToString("\n")
        }
    }

    /** Play Store na pagina do WebView; fallback navegador. */
    private fun abrirPlayStoreWebView() {
        val loja = Intent(
            Intent.ACTION_VIEW,
            Uri.parse(
                "market://details?id=com.google.android.webview",
            ),
        ).setPackage("com.android.vending")
        try {
            startActivity(loja)
            return
        } catch (e: Exception) {
            // Sem loja: pagina web do pacote.
        }
        try {
            // Pacote fixo: sem ele, o fallback poderia cair
            // neste proprio navegador se ele for o padrao.
            startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse(
                        "https://play.google.com/store/apps/" +
                            "details?id=com.google.android.webview",
                    ),
                ).setPackage("com.android.chrome"),
            )
        } catch (e: Exception) {
            avisarCurto("Nao consegui abrir a Play Store")
        }
    }

    /**
     * Uma etapa do arranque: falha vira FalhaArranque saneada
     * e null, nunca fecha o app. VirtualMachineError (OOM)
     * nao e capturado: tela de erro tambem precisaria de
     * memoria que nao ha.
     */
    private fun <T> etapaArranque(
        etapa: Logic.EtapaArranque,
        bloco: () -> T,
    ): T? = try {
        bloco()
    } catch (e: Exception) {
        anotarFalhaArranque(etapa, e)
        null
    } catch (e: LinkageError) {
        anotarFalhaArranque(etapa, e)
        null
    }

    private fun anotarFalhaArranque(
        etapa: Logic.EtapaArranque,
        erro: Throwable,
    ) {
        val falha = Logic.falhaArranque(
            etapa, erro.javaClass.name, erro.message,
        )
        val atual = falhaArranqueAtual
        if (atual != null &&
            !(etapa == Logic.EtapaArranque.WEBVIEW &&
                atual.etapa != Logic.EtapaArranque.WEBVIEW)
        ) {
            return
        }
        falhaArranqueAtual = falha
        try {
            File(filesDir, "arranque-erro.txt").writeText(
                "${falha.etapa.name} ${falha.tipoErro} " +
                    "${falha.detalhe}\n",
            )
        } catch (e: Exception) {
            // Sem arquivo, a tela ainda mostra a falha.
        }
    }

    private fun zerarContadorArranque() {
        try {
            getSharedPreferences("ginga", MODE_PRIVATE).edit()
                .putInt("arranque-falhas-seguidas", 0)
                .commit()
        } catch (e: Exception) {
            // Contador velho so antecipa o modo seguro.
        }
    }

    /**
     * Limpa o estado proprio (extensoes, registro, prefs,
     * cache) e reabre. Logins do perfil WebView ficam: quem
     * esta quebrado pode ser o provedor, nao o perfil dele.
     */
    private fun limparEstadoEReabrir() {
        // Hospedeiro encerrado antes: fundo/persistencia
        // pendente nao recria o que foi apagado.
        try { hospedeiro?.encerrar() } catch (e: Throwable) { }
        hospedeiro = null
        var parcial = false
        fun apagar(alvo: File) {
            try {
                if (alvo.exists() && !alvo.deleteRecursively()) {
                    parcial = true
                }
            } catch (e: Exception) {
                parcial = true
            }
        }
        apagar(File(filesDir, "extensoes"))
        apagar(File(filesDir, "extensoes-dados"))
        apagar(File(filesDir, "registro.txt"))
        apagar(File(filesDir, "arranque-erro.txt"))
        apagar(cacheDir)
        try {
            if (!getSharedPreferences("extensoes", MODE_PRIVATE)
                    .edit().clear().commit()
            ) {
                parcial = true
            }
        } catch (e: Exception) {
            parcial = true
        }
        if (parcial) {
            avisar(
                "Limpeza parcial: algo nao apagou; " +
                    "reabrindo mesmo assim",
            )
        }
        // Reseta tambem as prefs "ginga": se a escrita da
        // marca era o que falhava, o arquivo quebrado sai.
        try {
            deleteSharedPreferences("ginga")
        } catch (e: Exception) {
            parcial = true
        }
        zerarContadorArranque()
        gravarMarcaCriacaoWebView(false)
        // Recreate retem o intent: link ja tratado nao abre
        // de novo na nova instancia.
        setIntent(Intent(Intent.ACTION_MAIN))
        intentsPendentesArranque.clear()
        recreate()
    }

    private fun mostrarDialogoFalhaArranque(
        falha: Logic.FalhaArranque,
    ) {
        if (encerrada || isFinishing || isDestroyed) return
        mostrarDialogo(
            dialogoPadrao(
                titulo = Logic.tituloErroArranque(falha),
                mensagem = Logic.textoErroArranque(falha),
                botoes = listOf(
                    Triple("Entendi", true) { },
                    Triple("Limpar estado e reabrir", false) {
                        confirmarLimparEstado()
                    },
                ),
            ),
        )
    }

    /**
     * Tela minima quando nem a interface monta: texto legivel
     * e saidas, com cores fixas (recurso pode ser a causa).
     */
    private fun mostrarTelaErroArranque() {
        telaErroArranque = true
        try {
            mostrarTelaErroArranqueInterna()
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            // Nem a tela de erro montou: fecha registrado, sem
            // loop de excecao no looper.
            try {
                File(filesDir, "arranque-erro.txt").appendText(
                    "tela de erro nao montou: " +
                        "${e.javaClass.simpleName}\n",
                )
            } catch (e2: Exception) { }
            finish()
        }
    }

    private fun confirmarLimparEstado() {
        mostrarDialogo(
            dialogoPadrao(
                titulo = "Limpar o estado do app?",
                mensagem = "Some: extensoes instaladas e os " +
                    "dados delas (storage, alarmes, regras), " +
                    "registro de acoes, preferencias das " +
                    "extensoes e cache; abas e sessao de " +
                    "controle fecham ao reabrir, e a Eco de " +
                    "teste volta sozinha. A extensao oficial " +
                    "precisara ser instalada e logada de " +
                    "novo. Fica: logins dos sites no perfil " +
                    "do navegador e preferencias do app.",
                botoes = listOf(
                    Triple("Limpar e reabrir", true) {
                        limparEstadoEReabrir()
                    },
                    Triple("Cancelar", false) { },
                ),
            ),
        )
    }

    private fun mostrarTelaErroArranqueInterna() {
        val falha = falhaArranqueAtual ?: Logic.falhaArranque(
            Logic.EtapaArranque.INTERFACE, null, null,
        )
        val caixa = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(24), dp(32), dp(24), dp(24))
        }
        caixa.addView(TextView(this).apply {
            text = Logic.tituloErroArranque(falha)
            textSize = 20f
            setTextColor(Color.BLACK)
            typeface = Typeface.create(
                Typeface.DEFAULT, Typeface.BOLD,
            )
        })
        caixa.addView(TextView(this).apply {
            text = Logic.textoErroArranque(falha)
            textSize = 15f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(12), 0, dp(20))
            setLineSpacing(0f, 1.3f)
        })
        caixa.addView(Button(this).apply {
            text = "Tentar de novo"
            isAllCaps = false
            minHeight = dp(52)
            setOnClickListener { recreate() }
        })
        caixa.addView(Button(this).apply {
            text = "Limpar estado do app e reabrir"
            isAllCaps = false
            minHeight = dp(52)
            setOnClickListener { confirmarLimparEstado() }
        })
        caixa.addView(Button(this).apply {
            text = "Fechar"
            isAllCaps = false
            minHeight = dp(52)
            setOnClickListener { finish() }
        })
        setContentView(ScrollView(this).apply { addView(caixa) })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Na casca/recuperacao o intent original de abertura
        // nao e substituido: o novo entra na fila e os dois
        // sao tratados depois (0.8.4).
        if (!modoSeguroArranque && !webViewIndisponivel &&
            !telaErroArranque
        ) {
            setIntent(intent)
        }
        if (telaErroArranque) {
            registrar("Link externo ignorado: tela de erro de arranque")
            avisar("Link nao aberto: o navegador esta em tela de erro")
            return
        }
        if (modoSeguroArranque || webViewIndisponivel) {
            // Modo seguro nao cria WebView por link de fora;
            // guarda e trata quando ele mandar tentar.
            if (enfileirarIntentPendente(intent)) {
                registrar(
                    "Link externo guardado ate sair da recuperacao",
                )
                avisar(
                    if (modoSeguroArranque) {
                        "Link guardado; toque em Tentar abrir normal"
                    } else {
                        "Link guardado; abre quando a pagina nascer"
                    },
                )
            }
            return
        }
        etapaArranque(Logic.EtapaArranque.INTENT) {
            tratarIntent(intent)
        }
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

    /** Ripple contido no formato do alvo (regra dos 0,1 s). */
    private fun fundoToque(raio: Int): RippleDrawable {
        val mascara = GradientDrawable().apply {
            setColor(0xFFFFFFFF.toInt())
            cornerRadius = dp(raio).toFloat()
        }
        val cor = (corDestaque and 0x00FFFFFF) or 0x33000000
        return RippleDrawable(ColorStateList.valueOf(cor), null, mascara)
    }

    /**
     * Reacao imediata ao toque (regra dos 0,1 s): encolhe de leve
     * no dedo para baixo e volta ao soltar/cancelar. Nao consome
     * o evento: clique e ripple continuam normais.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun reacaoAoToque(view: View) {
        view.setOnTouchListener { v, evento ->
            when (evento.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(60).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
            }
            false
        }
    }

    private fun botaoIcone(icone: Int, descricao: String, acao: () -> Unit): ImageButton =
        ImageButton(this).apply {
            botoesIcone.add(this)
            setImageResource(icone)
            setColorFilter(corTexto)
            contentDescription = descricao
            background = fundoToque(24)
            reacaoAoToque(this)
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

    /** Avisa a cada tecla (validacao na hora, regra 3). */
    private fun aoDigitar(campo: EditText, acao: () -> Unit) {
        campo.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(c: CharSequence?, i: Int, a: Int, d: Int) {}
            override fun onTextChanged(c: CharSequence?, i: Int, a: Int, d: Int) {}
            override fun afterTextChanged(e: Editable?) = acao()
        })
    }

    /** Dialogo no padrao visual do app (nada de dialogo cru). */
    private fun dialogoPadrao(
        titulo: String,
        mensagem: String? = null,
        conteudo: View? = null,
        botoes: List<Triple<String, Boolean, () -> Unit>>,
        aoCancelar: (() -> Unit)? = null,
        // Validacao na hora segurando o dialogo: botao cujo rotulo
        // retorna false aqui nao fecha nem perde o que foi digitado.
        podeConfirmar: ((String) -> Boolean)? = null,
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
                foreground = fundoToque(24)
                reacaoAoToque(this)
                setOnClickListener {
                    if (podeConfirmar != null && !podeConfirmar(rotulo)) {
                        return@setOnClickListener
                    }
                    dialogo.dismiss(); acao()
                }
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
        try {
            dialogo.show()
        } catch (e: Exception) {
            // show() lancou (Activity morrendo/token invalido): sem
            // tirar daqui, o dialogo vazava em dialogosAbertos para
            // sempre e o tocar recusava dialogo_aberto eterno.
            // Quem chamou confere isShowing e trata o nao-abriu.
            dialogosAbertos.remove(dialogo)
            return
        }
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
                // Altura do teclado a parte (sem somar a barra de
                // navegacao): e ela que diz onde o teclado comeca.
                alturaTecladoPx = if (
                    insets.isVisible(android.view.WindowInsets.Type.ime())
                ) {
                    insets.getInsets(android.view.WindowInsets.Type.ime()).bottom
                } else {
                    0
                }
                view.post {
                    alturaJanelaPx = window.decorView.height
                    if (::recipienteWebView.isInitialized) {
                        val local = IntArray(2)
                        recipienteWebView.getLocationInWindow(local)
                        topoRecipientePx = local[1]
                    }
                }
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
        esqueleto?.setBackgroundColor(corFundo)
        textoEsqueleto?.setTextColor(corSuave)
        barrasEsqueleto.forEach { it.background = fundoArredondado(corBorda, 6) }
        botaoPararChip?.apply {
            background = fundoArredondado(corDestaqueFundo, 20)
            setTextColor(corDestaque)
        }
        chipCarregando?.background = fundoArredondado(corSuperficie, 24, corBorda)
        textoChipCarregando?.setTextColor(corTexto)
        bannerFerramenta?.background = fundoArredondado(corDestaque, 24)
        textoBannerFerramenta?.setTextColor(
            if (escuro) 0xFF06231C.toInt() else 0xFFFFFFFF.toInt(),
        )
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
            // Marcador do toque nas bordas do recipiente: o anel
            // pode passar da borda dele sem a raiz cortar o
            // pedaco que sobra (centro fiel ao ponto).
            clipChildren = false
            clipToPadding = false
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
            voltarManual()
        })
        barra.addView(botaoIcone(R.drawable.ic_avancar, "Avancar") {
            avancarManual()
        })
        barra.addView(botaoIcone(R.drawable.ic_recarregar, "Recarregar") {
            recarregarManual()
        }.also { botaoRecarregar = it })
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
                if (ligado && webViewIndisponivel) {
                    // Casca/recuperacao 100% nativa: sessao
                    // remota nao abre sem pagina (nem carrega
                    // o nucleo Rust pelo status).
                    ignorarInterruptor = true
                    interruptor.isChecked = false
                    ignorarInterruptor = false
                    avisar(
                        "Sessao so depois que a pagina abrir",
                    )
                    return@setOnCheckedChangeListener
                }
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
            foreground = fundoToque(20)
            reacaoAoToque(this)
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
            // Marcador do toque nas bordas: o anel pode passar da
            // borda do recipiente para o centro ficar fiel ao
            // ponto, em vez de ser cortado/deslocado.
            clipChildren = false
            clipToPadding = false
        }
        raiz.addView(recipienteWebView)
        montarSobreposicoesVelocidade()
        setContentView(raiz)
        // Primeira tela 100% nativa (0.8.3): nenhuma WebView
        // nasce aqui dentro. Modo seguro/marca de morte mostra
        // a recuperacao; arranque normal mostra a casca e a
        // pagina nasce postada, em etapa isolada.
        if (modoSeguroArranque) {
            mostrarPlaceholderArranque(modoSeguro = true)
        } else {
            mostrarCascaArranque()
        }
    }

    /** Casca nativa enquanto a primeira pagina nao nasce. */
    private fun mostrarCascaArranque() {
        webViewIndisponivel = true
        atualizarContadorAbas()
        val caixa = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(corFundo)
            setPadding(dp(24), dp(32), dp(24), dp(24))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        caixa.addView(
            textoEstilo(
                "Abrindo a pagina...", 18f, corTexto,
                negrito = true,
            ),
        )
        caixa.addView(
            textoEstilo(
                diagnosticoProvedorTexto(), 14f, corSuave,
            ).apply {
                setPadding(0, dp(12), 0, 0)
                setLineSpacing(0f, 1.3f)
            },
        )
        placeholderArranque = caixa
        recipienteWebView.addView(caixa)
        trazerSobreposicoesParaFrente()
    }

    /**
     * Recuperacao no lugar da pagina: WebView nao nasceu ou
     * modo seguro. Explica e da saidas; nunca fecha em
     * silencio nem fica tela branca sem texto.
     */
    private fun mostrarPlaceholderArranque(modoSeguro: Boolean) {
        webViewIndisponivel = true
        if (abas.isEmpty()) {
            // Status nao mente: sem aba, caches zerados.
            urlAtual = ""
            tituloAtual = ""
            carregando = false
        } else if (::webView.isInitialized) {
            // Pagina viva atras da recuperacao pausa.
            try { webView.onPause() } catch (e: Exception) { }
        }
        atualizarContadorAbas()
        try { atualizarCallbackVoltar() } catch (e: Exception) { }
        placeholderArranque?.let {
            recipienteWebView.removeView(it)
        }
        val falha = falhaArranqueAtual
        val titulo = if (modoSeguro) {
            "Modo seguro de abertura"
        } else if (falha != null) {
            Logic.tituloErroArranque(falha)
        } else {
            "A pagina nao abriu"
        }
        val texto = (if (modoSeguro && marcaMorteArranque) {
            "Na abertura anterior o processo nao terminou " +
                "de criar a pagina (morreu no caminho, ou foi " +
                "encerrado bem nessa hora). " +
                "Desta vez o navegador abriu so com a casca, " +
                "sem pagina e sem extensoes, e nao vai tentar " +
                "sozinho de novo. Nada foi apagado."
        } else if (modoSeguro) {
            "O navegador nao estabilizou nas ultimas " +
                "aberturas, entao desta vez ele abriu sem " +
                "pagina e sem extensoes, para nao repetir o " +
                "fechamento. Nada foi apagado."
        } else if (marcaNaoGravouArranque) {
            "Nao consegui gravar a marca de arranque no " +
                "armazenamento do app, entao a pagina nao foi " +
                "criada: sem a marca, uma morte na criacao " +
                "nao deixaria saida explicada. Liberar espaco " +
                "ou Limpar estado (que reseta esse arquivo) " +
                "costuma destravar. Nada foi apagado."
        } else if (falha != null) {
            Logic.textoErroArranque(falha)
        } else {
            "A pagina nao nasceu desta vez. Nada foi apagado."
        }) + "\n\n" + diagnosticoProvedorTexto() +
            "\n\n" + Logic.guiaConsertoWebView() +
            "\n\nLimpar o estado do app mantem os logins " +
            "(perfil da pagina). Se limpar, tentar e cair " +
            "aqui de novo, o perfil pode ser a causa: ai o " +
            "caminho e limpar os dados do app nas " +
            "Configuracoes do Android, sabendo que os " +
            "logins somem."
        val caixa = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(corFundo)
            setPadding(dp(24), dp(32), dp(24), dp(24))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        caixa.addView(textoEstilo(titulo, 20f, corTexto, negrito = true))
        caixa.addView(textoEstilo(texto, 15f, corSuave).apply {
            setPadding(0, dp(12), 0, dp(20))
            setLineSpacing(0f, 1.3f)
        })
        fun botao(rotulo: String, acao: () -> Unit) {
            caixa.addView(Button(this).apply {
                text = rotulo
                isAllCaps = false
                textSize = 15f
                minHeight = dp(52)
                background = fundoArredondado(
                    corSuperficie, 24, corBorda,
                )
                setTextColor(corTexto)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(52),
                ).apply { topMargin = dp(10) }
                setOnClickListener { acao() }
            })
        }
        botao("Tentar abrir normal") {
            tentarRecuperarNaTela(semHospedeiro = false)
        }
        botao("Abrir sem extensoes") {
            tentarRecuperarNaTela(semHospedeiro = true)
        }
        botao("Atualizar WebView na Play Store") {
            abrirPlayStoreWebView()
        }
        botao("Configuracoes do WebView") {
            abrirConfiguracoesWebView()
        }
        botao("Limpar estado do app e reabrir") {
            confirmarLimparEstado()
        }
        // Rolagem: paisagem/fonte grande nao esconde botoes.
        val rolagem = ScrollView(this).apply {
            setBackgroundColor(corFundo)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
            addView(caixa)
        }
        placeholderArranque = rolagem
        recipienteWebView.addView(rolagem)
        trazerSobreposicoesParaFrente()
    }

    /**
     * Tentar de novo sem recriar a activity: sai do modo
     * seguro, cria a aba, sobe o hospedeiro se faltava e
     * trata o link guardado. Se o WebView continua sem
     * nascer, a recuperacao volta com a falha nova.
     */
    private fun tentarRecuperarNaTela(semHospedeiro: Boolean) {
        // Tentativa mandada por ele: marca gravada antes de
        // criar a pagina; se o processo morrer nela, a
        // proxima abertura volta direto para esta tela.
        modoSeguroArranque = false
        marcaMorteArranque = false
        semHospedeiroNestaAbertura = semHospedeiro
        if (semHospedeiro && hospedeiro != null) {
            // "Abrir sem extensoes" encerra antes de criar a
            // aba, nao depois: nenhuma extensao prepara a
            // pagina nova nem segue atras da recuperacao.
            try { hospedeiro?.encerrar() } catch (e: Exception) { }
            hospedeiro = null
        }
        if (falhaArranqueAtual?.etapa ==
            Logic.EtapaArranque.WEBVIEW
        ) {
            falhaArranqueAtual = null
        }
        val aba = if (abas.isEmpty()) {
            if (!gravarMarcaCriacaoWebView(true) &&
                !marcaJaEmDisco()
            ) {
                marcaNaoGravouArranque = true
                mostrarPlaceholderArranque(modoSeguro = false)
                return
            }
            marcaNaoGravouArranque = false
            val criada = criarAba(ativar = true)
            if (criada == null) gravarMarcaCriacaoWebView(false)
            primeiraWebViewDoProcesso = false
            criada
        } else {
            abas.firstOrNull { it.id == estadoAbas.ativaId }
                ?.also { mostrarAba(it) }
        }
        if (aba == null) {
            mostrarPlaceholderArranque(modoSeguro = false)
            return
        }
        concluirArranqueAposWebView(aba)
    }

    /** Detalhes do provedor WebView nas configuracoes. */
    private fun abrirConfiguracoesWebView() {
        for (pacote in listOf(
            "com.google.android.webview",
            "com.android.chrome",
        )) {
            try {
                startActivity(
                    Intent(
                        android.provider.Settings
                            .ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$pacote"),
                    ),
                )
                return
            } catch (e: Exception) {
                // Proximo candidato.
            }
        }
        avisarCurto("Nao achei as configuracoes do WebView")
    }

    /**
     * Sobreposicoes de percepcao de velocidade (0.3.4), todas
     * dentro do recipiente da pagina, consumindo o toque para a
     * pagina sob eles nao ser acionada as cegas: esqueleto de pagina nova,
     * chip de carregamento com host/percentual real e banner de
     * etapas das ferramentas manuais. Nao aparecem na captura do
     * Ginga (que desenha so o WebView) nem mudam o protocolo.
     */
    private fun montarSobreposicoesVelocidade() {
        // Esqueleto: barras cinzas no formato de um artigo, sem
        // fingir texto nenhum. Some quando a pagina comeca a
        // pintar (progresso >= 30) ou termina.
        val esq = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(corFundo)
            setPadding(dp(24), dp(28), dp(24), dp(24))
            // Consome o toque: pagina sob o esqueleto nao e
            // acionavel as cegas (nem abre janela de midia).
            isClickable = true
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        textoEsqueleto = textoEstilo("", 15f, corSuave, negrito = true).apply {
            setPadding(0, 0, 0, dp(18))
        }
        esq.addView(textoEsqueleto)
        for (largura in listOf(0.85f, 0.55f, 1f, 0.95f, 0.9f, 0.6f, 1f, 0.8f)) {
            esq.addView(View(this).apply {
                barrasEsqueleto.add(this)
                background = fundoArredondado(corBorda, 6)
                layoutParams = LinearLayout.LayoutParams(
                    (resources.displayMetrics.widthPixels * largura).toInt() - dp(48),
                    dp(14),
                ).apply { topMargin = dp(10) }
            })
        }
        esqueleto = esq
        recipienteWebView.addView(esq)

        // Chip de carregamento: "Carregando host · 42%" + Parar.
        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = fundoArredondado(corSuperficie, 24, corBorda)
            setPadding(dp(16), dp(6), dp(6), dp(6))
            isClickable = true
            visibility = View.GONE
            elevation = dp(4).toFloat()
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(16)
            }
        }
        textoChipCarregando = textoEstilo("", 14f, corTexto).apply {
            maxLines = 1
            maxWidth = dp(220)
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        chip.addView(textoChipCarregando)
        chip.addView(Button(this).apply {
            botaoPararChip = this
            text = "Parar"
            isAllCaps = false
            textSize = 14f
            minHeight = dp(48)
            background = fundoArredondado(corDestaqueFundo, 20)
            foreground = fundoToque(20)
            reacaoAoToque(this)
            setTextColor(corDestaque)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(48),
            ).apply { leftMargin = dp(10) }
            setOnClickListener { pararCarregamento() }
        })
        chipCarregando = chip
        recipienteWebView.addView(chip)

        // Banner de etapas das ferramentas (acima do chip).
        val banner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = fundoArredondado(corDestaque, 24)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            visibility = View.GONE
            elevation = dp(4).toFloat()
            isClickable = true
            isFocusable = false
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(72)
            }
        }
        textoBannerFerramenta = textoEstilo(
            "", 14f,
            if (escuro) 0xFF06231C.toInt() else 0xFFFFFFFF.toInt(),
            negrito = true,
        ).apply {
            maxLines = 1
            maxWidth = dp(300)
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        banner.addView(textoBannerFerramenta)
        bannerFerramenta = banner
        recipienteWebView.addView(banner)
    }

    /** WebView novo entra por cima: overlays voltam para a frente. */
    private fun trazerSobreposicoesParaFrente() {
        esqueleto?.bringToFront()
        chipCarregando?.bringToFront()
        bannerFerramenta?.bringToFront()
    }

    private val tiqueVelocidade = object : Runnable {
        override fun run() {
            var reagendar = false
            if (chipCarregando?.visibility == View.VISIBLE) {
                // Voltar/avancar SPA nao dispara callback de carga:
                // espera sem pagina carregando morre em 4 s em vez
                // de prender chip/giro para sempre.
                // So espera de voltar/avancar/recarregar (SPA sem
                // callback) morre no tique; espera de DNS tem
                // desfecho proprio (carrega ou bloqueia) e o Parar.
                if (etapaEspera in setOf("Voltando", "Avancando", "Recarregando") &&
                    !carregando &&
                    SystemClock.elapsedRealtime() - inicioCarregamentoMs > 4_000
                ) {
                    esconderCarregando()
                } else {
                    atualizarTextoChip()
                    reagendar = true
                }
            }
            if (bannerFerramenta?.visibility == View.VISIBLE) {
                // Etapa longa demais some da tela (a trava quem
                // solta e o watchdog do evaluate/finally, nao isto).
                if (SystemClock.elapsedRealtime() - inicioFerramentaMs > 120_000) {
                    esconderBannerFerramenta()
                } else {
                    atualizarTextoBanner()
                    reagendar = true
                }
            }
            if (esqueleto?.visibility == View.VISIBLE) {
                // Esqueleto sem callback que o esconda nao bloqueia
                // a pagina para sempre.
                if (SystemClock.elapsedRealtime() - inicioEsqueletoMs > 20_000) {
                    esconderEsqueleto()
                } else {
                    reagendar = true
                }
            }
            if (reagendar && !encerrada) relogio.postDelayed(this, 500)
        }
    }

    private fun agendarTiqueVelocidade() {
        relogio.removeCallbacks(tiqueVelocidade)
        relogio.postDelayed(tiqueVelocidade, 500)
    }

    private fun atualizarTextoChip() {
        val decorrido = SystemClock.elapsedRealtime() - inicioCarregamentoMs
        textoChipCarregando?.text = etapaEspera?.let {
            Logic.rotuloEspera(it, decorrido)
        } ?: Logic.rotuloCarregando(
            hostCarregando, percentualCarregamento, decorrido,
        )
    }

    private fun atualizarTextoBanner() {
        val etapa = etapaFerramenta ?: return
        textoBannerFerramenta?.text = Logic.rotuloEspera(
            etapa, SystemClock.elapsedRealtime() - inicioFerramentaMs,
        )
    }

    /** Espera antes da pagina comecar (DNS/validacao): etapa real. */
    private fun mostrarEsperaNavegacao(etapa: String, host: String?) {
        runOnUiThread {
            if (encerrada) return@runOnUiThread
            etapaEspera = etapa
            hostCarregando = host
            percentualCarregamento = 0
            inicioCarregamentoMs = SystemClock.elapsedRealtime()
            if (::progresso.isInitialized) {
                progresso.isIndeterminate = true
                progresso.visibility = View.VISIBLE
            }
            chipCarregando?.visibility = View.VISIBLE
            atualizarTextoChip()
            agendarTiqueVelocidade()
            girarRecarregar(true)
        }
    }

    private fun mostrarCarregandoPagina(
        host: String?, comEsqueleto: Boolean, percentualInicial: Int = 0,
        preservarInicio: Boolean = false,
    ) {
        runOnUiThread {
            if (encerrada) return@runOnUiThread
            val jaEsperando = preservarInicio &&
                chipCarregando?.visibility == View.VISIBLE &&
                inicioCarregamentoMs > 0
            etapaEspera = null
            hostCarregando = host
            percentualCarregamento = percentualInicial
            if (!jaEsperando) {
                inicioCarregamentoMs = SystemClock.elapsedRealtime()
            }
            if (::progresso.isInitialized) {
                progresso.isIndeterminate = false
                progresso.progress = percentualInicial
                progresso.visibility = View.VISIBLE
            }
            chipCarregando?.visibility = View.VISIBLE
            atualizarTextoChip()
            agendarTiqueVelocidade()
            girarRecarregar(true)
            if (comEsqueleto) mostrarEsqueleto(host)
        }
    }

    private fun esconderCarregando() {
        // Na UI thread executa ja: postar atrasaria o esconder para
        // depois do esqueleto da aba nova, apagando ele.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runOnUiThread { esconderCarregando() }
            return
        }
        run {

            etapaEspera = null
            chipCarregando?.visibility = View.GONE
            if (::progresso.isInitialized) {
                progresso.isIndeterminate = false
                progresso.visibility = View.GONE
            }
            girarRecarregar(false)
            esconderEsqueleto()
        }
    }

    private fun pararCarregamento() {
        // Parar cancela tambem a navegacao segurada esperando DNS.
        invalidarSeguradaAtiva()
        if (::webView.isInitialized) webView.stopLoading()
        carregando = false
        if (abas.isNotEmpty()) {
            abaAtiva.carregando = false
            abaAtiva.percentual = 0
        }
        esconderCarregando()
        avisarCurto("Carregamento parado")
    }

    private fun mostrarEsqueleto(host: String?) {
        val esq = esqueleto ?: return
        inicioEsqueletoMs = SystemClock.elapsedRealtime()
        agendarTiqueVelocidade()
        if (::webView.isInitialized) {
            webView.importantForAccessibility =
                View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        textoEsqueleto?.text = host?.takeIf { it.isNotBlank() }
            ?.let { "Carregando $it" } ?: "Nova aba"
        esq.visibility = View.VISIBLE
        pulsoEsqueleto?.cancel()
        pulsoEsqueleto = ObjectAnimator.ofFloat(esq, "alpha", 1f, 0.55f).apply {
            duration = 700
            repeatMode = ObjectAnimator.REVERSE
            repeatCount = ObjectAnimator.INFINITE
            start()
        }
    }

    private fun esconderEsqueleto() {
        // Restaura em todas as abas: a que recebeu o NO_HIDE pode
        // nao ser mais a ativa depois de trocar de aba.
        for (aba in abas) {
            aba.view.importantForAccessibility =
                View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
        pulsoEsqueleto?.cancel()
        pulsoEsqueleto = null
        esqueleto?.apply {
            alpha = 1f
            visibility = View.GONE
        }
    }

    /** Gira o icone de recarregar enquanto carrega (geometria intacta). */
    private fun girarRecarregar(girar: Boolean) {
        val botao = botaoRecarregar ?: return
        if (girar) {
            if (giroRecarregar?.isRunning == true) return
            giroRecarregar = ObjectAnimator.ofFloat(botao, "rotation", 0f, 360f).apply {
                duration = 900
                interpolator = LinearInterpolator()
                repeatCount = ObjectAnimator.INFINITE
                start()
            }
        } else {
            giroRecarregar?.cancel()
            giroRecarregar = null
            botao.rotation = 0f
        }
    }

    /** Etapa real da ferramenta manual (ilusao do trabalho honesta). */
    private fun mostrarEtapaFerramenta(etapa: String) {
        runOnUiThread {
            if (encerrada) return@runOnUiThread
            if (etapaFerramenta != etapa) {
                // Segundos sao da etapa atual, nao do total.
                inicioFerramentaMs = SystemClock.elapsedRealtime()
            }
            etapaFerramenta = etapa
            bannerFerramenta?.visibility = View.VISIBLE
            atualizarTextoBanner()
            agendarTiqueVelocidade()
        }
    }

    private fun esconderBannerFerramenta(geracaoEsperada: Long? = null) {
        // Na UI thread executa ja; postado de fundo confere a
        // geracao para nao apagar o banner da ferramenta seguinte.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            val geracao = geracaoEsperada ?: ferramentaGeracao.get()
            runOnUiThread { esconderBannerFerramenta(geracao) }
            return
        }
        if (geracaoEsperada != null &&
            geracaoEsperada != ferramentaGeracao.get()
        ) {
            return
        }
        etapaFerramenta = null
        bannerFerramenta?.visibility = View.GONE
    }

    /**
     * Watchdog da fase de leitura da ferramenta: se o callback do
     * evaluateJavascript nunca voltar (aba fechada, processo de
     * renderizacao morto), solta a trava e o banner. Geracao
     * garante que callback tardio nao solta a ferramenta seguinte.
     */
    private fun vigiarFerramenta(geracao: Long) {
        relogio.postDelayed({
            if (geracao == ferramentaGeracao.get() &&
                ferramentaRodando.get()
            ) {
                ferramentaGeracao.incrementAndGet()
                ferramentaRodando.set(false)
                esconderBannerFerramenta()
                avisarCurto("Ferramenta nao respondeu; tente de novo")
            }
        }, 45_000)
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
            // So esconde a espera desta navegacao; carga em curso
            // de outra pagina mantem chip/giro/Parar.
            if (etapaEspera != null) {
                if (carregando) {
                    etapaEspera = null
                    mostrarCarregandoPagina(
                        Logic.hostDaUrl(urlAtual), comEsqueleto = false,
                        percentualInicial = abaAtiva.percentual,
                        preservarInicio = true,
                    )
                } else {
                    esconderCarregando()
                }
            }
            avisarCurto("Link bloqueado: so http/https publico")
        }
    }

    /** Aba alvo da navegacao: indicada, ou a ativa (modo rapido: nenhuma). */
    private fun alvoNavegacao(rapido: Boolean, aba: Aba?): Aba? =
        if (rapido) {
            null
        } else {
            aba ?: if (::webView.isInitialized && abas.isNotEmpty()) {
                abaAtiva
            } else {
                null
            }
        }

    /** Geracao que cancela a navegacao segurada deste alvo. */
    private fun geracaoDoAlvo(
        rapido: Boolean, alvo: Aba?,
    ): Logic.GeracaoNavegacao =
        if (rapido) {
            geracaoNavegacaoRapida
        } else {
            alvo?.geracaoNavegacao ?: geracaoNavegacaoSegurada
        }

    /**
     * Voltar/avancar/recarregar MANUAIS (barra, voltar do
     * sistema/preditivo, menu): incrementam a geracao da aba
     * ativa sincronamente, na UI thread e ANTES de
     * goBack/goForward/reload. Sem isso, navegacao segurada
     * esperando DNS carregava depois por cima da pagina para a
     * qual o Sandro voltou/avancou/recarregou. Sem historico na
     * direcao pedida nao ha navegacao: nao incrementa nem cancela
     * a segurada a toa.
     */
    private fun voltarManual() {
        if (webViewIndisponivel || abas.isEmpty() ||
            !::webView.isInitialized || !webView.canGoBack()) return
        abaAtiva.geracaoNavegacao.novaNavegacao()
        mostrarEsperaNavegacao("Voltando", Logic.hostDaUrl(urlAtual))
        webView.goBack()
    }

    private fun avancarManual() {
        if (webViewIndisponivel || abas.isEmpty() ||
            !::webView.isInitialized || !webView.canGoForward()) return
        abaAtiva.geracaoNavegacao.novaNavegacao()
        mostrarEsperaNavegacao("Avancando", Logic.hostDaUrl(urlAtual))
        webView.goForward()
    }

    private fun recarregarManual() {
        if (webViewIndisponivel || abas.isEmpty() ||
            !::webView.isInitialized) return
        abaAtiva.geracaoNavegacao.novaNavegacao()
        mostrarEsperaNavegacao("Recarregando", Logic.hostDaUrl(urlAtual))
        webView.reload()
    }

    /**
     * Tentativa de navegacao bloqueada ANTES de
     * carregarComDnsValidado (endereco digitado, comando abrir,
     * link externo): invalida a segurada da aba ativa. A
     * intencao era ir para outro lugar; a segurada antiga nao
     * carrega depois como se nada tivesse sido pedido. No
     * ler_rapido o alvo e a geracao rapida, invalidada no
     * proprio caminho bloqueado.
     */
    private fun invalidarSeguradaAtiva() {
        abas.firstOrNull { it.id == estadoAbas.ativaId }
            ?.geracaoNavegacao?.invalidar()
    }

    /**
     * Carrega so depois de validar o DNS do host (fora da UI
     * thread), quando ele ainda nao esta no cache positivo. O
     * loadUrl programatico nao passa por shouldOverrideUrlLoading
     * e, se passasse, o host ja estaria no cache: sem loop.
     *
     * Toda navegacao nova incrementa a geracao do alvo (aba
     * visivel ou WebView rapido do modo 2) e cancela a segurada
     * anterior: quem espera o DNS captura a geracao e recheca
     * antes de carregar, no caminho assincrono E no caminho de
     * cache positivo postado na UI thread. Sem isso, a segurada
     * antiga carregava orfa por cima da pagina nova — no modo 2
     * inclusive, onde a geracao rapida nunca era incrementada.
     * [geracaoJaIncrementada]: decidirNavegacaoPrincipal ja
     * incrementou ao decidir (o caminho de cache dela nao passa
     * por aqui); aqui so captura, sem incrementar de novo.
     */
    private fun carregarComDnsValidado(
        url: String, rapido: Boolean, aba: Aba? = null,
        geracaoJaIncrementada: Int? = null,
    ) {
        // Alvo capturado agora: trocar de aba no meio nao desvia a
        // navegacao segurada para a aba errada.
        val alvo = alvoNavegacao(rapido, aba)
        val contador = geracaoDoAlvo(rapido, alvo)
        val geracao = geracaoJaIncrementada ?: contador.novaNavegacao()
        // View capturada na decisao: segurada nao carrega num
        // WebView recriado depois (pressao de memoria destroi o
        // rapido e a leitura seguinte cria outro; processo de
        // renderizacao morto recria o da aba). View trocada =
        // pagina que pediu a navegacao ja nao existe.
        val viewRapidaCapturada = if (rapido) webViewRapido else null
        val viewAlvoCapturada = alvo?.view
        fun carregar() {
            if (rapido) {
                viewRapidaCapturada?.loadUrl(url)
            } else if (alvo != null && viewAlvoCapturada != null) {
                // Carregar atras nao pode herdar a janela de midia
                // do toque que clicou o link: sem autoplay com som.
                if (alvo.id != estadoAbas.ativaId) {
                    viewAlvoCapturada.settings
                        .mediaPlaybackRequiresUserGesture = true
                }
                viewAlvoCapturada.loadUrl(url)
            }
        }
        // Recheca a geracao (e a aba ainda existir, com a mesma
        // view capturada) no instante de carregar, em qualquer
        // caminho postado.
        fun carregarSeAindaVale() {
            if (encerrada || !contador.aindaVale(geracao)) return
            if (rapido && webViewRapido !== viewRapidaCapturada) return
            if (!rapido && alvo != null &&
                (alvo !in abas || alvo.view !== viewAlvoCapturada)
            ) {
                return
            }
            carregar()
        }
        if (url == "about:blank") {
            runOnUiThread { carregarSeAindaVale() }
            return
        }
        if (!Logic.urlPermitida(url)) {
            bloquearNavegacao(url, rapido, aba)
            return
        }
        if (hostEmCachePositivo(url)) {
            // Postado nao e executado: navegacao mais nova entre a
            // postagem e a UI thread cancela esta tambem.
            runOnUiThread { carregarSeAindaVale() }
            return
        }
        if (!rapido && alvo != null && alvo.id == estadoAbas.ativaId) {
            mostrarEsperaNavegacao(
                "Procurando ${Logic.hostDaUrl(url) ?: "o site"}",
                Logic.hostDaUrl(url),
            )
        }
        val enfileirou = executarNavegacao {
            val aprovado = dnsPublicoComCache(url)
            runOnUiThread {
                if (encerrada || !contador.aindaVale(geracao)) {
                    return@runOnUiThread
                }
                if (aprovado) {
                    carregarSeAindaVale()
                } else {
                    bloquearNavegacao(url, rapido, aba)
                }
            }
        }
        if (!enfileirou) {
            // Fila de validacao cheia (navegacao/download em
            // massa): bloqueia esta em vez de acumular tarefa.
            bloquearNavegacao(url, rapido, aba)
        }
    }

    /**
     * Frame principal (link, redirect de documento): host literal
     * nao basta. Fora do cache DNS positivo, a navegacao e segurada
     * (retorna true), o DNS e validado fora da UI thread e so
     * carrega se aprovar; reprovado bloqueia, registra e avisa.
     * Toda decisao aqui e uma navegacao nova: incrementa a geracao
     * do alvo mesmo nos caminhos em que o proprio WebView carrega
     * (cache positivo, about:blank) ou bloqueia — senao a segurada
     * anterior, ainda esperando DNS, carregava depois por cima
     * desta. Limite da API: redirect de subrecurso nao passa por
     * aqui nem e interceptavel; a barreira e a interceptacao do
     * pedido inicial (shouldInterceptRequest) e o servidor de
     * controle recusar conexao do proprio aparelho. Outro
     * limite, declarado: submit POST e history.back()/navegacao
     * SPA da propria pagina nao passam por
     * shouldOverrideUrlLoading nem sao expostos ao app, entao
     * nao incrementam a geracao — segurada anterior ainda pode
     * carregar depois dessas navegacoes.
     */
    private fun decidirNavegacaoPrincipal(
        url: String, rapido: Boolean, aba: Aba? = null,
        framePrincipal: Boolean = true,
    ): Boolean {
        // Subframe (iframe) NAO e navegacao da aba: nao
        // incrementa geracao, nao segura para DNS, nao carrega
        // no topo e nao avisa na tela. Era o bug da pagina
        // oficial/loja na 0.8.0: iframe de host frio era
        // segurado e depois loadUrl jogava a URL do iframe no
        // frame principal, em tempestade. A barreira SSRF/DNS
        // continua na interceptacao de cada pedido.
        if (!framePrincipal) {
            // Iframe da propria origem da extensao (WAR) segue
            // servido do pacote pela interceptacao.
            if (Extensoes.ehUrlPaginaExtensao(url)) return false
            return when (
                Logic.decidirNavegacao(
                    url, framePrincipal = false,
                    cachePositivo = false,
                )
            ) {
                Logic.DecisaoNavegacao.PERMITIR -> false
                else -> {
                    registrarPagina(
                        "Subframe bloqueado", url,
                    )
                    true
                }
            }
        }
        val contador = geracaoDoAlvo(rapido, alvoNavegacao(rapido, aba))
        val geracao = contador.novaNavegacao()
        if (url == "about:blank") return false
        // Pagina de extensao: servida do pacote pela
        // interceptacao (WAR inerte ou contexto registrado);
        // nunca vai para a rede nem para DNS.
        if (Extensoes.ehUrlPaginaExtensao(url)) return false
        return when (
            Logic.decidirNavegacao(
                url, framePrincipal = true,
                cachePositivo = hostEmCachePositivo(url),
            )
        ) {
            Logic.DecisaoNavegacao.PERMITIR -> false
            Logic.DecisaoNavegacao.SEGURAR_DNS -> {
                carregarComDnsValidado(url, rapido, aba, geracao)
                true
            }
            else -> {
                bloquearNavegacao(url, rapido, aba)
                true
            }
        }
    }

    private fun respostaBloqueada(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    private fun configurarWebView(aba: Aba) {
        val view = aba.view
        aplicarAjustes(view, rapido = false)
        configurarMousePc(aba)
        try {
            hospedeiro?.prepararWebViewAba(view, aba.id.toInt())
        } catch (e: Exception) {
            // Extensao nao derruba a aba (0.8.2): sem preparo,
            // a pagina abre sem content script desta vez.
            registrar(
                "Extensoes: preparo da aba falhou " +
                    "(${e.javaClass.simpleName})",
            )
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        // Toque fisico abre a janela de midia com som (ver
        // Logic.midiaLiberada); comando remoto nao e toque.
        view.setOnTouchListener { _, evento ->
            if (evento.action == MotionEvent.ACTION_DOWN &&
                !toqueRemotoEmAndamento.get()
            ) {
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
                return decidirNavegacaoPrincipal(
                    url, rapido = false, aba = aba,
                    framePrincipal = pedido?.isForMainFrame ?: true,
                )
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: android.webkit.SslErrorHandler?,
                erro: android.net.http.SslError?,
            ) {
                // Erro de certificado nunca e ignorado.
                handler?.cancel()
                hospedeiro?.aoErroPagina(
                    aba.id.toInt(), erro?.url ?: aba.url, -11,
                )
                aba.carregando = false
                registrarPagina("Erro de certificado; pagina bloqueada", aba.url)
                if (aba.id == estadoAbas.ativaId) {
                    carregando = false
                    esconderCarregando()
                    avisarCurto("Erro de certificado; pagina bloqueada")
                }
            }

            override fun onReceivedError(
                view: WebView?,
                pedido: WebResourceRequest?,
                erro: android.webkit.WebResourceError?,
            ) {
                if (pedido?.isForMainFrame == true) {
                    hospedeiro?.aoErroPagina(
                        aba.id.toInt(),
                        pedido.url?.toString() ?: aba.url,
                        erro?.errorCode ?: -1,
                    )
                    aba.carregando = false
                    if (aba.id == estadoAbas.ativaId) {
                        carregando = false
                        esconderCarregando()
                    }
                }
            }

            override fun onReceivedHttpAuthRequest(
                view: WebView?,
                handler: HttpAuthHandler?,
                host: String?,
                realm: String?,
            ) {
                // Sem dialogo do sistema de login basico (nao
                // rastreado, toque as cegas atras dele): cancela
                // e registra. Login basico HTTP nao e suportado.
                handler?.cancel()
                registrarPagina("Login basico HTTP cancelado", aba.url)
            }

            override fun onReceivedClientCertRequest(
                view: WebView?,
                pedido: android.webkit.ClientCertRequest?,
            ) {
                pedido?.cancel()
                registrarPagina("Certificado de cliente cancelado", aba.url)
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                pedido: WebResourceRequest?,
            ): WebResourceResponse? {
                // Pagina publica nao usa o celular como ponte para a
                // rede interna via subrecurso/fetch, nem por DNS que
                // resolve para dentro (rebinding).
                val url = pedido?.url?.toString().orEmpty()
                // Origem falsa da extensao: servida do pacote,
                // nunca da rede (o host .local nao existe fora).
                val extensao = hospedeiro?.extensaoPorHost(
                    pedido?.url?.host
                )
                if (extensao != null) {
                    return hospedeiro?.servirArquivoExtensao(
                        extensao, url, view,
                        apenasWar = Logic.ehDocumentoEmoldurado(
                        pedido?.isForMainFrame == true,
                        Logic.cabecalho(
                            pedido?.requestHeaders,
                            "Sec-Fetch-Dest",
                        ),
                    ),
                        origemPagina = view?.url,
                        refererPagina = Logic.cabecalho(
                            pedido?.requestHeaders, "Referer",
                        ),
                        framePrincipal =
                            pedido?.isForMainFrame == true,
                    ) ?: respostaBloqueada()
                }
                // declarativeNetRequest da extensao (GET).
                when (val decisao = hospedeiro?.decidirRequisicao(
                    url, pedido?.method ?: "GET",
                )) {
                    is HospedeiroExtensoes.DecisaoDnr.Bloquear ->
                        return respostaBloqueada()
                    is HospedeiroExtensoes.DecisaoDnr.Redirecionar -> {
                        if (pedido?.isForMainFrame == true &&
                            urlPermitidaExtensao(decisao.url) &&
                            decisao.url != url
                        ) {
                            // Loop A->B->A de regra DNR nao gira
                            // para sempre (auditoria 5).
                            val agoraDnr =
                                SystemClock.elapsedRealtime()
                            val filaDnr = synchronized(
                                redirectsDnrPorAba,
                            ) {
                                val fila = redirectsDnrPorAba
                                    .getOrPut(aba.id) {
                                        ArrayDeque()
                                    }
                                while (fila.isNotEmpty() &&
                                    agoraDnr - fila.first() > 10_000
                                ) {
                                    fila.removeFirst()
                                }
                                fila.addLast(agoraDnr)
                                fila.size
                            }
                            if (filaDnr > 10) {
                                registrarPagina(
                                    "Redirect DNR em loop bloqueado",
                                    url,
                                )
                                return respostaBloqueada()
                            }
                            relogio.post {
                                aba.view.loadUrl(decisao.url)
                            }
                            return respostaBloqueada()
                        }
                    }
                    null -> Unit
                }
                if (url.startsWith("http") &&
                    (!Logic.urlPermitida(url) || !dnsPublicoComCache(url))
                ) {
                    return respostaBloqueada()
                }
                return null
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (view != null && url != null) {
                    hospedeiro?.aoComecarPagina(
                        aba.id.toInt(), view, url,
                    )
                }
                val semConteudoAntes = aba.titulo.isBlank()
                aba.percentual = 0
                aba.carregando = true
                aba.url = url.orEmpty()
                if (aba.id == estadoAbas.ativaId) {
                    carregando = true
                    urlAtual = aba.url
                    if (aba.url == "about:blank") {
                        esconderCarregando()
                    } else {
                        mostrarCarregandoPagina(
                            Logic.hostDaUrl(aba.url),
                            comEsqueleto = semConteudoAntes,
                            preservarInicio = true,
                        )
                    }
                    runOnUiThread {
                        if (aba.id == estadoAbas.ativaId &&
                            !barraEndereco.isFocused
                        ) {
                            barraEndereco.setText(aba.url)
                        }
                    }
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                confirmarArranqueEstavel()
                if (view != null && url != null) {
                    hospedeiro?.aoTerminarPagina(
                        aba.id.toInt(), view, url,
                    )
                }
                aba.carregando = false
                aba.url = url.orEmpty()
                aba.titulo = view?.title.orEmpty().take(300)
                CookieManager.getInstance().flush()
                if (aba.id == estadoAbas.ativaId) {
                    carregando = false
                    urlAtual = aba.url
                    tituloAtual = aba.titulo
                    if (aba.id == estadoAbas.ativaId) esconderCarregando()
                    runOnUiThread {
                        atualizarCallbackVoltar()
                        if (aba.id == estadoAbas.ativaId &&
                            !barraEndereco.isFocused
                        ) {
                            barraEndereco.setText(aba.url)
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
                    // SPA/fragmento viram webNavigation
                    // onHistoryStateUpdated/
                    // onReferenceFragmentUpdated no hospedeiro.
                    hospedeiro?.aoHistoricoAtualizado(
                        aba.id.toInt(), url, isReload,
                    )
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
            pedirDownload(aba, url, agente, disposicao, tipo)
        }
    }

    /**
     * Download de verdade para a pasta Downloads, sempre com a
     * confirmacao dele (clique em download, menu de contexto
     * "Baixar imagem/link"). chrome.downloads nao existe de
     * proposito: a extensao-alvo nao declara a permissao.
     */
    private fun pedirDownload(
        aba: Aba,
        url: String,
        agente: String?,
        disposicao: String?,
        tipo: String?,
    ) {
            if (!Logic.urlPermitida(url)) {
                registrarPagina("Download bloqueado", url)
                if (aba.id == estadoAbas.ativaId) {
                    avisarCurto("Download bloqueado: so http/https publico")
                }
                return
            }
            val nome = Logic.nomeDownloadSeguro(
                URLUtil.guessFileName(url, disposicao, tipo),
            )
            val origem = Logic.urlParaRegistro(url)
            // DNS conferido antes de confirmar/enfileirar, fora da
            // UI thread. Redirect que o DownloadManager seguir
            // depois nao e conferido (dito na confirmacao).
            // Geracao capturada se havia sessao aberta quando o
            // download foi pedido: fechar/vencer a sessao cancela
            // a confirmacao (inclusive a enfileirada) e nada e
            // enfileirado depois. Sem sessao (navegacao manual do
            // Sandro), confirma como sempre, sem geracao.
            val geracaoDownload = if (
                sessao.ativa(SystemClock.elapsedRealtime())
            ) {
                sessao.geracao
            } else {
                null
            }
            val enfileirouDownload = executarNavegacao {
                if (!dnsPublicoComCache(url)) {
                    registrarPagina("Download bloqueado (DNS interno)", url)
                    if (aba.id == estadoAbas.ativaId) {
                        avisarCurto("Download bloqueado: destino interno")
                    }
                    return@executarNavegacao
                }
                threadConfirmacao(
                    "Baixar o arquivo \"$nome\"\n\nOrigem: $origem\n\n" +
                        "O Android baixa pelo DownloadManager; se ele " +
                        "seguir um redirect, esse salto nao e conferido." +
                        "\n\nBaixar?",
                    geracaoDownload,
                ) { resultado ->
                    // Registro honesto: fila cheia, prazo e sessao
                    // encerrada nao sao "negado" pelo Sandro.
                    when (resultado) {
                        Logic.ResultadoConfirmacao.APROVADO -> {
                            if (geracaoDownload == null ||
                                sessaoOk(geracaoDownload)
                            ) {
                                // Aprovado so registra depois de
                                // enfileirar de verdade: baixar
                                // falhando nao vira "aprovado".
                                if (baixar(url, nome, agente)) {
                                    registrar(
                                        "Download de $origem aprovado e enfileirado"
                                    )
                                } else {
                                    registrar(
                                        "Download de $origem aprovado, " +
                                            "mas falhou ao enfileirar"
                                    )
                                }
                            } else {
                                registrar(
                                    "Download de $origem cancelado: " +
                                        "sessao encerrada antes de baixar"
                                )
                            }
                        }
                        Logic.ResultadoConfirmacao.NEGADO ->
                            registrar("Download de $origem negado na tela")
                        Logic.ResultadoConfirmacao.FILA_CHEIA ->
                            registrar(
                                "Download de $origem nao confirmado: " +
                                    "fila de confirmacao cheia"
                            )
                        Logic.ResultadoConfirmacao.PRAZO_ESGOTADO ->
                            registrar(
                                "Download de $origem nao confirmado: " +
                                    "sem resposta dentro do prazo"
                            )
                        Logic.ResultadoConfirmacao.SESSAO_ENCERRADA ->
                            registrar(
                                "Download de $origem cancelado: " +
                                    "sessao encerrada"
                            )
                    }
                }
            }
            if (!enfileirouDownload) {
                registrarPagina(
                    "Download recusado (fila de validacao cheia)", url,
                )
                if (aba.id == estadoAbas.ativaId) {
                    avisarCurto("Download recusado: muitos pedidos de uma vez")
                }
            }

    }

    private fun recriarWebView(aba: Aba) {
        // Navegacao segurada da pagina morta nao carrega no
        // WebView novo.
        aba.geracaoNavegacao.invalidar()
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
        try {
            aba.view = novoWebView()
            configurarWebView(aba)
        } catch (e: LinkageError) {
            anotarFalhaArranque(Logic.EtapaArranque.WEBVIEW, e)
            try { aba.view.destroy() } catch (e2: Exception) { }
            abas.remove(aba)
            estadoAbas.remover(aba.id)
            if (eraAtiva) {
                val proxima = abas.firstOrNull {
                    it.id == estadoAbas.ativaId
                }
                if (proxima != null) {
                    mostrarAba(proxima)
                } else {
                    mostrarPlaceholderArranque(modoSeguro = false)
                }
            }
            atualizarContadorAbas()
            atualizarCallbackVoltar()
            return
        } catch (e: Exception) {
            // Renderer morreu e o substituto nao nasce
            // (provedor quebrado): recuperacao na tela em
            // vez de fechar o app (0.8.2).
            anotarFalhaArranque(Logic.EtapaArranque.WEBVIEW, e)
            try { aba.view.destroy() } catch (e2: Exception) { }
            abas.remove(aba)
            estadoAbas.remover(aba.id)
            if (eraAtiva) {
                val proxima = abas.firstOrNull {
                    it.id == estadoAbas.ativaId
                }
                if (proxima != null) {
                    mostrarAba(proxima)
                } else {
                    mostrarPlaceholderArranque(modoSeguro = false)
                }
            }
            atualizarContadorAbas()
            atualizarCallbackVoltar()
            return
        }
        if (abaTelaCheia === aba) sairTelaCheia(avisarWebView = true)
        if (eraAtiva) {
            // mostrarAba desfaz placeholder/flag se havia.
            mostrarAba(aba)
            limparMapa()
            barraEndereco.setText("")
            esconderCarregando()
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
            background = fundoToque(24)
            reacaoAoToque(this)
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
        // WebView que nao nasce (provedor quebrado, 0.8.2)
        // nao fecha o app: desfaz o id e devolve null; quem
        // chamou mostra a recuperacao ou avisa.
        var parcial: WebView? = null
        val aba = try {
            val view = novoWebView()
            parcial = view
            Aba(id, view).also { configurarWebView(it) }
        } catch (e: Exception) {
            anotarFalhaArranque(Logic.EtapaArranque.WEBVIEW, e)
            try { parcial?.destroy() } catch (e2: Exception) { }
            estadoAbas.remover(id)
            if (anterior > 0) estadoAbas.ativar(anterior)
            return null
        } catch (e: LinkageError) {
            anotarFalhaArranque(Logic.EtapaArranque.WEBVIEW, e)
            try { parcial?.destroy() } catch (e2: Exception) { }
            estadoAbas.remover(id)
            if (anterior > 0) estadoAbas.ativar(anterior)
            return null
        }
        abas.add(aba)
        try {
            hospedeiro?.aoCriarAbaManual(aba.id.toInt(), "about:blank")
        } catch (e: Exception) {
            registrar("Extensoes: aviso de aba nova falhou")
        }
        if (ativar || anterior <= 0) {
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
        // Aba de verdade na tela aposenta a recuperacao
        // (0.8.2): placeholder sai e a pagina volta a valer.
        placeholderArranque?.let {
            recipienteWebView.removeView(it)
            placeholderArranque = null
        }
        webViewIndisponivel = false
        if (falhaArranqueAtual?.etapa ==
            Logic.EtapaArranque.WEBVIEW
        ) {
            falhaArranqueAtual = null
        }
        atualizarContadorAbas()
        if (vistaTelaCheia != null && abaTelaCheia !== aba) {
            sairTelaCheia(avisarWebView = true)
        }
        if (::webView.isInitialized && webView !== aba.view) {
            recipienteWebView.removeView(webView)
            webView.onPause()
        }
        estadoAbas.ativar(aba.id)
        try {
            hospedeiro?.aoAtivarAba(aba.id.toInt())
        } catch (e: Exception) {
            registrar("Extensoes: aviso de aba ativa falhou")
        }
        webView = aba.view
        if (aba.view.parent == null) recipienteWebView.addView(aba.view)
        trazerSobreposicoesParaFrente()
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
        if (aba.carregando && aba.url != "about:blank") {
            mostrarCarregandoPagina(
                Logic.hostDaUrl(aba.url), comEsqueleto = false,
                percentualInicial = aba.percentual,
            )
        } else {
            esconderCarregando()
        }
        atualizarContadorAbas()
        atualizarCallbackVoltar()
    }

    private fun fecharAba(aba: Aba) {
        if (aba.url.isNotBlank() && aba.url != "about:blank") {
            abasFechadas.addLast(aba.url)
            while (abasFechadas.size > 10) abasFechadas.removeFirst()
        }
        hospedeiro?.aoFecharAba(aba.id.toInt())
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
            var parcialFechar: WebView? = null
            val nova = try {
                val view = novoWebView()
                parcialFechar = view
                Aba(ativaDepois, view).also {
                    configurarWebView(it)
                }
            } catch (e: Exception) {
                anotarFalhaArranque(Logic.EtapaArranque.WEBVIEW, e)
                try { parcialFechar?.destroy() } catch (e2: Exception) { }
                estadoAbas.remover(ativaDepois)
                null
            } catch (e: LinkageError) {
                anotarFalhaArranque(Logic.EtapaArranque.WEBVIEW, e)
                try { parcialFechar?.destroy() } catch (e2: Exception) { }
                estadoAbas.remover(ativaDepois)
                null
            }
            if (nova == null) {
                mostrarPlaceholderArranque(modoSeguro = false)
                atualizarContadorAbas()
                atualizarCallbackVoltar()
                return
            }
            abas.add(nova)
            mostrarAba(nova)
            nova.view.loadUrl("about:blank")
        } else if (eraAtiva) {
            mostrarAba(abas.first { it.id == ativaDepois })
        } else {
            atualizarContadorAbas()
            atualizarCallbackVoltar()
        }
    }

    // --------------------------------- comportamento tipo PC
    //
    // Incremento 3: teclado fisico com atalhos de navegador
    // (Ctrl+T/W/L/R, Ctrl+Tab, Ctrl+1..9, Ctrl+Shift+T, zoom,
    // Alt+setas, F5, Esc), mouse fisico (hover com tooltip de
    // title, clique direito abre menu de contexto da pagina +
    // itens das extensoes, clique do meio abre link em aba
    // atras, botoes voltar/avancar, roda rolando suave pelo
    // proprio WebView). A traducao pura esta em
    // Extensoes.MouseFisico/TecladoFisico (testada); aqui so o
    // gesto de verdade. Ferramentas manuais continuam so do
    // toque dele: nada disto e alcancavel remotamente.

    override fun dispatchKeyEvent(evento: KeyEvent): Boolean {
        if (evento.action == KeyEvent.ACTION_DOWN &&
            !webViewIndisponivel && abas.isNotEmpty() &&
            ::webView.isInitialized && dialogosAbertos.none {
                it.isShowing
            }
        ) {
            val acao = Extensoes.TecladoFisico.acao(
                evento.keyCode, evento.metaState,
                evento.unicodeChar,
            )
            val repetida = evento.repeatCount > 0 && acao in setOf(
                "nova_aba", "fechar_aba", "reabrir_aba",
            )
            if (acao != null && !repetida &&
                executarAtalhoPc(acao)
            ) {
                return true
            }
        }
        return super.dispatchKeyEvent(evento)
    }

    /** True se o atalho foi executado (tecla consumida). */
    private fun executarAtalhoPc(acao: String): Boolean {
        when (acao) {
            "nova_aba" -> {
                val nova = criarAba(ativar = true)
                if (nova == null) {
                    avisarNovaAbaFalhou()
                } else {
                    nova.view.loadUrl("about:blank")
                    barraEndereco.requestFocus()
                    barraEndereco.selectAll()
                }
            }
            "fechar_aba" -> fecharAba(abaAtiva)
            "reabrir_aba" -> {
                val url = abasFechadas.removeLastOrNull()
                    ?: return false
                val nova = criarAba(ativar = true) ?: run {
                    abasFechadas.addLast(url)
                    avisarNovaAbaFalhou()
                    return true
                }
                carregarComDnsValidado(url, rapido = false, aba = nova)
            }
            "recarregar" -> recarregarManual()
            "foco_endereco" -> {
                barraEndereco.requestFocus()
                barraEndereco.selectAll()
            }
            "proxima_aba", "aba_anterior" -> {
                if (abas.size < 2) return false
                val atual = abas.indexOfFirst {
                    it.id == estadoAbas.ativaId
                }
                val passo = if (acao == "proxima_aba") 1 else -1
                val destino = abas[
                    (atual + passo + abas.size) % abas.size
                ]
                mostrarAba(destino)
            }
            "voltar" -> voltarManual()
            "avancar" -> avancarManual()
            "zoom_mais" -> webView.zoomIn()
            "zoom_menos" -> webView.zoomOut()
            "zoom_padrao" -> {
                // Volta a escala inicial da pagina.
                webView.setInitialScale(0)
                webView.reload()
            }
            "cancelar" -> {
                when {
                    barraEndereco.isFocused ->
                        barraEndereco.clearFocus()
                    carregando -> webView.stopLoading()
                    else -> return false
                }
            }
            else -> {
                if (acao.startsWith("aba_")) {
                    val n = acao.removePrefix("aba_")
                        .toIntOrNull() ?: return false
                    // Ctrl+9 = ultima aba, como no Chrome.
                    val indice = if (n == 9) {
                        abas.size - 1
                    } else {
                        n - 1
                    }
                    val destino = abas.getOrNull(indice)
                        ?: return false
                    mostrarAba(destino)
                } else {
                    return false
                }
            }
        }
        return true
    }

    /**
     * Mouse fisico na pagina: hover (tooltip), clique direito
     * (menu), meio (link em aba atras), voltar/avancar. Roda
     * e hover de :hover sao do proprio WebView (retorna false
     * e ele rola/pinta como num PC).
     */
    private fun configurarMousePc(aba: Aba) {
        val view = aba.view
        view.setOnGenericMotionListener { _, evento ->
            val gesto = Extensoes.MouseFisico.gesto(
                evento.action, evento.actionButton,
            )
            when (gesto) {
                Extensoes.MouseFisico.Gesto.HOVER -> {
                    agendarTooltipHover(aba, evento.x, evento.y)
                    false
                }
                Extensoes.MouseFisico.Gesto.MENU_CONTEXTO -> {
                    esconderTooltipHover()
                    mostrarMenuContextoPagina(
                        aba, evento.x, evento.y,
                    )
                    true
                }
                Extensoes.MouseFisico.Gesto.CLIQUE_MEIO -> {
                    abrirLinkEmAbaAtras(aba, evento.x, evento.y)
                    true
                }
                Extensoes.MouseFisico.Gesto.VOLTAR -> {
                    voltarManual()
                    true
                }
                Extensoes.MouseFisico.Gesto.AVANCAR -> {
                    avancarManual()
                    true
                }
                else -> {
                    esconderTooltipHover()
                    false
                }
            }
        }
        // Toque longo: link/imagem abre o menu (como o Chrome
        // no Android); texto continua selecionando nativo.
        view.setOnLongClickListener {
            val resultado = view.hitTestResult
            when (resultado.type) {
                WebView.HitTestResult.SRC_ANCHOR_TYPE,
                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE,
                WebView.HitTestResult.IMAGE_TYPE -> {
                    mostrarMenuContextoPagina(
                        aba, hoverX, hoverY,
                    )
                    true
                }
                else -> false
            }
        }
    }

    private fun agendarTooltipHover(aba: Aba, x: Float, y: Float) {
        hoverX = x
        hoverY = y
        hoverPendente?.let { relogio.removeCallbacks(it) }
        val tarefa = Runnable {
            if (aba.id != estadoAbas.ativaId) return@Runnable
            val view = aba.view
            if (view.width <= 0 || view.height <= 0) {
                return@Runnable
            }
            // Fracao da tela: o JS converte para CSS px, sem
            // depender de densidade/zoom da pagina.
            val fx = x / view.width
            val fy = y / view.height
            view.evaluateJavascript(
                "(function(){var el=document.elementFromPoint(" +
                    "innerWidth*$fx,innerHeight*$fy);" +
                    "var dono=el&&el.closest?el.closest('[title]')" +
                    ":null;return dono?dono.title:'';})()",
            ) { bruto ->
                val titulo = Extensoes.MouseFisico.tituloTooltip(
                    decodificarTextoJs(bruto),
                )
                if (titulo != null &&
                    aba.id == estadoAbas.ativaId
                ) {
                    mostrarTooltipHover(titulo, x, y)
                } else {
                    esconderTooltipHover()
                }
            }
        }
        hoverPendente = tarefa
        relogio.postDelayed(tarefa, 600)
    }

    private fun mostrarTooltipHover(
        titulo: String,
        x: Float,
        y: Float,
    ) {
        val tooltip = tooltipHover ?: TextView(this).apply {
            textSize = 13f
            setTextColor(corTexto)
            background = fundoArredondado(corSuperficie, 8, corBorda)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            )
            tooltipHover = this
        }
        tooltip.text = titulo
        if (tooltip.parent == null) {
            recipienteWebView.addView(tooltip)
        }
        tooltip.translationX = x + dp(14)
        tooltip.translationY = y + dp(18)
        tooltip.visibility = View.VISIBLE
        tooltip.bringToFront()
    }

    private fun esconderTooltipHover() {
        hoverPendente?.let { relogio.removeCallbacks(it) }
        hoverPendente = null
        tooltipHover?.visibility = View.GONE
    }

    /** Clique do meio: link sob o cursor abre em aba atras. */
    private fun abrirLinkEmAbaAtras(aba: Aba, x: Float, y: Float) {
        // requestFocusNodeHref usa o ultimo toque/hover e
        // responde pelo Handler da mensagem.
        val tratador = Handler(Looper.getMainLooper()) { mensagem ->
            val href = mensagem.data?.getString("url")
            if (!href.isNullOrBlank() && Logic.urlPermitida(href)) {
                val nova = criarAba(ativar = false)
                if (nova == null) {
                    avisarNovaAbaFalhou()
                } else {
                    carregarComDnsValidado(
                        href, rapido = false, aba = nova,
                    )
                    avisarCurto("Link aberto em aba atras")
                }
            }
            true
        }
        aba.view.requestFocusNodeHref(tratador.obtainMessage())
    }

    /**
     * Menu de contexto da pagina (clique direito/toque longo):
     * itens nativos (link/imagem/selecao) + itens das
     * extensoes (contextMenus), que disparam onClicked de
     * verdade ao tocar.
     */
    private fun mostrarMenuContextoPagina(
        aba: Aba,
        x: Float,
        y: Float,
    ) {
        if (aba.id != estadoAbas.ativaId || encerrada) return
        val resultado = aba.view.hitTestResult
        val extra = resultado.extra
        val urlLink = when (resultado.type) {
            WebView.HitTestResult.SRC_ANCHOR_TYPE,
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> extra
            else -> null
        }
        val urlImagem = when (resultado.type) {
            WebView.HitTestResult.IMAGE_TYPE,
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE ->
                // No anchor+imagem o extra e o link; a imagem
                // vem pelo JS abaixo quando der.
                if (resultado.type ==
                    WebView.HitTestResult.IMAGE_TYPE
                ) {
                    extra
                } else {
                    null
                }
            else -> null
        }
        val editavel = resultado.type ==
            WebView.HitTestResult.EDIT_TEXT_TYPE
        // Selecao atual (para itens de selection e copiar).
        aba.view.evaluateJavascript(
            "String(window.getSelection?window.getSelection():'')",
        ) { bruto ->
            val selecao = decodificarTextoJs(bruto)
                ?.takeIf { it.isNotBlank() }
            montarMenuContextoPagina(
                aba, urlLink, urlImagem, selecao, editavel,
            )
        }
    }

    private fun montarMenuContextoPagina(
        aba: Aba,
        urlLink: String?,
        urlImagem: String?,
        selecao: String?,
        editavel: Boolean,
    ) {
        if (encerrada || isFinishing) return
        val contexto = Extensoes.MenusContexto.ContextoClique(
            urlPagina = aba.url,
            urlLink = urlLink,
            urlMidia = urlImagem,
            tipoMidia = if (urlImagem != null) "image" else null,
            textoSelecao = selecao,
            editavel = editavel,
            idAba = aba.id.toInt(),
        )
        val itensExtensao = hospedeiro
            ?.menusParaPagina(contexto) ?: emptyList()
        val dialogo = Dialog(this)
        dialogo.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val folha = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = fundoArredondado(corSuperficie, 24, corBorda)
            setPadding(dp(20), dp(18), dp(20), dp(14))
        }
        folha.addView(
            textoEstilo(
                Logic.hostDaUrl(aba.url) ?: "Pagina",
                16f, corTexto, negrito = true,
            )
        )
        fun itemMenu(
            rotulo: String,
            indentado: Boolean = false,
            acao: () -> Unit,
        ) {
            folha.addView(Button(this).apply {
                text = rotulo
                isAllCaps = false
                textSize = 15f
                minHeight = dp(48)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding(
                    if (indentado) dp(36) else dp(12),
                    dp(8), dp(12), dp(8),
                )
                background = fundoToque(14)
                setTextColor(corTexto)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
                setOnClickListener {
                    dialogo.dismiss()
                    acao()
                }
            })
        }
        if (urlLink != null && Logic.urlPermitida(urlLink)) {
            itemMenu("Abrir link em nova aba") {
                val nova = criarAba(ativar = true)
                if (nova == null) {
                    avisarNovaAbaFalhou()
                } else {
                    carregarComDnsValidado(
                        urlLink, rapido = false, aba = nova,
                    )
                }
            }
            itemMenu("Copiar link") {
                copiarTexto("link", urlLink)
            }
        }
        if (urlImagem != null && Logic.urlPermitida(urlImagem)) {
            itemMenu("Baixar imagem") {
                pedirDownload(
                    aba, urlImagem, aba.view.settings.userAgentString,
                    null, null,
                )
            }
            itemMenu("Copiar endereco da imagem") {
                copiarTexto("imagem", urlImagem)
            }
        }
        if (!selecao.isNullOrBlank()) {
            itemMenu("Copiar texto selecionado") {
                copiarTexto("texto", selecao)
            }
        }
        itemMenu("Copiar endereco da pagina") {
            copiarTexto("endereco", aba.url)
        }
        itemMenu("Recarregar") { recarregarManual() }
        if (itensExtensao.isNotEmpty()) {
            folha.addView(
                textoEstilo("Extensoes", 13f, corSuave)
                    .apply { setPadding(0, dp(12), 0, dp(4)) }
            )
            var extensaoAnterior: String? = null
            for (item in itensExtensao) {
                if (item.extensaoId != extensaoAnterior) {
                    extensaoAnterior = item.extensaoId
                    folha.addView(
                        textoEstilo(
                            item.nomeExtensao, 13f, corSuave,
                            negrito = true,
                        ).apply {
                            setPadding(0, dp(8), 0, dp(2))
                        }
                    )
                }
                val separador = item.item["type"] == "separator"
                if (separador) {
                    folha.addView(View(this).apply {
                        setBackgroundColor(corBorda)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            dp(1),
                        ).apply {
                            topMargin = dp(6)
                            bottomMargin = dp(6)
                        }
                    })
                } else {
                    val marcado = item.item["checked"] == true
                    val rotulo = (if (marcado) "✓ " else "") +
                        item.titulo
                    itemMenu(
                        rotulo,
                        indentado = item.profundidade > 0,
                    ) {
                        hospedeiro?.cliqueMenuContexto(
                            item, contexto,
                        )
                    }
                }
            }
        }
        aplicarInsetsInferiores(folha, dp(14))
        dialogo.setContentView(
            ScrollView(this).apply { addView(folha) }
        )
        dialogo.window?.apply {
            setBackgroundDrawableResource(
                android.R.color.transparent
            )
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

    /** Resultado de evaluateJavascript (JSON) -> texto puro. */
    private fun decodificarTextoJs(bruto: String?): String? {
        val texto = bruto?.trim() ?: return null
        if (texto == "null" || texto.isEmpty()) return null
        return try {
            org.json.JSONArray("[$texto]").optString(0)
                .takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            texto.removeSurrounding("\"")
        }
    }

    private fun copiarTexto(rotulo: String, texto: String) {
        val prancheta = getSystemService(ClipboardManager::class.java)
        prancheta?.setPrimaryClip(
            ClipData.newPlainText(rotulo, texto)
        )
        avisarCurto("Copiado")
    }

    /** Lista de abas: tocar troca, X fecha, botao abre nova. */
    /** Aviso honesto quando criarAba devolve null. */
    private fun avisarNovaAbaFalhou() {
        if (abas.size >= Logic.MAX_ABAS) {
            avisar("Limite de ${Logic.MAX_ABAS} abas; feche uma antes")
        } else {
            avisar("A pagina nova nao nasceu (WebView); veja a tela")
            if (abas.isEmpty()) {
                mostrarPlaceholderArranque(modoSeguro = false)
            }
        }
    }

    private fun mostrarAbas() {
        if (webViewIndisponivel || modoSeguroArranque) {
            mostrarMenu()
            return
        }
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
                    fundoToque(14)
                }
                if (ativa) foreground = fundoToque(14)
                reacaoAoToque(this)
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
            foreground = fundoToque(24)
            reacaoAoToque(this)
            setTextColor(if (escuro) 0xFF06231C.toInt() else 0xFFFFFFFF.toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)
            ).apply { topMargin = dp(14) }
            setOnClickListener {
                dialogo.dismiss()
                // Interface otimista: aba nova aparece na hora, com
                // esqueleto de pagina em branco, sem esperar nada.
                val nova = criarAba(ativar = true)
                if (nova == null) {
                    if (abas.size >= Logic.MAX_ABAS) {
                        avisar("Limite de ${Logic.MAX_ABAS} abas; feche uma antes")
                    } else {
                        mostrarPlaceholderArranque(modoSeguro = false)
                    }
                } else {
                    nova.view.loadUrl("about:blank")
                    mostrarEsqueleto(null)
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
            if (aba != null && aba.carregando) {
                aba.percentual = novoProgresso.coerceIn(0, 100)
            }
            if (aba != null && aba.id == estadoAbas.ativaId && aba.carregando) {
                percentualCarregamento = novoProgresso.coerceIn(0, 100)
                etapaEspera = null
                runOnUiThread {
                    if (::progresso.isInitialized) {
                        progresso.isIndeterminate = false
                        progresso.progress = percentualCarregamento
                        progresso.visibility =
                            if (percentualCarregamento >= 100) View.GONE
                            else View.VISIBLE
                    }
                    // Pagina comecou a pintar: esqueleto sai da frente.
                    if (percentualCarregamento >= 30) esconderEsqueleto()
                    if (chipCarregando?.visibility == View.VISIBLE) {
                        atualizarTextoChip()
                    }
                }
            }
        }

        override fun onReceivedTitle(view: WebView?, titulo: String?) {
            // Marcador temporario do attach CDP nao e titulo.
            if (titulo?.startsWith("ginga-cdp-") == true) return
            if (aba != null) aba.titulo = titulo.orEmpty().take(300)
            if (aba != null && aba.id == estadoAbas.ativaId) {
                tituloAtual = titulo.orEmpty().take(300)
            }
            if (aba != null) {
                hospedeiro?.aoTituloMudou(
                    aba.id.toInt(), titulo.orEmpty().take(300),
                )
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
            // Recusa registrada (agregada por host) e aviso com teto
            // de toast so na aba visivel: pagina que tenta abrir
            // janela em loop nao vira metralhadora de toast nem some
            // sem deixar rastro no registro.
            if (aba == null || !isUserGesture ||
                aba.id != estadoAbas.ativaId
            ) {
                registrarPagina(
                    "Janela nova recusada (sem gesto ou aba atras)",
                    aba?.url ?: view?.url,
                )
                if (aba != null && aba.id == estadoAbas.ativaId) {
                    avisarCurto("Janela nova recusada: sem toque seu")
                }
                return false
            }
            val transporte = resultMsg?.obj as? WebView.WebViewTransport
                ?: run {
                    registrarPagina("Janela nova recusada", aba.url)
                    return false
                }
            val nova = criarAba(ativar = true) ?: run {
                registrarPagina("Janela nova recusada (limite de abas)", aba.url)
                avisarNovaAbaFalhou()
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

        override fun onJsBeforeUnload(
            view: WebView?,
            url: String?,
            mensagem: String?,
            resultado: JsResult?,
        ): Boolean {
            // Sem isto, o WebView mostra o dialogo do sistema
            // ("sair da pagina?"), que nao entra em
            // dialogosAbertos: o toque remoto nao recusaria e
            // tocaria as cegas atras dele. Agora e dialogo do
            // app, rastreado (tocar recusa com dialogo_aberto) e
            // voltar = ficar. Aba atras/modo rapido: fica, sem
            // dialogo orfao.
            registrarPagina("Pagina pediu confirmacao para sair", url)
            if (aba == null || aba.id != estadoAbas.ativaId ||
                encerrada || isFinishing || isDestroyed
            ) {
                resultado?.cancel()
                return true
            }
            val dialogo = dialogoPadrao(
                titulo = "Sair da pagina?",
                mensagem = "A pagina pediu confirmacao para sair" +
                    (mensagem?.take(200)?.takeIf { it.isNotBlank() }
                        ?.let { ": $it" } ?: "."),
                botoes = listOf(
                    Triple("Ficar", false) { resultado?.cancel() },
                    Triple("Sair", true) { resultado?.confirm() },
                ),
                aoCancelar = { resultado?.cancel() },
            )
            mostrarDialogo(dialogo)
            if (!dialogo.isShowing) resultado?.cancel()
            return true
        }

        override fun onShowFileChooser(
            view: WebView?,
            caminho: ValueCallback<Array<Uri>>?,
            parametros: FileChooserParams?,
        ): Boolean {
            // Upload esta fora do prototipo. Registrado (agregado
            // por host) e aviso com teto de toast, so na aba
            // visivel: pagina que dispara o seletor em loop nao
            // metralha toast, e a recusa nao some sem rastro.
            caminho?.onReceiveValue(null)
            registrarPagina(
                "Upload de arquivo recusado (nao suportado)",
                aba?.url ?: view?.url,
            )
            if (aba != null && aba.id == estadoAbas.ativaId) {
                avisarCurto("Upload de arquivo ainda nao e suportado")
            }
            return true
        }
    }

    /** Enfileira no DownloadManager; false = nao enfileirou. */
    private fun baixar(url: String, nome: String, agente: String?): Boolean {
        return try {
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
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun abrirEndereco(entrada: String) {
        if (webViewIndisponivel || abas.isEmpty()) {
            avisar(
                if (!arranqueConcluido && !modoSeguroArranque) {
                    "A pagina ainda esta abrindo; " +
                        "tente de novo em instantes"
                } else {
                    "Pagina indisponivel nesta abertura; " +
                        "use Tentar abrir normal na tela"
                },
            )
            return
        }
        val url = Logic.normalizarEndereco(entrada)
        if (url != "about:blank" && !Logic.urlPermitida(url)) {
            // Tentativa bloqueada antes de carregar: a segurada
            // antiga da aba nao carrega depois.
            invalidarSeguradaAtiva()
            avisarCurto("Endereco bloqueado: so http/https publico")
            registrarPagina("Endereco bloqueado", url)
            return
        }
        // Reacao na hora: chip com a etapa real. Host em cache
        // positivo nao consulta DNS: etapa e "Abrindo", nao
        // "Procurando". A barra so muda quando a pagina comeca
        // (bloqueio nao deixa endereco falso sobre a pagina antiga).
        if (url != "about:blank") {
            val host = Logic.hostDaUrl(url)
            mostrarEsperaNavegacao(
                if (hostEmCachePositivo(url)) {
                    "Abrindo ${host ?: "o site"}"
                } else {
                    "Procurando ${host ?: "o site"}"
                },
                host,
            )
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
    private fun abaParaLinkExterno(forcarNovaAba: Boolean = false): Aba? {
        if (abas.isEmpty()) return criarAba(ativar = true)
        val atual = abaAtiva
        if (!forcarNovaAba &&
            (atual.url.isBlank() || atual.url == "about:blank")
        ) return atual
        val nova = criarAba(ativar = true)
        if (nova == null) {
            avisarNovaAbaFalhou()
        }
        return nova
    }

    private fun tratarIntent(
        intent: Intent?,
        forcarNovaAba: Boolean = false,
        drenandoFila: Boolean = false,
    ) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString?.let { url ->
                if (Logic.urlPermitida(url)) {
                    val destino = abaParaLinkExterno(forcarNovaAba)
                    if (destino != null) {
                        intentTratado = true
                        carregarComDnsValidado(url, rapido = false, aba = destino)
                    } else {
                        // Limite de abas: link nao abriu, tentativa
                        // bloqueada invalida a segurada da ativa.
                        if (!drenandoFila) invalidarSeguradaAtiva()
                    }
                } else {
                    if (!drenandoFila) invalidarSeguradaAtiva()
                    registrarPagina("Link externo bloqueado", url)
                    avisarCurto("Link bloqueado: so http/https publico")
                }
            }
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let { texto ->
                // So abre se houver URL http/https no texto; texto
                // comum compartilhado nao vira busca nem navegacao.
                val url = Logic.extrairUrlHttpDoTexto(texto)
                if (url != null) {
                    val destino = abaParaLinkExterno(forcarNovaAba)
                    if (destino != null) {
                        intentTratado = true
                        carregarComDnsValidado(url, rapido = false, aba = destino)
                    } else {
                        if (!drenandoFila) invalidarSeguradaAtiva()
                    }
                } else {
                    if (!drenandoFila) invalidarSeguradaAtiva()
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
            (!webViewIndisponivel && abas.isNotEmpty() &&
                ::webView.isInitialized && webView.canGoBack())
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
                    voltarManual()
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
        } else if (!webViewIndisponivel && abas.isNotEmpty() &&
            ::webView.isInitialized && webView.canGoBack()
        ) {
            voltarManual()
        } else {
            super.onBackPressed()
        }
    }

    override fun onTrimMemory(nivel: Int) {
        super.onTrimMemory(nivel)
        // Pressao de memoria: aba atras ja esta pausada; o WebView
        // rapido (modo 2) e descartavel.
        if (nivel >= TRIM_MEMORY_RUNNING_LOW) {
            // Invalida antes de destruir: segurada do modo 2
            // esperando DNS nao carrega no WebView rapido novo
            // que a proxima leitura criar (a view capturada no
            // carregarComDnsValidado e o segundo cinto).
            geracaoNavegacaoRapida.invalidar()
            webViewRapido?.destroy()
            webViewRapido = null
            carregandoRapido = false
        }
    }

    override fun onPause() {
        super.onPause()
        activityPausada = true
        // Fundo da extensao continua minimizado (servico
        // proprio); o hospedeiro so muda o regime de polling.
        try { hospedeiro?.aoPausarActivity() } catch (e: Exception) { }
        relogio.removeCallbacks(tiqueVelocidade)
        pulsoEsqueleto?.pause()
        giroRecarregar?.pause()
        // Com trabalho delegado vivo, a pagina da aba ativa
        // NAO pausa: sessao de controle aberta (0.3.5) ou
        // extensao com sessao de depuracao anexada e servico
        // de fundo de pe (incremento 4) — a automacao continua
        // com o app em segundo plano, e pausar o renderer no
        // meio quebraria clique/screenshot em silencio. Toque/
        // arrastar continuam recusando fora da tela (gesto as
        // cegas, nao). Sem trabalho delegado, pausa como
        // sempre. Tela desligada ainda pode dormir a CPU (sem
        // wake lock, declarado) e pausar a renderizacao.
        if (::webView.isInitialized &&
            CicloVida.pausarAbaAtivaAoMinimizar(
                sessaoControleAtiva =
                    sessao.ativa(SystemClock.elapsedRealtime()),
                depuracaoComSessao =
                    hospedeiro?.depuracaoComSessao() == true,
                servicoFundoAtivo = ExtensaoService.ativo,
            )
        ) {
            webView.onPause()
        }
    }

    override fun onResume() {
        super.onResume()
        activityPausada = false
        // Reabrir religa fundo parado na notificacao, sobe o
        // servico se faltava e entrega alarme vencido.
        try { hospedeiro?.aoRetomarActivity() } catch (e: Exception) { }
        // Primeiro sinal de acordar: se o prazo venceu com a
        // CPU dormindo e o alarme inexacto ainda nao fechou,
        // fecha agora (servico/notificacao nao ficam alem do
        // prazo com ele olhando para a tela).
        if (servidor.estaRodando() &&
            !sessao.ativa(SystemClock.elapsedRealtime())
        ) {
            fecharSessao("prazo da sessao vencido")
        }
        pulsoEsqueleto?.resume()
        giroRecarregar?.resume()
        if (chipCarregando?.visibility == View.VISIBLE ||
            bannerFerramenta?.visibility == View.VISIBLE ||
            esqueleto?.visibility == View.VISIBLE
        ) {
            agendarTiqueVelocidade()
        }
        if (::webView.isInitialized && !webViewIndisponivel) {
            webView.onResume()
        }
    }

    override fun onDestroy() {
        // Fechamento normal com pagina de pe nao pune a
        // proxima abertura (sessao curta legitima).
        if (arranqueConcluido && !webViewIndisponivel &&
            placeholderArranque == null
        ) {
            confirmarArranqueEstavel()
            zerarContadorArranque()
        }
        encerrada = true
        // Nenhum callback do relogio sobrevive a activity:
        // tique da sessao, descarga de eventos agregados,
        // restaurar midia, dialogo atrasado e atualizar voltar
        // nao rodam (nem seguram a activity) depois do destroy.
        relogio.removeCallbacksAndMessages(null)
        pulsoEsqueleto?.cancel()
        giroRecarregar?.cancel()
        cancelarConfirmacaoPendente()
        try { hospedeiro?.encerrar() } catch (e: Exception) { }
        servidor.parar()
        cancelarAlarmeVencimento()
        pararServicoSessao()
        sessao.fechar()
        executorFerramentas.shutdownNow()
        executorNavegacao.shutdownNow()
        executorConfirmacoes.shutdownNow()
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
     * Interruptor de delegacao da sessao, com a explicacao do
     * que ele libera e do que nao libera. Usado no dialogo de
     * tempo e no menu Controle; quem aplica o valor e quem
     * chama (dialogo: ao confirmar; menu: na hora). Escopo
     * 0.3.5: toque, arrastar e clique sensivel dentro da pagina
     * sem confirmar cada um; enviar formulario, download,
     * digitacao sensivel, permissao de site e ferramentas
     * manuais continuam fora.
     */
    private fun caixaInterruptorToques(
        ligadoInicial: Boolean,
        aoMudar: ((Boolean) -> Unit)? = null,
    ): Pair<LinearLayout, Switch> {
        val interruptorToques = Switch(this).apply {
            text = "Permitir acoes na pagina sem confirmar cada uma"
            minHeight = dp(48)
            textSize = 15f
            setTextColor(corTexto)
            isChecked = ligadoInicial
            if (aoMudar != null) {
                setOnCheckedChangeListener { _, ligado -> aoMudar(ligado) }
            }
        }
        val caixa = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
            addView(interruptorToques)
            addView(textoEstilo(
                "Com ele ligado, o Ginga anda sozinho dentro da " +
                    "pagina nesta sessao: tocar e arrastar (inclusive " +
                    "em janela incorporada que a leitura nao enxerga) " +
                    "e clicar em botao sensivel por nome/id (Obter, " +
                    "Adicionar, Aceito...) sem pedir confirmacao " +
                    "cada vez — a autorizacao e a sessao que voce " +
                    "abriu mais este interruptor. NAO libera: enviar " +
                    "formulario (inclui botao de enviar), baixar " +
                    "arquivo, digitar em campo sensivel (senha, " +
                    "codigo, cartao) nem as ferramentas manuais — " +
                    "isso continua pedindo confirmacao na tela. " +
                    "Camera, microfone e localizacao de site " +
                    "continuam negados direto. Vale so nesta sessao; " +
                    "ao fechar ou vencer, desliga sozinho. Tudo fica " +
                    "no registro. Atencao: com a sessao aberta a " +
                    "pagina continua viva mesmo com o app " +
                    "minimizado/em segundo plano — JavaScript, " +
                    "timers e rede seguem executando, audio/video " +
                    "pode continuar tocando e isso gasta bateria " +
                    "e dados. Fechar ou vencer a sessao pausa a " +
                    "pagina de novo.",
                13f, corSuave,
            ).apply {
                setPadding(0, dp(4), 0, 0)
                setLineSpacing(0f, 1.25f)
            })
        }
        return caixa to interruptorToques
    }

    /** Aplica a escolha do interruptor, com registro da mudanca. */
    private fun aplicarInterruptorToques(querLigado: Boolean) {
        val antes = sessao.toquesIncorporadosPermitidos
        if (!sessao.definirToquesIncorporados(
                querLigado, SystemClock.elapsedRealtime(),
            )
        ) {
            return
        }
        if (antes != querLigado) {
            registrar(
                if (querLigado) {
                    "Sandro ligou a delegacao sem confirmar cada " +
                        "acao na pagina (so nesta sessao)"
                } else {
                    "Sandro desligou a delegacao sem confirmar " +
                        "cada acao na pagina"
                }
            )
        }
        atualizarTextoSessao()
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
        // Interruptor dos toques: sessao nova comeca desligado;
        // trocando o tempo, mostra a escolha atual da sessao.
        val (caixaToques, interruptorToques) = caixaInterruptorToques(
            ligadoInicial = !abrir && sessao.toquesIncorporadosPermitidos,
        )
        val avisoTempo = textoEstilo("", 13f, corSuave).apply {
            setPadding(dp(4), dp(10), 0, 0)
        }
        fun validarTempoNaHora() {
            val estado = Logic.validarTempoSessao(
                campoHoras.text.toString(),
                campoMinutos.text.toString(),
                semPrazo.isChecked,
            )
            avisoTempo.text = estado.mensagem
            avisoTempo.setTextColor(
                if (estado.valido) corDestaque else 0xFFC0392B.toInt(),
            )
            val borda = if (estado.valido) corBorda else 0xFFC0392B.toInt()
            campoHoras.background = fundoArredondado(corFundo, 14, borda)
            campoMinutos.background = fundoArredondado(corFundo, 14, borda)
            campoHoras.isEnabled = !semPrazo.isChecked
            campoMinutos.isEnabled = !semPrazo.isChecked
        }
        aoDigitar(campoHoras) { validarTempoNaHora() }
        aoDigitar(campoMinutos) { validarTempoNaHora() }
        semPrazo.setOnCheckedChangeListener { _, _ -> validarTempoNaHora() }
        val caixa = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(linhaTempo)
            addView(avisoTempo)
            addView(semPrazo)
            addView(caixaToques)
        }
        validarTempoNaHora()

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
                    // Notificacao do servico recebe o prazo novo.
                    iniciarServicoSessao()
                    agendarAlarmeVencimento()
                    atualizarTextoSessao()
                }
                else -> {
                    sessao.definirDuracao(minutos, SystemClock.elapsedRealtime())
                    registrar(
                        "Sandro trocou o tempo da sessao para " +
                            Logic.rotuloDuracao(minutos)
                    )
                    iniciarServicoSessao()
                    agendarAlarmeVencimento()
                    atualizarTextoSessao()
                }
            }
            // Interruptor vale ao confirmar o dialogo. Sessao que
            // venceu com o dialogo aberto nao herda a escolha
            // antiga: sessao nova comeca desligada, e so o dialogo
            // de abertura (escolha explicita para a sessao nova)
            // pode ligar.
            if (sessao.ativa(SystemClock.elapsedRealtime())) {
                aplicarInterruptorToques(
                    interruptorToques.isChecked && (abrir || sessaoViva)
                )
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
            conteudo = ScrollView(this).apply { addView(caixa) },
            botoes = botoes,
            aoCancelar = {
                if (abrir) {
                    ignorarInterruptor = true
                    interruptor.isChecked = false
                    ignorarInterruptor = false
                    textoSessao.text = "desligado"
                }
            },
            podeConfirmar = { rotulo ->
                rotulo == "Cancelar" || rotulo == "Encerrar" ||
                    Logic.validarTempoSessao(
                        campoHoras.text.toString(),
                        campoMinutos.text.toString(),
                        semPrazo.isChecked,
                    ).valido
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
        iniciarServicoSessao()
        agendarAlarmeVencimento()
        atualizarTextoSessao()
        relogio.removeCallbacks(tiqueSessao)
        relogio.postDelayed(tiqueSessao, 1000)
    }

    /**
     * Alarme inexacto de vencimento (M2): o tique de 1 s nao
     * roda com a CPU dormindo (Doze), e servico/notificacao
     * ficavam alem do prazo. setAndAllowWhileIdle acorda o
     * processo no vencimento sem permissao nova, sem exact
     * alarm e sem wake lock. Residual honesto: alarme inexacto
     * pode atrasar minutos em Doze profundo; comando ja recusa
     * por prazo vencido e o onResume/tique fecham no primeiro
     * sinal de acordar. Sem prazo: nenhum alarme. Reagendar
     * substitui o anterior (mesmo PendingIntent); fechar
     * cancela.
     */
    private fun pendingIntentVencimento(): PendingIntent =
        PendingIntent.getBroadcast(
            this, 8771,
            Intent(this, VencimentoReceiver::class.java).apply {
                action = VencimentoReceiver.ACAO_VENCER
            },
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE,
        )

    private fun agendarAlarmeVencimento() {
        VencimentoReceiver.aoVencer = {
            runOnUiThread {
                when {
                    encerrada -> Unit
                    !sessao.ativa(SystemClock.elapsedRealtime()) -> {
                        if (servidor.estaRodando()) {
                            fecharSessao("prazo da sessao vencido")
                        }
                    }
                    // Alarme de prazo antigo (estendeu/trocou no
                    // meio): reagenda para o vencimento atual.
                    else -> agendarAlarmeVencimento()
                }
            }
        }
        val instante = Logic.instanteAlarmeVencimentoMs(
            agoraElapsedMs = SystemClock.elapsedRealtime(),
            restanteMs = sessao.restanteMs(
                SystemClock.elapsedRealtime()
            ),
            semPrazo = sessao.semPrazo,
        )
        try {
            val alarmes = getSystemService(AlarmManager::class.java)
            if (instante == null) {
                alarmes.cancel(pendingIntentVencimento())
            } else {
                alarmes.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    instante,
                    pendingIntentVencimento(),
                )
            }
        } catch (e: Exception) {
            // Sem alarme, vale o tique/onResume; nao fecha a
            // sessao por isto, mas fica registrado.
            registrar(
                "Alarme de vencimento nao agendou; sessao fecha " +
                    "pelo tique ao acordar"
            )
        }
    }

    private fun cancelarAlarmeVencimento() {
        VencimentoReceiver.aoVencer = null
        try {
            getSystemService(AlarmManager::class.java)
                .cancel(pendingIntentVencimento())
        } catch (e: Exception) {
            // ja cancelado / processo encerrando
        }
    }

    /**
     * Sobe (ou atualiza) o servico em primeiro plano da sessao:
     * processo vivo com o app em segundo plano, notificacao
     * visivel com tempo restante e botao Encerrar. Chamado ao
     * abrir e ao trocar/estender o tempo (a notificacao recebe
     * o prazo novo). Falha ao subir nao fecha a sessao: registra
     * e o checklist/status mostram servico_ativo=false — sem o
     * servico, o Android pode suspender o app em segundo plano,
     * como antes da 0.3.5. So o toque dele chega aqui (abrir/
     * trocar tempo sao da tela), entao o start acontece com o
     * app em primeiro plano, como o Android 12+ exige.
     */
    private fun iniciarServicoSessao() {
        SessaoService.aoEncerrar = {
            runOnUiThread {
                fecharSessao("encerrada pelo botao da notificacao")
            }
        }
        try {
            startForegroundService(
                SessaoService.intent(
                    this,
                    semPrazo = sessao.semPrazo,
                    restanteMs = sessao.restanteMs(
                        SystemClock.elapsedRealtime()
                    ),
                )
            )
        } catch (e: Exception) {
            registrar(
                "Servico da sessao nao subiu; sessao segue sem ele " +
                    "(app em segundo plano pode ser suspenso)"
            )
            avisarCurto("Servico da sessao nao subiu; veja o checklist no menu")
        }
    }

    /** Para o servico da sessao e desregistra o Encerrar. */
    private fun pararServicoSessao() {
        SessaoService.aoEncerrar = null
        try {
            stopService(SessaoService.intent(this, false, -1L))
        } catch (e: Exception) {
            // ja parado / processo encerrando
        }
    }

    private fun fecharSessao(motivo: String) {
        if (sessao.ativa(SystemClock.elapsedRealtime()) || servidor.estaRodando()) {
            registrar("Sessao de controle fechada: $motivo")
        }
        sessao.fechar() // geracao nova: lote/dialogo antigos morrem
        cancelarConfirmacaoPendente()
        servidor.parar()
        cancelarAlarmeVencimento()
        pararServicoSessao()
        // Navegacao segurada do modo 2 esperando DNS nao carrega
        // orfa depois da sessao fechada (limpar tambem invalida).
        geracaoNavegacaoRapida.invalidar()
        limparWebViewRapido()
        relogio.removeCallbacks(tiqueSessao)
        runOnUiThread {
            if (interruptor.isChecked) {
                ignorarInterruptor = true
                interruptor.isChecked = false
                ignorarInterruptor = false
            }
            textoSessao.text = "desligado"
            // Sessao fechada com o app em segundo plano: a pagina
            // volta a pausar como qualquer app fora da tela,
            // salvo se a extensao ainda tiver sessao de
            // depuracao viva com o servico de fundo de pe.
            if (activityPausada && ::webView.isInitialized &&
                CicloVida.pausarAbaAtivaAoMinimizar(
                    sessaoControleAtiva = false,
                    depuracaoComSessao =
                        hospedeiro?.depuracaoComSessao() == true,
                    servicoFundoAtivo = ExtensaoService.ativo,
                )
            ) {
                webView.onPause()
            }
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
        // Invalida ja, de qualquer thread e mesmo sem WebView
        // rapido criado: navegacao segurada esperando DNS (link/
        // redirect do modo 2) nao carrega depois da limpeza.
        geracaoNavegacaoRapida.invalidar()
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
        Logic.formatarRestanteSegundos(segundos)

    private fun atualizarTextoSessao() {
        if (!::textoSessao.isInitialized) return
        val toques = if (sessao.toquesIncorporadosPermitidos) {
            " · delegacao sem confirmar ligada"
        } else {
            ""
        }
        textoSessao.text = if (sessao.semPrazo) {
            "ligado — sem prazo, ate desligar (porta ${ControlServer.PORTA})$toques"
        } else {
            val restante = sessao.restanteMs(SystemClock.elapsedRealtime()) / 1000
            "ligado — restam ${formatarRestante(restante)} " +
                "(porta ${ControlServer.PORTA})$toques"
        }
    }

    // ------------------------------------- ferramentas do Sandro
    //

    // ------------------------------------------------ extensoes
    //
    // Hospedeiro MV3 (incremento 1). Alvo unico: a extensao
    // oficial do Muse funcionando 100% (permissoes publicas:
    // debugger, scripting, tabs, tabGroups, webNavigation,
    // sidePanel, nativeMessaging, declarativeNetRequest,
    // storage, alarms, contextMenus). Ferramentas manuais e
    // scraping continuam so do toque dele: extensao nao tem
    // caminho para a interface nativa.

    private fun iniciarHospedeiroExtensoes() {
        val hospedeiro = HospedeiroExtensoes(
            this,
            object : HospedeiroExtensoes.Retorno {
                override fun abasReais(): List<Extensoes.AbaInfo> =
                    abas.mapIndexed { indice, aba ->
                        Extensoes.AbaInfo(
                            id = aba.id.toInt(),
                            url = aba.url,
                            titulo = aba.titulo,
                            ativa = aba.id == estadoAbas.ativaId,
                            indice = indice,
                            carregando = aba.carregando,
                        )
                    }

                override fun criarAbaReal(
                    url: String,
                    ativar: Boolean,
                ): Int? {
                    // Recuperacao na tela: extensao nao cria
                    // pagina nem remove a recuperacao sem ele
                    // tocar em tentar.
                    if (webViewIndisponivel) return null
                    // Aba nova (link externo do painel, login)
                    // precisa aparecer: painel em tela cheia
                    // fecha, ele reabre depois com o estado
                    // guardado pela extensao.
                    if (ativar && paineisAbertos.values
                            .any { it.isNotEmpty() }
                    ) {
                        runOnUiThread {
                            paineisAbertos.values.flatten()
                                .forEach { it.dismiss() }
                        }
                    }
                    // Origem falsa so por host exato de pagina
                    // de extensao; contains() deixava passar
                    // https://127.0.0.1/.extensao.ginga.local/
                    // (auditoria 5).
                    val paginaExtensao =
                        Extensoes.ehUrlPaginaExtensao(url)
                    if (!paginaExtensao &&
                        !urlPermitidaExtensao(url)
                    ) {
                        return null
                    }
                    val aba = criarAba(ativar) ?: return null
                    // Pagina de extensao: quem carrega e o
                    // hospedeiro, depois de registrar o
                    // contexto com token nesta WebView.
                    if (!paginaExtensao) aba.view.loadUrl(url)
                    return aba.id.toInt()
                }

                override fun fecharAbasReais(ids: List<Int>) {
                    for (id in ids) {
                        abas.firstOrNull { it.id.toInt() == id }
                            ?.let { fecharAba(it) }
                    }
                }

                override fun ativarAbaReal(id: Int) {
                    if (webViewIndisponivel) return
                    abas.firstOrNull { it.id.toInt() == id }
                        ?.let { mostrarAba(it) }
                }

                override fun navegarAbaReal(id: Int, url: String) {
                    if (webViewIndisponivel) return
                    if (!Extensoes.ehUrlPaginaExtensao(url) &&
                        !urlPermitidaExtensao(url)
                    ) {
                        return
                    }
                    abas.firstOrNull { it.id.toInt() == id }
                        ?.view?.loadUrl(url)
                }

                override fun urlPermitidaParaExtensao(
                    url: String,
                ): Boolean = urlPermitidaExtensao(url)

                override fun moverAbasReais(
                    ids: List<Int>,
                    indice: Int,
                ): Boolean {
                    val movidas = ids.mapNotNull { id ->
                        abas.firstOrNull { it.id.toInt() == id }
                    }
                    if (movidas.isEmpty()) return false
                    abas.removeAll(movidas.toSet())
                    val destino = if (indice < 0) {
                        abas.size
                    } else {
                        indice.coerceIn(0, abas.size)
                    }
                    abas.addAll(destino, movidas)
                    estadoAbas.reordenar(abas.map { it.id })
                    atualizarContadorAbas()
                    return true
                }

                override fun recarregarAbaReal(id: Int) {
                    abas.firstOrNull { it.id.toInt() == id }
                        ?.view?.reload()
                }

                override fun voltarAbaReal(id: Int) {
                    abas.firstOrNull { it.id.toInt() == id }
                        ?.view?.let { if (it.canGoBack()) it.goBack() }
                }

                override fun avancarAbaReal(id: Int) {
                    abas.firstOrNull { it.id.toInt() == id }
                        ?.view?.let {
                            if (it.canGoForward()) it.goForward()
                        }
                }

                override fun webViewDaAba(id: Int): WebView? =
                    abas.firstOrNull { it.id.toInt() == id }?.view

                override fun abaAtivaId(): Int =
                    estadoAbas.ativaId.toInt()

                override fun capturarVisivel(
                    responder: (String?) -> Unit,
                ) {
                    // Desenho na UI (quem chama posta na UI);
                    // compressao JPEG e @WorkerThread e sai da UI
                    // para o executorCaptura. responder exatamente
                    // uma vez, de qualquer thread; bitmap reciclado
                    // em todo caminho (sucesso, erro, fila cheia).
                    val view = webView
                    if (view.width <= 0 || view.height <= 0) {
                        responder(null)
                        return
                    }
                    val bitmap = try {
                        Bitmap.createBitmap(
                            view.width, view.height,
                            Bitmap.Config.ARGB_8888,
                        )
                    } catch (e: Exception) {
                        responder(null)
                        return
                    }
                    try {
                        view.draw(Canvas(bitmap))
                    } catch (e: Exception) {
                        bitmap.recycle()
                        responder(null)
                        return
                    }
                    try {
                        executorCaptura.execute {
                            val captura = try {
                                val saida = ByteArrayOutputStream()
                                if (bitmap.compress(
                                        Bitmap.CompressFormat.JPEG,
                                        80, saida,
                                    )
                                ) {
                                    "data:image/jpeg;base64," +
                                        Base64.encodeToString(
                                            saida.toByteArray(),
                                            Base64.NO_WRAP,
                                        )
                                } else {
                                    null
                                }
                            } catch (e: Exception) {
                                null
                            } finally {
                                bitmap.recycle()
                            }
                            responder(captura)
                        }
                    } catch (e: RejectedExecutionException) {
                        bitmap.recycle()
                        responder(null)
                    }
                }

                override fun abrirPainel(
                    extensao: HospedeiroExtensoes.ExtensaoInstalada,
                    caminho: String,
                    tipo: Extensoes.Contexto,
                ) {
                    mostrarPainelExtensao(extensao, caminho, tipo)
                }

                override fun registrar(texto: String) {
                    this@MainActivity.registrar(texto)
                }

                override fun avisar(texto: String) {
                    avisarCurto(texto)
                }

                override fun fecharPaineisDaExtensao(id: String) {
                    runOnUiThread {
                        paineisAbertos[id]?.toList()
                            ?.forEach { it.dismiss() }
                    }
                }

                override fun webViewParaPopupAutenticacao(): WebView? {
                    // Recuperacao na tela: extensao nao cria
                    // pagina nem remove a recuperacao sem ele
                    // tocar em tentar (0.8.4).
                    if (webViewIndisponivel) {
                        registrar(
                            "Extensoes: popup recusado na recuperacao",
                        )
                        avisar(
                            "Login nao aberto: navegador em " +
                                "recuperacao; toque em Tentar " +
                                "abrir normal",
                        )
                        return null
                    }
                    // Popup de login do painel vira aba visivel,
                    // com os cookies do perfil compartilhados.
                    val aba = criarAba(ativar = true) ?: run {
                        avisarNovaAbaFalhou()
                        return null
                    }
                    registrar(
                        "Extensoes: popup de autenticacao em aba nova"
                    )
                    paineisAbertos.values.flatten()
                        .forEach { it.dismiss() }
                    avisarDireto(
                        "Login aberto em aba; depois reabra o " +
                            "painel da extensao"
                    )
                    return aba.view
                }
            },
        )
        this.hospedeiro = hospedeiro
        hospedeiro.iniciar(recipienteWebView)
        // Abas criadas antes do hospedeiro tambem recebem
        // content script registrado (document_start).
        for (aba in abas) {
            try {
                hospedeiro.prepararWebViewAba(aba.view, aba.id.toInt())
            } catch (e: Exception) {
                registrar(
                    "Extensoes: preparo da aba falhou " +
                        "(${e.javaClass.simpleName})",
                )
            }
        }
    }

    /**
     * URL vinda de extensao/DNR passa pela mesma decisao da
     * navegacao manual: so http/https publico, sem SSRF/DNS
     * para dentro, nada de javascript:/data:/file:/intent:.
     */
    private fun urlPermitidaExtensao(url: String): Boolean {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return url == "about:blank"
        }
        return Logic.urlPermitida(url) && dnsPublicoComCache(url)
    }

    /**
     * Painel/popup/opcoes da extensao em tela cheia utilizavel
     * (login incluido): cabecalho com nome, recarregar,
     * diagnostico e fechar; voltar navega dentro do painel
     * antes de fechar. Link externo e window.open abrem em
     * aba (hospedeiro), cookies persistem no perfil.
     */
    private fun mostrarPainelExtensao(
        extensao: HospedeiroExtensoes.ExtensaoInstalada,
        caminho: String,
        tipo: Extensoes.Contexto = Extensoes.Contexto.PAINEL,
    ) {
        val hospedeiro = this.hospedeiro ?: run {
            avisar("Extensoes indisponiveis: hospedeiro nao subiu")
            return
        }
        if (!extensao.ativa) {
            avisarDireto("Extensao desligada")
            return
        }
        val dialogo = Dialog(this)
        dialogo.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val folha = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(corSuperficie)
        }
        val cabecalho = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(8), dp(10))
        }
        cabecalho.addView(
            textoEstilo(
                extensao.nomeResolvido, 16f, corTexto, negrito = true,
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                )
            }
        )
        val webViewPainel = try {
            hospedeiro.webViewParaPagina(extensao, caminho, tipo)
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            avisar("Painel da extensao nao abriu (WebView)")
            return
        }
        cabecalho.addView(
            botaoIcone(R.drawable.ic_recarregar, "Recarregar painel") {
                webViewPainel.reload()
            }
        )
        cabecalho.addView(
            botaoIcone(R.drawable.ic_registro, "Diagnostico da extensao") {
                mostrarDiagnosticoExtensao(extensao)
            }
        )
        cabecalho.addView(
            botaoIcone(R.drawable.ic_fechar, "Fechar painel") {
                dialogo.dismiss()
            }
        )
        folha.addView(cabecalho)
        webViewPainel.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f,
        )
        folha.addView(webViewPainel)
        aplicarInsets(folha)
        dialogo.setContentView(folha)
        dialogo.window?.apply {
            setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        dialogo.setOnKeyListener { _, codigo, evento ->
            if (codigo == KeyEvent.KEYCODE_BACK &&
                evento.action == KeyEvent.ACTION_UP &&
                webViewPainel.canGoBack()
            ) {
                webViewPainel.goBack()
                true
            } else {
                false
            }
        }
        paineisAbertos.getOrPut(extensao.id) { mutableSetOf() }
            .add(dialogo)
        dialogo.setOnDismissListener {
            dialogosAbertos.remove(dialogo)
            paineisAbertos[extensao.id]?.remove(dialogo)
            hospedeiro.aoFecharPainel(webViewPainel)
            webViewPainel.destroy()
            relogio.post { atualizarCallbackVoltar() }
        }
        mostrarDialogo(dialogo)
        if (!dialogo.isShowing) {
            paineisAbertos[extensao.id]?.remove(dialogo)
            hospedeiro.aoFecharPainel(webViewPainel)
            webViewPainel.destroy()
        }
    }

    /** Aviso sem o teto de toast das paginas (resultado dele). */
    private fun avisarDireto(mensagem: String) {
        runOnUiThread {
            Toast.makeText(this, mensagem, Toast.LENGTH_LONG).show()
        }
    }

    private fun mostrarDiagnosticoExtensao(
        extensao: HospedeiroExtensoes.ExtensaoInstalada,
    ) {
        val hospedeiro = this.hospedeiro ?: return
        val texto = hospedeiro.diagnosticoTexto(extensao)
        val rolagem = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(420),
            )
            addView(textoEstilo(texto, 12f, corTexto).apply {
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
            })
        }
        val dialogo = dialogoPadrao(
            titulo = "Diagnostico: " +
                PacoteExtensao.textoExibicaoSeguro(
                    extensao.nomeResolvido, 60,
                ),
            mensagem = "Ultimos erros do fundo/painel, sem " +
                "segredo (token e query de URL sao omitidos).",
            conteudo = rolagem,
            botoes = listOf(
                Triple("Limpar", false) {
                    hospedeiro.limparDiagnostico(extensao)
                    avisarDireto("Diagnostico limpo")
                },
                Triple("Copiar", false) {
                    val prancheta = getSystemService(
                        ClipboardManager::class.java
                    )
                    prancheta?.setPrimaryClip(
                        ClipData.newPlainText(
                            "diagnostico extensao", texto,
                        )
                    )
                    avisarDireto("Diagnostico copiado")
                },
                Triple("Compartilhar", false) {
                    // Exportavel sem segredo: ele manda para o
                    // Ginga quando uma versao nova quebra.
                    val envio = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(
                            Intent.EXTRA_SUBJECT,
                            "Diagnostico extensao " +
                                extensao.manifesto.versao,
                        )
                        putExtra(Intent.EXTRA_TEXT, texto)
                    }
                    try {
                        startActivity(
                            Intent.createChooser(
                                envio, "Enviar diagnostico",
                            )
                        )
                    } catch (e: Exception) {
                        avisarDireto(
                            "Nenhum app para compartilhar; " +
                                "use Copiar"
                        )
                    }
                },
                Triple("Fechar", true) {},
            ),
        )
        mostrarDialogo(dialogo)
    }

    /**
     * Pagina oficial da extensao: abre no navegador EXTERNO
     * dele (Chrome), que e onde a loja instala de verdade.
     * Dentro do nosso WebView ela foi o crash da 0.8.0
     * (subframe sequestrando a aba, corrigido na decisao de
     * navegacao) e, mesmo corrigida, a loja nao entrega o
     * pacote para um WebView. Exclui o proprio app do
     * seletor para nao cair de volta aqui; sem navegador
     * externo, abre dentro pelo caminho validado de sempre.
     * Nunca crasha: qualquer falha vira aviso com o link.
     */
    private fun abrirPaginaOficial() {
        val url = PacoteExtensao.URL_OFICIAL
        val intencao = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        // O seletor do Android "abre" mesmo sem nenhum app
        // externo (mostra tela vazia), entao o fallback so e
        // alcancavel conferindo antes quem resolve a intencao
        // fora do proprio app (re-auditoria 0.8.1).
        val temExterno = try {
            packageManager.queryIntentActivities(
                intencao,
                android.content.pm.PackageManager
                    .MATCH_DEFAULT_ONLY,
            ).any { it.activityInfo.packageName != packageName }
        } catch (e: Exception) {
            false
        }
        try {
            if (!temExterno) {
                throw android.content.ActivityNotFoundException(
                    "sem navegador externo",
                )
            }
            val seletor = Intent.createChooser(
                intencao, "Abrir pagina oficial em",
            ).apply {
                putExtra(
                    Intent.EXTRA_EXCLUDE_COMPONENTS,
                    arrayOf(
                        android.content.ComponentName(
                            packageName,
                            MainActivity::class.java.name,
                        ),
                    ),
                )
            }
            startActivity(seletor)
            registrar("Pagina oficial: seletor de navegador externo aberto")
            return
        } catch (e: Exception) {
            registrar(
                "Pagina oficial: sem navegador externo " +
                    "(${e.javaClass.simpleName}); abrindo aqui",
            )
        }
        if (webViewIndisponivel) {
            avisar(
                "Pagina oficial nao abriu aqui: o navegador " +
                    "esta em recuperacao",
            )
            return
        }
        val aba = criarAba(ativar = true)
        if (aba == null) {
            avisarNovaAbaFalhou()
            return
        }
        carregarComDnsValidado(url, rapido = false, aba = aba)
    }

    private fun mostrarExtensoes() {
        val hospedeiro = this.hospedeiro ?: run {
            avisar("Extensoes indisponiveis: hospedeiro nao subiu")
            return
        }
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
            setPadding(dp(20), dp(18), dp(20), dp(28))
            aplicarInsetsInferiores(this, dp(28))
        }
        folha.addView(
            textoEstilo("Extensoes", 19f, corTexto, negrito = true)
        )
        folha.addView(
            textoEstilo(
                "Navegador do Ginga (hospedeiro) " +
                    hospedeiro.versaoHospedeiro(),
                12f, corSuave,
            ).apply { setPadding(0, dp(2), 0, dp(2)) }
        )
        folha.addView(
            textoEstilo(
                "Alvo: a extensao oficial do Muse funcionando " +
                    "aqui, sem intermediarios. Ela entra pelo " +
                    "canal oficial: obtenha/instale no Chrome " +
                    "pela pagina oficial e traga o arquivo " +
                    "(.crx) para ca pelo botao abaixo. Este app " +
                    "nao baixa pacote da loja por conta propria " +
                    "nem modifica o pacote; a assinatura do CRX " +
                    "e verificada e voce confirma as permissoes " +
                    "antes de instalar.",
                13f, corSuave,
            ).apply { setPadding(0, dp(6), 0, dp(10)) }
        )
        val linhaInstalar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        linhaInstalar.addView(Button(this).apply {
            text = "Pagina oficial (abre no Chrome)"
            setOnClickListener {
                dialogo.dismiss()
                abrirPaginaOficial()
            }
        })
        linhaInstalar.addView(Button(this).apply {
            text = "Instalar de arquivo (.crx/.zip)"
            setOnClickListener {
                dialogo.dismiss()
                escolherPacoteExtensao()
            }
        })
        folha.addView(linhaInstalar)
        folha.addView(
            textoEstilo(
                "Extensao ligada com fundo continua trabalhando " +
                    "com o app minimizado, com notificacao " +
                    "visivel e botao Parar (parar encerra o " +
                    "fundo ate reabrir o app; fechar o app " +
                    "tambem encerra). Sem a permissao de " +
                    "notificacoes do app, o aviso fica em " +
                    "\"Apps ativos\".",
                12f, corSuave,
            ).apply { setPadding(0, dp(8), 0, dp(4)) }
        )
        folha.addView(
            textoEstilo(
                "Mundo isolado: " +
                    (if (hospedeiro.suportaMundoIsolado) {
                        "sim (content script separado da pagina)"
                    } else {
                        "nao neste WebView (fallback com token " +
                            "em clausura; recarregue a pagina " +
                            "apos instalar/ligar)"
                    }),
                12f, corSuave,
            ).apply { setPadding(0, dp(8), 0, dp(4)) }
        )
        for (extensao in hospedeiro.instaladas) {
            val linha = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(10), dp(4), dp(10))
            }
            val textos = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                )
            }
            textos.addView(
                textoEstilo(
                    PacoteExtensao.textoExibicaoSeguro(
                        extensao.nomeResolvido, 80,
                    ),
                    16f, corTexto, negrito = true,
                )
            )
            val avisosAlvo = Extensoes.avisosForaDoAlvo(
                extensao.manifesto,
            )
            textos.addView(
                textoEstilo(
                    "versao ${extensao.manifesto.versao} - " +
                        extensao.id + "\n" +
                        extensao.manifesto.permissoes.sorted()
                            .joinToString(", ") + "\n" +
                        hospedeiro.resumoCicloVida(extensao) +
                        if (avisosAlvo.isEmpty()) {
                            ""
                        } else {
                            "\nFora do alvo conhecido: " +
                                avisosAlvo.joinToString("; ")
                        },
                    12f, corSuave,
                )
            )
            linha.addView(textos)
            linha.addView(Switch(this).apply {
                isChecked = extensao.ativa
                contentDescription =
                    "Ligar ${extensao.nomeResolvido}"
                setOnCheckedChangeListener { _, ligado ->
                    hospedeiro.alternarAtiva(extensao, ligado)
                }
            })
            folha.addView(linha)
            val botoes = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            fun botao(rotulo: String, acao: () -> Unit) {
                botoes.addView(Button(this).apply {
                    text = rotulo
                    setOnClickListener { acao() }
                })
            }
            if (extensao.manifesto.paginaPainelLateral != null) {
                botao("Painel") {
                    dialogo.dismiss()
                    mostrarPainelExtensao(
                        extensao,
                        extensao.manifesto.paginaPainelLateral!!,
                    )
                }
            }
            if (extensao.manifesto.popupAcao != null) {
                botao("Popup") {
                    dialogo.dismiss()
                    mostrarPainelExtensao(
                        extensao, extensao.manifesto.popupAcao!!,
                        Extensoes.Contexto.POPUP,
                    )
                }
            }
            if (extensao.manifesto.paginaOpcoes != null) {
                botao("Opcoes") {
                    dialogo.dismiss()
                    mostrarPainelExtensao(
                        extensao, extensao.manifesto.paginaOpcoes!!,
                        Extensoes.Contexto.OPCOES,
                    )
                }
            }
            botao("Acao") {
                dialogo.dismiss()
                hospedeiro.clicarAcao(extensao)
            }
            botao("Diagnostico") {
                mostrarDiagnosticoExtensao(extensao)
            }
            folha.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(botoes)
            })
            val botoes2 = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            botoes2.addView(Button(this).apply {
                text = "Desinstalar"
                setOnClickListener {
                    dialogo.dismiss()
                    confirmarDesinstalar(extensao)
                }
            })
            folha.addView(botoes2)
        }
        // Depuracao CDP: desligada por padrao, com o aviso real.
        val linhaDepuracao = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(16), dp(4), dp(4))
        }
        val textosDepuracao = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
            )
        }
        textosDepuracao.addView(
            textoEstilo(
                "Depuracao CDP (chrome.debugger)", 16f, corTexto,
                negrito = true,
            )
        )
        textosDepuracao.addView(
            textoEstilo(
                "A extensao precisa disto para clicar e digitar " +
                    "como num PC. Enquanto ligado, qualquer app " +
                    "do aparelho pode alcancar o socket de " +
                    "depuracao das paginas abertas. Ligue so " +
                    "quando for usar a extensao; desliga " +
                    "sozinha apos 30 min sem uso.",
                12f, corSuave,
            )
        )
        linhaDepuracao.addView(textosDepuracao)
        val interruptorDepuracao = Switch(this).apply {
            isChecked = hospedeiro.depuracaoLigada
            contentDescription = "Ligar depuracao CDP"
        }
        interruptorDepuracao.setOnCheckedChangeListener {
                _, ligado ->
            if (!ligado) {
                if (hospedeiro.depuracaoLigada) {
                    hospedeiro.depuracaoLigada = false
                    avisarCurto("Depuracao CDP desligada")
                }
            } else if (!hospedeiro.depuracaoLigada) {
                // Confirmacao com o risco escrito: o socket
                // expoe as paginas logadas a outros apps.
                val confirmacao = dialogoPadrao(
                    titulo = "Ligar depuracao CDP?",
                    mensagem = "A extensao precisa disto para " +
                        "clicar, digitar e tirar screenshot " +
                        "como num PC.\n\nEnquanto estiver " +
                        "ligada, qualquer app do aparelho pode " +
                        "alcancar o socket de depuracao das " +
                        "paginas abertas, inclusive logadas. " +
                        "Ela desliga sozinha apos 30 minutos " +
                        "sem uso e nao volta ligada ao reabrir " +
                        "o app.\n\nLigar agora?",
                    botoes = listOf(
                        Triple("Nao ligar", false) {
                            interruptorDepuracao.isChecked = false
                        },
                        Triple("Ligar", true) {
                            hospedeiro.depuracaoLigada = true
                            avisarCurto("Depuracao CDP ligada")
                        },
                    ),
                    aoCancelar = {
                        interruptorDepuracao.isChecked = false
                    },
                )
                mostrarDialogo(confirmacao)
                if (!confirmacao.isShowing) {
                    interruptorDepuracao.isChecked = false
                }
            }
        }
        linhaDepuracao.addView(interruptorDepuracao)
        folha.addView(linhaDepuracao)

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

    // -------------------------------- instalador de pacote (SAF)

    /**
     * Seletor de arquivos do Android (SAF), sem permissao nova:
     * ele escolhe o .crx obtido pelo canal oficial (ou .zip de
     * teste). Nada e baixado pelo app.
     */
    private fun escolherPacoteExtensao() {
        val intencao = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            // Sem filtro de MIME: .crx tem tipo desconhecido em
            // varios seletores e sumiria da lista. Quem valida
            // o conteudo e a analise do pacote, nao o nome.
            type = "*/*"
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intencao, codigoSeletorPacote)
        } catch (e: Exception) {
            avisarDireto("Nenhum seletor de arquivos disponivel")
            registrar("Extensoes: seletor SAF falhou: ${e.message}")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?,
    ) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != codigoSeletorPacote) return
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            registrar("Extensoes: selecao de pacote cancelada")
            return
        }
        lerEAnalisarPacote(uri)
    }

    private fun lerEAnalisarPacote(uri: Uri) {
        avisarDireto("Conferindo o pacote...")
        Thread {
            val nomeArquivo = try {
                contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null, null, null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        cursor.getString(0)
                    } else {
                        null
                    }
                }
            } catch (e: Exception) {
                null
            }?.let {
                PacoteExtensao.textoExibicaoSeguro(it, 120)
            } ?: "pacote"
            val bytes = try {
                contentResolver.openInputStream(uri)?.use { entrada ->
                    val saida = ByteArrayOutputStream()
                    val buffer = ByteArray(64 * 1024)
                    var total = 0
                    while (true) {
                        val n = entrada.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > PacoteExtensao.TETO_PACOTE_BYTES) {
                            throw IllegalStateException(
                                "Pacote grande demais (teto de 50 MB)."
                            )
                        }
                        saida.write(buffer, 0, n)
                    }
                    saida.toByteArray()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (!encerrada) {
                        avisarDireto(
                            "Nao consegui ler o arquivo: ${e.message}"
                        )
                    }
                }
                return@Thread
            }
            if (bytes == null) {
                runOnUiThread {
                    if (!encerrada) {
                        avisarDireto("Nao consegui ler o arquivo.")
                    }
                }
                return@Thread
            }
            val analise = PacoteExtensao.analisarPacote(bytes)
            runOnUiThread {
                if (encerrada || isFinishing || isDestroyed) {
                    return@runOnUiThread
                }
                if (!analise.ok) {
                    registrar(
                        "Extensoes: pacote recusado ($nomeArquivo): " +
                            analise.erro
                    )
                    val dialogo = dialogoPadrao(
                        titulo = "Pacote recusado",
                        mensagem = analise.erro,
                        botoes = listOf(
                            Triple("Entendi", true) {},
                        ),
                    )
                    mostrarDialogo(dialogo)
                } else {
                    mostrarConsentimentoInstalacao(
                        bytes, analise.valor!!, nomeArquivo,
                    )
                }
            }
        }.apply {
            name = "ginga-instalador"
            isDaemon = true
            start()
        }
    }

    /**
     * Consentimento em pt-BR: permissoes e sites em linguagem
     * clara antes de qualquer escrita. Cancelar nao instala
     * nada (a analise foi so em memoria).
     */
    private fun mostrarConsentimentoInstalacao(
        bytes: ByteArray,
        analise: PacoteExtensao.AnalisePacote,
        nomeArquivo: String,
    ) {
        val hospedeiro = this.hospedeiro ?: return
        val consentimento = PacoteExtensao.montarConsentimento(
            analise, hospedeiro.versaoInstalada(analise.id),
            hospedeiro.manifestoInstalado(analise.id),
        )
        val texto = StringBuilder()
        texto.append("Arquivo: ").append(
            PacoteExtensao.textoExibicaoSeguro(nomeArquivo, 120),
        ).append("\n\n")
        texto.append(consentimento.linhas.joinToString("\n"))
        if (consentimento.avisos.isNotEmpty()) {
            texto.append("\n\nATENCAO:\n")
            for (aviso in consentimento.avisos) {
                texto.append("- ").append(aviso).append("\n")
            }
        }
        val rolagem = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(460),
            )
            addView(textoEstilo(texto.toString(), 14f, corTexto)
                .apply { setLineSpacing(0f, 1.3f) })
        }
        val dialogo = dialogoPadrao(
            titulo = consentimento.titulo,
            conteudo = rolagem,
            botoes = listOf(
                Triple("Cancelar", false) {
                    registrar(
                        "Extensoes: instalacao cancelada no " +
                            "consentimento (${analise.id})"
                    )
                },
                Triple(consentimento.rotuloConfirmar, true) {
                    hospedeiro.instalarPacote(bytes, analise) { erro ->
                        if (encerrada || isFinishing || isDestroyed) {
                            return@instalarPacote
                        }
                        if (erro != null) {
                            avisarDireto("Instalacao falhou: $erro")
                            registrar(
                                "Extensoes: instalacao falhou: $erro"
                            )
                        } else {
                            avisarDireto(
                                "${analise.nomeResolvido} " +
                                    "${analise.manifesto.versao} " +
                                    "instalada. Abra o painel para " +
                                    "o login; recarregue as paginas " +
                                    "abertas para o content script."
                            )
                            mostrarExtensoes()
                        }
                    }
                },
            ),
        )
        mostrarDialogo(dialogo)
    }

    private fun confirmarDesinstalar(
        extensao: HospedeiroExtensoes.ExtensaoInstalada,
    ) {
        val hospedeiro = this.hospedeiro ?: return
        val dialogo = dialogoPadrao(
            titulo = "Desinstalar ${extensao.nomeResolvido}?",
            mensagem = "Apaga o pacote e todos os dados " +
                "guardados pela extensao neste navegador " +
                "(incluindo o login dela aqui). Nao da para " +
                "desfazer.",
            botoes = listOf(
                Triple("Cancelar", false) { mostrarExtensoes() },
                Triple("Desinstalar", true) {
                    hospedeiro.desinstalar(extensao) { erro ->
                        if (encerrada || isFinishing || isDestroyed) {
                            return@desinstalar
                        }
                        if (erro != null) {
                            avisarDireto(erro)
                        } else {
                            avisarDireto(
                                "${extensao.nomeResolvido} " +
                                    "desinstalada"
                            )
                        }
                        mostrarExtensoes()
                    }
                },
            ),
        )
        mostrarDialogo(dialogo)
    }

    // Menu manual dele: salvar a pagina em PDF (imprimir comum ou
    // limpo de leitura), texto, HTML e links. So o toque fisico
    // dele nestes itens dispara qualquer uma delas. O servidor de
    // controle nao tem comando para isso: o clique remoto clica
    // em elemento da pagina via JS e o toque por coordenadas e
    // despachado so dentro do WebView da aba ativa, nunca na
    // interface nativa — barra, menu e ferramentas nao sao
    // alcancaveis por nenhum dos dois. Um elemento da pagina com
    // texto parecido cai na confirmacao de clique sensivel
    // (Logic.cliqueSensivel) com a delegacao desligada; com ela
    // ligada (0.3.5), o clique acontece so no elemento da
    // pagina — a ferramenta nativa continua inalcancavel, e o
    // clique fica no registro.

    private fun mostrarMenu() {
        if (webViewIndisponivel || abas.isEmpty()) {
            // Sem pagina, o menu completo assumiria WebView;
            // aqui so o que funciona sem ele.
            mostrarDialogo(
                dialogoPadrao(
                    titulo = "Pagina indisponivel",
                    mensagem = if (modoSeguroArranque ||
                        placeholderArranque != null &&
                        !primeiraWebViewDoProcesso) {
                        "Nesta abertura a pagina nao nasceu " +
                            "(veja a tela). O registro continua " +
                            "acessivel."
                    } else {
                        "A pagina ainda esta nascendo. O " +
                            "registro continua acessivel."
                    },
                    botoes = listOf(
                        Triple("Registro de acoes", true) {
                            mostrarRegistro()
                        },
                        Triple("Tentar abrir normal", false) {
                            tentarRecuperarNaTela(semHospedeiro = false)
                        },
                        Triple("Fechar", false) { },
                    ),
                ),
            )
            return
        }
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

        var ordemItemMenu = 0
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
                background = fundoToque(14)
                reacaoAoToque(this)
                // Mostrar aos poucos: itens entram em cascata curta
                // (teto de atraso, sem segurar o toque de ninguem).
                alpha = 0f
                translationY = dp(10).toFloat()
                // Invisivel nao e tocavel nem focavel: so libera
                // quando a cascata dele termina.
                isClickable = false
                isFocusable = false
                importantForAccessibility =
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                val atraso = minOf(ordemItemMenu * 25L, 200L)
                animate().alpha(1f).translationY(0f)
                    .setStartDelay(atraso)
                    .setDuration(180)
                    .withEndAction {
                        isClickable = true
                        isFocusable = true
                        importantForAccessibility =
                            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    }
                    .start()
                ordemItemMenu++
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
            recarregarManual()
        }
        item(R.drawable.ic_menu, "Menu da pagina",
            "Clique direito: copiar, baixar e itens das extensoes") {
            mostrarMenuContextoPagina(abaAtiva, 0f, 0f)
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

        secao("Extensoes")
        item(R.drawable.ic_escudo, "Extensoes",
            "Hospedeiro MV3: ligar, painel e depuracao") {
            mostrarExtensoes()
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

        // Interruptor dos toques incorporados, direto no menu:
        // aplica na hora, so com a sessao aberta.
        val (caixaToquesMenu, interruptorToquesMenu) = caixaInterruptorToques(
            ligadoInicial = sessao.toquesIncorporadosPermitidos,
        )
        caixaToquesMenu.setPadding(dp(8), dp(10), dp(4), dp(10))
        interruptorToquesMenu.isEnabled = sessaoAberta
        interruptorToquesMenu.setOnCheckedChangeListener { _, ligado ->
            if (!sessao.ativa(SystemClock.elapsedRealtime())) {
                interruptorToquesMenu.isChecked = false
                avisar(
                    "Ligue o Controle do Ginga para delegar sem confirmar"
                )
            } else {
                aplicarInterruptorToques(ligado)
            }
        }
        folha.addView(caixaToquesMenu)

        // Checklist de diagnostico: so o que da para saber
        // localmente (sessao, delegacao, interface 100.x do
        // Tailscale, servico, notificacao). Nao afirma alcance
        // do outro lado nem estado da tailnet alem da interface.
        val enderecosLocais = enumerarEnderecosLocais()
        val checklist = Logic.checklistControle(
            sessaoAberta = sessaoAberta,
            semPrazo = sessao.semPrazo,
            restanteMs = sessao.restanteMs(SystemClock.elapsedRealtime()),
            interruptorLigado = sessao.toquesIncorporadosPermitidos,
            ipTailnetPresente = enderecosLocais?.let {
                Logic.temIpTailnetV4(it)
            },
            ipTailnetTexto = enderecosLocais?.let {
                Logic.ipTailnetV4(it)
            },
            servicoAtivo = SessaoService.ativo,
            estadoNotificacao = estadoNotificacao(),
        )
        folha.addView(textoEstilo(
            "Diagnostico do controle", 13f, corSuave, negrito = true,
        ).apply { setPadding(dp(8), dp(14), 0, dp(4)) })
        for (itemCheck in checklist) {
            val marca = when (itemCheck.ok) {
                true -> "OK"
                false -> "FALTA"
                null -> "?"
            }
            folha.addView(textoEstilo(
                "[$marca] ${itemCheck.rotulo}: ${itemCheck.detalhe}",
                13f, corSuave,
            ).apply {
                setPadding(dp(8), dp(2), dp(4), dp(2))
                setLineSpacing(0f, 1.25f)
            })
        }
        folha.addView(View(this).apply {
            setBackgroundColor(corBorda)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)
            ).apply { leftMargin = dp(64) }
        })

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
    private fun executarFerramenta(
        nome: String, jaTravada: Boolean = false, acao: () -> Unit,
    ) {
        if (!jaTravada && !ferramentaRodando.compareAndSet(false, true)) {
            avisar("Ja tem uma ferramenta rodando; espera terminar")
            return
        }
        // Token desta ferramenta: avancar a geracao desarma o
        // watchdog da fase de leitura (executor pode passar de
        // 45 s legitimamente) e o finally so solta trava/banner
        // se o token ainda for o atual.
        val token = ferramentaGeracao.incrementAndGet()
        fun soltarSeDono() {
            if (ferramentaGeracao.compareAndSet(token, token + 1)) {
                ferramentaRodando.set(false)
                esconderBannerFerramenta(token + 1)
            }
        }
        try {
            executorFerramentas.execute {
                try {
                    acao()
                } catch (e: Throwable) {
                    avisar("Falha em $nome")
                    registrar("Ferramenta manual falhou: $nome")
                } finally {
                    soltarSeDono()
                }
            }
        } catch (e: RejectedExecutionException) {
            soltarSeDono()
            avisar("Ja tem uma ferramenta rodando; espera terminar")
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
        // Trava desde a leitura: duas ferramentas nao se atropelam
        // no evaluate nem escondem o banner uma da outra.
        if (!ferramentaRodando.compareAndSet(false, true)) {
            avisar("Ja tem uma ferramenta rodando; espera terminar")
            return
        }
        val geracaoFerramenta = ferramentaGeracao.incrementAndGet()
        vigiarFerramenta(geracaoFerramenta)
        // Na hora do toque: dizer o que esta fazendo.
        mostrarEtapaFerramenta("Lendo a pagina")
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
        try {
            webView.evaluateJavascript(script) { valor ->
            if (geracaoFerramenta != ferramentaGeracao.get()) {
                return@evaluateJavascript // callback tardio do watchdog
            }
            // Teto antes de desembrulhar (HTML legitimo ja vem
            // cortado em 2 MB no JS; o dobro e folga para escape).
            if (Logic.respostaJsGrandeDemais(valor?.length, 4_500_000)) {
                ferramentaRodando.set(false)
                esconderBannerFerramenta()
                avisar("Nao consegui ler o HTML desta pagina")
                return@evaluateJavascript
            }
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
                ferramentaRodando.set(false)
                esconderBannerFerramenta()
                avisar("Nao consegui ler o HTML desta pagina")
            } else {
                if (foto.truncado) {
                    avisar("Pagina grande: HTML truncado em 2 MB")
                }
                executarFerramenta("ferramenta da pagina", jaTravada = true) {
                    acao(foto)
                }
            }
            }
        } catch (e: Exception) {
            ferramentaGeracao.incrementAndGet()
            ferramentaRodando.set(false)
            esconderBannerFerramenta()
            avisar("Nao consegui ler o HTML desta pagina")
        }
    }

    private fun salvarPdfLimpo(foto: Instantaneo) {
        mostrarEtapaFerramenta("Separando o conteudo de leitura")
        val blocos = Extracao.blocosDeLeitura(foto.html)
        if (blocos.isEmpty()) {
            avisar("Modo leitura nao achou conteudo nesta pagina")
            return
        }
        val nome = Extracao.nomeArquivo(foto.titulo, "pdf")
        mostrarEtapaFerramenta("Gerando PDF (${blocos.size} blocos)")
        val documento = try {
            gerarPdfLeitura(blocos, Logic.urlParaFonte(foto.url))
        } catch (e: Exception) {
            avisar("Falha ao gerar o PDF limpo")
            return
        }
        mostrarEtapaFerramenta("Salvando em Downloads")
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
        mostrarEtapaFerramenta("Separando o conteudo de leitura")
        val blocos = Extracao.blocosDeLeitura(foto.html)
        if (blocos.isEmpty()) {
            avisar("Nao achei texto de leitura nesta pagina")
            return
        }
        val nome = Extracao.nomeArquivo(foto.titulo, "md")
        val texto = Extracao.blocosParaMarkdown(blocos, foto.url)
        mostrarEtapaFerramenta("Salvando em Downloads")
        salvarTextoEmDownloads(nome, "text/markdown", texto)
        registrar("Sandro salvou o texto da pagina")
    }

    private fun salvarHtml(foto: Instantaneo) {
        mostrarEtapaFerramenta("Salvando em Downloads")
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
        mostrarEtapaFerramenta("Juntando os links da pagina")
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
        mostrarEtapaFerramenta("Procurando tabelas na pagina")
        val tabelas = Extracao.tabelasDaPagina(foto.html)
        if (tabelas.isEmpty()) {
            avisar("Nenhuma tabela nesta pagina")
            return
        }
        val base = Extracao.nomeArquivo(foto.titulo, "").removeSuffix(".")
        var salvas = 0
        var falhas = 0
        tabelas.forEachIndexed { i, tabela ->
            // Contagem real, nao percentual inventado.
            mostrarEtapaFerramenta(
                "Gerando CSV da tabela ${i + 1} de ${tabelas.size}",
            )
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
        mostrarEtapaFerramenta("Montando os dados da pagina")
        val nome = Extracao.nomeArquivo(foto.titulo, "json")
        val json = Extracao.dadosDaPaginaJson(foto.html, foto.url)
        mostrarEtapaFerramenta("Salvando em Downloads")
        salvarTextoEmDownloads(nome, "application/json", json)
        registrar("Sandro extraiu os dados da pagina em JSON")
    }

    private fun listarImagens(foto: Instantaneo) {
        mostrarEtapaFerramenta("Listando as imagens da pagina")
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

    private fun seletorPareceSensivel(seletor: String): Boolean {
        val baixo = seletor.lowercase()
        if (baixo.replace("author", "").contains("auth")) return true
        if (Regex("(?<![a-z])pin(?![a-z])").containsMatchIn(baixo)) return true
        return listOf(
            "token", "senha", "password", "secret", "csrf", "otp",
            "private", "chave", "pwd",
            "api_key", "apikey", "session", "cookie",
        ).any { baixo.contains(it) }
    }

    private fun pedirSeletorCss() {
        // Efeito do padrao: ultimo seletor e ultimo formato vem
        // pre-marcados; ele troca se quiser.
        val prefs = getSharedPreferences("ginga", MODE_PRIVATE)
        var ultimoSeletor = prefs.getString("ultimo_seletor_css", "") ?: ""
        // Padrao antigo com cara de segredo nao reaparece: apaga.
        if (seletorPareceSensivel(ultimoSeletor)) {
            prefs.edit().remove("ultimo_seletor_css").apply()
            ultimoSeletor = ""
        }
        val ultimoJson = prefs.getBoolean("ultimo_seletor_json", false)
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
            setText(ultimoSeletor)
            setSelection(text.length)
        }
        val avisoSeletor = textoEstilo("", 13f, corSuave).apply {
            setPadding(dp(4), dp(10), 0, 0)
        }
        fun validarSeletorNaHora() {
            val estado = Logic.validarSeletorCss(entrada.text.toString())
            avisoSeletor.text = estado.mensagem
            avisoSeletor.setTextColor(
                if (estado.valido) corDestaque else 0xFFC0392B.toInt(),
            )
            entrada.background = fundoArredondado(
                corFundo, 14,
                if (estado.valido) corBorda else 0xFFC0392B.toInt(),
            )
        }
        aoDigitar(entrada) { validarSeletorNaHora() }
        val caixa = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(textoEstilo("Seletor CSS", 13f, corSuave, negrito = true).apply {
                setPadding(dp(4), 0, 0, dp(6))
            })
            addView(entrada)
            addView(avisoSeletor)
        }
        validarSeletorNaHora()
        dialogoPadrao(
            titulo = "Extrair por seletor CSS",
            mensagem = "Seletor CSS dos elementos da pagina aberta. " +
                "Ate ${Extracao.MAX_RESULTADOS_SELETOR} resultados, em Downloads. " +
                "Valor de campo (senha, codigo) nunca entra.",
            conteudo = caixa,
            botoes = listOf(
                Triple("Cancelar", false) { },
                Triple("Salvar JSON", ultimoJson) {
                    executarSeletorCss(entrada.text.toString().trim(), json = true)
                },
                Triple("Salvar texto", !ultimoJson) {
                    executarSeletorCss(entrada.text.toString().trim(), json = false)
                },
            ),
            podeConfirmar = { rotulo ->
                rotulo == "Cancelar" ||
                    Logic.validarSeletorCss(entrada.text.toString()).valido
            },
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
        if (!ferramentaRodando.compareAndSet(false, true)) {
            avisar("Ja tem uma ferramenta rodando; espera terminar")
            return
        }
        val geracaoFerramenta = ferramentaGeracao.incrementAndGet()
        vigiarFerramenta(geracaoFerramenta)
        mostrarEtapaFerramenta("Procurando elementos na pagina")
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
        try {
            webView.evaluateJavascript(script) { valor ->
            if (geracaoFerramenta != ferramentaGeracao.get()) {
                return@evaluateJavascript // callback tardio do watchdog
            }
            // Teto antes de desembrulhar (200 resultados de ate
            // 2 mil caracteres + href/src ficam muito abaixo).
            if (Logic.respostaJsGrandeDemais(valor?.length, 2_000_000)) {
                ferramentaRodando.set(false)
                esconderBannerFerramenta()
                avisar("Nao consegui ler o resultado do seletor")
                return@evaluateJavascript
            }
            val resposta = try {
                JSONObject(desembrulharJs(valor))
            } catch (e: Exception) {
                ferramentaRodando.set(false)
                esconderBannerFerramenta()
                avisar("Nao consegui ler o resultado do seletor")
                return@evaluateJavascript
            }
            if (resposta.optString("erro").isNotBlank()) {
                ferramentaRodando.set(false)
                esconderBannerFerramenta()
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
                ferramentaRodando.set(false)
                esconderBannerFerramenta()
                avisar("Nenhum elemento visivel casa com esse seletor")
                return@evaluateJavascript
            }
            // Padrao so depois de funcionar, e nunca com cara de
            // segredo (token/senha/chave no seletor).
            if (!seletorPareceSensivel(seletor) && seletor.length <= 120) {
                getSharedPreferences("ginga", MODE_PRIVATE).edit()
                    .putString("ultimo_seletor_css", seletor)
                    .putBoolean("ultimo_seletor_json", json)
                    .apply()
            }
            executarFerramenta("seletor CSS", jaTravada = true) {
                mostrarEtapaFerramenta(
                    "Salvando ${resultados.size} elemento(s) em Downloads",
                )
                // Seletor nao entra no nome do arquivo (pode conter
                // dado sensivel); nome vem do titulo da pagina.
                val base = Extracao.nomeArquivo(
                    "$tituloFoto-seletor", ""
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
        } catch (e: Exception) {
            ferramentaGeracao.incrementAndGet()
            ferramentaRodando.set(false)
            esconderBannerFerramenta()
            avisar("Nao consegui ler o resultado do seletor")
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
            // Teto de chaves: host variado em massa nao faz o mapa
            // crescer sem limite (expiradas saem primeiro, depois
            // as mais antigas).
            if (chave !in eventosPaginaUltimaEmissao) {
                eventosPaginaUltimaEmissao.entries.removeIf {
                    agora - it.value >= 60_000
                }
                Logic.garantirEspacoMapaTetado(
                    eventosPaginaUltimaEmissao, chave,
                )
            }
            eventosPaginaUltimaEmissao[chave] = agora
            eventosPaginaPendentes.remove(chave)
            val hora = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
            val linha = "$hora  " + Logic.limparMensagemRegistro(
                if (pendentes > 1) "$tipo: $host (x$pendentes)" else "$tipo: $host"
            )
            registroPagina.addLast(linha)
            while (registroPagina.size > 50) registroPagina.removeFirst()
        } else {
            // Mesmo teto nos pendentes (e nos runnables de descarga
            // agendados, um por chave/janela): alem do teto, o evento
            // agregado novo e descartado em vez de limpar o mapa
            // inteiro ou acumular sem limite. Contador tambem tem
            // teto: spam dentro da janela nao estoura o Int.
            if (chave !in eventosPaginaPendentes &&
                eventosPaginaPendentes.size >=
                Logic.MAX_EVENTOS_PAGINA_CHAVES
            ) {
                return
            }
            eventosPaginaPendentes[chave] = pendentes.coerceAtMost(10_000)
            if (!Logic.deveAgendarDescargaEventos(pendentes)) return
            // Descarrega o contador depois da janela, mesmo sem
            // evento novo. So o primeiro suprimido agenda
            // (pendentes == 1): um agendamento por chave/janela,
            // nunca dois.
            relogio.postDelayed({
                synchronized(this) {
                    val total = eventosPaginaPendentes.remove(chave) ?: 0
                    if (total > 0) {
                        Logic.garantirEspacoMapaTetado(
                            eventosPaginaUltimaEmissao, chave,
                        )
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
                // Teto de leitura (0.8.2): registro corrompido
                // ou gigante nao estoura memoria no arranque;
                // so o fim do arquivo interessa.
                val tamanho = arquivo.length()
                val texto = if (tamanho <= 256_000) {
                    arquivo.readText()
                } else {
                    arquivo.inputStream().use { entrada ->
                        var pular = tamanho - 256_000
                        while (pular > 0) {
                            val pulou = entrada.skip(pular)
                            if (pulou <= 0) break
                            pular -= pulou
                        }
                        val buffer = ByteArray(256_000)
                        var lidos = 0
                        while (lidos < buffer.size) {
                            val n = entrada.read(
                                buffer, lidos, buffer.size - lidos,
                            )
                            if (n < 0) break
                            lidos += n
                        }
                        String(buffer, 0, lidos, Charsets.UTF_8)
                    }
                }
                texto.lineSequence().toList().takeLast(200)
                    .forEach {
                        registro.addLast(
                            Logic.limparMensagemRegistro(it),
                        )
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

    private inner class ConfirmacaoPendente {
        val trava = CountDownLatch(1)
        val resposta = AtomicReference(false)
        @Volatile var dialogo: Dialog? = null
        // Cancelamento por sessao encerrada nao e "nao" do Sandro:
        // o desfecho devolvido distingue os dois.
        @Volatile var canceladaPorSessao: Boolean = false
        // Desfecho ja devolvido (prazo/cancelamento): dialogo
        // atrasado (marcador do toque) nao abre orfao depois.
        @Volatile var encerrada: Boolean = false
        fun responder(valor: Boolean) {
            resposta.set(valor)
            trava.countDown()
        }
        fun cancelar() {
            canceladaPorSessao = true
            resposta.set(false)
            trava.countDown()
            dialogo?.let { d ->
                // O listener de dismiss e anulado para o
                // cancelamento nao virar "nao" do Sandro; sem
                // remover daqui, o dialogo ficava para sempre em
                // dialogosAbertos (vazamento a cada sessao
                // encerrada com confirmacao pendente).
                d.setOnDismissListener(null)
                dialogosAbertos.remove(d)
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

    /**
     * Pergunta na tela e espera a resposta (thread do servidor).
     * Serializada com teto de fila: lote nao empilha dialogos, e
     * pedido alem do teto e recusado na hora com desfecho proprio.
     * Encerrar/expirar a sessao cancela o dialogo pendente; sem
     * resposta dentro do prazo (no maximo 60 s, sempre com margem
     * para a resposta JSON sair antes do watchdog), o dialogo e
     * dispensado e o desfecho e PRAZO_ESGOTADO — nunca silencio.
     * Com geracao, a resposta so vale se a sessao for a mesma.
     *
     * [antesDePerguntar] roda na UI thread antes do dialogo (o
     * toque mostra o marcador do ponto) e [aoTerminar] limpa
     * depois, em qualquer desfecho.
     */
    private fun confirmarNaTela(
        pergunta: String,
        geracao: Long? = null,
        deadlineMs: Long = System.currentTimeMillis() + 70_000,
        antesDePerguntar: (() -> Unit)? = null,
        atrasoDialogoMs: Long = 0,
        aoTerminar: (() -> Unit)? = null,
    ): Logic.ResultadoConfirmacao {
        if (geracao != null && !sessaoOk(geracao)) {
            return Logic.ResultadoConfirmacao.SESSAO_ENCERRADA
        }
        if (confirmacoesNaFila.incrementAndGet() > 3) {
            confirmacoesNaFila.decrementAndGet()
            registrar("Confirmacao recusada: fila cheia")
            return Logic.ResultadoConfirmacao.FILA_CHEIA
        }
        // Espera na fila com teto: passou do prazo util do comando,
        // recusa em vez de perguntar tarde demais.
        // Espera na fila em fatias curtas conferindo a geracao:
        // fechar/vencer a sessao cancela tambem quem esta
        // enfileirado, sem esperar o dialogo da frente terminar
        // nem abrir dialogo orfao depois.
        var travou = false
        while (!travou) {
            if (geracao != null && !sessaoOk(geracao)) {
                confirmacoesNaFila.decrementAndGet()
                return Logic.ResultadoConfirmacao.SESSAO_ENCERRADA
            }
            val esperaFilaMs = Logic.esperaConfirmacaoMs(
                deadlineMs, System.currentTimeMillis(),
            )
            if (esperaFilaMs <= 0) break
            travou = try {
                travaConfirmacao.tryLock(
                    minOf(esperaFilaMs, 250L), TimeUnit.MILLISECONDS,
                )
            } catch (e: InterruptedException) {
                false
            }
            if (!travou && esperaFilaMs <= 250L) break
        }
        if (!travou) {
            confirmacoesNaFila.decrementAndGet()
            registrar("Confirmacao recusada: prazo do comando esgotado na fila")
            return Logic.ResultadoConfirmacao.PRAZO_ESGOTADO
        }
        var pendenteRef: ConfirmacaoPendente? = null
        try {
            if (Logic.esperaConfirmacaoMs(
                    deadlineMs, System.currentTimeMillis(),
                ) <= 0
            ) {
                return Logic.ResultadoConfirmacao.PRAZO_ESGOTADO
            }
            if (geracao != null && !sessaoOk(geracao)) {
                return Logic.ResultadoConfirmacao.SESSAO_ENCERRADA
            }
            val pendente = ConfirmacaoPendente()
            pendenteRef = pendente
            confirmacaoAtual = pendente
            runOnUiThread {
                try {
                    if (encerrada || isFinishing || isDestroyed ||
                        (geracao != null && !sessaoOk(geracao))
                    ) {
                        pendente.responder(false)
                        return@runOnUiThread
                    }
                    antesDePerguntar?.invoke()
                    val mostrar = Runnable {
                        // Confirmacao nunca sobre esqueleto: revela
                        // no instante do dialogo (inclusive com
                        // atraso, esqueleto pode surgir no meio).
                        esconderEsqueleto()
                        try {
                            if (pendente.encerrada || encerrada ||
                                isFinishing || isDestroyed ||
                                (geracao != null && !sessaoOk(geracao))
                            ) {
                                pendente.responder(false)
                                return@Runnable
                            }
                            val dialogo = dialogoPadrao(
                                titulo = "Confirmar acao",
                                mensagem = pergunta,
                                botoes = listOf(
                                    Triple("Nao", false) {
                                        pendente.responder(false)
                                    },
                                    Triple("Sim", true) {
                                        pendente.responder(true)
                                    },
                                ),
                                // Voltar durante a confirmacao = "Nao",
                                // sem navegar atras do dialogo.
                                aoCancelar = { pendente.responder(false) },
                            )
                            dialogo.setCancelable(true)
                            dialogo.setCanceledOnTouchOutside(false)
                            pendente.dialogo = dialogo
                            mostrarDialogo(dialogo)
                            // mostrarDialogo recusa em silencio com a
                            // Activity morrendo: nao espera o prazo
                            // inteiro por um dialogo que nao abriu.
                            if (!dialogo.isShowing) pendente.responder(false)
                        } catch (e: Exception) {
                            pendente.responder(false)
                        }
                    }
                    if (atrasoDialogoMs > 0) {
                        relogio.postDelayed(mostrar, atrasoDialogoMs)
                    } else {
                        mostrar.run()
                    }
                } catch (e: Exception) {
                    pendente.responder(false)
                }
            }
            // Sem resposta no prazo = desfecho proprio, dialogo fora.
            val esperaRespostaMs = Logic.esperaConfirmacaoMs(
                deadlineMs, System.currentTimeMillis(),
            )
            val respondeu = esperaRespostaMs > 0 &&
                pendente.trava.await(esperaRespostaMs, TimeUnit.MILLISECONDS)
            if (!respondeu) {
                runOnUiThread {
                    try { pendente.dialogo?.dismiss() } catch (e: Exception) { }
                }
                registrar("Confirmacao sem resposta dentro do prazo")
                return Logic.ResultadoConfirmacao.PRAZO_ESGOTADO
            }
            if (pendente.canceladaPorSessao ||
                (geracao != null && !sessaoOk(geracao))
            ) {
                return Logic.ResultadoConfirmacao.SESSAO_ENCERRADA
            }
            return if (pendente.resposta.get()) {
                Logic.ResultadoConfirmacao.APROVADO
            } else {
                Logic.ResultadoConfirmacao.NEGADO
            }
        } finally {
            // Marca antes de soltar a trava: runnable atrasado do
            // dialogo confere e nao abre orfao. So a propria
            // pendente, nunca a seguinte.
            pendenteRef?.encerrada = true
            if (confirmacaoAtual === pendenteRef) confirmacaoAtual = null
            travaConfirmacao.unlock()
            confirmacoesNaFila.decrementAndGet()
            if (aoTerminar != null) {
                runOnUiThread {
                    try { aoTerminar() } catch (e: Exception) { }
                }
            }
        }
    }

    /** JSON de erro a partir do desfecho da confirmacao. */
    private fun erroConfirmacao(
        resultado: Logic.ResultadoConfirmacao,
        acaoNegada: String,
    ): JSONObject {
        val (erro, tipo) = Logic.erroConfirmacao(resultado, acaoNegada)
            ?: ("confirmacao negada" to "confirmacao_negada")
        return JSONObject().put("ok", false)
            .put("erro", erro).put("erro_tipo", tipo)
    }

    /**
     * Confirmacao assincrona, para callbacks do WebView. Devolve
     * o desfecho inteiro (nao so sim/nao) para o registro nao
     * falsear fila/prazo/sessao como negado; com geracao, fechar
     * a sessao cancela tambem quem esta enfileirado.
     */
    private fun threadConfirmacao(
        pergunta: String,
        geracao: Long? = null,
        aoResponder: (Logic.ResultadoConfirmacao) -> Unit,
    ) {
        try {
            executorConfirmacoes.execute {
                aoResponder(confirmarNaTela(pergunta, geracao))
            }
        } catch (e: RejectedExecutionException) {
            // Fila de confirmacao cheia: desfecho proprio, sem
            // criar thread nova esperando.
            aoResponder(Logic.ResultadoConfirmacao.FILA_CHEIA)
        }
    }

    // ----------------------------------------------------- comandos

    private fun executarComando(
        pedido: JSONObject,
        geracao: Long,
        deadlineMs: Long,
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
        if (webViewIndisponivel) {
            // Sem pagina nesta abertura (0.8.2): erro claro,
            // nunca excecao nem resposta vazia.
            return JSONObject().put("ok", false)
                .put(
                    "erro",
                    "pagina indisponivel nesta abertura " +
                        "(WebView nao nasceu ou modo seguro)",
                )
                .put("erro_tipo", "webview_indisponivel")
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
                "abrir" -> abrir(pedido, geracao, deadlineMs)
                "voltar" -> navegar(geracao, deadlineMs) { view ->
                    if (view.canGoBack()) view.goBack()
                }
                "avancar" -> navegar(geracao, deadlineMs) { view ->
                    if (view.canGoForward()) view.goForward()
                }
                "recarregar" -> navegar(geracao, deadlineMs) { view ->
                    view.reload()
                }
                "ler" -> lerVisivel(
                    Logic.limitarMax(pedido.optInt("max", 6000)),
                    geracao, deadlineMs,
                )
                "extrair" -> extrairComEscalada(pedido, geracao, deadlineMs)
                "ler_rapido" -> lerRapidoComEscalada(pedido, geracao, deadlineMs)
                "clicar" -> clicar(pedido, geracao, deadlineMs)
                "digitar" -> digitar(pedido, geracao, deadlineMs)
                "rolar" -> rolar(pedido, geracao, deadlineMs)
                "captura" -> captura(geracao, deadlineMs)
                "tocar" -> tocar(pedido, geracao, deadlineMs)
                "arrastar" -> arrastar(pedido, geracao, deadlineMs)
                "esperar" -> esperar(pedido, geracao, deadlineMs)
                "enviar" -> enviarFormulario(geracao, deadlineMs = deadlineMs)
                else -> JSONObject().put("ok", false).put("erro", "comando desconhecido")
            }
        } catch (e: StackOverflowError) {
            registrar("Comando falhou: $comando")
            return JSONObject().put("ok", false).put("erro", "falha interna")
                .put("erro_tipo", "falha_interna")
        } catch (e: Exception) {
            // Generico ao chamador, sem mensagem interna.
            registrar("Comando falhou: $comando")
            return JSONObject().put("ok", false).put("erro", "falha interna")
                .put("erro_tipo", "falha_interna")
        } finally {
            travaComandos.unlock()
        }
    }

    /**
     * Enderecos IP das interfaces locais de pe, ou null se nao
     * deu para enumerar (o checklist diz "nao deu para saber"
     * em vez de afirmar Tailscale desligado). So leitura local;
     * o status remoto devolve so o booleano de presenca do
     * 100.x, nunca a lista de enderecos do aparelho.
     */
    private fun enumerarEnderecosLocais(): List<String>? = try {
        val enderecos = mutableListOf<String>()
        val interfaces = java.net.NetworkInterface.getNetworkInterfaces()
        while (interfaces.hasMoreElements()) {
            val rede = interfaces.nextElement()
            if (!rede.isUp) continue
            val ips = rede.inetAddresses
            while (ips.hasMoreElements()) {
                ips.nextElement().hostAddress?.let {
                    enderecos.add(it.substringBefore('%'))
                }
            }
        }
        enderecos
    } catch (e: Exception) {
        null
    }

    // Presenca do 100.x com cache curto: status e chamado com
    // frequencia e enumerar interfaces a cada chamada e custo
    // a toa; 10 s de atraso no diagnostico nao muda decisao.
    // Falha de enumeracao NAO vira false cacheado: devolve null
    // (desconhecido) e nao atualiza o cache, para a proxima
    // chamada tentar de novo em vez de afirmar Tailscale fora.
    @Volatile private var ipTailnetCache: Boolean? = null
    @Volatile private var ipTailnetCacheEmMs: Long = 0L

    private fun ipTailnetPresente(): Boolean? {
        val agora = SystemClock.elapsedRealtime()
        val cache = ipTailnetCache
        if (cache != null && ipTailnetCacheEmMs > 0 &&
            agora - ipTailnetCacheEmMs < 10_000
        ) {
            return cache
        }
        val presente = enumerarEnderecosLocais()?.let {
            Logic.temIpTailnetV4(it)
        } ?: return null
        ipTailnetCache = presente
        ipTailnetCacheEmMs = agora
        return presente
    }

    /**
     * Estado detectavel da notificacao do servico: permissao
     * do app (POST_NOTIFICATIONS nunca pedida em runtime; sem
     * ela, no Android 13+ o aviso fica so em "Apps ativos") E
     * importancia do canal (canal bloqueado nas configuracoes
     * esconde o aviso mesmo com permissao). Canal ainda nao
     * criado = nao bloqueado (nasce com importancia baixa ao
     * subir o servico). DESCONHECIDO se nao deu para ler.
     */
    private fun estadoNotificacao(): Logic.EstadoNotificacao = try {
        val gerente =
            getSystemService(android.app.NotificationManager::class.java)
        when {
            !gerente.areNotificationsEnabled() ->
                Logic.EstadoNotificacao.SEM_PERMISSAO
            gerente.getNotificationChannel(SessaoService.CANAL)
                ?.importance ==
                android.app.NotificationManager.IMPORTANCE_NONE ->
                Logic.EstadoNotificacao.CANAL_BLOQUEADO
            else -> Logic.EstadoNotificacao.VISIVEL
        }
    } catch (e: Exception) {
        Logic.EstadoNotificacao.DESCONHECIDO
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
            .put("webview_indisponivel", webViewIndisponivel)
            .put("modo_seguro_arranque", modoSeguroArranque)
            .put("abas", contagemAbasCache)
            .put("aba_ativa", indiceAtivaCache + 1)
            .put("nucleo_rust", Core.nativoCarregado())
            .put(
                "toques_incorporados_sem_confirmacao",
                sessao.toquesIncorporadosPermitidos,
            )
            // Nome do escopo novo (0.3.5); o campo acima fica
            // por compatibilidade, mesmo valor.
            .put(
                "delegacao_sem_confirmacao",
                sessao.toquesIncorporadosPermitidos,
            )
            .put("servico_ativo", SessaoService.ativo)
            .apply {
                // Desconhecido (falha ao enumerar interfaces) e
                // null + ip_tailnet_conhecido=false, nunca false
                // afirmando Tailscale desligado.
                val ipTailnet = ipTailnetPresente()
                put(
                    "ip_tailnet_presente",
                    ipTailnet ?: JSONObject.NULL,
                )
                put("ip_tailnet_conhecido", ipTailnet != null)
            }
    }

    private fun abrir(pedido: JSONObject, geracao: Long, deadlineMs: Long): JSONObject {
        val url = Logic.normalizarEndereco(pedido.optString("url"), postel = false)
        if (!Logic.urlPermitida(url) || !dnsPublicoComCache(url)) {
            // Tentativa bloqueada antes de carregar: invalida a
            // segurada da aba ativa, como no endereco manual.
            // Sessao que morreu durante a checagem de DNS nao
            // cancela segurada manual do Sandro.
            if (sessaoOk(geracao)) invalidarSeguradaAtiva()
            return JSONObject().put("ok", false).put("erro_tipo", "bloqueio")
                .put("erro", "URL fora do permitido (so http/https publico)")
        }
        if (!sessaoOk(geracao)) return erroSessao()
        val abaAlvo = abaAtiva
        val viewAlvo = abaAlvo.view
        // loadUrl postado recheca sessao/deadline/cancelamento
        // dentro do runnable: nao abre orfao depois da falha.
        val postagem = executarNaUiSeVale(
            geracao, deadlineMs,
            aindaVale = { abaAindaVale(abaAlvo, viewAlvo) },
        ) {
            // LoadUrl direto de comando e navegacao nova: cancela
            // a segurada esperando DNS desta aba.
            abaAlvo.geracaoNavegacao.novaNavegacao()
            viewAlvo.loadUrl(url)
        }
        erroPostagem(postagem, "abertura")?.let { return it }
        registrar("Ginga abriu ${Logic.urlParaRegistro(url)}")
        esperarCarregar(Logic.limitarTimeoutMs(pedido.optLong("timeout_ms", 20_000)), deadlineMs)
        return JSONObject().put("ok", true).put("modo", 3)
            .put("url", Logic.urlSemUserinfoFragmento(urlAtual))
            .put("titulo", tituloAtual.take(300))
            .put("carregando", carregando)
    }

    private fun navegar(geracao: Long, deadlineMs: Long, acao: (WebView) -> Unit): JSONObject {
        if (!sessaoOk(geracao)) return erroSessao()
        val abaAlvo = abaAtiva
        val viewAlvo = abaAlvo.view
        val postagem = executarNaUiSeVale(
            geracao, deadlineMs,
            aindaVale = { abaAindaVale(abaAlvo, viewAlvo) },
        ) {
            abaAlvo.geracaoNavegacao.novaNavegacao()
            acao(viewAlvo)
        }
        erroPostagem(postagem, "navegacao")?.let { return it }
        esperarCarregar(15_000, deadlineMs)
        registrar("Ginga navegou para ${Logic.urlParaRegistro(urlAtual)}")
        return JSONObject().put("ok", true)
            .put("url", Logic.urlSemUserinfoFragmento(urlAtual))
            .put("titulo", tituloAtual.take(300))
    }

    /**
     * Espera a pagina carregar, sem cruzar o deadline do comando
     * menos a margem de resposta: depois de uma acao que ja
     * aconteceu (toque, clique, envio), estourar o prazo e
     * devolver 504 faria o cliente repetir a acao. Todo comando
     * carrega o deadline real; nao ha caminho sem deadline.
     */
    private fun esperarCarregar(
        timeoutMs: Long,
        deadlineMs: Long,
    ) {
        val esperaMs = Logic.esperaAteDeadlineMs(
            timeoutMs, deadlineMs, System.currentTimeMillis(),
        )
        val fim = System.currentTimeMillis() + esperaMs
        // Da um instante para o carregamento comecar, se couber.
        if (esperaMs > 350) Thread.sleep(350)
        while (carregando && System.currentTimeMillis() < fim) {
            Thread.sleep(minOf(200L, fim - System.currentTimeMillis()).coerceAtLeast(1L))
        }
    }

    /** Modo 1 (Rust) com subida automatica para o modo 2 se falhar. */
    private fun extrairComEscalada(
        pedido: JSONObject, geracao: Long, deadlineMs: Long,
    ): JSONObject {
        val url = Logic.normalizarEndereco(pedido.optString("url"), postel = false)
        val max = Logic.limitarMax(pedido.optInt("max", 6000))
        if (!Logic.urlPermitida(url)) {
            return JSONObject().put("ok", false).put("modo", 1)
                .put("erro_tipo", "bloqueio")
                .put("erro", "URL fora do permitido (so http/https publico)")
        }
        if (!sessaoOk(geracao)) return erroSessao()
        if (Logic.deadlineUtilEstourado(deadlineMs, System.currentTimeMillis())) {
            return erroPrazo("extracao nao comecou")
        }
        registrar("Ginga extraiu (modo 1) ${Logic.urlParaRegistro(url)}")
        // Limite: a chamada do modo 1 ja em curso (rede/Rust) nao
        // e interrompida no meio; o que nao acontece e escalar
        // para o modo 2 depois do prazo/sessao encerrada.
        val resultado = Core.extrair(url, max)
        if (resultado.optBoolean("ok") || !pedido.optBoolean("escalar", true) ||
            resultado.optString("erro_tipo") == "bloqueio"
        ) {
            return resultado
        }
        if (!sessaoOk(geracao)) return erroSessao()
        if (Logic.deadlineUtilEstourado(deadlineMs, System.currentTimeMillis())) {
            return erroPrazo("escalada para o modo 2 nao comecou")
        }
        val modo2 = lerRapido(url, max, geracao, deadlineMs)
        modo2.put("escalou_de", "modo 1 sem texto")
        return modo2
    }

    /** Modo 2 com subida para o modo 3 se o texto vier vazio. */
    private fun lerRapidoComEscalada(
        pedido: JSONObject, geracao: Long, deadlineMs: Long,
    ): JSONObject {
        val url = Logic.normalizarEndereco(pedido.optString("url"), postel = false)
        val max = Logic.limitarMax(pedido.optInt("max", 6000))
        if (!Logic.urlPermitida(url)) {
            // Tentativa bloqueada antes de carregar no modo 2:
            // invalida a segurada rapida anterior.
            if (sessaoOk(geracao)) geracaoNavegacaoRapida.invalidar()
            return JSONObject().put("ok", false).put("modo", 2)
                .put("erro_tipo", "bloqueio")
                .put("erro", "URL fora do permitido (so http/https publico)")
        }
        val resultado = lerRapido(url, max, geracao, deadlineMs)
        if (!resultado.optBoolean("ok")) return resultado
        val texto = resultado.optJSONObject("pagina")?.optString("texto").orEmpty()
        if (texto.length >= 120 || !pedido.optBoolean("escalar", true)) {
            return resultado
        }
        if (!sessaoOk(geracao)) return erroSessao()
        if (Logic.deadlineUtilEstourado(deadlineMs, System.currentTimeMillis())) {
            return erroPrazo("escalada para o modo 3 nao comecou")
        }
        registrar("Modo 2 veio vazio; subindo para interacao visivel (modo 3)")
        // Deadline real da escalada: abrir sem deadline
        // (MAX_VALUE) deixava a abertura orfa apos o 504.
        val abertura = abrir(JSONObject().put("url", url), geracao, deadlineMs)
        if (!abertura.optBoolean("ok")) return abertura
        val leitura = lerVisivel(max, geracao, deadlineMs)
        leitura.put("escalou_de", "modo 2 sem texto")
        leitura.put("abertura", abertura)
        return leitura
    }

    /** Modo 2: WebView fora da tela, sem imagens/midia/fontes/rastreadores. */
    private fun lerRapido(
        url: String, max: Int, geracao: Long, deadlineMs: Long,
    ): JSONObject {
        if (!Logic.urlPermitida(url) || !dnsPublicoComCache(url)) {
            if (sessaoOk(geracao)) geracaoNavegacaoRapida.invalidar()
            return JSONObject().put("ok", false).put("modo", 2)
                .put("erro_tipo", "bloqueio")
                .put("erro", "URL fora do permitido (so http/https publico)")
        }
        if (!sessaoOk(geracao)) return erroSessao()
        // loadUrl do modo 2 recheca sessao/deadline/cancelamento
        // dentro do runnable, como o da aba visivel.
        val postagem = executarNaUiSeVale(geracao, deadlineMs) {
            val rapido = webViewRapido ?: criarWebViewRapido().also { webViewRapido = it }
            carregandoRapido = true
            // LoadUrl direto do modo 2 e navegacao nova: cancela a
            // segurada esperando DNS da leitura anterior.
            geracaoNavegacaoRapida.novaNavegacao()
            rapido.loadUrl(url)
        }
        erroPostagem(postagem, "leitura rapida")?.let {
            limparWebViewRapido()
            return it.put("modo", 2)
        }
        registrar("Ginga leu rapido (modo 2) ${Logic.urlParaRegistro(url)}")
        val fim = System.currentTimeMillis() + Logic.esperaAteDeadlineMs(
            25_000, deadlineMs, System.currentTimeMillis(),
        )
        if (fim > System.currentTimeMillis()) Thread.sleep(350)
        while (carregandoRapido && System.currentTimeMillis() < fim) {
            Thread.sleep(
                minOf(200L, fim - System.currentTimeMillis()).coerceAtLeast(1L)
            )
        }
        val viewRapido = webViewRapido
        val pagina = try {
            avaliarJs(
                viewRapido, JS_EXTRAIR(max), geracao, deadlineMs,
                aindaVale = { webViewRapido === viewRapido },
            )
        } finally {
            // Leitura terminou: para e esvazia a pagina do modo 2.
            limparWebViewRapido()
        }
        if (pagina.has("erro") || !pagina.has("elementos")) {
            limparMapa()
            return JSONObject().put("ok", false).put("modo", 2)
                .put("erro", pagina.optString("erro", "leitura da pagina falhou"))
                .put(
                    "erro_tipo",
                    pagina.optString("erro_tipo", "falha_interna"),
                )
        }
        // Saneia ANTES de guardar o mapa: mapa nao guarda elemento
        // alem do teto nem rotulo sem teto de pagina hostil.
        val saneada = sanitizarPagina(pagina, modo = 2, maxTexto = max)
        guardarMapa(saneada, 2, url, abaId = -1L)
        return JSONObject().put("ok", true).put("modo", 2)
            .put("url", Logic.urlSemUserinfoFragmento(url))
            .put("pagina", saneada)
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
                return decidirNavegacaoPrincipal(
                    url, rapido = true,
                    framePrincipal = pedido?.isForMainFrame ?: true,
                )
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

            override fun onReceivedHttpAuthRequest(
                view: WebView?,
                handler: HttpAuthHandler?,
                host: String?,
                realm: String?,
            ) {
                handler?.cancel()
                carregandoRapido = false
            }

            override fun onReceivedClientCertRequest(
                view: WebView?,
                pedido: android.webkit.ClientCertRequest?,
            ) {
                pedido?.cancel()
                carregandoRapido = false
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
     * Teto/esquema no que a leitura devolve, com lista fechada de
     * campos: titulo, URL sem userinfo/fragmento, texto ate o max
     * pedido, ate MAX_ELEMENTOS_PAGINA elementos com campos
     * tetados e href so http/https. Pagina hostil que adultera
     * JSON.stringify/slice pode devolver texto/elementos/campo
     * gigante ou campo desconhecido enorme: aqui corta e sinaliza
     * (truncado/elementos_truncado), nunca repassa sem teto. O JS
     * ja nunca devolve value de campo; aqui e o cinto.
     */
    private fun sanitizarPagina(
        pagina: JSONObject,
        modo: Int = 3,
        maxTexto: Int = 6_000,
    ): JSONObject {
        val (texto, textoTruncadoAqui) = Logic.limitarTextoPagina(
            pagina.optString("texto"), maxTexto,
        )
        val elementosBrutos = pagina.optJSONArray("elementos")
        val totalElementos = elementosBrutos?.length() ?: 0
        val elementos = org.json.JSONArray()
        if (elementosBrutos != null) {
            for (i in 0 until totalElementos) {
                if (elementos.length() >= Logic.MAX_ELEMENTOS_PAGINA) break
                val bruto = elementosBrutos.optJSONObject(i) ?: continue
                val item = JSONObject()
                    .put("id", bruto.optString("id").take(20))
                    .put("tipo", bruto.optString("tipo").take(30))
                    .put("texto", bruto.optString("texto").take(80))
                    .put("na_tela", bruto.optBoolean("na_tela"))
                val href = bruto.optString("href").take(2_048)
                if (href.isNotBlank() && Logic.hrefPermitido(href)) {
                    item.put("href", Logic.urlSemUserinfoFragmento(href))
                }
                bruto.optString("campo").take(30).takeIf { it.isNotBlank() }
                    ?.let { item.put("campo", it) }
                bruto.optString("dica").take(60).takeIf { it.isNotBlank() }
                    ?.let { item.put("dica", it) }
                elementos.put(item)
            }
        }
        // Janelas incorporadas: contagens saneadas e dica de
        // captura+tocar quando ha janela visivel nao enxergada (ou
        // contagem truncada sem visivel ate o teto). Campo sempre
        // presente, mesmo se o JS nao trouxer. "sem_acesso" e o
        // rotulo honesto: contentDocument nulo pode ser outra
        // origem, janela isolada por sandbox ou documento ainda
        // inacessivel; "outra_origem" fica como apelido do mesmo
        // numero, por compatibilidade.
        val janelas = pagina.optJSONObject("janelas_incorporadas")
            ?: JSONObject()
        val visiveis = Logic.limitarContagemJanelas(janelas.optInt("visiveis"))
        val semAcesso = Logic.limitarContagemJanelas(
            janelas.optInt("sem_acesso", janelas.optInt("outra_origem"))
        ).coerceAtMost(visiveis)
        val contagemTruncada = janelas.optBoolean("contagem_truncada")
        val saneadas = JSONObject()
            .put(
                "total",
                Logic.limitarContagemJanelas(janelas.optInt("total"))
                    .coerceAtLeast(visiveis),
            )
            .put("visiveis", visiveis)
            .put("sem_acesso", semAcesso)
            .put("outra_origem", semAcesso)
            .put("mesma_origem", visiveis - semAcesso)
            .put("contagem_truncada", contagemTruncada)
        Logic.dicaJanelasIncorporadas(
            visiveis, semAcesso,
            modoRapido = modo == 2,
            contagemTruncada = contagemTruncada,
        )?.let { dica ->
            saneadas.put("dica", dica)
        }
        return JSONObject()
            .put("titulo", pagina.optString("titulo").take(300))
            .put(
                "url",
                Logic.urlSemUserinfoFragmento(
                    pagina.optString("url").take(2_048)
                ),
            )
            .put("texto", texto)
            .put(
                "texto_total",
                pagina.optInt("texto_total").coerceIn(0, 10_000_000)
                    .coerceAtLeast(texto.length),
            )
            .put(
                "truncado",
                pagina.optBoolean("truncado") || textoTruncadoAqui,
            )
            .put("elementos", elementos)
            .put(
                "elementos_truncado",
                Logic.elementosPaginaTruncados(
                    totalElementos,
                    pagina.optBoolean("elementos_truncado"),
                ),
            )
            .put("janelas_incorporadas", saneadas)
    }

    /** Modo 3: leitura da pagina visivel, com IDs curtos de elemento. */
    private fun lerVisivel(max: Int, geracao: Long, deadlineMs: Long): JSONObject {
        if (!sessaoOk(geracao)) return erroSessao()
        // Aba, view e URL capturados na decisao: o JS recheca a aba
        // dentro do runnable e o mapa de IDs fica vinculado a ESTA
        // aba/URL, nao a que estiver ativa quando a resposta voltar
        // (trocar de aba no meio nao cola os IDs na aba errada).
        val abaAlvo = abaAtiva
        val viewAlvo = abaAlvo.view
        val urlAlvo = abaAlvo.url
        val pagina = avaliarJs(
            viewAlvo, JS_EXTRAIR(max), geracao, deadlineMs,
            aindaVale = { abaAindaVale(abaAlvo, viewAlvo) },
        )
        if (pagina.has("erro") || !pagina.has("elementos")) {
            limparMapa()
            return JSONObject().put("ok", false).put("modo", 3)
                .put("erro", pagina.optString("erro", "leitura da pagina falhou"))
                .put(
                    "erro_tipo",
                    pagina.optString("erro_tipo", "falha_interna"),
                )
        }
        registrar("Ginga leu a pagina visivel ${Logic.urlParaRegistro(urlAlvo)}")
        val saneada = sanitizarPagina(pagina, modo = 3, maxTexto = max)
        guardarMapa(saneada, 3, urlAlvo, abaId = abaAlvo.id)
        return JSONObject().put("ok", true).put("modo", 3)
            .put("url", Logic.urlSemUserinfoFragmento(urlAlvo))
            .put("pagina", saneada)
    }

    private fun limparMapa() {
        mapaElementos = emptyMap()
        origemMapa = 3
        urlMapa = ""
        abaMapa = -1L
    }

    /**
     * Id de elemento so vale na aba/url da leitura que o gerou
     * (modo 3). Id de outra aba nao clica em silencio aqui.
     */
    private fun idValidoNaAbaAtiva(id: String): Boolean =
        id.isBlank() || origemMapa == 2 ||
            (id in mapaElementos && urlMapa == urlAtual &&
                abaMapa == estadoAbas.ativaId)

    /**
     * Guarda o mapa vinculado a aba/URL capturadas na leitura
     * ([abaId] -1 no modo 2, que nao e aba nenhuma): id so vale
     * onde foi lido.
     */
    private fun guardarMapa(
        pagina: JSONObject, origem: Int, url: String, abaId: Long,
    ) {
        val elementos = pagina.optJSONArray("elementos")
        if (elementos == null) {
            limparMapa()
            return
        }
        val mapa = mutableMapOf<String, String>()
        for (i in 0 until elementos.length()) {
            if (mapa.size >= Logic.MAX_ELEMENTOS_PAGINA) break
            val item = elementos.optJSONObject(i) ?: continue
            // Rotulo guardado: texto, ou a dica (placeholder) do
            // campo — e contra ele que a transferencia confere.
            mapa[item.optString("id").take(20)] =
                item.optString("texto").take(80)
                    .ifBlank { item.optString("dica").take(60) }
        }
        mapaElementos = mapa
        origemMapa = origem
        urlMapa = url
        abaMapa = abaId
    }

    /**
     * ID vindo da leitura rapida (modo 2) nao existe na pagina
     * visivel: abre a mesma URL na tela e rele para reconstruir os
     * IDs na mesma ordem ANTES de resolver/confirmar o alvo.
     * Devolve false se a sessao caiu ou o destino foi bloqueado.
     */
    /**
     * Resultado da transferencia: [ok] falso = sessao/bloqueio/
     * prazo (com [falha] tipada para devolver ao cliente);
     * [rotuloGuardado] nao-nulo = houve transferencia e o rotulo
     * real tem de bater com o da leitura do modo 2.
     *
     * Limite declarado: mesma URL nao prova mesmo conteudo. Se a
     * pagina trocou o conteudo sob a mesma URL entre a leitura do
     * modo 2 e a acao (SPA, sessao, teste A/B), a transferencia
     * rele o DOM atual e confere o rotulo — rotulo igual nao prova
     * mesmo elemento nem mesmo destino. A confirmacao sobre o
     * elemento real cobre a acao sensivel; a nao-sensivel pode
     * acertar elemento homonimo trocado. Idem id do modo 3 na
     * mesma aba/URL.
     */
    private data class Transferencia(
        val ok: Boolean,
        val rotuloGuardado: String?,
        val falha: JSONObject? = null,
    )

    private fun prepararIdVisivel(
        id: String, geracao: Long, deadlineMs: Long,
    ): Transferencia {
        if (id.isBlank() || origemMapa != 2 || urlMapa.isBlank()) {
            return Transferencia(true, null)
        }
        val guardado = mapaElementos[id].orEmpty()
        if (!Logic.urlPermitida(urlMapa) || !dnsPublicoComCache(urlMapa)) {
            return Transferencia(
                false, null,
                JSONObject().put("ok", false).put("erro_tipo", "bloqueio")
                    .put("erro", "URL fora do permitido (so http/https publico)"),
            )
        }
        if (!sessaoOk(geracao)) return Transferencia(false, null, erroSessao())
        if (urlAtual != urlMapa) {
            val abaAlvo = abaAtiva
            val viewAlvo = abaAlvo.view
            val destino = urlMapa
            // loadUrl da transferencia recheca dentro do
            // runnable: nao carrega orfao apos falha/sessao.
            val postagem = executarNaUiSeVale(
                geracao, deadlineMs,
                aindaVale = { abaAindaVale(abaAlvo, viewAlvo) },
            ) {
                abaAlvo.geracaoNavegacao.novaNavegacao()
                viewAlvo.loadUrl(destino)
            }
            erroPostagem(postagem, "transferencia")?.let {
                return Transferencia(false, null, it)
            }
            registrar("Transferindo acao do modo 2 para a tela visivel")
            esperarCarregar(20_000, deadlineMs)
        }
        if (!sessaoOk(geracao)) return Transferencia(false, null, erroSessao())
        val leitura = lerVisivel(Logic.limitarMax(6000), geracao, deadlineMs)
        if (!leitura.optBoolean("ok")) {
            return Transferencia(false, null, leitura)
        }
        return if (sessaoOk(geracao)) {
            Transferencia(true, guardado)
        } else {
            Transferencia(false, null, erroSessao())
        }
    }

    /**
     * Clique em duas fases, vinculado ao elemento real:
     * 1) resolve o alvo na pagina visivel (transferindo do modo 2
     *    antes, conferindo o rotulo guardado) e le TODOS os
     *    candidatos de rotulo, id/name/class e o destino efetivo
     *    do form se for submit;
     * 2) se sensivel (inclui rotulo vazio e genericos), confirma
     *    sobre o elemento real, mostrando divergencia de
     *    formAction — exceto com a delegacao da sessao ligada
     *    (0.3.5), que libera clique sensivel dentro da pagina
     *    sem confirmar cada um; botao submit confirma sempre;
     * 3) clica no mesmo elemento revalidando rotulo e destino.
     * Limite honesto: pagina hostil pode adulterar o que a
     * confirmacao mostra (o JS le o DOM que ela controla).
     */
    private fun clicar(
        pedido: JSONObject,
        geracao: Long,
        deadlineMs: Long,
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
        val transferencia = prepararIdVisivel(id, geracao, deadlineMs)
        if (!transferencia.ok) return transferencia.falha ?: erroSessao()
        val abaAlvo = abaAtiva
        val viewAlvo = abaAlvo.view
        val alvo = avaliarJs(
            viewAlvo, JS_RESOLVER_CLIQUE(id, texto), geracao, deadlineMs,
            aindaVale = { abaAindaVale(abaAlvo, viewAlvo) },
        )
        if (!alvo.optBoolean("ok")) {
            val erro = alvo.optString("erro", "elemento nao encontrado").take(300)
            val resposta = JSONObject().put("ok", false).put("erro", erro)
            if (erro.contains("elemento nao encontrado")) {
                // Pode viver numa janela incorporada cross-origin
                // (modal da Epic): leitura nao enxerga, clique por
                // texto nao alcanca; captura + tocar alcanca.
                resposta.put("erro_tipo", "elemento_nao_encontrado")
                    .put(
                        "dica",
                        "se o elemento esta numa janela incorporada, " +
                            "use captura para ver, tocar ou arrastar (x/y 0-1000)",
                    )
            }
            return resposta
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
        val hrefReal = alvo.optString("href").take(2_048)
        val tipoReal = alvo.optString("tipo").take(30)
        val rotulosReais = mutableListOf<String>()
        alvo.optJSONArray("rotulos")?.let { lista ->
            for (i in 0 until minOf(lista.length(), 20)) {
                rotulosReais.add(lista.optString(i).take(120))
            }
        }
        val acaoEfetiva = alvo.optString("form_acao_efetiva").take(2_048)
        val metodoEfetivo = alvo.optString("form_metodo_efetivo").take(10)
        val acaoForm = alvo.optString("form_acao").take(2_048)
        // Retrato completo da resolucao: o JS do clique
        // recalcula todos estes campos no instante do clique e
        // aborta se algo mudou (mutacao button->submit,
        // aria-label/href virando sensivel), inclusive no
        // caminho delegado — interruptor nao libera submit
        // mutado, ele nem clica.
        val retrato = Logic.RetratoClique(
            rotulos = rotulosReais,
            href = hrefReal,
            tipo = tipoReal,
            identidade = alvo.optString("identidade").take(200),
            acaoEfetiva = acaoEfetiva,
            metodoEfetivo = metodoEfetivo,
        )
        // Botao submit (e input de imagem, que tambem envia) e
        // enviar formulario disfarcado de clique: confirma
        // sempre, mesmo com a delegacao ligada. form_acao_
        // efetiva so vem preenchida para submit, entao ela
        // tambem marca submit se o tipo vier estranho.
        val ehSubmit = Logic.ehSubmitClique(tipoReal, acaoEfetiva)
        val sensivel = Logic.cliqueSensivelRetrato(retrato)
        // 0.3.5: com o interruptor da sessao ligado, clique
        // sensivel dentro da pagina (Obter/Adicionar/Aceito...)
        // nao pede confirmacao individual — a autorizacao e a
        // sessao + interruptor. Submit continua confirmando
        // sempre (Logic.cliquePrecisaConfirmacao).
        val liberadoPelaDelegacao = sensivel && !ehSubmit &&
            sessao.toquesIncorporadosPermitidos
        if (Logic.cliquePrecisaConfirmacao(
                sensivel, ehSubmit, sessao.toquesIncorporadosPermitidos,
            )
        ) {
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
            val confirmacao = confirmarNaTela(
                "O Ginga quer clicar em " +
                    "\"${rotuloReal.ifBlank { "(sem rotulo)" }}\" na pagina " +
                    "\"${abaAlvo.titulo.take(120)}\" (${Logic.hostDaUrl(abaAlvo.url) ?: "sem site"}).$destino\n\nClicar?",
                geracao, deadlineMs,
            )
            registrar(
                "Clique sensivel " +
                    if (confirmacao == Logic.ResultadoConfirmacao.APROVADO) {
                        "aprovado"
                    } else {
                        "nao aprovado ($confirmacao)"
                    }
            )
            if (confirmacao != Logic.ResultadoConfirmacao.APROVADO) {
                return erroConfirmacao(confirmacao, "clique negado na tela")
            }
        }
        if (!sessaoOk(geracao)) return erroSessao()
        if (!abaAindaVale(abaAlvo, viewAlvo)) {
            return JSONObject().put("ok", false)
                .put("erro", "aba trocou durante o clique; nada clicado")
                .put("erro_tipo", "aba_trocou")
        }
        // Delegacao desligada entre a decisao e o clique: a base
        // da liberacao caiu, nao clica sem confirmar. (JS ja
        // submetido ao motor nao se recolhe; a trava cobre tudo
        // que ainda nao foi submetido, como no tocar.)
        if (liberadoPelaDelegacao &&
            !sessao.toquesIncorporadosPermitidos
        ) {
            registrar(
                "Clique sensivel recusado: delegacao desligada " +
                    "durante o clique"
            )
            return JSONObject().put("ok", false)
                .put(
                    "erro",
                    "delegacao desligada durante o clique; nada clicado",
                )
                .put("erro_tipo", "sessao_encerrada")
        }
        val resultado = sanearResultadoAcao(
            avaliarJs(
                viewAlvo,
                JS_CLICAR_CONFIRMADO(id, texto, retrato),
                geracao, deadlineMs,
                aindaVale = { abaAindaVale(abaAlvo, viewAlvo) },
            ),
            "clicou",
        )
        registrar(
            when {
                resultado.optBoolean("ok") && liberadoPelaDelegacao ->
                    "Clique sensivel executado sem confirmar " +
                        "(delegacao da sessao) em " +
                        (Logic.hostDaUrl(abaAlvo.url) ?: "sem site")
                resultado.optBoolean("ok") ->
                    "Ginga clicou num elemento da pagina"
                else ->
                    "Clique nao confirmado (" +
                        resultado.optString("erro_tipo", "falha") + ")"
            }
        )
        esperarCarregar(8_000, deadlineMs)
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
        deadlineMs: Long,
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
        val transferencia = prepararIdVisivel(id, geracao, deadlineMs)
        if (!transferencia.ok) return transferencia.falha ?: erroSessao()
        val abaAlvo = abaAtiva
        val viewAlvo = abaAlvo.view
        val campo = avaliarJs(
            viewAlvo, JS_RESOLVER_CAMPO(id, rotulo), geracao, deadlineMs,
            aindaVale = { abaAindaVale(abaAlvo, viewAlvo) },
        )
        if (!campo.optBoolean("ok")) {
            return JSONObject().put("ok", false)
                .put("erro", campo.optString("erro", "campo nao encontrado").take(300))
        }
        val tipo = campo.optString("tipo").take(30)
        val autocomplete = campo.optString("autocomplete").take(60)
        val nomeCampo = campo.optString("nome").take(80)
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
        // Retrato completo do campo: o JS da digitacao
        // recalcula tipo/autocomplete/nome/dicas no instante de
        // digitar e aborta se algo mudou (campo virando
        // sensivel entre resolver e digitar nao recebe valor
        // sem confirmacao).
        val retratoCampo = Logic.RetratoCampo(
            tipo = tipo,
            autocomplete = autocomplete,
            nome = nomeCampo,
            placeholder = campo.optString("placeholder").take(80),
            aria = campo.optString("aria").take(80),
            label = campo.optString("label").take(80),
            rotulo = campo.optString("rotulo").take(80),
        )
        if (Logic.campoSensivelRetrato(retratoCampo)) {
            val confirmacao = confirmarNaTela(
                "O Ginga quer digitar no campo sensivel \"$rotuloCampo\" " +
                    "(${tipo.ifBlank { "campo" }}) da pagina " +
                    "\"${abaAlvo.titulo.take(120)}\" (${Logic.hostDaUrl(abaAlvo.url) ?: "sem site"}).\n\nDigitar?",
                geracao, deadlineMs,
            )
            registrar(
                "Digitacao sensivel " +
                    if (confirmacao == Logic.ResultadoConfirmacao.APROVADO) {
                        "aprovada"
                    } else {
                        "nao aprovada ($confirmacao)"
                    }
            )
            if (confirmacao != Logic.ResultadoConfirmacao.APROVADO) {
                return erroConfirmacao(confirmacao, "digitacao negada na tela")
            }
        }
        if (!sessaoOk(geracao)) return erroSessao()
        if (!abaAindaVale(abaAlvo, viewAlvo)) {
            return JSONObject().put("ok", false)
                .put("erro", "aba trocou durante a digitacao; nada digitado")
                .put("erro_tipo", "aba_trocou")
        }
        val resultado = sanearResultadoAcao(
            avaliarJs(
                viewAlvo, JS_DIGITAR_CONFIRMADO(id, rotulo, retratoCampo, valor),
                geracao, deadlineMs,
                aindaVale = { abaAindaVale(abaAlvo, viewAlvo) },
            ),
            "campo",
        )
        // Registro sem o valor digitado: senha nunca entra no log.
        registrar(
            if (resultado.optBoolean("ok")) {
                "Ginga digitou num campo da pagina"
            } else {
                "Digitacao nao confirmada (" +
                    resultado.optString("erro_tipo", "falha") + ")"
            }
        )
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
        deadlineMs: Long,
    ): JSONObject {
        val abaAlvo = abaAtiva
        val viewAlvo = abaAlvo.view
        val form = avaliarJs(
            viewAlvo, JS_RESOLVER_FORM(idCampo, rotuloCampo),
            geracao, deadlineMs,
            aindaVale = { abaAindaVale(abaAlvo, viewAlvo) },
        )
        if (!form.optBoolean("ok")) {
            return JSONObject().put("ok", false)
                .put("erro", form.optString("erro", "nenhum formulario visivel na pagina").take(300))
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
        val confirmacao = confirmarNaTela(
            "O Ginga quer enviar o formulario da pagina " +
                "\"${abaAlvo.titulo.take(120)}\" (${Logic.hostDaUrl(abaAlvo.url) ?: "sem site"})." +
                (if (rotuloBotao.isNotBlank()) "\nBotao: \"$rotuloBotao\"" else "") +
                "\n\nMetodo: $metodo\nDestino: $destino$divergencia\n\nEnviar?",
            geracao, deadlineMs,
        )
        registrar(
            "Envio de formulario " +
                if (confirmacao == Logic.ResultadoConfirmacao.APROVADO) {
                    "aprovado"
                } else {
                    "nao aprovado ($confirmacao)"
                }
        )
        if (confirmacao != Logic.ResultadoConfirmacao.APROVADO) {
            return erroConfirmacao(confirmacao, "envio negado na tela")
        }
        if (!sessaoOk(geracao)) return erroSessao()
        if (!abaAindaVale(abaAlvo, viewAlvo)) {
            return JSONObject().put("ok", false)
                .put("erro", "aba trocou durante o envio; nada enviado")
                .put("erro_tipo", "aba_trocou")
        }
        val resultado = sanearResultadoAcao(
            avaliarJs(
                viewAlvo,
                JS_ENVIAR_CONFIRMADO(
                    idCampo, rotuloCampo,
                    metodo.lowercase(), form.optString("acao_efetiva").take(2_048),
                    rotuloBotao,
                ),
                geracao, deadlineMs,
                aindaVale = { abaAindaVale(abaAlvo, viewAlvo) },
            ),
            "via",
        )
        registrar(
            if (resultado.optBoolean("ok")) {
                "Ginga enviou o formulario"
            } else {
                "Envio nao confirmado (" +
                    resultado.optString("erro_tipo", "falha") + ")"
            }
        )
        esperarCarregar(12_000, deadlineMs)
        resultado.put("url", Logic.urlSemUserinfoFragmento(urlAtual))
        resultado.put("titulo", tituloAtual.take(300))
        return resultado
    }

    private fun rolar(
        pedido: JSONObject, geracao: Long, deadlineMs: Long,
    ): JSONObject {
        if (!sessaoOk(geracao)) return erroSessao()
        val dy = pedido.optInt("dy", 800).coerceIn(-20_000, 20_000)
        val script = "window.scrollBy(0, $dy); JSON.stringify({ok:true,y:window.scrollY})"
        val abaAlvo = abaAtiva
        val viewAlvo = abaAlvo.view
        val resultado = sanearResultadoAcao(
            avaliarJs(
                viewAlvo, script, geracao, deadlineMs,
                aindaVale = { abaAindaVale(abaAlvo, viewAlvo) },
            ),
            "y",
        )
        if (resultado.optBoolean("ok")) registrar("Ginga rolou a pagina")
        return resultado
    }

    private fun esperar(
        pedido: JSONObject, geracao: Long, deadlineMs: Long,
    ): JSONObject {
        val texto = pedido.optString("texto").take(500)
        val id = pedido.optString("id").take(20)
        val timeout = Logic.limitarTimeoutMs(pedido.optLong("timeout_ms", 15_000))
        // O fim nunca cruza o deadline do comando menos a margem:
        // esperar alem dele responderia 504 sem desfecho util.
        val fim = System.currentTimeMillis() + Logic.esperaAteDeadlineMs(
            timeout, deadlineMs, System.currentTimeMillis(),
        )
        val abaAlvo = abaAtiva
        val viewAlvo = abaAlvo.view
        while (System.currentTimeMillis() < fim) {
            if (!sessaoOk(geracao)) return erroSessao()
            if (!abaAindaVale(abaAlvo, viewAlvo)) {
                return JSONObject().put("ok", false)
                    .put("erro", "aba trocou durante a espera")
                    .put("erro_tipo", "aba_trocou")
            }
            if (!carregando) {
                val script = """
                    (function(){
                      ${if (id.isNotBlank()) "if ((window.__ginga||{})[${JSONObject.quote(id)}]) return 'sim';" else ""}
                      ${if (texto.isNotBlank()) "if (document.body && document.body.innerText.toLowerCase().indexOf(${JSONObject.quote(texto.lowercase())})>=0) return 'sim';" else ""}
                      return 'nao';
                    })()
                """.trimIndent()
                val achou = avaliarJsTexto(
                    viewAlvo, script, geracao, deadlineMs,
                    aindaVale = { abaAindaVale(abaAlvo, viewAlvo) },
                )
                if (achou == "sim" || (texto.isBlank() && id.isBlank())) {
                    return JSONObject().put("ok", true)
                        .put("url", Logic.urlSemUserinfoFragmento(urlAtual))
                        .put("titulo", tituloAtual.take(300))
                }
            }
            Thread.sleep(
                minOf(400L, fim - System.currentTimeMillis()).coerceAtLeast(1L)
            )
        }
        if (!sessaoOk(geracao)) return erroSessao()
        return JSONObject().put("ok", false)
            .put("erro", "tempo esgotado esperando")
            .put("erro_tipo", "prazo_esgotado")
    }

    private fun captura(geracao: Long, deadlineMs: Long): JSONObject {
        if (!sessaoOk(geracao)) return erroSessao()
        val abaAlvo = abaAtiva
        val viewAlvo = abaAlvo.view
        val referencia = AtomicReference<Bitmap>()
        val desistiu = AtomicBoolean(false)
        // Desenho postado recheca sessao/deadline/cancelamento
        // dentro do runnable: captura nao acontece orfa depois de
        // a sessao fechar ou a espera estourar. Na UI so desenha e
        // reduz; Bitmap.compress e @WorkerThread e roda no
        // executorCaptura, depois da postagem.
        val postagem = executarNaUiSeVale(
            geracao, deadlineMs, esperaMaxMs = 15_000,
            aindaVale = { abaAindaVale(abaAlvo, viewAlvo) },
        ) {
            val largura = viewAlvo.width.coerceAtLeast(1)
            val altura = viewAlvo.height.coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(
                largura, altura, Bitmap.Config.ARGB_8888,
            )
            var menor: Bitmap? = null
            try {
                viewAlvo.draw(Canvas(bitmap))
                val escala = 720f / largura
                menor = if (escala < 1f) {
                    Bitmap.createScaledBitmap(
                        bitmap, 720,
                        (altura * escala).toInt().coerceAtLeast(1), true,
                    )
                } else {
                    bitmap
                }
                if (menor !== bitmap) bitmap.recycle()
                // Publica e so entao confere a desistencia: se a
                // espera estourou com o desenho em andamento, um
                // dos dois lados recicla (quem tirar da referencia
                // recicla; se ninguem tirou, recicla aqui).
                if (!referencia.compareAndSet(null, menor)) {
                    menor.recycle()
                } else if (desistiu.get()) {
                    referencia.getAndSet(null)?.recycle()
                }
                menor = null
            } catch (e: Exception) {
                if (!bitmap.isRecycled) bitmap.recycle()
                menor?.let { if (!it.isRecycled) it.recycle() }
                throw e
            }
        }
        erroPostagem(postagem, "captura")?.let { erro ->
            desistiu.set(true)
            referencia.getAndSet(null)?.recycle()
            return erro
        }
        val menor = referencia.getAndSet(null)
            ?: return JSONObject().put("ok", false)
                .put("erro", "captura falhou")
                .put("erro_tipo", "falha_interna")
        // Sessao/deadline rechecados antes de comprimir e
        // responder: captura nao entrega orfa.
        if (!sessaoOk(geracao)) {
            menor.recycle()
            return erroSessao()
        }
        val restanteMs = deadlineMs - System.currentTimeMillis()
        if (restanteMs <= 0) {
            menor.recycle()
            return erroPrazo("captura nao comecou")
        }
        // Compressao no executorCaptura (@WorkerThread), espera
        // limitada pelo deadline do comando. Depois do submit o
        // bitmap e da tarefa: ela recicla no finally mesmo se a
        // espera estourar (comprimir JPEG de 720px e trabalho
        // curto e limitado; ninguem recicla por baixo dela).
        val larguraFinal = menor.width
        val alturaFinal = menor.height
        val imagem = AtomicReference<String>()
        val trava = CountDownLatch(1)
        try {
            executorCaptura.execute {
                try {
                    val bytes = ByteArrayOutputStream()
                    if (menor.compress(
                            Bitmap.CompressFormat.JPEG, 70, bytes,
                        )
                    ) {
                        imagem.set(
                            Base64.encodeToString(
                                bytes.toByteArray(), Base64.NO_WRAP,
                            ),
                        )
                    }
                } catch (e: Exception) {
                    // imagem fica null: falha_interna abaixo
                } finally {
                    menor.recycle()
                    trava.countDown()
                }
            }
        } catch (e: RejectedExecutionException) {
            menor.recycle()
            return JSONObject().put("ok", false)
                .put("erro", "captura falhou")
                .put("erro_tipo", "falha_interna")
        }
        val respondeu = try {
            trava.await(
                minOf(restanteMs, 10_000L), TimeUnit.MILLISECONDS,
            )
        } catch (e: InterruptedException) {
            false
        }
        if (!respondeu) return erroPrazo("captura nao terminou")
        val imagemFinal = imagem.get()
            ?: return JSONObject().put("ok", false)
                .put("erro", "captura falhou")
                .put("erro_tipo", "falha_interna")
        if (!sessaoOk(geracao)) return erroSessao()
        registrar("Ginga capturou a tela da pagina")
        return JSONObject().put("ok", true)
            .put("formato", "jpeg-base64")
            .put("largura", larguraFinal)
            .put("altura", alturaFinal)
            .put("imagem", imagemFinal)
    }

    // ---------------------------------------------------------- toque

    private var marcadorToque: View? = null

    /**
     * Marcador temporario do ponto do toque, dentro do recipiente
     * do WebView: anel visivel, nao clicavel, nao focavel, fora da
     * acessibilidade — mostra onde vai tocar sem interceptar nada.
     * So UI thread.
     */
    /**
     * Mostra o marcador e devolve ele: quem agendou esconder
     * esconde so o seu, nunca o marcador de um toque seguinte.
     * Centro fiel ao ponto tambem nas bordas: margem negativa
     * permitida (recipiente sem clip), anel nao e empurrado para
     * dentro marcando o lugar errado.
     */
    private fun mostrarMarcadorToque(x: Double, y: Double): View? {
        esconderMarcadorToque(marcadorToque)
        val largura = recipienteWebView.width
        val altura = recipienteWebView.height
        if (largura <= 0 || altura <= 0) return null
        val tamanho = dp(44)
        val marcador = View(this).apply {
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x3335C4A5)
                setStroke(dp(3), corDestaque)
            }
            layoutParams = FrameLayout.LayoutParams(tamanho, tamanho).apply {
                leftMargin = Logic.margemMarcadorToque(
                    Logic.toqueParaPixel(x, largura), tamanho,
                )
                topMargin = Logic.margemMarcadorToque(
                    Logic.toqueParaPixel(y, altura), tamanho,
                )
            }
        }
        marcadorToque = marcador
        recipienteWebView.addView(marcador)
        return marcador
    }

    /** Esconde so este marcador; outro mais novo fica. */
    private fun esconderMarcadorToque(marcador: View?) {
        if (marcador == null) return
        recipienteWebView.removeView(marcador)
        if (marcadorToque === marcador) marcadorToque = null
    }

    /**
     * Toque por coordenadas normalizadas (x/y de 0 a 1000, relativos
     * a area visivel do WebView da aba ativa): alcanca janela
     * incorporada cross-origin que a leitura nao enxerga e o clique
     * por texto nao alcanca (modal de checkout da Epic, 28/12/2026).
     *
     * Seguranca: o MotionEvent e despachado SOMENTE no WebView da
     * aba capturada (dispatchTouchEvent dele), nunca na interface
     * nativa — barra, menu e ferramentas manuais nao sao alcancaveis
     * por este comando, nem nas bordas (1000 = ultimo pixel). Aba
     * trocada/fechada ou WebView recriado no meio aborta. Interruptor
     * da sessao desligado (padrao): confirma na tela com marcador do
     * ponto; ligado por ele nesta sessao: executa sem confirmar cada
     * um, com registro de coordenadas e host. Nao conta como toque
     * fisico (nao abre a janela de midia com som).
     */
    private fun tocar(
        pedido: JSONObject,
        geracao: Long,
        deadlineMs: Long,
    ): JSONObject {
        val x = pedido.optDouble("x", Double.NaN)
        val y = pedido.optDouble("y", Double.NaN)
        val decisao = Logic.decidirToque(
            sessaoValida = sessaoOk(geracao),
            interruptorLigado = sessao.toquesIncorporadosPermitidos,
            x = x,
            y = y,
        )
        when (decisao) {
            Logic.DecisaoToque.RECUSAR_COORDENADA -> {
                // Todo desfecho do tocar registra, inclusive as
                // recusas iniciais (sem coordenada crua invalida
                // no log; host sim).
                registrar(
                    "Toque recusado (coordenada_invalida) em " +
                        (Logic.hostDaUrl(abaAtiva.url) ?: "sem site")
                )
                return JSONObject()
                    .put("ok", false)
                    .put("erro", "coordenadas fora de 0 a 1000; nada foi tocado")
                    .put("erro_tipo", "coordenada_invalida")
            }
            Logic.DecisaoToque.RECUSAR_SESSAO -> {
                registrar(
                    "Toque recusado (sessao_encerrada) em " +
                        (Logic.hostDaUrl(abaAtiva.url) ?: "sem site")
                )
                return erroSessao()
            }
            else -> Unit
        }
        // Aba, WebView, pagina e host capturados na decisao:
        // trocar/fechar/recriar/navegar no meio aborta, e todo
        // desfecho daqui em diante registra coordenadas+host.
        val abaAlvo = abaAtiva
        val viewAlvo = abaAlvo.view
        val urlAlvo = abaAlvo.url
        val host = Logic.hostDaUrl(urlAlvo) ?: "sem site"
        val xInt = Math.round(x).toInt()
        val yInt = Math.round(y).toInt()
        fun registrarToque(desfecho: String) {
            registrar("Toque x=$xInt, y=$yInt ($host): $desfecho")
        }
        fun erroToque(erro: String, tipo: String): JSONObject = JSONObject()
            .put("ok", false).put("erro", erro).put("erro_tipo", tipo)

        // Dialogo nativo aberto, Activity pausada, tela cheia,
        // esqueleto cobrindo a pagina ou ponto sob o teclado:
        // recusa com erro_tipo proprio. Na entrada, esqueleto
        // so barra o gesto delegado (o confirmado esconde o
        // esqueleto antes de perguntar, revelando a pagina);
        // no despacho e antes do UP barra qualquer um — gesto
        // nao atravessa a cobertura as cegas.
        fun recusaAgora(
            incluirEsqueleto: Boolean = true,
        ): Logic.RecusaToque? {
            val py = Logic.toqueParaPixel(y, viewAlvo.height.coerceAtLeast(1))
            return Logic.recusaToque(
                dialogoAberto = synchronized(dialogosAbertos) {
                    dialogosAbertos.any { it.isShowing }
                },
                activityPausada = activityPausada || encerrada,
                pontoSobTeclado = Logic.pontoSobTeclado(
                    py, topoRecipientePx, alturaJanelaPx, alturaTecladoPx,
                ),
                telaCheia = vistaTelaCheia != null,
                esqueletoVisivel = incluirEsqueleto &&
                    esqueleto?.visibility == View.VISIBLE,
            )
        }
        recusaAgora(
            incluirEsqueleto = decisao == Logic.DecisaoToque.EXECUTAR,
        )?.let { recusa ->
            registrarToque("recusado (${recusa.erroTipo})")
            return erroToque(recusa.erro, recusa.erroTipo)
        }
        // Prazo util ja estourado: nao toca para o cliente nao
        // receber 504 de um toque que aconteceu e repetir.
        if (Logic.deadlineUtilEstourado(deadlineMs, System.currentTimeMillis())) {
            registrarToque("recusado (prazo do comando esgotado)")
            return erroToque(
                "prazo do comando esgotado; nada foi tocado",
                "prazo_esgotado",
            )
        }
        var confirmadoNaTela = false
        if (decisao == Logic.DecisaoToque.CONFIRMAR) {
            var marcadorConfirmacao: View? = null
            val resultado = confirmarNaTela(
                "O Ginga quer tocar num ponto da pagina " +
                    "\"${abaAlvo.titulo.take(120)}\" ($host), nas " +
                    "coordenadas x=$xInt, y=$yInt (0 a 1000). O anel " +
                    "na tela marca o ponto. E assim que ele alcanca " +
                    "janela incorporada que a leitura nao enxerga.\n\n" +
                    "Tocar?",
                geracao, deadlineMs,
                antesDePerguntar = {
                    marcadorConfirmacao = mostrarMarcadorToque(x, y)
                },
                atrasoDialogoMs = 900,
                aoTerminar = { esconderMarcadorToque(marcadorConfirmacao) },
            )
            if (resultado != Logic.ResultadoConfirmacao.APROVADO) {
                registrarToque("nao aprovado ($resultado)")
                return erroConfirmacao(resultado, "toque negado na tela")
            }
            confirmadoNaTela = true
            registrarToque("confirmado na tela")
        }
        // Despacho na UI thread, com rechecagem completa dentro
        // dela e de novo antes do UP: sessao/geracao, base da
        // autorizacao (confirmacao deste toque ou interruptor
        // ainda ligado), mesma aba/WebView/pagina (URL/host),
        // dialogo/pausada/teclado/tela cheia. Se a base cair
        // entre o DOWN e o UP, sobe ACTION_CANCEL, nao UP: a
        // pagina nao completa o clique.
        val trava = CountDownLatch(1)
        val desfecho = AtomicReference<String>("")
        // A espera estourou: o runnable atrasado nao pode tocar
        // depois de a resposta ja ter saido como falha.
        val cancelado = AtomicBoolean(false)
        fun autorizacaoVale(): Boolean = Logic.autorizacaoToqueAindaVale(
            sessaoValida = sessaoOk(geracao),
            confirmadoNaTela = confirmadoNaTela,
            interruptorLigado = sessao.toquesIncorporadosPermitidos,
            mesmaPagina = abaAlvo.url == urlAlvo,
        )
        runOnUiThread {
            try {
                if (cancelado.get()) {
                    desfecho.set("cancelado")
                    trava.countDown()
                    return@runOnUiThread
                }
                val recusa = recusaAgora()
                when {
                    // Prazo util estourou antes do DOWN (ex.:
                    // confirmacao respondida no limite): nao toca
                    // para o cliente nao receber 504 de toque que
                    // aconteceu e repetir.
                    Logic.deadlineUtilEstourado(
                        deadlineMs, System.currentTimeMillis(),
                    ) -> desfecho.set("prazo")
                    encerrada || abaAlvo.id != estadoAbas.ativaId ||
                        abaAlvo !in abas || abaAlvo.view !== viewAlvo ->
                        desfecho.set("aba_trocou")
                    !autorizacaoVale() -> desfecho.set("autorizacao_caiu")
                    recusa != null -> desfecho.set("recusa:" + recusa.erroTipo)
                    viewAlvo.width <= 0 || viewAlvo.height <= 0 ->
                        desfecho.set("sem_area")
                    else -> {
                        val px = Logic.toqueParaPixel(x, viewAlvo.width)
                        val py = Logic.toqueParaPixel(y, viewAlvo.height)
                        val marcador = mostrarMarcadorToque(x, y)
                        relogio.postDelayed(
                            { esconderMarcadorToque(marcador) }, 700,
                        )
                        val agora = SystemClock.uptimeMillis()
                        toqueRemotoEmAndamento.set(true)
                        try {
                            val descer = MotionEvent.obtain(
                                agora, agora, MotionEvent.ACTION_DOWN, px, py, 0,
                            )
                            try {
                                viewAlvo.dispatchTouchEvent(descer)
                            } finally {
                                descer.recycle()
                            }
                        } finally {
                            toqueRemotoEmAndamento.set(false)
                        }
                        // Sobe um instante depois, no mesmo WebView,
                        // para a pagina ver um toque completo
                        // (down+up) — rechecando a base antes: se
                        // caiu (sessao fechou, interruptor desligou,
                        // pagina navegou, espera estourou), cancela
                        // o gesto em vez de completar o clique.
                        relogio.postDelayed({
                            val completar = !cancelado.get() &&
                                autorizacaoVale() &&
                                abaAlvo.id == estadoAbas.ativaId &&
                                abaAlvo in abas && abaAlvo.view === viewAlvo &&
                                recusaAgora() == null
                            try {
                                val subir = MotionEvent.obtain(
                                    agora, SystemClock.uptimeMillis(),
                                    if (completar) {
                                        MotionEvent.ACTION_UP
                                    } else {
                                        MotionEvent.ACTION_CANCEL
                                    },
                                    px, py, 0,
                                )
                                try {
                                    viewAlvo.dispatchTouchEvent(subir)
                                } finally {
                                    subir.recycle()
                                }
                            } catch (e: Exception) {
                                // WebView morreu no meio.
                            }
                            desfecho.set(if (completar) "ok" else "cancelado")
                            trava.countDown()
                        }, 80)
                        return@runOnUiThread
                    }
                }
                trava.countDown()
            } catch (e: Exception) {
                desfecho.set("falha")
                trava.countDown()
            }
        }
        val respondeu = trava.await(5, TimeUnit.SECONDS)
        if (!respondeu) {
            // Nao espera para sempre nem deixa o toque acontecer
            // depois: marca cancelado (runnable atrasado nao
            // desce; se o DOWN ja desceu, o UP vira CANCEL).
            cancelado.set(true)
            registrarToque("falha: despacho nao respondeu; toque cancelado")
            return erroToque(
                "toque nao despachado dentro do prazo; cancelado, " +
                    "resultado desconhecido",
                "falha_interna",
            )
        }
        when (val resultado = desfecho.get()) {
            "ok" -> Unit
            "aba_trocou" -> {
                registrarToque("recusado: aba trocou durante o toque")
                return erroToque(
                    "aba trocou durante o toque; nada tocado", "aba_trocou",
                )
            }
            "autorizacao_caiu" -> {
                registrarToque(
                    "recusado: sessao/interruptor/pagina mudou",
                )
                return erroToque(
                    "sessao, interruptor ou pagina mudou durante o " +
                        "toque; nada tocado",
                    "sessao_encerrada",
                )
            }
            "sem_area" -> {
                registrarToque("recusado: pagina ainda nao desenhada")
                return erroToque(
                    "pagina ainda nao desenhada; nada tocado",
                    "sem_area_visivel",
                )
            }
            "prazo" -> {
                registrarToque("recusado no despacho (prazo esgotado)")
                return erroToque(
                    "prazo do comando esgotado; nada foi tocado",
                    "prazo_esgotado",
                )
            }
            "cancelado" -> {
                registrarToque("cancelado antes de completar o gesto")
                return erroToque(
                    "toque cancelado antes de completar; " +
                        "resultado desconhecido",
                    "toque_cancelado",
                )
            }
            else -> {
                if (resultado.startsWith("recusa:")) {
                    val tipo = resultado.removePrefix("recusa:")
                    registrarToque("recusado no despacho ($tipo)")
                    val recusa = Logic.RecusaToque.values()
                        .firstOrNull { it.erroTipo == tipo }
                    return erroToque(
                        recusa?.erro ?: "toque recusado; nada tocado", tipo,
                    )
                }
                registrarToque("falha no despacho; resultado desconhecido")
                return erroToque(
                    "toque falhou; resultado desconhecido", "falha_interna",
                )
            }
        }
        registrarToque(
            if (confirmadoNaTela) {
                "executado (confirmado na tela)"
            } else {
                "executado (interruptor da sessao)"
            }
        )
        // Espera a pagina reagir sem cruzar o deadline menos a
        // margem: 504 depois do toque convidaria a repetir.
        esperarCarregar(5_000, deadlineMs)
        return JSONObject().put("ok", true)
            .put("tocou", true)
            .put("x", xInt)
            .put("y", yInt)
            .put("host", host)
            .put("confirmado_na_tela", confirmadoNaTela)
            .put("url", Logic.urlSemUserinfoFragmento(urlAtual))
            .put("titulo", tituloAtual.take(300))
    }

    /** Move o marcador do gesto para o ponto (so UI thread). */
    private fun moverMarcadorToque(marcador: View?, x: Double, y: Double) {
        if (marcador == null) return
        val largura = recipienteWebView.width
        val altura = recipienteWebView.height
        if (largura <= 0 || altura <= 0) return
        val tamanho = dp(44)
        val params = marcador.layoutParams as? FrameLayout.LayoutParams
            ?: return
        params.leftMargin = Logic.margemMarcadorToque(
            Logic.toqueParaPixel(x, largura), tamanho,
        )
        params.topMargin = Logic.margemMarcadorToque(
            Logic.toqueParaPixel(y, altura), tamanho,
        )
        marcador.layoutParams = params
    }

    /**
     * Arrastar por coordenadas normalizadas (x1/y1 -> x2/y2, 0 a
     * 1000 relativos a area visivel do WebView da aba ativa,
     * duracao_ms de 100 a 2000, padrao 350): rola DENTRO de
     * janela incorporada que o `rolar` (JS da pagina principal)
     * nao alcanca — episodio Epic de 29/12/2026, botao abaixo
     * da area visivel do modal. Mesmo regime do tocar: gesto
     * (DOWN/MOVE interpolado/UP) despachado SOMENTE no WebView
     * da aba capturada, nunca na interface nativa; interruptor
     * da sessao desligado confirma na tela com a descricao,
     * ligado executa sem confirmar cada um, com registro de
     * coordenadas, duracao e host. Base caindo no meio (sessao,
     * interruptor, pagina, aba, dialogo, app fora da tela)
     * encerra com ACTION_CANCEL, nao UP. Nao conta como toque
     * fisico (nao abre a janela de midia com som).
     */
    private fun arrastar(
        pedido: JSONObject,
        geracao: Long,
        deadlineMs: Long,
    ): JSONObject {
        val x1 = pedido.optDouble("x1", pedido.optDouble("x", Double.NaN))
        val y1 = pedido.optDouble("y1", pedido.optDouble("y", Double.NaN))
        val x2 = pedido.optDouble("x2", Double.NaN)
        val y2 = pedido.optDouble("y2", Double.NaN)
        val duracaoMs = pedido.optLong(
            "duracao_ms", Logic.ARRASTAR_DURACAO_PADRAO_MS,
        )
        val decisao = Logic.decidirArrastar(
            sessaoValida = sessaoOk(geracao),
            interruptorLigado = sessao.toquesIncorporadosPermitidos,
            x1 = x1, y1 = y1, x2 = x2, y2 = y2,
            duracaoMs = duracaoMs,
        )
        when (decisao) {
            Logic.DecisaoArrastar.RECUSAR_COORDENADA -> {
                registrar(
                    "Arrastar recusado (coordenada_invalida) em " +
                        (Logic.hostDaUrl(abaAtiva.url) ?: "sem site")
                )
                return JSONObject()
                    .put("ok", false)
                    .put(
                        "erro",
                        "coordenadas fora de 0 a 1000 ou deslocamento " +
                            "menor que " +
                            "${Logic.ARRASTAR_DISTANCIA_MINIMA.toInt()} " +
                            "(pressao longa disfarcada; use tocar ou " +
                            "arraste mais); nada foi arrastado",
                    )
                    .put("erro_tipo", "coordenada_invalida")
            }
            Logic.DecisaoArrastar.RECUSAR_DURACAO -> {
                registrar(
                    "Arrastar recusado (duracao_invalida) em " +
                        (Logic.hostDaUrl(abaAtiva.url) ?: "sem site")
                )
                return JSONObject()
                    .put("ok", false)
                    .put(
                        "erro",
                        "duracao_ms fora de " +
                            "${Logic.ARRASTAR_DURACAO_MIN_MS} a " +
                            "${Logic.ARRASTAR_DURACAO_MAX_MS}; " +
                            "nada foi arrastado",
                    )
                    .put("erro_tipo", "duracao_invalida")
            }
            Logic.DecisaoArrastar.RECUSAR_SESSAO -> {
                registrar(
                    "Arrastar recusado (sessao_encerrada) em " +
                        (Logic.hostDaUrl(abaAtiva.url) ?: "sem site")
                )
                return erroSessao()
            }
            else -> Unit
        }
        val abaAlvo = abaAtiva
        val viewAlvo = abaAlvo.view
        val urlAlvo = abaAlvo.url
        val host = Logic.hostDaUrl(urlAlvo) ?: "sem site"
        val x1Int = Math.round(x1).toInt()
        val y1Int = Math.round(y1).toInt()
        val x2Int = Math.round(x2).toInt()
        val y2Int = Math.round(y2).toInt()
        fun registrarArrastar(desfecho: String) {
            registrar(
                "Arrastar x=$x1Int,y=$y1Int -> x=$x2Int,y=$y2Int " +
                    "em $duracaoMs ms ($host): $desfecho"
            )
        }
        fun erroArrastar(erro: String, tipo: String): JSONObject = JSONObject()
            .put("ok", false).put("erro", erro).put("erro_tipo", tipo)

        // Mesmas recusas do tocar (esqueleto inclusive: na
        // entrada so barra o delegado, no despacho/cada passo
        // barra qualquer um); teclado cobre inicio OU fim sob
        // ele. Recheca dentro do despacho e a cada passo.
        fun recusaAgora(
            incluirEsqueleto: Boolean = true,
        ): Logic.RecusaToque? {
            val altura = viewAlvo.height.coerceAtLeast(1)
            val sobTeclado = Logic.pontoSobTeclado(
                Logic.toqueParaPixel(y1, altura),
                topoRecipientePx, alturaJanelaPx, alturaTecladoPx,
            ) || Logic.pontoSobTeclado(
                Logic.toqueParaPixel(y2, altura),
                topoRecipientePx, alturaJanelaPx, alturaTecladoPx,
            )
            return Logic.recusaToque(
                dialogoAberto = synchronized(dialogosAbertos) {
                    dialogosAbertos.any { it.isShowing }
                },
                activityPausada = activityPausada || encerrada,
                pontoSobTeclado = sobTeclado,
                telaCheia = vistaTelaCheia != null,
                esqueletoVisivel = incluirEsqueleto &&
                    esqueleto?.visibility == View.VISIBLE,
            )
        }
        recusaAgora(
            incluirEsqueleto =
                decisao == Logic.DecisaoArrastar.EXECUTAR,
        )?.let { recusa ->
            registrarArrastar("recusado (${recusa.erroTipo})")
            return erroArrastar(recusa.erro, recusa.erroTipo)
        }
        // Gesto inteiro + margem tem que caber no prazo util:
        // comecar para o cliente ver 504 convida a repetir.
        if (!Logic.arrastarCabeNoPrazo(
                duracaoMs, deadlineMs, System.currentTimeMillis(),
            )
        ) {
            registrarArrastar("recusado (prazo do comando esgotado)")
            return erroArrastar(
                "prazo do comando esgotado para o arrastar inteiro; " +
                    "nada foi arrastado",
                "prazo_esgotado",
            )
        }
        var confirmadoNaTela = false
        if (decisao == Logic.DecisaoArrastar.CONFIRMAR) {
            var marcadorConfirmacao: View? = null
            val resultado = confirmarNaTela(
                "O Ginga quer arrastar na pagina " +
                    "\"${abaAlvo.titulo.take(120)}\" ($host), de " +
                    "x=$x1Int, y=$y1Int ate x=$x2Int, y=$y2Int " +
                    "(0 a 1000) em $duracaoMs ms. O anel na tela " +
                    "marca o inicio. E assim que ele rola dentro " +
                    "de janela incorporada que a leitura nao " +
                    "enxerga.\n\nArrastar?",
                geracao, deadlineMs,
                antesDePerguntar = {
                    marcadorConfirmacao = mostrarMarcadorToque(x1, y1)
                },
                atrasoDialogoMs = 900,
                aoTerminar = { esconderMarcadorToque(marcadorConfirmacao) },
            )
            if (resultado != Logic.ResultadoConfirmacao.APROVADO) {
                registrarArrastar("nao aprovado ($resultado)")
                return erroConfirmacao(resultado, "arrastar negado na tela")
            }
            confirmadoNaTela = true
            registrarArrastar("confirmado na tela")
        }
        val trava = CountDownLatch(1)
        val desfecho = AtomicReference<String>("")
        val cancelado = AtomicBoolean(false)
        fun autorizacaoVale(): Boolean = Logic.autorizacaoToqueAindaVale(
            sessaoValida = sessaoOk(geracao),
            confirmadoNaTela = confirmadoNaTela,
            interruptorLigado = sessao.toquesIncorporadosPermitidos,
            mesmaPagina = abaAlvo.url == urlAlvo,
        )
        runOnUiThread {
            try {
                if (cancelado.get()) {
                    desfecho.set("cancelado")
                    trava.countDown()
                    return@runOnUiThread
                }
                val recusa = recusaAgora()
                when {
                    !Logic.arrastarCabeNoPrazo(
                        duracaoMs, deadlineMs, System.currentTimeMillis(),
                    ) -> desfecho.set("prazo")
                    encerrada || abaAlvo.id != estadoAbas.ativaId ||
                        abaAlvo !in abas || abaAlvo.view !== viewAlvo ->
                        desfecho.set("aba_trocou")
                    !autorizacaoVale() -> desfecho.set("autorizacao_caiu")
                    recusa != null -> desfecho.set("recusa:" + recusa.erroTipo)
                    viewAlvo.width <= 0 || viewAlvo.height <= 0 ->
                        desfecho.set("sem_area")
                    else -> {
                        val marcador = mostrarMarcadorToque(x1, y1)
                        val inicio = SystemClock.uptimeMillis()
                        val gestoEncerrado = AtomicBoolean(false)
                        fun despachar(acao: Int, x: Double, y: Double) {
                            val evento = MotionEvent.obtain(
                                inicio, SystemClock.uptimeMillis(), acao,
                                Logic.toqueParaPixel(x, viewAlvo.width),
                                Logic.toqueParaPixel(y, viewAlvo.height),
                                0,
                            )
                            try {
                                viewAlvo.dispatchTouchEvent(evento)
                            } finally {
                                evento.recycle()
                            }
                        }
                        fun encerrarGesto(completar: Boolean, x: Double, y: Double) {
                            if (!gestoEncerrado.compareAndSet(false, true)) {
                                return
                            }
                            try {
                                despachar(
                                    if (completar) {
                                        MotionEvent.ACTION_UP
                                    } else {
                                        MotionEvent.ACTION_CANCEL
                                    },
                                    x, y,
                                )
                            } catch (e: Exception) {
                                // WebView morreu no meio.
                            } finally {
                                toqueRemotoEmAndamento.set(false)
                                relogio.postDelayed(
                                    { esconderMarcadorToque(marcador) }, 700,
                                )
                                desfecho.set(
                                    if (completar) "ok" else "cancelado"
                                )
                                trava.countDown()
                            }
                        }
                        toqueRemotoEmAndamento.set(true)
                        try {
                            despachar(MotionEvent.ACTION_DOWN, x1, y1)
                        } catch (e: Exception) {
                            toqueRemotoEmAndamento.set(false)
                            esconderMarcadorToque(marcador)
                            desfecho.set("falha")
                            trava.countDown()
                            return@runOnUiThread
                        }
                        val passos = Logic.passosArrastar(
                            x1, y1, x2, y2, duracaoMs,
                        )
                        for ((indice, passo) in passos.withIndex()) {
                            val ultimo = indice == passos.lastIndex
                            relogio.postDelayed({
                                if (gestoEncerrado.get()) {
                                    return@postDelayed
                                }
                                val baseVale = !cancelado.get() &&
                                    autorizacaoVale() &&
                                    abaAlvo.id == estadoAbas.ativaId &&
                                    abaAlvo in abas &&
                                    abaAlvo.view === viewAlvo &&
                                    recusaAgora() == null
                                if (!baseVale) {
                                    // Base caiu no meio: CANCEL no
                                    // ponto atual, nao UP — a pagina
                                    // nao completa o gesto.
                                    encerrarGesto(false, passo.x, passo.y)
                                    return@postDelayed
                                }
                                try {
                                    despachar(
                                        MotionEvent.ACTION_MOVE,
                                        passo.x, passo.y,
                                    )
                                } catch (e: Exception) {
                                    encerrarGesto(false, passo.x, passo.y)
                                    return@postDelayed
                                }
                                moverMarcadorToque(marcador, passo.x, passo.y)
                                if (ultimo) {
                                    encerrarGesto(true, x2, y2)
                                }
                            }, passo.atrasoMs)
                        }
                        return@runOnUiThread
                    }
                }
                trava.countDown()
            } catch (e: Exception) {
                desfecho.set("falha")
                trava.countDown()
            }
        }
        val respondeu = trava.await(duracaoMs + 5_000, TimeUnit.MILLISECONDS)
        if (!respondeu) {
            cancelado.set(true)
            registrarArrastar(
                "falha: despacho nao respondeu; arrastar cancelado"
            )
            return erroArrastar(
                "arrastar nao despachado dentro do prazo; cancelado, " +
                    "resultado desconhecido",
                "falha_interna",
            )
        }
        when (val resultado = desfecho.get()) {
            "ok" -> Unit
            "aba_trocou" -> {
                registrarArrastar("recusado: aba trocou durante o arrastar")
                return erroArrastar(
                    "aba trocou durante o arrastar; nada arrastado",
                    "aba_trocou",
                )
            }
            "autorizacao_caiu" -> {
                registrarArrastar(
                    "recusado: sessao/interruptor/pagina mudou",
                )
                return erroArrastar(
                    "sessao, interruptor ou pagina mudou durante o " +
                        "arrastar; nada arrastado",
                    "sessao_encerrada",
                )
            }
            "sem_area" -> {
                registrarArrastar("recusado: pagina ainda nao desenhada")
                return erroArrastar(
                    "pagina ainda nao desenhada; nada arrastado",
                    "sem_area_visivel",
                )
            }
            "prazo" -> {
                registrarArrastar("recusado no despacho (prazo esgotado)")
                return erroArrastar(
                    "prazo do comando esgotado; nada foi arrastado",
                    "prazo_esgotado",
                )
            }
            "cancelado" -> {
                registrarArrastar("cancelado antes de completar o gesto")
                return erroArrastar(
                    "arrastar cancelado antes de completar; " +
                        "resultado desconhecido",
                    "arrastar_cancelado",
                )
            }
            else -> {
                if (resultado.startsWith("recusa:")) {
                    val tipo = resultado.removePrefix("recusa:")
                    registrarArrastar("recusado no despacho ($tipo)")
                    val recusa = Logic.RecusaToque.values()
                        .firstOrNull { it.erroTipo == tipo }
                    return erroArrastar(
                        recusa?.erro ?: "arrastar recusado; nada arrastado",
                        tipo,
                    )
                }
                registrarArrastar("falha no despacho; resultado desconhecido")
                return erroArrastar(
                    "arrastar falhou; resultado desconhecido",
                    "falha_interna",
                )
            }
        }
        registrarArrastar(
            if (confirmadoNaTela) {
                "executado (confirmado na tela)"
            } else {
                "executado (interruptor da sessao)"
            }
        )
        esperarCarregar(3_000, deadlineMs)
        return JSONObject().put("ok", true)
            .put("arrastou", true)
            .put("x1", x1Int)
            .put("y1", y1Int)
            .put("x2", x2Int)
            .put("y2", y2Int)
            .put("duracao_ms", duracaoMs)
            .put("host", host)
            .put("confirmado_na_tela", confirmadoNaTela)
            .put("url", Logic.urlSemUserinfoFragmento(urlAtual))
            .put("titulo", tituloAtual.take(300))
    }

    // ------------------------------------------------------------ JS

    /** Erro tipado de prazo util estourado antes do efeito. */
    private fun erroPrazo(oQue: String): JSONObject = JSONObject()
        .put("ok", false)
        .put("erro", "prazo do comando esgotado; $oQue")
        .put("erro_tipo", "prazo_esgotado")

    private enum class ResultadoPostagem {
        EXECUTOU, SESSAO_ENCERRADA, PRAZO_ESGOTADO, ABA_TROCOU,
        NAO_RESPONDEU, FALHOU,
    }

    /** JSON de erro da postagem; null se executou. */
    private fun erroPostagem(
        resultado: ResultadoPostagem,
        oQue: String,
    ): JSONObject? = when (resultado) {
        ResultadoPostagem.EXECUTOU -> null
        ResultadoPostagem.SESSAO_ENCERRADA -> erroSessao()
        ResultadoPostagem.PRAZO_ESGOTADO ->
            erroPrazo("$oQue nao comecou")
        ResultadoPostagem.ABA_TROCOU -> JSONObject()
            .put("ok", false)
            .put("erro", "aba trocou durante o comando; nada executado")
            .put("erro_tipo", "aba_trocou")
        ResultadoPostagem.NAO_RESPONDEU -> JSONObject()
            .put("ok", false)
            .put(
                "erro",
                "$oQue nao respondeu dentro do prazo; cancelada se " +
                    "ainda nao tinha comecado, resultado desconhecido",
            )
            .put("erro_tipo", "falha_interna")
        ResultadoPostagem.FALHOU -> JSONObject()
            .put("ok", false)
            .put("erro", "$oQue falhou; resultado desconhecido")
            .put("erro_tipo", "falha_interna")
    }

    /**
     * Posta [acao] na UI thread e espera com teto, sem efeito
     * orfao: dentro do runnable recheca cancelamento (a espera
     * estourou e a falha ja foi respondida), sessao da geracao,
     * prazo util do comando e [aindaVale] (mesma aba/WebView).
     * Espera estourada marca cancelamento: runnable atrasado nao
     * executa depois. A espera nunca cruza o deadline menos a
     * margem de resposta.
     */
    private fun executarNaUiSeVale(
        geracao: Long,
        deadlineMs: Long,
        esperaMaxMs: Long = 5_000,
        aindaVale: () -> Boolean = { true },
        acao: () -> Unit,
    ): ResultadoPostagem {
        val esperaMs = Logic.esperaAteDeadlineMs(
            esperaMaxMs, deadlineMs, System.currentTimeMillis(),
        )
        if (esperaMs <= 0) return ResultadoPostagem.PRAZO_ESGOTADO
        if (!sessaoOk(geracao)) return ResultadoPostagem.SESSAO_ENCERRADA
        val trava = CountDownLatch(1)
        val cancelado = AtomicBoolean(false)
        val desfecho = AtomicReference(ResultadoPostagem.FALHOU)
        runOnUiThread {
            try {
                val recusa = Logic.recusaEfeito(
                    cancelado = cancelado.get(),
                    sessaoValida = sessaoOk(geracao),
                    deadlineMs = deadlineMs,
                    agoraMs = System.currentTimeMillis(),
                    abaVale = aindaVale(),
                )
                when {
                    recusa == Logic.RecusaEfeito.CANCELADO ->
                        desfecho.set(ResultadoPostagem.NAO_RESPONDEU)
                    recusa == Logic.RecusaEfeito.SESSAO_ENCERRADA ->
                        desfecho.set(ResultadoPostagem.SESSAO_ENCERRADA)
                    recusa == Logic.RecusaEfeito.PRAZO_ESGOTADO ->
                        desfecho.set(ResultadoPostagem.PRAZO_ESGOTADO)
                    recusa == Logic.RecusaEfeito.ABA_TROCOU ->
                        desfecho.set(ResultadoPostagem.ABA_TROCOU)
                    else -> {
                        acao()
                        desfecho.set(ResultadoPostagem.EXECUTOU)
                    }
                }
            } catch (e: Exception) {
                desfecho.set(ResultadoPostagem.FALHOU)
            } finally {
                trava.countDown()
            }
        }
        val respondeu = try {
            trava.await(esperaMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            false
        }
        if (!respondeu) {
            // Runnable atrasado nao executa depois da falha.
            cancelado.set(true)
            return ResultadoPostagem.NAO_RESPONDEU
        }
        return desfecho.get()
    }

    /**
     * Resultado de acao em lista fechada (Logic.sanearResultadoAcao):
     * o JSON do JS da pagina nao volta ao cliente como veio.
     */
    private fun sanearResultadoAcao(
        resultado: JSONObject, chaveDetalhe: String,
    ): JSONObject {
        val campos = mutableMapOf<String, Any?>()
        val chaves = resultado.keys()
        while (chaves.hasNext()) {
            val chave = chaves.next()
            campos[chave] = resultado.opt(chave)
        }
        val saneado = Logic.sanearResultadoAcao(campos, chaveDetalhe)
        val saida = JSONObject().put("ok", saneado.ok)
        saneado.erro?.let { saida.put("erro", it) }
        saneado.erroTipo?.let { saida.put("erro_tipo", it) }
        if (saneado.truncado) saida.put("truncado", true)
        if (saneado.detalheChave != null && saneado.detalhe != null) {
            saida.put(saneado.detalheChave, saneado.detalhe)
        }
        saneado.y?.let { saida.put("y", it) }
        return saida
    }

    private fun erroRespostaGrande(): JSONObject = JSONObject()
        .put("ok", false)
        .put("erro", "resposta da pagina grande demais; recusada")
        .put("erro_tipo", "resposta_grande")
        .put("truncado", true)

    private fun avaliarJs(
        view: WebView?,
        script: String,
        geracao: Long,
        deadlineMs: Long,
        aindaVale: () -> Boolean = { true },
    ): JSONObject {
        val resultado = avaliarJsInterno(
            view, script, geracao, deadlineMs, aindaVale,
        )
        resultado.erro?.let { return it }
        val texto = resultado.texto
        if (Logic.respostaJsGrandeDemais(texto.length)) {
            // Cinto: o callback ja recusou pelo tamanho cru antes
            // de desembrulhar; aqui e a segunda trava.
            return erroRespostaGrande()
        }
        return try {
            JSONObject(texto)
        } catch (e: Exception) {
            JSONObject().put("ok", false)
                .put("erro", "resposta da pagina ilegivel")
                .put("erro_tipo", "falha_interna")
                .put("bruto", texto.take(300))
        }
    }

    private fun avaliarJsTexto(
        view: WebView?,
        script: String,
        geracao: Long,
        deadlineMs: Long,
        aindaVale: () -> Boolean = { true },
    ): String {
        // Mesmo teto do avaliarJs, no mesmo callback: texto gigante
        // nao e desembrulhado nem devolvido; erro vira vazio (quem
        // espera trata como "nao achou ainda" e o prazo/aba/sessao
        // sao rechecados no laco).
        val resultado = avaliarJsInterno(
            view, script, geracao, deadlineMs, aindaVale,
        )
        if (resultado.erro != null ||
            Logic.respostaJsGrandeDemais(resultado.texto.length)
        ) {
            return ""
        }
        return resultado.texto
    }

    private class ResultadoJs(val texto: String, val erro: JSONObject?)

    /**
     * evaluateJavascript com geracao+deadline propagados: o
     * runnable recheca cancelamento/sessao/prazo util e [aindaVale]
     * (mesma aba ativa, em abas, mesmo WebView) ANTES de submeter
     * o JS ao renderer, e a espera estourada marca
     * cancelamento para o runnable atrasado nao submeter depois
     * da resposta de falha (clique sensivel/digitar/enviar nao
     * executam orfaos, retry nao duplica). Recusa antes de
     * submeter devolve erro tipado "nada foi executado"; JS ja
     * submetido ao renderer nao pode ser recolhido — se a
     * resposta nao voltar dentro da espera, o desfecho e
     * resultado desconhecido, dito no JSON.
     */
    private fun avaliarJsInterno(
        view: WebView?,
        script: String,
        geracao: Long,
        deadlineMs: Long,
        aindaVale: () -> Boolean = { true },
    ): ResultadoJs {
        if (view == null) {
            return ResultadoJs(
                "",
                JSONObject().put("ok", false)
                    .put("erro", "pagina nao esta disponivel")
                    .put("erro_tipo", "falha_interna"),
            )
        }
        val esperaMs = Logic.esperaAteDeadlineMs(
            15_000, deadlineMs, System.currentTimeMillis(),
        )
        if (esperaMs <= 0) {
            return ResultadoJs("", erroPrazo("nada foi executado"))
        }
        if (!sessaoOk(geracao)) return ResultadoJs("", erroSessao())
        val trava = CountDownLatch(1)
        val referencia = AtomicReference("")
        val recusaRef = AtomicReference<Logic.RecusaEfeito?>(null)
        val grandeRef = AtomicBoolean(false)
        val cancelado = AtomicBoolean(false)
        runOnUiThread {
            val recusa = Logic.recusaEfeito(
                cancelado = cancelado.get(),
                sessaoValida = sessaoOk(geracao),
                deadlineMs = deadlineMs,
                agoraMs = System.currentTimeMillis(),
                abaVale = aindaVale(),
            )
            if (recusa != null) {
                recusaRef.set(recusa)
                trava.countDown()
                return@runOnUiThread
            }
            try {
                view.evaluateJavascript(script) { valor ->
                    // Teto ANTES de desembrulhar: string crua
                    // gigante de pagina hostil nao e copiada nem
                    // parseada so para ser recusada depois.
                    if (Logic.respostaJsGrandeDemais(valor?.length)) {
                        grandeRef.set(true)
                    } else {
                        referencia.set(desembrulharJs(valor))
                    }
                    trava.countDown()
                }
            } catch (e: Exception) {
                trava.countDown()
            }
        }
        val respondeu = try {
            trava.await(esperaMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            false
        }
        if (!respondeu) {
            // Se o runnable ainda nao rodou, ele nao submete mais;
            // se ja submeteu, o JS pode ter executado no renderer
            // e o resultado e desconhecido.
            cancelado.set(true)
            return ResultadoJs(
                "",
                JSONObject().put("ok", false)
                    .put(
                        "erro",
                        "pagina nao respondeu dentro do prazo; " +
                            "resultado desconhecido, nao repita sem conferir",
                    )
                    .put("erro_tipo", "prazo_esgotado"),
            )
        }
        if (grandeRef.get()) return ResultadoJs("", erroRespostaGrande())
        return when (recusaRef.get()) {
            Logic.RecusaEfeito.SESSAO_ENCERRADA ->
                ResultadoJs("", erroSessao())
            Logic.RecusaEfeito.PRAZO_ESGOTADO, Logic.RecusaEfeito.CANCELADO ->
                ResultadoJs("", erroPrazo("nada foi executado"))
            Logic.RecusaEfeito.ABA_TROCOU -> ResultadoJs(
                "",
                JSONObject().put("ok", false)
                    .put("erro", "aba trocou durante o comando; nada executado")
                    .put("erro_tipo", "aba_trocou"),
            )
            null -> ResultadoJs(referencia.get(), null)
        }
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
                // Limite declarado: clip-path/clip de ancestral
                // (overflow cortando) e transform que desloca/
                // encolhe visualmente sem zerar o rect nao sao
                // conferidos aqui nem pelo checkVisibility —
                // elemento cortado/deslocado pode contar como
                // visivel na leitura; na_tela (rect x viewport)
                // so pega o deslocamento para fora da tela.
                var e=window.getComputedStyle(el);
                if(e.display==='none'||e.visibility==='hidden'||
                   e.visibility==='collapse') return false;
                // Opacidade zero (propria ou de ancestral) e
                // pointer-events:none: nao esta visivel/clicavel
                // de verdade, mesmo com tamanho. pointer-events e
                // herdado: o estilo computado ja reflete o
                // ancestral (none herdado; auto so se o elemento
                // reabilitou de proposito, ai e clicavel).
                if(parseFloat(e.opacity)===0) return false;
                if(e.pointerEvents==='none') return false;
                if(el.closest && el.closest('[aria-hidden="true"],[hidden],template')){
                  return false;
                }
                var r=el.getBoundingClientRect();
                if(!(r.width>0 && r.height>0)) return false;
                // checkVisibility (Chromium atual) resolve a cadeia
                // de ancestrais do jeito certo: display:none,
                // opacity e visibility
                // herdados, sem teto de profundidade.
                if(el.checkVisibility){
                  try {
                    // Sem contentVisibilityAuto: elemento abaixo da
                    // dobra em content-visibility:auto continua na
                    // leitura (na_tela diz onde ele esta) e o clique
                    // rola ate ele.
                    return el.checkVisibility({
                      checkOpacity:true, checkVisibilityCSS:true
                    });
                  } catch(err) { /* cai para a reserva abaixo */ }
                }
                // Reserva corrigida: sobe TODOS os ancestrais (o
                // teto antigo de 30 deixava ancestral oculto mais
                // fundo passar) conferindo display:none e
                // opacidade zero. visibility de ancestral NAO
                // entra: ela e herdada, mas o filho pode reabilitar
                // com visibility:visible e ai ele aparece de
                // verdade — o estilo computado do proprio elemento,
                // conferido acima, ja diz o resultado.
                var ancestral=el.parentElement;
                while(ancestral){
                  var ea=window.getComputedStyle(ancestral);
                  if(ea.display==='none'||
                     parseFloat(ea.opacity)===0) return false;
                  ancestral=ancestral.parentElement;
                }
                return true;
              }
              function naTela(el){
                var r=el.getBoundingClientRect();
                return r.bottom>0 && r.right>0 &&
                  r.top<window.innerHeight && r.left<window.innerWidth;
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
                  metodo: (metodoAttr||form.method||'get')
                    .toLowerCase().slice(0,10)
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
              function identidade(el){
                return (((el.id||'')+' '+(el.name||'')+' '+
                  (typeof el.className==='string'?el.className:''))
                  .replace(/\s+/g,' ').trim()).slice(0,200);
              }
              function ehSubmitEl(el){
                var t=(el.type||'').toLowerCase();
                return !!el.form && (t==='submit' || t==='image' ||
                  (el.tagName==='BUTTON' && !(el.type||'')));
              }
              // Retrato completo do clique: mesmos campos que a
              // resolucao devolve e que a classificacao usa. O
              // clique confirmado recalcula e compara exato —
              // mutacao entre resolver e clicar aborta.
              function retratoClique(el){
                var acao='', metodo='';
                if(ehSubmitEl(el)){
                  var efetivo=destinoEfetivo(el, el.form);
                  acao=efetivo.acao; metodo=efetivo.metodo;
                }
                return {rotulos:rotulos(el), href:hrefOk(el),
                  tipo:(el.type||'').toLowerCase().slice(0,30),
                  identidade:identidade(el),
                  acao:acao, metodo:metodo};
              }
              function rotuloLabelCampo(el){
                var rotuloLabel='';
                if(el.id){
                  var lab=document.querySelector(
                    'label[for="'+CSS.escape(el.id)+'"]');
                  if(lab) rotuloLabel=(lab.innerText||'')
                    .replace(/\s+/g,' ').trim();
                }
                if(!rotuloLabel && el.closest){
                  var lab2=el.closest('label');
                  if(lab2) rotuloLabel=(lab2.innerText||'')
                    .replace(/\s+/g,' ').trim();
                }
                return rotuloLabel;
              }
              // Retrato completo do campo: tipo, autocomplete,
              // nome e todas as dicas da classificacao sensivel.
              function retratoCampo(el){
                var lab=rotuloLabelCampo(el);
                return {
                  tipo:(el.type||el.tagName).toLowerCase(),
                  autocomplete:(el.getAttribute('autocomplete')||'')
                    .slice(0,60),
                  nome:((el.name||'')+' '+(el.id||'')).trim().slice(0,80),
                  placeholder:(el.placeholder||'').slice(0,80),
                  aria:(el.getAttribute('aria-label')||'').slice(0,80),
                  label:lab.slice(0,80),
                  rotulo:((el.getAttribute('aria-label')||
                    el.placeholder||lab||'')
                    .replace(/\s+/g,' ').trim()).slice(0,80)};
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
              var retrato=retratoClique(el);
              var saida={ok:true, rotulo:rotulo(el),
                rotulos:retrato.rotulos, href:retrato.href,
                tipo:retrato.tipo, tag:el.tagName.toLowerCase(),
                identidade:retrato.identidade};
              // Submit: destino efetivo do botao, nao so o do form.
              if(ehSubmitEl(el)){
                saida.form_acao_efetiva=retrato.acao;
                saida.form_metodo_efetivo=retrato.metodo;
                saida.form_acao=(el.form.action||location.href).slice(0,2048);
                saida.form_metodo=(el.form.method||'get').toLowerCase();
              }
              return JSON.stringify(saida);
            })()
        """.trimIndent()

        /**
         * Clique com retrato revalidado no mesmo instante:
         * recalcula ehSubmit/tipo/href/rotulos/identidade e o
         * destino efetivo e aborta se qualquer campo mudou
         * desde a resolucao — mutacao entre resolver e clicar
         * (button virando submit+formaction, aria-label/href
         * virando sensivel) nao executa, nem com a delegacao
         * ligada; a proxima tentativa classifica o elemento
         * novo (submit confirma sempre).
         */
        fun JS_CLICAR_CONFIRMADO(
            id: String,
            texto: String,
            esperado: Logic.RetratoClique,
        ): String = """
            (function(){
              $JS_COMUM
              var r=resolverClique(${JSONObject.quote(id)}, ${JSONObject.quote(texto)});
              if(r.erro) return JSON.stringify({ok:false,erro:r.erro});
              var atual=retratoClique(r.el);
              var rotulosEsperados=${org.json.JSONArray(esperado.rotulos)};
              function conjunto(lista){
                return JSON.stringify(lista.slice().sort());
              }
              if(atual.acao!==${JSONObject.quote(esperado.acaoEfetiva)} ||
                 atual.metodo!==${JSONObject.quote(esperado.metodoEfetivo)}){
                return JSON.stringify({ok:false,erro:'destino do envio mudou desde a resolucao; releia a pagina'});
              }
              if(conjunto(atual.rotulos)!==conjunto(rotulosEsperados) ||
                 atual.href!==${JSONObject.quote(esperado.href)} ||
                 atual.tipo!==${JSONObject.quote(esperado.tipo)} ||
                 atual.identidade!==${JSONObject.quote(esperado.identidade)}){
                return JSON.stringify({ok:false,erro:'elemento mudou desde a resolucao; releia a pagina'});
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
              var retrato=retratoCampo(r.el);
              retrato.ok=true;
              return JSON.stringify(retrato);
            })()
        """.trimIndent()

        /**
         * Digitacao com retrato revalidado no mesmo instante:
         * tipo, autocomplete, nome e todas as dicas
         * (placeholder/aria/label/rotulo) exatos como na
         * resolucao; campo que virou sensivel no meio aborta
         * sem receber o valor.
         */
        fun JS_DIGITAR_CONFIRMADO(
            id: String,
            texto: String,
            esperado: Logic.RetratoCampo,
            valor: String,
        ): String = """
            (function(){
              $JS_COMUM
              var r=resolverCampo(${JSONObject.quote(id)}, ${JSONObject.quote(texto)});
              if(r.erro) return JSON.stringify({ok:false,erro:r.erro});
              var alvo=r.el;
              var atual=retratoCampo(alvo);
              if(atual.tipo!==${JSONObject.quote(esperado.tipo)} ||
                 atual.autocomplete!==${JSONObject.quote(esperado.autocomplete)} ||
                 atual.nome!==${JSONObject.quote(esperado.nome)} ||
                 atual.placeholder!==${JSONObject.quote(esperado.placeholder)} ||
                 atual.aria!==${JSONObject.quote(esperado.aria)} ||
                 atual.label!==${JSONObject.quote(esperado.label)} ||
                 atual.rotulo!==${JSONObject.quote(esperado.rotulo)}){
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
              var elementosTruncado = false;
              var seletor = 'a[href],button,[role=button],input,textarea,select';
              var lista = document.querySelectorAll(seletor);
              for (var i=0;i<lista.length && i<2000;i++){
                // Pagina hostil nao derruba a leitura: elemento
                // que explode ao ser lido e pulado, o resto sai.
                try {
                  var el = lista[i];
                  if ((el.type||'').toLowerCase()==='hidden') continue;
                  if (!visivel(el)) continue;
                  if (elementos.length>=80){ elementosTruncado=true; break; }
                  var item = {id:id(el), tipo:el.tagName.toLowerCase(),
                              texto:rotulo(el).slice(0,80),
                              na_tela:naTela(el)};
                  var h = hrefOk(el);
                  if (h) item.href = h;
                  if (el.type) item.campo = el.type;
                  if (el.placeholder) item.dica = el.placeholder.slice(0,60);
                  elementos.push(item);
                } catch(e) { continue; }
              }
              if (lista.length>2000) elementosTruncado = true;
              // Janelas incorporadas (iframe): a leitura nao
              // enxerga por dentro. So conta e sinaliza, sem vazar
              // conteudo: contentDocument nulo = sem acesso (outra
              // origem, sandbox sem allow-same-origin, ou documento
              // ainda inacessivel) — rotulo honesto, nao prova de
              // outra origem. Visivel = mesmo visivel() dos
              // elementos (tamanho, display/visibility/opacidade
              // proprios e de ancestral, pointer-events,
              // aria-hidden/hidden de ancestral) e intersecao
              // com a viewport.
              var frames=document.querySelectorAll('iframe,frame');
              var janelasTotal=frames.length;
              var janelasVisiveis=0, janelasSemAcesso=0;
              var contagemTruncada = frames.length>200;
              for (var f=0; f<frames.length && f<200; f++){
                try {
                  var fr=frames[f];
                  if (!visivel(fr) || !naTela(fr)) continue;
                  janelasVisiveis++;
                  var doc=null;
                  try { doc=fr.contentDocument; } catch(e) { doc=null; }
                  if (!doc) janelasSemAcesso++;
                } catch(e) { continue; }
              }
              var texto = '';
              try {
                texto = document.body ? document.body.innerText.replace(/\n{3,}/g,'\n\n') : '';
              } catch(e) { texto = ''; }
              return JSON.stringify({
                titulo: (document.title||'').slice(0,300),
                url: (location.href||'').slice(0,2048),
                texto: texto.slice(0, $max),
                texto_total: texto.length,
                truncado: texto.length > $max,
                elementos: elementos,
                elementos_truncado: elementosTruncado,
                janelas_incorporadas: {
                  total: janelasTotal,
                  visiveis: janelasVisiveis,
                  sem_acesso: janelasSemAcesso,
                  outra_origem: janelasSemAcesso,
                  mesma_origem: janelasVisiveis - janelasSemAcesso,
                  contagem_truncada: contagemTruncada
                }
              });
            })()
        """.trimIndent()
    }
}
