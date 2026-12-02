// PNet Lite: No ads X – schová sponzorované příspěvky na x.com / twitter.com.
// Nic nikam neposílá: diagnostika jde jen do aplikace (PNetLite.log) a zůstává v telefonu.
// Schová se obsah buňky (ne buňka) – X pak sám přepočítá výšky a nezůstane prázdné místo.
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

  // schování přes třídu (ne inline styl) – diagnostika je pak umí ukázat průhledně s důvodem
  const CSS =
    "[data-pb-ad]{height:1px!important;min-height:0!important;max-height:1px!important;overflow:hidden!important;" +
    "visibility:hidden!important;pointer-events:none!important;padding:0!important;border:0!important}" +
    "html.pb-show [data-pb-ad]{height:auto!important;max-height:none!important;overflow:visible!important;" +
    "visibility:visible!important;pointer-events:auto!important;opacity:.45;outline:2px dashed #e44!important;outline-offset:-2px}" +
    "html.pb-show [data-pb-ad]::before{content:'PNet schoval: ' attr(data-pb-ad);display:block;color:#e44;font:bold 13px sans-serif;padding:4px 8px}";
  const addCss = () => {
    if (document.getElementById("pb-xads-css")) return;
    const st = document.createElement("style");
    st.id = "pb-xads-css";
    st.textContent = CSS;
    (document.head || document.documentElement).appendChild(st);
  };

  const scan = (root) => {
    for (const art of root.querySelectorAll('article:not([data-pb-seen])')) {
      const cell = art.closest('[data-testid="cellInnerDiv"]');
      let reason = null;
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
        const inner = cell && cell.firstElementChild ? cell.firstElementChild : art;
        inner.setAttribute("data-pb-ad", reason);
        const txt = art.querySelector('[data-testid="tweetText"]');
        log("SCHOVÁNO " + who(art) + " · " + reason + " · " + clip(txt ? txt.textContent : art.textContent, 90));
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
