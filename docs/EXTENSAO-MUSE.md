# Extensao oficial do Muse no nosso navegador

Projeto autorizado pelo Sandro em 2026-12-29: navegador
exclusivo para o Ginga usar, capaz de hospedar a extensao
oficial do Muse (Meta) e falar direto com os servidores da
Meta, sem intermediarios nossos (sem relay, sem Tailscale como
requisito). Refino dele no mesmo dia: "Nao precisa fazer um
navegador que trabalhe com todas a extensoes, mas que trabalhe
com o a sua 100% sem erros". Alvo unico: a extensao oficial
funcionando 100%. Compatibilidade generica nao e requisito.

Limites inegociaveis:

- Nao copiar, descompilar, extrair ou imitar codigo da
  extensao da Meta; nao se passar pela extensao oficial; nao
  contornar autenticacao dela. Construimos um hospedeiro
  generico e compativel (interoperabilidade); a extensao
  oficial entra pelo canal oficial, instalada/logada pelo
  Sandro.
- Nao prometer que a Meta aceita: a autenticacao pode recusar
  ambiente nao-desktop. So o teste real com a conta dele prova.
- Repositorio publico: nenhum segredo no push.

Metodo: Scrum em incrementos, auditoria ampla/profunda/
completa/integral como portao de saida de cada incremento,
re-auditoria em cascata ate limpo, centenas de testes mirando
o alvo.

## O que a extensao-alvo declara (listagem publica)

Consultado em 2026-12-29 em espelhos publicos da Chrome Web
Store (a pagina da loja nao abriu por fetch de texto; nenhum
pacote foi baixado ou descompilado):

- "Muse from Meta", versao 2.1.125, MV3, Chrome minimo 137,
  2,57 MiB, atualizada em 29/12/2026. Ritmo alto: 24 versoes
  entre 16/11 e 29/12/2026 — alvo movel.
- Host: `http://*/*`, `https://*/*` (todos os sites, desde
  22/12/2026) e `https://muse.ai/*`.
- 11 permissoes: `debugger`, `scripting`, `tabs`, `tabGroups`,
  `webNavigation`, `sidePanel`, `nativeMessaging`,
  `declarativeNetRequest`, `storage`, `alarms`, `contextMenus`.
- 1 opcional: `management`.
- Ausentes: `identity`, `cookies`, `history`, `downloads`,
  `notifications`, `activeTab`, `offscreen`,
  `unlimitedStorage`. Login nao e via `chrome.identity`
  declarado — boa noticia para o port.

As quatro APIs dificeis sao `debugger` (coracao da
automacao), `sidePanel`, `tabGroups` e `nativeMessaging`
(pressupoe programa companheiro de desktop; no Android nao
ha host, e nao fingimos ser o programa de ninguem — a porta
fecha com o mesmo erro do Chrome sem host).

## Rotas pesquisadas (incremento 1)

### (a) Hospedeiro MV3 proprio sobre WebView — ESCOLHIDA

Emulacao: WebView oculta com origem falsa
`https://<id>.extensao.ginga.local/` servida dos arquivos do
pacote, `chrome.*` injetado antes do script da extensao,
content scripts no frame principal. E o desenho que o
projeto open source web-to-app documenta usar em producao
(sem reaproveitar codigo dele; licenca nao confirmada).

- Vantagens: mantem nosso navegador e recursos (abas,
  ferramentas manuais dele, menu, controle como reserva),
  APK leve, atualizacao de seguranca do motor e do WebView do
  sistema, sem fork para manter.
- Custos/limites: sem isolated world e sem `document_start`
  fiel sem AndroidX (`androidx.webkit` tem
  `addDocumentStartJavaScript`, `addWebMessageListener` e
  mundos isolados nomeados nas linhas 1.18/1.19, condicionado
  ao WebView instalado — decisao de maior alavancagem do
  proximo incremento); iframes cross-origin inalcancaveis
  (`all_frames` inviavel); origem falsa nao e
  `chrome-extension://` (codigo que compare protocolo quebra);
  `chrome.debugger` depende do socket CDP do WebView.
- `chrome.debugger`: `setWebContentsDebuggingEnabled(true)`
  abre socket Unix abstrato `webview_devtools_remote_<pid>`
  falando HTTP+WebSocket CDP. Socket abstrato nao tem
  permissao de filesystem: o proprio app conecta via
  `LocalSocket`, sem adb — mas qualquer outro app do aparelho
  tambem alcanca enquanto estiver ligado. Por isso a
  depuracao nasce desligada e so o Sandro liga, na tela de
  extensoes, com o aviso na tela. Dominios CDP expostos pelo
  WebView e mapeamento aba->alvo (duas abas na mesma URL sao
  ambiguas) so o aparelho prova.

