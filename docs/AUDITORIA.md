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
