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

## Rodada 0.3.3 — toque em janela incorporada, interruptor por sessao, JSON sempre (29/12/2026)

Origem: teste Epic no S22 (28/12/2026, noite). O Ginga clicou em
"Obter", o modal de checkout R$ 0,00 abriu num iframe cross-origin,
a leitura nao listava o modal, clicar por texto voltava "elemento
nao encontrado", e o Sandro tocou em "Adicionar a biblioteca" e
"Continuar navegando" ele mesmo. Varias chamadas voltaram curl 52
(Empty reply), sem JSON de confirmacao/fila. Ele perguntou por que
precisa permitir acoes. Incremento implementado localmente, sem
push e sem instalar no aparelho, para auditoria independente.

Desenho:

- Comando novo `tocar` (x/y normalizados 0-1000, relativos a area
  visivel do WebView da aba ativa). Fora da faixa, NaN ou ausente:
  JSON `coordenada_invalida`, nada tocado. O MotionEvent
  (DOWN+UP) e despachado SOMENTE no WebView da aba capturada
  (`dispatchTouchEvent` dele): barra, menu e ferramentas manuais
  sao inalcancaveis por construcao, e 1000 mapeia para o ultimo
  pixel, nunca fora. Aba trocada/fechada, WebView recriado ou
  video em tela cheia abortam antes do despacho, com rechecagem
  dentro da UI thread. Registro anota toque+coordenadas+host, sem
  conteudo. Toque remoto nao conta como toque fisico: nao abre a
  janela de midia com som (flag no listener de toque).
  (Auditoria independente apontou que a rechecagem era parcial —
  sessao/interruptor/pagina nao eram reconferidos no despacho
  nem antes do UP, e nem todo desfecho registrava coordenadas;
  corrigido na rodada de correcao abaixo.)
- Interruptor por sessao "Permitir toques em janelas incorporadas
  sem confirmar cada um": desligado por padrao, nunca persistido,
  resetado ao fechar ou vencer (sessao nova comeca desligada,
  inclusive se o dialogo de tempo estava aberto quando venceu).
  Fica no dialogo de tempo (abrir/trocar) e no menu Controle, com
  texto explicando que libera so toques dentro da pagina/janelas
  incorporadas — nao libera enviar formulario, download, digitacao
  sensivel nem ferramenta manual, que mantem confirmacao. Linha da
  sessao e `status` mostram o estado. Desligado: cada toque pede
  confirmacao com coordenadas, pagina/host e anel marcador do
  ponto (nao clicavel, dentro do recipiente do WebView, visivel
  900 ms antes do dialogo). Ligado: executa sem confirmar cada um,
  com registro.
- `ler` e `ler_rapido` sinalizam `janelas_incorporadas`
  (total/visiveis/outra_origem/mesma_origem + dica captura+tocar
  quando ha janela visivel), sem vazar conteudo cross-origin
  (so contagem; `contentDocument` nulo = outra origem). Modo 1
  (Rust, sem DOM) nao traz o campo. `clicar` com "elemento nao
  encontrado" ganha `erro_tipo` e a mesma dica.
- Resposta em JSON nos caminhos conhecidos do cliente legitimo
  (a auditoria independente achou caminhos restantes de RST e de
  fechamento pelo watchdog; ver rodada de correcao abaixo, e o
  limite honesto: cliente que some, rede que cai ou processo
  morto pelo Android ainda podem deixar chamada sem corpo).
  Causas do curl 52 encontradas e corrigidas: (1) watchdog fechava o socket
  no teto sem corpo — agora responde 504 JSON `prazo_esgotado` e
  so entao fecha; (2) `parar()` fechava os sockets conectados no
  meio do comando (sessao vencida/fechada) — nao fecha mais; quem
  ja conectou termina com JSON, a geracao nova impede efeito novo
  e o watchdog limita a espera; (3) sem vaga (fila cheia por IP
  ou total) fechava sem corpo — agora 503 JSON `fila_cheia`;
  (4) excecoes/Error fora do catch de Exception fechavam sem
  corpo — catch Throwable nas rotas, no lote (por item, sem apagar
  resultados anteriores) e nos catches externos, sempre JSON;
  (5) confirmacao colapsava negado/fila/prazo/sessao em "nao" —
  desfecho tipado (`confirmacao_negada`, `fila_confirmacao_cheia`,
  `aguardando_confirmacao` no prazo sem resposta, com dialogo
  dispensado e nada executado, `sessao_encerrada`), espera bounded
  por 60 s e pelo deadline do comando menos margem de resposta;
  dialogo que nao abre (Activity morrendo) nao espera o prazo
  inteiro, e dialogo atrasado do marcador nao abre orfao depois
  do desfecho. Lote interrompido diz o motivo; lote vazio tem
  erro proprio. Excecao deliberada mantida: conexao fora da faixa
  Tailscale ou do proprio aparelho fecha em silencio no accept.
- ic_recarregar nao foi redesenhado (fora do escopo, como pedido).

Provas locais da implementacao (antes da auditoria independente):
Kotlin 78 testes (63 antigos + 15 novos em
ToqueTest: coordenada fora/bordas, pixel sempre dentro do WebView,
interruptor desligado confirma/ligado executa, sessao vencida
recusa e reseta, desfechos de confirmacao, corpo de erro JSON com
escape, dica/contagem de janelas); Rust 15/15; harness de
integracao do ControlServer em loopback (servidor real, cliente
Python, stub de org.json so em /tmp): 14/14 — status, excecao e
Error viram 500 JSON sem vazar interno, sem cabecalho 403, rota
404, JSON invalido 400, lote com item explodindo mantem
resultados, lote vazio, lote com sessao caindo no meio, sessao
fechada 403, fila cheia 503 imediato, parar() no meio entrega o
JSON. Compilacao contra android.jar API 36 (aapt2 + kotlinc + d8
+ zipalign + apksigner, mesma chave fixa, unica permissao
INTERNET, nao-depuravel). Limites honestos: toque, marcador e
interruptor na tela so o S22 prova; watchdog de 180/300 s nao foi
exercitado no harness (mesmo mecanismo de resposta unica dos
caminhos provados, conferido por inspecao); um teste antigo de
HTML hostil (atributo gigante) e flaky sob contencao de CPU desta
maquina (prazo de regex da Extracao, arquivo nao tocado nesta
rodada) — passou e falhou em rodadas seguidas sem mudanca de
codigo; toque por coordenada acerta o ponto da captura, pagina
que rola/muda entre captura e toque desloca o alvo.

## Correcao pos-auditoria 0.3.3 (29/12/2026)

Auditoria independente sobre o incremento acima: base solida, sem
furo grave, mas nao aprovar push como estava. Todos os itens
"corrigir agora" aplicados localmente, sem push e sem instalar no
aparelho, mesma versao 0.3.3 e mesma chave. ic_recarregar nao foi
redesenhado.

### Media

1. **Toque rechecado no despacho e antes do UP.** O runnable de
   despacho e o UP reconferem sessao/geracao, base da autorizacao
   (confirmacao deste toque ou interruptor ainda ligado) e mesma
   aba/WebView/pagina (URL/host capturados na decisao). Base caiu
   entre DOWN e UP: sobe `ACTION_CANCEL`, nao UP, e a pagina nao
   completa o clique. Espera do despacho estourada marca
   cancelamento: runnable atrasado nao desce, e DOWN ja descido
   vira CANCEL — toque nao executa depois da resposta de falha.
   Espera pos-toque (e pos-clique/envio) nao cruza o deadline do
   comando menos a margem de resposta: cliente nao recebe 504 de
   acao que aconteceu (convite a repetir). Prazo util ja estourado
   recusa antes de tocar.
2. **Servidor sem RST e watchdog que nao corta escrita.** Recusa
   com pedido nao lido (fila cheia no accept, sessao fechada,
   cabecalho grande, sem cabecalho de controle) escreve o JSON,
   desliga o lado de escrita e drena a entrada com teto curto
   (~600 ms/512 KB) antes de fechar: fechar com dado nao lido
   gerava RST e o cliente perdia ate o JSON da recusa. O watchdog
   so fecha o socket se foi ele quem venceu a corrida de resposta
   e escreveu o 504; se a rota ja venceu e esta escrevendo, ele
   nao fecha nada.
3. **Toque nao acontece as cegas.** Dialogo nativo mostrando
   (menu, abas, tempo), Activity pausada, video em tela cheia ou
   ponto sob o teclado recusam antes de confirmar e de novo no
   despacho, cada um com `erro_tipo` proprio (`dialogo_aberto`,
   `activity_pausada`, `tela_cheia`, `teclado_aberto`). Teclado
   detectado pela altura do inset do IME (API 30+) contra a
   geometria da janela/WebView; com adjustResize o WebView
   encolhe e o ponto nao alcanca o teclado, a checagem cobre
   teclado que sobrepoe sem encolher. Limite: API 26-29 ou
   teclado sem inset reportado nao e detectado.

### Media/baixa e baixa

4. **Download com geracao e registro honesto.** Confirmacao de
   download captura a geracao se havia sessao aberta: fechar/
   vencer cancela a pendente e a enfileirada (espera na fila
   confere a geracao em fatias de 250 ms) e nada e enfileirado
   depois; sem sessao (navegacao manual), confirma como antes.
   Registro distingue aprovado, negado na tela, fila cheia, sem
   resposta no prazo e sessao encerrada — nao falseia mais tudo
   como "negado".
5. **Marcador fiel e dono unico.** Centro do anel exatamente no
   ponto tambem nas bordas (margem negativa, recipiente sem
   clip, sem empurrar o centro para dentro); quem agendou
   esconder esconde so o seu marcador, nunca o do toque seguinte.
6. **Leitura mais fiel e que nao cai.** Loop de frames e de
   elementos com try/catch por item (pagina hostil nao derruba o
   `ler`); visivel considera opacidade (propria e de ancestral),
   `pointer-events:none` e, para janela incorporada, intersecao
   com a viewport; elemento ganha `na_tela`. Truncamentos
   sinalizados: `contagem_truncada` (varredura de frames para em
   200, `total` e o real), `elementos_truncado`. Rotulo honesto
   `sem_acesso` (outra origem, sandbox ou documento inacessivel;
   `outra_origem` vira apelido do mesmo numero). Dica do
   `ler_rapido` nao manda tocar fora da tela: diz que captura e
   tocar sao da aba visivel e manda abrir nela antes.
7. **Registro do toque completo.** Todo desfecho pos-decisao
   registra coordenadas, host e resultado: confirmado, nao
   aprovado, recusado (dialogo/pausada/teclado/tela cheia/prazo),
   aba trocou, autorizacao caiu, cancelado, falha e executado.