### (b) GeckoView com WebExtensions — descartada para o alvo

GeckoView tem hospedeiro WebExtension de verdade embutivel,
mas e o mundo Firefox: extensao da Chrome Web Store nao roda
sem port, e o pacote oficial nao pode ser modificado por
nos. Sem `chrome.debugger`/CDP e sem `sidePanel` do Chrome.
Nao resolve para esta extensao: nao e questao de esforco, o
pacote oficial depende de APIs do Chrome que o Gecko nao
oferece a extensao da Chrome Web Store sem port.

### (c) Fork Chromium / patches Kiwi — descartada por custo

- Kiwi: aberto (BSD-3), arquivado desde jan/2025, base
  declarada 137 (provavel so versao/UA; release de jan/2025
  era Chromium 132), overlay de arquivos inteiros, nao serie
  de patches — portar exige reconstruir diffs.
- Cromite: patch experimental de extensoes no Android desde
  a v142 (nov/2025), desligado por padrao; nao confirmado que
  suporte `debugger`/`sidePanel`/`tabGroups`/
  `nativeMessaging` como a extensao precisa.
- Mises: aberto (GPL-3.0), foco Web3. Lemur/Quetta: fechados.
- Compilar Chromium Android: Linux x86-64, >=100 GB de disco,
  >16 GB RAM recomendados, horas por build, APK de
  150-300+ MB. Runner gratuito do GitHub Actions: 4 CPU,
  16 GB RAM, 14 GB SSD, job de 6 h — nao fecha. Cadencia de
  seguranca do Chrome desde set/2026: milestone a cada 2
  semanas, refresh semanal. Um dev + agente nao mantem isso
  com a conta dele logada. Foi esse ritmo que matou o Kiwi.

### (d) Outra rota legitima

Navegador pronto que ja aceita extensao (Vivaldi Android
8.2+ instala da Chrome Web Store) dedicado so para o Ginga:
teste barato de dez minutos para descobrir se a extensao
aceita rodar em Android. O Sandro recusou "outro navegador"
como solucao (quer um exclusivo nosso), mas o teste continua
sendo o jeito mais rapido de provar autenticacao/comportamento
antes de meses de hospedeiro. Decisao dele.

## Incremento 1 (0.4.0): o que entrou

- `Extensoes.kt` (logica pura): JSON minimo com tetos, match
  patterns do Chrome, leitura/validacao de manifesto MV3,
  permissoes, storage com cotas do Chrome, alarmes, abas e
  grupos, mensagens/portas, validacao de scripting, traducao
  `chrome.debugger` -> CDP (dominios publicos), mouse/teclado
  de PC (hover, clique direito, roda, atalhos) e tabela de
  despacho de APIs com semantica de `lastError`.
- `HospedeiroExtensoes.kt` (Android): fundo emulado em
  WebView oculta, origem falsa servida do pacote com
  contencao de caminho, ponte JS<->Kotlin com token por
  injecao, content scripts (frame principal), painel lateral
  nativo, storage persistente, alarmes, DNR block/redirect de
  GET, menus de contexto (registro), `nativeMessaging` com
  erro honesto, cliente CDP minimo (HTTP /json + WebSocket)
  atras do interruptor de depuracao do Sandro.
- `assets/extensoes/ponte.js`: shim `chrome.*` do subconjunto
  alvo, callback + Promise, portas, `lastError`. API fora do
  alvo responde erro claro em vez de fingir.
- Extensao de teste nossa ("Eco de teste"): fundo, content
  script, mensagens com resposta assincrona, storage, abas,
  alarme e painel. Instalada na primeira abertura, ligavel
  no menu Extensoes.
- Menu novo "Extensoes": ligar/desligar, abrir painel,
  interruptor de depuracao CDP com aviso.
- Testes: suite Kotlin de 156 para 223 (67 novos mirando o
  alvo, incluindo matriz de APIs/dominios/mouse), mais teste
  da ponte em Node com hospedeiro simulado (8 verificacoes).
  O que so o S22 prova continua declarado: fundo vivo,
  injecao real, painel, CDP de verdade, comportamento com a
  extensao oficial.

## O que falta para a extensao oficial

1. Instalacao pelo canal oficial: baixar/instalar o pacote
   oficial do jeito que a Meta distribui, sem modificar,
   com o Sandro logando. (Hoje so a extensao de teste
   embutida entra; instalador de pacote e o incremento 2.)
