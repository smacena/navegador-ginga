# Navegador do Ginga

Navegador Android leve e controlavel pelo Ginga, feito para o S22 Ultra
do Sandro. Versao **0.8.4** (0.8.4: auditoria independente da 0.8.3
aplicada — gravar a marca de morte virou pre-condicao para
criar a pagina e limpar falhando retenta em vez de fingir;
links recebidos na casca entram em fila e o segundo abre
aba nova, nenhum se perde; popup de login e Pagina oficial
nao desviam a recuperacao; "Abrir sem extensoes" encerra
o hospedeiro antes de criar a aba. Sobre a 0.8.3: arranque nativo
primeiro — a 0.8.2 ainda fechava ao abrir no S22 com o
dialogo do Android culpando o WebView, sem a tela de
recuperacao, porque a primeira WebView nascia dentro da
montagem da interface, antes de qualquer tela, e a morte
era nativa. Agora a primeira tela e 100% nativa, com o
diagnostico do provedor WebView (pacote e versao via
PackageManager, sem criar pagina); a primeira WebView so
nasce depois, em etapa isolada, com marca persistida
gravada antes e limpa depois do sucesso. Se o processo
morrer criando a pagina, a proxima abertura cai direto na
recuperacao nativa, sem tentar sozinha: uma morte basta.
Hospedeiro/extensoes e link recebido so depois da pagina
existir, com saida "Abrir sem extensoes" na recuperacao.
Sobre a 0.8.2: arranque endurecido —
a 0.8.1 instalada do zero fechava ao abrir no S22 sem
explicacao; agora cada etapa do arranque falha isolada com
tela legivel e saidas (tentar de novo, limpar estado do app
mantendo logins, configuracoes do WebView), WebView que nao
nasce vira tela de recuperacao em vez de fechamento, e dois
arranques seguidos sem estabilizar ligam o modo seguro de
abertura, sem pagina nem extensoes ate ele mandar tentar;
sobre a 0.8.1: correcao do crash real da pagina
oficial/loja no S22 — subframe nao sequestra mais a aba,
loja e pagina restrita sem content script, botao abre no
Chrome externo; sobre a 0.8.0, incremento 5, final, do
hospedeiro de extensoes MV3 — auditoria de seguranca
completa da superficie de extensoes + navegador com
correcoes (pagina de extensao so com contexto registrado,
WAR so declarado, portas isoladas, CDP sem metodo
destrutivo e com SSRF, DNR com teto/regex segura,
diagnostico sem segredo), regressao a cada versao da
extensao (aviso fora do alvo no consentimento/diagnostico,
diagnostico exportavel copiar/compartilhar, suite nomeada)
e documentacao de uso. Guia: docs/USO-EXTENSAO-MUSE.md;
regressao: docs/REGRESSAO-EXTENSAO.md; roteiro final no
aparelho: docs/TESTE-S22-FINAL.md.
0.7.0: incremento 4 — ciclo de vida e bateria: fundo da
extensao vivo com o app minimizado/tela desligada com
servico em primeiro plano proprio e notificacao com
Parar, alarmes acordando em Doze, fundo ocioso que dorme
e acorda por evento, recuperacao ao reabrir sem a
depuracao religar sozinha. Roteiro: docs/TESTE-S22-0.7.0.md.
0.6.0: incremento 3 do hospedeiro de extensoes MV3 — CDP
confiavel (aba certa mesmo com URL repetida, sessao com
dono, reconexao, depuracao com confirmacao e desligamento
automatico apos 30 min sem uso) e comportamento tipo PC
(mouse com hover/tooltip, clique direito com menu da
pagina e das extensoes, teclado fisico com atalhos de
navegador).
0.5.0: incremento 2 do hospedeiro de
extensoes MV3 — instalador de pacote pelo canal oficial
(seletor de arquivos, CRX com assinatura verificada,
consentimento em pt-BR), painel de login em tela cheia com
diagnostico de erros sem segredo, e AndroidX WebKit com
mundo isolado por extensao onde o WebView suporta.
0.4.0: incremento 1 — fundo emulado, ponte chrome.* do
subconjunto que a extensao oficial declara publicamente,
extensao de teste nossa, menu Extensoes e depuracao CDP
atras de interruptor do Sandro. Ver docs/EXTENSAO-MUSE.md.
0.3.5: automacao mais perto da
extensao do Chrome — comando `arrastar` dentro de janela
incorporada, clique sensivel liberado pelo interruptor da
sessao, servico em primeiro plano com notificacao enquanto a
sessao esta aberta e checklist de diagnostico no menu; ver
"Controle pelo Ginga". 0.3.4: regras de percepcao de
velocidade que cabem num navegador, ver secao propria abaixo;
0.3.3: toque em janela incorporada; 0.3.0: abas de verdade, video com som e
tela cheia; 0.3.1: auditoria de icones refeita; 0.3.2: ponta do
icone de recarregar na geometria B aprovada por ele em imagem;
toque em janela incorporada com interruptor por sessao e
respostas em JSON nos caminhos conhecidos, depois do teste
Epic no S22, da auditoria independente da 0.3.3 e de quatro
rodadas de correcao pos-auditoria/re-auditoria (efeito postado
rechecado antes de executar, escrita com graca, leitura e
resposta de acao com tetos, navegacao segurada por DNS cancelada
por navegacao nova que o app enxerga — inclusive voltar/
avancar/recarregar manuais e tentativa bloqueada). Detalhes em
docs/AUDITORIA.md).

## O que ele e

- Navegador com **abas** (ate 10, um WebView por aba, estado
  preservado ao trocar; aba atras fica pausada, sem som vazando):
  botao com contador na barra abre a lista de abas (titulo e site,
  tocar troca, X fecha, "Nova aba" abre). Link `target=_blank` /
  `window.open` com gesto abre aba nova em vez de sumir; link de
  outro app abre em aba nova sem pisar na pagina aberta. Barra de
  endereco com busca no **DuckDuckGo** (o que nao parece dominio
  vira busca la), voltar, avancar, recarregar; compartilhar fica no
  menu. Pode ser o navegador padrao do Android (abre links
  http/https de outros apps; texto compartilhado so abre se tiver
  link http/https dentro). Comandos do Ginga e ferramentas manuais
  operam sobre a **aba ativa**; o `status` informa `abas` e
  `aba_ativa`.
- **Video**: tocar na pagina abre uma janela de 90 s em que o
  `play()` com som e liberado — players como o do G1 chamam o play
  de forma assincrona (anuncio antes), perdem o gesto que o WebView
  exige e caiam para reproducao muda. Fora da janela, autoplay com
  som continua barrado. Video em tela cheia usa a custom view do
  WebChromeClient (barras do sistema somem, voltar sai da tela
  cheia primeiro) e pede foco de audio. Se o site exigir login/DRM
  proprio, isso continua sendo limite do site/WebView.
