# Como usar a extensao oficial do Muse aqui

Guia curto, clique a clique. Versao do navegador: 0.8.1.

## O que e isto, em uma frase

Este navegador hospeda a extensao oficial do Muse (a mesma
do Chrome). Voce instala o pacote oficial, faz login com a
sua conta no painel dela e pede as tarefas como no PC. O
app nao baixa a extensao por conta propria, nao modifica o
pacote e nao finge ser a extensao nem o programa
companheiro dela.

## 1. Instalar o APK

1. Baixe o APK mais novo (release `latest` do repositorio
   ou o arquivo que o Ginga mandar) e confira o
   `SHA256SUMS.txt` se quiser.
2. Toque no arquivo e instale por cima da versao anterior
   (nao desinstale antes: instalar por cima mantem abas,
   logins e a extensao com os dados dela).
3. Abra o Navegador do Ginga uma vez depois de instalar.

## 2. Obter o pacote oficial

A extensao entra pelo canal oficial, obtida por voce:

1. No navegador, menu (☰) > **Extensoes**.
2. Toque em **Pagina oficial** — abre
   https://muse.ai/chrome-extension
3. Siga o caminho oficial para obter/instalar no Chrome e
   traga o arquivo do pacote (`.crx`) para o celular (por
   exemplo, baixando no PC e mandando para o S22, ou pelo
   caminho que a pagina oficial indicar).

Este app nao baixa pacote da loja sozinho nem contorna a
distribuicao oficial. Se a pagina oficial nao oferecer o
arquivo, pare e fale com o Ginga — nao baixe pacote de
site de terceiros.

## 3. Instalar a extensao no navegador

1. Menu (☰) > **Extensoes** > **Instalar de arquivo
   (.crx/.zip)**.
2. Escolha o arquivo no seletor do Android.
3. Leia a tela de consentimento: nome, versao, ID, origem
   (CRX com assinatura verificada ou ZIP sem assinatura),
   o que ela podera fazer e em quais sites. Confira se o
   nome e o ID sao os esperados.
4. Se aparecer aviso **"Fora do alvo conhecido"**, a versao
   nova pede permissao/site/recurso que o hospedeiro nao
   previa: pode funcionar parcial ou quebrar. Voce decide;
   se instalar e quebrar, mande o diagnostico (passo 10).
5. Toque em **Instalar** (ou **Atualizar**). Cancelar nao
   instala nada.

Atualizar e o mesmo caminho com o pacote novo por cima:
os dados guardados pela extensao (inclusive o login dela
aqui) sao mantidos. Nao desinstale para atualizar.

## 4. Ligar a extensao

Na tela **Extensoes**, deixe o interruptor da extensao
ligado. A tela mostra a versao da extensao, a versao do
hospedeiro (este navegador) e se o WebView do aparelho
suporta mundo isolado. Recarregue as paginas ja abertas
para o codigo dela entrar nelas.

## 5. Ligar a depuracao CDP (so quando for usar)

A extensao clica, digita e tira screenshot pelo protocolo
de depuracao (CDP). Sem ele ligado, ela nao automatiza.

1. Na tela **Extensoes**, ligue **Depuracao CDP**.
2. Confirme o aviso: enquanto estiver ligada, qualquer app
   do aparelho pode alcancar o socket de depuracao das
   paginas abertas, inclusive logadas. E um risco real,
   por isso ela nasce desligada.
3. Ela desliga sozinha apos 30 minutos sem uso e nao volta
   ligada ao reabrir o app. Desligue na mao quando
   terminar a tarefa, se quiser fechar antes.

Regra pratica: ligue para pedir a tarefa, desligue (ou
deixe o prazo) ao terminar. Nao deixe ligada o dia todo.

## 6. Painel e login

1. Na tela **Extensoes**, toque em **Painel** (ou **Acao**,
   se ela abrir o painel por ali).
2. Faca login com a sua conta, como no PC. O login e seu,
   direto com a Meta; este app nao ve a sua senha.
3. Se o login abrir uma pagina externa, ela abre em aba e
   o painel fecha para a aba aparecer: termine o login na
   aba e reabra o painel depois. Os cookies ficam
   guardados neste navegador.

