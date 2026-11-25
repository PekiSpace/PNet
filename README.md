# PekiWeb

Prohlížeč pro Android nad systémovým WebView (jádro Chromium). Rozložením se drží Waterfoxu pro Android.

- adresní řádek dole, při rolování dolů se schová a nahoru se vrátí; tahem do strany po něm přepínáš panely; při psaní napovídá z historie, text bez tečky jde do vyhledávání (DuckDuckGo)
- panely: počítadlo vedle adresy, přehled se zavíráním, odkazy s `target=_blank` otevírají nový panel (Zpět ho zavře)
- vyskakovací okna bez kliknutí se blokují
- blokování reklam a sledování: EasyList, EasyPrivacy a EasyList Czech and Slovak si aplikace stahuje sama (aktualizace po 4 dnech), další seznamy z adresy nebo ze souboru (Adblock formát i hosts); v menu vypnutí pro konkrétní web. Zatím pravidla na celé domény
- rozšíření: uživatelské skripty (.user.js, Greasemonkey/Tampermonkey) a styly (.user.css, Stylus/UserStyles.world) – instalace klepnutím na odkaz nebo ze souboru, @require knihovny, samočinné aktualizace jednou denně, základní GM_* API. @run-at se dodržuje včetně document-start, GM_xmlhttpRequest jde přes aplikaci (bez omezení CORS); styly s preprocesorem Stylus/Less zatím nejdou
- historie (hledání, mazání po jedné i celá), otevřené panely se pamatují a načítají se až při zobrazení
- menu: vpřed, obnovit, nový panel, historie, najít na stránce, verze pro počítač, sdílet, otevřít v jiné aplikaci, zavřít panel
- stahování přes systémového správce do složky Stažené
- video na celou obrazovku, nahrávání souborů do formulářů
- lze nastavit jako výchozí prohlížeč

Soukromí: jediné oprávnění je INTERNET – pro stránky, které otevřeš, a stahování seznamů filtrů a rozšíření z adres, které sám přidáš. Žádná telemetrie, WebView má vypnuté odesílání statistik i Safe Browsing, cookies třetích stran jsou blokované, kamera / mikrofon / poloha se webům nepovolují. Historie je jen v telefonu.

APK se sestaví po každém pushi do `main` a objeví se v Releases.
