// Ponte chrome.* do hospedeiro de extensoes do Navegador do Ginga.
//
// Injetada ANTES do script da extensao em cada contexto (fundo,
// painel lateral, popup, content script). Fala com o Kotlin pela
// interface GingaExt (metodo chamar com token da injecao) e
// recebe respostas/eventos por funcoes globais que o hospedeiro
// chama via evaluateJavascript.
//
// Alvo: subconjunto que a extensao oficial do Muse declara
// publicamente (debugger, scripting, tabs, tabGroups,
// webNavigation, sidePanel, nativeMessaging,
// declarativeNetRequest, storage, alarms, contextMenus,
// management opcional). API fora do subconjunto responde
// lastError claro em vez de fingir que funcionou.
//
// O token fica numa clausura: script da pagina nao le o token.
// Mesmo assim, content script roda no mundo principal do
// WebView (sem isolated world) — limite declarado do
// incremento 1; ver docs/EXTENSAO-MUSE.md.
(function () {
  'use strict';
  var config = window.__gingaExtConfig || {};
  // Token nao fica em global legivel pela pagina — nem na
  // reinjecao (segunda fase/extensao na mesma pagina).
  try { delete window.__gingaExtConfig; } catch (e) {
    window.__gingaExtConfig = undefined;
  }
  if (window.__gingaExtPonteAtiva) return; // reinjecao
  window.__gingaExtPonteAtiva = true;
  var token = config.token || '';
  var contexto = config.contexto || 'fundo';
  var idExtensao = config.id || '';
  var manifesto = config.manifesto || {};
  var proximoCallback = 1;
  var pendentes = {};
  var ouvintes = {}; // nome do evento -> [funcoes]
  var portas = {}; // id da porta -> objeto porta

  function chamar(api, args, callback) {
    var id = proximoCallback++;
    if (callback) pendentes[id] = callback;
    var falhaChamada = null;
    try {
      window.GingaExt.chamar(token, id, api, JSON.stringify(args || []));
    } catch (e) {
      falhaChamada = String(e);
      delete pendentes[id];
      if (callback) {
        chrome.runtime.lastError = { message: falhaChamada };
        try { callback(undefined); } finally {
          chrome.runtime.lastError = undefined;
        }
      }
    }
    // Suporte a Promise (MV3): sem callback, devolve Promise.
    if (!callback) {
      return new Promise(function (resolve, reject) {
        pendentes[id] = function (valor) {
          if (chrome.runtime.lastError) {
            reject(new Error(chrome.runtime.lastError.message));
          } else {
            resolve(valor);
          }
        };
        if (falhaChamada) {
          delete pendentes[id];
          reject(new Error(falhaChamada));
        }
      });
    }
    return undefined;
  }

  window.__gingaExtResponder = function (id, resultadoJson, erro) {
    var callback = pendentes[id];
    delete pendentes[id];
    if (!callback) return;
    var valor;
    try { valor = resultadoJson ? JSON.parse(resultadoJson) : undefined; }
    catch (e) { valor = undefined; }
    if (erro) chrome.runtime.lastError = { message: erro };
    try { callback(valor); } finally {
      chrome.runtime.lastError = undefined;
    }
  };

  window.__gingaExtEvento = function (nome, dadosJson) {
    var dados;
    try { dados = dadosJson ? JSON.parse(dadosJson) : []; }
    catch (e) { dados = []; }
    if (nome === '__portaMensagem') {
      var porta = portas[dados[0]];
      if (porta) porta._entregar(dados[1]);
      return;
    }
    if (nome === '__portaDesconectada') {
      var p2 = portas[dados[0]];
      if (p2) { p2._desconectar(dados[1]); delete portas[dados[0]]; }
      return;
    }
    if (nome === '__novaPorta') {
      var nova = criarPorta(dados[0], dados[1], dados[2]);
      disparar('runtime.onConnect', [nova]);
      return;
    }
    disparar(nome, dados);
  };

  function disparar(nome, args) {
    var lista = ouvintes[nome] || [];
    var respostas = [];
    lista.slice().forEach(function (fn) {
      try {
        var retorno = fn.apply(null, args.concat([function (resposta) {
          respostas.push(resposta);
        }]));
        if (retorno === true) respostas.push('__assincrono__');
      } catch (e) { /* ouvinte quebrado nao derruba os outros */ }
    });
    return respostas;
  }

  function avisarOuvintes() {
    var total = (ouvintes['runtime.onMessage'] || []).length;
    try {
      window.GingaExt.chamar(
        token, 0, '__ouvintes', JSON.stringify([total])
      );
    } catch (e) {}
  }
  function evento(nome) {
    return {
      addListener: function (fn) {
        (ouvintes[nome] = ouvintes[nome] || []).push(fn);
        if (nome === 'runtime.onMessage') avisarOuvintes();
      },
      removeListener: function (fn) {
        var lista = ouvintes[nome] || [];
        var i = lista.indexOf(fn);
        if (i >= 0) lista.splice(i, 1);
        if (nome === 'runtime.onMessage') avisarOuvintes();
      },
      hasListener: function (fn) {
        return (ouvintes[nome] || []).indexOf(fn) >= 0;
      },
      hasListeners: function () {
        return (ouvintes[nome] || []).length > 0;
      }
    };
  }

  function criarPorta(idPorta, nome, remetente) {
    var ouvintesMensagem = [];
    var ouvintesDesconexao = [];
    var porta = {
      name: nome || '',
      sender: remetente || undefined,
      error: undefined,
      onMessage: {
        addListener: function (fn) { ouvintesMensagem.push(fn); },
        removeListener: function (fn) {
          var i = ouvintesMensagem.indexOf(fn);
          if (i >= 0) ouvintesMensagem.splice(i, 1);
        }
      },
      onDisconnect: {
        addListener: function (fn) { ouvintesDesconexao.push(fn); },
        removeListener: function (fn) {
          var i = ouvintesDesconexao.indexOf(fn);
          if (i >= 0) ouvintesDesconexao.splice(i, 1);
        }
      },
      postMessage: function (mensagem) {
        if (porta._desconectada) {
          throw new Error(
            'Attempting to use a disconnected port object'
          );
        }
        chamar('__portaPostar', [idPorta, mensagem], null);
      },
      disconnect: function () {
        porta._desconectada = true;
        chamar('__portaDesconectar', [idPorta], null);
        delete portas[idPorta];
      },
      _entregar: function (mensagem) {
        ouvintesMensagem.slice().forEach(function (fn) {
          try { fn(mensagem, porta); } catch (e) {}
        });
      },
      _desconectar: function (erro) {
        porta._desconectada = true;
        if (erro) porta.error = { message: erro };
        ouvintesDesconexao.slice().forEach(function (fn) {
          try { fn(porta); } catch (e) {}
        });
      }
    };
    portas[idPorta] = porta;
    return porta;
  }

  // Mensagem com resposta: o hospedeiro espera o sendResponse
  // (sincrono ou com retorno true). Implementado via evento
  // especial que devolve pelo canal __responderMensagem.
  var originalDisparar = disparar;
  disparar = function (nome, args) {
    if (nome === 'runtime.onMessage' && args.length >= 3 &&
        typeof args[2] === 'object' && args[2] && args[2].__idMensagem) {
      var idMensagem = args[2].__idMensagem;
      var respondido = false;
      var sendResponse = function (resposta) {
        if (respondido) return;
        respondido = true;
        chamar('__responderMensagem', [idMensagem, resposta], null);
      };
      var lista = ouvintes[nome] || [];
      if (lista.length === 0) {
        chamar('__responderMensagem',
          [idMensagem, { __semOuvinte: true }], null);
        return [];
      }
      var assincrono = false;
      lista.slice().forEach(function (fn) {
        try {
          if (fn(args[0], args[1], sendResponse) === true) {
            assincrono = true;
          }
        } catch (e) {}
      });
      if (!assincrono && !respondido) {
        chamar('__responderMensagem', [idMensagem, null], null);
      }
      return [];
    }
    return originalDisparar(nome, args);
  };

  function areaStorage(nome) {
    return {
      get: function (pedido, callback) {
        if (typeof pedido === 'function') {
          callback = pedido; pedido = null;
        }
        return chamar('storage.' + nome + '.get', [pedido], callback);
      },
      set: function (itens, callback) {
        return chamar('storage.' + nome + '.set', [itens], callback);
      },
      remove: function (chaves, callback) {
        return chamar('storage.' + nome + '.remove', [chaves], callback);
      },
      clear: function (callback) {
        return chamar('storage.' + nome + '.clear', [], callback);
      },
      getBytesInUse: function (chaves, callback) {
        if (typeof chaves === 'function') {
          callback = chaves; chaves = null;
        }
        return chamar('storage.' + nome + '.getBytesInUse', [chaves], callback);
      },
      onChanged: evento('storage.onChanged')
    };
  }

  var chrome = {
    runtime: {
      id: idExtensao,
      lastError: undefined,
      getManifest: function () { return manifesto; },
      getURL: function (caminho) {
        return 'https://' + idExtensao +
          '.extensao.ginga.local/' + String(caminho).replace(/^\//, '');
      },
      sendMessage: function () {
        var args = Array.prototype.slice.call(arguments);
        var callback = null;
        if (typeof args[args.length - 1] === 'function') {
          callback = args.pop();
        }
        // sendMessage(mensagem) ou sendMessage(id, mensagem)
        if (args.length >= 2 && args[0] !== idExtensao) {
          var erroId = 'Could not establish connection. ' +
            'Receiving end does not exist.';
          if (callback) {
            chrome.runtime.lastError = { message: erroId };
            try { callback(undefined); } finally {
              chrome.runtime.lastError = undefined;
            }
            return undefined;
          }
          return Promise.reject(new Error(erroId));
        }
        var mensagem = args.length >= 2 ? args[1] : args[0];
        return chamar('runtime.sendMessage', [mensagem], callback);
      },
      connect: function (opcoes) {
        var nome = (opcoes && opcoes.name) || '';
        var idPorta = 'p-' + contexto + '-' + Math.random().toString(36).slice(2) + '-' + (proximoCallback++);
        var porta = criarPorta(idPorta, nome, undefined);
        chamar('runtime.connect', [idPorta, nome], null);
        return porta;
      },
      connectNative: function (nomeHost) {
        var idPorta = 'p-' + contexto + '-' + Math.random().toString(36).slice(2) + '-' + (proximoCallback++);
        var porta = criarPorta(idPorta, nomeHost, undefined);
        chamar('runtime.connectNative', [idPorta, nomeHost], null);
        return porta;
      },
      sendNativeMessage: function (nomeHost, mensagem, callback) {
        return chamar('runtime.sendNativeMessage',
          [nomeHost, mensagem], callback);
      },
      onMessage: evento('runtime.onMessage'),
      onConnect: evento('runtime.onConnect'),
      onInstalled: evento('runtime.onInstalled'),
      onStartup: evento('runtime.onStartup'),
      onSuspend: evento('runtime.onSuspend'),
      reload: function () { chamar('runtime.reload', [], null); },
      openOptionsPage: function (callback) {
        return chamar('runtime.openOptionsPage', [], callback);
      }
    },
    tabs: {
      query: function (consulta, callback) {
        return chamar('tabs.query', [consulta || {}], callback);
      },
      create: function (propriedades, callback) {
        return chamar('tabs.create', [propriedades || {}], callback);
      },
      remove: function (ids, callback) {
        return chamar('tabs.remove', [ids], callback);
      },
      update: function () {
        var args = Array.prototype.slice.call(arguments);
        var callback = null;
        if (typeof args[args.length - 1] === 'function') {
          callback = args.pop();
        }
        return chamar('tabs.update', args, callback);
      },
      get: function (id, callback) {
        return chamar('tabs.get', [id], callback);
      },
      getCurrent: function (callback) {
        return chamar('tabs.getCurrent', [], callback);
      },
      sendMessage: function (idAba, mensagem, opcoes, callback) {
        if (typeof opcoes === 'function') {
          callback = opcoes; opcoes = null;
        }
        return chamar('tabs.sendMessage', [idAba, mensagem], callback);
      },
      connect: function (idAba, opcoes) {
        var nome = (opcoes && opcoes.name) || '';
        var idPorta = 'p-' + contexto + '-' + Math.random().toString(36).slice(2) + '-' + (proximoCallback++);
        var porta = criarPorta(idPorta, nome, undefined);
        chamar('tabs.connect', [idPorta, idAba, nome], null);
        return porta;
      },
      captureVisibleTab: function () {
        var args = Array.prototype.slice.call(arguments);
        var callback = null;
        if (typeof args[args.length - 1] === 'function') {
          callback = args.pop();
        }
        return chamar('tabs.captureVisibleTab', args, callback);
      },
      group: function (opcoes, callback) {
        return chamar('tabs.group', [opcoes || {}], callback);
      },
      ungroup: function (ids, callback) {
        return chamar('tabs.ungroup', [ids], callback);
      },
      onCreated: evento('tabs.onCreated'),
      onRemoved: evento('tabs.onRemoved'),
      onUpdated: evento('tabs.onUpdated'),
      onActivated: evento('tabs.onActivated')
    },
    tabGroups: {
      TAB_GROUP_ID_NONE: -1,
      query: function (consulta, callback) {
        return chamar('tabGroups.query', [consulta || {}], callback);
      },
      get: function (id, callback) {
        return chamar('tabGroups.get', [id], callback);
      },
      update: function (id, propriedades, callback) {
        return chamar('tabGroups.update', [id, propriedades || {}], callback);
      },
      onCreated: evento('tabGroups.onCreated'),
      onUpdated: evento('tabGroups.onUpdated'),
      onRemoved: evento('tabGroups.onRemoved')
    },
    scripting: {
      executeScript: function (injecao, callback) {
        // func nao serializa: manda o fonte, hospedeiro avalia
        // com os args no frame principal.
        var copia = {};
        Object.keys(injecao || {}).forEach(function (k) {
          copia[k] = injecao[k];
        });
        if (typeof copia.func === 'function') {
          copia.__funcFonte = copia.func.toString();
          delete copia.func;
        }
        return chamar('scripting.executeScript', [copia], callback);
      },
      insertCSS: function (injecao, callback) {
        return chamar('scripting.insertCSS', [injecao || {}], callback);
      },
      removeCSS: function (injecao, callback) {
        return chamar('scripting.removeCSS', [injecao || {}], callback);
      }
    },
    storage: {
      local: areaStorage('local'),
      session: areaStorage('session'),
      sync: areaStorage('sync'),
      onChanged: evento('storage.onChanged')
    },
    alarms: {
      create: function () {
        var args = Array.prototype.slice.call(arguments);
        var callback = null;
        if (typeof args[args.length - 1] === 'function') {
          callback = args.pop();
        }
        return chamar('alarms.create', args, callback);
      },
      get: function (nome, callback) {
        if (typeof nome === 'function') { callback = nome; nome = ''; }
        return chamar('alarms.get', [nome || ''], callback);
      },
      getAll: function (callback) {
        return chamar('alarms.getAll', [], callback);
      },
      clear: function (nome, callback) {
        if (typeof nome === 'function') { callback = nome; nome = ''; }
        return chamar('alarms.clear', [nome || ''], callback);
      },
      clearAll: function (callback) {
        return chamar('alarms.clearAll', [], callback);
      },
      onAlarm: evento('alarms.onAlarm')
    },
    sidePanel: {
      setOptions: function (opcoes, callback) {
        return chamar('sidePanel.setOptions', [opcoes || {}], callback);
      },
      getOptions: function (opcoes, callback) {
        return chamar('sidePanel.getOptions', [opcoes || {}], callback);
      },
      open: function (opcoes, callback) {
        return chamar('sidePanel.open', [opcoes || {}], callback);
      },
      setPanelBehavior: function (comportamento, callback) {
        return chamar('sidePanel.setPanelBehavior',
          [comportamento || {}], callback);
      },
      getPanelBehavior: function (callback) {
        return chamar('sidePanel.getPanelBehavior', [], callback);
      }
    },
    action: {
      onClicked: evento('action.onClicked'),
      setBadgeText: function (detalhes, callback) {
        return chamar('action.setBadgeText', [detalhes || {}], callback);
      },
      setBadgeBackgroundColor: function (detalhes, callback) {
        return chamar('action.setBadgeBackgroundColor',
          [detalhes || {}], callback);
      },
      setTitle: function (detalhes, callback) {
        return chamar('action.setTitle', [detalhes || {}], callback);
      },
      setPopup: function (detalhes, callback) {
        return chamar('action.setPopup', [detalhes || {}], callback);
      }
    },
    webNavigation: {
      onBeforeNavigate: evento('webNavigation.onBeforeNavigate'),
      onCommitted: evento('webNavigation.onCommitted'),
      onCompleted: evento('webNavigation.onCompleted'),
      onHistoryStateUpdated: evento('webNavigation.onHistoryStateUpdated'),
      onReferenceFragmentUpdated:
        evento('webNavigation.onReferenceFragmentUpdated'),
      onErrorOccurred: evento('webNavigation.onErrorOccurred'),
      getFrame: function (detalhes, callback) {
        return chamar('webNavigation.getFrame', [detalhes || {}], callback);
      },
      getAllFrames: function (detalhes, callback) {
        return chamar('webNavigation.getAllFrames',
          [detalhes || {}], callback);
      }
    },
    contextMenus: {
      create: function (propriedades, callback) {
        return chamar('contextMenus.create',
          [propriedades || {}], callback);
      },
      update: function (id, propriedades, callback) {
        return chamar('contextMenus.update',
          [id, propriedades || {}], callback);
      },
      remove: function (id, callback) {
        return chamar('contextMenus.remove', [id], callback);
      },
      removeAll: function (callback) {
        return chamar('contextMenus.removeAll', [], callback);
      },
      onClicked: evento('contextMenus.onClicked')
    },
    declarativeNetRequest: {
      updateDynamicRules: function (opcoes, callback) {
        return chamar('declarativeNetRequest.updateDynamicRules',
          [opcoes || {}], callback);
      },
      getDynamicRules: function (callback) {
        return chamar('declarativeNetRequest.getDynamicRules', [], callback);
      },
      updateSessionRules: function (opcoes, callback) {
        return chamar('declarativeNetRequest.updateSessionRules',
          [opcoes || {}], callback);
      },
      getSessionRules: function (callback) {
        return chamar('declarativeNetRequest.getSessionRules', [], callback);
      }
    },
    debugger: {
      attach: function (alvo, versao, callback) {
        return chamar('debugger.attach', [alvo, versao], callback);
      },
      detach: function (alvo, callback) {
        return chamar('debugger.detach', [alvo], callback);
      },
      sendCommand: function (alvo, metodo, params, callback) {
        if (typeof params === 'function') {
          callback = params; params = null;
        }
        return chamar('debugger.sendCommand',
          [alvo, metodo, params], callback);
      },
      getTargets: function (callback) {
        return chamar('debugger.getTargets', [], callback);
      },
      onEvent: evento('debugger.onEvent'),
      onDetach: evento('debugger.onDetach')
    },
    management: {
      getSelf: function (callback) {
        return chamar('management.getSelf', [], callback);
      },
      getAll: function (callback) {
        return chamar('management.getAll', [], callback);
      }
    },
    permissions: {
      contains: function (permissoes, callback) {
        return chamar('permissions.contains',
          [permissoes || {}], callback);
      },
      getAll: function (callback) {
        return chamar('permissions.getAll', [], callback);
      },
      request: function (permissoes, callback) {
        return chamar('permissions.request',
          [permissoes || {}], callback);
      },
      remove: function (permissoes, callback) {
        return chamar('permissions.remove',
          [permissoes || {}], callback);
      }
    },
    i18n: {
      getMessage: function (nome, substituicoes) {
        var texto = (config.mensagensI18n || {})[nome] || '';
        var subs = substituicoes == null ? []
          : (Array.isArray(substituicoes)
            ? substituicoes : [substituicoes]);
        return texto.replace(/\$(\d)/g, function (_, d) {
          var v = subs[Number(d) - 1];
          return v == null ? '' : String(v);
        });
      },
      getUILanguage: function () { return config.idioma || 'pt-BR'; }
    }
  };

  // APIs fora do alvo: objeto presente, metodo responde erro
  // claro (melhor que undefined quebrando o service worker).
  ['cookies', 'identity', 'downloads', 'notifications', 'offscreen',
   'history', 'bookmarks', 'webRequest', 'declarativeContent',
   'browsingData', 'windows', 'sessions', 'topSites', 'readingList',
   'commands', 'omnibox', 'power', 'idle', 'tts', 'search',
   'pageCapture', 'proxy', 'privacy', 'contentSettings',
   'fontSettings', 'gcm', 'instanceID', 'platformKeys',
   'enterprise', 'certificateProvider', 'documentScan',
   'fileSystemProvider', 'networking', 'vpnProvider', 'wallpaper',
   'webAuthenticationProxy', 'devtools', 'accessibilityFeatures',
   'system', 'loginState', 'fileBrowserHandler'
  ].forEach(function (nome) {
    if (chrome[nome]) return;
    chrome[nome] = new Proxy({}, {
      get: function (alvo, propriedade) {
        if (typeof propriedade !== 'string') return undefined;
        if (propriedade.indexOf('on') === 0) return evento(nome + '.' + propriedade);
        return function () {
          var args = Array.prototype.slice.call(arguments);
          var callback = null;
          if (typeof args[args.length - 1] === 'function') {
            callback = args.pop();
          }
          return chamar(nome + '.' + propriedade, args, callback);
        };
      }
    });
  });

  // Ambiente de service worker emulado na WebView de fundo:
  // self, importScripts sincrono via hospedeiro nao existe;
  // fetch passa pela rede do WebView (origem falsa https).
  if (contexto === 'fundo') {
    window.self = window;
    if (!window.clients) {
      window.clients = {
        claim: function () { return Promise.resolve(); },
        matchAll: function () { return Promise.resolve([]); }
      };
    }
    if (!window.registration) {
      window.registration = { scope: chrome.runtime.getURL('') };
    }
  }

  try {
    Object.defineProperty(window, 'chrome', {
      value: chrome, writable: true, configurable: true
    });
  } catch (e) {
    window.chrome = chrome;
  }
  window.__gingaExtContexto = contexto;
})();