8. **Geracao no accept e vagas por geracao.** A geracao e
   capturada no accept, nao na thread que atende (conexao de uma
   sessao nao entra na seguinte). Vagas sao por geracao (4, 2 por
   IP, teto duro global de 8): conexao da sessao anterior ainda
   entregando o JSON dela nao bloqueia a reabertura com 503
   indevido.
9. **Docs coerentes com o codigo.** README: clique remoto nao e
   "so JS" (tocar existe, despachado so no WebView), abas nao
   estao mais "fora de escopo", menu Controle inclui o
   interruptor de toques, afirmacoes absolutas qualificadas
   (resposta em JSON nos caminhos conhecidos, nao promessa
   absoluta), Tailscale atualizado (ligado e provado em
   28/12/2026, ACL da porta 8770) e estado datado de 29/12/2026.
   Comentario das ferramentas manuais no MainActivity idem.
   Afirmacoes fortes da secao 0.3.3 acima ajustadas com nota.

### Decisoes e limites registrados (sem implementar decisao dele)

- **Teto de toques por sessao**: nao ha; so confirmacao/
  interruptor e registro de todo desfecho. Teto (ex.: voltar a
  confirmar apos N toques com o interruptor ligado) e decisao do
  Sandro, registrada no README.
- **Gesto sintetico**: DOWN+UP curto despachado no WebView, sem
  pressao real, arrastar, pinca ou toque longo, duracao fixa.
  Pagina que distinga gesto sintetico pode nao responder como ao
  dedo; so aparelho e site provam.
- **Titulo controlado pela pagina**: confirmacoes mostram o
  titulo que a pagina escolheu; o host ao lado e a parte
  confiavel. Idem DOM que leitura/confirmacao de clique leem.
- **Teclado**: deteccao por inset do IME em API 30+; abaixo
  disso, ou teclado que nao reporta inset, nao detecta.

### Provas desta rodada

- Kotlin: 90 testes (78 anteriores + 12 novos em
  Correcao033Test: autorizacao que cai, recusas do toque, ponto
  sob teclado, espera sem cruzar deadline, marcador nas bordas,
  vagas por geracao e teto global, dica honesta/modo
  rapido/truncada), todos passando em JUnit standalone.
- Rust: 15/15 (`cargo test --locked`), sem mudanca no nucleo.
- Harness de integracao do ControlServer em loopback (servidor
  real, cliente Python, stub de org.json so em /tmp): 10/10 —
  status, sem cabecalho 403 com corpo nao lido sem RST, JSON
  invalido, excecao sem vazar, lote mantendo resultados, fila
  cheia 503 com pedido nao lido sem RST, sessao nova sem 503 das
  vagas antigas, lentos da sessao antiga entregando JSON, sessao
  fechada 403 sem RST, parar() no meio entregando JSON.
- Compilacao contra android.jar API 36 (aapt2 + kotlinc + d8 +
  zipalign + apksigner, mesma chave fixa, versao 0.3.3/
  versionCode 12, nao-depuravel). Watchdog de 180/300 s e o
  fechamento so-quem-respondeu nao foram exercitados no harness
  (prazo longo demais para o harness; conferidos por inspecao e
  pela logica pura da corrida de resposta unica). Toque,
  marcador, teclado e dialogo na tela so o S22 prova; nada foi
  instalado nem houve push nesta rodada.

## Segunda correcao pos-re-auditoria 0.3.3 (29/12/2026)

Re-auditoria sobre a rodada de correcao acima: o toque ja nao
executava orfao, mas o mesmo defeito continuava fora dele.
Todos os itens aplicados localmente, sem push e sem instalar no
aparelho, mesma versao 0.3.3/versionCode 12 e mesma chave.
ic_recarregar nao foi redesenhado.

### Media

1. **Efeito orfao apos await, fora do tocar.** `avaliarJsTexto`
   postava `evaluateJavascript` sem cancelamento nem rechecagem:
   clique sensivel, digitacao e envio podiam executar depois da
   resposta de falha ou da sessao fechada, e o retry duplicava.
   O mesmo valia para `loadUrl` postado de abrir/navegar/
   transferencia do modo 2, e ler/extrair/ler_rapido/captura/
   esperar/rolar nao carregavam deadline; a escalada modo 2->3
   abria com deadline `MAX_VALUE`. Correcao: geracao+deadline
   propagados a todos os comandos (sem default sem deadline);
   o runnable recheca cancelamento, sessao da geracao, prazo
   util (deadline menos margem) e mesma aba/WebView antes de
   submeter JS ou carregar URL; espera estourada marca
   cancelamento e o runnable atrasado nao executa. Recusa antes
   de submeter devolve erro tipado "nada foi executado"
   (`prazo_esgotado`/`sessao_encerrada`/`aba_trocou`). Limite
   declarado: JS ja submetido ao renderer nao pode ser
   recolhido; se a resposta nao voltar, o desfecho e "resultado
   desconhecido, nao repita sem conferir". Chamada do modo 1 ja
   em curso tambem nao e interrompida no meio, mas nao escala
   para o modo 2 depois do prazo/sessao.

### Media/baixa e baixa

2. **Escrita de resposta com graca.** Rota que venceu a corrida
   de resposta e cliente que para de ler bloqueava a vaga no
   `write` sem teto. Agora a escrita tem graca de 10 s: nao
   terminou, o socket e fechado a forca, a escrita acorda com
   erro e a vaga libera. Vale tambem para a recusa 503.
3. **Leitura saneada com tetos no Kotlin.** `sanitizarPagina`
   nao tetava texto nem quantidade de elementos: pagina hostil
   que adultera `JSON.stringify`/`slice` devolvia resposta sem
   teto. Agora lista fechada de campos, texto ate o `max`
   pedido, ate 80 elementos com campos tetados, truncamento
   sinalizado (`truncado`/`elementos_truncado`), saneamento
   antes de guardar o mapa de IDs e teto de 512 mil caracteres
   na resposta crua do JS (acima, recusada). Modo 1 idem: texto
   tetado e sinalizado, varredura de links tetada.
4. **Janela incorporada visivel de verdade.** Frame visivel usa
   o mesmo `visivel()` dos elementos (ancestral com opacidade
   zero, `display`/`visibility`, `pointer-events` herdado,
   `aria-hidden`/`hidden` de ancestral) mais intersecao com a
   viewport. Contagem truncada com zero visiveis ate o teto de
   varredura agora gera a dica captura+tocar mesmo assim.
5. **Registro e docs honestos.** Recusas iniciais do `tocar`
   (`coordenada_invalida`, `sessao_encerrada`) registram como
   todo desfecho. README: vagas por geracao com teto global de
   8, desfecho da confirmacao sem resposta (maximo 60 s, nunca
   alem do prazo do comando menos margem; `aguardando_confirmacao`,
   nao e "nao" nem silencio) e escopo dos dialogos. Dialogo do
   sistema do WebView coberto onde era barato: `beforeunload`
   abre no dialogo do app (rastreado, tocar recusa com
   `dialogo_aberto`, voltar = ficar); login basico HTTP e
   certificado de cliente cancelados sem dialogo, com registro.
   Limite declarado: dialogo do sistema Android fora do app nao
   e rastreado (em geral pausa o app; o que nao pausar pode nao
   ser detectado).
6. **Vazamentos e filas tetadas.** `ConfirmacaoPendente.cancelar`
   remove o dialogo de `dialogosAbertos` (o listener de dismiss
   era anulado e o dialogo vazava a cada sessao encerrada com
   confirmacao pendente). `executorNavegacao` com fila tetada
   (16) e recusa registrada: download/navegacao em massa nao
   acumula tarefas; confirmacao assincrona de download roda em
   executor proprio (1+2, mesmo teto da fila de confirmacao),
   sem thread nova por download. Recusa 503 nao escreve nem
   drena mais na thread do accept: executor de recusas com fila
   tetada (2 threads, fila 16; cheia, fecha direto).
7. **Marcador, download e mesma URL.** Raiz da interface com
   `clipChildren=false` (o anel do marcador nao e cortado ao
   passar da borda do recipiente). `baixar` devolve se
   enfileirou: download aprovado que falha ao enfileirar nao
   registra mais "aprovado". Limite declarado: mesma URL nao
   prova mesmo conteudo entre leitura e acao (SPA/sessao/A/B);
   rotulo igual nao prova mesmo elemento/destino, a confirmacao
   sobre o elemento real cobre a acao sensivel.

### Provas desta rodada

- Kotlin: 101 testes (90 anteriores + 11 novos em
  SegundaCorrecao033Test: recusa de efeito por cancelamento/
  sessao/prazo util, espera sem cruzar deadline, tetos de
  texto/elementos/resposta JS, dica truncada com zero visiveis
  nos modos 2 e 3; teste anterior da dica atualizado), todos
  passando em JUnit standalone.
- Rust: 15/15 (`cargo test --locked`), sem mudanca no nucleo.
- Harness de integracao do ControlServer em loopback (servidor
  real, cliente Python, stub de org.json so em /tmp; tetos de
  graca/watchdog injetados curtos so no harness): 12/12 —
  status, sem cabecalho 403 sem RST, JSON invalido, excecao sem
  vazar, lote mantendo resultados, watchdog 504 JSON, vagas
  presas na escrita dando 503 e liberando apos a graca, accept
  nao travando na recusa (sessao nova rapida com cliente
  recusado mandando corpo sem parar), fila cheia 503 sem RST,
  sessao fechada 403 sem RST, parar() no meio entregando JSON.
- Compilacao contra android.jar API 36 (aapt2 + kotlinc + d8 +
  zipalign + apksigner, mesma chave fixa, versao 0.3.3/
  versionCode 12, nao-depuravel) e APK 0.3.3 recompilado com
  SHA atualizado nos arquivos entregues. Toque, marcador,
  dialogo de `beforeunload` e graca de escrita na tailnet real
  so o S22 prova; nada foi instalado nem houve push nesta
  rodada, e nenhum acesso ao celular/tailnet foi feito.

## Terceira correcao pos-re-auditoria 0.3.3 (29/12/2026)

Re-auditoria sobre a segunda correcao: o efeito postado ja nao
executava orfao, mas a navegacao segurada por DNS e a troca de
aba ainda tinham buracos. Todos os itens aplicados localmente,
sem push, sem instalar no aparelho e sem acesso ao celular/
tailnet, mesma versao 0.3.3/versionCode 12 e mesma chave.
ic_recarregar nao foi redesenhado.

### Media

