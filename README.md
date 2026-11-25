# PBrowser

Prohlížeč pro Android nad systémovým WebView (jádro Chromium). Rozložením se drží Waterfoxu pro Android.

- adresní řádek dole, při rolování dolů se schová a nahoru se vrátí; tahem do strany po něm přepínáš panely; při psaní napovídá z historie, text bez tečky jde do vyhledávání (DuckDuckGo)
- panely: počítadlo vedle adresy, přehled se zavíráním, odkazy s `target=_blank` otevírají nový panel (Zpět ho zavře)
- vyskakovací okna bez kliknutí se blokují
- blokování reklam a sledování s jádrem kompatibilním s uBlock Origin: síťová pravidla (cesty, `domain=`, `3p`, typy zdrojů, `important`, `redirect`, `badfilter` …), skrývání prvků (`##`, `#@#`, `:style()`), skriptlety (`##+js(…)`) a podmínky `!#if` / `!#include`. Výchozí seznamy uBlock filters, Badware, Privacy, Unbreak, Quick fixes, EasyList, EasyPrivacy a EasyList Czech and Slovak si aplikace stahuje sama (aktualizace po 4 dnech); další seznamy z adresy nebo ze souboru (Adblock i hosts). V menu vypnutí pro konkrétní web
- rozšíření: uživatelské skripty (.user.js, Greasemonkey/Tampermonkey) a styly (.user.css, Stylus/UserStyles.world) – instalace klepnutím na odkaz nebo ze souboru, @require knihovny, samočinné aktualizace jednou denně, základní GM_* API. @run-at se dodržuje včetně document-start, GM_xmlhttpRequest jde přes aplikaci (bez omezení CORS); styly s preprocesorem Stylus/Less zatím nejdou
- nastavení ve stylu Pekey: vyhledávač (DuckDuckGo, Startpage, Brave, Seznam, Qwant, Ecosia, Bing), návrhy, obnova panelů, historie, cookies třetích stran, mazání dat, schovávání lišty, tah mezi panely, velikost písma, tmavé weby, JavaScript, vyskakovací okna, verze pro počítač, výchozí prohlížeč
- vestavěné opravy (`assets/pekiweb-filters.txt`): mj. sponzorované příspěvky na X
- vyplňování přihlášení ze správce hesel (systémová služba automatického vyplňování)
- oblíbené se složkami (hvězdička v menu), úpravy, přesuny, pořadí; import a export HTML (Firefox, Waterfox, Chrome, Brave …)
- úvodní stránka nového panelu: dlaždice ze složky Rychlý přístup (hvězdička v menu přidává sem) s ikonami webů (ukládají se při návštěvě)
- anonymní panely: vlastní profil WebView (oddělené cookies, úložiště, mezipaměť), nic se neukládá, po zavření posledního se profil smaže
- jen HTTPS: http adresy se otevřou přes https, když web neumí, zeptá se
- cookie lišty: seznamy uBlock – Cookie Notices a EasyList – Cookie Notices
- panely jako mřížka s náhledy, zvlášť normální a anonymní
- obnovení stránky tažením dolů
- mazání historie, cookies, mezipaměti a panelů při ukončení (⏻)
- záloha a obnova (nastavení, oblíbené, filtry, rozšíření) do jednoho souboru JSON
- velikost písma zapamatovaná pro jednotlivé weby
- režim čtečky (Readability od Mozilly, Apache 2.0): písmo, velikost, 4 barevná schémata
- procedurální pravidla uBO (:has-text, :upward, :matches-css, :remove-attr, :remove-class …) a obecná skrývací pravidla vkládaná jen pro třídy/id, které na stránce opravdu jsou
- obraz v obraze (automaticky z videa na celé obrazovce, nebo z menu) a volitelně zvuk na pozadí s oznámením
- přidání webu na plochu, uložení stránky pro offline (MHTML, ve Stahování), tisk / PDF
- oprávnění webů (kamera, mikrofon, poloha, DRM) – dotaz, zapamatování, správa v nastavení
- zpět / vpřed tahem od okraje
- historie (hledání, mazání po jedné i celá), otevřené panely se pamatují a načítají se až při zobrazení
- menu: vpřed, obnovit, nový panel, historie, najít na stránce, verze pro počítač, sdílet, otevřít v jiné aplikaci, zavřít panel
- stahování přes systémového správce do složky Stažené, přehled stažených souborů; stahování videí z X/Twitteru (MP4 v nejvyšší kvalitě z dat timeline) i z prvků video na jiných webech
- menu jako panel zdola (dlaždice, karta aktuální stránky, řada ikon), tlačítko + pro nový panel; ikony Material Symbols (Apache 2.0)
- video na celou obrazovku, nahrávání souborů do formulářů
- lze nastavit jako výchozí prohlížeč

