// PNet – vestavěný pomocník (pozadí).
// Spojení s aplikací (native messaging „pbrowser“) pro ikony webů, styly schovaných prvků, sponzorované příspěvky
// na X přímo z odpovědí API. Nic se nikam neposílá.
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

// ------------------------------------------------------------------ X / Twitter

/** Je někde uvnitř značka reklamy (promotedMetadata)? */
function hasPromo(o, depth) {
  if (!o || typeof o !== "object" || depth > 40) return false;
  for (const key in o) {
    if (!Object.prototype.hasOwnProperty.call(o, key)) continue;
    if ((key === "promotedMetadata" || key === "promoted_metadata") && o[key]) {
      return true;
    }
    if (hasPromo(o[key], depth + 1)) return true;
  }
  return false;
}

/** Sponzorované příspěvky pryč z timeline – každá položka (má entryId), ve které je značka reklamy. */
function prune(o, depth) {
  if (!o || typeof o !== "object" || depth > 60) return;
  if (Array.isArray(o)) {
    for (let i = o.length - 1; i >= 0; i--) {
      const e = o[i];
      const entry = e && typeof e === "object" && typeof e.entryId === "string";
      if (entry && (/^promoted|^superhero|^pinned-promoted/i.test(e.entryId) || hasPromo(e, 0))) {
        o.splice(i, 1);
      } else prune(e, depth + 1);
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

// i požadavky ze service workeru X (bez panelu)
browser.webRequest.onBeforeRequest.addListener((details) => {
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
      if (text.indexOf("promotedMetadata") >= 0 || text.indexOf("promoted-tweet") >= 0 || text.indexOf("promoted_metadata") >= 0) {
        const json = JSON.parse(text);
        prune(json, 0);
        out = new TextEncoder().encode(JSON.stringify(json));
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
  // bez omezení typu – požadavky ze service workeru X Firefox nemusí hlásit jako xmlhttprequest
  urls: ["*://x.com/i/api/*", "*://twitter.com/i/api/*", "*://api.x.com/*", "*://api.twitter.com/*"]
}, ["blocking"]);

// ------------------------------------------------------------------ ikony webů

const iconDone = new Set();

browser.runtime.onMessage.addListener((m, sender) => {
  if (!m || !sender.tab) return;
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
