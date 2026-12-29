
// Fundo da extensao de teste: prova service worker emulado,
// mensagens, storage, abas/grupos e alarme.
chrome.runtime.onInstalled.addListener(function (detalhes) {
  chrome.storage.local.set({ instaladaEm: Date.now(), motivo: detalhes.reason });
});
chrome.runtime.onMessage.addListener(function (mensagem, remetente, responder) {
  if (mensagem && mensagem.tipo === 'ping') {
    responder({ tipo: 'pong', de: 'fundo', aba: remetente.tab ? remetente.tab.id : null });
    return false;
  }
  if (mensagem && mensagem.tipo === 'contar') {
    chrome.storage.local.get('contador', function (dados) {
      var novo = (dados.contador || 0) + 1;
      chrome.storage.local.set({ contador: novo }, function () {
        responder({ contador: novo });
      });
    });
    return true; // resposta assincrona
  }
  if (mensagem && mensagem.tipo === 'abrirAba') {
    chrome.tabs.create({ url: mensagem.url || 'https://example.com/' }, function (aba) {
      responder({ abaId: aba && aba.id });
    });
    return true;
  }
  return false;
});
chrome.alarms.create('batimento', { periodInMinutes: 1 });
chrome.alarms.onAlarm.addListener(function (alarme) {
  chrome.storage.local.set({ ultimoAlarme: alarme.name, em: Date.now() });
});
chrome.tabs.onCreated.addListener(function (aba) {
  chrome.storage.local.set({ ultimaAbaCriada: aba.id });
});
