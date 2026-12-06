// PNet – blokování reklam a sledování (stejné jádro jako PNet Lite, Filters.java přepsané do JS).
// Filtry ve formátu uBlock Origin / Adblock Plus (EasyList, EasyPrivacy, uBlock filters, EasyList Czech/Slovak):
// síťová pravidla (||domena^, cesty, *, ^, |, $volby, @@výjimky, /regex/) a schovávání prvků (##, #@#).
// Procedurální pravidla a skriptlety (#?#, ##+js, :has-text …) přeskakuje – stejně jako Lite.
// Texty seznamů dodává aplikace (stahuje je jednou denně), sem se nic odjinud nestahuje.
"use strict";

const T_SCRIPT = 1, T_IMAGE = 2, T_CSS = 4, T_XHR = 8, T_FRAME = 16, T_FONT = 32, T_MEDIA = 64,
  T_OBJECT = 128, T_PING = 256, T_SOCKET = 512, T_OTHER = 1024, T_DOC = 2048;
const T_ALL = 4095 & ~T_DOC;

const TYPES = {
  sub_frame: T_FRAME, stylesheet: T_CSS, script: T_SCRIPT, image: T_IMAGE, imageset: T_IMAGE,
  object: T_OBJECT, object_subrequest: T_OBJECT, xmlhttprequest: T_XHR, xslt: T_OTHER, ping: T_PING,
  beacon: T_PING, font: T_FONT, media: T_MEDIA, websocket: T_SOCKET, csp_report: T_OTHER, other: T_OTHER,
  speculative: T_OTHER, web_manifest: T_OTHER, json: T_XHR
};

function isSep(c) {
  return !(c >= "a" && c <= "z" || c >= "0" && c <= "9" || c >= "A" && c <= "Z" || c === "_" || c === "-" || c === "." || c === "%");
}

function hostIn(host, list) {
  for (const d of list) {
    if (host === d || host.length > d.length && host.endsWith(d) && host.charAt(host.length - d.length - 1) === ".") return true;
  }
  return false;
}

const TWO = new Set(["co", "com", "org", "net", "gov", "ac", "edu", "or", "ne"]);

/** Přibližná registrovatelná doména (eTLD+1). */
function base(host) {
  if (!host) return "";
  const p = host.split(".");
  if (p.length <= 2) return host;
  const two = p[p.length - 1].length === 2 && TWO.has(p[p.length - 2]);
  return p.slice(p.length - (two ? 3 : 2)).join(".");
}

// ------------------------------------------------------------------ pravidlo

function segAt(u, p, seg) {
  const len = u.length;
  for (let k = 0; k < seg.length; k++) {
    const c = seg.charAt(k);
    if (c === "^") {
      if (p === len) return k === seg.length - 1 ? len : -1;
      if (!isSep(u.charAt(p))) return -1;
      p++;
    } else {
      if (p >= len || u.charAt(p) !== c) return -1;
      p++;
    }
  }
  return p;
}

function mSegs(r, u, si, pos, anchored) {
  const segs = r.segs;
  if (si === segs.length) return !r.endAnchor || pos === u.length;
  const seg = segs[si];
  const last = si === segs.length - 1;
  if (anchored) {
    const e = segAt(u, pos, seg);
    if (e < 0) return false;
    if (last) return !r.endAnchor || e === u.length;
    return mSegs(r, u, si + 1, e, false);
  }
  const c0 = seg.charAt(0);
  for (let j = pos; j <= u.length; j++) {
    if (c0 !== "^") {
      const k = u.indexOf(c0, j);
      if (k < 0) return false;
      j = k;
    }
    const e = segAt(u, j, seg);
    if (e < 0) continue;
    if (last) {
      if (!r.endAnchor || e === u.length) return true;
      continue;
    }
    if (mSegs(r, u, si + 1, e, false)) return true;
  }
  return false;
}

function matchUrl(r, u, hs, he) {
  if (r.regex) return r.regex.test(u);
  if (r.segs.length === 0) return true;
  if (r.hostAnchor) {
    if (r.leadWild) return mSegs(r, u, 0, hs, false);
    for (let i = hs; i < he; i++) {
      if (i === hs || u.charAt(i - 1) === ".") {
        if (mSegs(r, u, 0, i, true)) return true;
      }
    }
    return false;
  }
  if (r.startAnchor && !r.leadWild) return mSegs(r, u, 0, 0, true);
  return mSegs(r, u, 0, 0, false);
}

