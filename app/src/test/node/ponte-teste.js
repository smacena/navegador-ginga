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
function novaPagina(config, extras) {
  const chamadas = [];
  const janela = Object.assign({
    GingaExt: {
      chamar(token, id, api, args) {
        chamadas.push({ token, id, api, args: JSON.parse(args) });
      },
    },
    __gingaExtConfig: config,
    location: { href: 'https://exemplo.com/' },
    addEventListener() {},
  }, extras || {});
  janela.window = janela;
  carregar(janela);
  return { janela, chamadas };
}
const base = {
  token: 'TOK1', id: 'abc', contexto: 'conteudo', sufixo: 'sfx1',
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
ok(p1.chamadas.some(c => c.api === '__pronto'),
  'hello __pronto ao hospedeiro');
ok(typeof p1.janela.__gingaExtResponder_sfx1 === 'function' &&
  !('__gingaExtResponder' in p1.janela),
  'responder so com sufixo do contexto');

// Metodo fora do subconjunto dentro de namespace alvo: nao
// quebra com TypeError, vai ao hospedeiro (lastError claro).
let quebrou = false;
try {
  p1.janela.chrome.tabs.metodoQueNaoExiste(1, () => {});
  p1.janela.chrome.storage.local.metodoQueNaoExiste(() => {});
  p1.janela.chrome.runtime.metodoQueNaoExiste(() => {});
} catch (e) { quebrou = true; }
ok(!quebrou, 'metodo desconhecido nao lanca TypeError');
ok(p1.chamadas.some(c => c.api === 'tabs.metodoQueNaoExiste'),
  'tabs.metodoQueNaoExiste no fio');
ok(p1.chamadas.some(
  c => c.api === 'storage.local.metodoQueNaoExiste'),
  'storage.local.metodoQueNaoExiste no fio');
ok(typeof p1.janela.chrome.tabs.onEventoInventado.addListener ===
  'function', 'evento desconhecido vira evento');
ok(p1.janela.chrome.tabs.then === undefined,
  'namespace nao finge Promise');
ok(p1.janela.chrome.tabGroups.TAB_GROUP_ID_NONE === -1,
  'constante existente passa intacta');

// Relato de erro para o diagnostico, com teto/dedupe.
p1.janela.__gingaExtReportarErro_sfx1('boom');
p1.janela.__gingaExtReportarErro_sfx1('boom');
ok(p1.chamadas.filter(c => c.api === '__erroJs').length === 1,
  'erro reportado uma vez (dedupe)');

// Matcher (trecho reaproveitado no bootstrap de document_start).
const trecho = fonte.slice(
  fonte.indexOf('// INICIO-MATCHER'), fonte.indexOf('// FIM-MATCHER'));
const matcher = new Function(trecho +
  '; return { casa: __gingaExtCasaPadrao, algum: __gingaExtCasaAlgum };')();
ok(matcher.casa('https://*.exemplo.com/*', 'https://a.exemplo.com/x'),
  'matcher subdominio');
ok(matcher.casa('https://*.exemplo.com/*', 'https://exemplo.com/x'),
  'matcher dominio nu');
ok(!matcher.casa('https://*.exemplo.com/*', 'https://outro.com/x'),
  'matcher recusa outro host');
ok(matcher.casa('*://*/*', 'http://qualquer.com/a?b=1'),
  'matcher todos os sites');
ok(!matcher.casa('*://*/*', 'file:///etc/passwd'),
  'matcher * nao casa file');
ok(matcher.casa('https://exemplo.com/app/*',
  'https://exemplo.com/app/pagina?x=1'), 'matcher caminho');
ok(!matcher.casa('https://exemplo.com/app/*',
  'https://exemplo.com/fora'), 'matcher recusa caminho');
ok(matcher.casa('<all_urls>', 'https://exemplo.com/'),
  'matcher all_urls');
ok(!matcher.algum(['https://a.com/*'], 'https://b.com/'),
  'matcher algum falso');

// Transporte por canal de mensagens (mundo isolado): envelope
// JSON com token, resposta e evento de volta pelo canal.
const enviados = [];
let ouvinteCanal = null;
const canalFalso = {
  postMessage(texto) { enviados.push(JSON.parse(texto)); },
  addEventListener(nome, fn) { ouvinteCanal = fn; },
};
const p2 = novaPagina({ ...base, sufixo: 'sfx2' },
  { GingaExtMsg: canalFalso, GingaExt: undefined });
ok(enviados.some(e => e.api === '__pronto' && e.token === 'TOK1'),
  'canal: pronto com token');
let resposta = null;
p2.janela.chrome.tabs.query({ active: true }, (r) => { resposta = r; });
const pedido = enviados.find(e => e.api === 'tabs.query');
ok(!!pedido, 'canal: tabs.query no envelope');
ouvinteCanal({ data: JSON.stringify({
  tipo: 'resposta', id: pedido.id,
  resultadoJson: '[{"id":7}]', erro: null,
}) });
ok(resposta && resposta[0].id === 7, 'canal: resposta entregue');
let eventoRecebido = null;
p2.janela.chrome.tabs.onCreated.addListener((aba) => {
  eventoRecebido = aba;
});
ouvinteCanal({ data: JSON.stringify({
  tipo: 'evento', nome: 'tabs.onCreated',
  dadosJson: '[{"id":9}]',
}) });
ok(eventoRecebido && eventoRecebido.id === 9,
  'canal: evento entregue');
ok(p2.chamadas.length === 0,
  'canal: interface antiga nao usada');

// Incremento 3: eventos e APIs de PC na ponte.
const p3 = novaPagina({ ...base, sufixo: 'sfx3' });
for (const nome of ['onMoved', 'onHighlighted', 'onDetached',
    'onAttached', 'onReplaced']) {
  ok(typeof p3.janela.chrome.tabs[nome].addListener === 'function',
    'tabs.' + nome + ' existe');
}
ok(typeof p3.janela.chrome.tabGroups.onMoved.addListener ===
  'function', 'tabGroups.onMoved existe');
p3.janela.chrome.tabs.move(3, { index: 0 }, () => {});
ok(p3.chamadas.some(c => c.api === 'tabs.move' &&
  c.args[0] === 3 && c.args[1].index === 0), 'tabs.move no fio');
p3.janela.chrome.tabs.reload(() => {});
ok(p3.chamadas.some(c => c.api === 'tabs.reload'),
  'tabs.reload no fio');
p3.janela.chrome.tabs.goBack(2, () => {});
ok(p3.chamadas.some(c => c.api === 'tabs.goBack'),
  'tabs.goBack no fio');
p3.janela.chrome.tabGroups.move(1, { index: -1 }, () => {});
ok(p3.chamadas.some(c => c.api === 'tabGroups.move'),
  'tabGroups.move no fio');
ok(p3.janela.chrome.windows.WINDOW_ID_CURRENT === -2,
  'windows.WINDOW_ID_CURRENT');
p3.janela.chrome.windows.create(
  { url: 'https://exemplo.com/', type: 'popup', width: 800 },
  () => {});
ok(p3.chamadas.some(c => c.api === 'windows.create' &&
  c.args[0].width === 800), 'windows.create no fio');
p3.janela.chrome.windows.getCurrent({ populate: true }, () => {});
ok(p3.chamadas.some(c => c.api === 'windows.getCurrent'),
  'windows.getCurrent no fio');
let eventoMovido = null;
p3.janela.chrome.tabs.onMoved.addListener((id, info) => {
  eventoMovido = [id, info];
});
p3.janela.__gingaExtEvento_sfx3('tabs.onMoved',
  JSON.stringify([7, { windowId: 1, fromIndex: 0, toIndex: 2 }]));
ok(eventoMovido && eventoMovido[0] === 7 &&
  eventoMovido[1].toIndex === 2, 'tabs.onMoved entregue');
let menuClicado = null;
p3.janela.chrome.contextMenus.onClicked.addListener((info, aba) => {
  menuClicado = [info, aba];
});
p3.janela.__gingaExtEvento_sfx3('contextMenus.onClicked',
  JSON.stringify([{ menuItemId: 'x', pageUrl: 'https://a.com/' },
    { id: 3 }]));
ok(menuClicado && menuClicado[0].menuItemId === 'x' &&
  menuClicado[1].id === 3, 'contextMenus.onClicked entregue');
let suspenso = false;
p3.janela.chrome.runtime.onSuspend.addListener(() => {
  suspenso = true;
});
p3.janela.__gingaExtEvento_sfx3('runtime.onSuspend', '[]');
ok(suspenso, 'runtime.onSuspend entregue');

// Incremento 4: ciclo de vida do fundo (acordar por evento).
let startup = false;
p3.janela.chrome.runtime.onStartup.addListener(() => {
  startup = true;
});
p3.janela.__gingaExtEvento_sfx3('runtime.onStartup', '[]');
ok(startup, 'runtime.onStartup entregue');
let instalado = null;
p3.janela.chrome.runtime.onInstalled.addListener((detalhes) => {
  instalado = detalhes;
});
p3.janela.__gingaExtEvento_sfx3('runtime.onInstalled',
  JSON.stringify([{ reason: 'update', previousVersion: '1.0' }]));
ok(instalado && instalado.reason === 'update' &&
  instalado.previousVersion === '1.0',
  'runtime.onInstalled update entregue');
let alarmeRecebido = null;
p3.janela.chrome.alarms.onAlarm.addListener((alarme) => {
  alarmeRecebido = alarme;
});
p3.janela.__gingaExtEvento_sfx3('alarms.onAlarm',
  JSON.stringify([{ name: 'pulso', scheduledTime: 123,
    periodInMinutes: 30 }]));
ok(alarmeRecebido && alarmeRecebido.name === 'pulso' &&
  alarmeRecebido.periodInMinutes === 30,
  'alarms.onAlarm entregue apos acordar');
p3.janela.chrome.alarms.create('pulso', { periodInMinutes: 30 });
ok(p3.chamadas.some(c => c.api === 'alarms.create'),
  'alarms.create no fio');
let portaConectada = null;
p3.janela.chrome.runtime.onConnect.addListener((porta) => {
  portaConectada = porta;
});
p3.janela.__gingaExtEvento_sfx3('__novaPorta',
  JSON.stringify(['porta-1', 'longa', { id: 'ext' }]));
ok(portaConectada && portaConectada.name === 'longa',
  'runtime.onConnect entregue apos acordar');
let portaDesconectou = false;
portaConectada.onDisconnect.addListener(() => {
  portaDesconectou = true;
});
p3.janela.__gingaExtEvento_sfx3('__portaDesconectada',
  JSON.stringify(['porta-1', null]));
ok(portaDesconectou, 'porta onDisconnect entregue no sono');
let mensagemAcordou = null;
p3.janela.chrome.runtime.onMessage.addListener((msg) => {
  mensagemAcordou = msg;
});
p3.janela.__gingaExtEvento_sfx3('runtime.onMessage',
  JSON.stringify([{ tipo: 'ping' }, { id: 'ext' },
    { __idMensagem: 'm1' }]));
ok(mensagemAcordou && mensagemAcordou.tipo === 'ping',
  'runtime.onMessage entregue apos acordar');

// Incremento 5: regressao do alvo na ponte (APIs/eventos que
// a extensao oficial usa; fora do subconjunto, erro claro).
const p5 = novaPagina({ ...base, sufixo: 'sfx5' });
for (const [ns, metodo] of [
  ['debugger', 'attach'], ['debugger', 'detach'],
  ['debugger', 'sendCommand'], ['debugger', 'getTargets'],
  ['scripting', 'executeScript'], ['scripting', 'insertCSS'],
  ['tabs', 'captureVisibleTab'], ['sidePanel', 'open'],
  ['sidePanel', 'setOptions'],
  ['declarativeNetRequest', 'updateDynamicRules'],
  ['webNavigation', 'getAllFrames'],
  ['contextMenus', 'create'], ['alarms', 'create'],
]) {
  ok(typeof p5.janela.chrome[ns][metodo] === 'function',
    'alvo: chrome.' + ns + '.' + metodo + ' existe');
}
for (const [ns, evento] of [
  ['debugger', 'onEvent'], ['debugger', 'onDetach'],
  ['runtime', 'onInstalled'], ['runtime', 'onStartup'],
  ['runtime', 'onMessage'], ['runtime', 'onConnect'],
  ['tabs', 'onCreated'], ['tabs', 'onUpdated'],
  ['tabs', 'onRemoved'], ['tabs', 'onActivated'],
  ['webNavigation', 'onCompleted'],
  ['webNavigation', 'onHistoryStateUpdated'],
  ['storage', 'onChanged'], ['alarms', 'onAlarm'],
  ['contextMenus', 'onClicked'], ['action', 'onClicked'],
]) {
  ok(p5.janela.chrome[ns] && p5.janela.chrome[ns][evento] &&
    typeof p5.janela.chrome[ns][evento].addListener === 'function',
    'alvo: evento ' + ns + '.' + evento + ' existe');
}
let eventoCdp = null;
p5.janela.chrome.debugger.onEvent.addListener((fonte, metodo) => {
  eventoCdp = [fonte, metodo];
});
p5.janela.__gingaExtEvento_sfx5('debugger.onEvent',
  JSON.stringify([{ tabId: 4 }, 'Page.loadEventFired', {}]));
ok(eventoCdp && eventoCdp[0].tabId === 4 &&
  eventoCdp[1] === 'Page.loadEventFired',
  'alvo: debugger.onEvent entregue');
let desanexou = null;
p5.janela.chrome.debugger.onDetach.addListener((fonte, motivo) => {
  desanexou = [fonte, motivo];
});
p5.janela.__gingaExtEvento_sfx5('debugger.onDetach',
  JSON.stringify([{ tabId: 4 }, 'target_closed']));
ok(desanexou && desanexou[1] === 'target_closed',
  'alvo: debugger.onDetach entregue');
p5.janela.chrome.debugger.sendCommand(
  { tabId: 4 }, 'Page.navigate', { url: 'https://exemplo.com/' },
  () => {});
ok(p5.chamadas.some(c => c.api === 'debugger.sendCommand' &&
  c.args[1] === 'Page.navigate'),
  'alvo: debugger.sendCommand no fio');
p5.janela.chrome.runtime.connectNative('com.exemplo.host');
ok(p5.chamadas.some(c => c.api === 'runtime.connectNative'),
  'alvo: connectNative vai ao hospedeiro (erro honesto)');
ok(p5.janela.chrome.runtime.getManifest().name === 'Eco',
  'alvo: runtime.getManifest');

console.log(falhas === 0 ? 'PONTE OK' : falhas + ' falhas');
process.exit(falhas ? 1 : 0);
