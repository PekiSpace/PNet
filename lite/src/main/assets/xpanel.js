// PNet Lite – Ovládací panel pro X (x.com / twitter.com). Vlastní kód PNetu.
// Nastavení přichází od aplikace v window.__pnx (před tímto skriptem). Nic nikam neposílá ani neukládá.
//
// Tři vrstvy:
//  1. data   – z odpovědí X (GraphQL) se vyřadí reklamy, doporučení, reposty … dřív, než je X vykreslí
//              (žádné prázdné místo, žádné přeskakování při rolování)
//  2. styly  – schování tlačítek, čísel a nabídek přes CSS
//  3. stránka – drobnosti, které jinak nejdou (výchozí karta Sledované, čisté odkazy při kopírování)
(() => {
  "use strict";
  if (window.__pnxRun) return;
  window.__pnxRun = true;
  const S = window.__pnx || {};
  if (!S.enabled) return;

  // ---------------------------------------------------------------- 1. data

  const TIMELINES = /^(HomeTimeline|HomeLatestTimeline|ListLatestTweetsTimeline)$/;
  const SUGGESTED = /^(who-to-follow|who-to-subscribe|topics?-to-follow|communit(y|ies)-to-join|messageprompt|relevanceprompt|tweetdetailrelatedtweets|explore-more|pinned-?topics|related-?users)/i;

  // ztlumená slova: jedno na řádek, /výraz/ = regulární výraz
  const muted = [];
  for (const line of String(S.mutedWords || "").split("\n")) {
    const w = line.trim();
    if (!w) continue;
    try {
      const m = /^\/(.+)\/([a-z]*)$/.exec(w);
      if (m) muted.push(new RegExp(m[1], m[2].includes("i") ? m[2] : m[2] + "i"));
      else muted.push(new RegExp("(^|[^\\p{L}\\p{N}_])" + w.replace(/[.*+?^${}()|[\]\\]/g, "\\$&") + "($|[^\\p{L}\\p{N}_])", "iu"));
    } catch (e) {}
  }

  const tweetOf = (ic) => {
    let r = ic && ic.tweet_results && ic.tweet_results.result;
    if (r && r.__typename === "TweetWithVisibilityResults") r = r.tweet;
    return r && r.legacy ? r : null;
  };
  const userOf = (t) => {
    const u = t && t.core && t.core.user_results && t.core.user_results.result;
    return u || null;
  };
  const textOf = (t) => {
    let s = (t.legacy && t.legacy.full_text) || "";
    const n = t.note_tweet && t.note_tweet.note_tweet_results && t.note_tweet.note_tweet_results.result;
    if (n && n.text) s += "\n" + n.text;
    const u = userOf(t);
    if (u) {
      const sn = (u.core && u.core.screen_name) || (u.legacy && u.legacy.screen_name);
      if (sn) s += "\n@" + sn;
    }
    return s;
  };
  const following = (u) => {
    if (!u) return false;
    if (u.relationship_perspectives && u.relationship_perspectives.following) return true;
    return !!(u.legacy && u.legacy.following);
  };

  // co s jednou položkou časové osy: true = vyřadit
  const dropItem = (entryId, ic, ctx, parentId) => {
    if (!ic) return false;
    if (S.hideAds && (ic.promotedMetadata || /^promoted/i.test(entryId))) return true;
    const t = tweetOf(ic);
    if (!t) return false;
    if (ctx.focal && t.rest_id === ctx.focal) return false;   // otevřený příspěvek se nikdy neschovává
    const lg = t.legacy;
    if (S.hideRetweets && ctx.timeline && lg.retweeted_status_result) return true;
    if (S.hideQuotes && (ctx.timeline || ctx.op === "SearchTimeline") && (t.quoted_status_result || lg.is_quote_status) && !lg.retweeted_status_result) return true;
    if (S.hidePremiumReplies && ctx.op === "TweetDetail" && /^conversationthread-/.test(parentId || entryId)) {
      const u = userOf(t);
      if (u && u.is_blue_verified && !following(u) && u.rest_id !== ctx.author) return true;
    }
    if (muted.length) {
      let s = textOf(t);
      const rt = lg.retweeted_status_result && lg.retweeted_status_result.result;
      const rtt = rt && (rt.tweet || rt);
      if (rtt && rtt.legacy) s += "\n" + textOf(rtt);
      if (muted.some((re) => re.test(s))) return true;
    }
    return false;
  };

  let dropped = 0;
  const filterEntries = (entries, ctx) => {
    for (let i = entries.length - 1; i >= 0; i--) {
      const e = entries[i];
      if (!e || typeof e.entryId !== "string") continue;
      const id = e.entryId;
      if ((S.hideAds && /^promoted/i.test(id)) || (S.hideSuggested && SUGGESTED.test(id))) {
        entries.splice(i, 1);
        dropped++;
        continue;
      }
      const c = e.content || e.item || {};
      if (Array.isArray(c.items)) {
        // modul (vlákno, skupina příspěvků) – vyřadí se položky, prázdný modul celý
        for (let k = c.items.length - 1; k >= 0; k--) {
          const it = c.items[k];
          const iic = it && it.item && (it.item.itemContent || (it.item.content && it.item.content.itemContent));
          if (dropItem(it && it.entryId || id, iic, ctx, id)) { c.items.splice(k, 1); dropped++; }
        }
        if (!c.items.length) entries.splice(i, 1);
        continue;
      }
      if (dropItem(id, c.itemContent || (c.content && c.content.itemContent), ctx)) {
        entries.splice(i, 1);
        dropped++;
      }
    }
  };

  // citlivý obsah: X rozmazává podle příznaků v datech
  const unblur = (o, depth) => {
    if (!o || typeof o !== "object" || depth > 60) return;
    if (Array.isArray(o)) { for (const v of o) unblur(v, depth + 1); return; }
    if (o.possibly_sensitive === true) o.possibly_sensitive = false;
    if ("sensitive_media_warning" in o) delete o.sensitive_media_warning;
    if ("ext_sensitive_media_warning" in o) delete o.ext_sensitive_media_warning;
    if ("mediaVisibilityResults" in o) delete o.mediaVisibilityResults;
    if ("media_visibility_results" in o) delete o.media_visibility_results;
    for (const k in o) { const v = o[k]; if (v && typeof v === "object") unblur(v, depth + 1); }
  };

  // projde odpověď a najde všechna pole entries / moduleItems (instrukce časové osy)
  const walk = (o, ctx, depth) => {
    if (!o || typeof o !== "object" || depth > 40) return;
    if (Array.isArray(o)) { for (const v of o) walk(v, ctx, depth + 1); return; }
    if (Array.isArray(o.entries)) filterEntries(o.entries, ctx);
    if (Array.isArray(o.moduleItems)) filterEntries(o.moduleItems, ctx);
    for (const k in o) { const v = o[k]; if (v && typeof v === "object" && k !== "entries" && k !== "moduleItems") walk(v, ctx, depth + 1); }
  };

  const opOf = (url) => {
    const m = /\/graphql\/[^/]+\/([A-Za-z]+)/.exec(String(url || ""));
    return m ? m[1] : null;
  };
  const focalOf = (url) => {
    try {
      const v = new URL(url, location.href).searchParams.get("variables");
      const j = v && JSON.parse(v);
      return j && (j.focalTweetId || j.tweetId) || null;
    } catch (e) { return null; }
  };
  const authorOf = (json, focal) => {
    if (!focal) return null;
    let found = null;
    const find = (o, d) => {
      if (found || !o || typeof o !== "object" || d > 40) return;
      if (o.rest_id === focal && o.core) { const u = userOf(o); found = u && u.rest_id; return; }
      for (const k in o) find(o[k], d + 1);
    };
    find(json, 0);
    return found;
  };

  const process = (json, url) => {
    const op = opOf(url);
    if (!op) return false;
    const before = dropped;
    const focal = op === "TweetDetail" ? focalOf(url) : null;
    const ctx = { op, timeline: TIMELINES.test(op), focal, author: authorOf(json, focal) };
    walk(json, ctx, 0);
    if (S.unblur) unblur(json, 0);
    return dropped !== before || !!S.unblur;
  };

  const filterText = (t, url) => {
    if (typeof t !== "string" || t.charAt(0) !== "{") return t;
    try {
      const j = JSON.parse(t);
      return process(j, url) ? JSON.stringify(j) : t;
    } catch (e) { return t; }
  };

  try {
    const XP = XMLHttpRequest.prototype;
    const open = XP.open;
    XP.open = function (m, url) { this.__pnxUrl = String(url); return open.apply(this, arguments); };
    const dText = Object.getOwnPropertyDescriptor(XP, "responseText");
    const dResp = Object.getOwnPropertyDescriptor(XP, "response");
    const cache = new WeakMap();
    const done = new WeakSet();
    const fromText = (xhr, raw) => {
      if (xhr.readyState !== 4 || !opOf(xhr.__pnxUrl)) return raw;
      let c = cache.get(xhr);
      if (!c || c.raw !== raw) { c = { raw, out: filterText(raw, xhr.__pnxUrl) }; cache.set(xhr, c); }
      return c.out;
    };
    if (dText && dText.get) Object.defineProperty(XP, "responseText", {
      configurable: true, enumerable: dText.enumerable,
      get() { return fromText(this, dText.get.call(this)); }
    });
    if (dResp && dResp.get) Object.defineProperty(XP, "response", {
      configurable: true, enumerable: dResp.enumerable,
      get() {
        const r = dResp.get.call(this);
        if (this.readyState !== 4 || !opOf(this.__pnxUrl)) return r;
        if (typeof r === "string") return fromText(this, r);
        if (r && typeof r === "object" && this.responseType === "json" && !done.has(r)) {
          done.add(r);
          try { process(r, this.__pnxUrl); } catch (e) {}
        }
        return r;
      }
    });
  } catch (e) {}
  try {
    const f = window.fetch;
    if (f) window.fetch = function (input) {
      const url = typeof input === "string" ? input : (input && input.url) || "";
      const p = f.apply(this, arguments);
      if (!opOf(url)) return p;
      return p.then((res) => {
        const ct = res.headers.get("content-type") || "";
        if (!res.ok || ct.indexOf("json") < 0) return res;
        return res.clone().text().then((t) => {
          const out = filterText(t, url);
          if (out === t) return res;
          return new Response(out, { status: res.status, statusText: res.statusText, headers: res.headers });
        }, () => res);
      });
    };
  } catch (e) {}

  // ---------------------------------------------------------------- 2. styly

  const css = [];
  const hide = (sel) => css.push(sel + "{display:none!important}");
  const COUNTS = ["reply", "retweet", "unretweet", "like", "unlike", "bookmark", "removeBookmark"]
    .map((t) => '[data-testid="' + t + '"] [data-testid="app-text-transition-container"]').join(",");
  if (S.hideViews) hide('a[href$="/analytics"],a[href*="/status/"][href$="/analytics"]');
  if (S.hideMetrics) css.push(COUNTS + "{visibility:hidden!important}");
  if (S.hideProfileMetrics) hide('[data-testid="primaryColumn"] a[href$="/following"]>span:first-child,' +
    '[data-testid="primaryColumn"] a[href$="/followers"]>span:first-child,[data-testid="primaryColumn"] a[href$="/verified_followers"]>span:first-child');
  if (S.reducedInteraction) hide('article [role="group"]');
  if (S.hideShare) hide('article [role="group"] button[aria-label^="Share"],article [role="group"] button[aria-label^="Sdílet"]');
  if (S.hideBookmark) hide('article [data-testid="bookmark"],article [data-testid="removeBookmark"]');
  if (S.hideGrok) hide('a[href^="/i/grok"],a[href*="grok.com"],[data-testid="GrokDrawer"],[data-testid="grokImgGen"],' +
    'button[aria-label*="Grok"],a[aria-label*="Grok"]');
  if (S.hidePremium) hide('a[href^="/i/premium"],a[href^="/i/verified"],a[href*="premium_sign_up"],a[href*="premium-business"],' +
    '[data-testid="super-upsell-UpsellCardRenderProperties"],[data-testid="verified_profile_upsell"]');
  if (S.hideCommunities) hide('[role="navigation"] a[href$="/communities"],a[href^="/i/communities"]');
  if (S.hideCompose) hide('a[href="/compose/post"],a[href="/compose/tweet"],[data-testid="FloatingActionButtons_Tweet_Button"]');
  if (S.hideBusiness) hide('a[href="/jobs"],a[href^="/i/jobs"],a[href^="/i/monetization"],a[href*="ads.x.com"],a[href*="ads.twitter.com"],' +
    'a[href^="/i/verified-orgs"],a[href*="/i/premium-business"],a[href^="/i/money"]');
  if (S.noChirp) css.push('body,body *:not(svg):not(path){font-family:system-ui,-apple-system,"Segoe UI",Roboto,sans-serif!important}');
  if (S.customCss) css.push(String(S.customCss));

  const addCss = () => {
    if (!css.length || document.getElementById("pnx-css")) return;
    const st = document.createElement("style");
    st.id = "pnx-css";
    st.textContent = css.join("\n");
    (document.head || document.documentElement).appendChild(st);
  };
  addCss();

  // ---------------------------------------------------------------- 3. stránka

  // čisté odkazy na příspěvky (bez ?s=…&t=…)
  const CLEAN = /(https:\/\/(?:www\.|mobile\.)?(?:x|twitter)\.com\/[A-Za-z0-9_]+\/status\/\d+)(?:\/[a-z]+(?:\/\d+)?)?\?[^\s"'<>]*/g;
  const clean = (s) => typeof s === "string" ? s.replace(CLEAN, "$1") : s;
  if (S.cleanLinks) {
    try {
      const cb = navigator.clipboard;
      if (cb && cb.writeText) {
        const w = cb.writeText.bind(cb);
        cb.writeText = (t) => w(clean(t));
      }
    } catch (e) {}
    try {
      if (navigator.share) {
        const sh = navigator.share.bind(navigator);
        navigator.share = (d) => sh(d ? Object.assign({}, d, { url: clean(d.url), text: clean(d.text) }) : d);
      }
    } catch (e) {}
    document.addEventListener("copy", (e) => {
      const t = String(window.getSelection() || "");
      const c = clean(t);
      if (c !== t && e.clipboardData) { e.clipboardData.setData("text/plain", c); e.preventDefault(); }
    }, true);
  }

  // výchozí karta Sledované: po příchodu na /home se jednou přepne na druhou kartu
  let wantFollowing = false, since = 0;
  const route = () => {
    if (location.pathname === "/home") { wantFollowing = true; since = Date.now(); }
    else wantFollowing = false;
  };
  const checkTabs = () => {
    if (!wantFollowing) return;
    if (Date.now() - since > 8000) { wantFollowing = false; return; }
    const list = document.querySelector('[data-testid="primaryColumn"] [role="tablist"]');
    const tabs = list ? list.querySelectorAll('[role="tab"]') : [];
    if (tabs.length < 2) return;
    wantFollowing = false;
    if (tabs[1].getAttribute("aria-selected") !== "true") tabs[1].click();
  };
  if (S.defaultFollowing) {
    for (const k of ["pushState", "replaceState"]) {
      const o = history[k];
      history[k] = function () {
        const before = location.pathname;
        const r = o.apply(this, arguments);
        if (location.pathname !== before) route();
        return r;
      };
    }
    window.addEventListener("popstate", route);
    route();
  }

  let queued = false;
  const tick = () => {
    queued = false;
    addCss();
    checkTabs();
  };
  const start = () => {
    addCss();
    new MutationObserver(() => {
      if (queued || !wantFollowing) return;
      queued = true;
      requestAnimationFrame(tick);
    }).observe(document.documentElement, { childList: true, subtree: true });
    tick();
  };
  if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", start, { once: true });
  else start();
})();
