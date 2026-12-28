# Navegador do Ginga

Navegador Android leve e controlavel pelo Ginga, feito para o S22 Ultra
do Sandro. Versao **0.2.4** (icone: G orbital com ponto luminoso alinhado
exatamente na ponta superior do anel; ver docs/AUDITORIA.md).

## O que ele e

- Navegador de uma aba, utilizavel normalmente: barra de endereco com
  busca, voltar, avancar, recarregar, compartilhar. Pode ser o
  navegador padrao do Android (abre links http/https de outros apps).
- WebView do sistema, interface programatica com visual proprio
  (claro/escuro seguindo o sistema, icones vetoriais), sem
  AndroidX/Compose, sem telemetria, sem servico permanente em segundo
  plano. APK de poucos MB, so arm64, unica permissao: INTERNET.
- Perfil proprio e persistente: cookies e logins ficam nele,
  separados do Chrome. Nada sincroniza.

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

- **Pagina** — compartilhar link, recarregar.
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
- **Controle do Ginga** — tempo da sessao e registro de acoes.

Todas essas ferramentas sao **so do Sandro**: so o toque fisico dele
dispara qualquer uma. O servidor de controle nao tem comando para
isso, e o clique remoto so clica em elemento da pagina via JavaScript,
nunca na interface nativa. Um elemento da pagina com texto parecido
(ex.: "Salvar pagina em PDF", "Extrair tabelas") ainda cai na
confirmacao de clique sensivel.

Fora do escopo por decisao registrada: seguir links do mesmo site em
lote (proximo passo possivel, com limite escolhido na tela), abas
multiplas, sincronizacao, extensoes e upload de arquivo.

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
  + registro.
- Acoes sensiveis pedem confirmacao na tela antes de executar, sobre
  o elemento real resolvido na pagina (rotulo/href/tipo de verdade,
  revalidados no clique): enviar formulario (mostra metodo e
  destino), clicar em comprar/pagar/confirmar/buy/pay e semelhantes
  em portugues e ingles, digitar em campo de senha/codigo/cartao,
  baixar arquivo (mostra a origem). Camera/microfone/localizacao de
  site sao negados direto, com registro: sem a permissao Android
  correspondente, conceder nao funcionaria (decisao pendente abaixo).
  Leitura e navegacao comum nao pedem. Sem resposta em 60 s, a
  resposta e nao e o dialogo sai da tela.
- Encerrar ou vencer a sessao cancela dialogo pendente e invalida
  comando/lote em andamento: nada continua numa sessao nova.
- Leitura (`ler`, `ler_rapido`, seletor) nunca devolve valor de
  campo: senha, codigo e token digitados nao saem da pagina.
- Toda acao do Ginga fica no registro visivel (menu), guardado no
  aparelho, so com o host das URLs (sem caminho/query), sem senhas
  nem valores digitados.

### Ligar o Tailscale (passo a passo, quando voce quiser)

1. Instale o app **Tailscale** no S22 e entre na sua tailnet.
2. Aprove a entrada do Muse na tailnet pelo link que o Ginga te
   mandar (so voce aprova).
3. Antes de login importante, crie uma regra de acesso (ACL) na
   tailnet limitando o Muse a alcancar **so a porta 8770** do S22.
4. Abra o Navegador do Ginga, ligue o interruptor, escolha o tempo.
   O Ginga confere com `GET /status` no endereco `100.x` do celular.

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
(rede interna) nunca escala.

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
`valor` e `enviar` opcional), `rolar`, `captura`, `esperar`, `enviar`.
Respostas sao JSON curto e filtrado (economia de tokens).

## Build

APK compilado pelo GitHub Actions (`.github/workflows/ci.yml`):
testes do Rust, nucleo compilado para arm64 com cargo-ndk, testes
unitarios e lint do app, `assembleDebug`, publicacao na release
`latest` com `SHA256SUMS.txt`. O APK **nao e depuravel** nos dois
tipos de build (`isDebuggable = false` em debug e release; release
tambem sai com a chave fixa). **Estado em 27/12/2026:** o
repositorio virou publico por decisao do Sandro. Os CI #4/#5
falharam no job Android: o log do #5 mostrou testes e
`assembleDebug` passando e o lint derrubando com 1 erro
(`GestureBackNavigation`: no Android 16/API 36 o `onBackPressed`
nao e mais chamado). A 0.2.2 migra o voltar para o
`OnBackInvokedCallback` nativo (API 33+, registrado so enquanto ha
historico no WebView; API 26-32 segue no caminho antigo) e o APK
local e compilado e assinado com a mesma chave (aapt2 + kotlinc +
d8 + zipalign + apksigner).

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
- Sem abas multiplas, sem upload, sem downloads gerenciados alem do
  DownloadManager do Android, sem segundo plano prolongado: com o app
  suspenso, o controle cai.
- Quem estiver na tailnet, com a sessao aberta e mandando o
  cabecalho, comanda o navegador. ACL fecha isso.
- DNS pode mudar entre a checagem e a conexao (TOCTOU) e WebSocket
  nao passa pela interceptacao de requisicoes HTTP/HTTPS: a
  barreira cobre alvo interno conhecido, nao um DNS hostil dedicado
  nem socket aberto pela pagina.
- Download: o cookie so vai em https, mas se o DownloadManager
  seguir redirect https -> http, nao ha como interceptar esse salto.
- A limpeza de leitura/scraping usa regex sobre HTML com teto de
  2 MB e prazo pratico; pagina hostil pode sair incompleta, nunca
  travar a ferramenta. HTML salvo nao inclui shadow DOM.
- O modo leitura e heuristico: pagina muito interativa ou conteudo
  que so nasce com rolagem/clique pode sair incompleto; o PDF comum e
  o HTML salvo sao as saidas.
- Nada disto foi provado no S22 ainda: instalar/testar no aparelho, a
  etapa Tailscale e o CI verde sao as provas que faltam.

## Decisoes do Sandro (nao aplicadas)

- Acessar aparelhos da rede local pelo navegador (hoje bloqueado,
  inclusive por DNS que resolve para dentro).
- Cookies de terceiros no modo 3 (hoje ligados, para login).
- Token de controle alem da faixa+sessao+cabecalho (ACL recomendada).
- Chave de assinatura de producao/loja e rotacao da chave atual
  (publica desde que o repositorio abriu; ver "Build").
- Seguir links do mesmo site em lote no scraping manual.
- HTTP puro: hoje permitido para site publico (o Android bloqueia
  cleartext por padrao no manifesto, entao na pratica http pode
  falhar); decidir se libera ou bloqueia de vez.
- Camera/microfone/localizacao para sites: hoje negados direto,
  sem permissao Android no manifesto; conceder exigiria pedir as
  permissoes do Android e decidir site a site.
