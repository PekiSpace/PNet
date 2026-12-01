// X bez reklam – schová sponzorované příspěvky na x.com / twitter.com.
// Nic nikam neposílá, nic neukládá, nepotřebuje žádná oprávnění kromě přístupu na X.
// Schová se obsah buňky (ne buňka) – X pak sám přepočítá výšky a nezůstane prázdné místo.
(() => {
  "use strict";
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
        inner.style.setProperty("display", "none", "important");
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
})();
