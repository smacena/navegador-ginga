# Teste final no S22 — extensao oficial (0.8.1)

Roteiro unico, consolidando 0.6/0.7. Curto e clique a
clique. Guia completo: `docs/USO-EXTENSAO-MUSE.md`.
Checklist de atualizacao: `docs/REGRESSAO-EXTENSAO.md`.

## 1. Instalar

- [ ] Instalar o APK 0.8.1 por cima da versao anterior
      (sem desinstalar). Abrir o app uma vez.
- [ ] Menu (☰) > **Extensoes**: a tela mostra
      "Navegador do Ginga (hospedeiro) 0.8.1" e se o
      mundo isolado e suportado neste WebView.

## 2. Pacote oficial

- [ ] **Pagina oficial** abre muse.ai/chrome-extension.
- [ ] Com o pacote (.crx) obtido pelo canal oficial:
      **Instalar de arquivo (.crx/.zip)** > escolher o
      arquivo.
- [ ] Consentimento: nome, versao, ID e origem conferem;
      permissoes e sites fazem sentido; sem aviso
      inesperado de "fora do alvo conhecido".
- [ ] **Instalar**. A extensao aparece ligada na lista,
      com a versao dela.

## 3. Login

- [ ] **Painel** abre em tela cheia; login com a sua
      conta funciona (link externo/popup abre em aba;
      terminar e reabrir o painel).
- [ ] Fechar e reabrir o painel: continua logado.
- [ ] Se a Meta recusar: anotar a mensagem exata e ir ao
      passo 7 (diagnostico). Isso e limite dela, nao do
      instalador.

## 4. Tarefa completa

- [ ] Ligar **Depuracao CDP** e confirmar o aviso.
- [ ] Abrir uma pagina simples numa aba.
- [ ] No painel, pedir uma tarefa curta que clique,
      digite um texto com acento e tire screenshot.
- [ ] A tarefa executa na aba certa (clique e texto
      entram, screenshot volta no painel).
- [ ] Desligar a depuracao CDP ao terminar.

## 5. Minimizar / tela desligada

- [ ] Com a extensao ligada, minimizar o app: aparece a
      notificacao do fundo com **Parar**.
- [ ] Tela desligada por alguns minutos; voltar: painel
      responde e o login continua.
- [ ] **Parar** na notificacao encerra o fundo; reabrir o
      app religa. A depuracao CDP nao volta ligada
      sozinha em nenhum dos casos.

## 6. Parar / reabrir

- [ ] Fechar o app (tirar dos recentes) e reabrir:
      extensao continua instalada e ligada, dados e login
      preservados, fundo religa.

## 7. Diagnostico

- [ ] **Diagnostico** mostra versao da extensao, versao
      do hospedeiro (0.8.1), Android/WebView, permissoes,
      estado do fundo e ultimos erros, sem token/senha.
- [ ] **Copiar** e **Compartilhar** funcionam.
- [ ] Se algo falhou nos passos acima: mandar o
      diagnostico + passo + mensagem da tela para o
      Ginga (sem senha/codigo de login).

## O que este roteiro prova — e o que nao prova

Prova no seu aparelho/conta: instalacao do pacote real,
login aceito ou recusado pela Meta, tarefa com
clique/texto/screenshot, fundo minimizado/tela desligada,
recuperacao ao reabrir e diagnostico exportavel. Nao
prova sozinho: WebSocket vivo por horas, bateria em uso
longo, Doze profundo de madrugada nem versoes futuras da
extensao (para essas, o checklist de regressao).
