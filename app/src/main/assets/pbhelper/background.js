// PNet – vestavěný pomocník (pozadí).
// Spojení s aplikací (native messaging „pbrowser“) pro ikony webů, styly schovaných prvků
// a blokování reklam (filters.js – seznamy filtrů dodává aplikace). Nic se nikam neposílá.
"use strict";

// ------------------------------------------------------------------ spojení s aplikací

let port = null;

function connect() {
  try {
    port = browser.runtime.connectNative("pbrowser");
  } catch (e) {
    port = null;
    setTimeout(connect, 2000);
    return;
  }
  port.onMessage.addListener(fromApp);
  port.onDisconnect.addListener(() => {
    port = null;
    setTimeout(connect, 2000);
  });
  // aplikace podle verze pošle seznamy filtrů a nastavení blokování
  send({ event: "hello", have: engineVersion });
}

function send(msg) {
  if (port) {
    try { port.postMessage(msg); } catch (e) {}
  }
}

// ------------------------------------------------------------------ ikony webů

const iconDone = new Set();

browser.runtime.onMessage.addListener((m, sender) => {
  if (!m || !sender.tab) return;
  const ad = adMessage(m, sender);
  if (ad !== undefined) return ad;
  if (m.type === "css" && m.code) {
    // schované prvky: styl jako uživatelský (stránka ho nemůže přebít ani zakázat přes CSP)
    return browser.tabs.insertCSS(sender.tab.id, { code: m.code, cssOrigin: "user", frameId: sender.frameId || 0 }).catch(() => {});
  }
  if (m.type !== "icon" || sender.tab.incognito) return;
  if (!m.host || iconDone.has(m.host)) return;
  iconDone.add(m.host);
  fetchIcon(m.hrefs || [], m.host);
});

async function fetchIcon(hrefs, host) {
  for (const href of hrefs) {
    try {
      const r = await fetch(href, { credentials: "omit", cache: "force-cache" });
      if (!r.ok) continue;
      const blob = await r.blob();
      if (!blob.size || blob.size > 300000 || /svg/.test(blob.type)) continue;
      const data = await new Promise((res, rej) => {
        const fr = new FileReader();
        fr.onload = () => res(fr.result);
        fr.onerror = rej;
        fr.readAsDataURL(blob);
      });
      send({ event: "icon", host: host, data: data });
      return;
    } catch (e) {}
  }
}

// ------------------------------------------------------------------ blokování reklam

let engine = null, engineVersion = 0;
let adHosts = new Set();
const incoming = new Map();
let cfg = { enabled: true, noBlock: new Set(), allow: {} };
let blockedTotal = 0;
/** Panel → adresa stránky (hlavní dokument), zablokované požadavky (adresa → pravidlo), výjimky schovávání. */
const tabs = new Map();

function tabState(id) {
  let t = tabs.get(id);
  if (!t) tabs.set(id, t = { page: null, blocked: new Map(), off: null, host: null });
  return t;
}

browser.tabs.onRemoved.addListener((id) => tabs.delete(id));

function fromApp(m) {
  if (!m) return;
  switch (m.cmd) {
    case "list":
      incoming.set(m.id, m.text || "");
      return;
    case "hosts": {
      const s = new Set();
      readHosts(m.text || "", s);
      adHosts = s;
      return;
    }
    case "build": {
      const t0 = Date.now();
      const b = new Builder();
      const counts = {};
      for (const [id, text] of incoming) {
        const before = b.count;
        b.read(text);
        counts[id] = b.count - before;
      }
      incoming.clear();
      if (b.count > 0) {
        engine = b.build();
        engineVersion = m.version || 0;
      }
      send({ event: "built", version: engineVersion, counts: counts, net: engine ? engine.netCount : 0,
        cos: engine ? engine.cosCount : 0, ms: Date.now() - t0 });
      return;
    }
    case "config":
      cfg = { enabled: m.enabled !== false, noBlock: new Set(m.noBlock || []), allow: m.allow || {} };
      return;
    case "stats":
      send({ id: m.id, result: { ready: !!engine, version: engineVersion, net: engine ? engine.netCount : 0,
        cos: engine ? engine.cosCount : 0, hosts: adHosts.size, blocked: blockedTotal } });
      return;
  }
}