Se a Meta recusar o login neste ambiente (nao e um Chrome
de PC), isso e limite dela, nao erro de instalacao: anote
a mensagem, copie o diagnostico (passo 10) e mande para o
Ginga.

## 7. Usar (pedir uma tarefa)

1. Abra a pagina onde a tarefa vai acontecer, numa aba
   normal, ja logado nela se precisar.
2. Depuracao CDP ligada (passo 5).
3. Abra o painel da extensao e peca a tarefa como no PC.
4. Acompanhe na aba: ela clica, digita e confere a tela
   pelo CDP. Voce pode interromper desligando a depuracao
   ou a extensao na tela **Extensoes**.

## 8. Minimizar e tela desligada

Com a extensao ligada, o fundo dela continua trabalhando
com o app minimizado e a tela desligada. Aparece uma
notificacao visivel com o botao **Parar**:

- **Parar** encerra o fundo ate voce reabrir o app (a
  extensao continua instalada e ligada no registro).
- Fechar o app (tirar dos recentes) tambem encerra.
- Se o sistema matar o processo, ele nao volta sozinho:
  reabra o app.
- Screenshot e captura da aba so funcionam com o app na
  tela; fora dela, o pedido erra claro em vez de fingir.

Sem a permissao de notificacoes do app, o aviso fica em
"Apps ativos" e o fundo roda igual.

## 9. Atualizar e desinstalar

- **Atualizar a extensao:** repita o passo 3 com o pacote
  novo por cima. Leia o que muda na tela de consentimento
  (permissao/site novo aparece ali). Depois confira: o
  login continua no painel? Uma tarefa curta funciona?
  Checklist completo em `docs/REGRESSAO-EXTENSAO.md`.
- **Atualizar o navegador:** instale o APK novo por cima
  (passo 1). A depuracao CDP volta desligada, como sempre.
- **Desinstalar a extensao:** tela **Extensoes** >
  **Desinstalar** e confirme. Apaga o pacote e todos os
  dados dela aqui, incluindo o login. Nao da para desfazer.

## 10. Quando falhar: diagnostico

1. Tela **Extensoes** > **Diagnostico** na extensao.
2. A tela mostra versao da extensao, versao do
   hospedeiro, permissoes, avisos fora do alvo, estado do
   fundo, bateria (modelo), contadores e os ultimos erros
   — sem segredo (token, senha e query de URL sao
   omitidos).
3. Toque em **Copiar** ou **Compartilhar** e mande para o
   Ginga junto com: o que voce tentou, em qual passo
   parou e a mensagem que apareceu na tela.

Nao mande senha nem codigo de login junto. O diagnostico
ja vai limpo.

## Limites honestos

- A Meta pode recusar o login ou o uso fora de um Chrome
  de PC. So o teste com a sua conta prova; nenhuma versao
  deste app promete aceitacao.
- A extensao muda com frequencia (atualizacoes semanais).
  "Funcionar 100%" e alvo movel: versao nova pode pedir
  algo novo e quebrar ate o hospedeiro acompanhar. O
  consentimento e o diagnostico avisam quando isso
  acontece, em vez de quebrar em silencio.
- `nativeMessaging`: a extensao declara falar com um
  programa companheiro no computador. No Android nao ha
  esse programa; a conexao fecha com erro, como no Chrome
  sem ele. Nao fingimos ser o companheiro.
- Socket CDP ligado expoe as paginas abertas a outros
  apps do aparelho (passo 5). Mitigado por nascer
  desligado, pedir confirmacao e desligar sozinho; nao
  eliminado.
- O fundo da extensao e uma pagina WebView emulando o
  service worker, nao um service worker de verdade; a
  origem dela e um endereco falso interno, nao
  `chrome-extension://`. Codigo dela que dependa dessas
  diferencas pode quebrar — o diagnostico mostra onde.
- A chave que assina o APK e publica (repositorio
  publico): qualquer pessoa pode assinar uma "atualizacao"
  que o Android aceita por cima. Instale so APK vindo do
  repositorio/release ou do Ginga, conferindo o SHA-256.