2. Login/introducao da extensao no painel lateral emulado.
   Se a autenticacao recusar ambiente nao-desktop, o projeto
   para ai — com evidencia, sem contorno.
3. `document_start` + isolated world via `androidx.webkit`
   (decisao: aceitar a dependencia) ou prova de que a
   extensao nao precisa.
4. CDP provado no aparelho: `Input` confiavel, screenshot,
   mapeamento de alvo sem ambiguidade, dominios usados.
5. Ciclo de vida: fundo vivo com app minimizado (servico em
   primeiro plano da sessao ja existe; extensao precisa do
   dela), bateria, Android matando processo.
6. `nativeMessaging`: descobrir caixa-preta se a extensao
   degrada bem sem host ou se exige o companheiro.
7. Atualizacao da extensao (muda toda semana): hospedeiro
   precisa acompanhar sem quebrar; testes de regressao a
   cada versao nova dela.

## Riscos declarados

- Autenticacao da Meta pode recusar (risco que nenhum
  esforco nosso resolve sem se passar pelo que nao somos).
- Extensao muda toda semana; "100% sem erros" e alvo movel.
- Mundo principal compartilhado: pagina pode adulterar
  `chrome.*`/prototipos e quebrar a extensao, e vice-versa.
- Socket CDP ligado expoe as paginas logadas a outros apps.
- Origem falsa quebra codigo que espera `chrome-extension://`.
- Android pode matar o fundo; timers de WebView oculta podem
  ser estrangulados (nao confirmado no aparelho).

## Incremento 2 (0.5.0): o que entrou

- Instalador pelo canal oficial e manual: botao na tela de
  Extensoes abre o seletor de arquivos do Android (SAF, sem
  permissao nova); o app NAO baixa pacote da loja nem contorna
  distribuicao. A tela traz o link oficial
  https://muse.ai/chrome-extension para obter/instalar no
  Chrome e o caminho de trazer o arquivo. Aceita .crx (CRX3:
  magic, versao, header protobuf, ZIP apos 12+N; assinatura
  RSA/ECDSA SHA-256 verificada sobre o SignedData + zip, toda
  prova precisa passar e uma chave precisa derivar o crx_id;
  adulterado e recusado) e .zip (sem assinatura, com aviso).
  Extracao segura: zip-slip, link simbolico/tipo especial,
  setuid, duplicado, executavel nativo (extensao e magic;
  .wasm entra), tetos de pacote/entradas/arquivo/total e
  ratio contra zip bomb, CRC e diretorio central cruzados.
  Manifesto MV3 validado e arquivos referenciados conferidos.
  Tela de consentimento em pt-BR (nome, versao, ID, origem,
  permissoes e sites em linguagem clara, opcionais nao
  concedidas) antes de qualquer escrita; cancelar nao escreve
  nada. Instalacao atomica com rollback e recuperacao de
  instalacao interrompida; atualizacao preserva storage/
  alarmes/DNR/diagnostico e dispara onInstalled reason=update
  com previousVersion; desinstalar apaga pacote+dados com
  confirmacao; ligar/desligar, painel/popup/opcoes e clique
  na acao na tela de Extensoes. Pacote nao e modificado.
- Painel de login: tela cheia utilizavel, voltar navega
  dentro do painel, link externo abre em aba (painel fecha
  para a aba aparecer; estado fica no storage/cookies),
  window.open vira aba de autenticacao com teto de 5/min,
  cookies do perfil persistem entre aberturas. Erros de
  fundo/painel/content script (console, erro JS, HTTP,
  certificado, API) vao para a tela de Diagnostico da
  extensao (ultimos 100, persistidos, copiaveis, sem segredo:
  query de URL, token, Bearer, JWT e blocos longos omitidos),
  pronta para o teste caixa-preta com a conta dele.
- Decisao AndroidX: androidx.webkit 1.18.0 (estavel atual
  conferida em 2026-12-29; 1.19 ainda alpha). As APIs de
  mundo isolado (addJavaScriptOnEvent, getExecutionWorld,
  addWebMessageListener com JavaScriptExecutionWorld) sao
  ESTAVEIS na 1.18.0, sem anotacao experimental; dependem do
  WebView instalado suportar JS_INJECTION_IN_FRAME_AND_WORLD.
  Com suporte: mundo isolado por extensao, content script
  document_start/document_end antes da pagina, canal de
  mensagens com token dentro do mundo, respostas/eventos
  pelo proxy, scripting no mundo isolado. Sem mundo isolado:
  addDocumentStartJavaScript + canal com token em clausura.
  Sem AndroidX compativel: injecao antiga. Feature-check nos
  tres caminhos; a tela de Extensoes e o Diagnostico dizem
  qual caminho o aparelho pegou. Isso fecha, onde o WebView
  suporta, os limites "mundo principal/token capturavel" e
  "segunda extensao compartilha token"; onde nao suporta, o
  limite cai para "mundo compartilhado, token nao legivel".
