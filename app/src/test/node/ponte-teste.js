// Harness reproduzivel da ponte chrome.* em Node, com
// hospedeiro simulado. Rodar: node app/src/test/node/ponte-teste.js
const fs = require('fs');
const path = require('path');
const fonte = fs.readFileSync(path.join(
  __dirname, '../../main/assets/extensoes/ponte.js'), 'utf8');
let falhas = 0;
function ok(cond, nome) {
  console.log((cond ? 'ok ' : 'FALHOU ') + nome);
  if (!cond) falhas++;
}
function carregar(janela) {
  const fn = new Function('window', 'document', 'navigator',
    'location', fonte);
  fn(janela, { title: 'T', addEventListener() {} },
    { userAgent: 'UA', language: 'pt-BR' }, janela.location);
}
function novaPagina(config) {
  const chamadas = [];
  const janela = {
    GingaExt: {
      chamar(token, id, api, args) {
        chamadas.push({ token, id, api, args: JSON.parse(args) });
      },
    },
    __gingaExtConfig: config,
    location: { href: 'https://exemplo.com/' },
    addEventListener() {},
  };
  janela.window = janela;
  carregar(janela);
  return { janela, chamadas };
}
const base = {
  token: 'TOK1', id: 'abc', contexto: 'conteudo',
  manifesto: { name: 'Eco', version: '1' },
  idioma: 'pt-BR',
  mensagensI18n: { ola: 'Ola $1 e $2' },
};
const p1 = novaPagina(base);
ok(!('__gingaExtConfig' in p1.janela), 'config apagada');
ok(typeof p1.janela.chrome.runtime.sendMessage === 'function',
  'runtime existe');
ok(p1.janela.chrome.i18n.getMessage('ola', ['Ana', 'Bia']) ===
  'Ola Ana e Bia', 'getMessage substituicoes');
p1.janela.__gingaExtConfig = { ...base, token: 'TOK2' };
carregar(p1.janela);
ok(!('__gingaExtConfig' in p1.janela), 'reinjeccao apaga config');
p1.janela.chrome.runtime.onMessage.addListener(() => {});
ok(p1.chamadas.some(c => c.api === '__ouvintes' && c.args[0] === 1),
  'avisa ouvintes');
p1.janela.chrome.storage.local.get('x', () => {});
ok(p1.chamadas.some(c => c.api === 'storage.local.get'),
  'storage.local.get no fio');
p1.janela.chrome.cookies.get({}, () => {});
ok(p1.chamadas.some(c => c.api === 'cookies.get'),
  'cookies vai ao hospedeiro (erro claro, sem TypeError)');
const porta = p1.janela.chrome.runtime.connect({ name: 'x' });
porta.disconnect();
let lancou = false;
try { porta.postMessage({}); } catch (e) { lancou = true; }
ok(lancou, 'postMessage apos disconnect lanca');
console.log(falhas === 0 ? 'PONTE OK' : falhas + ' falhas');
process.exit(falhas ? 1 : 0);
