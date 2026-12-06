// PNet Lite – výběr prvku ke schování (klepnutím; Větší / Menší / Schovat / Zrušit).
// Vybraný selektor předá aplikaci přes PNetLite.hide(); pravidlo se pamatuje pro web.
(function () {
  "use strict";
  if (window.__pnetPicker) return;
  const stable = (s) => s && !/\d{3,}/.test(s) && s.length < 60;
  function selectorFor(el) {
    if (stable(el.id)) {
      const sel = "#" + CSS.escape(el.id);
      try { if (document.querySelectorAll(sel).length === 1) return sel; } catch (e) {}
    }
    const parts = [];
    let e = el;
    while (e && e.nodeType === 1 && e !== document.body && e !== document.documentElement) {
      if (e !== el && stable(e.id)) { parts.unshift("#" + CSS.escape(e.id)); break; }
      let p = e.tagName.toLowerCase();
      const cls = Array.from(e.classList).filter((c) => stable(c) && !/^(active|hover|focus|open|show|visible|selected)$/.test(c)).slice(0, 3);
      if (cls.length) p += "." + cls.map((c) => CSS.escape(c)).join(".");
      else if (e.parentElement) {
        const same = Array.from(e.parentElement.children).filter((x) => x.tagName === e.tagName);
        if (same.length > 1) p += ":nth-of-type(" + (same.indexOf(e) + 1) + ")";
      }
      parts.unshift(p);
      // celá cesta až k <body> (nebo k prvku se stálým id): krátký selektor, který je teď jedinečný,
      // by mohl později chytit i jiné prvky se stejnými obecnými třídami (např. galerie fotek)
      e = e.parentElement;
    }
    return parts.join(" > ");
  }
  const Z = "2147483647";
  const box = document.createElement("div");
  Object.assign(box.style, { position: "fixed", zIndex: Z, pointerEvents: "none", display: "none",
    outline: "3px solid #ffffff", background: "rgba(255,255,255,0.18)", borderRadius: "4px", boxSizing: "border-box" });
  const bar = document.createElement("div");
  Object.assign(bar.style, { position: "fixed", left: "8px", right: "8px", top: "8px", zIndex: Z,
    background: "#2E3234", color: "#fff", border: "1px solid #1A1C1E", borderRadius: "18px", padding: "10px",
    font: "15px sans-serif", boxShadow: "0 4px 18px rgba(0,0,0,0.5)", display: "flex", flexWrap: "wrap", gap: "8px",
    alignItems: "center", justifyContent: "center" });
  const info = document.createElement("div");
  info.textContent = "Klepni na prvek, který chceš schovat";
  Object.assign(info.style, { width: "100%", textAlign: "center", color: "#C9CBD1", padding: "2px 0 4px" });
  bar.appendChild(info);
  function button(label, main, fn) {
    const b = document.createElement("div");
    b.textContent = label;
    Object.assign(b.style, { padding: "9px 14px", borderRadius: "16px", background: main ? "#4D5258" : "#3A3E41",
      border: "1px solid #1A1C1E", color: "#fff", userSelect: "none", cursor: "pointer", fontWeight: main ? "600" : "400" });
    b.addEventListener("click", (e) => { e.preventDefault(); e.stopPropagation(); fn(); }, true);
    bar.appendChild(b);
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
    e.preventDefault(); e.stopPropagation(); e.stopImmediatePropagation();
    const el = document.elementFromPoint(e.clientX, e.clientY);
    if (!el || el === box || bar.contains(el)) return;
    chain = [el];
    draw();
  }
  function stop() {
    document.removeEventListener("click", onClick, true);
    window.removeEventListener("scroll", draw, true);
    box.remove(); bar.remove();
    window.__pnetPicker = null;
  }
  button("Větší", false, () => {
    const el = cur();
    if (el && el.parentElement && el.parentElement !== document.body && el.parentElement !== document.documentElement) { chain.push(el.parentElement); draw(); }
  });
  button("Menší", false, () => { if (chain.length > 1) { chain.pop(); draw(); } });
  button("Schovat", true, () => {
    const el = cur();
    if (!el) return;
    const sel = selectorFor(el);
    try { el.style.setProperty("display", "none", "important"); } catch (e) {}
    try { PNetLite.hide(sel); } catch (e) {}
    stop();
  });
  button("Zrušit", false, stop);
  document.addEventListener("click", onClick, true);
  window.addEventListener("scroll", draw, true);
  (document.body || document.documentElement).appendChild(box);
  (document.body || document.documentElement).appendChild(bar);
  window.__pnetPicker = { stop: stop };
})();