- Correcoes que couberam: metodo fora do subconjunto dentro
  de namespace alvo responde lastError (proxy por metodo,
  sem TypeError); regras DNR dinamicas persistem entre
  aberturas; painel aberto ao desligar/atualizar fecha de
  verdade.
- Testes: suite Kotlin de 223 para 264 (41 novos: CRX
  RSA/ECDSA/PSS assinado com chave de teste, adulteracao,
  ZIP hostil, consentimento, troca atomica preservando
  dados, diagnostico sem segredo, bootstrap/origens, DNR),
  ponte em Node de 8 para 31 verificacoes (proxy, matcher,
  canal de mensagens, relato de erro).

O que so o S22/a conta dele prova no incremento 2: qual
caminho AndroidX o WebView dele suporta (mundo isolado de
verdade), instalacao do pacote oficial real escolhido por
ele, login/introducao no painel (a Meta pode recusar
ambiente nao-desktop), popup/cookies do fluxo real, e os
erros que o Diagnostico mostrar nesse teste.

## Incremento 3 (0.6.0): o que entrou

- chrome.debugger/CDP endurecido: aba certa mesmo com duas
  abas na mesma URL e mesmo titulo (marcador temporario de
  titulo conferido no /json e restaurado; sem confirmacao,
  so casa URL+titulo unico, ambiguo e erro, nunca chute);
  sessao com dono (outra extensao nao usa, nao desanexa e
  nao anexa por cima; um debugger por aba/alvo como o
  Chrome); targetId aceito (mas nao alcanca pagina de
  extensao/fundo de ninguem); requiredVersion validada;
  params dos metodos da automacao validados e normalizados
  (Input.dispatchMouseEvent hover/cliques esquerdo/meio/
  direito/duplo/roda com buttons e clickCount completos,
  Input.dispatchKeyEvent/insertText com key/code/VK
  completados e Unicode, Page.captureScreenshot,
  Runtime.evaluate, DOM, Accessibility, Emulation,
  Page.navigate/reload, Network — dominios publicos passam,
  metodo fora deles recusa); Page.navigate pelo CDP passa
  pelo mesmo portao SSRF/DNS da navegacao manual; prazo por
  metodo com erro claro e resposta tardia ignorada; teto de
  200 comandos pendentes e de 500 eventos/s entregues;
  reconexao do socket (3 tentativas) repetindo os *.enable
  para os eventos nao pararem em silencio; detach com
  onDetach e motivo (canceled_by_user/target_closed) ao
  fechar a aba, desligar/desinstalar/atualizar a extensao
  ou desligar a depuracao; navegar nao desanexa (paridade
  com o Chrome, o alvo e o mesmo).
- Interruptor de depuracao continua mandando e ficou mais
  seguro: desligado, attach/sendCommand recusam com erro
  honesto; ligar pede confirmacao com o risco escrito (o
  socket abstrato expoe as paginas logadas a outros apps
  enquanto ligado — exposicao conhecida e documentada);
  desliga sozinho apos 30 min sem sessao anexada, com
  aviso; nao persiste entre aberturas.
- Comportamento tipo PC: mouse fisico com hover (tooltip
  do title apos pausa, :hover do proprio WebView), clique
  direito abre menu de contexto da pagina (copiar link/
  imagem/selecao/endereco, abrir em nova aba, baixar
  imagem com a confirmacao de download que ja existia) +
  itens contextMenus das extensoes filtrados por contexto
  (page/link/image/selection/editable, padroes de URL,
  arvore pai/filho, %s da selecao, checkbox/radio) com
  contextMenus.onClicked disparando de verdade com
  OnClickData e a aba; toque longo em link/imagem e menu >
  Menu da pagina abrem o mesmo menu (toque longo em texto
  continua selecionando); clique do meio abre link em aba
  atras; botoes voltar/avancar do mouse navegam; roda
  rola pelo WebView. Teclado fisico: Ctrl+T/W/L/R,
  Ctrl+Shift+T reabre aba fechada, Ctrl+Tab/Ctrl+Shift+Tab,
  Ctrl+1..9 (9 = ultima), Ctrl+PageUp/PageDown, zoom
  Ctrl++/−/0, Alt+setas, F5, Esc; Tab/Enter nativos.
