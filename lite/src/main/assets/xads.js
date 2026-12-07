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
  // reklama v datech: entryId promoted-…, nebo klíč promoted… (promotedMetadata, promoted_metadata …) u položky
  const PROMO_KEY = /^promoted/i;
  const hasPromoKey = (o, depth) => {
    if (!o || typeof o !== "object" || depth > 5) return false;
    for (const k in o) {
      if (PROMO_KEY.test(k) && o[k]) return true;
      const v = o[k];
      if (v && typeof v === "object" && !Array.isArray(v) && k !== "tweet_results" && k !== "result" && hasPromoKey(v, depth + 1)) return true;
    }
    return false;
  };
  const isAdEntry = (e) => {
    const id = e.entryId || e.entry_id;
    if (typeof id !== "string") return false;
    // promoted-tweet-…, i uvnitř vláken: conversationthread-…-promoted-tweet-…
    if (/(^|[-_])promoted([-_]|$)/i.test(id)) return true;
    return hasPromoKey(e.content || e.item || e, 0);
  };
  const strip = (o, depth) => {
    if (!o || typeof o !== "object" || depth > 40) return;
    if (Array.isArray(o)) {
      for (let i = o.length - 1; i >= 0; i--) {
        const el = o[i];
        if (el && typeof el === "object" && !Array.isArray(el) && isAdEntry(el)) { o.splice(i, 1); dropped++; continue; }
        // vlákno / modul, ve kterém byla jen reklama, zmizí celé (jinak by po něm zůstal prázdný rámeček)
        const its = el && typeof el === "object" && (el.content && el.content.items || el.items);
        const had = Array.isArray(its) ? its.length : 0;
        strip(el, depth + 1);
        if (had && !its.length && (el.entryId || el.entry_id)) o.splice(i, 1);
      }
    } else for (const k in o) strip(o[k], depth + 1);
  };
  const opOf = (url) => {
    const m = /\/graphql\/[^/?]+\/([A-Za-z0-9_]+)/.exec(String(url || ""));
    return m ? m[1] : (/\/graphql\b/.test(String(url || "")) ? "graphql" : null);
  };

  // diagnostika (jen do aplikace): která data X stáhl a co se z nich vyřadilo
  const seenOps = new Map();
  let snippets = 0;
  const report = (op, via, t, n) => {
    const k = op + " " + via;
    const c = (seenOps.get(k) || 0) + 1;
    seenOps.set(k, c);
    const promo = typeof t === "string" ? t.indexOf("romoted") >= 0 : false;
    if (n > 0) log("Z DAT VYŘAZENO " + n + " reklam · " + op + " (" + via + ") · celkem " + dropped);
    else if (c === 1) log("DATA " + op + " (" + via + ")" + (promo ? " – obsahují „promoted“, nic nevyřazeno" : ""));
    if (n === 0 && promo && snippets < 3) {
      snippets++;
      const i = t.indexOf("romoted");
      log("UKÁZKA " + op + ": …" + t.slice(Math.max(0, i - 220), i + 160).replace(/\s+/g, " ") + "…");
    }
  };
  setTimeout(() => { if (!seenOps.size) log("ZA 15 s ŽÁDNÁ DATA X NEZACHYCENA (XHR ani fetch)"); }, 15000);

  const filterText = (t, op, via) => {
    if (typeof t !== "string" || t.charAt(0) !== "{") return t;
    if (t.indexOf("romoted") < 0) { report(op, via, t, 0); return t; }
    try {
      const before = dropped;
      const j = JSON.parse(t);
      strip(j, 0);
      const n = dropped - before;
      report(op, via, t, n);
      return n ? JSON.stringify(j) : t;
    } catch (e) { return t; }
  };
  const urlOf = (input) => {
    try {
      if (typeof input === "string") return input;
      if (input && typeof input.url === "string") return input.url;   // Request
      return input ? String(input) : "";                                // URL
    } catch (e) { return ""; }
  };
  try {
    const XP = XMLHttpRequest.prototype;
    const open = XP.open;
    XP.open = function (m, url) { this.__pbUrl = urlOf(url); return open.apply(this, arguments); };
    const dText = Object.getOwnPropertyDescriptor(XP, "responseText");
    const dResp = Object.getOwnPropertyDescriptor(XP, "response");
    const cache = new WeakMap();
    const filtered = (xhr, raw) => {
      const op = xhr.readyState === 4 && opOf(xhr.__pbUrl);
      if (!op) return raw;
      let c = cache.get(xhr);
      if (!c || c.raw !== raw) { c = { raw, out: filterText(raw, op, "xhr") }; cache.set(xhr, c); }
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
        const op = this.readyState === 4 && opOf(this.__pbUrl);
        if (!op) return r;
        if (typeof r === "string") return filtered(this, r);
        if (r && typeof r === "object" && this.responseType === "json" && !r.__pbDone) {
          const before = dropped;
          strip(r, 0);
          try { Object.defineProperty(r, "__pbDone", { value: true }); } catch (e) {}
          report(op, "xhr json", "", dropped - before);
        }
        return r;
      }
    });
  } catch (e) { log("XHR filtr nejde: " + e); }
  try {
    const f = window.fetch;
    if (f) window.fetch = function (input, init) {
      const op = opOf(urlOf(input));
      const p = f.apply(this, arguments);
      if (!op) return p;
      return p.then((res) => {
        const ct = res.headers.get("content-type") || "";
        if (!res.ok || ct.indexOf("json") < 0) return res;
        return res.clone().text().then((t) => {
          const out = filterText(t, op, "fetch");
          if (out === t) return res;
          const r2 = new Response(out, { status: res.status, statusText: res.statusText, headers: res.headers });
          try { Object.defineProperty(r2, "url", { value: res.url }); } catch (e) {}
          return r2;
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
