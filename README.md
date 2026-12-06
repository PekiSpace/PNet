# PNet

Prohlížeč pro Android nad GeckoView, tedy jádrem Firefoxu. Rozložením se drží Waterfoxu pro Android. Balíček `cz.peki.pnet`.

- adresní řádek a nástroje dole jako plovoucí celek nad stránkou (RAL 7021); lišta pevná, automatická (schová se při rolování dolů) nebo na tlačítko; zmizí při psaní do stránky, u fotky / videa na X a u videa přes celou obrazovku; tahem do strany po něm přepínáš panely; při psaní napovídá z historie, text bez tečky jde do vyhledávání (DuckDuckGo a další)
- panely jako mřížka s náhledy, zvlášť normální a anonymní; tahem do strany se zavírají, podržením a přetažením se přeskupují; odkazy s `target=_blank` otevírají nový panel (Zpět ho zavře); otevřené panely se pamatují a načítají se až při zobrazení
- vestavěné blokování reklam a sledování jako v PNet Lite: seznamy EasyList, EasyPrivacy, uBlock filters a EasyList Czech/Slovak (aplikace je stahuje jednou denně, jen ze serverů seznamů), vestavěný seznam domén a vlastní seznam ve formátu hosts. Jádro (`assets/pbhelper/filters.js`, přepis Filters.java z Lite) běží v pozadí vestavěného pomocníka: blokuje požadavky (webRequest), pravidla schovávání webu vkládá jako uživatelský styl, obecná jen pro třídy a id, které na stránce opravdu jsou; zablokované obrázky a rámce schová i s místem. Vypnutí pro web v nastavení webu, menu → Blokování na stránce ukáže zablokované požadavky s pravidlem (klepnutím doménu na webu povolíš). Skriptlety (+js) a procedurální pravidla nespouští
- blokování reklam přes rozšíření: **uBlock Origin** se instaluje jako každé jiné rozšíření (z addons.mozilla.org). Když je nainstalovaný, je v menu u webu jeho ikona s počtem zablokovaných, „Blokování reklam“ otevře jeho nastavení a „Zablokované požadavky“ jeho záznamník
- další rozšíření z podepsaných .xpi: menu → Rozšíření → Načíst ze souboru, nebo rovnou z addons.mozilla.org (tlačítko Přidat do Firefoxu); aktualizace na tlačítko. Uživatelské skripty a styly přes Violentmonkey / Stylus
- schovávání prvků na stránce (menu → Schovat prvek): klepnutím vybrat, Větší / Menší, pravidlo se pamatuje pro web; správa v nastavení
- vestavěný pomocník `assets/pbhelper` (vlastní rozšíření, mluví s aplikací přes native messaging): obraz v obraze, ikony webů, styly schovaných prvků a schovávání sponzorovaných příspěvků na X přímo ve stránce (bez prázdného místa; stejný kód je i samostatné rozšíření No ads X v `rozsireni/no-ads-x`)
- dlouhý stisk na odkazu / obrázku / videu: nabídka (nový panel, anonymní panel, kopírovat, sdílet, stáhnout, obraz v obraze). Stáhnout video najde video pod prstem i pod vrstvami přehrávače, víc kvalit = výběr; totéž pro celou stránku v menu → Stáhnout video. Stream (MSE / blob) celý soubor nemá – ten stáhnout nejde
- vestavěný správce hesel: Gecko pozná přihlášení a PNet nabídne uložení (Uložit / Nikdy tady / Teď ne), příště přihlášení vyplní sám, víc účtů = výběr po klepnutí do pole. Hesla jen v telefonu, šifrovaná AES-256-GCM klíčem z úložiště klíčů Androidu, volitelně zamčená otiskem / zámkem obrazovky (BiometricPrompt, po ověření 5 minut; u zamčených se nad stránkou ukáže „Odemknout hesla“); šifrovaná záloha s vlastním heslem stejná jako v PNet Lite (jde přenášet mezi nimi), import CSV (Chrome, Firefox, Proton Pass, Bitwarden). V anonymních panelech se ukládání nenabízí
- vyplňování přihlášení i z jiného správce hesel (systémová služba automatického vyplňování, např. Proton Pass) – nabídka po klepnutí do pole
- oblíbené se složkami (hvězdička v menu), úpravy, přesuny, pořadí; import a export HTML (Firefox, Waterfox, Chrome, Brave …)
- úvodní stránka nového panelu: dlaždice ze složky Rychlý přístup (podržením a přetažením se přeskupují); ikony webů se uloží jednou a pak se berou z paměti
- anonymní panely (podržení ikony nového panelu): nic se neukládá, po zavření posledního se data smažou; nejde z nich udělat snímek obrazovky
- jen HTTPS: http adresy se otevřou přes https, když web neumí, zeptá se
- obnovení stránky tažením dolů, zpět / vpřed tahem od okraje
- obraz v obraze (automaticky z videa na celé obrazovce, nebo podržením videa) a volitelně zvuk na pozadí s ovládáním v oznámení a na zamčené obrazovce
- velikost písma zapamatovaná pro jednotlivé weby
- nastavení webu na jednom místě (klepnutí na název webu v menu): písmo, blokování reklam, schované prvky, oprávnění, smazání cookies a dat webu
- oprávnění webů (kamera, mikrofon, poloha, DRM) – dotaz, zapamatování, správa v nastavení
- stahování: soubor dostane od Gecka i s přihlášením (cookies) a uloží ho do složky Stažené; přehled stažených souborů
- historie (hledání, mazání po jedné i celá); mazání historie, cookies a mezipaměti v nastavení
- záloha a obnova (nastavení, oblíbené, písmo po webech, oprávnění) do jednoho souboru JSON
- překlad stránky do jazyka telefonu (Firefox Translations – překládá se v telefonu, z Mozilly se jen jednou stáhne jazykový model)
- hledání na stránce, „Hledat“ u označeného textu, uložení jako PDF, sdílení, dialogy stránek (výběr, datum, soubory, přihlášení HTTP)
- panel nástrojů pod adresou (zpět, vpřed, obnovit, oblíbené s výběrem složky, zavřít panel, nový panel – podržením anonymní), schovává se spolu s ní; přidání webu na plochu
- menu jako panel zdola (seznam funkcí, řádek webu, rozšíření, dlaždice); ikony Material Symbols (Apache 2.0)
- lze nastavit jako výchozí prohlížeč

