// PNet Lite: No ads X – reklamy na x.com / twitter.com.
// Nic nikam neposílá: diagnostika jde jen do aplikace (PNetLite.log) a zůstává v telefonu.
//
// Reklamy se vyřazují z dat, která si X stahuje (GraphQL přes XHR / fetch) – X je vůbec nevykreslí,
// nepočítá s jejich výškou a při rolování nic neskáče. Na stránce skript nic nehlídá ani nepřepisuje
// (žádný MutationObserver, žádné procházení příspěvků) – rolování zůstává plynulé.
// Záloha pro reklamu, která by v datech proklouzla: jediné pravidlo stylu, které ji stáhne na 1 px
// už při prvním vykreslení (X ji tak rovnou změří a nic nepřeskočí).
(() => {
  "use strict";
  if (window.__pbXads) return;
  window.__pbXads = true;
  const log = (s) => { try { if (window.PNetLite && PNetLite.log) PNetLite.log(String(s).slice(0, 600)); } catch (e) {} };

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

  // záloha + „Ukázat schované“ (přepíná třídu pb-show na <html>)
  const CELL = '[data-testid="cellInnerDiv"]:has([data-testid="placementTracking"])>*';
  const CSS =
    "html:not(.pb-show) " + CELL + "{height:1px!important;min-height:0!important;max-height:1px!important;overflow:hidden!important;" +
    "visibility:hidden!important;pointer-events:none!important;padding:0!important;border:0!important}" +
    "html.pb-show " + CELL + "{opacity:.45;outline:2px dashed #e44!important;outline-offset:-2px}";
  const addCss = () => {
    if (document.getElementById("pb-xads-css")) return;
    const st = document.createElement("style");
    st.id = "pb-xads-css";
    st.textContent = CSS;
    (document.head || document.documentElement).appendChild(st);
  };
  addCss();
  const start = () => {
    addCss();
    log("běží na " + location.pathname);
  };
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", start, { once: true });
  else start();
})();
