// PNet – vestavěný pomocník (ve stránce): obraz v obraze, schovávání prvků a ikona webu.
// S aplikací mluví přímo (native messaging z obsahu) – každý panel má vlastní spojení.
"use strict";
(function () {
  if (window.__pbHelper) return;
  window.__pbHelper = true;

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

  /** Video nebo zvuk pod prstem (i pod průhlednými vrstvami přehrávače). */
  function mediaUnderPress() {
    let t = lastTarget;
    while (t && t.nodeType === 1) {
      if (t.tagName === "VIDEO" || t.tagName === "AUDIO") return t;
      t = t.parentElement;
    }
    const v = videoUnderPress();
    if (v) return v;
    return null;
  }

  /**
   * Adresy videí ke stažení. marked = jen médium pod prstem; all = když pod prstem nic není, všechna na stránce.
   * Stream (MSE, blob:) celý soubor nemá – pak se zkusí najít soubor .mp4/.webm mezi načtenými zdroji stránky.
   */
  function videos(marked, all) {
    const press = marked ? mediaUnderPress() : null;
    if (!press && marked && !all) return { found: false, items: [] };
    const list = press ? [press] : Array.from(document.querySelectorAll("video, audio"));
    const items = [], seen = new Set();
    let stream = false;
    const add = (u, label) => {
      if (!u || !/^https?:/i.test(u) || seen.has(u)) return;
      seen.add(u);
      items.push({ url: u, label: label || "" });
    };
    for (const m of list) {
      const cur = m.currentSrc || m.src || "";
      if (cur.startsWith("blob:") || cur.startsWith("mediasource:")) stream = true;
      const size = m.videoWidth && m.videoHeight ? m.videoWidth + "×" + m.videoHeight : "";
      add(m.currentSrc, size);
      add(m.src, size);
      for (const s of m.querySelectorAll("source")) {
        add(s.src, s.getAttribute("size") || s.getAttribute("label") || s.getAttribute("res") || s.getAttribute("title") || s.type || "");
      }
    }
    if (!items.length && list.length) {
      // přehrávač si stáhl celý soubor sám (fetch / XHR) – najde se v seznamu načtených zdrojů
      try {
        for (const e of performance.getEntriesByType("resource")) {
          if (/\.(mp4|webm|m4v|mov|ogv|mp3|m4a|ogg|opus)(\?|#|$)/i.test(e.name)) add(e.name, "ze stránky");
        }
      } catch (e) {}
    }
    const audio = !!press && press.tagName === "AUDIO";
    return { found: list.length > 0, audio: audio, stream: stream, items: items, title: document.title || "" };
  }

  /** Video na celou obrazovku (aplikace pak přepne do okénka). {@code marked} = video pod prstem. */
  function pip(marked) {
    let best = marked ? videoUnderPress() : null;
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

  // ------------------------------------------------------------------ schovávání prvků

  /** Schová prvky podle selektorů (CSS vloží pozadí – stránka ho nemůže zakázat). */
  function hide(selectors) {
    if (!selectors || !selectors.length) return;
    const code = selectors.map((s) => s + " { display: none !important; }").join("\n");
    browser.runtime.sendMessage({ type: "css", code: code }).catch(() => {});
  }

  /** Selektor, který prvek co nejpřesněji (a co nejtrvaleji) najde. */
  function selectorFor(el) {
    const stable = (s) => s && !/\d{3,}/.test(s) && s.length < 60;
    if (stable(el.id)) {
      const sel = "#" + CSS.escape(el.id);
      try { if (document.querySelectorAll(sel).length === 1) return sel; } catch (e) {}
    }
    const parts = [];
    let e = el;
    while (e && e.nodeType === 1 && e !== document.body && e !== document.documentElement) {
      if (e !== el && stable(e.id)) {
        parts.unshift("#" + CSS.escape(e.id));
        break;
      }
      let p = e.tagName.toLowerCase();
      const cls = Array.from(e.classList).filter((c) => stable(c) && !/^(active|hover|focus|open|show|visible|selected)$/.test(c)).slice(0, 3);
      if (cls.length) p += "." + cls.map((c) => CSS.escape(c)).join(".");
      else if (e.parentElement) {
        const same = Array.from(e.parentElement.children).filter((x) => x.tagName === e.tagName);
        if (same.length > 1) p += ":nth-of-type(" + (same.indexOf(e) + 1) + ")";
      }
      parts.unshift(p);
      // celá cesta až k <body> (nebo k prvku se stálým id) – krátký selektor by později chytal i jiné prvky
      e = e.parentElement;
    }
    return parts.join(" > ");
  }

  let picker = null;

  /** Výběr prvku klepnutím; Větší / Menší, Schovat, Zrušit. */
  function pick() {
    if (picker) return { ok: true };
    const Z = "2147483647";
    const box = document.createElement("div");
    Object.assign(box.style, { position: "fixed", zIndex: Z, pointerEvents: "none", display: "none",
      outline: "3px solid #2D7BFF", background: "rgba(45,123,255,0.18)", borderRadius: "4px", boxSizing: "border-box" });
    const bar = document.createElement("div");
    Object.assign(bar.style, { position: "fixed", left: "8px", right: "8px", bottom: "8px", zIndex: Z,
      background: "#15171B", color: "#fff", borderRadius: "18px", padding: "10px", font: "15px sans-serif",
      boxShadow: "0 4px 18px rgba(0,0,0,0.5)", display: "flex", flexWrap: "wrap", gap: "8px", alignItems: "center",
      justifyContent: "center" });
    const info = document.createElement("div");
    info.textContent = "Klepni na prvek, který chceš schovat";
    Object.assign(info.style, { width: "100%", textAlign: "center", color: "#C9CBD1", padding: "2px 0 4px" });
    bar.appendChild(info);
    function button(label, accent, fn) {
      const b = document.createElement("div");
      b.textContent = label;
      Object.assign(b.style, { padding: "9px 14px", borderRadius: "16px", background: accent ? "#2D7BFF" : "#2A2D33",
        color: "#fff", userSelect: "none", cursor: "pointer" });
      b.addEventListener("click", (e) => { e.preventDefault(); e.stopPropagation(); fn(); }, true);
      bar.appendChild(b);
      return b;
    }
    let chain = [];
    const cur = () => chain[chain.length - 1];
    function draw() {
      const el = cur();
      if (!el) { box.style.display = "none"; return; }
      const r = el.getBoundingClientRect();
      Object.assign(box.style, { display: "block", left: r.left + "px", top: r.top + "px", width: r.width + "px", height: r.height + "px" });
      info.textContent = el.tagName.toLowerCase() + (el.id ? "#" + el.id : "") + " · " + Math.round(r.width) + "×" + Math.round(r.height);
    }
    function onClick(e) {
      if (bar.contains(e.target)) return;
      e.preventDefault();
      e.stopPropagation();
      e.stopImmediatePropagation();
      let el = document.elementFromPoint(e.clientX, e.clientY);
      if (!el || el === box || bar.contains(el)) return;
      chain = [el];
      draw();
    }
    function stop() {
      document.removeEventListener("click", onClick, true);
      window.removeEventListener("scroll", draw, true);
      box.remove();
      bar.remove();
      picker = null;
    }
    button("Větší", false, () => {
      const el = cur();
      if (el && el.parentElement && el.parentElement !== document.body && el.parentElement !== document.documentElement) {
        chain.push(el.parentElement);
        draw();
      }
    });
    button("Menší", false, () => {
      if (chain.length > 1) { chain.pop(); draw(); }
    });
    button("Schovat", true, () => {
      const el = cur();
      if (!el) return;
      const sel = selectorFor(el);
      hide([sel]);
      try { el.style.setProperty("display", "none", "important"); } catch (e) {}
      if (port) {
        try { port.postMessage({ event: "block", host: location.hostname, selector: sel }); } catch (e) {}
      }
      stop();
    });
    button("Zrušit", false, stop);
    document.addEventListener("click", onClick, true);
    window.addEventListener("scroll", draw, true);
    (document.body || document.documentElement).appendChild(box);
    (document.body || document.documentElement).appendChild(bar);
    picker = { stop: stop };
    return { ok: true };
  }

  function handle(msg) {
    switch (msg.cmd) {
      case "blocked": return browser.runtime.sendMessage({ type: "blocked" });
      case "pip": return pip(!!msg.marked);
      case "pick": return pick();
      case "videos": return videos(!!msg.marked, !!msg.all);
      default: return { error: "neznámý příkaz " + msg.cmd };
    }
  }

  // ------------------------------------------------------------------ X: sponzorované příspěvky

  // Pojistka, kdyby reklama prošla odpověďmi API: příspěvek se štítkem „Reklama(y)“ / „Ad“ v hlavičce.
  // Schová se obsah buňky (ne buňka) – X pak sám přepočítá výšky a nezůstane prázdné místo.
  if (/(^|\.)(x|twitter)\.com$/.test(location.hostname)) {
    // štítek X občas mění (Reklama, Reklamy, Ad …)
    const LABEL = /^(ads?|promoted|sponsored|reklam[ay]?|sponzorováno|propagováno)$/i;
    const scan = (root) => {
      for (const art of root.querySelectorAll('article:not([data-pb-seen])')) {
        const cell = art.closest('[data-testid="cellInnerDiv"]');
        let ad = !!(cell || art).querySelector('[data-testid="placementTracking"]');
        // štítek reklamy v textu mimo samotný text příspěvku (prochází textové uzly, ne prvky)
        if (!ad) {
          const w = document.createTreeWalker(art, NodeFilter.SHOW_TEXT);
          for (let n = w.nextNode(); n; n = w.nextNode()) {
            const t = n.nodeValue.trim();
            if (t && t.length < 16 && LABEL.test(t) && !(n.parentElement && n.parentElement.closest('[data-testid="tweetText"]'))) { ad = true; break; }
          }
        }
        if (ad) {
          art.setAttribute("data-pb-seen", "1");
          const inner = cell && cell.firstElementChild ? cell.firstElementChild : art;
          // ne display:none – buňku s nulovou výškou bere X jako nezměřenou a při změně rozložení
          // (rozbalení spodní lišty) ji pořád přeměřuje a přeskládává → problikávání; 1 px neviditelně stačí
          for (const [k, v] of [["height", "1px"], ["min-height", "0"], ["max-height", "1px"], ["overflow", "hidden"],
            ["visibility", "hidden"], ["pointer-events", "none"], ["padding", "0"], ["border", "0"]]) inner.style.setProperty(k, v, "important");
          continue;
        }
        // hlavička už je vykreslená (je v ní @jméno) a štítek v ní není → běžný příspěvek, dál se nekontroluje;
        // jinak se zkontroluje při další změně stránky
        const w2 = document.createTreeWalker(art, NodeFilter.SHOW_TEXT);
        for (let n = w2.nextNode(); n; n = w2.nextNode()) {
          if (/^@\w/.test(n.nodeValue.trim()) && !(n.parentElement && n.parentElement.closest('[data-testid="tweetText"]'))) {
            art.setAttribute("data-pb-seen", "1");
            break;
          }
        }
      }
    };
    const start = () => {
      scan(document);
      new MutationObserver(() => scan(document)).observe(document.body || document.documentElement, { childList: true, subtree: true });
    };
    if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", start, { once: true });
    else start();
  }

  // ------------------------------------------------------------------ blokování reklam: schovávání prvků

  // Zablokovaný obrázek / rámec se schová i s místem po něm.
  const collapse = (el, u) => {
    if (!u || !/^(https?|wss?):/.test(u)) return;
    browser.runtime.sendMessage({ type: "wasBlocked", url: u }).then((b) => {
      if (b) try { el.style.setProperty("display", "none", "important"); } catch (e) {}
    }, () => {});
  };
  document.addEventListener("error", (ev) => {
    const el = ev.target;
    if (el && el.tagName === "IMG") collapse(el, el.currentSrc || el.src);
  }, true);
  document.addEventListener("load", (ev) => {
    const el = ev.target;
    if (el && (el.tagName === "IFRAME" || el.tagName === "EMBED" || el.tagName === "OBJECT")) collapse(el, el.src || el.data);
  }, true);

  // Styly webu z filtrů (vkládá je pozadí jako uživatelský styl) a obecná pravidla jen pro třídy a id,
  // které na stránce opravdu jsou (jako uBlock).
  if (window.top === window && /^https?:$/.test(location.protocol)) {
    const host = location.hostname;
    browser.runtime.sendMessage({ type: "cos", host: host, url: location.href }).then((info) => {
      if (!info || !info.gen) return;
      const seen = new Set();
      let q = [], last = 0, timer = 0;
      const tok = (t) => { if (!seen.has(t)) { seen.add(t); q.push(t); } };
      const col = (e) => {
        if (e.id && typeof e.id === "string") tok("#" + e.id);
        const c = e.classList;
        if (c) for (let i = 0; i < c.length; i++) tok("." + c[i]);
      };
      const scan = (r) => {
        if (r.nodeType !== 1) return;
        col(r);
        const a = r.querySelectorAll("[id],[class]");
        for (let i = 0; i < a.length; i++) col(a[i]);
      };
      const flush = () => {
        timer = 0;
        last = Date.now();
        if (!q.length) return;
        const t = q;
        q = [];
        browser.runtime.sendMessage({ type: "cosGen", host: host, tokens: t }).catch(() => {});
      };
      const later = () => {
        if (!q.length || timer) return;
        const w = 100 - (Date.now() - last);
        if (w <= 0) flush();
        else timer = setTimeout(flush, w);
      };
      new MutationObserver((ms) => {
        for (const m of ms) {
          if (m.type === "attributes") { if (m.target.nodeType === 1) col(m.target); }
          else for (const n of m.addedNodes) scan(n);
        }
        later();
      }).observe(document, { childList: true, subtree: true, attributes: true, attributeFilter: ["class", "id"] });
      if (document.documentElement) scan(document.documentElement);
      flush();
      if (document.readyState === "loading") {
        document.addEventListener("DOMContentLoaded", () => {
          if (document.documentElement) scan(document.documentElement);
          flush();
        }, { once: true });
      }
    }, () => {});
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
    port.onMessage.addListener((msg) => {
      if (msg && msg.cmd === "hide") { hide(msg.selectors); return; }
      if (!msg || msg.id === undefined) return;
      const reply = (result) => {
        try {
          if (port) port.postMessage({ id: msg.id, result: result });
        } catch (e) {}
      };
      let result = null;
      try {
        result = handle(msg);
      } catch (e) {
        result = { error: String(e) };
      }
      if (result && typeof result.then === "function") result.then(reply, (e) => reply({ error: String(e) }));
      else reply(result);
    });
    port.onDisconnect.addListener(() => {
      port = null;
      retry();
    });
    // schované prvky pro tenhle web (aplikace odpoví příkazem hide)
    if (/^https?:$/.test(location.protocol)) {
      try { port.postMessage({ event: "rules", host: location.hostname }); } catch (e) {}
    }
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
