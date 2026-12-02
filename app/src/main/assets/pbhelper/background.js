// PNet – vestavěný pomocník (pozadí).
// Spojení s aplikací (native messaging „pbrowser“) pro ikony webů a styly schovaných prvků.
// Reklamy na X schovává content.js přímo ve stránce. Nic se nikam neposílá.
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