- Abas/grupos/janelas: tabs.move/reload/goBack/goForward,
  tabs.onMoved/onHighlighted (onDetached/onAttached/
  onReplaced nao disparam: janela unica, sem prerender —
  declarado), tabGroups.move/onMoved e onRemoved de
  verdade (grupo que fica vazio some e avisa), onCreated
  so quando o grupo nasce, tabs.onUpdated com
  status/url/title/groupId; chrome.windows basico
  (getCurrent/getLastFocused/getAll/get/create/update/
  remove, onCreated/onRemoved; criar abre aba na janela
  unica, tamanho/posicao pedidos guardados e devolvidos,
  window.open continua virando aba — tamanho/posicao do
  popup nao vem do WebView). Downloads: clique e menu
  baixam de verdade para Downloads com confirmacao;
  chrome.downloads continua ausente de proposito (o alvo
  nao declara). Cookies/storage: perfil unico de cookies
  das abas/painel (login persiste), storage e DOM storage
  particionados por extensao/origem. Clipboard: selecao
  nativa + copiar do menu; navigator.clipboard depende de
  gesto/WebView.
- Eventos que faltavam e fecharam: webNavigation
  onHistoryStateUpdated/onReferenceFragmentUpdated (SPA e
  fragmento via doUpdateVisitedHistory classificado),
  onErrorOccurred (rede/certificado, frame principal),
  contextMenus.onClicked, tabGroups.onRemoved,
  runtime.onSuspend (antes de desligar/reload/desinstalar,
  com graca curta).
- Testes: suite Kotlin de 264 para 318 (54 novos:
  matrizes de teclas/botoes/modificadores/contextos,
  params CDP de todos os metodos da automacao, marcador/
  ambiguidade, registro de pendentes/prazo, reconexao,
  menus, SPA, mover/grupos/janelas), ponte em Node de 31
  para 47 verificacoes. Roteiro de teste no aparelho:
  docs/TESTE-S22-0.6.0.md.

O que so o S22/a conta dele prova no incremento 3: CDP de
verdade no WebView dele (Input confiavel, screenshot,
Emulation, dominios que a extensao usa), marcador de
titulo em aba atras pausada (JS pode nao rodar; cai para
URL+titulo unico ou erro), mouse/teclado fisicos reais
(sinal da roda, hover/tooltip, clique direito/meio),
menu de contexto com a extensao oficial logada e se a
Meta aceita este ambiente.

## Incremento 4 (0.7.0): o que entrou

- Fundo vivo minimizado: servico em primeiro plano PROPRIO
  da extensao (ExtensaoService, separado do SessaoService da
  sessao de controle — ciclos e semanticas diferentes: a
  sessao tem prazo dele, o fundo vive enquanto a extensao
  estiver ligada; parar um nao para o outro e cada
  notificacao diz a verdade sobre o que roda). Sobe com o
  app na tela (abrir o app/ligar a extensao; Android 12+
  restringe subir servico ja em segundo plano), fica de pe
  minimizado/tela desligada enquanto houver extensao ligada
  com service_worker, notificacao visivel em pt-BR com acao
  Parar, START_NOT_STICKY (processo morto nao ressuscita
  sozinho; so reabrir religa), stopWithTask (tirar dos
  recentes encerra; minimizar nao), tipo specialUse
  justificado no manifesto como o da sessao. Nenhuma
  permissao nova: so FOREGROUND_SERVICE,
  FOREGROUND_SERVICE_SPECIAL_USE e POST_NOTIFICATIONS
  declarada sem pedir em runtime (sem ela o aviso fica em
  "Apps ativos" e o servico roda igual). Semantica: Parar na
  notificacao encerra fundos+servico ate reabrir o app
  (extensoes continuam ligadas no registro; instalar/
  atualizar/runtime.reload nao ressuscitam contra a parada;
  ligar na tela ou reabrir religa); desligar a extensao
  desce o servico se era a ultima titular (semaforo);
  fechar o app encerra; a sessao de controle nao e tocada.
