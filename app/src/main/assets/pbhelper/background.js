// PBrowser – vestavěný pomocník (pozadí).
// Spojení s aplikací (native messaging „pbrowser“), videa a sponzorované příspěvky na X
// přímo z odpovědí API, ikony webů. Nic se nikam neposílá, data zůstávají v paměti.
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
  port.onMessage.addListener(onNative);
  port.onDisconnect.addListener(() => {
    port = null;
    setTimeout(connect, 2000);
  });
}
connect();

function send(msg) {
  if (port) {
    try { port.postMessage(msg); } catch (e) {}
  }
}

// příkazy z aplikace teď jdou přímo do stránky (content.js); pozadí posílá jen ikony
function onNative(msg) {}

// ------------------------------------------------------------------ X / Twitter

const xstore = new Map();   // tabId → { store, order }

function storeFor(tabId) {
  let s = xstore.get(tabId);
  if (!s) { s = { store: {}, order: [] }; xstore.set(tabId, s); }
  return s;
}

browser.tabs.onRemoved.addListener((tabId) => xstore.delete(tabId));

/** MP4 v nejvyšší kvalitě z dat timeline (pro Stáhnout video). */
function walk(o, depth, s) {
  if (!o || typeof o !== "object" || depth > 60) return;
  if (Array.isArray(o)) { for (const x of o) walk(x, depth + 1, s); return; }
  const media = o.extended_entities && o.extended_entities.media;
  if (media && o.id_str) {
    for (const m of media) {
      const vi = m.video_info;
      if (!vi || !vi.variants) continue;
      let best = null;
      for (const v of vi.variants) {
        if (v.content_type === "video/mp4" && (!best || (v.bitrate || 0) > (best.bitrate || 0))) best = v;
      }
      if (!best) continue;
      const id = m.id_str || m.media_key || best.url;
      const parts = (m.expanded_url || "").split("/");
      if (!s.store[id]) s.order.push(id);
      s.store[id] = {
        url: best.url,
        user: parts.length > 3 ? parts[3] : "",
        tweet: o.id_str,
        text: (o.full_text || "").replace(/\s+/g, " ").slice(0, 90),
        w: (m.original_info || {}).width || 0,
        h: (m.original_info || {}).height || 0,
        dur: vi.duration_millis || 0,
        gif: m.type === "animated_gif"
      };
    }
    if (s.order.length > 600) {
      for (const k of s.order.splice(0, s.order.length - 500)) delete s.store[k];
    }
  }
  for (const key in o) if (Object.prototype.hasOwnProperty.call(o, key)) walk(o[key], depth + 1, s);
}

/** Sponzorované příspěvky („Reklama“) pryč z timeline – položky s promotedMetadata. */
function promoted(e) {
  if (!e || typeof e !== "object") return false;
  const ic = (e.content && e.content.itemContent) || (e.item && e.item.itemContent);
  return !!(ic && ic.promotedMetadata);
}

function prune(o, depth) {
  if (!o || typeof o !== "object" || depth > 60) return;
  if (Array.isArray(o)) {
    for (let i = o.length - 1; i >= 0; i--) {
      if (promoted(o[i])) o.splice(i, 1);
      else prune(o[i], depth + 1);
    }
    return;
  }
  for (const key in o) if (Object.prototype.hasOwnProperty.call(o, key)) prune(o[key], depth + 1);
}

function concat(chunks) {
  let n = 0;
  for (const c of chunks) n += c.byteLength;
  const out = new Uint8Array(n);
  let off = 0;
  for (const c of chunks) { out.set(new Uint8Array(c), off); off += c.byteLength; }
  return out;
}

// X má service worker: požadavky na API pak jdou z něj (tabId −1) – ty se ukládají společně
const SW = -1;

browser.webRequest.onBeforeRequest.addListener((details) => {
  const tabId = details.tabId < 0 ? SW : details.tabId;
  let filter;
  try {
    filter = browser.webRequest.filterResponseData(details.requestId);
  } catch (e) {
    return;
  }
  const chunks = [];
  filter.ondata = (e) => chunks.push(e.data);
  filter.onerror = () => {};
  filter.onstop = () => {
    let out = null;
    try {
      const bytes = concat(chunks);
      const text = new TextDecoder("utf-8").decode(bytes);
      const hasVideo = text.indexOf("video_info") >= 0;
      const hasAd = text.indexOf("promotedMetadata") >= 0;
      if (hasVideo || hasAd) {
        const json = JSON.parse(text);
        if (hasVideo) walk(json, 0, storeFor(tabId));
        if (hasAd) {
          prune(json, 0);
          out = new TextEncoder().encode(JSON.stringify(json));
        }
      }
    } catch (e) {
      out = null;
    }
    try {
      if (out) filter.write(out);
      else for (const c of chunks) filter.write(c);
    } catch (e) {}
    filter.close();
  };
}, {
  urls: ["*://x.com/i/api/*", "*://twitter.com/i/api/*", "*://api.x.com/*", "*://api.twitter.com/*"],
  types: ["xmlhttprequest"]
}, ["blocking"]);

// ------------------------------------------------------------------ ikony webů

const iconDone = new Set();

browser.runtime.onMessage.addListener((m, sender) => {
  if (!m || !sender.tab) return;
  if (m.type === "xvideos") {
    // videa z dat X pro panel, ze kterého se ptá stránka (nejnovější první)
    const list = [];
    const stores = [xstore.get(sender.tab.id)];
    if (m.x) stores.push(xstore.get(SW));       // stránka X: i to, co šlo přes service worker
    let has = false;
    for (const x of stores) {
      if (!x) continue;
      has = true;
      for (let i = x.order.length - 1; i >= 0; i--) list.push(x.store[x.order[i]]);
    }
    return Promise.resolve({ has: has, list: list });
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
