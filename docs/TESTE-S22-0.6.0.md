# Teste no S22 — 0.6.0 (incremento 3: CDP + comportamento tipo PC)

Curto, clique a clique. O que so o aparelho prova esta
marcado com [S22].

## Instalar e ligar

1. Instale `navegador-ginga-0.6.0.apk` por cima da 0.5.0
   (mesma assinatura; nao desinstale antes).
2. Abra o app > menu (tres linhas) > **Extensoes**.
3. Se a extensao oficial ainda nao estiver instalada:
   **Pagina oficial** para obter no Chrome, depois
   **Instalar de arquivo (.crx/.zip)**, escolha o pacote,
   confira a tela de consentimento e confirme.
4. Ligue a extensao no interruptor dela, se estiver desligada.
5. Na mesma tela, ligue **Depuracao CDP (chrome.debugger)** e
   confirme em **Ligar** na tela que explica o risco. [S22]
6. Toque em **Painel** da extensao e faca login, se ainda nao
   fez. Se a Meta recusar o ambiente, abra **Diagnostico** da
   extensao e copie o texto: e a evidencia, sem contorno.

## Verificacoes de PC (mouse/teclado, se tiver ligados)

7. Passe o mouse sobre um link/botao com titulo: depois de
   ~1 s aparece a caixinha do `title`; `:hover` da pagina
   reage. [S22]
8. Clique direito numa pagina (ou toque longo num link/
   imagem, ou menu > **Menu da pagina**): abre o menu com
   copiar/baixar e, se a extensao registrou itens, a secao
   **Extensoes**. Toque num item dela: ela recebe o clique.
   [S22]
9. Roda do mouse rola a pagina suave; clique do meio num
   link abre aba atras; botoes voltar/avancar do mouse
   navegam. [S22]
10. Teclado fisico: **Ctrl+T** aba nova, **Ctrl+W** fecha,
    **Ctrl+Shift+T** reabre a fechada, **Ctrl+L** foca o
    endereco, **Ctrl+R**/**F5** recarrega, **Ctrl+Tab**
    troca de aba, **Ctrl+1..9** vai para a aba, **Esc**
    para o carregamento/sai do endereco. [S22]

## Verificacoes da extensao (CDP)

11. Abra duas abas na **mesma pagina** (mesma URL) e peca
    para a extensao agir numa delas: ela tem que clicar/
    digitar na aba certa, nao na outra. [S22]
12. Peca uma tarefa que clique, digite texto com acento e
    tire screenshot: confira se o clique cai no lugar, o
    texto entra inteiro e a imagem volta. [S22]
13. Desligue a **Depuracao CDP** e peca a tarefa de novo:
    a extensao tem que receber erro claro de depuracao
    desligada, nao travar em silencio.
14. Ligue de novo e nao use por 30 min sem tarefa: a
    depuracao desliga sozinha e avisa. (Pode pular; e so
    deixar o interruptor ligado e olhar depois.)

## Se algo falhar

- Menu > **Extensoes** > **Diagnostico** da extensao:
  copie e mande. Diz o caminho do mundo isolado, o estado
  da depuracao e os ultimos erros sem segredo.
- Anote em qual passo parou e o que a tela mostrava.