function allowedOn(pageHost, host) {
  const l = cfg.allow[pageHost];
  if (!l || !host) return false;
  for (const d of l) if (host === d || host.endsWith("." + d)) return true;
  return false;
}

function hostOf(u) {
  try { return new URL(u).hostname.toLowerCase(); } catch (e) { return null; }
}

browser.webRequest.onBeforeRequest.addListener((d) => {
  if (d.type === "main_frame") {
    const t = tabState(d.tabId);
    t.page = d.url;
    t.blocked = new Map();
    return;
  }
  if (!cfg.enabled) return;
  if (!/^(https?|wss?):/.test(d.url)) return;
  const origin = d.originUrl || d.documentUrl || "";
  if (origin.startsWith("moz-extension:") || origin.startsWith("resource:") || origin.startsWith("about:")) return;
  const t = d.tabId >= 0 ? tabs.get(d.tabId) : null;
  const page = (t && t.page) || d.documentUrl || d.originUrl || null;
  const pageHost = page ? hostOf(page) : null;
  const host = hostOf(d.url);
  if (!host) return;
  if (pageHost && (cfg.noBlock.has(pageHost) || allowedOn(pageHost, host))) return;
  if (engine && page && engine.pageAllowed(page)) return;
  let why = null;
  // web sám na reklamní doméně (otevřel jsi ho schválně) se podle seznamu domén neblokuje
  if (host !== pageHost && isAdHost(adHosts, host)) why = "seznam domén: " + host;
  if (!why && engine) why = engine.why(d.url, host, pageHost, TYPES[d.type] || T_OTHER);
  if (!why) return;
  blockedTotal++;
  if (t) {
    if (t.blocked.size >= 500) t.blocked.delete(t.blocked.keys().next().value);
    t.blocked.set(d.url, why);
  }
  return { cancel: true };
}, { urls: ["<all_urls>"] }, ["blocking"]);

/** Zprávy ze stránky pro blokování; undefined = není pro blokování. */
function adMessage(m, sender) {
  const tabId = sender.tab.id, frameId = sender.frameId || 0;
  switch (m.type) {
    case "cos": {
      // styly webu na začátku stránky: pravidla seznamů pro web a obecná pravidla bez klíče
      const host = (m.host || "").toLowerCase();
      const t = tabState(tabId);
      const on = !!engine && cfg.enabled && !!host && !cfg.noBlock.has(host) && !engine.pageAllowed(m.url);
      const gen = on && !engine.genericHidden(host);
      t.host = host;
      t.off = null;
      if (!on) return Promise.resolve({ on: false, gen: false });
      const c = engine.cosmetic(host);
      t.off = c.off;
      let css = "";
      for (const s of c.on) css += s + "{display:none!important}\n";
      if (gen) for (const s of engine.genComplex) if (!c.off.has(s)) css += s + "{display:none!important}\n";
      if (css) insert(tabId, frameId, css);
      return Promise.resolve({ on: true, gen: gen });
    }
    case "cosGen": {
      // obecná pravidla pro třídy a id, které se na stránce objevily
      if (!engine || !m.tokens) return Promise.resolve(false);
      const t = tabState(tabId);
      const off = t.off || engine.cosmetic((m.host || "").toLowerCase()).off;
      const css = engine.genFor(m.tokens, off);
      if (css) insert(tabId, frameId, css);
      return Promise.resolve(!!css);
    }
    case "wasBlocked": {
      const t = tabs.get(tabId);
      return Promise.resolve(!!t && t.blocked.has(m.url));
    }
    case "blocked": {
      // diagnostika: zablokované požadavky panelu (nejnovější poslední)
      const t = tabs.get(tabId);
      const out = [];
      if (t) for (const [u, w] of t.blocked) out.push([u, w]);
      return Promise.resolve(out);
    }
  }
  return undefined;
}

function insert(tabId, frameId, css) {
  // jako uživatelský styl – stránka ho nepřebije ani nezakáže; do DOM stránky nic nepřibude
  browser.tabs.insertCSS(tabId, { code: css, cssOrigin: "user", frameId: frameId, runAt: "document_start" }).catch(() => {});
}

connect();
