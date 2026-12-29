# Regressao a cada versao da extensao oficial

A extensao oficial atualiza com frequencia (alvo movel).
Este e o mecanismo pratico para cada versao nova nao
quebrar em silencio: o app avisa, a suite trava o contrato
conhecido e o checklist confere no aparelho.

## O que o app ja faz sozinho

- Tela **Extensoes** mostra versao da extensao instalada,
  versao do hospedeiro (este navegador) e, se a versao
  pedir algo fora do alvo conhecido, um aviso na propria
  linha da extensao.
- Consentimento de instalacao/atualizacao lista o que
  muda em relacao a instalada (permissao, site, site de
  content script, chave de manifesto nao suportada) e
  avisa "Fora do alvo conhecido" antes de aceitar.
- **Diagnostico** exportavel (Copiar/Compartilhar, sem
  segredo): versoes da extensao e do hospedeiro, Android,
  WebView, permissoes, sites, avisos fora do alvo, estado
  do fundo/bateria/contadores e ultimos erros. E o que o
  Sandro manda quando quebrar.

Alvo conhecido = listagem publica consultada em
2026-12-29 (versao 2.1.125): permissoes debugger,
scripting, tabs, tabGroups, webNavigation, sidePanel,
nativeMessaging, declarativeNetRequest, storage, alarms,
contextMenus (+ management opcional), sites http/https em
todos os sites e muse.ai. Se a oficial mudar o contrato,
atualize `PERMISSOES_ALVO`/`HOSTS_ALVO` em `Extensoes.kt`
e a suite abaixo no mesmo incremento.

## Suite de regressao (um comando)

```bash
~/workspace/ng-test.sh && \
  node app/src/test/node/ponte-teste.js
```

- `RegressaoAlvoTest` (Kotlin): permissoes/sites do alvo,
  APIs essenciais despachando, nativeMessaging com erro
  honesto, permissao/site/chave nova gerando aviso,
  mudancas de atualizacao, consentimento avisando,
  diagnostico sem segredo, ciclo de vida.
- `Incremento5Test` (Kotlin): achados da auditoria final
  (origem falsa/WAR, portas, CDP, DNR, SSRF, tetos).
- `ponte-teste.js` (Node): APIs e eventos do alvo na
  ponte chrome.*, entrega de debugger.onEvent/onDetach,
  metodo fora do subconjunto sem TypeError.

No CI, os testes Kotlin rodam pelo Gradle
(`testDebugUnitTest`); o harness Node e local/documentado.

## Checklist quando a extensao atualizar (S22, ~5 min)

1. Obtenha o pacote novo pelo canal oficial (ver
   `docs/USO-EXTENSAO-MUSE.md`, passo 2).
2. Instale **por cima** (menu > Extensoes > Instalar de
   arquivo), sem desinstalar: os dados e o login ficam.
3. Na tela de consentimento, confira: versao nova, ID o
   mesmo, e se ha aviso de permissao/site novo ou "Fora
   do alvo conhecido". Se houver, anote o aviso.
4. Abra o **Painel**: o login continua? Se pedir login de
   novo, faca login e anote que pediu.
5. Ligue a **depuracao CDP** e faca a tarefa de fumaca:
   abrir uma pagina simples, clicar num link/botao,
   digitar um texto com acento num campo e pedir um
   screenshot (ou a tarefa curta equivalente no painel).
6. Minimize o app por 1 minuto com a tela desligada,
   volte e confira se a extensao continua respondendo.
7. Desligue a depuracao CDP ao terminar.
8. Se algo falhar: **Diagnostico** > **Compartilhar** (ou
   Copiar) e mande para o Ginga com a versao da extensao,
   a versao do hospedeiro (esta no diagnostico), o passo
   em que parou e a mensagem da tela. Nao mande senha nem
   codigo de login.

## Quando o aviso "fora do alvo" aparecer

Nao e erro de instalacao: e a versao nova pedindo algo
que o hospedeiro nao previa (permissao nova, site novo,
chave de manifesto nao suportada, API sem suporte aqui).
Pode funcionar parcial. O caminho e: instalar se quiser
testar, rodar o checklist acima e mandar o diagnostico;
o incremento seguinte do hospedeiro cobre o que faltar,
com a suite de regressao crescendo junto.