1. **Navegacao segurada por DNS orfa (modo 2 e aba visivel).** A
   geracao rapida nunca era incrementada: link/redirect segurado
   do modo 2 carregava depois da leitura seguinte, da limpeza ou
   do fechamento da sessao. Na aba visivel, navegacao nova com
   host ja no cache positivo nao cancelava a segurada, o caminho
   de cache positivo postado nao rechecava a geracao ao executar
   e loadUrl direto de comando (abrir, transferencia do modo 2)
   nao incrementava a geracao da aba. Correcao: geracao de
   navegacao extraida para logica pura (`Logic.GeracaoNavegacao`);
   toda navegacao nova incrementa a do alvo — decisao de frame
   principal em todos os desfechos (cache positivo, about:blank,
   bloqueio, segurada), carregar com DNS validado, loadUrl direto
   de comando, voltar/avancar/recarregar e loadUrl do modo 2 — e
   `limparWebViewRapido`/`fecharSessao` (e recriar o WebView da
   aba) invalidam a segurada. Quem segura recheca a geracao no
   instante de carregar, no caminho assincrono de DNS e no
   caminho de cache positivo postado na UI thread.
2. **avaliarJs recheca a aba dentro do runnable.** Clique,
   digitacao, envio, rolagem, espera e leitura visivel capturam
   aba+WebView na decisao e o runnable confere, antes de submeter
   o JS, que e a mesma aba ativa, ainda em abas e com o mesmo
   WebView (`aindaVale`); trocou, devolve `aba_trocou` e nada
   executa na pagina que ele nao esta vendo. `lerVisivel` guarda
   o mapa de IDs vinculado a aba e a URL capturadas na leitura
   (modo 2 guarda sem aba, -1), nao as que estiverem ativas
   quando a resposta voltar; `limparMapa` limpa tambem a aba do
   mapa.

### Media/baixa e baixa

3. **visivel() com checkVisibility e reserva corrigida.** Quando
   o WebView tem `checkVisibility`, ele resolve a cadeia de
   ancestrais (opacidade e visibility herdados) sem teto de
   profundidade, sem `contentVisibilityAuto` (elemento abaixo da
   dobra continua na leitura, `na_tela` diz onde esta). Reserva
   sem o teto antigo de 30 ancestrais e sem rejeitar por
   `visibility` de ancestral: filho com `visibility:visible`
   dentro de pai oculto aparece de verdade, e o estilo computado
   do proprio elemento ja diz o resultado.
4. **Teto da resposta JS antes de desembrulhar.** O callback do
   `evaluateJavascript` confere `valor.length` contra o teto
   antes de desembrulhar/parsear, para `avaliarJs` e
   `avaliarJsTexto` (antes o texto nao tinha teto nenhum e o
   JSON so era recusado depois de desembrulhado). Ferramentas
   manuais (HTML, seletor CSS) ganharam o mesmo teto previo, com
   folga para o tamanho legitimo delas.
5. **Resultado de acao em lista fechada.** Clicar, digitar,
   enviar e rolar nao devolvem mais o JSON do JS como veio:
   `Logic.sanearResultadoAcao` mantem so ok, erro/erro_tipo
   tetados (erro_tipo so no formato conhecido), truncado e o
   detalhe conhecido da acao (clicou/campo/via/y tetado).
   Campos internos dos resolvedores (erro, candidatos, href,
   destino, tipo) tambem ganharam teto.
6. **Vazamentos e tetos.** Agendador de fechamento e executor de
   recusas do servidor nascem no `iniciar()` e desligam no
   `parar()` (e na morte inesperada), recriados na sessao
   seguinte; tarefa ja agendada/enfileirada ainda termina.
   Mapas de eventos da pagina (ultima emissao e pendentes) tem
   teto de 256 chaves com despejo do mais antigo/expirado, e o
   contador agregado tem teto. DNS do Rust: semaforo de 4
   resolucoes em voo (a thread bloqueada no resolvedor alem do
   timeout de espera nao acumula thread a cada tentativa; sem
   vaga, recusa sem criar thread) e cache poda o expirado antes
   de limpar tudo. Limite declarado: as 4 threads travadas so
   liberam vaga quando o resolvedor do sistema voltar; ate la o
   modo 1 recusa host novo em vez de criar thread. Comentario da
   vaga do watchdog corrigido: ele libera o cliente com o 504,
   a vaga so libera quando a thread do atender retorna.
7. **Recusas registradas com toast tetado; dialogo que nao
   vaza.** `onShowFileChooser` e `onCreateWindow` (sem gesto,
   aba atras, limite de abas) registram a recusa agregada por
   host e avisam com o teto de toast, so na aba visivel.
   `mostrarDialogo`: se `show()` lanca, o dialogo sai de
   `dialogosAbertos` em vez de vazar e travar o tocar com
   `dialogo_aberto` eterno. README qualifica o "nada orfao":
   efeito ja submetido (JS entregue ao motor, navegacao entregue
   ao WebView, DOWN ja descido, download enfileirado) pode
   concluir; o que nao acontece e efeito novo comecar depois da
   falha/sessao fechada/aba trocada.

### Provas desta rodada

- Kotlin: 111 testes (101 anteriores + 10 novos em
  TerceiraCorrecao033Test: geracao de navegacao cancelando a
  segurada, invalidacao por limpar/fechar, rechecagem do caminho
  de cache, recusa por aba trocada, aba ainda vale, saneamento
  de resultado de acao com campo desconhecido/gigante, teto do
  mapa de eventos; o teste oco que so conferia a faixa da
  constante do teto JS virou prova da logica de recusa pelo
  tamanho), todos passando em JUnit standalone.
- Rust: 16/16 (`cargo test --locked`, +1 da vaga de DNS com
  teto e devolucao), nucleo recompilado para arm64 com
  cargo-ndk e `.so` atualizado em `app/src/main/jniLibs`.
- Harness de ciclo de vida do ControlServer (servidor real, sem
  cliente TCP): 7/7 — iniciar, parar desliga, pools sem thread
  vazada apos o parar, reiniciar recria os pools, parar de novo
  desliga de novo, iniciar duplicado mantem. O harness completo
  de integracao das rodadas anteriores nao rodou nesta rodada: o
  ambiente bloqueou a conexao TCP de cliente Java em loopback
  (politica other_tcp), entao status/fila cheia/watchdog nao
  foram reprovados aqui — os caminhos nao mudaram nesta rodada,
  so o ciclo de vida dos pools, provado acima.
- Compilacao contra android.jar API 36 (aapt2 com
  minSdk 26/targetSdk 36 no manifesto do APK local, igual ao
  Gradle + kotlinc + d8 + zipalign + apksigner, mesma chave
  fixa, versao 0.3.3/versionCode 12, unica permissao INTERNET,
  nao-depuravel) e APK 0.3.3 recompilado:
  `navegador-ginga-0.3.3.apk`, 4.889.359 bytes, SHA-256
  `03aeed6d15d7cbfed81c8cae1104102ac4c3156b0ea593b2f033c17f461aed15`
  (o mesmo em `navegador-ginga.apk` e no `SHA256SUMS.txt`
  entregues). Navegacao segurada, troca de aba no meio do
  comando, checkVisibility, toast de upload/janela e dialogo no
  aparelho so o S22 prova; nada foi instalado nem houve push
  nesta rodada, e nenhum acesso ao celular/tailnet foi feito.

## Quarta correcao pos-re-auditoria 0.3.3 (29/12/2026)

Re-auditoria sobre a terceira correcao: a navegacao segurada por
DNS ja era cancelada por navegacao nova que o app enxerga, mas
voltar/avancar/recarregar manuais e tentativa bloqueada ainda
deixavam a segurada carregar depois. Todos os itens aplicados
localmente, sem push, sem instalar no aparelho e sem acesso ao
celular/tailnet, mesma versao 0.3.3/versionCode 12 e mesma
chave. ic_recarregar nao foi redesenhado nem tocado.

1. **Voltar/avancar/recarregar manuais cancelam a segurada.**
   Barra, voltar do sistema/preditivo (API 33+ e onBackPressed
   26-32) e recarregar do menu chamavam
   goBack/goForward/reload direto, sem incrementar a geracao da
   aba: segurada esperando DNS carregava depois por cima da
   pagina para a qual o Sandro voltou/avancou/recarregou.
   Agora os tres caminhos passam por helpers manuais que
   incrementam `geracaoNavegacao` da aba ativa sincronamente,
   na UI thread e antes de goBack/goForward/reload (sem
   historico na direcao pedida nao ha navegacao e nao
   incrementa). O comando remoto ja incrementava dentro do
   runnable, antes da acao. Limite declarado no codigo e no
   README: submit POST e history.back()/navegacao SPA da
   propria pagina nao passam por shouldOverrideUrlLoading nem
   sao expostos pela API do WebView, entao nao incrementam a
   geracao e uma segurada anterior ainda pode carregar depois
   dessas navegacoes — o "cancelada por qualquer navegacao
   nova" do README virou "por navegacao nova que o app
   enxerga".
2. **Tentativa bloqueada antes de carregar invalida a
   segurada.** Endereco digitado bloqueado, comando `abrir`
   bloqueado (URL fora do permitido ou DNS interno) e link
   externo bloqueado (inclusive limite de abas e texto
   compartilhado sem link) retornavam antes de
   carregarComDnsValidado sem invalidar nada: a segurada antiga
   carregava depois, como se a intencao de ir para outro lugar
   nao tivesse existido. Agora invalidam a segurada da aba
   ativa; `ler_rapido` bloqueado (na escalada e na leitura)
   invalida a rapida. Comando cuja sessao morreu durante a
   checagem de DNS nao cancela segurada manual do Sandro.
3. **desligarPools inteiro sob a trava do servidor.** Conferir
   `rodando` fora de `travaServidor` era corrida: parar()/morte
   inesperada via rodando falso, iniciar() abria sessao nova e
   criava pools novos, e o desligar atrasado desligava/anulava
   os pools da sessao nova. O corpo inteiro (conferencia,
   shutdown e anulacao) roda agora sincronizado na mesma trava
   do iniciar()/parar().
4. **Descarga de eventos agregados com um agendamento e
   onDestroy sem callback orfao.** registrarPagina agendava a
   descarga com pendentes 1 e 2 (teto antigo `> 2`): dois
   runnables por chave/janela. Agora agenda so no primeiro
   suprimido (`pendentes == 1`, logica pura
   `Logic.deveAgendarDescargaEventos`). onDestroy limpa todos
   os callbacks do relogio (`removeCallbacksAndMessages`):
   tique da sessao, descarga de eventos, restaurar midia,
   dialogo atrasado e atualizar voltar nao rodam nem seguram a
   activity depois do destroy.