function matches(r, u, hs, he, type, third, page) {
  if ((r.types & type) === 0) return false;
  if (r.party === 1 && third || r.party === 2 && !third) return false;
  if (r.inc || r.exc) {
    if (!page) return false;
    if (r.exc && hostIn(page, r.exc)) return false;
    if (r.inc && !hostIn(page, r.inc)) return false;
  }
  return matchUrl(r, u, hs, he);
}

function isTok(c) {
  return c >= "a" && c <= "z" || c >= "0" && c <= "9" || c === "%";
}

function find(idx, any, u, hs, he, type, third, page, docOnly) {
  const n = u.length;
  let i = 0;
  while (i < n) {
    if (!isTok(u.charAt(i))) { i++; continue; }
    const s = i;
    while (i < n && isTok(u.charAt(i))) i++;
    if (i - s < 3) continue;
    const rs = idx.get(u.substring(s, i));
    if (!rs) continue;
    for (const r of rs) {
      if (docOnly && r.special === 0) continue;
      if (matches(r, u, hs, he, type, third, page)) return r;
    }
  }
  for (const r of any) {
    if (docOnly && r.special === 0) continue;
    if (matches(r, u, hs, he, type, third, page)) return r;
  }
  return null;
}

// ------------------------------------------------------------------ jádro

class Engine {
  constructor() {
    this.blockHosts = new Set();
    this.block = new Map();
    this.allow = new Map();
    this.blockAny = [];
    this.allowAny = [];
    this.genericHideHosts = new Set();
    this.genericSet = new Set();
    this.genKeyed = new Map();
    this.genComplex = [];
    this.hide = new Map();
    this.unhide = new Map();
    this.netCount = 0;
    this.cosCount = 0;
    this.lastPage = null;
    this.lastPageAllowed = false;
  }

  /** Stránka s výjimkou @@…$document – na ní se neblokuje nic. */
  pageAllowed(pageUrl) {
    if (!pageUrl) return false;
    if (pageUrl === this.lastPage) return this.lastPageAllowed;
    let a = false;
    try {
      const h = new URL(pageUrl).hostname.toLowerCase();
      const u = pageUrl.toLowerCase();
      const hs = u.indexOf(h);
      if (h && hs >= 0) {
        const r = find(this.allow, this.allowAny, u, hs, hs + h.length, T_DOC, false, h, true);
        a = !!r && r.special === 1;
      }
    } catch (e) {}
    this.lastPage = pageUrl;
    this.lastPageAllowed = a;
    return a;
  }

  /** Proč se požadavek blokuje (pravidlo), nebo null. */
  why(url, host, pageHost, type) {
    if (!host) return null;
    const u = url.toLowerCase();
    const h = host.toLowerCase();
    let hs = u.indexOf("://");
    hs = hs < 0 ? 0 : hs + 3;
    const at = u.indexOf("@", hs), slash = u.indexOf("/", hs);
    if (at >= 0 && (slash < 0 || at < slash)) hs = at + 1;
    let he = hs + h.length;
    if (!u.startsWith(h, hs)) {
      hs = u.indexOf(h);
      if (hs < 0) return null;
      he = hs + h.length;
    }
    const third = !!pageHost && base(h) !== base(pageHost);
    let hit = null, hostHit = null;
    for (let x = h; ;) {
      if (this.blockHosts.has(x)) { hostHit = x; break; }
      const d = x.indexOf(".");
      if (d < 0) break;
      x = x.substring(d + 1);
    }
    if (hostHit === null) {
      hit = find(this.block, this.blockAny, u, hs, he, type, third, pageHost, false);
      if (!hit) return null;
      if (hit.important) return hit.text;
    }
    if (find(this.allow, this.allowAny, u, hs, he, type, third, pageHost, false)) return null;
    return hostHit !== null ? "||" + hostHit + "^" : hit.text;
  }

  /** Selektory ke schování na webu a obecné selektory s výjimkou na webu. */
  cosmetic(host) {
    const on = new Set(), off = new Set();
    for (let x = host; x;) {
      const l = this.hide.get(x);
      if (l) for (const s of l) on.add(s);
      const s = this.unhide.get(x);
      if (s) for (const y of s) off.add(y);
      const d = x.indexOf(".");
      x = d < 0 ? null : x.substring(d + 1);
    }
    for (const s of off) on.delete(s);
    return { on: on, off: off };
  }

  genericHidden(host) {
    for (let x = host; x;) {
      if (this.genericHideHosts.has(x)) return true;
      const d = x.indexOf(".");
      x = d < 0 ? null : x.substring(d + 1);
    }
    return false;
  }

