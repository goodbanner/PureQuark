/* Main-world store APIs. Native owns origin checks, permissions and package commits. */
(() => {
  'use strict';
  const config = self.__PQ_STORE;
  try { delete self.__PQ_STORE; } catch (_) { /* The host may use a fixed property. */ }
  const origins = { chrome: 'https://chromewebstore.google.com', edge: 'https://microsoftedge.microsoft.com' };
  if (!config || self !== top || location.origin !== origins[config.store] ||
      typeof config.token !== 'string' || !/^[a-zA-Z0-9_-]{16,160}$/.test(config.token) ||
      typeof self.prompt !== 'function' || self.__PQ_STORE_RECEIVE) return;
  const token = config.token;
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  const documentId = Array.from(bytes, value => value.toString(16).padStart(2, '0')).join('');
  const nativePrompt = self.prompt.bind(self);
  const pending = new Map(), queued = [], installed = new Map();
  const events = new Map(), approvals = new Set();
  let sequence = 0, revision = -1, closed = false;
  const defer = action => Promise.resolve().then(action);
  const clone = value => value === undefined ? undefined : JSON.parse(JSON.stringify(value));
  const validId = value => typeof value === 'string' && /^[a-p]{32}$/.test(value);
  const chrome = self.chrome && typeof self.chrome === 'object' ? self.chrome : {};
  if (!self.chrome) Object.defineProperty(self, 'chrome', { value: chrome, configurable: false });
  const runtime = chrome.runtime || (chrome.runtime = {});
  function lastError(message, action) {
    const descriptor = Object.getOwnPropertyDescriptor(runtime, 'lastError');
    Object.defineProperty(runtime, 'lastError', { configurable: true, value: { message } });
    try { action(); } finally {
      if (descriptor) Object.defineProperty(runtime, 'lastError', descriptor);
      else delete runtime.lastError;
    }
  }
  function settle(entry, ok, value, message, code) {
    if (!entry) return;
    clearTimeout(entry.timer);
    defer(() => {
      if (entry.callback) {
        if (ok) entry.callback(...(entry.voidResult ? [] : [clone(value)]));
        else lastError(message || 'Store operation failed', () => entry.callback(...(entry.failureArgs || [])));
      } else if (ok) entry.resolve(entry.voidResult ? undefined : clone(value));
      else entry.reject(Object.assign(new Error(message || 'Store operation failed'), code ? { code } : {}));
    }).catch(error => { setTimeout(() => { throw error; }, 0); });
  }
  function local(callback, value, error, failureArgs) {
    if (callback !== undefined && typeof callback !== 'function') throw new TypeError('Callback must be a function');
    let resolve, reject;
    const promise = callback ? undefined : new Promise((yes, no) => { resolve = yes; reject = no; });
    settle({ callback, resolve, reject, failureArgs }, !error, value, error);
    return promise;
  }
  function removeQueued(id) {
    const index = queued.findIndex(request => request.id === id);
    if (index >= 0) queued.splice(index, 1);
  }
  function wake(payload) {
    const raw = nativePrompt('PureQuarkStore:' + token + ':' + JSON.stringify(payload), '');
    const ack = JSON.parse(raw || 'null');
    if (ack?.ok === false && ['NOT_READY', 'not_ready', 'navigation_pending'].includes(ack.code)) return;
    if (!ack || ack.ok !== true || (ack.request !== undefined && ack.request !== payload.id))
      throw Object.assign(new Error(ack?.error || 'Store transport unavailable'), { code: ack?.code });
  }
  function request(op, args, callback, options = {}) {
    if (callback !== undefined && typeof callback !== 'function') throw new TypeError('Callback must be a function');
    let resolve, reject;
    const promise = callback ? undefined : new Promise((yes, no) => { resolve = yes; reject = no; });
    const id = ++sequence;
    const entry = { callback, resolve, reject, ...options, op, args };
    if (closed || pending.size >= 64) {
      settle(entry, false, undefined, closed ? 'Store document is closed' : 'Too many store requests');
      return promise;
    }
    const payload = { v: 1, id, op, args: clone(args), document: documentId, store: config.store };
    if (JSON.stringify(payload).length > 1048576) {
      settle(entry, false, undefined, 'Store request is too large');
      return promise;
    }
    entry.timer = setTimeout(() => {
      if (!pending.delete(id)) return;
      removeQueued(id);
      settle(entry, false, undefined, 'Store operation timed out', 'timeout');
    }, options.install ? 600000 : 30000);
    pending.set(id, entry);
    queued.push(payload);
    try {
      // This is only a wakeup. Native drains the actual top-frame closure queue.
      wake(payload);
    } catch (error) {
      if (pending.delete(id)) {
        removeQueued(id);
        settle(entry, false, undefined, error.message || 'Store transport unavailable', error.code);
      }
    }
    if (op === 'connect') {
      // UC can report the previous URL briefly at document start. Retry wakeups,
      // never a native mutation, while the top-frame connection is being verified.
      let elapsed = 0;
      for (const delay of [25, 50, 100, 200, 400, 800, 400]) {
        elapsed += delay;
        setTimeout(() => {
          if (!closed && pending.has(id)) try { wake(payload); } catch (_) { /* The original deadline remains authoritative. */ }
        }, elapsed);
      }
    }
    return promise;
  }
  function event(name) {
    const listeners = new Set();
    const item = {
      addListener(listener) {
        if (typeof listener !== 'function') throw new TypeError('Listener must be a function');
        listeners.add(listener);
      },
      removeListener: listener => { listeners.delete(listener); },
      hasListener: listener => listeners.has(listener),
      hasListeners: () => listeners.size > 0,
      emit: args => defer(() => {
        for (const listener of Array.from(listeners)) {
          try { listener(...clone(args)); } catch (error) { setTimeout(() => { throw error; }, 0); }
        }
      })
    };
    events.set(name, item);
    const { emit, ...api } = item;
    return Object.freeze(api);
  }
  function info(value) {
    return value && typeof value === 'object' && validId(value.id) && typeof value.enabled === 'boolean' ? clone(value) : null;
  }
  function snapshot(value, notify = true) {
    if (!value || !Number.isSafeInteger(value.revision) || value.revision <= revision || !Array.isArray(value.installed)) return [];
    const next = new Map();
    for (const item of value.installed) {
      const safe = info(item);
      if (!safe || next.has(safe.id)) return [];
      next.set(safe.id, safe);
    }
    const changes = [];
    for (const [id, item] of next) {
      const old = installed.get(id);
      if (!old || old.version !== item.version) changes.push(['management.onInstalled', [item]]);
      else if (old.enabled !== item.enabled) changes.push(['management.on' + (item.enabled ? 'Enabled' : 'Disabled'), [item]]);
    }
    for (const id of installed.keys()) if (!next.has(id)) changes.push(['management.onUninstalled', [id]]);
    installed.clear();
    for (const [id, item] of next) installed.set(id, item);
    revision = value.revision;
    if (notify) for (const [name, args] of changes) events.get(name)?.emit(args);
    return changes;
  }
  const management = {};
  for (const name of ['onInstalled', 'onUninstalled', 'onEnabled', 'onDisabled']) management[name] = event('management.' + name);
  management.getAll = callback => request('management.getAll', [], callback);
  management.get = (id, callback) => validId(id) ? request('management.get', [id], callback) : local(callback, undefined, 'Invalid extension ID');
  management.setEnabled = (id, enabled, callback) => validId(id) && typeof enabled === 'boolean'
    ? request('management.setEnabled', [id, enabled], callback, { voidResult: true, install: true })
    : local(callback, undefined, 'Invalid extension ID or enabled value');
  management.uninstall = (id, options, callback) => {
    if (typeof options === 'function') { callback = options; options = {}; }
    // Edge's official ExtensionInstallHelper passes null for omitted options.
    if (options == null) options = {};
    if (!validId(id) || !options || typeof options !== 'object' || Array.isArray(options) ||
        (options.showConfirmDialog !== undefined && typeof options.showConfirmDialog !== 'boolean'))
      return local(callback, undefined, 'Invalid uninstall arguments');
    return request('management.uninstall', [id, { showConfirmDialog: options.showConfirmDialog !== false }], callback, { voidResult: true, install: true });
  };
  management.getPermissionWarningsById = (id, callback) => validId(id)
    ? request('management.getPermissionWarningsById', [id], callback) : local(callback, undefined, 'Invalid extension ID');
  chrome.management = management;
  const webstore = {};
  webstore.beginInstallWithManifest3 = (details, callback) => {
    if (!details || typeof details !== 'object' || !validId(details.id)) return local(callback, undefined, 'Invalid extension ID', ['invalid_id']);
    try {
      if (typeof details.manifest !== 'string' || details.manifest.length > 1048576) throw new Error();
      const manifest = JSON.parse(details.manifest);
      if (!manifest || typeof manifest !== 'object' || Array.isArray(manifest)) throw new Error();
    } catch (_) { return local(callback, undefined, 'Invalid extension manifest', ['manifest_error']); }
    return request('webstorePrivate.beginInstallWithManifest3', [details], callback,
      { install: true, failureArgs: ['unknown_error'] });
  };
  webstore.completeInstall = (id, callback) => {
    if (!validId(id)) return local(callback, undefined, 'Invalid extension ID');
    if (!approvals.has(id)) return local(callback, undefined, 'No approved installation for this document');
    approvals.delete(id);
    return request('webstorePrivate.completeInstall', [id], callback, { voidResult: true, install: true });
  };
  webstore.getExtensionStatus = (id, manifest, callback) => {
    if (typeof manifest === 'function') { callback = manifest; manifest = undefined; }
    if (!validId(id) || (manifest != null && typeof manifest !== 'string')) return local(callback, undefined, 'Invalid extension status arguments');
    return request('webstorePrivate.getExtensionStatus', manifest == null ? [id] : [id, manifest], callback);
  };
  // These are observations/capability limits, never installation acknowledgements.
  const query = (name, key, validate, transform = value => value) => {
    webstore[name] = callback => validate(config[key])
      ? local(callback, transform(config[key])) : request('webstorePrivate.' + name, [], callback);
  };
  query('getFullChromeVersion', 'version', value => typeof value === 'string' && /^\d+(?:\.\d+){3}$/.test(value), version => ({ version_number: version }));
  query('isInIncognitoMode', 'incognito', value => typeof value === 'boolean');
  query('getMV2DeprecationStatus', 'mv2DeprecationStatus', value => ['inactive', 'warning', 'soft_disable', 'hard_disable'].includes(value));
  query('getWebGLStatus', 'webglStatus', value => ['webgl_allowed', 'webgl_blocked'].includes(value));
  webstore.getReferrerChain = callback => local(callback, '');
  webstore.shouldShowEnterprisePromotionBanner = callback => local(callback, 'PROMOTION_TYPE_UNSPECIFIED');
  chrome.webstorePrivate = webstore;
  Object.defineProperty(self, '__PQ_STORE_DRAIN', { configurable: false, writable: false, value: supplied => {
    if (closed || supplied !== token || self !== top || location.origin !== origins[config.store]) return null;
    return JSON.stringify({ document: documentId, url: location.href, top: true, requests: queued.splice(0, queued.length) });
  } });
  Object.defineProperty(self, '__PQ_STORE_RECEIVE', { configurable: false, writable: false, value: (supplied, envelope) => {
    if (closed || supplied !== token || !envelope || envelope.document !== documentId || self !== top || location.origin !== origins[config.store]) return false;
    const previousRevision = revision;
    const changes = snapshot(envelope.snapshot);
    if (typeof envelope.event === 'string' && events.has(envelope.event) && Array.isArray(envelope.args)) {
      const name = envelope.event, args = envelope.args;
      const safe = name === 'management.onUninstalled' ? (validId(args[0]) ? args[0] : null) : info(args[0]);
      if (!safe) return false;
      const id = typeof safe === 'string' ? args[0] : safe.id;
      if (!envelope.snapshot) {
        if (name === 'management.onUninstalled') installed.delete(id);
        else installed.set(id, safe);
      }
      if ((!envelope.snapshot || revision !== previousRevision) &&
          !changes.some(([changed, values]) => changed === name && (values[0]?.id || values[0]) === id)) events.get(name).emit(args);
    }
    if (Number.isSafeInteger(envelope.id)) {
      const entry = pending.get(envelope.id);
      if (!entry) return false;
      pending.delete(envelope.id);
      removeQueued(envelope.id);
      let ok = envelope.ok === true, error = envelope.error, code = envelope.code;
      if (entry.op === 'webstorePrivate.beginInstallWithManifest3') {
        if (ok && !['', 'success'].includes(envelope.value)) { ok = false; error = 'Invalid install approval response'; }
        if (ok) approvals.add(entry.args[0].id);
        else entry.failureArgs = [typeof code === 'string' && /^[a-z_]+$/.test(code) ? code : 'unknown_error'];
      }
      settle(entry, ok, envelope.value, error, code);
    }
    return true;
  } });
  Object.defineProperty(self, '__PQ_STORE_META', { configurable: false, writable: false,
    value: Object.freeze({ store: config.store, version: config.version, edgeCompatibility: config.edgeCompatibility !== false }) });
  snapshot(config.snapshot || { revision: 0, installed: config.installed || [] }, false);
  addEventListener('pagehide', () => {
    closed = true;
    queued.length = 0;
    approvals.clear();
    for (const entry of pending.values()) settle(entry, false, undefined, 'Store document is closed');
    pending.clear();
  });
  addEventListener('pageshow', event => {
    if (!event.persisted || !closed || self !== top || location.origin !== origins[config.store]) return;
    closed = false;
    request('connect', [], () => {});
  });
  // API detection is ready before this first native wakeup or any page bundle runs.
  request('connect', [], () => {});
})();