- Doze/timers: alarme inexacto do Android
  (setAndAllowWhileIdle, AlarmeExtensaoReceiver
  exported=false, sem exact alarm/wake lock/permissao nova)
  acorda o processo para entregar o proximo chrome.alarms;
  polling de manutencao adaptativo no lugar do fixo de 20 s
  (teto 20 s na tela, 5 min minimizado, 15 min tela
  desligada, sempre acordando para o proximo prazo, piso
  anti busy-loop); fundo em WebView 1x1 visivel alpha 0 com
  prioridade de renderer importante e offscreenPreRaster,
  pagina sintetica declarando visibilityState visible e
  requestAnimationFrame por timer (service worker nao tem
  visibilidade nem quadro); heartbeat do hospedeiro a cada
  4 min fora da tela (evaluateJavascript vazio: acorda a
  thread JS para timers/keepalive da propria extensao; nao
  tocamos no WebSocket dela nem fingimos ser ela, e o
  heartbeat nao conta como atividade para o sono). Alarme
  periodico reagendado agora persiste (morte do processo
  nao reentrega o mesmo vencimento).
- Service worker emulado: fundo ocioso dorme (onSuspend,
  WebView destruida) apos 30 min sem atividade visivel ao
  hospedeiro, fora da tela, sem porta longa, sem sessao de
  depuracao e sem alarme perto — bem mais conservador que
  os ~30 s do MV3 porque nao enxergamos o trafego do
  WebSocket dela (o Chrome estende a vida do SW com
  atividade de WebSocket; dormir cedo cortaria a conexao
  em silencio). Acorda por evento (alarme, mensagem, porta,
  aba, navegacao, menu, acao, storage) com fila de entregas
  sem duplicar (chave), com teto e validade; mensagem e
  porta durante o fundo ligando tambem esperam na fila.
  Porta longa segura vivo; teto de vida de 12 h com
  reinicio limpo em momento ocioso (storage/alarmes/DNR
  preservados, sem onStartup, como acordar do MV3);
  watchdog de fundo que nao termina de carregar (2 min) e
  renderer morto religa limpo sem derrubar o app.
- Tela desligada/minimizado: fundo, rede, alarmes,
  mensagens e storage continuam; renderizacao pausa;
  tabs.captureVisibleTab fora da tela erra claro em vez de
  bitmap velho; Page.captureScreenshot com a tela desligada
  erra claro (minimizado tenta, renderer mantido e aba
  ativa sem pausa quando ha sessao de depuracao + servico
  de pe); Input CDP executa mesmo em aba atras (prazo do
  metodo erra claro se o renderer nao responder);
  sidePanel.open com a tela desligada fica pendente e abre
  ao voltar (ultimo pedido, sem duplicar). Aba ativa ao
  minimizar so nao pausa com trabalho delegado vivo (sessao
  de controle ou depuracao anexada + servico de fundo).
- Recuperacao ao reabrir (processo morto, Doze longo,
  parada): fundo religa, onStartup dispara, onInstalled so
  se pendente, storage/DNR/alarmes voltam do disco, alarme
  vencido no meio entrega uma vez coalescido (periodico
  sem rajada); depuracao NUNCA volta ligada e sessao CDP
  NUNCA ressuscita. Reiniciar o aparelho apaga o alarme do
  Android; reabrir reagenda dos alarmes persistidos.
- Bateria: modelo declarado no Diagnostico (conferencias/h
  do hospedeiro por estado, acordadas/h pedidas pelo
  alarme periodico mais curto, sem wake lock/busy-loop) +
  contadores reais (manutencoes, acordadas do Android,
  heartbeats, sonos/acordadas do fundo, reinicios, fila).
  Tela de Extensoes mostra estado do fundo/servico por
  extensao. Custo dominante e o da propria extensao
  (WebSocket/timers) e o renderer da aba com depuracao; so
  o aparelho mede.
- Testes: suite Kotlin de 318 para 374 (56 novos: servico/
  semaforo, polling adaptativo, alarme Android, sono/teto/
  watchdog, eventos que acordam, transicoes, fila,
  operacoes fora da tela, pausa da aba, recuperacao,
  coalescencia de alarme, custo, notificacao), ponte em
  Node de 47 para 54 (onStartup/onInstalled/onAlarm/
  onConnect/onDisconnect/onMessage apos acordar). Roteiro:
  docs/TESTE-S22-0.7.0.md.