  /** CSS pro tokeny (".trida", "#id") nalezené na stránce. */
  genFor(tokens, off) {
    let css = "";
    for (const t of tokens) {
      const l = this.genKeyed.get(t);
      if (!l) continue;
      for (const s of l) if (!off.has(s)) css += s + "{display:none!important}\n";
    }
    return css;
  }
}

// ------------------------------------------------------------------ čtení seznamů

const TOKEN = /[a-z0-9%]{3,}/g;
const BAD_TOKENS = new Set(["http", "https", "www", "com", "net", "org", "html", "php", "js", "jpg", "png", "gif", "css",
  "static", "cdn", "assets", "img", "images"]);
const PROCEDURAL = [":has-text(", ":-abp-", ":upward(", ":xpath(", ":matches-css", ":min-text-length(",
  ":watch-attr(", ":remove(", ":style(", ":matches-path(", ":matches-attr(", ":others(", ":matches-media(", ":if(",
  ":if-not(", ":nth-ancestor(", ":remove-attr(", ":remove-class(", ":matches-prop(", ":shadow("];

const OPT_TYPES = {
  script: T_SCRIPT, image: T_IMAGE, stylesheet: T_CSS, css: T_CSS, xmlhttprequest: T_XHR, xhr: T_XHR,
  subdocument: T_FRAME, frame: T_FRAME, font: T_FONT, media: T_MEDIA, object: T_OBJECT, "object-subrequest": T_OBJECT,
  ping: T_PING, beacon: T_PING, websocket: T_SOCKET, other: T_OTHER
};

function env(expr) {
  if (expr.includes("||")) return expr.split("||").some((p) => env(p.trim()));
  if (expr.includes("&&")) return expr.split("&&").every((p) => env(p.trim()));
  const neg = expr.startsWith("!");
  const k = (neg ? expr.substring(1) : expr).replace(/[()]/g, "").trim();
  // Gecko na Androidu: Firefox, mobil, MV2
  const v = k === "env_firefox" || k === "env_gecko" || k === "env_mobile" || k === "env_mv2";
  return neg !== v;
}

/** Klíč selektoru (".trida" / "#id" na začátku, případně za názvem značky), nebo null. */
function key(sel) {
  const n = sel.length;
  let i = 0;
  while (i < n && /[a-zA-Z0-9]/.test(sel.charAt(i))) i++;
  if (i >= n) return null;
  const c = sel.charAt(i);
  if (c !== "." && c !== "#") return null;
  const s = i + 1;
  let e = s;
  while (e < n && /[a-zA-Z0-9_-]/.test(sel.charAt(e))) e++;
  if (e === s) return null;
  if (e < n && sel.charAt(e) === "\\") return null;
  if (sel.indexOf(",") >= 0) return null;
  return c + sel.substring(s, e);
}

class Builder {
  constructor() {
    this.block = new Map();
    this.allow = new Map();
    this.blockAny = [];
    this.allowAny = [];
    this.blockHosts = new Set();
    this.genericHideHosts = new Set();
    this.generic = new Set();
    this.genericExc = new Set();
    this.hide = new Map();
    this.unhide = new Map();
    this.badfilters = new Set();
    this.count = 0;
  }

  read(text) {
    const lines = [];
    const cond = [];
    let active = true;
    for (let line of text.split("\n")) {
      line = line.trim();
      if (!line) continue;
      if (line.startsWith("!#if ")) {
        cond.push(active);
        active = active && env(line.substring(5).trim());
        continue;
      }
      if (line.startsWith("!#else")) {
        const outer = cond.length === 0 || cond[cond.length - 1];
        active = outer && !active;
        continue;
      }
      if (line.startsWith("!#endif")) {
        active = cond.length === 0 ? true : cond.pop();
        continue;
      }
      if (!active || line.charAt(0) === "!" || line.charAt(0) === "[") continue;
      if (line.includes("badfilter")) {
        const bf = line.replace(",badfilter", "").replace("$badfilter,", "").replace("$badfilter", "");
        if (bf !== line) {
          this.badfilters.add(bf);
          continue;
        }
      }
      lines.push(line);
    }
    for (const l of lines) {
      if (this.badfilters.has(l)) continue;
      try { this.parse(l); } catch (e) {}
    }
  }

  parse(l) {
    const cs = cosmeticSep(l);
    if (cs >= 0) { this.cosmetic(l, cs); return; }
    if (l.includes("#?#") || l.includes("#$#") || l.includes("#%#") || l.includes("#@?#") || l.includes("#@$#")) return;
    this.network(l);
  }