Soukromí: jediné oprávnění je INTERNET – pro stránky, které otevřeš, a stahování seznamů filtrů a rozšíření z adres, které sám přidáš. Žádná telemetrie, WebView má vypnuté odesílání statistik i Safe Browsing, cookies třetích stran jsou blokované, kamera / mikrofon / poloha se webům nepovolují. Historie je jen v telefonu.

APK se sestaví po každém pushi do `main` a objeví se v Releases.

## PBrowser Gecko (`gecko/`)

Nástupce nad GeckoView, tedy jádrem Firefoxu – samostatná aplikace `cz.peki.web.gecko`, instaluje se vedle PBrowseru. Umí totéž co verze nad WebView (panely, lišta, menu, oblíbené, historie, anonymní panely, jen HTTPS, čtečka, obraz v obraze, zvuk na pozadí, stahování včetně videí z X, oprávnění webů, záloha …), s těmito rozdíly:

- blokování reklam obstarává **uBlock Origin** jako normální rozšíření (přibalený `gecko/src/main/assets/ublock_origin.xpi`, instaluje se při prvním spuštění). V menu je u webu jeho ikona s počtem zablokovaných, „Blokování reklam“ otevře jeho nastavení a „Zablokované požadavky“ jeho záznamník
- další rozšíření z podepsaných .xpi: menu → Rozšíření → Načíst ze souboru, nebo rovnou z addons.mozilla.org (tlačítko Přidat do Firefoxu). Uživatelské skripty a styly přes Violentmonkey / Stylus
- vestavěný pomocník `assets/pbhelper` (vlastní rozšíření, mluví s aplikací přes native messaging): čtečka (Readability), hledání videí a obraz v obraze, ikony webů, videa z X a vyhazování sponzorovaných příspěvků přímo z odpovědí API X
- dlouhý stisk na odkazu / obrázku / videu: nabídka (nový panel, anonymní panel, kopírovat, stáhnout, obraz v obraze)
- stahování dostává soubor od Gecka i s přihlášením (cookies) a ukládá ho do složky Stažené
- tmavé weby: jen weby s vlastním tmavým režimem (ztmavení ostatních umí rozšíření Dark Reader)
- předvolby Gecka (`Gecko.java`) vypínají telemetrii, Remote Settings, Safe Browsing, detekci portálu, DoH, přednačítání a aktualizace z Mozilly

Sestavuje se jen s `-Pgecko` (workflow `gecko.yml`, předběžné vydání `gecko-v…` v Releases), na verzi nad WebView ani CoGo nemá vliv.

## Licence

PBrowser je pod licencí GNU GPL v3 (soubor `LICENSE`), protože obsahuje skriptlety a náhradní zdroje z [uBlock Origin](https://github.com/gorhill/uBlock) (© Raymond Hill a přispěvatelé, GPLv3) – složka `app/src/main/assets/ubo`. Aktualizuje je jednou týdně workflow `ubo-scriptlets.yml` pomocí `tools/build-scriptlets.mjs`.
