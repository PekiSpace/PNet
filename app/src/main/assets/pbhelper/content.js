// PBrowser – vestavěný pomocník (ve stránce): videa, obraz v obraze, ikona webu.
// S aplikací mluví přímo (native messaging z obsahu) – každý panel má vlastní spojení.
"use strict";
(function () {
  if (window.__pbHelper) return;
  window.__pbHelper = true;

  // X / Twitter: videa zachytává pozadí z odpovědí sítě (do stránky se nesahá)
  const isX = /(^|\.)(x|twitter)\.com$/.test(location.hostname);

  // naposledy podržený prvek (dlouhý stisk = contextmenu)
  let lastTarget = null, lastX = 0, lastY = 0;
  document.addEventListener("contextmenu", (e) => {
    lastTarget = e.target;
    lastX = e.clientX;
    lastY = e.clientY;
  }, true);

  function videoUnderPress() {
    let t = lastTarget;
    while (t && t.nodeType === 1) {
      if (t.tagName === "VIDEO") return t;
      t = t.parentElement;
    }
    const els = document.elementsFromPoint(lastX, lastY);
    for (const el of els) if (el.tagName === "VIDEO") return el;
    for (const el of els) {
      const q = el.querySelectorAll ? el.querySelectorAll("video") : [];
      for (const v of q) {
        const b = v.getBoundingClientRect();
        if (lastX >= b.left && lastX <= b.right && lastY >= b.top && lastY <= b.bottom) return v;
      }
    }
    return null;
  }

  function tweetOf(v) {
    const art = v && v.closest ? v.closest("article") : null;
    if (!art) return "";
    for (const a of art.querySelectorAll('a[href*="/status/"]')) {
      const m = /\/status\/(\d+)/.exec(a.getAttribute("href"));
      if (m) return m[1];
    }
    return "";
  }

  function domVideos() {
    const out = [], seen = new Set();
    for (const v of document.querySelectorAll("video")) {
      const l = [v.currentSrc || v.src];
      for (const s of v.querySelectorAll("source")) l.push(s.src);
      for (const u of l) {
        if (u && /^https?:/.test(u) && !seen.has(u)) {
          seen.add(u);
          out.push({ url: u, text: document.title.slice(0, 90), w: v.videoWidth, h: v.videoHeight,
            dur: Math.round((v.duration || 0) * 1000) });
        }
      }
    }
    return out;
  }

  /** Videa z dat X, která si pozadí poznamenalo pro tenhle panel (nejnovější první). */
  async function xVideos() {
    // co zachytilo pozadí z odpovědí sítě
    let bg = { has: false, list: [] };
    try {
      bg = (await browser.runtime.sendMessage({ type: "xvideos", x: isX })) || bg;
    } catch (e) {}
    const list = [], seen = new Set();
    for (const v of bg.list || []) if (v && !seen.has(v.url)) { seen.add(v.url); list.push(v); }
    return { has: isX || bg.has, list: list };
  }

  async function videos() {
    const x = await xVideos();
    const out = [], seen = new Set();
    for (const v of x.list) if (!seen.has(v.url)) { seen.add(v.url); out.push(v); }
    for (const v of domVideos()) if (!seen.has(v.url)) { seen.add(v.url); out.push(v); }
    return out;
  }

  async function videoAt() {
    const v = videoUnderPress();
    const x = await xVideos();
    if (!v) return { found: false, hasX: x.has, x: [] };
    window.__pbPip = v;
    const src = v.currentSrc || v.src || "";
    const tweet = tweetOf(v);
    return {
      found: true,
      src: /^https?:/.test(src) ? src : "",
      tweet: tweet,
      hasX: x.has,
      x: tweet ? x.list.filter((e) => e.tweet === tweet) : []
    };
  }

  /** Video na celou obrazovku (aplikace pak přepne do okénka). */
  function pip(marked) {
    let best = marked ? (window.__pbPip || null) : null;
    if (!best) {
      for (const v of document.querySelectorAll("video")) {
        if (!best || (!v.paused && best.paused) || v.clientWidth * v.clientHeight > best.clientWidth * best.clientHeight) best = v;
      }
    }
    if (!best) return { found: false };
    try { best.play(); } catch (e) {}
    try { best.requestFullscreen(); } catch (e) {}
    return { found: true, w: best.videoWidth, h: best.videoHeight };
  }

  async function handle(msg) {
    switch (msg.cmd) {
      case "videos": return await videos();
      case "videoAt": return await videoAt();
      case "pip": return pip(!!msg.marked);
      default: return { error: "neznámý příkaz " + msg.cmd };
    }
  }

  // ------------------------------------------------------------------ spojení s aplikací

  let port = null, tries = 0;

  function connect() {
    try {
      port = browser.runtime.connectNative("pbrowser");
    } catch (e) {
      port = null;
      retry();
      return;
    }
    port.onMessage.addListener(async (msg) => {
      if (!msg || msg.id === undefined) return;
      let result = null;
      try {
        result = await handle(msg);
      } catch (e) {
        result = { error: String(e) };
      }
      try {
        if (port) port.postMessage({ id: msg.id, result: result });
      } catch (e) {}
    });
    port.onDisconnect.addListener(() => {
      port = null;
      retry();
    });
  }

  function retry() {
    if (++tries <= 10) setTimeout(connect, 1000);
  }

  if (window.top === window) connect();

  // ------------------------------------------------------------------ ikona webu

  // stáhne ji pozadí jednou za spuštění pro každý web
  function sendIcon() {
    if (window.top !== window || !/^https?:$/.test(location.protocol)) return;
    const hrefs = [], sized = [];
    for (const l of document.querySelectorAll('link[rel~="icon"], link[rel="apple-touch-icon"], link[rel="shortcut icon"]')) {
      const h = l.href;
      if (!h || /\.svg(\?|$)/i.test(h) || /svg/.test(l.type || "")) continue;
      const m = /(\d+)x\d+/.exec(l.getAttribute("sizes") || "");
      sized.push({ h: h, s: m ? parseInt(m[1], 10) : (/apple/.test(l.rel) ? 180 : 32) });
    }
    // nejbližší 64 px, menší nevadí
    sized.sort((a, b) => Math.abs(a.s - 64) - Math.abs(b.s - 64));
    for (const x of sized) hrefs.push(x.h);
    hrefs.push(location.origin + "/favicon.ico");
    browser.runtime.sendMessage({ type: "icon", host: location.hostname, hrefs: hrefs }).catch(() => {});
  }
  if (document.readyState === "complete") sendIcon();
  else window.addEventListener("load", sendIcon, { once: true });
})();