5. **Extras frageis citados.** onTrimMemory invalida a geracao
   rapida antes de destruir o WebView do modo 2, e
   carregarComDnsValidado captura a view na decisao (rapida e
   da aba) e so carrega nela, rechecando que continua sendo a
   view vigente: segurada nao carrega num WebView recriado
   depois (pressao de memoria ou processo de renderizacao
   morto). Limite do visivel() declarado no codigo e no
   README: clip-path/clip de ancestral e transform que
   desloca/encolhe visualmente sem zerar o retangulo nao sao
   conferidos (nem pelo checkVisibility); elemento
   cortado/deslocado pode contar como visivel na leitura, e o
   na_tela so pega deslocamento para fora da tela.

### Provas desta rodada

- Kotlin: 117 testes (111 anteriores + 6 novos em
  QuartaCorrecao033Test: manual cancela a segurada e a proxima
  vale, tentativa bloqueada invalida o alvo sem tocar no outro,
  descarga agenda so no primeiro suprimido, trim invalida a
  rapida sem tocar na aba), todos passando em JUnit standalone.
  Uma execucao da suite teve 1 falha no teste de tempo do HTML
  hostil (atributo gigante, teto de 8 s) sob carga da maquina;
  isolado e na reexecucao da suite inteira passou (117/117) —
  flake de tempo, fora do escopo desta rodada.
- Rust: 16/16 (`cargo test --locked`), sem mudanca no nucleo.
- Harness de ciclo de vida do ControlServer (servidor real, sem
  cliente TCP): 7/7 — iniciar, parar desliga, pools sem thread
  vazada, estresse de parar/iniciar concorrentes (4 threads,
  3 s) sem desligar os pools da sessao nova nem vazar thread,
  reiniciar apos o estresse, iniciar duplicado mantem, parar
  final limpo. Cliente TCP em loopback continua bloqueado pelo
  ambiente (politica other_tcp das rodadas anteriores), entao
  status/fila/watchdog nao foram reprovados aqui; os caminhos
  nao mudaram, so o desligarPools, provado acima.
- Compilacao contra android.jar API 36 (aapt2 com
  minSdk 26/targetSdk 36 no manifesto do APK local, igual ao
  Gradle + kotlinc + d8 + zipalign + apksigner, mesma chave
  fixa, versao 0.3.3/versionCode 12, unica permissao INTERNET,
  nao-depuravel) e APK 0.3.3 recompilado:
  `navegador-ginga-0.3.3.apk`, 4.909.911 bytes, SHA-256
  `7e3055801b70c15d2531f07acf6b55bcb80cb70cc6b0c636c47ff2420e2508ad`
  (o mesmo em `navegador-ginga.apk` e no `SHA256SUMS.txt`
  entregues). Voltar manual com segurada
  pendente, pressao de memoria e destroy no aparelho so o S22
  prova; nada foi instalado nem houve push nesta rodada, e
  nenhum acesso ao celular/tailnet foi feito.

## Rodada 0.3.4 — percepcao de velocidade (29/12/2026)

Incremento das 9 regras de percepcao de velocidade do reel,
aplicadas so onde cabem (detalhe regra a regra no README):
Postel na barra de endereco, etapas reais nas ferramentas e no
carregamento, validacao na hora em sessao/seletor, cascata do
menu, esqueleto de pagina nova, interface otimista onde e
reversivel, reacao ao toque em todo botao, padrao pre-marcado
(ultima duracao ja existia; ultimo seletor/formato entraram) e
espera com host/percentual real do WebView, decorrido e Parar.
Sem percentual inventado, sem ETA inventado, interruptor de
toques nao vira padrao ligado.

Auditoria integral como portao de saida, com auditor
independente somente-leitura e cascata ate limpar as medias:

1. Primeira rodada: 1 alta (esqueleto/chip/banner com toque
   atravessando para pagina invisivel, inclusive confirmacao
   sensivel sobre esqueleto), 11 medias (Parar nao limpava
   aba.carregando, voltar SPA prendia chip, animadores sem
   cancelar no destroy, banner orfao, Postel transformando
   busca em URL, fragmento SPA perdido com esquema, feedback
   otimista mentindo ao bloquear, item de menu invisivel
   tocavel, validacao sem segurar dialogo, chip a 100% e
   percentual resetado, seletor padrao sensivel salvo antes de
   funcionar) e baixas. Todas corrigidas na rodada.
2. Segunda rodada: medias restantes na trava de ferramenta na
   fase do evaluate (watchdog com geracao), tique de 4 s contra
   DNS legitimo (so etapas voltar/avancar/recarregar morrem),
   confirmacao sobre esqueleto surgido no meio (esconder no
   instante do dialogo), bloquear link apagando chip de carga
   em curso (restaura com percentual da aba) e percentual
   velho da aba (reset em onPageStarted/Parar). Corrigidas.
3. Terceira rodada: watchdog cobria a fase do executor e o
   finally de uma ferramenta invalidava a seguinte, vazando a
   trava. Token por ferramenta: entrar no executor desarma o
   watchdog de leitura e so o dono solta trava/banner.
   Corrigida, com as baixas da rodada.

Seguranca conferida nas rodadas: controle desligado por
padrao, interruptor de toques por sessao sem persistir,
ferramentas manuais inalcançaveis remotamente (overlays nao
sao comando nem alcancaveis pelo toque remoto, que despacha
so no WebView), confirmacoes sensiveis mantidas, Postel sem
furar SSRF/DNS/userinfo e sem correcao no comando remoto
(postel=false), icone de recarregar com geometria aprovada
intacta (so gira). Sensacao de velocidade na mao, chip com
host longo e TalkBack so o S22 prova.

## Rodada 0.3.5 — arrastar, delegacao, servico da sessao (29/12/2026)

Episodio e pedido: no resgate Epic de 29/12/2026 o Ginga chegou
ao modal R$ 0,00, mas o botao "Adicionar" estava abaixo da area
visivel dentro da janela incorporada e precisava rolar dentro
dela — tocar nao arrasta e o `rolar` (JS) rola a pagina
principal, nao a janela; o Sandro resgatou ele mesmo. Ele
reclamou tambem dos pedidos de permissao/confirmacao e de ter
que manter o app aberto na tela, e quer automacao proxima da
extensao do Chrome. Incremento local, sem push/CI/instalacao
nesta rodada; auditoria completa pendente (secao preparada no
fim).

O que entrou:

1. Comando `arrastar` (x1/y1 -> x2/y2, 0 a 1000 relativos a
   area visivel do WebView da aba ativa, `duracao_ms` 100 a
   2000, padrao 350): DOWN/MOVE interpolado (passo ~16 ms,
   teto 125)/UP despachado so no WebView, mesmo regime do
   tocar (interruptor ligado executa, desligado confirma na
   tela com descricao e marcador que acompanha o gesto).
   Recusas JSON proprias: `coordenada_invalida` (fora de
   0..1000 ou inicio igual ao fim), `duracao_invalida`,
   `sessao_encerrada`, `dialogo_aberto`, `activity_pausada`,
   `tela_cheia`, `teclado_aberto` (inicio ou fim sob o
   teclado), `aba_trocou`, `prazo_esgotado` (gesto inteiro +
   margem tem que caber no prazo util), `arrastar_cancelado`
   (base caiu no meio: sobe ACTION_CANCEL, nao UP). Registro
   com coordenadas, duracao, host e desfecho. Logica pura em
   Logic (decidirArrastar/passosArrastar/arrastarCabeNoPrazo),
   reaproveitando coordenada/pixel/recusa/autorizacao do tocar.
2. Menos confirmacao: com o interruptor da sessao ligado,
   clique sensivel por nome/id dentro da pagina (Obter,
   Adicionar, Aceito — "adicionar"/"aceito" entraram na lista
   sensivel, nao estavam) nao pede confirmacao individual; a
   autorizacao e sessao + interruptor. Continuam confirmando
   sempre: enviar formulario (inclui clicar em submit e em
   input de imagem, que tambem envia — o resolver JS passou a
   tratar `image` como submit), download e digitacao sensivel;
   permissao de site (camera/mic/localizacao) continua negada
   direto. Decisao pura testavel
   (Logic.cliquePrecisaConfirmacao), rechecagem do interruptor
   antes de submeter o clique liberado, registro especifico do
   clique sensivel delegado. Texto do interruptor na UI e no
   README refeito com o escopo novo.
3. Servico em primeiro plano enquanto a sessao esta aberta
   (SessaoService.kt): notificacao "Controle do Ginga ativo"
   com contagem regressiva do sistema (ou "ate voce desligar")
   e acao Encerrar sessao (callback para a MainActivity, dona
   da sessao); start ao abrir e ao trocar/estender o tempo,
   stop ao fechar/vencer/destruir. START_NOT_STICKY: processo
   morto nao ressuscita sessao, e o servico nao segura alem do
   prazo (quem fecha e o tique da sessao). Tipo `specialUse`
   + `FOREGROUND_SERVICE_SPECIAL_USE` + property de subtipo:
   o caso nao e tipo padrao e `dataSync` tem teto de 6 h/dia
   no Android 15 (targetSdk 36), incompativel com sessao
   longa/"ate desligar". `POST_NOTIFICATIONS` declarada mas
   nunca pedida em runtime: no Android 13+ sem ela o servico
   roda e o aviso fica so em "Apps ativos", nao na gaveta
   (comportamento documentado do Android); ativar nas
   configuracoes mostra na gaveta com Encerrar. Sem wake
   lock: tela desligada pode dormir a CPU (Doze) e pausar
   renderizacao, declarado. Com a sessao aberta o onPause nao
   pausa mais a pagina da aba ativa (automacao em segundo
   plano); fechar a sessao com o app fora da tela pausa de
   volta. Toque/arrastar continuam recusando fora da tela;
   clique por nome/id segue o regime do interruptor tambem em
   segundo plano — mudanca de superficie declarada no README.
4. Diagnostico: checklist no menu (secao Controle) so com o
   que da para saber localmente — sessao e tempo, delegacao,
   endereco 100.x da interface do Tailscale presente ou nao
   (enumeracao de interfaces; nenhum 100.x = "parece
   desligado"; falha ao enumerar = "nao deu para saber", sem
   afirmar), servico ativo, notificacao visivel. Status
   remoto ganha `servico_ativo`, `ip_tailnet_presente`
   (booleano, cache de 10 s; a lista de enderecos nao sai do
   aparelho) e `delegacao_sem_confirmacao` (campo antigo
   mantido, mesmo valor). Logica pura do checklist e do IP em
   Logic, testada.
