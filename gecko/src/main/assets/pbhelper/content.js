// PBrowser – vestavěný pomocník (ve stránce): čtečka, videa, obraz v obraze, ikona webu.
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

  function tweetOf(v) {
    const art = v && v.closest ? v.closest("article") : null;
    if (!art) return "";
    for (const a of art.querySelectorAll('a[href*="/status/"]')) {
      const m = /\/status\/(\d+)/.exec(a.getAttribute("href"));
      if (m) return m[1];
    }
    return "";
  }

  function reader() {
    try {
      const a = new Readability(document.cloneNode(true)).parse();
      if (!a) return null;
      return { title: a.title, byline: a.byline, siteName: a.siteName, content: a.content };
    } catch (e) {
      return null;
    }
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

  function videoAt() {
    const v = videoUnderPress();
    if (!v) return { found: false };
    window.__pbPip = v;
    const src = v.currentSrc || v.src || "";
    return { found: true, src: /^https?:/.test(src) ? src : "", tweet: tweetOf(v) };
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

  browser.runtime.onMessage.addListener((msg) => {
    if (!msg || !msg.cmd) return;
    switch (msg.cmd) {
      case "reader": return Promise.resolve(reader());
      case "videos": return Promise.resolve(domVideos());
      case "videoAt": return Promise.resolve(videoAt());
      case "pip": return Promise.resolve(pip(!!msg.marked));
    }
  });

  // ikona webu (stáhne ji pozadí jednou za spuštění pro každý web)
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
