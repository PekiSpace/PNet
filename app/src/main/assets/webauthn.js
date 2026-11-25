// PekiWeb – vlastní WebAuthn: navigator.credentials.create/get pro „public-key“ jde do aplikace (PekiKey),
// která mluví s bezpečnostním klíčem přes NFC nebo USB (CTAP2). Jen hlavní rámec, jen https.
(function () {
  if (window.top !== window || !window.PekiKey || !window.navigator || !navigator.credentials) return;
  var bridge = window.PekiKey;
  var post = bridge.postMessage.bind(bridge);
  var waiting = {}, seq = 0;
  bridge.addEventListener('message', function (ev) {
    var r;
    try { r = JSON.parse(ev.data); } catch (e) { return; }
    var w = waiting[r.id];
    if (!w) return;
    delete waiting[r.id];
    if (r.error) w.reject(new DOMException(r.message || r.error, r.error));
    else w.resolve(r);
  });

  function b64(buf) {
    var b = buf instanceof ArrayBuffer ? new Uint8Array(buf) : new Uint8Array(buf.buffer, buf.byteOffset, buf.byteLength);
    var s = '';
    for (var i = 0; i < b.length; i++) s += String.fromCharCode(b[i]);
    return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  }
  function unb64(s) {
    s = s.replace(/-/g, '+').replace(/_/g, '/');
    while (s.length % 4) s += '=';
    var bin = atob(s), a = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) a[i] = bin.charCodeAt(i);
    return a.buffer;
  }
  // BufferSource → {"$b": base64url}, zbytek beze změny
  function ser(o) {
    if (o === null || o === undefined) return null;
    if (o instanceof ArrayBuffer || ArrayBuffer.isView(o)) return { $b: b64(o) };
    if (Array.isArray(o)) return o.map(ser);
    if (typeof o === 'object') {
      var out = {};
      for (var k in o) { if (typeof o[k] !== 'function') out[k] = ser(o[k]); }
      return out;
    }
    return o;
  }
  function def(o, props) {
    for (var k in props) Object.defineProperty(o, k, { value: props[k], enumerable: true, configurable: true });
  }
  function call(kind, pk, signal) {
    return new Promise(function (resolve, reject) {
      if (signal && signal.aborted) { reject(new DOMException('Aborted', 'AbortError')); return; }
      var id = ++seq;
      waiting[id] = { resolve: resolve, reject: reject };
      if (signal) signal.addEventListener('abort', function () {
        if (!waiting[id]) return;
        delete waiting[id];
        post(JSON.stringify({ id: id, kind: 'abort' }));
        reject(new DOMException('Aborted', 'AbortError'));
      });
      var opts;
      try { opts = ser(pk); } catch (e) { delete waiting[id]; reject(new DOMException('Bad options', 'TypeError')); return; }
      post(JSON.stringify({ id: id, kind: kind, options: opts }));
    });
  }

  function credential(r, kind) {
    var resp;
    if (kind === 'create') {
      resp = Object.create(window.AuthenticatorAttestationResponse ? AuthenticatorAttestationResponse.prototype : Object.prototype);
      def(resp, { clientDataJSON: unb64(r.clientDataJSON), attestationObject: unb64(r.attestationObject) });
      def(resp, {
        getTransports: function () { return r.transports.slice(); },
        getAuthenticatorData: function () { return unb64(r.authenticatorData); },
        getPublicKey: function () { return r.publicKey ? unb64(r.publicKey) : null; },
        getPublicKeyAlgorithm: function () { return r.publicKeyAlgorithm; }
      });
    } else {
      resp = Object.create(window.AuthenticatorAssertionResponse ? AuthenticatorAssertionResponse.prototype : Object.prototype);
      def(resp, {
        clientDataJSON: unb64(r.clientDataJSON),
        authenticatorData: unb64(r.authenticatorData),
        signature: unb64(r.signature),
        userHandle: r.userHandle ? unb64(r.userHandle) : null
      });
    }
    var c = Object.create(window.PublicKeyCredential ? PublicKeyCredential.prototype : Object.prototype);
    def(c, { id: r.credentialId, rawId: unb64(r.credentialId), type: 'public-key', response: resp, authenticatorAttachment: 'cross-platform' });
    def(c, {
      getClientExtensionResults: function () { return r.appid ? { appid: true } : {}; },
      toJSON: function () {
        var j = { id: r.credentialId, rawId: r.credentialId, type: 'public-key', authenticatorAttachment: 'cross-platform',
          clientExtensionResults: r.appid ? { appid: true } : {}, response: { clientDataJSON: r.clientDataJSON } };
        if (kind === 'create') {
          j.response.attestationObject = r.attestationObject;
          j.response.authenticatorData = r.authenticatorData;
          j.response.transports = r.transports.slice();
          if (r.publicKey) j.response.publicKey = r.publicKey;
          j.response.publicKeyAlgorithm = r.publicKeyAlgorithm;
        } else {
          j.response.authenticatorData = r.authenticatorData;
          j.response.signature = r.signature;
          if (r.userHandle) j.response.userHandle = r.userHandle;
        }
        return j;
      }
    });
    return c;
  }

  var creds = navigator.credentials;
  var origCreate = creds.create.bind(creds), origGet = creds.get.bind(creds);
  creds.create = function (o) {
    if (o && o.publicKey) return call('create', o.publicKey, o.signal).then(function (r) { return credential(r, 'create'); });
    return origCreate(o);
  };
  creds.get = function (o) {
    if (o && o.publicKey) {
      if (o.mediation === 'conditional') {
        // nabídka passkey v našeptávači neumíme – počkat, dokud stránka nezruší
        return new Promise(function (resolve, reject) {
          if (o.signal) o.signal.addEventListener('abort', function () { reject(new DOMException('Aborted', 'AbortError')); });
        });
      }
      return call('get', o.publicKey, o.signal).then(function (r) { return credential(r, 'get'); });
    }
    return origGet(o);
  };

  var PKC = window.PublicKeyCredential;
  if (!PKC) {
    PKC = function PublicKeyCredential() { throw new TypeError('Illegal constructor'); };
    window.PublicKeyCredential = PKC;
  }
  try {
    PKC.isUserVerifyingPlatformAuthenticatorAvailable = function () { return Promise.resolve(false); };
    PKC.isConditionalMediationAvailable = function () { return Promise.resolve(false); };
    PKC.getClientCapabilities = function () {
      return Promise.resolve({ conditionalGet: false, conditionalCreate: false, hybridTransport: false,
        passkeyPlatformAuthenticator: false, userVerifyingPlatformAuthenticator: false });
    };
  } catch (e) {}
})();
