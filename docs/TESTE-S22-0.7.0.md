# Teste no S22 — 0.7.0 (incremento 4: ciclo de vida e bateria)

Curto, clique a clique. O que so o aparelho/tempo real prova
esta marcado com [S22]. Este incremento e sobre o fundo da
extensao continuar vivo com o app minimizado e a tela
desligada, sem gastar bateria a toa e sem ressuscitar
sozinho.

## Instalar e ligar

1. Instale `navegador-ginga-0.7.0.apk` por cima da 0.6.0
   (mesma assinatura; nao desinstale antes).
2. Abra o app > menu (tres linhas) > **Extensoes**. Confira
   que a extensao esta ligada e que a linha dela mostra
   "fundo vivo - servico em segundo plano de pe".
3. Puxe a gaveta de notificacoes: tem que haver o aviso
   "<extensao> em segundo plano" com o botao **Parar**. Se
   nao aparecer na gaveta, olhe em **Apps ativos** (sem a
   permissao de notificacoes do app o aviso fica la; o
   servico roda do mesmo jeito). [S22]

## Minimizar e tela desligada

4. Minimize o app (botao de inicio ou troque de app) por
   uns 5 minutos. Volte: a extensao tem que continuar
   conectada/logada, sem pedir login de novo, e o
   **Diagnostico** dela mostra os contadores de ciclo de
   vida andando (manutencoes, heartbeats). [S22]
5. Com o app minimizado, peca uma tarefa para a extensao
   (pelo canal que voce usa com ela) e espere ela agir na
   aba: com a depuracao CDP ligada e sessao anexada, a aba
   ativa nao pausa ao minimizar. [S22]
6. Desligue a tela por 15-30 minutos com a extensao ligada.
   Ao voltar, confira: notificacao ainda de pe, extensao
   ainda conectada, e no **Diagnostico** as "acordadas do
   Android" (alarmes dela entregues em Doze podem atrasar
   minutos — e o alarme inexacto, declarado). [S22]
7. Bateria: em Configuracoes > Bateria, confira o consumo
   do Navegador do Ginga nesse periodo e compare com o uso
   normal. O modelo declarado esta no Diagnostico da
   extensao ("Bateria (modelo)"); so o aparelho mede o
   real. [S22]

## Parar, fechar e reabrir

8. Na notificacao, toque **Parar**: o aviso some, o fundo
   encerra e a extensao para de responder em segundo plano.
   A extensao continua "ligada" na tela de Extensoes.
   Reabra o app: o fundo religa sozinho e o aviso volta.
   [S22]
9. Tire o app dos recentes (fechar de verdade): o aviso
   some junto. Reabra: fundo religa, dados da extensao
   (login/storage) continuam, e a **Depuracao CDP volta
   desligada** — ela nunca religa sozinha. [S22]
10. Deixe a extensao ligada e ociosa, app minimizado, por
    mais de 30 minutos: o fundo dorme (Diagnostico mostra
    "dormindo (acorda por evento)" e o contador de sonos).
    Peca uma tarefa ou espere um alarme dela: o fundo acorda
    e entrega, sem voce abrir o app. [S22]

## Se algo falhar

- Menu > **Extensoes** > **Diagnostico** da extensao: copie
  e mande. Agora ele traz ciclo de vida, modelo de bateria
  e contadores, alem dos ultimos erros sem segredo.
- Anote em qual passo parou, quanto tempo ficou minimizado/
  tela desligada e o que a notificacao mostrava.