- **Safe Browsing** do WebView ligado; erro de certificado cancela a
  pagina, nunca e ignorado. `alert` da pagina mostra aviso curto;
  `confirm`/`prompt` da pagina sao negados sem dialogo.
- WebView do sistema, interface programatica com visual proprio
  (claro/escuro seguindo o sistema, icones vetoriais), sem
  Compose e sem telemetria (AndroidX WebKit entrou no
  incremento 2, so para mundo isolado/document_start das
  extensoes). Sem servico permanente: os servicos em
  primeiro plano sao o da sessao de controle (so enquanto a
  sessao que voce abriu esta aberta) e o do fundo da
  extensao (so com extensao ligada com fundo), os dois com
  notificacao visivel e botao de parar. APK de poucos MB,
  so arm64. Permissoes:
  INTERNET, servico em primeiro plano (e o tipo dele) e
  notificacoes declarada mas nunca pedida em runtime (ver
  "Controle pelo Ginga").
- Perfil proprio e persistente: cookies e logins ficam nele,
  separados do Chrome. Nada sincroniza.

## Percepcao de velocidade (0.3.4)

As 9 regras do reel, aplicadas so onde fazem sentido de verdade
neste navegador — sem progresso fingido:

1. **Lei de Postel** — a barra de endereco arruma a entrada:
   espacos em volta dos pontos (`g1 . globo . com`), virgula no
   lugar do ponto (`www,exemplo,com`), esquema torto (`https//`,
   `https:/`), ponto final, TLD obvio digitado errado (`.con`,
   `.cmo`, `.ocm`, `.vom` viram `.com`) e espaco no caminho vira
   `%20`. Texto com cara de busca continua busca; truque de
   userinfo (com ou sem esquema, ex. `https://banco.com@evil.com`)
   vira busca, nunca abre o host escondido; em comando remoto
   bloqueia.
2. **Ilusao do trabalho** — em vez de rodinha muda, o app diz a
   etapa real: "Procurando g1.globo.com", "Lendo a pagina",
   "Separando o conteudo de leitura", "Gerando PDF (N blocos)",
   "Salvando em Downloads", "Gerando CSV da tabela 2 de 5".
3. **Validacao na hora** — tempo de sessao e seletor CSS validam
   enquanto digita, com mensagem e borda vermelha no erro obvio,
   antes de confirmar.
4. **Mostrar aos poucos** — itens do menu entram em cascata curta.
   Esconder secoes do menu atras de "ver mais" nao entrou: as
   ferramentas sao o uso principal e esconder atrasaria o toque.
5. **Tela esqueleto** — pagina nova/sem conteudo mostra esqueleto
   de artigo com o host, sem fingir texto; some quando a pagina
   comeca a pintar (progresso >= 30%) ou termina. Recarregar
   pagina ja aberta nao cobre o conteudo com esqueleto.
6. **Interface otimista** — aba nova aparece na hora com
   esqueleto, endereco digitado vira chip de carregamento no
   mesmo toque. Salvar arquivo, abrir sessao e acao sensivel NAO
   sao otimistas: so confirmam depois de acontecer de verdade.
7. **Regra dos 0,1 segundo** — todo botao/item reage no dedo
   (ripple contido + encolhida leve), e o icone de recarregar
   gira enquanto a pagina carrega (geometria aprovada intacta).
8. **Efeito do padrao** — ultima duracao de sessao vem preenchida
   (ja existia), ultimo seletor CSS e ultimo formato de
   exportacao vem pre-marcados. O interruptor de toques NAO vem
   ligado por padrao: e escolha de seguranca por sessao.
9. **Espera com prazo** — chip de carregamento com host,
   percentual que o WebView reporta (dado real, nao inventado),
   tempo decorrido, aviso de demora depois de 15 s e botao
   Parar; ferramentas mostram etapa + segundos decorridos e
   contagens reais. Estimativa de "faltam X s" nao entrou: o app
   nao sabe, e inventar seria mentir.

## Instalar

1. Baixe `navegador-ginga.apk` (release `latest` ou o arquivo entregue
   no chat) e toque nele no S22.
2. Se o Android bloquear, permita "Instalar apps desconhecidos" para
   o app de onde voce abriu o APK e toque de novo.
3. Atualizacoes instalam **por cima**, sem desinstalar e sem perder
   logins do perfil: todo APK sai com a mesma chave fixa de
   assinatura (ver "Assinatura" abaixo).

## Menu (botao ☰)

Folha com secoes, estado do controle no topo e, em cada item, o que
sai e onde cai:

- **Pagina** — abas (trocar/fechar/nova), compartilhar link, recarregar.
- **Salvar para estudar**
  - *Salvar PDF limpo (leitura)* — so o conteudo principal (titulo,
    texto, titulos, listas, tabelas, codigo), sem menu/anuncio/rodape,
    PDF A4 em **Downloads**, nome derivado do titulo. Bom para o
    EstudaPDF. Pagina muito interativa pode sair incompleta.
  - *Salvar pagina em PDF* — imprimir do Android, layout original;
    voce escolhe "Salvar como PDF" e a pasta.
  - *Salvar texto da pagina* — conteudo limpo em Markdown (.md), em
    Downloads.
- **Web scraping** (manual, sobre a pagina ja aberta)
  - *Extrair tabelas (CSV)* — cada tabela vira um CSV em Downloads
    (uma so: `titulo-tabela.csv`; varias: `titulo-tabela-1.csv`,
    `titulo-tabela-2.csv`...), com escape de virgula, aspas
    e quebra de linha, e neutralizacao de formula de planilha.
    Limites: ate 20 tabelas, 500 linhas e 50 colunas por tabela;
    se alguma falhar ao salvar, o aviso conta quantas foram.
    Exemplo: abra uma pagina com tabela de precos e toque aqui; o CSV
    abre no Excel/Sheets.
  - *Extrair dados da pagina (JSON)* — JSON em Downloads com titulo,
    URL (sem query/fragmento), metadados (`description`, `og:*`,
    `twitter:*`, `author`, `keywords`), titulos h1-h6, links
    (texto+URL), imagens (alt+URL), tabelas e texto principal.
    Campo `limites_atingidos` avisa se algo bateu no teto.
  - *Extrair por seletor CSS* — voce digita o seletor (ex.: `.preco`,
    `article p`, `table td`) e salva o texto dos elementos em `.md`
    ou JSON, em Downloads. Ate 200 resultados, com o total real e
    aviso de truncamento. Valor de campo (senha, codigo, token)
    nunca entra; elemento oculto fica fora; href/src so http/https
    com teto de tamanho. Seletor invalido mostra erro claro em
    portugues, sem travar. O seletor entra como dado, nunca como
    codigo.
  - *Listar imagens da pagina* — alt + URL de cada imagem para a area
    de transferencia, **sem baixar nenhuma**. Ate 500 imagens;
    o aviso diz se bateu no limite.
  - *Salvar HTML da pagina* — HTML ja carregado (com o que o
    JavaScript montou), em Downloads. Teto de 2 MB (avisado se
    truncar) e sem shadow DOM: o que vive em shadow DOM nao sai.
  - *Copiar links da pagina* — texto e endereco de cada link
    http/https, sem repetir, para a area de transferencia.
    Ate 500 links; o aviso diz se bateu no limite.
