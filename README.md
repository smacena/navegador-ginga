# Navegador do Ginga

Navegador Android leve e controlavel pelo Ginga, feito para o S22 Ultra
do Sandro. Prototipo (0.1.1).

## O que ele e

- Navegador de uma aba, utilizavel normalmente: barra de endereco com
  busca, voltar, avancar, recarregar, compartilhar. Pode ser o
  navegador padrao do Android (abre links http/https de outros apps).
- WebView do sistema, interface programatica, sem AndroidX/Compose,
  sem telemetria, sem servico permanente em segundo plano. APK de
  poucos MB, so arm64.
- Perfil proprio e persistente: cookies e logins ficam nele,
  separados do Chrome. Nada sincroniza.

## Ferramentas manuais do Sandro (menu ☰)

So o toque fisico dele nestes itens dispara qualquer uma delas.
O servidor de controle nao tem comando para isso, e o clique remoto
so clica em elemento da pagina via JavaScript, nunca na interface
nativa. Um elemento da pagina com texto parecido (ex.: "Salvar
pagina em PDF") ainda cai na confirmacao de clique sensivel.

- **Salvar página em PDF** — imprimir do Android; ele escolhe
  "Salvar como PDF" e a pasta. Layout original da pagina.
- **Salvar PDF limpo (leitura)** — modo leitura sobre a pagina
  aberta: titulo, texto, titulos, listas, tabelas e codigo, sem
  menu, anuncio, rodape nem banner. PDF A4 legivel em **Downloads**,
  nome derivado do titulo da pagina. Pagina muito interativa pode
  sair incompleta.
- **Salvar texto da página (.md)** — o mesmo conteudo limpo em
  Markdown, em Downloads.
- **Salvar HTML da página** — HTML ja carregado (com o que o
  JavaScript montou), em Downloads.
- **Copiar links da página** — texto e endereco de cada link
  http/https, sem repetir, para a area de transferencia.
- **Registro de ações do Ginga** — o registro visivel de sempre.

## Controle pelo Ginga

- Desligado por padrao. O interruptor **Controle do Ginga** abre uma
  sessao de **30 minutos** (renovavel), com contagem visivel na tela.
- Durante a sessao, um servidor HTTP enxuto escuta na porta **8770** e
  so aceita conexoes da faixa do Tailscale (**100.64.0.0/10**). Nao ha
  token: ele nao chegaria pelo Tailscale no Android. A seguranca e
  sessao aberta pelo Sandro + faixa de rede + confirmacoes + registro.
- Acoes sensiveis pedem confirmacao na tela antes de executar: enviar
  formulario, baixar arquivo, conceder camera/microfone/localizacao a
  um site. Leitura e navegacao comum nao pedem.
- Toda acao do Ginga fica no registro visivel (botao ☰), guardado no
  aparelho, sem senhas nem valores digitados.

## Tres modos de leitura

1. **Extracao sem navegador** — nucleo em Rust (`rust/ginga-core`)
   baixa a pagina e extrai titulo, texto e links filtrados, com teto
   de tamanho. Sem WebView, sem pintura, memoria minima.
2. **Leitura rapida** — WebView fora da tela com imagens, midia,
   fontes e rastreadores bloqueados; devolve texto e estrutura do DOM
   com IDs curtos (`e1`, `e2`...) para clicar/digitar depois.
3. **Interacao visivel** — a pagina aberta na tela, para login,
   clique e formulario.

Se o modo mais leve falhar (ex.: conteudo que nasce via JavaScript),
o comando sobe automaticamente para o proximo.

## Protocolo de controle

```
GET  /status                 estado da sessao e da pagina
POST /cmd   {"cmd": "..."}   um comando
POST /lote  {"cmds": [...]}  varios comandos numa ida so
```

Comandos: `status`, `abrir`, `voltar`, `avancar`, `recarregar`,
`ler`, `extrair`, `ler_rapido`, `clicar` (por `id` ou `texto`),
`digitar` (por `id` ou `campo`, com `valor` e `enviar` opcional),
`rolar`, `captura`, `esperar`, `enviar`, `encerrar`.
Respostas sao JSON curto e filtrado (economia de tokens).

## Build

APK compilado pelo GitHub Actions (`.github/workflows/ci.yml`):
testes do Rust, nucleo compilado para arm64 com cargo-ndk, testes
unitarios e lint do app, `assembleDebug`, publicacao na release
`latest` com `SHA256SUMS.txt`.

Assinatura: chave debug **fixa** do projeto
(`app/keystore/debug.keystore.b64`, alias `androiddebugkey`), para
todo APK sair com a mesma assinatura e atualizar por cima sem o
Android tratar como app diferente. O repositorio e privado; a chave
so vale para este prototipo, nao e chave de producao nem de loja.
Fingerprint SHA-256 do certificado:
`34:78:71:29:CB:EA:58:F4:07:89:A9:4B:57:D2:4F:B7:37:33:32:A8:F0:93:DE:04:8E:D1:27:78:12:AF:63:65`.

## Limites honestos do prototipo

- Nao e o Chrome: sem extensoes, sem historico/senhas dele. Login do
  Google pode recusar WebView; DRM e passkey podem falhar.
- Sem abas multiplas, sem upload, sem downloads gerenciados alem do
  DownloadManager do Android, sem segundo plano prolongado: com o app
  suspenso, o controle cai.
- Quem estiver na tailnet e alcancar a porta durante uma sessao
  aberta pode mandar comandos. Antes de login importante, vale uma
  regra de acesso (ACL) limitando o Muse a so essa porta.