5. README: guia curto (Tailscale sempre ligado/always-on, DNS
   privado que ja derrubou a internet dele, sessao longa,
   interruptor ligado = delegado anda sozinho), limites
   honestos vs extensao do Chrome e lista de comandos com
   `arrastar`. Versao 0.3.5, versionCode 14. Icone aprovado
   intacto.

Provas desta rodada: suite Kotlin completa pelo metodo do
projeto (kotlinc + JUnit local) 145/145 (127 anteriores + 18
novos em Incremento035Test: arrastar validacao/regime/
interpolacao sem sair da pagina/prazo, clique sensivel com e
sem interruptor e submit sempre confirmando, IP 100.x e
checklist). App compilado contra android.jar API 36
(aapt2 + kotlinc, COMPILE_OK; warnings so os deprecados ja
conhecidos) e APK local montado pelo metodo do projeto
(aapt2 + d8 + zipalign + apksigner, mesma chave fixa):
0.3.5/versionCode 14 conferido no badging,
foregroundServiceType specialUse (0x40000000) e property no
manifesto do APK, permissoes INTERNET + FOREGROUND_SERVICE +
FOREGROUND_SERVICE_SPECIAL_USE + POST_NOTIFICATIONS. Rust nao
tocado, nao rodado. Nao provado (so o S22 prova): arrastar
rolando dentro da janela real da Epic, servico/notificacao/
Encerrar no aparelho (inclusive sem POST_NOTIFICATIONS),
clique delegado com o app em segundo plano, checklist com o
Tailscale real, lint do Gradle/CI (nao rodado nesta rodada).

### Auditoria completa da 0.3.5 — achados e correcao

Secao preparada para a auditoria integral (portao de saida do
incremento). Riscos e pontos para o auditor conferir, sem
pre-julgar:

- Servico: startForegroundService a partir de todos os
  caminhos que chamam iniciarServicoSessao (abrir/trocar/
  estender sao da tela; confirmar que nenhum caminho em
  segundo plano chama), prazo de startForeground se o
  startForeground lancar, Encerrar da notificacao com activity
  destruida/recriada, callback estatico segurando a activity,
  notificacao com icone vetorial como small icon, cronometro
  invertido com prazo trocado/estendido, servico orfao se a
  sessao vencer com o processo suspenso, lint de FGS no CI
  (tipo/permissao/property).
- Delegacao: clique sensivel em segundo plano com a pagina nao
  pausada (superficie nova), confirmacoes que esperam em
  segundo plano (submit/download/campo sensivel) e o desfecho
  JSON delas, download disparado por clique delegado
  confirmando no listener, elemento com texto de ferramenta
  manual clicado com delegacao ligada (registro basta?),
  submit disfarcado alem de submit/image (button sem type,
  formaction, Enter em campo), rotulos novos
  adicionar/aceito nao quebrando fluxo sem delegacao.
- Arrastar: gesto sintetico em iframe cross-origin real,
  passos postados sobrevivendo a troca de aba/dialogo no meio
  (CANCEL unico, marcador, toqueRemotoEmAndamento sempre
  resetado), latch com duracao maxima + fila de comandos,
  marcador acompanhando sem vazar view, arrastar com teclado/
  tela cheia/dialogo de confirmacao de outro comando.
- Diagnostico/status: enumeracao de interfaces vazando algo
  alem do booleano, cache do IP mascarando Tailscale que caiu,
  checklist afirmando alem do detectavel, custo do status.
- Manifesto/permissoes: POST_NOTIFICATIONS declarada sem
  pedido runtime (prompt automatico em alguma versao?),
  FOREGROUND_SERVICE_SPECIAL_USE em API < 34, instalacao por
  cima da 0.3.4 com permissoes novas.

### Correcao dos achados da auditoria da 0.3.5 (29/12/2026)

Medias, todas corrigidas:

- M1 Mutacao entre resolver e clicar/digitar: retrato
  completo do elemento/campo (Logic.RetratoClique/
  RetratoCampo — todos os campos da classificacao e do
  destino) recalculado pelo JS no mesmo instante da acao,
  igualdade exata fail-closed; qualquer mudanca aborta sem
  executar, inclusive no caminho delegado (interruptor nao
  libera submit mutado: nem clica; a proxima tentativa
  classifica o elemento novo e submit confirma sempre).
  Helpers JS retratoClique/retratoCampo compartilhados entre
  resolucao e confirmacao, tetos de truncamento iguais nos
  dois lados.
- M2 CPU dormindo: alarme inexacto setAndAllowWhileIdle
  (ELAPSED_REALTIME_WAKEUP, sem permissao nova, sem exact
  alarm, sem wake lock) para o vencimento, via
  VencimentoReceiver (exported=false); agendado ao abrir,
  reagendado ao estender/trocar, cancelado ao fechar/
  destruir; sem prazo, sem alarme. Primeiro sinal de acordar
  (onResume) tambem fecha sessao vencida. Residual honesto:
  alarme inexacto pode atrasar minutos em Doze profundo —
  servico/notificacao podem passar um pouco do prazo;
  comando ja recusa por prazo vencido antes do fechamento
  formal.
- M3 Pagina viva em segundo plano declarada onde ele
  consente: frase no texto do interruptor (dialogo de tempo
  e menu) e no README — com a sessao aberta a pagina segue
  executando (JS/timers/rede, audio pode continuar, bateria/
  dados) mesmo minimizado; fechar/vencer pausa de novo.
  Pausar midia ao sair nao entrou: nao e testavel aqui e
  poderia quebrar fluxo delegado/video legitimo; ficou o
  texto honesto.
- M4 Arrastar minimo: distancia minima real de 24 unidades
  normalizadas (magnitude); dx=1 em 2000 ms recusa como
  coordenada_invalida, rolagem curta legitima (dy=30)
  continua possivel. Mensagem de erro diz o minimo.

Baixas, todas corrigidas:

- B1 Userinfo com esquema: na barra vira busca (como sem
  esquema), em comando remoto (postel=false) bloqueia
  (vazio) sem vazar texto ao buscador; @ em caminho/query
  nao e userinfo e segue normal. Textos e testes ajustados.
- B2 Checklist/status: estado da notificacao distingue
  permissao, canal bloqueado (importancia NONE) e
  desconhecido; texto condicionado ao servico ativo (sem
  afirmar visivel/"o servico roda" sem servico). Status:
  falha de enumeracao de interfaces nao e cacheada como
  false — ip_tailnet_presente null +
  ip_tailnet_conhecido=false, proxima chamada tenta de novo.
- B3 Gesto e esqueleto: tocar/arrastar delegado recusa com
  erro_tipo esqueleto_visivel enquanto o esqueleto cobre a
  pagina; no despacho e a cada passo/antes do UP barra
  qualquer gesto. Caminho confirmado nao e barrado na
  entrada (a confirmacao esconde o esqueleto antes de
  perguntar, revelando a pagina).
- B4 README: confirmacao tem o prazo do comando, nao
  "espera voce voltar"; sem resposta dentro do prazo nada
  executa (voltar dentro do prazo ainda permite responder).

Provas desta correcao: suite completa pelo metodo do projeto
156/156 (145 anteriores + 11 novos em
Correcao035AuditoriaTest: retrato mutado button->submit/
aria/href/identidade/destino e campo virando sensivel,
alarme so com prazo, distancia minima e rolagem curta,
userinfo barra/comando, checklist canal/texto condicionado,
esqueleto_visivel). JS_COMUM extraido e rodado no Node com
elementos falsos: retrato muda em mutacao submit+formaction,
aria-label e autocomplete. APK local pelo metodo do projeto
(aapt2 + kotlinc COMPILE_OK, so warnings deprecados ja
conhecidos; d8 + zipalign + apksigner, mesma chave):
0.3.5/versionCode 14, receiver de vencimento exported=false
no manifesto do APK, permissoes inalteradas (nenhuma nova).
Icone intacto, sem push/CI/instalacao nesta rodada. Nao
provado (so o S22 prova): alarme acordando em Doze real e
atraso dele, gesto recusado sob esqueleto real, clique
delegado com pagina mutando de verdade, canal bloqueado no
aparelho, checklist/status com Tailscale real.


## 0.4.0 — hospedeiro de extensoes, incremento 1 (2026-12-29)

Projeto novo autorizado pelo Sandro: navegador exclusivo
para o Ginga hospedar a extensao oficial do Muse, sem
intermediarios; alvo unico ela funcionando 100%, nao
compatibilidade generica. Rotas pesquisadas e decisao em
docs/EXTENSAO-MUSE.md (hospedeiro MV3 sobre WebView escolhido;
GeckoView reprovado para o alvo; fork Chromium inviavel por
build/manutenção). Permissoes publicas da extensao-alvo
consultadas em espelhos publicos da loja, sem baixar pacote.

Primeira auditoria independente reprovou com 10 altas:
storage inalcançavel por nome do fio, token vazando para a
pagina, SSRF novo em tabs/DNR/fundo, storage.json servivel,
desligar sem revogar, depuracao persistente, contexto morto,
CDP fragil, reinjecao quebrando, identidade/i18n/module/
popup. Correcoes aplicadas na mesma rodada; re-auditoria achou
residuais (reinjeccao, portas, eventos, sucessos fingidos) e a
terceira achou regressao do timeout CDP + 4 medias alegadas;
todas corrigidas, residuais declarados em
docs/EXTENSAO-MUSE.md.
Provas: suite Kotlin 223/223, ponte.js em Node com hospedeiro
simulado, compilacao API 36, APK local com assets. So o S22
prova: fundo vivo, injecao real, painel, CDP de verdade e,
principalmente, se a Meta aceita este ambiente no login da
extensao oficial (incremento 2).


## 0.5.0 — hospedeiro de extensoes, incremento 2 (2026-12-29)

Instalador de pacote oficial (SAF, CRX3 com assinatura
verificada, ZIP seguro, consentimento pt-BR, instalacao
atomica com rollback, atualizacao preservando dados,
desinstalar), painel de login em tela cheia (link externo e
popup em aba, cookies persistentes) com tela de diagnostico
sem segredo, e AndroidX WebKit 1.18.0 (estavel atual; APIs
de mundo isolado estaveis nela, feature-check com fallback
document_start e injecao antiga). Correcoes do incremento 1:
proxy por metodo (sem TypeError), DNR dinamico persistente,
painel fecha ao desligar.

