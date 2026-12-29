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

## Proximos incrementos (plano)

2. Instalador de pacote oficial + painel de login + teste
   caixa-preta com a conta dele (ele loga; nos observamos
   erros). Decisao AndroidX medida no aparelho.
3. CDP no aparelho: mouse/teclado/screenshot confiaveis,
   centenas de testes de comportamento tipo PC.
4. Ciclo de vida e bateria; fundo vivo minimizado.
5. Endurecimento: auditoria de seguranca completa, regressao
   a cada versao da extensao, documentacao de uso.


## Limites declarados apos a re-auditoria (2026-12-29)

- Mundo principal: pagina hostil que antecipe a injecao pode
  capturar o token do content script e forjar eventos/mensagens
  para ele. Nao e corrigivel de verdade sem isolated world
  (AndroidX, incremento 2); a oficial so entra depois dessa
  decisao medida ou com esse alcance aceito.
- WebSocket do fundo/painel nao passa pela interceptacao SSRF
  (limite do WebView, igual ao resto do navegador).
- Eventos que ainda nao disparam: webNavigation
  onHistoryStateUpdated/onReferenceFragmentUpdated/
  onErrorOccurred, runtime.onSuspend, contextMenus.onClicked
  (menu registrado, sem UI), tabGroups.onRemoved. Disparam:
  onInstalled, onStartup, tabs onCreated/onUpdated/onRemoved/
  onActivated, webNavigation onBeforeNavigate/onCommitted/
  onCompleted, storage.onChanged, alarms.onAlarm,
  debugger.onDetach, action.onClicked (sem popup).
- Alarmes persistem em arquivo, mas nao acordam o app fechado;
  polling de 20 s com o app vivo.
- DNR: redirect so no frame principal; resourceTypes so
  distingue main_frame/other; regexFilter suportado.
- Harness da ponte versionado: app/src/test/node/ponte-teste.js
  (node, 8 verificacoes). Hospedeiro Android em si so o S22
  prova.

- Segunda extensao na mesma pagina compartilha o chrome.*/token
  da primeira (guarda global da ponte): cruzamento entre
  extensoes ate o isolated world; com uma extensao so nao morde.
- Fundo/painel: fetch externo passa pelo CORS do WebView
  (host_permissions nao concede bypass aqui) e CSP inline da
  pagina da extensao pode bloquear a config injetada. Risco
  grande para a oficial, medir no incremento 2.
- Metodo fora do subconjunto dentro de namespace alvo ainda
  quebra com TypeError (proxy cobre namespace inteiro fora do
  alvo). targetId do debugger recusado com erro. Regras DNR
  dinamicas nao persistem entre aberturas. Painel aberto ao
  desligar fica inerte. Concorrencia residual em listas
  mutaveis (DNR/registro de abas) entre threads.
