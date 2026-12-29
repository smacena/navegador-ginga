
document.getElementById('contar').addEventListener('click', function () {
  chrome.runtime.sendMessage({ tipo: 'contar' }, function (resposta) {
    document.getElementById('saida').textContent =
      'contador: ' + (resposta && resposta.contador);
  });
});
chrome.storage.local.get(null, function (dados) {
  document.getElementById('saida').textContent =
    JSON.stringify(dados, null, 2);
});