Auditoria integral do proprio diff, em cascata. Achados
corrigidos na mesma rodada: CRX curto derrubava com indice
fora do limite; etiqueta protobuf gigante truncava para
campo conhecido; duplicado local de ZIP passava; Bearer
sobrevivia a limpeza de segredo (ordem das regras); registro
de content script postado entrava depois de desligar
(geracao anti-corrida); popup/link de login abria atras do
painel em tela cheia; DNR lido sem copia sincronizada;
diagnostico escrevia em rajada; interface GingaExt presente
sem extensao ligada; painel aberto na atualizacao ficava com
token revogado; seletor SAF com filtro de MIME escondia
.crx; botoes da tela de extensoes cortavam no celular;
leitura de arquivo/catalogo repetida a cada aba (cache com
teto, limpo em atualizar/desinstalar); callback de
instalacao apos Activity morta. Re-auditoria limpa nos
pontos acima; residuais declarados em docs/EXTENSAO-MUSE.md
(ZIP64 recusado, verified_contents nao conferido, POST do
painel, frameId sempre 0, mundo isolado depende do WebView).

Provas: suite Kotlin 264/264 (223 + 41 novos do instalador),
ponte.js em Node 31/31, compilacao API 36 com AndroidX no
classpath local, APK local 0.5.0/versionCode 16, permissoes
inalteradas (nenhuma nova), mesma chave de assinatura,
SHA-256 ea9a5993d52c6c4a7066d7c062ba83dc2fb3c09f09cfb1674
706baa60aea7f12. Sem push/CI/instalacao nesta rodada
(coordenador faz no fim). So o S22/a conta dele prova:
mundo isolado no WebView dele, pacote oficial real, login
no painel e se a Meta aceita este ambiente.


## 0.6.0 — hospedeiro de extensoes, incremento 3 (2026-12-29)

CDP confiavel (marcador temporario de titulo para aba certa
mesmo com URL/titulo repetidos, sessao com dono, targetId,
params validados/normalizados, prazo por metodo, tetos de
pendentes/eventos, reconexao com replay de enable, detach
com motivo, depuracao com confirmacao e auto-desligar apos
30 min sem sessao) e comportamento tipo PC (mouse
hover/tooltip/clique direito com menu da pagina e
contextMenus.onClicked de verdade, clique do meio,
voltar/avancar, roda; teclado fisico Ctrl+T/W/L/R,
Ctrl+Shift+T, Ctrl+Tab, Ctrl+1..9, zoom, Alt+setas, F5,
Esc; tabs.move/reload/goBack/goForward, onMoved/
onHighlighted, tabGroups.onRemoved/onMoved, windows
basico, webNavigation SPA/fragmento/erro,
runtime.onSuspend).

Auditoria integral do proprio diff, em cascata. Achados
corrigidos na mesma rodada: Ctrl+Shift+T inalcancavel
(ordem do atalho); hash de AbaInfo mutavel perdendo o
"de" do tabs.onMoved; sessao CDP sem dono (outra extensao
usava/desanexava, desligar uma extensao fechava as sessoes
de todas, desinstalar/atualizar nao fechava a dela);
targetId alcancando pagina de extensao/fundo alheio;
fallback URL+titulo casando pagina de extensao; titulo-
marcador vazando para tabs.onUpdated/titulo da aba; toque
longo em texto quebraria a selecao nativa (menu so em
link/imagem, page via clique direito ou menu da pagina);
repeat de tecla abrindo/fechando aba em rajada; tooltip/
selecao sem decodificar unicode do JS; reconexao com
replay falhando em silencio, executor morto lancando na
thread de leitura, socket zumbi apos fechar durante a
reconexao; contextMenus.create com id duplicado
substituindo em silencio (agora erra como o Chrome);
windows.create sem teto de URLs; tabGroups.onCreated
disparando ao entrar em grupo existente. Re-auditoria
limpa nos pontos acima; residuais declarados em
docs/EXTENSAO-MUSE.md (onDetached/onAttached/onReplaced
nao disparam, onCommitted aproximado, marcador em aba
atras pausada pode nao confirmar, sinal da roda e CDP real
so o aparelho prova, socket CDP ligado expoe paginas
logadas a outros apps — mitigado com confirmacao,
auto-desligar e nao persistir, nao eliminado).

Provas: suite Kotlin 318/318 (264 + 54 novos), ponte.js em
Node 47/47, compilacao API 36, APK local
0.6.0/versionCode 17, permissoes inalteradas (nenhuma
nova), mesma chave de assinatura, nao depuravel,
SHA-256 0e1bf64fa8ffabc2377396dbe9022dfff11dfd66371e14339
77561eb3035f591. Sem push/CI/instalacao nesta rodada
(coordenador faz no fim). Roteiro de teste:
docs/TESTE-S22-0.6.0.md. So o S22/a conta dele prova: CDP
real (Input/screenshot/Emulation), mouse/teclado fisicos,
menu com a extensao oficial logada e se a Meta aceita
este ambiente.


## 0.7.0 — hospedeiro de extensoes, incremento 4 (2026-12-29)

Ciclo de vida e bateria: servico em primeiro plano proprio
da extensao (ExtensaoService, separado do da sessao de
controle, specialUse justificado, START_NOT_STICKY,
stopWithTask, notificacao pt-BR com Parar), alarme
inexacto do Android para chrome.alarms em Doze, polling de
manutencao adaptativo, fundo ocioso que dorme/acorda por
evento com fila sem duplicar, porta longa e sessao de
depuracao segurando vivo, teto de vida 12 h com reinicio
limpo, watchdog de carga e renderer morto, portoes de
captura fora da tela, recuperacao ao reabrir sem depuracao
nem sessao CDP ressuscitando, modelo de bateria e
contadores no diagnostico. Decisoes puras em CicloVida.kt.

Auditoria integral do proprio diff, em cascata, com foco na
superficie sensivel (servico em primeiro plano).
Achados corrigidos na mesma rodada: servico tentaria subir
no iniciar antes do onResume e registraria falha falsa
(activity nasce visivel); re-sobe a cada onResume mesmo com
a mesma notificacao (guard por nomes + servico ativo);
instalar/atualizar/runtime.reload ressuscitariam o fundo
parado na notificacao (guard central no ligarFundo: parado
ou encerrando nao liga); evento/mensagem/porta durante o
fundo LIGANDO caiam no vazio (fila tambem durante ligando,
entrega apos a carga); sidePanel.open com a tela desligada
respondia ok sem abrir (pendente unico, abre ao voltar);
fundo 1x1 visivel clicavel no canto (nao clicavel, sem
foco, fora da acessibilidade); fundo preso em LIGANDO
seguraria a fila para sempre (watchdog de 2 min reinicia);
renderer do fundo morto deixava estado VIVO falso
(onRenderProcessGone religa limpo, painel so registra);
alarme periodico reagendado nao persistia (morte do
processo reentregaria o vencimento); reabrir apos Parar so
religava fundo com service_worker (religa qualquer fundo
ligado, servico continua so para quem precisa).
Conferido sem achado: nenhuma permissao nova no manifesto
(so componentes novos exported=false), POST_NOTIFICATIONS
continua sem pedido em runtime, ferramentas manuais e
sessao de controle inalcancaveis pelo servico/receiver
novos (callbacks so encerram fundo/entregam alarme),
depuracao nao religa ao reabrir nem sessao CDP ressuscita
(plano de recuperacao testado), Parar para de verdade
(fundos+servico+alarme do Android) e processo morto nao
ressuscita (START_NOT_STICKY, sem receptor de boot),
sem busy-loop (piso de manutencao testado) e sem wake
lock. Re-auditoria limpa nos pontos acima; residuais
declarados em docs/EXTENSAO-MUSE.md (sono de 30 min por
nao enxergarmos o WebSocket, alarme inexacto atrasa em
Doze e nao acorda processo morto, timers escondidos podem
estrangular, sem acordar por volta da rede).

Provas: suite Kotlin 374/374 (318 + 56 novos), ponte.js em
Node 54/54 (47 + 7 novos), compilacao API 36, APK local
0.7.0/versionCode 18, permissoes inalteradas (nenhuma
nova), mesma chave de assinatura, nao depuravel. Sem
push/CI/instalacao nesta rodada (coordenador faz no fim).
Roteiro de teste: docs/TESTE-S22-0.7.0.md. So o S22/tempo
real prova: servico/Doze/bateria/morte de processo no
aparelho dele e o WebSocket da oficial vivo minimizado.

## 0.8.0 — hospedeiro de extensoes, incremento 5 final (2026-12-29)

Auditoria de seguranca completa de toda a superficie de
extensoes + navegador (instalador com pacote hostil,
hospedeiro/origem falsa/token/mundo isolado/fallback/
ponte, CDP ligado, servico em primeiro plano,
painel/popup/opcoes, DNR, storage particionado,
diagnostico sem segredo, SSRF/DNS em navegacao manual,
extensao, painel, redirect DNR e CDP, ferramentas
manuais/scraping inalcancaveis remotamente e pela
extensao, sessao de controle separada da extensao,
permissoes do manifesto Android, backup/exportacao,
logs/registro sem segredo), com correcoes na mesma rodada
e re-auditoria em cascata. Regressao a cada versao da
extensao e documentacao de uso entregues junto
(docs/REGRESSAO-EXTENSAO.md, docs/USO-EXTENSAO-MUSE.md,
docs/TESTE-S22-FINAL.md).

### Alta/media-alta (corrigidos)

