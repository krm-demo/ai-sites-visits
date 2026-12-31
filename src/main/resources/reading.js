/*
 * ai-sites-visits, reading times — https://github.com/krm-demo/ai-sites-visits (Apache License 2.0)
 *
 * Measures how long each section of the page is on the screen. Include once per page:
 *   <script src="https://visits.krm-demo.org/reading.js" async></script>
 *   data-root="./"             where the site starts, when it is not at the root of its domain
 *   data-sections="main h2[id]"  the headings that begin the sections (this is the default)
 *   data-links                 count also which links are followed from this page: pages of the site, names of other sites
 *
 * A second goes to the section that fills most of the screen, and only while the page is visible and the reader moved,
 * touched or typed something in the last 30 seconds. One request goes out when the page is hidden or closed.
 * Only sums are kept: no cookie, no local storage, no IP address, no number of the reader, nothing about the place.
 * Nothing is measured when the browser asks not to be tracked (Global Privacy Control).
 */
(function () {
  if (navigator.webdriver || navigator.globalPrivacyControl || !window.fetch) return;
  var script = document.currentScript;
  if (!script || window.krmReading) return;
  var api = new URL(script.src).origin;
  var root = new URL(script.getAttribute('data-root') || '/', location.href).pathname;
  var selector = script.getAttribute('data-sections') || 'main h2[id]';
  var IDLE = 30000, MOST = 600, MOST_PAGE = 3600;

  // The key of the list of sections (FNV-1a): the numbers of another list are never mixed with these.
  function keyOf(ids) {
    var h = 0x811c9dc5, s = ids.join(',');
    for (var i = 0; i < s.length; i++) { h ^= s.charCodeAt(i); h = Math.imul(h, 0x01000193); }
    return ('0000000' + (h >>> 0).toString(16)).slice(-8);
  }

  function pathOf(url) { return url.pathname.indexOf(root) === 0 ? '/' + url.pathname.slice(root.length) : url.pathname; }

  function start() {
    var heads = [].slice.call(document.querySelectorAll(selector), 0, 59);
    var area = heads.length ? heads[0].closest('main') || document.body : document.querySelector('main') || document.body;
    var ids = ['top'].concat(heads.map(function (h) { return h.id; }));
    var key = keyOf(ids);
    var seconds = ids.map(function () { return 0; }), seen = seconds.slice(), told = ids.map(function () { return ''; });
    var whole = 0, wholeTold = '', human = false, active = Date.now(), last = Date.now();

    function moved(e) { if (e.isTrusted) { human = true; active = Date.now(); } }
    ['pointermove', 'pointerdown', 'wheel', 'touchmove', 'keydown'].forEach(function (name) {
      window.addEventListener(name, moved, { passive: true, capture: true });
    });

    function tick() {
      var now = Date.now(), dt = Math.min(2, (now - last) / 1000);
      last = now;
      if (document.visibilityState !== 'visible' || now - active > IDLE) return;
      whole += dt;
      var screen = window.innerHeight, frame = area.getBoundingClientRect();
      var edges = [frame.top].concat(heads.map(function (h) { return h.getBoundingClientRect().top; }), frame.bottom);
      var best = -1, most = 0;
      for (var i = 0; i < ids.length; i++) {
        var part = Math.min(screen, edges[i + 1]) - Math.max(0, edges[i]);
        if (part <= 0) continue;
        if (part >= Math.min(120, edges[i + 1] - edges[i])) seen[i] += dt;
        if (part > most) { most = part; best = i; }
      }
      if (best >= 0) seconds[best] += dt;
    }

    function get(query) {
      var url = api + '/read?p=' + encodeURIComponent(pathOf(location)) +
        '&l=' + encodeURIComponent((script.getAttribute('data-lang') || document.documentElement.lang || '').slice(0, 5)) +
        query;
      fetch(url, { mode: 'cors', credentials: 'omit', keepalive: true, cache: 'no-store' })['catch'](function () {});
    }

    // 3::12 is "section 3, 12 seconds"; the next time 3:12:20, "12 were told, now 20".
    function tell() {
      tick();
      if (!human || whole < 1) return;
      var now = Math.min(MOST_PAGE, Math.round(whole));
      if (String(now) === wholeTold) return;
      var parts = [];
      ids.forEach(function (id, i) {
        if (seen[i] < 1 && seconds[i] < 1) return;
        var n = String(Math.min(MOST, Math.round(seconds[i])));
        if (n === told[i]) return;
        parts.push(i + ':' + told[i] + ':' + n);
        told[i] = n;
      });
      get('&k=' + key + '&t=0:' + wholeTold + ':' + now + '&s=' + parts.join(','));
      wholeTold = String(now);
    }

    setInterval(tick, 1000);
    document.addEventListener('visibilitychange', function () {
      if (document.visibilityState === 'hidden') tell(); else { last = active = Date.now(); }
    });
    window.addEventListener('pagehide', tell);

    if (script.hasAttribute('data-links')) document.addEventListener('click', function (e) {
      var a = e.isTrusted && e.target.closest && e.target.closest('a[href]');
      if (!a) return;
      var url = new URL(a.href, location.href);
      if (url.origin === location.origin && url.pathname === location.pathname) return;
      get('&g=' + encodeURIComponent(url.protocol === 'mailto:' ? 'mailto' : url.origin === location.origin ? pathOf(url) : url.hostname));
    }, true);

    window.krmReading = { ids: ids, key: key, seconds: seconds };   // to look at in the console
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start); else start();
})();
