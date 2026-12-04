// PNet Lite: Prozkoumat místo – po klepnutí vypíše do diagnostiky, co na tom místě stránky je
// (prvky, velikosti, viditelnost, stav obrázků a videí). Nic nikam neposílá.
(() => {
  "use strict";
  const log = (s) => { try { PNetLite.log(String(s).slice(0, 4000)); } catch (e) {} };
  const clip = (s, n) => (s || "").replace(/\s+/g, " ").trim().slice(0, n);
  const desc = (e) => {
    if (!e || !e.tagName) return "?";
    const cs = getComputedStyle(e);
    const r = e.getBoundingClientRect();
    let s = e.tagName.toLowerCase();
    const id = e.getAttribute("data-testid");
    if (id) s += "[" + id + "]";
    const al = e.getAttribute("aria-label");
    if (al) s += "{" + clip(al, 30) + "}";
    s += " " + Math.round(r.width) + "×" + Math.round(r.height);
    if (cs.display === "none") s += " display:none";
    if (cs.visibility !== "visible") s += " visibility:" + cs.visibility;
    if (cs.opacity !== "1") s += " opacity:" + cs.opacity;
    if (cs.backgroundImage && cs.backgroundImage !== "none") s += " bg:" + clip(cs.backgroundImage, 70);
    if (e.hasAttribute("data-pb-ad")) s += " PB-AD";
    if (e.tagName === "IMG") s += " src:" + clip(e.currentSrc || e.src, 80) + " complete:" + e.complete + " nat:" + e.naturalWidth + "×" + e.naturalHeight;
    if (e.tagName === "VIDEO") s += " src:" + clip(e.currentSrc || e.src, 60) + " poster:" + clip(e.poster, 50) + " ready:" + e.readyState
      + " net:" + e.networkState + (e.error ? " chyba:" + e.error.code : "");
    if (e.tagName === "IFRAME") s += " src:" + clip(e.src, 80);
    return s;
  };
  // odkud se bere display:none – pravidlo PNetu (filtry, Schovat prvek), nebo styl webu?
  const source = (e) => {
    if (e.style && e.style.display === "none") return "inline styl";
    const hits = [];
    const scanRules = (rules, sheet) => {
      for (const r of rules) {
        if (r.cssRules && !r.selectorText) { try { scanRules(r.cssRules, sheet + " " + clip(r.conditionText || r.media && r.media.mediaText || "", 40)); } catch (x) {} continue; }
        if (!r.selectorText || !r.style || r.style.display !== "none") continue;
        try { if (e.matches(r.selectorText)) hits.push(sheet + ": " + clip(r.selectorText, 200)); } catch (x) {}
      }
    };
    for (const sh of document.styleSheets) {
      const owner = sh.ownerNode && sh.ownerNode.id ? "#" + sh.ownerNode.id : (sh.href ? clip(sh.href, 50) : "style");
      try { scanRules(sh.cssRules, owner); } catch (x) { }
    }
    try {
      for (const sh of document.adoptedStyleSheets) scanRules(sh.cssRules, sh === window.__pnetSheet ? "PNet (filtry / Schovat prvek)" : "adopted");
    } catch (x) { }
    return hits.length ? hits.join(" | ") : "pravidlo nenalezeno";
  };

  const old = document.getElementById("pb-inspect");
  if (old) old.remove();
  const tip = document.createElement("div");
  tip.id = "pb-inspect";
  tip.textContent = "PNet: klepni na místo, které chceš prozkoumat";
  tip.style.cssText = "position:fixed;top:8px;left:8px;right:8px;z-index:2147483647;background:#e44;color:#fff;"
    + "font:bold 14px sans-serif;padding:10px;border-radius:10px;text-align:center;pointer-events:none";
  document.documentElement.appendChild(tip);
  const onTap = (ev) => {
    ev.preventDefault();
    ev.stopPropagation();
    ev.stopImmediatePropagation();
    document.removeEventListener("click", onTap, true);
    tip.remove();
    const x = ev.clientX, y = ev.clientY;
    log("prohlížeč: " + clip(navigator.userAgent, 200));
    log("=== PROZKOUMÁNO na " + Math.round(x) + "," + Math.round(y) + " (" + location.pathname + ")");
    const stack = document.elementsFromPoint(x, y).slice(0, 6);
    log("pod prstem: " + stack.map(desc).join("  ⟩  "));
    const top = stack[0];
    const art = top && top.closest ? top.closest("article") : null;
    if (art) {
      const chain = [];
      for (let e = top; e && e !== art.parentElement && chain.length < 14; e = e.parentElement) chain.push(desc(e));
      log("cesta k příspěvku: " + chain.join("  <  "));
      const txt = art.querySelector('[data-testid="tweetText"]');
      log("příspěvek: " + clip(txt ? txt.textContent : art.textContent, 100));
      const media = art.querySelectorAll('img, video, iframe, [data-testid="tweetPhoto"], [data-testid="videoPlayer"], [data-testid="videoComponent"], [data-testid="card.wrapper"]');
      let n = 0;
      for (const m of media) {
        if (n >= 12) break;
        if (m.tagName === "IMG" && m.getBoundingClientRect().width < 40) continue;   // avatary a emoji
        log("médium " + (++n) + ": " + desc(m));
      }
      if (n === 0) log("v příspěvku není žádný obrázek ani video");
      for (const e of art.querySelectorAll("*")) if (getComputedStyle(e).display === "none")
        log("display:none: " + desc(e) + " · ZDROJ: " + source(e) + " · " + clip(e.outerHTML, 160));
      // co je uvnitř prázdného místa: strom pod prstem (do hloubky, max. 40 prvků)
      let box = top;
      while (box && box.parentElement && box.parentElement !== art && box.children.length === 0) box = box.parentElement;
      const rows = [];
      const walk = (e, d) => {
        if (rows.length >= 40) return;
        const st = e.getAttribute && e.getAttribute("style");
        const role = e.getAttribute && e.getAttribute("role");
        rows.push("  ".repeat(d) + desc(e) + (role ? " role=" + role : "") + (st ? " style=" + clip(st, 80) : "")
          + (e.children.length === 0 && e.textContent.trim() ? " text=" + clip(e.textContent, 40) : ""));
        for (const c of e.children) walk(c, d + 1);
      };
      walk(box, 0);
      log("strom pod prstem (" + box.querySelectorAll("*").length + " prvků):\n" + rows.join("\n"));
      log("html: " + clip(box.outerHTML, 500));
    } else if (top) {
      // obecný web: kus stránky kolem prstu (o dvě úrovně výš), schované prvky a obrázky v něm
      let box = top;
      for (let i = 0; i < 2 && box.parentElement && box.parentElement !== document.body; i++) box = box.parentElement;
      const chain = [];
      for (let e = top; e && chain.length < 10; e = e.parentElement) chain.push(desc(e) + (e.className && typeof e.className === "string" ? " ." + clip(e.className, 60).replace(/ /g, ".") : ""));
      log("cesta: " + chain.join("  <  "));
      let n = 0;
      for (const e of box.querySelectorAll("*")) {
        if (n >= 20) break;
        const cs = getComputedStyle(e);
        if (cs.display === "none" || cs.visibility === "hidden") { n++; log("schované: " + desc(e) + " · ZDROJ: " + source(e) + " · " + clip(e.outerHTML, 160)); }
      }
      let m = 0;
      for (const e of box.querySelectorAll("img, picture source, video, iframe")) {
        if (m >= 12) break;
        m++;
        log("médium " + m + ": " + desc(e) + (e.tagName === "SOURCE" ? " srcset:" + clip(e.srcset, 100) : "")
          + (e.getAttribute && e.getAttribute("data-src") ? " data-src:" + clip(e.getAttribute("data-src"), 80) : "")
          + " · " + clip(e.outerHTML, 200));
      }
      if (!m) log("v okolí není žádný obrázek ani video");
      log("html: " + clip(box.outerHTML, 800));
    }
    log("=== konec");
  };
  document.addEventListener("click", onTap, true);
})();
