# Auditoria ampla e profunda — Navegador do Ginga (27/12/2026)

Pedido do Sandro antes de instalar. Escopo: servidor de controle,
WebView, nucleo Rust/JNI, app Android, CI e APK. Veredito por
camadas, sem "100% seguro": o desenho continua sendo um navegador
controlavel remotamente durante a sessao; as travas sao sessao de
30 min aberta pelo Sandro, faixa Tailscale, cabecalho de controle,
confirmacoes na tela e registro.

## Achados corrigidos

### Alta
1. **SSRF / ponte para a rede interna.** Modo 1, reserva Kotlin,
   modo 2 e modo 3 aceitavam localhost, LAN e outros aparelhos da
   tailnet, inclusive via redirect. Correcao: `url_publica_permitida`
   no Rust (literal + DNS + revalidacao a cada redirect) e
   `Logic.urlPermitida` no Kotlin (literal, localhost/.local,
   esquemas). Bloqueio de seguranca nao escala de modo.
2. **Clique sensivel sem confirmacao.** `clicar` em "Comprar/Pagar/
   Enviar" contornava a confirmacao do `enviar`. Correcao: clique
   com texto sensivel confirma na tela; confirmacoes serializadas
   (lote nao empilha dialogos).
3. **CSRF/DNS-rebinding contra o servidor de controle.** Um site
   aberto no aparelho poderia tentar POST simples para a porta
   8770. Correcao: exige cabecalho `X-Ginga-Controle` e
   `Content-Type: application/json` (site nao manda sem preflight
   CORS, que nao e respondido).
4. **Download do modo 1 sem teto durante a leitura** (`bytes()`
   baixava tudo antes de conferir o limite) e reserva Kotlin com
   `readText()` sem teto. Correcao: leitura em fluxo com teto de
   2 MB nos dois.

### Media
5. Servidor sem limite de concorrencia, cabecalhos ou lote:
   semaforo de 4 conexoes, teto de 64 cabecalhos/8 KB por linha,
   corpo de 200 KB, lote de ate 20 comandos, timeout de 30 s.
6. Sessao media o prazo no relogio de parede: mudar a hora do
   aparelho estendia a sessao. Agora usa `elapsedRealtime`.
7. WebView sem endurecimento explicito: `allowFileAccess` e
   `allowContentAccess` desligados, mixed content proibido, Safe
   Browsing ligado, erro de certificado cancela (nunca ignora),
   navegacao so http/https publico (intent externo idem), permissao
   de site so camera/microfone, download so http/https publico com
   nome saneado e cookie so em https.
8. Panic no Rust derrubaria o app (`panic = "abort"` atravessando
   JNI). Agora `panic = "unwind"` + `catch_unwind` na ponte.
9. `filtrar_texto` era O(n^2) (`chars().count()` a cada caractere).
10. Registro crescia sem teto no arquivo e guardava texto clicado;
    agora rotaciona em 64 KB e o clique registra generico.
11. Parametros sem limite (`max`, `timeout_ms`, `dy`) e `clicar`/
    `digitar` sem alvo clicavam/digitavam no primeiro elemento.
    Limites e alvo obrigatorio.
12. CI: `cargo test --locked || cargo test` mascarava lock quebrado;
    job Android tinha `contents: write` inteiro. Agora teste sem
    mascara e publicacao em job separado, unico com escrita.

### Baixa
13. IPv4 mapeado em IPv6 (`::ffff:100.x`) era recusado na faixa
    Tailscale; agora aceito nos dois lados.
14. `urlParaRegistro` podia vazar query em URL sem host; cortado.
15. Permissao `ACCESS_NETWORK_STATE` nao usada, removida.
16. Erro interno do servidor vazava mensagem de excecao; generico.
17. Modo 2 aceitava cookie de terceiros; desligado. `onDestroy`
    para o servidor e destroi os WebViews.

## Provado por teste
- Rust: 7/7 (`cargo test --locked`), incluindo SSRF.
- Kotlin: 8/8 (JUnit), incluindo SSRF, clique sensivel e limites.
- APK local remontado e assinado com a chave fixa; certificado
  conferido com apksigner.

## Decisoes do Sandro (nao aplicadas)
- Acessar aparelhos da rede local pelo navegador (hoje bloqueado).
- Cookies de terceiros no modo 3 (hoje ligados, para login).
- Token de controle alem da faixa+sessao+cabecalho (desenho atual
  nao tem; ACL do Tailscale recomendada antes de login importante).
- Chave de assinatura de producao/loja (hoje chave debug fixa no
  repositorio privado; atualizacao por cima funciona, nao e chave
  de publicacao).

## Limites honestos
- DNS pode mudar entre a checagem e a conexao (TOCTOU); a barreira
  cobre alvo interno conhecido, nao um DNS hostil dedicado.
