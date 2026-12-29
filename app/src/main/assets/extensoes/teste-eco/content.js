
// Content script de teste: avisa o fundo e marca a pagina de
// um jeito reversivel e visivel so no DOM (atributo data-).
(function () {
  document.documentElement.setAttribute('data-ginga-eco', 'ativo');
  chrome.runtime.sendMessage({ tipo: 'ping' }, function (resposta) {
    if (resposta && resposta.tipo === 'pong') {
      document.documentElement.setAttribute('data-ginga-eco', 'pong');
    }
  });
  chrome.runtime.onMessage.addListener(function (mensagem, remetente, responder) {
    if (mensagem && mensagem.tipo === 'titulo') {
      responder({ titulo: document.title, url: location.href });
      return false;
    }
    if (mensagem && mensagem.tipo === 'clicar') {
      var el = document.querySelector(mensagem.seletor || 'a,button');
      if (el) { el.click(); responder({ clicou: true }); }
      else responder({ clicou: false });
      return false;
    }
    return false;
  });
})();