Soukromí: předvolby Gecka (`Gecko.java`) vypínají telemetrii, Safe Browsing, detekci portálu, DNS přes HTTPS, přednačítání a aktualizace z Mozilly; Remote Settings Mozilly zůstávají jen kvůli jazykovým modelům pro překlad; rozšíření se samy neaktualizují. Cookies třetích stran jsou blokované (nebo oddělené pro každý web). Kamera, mikrofon a poloha jen po dotazu. Historie je jen v telefonu.

APK se sestaví jen na pokyn – commit s `[release]` ve zprávě, nebo ruční spuštění workflow – a objeví se v Releases. GeckoView má přes 60 MB, APK je jen pro arm64.

Jednou týdně (`gecko-update.yml`) se zkontroluje nová verze GeckoView; když je, zvedne se v `app/build.gradle.kts` spolu s verzí PNetu a APK se sestaví samo.

## PNet Lite

Lehká verze nad systémovým WebView (modul `lite`, balíček `cz.peki.pnet.lite`, APK kolem 100 kB): stejný vzhled a ovládání, Rychlý přístup, záložky se složkami a importem HTML, historie, blokování reklam a sledování podle domén (vestavěný seznam + vlastní hosts), No ads X, tmavé stránky, překlad přes Google, kamera / mikrofon / poloha na povolení.

- blokování jako uBlock (EasyList, EasyPrivacy, uBlock filters, EasyList Czech/Slovak, aktualizace jednou denně); obecná pravidla schovávání se vkládají jen pro třídy a id, které na stránce opravdu jsou, styly jako `adoptedStyleSheets` (do DOM stránky nic nepřibude); na X schovává reklamy jen No ads X
- diagnostika blokování (menu): zablokované požadavky s pravidlem, povolení domény pro web, Prozkoumat místo (co schovává prvek / proč chybí obrázek)
- správce hesel: nabídne uložení po přihlášení, „Vyplnit přihlášení“ po klepnutí do pole; hesla jen v telefonu, šifrovaná AES-256-GCM klíčem z úložiště klíčů Androidu, volitelně zamčená otiskem / zámkem obrazovky (BiometricPrompt, po ověření 5 minut); šifrovaná záloha s vlastním heslem (PBKDF2 + AES-256-GCM), import CSV (Chrome, Firefox, Proton Pass, Bitwarden) Bez rozšíření, anonymních panelů a obnovy panelů. Telemetrie WebView a Safe Browsing jsou vypnuté. Sestaví se commitem s `[lite]` ve zprávě (Releases, tag `lite-vX`).

## Licence

PNet je pod licencí GNU GPL v3 (soubor `LICENSE`). GeckoView je pod licencí MPL 2.0.