- Pagina de extensao em aba comum ganhava contexto
  privilegiado: qualquer .html da origem falsa era servido
  e, sem token registrado, o hospedeiro criava contexto
  PAINEL com token+ponte para aquela WebView. ID oficial e
  conhecivel; navegar a aba para a origem falsa executava
  a pagina com APIs de painel. Correcao: so https/porta
  padrao/sem userinfo; aba comum so recebe
  web_accessible_resources declarados (matches lidos do
  manifesto) e sem injecao de token (pagina inerte);
  __ginga/* bloqueado exceto ponte.js; aba aberta pela
  propria extensao (tabs.create/tabs.update/windows.create
  para a pagina dela) registra o contexto na WebView antes
  de carregar. criarAbaReal nao usa mais contains() no
  host (https://127.0.0.1/.extensao.ginga.local/ passava
  pelo portao) e navegarAbaReal aceita a origem falsa
  legitima (tabs.update para a propria pagina estava
  quebrado em silencio).
- Consentimento nao listava sites de content_scripts:
  pacote com content script <all_urls> e sem
  host_permissions mostrava "Nenhum site". Agora lista
  "injeta codigo em" por match, com o mesmo aviso de
  TODOS os sites, e o que muda em relacao a instalada.
- limparSegredos vazava formatos comuns: JSON citado
  ("access_token": "x"), Authorization Basic (removia so
  a palavra), Cookie depois do primeiro par, userinfo em
  URL e token em caminho longo. Reescrita com testes.
- Content script alcancava runtime.connectNative pelo
  prefixo "runtime.connect". Conjunto de APIs de conteudo
  agora e exato.
- Portas colidiam entre extensoes/contextos (mapa global
  por id escolhido no JS, sobrescrita e entrega para quem
  nao era extremo). Chave interna isolada por extensao e
  so extremo da mesma extensao posta/desconecta.
- Debugger/scripting/CSS/captura/content script podiam
  atingir pagina de extensao (host <all_urls> casa a
  origem falsa). Bloqueado por helper puro de URL de
  pagina de extensao em attach por aba/targetId (alvo so
  page comum), validarExecucaoScript (tambem so
  http/https), insertCSS/removeCSS, captureVisibleTab,
  injecao e bootstrap (guarda por hostname).
- Metodos CDP destrutivos/fora da aba passavam dentro dos
  dominios permitidos (Browser.close/crash, Page.crash,
  Target.createTarget/closeTarget, Storage.
  clearDataForOrigin, IO.read, Tracing.start) e URL em
  Fetch.continueRequest/Network.loadNetworkResource nao
  passava pelo SSRF. Blocklist estreita + urlsParaConferir
  pelo mesmo portao da navegacao; Target.setAutoAttach
  mantido (automacao pode usar).

### Media (corrigidos)

- DNR: regex compilada a cada pedido sem protecao contra
  backtracking catastrofico (Chrome usa RE2), teto so por
  chamada (updates repetidos passavam de 30 mil), condicao
  nao suportada ignorada aplicando a regra mais amplo que
  o declarado, dominio de ||DOMINIO sensivel a caixa.
  Agora regex segura (tamanho, sem backreference/
  lookaround/quantificador aninhado) com cache, mescla
  com teto total dinamico/sessao sem aplicar parcial,
  regra com condicao nao honrada nao aplica, filtro sem
  caixa por padrao e ||dominio/caminho como prefixo.
  Loop de redirect DNR A->B->A cortado (10 em 10 s por aba).
- Nome/descricao/arquivo do pacote forjavam consentimento/
  tela/log (quebras, bidi, zero-width, tamanho):
  textoExibicaoSeguro aplicado em consentimento, arquivo,
  tela de extensoes, diagnostico e log de despacho;
  registro sem bidi/zero-width.
- Instalacao conferia so nome/versao do manifesto no
  disco: agora reanalisa os bytes e exige equivalencia
  completa com o consentido (id, origem, permissoes,
  sites, content scripts, service worker, chaves).
- sidePanel.setOptions aceitava caminho sem validacao
  (guardado e carregado depois): caminhoSeguro em
  setOptions e em webViewParaPagina.
- URL com userinfo passava no portao geral (phishing/
  credencial em URL): recusada em Logic.urlPermitida,
  valendo para manual, extensao, painel, DNR e download.
- Nome de download podia ser "..", "." ou oculto
  (.bashrc): Logic.nomeDownloadSeguro.
- Flood/DoS de extensao consentida mas hostil/bugada:
  teto de alarmes (500, nome 200, numeros finitos, periodo
  ate 1 ano, vencidos periodicos por aritmetica sem loop
  desde 1970), menus (200, titulo 200), badge por
  extensao (16, antes global), storage restaurar
  respeitando cota/contagem e copia profunda (referencia
  nao fura cota), persistencias coalescidas por
  extensao/tipo sem recriar pasta apos desinstalar,
  leituras de dados do disco com teto (storage/sync/
  alarmes/DNR/diagnostico/manifesto), arquivo de extensao
  lido ate 8 MB e cache menor, log de despacho com rate
  limit por extensao+API, fragmentos WebSocket do CDP com
  teto total de 32 MB.
- Alarmes nao recarregavam ao religar a extensao;
  config JSON embutida escapando < (Json.escrever) alem
  do </; ajustes de seguranca explicitos na WebView de
  extensao (safeBrowsing, file/universal access off,
  geolocation off); permissions.contains conferindo
  origins; estado em memoria limpo ao desinstalar
  (portas, pendentes, selo, persistencias); fundo nao e
  criado sem service_worker; JSON recusando numero
  infinito (1e999) e resposta nao serializavel virando
  lastError em vez de promessa pendurada; RSA do CRX
  minimo elevado de 1024 para 2048 bits (a loja usa
  2048+).

### Conferido sem achado novo

Manifesto Android so com INTERNET, FOREGROUND_SERVICE,
FOREGROUND_SERVICE_SPECIAL_USE e POST_NOTIFICATIONS
declarada sem pedido em runtime; allowBackup=false,
cleartext off, componentes internos exported=false,
regras de backup/extracao excluindo tudo. Instalador
(zip-slip, symlink, setuid, duplicados, executavel
nativo, tetos, zip bomb, CRX3 com toda prova verificada
e chave derivando o id), token amarrado a WebView,
canal AndroidX conferindo token/WebView/origem, storage
particionado por id, SSRF/DNS (privado/reservado/formas
numericas/IPv6, DNS fora da UI com geracao anti-corrida),
sessao de controle so na tailnet com comandos em lista
fechada e ferramentas manuais fora dela e da extensao,
servicos da sessao e da extensao separados, sem
Log/println na superficie de extensoes, nativeMessaging
com erro honesto sem fingir companheiro.

### Residuais honestos (nao eliminados)

- Socket CDP ligado expoe paginas abertas, inclusive
  logadas, a outros apps do aparelho. Mitigado (nasce
  desligado, confirmacao, auto-desligar em 30 min, nao
  persiste), nao eliminado: e o desenho do
  chrome.debugger sobre WebView.
- WAR aberto em aba comum e servido inerte (sem token),
  mas os matches declarados nao sao conferidos contra a
  pagina que pede (shouldInterceptRequest nao da o
  referer de forma confiavel); o privilegio, que era o
  risco, nao vaza.
- Contexto de conteudo reusa token apos atualizacao da
  extensao: script antigo em pagina aberta opera sob o
  manifesto novo ate recarregar a pagina.
- WebSocket nao passa pela interceptacao SSRF; DNS
  rebinding TOCTOU entre conferencia e conexao do WebView
  e estrutural; redirect seguido pelo DownloadManager
  nao e reconferido (dito na confirmacao do download).
- Fallback sem mundo isolado compartilha chrome.*/
  prototipos com a pagina (token em clausura); segunda
  extensao na mesma pagina no fallback cruza a ponte.
- Fundo e pagina WebView emulando service worker, origem
  falsa nao e chrome-extension://, fetch do fundo/painel
  passa pelo CORS do WebView, CSP da pagina da extensao
  pode bloquear a config injetada, all_frames com
  sender.frameId sempre 0, eventos listados em
  docs/EXTENSAO-MUSE.md ainda nao disparam.
- Concorrencia residual em listas mutaveis (registro de
  abas/menus) entre threads; pacote grande (ate 50 MB)
  ainda pode pressionar memoria na analise.
- Chave de assinatura do APK publica no repositorio:
  qualquer pessoa assina atualizacao aceita pelo Android.
  Decisao anterior do Sandro registrada; instalar so de
  fonte conhecida conferindo SHA-256.
- verified_contents do header CRX nao conferido (a
  assinatura do pacote e); ZIP64/multi-disco recusados.

### Provas desta rodada

Suite Kotlin 417/417 (374 + 43 novos: RegressaoAlvoTest
13 + Incremento5Test 30), ponte em Node 88/88 (54 + 34
novos de regressao do alvo), compilacao API 36
(COMPILE_OK), APK local 0.8.0/versionCode 19 com
permissoes inalteradas, mesma chave, nao depuravel e
icone intacto (conferencia no relatorio da rodada). Sem
push/CI/instalacao nesta rodada (coordenador faz no fim).
So o S22/conta do Sandro prova: aceitacao pela Meta,
pacote oficial real, caminho AndroidX do WebView dele,
CDP real (Input/screenshot/Emulation), mouse/teclado
fisicos, servico/Doze/bateria/morte de processo e
WebSocket vivo minimizado/tela desligada por horas.

## CI 0.8.0 — correcao de lint (2026-12-29)

CI run 52629643769 falhou em testDebugUnitTest/lintDebug/
assembleDebug. Lint standalone reproduzido com fontes +
classpath completo (~/workspace/ng-lint.sh; sem classpath o
UAST nao resolve tipos e os erros somem): 4 erros, nao 2.

- ThreadConstraint x2: Bitmap.compress (@WorkerThread) na UI
  em capturarVisivel (extensao) e na captura da sessao de
  controle. Correcao sem baseline/suppress: desenho continua
  na UI; compressao vai para executorCaptura dedicado
  (1 rodando + 1 na fila, daemon, fila cheia = erro claro).
  capturarVisivel virou assincrono (responder exatamente uma
  vez, qualquer thread; enviarParaContexto posta na UI).
  Captura da sessao espera a compressao com trava limitada
  pelo deadline do comando (teto 10 s) e recheca sessao
  antes/depois. Bitmap reciclado em todo caminho, inclusive
  desistencia com desenho em andamento (publica-e-recheca) e
  original apos reduzir (antes vazava). compress retornando
  false vira erro claro em vez de imagem vazia com ok.
- NewApi x2 (so o modelo completo via):
  ByteArrayOutputStream.toString(Charset) e API 33 com
  minSdk 26 em PacoteExtensao; trocado por
  String(bytes, Charsets.UTF_8), mesmo comportamento.
- registerReceiver de ACTION_SCREEN_ON/OFF ganhou
  RECEIVER_NOT_EXPORTED na API 33+ (fallback abaixo);
  broadcast do sistema chega igual, receptor fechado para
  outros apps. O lint nao acusava; era o correto.

Auditoria da correcao: sem deadlock (nenhuma trava nova
segurada entre threads; UI nunca espera o executor), prazo
limitado nos dois lados, tela desligada nao muda (captura da
extensao ja exigia primeiro plano; desenho e o mesmo
instante, compressao posterior nao depende da tela).
Contencao nova declarada: captura da sessao e da extensao
dividem o executorCaptura; simultaneas alem de 1+1 recebem
erro claro e podem repetir.

Provas: lint standalone 0 erros, 29 warnings pre-existentes
(SetTextI18n, ClickableViewAccessibility, icone monocromatico
etc.; warning nao reprova o lintDebug). Suite Kotlin 417/417,
ponte Node 88/88, COMPILE_OK, APK 0.8.0/versionCode 19 sem
bump, permissoes inalteradas (4), mesma chave, nao depuravel,
SHA-256 c9c02f687bd16c6ff0aa94c6fd7c46dc50aae88fd2877b89e216
dd62dc92f245. Sem push/CI/instalacao (coordenador faz); so o
CI do GitHub prova o lintDebug do Gradle e so o S22 prova a
captura real nos dois caminhos.