- Quem estiver na tailnet, com a sessao aberta e mandando o
  cabecalho, comanda o navegador. ACL fecha isso.
- Nada disto foi provado no S22 ainda; CI verde e teste no aparelho
  sao as provas que faltam.

## Fechamento 0.2.0 (27/12/2026)

Conferencia do escopo prometido contra o codigo, item a item, mais
ferramentas de web scraping manual, tempo de sessao livre escolhido
pelo Sandro e menu refeito. Achados reais fechados nesta rodada:

1. **Clique sensivel por ID contornava a confirmacao** (o texto vinha
   vazio quando o comando trazia so o `id`). Agora o rotulo do
   elemento da ultima leitura entra na checagem.
2. **IDs do modo 2 nao existiam na tela visivel**: clique/digitacao
   por ID da leitura rapida falhavam. Agora a acao e transferida
   (abre a URL na tela e rele os IDs na mesma ordem).
3. **Modo 2 sem travas de rede**: redirect/subrecurso podia ir para
   rede interna e erro de certificado nao cancelava. Mesmas travas
   do modo 3; subrecurso privado bloqueado nos dois modos.
4. **Servidor de controle**: corpo lido em caracteres travava com
   valor acentuado (Content-Length e em bytes); cabecalho sem teto
   durante a leitura; sessao nao era rechecada por comando/lote;
   fechar a sessao nao derrubava conexoes abertas; porta ocupada
   parecia sessao aberta. Tudo corrigido, com teste de integracao.
5. **Reserva Kotlin do modo 1** sem checagem de DNS privado, sem
   revalidar redirect e sem conferir tipo de conteudo. Corrigido.
6. **Titulo perdido** no PDF limpo/JSON quando a pagina tinha
   `<main>`/`<article>` (o `<title>` fica no `<head>`). Corrigido.
7. **PDF limpo** estourava a margem com palavra longa (URL/hash);
   arquivo parcial podia sobrar em Downloads se a escrita falhasse
   (agora `IS_PENDING` + remocao em erro).
8. **Comando remoto `encerrar` removido**: so o Sandro abre, estende
   e encerra a sessao, pelo toque fisico. Tempo livre digitado por
   ele (horas/minutos ou ate desligar, maximo tecnico de 30 dias),
   ultima escolha salva como sugestao editavel.
9. **Scraping manual** (tabelas CSV, dados JSON, seletor CSS,
   imagens): funcoes puras testadas, tetos de tamanho/quantidade,
   nome de arquivo sanitizado, CSV com escape e neutralizacao de
   formula, seletor como dado (nunca codigo), nenhum disparo remoto.

Provas: Kotlin 27/27 (JUnit), Rust 7/7 (`cargo test --locked`),
harness de integracao do servidor 8/8 (faixa, cabecalho, acento em
bytes, lote parando com a sessao, tetos, rotas), app compilado contra
android.jar API 36, APK validado com aapt2/apksigner/zipalign e
assinado com a chave fixa. Sem emulador viavel neste ambiente (sem
imagem de sistema; APK arm64) e sem o aparelho: instalacao, uso real
no S22, Tailscale e CI verde continuam sem prova.

## Rodada pos-auditoria 0.2.1 (27/12/2026)

Auditoria nova, ampla/integral/profunda (3 auditores) sobre a
0.2.0, com o repositorio ja publico. Correcoes aplicadas em lote,
sem apagar o historico acima. Numeros no fim da secao.

### Alta

1. **Servidor nao derruba o processo.** `atender()` inteiro em
   try/catch (IOException/SocketTimeout engolidos), JSON com teto
   de profundidade antes do parse (aninhado demais = 400, sem
   estourar pilha), JSON invalido = 400, erro de comando generico
   sem `e.message`. Faixa conferida ja no accept (remoto e local,
   IPv4 100.64.0.0/10 e IPv6 fd7a:115c:a1e0::/48), antes de vaga
   ou thread; recusas agregadas no registro (sem flood). Deadline
   absoluto de leitura do pedido, watchdog por comando/lote que
   fecha o socket, Content-Length duplicado recusado, sessao
   rechecada em toda rota (status incluido), lote devolve
   `completos`/`total` e erro por item invalido.
2. **Clique sensivel vinculado ao elemento real.** Duas fases:
   transfere do modo 2 antes, resolve o alvo na tela visivel, le
   rotulo/href/tipo reais, confirma sobre o rotulo real e clica no
   mesmo elemento revalidando o rotulo. Texto casa exato
   normalizado (nunca substring); id+texto incoerente recusa; id
   fora do mapa nao clica sem leitura fresca; texto ambiguo pede
   id. Denylist expandida EN/PT (buy/pay/purchase/place
   order/delete/remove/send/confirm/subscribe/withdraw/checkout/
   submit/allow/accept/authorize/login/sign in; confirmar/aceitar/
   autorizar/concordo/resgatar/obter/instalar/remover/cancelar/
   publicar/sacar/entrar) com fronteira de palavra (`pix` nao casa
   em Pixel). Rotulo de innerText/aria-label/title/alt aparados;
   value so de botao submit/button.