  cosmetic(l, i) {
    const exc = l.startsWith("#@#", i);
    const sel = l.substring(i + (exc ? 3 : 2)).trim();
    if (!sel || sel.startsWith("+js(") || sel.startsWith("^") || sel.startsWith("+")) return;
    for (const p of PROCEDURAL) if (sel.includes(p)) return;
    if (sel.includes("{") || sel.includes("}")) return;
    const dom = l.substring(0, i).trim().toLowerCase();
    this.count++;
    if (!dom) {
      (exc ? this.genericExc : this.generic).add(sel);
      return;
    }
    const pos = [], neg = [];
    for (let d of dom.split(",")) {
      d = d.trim();
      if (!d || d.endsWith(".*") || d.startsWith("/")) continue;
      if (d.startsWith("~")) neg.push(d.substring(1));
      else pos.push(d);
    }
    const addUn = (d) => {
      let s = this.unhide.get(d);
      if (!s) this.unhide.set(d, s = new Set());
      s.add(sel);
    };
    if (exc) { pos.forEach(addUn); return; }
    if (pos.length === 0) {
      if (neg.length === 0) return;
      this.generic.add(sel);
      neg.forEach(addUn);
      return;
    }
    for (const d of pos) {
      let a = this.hide.get(d);
      if (!a) this.hide.set(d, a = []);
      a.push(sel);
    }
    neg.forEach(addUn);
  }

  network(l) {
    const exc = l.startsWith("@@");
    let s = exc ? l.substring(2) : l;
    let opts = null;
    const isRegex = s.startsWith("/") && (s.endsWith("/") || s.lastIndexOf("/$") > 0);
    let dollar = isRegex ? s.lastIndexOf("/$") + 1 : s.lastIndexOf("$");
    if (isRegex && dollar === 0) dollar = -1;
    if (dollar > 0 || dollar === 0 && !isRegex) {
      opts = s.substring(dollar + 1);
      s = s.substring(0, dollar);
    }
    const r = { segs: [], hostAnchor: false, startAnchor: false, endAnchor: false, leadWild: false, regex: null,
      types: T_ALL, party: 0, inc: null, exc: null, important: false, special: 0, text: l };
    let types = 0, notTypes = 0;
    if (opts !== null) {
      for (let o of opts.split(",")) {
        o = o.trim();
        if (!o) continue;
        const not = o.startsWith("~");
        let k = not ? o.substring(1) : o;
        let v = null;
        const eq = k.indexOf("=");
        if (eq > 0) {
          v = k.substring(eq + 1);
          k = k.substring(0, eq);
        }
        k = k.toLowerCase();
        const t = OPT_TYPES[k];
        if (t) {
          if (not) notTypes |= t;
          else types |= t;
          continue;
        }
        switch (k) {
          case "third-party": case "3p": case "strict3p":
            r.party = not ? 1 : 2;
            break;
          case "first-party": case "1p": case "strict1p":
            r.party = not ? 2 : 1;
            break;
          case "domain": case "from": {
            if (v === null) return;
            const inc = [], ex = [];
            for (const d of v.toLowerCase().split("|")) {
              if (!d || d.endsWith(".*") || d.startsWith("/")) continue;
              if (d.startsWith("~")) ex.push(d.substring(1));
              else inc.push(d);
            }
            if (!inc.length && !ex.length) return;
            if (inc.length) r.inc = inc;
            if (ex.length) r.exc = ex;
            break;
          }
          case "important":
            r.important = true;
            break;
          case "match-case": case "all": case "redirect": case "rewrite": case "empty": case "mp4":
            break;
          case "document": case "doc":
            if (exc) r.special = 1;
            else return;
            break;
          case "generichide": case "ghide": case "elemhide": case "ehide":
            if (!exc) return;
            r.special = 2;
            break;
          default:
            return;
        }
      }
    }
    if (types) r.types = types;
    if (notTypes) r.types = (types || T_ALL) & ~notTypes;
    if (r.special === 1) r.types = T_DOC;
    if (!r.types) return;
    if (r.special === 2) {
      const h = plainHost(s);
      if (h) this.genericHideHosts.add(h);
      return;
    }
    let p = s.toLowerCase();
    let token = null;
    if (isRegex) {
      if (p.length < 3) return;
      try {
        r.regex = new RegExp(s.substring(1, s.length - 1), "i");
      } catch (e) {
        return;
      }
    } else {
      if (p.startsWith("||")) {
        r.hostAnchor = true;
        p = p.substring(2);
      } else if (p.startsWith("|")) {
        r.startAnchor = true;
        p = p.substring(1);
      }
      if (p.endsWith("|")) {
        r.endAnchor = true;
        p = p.substring(0, p.length - 1);
      }
      if (p.startsWith("*")) r.leadWild = true;
      if (p.endsWith("*")) r.endAnchor = false;
      if (!exc && r.hostAnchor && opts === null && p.endsWith("^") && p.indexOf("^") === p.length - 1) {
        const h = p.substring(0, p.length - 1);
        if (/^[a-z0-9.-]+$/.test(h) && h.includes(".")) {
          this.blockHosts.add(h);
          this.count++;
          return;
        }
      }
      if (!p && !r.inc && r.types === T_ALL) return;
      r.segs = p.split("*").filter((x) => x);
      token = tokenOf(p, r);
    }
    this.count++;
    if (token === null) (exc ? this.allowAny : this.blockAny).push(r);
    else {
      const idx = exc ? this.allow : this.block;
      let a = idx.get(token);
      if (!a) idx.set(token, a = []);
      a.push(r);
    }
  }