- **Controle do Ginga** — tempo da sessao, interruptor de delegacao
  sem confirmar cada acao na pagina (ver "Controle pelo Ginga"),
  checklist de diagnostico (sessao, delegacao, endereco 100.x do
  Tailscale, servico, notificacao) e registro de acoes.

Todas essas ferramentas sao **so do Sandro**: so o toque fisico dele
dispara qualquer uma. O servidor de controle nao tem comando para
isso. O clique remoto clica em elemento da pagina via JavaScript e o
toque/arrastar por coordenadas (`tocar`/`arrastar`) e despachado so
dentro da pagina (no WebView da aba ativa): nenhum dos dois alcanca
a interface nativa — barra, menu e ferramentas manuais ficam fora
do caminho. Um elemento da pagina com texto parecido (ex.: "Salvar
pagina em PDF", "Extrair tabelas") cai na confirmacao de clique
sensivel com a delegacao desligada; com ela ligada, o clique
acontece so no elemento da pagina e fica no registro — a
ferramenta nativa continua inalcancavel.

Fora do escopo por decisao registrada: seguir links do mesmo site em
lote (proximo passo possivel, com limite escolhido na tela),
sincronizacao, extensoes e upload de arquivo. (Abas multiplas
entraram na 0.3.0, depois do teste no S22.)

## Controle pelo Ginga

- **Desligado por padrao.** Ao ligar o interruptor **Controle do
  Ginga**, voce digita o tempo exato que quer (horas e minutos
  livres, ex.: 7 min, 1 h 23 min) ou marca **"Ate eu desligar"**.
  Sem valores pre-definidos; a ultima escolha vem preenchida como
  sugestao editavel. Sanidade tecnica apenas: mais que zero, maximo
  30 dias.
- Com a sessao aberta, o botao **Tempo** (ou o item no menu) troca
  para outro tempo exato, **estende** pelo tempo digitado ou
  **encerra na hora**. Contagem regressiva visivel na barra e no
  menu; sem prazo, o aviso diz "ate desligar".
- So o seu toque abre, estende ou encerra. Nenhum comando remoto
  altera a duracao, renova ou encerra a sessao.
- Durante a sessao, um servidor HTTP enxuto escuta na porta **8770** e
  so aceita conexoes da faixa do Tailscale (**100.64.0.0/10** ou
  **fd7a:115c:a1e0::/48**), conferida no endereco remoto e no local,
  com o cabecalho `X-Ginga-Controle`. Nao ha token: a fronteira e
  sessao aberta por voce + faixa de rede + cabecalho + confirmacoes
  + registro. Conexao que nasce no proprio aparelho (app local ou
  pagina aberta no celular conectando no `100.x` dele mesmo) e
  recusada. Vagas de conexao: 4 por geracao de sessao, no
  maximo 2 por IP dentro da geracao e teto duro global de 8
  somando geracoes — conexao da sessao anterior ainda entregando
  o JSON dela nao bloqueia a sessao nova, mas fechar e reabrir
  varias vezes nao acumula threads sem limite. Escrita de
  resposta tem graca de 10 s: cliente que para de ler tem o
  socket fechado e a vaga liberada, em vez de bloquear para
  sempre; recusa por fila cheia nao escreve nem drena na thread
  que aceita conexoes.
- Acoes sensiveis pedem confirmacao na tela antes de executar, sobre
  o elemento real resolvido na pagina (todos os rotulos —
  texto/aria-label/title/alt/value de botao —, id/name/class e
  destino de verdade, revalidados no clique): enviar formulario
  (mostra metodo e destino **efetivos do botao**, com aviso se o
  `formAction` divergir do formulario; clicar em botao de enviar
  — submit ou input de imagem — conta como enviar), clicar em
  comprar/pagar/confirmar/obter/adicionar/aceito/buy/pay e
  semelhantes em portugues e ingles — incluindo rotulo vazio e
  genericos como continuar/OK/sim/prosseguir —, digitar em campo
  de senha/codigo/cartao/documento (rotulo, placeholder e
  aria-label contam), baixar arquivo (mostra a origem; DNS
  conferido antes). **Com o interruptor de delegacao ligado**
  (abaixo), o clique sensivel dentro da pagina nao pede
  confirmacao individual; enviar formulario, baixar arquivo e
  digitar em campo sensivel continuam pedindo sempre, mesmo com
  ele ligado. A confirmacao tem o prazo do comando (no maximo
  60 s, nunca alem do prazo menos a margem de resposta): ela
  nao espera voce voltar indefinidamente — se voce voltar
  dentro do prazo ainda pode responder; sem resposta dentro
  do prazo, nada e executado. Entre resolver o elemento e
  clicar/digitar, o retrato completo dele (tipo, rotulos,
  href, identidade e destino efetivo; no campo, tipo,
  autocomplete, nome e dicas) e recalculado no instante da
  acao e qualquer mudanca aborta sem executar — elemento que
  vira submit ou campo que vira sensivel no meio nao fura a
  confirmacao, nem com a delegacao ligada; e so reler a
  pagina e tentar de novo.
  Voltar durante a confirmacao e "Nao". Camera/microfone/
  localizacao de site sao negados direto, com registro: sem a
  permissao Android correspondente, conceder nao funcionaria
  (decisao pendente abaixo). Leitura e navegacao comum nao pedem.
  Confirmacao sem resposta dentro do prazo (no maximo 60 s, e
  nunca alem do prazo do comando menos a margem de resposta):
  o dialogo sai da tela, nada e executado e a resposta e JSON
  `aguardando_confirmacao` — nao e um "nao" seu nem silencio.
  Negado na tela, fila de confirmacao cheia e sessao encerrada
  tem desfechos proprios (`confirmacao_negada`,
  `fila_confirmacao_cheia`, `sessao_encerrada`).
  Limite honesto: pagina hostil controla o DOM que a confirmacao le,
  entao pode tentar adulterar o que ela mostra; a confirmacao e uma
  barreira forte contra clique acidental/automatico, nao prova
  absoluta do que a pagina fara.
- Encerrar ou vencer a sessao cancela dialogo pendente e invalida
  comando/lote em andamento: nenhum efeito novo comeca numa sessao
  nova. Efeito ja submetido (JS ja entregue ao motor da pagina,
  navegacao ja entregue ao WebView, download ja enfileirado) pode
  concluir, porque nao ha como recolher o que ja foi entregue.
- **Janela incorporada (iframe)**: no teste Epic de 28/12/2026, o
  Ginga clicou em "Obter" e o modal de checkout R$ 0,00 abriu num
  iframe de outra origem: a leitura nao enxergava o modal e o
  clique por texto voltava "elemento nao encontrado"; o Sandro
  tocou em "Adicionar a biblioteca" e "Continuar navegando" ele
  mesmo. Para isso existe o comando **`tocar`** (x/y de 0 a 1000,
  relativos a area visivel da pagina): o toque e despachado so
  dentro da pagina (no WebView da aba ativa), nao na barra, no
  menu nem nas ferramentas manuais — nem nas bordas (1000 e o
  ultimo pixel do WebView). No resgate seguinte (29/12/2026), o
  botao estava **abaixo da area visivel dentro da janela** e
  precisava rolar dentro dela: tocar nao arrasta, e o `rolar`
  rola a pagina principal, nao a janela. Para isso existe o
  comando **`arrastar`** (`x1`/`y1` -> `x2`/`y2`, 0 a 1000,
  `duracao_ms` de 100 a 2000, padrao 350): gesto
  descer/mover/subir despachado so no WebView, no mesmo regime
  do tocar. Com dialogo do app aberto, app fora da tela, video
  em tela cheia, esqueleto de carregamento cobrindo a pagina
  (gesto delegado; o confirmado revela a pagina antes de
  perguntar) ou ponto sob o teclado, tocar e arrastar sao
  recusados com `erro_tipo` proprio (`dialogo_aberto`,
  `activity_pausada`, `tela_cheia`, `esqueleto_visivel`,
  `teclado_aberto`), sem gesto as cegas nem atravessando a
  cobertura do esqueleto; coordenada fora, deslocamento menor
  que 24 (pressao longa disfarcada — rolagem curta de verdade
  continua possivel) e duracao fora da faixa recusam com
  `coordenada_invalida`/`duracao_invalida`,
  e aba/sessao/pagina mudando no meio cancela o gesto
  (`aba_trocou`/`sessao_encerrada`/`arrastar_cancelado`). Todo
  desfecho fica no registro com coordenadas e site. A leitura (`ler`/`ler_rapido`) sinaliza
  `janelas_incorporadas` (quantas, visiveis, `sem_acesso` — outra
  origem ou janela isolada; `outra_origem` e apelido do mesmo
  numero) com a dica captura+tocar, sem vazar conteudo da janela;
  no `ler_rapido` (fora da tela) a dica manda abrir na aba visivel
  antes, porque captura, tocar e arrastar sao sempre da aba visivel.
- **Por que confirmar?** Com o interruptor desligado (padrao),
  cada toque/arrastar e cada clique sensivel pede confirmacao na
  tela (anel marcando o ponto, no gesto): e a barreira para o
  Ginga nao acionar comprar/pagar/aceitar dentro de uma janela
  que ele nem consegue ler. Se voce quiser que ele ande sozinho,
  ligue **"Permitir acoes na pagina sem confirmar cada uma"** no
  dialogo de tempo ou no menu Controle: vale so naquela sessao,
  desliga sozinho ao fechar ou vencer, e libera tocar, arrastar
  e clicar em botao sensivel por nome/id **dentro da pagina**
  (Obter, Adicionar, Aceito...) sem confirmar cada um — a
  autorizacao e a sessao que voce abriu mais esse interruptor.
  **Nao libera**: enviar formulario (inclui botao de enviar),
  baixar arquivo, digitar em campo sensivel e as ferramentas
  manuais continuam pedindo confirmacao sempre; camera,
  microfone e localizacao de site continuam negados direto.
  Tudo fica no registro (coordenadas, site e desfecho).
  **Pagina viva em segundo plano**: com a sessao aberta, a
  pagina continua executando mesmo com o app minimizado —
  JavaScript, timers e rede seguem rodando, audio/video pode
  continuar tocando e isso gasta bateria e dados. E o preco
  da automacao em segundo plano; fechar ou vencer a sessao
  pausa a pagina de novo. O texto do interruptor na tela diz
  o mesmo onde voce consente.
- **App em segundo plano (0.3.5)**: com a sessao aberta, um
  servico em primeiro plano segura o processo vivo e mostra a
  notificacao **"Controle do Ginga ativo"**, com o tempo
  restante (contagem do sistema) e o botao **Encerrar sessao**.
  Sair do app nao derruba mais a sessao: leitura, navegacao e
  clique por nome/id continuam com o app em segundo plano
  enquanto a sessao estiver aberta. Toque e arrastar continuam
  exigindo o app na tela (gesto as cegas e recusado,
  `activity_pausada`). O servico nao abre nem renova sessao, nao
  segura alem do prazo e nao ressuscita sessao vencida: fechou,
  venceu ou o processo morreu, ele para junto. Tipo
  `specialUse` (o Android 14+ exige tipo; `dataSync` tem teto
  de 6 h/dia no Android 15 e quebraria sessao longa). Sem wake
  lock, de proposito: com a tela desligada o Android pode dormir
  a CPU e o servidor pode demorar a responder ate o aparelho
  acordar, e a renderizacao da pagina pode pausar. O prazo da
  sessao nao depende so do tique de 1 s (que nao roda com a CPU
  dormindo): um alarme inexacto do sistema
  (`setAndAllowWhileIdle`, sem permissao nova, sem alarme exato)
  acorda o processo no vencimento para fechar sessao, servico
  e notificacao; ele e cancelado/reagendado ao fechar, estender
  ou trocar o tempo. Residual honesto: alarme inexacto pode
  atrasar minutos em Doze profundo, entao o fechamento pode
  passar um pouco do prazo — comando ja recusa por prazo
  vencido mesmo antes, e voltar ao app fecha na hora. A permissao
  de notificacoes **nunca e pedida em runtime**: sem ela, no
  Android 13+ o servico roda do mesmo jeito, mas o aviso fica so
  em **"Apps ativos"** em vez da gaveta de notificacoes (e o
  botao Encerrar da notificacao nao aparece). Para ver na
  gaveta, ative as notificacoes do app uma vez nas
  configuracoes do Android. O checklist no menu mostra esse
  estado.
- **Diagnostico no menu**: a secao Controle mostra um checklist
  do que da para saber localmente — sessao aberta/fechada e
  tempo restante, delegacao ligada/desligada, endereco 100.x da
  interface do Tailscale presente ou nao (sem nenhum 100.x, o
  texto diz que o Tailscale parece desligado), servico ativo e
  notificacao (permissao e importancia do canal: canal
  bloqueado nas configuracoes e sinalizado a parte, e o texto
  so afirma notificacao visivel com o servico de pe). Presenca
  da interface nao prova que o outro lado alcanca a porta
  (ACL/rede nao sao detectaveis daqui); falha ao enumerar as
  interfaces e "nao deu para saber", nunca "Tailscale
  desligado". O `status` remoto traz os mesmos sinais em
  campos curtos: `servico_ativo`, `ip_tailnet_presente`
  (`null` + `ip_tailnet_conhecido: false` quando nao deu para
  enumerar) e `delegacao_sem_confirmacao` (o campo antigo
  `toques_incorporados_sem_confirmacao` continua, mesmo valor).
- **Resposta em JSON nos caminhos conhecidos**: no mesmo teste,
  varias chamadas voltaram vazias (curl 52). Sessao vencida, fila
  cheia, confirmacao sem resposta dentro do prazo, timeout e
  excecao devolvem `{"ok":false,"erro":...,"erro_tipo":...}`
  legivel, com prazo maximo por comando, e a recusa fecha a
  conexao sem RST (desliga a escrita e drena o pedido nao lido)
  para o JSON nao se perder no fechamento. Efeito postado para
  a tela (clique/digitacao/envio via JS, abertura/navegacao,
  transferencia do modo 2, captura, rolagem, espera) carrega a
  geracao da sessao e o prazo do comando e recheca os dois (e a
  mesma aba/WebView) dentro do runnable, antes de executar: se a
  espera estourou, a sessao fechou, o prazo util passou ou a aba
  trocou, o efeito nao comeca depois da resposta de falha —
  retry nao duplica acao sensivel. Navegacao segurada esperando
  DNS (aba visivel e modo 2) e cancelada por navegacao nova que
  o app enxerga — link/redirect de documento, endereco digitado,
  comando, voltar/avancar/recarregar manuais (barra, voltar do
  sistema/preditivo, menu, incrementando a geracao antes de
  navegar) e tambem por tentativa bloqueada antes de carregar
  (endereco, comando `abrir`, `ler_rapido`, link externo) —,
  pela limpeza do modo 2, por pressao de memoria que descarta o
  WebView rapido e pelo fechamento da sessao; e ela so carrega
  na view capturada quando foi pedida, nunca num WebView
  recriado depois. Limite da API do WebView, declarado: submit
  POST e `history.back()`/navegacao SPA da propria pagina nao
  passam por `shouldOverrideUrlLoading` nem sao expostos ao
  app, entao essas navegacoes nao cancelam a segurada — uma
  segurada anterior ainda pode carregar depois delas.
  Limite, sem promessa de "nada orfao" em absoluto: efeito ja
  submetido nao pode ser recolhido — JS ja entregue ao motor da
  pagina, navegacao ja entregue ao WebView, toque cujo DOWN ja
  desceu (vira CANCEL, mas a pagina pode ter visto o DOWN) e
  download ja enfileirado podem concluir; nesses casos o
  desfecho e "resultado desconhecido, nao repita sem conferir",
  dito no JSON quando a resposta nao voltou. Nao e promessa
  absoluta: cliente que some no meio, rede que cai ou processo
  morto pelo Android ainda podem deixar uma chamada sem corpo.
  Excecao deliberada: conexao fora da faixa do Tailscale ou do
  proprio aparelho continua fechada em silencio no accept.
- Leitura (`ler`, `ler_rapido`, seletor) nunca devolve valor de
  campo: senha, codigo e token digitados nao saem da pagina.
  A leitura tem tetos no Kotlin, nao so no JS da pagina: texto
  ate o `max` pedido, ate 80 elementos com campos tetados e
  lista fechada de campos, com `truncado`/`elementos_truncado`
  sinalizando corte — pagina hostil que adultera a propria
  serializacao nao devolve resposta sem teto. Resultado de acao
  (clicar/digitar/enviar/rolar) volta em lista fechada de campos
  tetados, e a resposta crua do JS tem teto conferido antes de
  ser desembrulhada. Janela incorporada
  visivel considera ancestral (opacidade, `pointer-events`,
  `aria-hidden`, via `checkVisibility` quando o WebView tem).
  Limite declarado: `clip-path`/clip de ancestral e `transform`
  que desloca/encolhe visualmente sem zerar o retangulo nao sao
  conferidos — elemento cortado/deslocado pode contar como
  visivel na leitura (o `na_tela` so pega deslocamento para
  fora da tela);
  contagem de janelas truncada gera a dica
  captura+tocar mesmo com zero visiveis ate o teto de varredura,
  porque pode haver janela alem dele.
- Toda acao do Ginga fica no registro visivel (menu), guardado no
  aparelho, so com o host das URLs (sem caminho/query), sem senhas
  nem valores digitados.

### Tailscale (ligado em 28/12/2026)

Ja esta ligado e provado no aparelho: o Muse entrou na tailnet com
a sua aprovacao, a regra de acesso (ACL) limita o Muse a alcancar
**so a porta 8770** do S22, e o teste conjunto funcionou no S22 de
verdade (foi assim que o teste Epic da 0.3.3 aconteceu). Para usar:
abra o Navegador do Ginga, ligue o interruptor, escolha o tempo; o
Ginga confere com `GET /status` no endereco `100.x` do celular. Se
um dia precisar refazer: instale o Tailscale no S22, entre na
tailnet, aprove a entrada do Muse (so voce aprova) e recrie a ACL
da porta 8770 antes de login importante.

### Guia curto para a automacao andar sozinha

1. **Tailscale sempre ligado**: deixe o Tailscale conectado e, se
   o Android oferecer, marque como VPN sempre ativa (always-on)
   nas configuracoes de VPN, para ele voltar sozinho depois de
   reiniciar ou trocar de rede. Cuidado com **DNS privado**: um
   DNS privado mal configurado ja derrubou a internet neste
   aparelho; se a rede cair com o Tailscale ligado, confira o
   DNS privado antes de culpar a tailnet.
2. **Sessao longa**: abra o Controle do Ginga com o tempo que
   voce quer — horas, ou **"Ate eu desligar"** — em vez de
   sessao curta que vence no meio. A notificacao mostra o tempo
   restante e tem o botao Encerrar; o servico segura o app vivo
   em segundo plano enquanto a sessao estiver aberta.
3. **Interruptor ligado = delegado anda sozinho**: ligue
   "Permitir acoes na pagina sem confirmar cada uma" na sessao.
   Toque, arrastar e clique sensivel na pagina executam sem
   pedir cada vez; enviar formulario, baixar arquivo e digitar
   em campo sensivel continuam pedindo voce na tela.
4. **Se nao andar, olhe o checklist** no menu (secao Controle):
   sessao, delegacao, endereco 100.x, servico e notificacao —
   ele diz o que falta sem voce precisar adivinhar.

**Limites honestos vs extensao do Chrome**: isto nao vira uma
extensao. O Android exige app vivo + servico visivel + sessao
aberta por voce: nao ha controle silencioso permanente, e
fechar/vencer a sessao (ou o Android matar o processo) encerra
tudo. Toque e arrastar exigem o app na tela. Com a tela
desligada, a CPU pode dormir (sem wake lock) e a renderizacao
pode pausar, entao comando pode demorar ou a pagina pode nao
reagir como com a tela acesa. Login, captcha e confirmacao de
envio/download/campo sensivel continuam sendo seus, na tela.

## Tres modos de leitura

1. **Extracao sem navegador** — nucleo em Rust (`rust/ginga-core`)
   baixa a pagina e extrai titulo, texto e links filtrados, com teto
   de tamanho, sem userinfo/fragmento nas URLs devolvidas e sem
   seguir redirect que rebaixe https para http. Sem WebView, sem
   pintura, memoria minima.
2. **Leitura rapida** — WebView fora da tela com imagens, midia,
   fontes e rastreadores bloqueados; devolve texto e estrutura do DOM
   com IDs curtos (`e1`, `e2`...) e para/esvazia a pagina ao terminar.
   Clique/digitacao por ID do modo 2 sao transferidos para a tela
   visivel (abre a mesma URL e rele) antes de qualquer confirmacao.
3. **Interacao visivel** — a pagina aberta na tela, para login,
   clique e formulario.

Se o modo mais leve falhar (ex.: conteudo que nasce via JavaScript),
o comando sobe automaticamente para o proximo. Bloqueio de seguranca
(rede interna, downgrade https para http, esquema estranho) nunca
escala — inclusive quando o bloqueio acontece num redirect do modo 1.
Nos modos 2/3, navegacao de frame principal (link, redirect de
documento) com host fora do cache DNS aprovado e segurada, o DNS e
validado fora da tela e so carrega se resolver para IP publico.

## Protocolo de controle

```
GET  /status                 estado da sessao e da pagina
POST /cmd   {"cmd": "..."}   um comando
POST /lote  {"cmds": [...]}  varios comandos numa ida so (max. 20)
```

Toda chamada exige o cabecalho `X-Ginga-Controle` e, nos POSTs,
`Content-Type: application/json`. Comandos: `status`, `abrir`,
`voltar`, `avancar`, `recarregar`, `ler`, `extrair`, `ler_rapido`,
`clicar` (por `id` ou `texto`), `digitar` (por `id` ou `campo`, com
`valor` e `enviar` opcional), `rolar`, `captura`, `esperar`, `enviar`,
`tocar` (x/y de 0 a 1000 na area visivel da pagina) e `arrastar`
(`x1`/`y1` -> `x2`/`y2` de 0 a 1000, `duracao_ms` de 100 a 2000,
padrao 350) — gesto com confirmacao na tela ou interruptor da
sessao, ver acima. O `status` informa
`delegacao_sem_confirmacao` (e o campo antigo
`toques_incorporados_sem_confirmacao`, mesmo valor),
`servico_ativo` e `ip_tailnet_presente` (`null` com
`ip_tailnet_conhecido: false` se nao deu para enumerar as
interfaces). Respostas sao JSON curto
e filtrado (economia de tokens), inclusive nos erros.

## Build

APK compilado pelo GitHub Actions (`.github/workflows/ci.yml`):
testes do Rust, nucleo compilado para arm64 com cargo-ndk, testes
unitarios e lint do app, `assembleDebug`, publicacao na release
`latest` com `SHA256SUMS.txt`. O APK **nao e depuravel** nos dois
tipos de build (`isDebuggable = false` em debug e release; release
tambem sai com a chave fixa). **Estado em 29/12/2026:** a 0.2.5 foi
instalada e testada pelo Sandro no S22 ("funcionou"); a 0.3.0 foi a
rodada dos tres pontos desse teste (abas, som do video, icone), a
0.3.1 refez a auditoria de icones, a 0.3.2 (ponta B aprovada por ele
em imagem) foi instalada por ele no S22, e o teste Epic nessa
versao, ja com Tailscale e ACL ligados, originou a 0.3.3 (toque em
janela incorporada + respostas em JSON), que passou por auditoria
independente, pela rodada de correcao dela e por mais duas
rodadas apos re-auditoria, antes de qualquer push
(detalhes e limites em docs/AUDITORIA.md). A 0.3.5 foi construida
localmente (testes de logica e APK local), ainda sem push, sem
CI e sem instalacao no S22; a auditoria completa dela esta
pendente. O repositorio e publico por decisao do Sandro.

Assinatura: chave debug **fixa** do projeto
(`app/keystore/debug.keystore.b64`, alias `androiddebugkey`), para
todo APK sair com a mesma assinatura e atualizar por cima sem o
Android tratar como app diferente. **Aviso: o repositorio e
publico, entao a chave de assinatura e publica.** Qualquer pessoa
pode baixar a chave e assinar um APK modificado que o Android
aceita como atualizacao legitima deste app (mesma assinatura,
mesmo pacote), herdando os dados do perfil se voce instalar por
cima. Por isso: so instale APK vindo da release `latest` deste
repositorio ou entregue pelo Ginga no chat, confira o
`SHA256SUMS.txt`, e nunca um APK "atualizado" vindo de outro lugar.
Decisao do Sandro em 27/12/2026: nao rotacionar a chave por agora
(rotacionar quebraria a atualizacao por cima e exigiria
desinstalar, perdendo os logins do perfil). Nao e chave de
producao nem de loja. Fingerprint SHA-256 do certificado:
`34:78:71:29:CB:EA:58:F4:07:89:A9:4B:57:D2:4F:B7:37:33:32:A8:F0:93:DE:04:8E:D1:27:78:12:AF:63:65`.

## Limites honestos

- Nao e o Chrome: sem extensoes, sem historico/senhas dele. Login do
  Google pode recusar WebView; DRM e passkey podem falhar.
- Abas ate 10, sem upload, sem downloads gerenciados alem do
  DownloadManager do Android. Segundo plano so com a sessao
  aberta: o servico em primeiro plano segura o processo, mas sem
  wake lock a tela desligada pode dormir a CPU e pausar a
  renderizacao, e toque/arrastar exigem o app na tela. Sem
  sessao, nenhum servico roda. Aba atras fica pausada
  (timers/midia), mas rede ja iniciada dela pode continuar; com
  pressao de memoria o WebView do modo rapido e descartado.
- Quem estiver na tailnet, com a sessao aberta e mandando o
  cabecalho, comanda o navegador. ACL fecha isso.
- DNS pode mudar entre a checagem e a conexao (TOCTOU) e WebSocket
  nao passa pela interceptacao de requisicoes HTTP/HTTPS: a
  barreira cobre alvo interno conhecido, nao um DNS hostil dedicado
  nem socket aberto pela pagina.
- Redirect de **subrecurso** (imagem, fetch, script) nao e
  interceptavel pela API do WebView: o pedido inicial e conferido
  (host + DNS), o salto seguinte nao. Para o servidor de controle,
  a barreira complementar e ele recusar conexao do proprio aparelho.
- Download: o cookie so vai em https, mas se o DownloadManager
  seguir redirect https -> http (ou para outro destino), nao ha
  como interceptar esse salto; a confirmacao avisa isso.
- A limpeza de leitura/scraping usa regex sobre HTML com teto de
  2 MB e prazo de verdade no motor de regex; pagina hostil pode sair
  incompleta, nunca travar a ferramenta. Conteudo oculto
  (`hidden`, `aria-hidden`, `display:none` inline, `template`) fica
  fora da extracao; oculto por **classe externa** (CSS da pagina)
  nao da para saber sem renderizar e pode entrar. HTML salvo nao
  inclui shadow DOM.
- HTTP por modo, como esta: modo 1 (Rust/reserva) aceita http
  publico e barra downgrade https -> http em redirect; modos 2/3
  (WebView) tem `usesCleartextTraffic=false` no manifesto, entao
  http puro tende a falhar na pratica, mesmo com host publico.
- O modo leitura e heuristico: pagina muito interativa ou conteudo
  que so nasce com rolagem/clique pode sair incompleto; o PDF comum e
  o HTML salvo sao as saidas.
- Provado no S22 pelo Sandro: a 0.2.5 ("funcionou"), a instalacao da
  0.3.2 e o controle pela tailnet com ACL (teste Epic). Ainda sem
  veredito dele no aparelho: abas no uso, som do video do G1, a ponta
  do icone na barra real, o toque em janela incorporada da 0.3.3
  e tudo da 0.3.5 (arrastar em janela incorporada, clique
  sensivel delegado, servico/notificacao em segundo plano,
  checklist) — compilado e testado em logica local, nao
  instalado.
  Toque por coordenada acerta o ponto da captura: se a pagina
  rolar/mudar entre a captura e o toque, o toque cai onde o ponto
  estiver — por isso o marcador e a confirmacao quando o interruptor
  esta desligado; se a pagina navegar, a sessao fechar ou o
  interruptor desligar entre a decisao e o despacho, o toque e
  abortado/cancelado. Com o interruptor ligado, um toque dentro da
  pagina pode acionar o que estiver naquele ponto, inclusive botao
  sensivel dentro da janela incorporada: e a escolha que o
  interruptor representa, so naquela sessao e com registro de todo
  desfecho (coordenadas, site e resultado).
- Os gestos do `tocar` e do `arrastar` sao sinteticos: DOWN+UP
  curto, ou DOWN/MOVE interpolado/UP, despachados no WebView,
  sem pressao real, pinca ou toque longo. Pagina que exija gesto
  "de verdade" (ou que distinga o sintetico) pode nao responder
  como ao dedo, e rolagem dentro de janela incorporada so o
  aparelho e o site provam. Nao ha teto de gestos/cliques
  delegados por sessao alem da confirmacao/interruptor e do
  registro — teto e decisao pendente abaixo.
- O titulo da pagina mostrado nas confirmacoes e controlado pela
  pagina (ela escolhe o proprio titulo); o host ao lado e a parte
  confiavel para decidir. Pagina hostil tambem controla o DOM que a
  leitura e a confirmacao de clique enxergam.
- Mesma URL nao prova mesmo conteudo: se a pagina trocou o
  conteudo sob a mesma URL entre a leitura (modo 2 ou 3) e a
  acao — pagina que muda sem navegar, sessao, teste A/B —, a
  transferencia rele a tela e confere o rotulo do elemento, mas
  rotulo igual nao prova mesmo elemento nem mesmo destino. A
  confirmacao sobre o elemento real cobre a acao sensivel; a
  nao-sensivel pode acertar elemento homonimo trocado.
- Dialogos: a recusa `dialogo_aberto` do `tocar`/`arrastar` cobre os
  dialogos do app, incluindo o "sair da pagina?" da pagina
  (`beforeunload`), que agora abre no dialogo do app em vez do
  dialogo do sistema do WebView. `alert` da pagina vira aviso
  curto e confirma; `confirm`/`prompt` sao negados sem dialogo;
  login basico HTTP e certificado de cliente sao cancelados sem
  dialogo (sem suporte); upload nao e suportado e janela nova sem
  gesto (ou alem do limite de abas) e recusada — os dois com
  registro agregado e aviso com teto de toast na aba visivel. Dialogo do
  sistema Android fora do app (permissao do sistema, instalador,
  seletor de outro app) nao e rastreado: em geral ele pausa o
  app e o toque recusa com `activity_pausada`, mas um dialogo do
  sistema que nao pause o app pode nao ser detectado.
- Gesto sob o teclado e recusado pela altura do inset do teclado
  (API 30+; o S22 esta bem acima disso). Teclado que sobrepoe sem
  reportar inset, ou API 26-29, pode nao ser detectado.

## Decisoes do Sandro (nao aplicadas)

- Acessar aparelhos da rede local pelo navegador (hoje bloqueado,
  inclusive por DNS que resolve para dentro).
- Cookies de terceiros no modo 3 (hoje ligados, para login).
- Token de controle alem da faixa+sessao+cabecalho (ACL recomendada).
- Chave de assinatura de producao/loja e rotacao da chave atual
  (publica desde que o repositorio abriu; ver "Build").
- Seguir links do mesmo site em lote no scraping manual.
- HTTP puro: continua como esta por modo (modo 1 aceita http
  publico sem downgrade; WebView com cleartext bloqueado no
  manifesto, entao http pode falhar na pratica).
- Camera/microfone/localizacao para sites: hoje negados direto,
  sem permissao Android no manifesto; conceder exigiria pedir as
  permissoes do Android e decidir site a site.
- Teto de acoes delegadas por sessao (ex.: maximo de
  `tocar`/`arrastar`/clique sensivel com o interruptor ligado
  antes de voltar a confirmar): hoje nao ha teto, so
  confirmacao/interruptor e registro de todo desfecho.


## Extensoes (0.8.1, incrementos 1-5 entregues)

Projeto: hospedar a extensao oficial do Muse neste
navegador, falando direto com os servidores da Meta, sem
relay e sem Tailscale como requisito. Alvo unico e ela
funcionando 100%; compatibilidade com todas as extensoes nao
e requisito. Nao copiamos nem descompilamos codigo da Meta e
nao contornamos autenticacao: construimos o hospedeiro, a
extensao oficial entra pelo canal oficial e o login e seu.

Como instalar a oficial: na tela **Extensoes**, o botao
**Pagina oficial (abre no Chrome)** abre
https://muse.ai/chrome-extension no navegador externo
(obtenha/instale no Chrome por la); sem navegador externo,
abre aqui pelo caminho validado; depois **Instalar de
arquivo (.crx/.zip)** abre o seletor do Android para voce
escolher o pacote que obteve. Este app nao baixa pacote da
loja por conta propria nem modifica o pacote: a assinatura
do CRX e verificada (adulterado e recusado), ZIP entra sem
assinatura com aviso, e uma tela de consentimento lista
nome, versao, ID, permissoes e sites em linguagem clara
antes de instalar. Atualizar preserva os dados da extensao;
desinstalar apaga pacote e dados, com confirmacao.

Painel de login em tela cheia: link externo e popup de
autenticacao abrem em aba (o painel fecha para a aba
aparecer; reabra o painel depois do login), cookies
persistem no perfil. O botao **Diagnostico** de cada
extensao mostra versao da extensao e do hospedeiro,
permissoes, avisos fora do alvo conhecido, estado do
fundo/bateria/contadores e os ultimos erros sem segredo
(token, senha e query de URL omitidos), com **Copiar** e
**Compartilhar** — e o que mandar para o Ginga quando uma
versao nova da extensao quebrar. Se a versao nova pedir
permissao/site/recurso fora do alvo conhecido, o
consentimento de atualizacao e o diagnostico avisam antes
de quebrar em silencio; a tela de Extensoes mostra as
duas versoes e o aviso na linha da extensao.

Content script roda em mundo isolado por extensao
(AndroidX WebKit) onde o WebView do aparelho suporta; a
tela de Extensoes diz se o seu suporta. Sem suporte, cai
para document_start com token em clausura. Recarregue as
paginas abertas depois de instalar/ligar uma extensao.

O interruptor de **depuracao CDP** (`chrome.debugger`)
continua desligado por padrao e agora pede confirmacao ao
ligar — enquanto ligado, qualquer app do aparelho pode
alcancar o socket de depuracao das paginas abertas,
inclusive logadas, por isso so ligue quando for usar a
extensao. Ele desliga sozinho apos 30 minutos sem uso e
nao volta ligado ao reabrir o app. Com a depuracao ligada,
a extensao anexa na aba certa mesmo com duas abas na mesma
pagina, clica/digita/screenshot via CDP e, se o socket
cair, a sessao reconecta repetindo os dominios ligados.

Comportamento tipo PC: com mouse fisico, hover mostra o
titulo (`title`) da pagina, clique direito abre o menu de
contexto (copiar, abrir em nova aba, baixar imagem e os
itens que as extensoes registrarem — tocar num item avisa
a extensao de verdade), clique do meio abre link em aba
atras e a roda rola a pagina. Toque longo em link/imagem
ou menu > **Menu da pagina** abrem o mesmo menu sem mouse.
Com teclado fisico: Ctrl+T/W/L/R, Ctrl+Shift+T reabre a
aba fechada, Ctrl+Tab troca de aba, Ctrl+1..9 vai para a
aba, Ctrl++/−/0 zoom, Alt+setas volta/avanca, F5
recarrega, Esc para o carregamento.

Fundo vivo minimizado (0.7.0): extensao ligada com fundo
continua trabalhando com o app minimizado e a tela
desligada, com notificacao visivel e botao **Parar** —
parar encerra o fundo ate voce reabrir o app (a extensao
continua ligada no registro), fechar o app tambem encerra,
e processo morto nao ressuscita sozinho. Alarmes da
extensao acordam o aparelho pelo alarme inexacto do
Android (em Doze profundo pode atrasar minutos); fundo
ocioso por 30 minutos dorme e acorda por evento (alarme,
mensagem, aba). Ao reabrir, dados e alarmes voltam, mas a
depuracao CDP nunca volta ligada sozinha. O **Diagnostico**
mostra estado do fundo, modelo de bateria e contadores.
Nenhuma permissao nova: sem a permissao de notificacoes do
app, o aviso fica em "Apps ativos" e o fundo roda igual.

Uso passo a passo em `docs/USO-EXTENSAO-MUSE.md`;
regressao a cada versao da extensao (suite num comando +
checklist) em `docs/REGRESSAO-EXTENSAO.md`; roteiro final
de teste no S22 em `docs/TESTE-S22-FINAL.md`; detalhes,
rotas pesquisadas e riscos em `docs/EXTENSAO-MUSE.md`;
auditoria completa em `docs/AUDITORIA.md`. So o teste com
a sua conta prova se a Meta aceita este ambiente no login.


## Se o navegador fechar ao abrir (WebView)

O navegador usa o motor WebView do Android. Se ele fechar
ao abrir, ou o Android mostrar "Desinstalar as
atualizacoes do WebView?", a proxima abertura mostra a
tela de recuperacao com o diagnostico do provedor. Para
consertar o motor, nesta ordem:

1. Atualize o Android System WebView e o Chrome na Play
   Store (a tela de recuperacao tem o botao direto).
2. Reinicie o aparelho e abra o navegador de novo.
3. Se continuar, limpe o cache do WebView: Configuracoes
   do aparelho, Apps, Android System WebView,
   Armazenamento, Limpar cache (nao limpe os dados).
4. Ultimo recurso: se o Android mostrar de novo o aviso
   "Desinstalar as atualizacoes do WebView?", aceitar
   volta o motor para a versao de fabrica e costuma
   destravar; depois atualize o WebView na Play Store
   para nao ficar na versao antiga. Cancelar e o certo
   enquanto houver outro caminho; aceitar e para quando
   atualizar, reiniciar e limpar o cache nao resolveram.