3. **Leitura nunca devolve valor de campo.** `ler`/`ler_rapido` e
   o seletor CSS nao devolvem `value` de input/textarea
   (senha/OTP/token); seletor exclui oculto e filtra href/src por
   esquema http/https com teto.
4. **SSRF em formas nao-canonicas.** Host numerico
   decimal/hex/octal/curto (2130706433, 0x7f000001, 0177.0.0.1,
   127.1), ponto final (localhost., roteador.local.) e IPv6
   expandido/mapeado/compativel ([0:0:0:0:0:0:0:1],
   [::ffff:7f00:1], [::127.0.0.1]) recusados no Kotlin e no Rust,
   com testes dessas formas.
5. **DNS rebinding nos modos 2/3.** `shouldInterceptRequest`
   resolve o host (cache de 60 s) e bloqueia se resolver para IP
   privado/local/tailnet; abrir/ler_rapido/transferencia validam
   tambem. Limite: WebSocket nao passa pela interceptacao e nao e
   bloqueado; TOCTOU de DNS continua existindo.
6. **Intent SEND exportado** passa pela mesma `urlPermitida` do
   VIEW antes de carregar.
7. **Sessao com geracao (epoch).** Conferida antes de cada efeito
   e depois da confirmacao; encerrar/expirar cancela dialogo
   pendente e invalida lote antigo (nao continua em sessao nova);
   comandos que tocam WebView/mapa serializados (status le cache);
   dialogo dispensado no timeout; fila de confirmacoes com teto.
8. **`webView.url/title` fora da UI thread** eliminados: cache
   `@Volatile` atualizado nos callbacks; ferramentas trabalham
   sobre foto consistente (HTML+titulo+URL do mesmo instante).
9. **APK nao-depuravel.** `isDebuggable = false` em debug e
   release; release com a chave fixa; `lint.checkReleaseBuilds`
   ligado. O CI continua `assembleDebug` (workflow fora desta
   rodada); o certo a medio prazo e `assembleRelease` (trecho no
   relatorio da rodada).

### Media

10. `digitar` confirma em campo password/one-time-code/cc-*,
    exige campo visivel e busca estrita (exato, ambiguo recusa);
    `enviar` mostra metodo + destino (host+caminho sem query) do
    form visivel/do campo digitado, nao o primeiro oculto.
11. Modo 2 para e esvazia a pagina ao terminar a leitura.
    Download mostra o host de origem; cookie so https (redirect
    https -> http do DownloadManager nao e interceptavel).
12. Rust: userinfo/fragmento fora da URL devolvida e dos links,
    downgrade https -> http barrado, tetos no ramo de reserva e
    em links/vistos/href, `ip_privado` barra 0.0.0.0/8,
    2001:db8::/32, NAT64 com IPv4 privado e ::127.0.0.1,
    `catch_unwind` em `nativeIpTailscale`, timeout no DNS de
    checagem. Reserva Kotlin idem (userinfo/downgrade).
13. Registro so com host (sem caminho com token), teto ~120,
    sem quebra de linha, copia sob trava para exibir. Sessao
    thread-safe, dialogo nao ressuscita sessao vencida, tempo em
    Long sem overflow, corrida iniciar/parar do servidor fechada.
14. Ferramentas: executor unico com trava "ja rodando", toast em
    falha, foto consistente; MediaStore confere o update de
    IS_PENDING e rele o DISPLAY_NAME real; CSV conta parciais;
    truncamentos sinalizados (toast, JSON com total real e flag,
    `limites_atingidos`); fonte/URL sem query/fragmento nos
    arquivos; clipboard com EXTRA_IS_SENSITIVE (API 33+); Markdown
    escapa cerca de crases e HTML ativo; seletor limita nos e
    texto na origem. Regex sobre HTML hostil com teto de entrada
    (2 MB) e prazo pratico, sem reescrever o parser.
15. Manifesto com `dataExtractionRules` excluindo tudo e
    `fullBackupContent` para API < 31. JS alert/confirm/prompt
    tratados sem travar a UI (alert curto, confirm/prompt
    negados). `onRenderProcessGone` recria o WebView sem derrubar
    o app. Camera/microfone/geo negados direto com registro (sem
    permissao Android seria ineficaz; decisao pendente). Defaults
    do WebView explicitados (file access de file URL desligado).
16. Menu/acessibilidade: altura minima em vez de 64dp fixo,
    subtitulo ate 2 linhas, cabecalho de secao acessivel, alvos
    de 48dp, papel de botao sem filhos focaveis duplicados,
    rotulos persistentes nos campos de tempo/seletor, ripple.
