// PNet Lite: Prozkoumat místo – po klepnutí vypíše do diagnostiky, co na tom místě stránky je
// (prvky, velikosti, viditelnost, stav obrázků a videí). Nic nikam neposílá.
(() => {
  "use strict";
  const log = (s) => { try { PNetLite.log(String(s).slice(0, 600)); } catch (e) {} };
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
      let hidden = 0;
      for (const e of art.querySelectorAll("*")) if (getComputedStyle(e).display === "none") hidden++;
      log("prvků s display:none v příspěvku: " + hidden);
    } else {
      log("klepnutí mimo příspěvek");
    }
    log("=== konec");
  };
  document.addEventListener("click", onTap, true);
})();
