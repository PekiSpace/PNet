// PNet Lite: No ads X – schová sponzorované příspěvky na x.com / twitter.com.
// Nic nikam neposílá: diagnostika jde jen do aplikace (PNetLite.log) a zůstává v telefonu.
// Reklamy vyřazuje přímo z dat (X je nevykreslí); schování obsahu buňky v DOM je záloha.
(() => {
  "use strict";
  if (window.__pbXads) return;
  window.__pbXads = true;
  // štítek X občas mění (Reklama, Reklamy, Ad …)
  const LABEL = /^(ads?|promoted|sponsored|reklam[ay]?|sponzorováno|propagováno)$/i;
  const log = (s) => { try { if (window.PNetLite && PNetLite.log) PNetLite.log(String(s).slice(0, 600)); } catch (e) {} };
  const clip = (s, n) => (s || "").replace(/\s+/g, " ").trim().slice(0, n);
  // cesta data-testid od uzlu nahoru po příspěvek – ukáže, kde přesně štítek byl
  const where = (el, stop) => {
    const p = [];
    for (let e = el; e && e !== stop && p.length < 5; e = e.parentElement) {
      const id = e.getAttribute && e.getAttribute("data-testid");
      if (id) p.push(id);
    }
    return p.length ? p.join("<") : (el && el.tagName ? el.tagName.toLowerCase() : "?");
  };
  const who = (art) => {
    const w = document.createTreeWalker(art, NodeFilter.SHOW_TEXT);
    for (let n = w.nextNode(); n; n = w.nextNode()) if (/^@\w/.test(n.nodeValue.trim())) return n.nodeValue.trim();
    return "@?";
  };

  // Hlavní cesta: reklamy se vyřadí už z dat, která X stahuje (GraphQL přes XHR / fetch).
  // X je pak vůbec nevykreslí, nepočítá s jejich výškou a při rolování nahoru nic neskáče.
  // Schovávání v DOM níž zůstává jako záloha pro to, co by proklouzlo.
  let dropped = 0;
  const isAdEntry = (e) => {
    if (typeof e.entryId !== "string") return false;
    if (/^promoted/i.test(e.entryId)) return true;
    const c = e.content || e.item || {};
    const ic = c.itemContent || (c.content && c.content.itemContent) || {};
    return !!(ic.promotedMetadata || c.promotedMetadata);
  };
  const strip = (o, depth) => {
    if (!o || typeof o !== "object" || depth > 40) return;
    if (Array.isArray(o)) {
      for (let i = o.length - 1; i >= 0; i--) {
        const el = o[i];
        if (el && typeof el === "object" && !Array.isArray(el) && isAdEntry(el)) { o.splice(i, 1); dropped++; }
        else strip(el, depth + 1);
      }
    } else for (const k in o) strip(o[k], depth + 1);
  };
  const isFeed = (url) => typeof url === "string" && url.indexOf("/graphql/") >= 0;
  const filterText = (t) => {
    if (typeof t !== "string" || t.indexOf("romoted") < 0) return t;
    try {
      const before = dropped;
      const j = JSON.parse(t);
      strip(j, 0);
      if (dropped === before) return t;
      log("Z DAT VYŘAZENO " + (dropped - before) + " reklam (celkem " + dropped + ")");
      return JSON.stringify(j);
    } catch (e) { return t; }
  };
  try {
    const XP = XMLHttpRequest.prototype;
    const open = XP.open;
    XP.open = function (m, url) { this.__pbUrl = String(url); return open.apply(this, arguments); };
    const dText = Object.getOwnPropertyDescriptor(XP, "responseText");
    const dResp = Object.getOwnPropertyDescriptor(XP, "response");
    const cache = new WeakMap();
    const filtered = (xhr, raw) => {
      if (xhr.readyState !== 4 || !isFeed(xhr.__pbUrl)) return raw;
      let c = cache.get(xhr);
      if (!c || c.raw !== raw) { c = { raw, out: filterText(raw) }; cache.set(xhr, c); }
      return c.out;
    };
    if (dText && dText.get) Object.defineProperty(XP, "responseText", {
      configurable: true, enumerable: dText.enumerable,
      get() { return filtered(this, dText.get.call(this)); }
    });
    if (dResp && dResp.get) Object.defineProperty(XP, "response", {
      configurable: true, enumerable: dResp.enumerable,
      get() {
        const r = dResp.get.call(this);
        if (this.readyState !== 4 || !isFeed(this.__pbUrl)) return r;
        if (typeof r === "string") return filtered(this, r);
        if (r && typeof r === "object" && this.responseType === "json" && !r.__pbDone) {
          const before = dropped;
          strip(r, 0);
          try { Object.defineProperty(r, "__pbDone", { value: true }); } catch (e) {}
          if (dropped > before) log("Z DAT VYŘAZENO " + (dropped - before) + " reklam (celkem " + dropped + ")");
        }
        return r;
      }
    });
  } catch (e) { log("XHR filtr nejde: " + e); }
  try {
    const f = window.fetch;
    if (f) window.fetch = function (input, init) {
      const url = typeof input === "string" ? input : (input && input.url) || "";
      const p = f.apply(this, arguments);
      if (!isFeed(String(url))) return p;
      return p.then((res) => {
        const ct = res.headers.get("content-type") || "";
        if (!res.ok || ct.indexOf("json") < 0) return res;
        return res.clone().text().then((t) => {
          const out = filterText(t);
          if (out === t) return res;
          return new Response(out, { status: res.status, statusText: res.statusText, headers: res.headers });
        }, () => res);
      });
    };
  } catch (e) { log("fetch filtr nejde: " + e); }

  // schování: html:not(.pb-show) – „Ukázat schované“ pak jen přepne třídu na <html>
  const HIDE = "{height:1px!important;min-height:0!important;max-height:1px!important;overflow:hidden!important;" +
    "visibility:hidden!important;pointer-events:none!important;padding:0!important;border:0!important}";
  const CELL = '[data-testid="cellInnerDiv"]';
  // reklama s placementTracking je schovaná čistě stylem už při prvním vykreslení buňky –
  // X ji změří rovnou na 1 px a při rolování zpět nic nepřeskakuje (dřív plná výška → 1 px = bliknutí)
  const CSS =
    "html:not(.pb-show) [data-pb-ad],html:not(.pb-show) " + CELL + ':has([data-testid="placementTracking"])>*' + HIDE +
    "html.pb-show [data-pb-ad]{opacity:.45;outline:2px dashed #e44!important;outline-offset:-2px}" +
    "html.pb-show [data-pb-ad]::before{content:'PNet schoval: ' attr(data-pb-ad);display:block;color:#e44;font:bold 13px sans-serif;padding:4px 8px}";
  const addCss = () => {
    if (document.getElementById("pb-xads-css")) return;
    const st = document.createElement("style");
    st.id = "pb-xads-css";
    st.textContent = CSS;
    (document.head || document.documentElement).appendChild(st);
  };

  // X při rolování zpátky buňky znovu vytváří – už poznané reklamy (podle odkazu na příspěvek)
  // dostanou vlastní pravidlo stylu, takže jsou schované dřív, než je X změří
  const known = new Set();
  let sheet = null;
  const hideByLink = (href) => {
    if (!sheet) {
      const st = document.createElement("style");
      st.id = "pb-xads-known";
      (document.head || document.documentElement).appendChild(st);
      sheet = st.sheet;
    }
    if (!sheet || sheet.cssRules.length > 300) return;
    const h = href.replace(/["\\]/g, "\\$&");
    try { sheet.insertRule("html:not(.pb-show) " + CELL + ':has(article a[href="' + h + '"])>*' + HIDE, sheet.cssRules.length); } catch (e) {}
  };
  const keys = (art) => {
    const k = [];
    const txt = art.querySelector('[data-testid="tweetText"]');
    if (txt && txt.textContent.trim().length > 15) k.push("t:" + clip(txt.textContent, 80));
    const link = art.querySelector('a[href*="/status/"]');
    if (link) k.push("s:" + link.getAttribute("href"));
    return k;
  };
  const remember = (ks) => {
    for (const k of ks) {
      if (known.has(k)) continue;
      known.add(k);
      if (k.startsWith("s:")) hideByLink(k.slice(2));
    }
  };
  const scan = (root) => {
    for (const art of root.querySelectorAll('article:not([data-pb-seen])')) {
      const cell = art.closest('[data-testid="cellInnerDiv"]');
      let reason = null;
      const ks = keys(art);
      if (ks.some((k) => known.has(k))) {
        art.setAttribute("data-pb-seen", "1");
        remember(ks);
        (cell && cell.firstElementChild ? cell.firstElementChild : art).setAttribute("data-pb-ad", "už poznaná reklama");
        continue;
      }
      const pt = (cell || art).querySelector('[data-testid="placementTracking"]');
      if (pt) reason = "placementTracking (" + where(pt, cell || art) + ")";
      // štítek reklamy v textu mimo samotný text příspěvku (prochází textové uzly, ne prvky)
      if (!reason) {
        const w = document.createTreeWalker(art, NodeFilter.SHOW_TEXT);
        for (let n = w.nextNode(); n; n = w.nextNode()) {
          const t = n.nodeValue.trim();
          if (t && t.length < 16 && LABEL.test(t) && !(n.parentElement && n.parentElement.closest('[data-testid="tweetText"]'))) {
            reason = "štítek „" + t + "“ v " + where(n.parentElement, art);
            break;
          }
        }
      }
      if (reason) {
        art.setAttribute("data-pb-seen", "1");
        remember(ks);
        const inner = cell && cell.firstElementChild ? cell.firstElementChild : art;
        inner.setAttribute("data-pb-ad", reason);
        const txt = art.querySelector('[data-testid="tweetText"]');
        log("SCHOVÁNO " + who(art) + " · " + reason + " · " + clip(txt ? txt.textContent : art.textContent, 90));
        continue;
      }
      // hlavička už je vykreslená (je v ní @jméno) a štítek v ní není → běžný příspěvek, dál se nekontroluje;
      // jinak se zkontroluje při další změně stránky (příspěvek se mezitím neschovává – to blikalo)
      const w2 = document.createTreeWalker(art, NodeFilter.SHOW_TEXT);
      for (let n = w2.nextNode(); n; n = w2.nextNode()) {
        if (/^@\w/.test(n.nodeValue.trim()) && !(n.parentElement && n.parentElement.closest('[data-testid="tweetText"]'))) {
          art.setAttribute("data-pb-seen", "1");
          break;
        }
      }
    }
  };

  // obrázky a videa v běžných příspěvcích, které se nenačetly (prázdné místo v příspěvku)
  const broken = new WeakSet();
  const checkMedia = () => {
    for (const img of document.querySelectorAll('article img')) {
      if (broken.has(img) || !img.complete || img.naturalWidth > 0 || !img.currentSrc) continue;
      broken.add(img);
      const art = img.closest("article");
      log("NENAČTENO " + who(art) + " · obrázek " + clip(img.currentSrc, 120));
    }
  };

  const start = () => {
    addCss();
    scan(document);
    new MutationObserver(() => scan(document)).observe(document.body || document.documentElement, { childList: true, subtree: true });
    setInterval(checkMedia, 3000);
    log("běží na " + location.pathname);
  };
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", start, { once: true });
  else start();
})();