17. README conferido contra o real: nomes CSV (-tabela-1),
    limites de imagens/links, HTML truncado/sem shadow DOM, JSON
    com author/keywords, erro de seletor em portugues, aviso da
    chave publica e impacto, APK nao-depuravel, decisoes
    pendentes (rede local, cookies de terceiros no modo 3,
    token/ACL, chave de producao/rotacao, seguir links do mesmo
    site, http puro, camera/microfone).

### Chave de assinatura publica

O repositorio virou publico e a chave fixa esta nele: qualquer
pessoa pode assinar um APK que o Android aceita como atualizacao
deste app. Decisao do Sandro: nao rotacionar por agora. Impacto e
cuidado documentados no README ("Build"). Nenhuma rotacao foi
feita nesta rodada.

### Provas desta rodada

- Kotlin: 39/39 (JUnit standalone; 27 antigos + 12 novos).
- Rust: 11/11 (`cargo test --locked`; 7 antigos + 4 novos) e
  nucleo recompilado para arm64 com cargo-ndk/NDK local.
- Harness de integracao do servidor: 13/13 (status, cabecalho,
  JSON invalido/aninhado, acento em bytes, lote com
  completos/total e parada na troca de geracao, Content-Length
  duplicado, erro generico, rota, sessao fechada, recusa fora da
  faixa agregada).
- App compilado contra android.jar API 36; APK 0.2.1 montado
  localmente (aapt2+kotlinc+d8+zipalign+apksigner), nao-depuravel
  conferido no manifesto do APK, mesma chave fixa.
- Sem prova: instalacao/uso no S22, Tailscale de verdade, CI
  verde (o #4 falhou no job Android; causa nao lida), lint do
  Gradle (sem Gradle viavel neste ambiente) e comportamento real
  do WebView (clique em duas fases, DNS no intercept, render
  process gone) sem aparelho.

## Correcao 0.2.2 — predictive back (27/12/2026)

Causa do CI vermelho lida no log do CI #5 (job android, passo
"Testes, lint e APK"): testes unitarios e `assembleDebug`
executaram; o lint falhou com 1 erro e 21 warnings — regra
`GestureBackNavigation` no `onBackPressed` do MainActivity
(Android 16/API 36 nao chama mais `onBackPressed` nem manda a
tecla de voltar).

Correcao sem AndroidX e sem baseline: `OnBackInvokedCallback`
nativo registrado no `onBackInvokedDispatcher` (API 33+) apenas
enquanto o WebView tem historico (`doUpdateVisitedHistory`,
`onPageFinished`, recriacao do WebView e apos o proprio voltar
atualizam o registro); sem historico nao ha callback e o sistema
fecha com a animacao preditiva dele. Manifesto com
`android:enableOnBackInvokedCallback="true"`. API 26-32 mantem o
`onBackPressed`, que o sistema ainda chama nessas versoes, com
suppress pontual da regra nesse metodo (a migracao foi feita; o
override e o caminho legado intencional). Warnings baratos
corrigidos junto: `String.format` sem Locale no escape JSON da
Extracao e drawable `ic_copiar` nao usado posto em uso (item Copiar links; Compartilhar link usa `ic_link`). Os demais
warnings do lint nao foram lidos um a um (log completo exige
login); nenhum outro erro havia.
- CI #6 (0.2.2): jobs `rust` e `android` verdes (lint passou,
  artefato produzido); job `publicar` falhou ao resolver
  `actions/download-artifact` — o SHA pinado estava errado
  (`...9741b933...`); corrigido para o commit da v4.3.0
  (`d3f86a106a0bac45b974a628896c90dbdf5c8093`).
- CI #7 (commit `7502e05`, correcao do SHA): verde nos tres jobs
  (`rust`, `android`, `publicar`); release `latest` publicada com
  `navegador-ginga.apk` 0.2.2 (4.700.800 bytes, SHA-256
  `2ff69e8bb80538ac14722b8284f71f7a3a1cd66f09b375004d48e347c15fdede`,
  batendo com o `SHA256SUMS.txt` da release) e assinatura conferida
  com apksigner: certificado SHA-256
  `34787129cbea58f40789a94b57d24fb7373332a8f093de048ed1277812af6365`,
  a mesma chave fixa do APK local.

## Icone 0.2.3 (27/12/2026)