Divergencias da emulacao para o Chrome (declaradas): fundo
e pagina WebView, nao service worker (document/window
existem; visibilityState forcado visible e rAF por timer);
sono de 30 min ocioso contra ~30 s do MV3 (sem visibilidade
do WebSocket); acordar recria a pagina inteira (estado em
memoria da extensao se perde, como no SW, mas listeners
re-registram na carga; fila cobre a janela); alarme
inexacto pode atrasar minutos em Doze profundo e nao
acorda app fechado/processo morto (entrega ao reabrir);
sem permissao de rede nova, nao acordamos por volta da
rede (proximo alarme/manutenção/reabrir percebe); timers
de pagina escondida ainda podem ser estrangulados pelo
Chromium com o app minimizado (heartbeat mitiga, nao
garante); extensao sem service_worker nao sobe servico
(fundo dela nao e o alvo).

O que so o S22/tempo real prova no incremento 4: servico
sobrevivendo minimizado/tela desligada no Android dele
(OEM/Doze), WebSocket da oficial vivo por horas, alarme em
Doze profundo, consumo real de bateria, morte de processo
sob pressao de memoria e se a Meta aceita este ambiente.

## Incremento 5 (0.8.0): o que entrou — final

Endurecimento final, em tres frentes:

1. Auditoria de seguranca completa de toda a superficie
   (instalador com pacote hostil, hospedeiro/origem
   falsa/token/mundo isolado/fallback/ponte, CDP ligado,
   servico em primeiro plano, painel/popup/opcoes, DNR,
   storage particionado, diagnostico sem segredo,
   SSRF/DNS em navegacao manual/extensao/painel/redirect
   DNR/CDP, ferramentas manuais e scraping inalcancaveis
   remotamente e pela extensao, sessao de controle
   separada da extensao, permissoes do manifesto Android,
   backup/exportacao, logs/registro sem segredo).
   Achados por severidade, correcoes e residuais em
   docs/AUDITORIA.md (secao 0.8.0). Resumo: pagina de
   extensao em aba comum nao ganha mais contexto
   privilegiado (so WAR declarado, inerte sem token; aba
   aberta pela propria extensao registra contexto antes
   de carregar), consentimento lista sites de content
   script e o que muda na atualizacao, diagnostico nao
   vaza JSON citado/Basic/Cookie/userinfo, content script
   nao alcanca nativeMessaging, portas isoladas por
   extensao e so entre extremos, debugger/scripting/CSS/
   captura/content script nao atingem pagina de extensao,
   metodos CDP destrutivos recusados e URL de
   Fetch/Network pelo portao SSRF, DNR com regex segura,
   teto total e condicao nao suportada nao aplicada,
   userinfo fora de todo portao, loop de redirect DNR
   cortado, tetos anti-DoS (alarmes/menus/badge/storage/
   persistencia coalescida/leitura limitada), RSA do CRX
   minimo 2048 bits.
2. Regressao a cada versao da extensao: tela de Extensoes
   mostra versao da extensao e do hospedeiro e aviso fora
   do alvo; consentimento compara com a instalada e avisa
   permissao/site/chave/API nova; diagnostico exportavel
   (Copiar/Compartilhar, sem segredo) com versoes,
   permissoes, avisos e ultimos erros; suite nomeada
   RegressaoAlvoTest + Incremento5Test + ponte em Node,
   rodavel num comando; checklist curto de atualizacao.
   Detalhes em docs/REGRESSAO-EXTENSAO.md.
3. Documentacao de uso em pt-BR simples, clique a clique
   (instalar APK, obter pacote oficial, instalar,
   consentimento, ligar, CDP com risco, painel/login,
   tarefa, minimizar/tela desligada, parar, atualizar,
   desinstalar, diagnostico, limites honestos) em
   docs/USO-EXTENSAO-MUSE.md, e roteiro final unico no
   S22 em docs/TESTE-S22-FINAL.md.

Testes: Kotlin de 374 para 417, ponte em Node de 54 para
88. Versao 0.8.0/versionCode 19, nenhuma permissao Android
nova. Estado final dos incrementos 1-5: hospedeiro MV3
entregue e auditado; o que falta nao e codigo nosso, e
prova no aparelho/conta (login aceito pela Meta, pacote
real, CDP real, servico/Doze/bateria) e o acompanhamento
das versoes futuras da extensao pelo mecanismo de
regressao acima.


## Limites declarados apos a re-auditoria (2026-12-29)

- Mundo principal: resolvido onde o WebView suporta mundo
  isolado (incremento 2); no fallback document_start o token
  fica em clausura e nao e legivel pela pagina, mas o mundo
  continua compartilhado (pagina pode adulterar prototipos e
  quebrar a extensao, e vice-versa). Qual caminho vale no S22
  so o aparelho diz (tela de Extensoes mostra).
- WebSocket do fundo/painel nao passa pela interceptacao SSRF
  (limite do WebView, igual ao resto do navegador).
