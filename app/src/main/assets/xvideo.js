// PBrowser – sběr videí na X/Twitteru: z odpovědí API (GraphQL) si poznamená MP4 v nejvyšší kvalitě,
// aby šly stáhnout z menu (Stáhnout video). Nic se nikam neposílá, jen se drží v paměti stránky.
(function () {
  if (window.__pekiX) return;
  var store = {}, order = [];
  Object.defineProperty(window, '__pekiX', { value: { store: store, order: order }, enumerable: false });

  function walk(o, depth) {
    if (!o || typeof o !== 'object' || depth > 60) return;
    if (Array.isArray(o)) { for (var i = 0; i < o.length; i++) walk(o[i], depth + 1); return; }
    var media = o.extended_entities && o.extended_entities.media;
    if (media && o.id_str) {
      for (var k = 0; k < media.length; k++) {
        var m = media[k], vi = m.video_info;
        if (!vi || !vi.variants) continue;
        var best = null;
        for (var j = 0; j < vi.variants.length; j++) {
          var v = vi.variants[j];
          if (v.content_type === 'video/mp4' && (!best || (v.bitrate || 0) > (best.bitrate || 0))) best = v;
        }
        if (!best) continue;
        var id = m.id_str || m.media_key || best.url;
        var parts = (m.expanded_url || '').split('/');
        if (!store[id]) order.push(id);
        store[id] = {
          url: best.url,
          user: parts.length > 3 ? parts[3] : '',
          tweet: o.id_str,
          text: (o.full_text || '').replace(/\s+/g, ' ').slice(0, 90),
          w: (m.original_info || {}).width || 0,
          h: (m.original_info || {}).height || 0,
          dur: vi.duration_millis || 0,
          gif: m.type === 'animated_gif'
        };
      }
    }
    for (var key in o) if (Object.prototype.hasOwnProperty.call(o, key)) walk(o[key], depth + 1);
  }
  function take(text) {
    if (!text || typeof text !== 'string' || text.indexOf('video_info') < 0) return;
    try { walk(JSON.parse(text), 0); } catch (e) {}
  }

  var send = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.send = function () {
    this.addEventListener('load', function () {
      try {
        if (this.responseType === '' || this.responseType === 'text') take(this.responseText);
        else if (this.responseType === 'json') take(JSON.stringify(this.response));
      } catch (e) {}
    });
    return send.apply(this, arguments);
  };
  var f = window.fetch;
  if (f) {
    window.fetch = function () {
      return f.apply(this, arguments).then(function (r) {
        try {
          if (/graphql|\/i\/api\//.test(r.url || '')) r.clone().text().then(take, function () {});
        } catch (e) {}
        return r;
      });
    };
  }
})();