  build() {
    const e = new Engine();
    e.blockHosts = this.blockHosts;
    e.block = this.block;
    e.allow = this.allow;
    e.blockAny = this.blockAny;
    e.allowAny = this.allowAny;
    e.genericHideHosts = this.genericHideHosts;
    for (const s of this.genericExc) this.generic.delete(s);
    e.genericSet = this.generic;
    for (const sel of this.generic) {
      const k = key(sel);
      if (k === null) e.genComplex.push(sel);
      else {
        let a = e.genKeyed.get(k);
        if (!a) e.genKeyed.set(k, a = []);
        a.push(sel);
      }
    }
    e.hide = this.hide;
    e.unhide = this.unhide;
    e.netCount = this.blockHosts.size + this.blockAny.length + this.allowAny.length;
    for (const l of this.block.values()) e.netCount += l.length;
    for (const l of this.allow.values()) e.netCount += l.length;
    e.cosCount = this.generic.size;
    for (const l of this.hide.values()) e.cosCount += l.length;
    return e;
  }
}

/** Index „##“ nebo „#@#“ (doménová část nesmí obsahovat / ani | ani $). */
function cosmeticSep(l) {
  let i = l.indexOf("#");
  while (i >= 0 && i < l.length - 1) {
    const n = l.charAt(i + 1);
    if (n === "#" || n === "@" && l.startsWith("#@#", i)) {
      const dom = l.substring(0, i);
      if (dom.indexOf("/") >= 0 || dom.indexOf("|") >= 0 || dom.indexOf("$") >= 0) return -1;
      return i;
    }
    if (n === "?" || n === "$" || n === "%") return -1;
    i = l.indexOf("#", i + 1);
  }
  return -1;
}

function plainHost(s) {
  let p = s.toLowerCase();
  if (p.startsWith("||")) p = p.substring(2);
  if (p.endsWith("^")) p = p.substring(0, p.length - 1);
  return /^[a-z0-9.-]+$/.test(p) ? p : null;
}

/** Nejdelší celé slovo vzoru, podle kterého se pravidlo hledá. */
function tokenOf(p, r) {
  let best = null, m;
  TOKEN.lastIndex = 0;
  while ((m = TOKEN.exec(p)) !== null) {
    const s = m.index, e = s + m[0].length;
    const leftOk = s === 0 ? (r.hostAnchor || r.startAnchor) : p.charAt(s - 1) !== "*";
    const rightOk = e === p.length ? r.endAnchor : p.charAt(e) !== "*";
    if (!leftOk || !rightOk) continue;
    const t = m[0];
    if (BAD_TOKENS.has(t)) continue;
    if (best === null || t.length > best.length) best = t;
  }
  return best;
}

// ------------------------------------------------------------------ seznam domén (vestavěný + vlastní hosts)

function readHosts(text, set) {
  for (let line of text.split("\n")) {
    const hash = line.indexOf("#");
    if (hash >= 0) line = line.substring(0, hash);
    line = line.trim();
    if (!line) continue;
    const parts = line.split(/\s+/);
    let d = parts.length > 1 ? parts[1] : parts[0];
    if (d.startsWith("||")) d = d.substring(2);
    const caret = d.indexOf("^");
    if (caret >= 0) d = d.substring(0, caret);
    d = d.toLowerCase();
    if (d === "localhost" || d === "0.0.0.0" || !d.includes(".") || d.includes("/") || d.includes("*")) continue;
    set.add(d);
  }
}

function isAdHost(set, host) {
  let h = host;
  for (;;) {
    if (set.has(h)) return true;
    const dot = h.indexOf(".");
    if (dot < 0 || h.indexOf(".", dot + 1) < 0) return false;
    h = h.substring(dot + 1);
  }
}
