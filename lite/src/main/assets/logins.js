// PNet Lite – správce hesel na stránce: pozná odeslání přihlášení (nabídne uložení) a klepnutí do
// pole jména / hesla (nabídne vyplnění). Hesla stránce nedává – vyplní je aplikace až po tvém klepnutí.
// Jen hlavní stránka (ne rámce), nic nikam neposílá.
(function () {
  "use strict";
  if (window !== window.top || window.__pnetLogins) return;
  window.__pnetLogins = true;
  const B = window.PNetLite;
  if (!B || !B.loginSave) return;
  const vis = (e) => { const r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0; };
  const pwIn = (root) => Array.from((root && root.querySelectorAll ? root : document).querySelectorAll('input[type="password"]')).filter(vis);
  const textLike = (e) => { const t = (e.type || "text").toLowerCase(); return t === "text" || t === "email" || t === "tel"; };
  const userish = (e) => /user|login|email|mail|jmeno|jméno|account|ucet|účet|identifier/i
    .test((e.name || "") + " " + (e.id || "") + " " + (e.getAttribute("autocomplete") || "") + " " + (e.placeholder || ""));
  // pole jména: poslední viditelné textové pole před heslem (ve stejném formuláři)
  const userFor = (pw, needValue) => {
    const scope = pw.form || document;
    let best = null;
    for (const e of scope.querySelectorAll("input")) {
      if (e === pw) break;
      if (textLike(e) && vis(e) && (!needValue || e.value)) best = e;
    }
    if (!best) {
      const a = scope.querySelector('input[autocomplete~="username"], input[type="email"]');
      if (a && (!needValue || a.value)) best = a;
    }
    return best;
  };
  const SUBMIT = /log|sign|přihl|prihl|continue|pokra|next|dal[šs]í|odeslat|submit|vstoupit|enter|ok\b|potvrdit|uložit|ulozit|register|registr|create|vytvořit/i;
  let last = "";
  const grab = (scope) => {
    const pws = pwIn(scope).filter((p) => p.value);
    if (!pws.length) {
      // krok jen se jménem (Google, Microsoft …) – jméno si aplikace zapamatuje k dalšímu kroku
      const root = scope && scope.querySelectorAll ? scope : document;
      for (const u of root.querySelectorAll("input")) {
        if (textLike(u) && vis(u) && u.value && (userish(u) || (u.type || "").toLowerCase() === "email")) {
          try { B.loginUser(u.value); } catch (x) { }
          break;
        }
      }
      return;
    }
    // registrace / změna hesla: víc polí s heslem → poslední (nové) heslo
    const pw = pws[pws.length - 1];
    const u = userFor(pws[0], true);
    const key = (u ? u.value : "") + "\u0001" + pw.value;
    if (key === last) return;
    last = key;
    try { B.loginSave(u ? u.value : "", pw.value); } catch (x) { }
  };
  document.addEventListener("submit", (e) => grab(e.target), true);
  document.addEventListener("click", (e) => {
    const b = e.target && e.target.closest ? e.target.closest('button, input[type="submit"], input[type="button"], [role="button"]') : null;
    if (!b) return;
    const label = (b.textContent || "") + " " + (b.value || "") + " " + (b.getAttribute("aria-label") || "") + " " + (b.id || "") + " " + (b.name || "");
    if ((b.type || "").toLowerCase() !== "submit" && !SUBMIT.test(label)) return;   // ne „ukázat heslo“ apod.
    grab(b.form || b.closest("form") || document);
  }, true);
  document.addEventListener("keydown", (e) => {
    if (e.key === "Enter" && e.target && e.target.tagName === "INPUT") grab(e.target.form || document);
  }, true);
  document.addEventListener("focusin", (e) => {
    const t = e.target;
    if (!t || t.tagName !== "INPUT") return;
    const isPw = (t.type || "").toLowerCase() === "password";
    const isUser = textLike(t) && (userish(t) || pwIn(t.form || document).length > 0 && t.form != null);
    if (isPw || isUser) { try { B.loginFocus(); } catch (x) { } }
  }, true);
})();