- Eventos que ainda nao disparam: tabs onDetached/
  onAttached/onReplaced (janela unica, sem prerender),
  webNavigation onDOMContentLoaded/onBeforeRedirect,
  windows.onFocusChanged. Disparam: onInstalled, onStartup,
  runtime.onSuspend, tabs onCreated/onUpdated/onRemoved/
  onActivated/onMoved/onHighlighted, tabGroups onCreated/
  onUpdated/onRemoved/onMoved, webNavigation
  onBeforeNavigate/onCommitted/onCompleted/
  onHistoryStateUpdated/onReferenceFragmentUpdated/
  onErrorOccurred, storage.onChanged, alarms.onAlarm,
  debugger.onEvent/onDetach, contextMenus.onClicked,
  windows.onCreated/onRemoved, action.onClicked (sem popup).
  onCommitted sai junto do comeco da carga (WebView nao tem
  callback de commit; ordem preservada).
- Alarmes persistem em arquivo e acordam o processo vivo
  via alarme inexacto do Android (incremento 4), mas nao
  acordam app fechado/processo morto: entrega ao reabrir,
  uma vez, coalescido. Polling de manutencao adaptativo
  (20 s/5 min/15 min por estado).
- DNR: redirect so no frame principal; resourceTypes so
  distingue main_frame/other; regexFilter suportado.
- Harness da ponte versionado: app/src/test/node/ponte-teste.js
  (node, 88 verificacoes na 0.8.0). Hospedeiro Android em si so o S22
  prova.

- Segunda extensao na mesma pagina: mundos isolados separados
  onde o WebView suporta; no fallback de mundo principal, a
  ultima ponte define o chrome.* (cruzamento residual).
- Fundo/painel: fetch externo passa pelo CORS do WebView
  (host_permissions nao concede bypass aqui) e CSP inline da
  pagina da extensao pode bloquear a config injetada. Risco
  grande para a oficial, medir no incremento 2.
- Metodo fora do subconjunto responde lastError (incremento
  2). targetId do debugger aceito desde o incremento 3
  (exceto pagina de extensao). Regras DNR
  dinamicas persistem (incremento 2). Painel aberto ao
  desligar fecha (incremento 2). Concorrencia residual em
  listas mutaveis (registro de abas/menus) entre threads.
- Instalador: ZIP64 e multi-disco recusados com erro claro;
  pacote ate 50 MB, extraido ate 100 MB. CRX com prova RSA
  PSS aceito alem do PKCS#1 v1.5 que o Chromium verifica
  (os dois exigem a chave privada). verified_contents do
  header nao e conferido (a assinatura do pacote e).
- Painel: submit POST para fora navega o proprio painel
  (shouldOverrideUrlLoading nao ve POST); voltar retorna.
  Interface GingaExt existe nas abas com extensao ligada
  (token-gated e amarrada a WebView; pagina detecta a
  presenca, nao chama sem token).
- Content script all_frames: roda em iframe que casa, mas
  sender.frameId e sempre 0. document_idle entra ao terminar
  a pagina (sem evento AndroidX proprio). Extensao ligada com
  a pagina ja aberta e mundo isolado so vale na recarga.

## Correcao 0.8.1: crash da pagina oficial/loja no S22

Bug real (2026-12-30): 0.8.0 instalada, tocar "Pagina
oficial" fechava o navegador com erros continuos. Causa
deterministica no codigo: shouldOverrideUrlLoading nao lia
isForMainFrame e tratava navegacao de SUBFRAME (iframes da
loja) como frame principal — host frio era segurado para
DNS e depois carregado com loadUrl no topo, sequestrando a
aba em tempestade de navegacao, com toast de bloqueio
repetido para data:/blob:/intent: de iframe. Correcao na
causa: decisao pura Logic.decidirNavegacao (subframe nunca
segura, nunca carrega no topo, nunca avisa; barreira
SSRF/DNS/DNR continua na interceptacao de cada pedido),
aplicada nos tres clientes (aba, modo rapido, painel).
Loja vira pagina restrita como no Chrome: nenhum content
script nem scripting em chromewebstore.google.com. Botao
"Pagina oficial (abre no Chrome)" abre no navegador
externo dele (excluindo o proprio app do seletor), com
queda segura para dentro pelo caminho validado e aviso se
nao houver aba livre — nunca crasha. Fundo da extensao
religa apos morte do renderer com backoff e teto (5 mortes
seguidas dorme ate evento/reabertura). Testes novos em
Correcao081Test. So o S22 prova a pagina real sem crash.
