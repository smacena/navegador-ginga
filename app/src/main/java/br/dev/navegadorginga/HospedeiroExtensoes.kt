package br.dev.navegadorginga

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Base64
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptExecutionWorld
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.io.File
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Hospedeiro de extensoes MV3 sobre WebView.
 *
 * Incremento 1: fundo emulado, ponte chrome.*, content script,
 * painel, storage, alarmes, DNR, menus, nativeMessaging com
 * erro honesto e chrome.debugger via CDP atras do interruptor
 * do Sandro.
 *
 * Incremento 2: instalador de pacote escolhido por ele no
 * seletor de arquivos (CRX3 com assinatura verificada ou ZIP
 * com aviso, consentimento em pt-BR, instalacao atomica com
 * rollback, atualizacao preservando dados, desinstalar),
 * painel de login utilizavel (tela cheia, links externos em
 * aba, popup de autenticacao em aba, cookies persistentes),
 * tela de diagnostico com os ultimos erros sem segredo, e
 * AndroidX WebKit 1.18.0 com feature-check e fallback:
 * - Mundo isolado por extensao (addJavaScriptOnEvent +
 *   addWebMessageListener com JavaScriptExecutionWorld, API
 *   estavel na 1.18.0) quando o WebView do aparelho suporta
 *   JS_INJECTION_IN_FRAME_AND_WORLD: content script em
 *   document_start/document_end antes da pagina, token e
 *   chrome.* fora do alcance dela, segunda extensao em outro
 *   mundo. E o fechamento dos limites "mundo principal/token
 *   capturavel" e "segunda extensao compartilha token".
 * - Sem mundo isolado: addDocumentStartJavaScript (antes da
 *   pagina) + canal de mensagens com token capturado em
 *   clausura; a pagina nao le o token, mas compartilha o
 *   mundo (limite declarado, menor que o do incremento 1).
 * - Sem AndroidX compativel no WebView: injecao por
 *   evaluateJavascript como no incremento 1.
 * O que so o S22 prova: qual caminho o WebView dele suporta.
 *
 * Incremento 3: CDP confiavel (aba certa mesmo com URL
 * repetida via marcador temporario de titulo, sessao com
 * dono, targetId, params validados/normalizados, prazo por
 * metodo, reconexao com replay de enable, onDetach com
 * motivo, depuracao desliga sozinha apos 30 min sem sessao)
 * e comportamento tipo PC (menu de contexto com onClicked de
 * verdade, webNavigation SPA/fragmento/erro, tabs
 * onMoved/onHighlighted/move/reload/goBack/goForward,
 * tabGroups onRemoved/onMoved, chrome.windows basico,
 * runtime.onSuspend). Mouse/teclado fisicos ficam no
 * MainActivity; a traducao pura esta em Extensoes.kt.
 *
 * Incremento 4: ciclo de vida e bateria. Servico em primeiro
 * plano proprio da extensao (ExtensaoService, separado do da
 * sessao de controle) enquanto houver extensao ligada com
 * service_worker, notificacao visivel com Parar,
 * START_NOT_STICKY; alarme inexacto do Android acorda o
 * processo em Doze para entregar chrome.alarms; polling de
 * manutencao adaptativo (tela/minimizado/tela desligada);
 * fundo ocioso dorme e acorda por evento com fila sem
 * duplicar, porta longa e sessao de depuracao seguram vivo,
 * teto de vida com reinicio limpo; recuperacao ao reabrir
 * restaura storage/alarmes/DNR e onStartup, nunca a
 * depuracao nem sessao CDP. Decisoes puras em CicloVida.kt.
 *
 * Origem falsa https://<id>.extensao.ginga.local/ servida do
 * pacote; nao e chrome-extension:// (limite declarado).
 * nativeMessaging nao tem host no Android: a porta fecha com
 * o mesmo erro que o Chrome da sem host instalado. Nao
 * fingimos ser o programa companheiro de ninguem, nem a
 * extensao oficial: ela entra pelo canal oficial, escolhida
 * e logada pelo Sandro.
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
        /**
         * Captura da aba visivel em data URL, ou null. Chamada
         * na UI thread (desenho); a compressao JPEG roda fora da
         * UI (@WorkerThread) e [responder] e chamado exatamente
         * uma vez, de qualquer thread.
         */
        fun capturarVisivel(responder: (String?) -> Unit)
        /** Abre o painel lateral (HTML da extensao) na tela. */
        fun abrirPainel(
            extensao: ExtensaoInstalada,
            caminho: String,
            tipo: Extensoes.Contexto = Extensoes.Contexto.PAINEL,
        )
        fun registrar(texto: String)
        fun avisar(texto: String)
        /** Fecha paineis abertos da extensao (desligar/desinstalar). */
        fun fecharPaineisDaExtensao(id: String) {}
        /**
         * WebView de aba nova para popup de autenticacao
         * (window.open do painel); null recusa o popup.
         */
        fun webViewParaPopupAutenticacao(): WebView? = null
        /** Mesma decisao da navegacao manual (SSRF/DNS). */
        fun urlPermitidaParaExtensao(url: String): Boolean
        /** Reordena abas reais (tabs.move/tabGroups.move). */
        fun moverAbasReais(ids: List<Int>, indice: Int): Boolean =
            false
        fun recarregarAbaReal(id: Int) {}
        fun voltarAbaReal(id: Int) {}
        fun avancarAbaReal(id: Int) {}
    }

    class ExtensaoInstalada(
        val id: String,
        var manifesto: Extensoes.Manifesto,
        val pasta: File,
        var ativa: Boolean,
        val embutida: Boolean = false,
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
    // chrome.windows basico: janela unica, tamanho guardado.
    @Volatile private var janelaAtual = Extensoes.JanelaInfo()

    // Contextos vivos: token -> (extensao, contexto, webview, aba)
    private class ContextoVivo(
        val extensaoId: String,
        val contexto: Extensoes.Contexto,
        val webView: WebView,
        val abaId: Int? = null,
        @Volatile var temOuvinteMensagem: Boolean = false,
        val sufixo: String = "",
        // Caminho de volta do canal de mensagens (content
        // script): respostas/eventos vao por ele, dentro do
        // mundo isolado, sem evaluateJavascript na pagina.
        @Volatile var proxy: JavaScriptReplyProxy? = null,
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

    // Diagnostico por extensao (ultimos erros, sem segredo).
    private val diagnosticos =
        ConcurrentHashMap<String, PacoteExtensao.RegistroDiagnostico>()
    // Motivo do onInstalled pendente (install/update + versao
    // anterior), para atualizacao nao se passar por instalacao.
    private val motivoInstalacao =
        ConcurrentHashMap<String, Pair<String, String?>>()
    // Abas preparadas para content script (handlers AndroidX) e
    // o que foi registrado em cada uma, para remover ao
    // desligar/desinstalar/atualizar.
    private val abasPreparadas =
        java.util.Collections.newSetFromMap(
            java.util.WeakHashMap<WebView, Boolean>()
        )
    private val handlersPorWebView =
        java.util.WeakHashMap<WebView, MutableMap<String, MutableList<ScriptHandler>>>()
    private val listenersPorWebView =
        java.util.WeakHashMap<WebView, MutableSet<String>>()
    private val abaIdPorWebView =
        java.util.WeakHashMap<WebView, Int>()
    // Geracao do registro de content script por aba+extensao:
    // registro postado de uma ligacao antiga nao entra depois
    // de desligar/atualizar.
    private val geracaoRegistro =
        java.util.WeakHashMap<WebView, MutableMap<String, Int>>()
    // Teto de popups de autenticacao por extensao (anti-spam).
    private val popupsRecentes =
        ConcurrentHashMap<String, ArrayDeque<Long>>()
    @Volatile private var matcherCache: String? = null
    private val cacheArquivos =
        ConcurrentHashMap<String, String>()
    private val cacheCatalogo =
        ConcurrentHashMap<String, Map<String, String>>()
    private val ultimoLogDespacho =
        ConcurrentHashMap<String, Long>()
    private val seloPorExtensao =
        ConcurrentHashMap<String, String>()
    private val regexDnrCache =
        ConcurrentHashMap<String, Regex>()
    // Persistencias coalescidas por chave (storage/alarmes/DNR/
    // diagnostico): rajada vira uma escrita.
    private val persistenciasPendentes =
        ConcurrentHashMap<String, Runnable>()

    // Recursos do WebView instalado, conferidos uma vez. Sem
    // suporte, o caminho antigo continua valendo (fallback).
    val suportaMundoIsolado: Boolean by lazy {
        try {
            WebViewFeature.isFeatureSupported(
                WebViewFeature.JS_INJECTION_IN_FRAME_AND_WORLD
            )
        } catch (e: Exception) {
            false
        }
    }
    val suportaDocumentStart: Boolean by lazy {
        try {
            WebViewFeature.isFeatureSupported(
                WebViewFeature.DOCUMENT_START_SCRIPT
            )
        } catch (e: Exception) {
            false
        }
    }
    val suportaCanalMensagens: Boolean by lazy {
        try {
            WebViewFeature.isFeatureSupported(
                WebViewFeature.WEB_MESSAGE_LISTENER
            )
        } catch (e: Exception) {
            false
        }
    }

    // Depuracao nao persiste entre aberturas do app: nasce
    // desligada sempre, ele liga quando for usar. Incremento 3:
    // desliga sozinha apos 30 min sem nenhuma sessao anexada
    // (socket aberto esquecido e exposicao sem uso), com aviso.
    @Volatile private var depuracaoAtual = false
    @Volatile private var ultimoUsoDepuracaoMs = 0L
    private val verificacaoAutoDesligar = object : Runnable {
        override fun run() {
            if (!depuracaoAtual) return
            val ociosaMs = System.currentTimeMillis() -
                ultimoUsoDepuracaoMs
            if (sessoesDebugger.isEmpty() &&
                ociosaMs >= AUTO_DESLIGAR_DEPURACAO_MS
            ) {
                depuracaoLigada = false
                retorno.avisar(
                    "Depuracao CDP desligada sozinha " +
                        "(30 min sem uso)"
                )
                return
            }
            relogio.postDelayed(this, 60_000)
        }
    }
    var depuracaoLigada: Boolean
        get() = depuracaoAtual
        set(valor) {
            depuracaoAtual = valor
            WebView.setWebContentsDebuggingEnabled(valor)
            relogio.removeCallbacks(verificacaoAutoDesligar)
            if (valor) {
                ultimoUsoDepuracaoMs = System.currentTimeMillis()
                relogio.postDelayed(verificacaoAutoDesligar, 60_000)
            } else {
                fecharSessoesDebugger("canceled_by_user")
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

    private fun tocarDepuracao() {
        ultimoUsoDepuracaoMs = System.currentTimeMillis()
    }

    // ------------------------------------- ciclo de vida (inc. 4)

    private val contextoApp: Context
        get() = contexto.applicationContext

    @Volatile private var activityVisivel = true
    @Volatile private var telaLigada = true
    @Volatile private var paradoPeloUsuario = false
    @Volatile private var encerrando = false
    @Volatile private var servicoFalhou = false

    val estadoApp: CicloVida.EstadoApp
        get() = when {
            !telaLigada -> CicloVida.EstadoApp.TELA_DESLIGADA
            activityVisivel -> CicloVida.EstadoApp.VISIVEL
            else -> CicloVida.EstadoApp.MINIMIZADO
        }

    private val estadoFundoPorExtensao =
        ConcurrentHashMap<String, CicloVida.EstadoFundo>()
    private val ultimaAtividadeFundo = ConcurrentHashMap<String, Long>()
    private val ligadoDesdeFundo = ConcurrentHashMap<String, Long>()
    // Mortes seguidas do renderer por extensao (backoff do
    // religar; zera quando o fundo fica vivo de verdade).
    private val mortesRendererSeguidas =
        ConcurrentHashMap<String, Int>()
    private val fundoVivoDesdeMs = ConcurrentHashMap<String, Long>()
    private val filaPorExtensao =
        ConcurrentHashMap<String, CicloVida.Fila<() -> Unit>>()
    private val semaforoServico = CicloVida.SemaforoServico()
    private val titularesServico =
        java.util.Collections.newSetFromMap(
            ConcurrentHashMap<String, Boolean>()
        )
    @Volatile private var ultimoInstanteAlarmeAndroidMs: Long? = null
    @Volatile private var ultimosNomesServico: List<String>? = null
    // sidePanel.open pedido com a tela desligada: abre ao
    // voltar (ultimo pedido vence, sem duplicar).
    @Volatile private var painelPendente:
        Pair<ExtensaoInstalada, String>? = null
    @Volatile private var ultimoHeartbeatMs = 0L

    // Contadores para o diagnostico (bateria/ciclo de vida).
    @Volatile private var manutencoes = 0
    @Volatile private var acordadasAndroid = 0
    @Volatile private var heartbeats = 0
    @Volatile private var sonosFundo = 0
    @Volatile private var acordadasFundo = 0
    @Volatile private var reiniciosTeto = 0

    private fun filaDe(id: String): CicloVida.Fila<() -> Unit> =
        filaPorExtensao.getOrPut(id) { CicloVida.Fila() }

    private fun estadoFundo(id: String): CicloVida.EstadoFundo =
        estadoFundoPorExtensao[id] ?: CicloVida.EstadoFundo.DESLIGADO

    private fun marcarAtividadeFundo(id: String) {
        ultimaAtividadeFundo[id] = System.currentTimeMillis()
    }

    /** Ha sessao de depuracao anexada agora? (MainActivity) */
    fun depuracaoComSessao(): Boolean = sessoesDebugger.isNotEmpty()

    private val receptorTela = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    telaLigada = false
                    retorno.registrar(
                        "Extensoes: tela desligada; fundo, rede " +
                            "e alarmes continuam, renderizacao pausa"
                    )
                    agendarManutencao()
                }
                Intent.ACTION_SCREEN_ON -> {
                    telaLigada = true
                    agendarManutencao()
                }
            }
        }
    }
    @Volatile private var receptorTelaRegistrado = false

    /** Activity na tela (onResume): religa o que ele parou. */
    fun aoRetomarActivity() {
        activityVisivel = true
        telaLigada = try {
            contextoApp.getSystemService(PowerManager::class.java)
                ?.isInteractive ?: true
        } catch (e: Exception) {
            true
        }
        if (paradoPeloUsuario && !encerrando) {
            // Reabrir o app e o consentimento para o fundo
            // voltar; onStartup dispara como numa abertura.
            paradoPeloUsuario = false
            for (extensao in instaladas.filter { it.ativa }) {
                if (!fundos.containsKey(extensao.id)) {
                    try {
                        ligarFundo(extensao)
                    } catch (e: Exception) {
                        estadoFundoPorExtensao[extensao.id] =
                            CicloVida.EstadoFundo.DESLIGADO
                        retorno.registrar(
                            "Extensoes: fundo nao religou " +
                                "(${e.javaClass.simpleName})",
                        )
                    }
                }
            }
            retorno.registrar(
                "Extensoes: fundo religado ao reabrir o app"
            )
        }
        sincronizarServico()
        verificarAlarmes()
        agendarManutencao()
        val pendente = painelPendente
        if (pendente != null) {
            painelPendente = null
            val (extensao, caminho) = pendente
            if (extensao.ativa && instaladas.contains(extensao)) {
                retorno.registrar(
                    "Extensoes: painel pedido com a tela " +
                        "desligada abriu ao voltar"
                )
                retorno.abrirPainel(extensao, caminho)
            }
        }
    }

    /** Activity fora da tela (onPause): fundo continua. */
    fun aoPausarActivity() {
        activityVisivel = false
        agendarManutencao()
    }


    companion object {
        const val AUTO_DESLIGAR_DEPURACAO_MS = 30 * 60_000L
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
        // Depuracao nunca volta ligada ao reabrir (inc. 3/4).
        WebView.setWebContentsDebuggingEnabled(false)
        ExtensaoService.aoParar = {
            relogio.post { pararFundosPeloUsuario() }
        }
        AlarmeExtensaoReceiver.aoAcordar = {
            relogio.post {
                acordadasAndroid++
                verificarAlarmes()
                agendarManutencao()
            }
        }
        telaLigada = try {
            contextoApp.getSystemService(PowerManager::class.java)
                ?.isInteractive ?: true
        } catch (e: Exception) {
            true
        }
        try {
            val filtroTela = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            // Broadcasts do sistema chegam mesmo com
            // NOT_EXPORTED; a flag (API 33+) fecha o receptor
            // para outros apps sem mudar o comportamento.
            if (Build.VERSION.SDK_INT >= 33) {
                contextoApp.registerReceiver(
                    receptorTela, filtroTela,
                    Context.RECEIVER_NOT_EXPORTED,
                )
            } else {
                contextoApp.registerReceiver(receptorTela, filtroTela)
            }
            receptorTelaRegistrado = true
        } catch (e: Exception) {
            // Sem receptor, o estado da tela e conferido no
            // onResume; o resto do ciclo de vida nao depende.
            retorno.registrar(
                "Extensoes: receptor de tela nao registrou"
            )
        }
        val raiz = File(contexto.filesDir, "extensoes").apply { mkdirs() }
        // Arranque isolado (0.8.2): recuperacao, Eco embutida,
        // cada pasta e cada fundo falham sozinhos, com
        // registro; nenhum derruba o navegador ao abrir.
        try {
            recuperarInstalacoesInterrompidas(raiz)
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            retorno.registrar(
                "Extensoes: recuperacao de instalacao falhou " +
                    "(${e.javaClass.simpleName})",
            )
        }
        try {
            instalarEmbutidaSePreciso(raiz)
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            retorno.registrar(
                "Extensoes: Eco de teste nao instalou " +
                    "(${e.javaClass.simpleName})",
            )
        }
        val idTeste = Extensoes.idDaExtensao("Eco de teste (Ginga)")
        for (pasta in raiz.listFiles()?.filter {
            it.isDirectory && !it.name.startsWith(".")
        } ?: emptyList()) {
          try {
            val manifestoArquivo = File(pasta, "manifest.json")
            if (!manifestoArquivo.exists()) continue
            val textoManifesto = lerTextoLimitado(
                manifestoArquivo,
                PacoteExtensao.TETO_MANIFESTO_BYTES.toLong(),
            ) ?: continue
            val leitura = Extensoes.lerManifesto(textoManifesto)
            val manifesto = leitura.manifesto ?: continue
            val id = manifesto.chavePublica
                ?.let { Extensoes.idDaChavePublica(it) }
                ?.takeIf { pasta.name == it || pasta.name == idTeste }
                ?: pasta.name.takeIf { Extensoes.idValido(it) }
                ?: Extensoes.idDaExtensao(manifesto.nome)
            val ativa = preferencias.getBoolean("ativa-$id", true)
            val instalada = ExtensaoInstalada(
                id, manifesto, pasta, ativa,
                embutida = pasta.name == idTeste,
            )
            val catalogo = catalogoI18n(instalada)
            instalada.nomeResolvido =
                Extensoes.resolverMensagemI18n(manifesto.nome, catalogo)
            instalada.descricaoResolvida =
                Extensoes.resolverMensagemI18n(
                    manifesto.descricao, catalogo,
                )
            carregarDnr(id)
            diagnosticoDe(id) // recarrega do disco
            // So entra no catalogo depois de carregar inteiro:
            // falha no meio nao deixa extensao ativa pela
            // metade com fundo ligando (auditoria 0.8.2).
            instaladas += instalada
          } catch (e: Throwable) {
              if (e is VirtualMachineError) throw e
            // Pasta corrompida nao derruba as outras nem o
            // arranque; fica fora desta abertura.
            retorno.registrar(
                "Extensoes: pasta ${pasta.name} nao carregou " +
                    "(${e.javaClass.simpleName})",
            )
          }
        }
        for (extensao in instaladas.filter { it.ativa }) {
            try {
                alarmesDe(extensao.id) // recarrega do disco
                // Recuperacao ao reabrir: fundo religa,
                // storage/DNR ja voltaram do disco, onStartup
                // dispara no fim da carga, alarmes vencidos
                // no meio sao entregues uma vez na primeira
                // manutencao. Depuracao e sessao CDP nao
                // ressuscitam. Fundo que nao nasce (WebView
                // quebrado) nao fecha o app.
                ligarFundo(extensao)
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                estadoFundoPorExtensao[extensao.id] =
                    CicloVida.EstadoFundo.DESLIGADO
                retorno.registrar(
                    "Extensoes: fundo de ${extensao.nomeResolvido} " +
                        "nao ligou (${e.javaClass.simpleName})",
                )
                registrarDiagnostico(
                    extensao.id, "arranque",
                    "fundo nao ligou: " +
                        (e.message ?: e.javaClass.simpleName),
                )
            }
        }
        try {
            sincronizarServico()
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            retorno.registrar(
                "Extensoes: servico de fundo nao sincronizou " +
                    "(${e.javaClass.simpleName})",
            )
        }
        // Primeira manutencao logo: entrega alarme vencido
        // durante a morte do processo/Doze, sem esperar o teto.
        relogio.postDelayed({
            try {
                manutencao()
            } catch (e: Throwable) {
                if (e is VirtualMachineError) throw e
                retorno.registrar(
                    "Extensoes: manutencao inicial falhou " +
                        "(${e.javaClass.simpleName})",
                )
            }
        }, 1_000)
        retorno.registrar(
            "Extensoes: hospedeiro pronto (mundo isolado=" +
                "$suportaMundoIsolado, document_start=" +
                "$suportaDocumentStart, canal=" +
                "$suportaCanalMensagens)"
        )
    }

    /**
     * Instalacao interrompida no meio (processo morto): staging
     * some; backup sem destino volta para o lugar; backup com
     * destino (troca ja concluida) some.
     */
    private fun recuperarInstalacoesInterrompidas(raiz: File) {
        for (arquivo in raiz.listFiles() ?: emptyArray()) {
            when {
                arquivo.name.startsWith(".staging-") ||
                    arquivo.name == ".eco-staging" ->
                    PacoteExtensao.apagarRecursivo(arquivo, raiz)
                arquivo.name.startsWith(".backup-") -> {
                    // .backup-<id de 32 letras>-<uuid>
                    val id = arquivo.name.removePrefix(".backup-")
                        .take(32)
                    val destino = File(raiz, id)
                    if (!destino.exists() && Extensoes.idValido(id)) {
                        arquivo.renameTo(destino)
                    } else {
                        PacoteExtensao.apagarRecursivo(arquivo, raiz)
                    }
                }
            }
        }
    }

    private fun instalarEmbutidaSePreciso(raiz: File) {
        val idTeste = Extensoes.idDaExtensao("Eco de teste (Ginga)")
        val destino = File(raiz, idTeste)
        if (preferencias.getBoolean("teste-removida", false)) return
        val arquivos = contexto.assets.list("extensoes/teste-eco")
            ?: return
        // Completa de verdade: copia parcial de arranque
        // anterior nao conta como instalada.
        if (arquivos.all {
                File(destino, it).let { f -> f.exists() && f.length() > 0 }
            }
        ) {
            return
        }
        // Staging + rename: processo morto no meio nao deixa
        // Eco quebrada no lugar.
        val staging = File(raiz, ".eco-staging")
        staging.deleteRecursively()
        staging.mkdirs()
        for (nome in arquivos) {
            contexto.assets.open("extensoes/teste-eco/$nome").use { entrada ->
                File(staging, nome).outputStream().use { saida ->
                    entrada.copyTo(saida)
                }
            }
        }
        destino.deleteRecursively()
        if (!staging.renameTo(destino)) {
            staging.deleteRecursively()
            throw java.io.IOException("Eco de teste nao instalou")
        }
        retorno.registrar("Extensoes: extensao de teste instalada ($idTeste)")
    }

    fun alternarAtiva(extensao: ExtensaoInstalada, ativa: Boolean) {
        // Ligar/desligar na mao zera o backoff do renderer:
        // acao dele nao fica presa ao teto anterior.
        mortesRendererSeguidas.remove(extensao.id)
        if (ativa && paradoPeloUsuario) {
            // Ligar na tela depois de parar na notificacao e
            // consentimento explicito para o fundo voltar.
            paradoPeloUsuario = false
            for (outra in instaladas.filter {
                it.ativa && it.id != extensao.id
            }) {
                if (!fundos.containsKey(outra.id)) {
                    ligarFundo(outra)
                }
            }
        }
        extensao.ativa = ativa
        atualizarInterfaceAbas()
        preferencias.edit().putBoolean("ativa-${extensao.id}", ativa).apply()
        if (ativa) {
            carregarDnr(extensao.id)
            alarmesDe(extensao.id) // recarrega do disco ao religar
            ligarFundo(extensao)
            for (webView in abasPreparadas.toList()) {
                registrarContentScripts(webView, extensao)
            }
            injetarImediatoSePossivel(extensao)
        } else {
            desligarFundo(extensao.id)
            // Painel aberto ao desligar fecha de verdade.
            retorno.fecharPaineisDaExtensao(extensao.id)
            removerContentScripts(extensao.id)
            // Regras dinamicas persistem (Chrome mantem, so nao
            // aplica desligada); as de sessao caem.
            regrasSessaoDnr.remove(extensao.id)
            menusContexto.remove(extensao.id)
            alarmesPorExtensao.remove(extensao.id)
            val portasCaidas = portas.entries
                .filter { it.value[0] == extensao.id }
                .map { it.key }
            for (chavePorta in portasCaidas) {
                val par = portas[chavePorta] ?: continue
                val contexto = par[2]?.let { contextos[it] }
                    ?: par[3]?.let { contextos[it] }
                if (contexto != null) {
                    desconectarPorta(
                        chavePorta,
                        chavePorta.removePrefix(extensao.id + ":"),
                        contexto, null,
                    )
                } else {
                    portas.remove(chavePorta)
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
            // So as sessoes DESTA extensao caem; a de outra
            // extensao na mesma aba nao e dela para fechar.
            fecharSessoesDebugger(
                "canceled_by_user", extensaoId = extensao.id,
            )
            filaDe(extensao.id).limpar()
        }
        sincronizarServico()
        agendarAlarmeAndroid()
        agendarManutencao()
        retorno.registrar(
            "Extensoes: ${extensao.manifesto.nome} " +
                if (ativa) "ligada" else "desligada"
        )
    }

    fun encerrar() {
        encerrando = true
        relogio.removeCallbacks(manutencaoRunnable)
        ExtensaoService.aoParar = null
        AlarmeExtensaoReceiver.aoAcordar = null
        if (receptorTelaRegistrado) {
            try {
                contextoApp.unregisterReceiver(receptorTela)
            } catch (e: Exception) {
                // ja desregistrado
            }
            receptorTelaRegistrado = false
        }
        try { cancelarAlarmeAndroid() } catch (e: Throwable) { }
        try { sincronizarServico() } catch (e: Throwable) { }
        try {
            fecharSessoesDebugger("canceled_by_user")
        } catch (e: Throwable) { }
        if (depuracaoAtual) {
            depuracaoAtual = false
            try {
                WebView.setWebContentsDebuggingEnabled(false)
            } catch (e: Throwable) { }
        }
        for (id in fundos.keys.toList()) {
            try { desligarFundo(id) } catch (e: Throwable) { }
        }
        executor.shutdownNow()
        executorStorage.shutdownNow()
    }

    // --------------------------------------------------------- fundo

    private fun ligarFundo(
        extensao: ExtensaoInstalada,
        dispararStartup: Boolean = true,
    ) {
        // Guarda num lugar so: provedor WebView que quebra
        // no meio da sessao nao fecha o app por alarme,
        // evento, reload ou interruptor (0.8.2).
        try {
            ligarFundoInterno(extensao, dispararStartup)
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            fundos.remove(extensao.id)?.let { view ->
                try {
                    (view.parent as? ViewGroup)?.removeView(view)
                    view.destroy()
                } catch (e2: Exception) { }
            }
            estadoFundoPorExtensao[extensao.id] =
                CicloVida.EstadoFundo.DESLIGADO
            retorno.registrar(
                "Extensoes: fundo de ${extensao.manifesto.nome} " +
                    "nao ligou (${e.javaClass.simpleName})",
            )
        }
    }

    private fun ligarFundoInterno(
        extensao: ExtensaoInstalada,
        dispararStartup: Boolean = true,
    ) {
        if (fundos.containsKey(extensao.id)) return
        if (extensao.manifesto.serviceWorker == null) {
            // Sem fundo declarado nao ha WebView de fundo;
            // onInstalled de extensao sem fundo nao dispara
            // (limite declarado; o alvo tem service_worker).
            estadoFundoPorExtensao[extensao.id] =
                CicloVida.EstadoFundo.DESLIGADO
            return
        }
        // Parado na notificacao ou encerrando: instalar,
        // atualizar ou runtime.reload nao ressuscitam o fundo
        // contra a decisao dele; so reabrir/ligar na tela.
        if (paradoPeloUsuario || encerrando) {
            estadoFundoPorExtensao[extensao.id] =
                if (paradoPeloUsuario) {
                    CicloVida.EstadoFundo.PARADO_PELO_USUARIO
                } else {
                    CicloVida.EstadoFundo.DESLIGADO
                }
            return
        }
        estadoFundoPorExtensao[extensao.id] =
            CicloVida.EstadoFundo.LIGANDO
        ligadoDesdeFundo[extensao.id] = System.currentTimeMillis()
        marcarAtividadeFundo(extensao.id)
        val webView = novaWebViewExtensao(
            extensao, Extensoes.Contexto.FUNDO,
        )
        webView.layoutParams = ViewGroup.LayoutParams(1, 1)
        // 1x1 visivel com alpha 0, nao INVISIBLE: pagina
        // escondida sofre estrangulamento de timers do
        // Chromium; visivel (mesmo transparente) mantem
        // timers/keepalive do fundo andando com o app na
        // tela. Minimizado, quem segura e o servico; a
        // pagina sintetica ainda declara visibilityState
        // visible (service worker nao tem visibilidade).
        webView.visibility = View.VISIBLE
        webView.alpha = 0f
        webView.isFocusable = false
        webView.isClickable = false
        webView.isLongClickable = false
        webView.importantForAccessibility =
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        try {
            // Renderer do fundo nao e o primeiro a morrer
            // quando o app minimiza.
            webView.setRendererPriorityPolicy(
                WebView.RENDERER_PRIORITY_IMPORTANT, false,
            )
        } catch (e: Exception) {
            // WebView antigo: segue sem prioridade
        }
        fundos[extensao.id] = webView
        try {
            recipienteOculto?.addView(webView)
            val token = registrarContexto(
                extensao.id, Extensoes.Contexto.FUNDO, webView, null,
            )
            val pagina = paginaFundo(extensao, token)
            webView.loadDataWithBaseURL(
                origem(extensao.id), pagina, "text/html", "utf-8", null,
            )
            // onInstalled quando o fundo terminar de carregar
            // (ver onPageFinished em novaWebViewExtensao).
            val chaveInstalada =
                "instalada-${extensao.id}-${extensao.manifesto.versao}"
            if (!preferencias.getBoolean(chaveInstalada, false) ||
                motivoInstalacao.containsKey(extensao.id)
            ) {
                instalacaoPendente[extensao.id] = chaveInstalada
            }
        } catch (e: Throwable) {
            if (e is VirtualMachineError) throw e
            // Fundo quebrado nao fica em fundos travando todo
            // ligarFundo futuro desta abertura.
            fundos.remove(extensao.id)
            try {
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView.destroy()
            } catch (e2: Exception) { }
            throw e
        }
        if (dispararStartup) {
            startupPendente.add(extensao.id)
        } else {
            // Acordar do sono/reiniciar por teto nao e
            // abertura do navegador: sem onStartup, como o
            // service worker do MV3 ao acordar por evento.
            startupPendente.remove(extensao.id)
        }
    }

    private fun desligarFundo(
        id: String,
        estadoFinal: CicloVida.EstadoFundo =
            CicloVida.EstadoFundo.DESLIGADO,
        manterFila: Boolean = false,
    ) {
        fundoVivoDesdeMs.remove(id)
        estadoFundoPorExtensao[id] = estadoFinal
        if (!manterFila) filaDe(id).limpar()
        // runtime.onSuspend antes de morrer, com uma graca
        // curta para o fundo guardar estado (como o Chrome).
        val vivos = contextos.values.filter {
            it.extensaoId == id &&
                it.contexto == Extensoes.Contexto.FUNDO
        }
        for (vivo in vivos) {
            enviarEventoPara(vivo, "runtime.onSuspend", emptyList())
        }
        fundos.remove(id)?.let { webView ->
            relogio.postDelayed({
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView.destroy()
            }, 300)
        }
        // Contextos do fundo antigo saem depois da graca; um
        // fundo novo (reload) registra token proprio e nao e
        // atingido porque a remocao e pelos vivos capturados.
        relogio.postDelayed({
            contextos.entries.removeAll { entrada ->
                vivos.any { it === entrada.value }
            }
        }, 350)
    }

    /**
     * Fundo ocioso dorme: onSuspend, WebView destruida,
     * extensao continua ligada e o servico continua de pe
     * (acordar por evento precisa do processo vivo). Storage,
     * alarmes e DNR estao no disco/memoria do hospedeiro e
     * nao se perdem; portas longas e sessao de depuracao
     * impedem o sono (decisao em CicloVida.deveDormir).
     */
    private fun dormirFundo(extensao: ExtensaoInstalada) {
        if (!fundos.containsKey(extensao.id)) return
        sonosFundo++
        retorno.registrar(
            "Extensoes: fundo de ${extensao.nomeResolvido} " +
                "dormiu ocioso (acorda por evento)"
        )
        desligarFundo(
            extensao.id,
            CicloVida.EstadoFundo.DORMINDO,
            manterFila = true,
        )
    }

    /** Acorda o fundo dormindo para entregar evento/mensagem. */
    private fun acordarFundo(
        extensao: ExtensaoInstalada,
        motivo: String,
    ) {
        if (encerrando || paradoPeloUsuario || !extensao.ativa) return
        if (fundos.containsKey(extensao.id)) return
        acordadasFundo++
        retorno.registrar(
            "Extensoes: fundo de ${extensao.nomeResolvido} " +
                "acordou ($motivo)"
        )
        ligarFundo(extensao, dispararStartup = false)
    }

    /**
     * Parar na notificacao: fundos encerram (onSuspend),
     * servico desce, alarme do Android cancela. Extensoes
     * continuam ligadas no registro; fundo so volta ao
     * reabrir o app ou ligar na tela. A sessao de controle e
     * outro servico e nao e tocada.
     */
    private fun pararFundosPeloUsuario() {
        paradoPeloUsuario = true
        for (id in fundos.keys.toList()) {
            desligarFundo(
                id, CicloVida.EstadoFundo.PARADO_PELO_USUARIO,
            )
        }
        cancelarAlarmeAndroid()
        sincronizarServico()
        retorno.registrar(
            "Extensoes: fundo parado pelo Sandro na " +
                "notificacao; volta ao reabrir o app"
        )
        retorno.avisar(
            "Fundo da extensao parado. Reabra o app para voltar."
        )
    }

    private fun portasLongasDoFundo(id: String): Int =
        portas.values.count { porta ->
            if (porta[0] != id) {
                false
            } else {
                listOfNotNull(porta[2], porta[3]).any { token ->
                    contextos[token]?.let {
                        it.extensaoId == id &&
                            it.contexto == Extensoes.Contexto.FUNDO
                    } == true
                }
            }
        }

    private fun situacaoFundo(
        extensao: ExtensaoInstalada,
    ): CicloVida.SituacaoFundo = CicloVida.SituacaoFundo(
        estadoApp = estadoApp,
        ligadoDesdeMs = ligadoDesdeFundo[extensao.id] ?: 0L,
        ultimaAtividadeMs = ultimaAtividadeFundo[extensao.id] ?: 0L,
        portasLongas = portasLongasDoFundo(extensao.id),
        sessoesDebugger = sessoesDebugger.values.count {
            it.extensaoId == extensao.id
        },
        proximoAlarmeMs = alarmesPorExtensao[extensao.id]
            ?.proximoVencimentoMs(),
    )

    private val manutencaoRunnable = Runnable { manutencao() }

    private fun agendarManutencao() {
        if (encerrando) return
        relogio.removeCallbacks(manutencaoRunnable)
        val agora = System.currentTimeMillis()
        val proximoAlarme = instaladas
            .filter { it.ativa }
            .mapNotNull {
                alarmesPorExtensao[it.id]?.proximoVencimentoMs()
            }
            .minOrNull()
        var prazoInterno: Long? = null
        fun considerar(prazo: Long) {
            val atual = prazoInterno
            if (atual == null || prazo < atual) prazoInterno = prazo
        }
        CicloVida.intervaloHeartbeatMs(estadoApp)?.let { intervalo ->
            considerar(ultimoHeartbeatMs + intervalo)
        }
        for (extensao in instaladas.filter {
            it.ativa && fundos.containsKey(it.id)
        }) {
            val situacao = situacaoFundo(extensao)
            considerar(
                situacao.ultimaAtividadeMs +
                    CicloVida.OCIOSO_PARA_DORMIR_MS
            )
            considerar(
                situacao.ligadoDesdeMs +
                    CicloVida.TETO_VIDA_FUNDO_MS
            )
        }
        val atraso = CicloVida.atrasoManutencaoMs(
            estadoApp, agora, proximoAlarme, prazoInterno,
        )
        relogio.postDelayed(manutencaoRunnable, atraso)
    }

    /**
     * Manutencao periodica adaptativa: entrega alarmes
     * vencidos, dorme fundo ocioso, reinicia fundo velho,
     * heartbeat fora da tela, reagenda a si mesma e o alarme
     * do Android. Com a CPU dormindo ela nao roda; quem
     * acorda e o alarme inexacto. Sem busy-loop: atraso
     * calculado em CicloVida.atrasoManutencaoMs.
     */
    private fun manutencao() {
        if (encerrando) return
        manutencoes++
        verificarAlarmes()
        val agora = System.currentTimeMillis()
        for (extensao in instaladas.filter {
            it.ativa && fundos.containsKey(it.id)
        }) {
            if (CicloVida.deveReiniciarLigando(
                    estadoFundo(extensao.id),
                    ligadoDesdeFundo[extensao.id] ?: agora,
                    agora,
                )
            ) {
                registrarDiagnostico(
                    extensao.id, "ciclo de vida",
                    "fundo nao terminou de carregar em 2 min; " +
                        "reiniciando",
                )
                desligarFundo(
                    extensao.id,
                    CicloVida.EstadoFundo.LIGANDO,
                    manterFila = true,
                )
                relogio.postDelayed({
                    if (extensao.ativa && !paradoPeloUsuario &&
                        !encerrando
                    ) {
                        ligarFundo(extensao, dispararStartup = false)
                    }
                }, 350)
                continue
            }
            val situacao = situacaoFundo(extensao)
            when {
                CicloVida.deveReiniciarPorTeto(situacao, agora) -> {
                    reiniciosTeto++
                    retorno.registrar(
                        "Extensoes: fundo de " +
                            "${extensao.nomeResolvido} reiniciou " +
                            "limpo pelo teto de vida (12 h); " +
                            "storage/alarmes/DNR preservados"
                    )
                    desligarFundo(
                        extensao.id,
                        CicloVida.EstadoFundo.LIGANDO,
                        manterFila = true,
                    )
                    relogio.postDelayed({
                        if (extensao.ativa && !paradoPeloUsuario &&
                            !encerrando
                        ) {
                            ligarFundo(
                                extensao, dispararStartup = false,
                            )
                        }
                    }, 350)
                }
                CicloVida.deveDormir(situacao, agora) ->
                    dormirFundo(extensao)
            }
        }
        val intervaloHeartbeat =
            CicloVida.intervaloHeartbeatMs(estadoApp)
        if (intervaloHeartbeat != null &&
            agora - ultimoHeartbeatMs >= intervaloHeartbeat
        ) {
            ultimoHeartbeatMs = agora
            for ((id, webView) in fundos) {
                if (estadoFundo(id) == CicloVida.EstadoFundo.VIVO) {
                    try {
                        webView.evaluateJavascript("void 0", null)
                        heartbeats++
                    } catch (e: Exception) {
                        // fundo morrendo: proxima manutencao ve
                    }
                }
            }
        }
        agendarAlarmeAndroid()
        agendarManutencao()
    }

    /**
     * Entrega alarmes vencidos uma vez (periodico coalescido
     * pela propria lista: periodos perdidos nao viram
     * rajada). Fundo dormindo acorda e recebe pela fila;
     * parado pelo usuario nao consome: entrega ao reabrir.
     */
    private fun verificarAlarmes() {
        if (encerrando || paradoPeloUsuario) return
        val agora = System.currentTimeMillis()
        for ((id, alarmes) in alarmesPorExtensao) {
            val extensao = instaladas.firstOrNull { it.id == id }
                ?: continue
            if (!extensao.ativa) continue
            val vencidos = alarmes.vencidos(agora)
            if (vencidos.isEmpty()) continue
            // Periodico reagendado precisa persistir, senao a
            // morte do processo reentrega o mesmo vencimento.
            persistirAlarmes(id)
            for (alarme in vencidos) {
                val entrega = {
                    marcarAtividadeFundo(id)
                    dispararEvento(
                        id, Extensoes.Contexto.FUNDO,
                        "alarms.onAlarm",
                        listOf(alarmeMapa(alarme)),
                    )
                }
                if (fundos.containsKey(id) &&
                    estadoFundo(id) == CicloVida.EstadoFundo.VIVO
                ) {
                    entrega()
                } else {
                    filaDe(id).enfileirar(
                        "alarme:${alarme.nome}", entrega, agora,
                    )
                    acordarFundo(extensao, "alarme ${alarme.nome}")
                }
            }
        }
    }

    private fun pendingIntentAlarmeAndroid(): PendingIntent =
        PendingIntent.getBroadcast(
            contextoApp, 8773,
            Intent(contextoApp, AlarmeExtensaoReceiver::class.java)
                .apply {
                    action = AlarmeExtensaoReceiver.ACAO_ALARME
                },
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE,
        )

    /**
     * Agenda (ou cancela) o alarme inexacto do Android para o
     * proximo chrome.alarms. Mesmo instante ja agendado nao
     * reagenda. Falha nao derruba nada: o polling de
     * manutencao e o reabrir entregam, com atraso declarado.
     */
    private fun agendarAlarmeAndroid() {
        if (encerrando || paradoPeloUsuario) {
            cancelarAlarmeAndroid()
            return
        }
        val proximo = instaladas
            .filter { it.ativa }
            .mapNotNull {
                alarmesPorExtensao[it.id]?.proximoVencimentoMs()
            }
            .minOrNull()
        val instante = CicloVida.instanteAlarmeAndroidMs(
            agoraElapsedMs = SystemClock.elapsedRealtime(),
            agoraParedeMs = System.currentTimeMillis(),
            proximoAlarmeParedeMs = proximo,
        )
        if (instante == ultimoInstanteAlarmeAndroidMs) return
        try {
            val alarmes = contextoApp
                .getSystemService(AlarmManager::class.java)
            if (instante == null) {
                alarmes?.cancel(pendingIntentAlarmeAndroid())
            } else {
                alarmes?.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    instante,
                    pendingIntentAlarmeAndroid(),
                )
            }
            ultimoInstanteAlarmeAndroidMs = instante
        } catch (e: Exception) {
            retorno.registrar(
                "Extensoes: alarme do Android nao agendou; " +
                    "alarme da extensao entrega ao acordar/reabrir"
            )
        }
    }

    private fun cancelarAlarmeAndroid() {
        ultimoInstanteAlarmeAndroidMs = null
        try {
            contextoApp.getSystemService(AlarmManager::class.java)
                ?.cancel(pendingIntentAlarmeAndroid())
        } catch (e: Exception) {
            // ja cancelado / processo encerrando
        }
    }

    /**
     * Sobe/desce/atualiza o servico em primeiro plano da
     * extensao conforme os titulares (extensoes ligadas com
     * service_worker), parado pelo usuario e encerramento.
     * Subir so com o app na tela ou servico ja de pe
     * (restricao do Android 12+); fora disso registra e a
     * proxima abertura tenta. Falha nao desliga extensao:
     * fundo segue enquanto o processo viver, diagnostico
     * mostra o servico parado.
     */
    private fun sincronizarServico() {
        val titulares = instaladas
            .filter {
                it.ativa && CicloVida.precisaFundo(
                    it.manifesto.serviceWorker
                )
            }
            .map { it.id }
            .toSet()
        for (id in titulares - titularesServico) {
            titularesServico += id
            semaforoServico.adquirir()
        }
        for (id in titularesServico - titulares) {
            titularesServico -= id
            semaforoServico.liberar()
        }
        val decisao = CicloVida.decidirServico(
            quantidadeComFundo = semaforoServico.titulares,
            paradoPeloUsuario = paradoPeloUsuario,
            encerrando = encerrando,
        )
        if (!decisao.manter) {
            ultimosNomesServico = null
            try {
                contextoApp.stopService(
                    ExtensaoService.intent(contextoApp, emptyList())
                )
            } catch (e: Exception) {
                // ja parado
            }
            return
        }
        if (estadoApp != CicloVida.EstadoApp.VISIVEL &&
            !ExtensaoService.ativo
        ) {
            if (!servicoFalhou) {
                servicoFalhou = true
                retorno.registrar(
                    "Extensoes: servico de fundo aguardando o " +
                        "app voltar a tela para subir " +
                        "(restricao do Android)"
                )
            }
            return
        }
        val nomes = instaladas
            .filter { it.id in titulares }
            .map { it.nomeResolvido }
        if (ExtensaoService.ativo && nomes == ultimosNomesServico) {
            return
        }
        try {
            contextoApp.startForegroundService(
                ExtensaoService.intent(contextoApp, nomes)
            )
            servicoFalhou = false
            ultimosNomesServico = nomes
        } catch (e: Exception) {
            servicoFalhou = true
            ultimosNomesServico = null
            retorno.registrar(
                "Extensoes: servico de fundo nao subiu " +
                    "(${e.javaClass.simpleName}); fundo segue " +
                    "enquanto o processo viver"
            )
            for (id in titulares) {
                registrarDiagnostico(
                    id, "ciclo de vida",
                    "servico em primeiro plano nao subiu: " +
                        (e.message ?: e.javaClass.simpleName),
                )
            }
        }
    }

    /** Resumo do ciclo de vida para a tela/diagnostico. */
    fun resumoCicloVida(extensao: ExtensaoInstalada): String {
        val fundo = if (!CicloVida.precisaFundo(
                extensao.manifesto.serviceWorker
            )
        ) {
            "sem fundo (sem service_worker)"
        } else if (!extensao.ativa) {
            "fundo desligado"
        } else {
            "fundo " + CicloVida.rotuloEstadoFundo(
                estadoFundo(extensao.id)
            )
        }
        val servico = if (ExtensaoService.ativo) {
            "servico em segundo plano de pe"
        } else {
            "servico em segundo plano parado"
        }
        return "$fundo - $servico - " +
            CicloVida.rotuloEstadoApp(estadoApp)
    }

    private fun origem(id: String) = "https://$id.extensao.ginga.local/"

    private fun paginaFundo(
        extensao: ExtensaoInstalada,
        token: String,
    ): String {
        val config = configJson(
            extensao, token, "fundo", sufixoDe(token),
        )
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
        // Service worker nao tem documento nem visibilidade:
        // a pagina sintetica declara visible e da um
        // requestAnimationFrame por timer, para codigo da
        // extensao nao pausar achando que a aba escondeu nem
        // travar esperando quadro que janela escondida nao
        // desenha. Nao tocamos no WebSocket nem nos timers
        // dela; isto e so o ambiente do fundo emulado.
        val ambienteFundo = "<script>(function(){" +
            "try{Object.defineProperty(document,'hidden'," +
            "{get:function(){return false;}});" +
            "Object.defineProperty(document,'visibilityState'," +
            "{get:function(){return 'visible';}});}catch(e){}" +
            "var seq=0,pend={};" +
            "window.requestAnimationFrame=function(cb){" +
            "var id=++seq;pend[id]=setTimeout(function(){" +
            "delete pend[id];cb(performance.now());},16);" +
            "return id;};" +
            "window.cancelAnimationFrame=function(id){" +
            "if(pend[id]){clearTimeout(pend[id]);" +
            "delete pend[id];}};" +
            "})();</script>"
        return """
            <!doctype html><html><head><meta charset="utf-8"></head>
            <body>$ambienteFundo<script>window.__gingaExtConfig=$config;</script>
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
        sufixo: String = "",
    ): String = Extensoes.Json.escrever(
        mapOf(
            "token" to token,
            "contexto" to contextoNome,
            "id" to extensao.id,
            "sufixo" to sufixo,
            "manifesto" to extensao.manifesto.bruto,
            "idioma" to "pt-BR",
            "mensagensI18n" to catalogoI18n(extensao),
        )
    ).replace("</", "<\\/")

    private fun sufixoDe(token: String): String =
        contextos[token]?.sufixo ?: ""

    private fun catalogoI18n(
        extensao: ExtensaoInstalada,
    ): Map<String, String> {
        cacheCatalogo[extensao.id]?.let { return it }
        val catalogo = catalogoI18nDoDisco(extensao)
        cacheCatalogo[extensao.id] = catalogo
        return catalogo
    }

    private fun catalogoI18nDoDisco(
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

    /**
     * WebView de fundo/painel/popup/opcoes.
     *
     * Login no painel: link ou navegacao para fora da origem da
     * extensao abre em ABA (o painel fica onde estava, com o
     * estado dele), window.open vira aba de autenticacao com
     * teto anti-spam, e os cookies sao os do perfil do
     * navegador (mesmo CookieManager das abas), persistindo
     * entre aberturas do painel. Fundo nao navega para fora nem
     * abre janela.
     */
    private fun novaWebViewExtensao(
        extensao: ExtensaoInstalada,
        tipo: Extensoes.Contexto,
    ): WebView {
        val webView = WebView(contexto)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            // Explicito, nao so default (auditoria 5).
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            safeBrowsingEnabled = true
            setGeolocationEnabled(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            if (tipo == Extensoes.Contexto.FUNDO) {
                // Fundo fora da tela: pre-raster fora da tela
                // ajuda o renderer a nao ser tratado como
                // descartavel; midia nao espera gesto (service
                // worker nao tem gesto).
                offscreenPreRaster = true
                mediaPlaybackRequiresUserGesture = false
            }
            if (tipo != Extensoes.Contexto.FUNDO) {
                // Popup de autenticacao (window.open) e links
                // target=_blank do painel viram aba.
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = true
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance()
            .setAcceptThirdPartyCookies(webView, true)
        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(
                mensagem: ConsoleMessage?,
            ): Boolean {
                val nivel = mensagem?.messageLevel()
                if (nivel == ConsoleMessage.MessageLevel.ERROR ||
                    nivel == ConsoleMessage.MessageLevel.WARNING
                ) {
                    registrarDiagnostico(
                        extensao.id,
                        rotuloContexto(tipo) + " console",
                        (mensagem?.message() ?: "") + " (" +
                            (mensagem?.sourceId() ?: "") + ":" +
                            (mensagem?.lineNumber() ?: 0) + ")",
                    )
                }
                return true
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?,
            ): Boolean {
                if (tipo == Extensoes.Contexto.FUNDO) {
                    registrarDiagnostico(
                        extensao.id, "fundo",
                        "window.open do fundo recusado",
                    )
                    return false
                }
                if (!popupPermitido(extensao.id)) {
                    registrarDiagnostico(
                        extensao.id, rotuloContexto(tipo),
                        "popup recusado: teto de janelas por minuto",
                    )
                    retorno.avisar(
                        "Popup da extensao recusado (muitos em " +
                            "pouco tempo)"
                    )
                    return false
                }
                val transporte = resultMsg?.obj
                    as? WebView.WebViewTransport ?: return false
                val abaPopup = retorno.webViewParaPopupAutenticacao()
                    ?: return false
                transporte.webView = abaPopup
                resultMsg.sendToTarget()
                registrarDiagnostico(
                    extensao.id, rotuloContexto(tipo),
                    "popup de autenticacao aberto em aba",
                )
                return true
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?,
            ): WebResourceResponse? {
                val url = request?.url?.toString() ?: return null
                servirArquivoExtensao(
                    extensao, url, view,
                    apenasWar = Logic.ehDocumentoEmoldurado(
                        request?.isForMainFrame == true,
                        Logic.cabecalho(
                            request?.requestHeaders,
                            "Sec-Fetch-Dest",
                        ),
                    ),
                    origemPagina = view?.url,
                    refererPagina = Logic.cabecalho(
                        request?.requestHeaders, "Referer",
                    ),
                    framePrincipal =
                        request?.isForMainFrame == true,
                )?.let {
                    return it
                }
                // Fundo/painel nao furam SSRF/DNS: mesma regra
                // da aba para qualquer outro destino http(s).
                if (url.startsWith("http://") ||
                    url.startsWith("https://")
                ) {
                    if (!retorno.urlPermitidaParaExtensao(url)) {
                        registrarDiagnostico(
                            extensao.id, rotuloContexto(tipo),
                            "pedido bloqueado (endereco nao " +
                                "publico): $url",
                        )
                        return WebResourceResponse(
                            "text/plain", "utf-8", 403, "Forbidden",
                            null, ByteArrayInputStream(ByteArray(0)),
                        )
                    }
                }
                return null
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                CookieManager.getInstance().flush()
                if (fundos[extensao.id] !== view) return
                estadoFundoPorExtensao[extensao.id] =
                    CicloVida.EstadoFundo.VIVO
                fundoVivoDesdeMs[extensao.id] =
                    System.currentTimeMillis()
                marcarAtividadeFundo(extensao.id)
                val chave = instalacaoPendente.remove(extensao.id)
                if (chave != null) {
                    preferencias.edit().putBoolean(chave, true).apply()
                    val (motivo, anterior) =
                        motivoInstalacao.remove(extensao.id)
                            ?: ("install" to null)
                    val dados = mutableMapOf<String, Any?>(
                        "reason" to motivo,
                    )
                    if (anterior != null) {
                        dados["previousVersion"] = anterior
                    }
                    dispararEvento(
                        extensao.id, Extensoes.Contexto.FUNDO,
                        "runtime.onInstalled",
                        listOf(dados),
                    )
                }
                if (startupPendente.remove(extensao.id)) {
                    dispararEvento(
                        extensao.id, Extensoes.Contexto.FUNDO,
                        "runtime.onStartup", emptyList(),
                    )
                }
                // Entregas que esperaram o fundo acordar
                // (alarme, mensagem, evento), na ordem, sem
                // duplicar e sem velharia (validade da fila).
                for (entrega in filaDe(extensao.id)
                    .drenar(System.currentTimeMillis())
                ) {
                    try {
                        entrega()
                    } catch (e: Exception) {
                        registrarDiagnostico(
                            extensao.id, "ciclo de vida",
                            "entrega pos-acordar falhou: " +
                                (e.message ?: e.javaClass.simpleName),
                        )
                    }
                }
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detalhe: android.webkit.RenderProcessGoneDetail?,
            ): Boolean {
                // Renderer morto (memoria) nao derruba o app:
                // fundo religa limpo, painel registra. Storage/
                // alarmes/DNR estao fora do renderer.
                registrarDiagnostico(
                    extensao.id, rotuloContexto(tipo),
                    "processo de renderizacao morreu" +
                        if (detalhe?.didCrash() == true) {
                            " (crash)"
                        } else {
                            " (sistema matou)"
                        },
                )
                if (tipo != Extensoes.Contexto.FUNDO) {
                    // Painel/popup/opcoes com renderer morto:
                    // destroi a WebView (exigencia do Android
                    // apos este callback) e fecha o painel em
                    // vez de deixar dialogo com view morta.
                    try {
                        (view?.parent as? ViewGroup)?.removeView(view)
                        view?.destroy()
                    } catch (e: Exception) {
                    }
                    retorno.fecharPaineisDaExtensao(extensao.id)
                }
                if (tipo == Extensoes.Contexto.FUNDO &&
                    fundos[extensao.id] === view
                ) {
                    fundos.remove(extensao.id)
                    estadoFundoPorExtensao[extensao.id] =
                        CicloVida.EstadoFundo.DORMINDO
                    try {
                        (view?.parent as? ViewGroup)?.removeView(view)
                        view?.destroy()
                    } catch (e: Exception) {
                        // ja morto
                    }
                    if (extensao.ativa && !paradoPeloUsuario &&
                        !encerrando
                    ) {
                        // So zera o backoff quem ficou vivo de
                        // verdade (>= 60 s); carregar e morrer
                        // em seguida continua escalando.
                        val vivoDesde = fundoVivoDesdeMs
                            .remove(extensao.id)
                        if (vivoDesde != null &&
                            System.currentTimeMillis() -
                            vivoDesde >= 60_000
                        ) {
                            mortesRendererSeguidas.remove(
                                extensao.id,
                            )
                        }
                        val mortes = (mortesRendererSeguidas[
                            extensao.id
                        ] ?: 0) + 1
                        mortesRendererSeguidas[extensao.id] = mortes
                        val atraso = CicloVida
                            .atrasoReligarRenderer(mortes)
                        if (atraso == null) {
                            registrarDiagnostico(
                                extensao.id, "ciclo de vida",
                                "renderer morreu $mortes vezes " +
                                    "seguidas; fundo fica " +
                                    "dormindo ate evento ou " +
                                    "reabrir o app",
                            )
                        } else {
                            relogio.postDelayed({
                                acordarFundo(
                                    extensao, "renderer morreu",
                                )
                            }, atraso)
                        }
                    }
                }
                return true
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                erro: WebResourceError?,
            ) {
                if (request?.isForMainFrame == true) {
                    registrarDiagnostico(
                        extensao.id, rotuloContexto(tipo),
                        "erro ao carregar ${request.url}: " +
                            (erro?.description ?: erro?.errorCode),
                    )
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                resposta: WebResourceResponse?,
            ) {
                if (request?.isForMainFrame == true &&
                    (resposta?.statusCode ?: 0) >= 400
                ) {
                    registrarDiagnostico(
                        extensao.id, rotuloContexto(tipo),
                        "HTTP ${resposta?.statusCode} em " +
                            "${request.url}",
                    )
                }
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: android.webkit.SslErrorHandler?,
                erro: android.net.http.SslError?,
            ) {
                // Erro de certificado nunca e ignorado, nem no
                // painel de login.
                handler?.cancel()
                registrarDiagnostico(
                    extensao.id, rotuloContexto(tipo),
                    "erro de certificado; pagina bloqueada: " +
                        (erro?.url ?: ""),
                )
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val url = request?.url?.toString() ?: return true
                if (url.startsWith(origem(extensao.id))) return false
                // Subframe do painel nao e link externo: nao abre
                // aba nem sai do painel (mesmo bug da loja na
                // 0.8.0, aqui sequestrando o painel). Esquema
                // inerte e http/https permitido seguem no iframe;
                // o resto bloqueia em silencio. Fundo continua
                // sem navegar para fora em nenhum frame.
                if (request?.isForMainFrame == false &&
                    tipo != Extensoes.Contexto.FUNDO
                ) {
                    return Logic.decidirNavegacao(
                        url, framePrincipal = false,
                        cachePositivo = false,
                    ) != Logic.DecisaoNavegacao.PERMITIR
                }
                if (tipo == Extensoes.Contexto.FUNDO) {
                    registrarDiagnostico(
                        extensao.id, "fundo",
                        "navegacao do fundo para fora recusada: $url",
                    )
                    return true
                }
                // Painel/popup/opcoes: link externo abre em aba
                // e o painel continua na pagina da extensao
                // (fluxo de login sem perder o painel).
                if (url.startsWith("http://") ||
                    url.startsWith("https://")
                ) {
                    if (!retorno.urlPermitidaParaExtensao(url)) {
                        registrarDiagnostico(
                            extensao.id, rotuloContexto(tipo),
                            "link externo bloqueado: $url",
                        )
                        return true
                    }
                    relogio.post {
                        retorno.criarAbaReal(url, true)
                    }
                    registrarDiagnostico(
                        extensao.id, rotuloContexto(tipo),
                        "link externo aberto em aba: $url",
                    )
                    return true
                }
                registrarDiagnostico(
                    extensao.id, rotuloContexto(tipo),
                    "navegacao recusada (esquema nao suportado): $url",
                )
                return true
            }
        }
        return webView
    }

    private fun rotuloContexto(tipo: Extensoes.Contexto): String =
        when (tipo) {
            Extensoes.Contexto.FUNDO -> "fundo"
            Extensoes.Contexto.CONTEUDO -> "conteudo"
            Extensoes.Contexto.PAINEL -> "painel"
            Extensoes.Contexto.POPUP -> "popup"
            Extensoes.Contexto.OPCOES -> "opcoes"
        }

    /** No maximo 5 popups por minuto por extensao. */
    private fun popupPermitido(id: String): Boolean {
        val agora = System.currentTimeMillis()
        val fila = popupsRecentes.getOrPut(id) { ArrayDeque() }
        synchronized(fila) {
            while (fila.isNotEmpty() && agora - fila.first() > 60_000) {
                fila.removeFirst()
            }
            if (fila.size >= 5) return false
            fila.addLast(agora)
            return true
        }
    }

    /** Serve arquivo do pacote; null = deixa a rede responder. */
    fun servirArquivoExtensao(
        extensao: ExtensaoInstalada,
        url: String,
        view: WebView? = null,
        apenasWar: Boolean = false,
        origemPagina: String? = null,
        refererPagina: String? = null,
        framePrincipal: Boolean = true,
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
        // So https na porta padrao, sem userinfo: http:// ou
        // porta estranha no host falso nao serve arquivo nem
        // recebe ponte (auditoria 5).
        if (uri.scheme?.lowercase() != "https" ||
            uri.userInfo != null ||
            (uri.port != -1 && uri.port != 443)
        ) {
            return WebResourceResponse(
                "text/plain", "utf-8", 403, "Forbidden", null,
                ByteArrayInputStream(ByteArray(0)),
            )
        }
        val refererHost = try {
            java.net.URI(refererPagina ?: "").host?.lowercase()
        } catch (e: Exception) {
            null
        }
        var caminho = (uri.rawPath ?: "/").removePrefix("/")
            .substringBefore('?').substringBefore('#')
        if (caminho.isBlank()) caminho = "index.html"
        if (caminho == "__ginga/ponte.js") {
            // Ponte e subrecurso da pagina privilegiada:
            // libera pelo Referer da propria origem; iframe
            // atacante (Referer externo) nao baixa.
            if (!extensao.ativa ||
                refererHost !=
                    "${extensao.id}.extensao.ginga.local"
            ) {
                return WebResourceResponse(
                    "text/plain", "utf-8", 403, "Forbidden", null,
                    ByteArrayInputStream(ByteArray(0)),
                )
            }
            val ponte = contexto.assets.open("extensoes/ponte.js")
                .readBytes()
            return WebResourceResponse(
                "text/javascript", "utf-8", ByteArrayInputStream(ponte),
            )
        }
        if (!Extensoes.caminhoSeguro(caminho) ||
            caminho.startsWith("__ginga/")
        ) {
            return WebResourceResponse(
                "text/plain", "utf-8", 403, "Forbidden", null,
                ByteArrayInputStream(ByteArray(0)),
            )
        }
        // Aba comum so recebe web_accessible_resources
        // declarados; fundo/painel/popup/aba aberta pela
        // propria extensao (WebView registrada para ESTA
        // extensao) recebem o pacote. Antes qualquer .html
        // abria em aba comum e ganhava contexto privilegiado
        // com token (auditoria 5, achado principal).
        val registrado = if (view == null) {
            null
        } else {
            synchronized(tokensPorWebView) { tokensPorWebView[view] }
        }
        val vivoRegistrado = registrado?.first?.let { contextos[it] }
        // Subframe em aba: so WAR inerte, nunca pagina
        // privilegiada com ponte/token emoldurada por pagina
        // atacante (re-auditoria 0.8.1 rodada 2).
        // Subrecurso nao-WAR so para documento da propria
        // origem (Referer); iframe atacante em view
        // registrada cai no portao WAR.
        val ehWebViewExtensao = !apenasWar && extensao.ativa &&
            (framePrincipal || refererHost ==
                "${extensao.id}.extensao.ginga.local") &&
            vivoRegistrado != null &&
            vivoRegistrado.extensaoId == extensao.id &&
            vivoRegistrado.contexto != Extensoes.Contexto.CONTEUDO
        if (!extensao.ativa) {
            return WebResourceResponse(
                "text/plain", "utf-8", 403, "Forbidden", null,
                ByteArrayInputStream(ByteArray(0)),
            )
        }
        if (!ehWebViewExtensao) {
            val acessivel = extensao.manifesto.recursosDetalhados
                .any { recurso ->
                    !recurso.soExtensoes &&
                    recurso.matches.any { padraoOrigem ->
                        // Sem Referer fora do frame principal
                        // nao herda o topo: fail-closed.
                        val origem = refererPagina
                            ?.takeIf { refererHost !=
                                "${extensao.id}.extensao.ginga.local" }
                            ?: origemPagina?.takeIf {
                                framePrincipal
                            }
                        origem != null &&
                            padraoOrigem.casa(origem)
                    } &&
                    recurso.arquivos.any { padrao ->
                        Extensoes.PadraoMatch.casaCuringa(
                            padrao, caminho,
                        )
                    }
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
        // Ponte so para WebView ja registrada para esta
        // extensao. WAR aberto em aba comum e pagina inerte,
        // sem token nem chrome.* privilegiado.
        if (mime == "text/html" && view != null &&
            ehWebViewExtensao && registrado != null
        ) {
            val (token, contextoNome) = registrado
            if (token.isNotEmpty()) {
                if (arquivo.length() > 8 * 1024 * 1024) {
                    return WebResourceResponse(
                        "text/plain", "utf-8", 413, "Too Large",
                        null, ByteArrayInputStream(ByteArray(0)),
                    )
                }
                val original = arquivo.readText(Charsets.UTF_8)
                val injecao = "<script>window.__gingaExtConfig=" +
                    configJson(
                        extensao, token, contextoNome, sufixoDe(token),
                    ) +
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

    // Rastreadores por aba para webNavigation SPA/fragmento e
    // titulo (tabs.onUpdated so quando muda de verdade).
    private val rastreadoresNavegacao =
        ConcurrentHashMap<Int, Extensoes.RastreadorNavegacao>()
    private val tituloPorAba = ConcurrentHashMap<Int, String>()

    private fun rastreador(abaId: Int): Extensoes.RastreadorNavegacao =
        rastreadoresNavegacao.getOrPut(abaId) {
            Extensoes.RastreadorNavegacao()
        }

    fun aoComecarPagina(abaId: Int, webView: WebView, url: String) {
        // Navegacao nova: o contexto de conteudo continua (o
        // token esta no bootstrap registrado), mas o caminho de
        // volta da pagina antiga morre e os ouvintes zeram ate
        // a ponte nova avisar.
        for (vivo in contextos.values) {
            if (vivo.contexto == Extensoes.Contexto.CONTEUDO &&
                vivo.abaId == abaId
            ) {
                vivo.proxy = null
                vivo.temOuvinteMensagem = false
            }
        }
        injetadas.keys.removeAll { it.startsWith("$abaId:") }
        rastreador(abaId).comecou(url)
        tituloPorAba.remove(abaId)
        if (!suportaMundoIsolado && !suportaDocumentStart) {
            // Sem AndroidX no WebView: injecao antiga, best-effort.
            injetar(abaId, webView, url, "document_start")
        }
        // WebView nao tem callback de commit: onCommitted sai
        // junto do comeco (aproximacao declarada; a ordem
        // beforeNavigate -> committed -> completed e a do Chrome).
        // Navegar NAO desanexa o debugger (paridade com o Chrome:
        // o alvo e o mesmo); fechar a aba desanexa.
        dispararWebNavigation("webNavigation.onBeforeNavigate", abaId, url)
        dispararWebNavigation("webNavigation.onCommitted", abaId, url)
        dispararTabsOnUpdated(
            abaId, mapOf("status" to "loading", "url" to url),
        )
    }

    fun aoTerminarPagina(abaId: Int, webView: WebView, url: String) {
        rastreador(abaId).terminou(url)
        if (!suportaMundoIsolado && !suportaDocumentStart) {
            injetar(abaId, webView, url, "document_end")
        }
        // document_idle nao tem evento AndroidX: entra ao
        // terminar, no mundo isolado via proxy quando houver.
        injetar(abaId, webView, url, "document_idle")
        dispararWebNavigation("webNavigation.onCompleted", abaId, url)
        dispararTabsOnUpdated(
            abaId, mapOf("status" to "complete", "url" to url),
        )
    }

    /** doUpdateVisitedHistory: SPA (pushState) e fragmento. */
    fun aoHistoricoAtualizado(
        abaId: Int,
        url: String,
        recarregando: Boolean,
    ) {
        val eventos = rastreador(abaId)
            .historicoAtualizado(url, recarregando)
        for (evento in eventos) {
            dispararWebNavigation("webNavigation.$evento", abaId, url)
        }
        if (eventos.isNotEmpty()) {
            dispararTabsOnUpdated(abaId, mapOf("url" to url))
        }
    }

    /** Erro de rede/certificado no frame principal. */
    fun aoErroPagina(abaId: Int, url: String, codigoAndroid: Int) {
        for (extensao in instaladas.filter { it.ativa }) {
            if (!extensao.manifesto.temPermissao("webNavigation")) {
                continue
            }
            dispararEvento(
                extensao.id, Extensoes.Contexto.FUNDO,
                "webNavigation.onErrorOccurred",
                listOf(
                    mapOf(
                        "tabId" to abaId,
                        "url" to url,
                        "frameId" to 0,
                        "error" to Extensoes.erroNavegacaoChrome(
                            codigoAndroid
                        ),
                        "timeStamp" to System.currentTimeMillis(),
                    )
                ),
            )
        }
    }

    /** Titulo novo da aba (tabs.onUpdated so na mudanca). */
    fun aoTituloMudou(abaId: Int, titulo: String) {
        if (titulo.startsWith("ginga-cdp-")) return
        if (tituloPorAba.put(abaId, titulo) == titulo) return
        dispararTabsOnUpdated(abaId, mapOf("title" to titulo))
    }

    private fun dispararTabsOnUpdated(
        abaId: Int,
        mudancas: Map<String, Any?>,
    ) {
        sincronizarAbas()
        val aba = registroAbas.get(abaId)
        for (extensao in instaladas.filter { it.ativa }) {
            if (!extensao.manifesto.temPermissao("tabs")) continue
            dispararEvento(
                extensao.id, Extensoes.Contexto.FUNDO,
                "tabs.onUpdated",
                listOf(
                    abaId,
                    mudancas,
                    aba?.paraMapa() ?: mapOf(
                        "id" to abaId, "windowId" to 1,
                    ),
                ),
            )
        }
    }

    /** tabGroups.onRemoved dos grupos que ficaram vazios. */
    private fun dispararGruposRemovidos() {
        val removidos = registroAbas.consumirGruposRemovidos()
        if (removidos.isEmpty()) return
        for (grupo in removidos) {
            for (extensao in instaladas.filter { it.ativa }) {
                if (!extensao.manifesto.temPermissao("tabGroups")) {
                    continue
                }
                dispararEvento(
                    extensao.id, Extensoes.Contexto.FUNDO,
                    "tabGroups.onRemoved",
                    listOf(grupo.paraMapa()),
                )
            }
        }
    }

    fun aoFecharAba(abaId: Int) {
        contextos.entries.removeAll { it.value.abaId == abaId }
        injetadas.keys.removeAll { it.startsWith("$abaId:") }
        rastreadoresNavegacao.remove(abaId)
        tituloPorAba.remove(abaId)
        alvoConhecidoPorAba.remove(abaId)
        // Debugger da aba fecha com ela (onDetach target_closed).
        fecharSessoesDebugger("target_closed", abaId = abaId)
        // Grupo que ficou vazio some (tabGroups.onRemoved).
        sincronizarAbas()
        registroAbas.remover(listOf(abaId))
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
        dispararGruposRemovidos()
    }

    fun aoAtivarAba(abaId: Int) {
        for (extensao in instaladas.filter { it.ativa }) {
            if (!extensao.manifesto.temPermissao("tabs")) continue
            dispararEvento(
                extensao.id, Extensoes.Contexto.FUNDO, "tabs.onActivated",
                listOf(mapOf("tabId" to abaId, "windowId" to 1)),
            )
            dispararEvento(
                extensao.id, Extensoes.Contexto.FUNDO,
                "tabs.onHighlighted",
                listOf(
                    mapOf(
                        "windowId" to 1,
                        "tabIds" to listOf(abaId),
                    )
                ),
            )
        }
    }

    fun aoFecharPainel(webView: WebView) {
        contextos.entries.removeAll { it.value.webView === webView }
        synchronized(tokensPorWebView) {
            tokensPorWebView.remove(webView)
        }
        CookieManager.getInstance().flush()
    }

    // ------------------------- content script (AndroidX)

    /**
     * Prepara uma aba para content scripts: canal de mensagens
     * e scripts de document_start/document_end registrados
     * antes de qualquer navegacao. Chamado na criacao da aba e
     * para as abas existentes quando o hospedeiro sobe.
     */
    fun prepararWebViewAba(webView: WebView, abaId: Int) {
        synchronized(abasPreparadas) {
            abasPreparadas.add(webView)
            abaIdPorWebView[webView] = abaId
        }
        // Interface antiga como reserva (token-gated): so e
        // usada se o canal de mensagens nao existir, e so
        // existe com alguma extensao ligada (pagina nao precisa
        // enxergar a interface a toa).
        try {
            if (instaladas.any { it.ativa }) {
                webView.addJavascriptInterface(Ponte(webView), "GingaExt")
            }
            if (suportaCanalMensagens && !suportaMundoIsolado) {
                registrarListenerCompartilhado(webView)
            }
        } catch (e: Exception) {
            retorno.registrar(
                "Extensoes: ponte da aba nao registrou " +
                    "(${e.javaClass.simpleName})",
            )
        }
        for (extensao in instaladas.filter { it.ativa }) {
            try {
                registrarContentScripts(webView, extensao)
            } catch (e: Exception) {
                // Content script que nao registra nao derruba
                // a aba nem as outras extensoes (0.8.2).
                registrarDiagnostico(
                    extensao.id, "arranque",
                    "content script nao registrou: " +
                        (e.message ?: e.javaClass.simpleName),
                )
            }
        }
    }

    private fun nomeMundo(extensaoId: String) = "ginga-ext-$extensaoId"

    /** Interface GingaExt nas abas so com extensao ligada. */
    private fun atualizarInterfaceAbas() {
        val algumaAtiva = instaladas.any { it.ativa }
        for (webView in abasPreparadas.toList()) {
            relogio.post {
                try {
                    if (algumaAtiva) {
                        webView.addJavascriptInterface(
                            Ponte(webView), "GingaExt",
                        )
                    } else {
                        webView.removeJavascriptInterface("GingaExt")
                    }
                } catch (e: Exception) {
                }
            }
        }
    }

    private fun registrarListenerCompartilhado(webView: WebView) {
        val chave = "*compartilhado*"
        synchronized(listenersPorWebView) {
            val registrados = listenersPorWebView.getOrPut(webView) {
                mutableSetOf()
            }
            if (!registrados.add(chave)) return
        }
        try {
            WebViewCompat.addWebMessageListener(
                webView, "GingaExtMsg", setOf("*"),
                listenerCanal(webView),
            )
        } catch (e: Exception) {
            synchronized(listenersPorWebView) {
                listenersPorWebView[webView]?.remove(chave)
            }
        }
    }

    /**
     * Registra document_start/document_end da extensao nesta
     * aba. Com mundo isolado, cada extensao tem o seu mundo e
     * o seu canal; sem, script de document_start no mundo
     * principal (antes da pagina) e canal compartilhado com
     * token. Sem nenhum dos dois, vale a injecao antiga.
     */
    private fun registrarContentScripts(
        webView: WebView,
        extensao: ExtensaoInstalada,
    ) {
        if (!suportaMundoIsolado && !suportaDocumentStart) return
        val abaId = synchronized(abasPreparadas) {
            abaIdPorWebView[webView]
        } ?: return
        removerHandlers(webView, extensao.id)
        val geracao = synchronized(geracaoRegistro) {
            val mapa = geracaoRegistro.getOrPut(webView) {
                mutableMapOf()
            }
            val nova = (mapa[extensao.id] ?: 0) + 1
            mapa[extensao.id] = nova
            nova
        }
        val token = contextoConteudo(webView, extensao, abaId)
        val ponte = ponteFonte()
        val matcher = matcherJs() ?: return
        val handlers = mutableListOf<ScriptHandler>()
        relogio.post {
            val geracaoAtual = synchronized(geracaoRegistro) {
                geracaoRegistro[webView]?.get(extensao.id)
            }
            if (geracaoAtual != geracao || !extensao.ativa ||
                extensao !in instaladas
            ) {
                return@post
            }
            try {
                if (suportaMundoIsolado && suportaCanalMensagens) {
                    val mundo = WebViewCompat.getExecutionWorld(
                        webView, nomeMundo(extensao.id),
                    )
                    val chaveListener = extensao.id
                    val jaTem = synchronized(listenersPorWebView) {
                        !listenersPorWebView.getOrPut(webView) {
                            mutableSetOf()
                        }.add(chaveListener)
                    }
                    if (!jaTem) {
                        WebViewCompat.addWebMessageListener(
                            webView, "GingaExtMsg", setOf("*"),
                            mundo, listenerCanal(webView),
                        )
                    }
                    // Sem script em document_start, a ponte
                    // ainda entra no comeco (mundo isolado +
                    // canal) para document_end/idle acharem o
                    // chrome.* pronto.
                    if (extensao.manifesto.scriptsConteudo.isNotEmpty() &&
                        extensao.manifesto.scriptsConteudo.none {
                            it.runAt == "document_start"
                        }
                    ) {
                        val soPonte = Extensoes.ScriptConteudo(
                            matches = extensao.manifesto
                                .scriptsConteudo.flatMap { it.matches },
                            excludeMatches = emptyList(),
                            js = emptyList(),
                            css = emptyList(),
                            runAt = "document_start",
                            allFrames = false,
                            matchAboutBlank = false,
                        )
                        handlers += WebViewCompat.addJavaScriptOnEvent(
                            webView,
                            bootstrapDe(
                                extensao, token, soPonte, ponte, matcher,
                            ),
                            WebViewCompat.INJECTION_EVENT_DOCUMENT_START,
                            PacoteExtensao.regrasOrigem(soPonte.matches),
                            mundo,
                        )
                    }
                    for (script in extensao.manifesto.scriptsConteudo) {
                        val evento = when (script.runAt) {
                            "document_start" ->
                                WebViewCompat.INJECTION_EVENT_DOCUMENT_START
                            "document_end" ->
                                WebViewCompat.INJECTION_EVENT_DOCUMENT_END
                            else -> continue
                        }
                        handlers += WebViewCompat.addJavaScriptOnEvent(
                            webView,
                            bootstrapDe(
                                extensao, token, script, ponte, matcher,
                            ),
                            evento,
                            PacoteExtensao.regrasOrigem(script.matches),
                            mundo,
                        )
                    }
                } else if (suportaDocumentStart) {
                    for (script in extensao.manifesto.scriptsConteudo) {
                        if (script.runAt != "document_start") continue
                        handlers += WebViewCompat
                            .addDocumentStartJavaScript(
                                webView,
                                bootstrapDe(
                                    extensao, token, script,
                                    ponte, matcher,
                                ),
                                PacoteExtensao.regrasOrigem(
                                    script.matches
                                ),
                            )
                    }
                }
            } catch (e: Exception) {
                registrarDiagnostico(
                    extensao.id, "conteudo",
                    "registro de content script falhou: ${e.message}",
                )
            }
            synchronized(handlersPorWebView) {
                handlersPorWebView.getOrPut(webView) {
                    mutableMapOf()
                }[extensao.id] = handlers
            }
        }
    }

    private fun removerHandlers(webView: WebView, extensaoId: String) {
        synchronized(geracaoRegistro) {
            val mapa = geracaoRegistro.getOrPut(webView) {
                mutableMapOf()
            }
            mapa[extensaoId] = (mapa[extensaoId] ?: 0) + 1
        }
        val antigos = synchronized(handlersPorWebView) {
            handlersPorWebView[webView]?.remove(extensaoId)
        } ?: return
        relogio.post {
            for (handler in antigos) {
                try {
                    handler.remove()
                } catch (e: Exception) {
                }
            }
        }
    }

    /** Desliga content script da extensao em todas as abas. */
    private fun removerContentScripts(extensaoId: String) {
        for (webView in abasPreparadas.toList()) {
            removerHandlers(webView, extensaoId)
            if (suportaMundoIsolado && suportaCanalMensagens) {
                val tinha = synchronized(listenersPorWebView) {
                    listenersPorWebView[webView]?.remove(extensaoId)
                        ?: false
                }
                if (tinha) {
                    relogio.post {
                        try {
                            val mundo = WebViewCompat.getExecutionWorld(
                                webView, nomeMundo(extensaoId),
                            )
                            WebViewCompat.removeWebMessageListener(
                                webView, mundo, "GingaExtMsg",
                            )
                        } catch (e: Exception) {
                        }
                    }
                }
            }
        }
    }

    /**
     * Extensao ligada/instalada com a pagina ja aberta: sem
     * mundo isolado da para injetar agora (mundo principal);
     * com mundo isolado, so na proxima navegacao/recarga —
     * declarado na tela de extensoes.
     */
    private fun injetarImediatoSePossivel(extensao: ExtensaoInstalada) {
        if (suportaMundoIsolado) return
        for (webView in abasPreparadas.toList()) {
            val abaId = synchronized(abasPreparadas) {
                abaIdPorWebView[webView]
            } ?: continue
            val url = webView.url ?: continue
            injetar(abaId, webView, url, "document_start")
            injetar(abaId, webView, url, "document_end")
            injetar(abaId, webView, url, "document_idle")
        }
    }

    private fun ponteFonte(): String =
        ponteCache ?: lerAssetTexto("extensoes/ponte.js")
            .also { ponteCache = it }

    private fun matcherJs(): String? =
        matcherCache ?: PacoteExtensao.extrairMatcherJs(ponteFonte())
            .also { matcherCache = it }

    /** Token estavel do contexto de conteudo (aba + extensao). */
    private fun contextoConteudo(
        webView: WebView,
        extensao: ExtensaoInstalada,
        abaId: Int,
    ): String {
        val existente = contextos.entries.firstOrNull {
            it.value.extensaoId == extensao.id &&
                it.value.contexto == Extensoes.Contexto.CONTEUDO &&
                it.value.webView === webView
        }?.key
        if (existente != null) return existente
        return registrarContexto(
            extensao.id, Extensoes.Contexto.CONTEUDO, webView, abaId,
        )
    }

    private fun bootstrapDe(
        extensao: ExtensaoInstalada,
        token: String,
        script: Extensoes.ScriptConteudo,
        ponte: String,
        matcher: String,
    ): String {
        val css = script.css.mapNotNull {
            lerArquivoExtensao(extensao, it)
        }
        val js = script.js.mapNotNull {
            lerArquivoExtensao(extensao, it)
        }
        return PacoteExtensao.montarBootstrapConteudo(
            configJson = configJson(
                extensao, token, "conteudo", sufixoDe(token),
            ),
            ponteFonte = ponte,
            matcherJs = matcher,
            padroes = script.matches.map { it.original },
            exclusoes = script.excludeMatches.map { it.original },
            css = css,
            scriptsJs = js,
            sufixoErro = sufixoDe(token),
            apenasFramePrincipal = !script.allFrames,
        )
    }

    /**
     * Injecao por fase fora do registro AndroidX: document_idle
     * sempre; document_start/end so no fallback sem AndroidX
     * ou na ligacao com a pagina ja aberta. Com proxy do mundo
     * isolado, o codigo roda la dentro; sem, evaluateJavascript
     * no mundo principal com config em clausura.
     */
    private fun injetar(
        abaId: Int,
        webView: WebView,
        url: String,
        fase: String,
    ) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        if (Extensoes.ehUrlPaginaExtensao(url)) return
        for (extensao in instaladas.filter { it.ativa }) {
            val scripts = extensao.manifesto.scriptsPara(url, fase)
            if (scripts.isEmpty()) continue
            val chave = "$abaId:${extensao.id}:$fase"
            if (injetadas[chave] == url) continue
            injetadas[chave] = url
            val token = contextoConteudo(webView, extensao, abaId)
            val ponte = ponteFonte()
            val matcher = matcherJs() ?: continue
            val vivo = contextos[token]
            for (script in scripts) {
                val codigo = bootstrapDe(
                    extensao, token, script, ponte, matcher,
                )
                val proxy = vivo?.proxy
                relogio.post {
                    try {
                        if (proxy != null && suportaMundoIsolado) {
                            proxy.executeJavaScript(codigo, null)
                        } else {
                            webView.evaluateJavascript(codigo, null)
                        }
                    } catch (e: Exception) {
                        registrarDiagnostico(
                            extensao.id, "conteudo",
                            "injecao $fase falhou: ${e.message}",
                        )
                    }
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
        val chaveCache = extensao.id + ":" + caminho
        cacheArquivos[chaveCache]?.let { return it }
        val arquivo = File(extensao.pasta, caminho)
        if (!arquivo.canonicalPath.startsWith(
                extensao.pasta.canonicalPath + File.separator
            ) || !arquivo.isFile
        ) {
            return null
        }
        // Teto de leitura: script/css/catalogo acima de 8 MB
        // nao entra na memoria (bundle oficial e ~2,6 MiB no
        // total; arquivo solto maior que isso e abuso/erro).
        if (arquivo.length() > 8 * 1024 * 1024) return null
        val texto = arquivo.readText(Charsets.UTF_8)
        if (texto.length <= 2 * 1024 * 1024 &&
            cacheArquivos.size < 16
        ) {
            cacheArquivos[chaveCache] = texto
        }
        return texto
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
        val sufixo = UUID.randomUUID().toString()
            .replace("-", "").take(16)
        contextos[token] = ContextoVivo(
            extensaoId, contextoTipo, webView, abaId,
            sufixo = sufixo,
        )
        if (contextoTipo != Extensoes.Contexto.CONTEUDO) {
            synchronized(tokensPorWebView) {
                tokensPorWebView[webView] = token to when (contextoTipo) {
                    Extensoes.Contexto.FUNDO -> "fundo"
                    Extensoes.Contexto.PAINEL -> "painel"
                    Extensoes.Contexto.POPUP -> "popup"
                    Extensoes.Contexto.OPCOES -> "opcoes"
                    Extensoes.Contexto.CONTEUDO -> "conteudo"
                }
            }
        }
        // A interface so existe com token valido e amarrada a
        // esta WebView: token vazado nao chama de outra pagina.
        webView.addJavascriptInterface(Ponte(webView), "GingaExt")
        return token
    }

    /**
     * Canal de mensagens do AndroidX (content script). O
     * envelope traz o token; a origem precisa ser de um site
     * que a extensao pode acessar, e o proxy de resposta fica
     * guardado no contexto (caminho de volta no mesmo mundo).
     */
    private fun listenerCanal(
        webView: WebView,
    ): WebViewCompat.WebMessageListener =
        WebViewCompat.WebMessageListener { view, mensagem, origem, _, proxy ->
            try {
                val texto = mensagem.data ?: return@WebMessageListener
                if (texto.length > 4 * 1024 * 1024) {
                    return@WebMessageListener
                }
                val envelope = Extensoes.Json.analisarObjeto(texto)
                val token = envelope["token"] as? String
                    ?: return@WebMessageListener
                val vivo = contextos[token]
                    ?: return@WebMessageListener
                if (vivo.webView !== webView || view !== webView) {
                    return@WebMessageListener
                }
                val extensao = instaladas.firstOrNull {
                    it.id == vivo.extensaoId
                } ?: return@WebMessageListener
                if (!origemPermitida(extensao, origem)) {
                    registrarDiagnostico(
                        extensao.id, "conteudo",
                        "mensagem de origem nao permitida recusada: " +
                            origem,
                    )
                    return@WebMessageListener
                }
                vivo.proxy = proxy
                val idCallback = (envelope["id"] as? Number)
                    ?.toInt() ?: 0
                val api = envelope["api"] as? String
                    ?: return@WebMessageListener
                val args = envelope["args"] as? List<*>
                    ?: emptyList<Any?>()
                despachar(vivo, idCallback, api, args)
            } catch (e: Exception) {
                // Canal nunca derruba o processo.
            }
        }

    /** Origem (esquema+host) dentro do que a extensao acessa. */
    private fun origemPermitida(
        extensao: ExtensaoInstalada,
        origem: Uri?,
    ): Boolean {
        val esquema = origem?.scheme?.lowercase() ?: return false
        val host = origem.host?.lowercase() ?: return false
        if (esquema != "http" && esquema != "https") return false
        if (host.endsWith(".extensao.ginga.local")) return false
        val padroes = extensao.manifesto.hostPermissoes +
            extensao.manifesto.scriptsConteudo.flatMap { it.matches }
        if (padroes.isEmpty()) return false
        return padroes.any { padrao ->
            val original = padrao.original
            if (original == "<all_urls>") {
                true
            } else {
                val esquemaPadrao = original.substringBefore("://")
                val hostPadrao = original.substringAfter("://", "")
                    .substringBefore('/')
                (esquemaPadrao == "*" || esquemaPadrao == esquema) &&
                    when {
                        hostPadrao == "*" -> true
                        hostPadrao.startsWith("*.") -> {
                            val dominio = hostPadrao.removePrefix("*.")
                            host == dominio ||
                                host.endsWith(".$dominio")
                        }
                        else -> host == hostPadrao
                    }
            }
        }
    }

    // Interface generica amarrada a WebView: quem chama se
    // identifica pelo token E precisa estar na WebView do
    // contexto. Fundo/painel usam este caminho; content script
    // prefere o canal de mensagens.
    private inner class Ponte(private val webView: WebView) {
        @JavascriptInterface
        fun chamar(
            tokenRecebido: String,
            idCallback: Int,
            api: String,
            argsJson: String,
        ) {
            try {
                val vivo = contextos[tokenRecebido] ?: return
                if (vivo.webView !== webView) return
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
            try {
                Extensoes.Json.escrever(resultado)
            } catch (e: Exception) {
                // Resultado fundo demais: erro claro, nao
                // promessa pendurada (auditoria 5).
                return responder(
                    vivo, idCallback, null,
                    "Result could not be serialized.",
                )
            }
        }
        enviarParaContexto(
            vivo, "resposta",
            mapOf(
                "id" to idCallback,
                "resultadoJson" to resultadoJson,
                "erro" to erro,
            ),
        )
    }

    private fun dispararEvento(
        extensaoId: String,
        destino: Extensoes.Contexto,
        nome: String,
        dados: List<Any?>,
        abaId: Int? = null,
    ) {
        var entregou = false
        for (vivo in contextos.values) {
            if (vivo.extensaoId != extensaoId) continue
            if (vivo.contexto != destino) continue
            if (abaId != null && vivo.abaId != abaId) continue
            entregou = true
            if (destino == Extensoes.Contexto.FUNDO) {
                marcarAtividadeFundo(extensaoId)
            }
            enviarEventoPara(vivo, nome, dados)
        }
        if (!entregou && destino == Extensoes.Contexto.FUNDO &&
            CicloVida.eventoAcordaFundo(nome) &&
            estadoFundo(extensaoId) in setOf(
                CicloVida.EstadoFundo.DORMINDO,
                CicloVida.EstadoFundo.LIGANDO,
            )
        ) {
            // Fundo dormindo acorda por evento (MV3): o evento
            // espera na fila e entrega uma vez apos a carga.
            val extensao = instaladas.firstOrNull {
                it.id == extensaoId && it.ativa
            } ?: return
            filaDe(extensaoId).enfileirar(
                "evento:$nome:${System.nanoTime()}",
                { dispararEvento(extensaoId, destino, nome, dados, abaId) },
                System.currentTimeMillis(),
            )
            acordarFundo(extensao, "evento $nome")
        }
    }

    private fun enviarEventoPara(
        vivo: ContextoVivo,
        nome: String,
        dados: List<Any?>,
    ) {
        enviarParaContexto(
            vivo, "evento",
            mapOf(
                "nome" to nome,
                "dadosJson" to Extensoes.Json.escrever(dados),
            ),
        )
    }

    /**
     * Entrega resposta/evento no mundo certo: pelo proxy do
     * canal (content script, mundo isolado) ou pela funcao
     * global com sufixo do contexto (fundo/painel e fallback).
     */
    private fun enviarParaContexto(
        vivo: ContextoVivo,
        tipo: String,
        campos: Map<String, Any?>,
    ) {
        val proxy = vivo.proxy
        relogio.post {
            try {
                if (proxy != null) {
                    proxy.postMessage(
                        Extensoes.Json.escrever(
                            mapOf("tipo" to tipo) + campos
                        )
                    )
                } else if (tipo == "resposta") {
                    val js = "window.__gingaExtResponder_" +
                        vivo.sufixo + " && window.__gingaExtResponder_" +
                        vivo.sufixo + "(" + campos["id"] + "," +
                        Extensoes.Json.escrever(
                            campos["resultadoJson"] as? String
                        ) + "," +
                        Extensoes.Json.escrever(
                            campos["erro"] as? String
                        ) + ");"
                    vivo.webView.evaluateJavascript(js, null)
                } else {
                    val js = "window.__gingaExtEvento_" + vivo.sufixo +
                        " && window.__gingaExtEvento_" + vivo.sufixo +
                        "(" +
                        Extensoes.Json.escrever(
                            campos["nome"] as? String
                        ) + "," +
                        Extensoes.Json.escrever(
                            campos["dadosJson"] as? String
                        ) + ");"
                    vivo.webView.evaluateJavascript(js, null)
                }
            } catch (e: Exception) {
                // contexto morto: nada a entregar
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
                        "parentFrameId" to -1,
                        "transitionType" to "link",
                        "transitionQualifiers" to emptyList<String>(),
                        "timeStamp" to System.currentTimeMillis(),
                    )
                ),
            )
        }
    }

    /**
     * Aba aberta pela propria extensao para a pagina dela:
     * registra o contexto PAINEL na WebView da aba e carrega
     * de novo, agora com ponte. Aba comum que navega para a
     * origem falsa nao passa por aqui e nao ganha token.
     */
    private fun registrarAbaPaginaPropria(
        extensao: ExtensaoInstalada,
        abaId: Int,
        url: String,
    ) {
        val webView = retorno.webViewDaAba(abaId) ?: return
        val jaRegistrado = synchronized(tokensPorWebView) {
            tokensPorWebView[webView]?.first
        }?.let { contextos[it] }
        if (jaRegistrado == null ||
            jaRegistrado.extensaoId != extensao.id
        ) {
            registrarContexto(
                extensao.id, Extensoes.Contexto.PAINEL,
                webView, abaId,
            )
        }
        webView.loadUrl(url)
    }

    // ------------------------------------------------------ despacho

    private fun despachar(
        vivo: ContextoVivo,
        idCallback: Int,
        api: String,
        args: List<*>,
    ) {
        if (vivo.contexto == Extensoes.Contexto.FUNDO) {
            marcarAtividadeFundo(vivo.extensaoId)
        }
        val extensao = instaladas.firstOrNull { it.id == vivo.extensaoId }
        if (extensao == null || !extensao.ativa) {
            responder(vivo, idCallback, null, "Extension not active")
            return
        }
        // APIs internas da ponte (portas/respostas).
        when (api) {
            "__pronto" -> {
                // Contexto vivo; no canal, o proxy ja foi
                // guardado pelo listener.
                return
            }
            "__erroJs" -> {
                registrarDiagnostico(
                    extensao.id,
                    rotuloContexto(vivo.contexto) + " erro JS",
                    args.getOrNull(1) as? String ?: "erro sem texto",
                )
                return
            }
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
                entregarPorta(
                    Extensoes.chavePorta(extensao.id, idPorta),
                    idPorta, args.getOrNull(1), vivo,
                )
                return
            }
            "__portaDesconectar" -> {
                val idPorta = args.getOrNull(0) as? String ?: return
                desconectarPorta(
                    Extensoes.chavePorta(extensao.id, idPorta),
                    idPorta, vivo, null,
                )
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
            // Rate limit por extensao+API: loop da extensao nao
            // inunda o registro nem expulsa acao util.
            val chaveLog = extensao.id + ":" + api
            val agoraLog = System.currentTimeMillis()
            val ultimoLog = ultimoLogDespacho[chaveLog] ?: 0L
            if (agoraLog - ultimoLog >= 10_000) {
                ultimoLogDespacho[chaveLog] = agoraLog
                retorno.registrar(
                    "Extensoes: " +
                        PacoteExtensao.textoExibicaoSeguro(
                            extensao.nomeResolvido, 60,
                        ) + " chamou $api"
                )
            }
        }
        val erroPermissao = Extensoes.erroDespacho(extensao.manifesto, api)
        if (erroPermissao != null) {
            responder(vivo, idCallback, null, erroPermissao)
            return
        }

        fun ok(resultado: Any?) = responder(vivo, idCallback, resultado, null)
        fun erro(mensagem: String) {
            registrarDiagnostico(
                extensao.id, rotuloContexto(vivo.contexto),
                "$api: $mensagem",
            )
            responder(vivo, idCallback, null, mensagem)
        }
        fun mapa(indice: Int): Map<String, Any?> =
            (args.getOrNull(indice) as? Map<*, *>)
                ?.entries?.associate { it.key.toString() to it.value }
                ?: emptyMap()
        fun texto(indice: Int): String? = args.getOrNull(indice) as? String
        fun numero(indice: Int): Int? =
            (args.getOrNull(indice) as? Number)?.toInt()
        fun idsDe(bruto: Any?): List<Int> = when (bruto) {
            is Number -> listOf(bruto.toInt())
            is List<*> -> bruto.mapNotNull {
                (it as? Number)?.toInt()
            }
            else -> emptyList()
        }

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
                val chavePorta =
                    Extensoes.chavePorta(extensao.id, idPorta)
                portas[chavePorta] = arrayOf(
                    extensao.id, nome, tokenDe(vivo), tokenFundo,
                )
                if (estadoFundo(extensao.id) in setOf(
                        CicloVida.EstadoFundo.DORMINDO,
                        CicloVida.EstadoFundo.LIGANDO,
                    ) &&
                    extensao.ativa && !paradoPeloUsuario &&
                    !encerrando
                ) {
                    // Porta longa acorda o fundo e, uma vez
                    // aberta, segura ele vivo (sem sono).
                    filaDe(extensao.id).enfileirar(
                        "porta:$idPorta",
                        {
                            val novoToken = contextos.entries
                                .firstOrNull {
                                    it.value.extensaoId ==
                                        extensao.id &&
                                        it.value.contexto ==
                                        Extensoes.Contexto.FUNDO
                                }?.key
                            portas[chavePorta]?.let { it[3] = novoToken }
                            dispararEvento(
                                extensao.id,
                                Extensoes.Contexto.FUNDO,
                                "__novaPorta",
                                listOf(
                                    idPorta, nome,
                                    remetenteMapa(extensao, vivo),
                                ),
                            )
                        },
                        System.currentTimeMillis(),
                    )
                    acordarFundo(extensao, "porta $nome")
                } else {
                    dispararEvento(
                        extensao.id, Extensoes.Contexto.FUNDO,
                        "__novaPorta",
                        listOf(
                            idPorta, nome,
                            remetenteMapa(extensao, vivo),
                        ),
                    )
                }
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
                        if (paginaPropria) {
                            registrarAbaPaginaPropria(
                                extensao, id, url,
                            )
                        }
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
                    if (novaUrl != null &&
                        novaUrl.startsWith(origem(extensao.id))
                    ) {
                        registrarAbaPaginaPropria(
                            extensao, id, novaUrl,
                        )
                    } else {
                        novaUrl?.let { retorno.navegarAbaReal(id, it) }
                    }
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
                portas[Extensoes.chavePorta(extensao.id, idPorta)] =
                    arrayOf(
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
                if (CicloVida.decidirOperacao(
                        CicloVida.Operacao.CAPTURA_ABA_VISIVEL,
                        estadoApp, abaAtras = false,
                    ) == CicloVida.Desfecho.ERRO_CLARO
                ) {
                    // Fora da tela nao ha desenho atual: erro
                    // claro em vez de bitmap velho/em branco
                    // como se fosse a pagina de agora.
                    return erro(
                        "Cannot capture tab: browser is not " +
                            "in the foreground"
                    )
                }
                sincronizarAbas()
                val ativa = registroAbas.ativa()
                if (ativa == null ||
                    Extensoes.ehUrlPaginaExtensao(ativa.url) ||
                    !extensao.manifesto.podeAcessar(ativa.url)
                ) {
                    return erro(
                        "Cannot capture tab without host permission"
                    )
                }
                // Desenho na UI; compressao fora dela e resposta
                // assincrona (responder/erro/ok aceitam qualquer
                // thread: enviarParaContexto posta na UI).
                relogio.post {
                    retorno.capturarVisivel { captura ->
                        if (captura == null) {
                            erro("Failed to capture tab")
                        } else {
                            ok(captura)
                        }
                    }
                }
            }
            "tabs.group" -> {
                val opcoes = mapa(0)
                val ids = idsDe(opcoes["tabIds"])
                val grupoId = (opcoes["groupId"] as? Number)?.toInt()
                sincronizarAbas()
                val grupoExistia = grupoId != null &&
                    registroAbas.grupos.any { it.id == grupoId }
                val grupo = registroAbas.agrupar(ids, grupoId)
                if (grupo == null) {
                    erro("No group with id: $grupoId")
                } else {
                    ok(grupo.id)
                    if (!grupoExistia) {
                        dispararEvento(
                            extensao.id, Extensoes.Contexto.FUNDO,
                            "tabGroups.onCreated",
                            listOf(grupo.paraMapa()),
                        )
                    }
                    for (id in ids) {
                        dispararTabsOnUpdated(
                            id, mapOf("groupId" to grupo.id),
                        )
                    }
                    dispararGruposRemovidos()
                }
            }
            "tabs.ungroup" -> {
                val ids = idsDe(args.getOrNull(0))
                sincronizarAbas()
                registroAbas.desagrupar(ids)
                ok(null)
                for (id in ids) {
                    dispararTabsOnUpdated(id, mapOf("groupId" to -1))
                }
                dispararGruposRemovidos()
            }
            "tabs.move" -> {
                val bruto = args.getOrNull(0)
                val ids = idsDe(bruto)
                val propriedades = mapa(1)
                val indice = (propriedades["index"] as? Number)
                    ?.toInt() ?: -1
                sincronizarAbas()
                val inexistente = ids.firstOrNull {
                    registroAbas.get(it) == null
                }
                if (ids.isEmpty() || inexistente != null) {
                    erro("No tab with id: ${inexistente ?: ""}")
                } else {
                    relogio.post {
                        val movidas = registroAbas.mover(ids, indice)
                        retorno.moverAbasReais(ids, indice)
                        sincronizarAbas()
                        for ((aba, de, para) in movidas) {
                            for (outra in instaladas.filter {
                                it.ativa
                            }) {
                                if (!outra.manifesto
                                        .temPermissao("tabs")
                                ) {
                                    continue
                                }
                                dispararEvento(
                                    outra.id,
                                    Extensoes.Contexto.FUNDO,
                                    "tabs.onMoved",
                                    listOf(
                                        aba.id,
                                        mapOf(
                                            "windowId" to 1,
                                            "fromIndex" to de,
                                            "toIndex" to para,
                                        ),
                                    ),
                                )
                            }
                        }
                        val mapas = ids.mapNotNull {
                            registroAbas.get(it)?.paraMapa()
                        }
                        ok(if (bruto is List<*>) mapas else mapas.firstOrNull())
                    }
                }
            }
            "tabs.reload", "tabs.goBack", "tabs.goForward" -> {
                val id = numero(0) ?: retorno.abaAtivaId()
                sincronizarAbas()
                if (registroAbas.get(id) == null) {
                    erro("No tab with id: $id")
                } else {
                    relogio.post {
                        when (api) {
                            "tabs.reload" -> retorno.recarregarAbaReal(id)
                            "tabs.goBack" -> retorno.voltarAbaReal(id)
                            else -> retorno.avancarAbaReal(id)
                        }
                    }
                    ok(null)
                }
            }
            "tabGroups.query" -> {
                val consulta = mapa(0)
                val titulo = consulta["title"] as? String
                val cor = consulta["color"] as? String
                val recolhido = consulta["collapsed"] as? Boolean
                sincronizarAbas()
                ok(
                    registroAbas.grupos
                        .filter {
                            (titulo == null || it.titulo == titulo) &&
                                (cor == null || it.cor == cor) &&
                                (recolhido == null ||
                                    it.recolhido == recolhido)
                        }
                        .map { it.paraMapa() }
                )
            }
            "tabGroups.get" -> {
                sincronizarAbas()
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
            "tabGroups.move" -> {
                val grupoId = numero(0)
                val indice = (mapa(1)["index"] as? Number)
                    ?.toInt() ?: -1
                sincronizarAbas()
                val resultado = grupoId?.let {
                    registroAbas.moverGrupo(it, indice)
                }
                if (resultado == null) {
                    erro("No group with id: $grupoId")
                } else {
                    val (grupo, _) = resultado
                    val idsGrupo = registroAbas.abas
                        .filter { it.grupoId == grupo.id }
                        .map { it.id }
                    relogio.post {
                        retorno.moverAbasReais(idsGrupo, indice)
                        sincronizarAbas()
                    }
                    ok(grupo.paraMapa())
                    dispararEvento(
                        extensao.id, Extensoes.Contexto.FUNDO,
                        "tabGroups.onMoved", listOf(grupo.paraMapa()),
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
                val falhaCss = Extensoes.validarExecucaoScript(
                    extensao.manifesto, urlAlvo, false,
                )
                if (falhaCss != null) {
                    return erro(falhaCss)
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
                if (!alarmes.podeCriar(nome)) {
                    return erro("Too many alarms")
                }
                alarmes.criar(
                    nome,
                    System.currentTimeMillis(),
                    (opcoes["when"] as? Number)?.toLong(),
                    (opcoes["delayInMinutes"] as? Number)?.toDouble(),
                    (opcoes["periodInMinutes"] as? Number)?.toDouble(),
                )
                persistirAlarmes(extensao.id)
                agendarAlarmeAndroid()
                agendarManutencao()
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
                agendarAlarmeAndroid()
                agendarManutencao()
                ok(existia)
            }
            "alarms.clearAll" -> {
                val existia = alarmesDe(extensao.id).limparTodos()
                persistirAlarmes(extensao.id)
                agendarAlarmeAndroid()
                agendarManutencao()
                ok(existia)
            }

            "sidePanel.setOptions" -> {
                val caminho = mapa(0)["path"] as? String
                if (caminho != null &&
                    !Extensoes.caminhoSeguro(caminho)
                ) {
                    erro("Invalid side panel path: $caminho")
                } else {
                    caminho?.let {
                        caminhoPainelPorExtensao[extensao.id] = it
                    }
                    ok(null)
                }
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
                } else if (CicloVida.decidirOperacao(
                        CicloVida.Operacao.ABRIR_PAINEL,
                        estadoApp, abaAtras = false,
                    ) == CicloVida.Desfecho.PAUSA
                ) {
                    // Painel e interface para ele: com a tela
                    // desligada nao acorda nem abre as cegas;
                    // fica registrado e ele abre ao voltar.
                    painelPendente = extensao to caminho
                    registrarDiagnostico(
                        extensao.id, "ciclo de vida",
                        "sidePanel.open com a tela desligada; " +
                            "painel abre ao voltar",
                    )
                    ok(null)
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
                seloPorExtensao[extensao.id] =
                    (mapa(0)["text"] as? String ?: "").take(16)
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
                synchronized(lista) {
                    if (lista.size >= 200) {
                        erro("Too many context menu items")
                        return@synchronized
                    }
                    val ids = lista.mapNotNull {
                        it["id"] as? String
                    }.toSet()
                    val falha = Extensoes.MenusContexto
                        .validarCriacao(propriedades, ids)
                    if (falha != null) {
                        erro(falha)
                    } else {
                        var id = propriedades["id"] as? String
                        if (id == null) {
                            var n = lista.size + 1
                            while ("menu-$n" in ids) n++
                            id = "menu-$n"
                        }
                        val titulo = (propriedades["title"]
                            as? String)?.take(200)
                        lista += propriedades +
                            ("id" to id) +
                            (if (titulo != null) {
                                mapOf("title" to titulo)
                            } else {
                                emptyMap()
                            })
                        ok(id)
                    }
                }
            }
            "contextMenus.update" -> {
                val id = texto(0)
                val lista = menusContexto[extensao.id]
                if (lista == null) {
                    erro("No menu item with id: $id")
                } else {
                    synchronized(lista) {
                        val indice = lista.indexOfFirst {
                            it["id"] == id
                        }
                        if (indice < 0) {
                            erro("No menu item with id: $id")
                        } else {
                            // id nao muda no update.
                            lista[indice] = lista[indice] +
                                (mapa(1) - "id")
                            ok(null)
                        }
                    }
                }
            }
            "contextMenus.remove" -> {
                val lista = menusContexto[extensao.id]
                val removido = if (lista == null) {
                    false
                } else {
                    synchronized(lista) {
                        // Filhos do removido somem junto.
                        val alvo = texto(0)
                        val antes = lista.size
                        lista.removeAll {
                            it["id"] == alvo || it["parentId"] == alvo
                        }
                        lista.size < antes
                    }
                }
                if (removido) ok(null)
                else erro("No menu item with id: ${texto(0)}")
            }
            "contextMenus.removeAll" -> {
                menusContexto[extensao.id]?.let { lista ->
                    synchronized(lista) { lista.clear() }
                }
                ok(null)
            }

            "declarativeNetRequest.updateDynamicRules" -> {
                val opcoes = mapa(0)
                val remover = (opcoes["removeRuleIds"] as? List<*>)
                    ?.mapNotNull { (it as? Number)?.toInt() } ?: emptyList()
                val adicionar = Extensoes.validarRegrasDnr(
                    opcoes["addRules"]
                )
                carregarDnr(extensao.id)
                val lista = regrasDnr.getOrPut(extensao.id) {
                    mutableListOf()
                }
                val (mescladas, falhaDnr) = synchronized(lista) {
                    val resultado = Extensoes.mesclarRegrasDnr(
                        lista.toList(), remover, adicionar,
                    )
                    if (resultado.second == null) {
                        lista.clear()
                        lista += resultado.first
                    }
                    resultado
                }
                if (falhaDnr != null) {
                    erro(falhaDnr)
                } else {
                    persistirDnr(extensao.id)
                    ok(null)
                }
            }
            "declarativeNetRequest.getDynamicRules" -> {
                carregarDnr(extensao.id)
                ok(
                    synchronized(regrasDnr[extensao.id] ?: Any()) {
                        regrasDnr[extensao.id]?.toList()
                    } ?: emptyList<Any?>()
                )
            }
            "declarativeNetRequest.updateSessionRules" -> {
                val opcoes = mapa(0)
                val remover = (opcoes["removeRuleIds"] as? List<*>)
                    ?.mapNotNull { (it as? Number)?.toInt() } ?: emptyList()
                val adicionar = Extensoes.validarRegrasDnr(
                    opcoes["addRules"]
                )
                val lista = regrasSessaoDnr.getOrPut(extensao.id) {
                    mutableListOf()
                }
                val falhaSessao = synchronized(lista) {
                    val resultado = Extensoes.mesclarRegrasDnr(
                        lista.toList(), remover, adicionar,
                    )
                    if (resultado.second == null) {
                        lista.clear()
                        lista += resultado.first
                    }
                    resultado.second
                }
                if (falhaSessao != null) erro(falhaSessao)
                else ok(null)
            }
            "declarativeNetRequest.getSessionRules" ->
                ok(regrasSessaoDnr[extensao.id]?.toList()
                    ?: emptyList<Any?>())

            "management.getSelf" -> ok(infoExtensao(extensao))
            "management.getAll" -> ok(instaladas.map { infoExtensao(it) })

            "permissions.contains" -> {
                val pedido = mapa(0)
                val permissoes = (pedido["permissions"] as? List<*>)
                    ?.mapNotNull { it as? String } ?: emptyList()
                val origens = (pedido["origins"] as? List<*>)
                    ?.mapNotNull { it as? String } ?: emptyList()
                val hostsDeclarados = extensao.manifesto
                    .hostPermissoes.map { it.original }.toSet()
                ok(
                    permissoes.all {
                        extensao.manifesto.temPermissao(it)
                    } && origens.all { it in hostsDeclarados }
                )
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

            // windows: janela unica; criar abre aba, tamanho e
            // posicao pedidos ficam guardados e voltam no mapa.
            "windows.getCurrent", "windows.getLastFocused" -> {
                val opcoes = mapa(0)
                sincronizarAbas()
                ok(
                    janelaAtual.paraMapa(
                        if (opcoes["populate"] == true) {
                            registroAbas.abas.map { it.paraMapa() }
                        } else {
                            null
                        }
                    )
                )
            }
            "windows.getAll" -> {
                val opcoes = mapa(0)
                sincronizarAbas()
                ok(
                    listOf(
                        janelaAtual.paraMapa(
                            if (opcoes["populate"] == true) {
                                registroAbas.abas.map {
                                    it.paraMapa()
                                }
                            } else {
                                null
                            }
                        )
                    )
                )
            }
            "windows.get" -> {
                val id = numero(0)
                if (id == 1 || id == -2) {
                    sincronizarAbas()
                    ok(
                        janelaAtual.paraMapa(
                            if (mapa(1)["populate"] == true) {
                                registroAbas.abas.map {
                                    it.paraMapa()
                                }
                            } else {
                                null
                            }
                        )
                    )
                } else {
                    erro("No window with id: $id")
                }
            }
            "windows.create" -> {
                val pedido = mapa(0)
                val urls = when (val bruto = pedido["url"]) {
                    is String -> listOf(bruto)
                    is List<*> -> bruto.mapNotNull { it as? String }
                        .take(10)
                    else -> listOf("about:blank")
                }
                val invalida = urls.firstOrNull { url ->
                    !url.startsWith(origem(extensao.id)) &&
                        url != "about:blank" &&
                        !retorno.urlPermitidaParaExtensao(url)
                }
                if (invalida != null) {
                    erro("Invalid URL: $invalida")
                } else {
                    janelaAtual =
                        Extensoes.JanelaInfo.dePedido(pedido)
                    val focar = pedido["focused"] as? Boolean ?: true
                    relogio.post {
                        val criadas = mutableListOf<Int>()
                        for ((indice, url) in urls.withIndex()) {
                            val criada = retorno.criarAbaReal(
                                url, focar && indice == 0,
                            )
                            if (criada != null) {
                                criadas += criada
                                if (url.startsWith(
                                        origem(extensao.id)
                                    )
                                ) {
                                    registrarAbaPaginaPropria(
                                        extensao, criada, url,
                                    )
                                }
                            }
                        }
                        sincronizarAbas()
                        val janela = janelaAtual.paraMapa(
                            criadas.mapNotNull {
                                registroAbas.get(it)?.paraMapa()
                            }
                        )
                        dispararEvento(
                            extensao.id, Extensoes.Contexto.FUNDO,
                            "windows.onCreated", listOf(janela),
                        )
                        ok(janela)
                    }
                }
            }
            "windows.update" -> {
                val id = numero(0)
                if (id != 1 && id != -2) {
                    erro("No window with id: $id")
                } else {
                    val pedido = mapa(1)
                    val nova = Extensoes.JanelaInfo.dePedido(pedido)
                    janelaAtual = janelaAtual.copy(
                        largura = nova.largura ?: janelaAtual.largura,
                        altura = nova.altura ?: janelaAtual.altura,
                        esquerda = nova.esquerda
                            ?: janelaAtual.esquerda,
                        topo = nova.topo ?: janelaAtual.topo,
                        estado = (pedido["state"] as? String)
                            ?.takeIf {
                                it in setOf(
                                    "normal", "minimized",
                                    "maximized", "fullscreen",
                                )
                            } ?: janelaAtual.estado,
                    )
                    ok(janelaAtual.paraMapa())
                }
            }
            "windows.remove" -> {
                val id = numero(0)
                if (id != 1 && id != -2) {
                    erro("No window with id: $id")
                } else {
                    sincronizarAbas()
                    val ids = registroAbas.abas.map { it.id }
                    relogio.post {
                        // Fecha as abas; o navegador mantem uma
                        // em branco (nunca fica sem aba).
                        retorno.fecharAbasReais(ids)
                        sincronizarAbas()
                        dispararEvento(
                            extensao.id, Extensoes.Contexto.FUNDO,
                            "windows.onRemoved", listOf(1),
                        )
                        ok(null)
                    }
                }
            }

            "debugger.attach" -> {
                val alvo = mapa(0)
                val versao = texto(1)
                if (!Extensoes.Debugger.versaoDebuggerValida(versao)) {
                    return erro(
                        "Invalid requiredVersion: $versao"
                    )
                }
                conectarDebugger(extensao, alvo) { falha ->
                    if (falha != null) erro(falha) else ok(null)
                }
            }
            "debugger.detach" -> {
                val sessao = sessaoDoAlvo(mapa(0))
                when {
                    sessao == null -> erro(
                        "Debugger is not attached to the tab"
                    )
                    sessao.extensaoId != extensao.id -> erro(
                        "Another debugger is attached; " +
                            "so o dono desanexa"
                    )
                    else -> {
                        desanexarSessao(sessao, "canceled_by_user")
                        ok(null)
                    }
                }
            }
            "debugger.sendCommand" -> {
                if (!depuracaoLigada) {
                    return erro(
                        "Depuracao CDP desligada no hospedeiro. " +
                            "O Sandro precisa ligar em " +
                            "Menu > Extensoes."
                    )
                }
                val sessao = sessaoDoAlvo(mapa(0))
                val metodo = texto(1) ?: ""
                val params = args.getOrNull(2) as? Map<*, *>
                when {
                    sessao == null -> erro(
                        "Debugger is not attached to the tab"
                    )
                    sessao.extensaoId != extensao.id -> erro(
                        "Another debugger is attached to this tab"
                    )
                    metodo == "Page.captureScreenshot" &&
                        CicloVida.decidirOperacao(
                            CicloVida.Operacao.CAPTURA_CDP,
                            estadoApp, abaAtras = false,
                        ) == CicloVida.Desfecho.ERRO_CLARO ->
                        erro(
                            "Page.captureScreenshot: tela " +
                                "desligada, sem desenho atual " +
                                "para capturar"
                        )
                    metodo == "Page.navigate" -> {
                        // CDP nao fura o portao de navegacao:
                        // mesmo SSRF/DNS da navegacao manual.
                        val url = params?.get("url") as? String
                        if (url != null && url != "about:blank" &&
                            !retorno.urlPermitidaParaExtensao(url)
                        ) {
                            erro(
                                "Page.navigate: endereco nao " +
                                    "permitido neste navegador"
                            )
                        } else {
                            tocarDepuracao()
                            sessao.comando(metodo, params) {
                                resultado, falha ->
                                if (falha != null) {
                                    erro(falha)
                                } else {
                                    ok(resultado)
                                }
                            }
                        }
                    }
                    else -> {
                        tocarDepuracao()
                        sessao.comando(metodo, params) {
                            resultado, falha ->
                            if (falha != null) erro(falha)
                            else ok(resultado)
                        }
                    }
                }
            }
            "debugger.getTargets" -> {
                sincronizarAbas()
                ok(
                    registroAbas.abas.map { aba ->
                        val targetId = alvoConhecidoPorAba[aba.id]
                        mapOf(
                            "id" to (targetId ?: aba.id.toString()),
                            "type" to "page",
                            "title" to aba.titulo,
                            "url" to aba.url,
                            "attached" to sessoesDebugger.values
                                .any { it.abaId == aba.id },
                            "tabId" to aba.id,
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
            val textoAlarmes = lerTextoLimitado(
                arquivo, 1024 * 1024,
            )
            if (textoAlarmes != null) {
                try {
                    val lista = Extensoes.Json.analisar(
                        textoAlarmes,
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
        agendarPersistencia("$id:alarmes") {
            if (instaladas.none { it.id == id }) {
                return@agendarPersistencia
            }
            val lista = alarmesDe(id).todos().map { alarmeMapa(it) }
            val arquivo = File(
                contexto.filesDir, "extensoes-dados/$id/alarmes.json",
            )
            arquivo.parentFile?.mkdirs()
            arquivo.writeText(
                Extensoes.Json.escrever(lista), Charsets.UTF_8,
            )
        }
    }

    // ------------------------------------------------------- storage

    private fun areasDe(id: String): Map<String, Extensoes.AreaStorage> =
        storagePorExtensao.getOrPut(id) {
            val local = Extensoes.AreaStorage("local")
            val arquivo = File(
                contexto.filesDir, "extensoes-dados/$id/storage.json",
            )
            val textoStorage = lerTextoLimitado(
                arquivo, 16 * 1024 * 1024,
            )
            if (textoStorage != null) {
                try {
                    local.restaurar(
                        Extensoes.Json.analisarObjeto(
                            textoStorage, 16 * 1024 * 1024,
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
            val textoSync = lerTextoLimitado(
                arquivoSync, 1024 * 1024,
            )
            if (textoSync != null) {
                try {
                    sync.restaurar(
                        Extensoes.Json.analisarObjeto(textoSync)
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
        agendarPersistencia("$id:storage") {
            if (instaladas.none { it.id == id }) {
                return@agendarPersistencia
            }
            val areas = areasDe(id)
            val instantaneos = mapOf(
                "storage.json" to areas["local"]?.instantaneo(),
                "sync.json" to areas["sync"]?.instantaneo(),
            )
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
            if (Extensoes.Contexto.FUNDO in destinos &&
                estadoFundo(extensao.id) in setOf(
                    CicloVida.EstadoFundo.DORMINDO,
                    CicloVida.EstadoFundo.LIGANDO,
                ) &&
                extensao.ativa && !paradoPeloUsuario && !encerrando
            ) {
                // Mensagem acorda o fundo dormindo; a entrega
                // espera a carga, com prazo para nao pendurar o
                // remetente se o fundo nao voltar.
                var entregue = false
                var cancelada = false
                filaDe(extensao.id).enfileirar(
                    "mensagem:${UUID.randomUUID()}",
                    {
                        if (!cancelada) {
                            entregue = true
                            enviarMensagemRuntime(
                                extensao, remetente, mensagem,
                                responder,
                            )
                        }
                    },
                    System.currentTimeMillis(),
                )
                relogio.postDelayed({
                    if (!entregue && !cancelada) {
                        cancelada = true
                        responder(
                            null,
                            Extensoes.Mensagens.ERRO_SEM_OUVINTE,
                        )
                    }
                }, 30_000)
                acordarFundo(extensao, "mensagem runtime")
                return
            }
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
        for (vivo in destinos) {
            enviarEventoPara(vivo, "runtime.onMessage", dados)
        }
    }

    private fun tokenDe(vivo: ContextoVivo): String? =
        contextos.entries.firstOrNull { it.value === vivo }?.key

    /**
     * Outro extremo da porta, so se o remetente for um dos
     * dois extremos da mesma extensao. Antes qualquer contexto
     * que adivinhasse o id postava/desconectava (auditoria 5).
     */
    private fun outroExtremo(
        chavePorta: String,
        remetente: ContextoVivo,
    ): List<ContextoVivo> {
        val porta = portas[chavePorta] ?: return emptyList()
        val tokenRemetente = tokenDe(remetente) ?: return emptyList()
        if (remetente.extensaoId != porta[0]) return emptyList()
        val outroToken = when (tokenRemetente) {
            porta[2] -> porta[3]
            porta[3] -> porta[2]
            else -> return emptyList()
        }
        return contextos.entries
            .filter { it.key == outroToken }
            .map { it.value }
    }

    private fun entregarPorta(
        chavePorta: String,
        idPorta: String,
        mensagem: Any?,
        remetente: ContextoVivo,
    ) {
        val destino = outroExtremo(chavePorta, remetente)
        for (vivo in destino) {
            if (vivo.contexto == Extensoes.Contexto.FUNDO) {
                marcarAtividadeFundo(vivo.extensaoId)
            }
            enviarEventoPara(
                vivo, "__portaMensagem", listOf(idPorta, mensagem),
            )
        }
    }

    private fun desconectarPorta(
        chavePorta: String,
        idPorta: String,
        remetente: ContextoVivo,
        erro: String?,
    ) {
        val destino = outroExtremo(chavePorta, remetente)
        // So extremo de verdade fecha a porta.
        val porta = portas[chavePorta] ?: return
        val tokenRemetente = tokenDe(remetente)
        if (tokenRemetente != porta[2] &&
            tokenRemetente != porta[3]
        ) {
            return
        }
        portas.remove(chavePorta)
        for (vivo in destino) {
            enviarEventoPara(
                vivo, "__portaDesconectada", listOf(idPorta, erro),
            )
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
        // O resultado volta pelo contexto de conteudo da aba
        // alvo (canal/interface amarrados a aquela WebView).
        val token = contextoConteudo(webView, extensao, idAba)
        val idScript = "script-" + UUID.randomUUID().toString()
        val expressao = if (fonteFunc != null) {
            "(" + fonteFunc + ").apply(null," +
                Extensoes.Json.escrever(argumentos) + ")"
        } else {
            "undefined"
        }
        val codigo = "(function(){var __id=" +
            Extensoes.Json.escrever(idScript) + ";" +
            "function __enviar(r,e){try{var __args=[__id," +
            "r===undefined?null:r,e||null];" +
            "if(window.GingaExtMsg){window.GingaExtMsg.postMessage(" +
            "JSON.stringify({token:" +
            Extensoes.Json.escrever(token) +
            ",id:0,api:'__scriptResultado',args:__args}));}" +
            "else{GingaExt.chamar(" +
            Extensoes.Json.escrever(token) +
            ",0,'__scriptResultado',JSON.stringify(__args));}" +
            "}catch(x){}}" +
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
        val mundoPedido = injecao["world"] as? String
        val proxy = contextos[token]?.proxy
        relogio.post {
            try {
                if (mundoPedido != "MAIN" && proxy != null &&
                    suportaMundoIsolado
                ) {
                    // Mundo isolado (padrao do Chrome): enxerga
                    // o chrome.* da extensao, nao o da pagina.
                    proxy.executeJavaScript(codigo, null)
                } else {
                    webView.evaluateJavascript(codigo, null)
                }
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
        fun copia(
            mapa: ConcurrentHashMap<String, MutableList<Map<String, Any?>>>,
        ): List<Map<String, Any?>> = mapa.entries
            .filter { it.key in idsAtivas }
            .flatMap { entrada ->
                synchronized(entrada.value) { entrada.value.toList() }
            }
        val todas = (copia(regrasDnr) + copia(regrasSessaoDnr))
            .sortedByDescending {
                (it["priority"] as? Number)?.toInt() ?: 1
            }
        for (regra in todas) {
                val condicao = regra["condition"] as? Map<*, *> ?: continue
                // Condicao que nao sabemos honrar: regra nao
                // aplica (nao vale mais amplo que o declarado).
                if (!Extensoes.condicaoDnrSuportada(condicao)) {
                    continue
                }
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
                        regexDnrCompilada(regexFiltro)
                            ?.containsMatchIn(url) ?: false
                    } catch (e: Exception) {
                        false
                    }
                    if (!casa) continue
                } else {
                    val filtro = condicao["urlFilter"] as? String
                        ?: continue
                    val sensivel = condicao[
                        "isUrlFilterCaseSensitive"
                    ] as? Boolean ?: false
                    if (!Extensoes.casaFiltroUrlDnr(
                            filtro, url, sensivel,
                        )
                    ) {
                        continue
                    }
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

    /** urlFilter do DNR (logica pura em Extensoes). */
    fun casaFiltroUrl(filtro: String, url: String): Boolean =
        Extensoes.casaFiltroUrlDnr(filtro, url)

    private fun regexDnrCompilada(regex: String): Regex? {
        regexDnrCache[regex]?.let { return it }
        if (!Extensoes.regexDnrSegura(regex)) return null
        val compilada = try {
            Regex(regex)
        } catch (e: Exception) {
            return null
        }
        if (regexDnrCache.size < 128) {
            regexDnrCache[regex] = compilada
        }
        return compilada
    }

    // ------------------------------------------------------- debugger
    //
    // Incremento 3: sessao com dono (outra extensao nao usa nem
    // desanexa a sessao alheia), aba certa mesmo com duas abas
    // na mesma URL/titulo (marcador temporario de titulo
    // conferido no /json e restaurado), targetId aceito,
    // params validados/normalizados, prazo por metodo, teto de
    // pendentes e de eventos, reconexao do socket com replay
    // dos *.enable, onDetach com motivo. O interruptor do
    // Sandro continua mandando: desligado, attach/sendCommand
    // recusam com erro honesto e nenhuma sessao vive. O socket
    // abstrato e exposicao conhecida: enquanto ligado, outro
    // app do aparelho alcanca as paginas; por isso nasce
    // desligado, confirma ao ligar e desliga sozinho apos
    // 30 min sem sessao.

    private val sessoesDebugger =
        ConcurrentHashMap<String, SessaoCdp>()
    private val alvoConhecidoPorAba = ConcurrentHashMap<Int, String>()
    private val travaDebugger = Any()

    private fun chaveAba(abaId: Int) = "aba:$abaId"
    private fun chaveAlvo(targetId: String) = "alvo:$targetId"

    /** Sessao do alvo pedido ({tabId} ou {targetId}), se houver. */
    private fun sessaoDoAlvo(alvo: Map<String, Any?>): SessaoCdp? {
        val targetId = alvo["targetId"] as? String
        if (targetId != null) {
            return sessoesDebugger[chaveAlvo(targetId)]
                ?: sessoesDebugger.values.firstOrNull {
                    it.targetId == targetId
                }
        }
        val abaId = (alvo["tabId"] as? Number)?.toInt()
            ?: retorno.abaAtivaId()
        return sessoesDebugger[chaveAba(abaId)]
            ?: sessoesDebugger.values.firstOrNull { it.abaId == abaId }
    }

    private fun fonteSessao(sessao: SessaoCdp): Map<String, Any?> =
        if (sessao.abaId != null) {
            mapOf("tabId" to sessao.abaId)
        } else {
            mapOf("targetId" to sessao.targetId)
        }

    /** Desanexa e avisa onDetach com o motivo (uma vez so). */
    private fun desanexarSessao(sessao: SessaoCdp, motivo: String) {
        val removida = synchronized(travaDebugger) {
            val chave = sessoesDebugger.entries
                .firstOrNull { it.value === sessao }?.key
            if (chave != null) {
                sessoesDebugger.remove(chave)
                true
            } else {
                false
            }
        }
        sessao.fechar()
        if (!removida) return
        dispararEvento(
            sessao.extensaoId, Extensoes.Contexto.FUNDO,
            "debugger.onDetach",
            listOf(fonteSessao(sessao), motivo),
        )
        retorno.registrar(
            "Extensoes: debugger desanexado " +
                "(${fonteSessao(sessao)}, $motivo)"
        )
    }

    private fun fecharSessoesDebugger(
        motivo: String,
        extensaoId: String? = null,
        abaId: Int? = null,
    ) {
        val alvo = sessoesDebugger.values.filter {
            (extensaoId == null || it.extensaoId == extensaoId) &&
                (abaId == null || it.abaId == abaId)
        }
        for (sessao in alvo) desanexarSessao(sessao, motivo)
    }

    private fun conectarDebugger(
        extensao: ExtensaoInstalada,
        alvoPedido: Map<String, Any?>,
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
        val targetIdPedido = alvoPedido["targetId"] as? String
        val abaIdPedido = (alvoPedido["tabId"] as? Number)?.toInt()
        sincronizarAbas()
        val aba = if (targetIdPedido == null) {
            val id = abaIdPedido ?: retorno.abaAtivaId()
            registroAbas.get(id)
                ?: return responder("No tab with id: $id")
        } else {
            null
        }
        if (aba != null && Extensoes.ehUrlPaginaExtensao(aba.url)) {
            responder(
                "Cannot attach debugger to an extension page"
            )
            return
        }
        executor.execute {
            try {
                val sessao = synchronized(travaDebugger) {
                    anexarDebugger(extensao, aba, targetIdPedido)
                }
                tocarDepuracao()
                retorno.registrar(
                    "Extensoes: debugger anexado " +
                        "(${fonteSessao(sessao)}) por " +
                        extensao.nomeResolvido
                )
                relogio.post { responder(null) }
            } catch (e: Exception) {
                relogio.post {
                    responder(
                        "Failed to attach debugger: ${e.message}"
                    )
                }
            }
        }
    }

    /**
     * Anexa de verdade (thread do executor, sob trava): resolve
     * o alvo sem ambiguidade, confere dono e conecta o socket.
     */
    private fun anexarDebugger(
        extensao: ExtensaoInstalada,
        aba: Extensoes.AbaInfo?,
        targetIdPedido: String?,
    ): SessaoCdp {
        if (!depuracaoLigada) {
            throw Exception("Depuracao CDP desligada no hospedeiro")
        }
        // Ja anexado (por quem for) nao anexa de novo, como o
        // Chrome: um debugger por aba/alvo.
        val existente = when {
            targetIdPedido != null ->
                sessoesDebugger[chaveAlvo(targetIdPedido)]
                    ?: sessoesDebugger.values.firstOrNull {
                        it.targetId == targetIdPedido
                    }
            aba != null -> sessoesDebugger[chaveAba(aba.id)]
            else -> null
        }
        if (existente != null) {
            throw Exception(
                if (existente.extensaoId == extensao.id) {
                    "Debugger is already attached to the tab"
                } else {
                    "Another debugger is already attached to the tab"
                }
            )
        }
        val alvo: Map<String, Any?>
        val abaId: Int?
        if (targetIdPedido != null) {
            alvo = Extensoes.Debugger.escolherAlvoPorId(
                listarAlvosCdp(), targetIdPedido,
            ) ?: throw Exception(
                "No target with id: $targetIdPedido"
            )
            val urlAlvo = alvo["url"] as? String ?: ""
            if (Extensoes.ehUrlPaginaExtensao(urlAlvo)) {
                throw Exception(
                    "Target is an extension page; " +
                        "debugger so anexa em aba"
                )
            }
            abaId = alvoConhecidoPorAba.entries
                .firstOrNull { it.value == targetIdPedido }?.key
        } else {
            aba!!
            alvo = resolverAlvoDaAba(aba)
            abaId = aba.id
        }
        val targetId = alvo["id"] as? String
            ?: throw Exception("Alvo CDP sem id")
        // Mesmo alvo ja anexado via outra chave (tabId x targetId).
        val mesmoAlvo = sessoesDebugger.values
            .firstOrNull { it.targetId == targetId }
        if (mesmoAlvo != null) {
            throw Exception(
                "Another debugger is already attached to the tab"
            )
        }
        val urlWs = alvo["webSocketDebuggerUrl"] as? String
            ?: throw Exception("Alvo sem webSocketDebuggerUrl")
        lateinit var sessao: SessaoCdp
        sessao = SessaoCdp(
            extensaoId = extensao.id,
            abaId = abaId,
            targetId = targetId,
            urlWs = urlWs,
            aoEvento = { metodo, params ->
                dispararEvento(
                    extensao.id, Extensoes.Contexto.FUNDO,
                    "debugger.onEvent",
                    listOf(fonteSessao(sessao), metodo, params),
                )
            },
            aoCair = {
                // Socket caiu e a reconexao desistiu.
                desanexarSessao(sessao, "target_closed")
            },
        )
        sessao.conectar()
        val chave = if (abaId != null) {
            chaveAba(abaId)
        } else {
            chaveAlvo(targetId)
        }
        sessoesDebugger[chave] = sessao
        if (abaId != null) alvoConhecidoPorAba[abaId] = targetId
        return sessao
    }

    /**
     * Qual alvo do /json e esta aba, sem chutar: poe um titulo
     * unico temporario na aba, procura esse titulo no /json e
     * restaura o titulo original. Duas abas na mesma URL e
     * mesmo titulo deixam de ser ambiguas. Se o marcador nao
     * confirmar (pagina trocando de titulo sem parar), cai
     * para URL+titulo apenas quando unico; ambiguo e erro.
     */
    private fun resolverAlvoDaAba(
        aba: Extensoes.AbaInfo,
    ): Map<String, Any?> {
        val webView = retorno.webViewDaAba(aba.id)
        if (webView != null) {
            val marcador = "ginga-cdp-" + UUID.randomUUID()
            if (marcarTitulo(webView, marcador)) {
                try {
                    repeat(6) {
                        val achado = Extensoes.Debugger
                            .escolherAlvoPorMarcador(
                                listarAlvosCdp(), marcador,
                            )
                        if (achado != null) return achado
                        Thread.sleep(200)
                    }
                } finally {
                    restaurarTitulo(webView, marcador)
                }
                registrarDiagnostico(
                    "hospedeiro", "debugger",
                    "marcador de titulo nao confirmou na aba " +
                        "${aba.id}; tentando URL+titulo unico",
                )
            }
        }
        val candidatos = listarAlvosCdp().filter {
            val url = it["url"] as? String ?: ""
            !Extensoes.ehUrlPaginaExtensao(url)
        }
        return Extensoes.Debugger.escolherAlvo(
            candidatos, aba.url, aba.titulo,
        ) ?: throw Exception(
            "Alvo CDP nao encontrado ou ambiguo para a aba " +
                "${aba.id} (duas abas na mesma URL?)"
        )
    }

    /** Poe o marcador no titulo; true se o JS rodou. */
    private fun marcarTitulo(webView: WebView, marcador: String):
        Boolean {
        val trava = java.util.concurrent.CountDownLatch(1)
        var rodou = false
        relogio.post {
            try {
                webView.evaluateJavascript(
                    "(function(){window.__gingaTituloAntes=" +
                        "document.title;document.title=" +
                        Extensoes.Json.escrever(marcador) +
                        ";return document.title;})()",
                ) { resultado ->
                    rodou = resultado != null &&
                        resultado.contains("ginga-cdp-")
                    trava.countDown()
                }
            } catch (e: Exception) {
                trava.countDown()
            }
        }
        trava.await(2, java.util.concurrent.TimeUnit.SECONDS)
        return rodou
    }

    private fun restaurarTitulo(webView: WebView, marcador: String) {
        relogio.post {
            try {
                webView.evaluateJavascript(
                    "(function(){if(document.title===" +
                        Extensoes.Json.escrever(marcador) +
                        "){document.title=" +
                        "window.__gingaTituloAntes||'';}" +
                        "delete window.__gingaTituloAntes;})()",
                    null,
                )
            } catch (e: Exception) {
                // pagina morreu no meio; nada a restaurar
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
     * Incremento 3: registro de pendentes com prazo por metodo
     * e teto, resposta duplicada/tardia ignorada, eventos com
     * teto por segundo, reconexao com replay dos *.enable.
     */
    private inner class SessaoCdp(
        val extensaoId: String,
        val abaId: Int?,
        val targetId: String,
        private val urlWs: String,
        private val aoEvento: (String, Any?) -> Unit,
        private val aoCair: () -> Unit,
    ) {
        @Volatile private var socket: LocalSocket? = null
        @Volatile private var aberta = false
        @Volatile private var fechamentoPedido = false
        @Volatile private var geracaoConexao = 0
        private val registro = Extensoes.Debugger.RegistroComandos()
        private val respostas =
            ConcurrentHashMap<Int, (Any?, String?) -> Unit>()
        // *.enable ja pedidos, para repetir apos reconectar
        // (sem isso os eventos paravam em silencio).
        private val enablesAtivos =
            ConcurrentHashMap<String, Map<String, Any?>>()
        private val limitador =
            Extensoes.Debugger.LimitadorEventos()

        fun conectar() {
            conectarSocket()
        }

        private fun conectarSocket() {
            if (fechamentoPedido) {
                throw Exception("sessao fechada")
            }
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
                try {
                    s.close()
                } catch (e: Exception) {
                }
                throw Exception("handshake CDP recusado")
            }
            // Timeout era so do handshake; sessao ociosa vive.
            s.soTimeout = 0
            socket = s
            aberta = true
            val geracao = ++geracaoConexao
            executor.execute { lerFrames(s, geracao) }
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
            if (!Extensoes.Debugger.metodoPermitido(metodo)) {
                responder(
                    null,
                    "Method \"$metodo\" is not available " +
                        "in the debugger API.",
                )
                return
            }
            val paramsMapa = params?.entries
                ?.associate { it.key.toString() to it.value }
            // Page.navigate/Fetch/Network com URL: mesmo
            // portao SSRF/DNS da navegacao (auditoria 5).
            for (urlCdp in Extensoes.Debugger.urlsParaConferir(
                metodo, paramsMapa,
            )) {
                if (!retorno.urlPermitidaParaExtensao(urlCdp)) {
                    responder(
                        null,
                        "Blocked by host: address is not public",
                    )
                    return
                }
            }
            val (prontos, erroParams) = Extensoes.Debugger
                .prepararParamsCdp(metodo, paramsMapa)
            if (prontos == null) {
                responder(null, erroParams)
                return
            }
            if (!aberta) {
                responder(null, "Debugger session closed")
                return
            }
            val id = registro.registrar(
                metodo, System.currentTimeMillis(),
            )
            if (id == null) {
                responder(
                    null,
                    "Too many pending CDP commands " +
                        "(${Extensoes.Debugger.MAX_PENDENTES_CDP})",
                )
                return
            }
            respostas[id] = responder
            val (comando, erro) = Extensoes.Debugger.montarComando(
                id, metodo, prontos,
            )
            if (comando == null) {
                registro.responder(id)
                respostas.remove(id)
                responder(null, erro)
                return
            }
            // Prazo por metodo: vencido responde erro claro e
            // a resposta tardia e ignorada pelo registro.
            relogio.postDelayed({
                if (registro.responder(id)) {
                    respostas.remove(id)?.invoke(
                        null, "CDP command timed out: $metodo",
                    )
                }
            }, Extensoes.Debugger.prazoCdpMs(metodo))
            try {
                executor.execute {
                try {
                    enviarFrame(comando.toByteArray(Charsets.UTF_8))
                    if (Extensoes.Debugger.ehComandoEnable(metodo)) {
                        enablesAtivos[metodo] = prontos
                    }
                    if (metodo.endsWith(".disable")) {
                        enablesAtivos.remove(
                            metodo.removeSuffix(".disable") +
                                ".enable"
                        )
                    }
                } catch (e: Exception) {
                    if (registro.responder(id)) {
                        respostas.remove(id)?.invoke(
                            null, "CDP send failed: ${e.message}",
                        )
                    }
                }
                }
            } catch (e: Exception) {
                if (registro.responder(id)) {
                    respostas.remove(id)?.invoke(
                        null, "Debugger session closed",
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

        private fun lerFrames(s: LocalSocket, geracao: Int) {
            val entrada = s.inputStream
            val fragmentos = java.io.ByteArrayOutputStream()
            try {
                while (aberta && geracao == geracaoConexao) {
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
                            if (fragmentos.size() + dados.size >
                                32 * 1024 * 1024
                            ) {
                                break
                            }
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
                // sessao caiu; reconexao/fechamento abaixo
            } finally {
                if (geracao == geracaoConexao && !fechamentoPedido) {
                    aberta = false
                    tratarQueda()
                }
            }
        }

        /**
         * Socket caiu sem pedido nosso: pendentes recebem erro,
         * tenta reconectar poucas vezes repetindo os *.enable;
         * desistiu, avisa o hospedeiro (onDetach target_closed).
         */
        private fun tratarQueda() {
            for ((id, _) in registro.fecharTodos()) {
                respostas.remove(id)?.invoke(
                    null, "Debugger session closed",
                )
            }
            try {
                executor.execute { reconectar() }
            } catch (e: Exception) {
                if (!fechamentoPedido) aoCair()
            }
        }

        private fun reconectar() {
                var tentativa = 0
                while (true) {
                    tentativa++
                    if (!Extensoes.Debugger.Reconexao.deveTentar(
                            tentativa, depuracaoLigada,
                            fechamentoPedido,
                        )
                    ) {
                        if (!fechamentoPedido) aoCair()
                        return
                    }
                    try {
                        Thread.sleep(
                            Extensoes.Debugger.Reconexao
                                .esperaMs(tentativa)
                        )
                        if (fechamentoPedido) return
                        conectarSocket()
                        if (fechamentoPedido) {
                            fechar()
                            return
                        }
                        // Replay dos dominios ligados; se um
                        // falhar, a sessao nao finge estar viva.
                        for ((metodo, params) in enablesAtivos) {
                            comando(metodo, params) { _, falha ->
                                if (falha != null &&
                                    !fechamentoPedido
                                ) {
                                    aoCair()
                                }
                            }
                        }
                        retorno.registrar(
                            "Extensoes: debugger reconectado " +
                                "(tentativa $tentativa)"
                        )
                        return
                    } catch (e: Exception) {
                        aberta = false
                        // proxima tentativa
                    }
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
                // Duplicada/tardia (pos-timeout) nao responde de novo.
                if (registro.responder(mensagem.id)) {
                    respostas.remove(mensagem.id)?.invoke(
                        mensagem.resultado, mensagem.erro,
                    )
                }
            } else if (mensagem.eventoMetodo != null) {
                if (limitador.permitir(System.currentTimeMillis())) {
                    aoEvento(
                        mensagem.eventoMetodo, mensagem.eventoParams,
                    )
                }
            }
        }

        fun fechar() {
            fechamentoPedido = true
            aberta = false
            for ((id, _) in registro.fecharTodos()) {
                respostas.remove(id)?.invoke(
                    null, "Debugger session closed",
                )
            }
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
        // Grupo cuja ultima aba sumiu: onRemoved (uma vez).
        registroAbas.podarGruposVazios()
        dispararGruposRemovidos()
    }

    // ------------------------- menu de contexto da pagina

    /** Item de menu de extensao pronto para a UI do navegador. */
    class ItemMenuPagina(
        val extensaoId: String,
        val nomeExtensao: String,
        val item: Map<String, Any?>,
        val profundidade: Int,
        val titulo: String,
    )

    /**
     * Itens contextMenus das extensoes ligadas que valem para
     * este clique (clique direito/toque longo). Separador vira
     * titulo vazio; a UI decide como desenhar.
     */
    fun menusParaPagina(
        contexto: Extensoes.MenusContexto.ContextoClique,
    ): List<ItemMenuPagina> {
        val resultado = mutableListOf<ItemMenuPagina>()
        for (extensao in instaladas.filter { it.ativa }) {
            if (!extensao.manifesto.temPermissao("contextMenus")) {
                continue
            }
            val lista = menusContexto[extensao.id] ?: continue
            val copia = synchronized(lista) { lista.toList() }
            for (montado in Extensoes.MenusContexto
                .montarMenu(copia, contexto)) {
                resultado += ItemMenuPagina(
                    extensao.id, extensao.nomeResolvido,
                    montado.item, montado.profundidade,
                    montado.titulo,
                )
            }
        }
        return resultado
    }

    /**
     * Clique num item do menu: atualiza checked (checkbox/
     * radio) e dispara contextMenus.onClicked de verdade,
     * com OnClickData e a aba, como o Chrome.
     */
    fun cliqueMenuContexto(
        itemMenu: ItemMenuPagina,
        contexto: Extensoes.MenusContexto.ContextoClique,
    ) {
        val extensao = instaladas.firstOrNull {
            it.id == itemMenu.extensaoId && it.ativa
        } ?: return
        val info = Extensoes.MenusContexto
            .infoClique(itemMenu.item, contexto)
        val lista = menusContexto[extensao.id]
        if (lista != null) {
            synchronized(lista) {
                val tipo = itemMenu.item["type"] as? String
                if (tipo == "checkbox" || tipo == "radio") {
                    val novoValor = info["checked"] as? Boolean
                    for (i in lista.indices) {
                        val atual = lista[i]
                        when {
                            atual["id"] == itemMenu.item["id"] ->
                                lista[i] = atual +
                                    ("checked" to novoValor)
                            tipo == "radio" &&
                                atual["type"] == "radio" &&
                                atual["parentId"] ==
                                itemMenu.item["parentId"] ->
                                lista[i] = atual +
                                    ("checked" to false)
                        }
                    }
                }
            }
        }
        sincronizarAbas()
        val aba = registroAbas.get(contexto.idAba)
        dispararEvento(
            extensao.id, Extensoes.Contexto.FUNDO,
            "contextMenus.onClicked",
            listOf(info, aba?.paraMapa()),
        )
        retorno.registrar(
            "Extensoes: menu de contexto clicado " +
                "(${extensao.nomeResolvido}: ${itemMenu.titulo})"
        )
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

    fun seloAtual(): String =
        instaladas.firstOrNull { it.ativa }
            ?.let { seloPorExtensao[it.id] } ?: ""
    fun seloDe(id: String): String = seloPorExtensao[id] ?: "" 

    /** WebView de painel/popup com a ponte instalada. */
    fun webViewParaPagina(
        extensao: ExtensaoInstalada,
        caminho: String,
        contextoTipo: Extensoes.Contexto,
    ): WebView {
        val webView = novaWebViewExtensao(extensao, contextoTipo)
        val token = registrarContexto(
            extensao.id, contextoTipo, webView, null,
        )
        if (!Extensoes.caminhoSeguro(caminho)) {
            registrarDiagnostico(
                extensao.id, rotuloContexto(contextoTipo),
                "caminho de pagina recusado: $caminho",
            )
            webView.loadUrl("about:blank")
            return webView
        }
        // Ponte injetada ao servir o HTML (servirArquivoExtensao).
        webView.loadUrl(origem(extensao.id) + caminho)
        return webView
    }

    /** Le arquivo de dados com teto; acima dele, null. */
    private fun lerTextoLimitado(arquivo: File, teto: Long): String? {
        if (!arquivo.isFile || arquivo.length() > teto) return null
        return try {
            arquivo.readText(Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Persistencia coalescida: rajada de set/alarme/DNR vira
     * uma escrita com o instantaneo mais novo, e extensao
     * desinstalada no meio nao recria a pasta de dados.
     */
    private fun agendarPersistencia(chave: String, tarefa: Runnable) {
        val primeira = persistenciasPendentes.put(chave, tarefa) == null
        if (!primeira) return
        relogio.postDelayed({
            persistenciasPendentes.remove(chave)?.let { pendente ->
                try {
                    executorStorage.execute(pendente)
                } catch (e: Exception) {
                    // encerrando: nada a persistir
                }
            }
        }, 300)
    }

    // -------------------------------------- diagnostico

    private fun diagnosticoDe(
        id: String,
    ): PacoteExtensao.RegistroDiagnostico =
        diagnosticos.getOrPut(id) {
            val registro = PacoteExtensao.RegistroDiagnostico()
            val arquivo = File(
                contexto.filesDir,
                "extensoes-dados/$id/diagnostico.json",
            )
            lerTextoLimitado(arquivo, 512 * 1024)?.let { texto ->
                registro.restaurarJson(texto)
            }
            registro
        }

    private val ultimoPersistDiagnostico =
        ConcurrentHashMap<String, Long>()

    fun registrarDiagnostico(
        id: String,
        contextoNome: String,
        mensagem: String,
    ) {
        val registro = diagnosticoDe(id)
        registro.registrar(
            contextoNome, mensagem, System.currentTimeMillis(),
        )
        // Escrita no maximo a cada 2 s por extensao (erro em
        // rajada nao vira rajada de IO); o que ficou pendente
        // desce no flush agendado.
        val agora = System.currentTimeMillis()
        val ultimo = ultimoPersistDiagnostico[id] ?: 0L
        if (agora - ultimo < 2_000) {
            // Coalescido: uma escrita pendente por extensao.
            agendarPersistencia("$id:diagnostico") {
                escreverDiagnostico(id)
            }
            return
        }
        persistirDiagnostico(id)
    }

    private fun persistirDiagnostico(id: String) {
        ultimoPersistDiagnostico[id] = System.currentTimeMillis()
        agendarPersistencia("$id:diagnostico") {
            escreverDiagnostico(id)
        }
    }

    private fun escreverDiagnostico(id: String) {
        ultimoPersistDiagnostico[id] = System.currentTimeMillis()
        val json = diagnosticoDe(id).paraJson()
        run {
            try {
                val arquivo = File(
                    contexto.filesDir,
                    "extensoes-dados/$id/diagnostico.json",
                )
                arquivo.parentFile?.mkdirs()
                val temporario = File(
                    arquivo.parentFile,
                    "diagnostico.${System.nanoTime()}.tmp",
                )
                temporario.writeText(json, Charsets.UTF_8)
                temporario.renameTo(arquivo)
            } catch (e: Exception) {
            }
        }
    }

    /** Versao do hospedeiro (app) para tela/diagnostico. */
    fun versaoHospedeiro(): String = try {
        val info = contexto.packageManager.getPackageInfo(
            contexto.packageName, 0,
        )
        val codigo = if (android.os.Build.VERSION.SDK_INT >= 28) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION") info.versionCode.toLong()
        }
        "${info.versionName} (codigo $codigo)"
    } catch (e: Exception) {
        "desconhecida"
    }

    fun manifestoInstalado(id: String): Extensoes.Manifesto? =
        instaladas.firstOrNull { it.id == id }?.manifesto

    /**
     * Texto exportavel do diagnostico (copiar/compartilhar):
     * versoes da extensao e do hospedeiro, permissoes, avisos
     * fora do alvo e ultimos erros sem segredo. E o que o
     * Sandro manda quando uma versao nova quebra.
     */
    fun diagnosticoTexto(extensao: ExtensaoInstalada): String {
        val sb = StringBuilder()
        sb.append("Diagnostico Navegador do Ginga\n")
            .append("Hospedeiro: ").append(versaoHospedeiro())
            .append("\nAndroid: ")
            .append(android.os.Build.VERSION.RELEASE)
            .append(" (API ")
            .append(android.os.Build.VERSION.SDK_INT).append(")")
        try {
            val pacoteWebView = androidx.webkit.WebViewCompat
                .getCurrentWebViewPackage(contexto)
            if (pacoteWebView != null) {
                sb.append("\nWebView: ")
                    .append(pacoteWebView.packageName).append(" ")
                    .append(pacoteWebView.versionName)
            }
        } catch (e: Exception) {
            // sem WebView provider legivel; segue sem a linha
        }
        sb.append("\nExtensao: ")
            .append(
                PacoteExtensao.textoExibicaoSeguro(
                    extensao.nomeResolvido,
                )
            )
            .append(" ").append(extensao.manifesto.versao)
            .append("\nID: ").append(extensao.id)
            .append("\nPermissoes: ")
            .append(
                extensao.manifesto.permissoes.sorted()
                    .joinToString(", ")
            )
            .append("\nSites: ")
            .append(
                extensao.manifesto.hostPermissoes
                    .map { it.original }.joinToString(", ")
            )
        val avisosAlvo = Extensoes.avisosForaDoAlvo(
            extensao.manifesto,
        )
        if (avisosAlvo.isNotEmpty()) {
            sb.append("\nFora do alvo conhecido:")
            for (aviso in avisosAlvo) {
                sb.append("\n- ").append(aviso)
            }
        }
        sb.append("\nEstado: ")
            .append(if (extensao.ativa) "ligada" else "desligada")
            .append("\nDepuracao CDP: ")
            .append(if (depuracaoLigada) "ligada" else "desligada")
            .append("\nCiclo de vida: ")
            .append(resumoCicloVida(extensao))
            .append("\nBateria (modelo): ")
            .append(
                CicloVida.custoEstimado(
                    estadoApp,
                    alarmesPorExtensao[extensao.id]?.todos()
                        ?.mapNotNull { it.periodoMinutos }
                        ?.minOrNull(),
                ).rotulo
            )
            .append(
                "\nContadores: manutencoes=$manutencoes, " +
                    "acordadas do Android=$acordadasAndroid, " +
                    "heartbeats=$heartbeats, " +
                    "sonos do fundo=$sonosFundo, " +
                    "acordadas do fundo=$acordadasFundo, " +
                    "reinicios por teto=$reiniciosTeto, " +
                    "fila=${filaDe(extensao.id).tamanho} " +
                    "(descartados=" +
                    "${filaDe(extensao.id).descartados})"
            )
            .append("\nMundo isolado: ")
            .append(if (suportaMundoIsolado) "sim" else "nao")
            .append(" | document_start: ")
            .append(if (suportaDocumentStart) "sim" else "nao")
            .append(" | canal de mensagens: ")
            .append(if (suportaCanalMensagens) "sim" else "nao")
            .append("\n\nUltimos erros (mais antigo primeiro):\n")
        val entradas = diagnosticoDe(extensao.id).lista()
        if (entradas.isEmpty()) {
            sb.append("(nenhum erro registrado)\n")
        }
        val formato = java.text.SimpleDateFormat(
            "dd/MM HH:mm:ss", java.util.Locale.forLanguageTag("pt-BR"),
        )
        for (entrada in entradas) {
            sb.append(formato.format(java.util.Date(entrada.quandoMs)))
                .append(" [").append(entrada.contexto).append("] ")
                .append(entrada.mensagem).append("\n")
        }
        return sb.toString()
    }

    fun limparDiagnostico(extensao: ExtensaoInstalada) {
        diagnosticoDe(extensao.id).limpar()
        executorStorage.execute {
            File(
                contexto.filesDir,
                "extensoes-dados/${extensao.id}/diagnostico.json",
            ).delete()
        }
    }

    // -------------------------------------- DNR persistente

    private fun carregarDnr(id: String) {
        if (regrasDnr.containsKey(id)) return
        val arquivo = File(
            contexto.filesDir, "extensoes-dados/$id/dnr.json",
        )
        if (!arquivo.exists()) {
            regrasDnr[id] = mutableListOf()
            return
        }
        val textoDnr = lerTextoLimitado(arquivo, 8 * 1024 * 1024)
        regrasDnr[id] = if (textoDnr == null) {
            mutableListOf()
        } else {
            Extensoes.regrasDnrDeJson(textoDnr).toMutableList()
        }
    }

    private fun persistirDnr(id: String) {
        agendarPersistencia("$id:dnr") {
            if (instaladas.none { it.id == id }) {
                return@agendarPersistencia
            }
            val regras = regrasDnr[id]?.toList() ?: emptyList()
            run {
            try {
                val arquivo = File(
                    contexto.filesDir, "extensoes-dados/$id/dnr.json",
                )
                arquivo.parentFile?.mkdirs()
                val temporario = File(
                    arquivo.parentFile,
                    "dnr.${System.nanoTime()}.tmp",
                )
                temporario.writeText(
                    Extensoes.regrasDnrParaJson(regras),
                    Charsets.UTF_8,
                )
                temporario.renameTo(arquivo)
            } catch (e: Exception) {
            }
            }
        }
    }

    // -------------------------------------- instalar/desinstalar

    fun versaoInstalada(id: String): String? =
        instaladas.firstOrNull { it.id == id }?.manifesto?.versao

    /**
     * Instala o pacote ja analisado e consentido: extrai para
     * staging, confere de novo no disco e troca atomicamente
     * com rollback. Dados (storage/alarmes/DNR/diagnostico)
     * ficam em outra pasta e sobrevivem a atualizacao. O
     * callback roda na thread principal com erro ou null.
     */
    fun instalarPacote(
        bytes: ByteArray,
        analise: PacoteExtensao.AnalisePacote,
        aoTerminar: (String?) -> Unit,
    ) {
        executor.execute {
            // Reanalise completa: o que entra e exatamente o
            // que foi consentido (id, origem, permissoes,
            // sites, content scripts), nao so nome/versao.
            val reanalise = PacoteExtensao.analisarPacote(bytes)
            if (!reanalise.ok ||
                !PacoteExtensao.analisesEquivalentes(
                    analise, reanalise.valor!!,
                )
            ) {
                relogio.post {
                    aoTerminar(
                        "Pacote nao confere com o consentido; " +
                            "nada foi instalado."
                    )
                }
                return@execute
            }
            val raiz = File(contexto.filesDir, "extensoes")
                .apply { mkdirs() }
            val staging = File(
                raiz, ".staging-" + UUID.randomUUID(),
            )
            val zip = bytes.copyOfRange(analise.inicioZip, bytes.size)
            val extracao = PacoteExtensao.extrairZipSeguro(zip, staging)
            if (!extracao.ok) {
                PacoteExtensao.apagarRecursivo(staging, raiz)
                relogio.post { aoTerminar(extracao.erro) }
                return@execute
            }
            // Conferencia final no disco: o manifesto extraido e
            // o mesmo que ele consentiu.
            val manifestoDisco = try {
                val arquivoManifesto = File(staging, "manifest.json")
                if (arquivoManifesto.length() >
                    PacoteExtensao.TETO_MANIFESTO_BYTES
                ) {
                    null
                } else {
                    Extensoes.lerManifesto(
                        arquivoManifesto.readText(Charsets.UTF_8)
                    ).manifesto
                }
            } catch (e: Exception) {
                null
            }
            if (manifestoDisco == null ||
                manifestoDisco.versao != analise.manifesto.versao ||
                manifestoDisco.nome != analise.manifesto.nome
            ) {
                PacoteExtensao.apagarRecursivo(staging, raiz)
                relogio.post {
                    aoTerminar(
                        "Pacote extraido nao confere com o " +
                            "consentido; nada foi instalado."
                    )
                }
                return@execute
            }
            val destino = File(raiz, analise.id)
            val erroTroca = PacoteExtensao.trocarPastaAtomica(
                staging, destino,
            )
            if (erroTroca != null) {
                PacoteExtensao.apagarRecursivo(staging, raiz)
                relogio.post { aoTerminar(erroTroca) }
                return@execute
            }
            relogio.post {
                concluirInstalacao(analise, destino)
                aoTerminar(null)
            }
        }
    }

    private fun concluirInstalacao(
        analise: PacoteExtensao.AnalisePacote,
        destino: File,
    ) {
        val existente = instaladas.firstOrNull { it.id == analise.id }
        val versaoAnterior = existente?.manifesto?.versao
        val extensao: ExtensaoInstalada
        if (existente != null) {
            // Atualizacao: desliga o fundo velho, troca o
            // manifesto e religa; dados nao sao tocados.
            val estavaAtiva = existente.ativa
            // Painel aberto mostraria o pacote velho com token
            // revogado: fecha, ele reabre ja na versao nova.
            retorno.fecharPaineisDaExtensao(existente.id)
            if (estavaAtiva) {
                fecharSessoesDebugger(
                    "canceled_by_user", extensaoId = existente.id,
                )
                desligarFundo(existente.id)
                removerContentScripts(existente.id)
                contextos.entries.removeAll {
                    it.value.extensaoId == existente.id &&
                        it.value.contexto !=
                        Extensoes.Contexto.CONTEUDO
                }
                // Contextos de conteudo guardam token/sufixo do
                // bootstrap registrado; o registro novo abaixo
                // reusa o mesmo token com o pacote novo.
            }
            cacheArquivos.keys.removeAll {
                it.startsWith(existente.id + ":")
            }
            cacheCatalogo.remove(existente.id)
            existente.manifesto = analise.manifesto
            existente.nomeResolvido = analise.nomeResolvido
            existente.descricaoResolvida = analise.descricaoResolvida
            extensao = existente
            motivoInstalacao[extensao.id] =
                "update" to versaoAnterior
            if (estavaAtiva) {
                carregarDnr(extensao.id)
                ligarFundo(extensao)
                for (webView in abasPreparadas.toList()) {
                    registrarContentScripts(webView, extensao)
                }
                injetarImediatoSePossivel(extensao)
            }
        } else {
            extensao = ExtensaoInstalada(
                analise.id, analise.manifesto, destino, ativa = true,
            )
            extensao.nomeResolvido = analise.nomeResolvido
            extensao.descricaoResolvida = analise.descricaoResolvida
            instaladas += extensao
            preferencias.edit()
                .putBoolean("ativa-${extensao.id}", true).apply()
            motivoInstalacao[extensao.id] = "install" to null
            carregarDnr(extensao.id)
            ligarFundo(extensao)
            for (webView in abasPreparadas.toList()) {
                registrarContentScripts(webView, extensao)
            }
            injetarImediatoSePossivel(extensao)
        }
        atualizarInterfaceAbas()
        sincronizarServico()
        agendarAlarmeAndroid()
        agendarManutencao()
        registrarDiagnostico(
            extensao.id, "instalador",
            (if (versaoAnterior == null) {
                "instalada"
            } else {
                "atualizada de $versaoAnterior para"
            }) + " versao ${analise.manifesto.versao} (" +
                when (analise.origem) {
                    PacoteExtensao.OrigemPacote.CRX_VERIFICADO ->
                        "CRX verificado"
                    PacoteExtensao.OrigemPacote.ZIP_SEM_ASSINATURA ->
                        "ZIP sem assinatura"
                } + ")",
        )
        retorno.registrar(
            "Extensoes: ${analise.nomeResolvido} " +
                "${analise.manifesto.versao} instalada " +
                "(${analise.id})"
        )
    }

    /**
     * Desinstala de verdade: fundo, painel, content scripts,
     * pacote e dados guardados. Confirmacao e da interface.
     */
    fun desinstalar(
        extensao: ExtensaoInstalada,
        aoTerminar: (String?) -> Unit,
    ) {
        val id = extensao.id
        mortesRendererSeguidas.remove(id)
        fundoVivoDesdeMs.remove(id)
        fecharSessoesDebugger("canceled_by_user", extensaoId = id)
        if (extensao.ativa) {
            extensao.ativa = false
            desligarFundo(id)
        }
        retorno.fecharPaineisDaExtensao(id)
        removerContentScripts(id)
        contextos.entries.removeAll { it.value.extensaoId == id }
        synchronized(tokensPorWebView) {
            tokensPorWebView.entries.removeAll {
                contextos[it.value.first] == null
            }
        }
        instaladas.remove(extensao)
        estadoFundoPorExtensao.remove(id)
        filaPorExtensao.remove(id)
        sincronizarServico()
        agendarAlarmeAndroid()
        cacheArquivos.keys.removeAll { it.startsWith("$id:") }
        cacheCatalogo.remove(id)
        atualizarInterfaceAbas()
        storagePorExtensao.remove(id)
        alarmesPorExtensao.remove(id)
        regrasDnr.remove(id)
        regrasSessaoDnr.remove(id)
        menusContexto.remove(id)
        diagnosticos.remove(id)
        caminhoPainelPorExtensao.remove(id)
        comportamentoPainel.remove(id)
        seloPorExtensao.remove(id)
        motivoInstalacao.remove(id)
        instalacaoPendente.remove(id)
        startupPendente.remove(id)
        ultimoPersistDiagnostico.remove(id)
        portas.entries.removeAll { it.value[0] == id }
        acaoGuardada.keys.removeAll { it.startsWith("$id:") }
        persistenciasPendentes.keys.removeAll {
            it.startsWith("$id:")
        }
        preferencias.edit()
            .remove("ativa-$id")
            .remove("instalada-$id-${extensao.manifesto.versao}")
            .apply()
        if (extensao.embutida) {
            preferencias.edit()
                .putBoolean("teste-removida", true).apply()
        }
        executor.execute {
            val raiz = File(contexto.filesDir, "extensoes")
            val raizDados = File(contexto.filesDir, "extensoes-dados")
            val apagouPacote = PacoteExtensao.apagarRecursivo(
                extensao.pasta, raiz,
            )
            PacoteExtensao.apagarRecursivo(
                File(raizDados, id), raizDados,
            )
            relogio.post {
                retorno.registrar(
                    "Extensoes: ${extensao.nomeResolvido} " +
                        "desinstalada"
                )
                aoTerminar(
                    if (apagouPacote) {
                        null
                    } else {
                        "Nao consegui apagar a pasta do pacote."
                    }
                )
            }
        }
    }
}