Pedido do Sandro ("Faz um icone mais bonito"). O icone antigo (anel
branco + agulha sobre azul #0B5FA5) nao combinava com o menu
verde-azulado. Novo desenho vetorial adaptativo: letra G formada
por anel orbital aberto a direita com barra horizontal, ponto
luminoso ambar na ponta superior da orbita, sobre gradiente
diagonal #0B3D33 -> #0E7C66 (destaque do menu), com brilho suave.
Auditoria da mudanca: conteudo dentro da zona segura de 66dp
centrais (x 27..81, y 31..81 de 108), legivel em 24dp na previa,
contraste branco/ambar sobre verde-escuro, `roundIcon` que faltava
no manifesto entrou, icone monocromatico/tematico em
`mipmap-anydpi-v33`, sem PNG novo (APK +~5 KB), aapt2 compila e o
badging aponta o icone v33, unica permissao segue INTERNET.
Limite honesto: aparencia final na gaveta do S22 (mascara do
launcher Samsung e tema) so o aparelho prova.

## Icone 0.2.4 (27/12/2026)

Sandro olhou a previa da 0.2.3 e perguntou se o ponto amarelo era
para ficar torto mesmo. Era: o centro do ponto estava no canto
externo da ponta do anel (75.28,37.38), pendurado para fora.
Correcao: centro movido para o ponto medio da face da ponta
(71.54,40.31), raio 6 mantido, nas variantes foreground e
monocromatica (round usa as mesmas). Auditoria integral da
mudanca: geometria conferida por calculo (anel centro 54,54,
raios 27/17.5; ponta superior entre 75.28,37.38 e 67.79,43.23),
previa regenerada e inspecionada grande e pequena (48/36/24dp),
ponto dentro da zona segura (x 65.5..77.5, y 34.3..46.3 de 108),
sem arquivo novo, manifesto intocado. Limite honesto: aparencia
final na gaveta do S22 so o aparelho prova.

## Rodada auditoria nova 0.2.5 (28/12/2026)

Auditoria nova sobre a 0.2.4 (versionCode 8). Decisoes do Sandro
mantidas, sem aplicar: rede local continua bloqueada, cookies de
terceiros do modo 3 ligados, sem token (faixa + sessao + cabecalho
+ ACL), chave publica sem rotacao, sem seguir links do mesmo site,
http puro como esta por modo, camera/microfone/localizacao negados.

### Alta

1. **Servidor recusava faixa, nao origem.** App local ou pagina no
   celular conectando no `100.x` do proprio aparelho passava como
   tailnet. Agora remoto igual ao local, ou igual a qualquer
   endereco proprio do aparelho (NetworkInterface, cache de 10 s),
   e recusado no accept; das 4 vagas, no maximo 2 por IP remoto.
2. **Redirect/DNS nos modos 2/3.** `shouldOverrideUrlLoading` so
   conferia host literal. Frame principal fora do cache DNS
   positivo e segurado, DNS validado fora da UI thread e so carrega
   se aprovar (reprovado bloqueia, registra e avisa); endereco
   digitado e intent VIEW/SEND passam pelo mesmo caminho. Limite da
   API: redirect de subrecurso nao e interceptavel; a barreira e a
   interceptacao do pedido inicial + o item 1.
3. **Submit confirmava o form, nao o botao.** `enviar` e clicar em
   submit resolvem o botao que sera clicado, leem
   formAction/formMethod efetivos, confirmam sobre eles mostrando
   divergencia do form e revalidam na segunda fase.
4. **CPU quadratica em HTML hostil.** Prazo de verdade no motor de
   regex (CharSequence que lanca apos o deadline, lido via charAt),
   regex de atributo pre-compilada, consumidos monotonico, teto de
   aninhamento (200) e de varredura antes das passadas caras;
   reserva Kotlin idem. Rust: teto de nos/profundidade antes do
   parse e dos seletores, prazo pratico pos-parse, erro claro
   (`erro_tipo: "limite"`, escala ao modo 2). Testes hostis com
   tempo medido: atributo de ~1 MB sem class/id, blockquote
   aninhado 30 mil sem fechar, 100 mil tr/td vazios, 50 mil img/meta,
   script sem fechar repetido, li aninhado 30 mil no Rust.

### Media

5. Clique sensivel confirma rotulo vazio e genericos
   (continuar/ok/sim/prosseguir/avancar e EN), testa todos os
   candidatos (innerText, aria-label, title, alt, value de botao),
   id/name/class e acao do form. README registra o limite: pagina
   hostil pode adulterar o que a confirmacao mostra.
6. `campoSensivel` recebe rotulo/placeholder/aria-label/label e
   ganhou codigo/code/token/pin/cpf/nascimento/chave (fronteira de
   palavra, camelCase separado).
7. Download exige DNS publico antes de confirmar/enfileirar;
   confirmacao diz que redirect do DownloadManager nao e conferido.
8. Deadline por comando conferido antes de executar; trava de
   comandos e de confirmacao com tryLock com teto; lote aborta
   entre itens se o socket fechou ou o deadline estourou.
9. Dialogo de tempo com sessao vencida: aplicar vira abertura nova
   completa (servidor + tique + interruptor), sem extensao fantasma.
10. Thread de accept fecha o ServerSocket no finally, retry com
    backoff em erro transitorio; morte inesperada reflete em
    `estaRodando`, avisa na UI e encerra a sessao.
11. Eventos de pagina agregados por tipo+host (1/min com contador),
    teto de toasts, anel de registro separado: nao expulsam as
    acoes do Ginga.
12. ID transferido do modo 2: rotulo real comparado ao guardado da
    leitura; divergiu, recusa clique e digitacao.
13. Redirect bloqueado no Rust devolve `erro_tipo: "bloqueio"`
    (downgrade, IP privado, esquema) e nao escala ao modo 2; teste
    da decisao de redirect.
14. `urlSemUserinfoFragmento` fail-closed (host nulo, ex. underscore,
    devolve vazio), rawPath/rawQuery preservam %2F/%26; testes
    underscore/%2F/%26/IPv6.
15. Conteudo oculto fora da extracao (template, [hidden],
    aria-hidden, display:none/visibility:hidden inline) no Kotlin
    e no Rust; limite de classe externa documentado.
16. Clipboard com teto total de 100 mil caracteres e truncamento
    avisado, rotulo `take(200)`, try/catch no `setPrimaryClip`.
17. DNS com executor limitado (4), dedup/single-flight por host e
    cache de 60 s no Kotlin; cache curto por host no Rust.
18. Window insets (targetSdk 36): statusBars no topo,
    navigationBars+ime embaixo na raiz, menu e dialogos.
19. `configChanges` completo no manifesto e
    `onConfigurationChanged` reconstruindo cores da barra sem matar
    sessao/pagina; dialogo ja aberto mantem cores ate reabrir e
    fonte/densidade de view criada fica como esta.
20. Dialogos com mais de 2 botoes empilham na vertical.
21. Voltar durante confirmacao sensivel = "Nao" (cancelavel,
    aoCancelar responde false), sem navegar atras do dialogo.
22. Testes puros novos: destinoParaConfirmacao,
    urlSemUserinfoFragmento, cliqueSensivel vazio/generico,
    campoSensivel novo, CSV, entidade surrogate, normalizarEndereco
    maiusculo, endereco proprio/limitador por IP, transferencia.
    Harness do servidor nao virou teste unitario versionado: o
    ControlServer depende de org.json, que no classpath de teste
    unitario Android e stub (lanca em runtime) e nao ha jar real na
    toolchain local; a logica pura dele (endereco proprio, limite
    por IP, prazo) foi extraida para Logic e testada. O harness de
    integracao continua sendo prova manual do coordenador.

### Baixa

23. Dialogo orfao (flag encerrada antes de show), ler com JS falho
    propaga erro e limpa o mapa, SELECT sem vazar opcoes (rotulo so
    aria/title; seletor exclui select/option/textarea do texto),
    `saveFormData=false`, normalizarEndereco case-insensitive e sem
    truque de userinfo, lote `ok:false` se tudo errou, entidade
    surrogate excluida, CSV cita `;`/tab com BOM UTF-8, Markdown
    escapa `[`/`![`, `limites_atingidos` so quando truncou de
    verdade (titulos/metadados/tabela incluidos), seletor varre
    alem dos 200 primeiros filtrando oculto na origem, JNI com
    get_string/new_string dentro do catch_unwind, faixas IP em
    paridade Rust/Kotlin (192.0.0.0/24, NAT64 local-use inteiro,
    Teredo, ORCHIDv2, SRv6, 192.88.99.0/24), PDF limpo fecha em
    finally com teto de 200 paginas/500 mil caracteres, UA do modo 1
    em 0.2.5, SEND so abre com URL http/https no texto, contagem
    h:mm:ss acima de 1 h, barra de endereco URI sem autocorrecao e
    selecionar ao focar, toast curto em bloqueio manual, README
    atualizado (0.2.5, DuckDuckGo e Safe Browsing nomeados, http por
    modo, confirm/prompt negados, limites novos). Higiene: cor morta
    de values removida, `android.useAndroidX` removido (nada usa),
    .gitignore com dist/*.apk/.kotlin, comentario "30 minutos"
    corrigido, keepDebugSymbols removido.
24. `scraper` com `default-features = false` (compila e testa);
    versao maior de scraper/jni nao subiu nesta rodada (risco),
    fica pendente. Cargo.toml em 0.2.5, coerente com o app.

### Provas desta rodada

- Rust: 15/15 (`cargo test --locked`; 11 antigos + 4 novos:
  redirect-bloqueio, faixas IP, HTML hostil aninhado, oculto).
- Kotlin: 57/57 (JUnit standalone nas 4 classes; baseline 39 +
  18 novos, incluindo hostis com tempo medido; suite em ~9 s).
- App inteiro compilado contra android.jar API 36 (aapt2 +
  kotlinc, COMPILE_OK; unico warning e o onBackPressed legado
  intencional de API 26-32).
- Nao provado: instalacao/uso no S22, Tailscale de verdade,
  comportamento real do WebView (navegacao segurada por DNS,
  insets, voltar preditivo sobre dialogo) e CI da 0.2.5 — o push
  e o APK final sao do coordenador.

### Pendencias de workflow (coordenador, nao mexidas aqui)

- `latest` so a partir de main.
- cargo-ndk pinado e `--locked` no cargo ndk.
- Verificacao do APK no CI.
- Wrapper do Gradle conferido/versionado.
- `cargo audit` no CI.
- Subir versao maior de scraper/jni quando houver rodada propria.


## Rodada 0.3.0 — teste real no S22 (28/12/2026)

Sandro instalou e testou a 0.2.5 no S22 ("funcionou") e apontou
tres coisas: nao tem abas, video do G1 sem som, icone de atualizar
torto. Correcoes: abas de verdade (ate 10, WebView por aba, lista
com titulo/site, target=_blank vira aba, link externo em aba nova,
comandos e ferramentas sobre a aba ativa), janela de midia de 90 s
apos toque fisico (player assincrono perdia o gesto e caia mudo;
autoplay com som continua barrado fora da janela), video em tela
cheia via custom view com foco de audio, icone de recarregar
redesenhado (arco centrado, ponta alinhada) e demais icones da
barra conferidos pela mesma regua (simetricos, ok).

Auditoria integral, ampla e profunda da mudanca (auditor
somente-leitura independente + conferencia do coordenador) achou e
foram corrigidos na mesma rodada:

- **Alta**: comando/confirmação nao vinculado a aba (trocar de aba
  no meio jogava clique/digitacao aprovados na outra aba) — alvo
  capturado, confirmacao mostra titulo+host, execucao aborta se a
  aba trocou. IDs de elemento atravessavam abas — id so vale na
  aba/url da leitura. Fechar aba durante comando podia avaliar JS
  em WebView destruido — guarda + try/catch.
- **Media**: navegacao segurada por DNS nao era cancelada por
  navegacao nova e podia carregar atras com janela de midia aberta
  (autoplay com som vazando) — geracao incrementa em toda
  navegacao e carregar atras restaura o gesto. Popup sem gesto/de
  aba inativa roubava foco e podia deixar aba orfa — exige gesto +
  aba ativa, transporte validado antes. Fullscreen sem dono e foco
  de audio nunca abandonado — dono registrado, sair ao
  trocar/fechar/recriar, foco abandonado, dialogo antes de
  fullscreen no voltar. Modo rapido (aba=null) sobrescrevia
  titulo/progresso e abria alert/fullscreen — nao toca UI. Toasts
  de aba inativa e corrida checa-ativa/runOnUiThread corrigidos.
  Link externo no limite de abas pisava na pagina e cold start
  podia sobrescrever link com about:blank — corrigidos. Janela de
  midia: um runnable por aba com guarda de aba viva, toque na tela
  cheia renova. criarAba(ativar=false) divergia estado/tela.
- **Baixa**: fechar aba inativa limpava mapa da ativa; lista de
  abas sem teto de altura (10 abas estouravam a tela) e X sem nome
  na acessibilidade; contador anunciavel; status lendo lista
  mutavel de outra thread (cache volatil); onTrimMemory descarta o
  WebView rapido; README defasado corrigido; host com underscore na
  lista de abas; testes de hostDaUrl.

Limites honestos: som do G1, abas na mao e icone na tela so o S22
prova. Janela de midia libera play com som por 90 s apos qualquer
toque na pagina (inclui anuncio que der play dentro da janela) —
preco de o player assincrono funcionar; fora da janela, barrado.

## Rodada 0.3.1 — auditoria de icones refeita (28/12/2026)

Sandro olhou a previa da barra da 0.3.0 e reprovou: "Essa ponta do
atualizar ainda esta desalinhado, refaz a auditoria". Ele tinha
razao, e a auditoria anterior errou: conferiu caixa envolvente e
centro do ic_recarregar (16x16 em 12,12, perfeitos) e declarou a
ponta "alinhada" sem medir a protrusao radial. Medido agora: o
triangulo reto 13,11-20,11-20,4 (catetos 7, area 24.5) tinha o
vertice NE a 11.31 do centro, +3.31 alem do arco externo de raio
8 — circulo com protrusao diagonal, silhueta de simbolo masculino.

Auditoria refeita com medicao geometrica (parse dos pathData,
rasterizacao com winding nonzero, caixa, centroide, simetria) dos
21 icones viewport 24 da barra e do menu, auditor independente
somente-leitura + conferencia. Achados e correcoes:

- **ic_recarregar redesenhado**: arco de traco raio 7, espessura
  2.1, centro (12.8,12) para a caixa de tinta ficar centrada em
  x=12 (4.75..19.21), abertura a direita de 40 a -50 graus; ponta
  triangular de base 4.6 perpendicular ao raio em -50 graus, ponta
  (19.21,8.24) sobre a tangente ao arco, avancando 2.5 da
  extremidade. Refresh classico reconhecivel a 24dp e ampliado
  (previa barra-preview.png inspecionada).
- **Grave, detalhe invisivel por winding**: ic_escudo, ic_pdf e
  ic_registro desenhavam o detalhe no mesmo sentido do contorno,
  sem evenOdd — no nonzero o detalhe nao furava: escudo solido sem
  check, registro retangulo solido sem linhas, pdf solido sem o A
  (e descentrado +0.5, A fora do centro). Corrigidos com evenOdd,
  moldura com furo interno e detalhe centrado.
- **ic_voltar/ic_avancar**: altura 15 e espessura 2.40 contra o
  padrao 2.0 do conjunto e o ic_chevron do menu (14, 1.98) —
  unificados na geometria do chevron, espelhada.
- **ic_tabela**: divisorias centradas em 11 nos dois eixos (grade
  desalinhada) — centradas em 12.
- Registrado sem corrigir: ic_link sem uso em src/main (o push por
  snapshot nao deleta arquivo remoto); ic_codigo com espessura
  2.12 e altura 10, dentro da tolerancia.

Provas: Kotlin 63/63, Rust 15/15, compilacao contra android.jar
API 36 (aapt2 + kotlinc + d8, mesma chave fixa, unica permissao
INTERNET), previa da barra com a ponta ampliada e em tamanho real
inspecionada antes da entrega. Limite honesto: a ponta na tela do
S22 so o aparelho prova; a previa e fiel a geometria do vetor, nao
e screenshot.

## Rodada 0.3.2 — ponta B aprovada em imagem (28/12/2026)

Sandro reprovou tambem a ponta da 0.3.1 na previa: "Isso ainda
nao ta alinhado. Faz a imagem e manda aqui antes para eu
aprovar". Processo mudou: imagem primeiro, app depois. Das tres
opcoes desenhadas (A ponta reta, B ponta na curva, C ponta para
baixo) ele escolheu a B como "a menos torta" e apontou o
criterio que as auditorias anteriores nao mediram: "A curva nao
esta no meio da seta, precisa alinhar". A imagem B alinhada
(curva entrando no meio da seta, com guia do centro) foi
aprovada por ele antes de qualquer aplicacao.

Geometria aplicada em ic_recarregar.xml, exata a da imagem
aprovada (viewport 24): arco de traco centro (11.2,12), raio 7,
espessura 2.1, de 40 graus (16.56,16.50) ate -55 graus
(15.22,6.27), arco longo de 265 graus pela esquerda
(large-arc=1, sweep=1); ponta triangular tip (17.75,8.04),
b1 (16.11,4.03), b2 (13.42,7.88), eixo sobre a tangente ao
arco em -55 graus.

Auditoria integral, ampla e profunda da mudanca, com auditor
independente somente-leitura medindo o vetor aplicado:
- Alinhamento (criterio do Sandro): distancia a reta tangente
  de 0.001 (tip) e 0.003 (ponto medio da base); eixo da ponta
  a 0.07 grau da tangente; meio da base a raio 7.02 do centro
  (raio do arco: 7) — a curva entra no meio da seta. Extremos
  do arco a raio 7.000/6.999 do centro.
- Previa da barra regenerada a partir do vetor real
  (barra-preview.png), inspecionada e comparada com a imagem
  aprovada: mesma forma (razao largura/altura da tinta 0.905
  nas duas).
- Achado medio registrado, sem redesenhar: a caixa de tinta
  (x 3.15..17.75, y 3.95..20.05) tem centro (10.45,12), ou
  seja -1.55 em x contra o centro do viewport; os vizinhos da
  barra sao centrados. E a geometria aprovada na imagem, nao
  divergencia da aplicacao; corrigir exigiria nova imagem
  aprovada por ele. Fica para ele julgar na barra real.
- Achados baixos pre-existentes, fora do escopo: User-Agent
  NavegadorGinga/0.2.5 (Core.kt e Rust) e Cargo.toml 0.2.5,
  assim desde a 0.3.0; frase do README sobre abas fora do
  escopo defasada desde a 0.3.0. Nao mexidos nesta rodada.
- Escopo da rodada: ic_recarregar.xml, versao 0.3.2
  (versionCode 11), README e esta secao. Nada mais.
Provas locais: Kotlin 63/63, Rust 15/15 (cargo test --locked),
compilacao contra android.jar API 36 (aapt2 + kotlinc + d8;
Gradle local nao sobrevive neste ambiente), unica permissao
INTERNET, mesma chave fixa, zipalign conferido. Limite honesto:
a ponta no botao real do S22 so o aparelho prova; a previa e
fiel a geometria do vetor, nao e screenshot.