## Correcao 0.8.1 (crash pagina oficial/loja)

Auditoria do caminho inteiro (botao, criarAba, clientes
WebView, hospedeiro, DNR/DNS, renderer) achou a causa:
subframe tratado como frame principal sequestrando a aba.
Corrigido na decisao de navegacao dos tres clientes, loja
como pagina restrita sem content script/scripting, botao
abrindo no navegador externo com fallback validado e
backoff/teto no religar do fundo apos morte do renderer.
Regressao em Correcao081Test (decisao pura, pagina
restrita, backoff). Residual honesto: sem logcat do S22,
morte nativa do renderer na loja nao e provavel daqui; a
correcao elimina o defeito deterministico e o caminho do
botao nao depende mais do WebView interno.

Re-auditoria em cascata da 0.8.1: rodada 1 achou fallback do
botao inalcancavel (seletor sempre existe), backoff zerando a
cada onPageFinished, guard da loja furavel por ponto final,
subframe da origem da extensao bloqueado, painel com renderer
morto sem destroy, clausula morta e /webstore sem fronteira.
Rodada 2 achou backoff zerando na morte pre-onPageFinished
(vivoDesde ausente), falta de <queries> no manifesto para
queryIntentActivities enxergar o Chrome, e subframe de pagina
privilegiada emolduravel em aba registrada. Todos corrigidos:
query com MATCH_DEFAULT_ONLY + <queries> VIEW/BROWSABLE/https,
backoff so zera apos 60 s vivo (ausencia nao zera; desligar,
dormir e desinstalar limpam; alternarAtiva zera), subframe em
aba so recebe WAR inerte sem ponte/token, bootstrap da loja
com fronteira e trim de pontos. Suite local: 427 testes, 1
flake pre-existente de prazo sob CPU lenta (deadline 3 s,
medido 3,5 s); CI e a prova final.
Rodada 3: portao WAR ignorava matches/extension_ids e a
ponte era servida com extensao desligada. Corrigido: WAR so
para origem que casa os matches declarados, extension_ids
sem matches nunca vai para pagina web, ponte exige extensao
ativa e frame principal. Baixas registradas: iframe proprio
nao-WAR em aba da extensao recebe 403; path percent-encoded
da loja diverge Kotlin/bootstrap (host coberto nos dois).
Rodada 4: cliente interno painel/fundo nao passava
apenasWar/origem. Corrigido nos dois chamadores distinguindo
documento emoldurado (Sec-Fetch-Dest iframe/document ou
ausente) de subrecurso da pagina privilegiada; ponte libera
pelo Referer da propria origem.
Rodada 5: object/embed/frame furavam o regime WAR e a
ponte so conferia Referer em WAR. Corrigido: allowlist de
destinos de subrecurso (desconhecido cai em WAR), ponte
exige Referer da propria origem sempre, headers lidos sem
caixa.
Rodada 6 (baixos): subrecurso nao-WAR conferindo quem pede
(frame principal ou Referer da propria origem) e matches
do WAR pelo Referer externo quando presente.
Rodada 7 (baixo residual): WAR sem Referer fora do frame
principal nao herda mais o topo, fail-closed. Limite
declarado: matches WAR com caminho especifico nao casam
Referer cross-origin truncado a origem.
CI da 0.8.1 (run 52863541414): rust e android verdes
(testes, lint, assemble), publicar falhou no upload da
release latest, que ficou sem assets. Novo push desta nota
para republicar.

## Correcao 0.8.2 (fechava ao abrir, instalacao limpa)

Relato real no S22: 0.8.1 instalada do zero simplesmente
fechava ao abrir; antes a 0.8.0 abria e crashava na pagina
oficial, com o Android culpando o WebView ("Desinstalar as
atualizacoes do WebView?"), dialogo cancelado por ele.
Auditoria do arranque com estado vazio (onCreate, interface,
primeira WebView, hospedeiro/Eco, registro, intent, servicos,
JNI) nao achou crash Kotlin deterministico de instalacao
limpa, e o que a 0.8.1 mudou nao toca o arranque; APK 0.8.1
conferido integro (dex, .so arm64 com simbolos JNI, manifesto,
assinatura da chave fixa). Sem logcat, a causa pontual nao e
deterministica daqui: o suspeito maior e o provedor WebView
do aparelho apos o crash anterior (criar o primeiro WebView
pode lancar MissingWebViewPackageException ou matar o
processo), caminho que nao tinha protecao nenhuma.

O defeito eliminado e fechar em silencio: onCreate por
etapas isoladas (interface, registro, hospedeiro, intent,
pagina), falha saneada gravada e mostrada em tela legivel
com saidas (tentar de novo, limpar estado do app mantendo
logins, configuracoes do WebView); WebView que nao nasce em
criarAba/fecharAba/recriarWebView vira tela de recuperacao
com estado de abas coerente (Logic.Abas.remover); hospedeiro
isola recuperacao, Eco embutida, cada pasta, cada fundo e
content script; registro com teto de leitura; comandos
remotos sem pagina respondem erro JSON claro e o status
declara webview_indisponivel/modo_seguro_arranque. Contador
de arranques seguidos sem estabilizar (commit ao abrir, zera
apos 3 s de tela de pe; valor corrompido volta a zero): dois
seguidos ligam o modo seguro de abertura, sem WebView nem
hospedeiro ate ele mandar tentar, para loop de crash nativo
tambem ter saida. Regressao em Correcao082Test (falha
saneada, texto, contador/modo seguro, remover aba).
Residual honesto: so o S22 prova se o provedor WebView era a
causa e se a recuperacao aparece; morte nativa do processo
antes de qualquer tela continua possivel na primeira
abertura, mas a segunda/terceira tem saida explicada.


## Correcao 0.8.3 (0.8.2 fechava ao abrir, sem recuperacao)

Relato real no S22: 0.8.2 instalada da release fechava ao
abrir e voltava o dialogo do Android culpando o WebView,
SEM a tela de recuperacao da 0.8.2. Segunda vez do mesmo
componente travando a fila: arranque/WebView virou
incremento proprio.

Causa estrutural, com evidencia no codigo: a primeira
WebView nascia dentro de montarInterface() (criarAba no
fim da montagem), antes de qualquer tela poder aparecer e
antes do hospedeiro; morte nativa ao carregar o provedor
nesse ponto nao passa pelo try/catch Kotlin, entao nenhuma
tela de recuperacao tinha chance. E o modo seguro da
0.8.2 so ligava na terceira abertura (limiar de 2 falhas
seguidas), ou seja, ele via fechar de novo antes de
qualquer saida. O .so Rust nao participa do arranque
(Core so carrega sob demanda, com fallback), e Eco/
hospedeiro so subiam depois da primeira WebView: nao sao
suspeitos do fechamento na abertura.

Redesenho: primeira tela 100% nativa (casca sem WebView,
com diagnostico do provedor via PackageManager, sem criar
pagina); primeira WebView postada, em etapa isolada, com
marca persistida (commit) gravada antes da criacao e limpa
apos sucesso ou falha capturada. Morte nativa no meio
deixa a marca: a proxima abertura abre direto na
recuperacao nativa e nao tenta sozinha (uma morte basta;
contador segue como segunda rede). Hospedeiro/extensoes e
link recebido so depois da pagina existir; recuperacao
ganhou diagnostico do provedor, guia de conserto em ordem
(atualizar WebView/Chrome, reiniciar, limpar cache do
WebView, ultimo recurso aceitar desinstalar atualizacoes
pelo dialogo do sistema), botoes Play Store e "Abrir sem
extensoes"; limpar estado tambem limpa a marca. Regressao
em Correcao083Test (decisao por marca/contador,
diagnostico saneado, guia completo e em ordem).
Residual honesto: sem logcat, por que o provedor mata o
processo neste aparelho continua nao provado; so o S22
prova se a casca abre, se a marca captura a morte e se o
guia destrava o motor.

## Correcao 0.8.4 (auditoria independente da 0.8.3 aplicada)

A rodada da 0.8.3 terminou sem relatorio final; estado
auditado antes de afirmar: codigo existia, APK local era
0.8.3/versionCode 22 com codigo novo no dex (mesmo tamanho
do 0.8.2 por coincidencia de empacotamento, hash distinto),
push c3d0d9b pousado, CI verde nos tres jobs e release
latest conferida por download (0.8.3, SHA batendo, mesma
chave fixa). Auditoria independente somente-leitura nao
achou furo alto no caminho normal do S22, mas achou medios
de borda, corrigidos nesta rodada: (1) commit da marca de
morte falhando nao impedia a criacao nem era retentado ao
limpar — agora gravar e pre-condicao e limpar falhando
mantem a marca em memoria para retentar; (2) link recebido
na casca substituia o original e o segundo cancelava a
carga do primeiro — fila de links, segundo em diante em
aba nova; (3) popup de autenticacao e fallback da Pagina
oficial criavam aba sobre a recuperacao pos-pagina — trava
webViewIndisponivel nos dois; (4) "Abrir sem extensoes"
encerrava o hospedeiro so depois de criar a aba — encerra
antes. Baixas corrigidas: <queries> com todos os pacotes
candidatos do diagnostico e texto do menu na casca.
Residuais declarados: falso-positivo de marca se o Android
matar o processo nos 10 s pos-pagina (texto hedgeia, saida
de um toque); fundo/Eco religando por alarme atras da
recuperacao pos-pagina; fiacao Android do arranque sem
teste automatizado (so logica pura em Correcao083Test) —
compilacao nao cobre comportamento, so o S22 prova.
Re-auditoria em cascata das correcoes 0.8.4 achou 3 medios
de borda nas proprias correcoes, corrigidos na mesma
rodada: fila de links com teto/filtro VIEW-SEND/dedup por
URL; link bloqueado no dreno da fila nao invalida mais a
carga segurada do link valido anterior; marca ja presente
em disco satisfaz a pre-condicao, limpar estado reseta as
prefs "ginga" e a causa aparece na tela, nao so em toast;
segundo ciclo religa o hospedeiro quando "tentar normal"
segue um "sem extensoes" que falhou. Baixas: menu distingue
casca de recuperacao parada, popup recusado avisa e
registra, intent original neutralizado apos o dreno.
Residuais: falso-positivo de marca nos 10 s pos-pagina,
fundo/Eco religando atras da recuperacao pos-pagina,
fiacao Android sem teste automatizado.
