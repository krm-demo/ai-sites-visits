/*
 * ai-sites-visits beacon — https://github.com/krm-demo/ai-sites-visits (Apache License 2.0)
 *
 * Include once per page:
 *   <script src="https://visits.krm-demo.org/visits.js" defer></script>
 * Count visits per site version too (either attribute):
 *   data-version="v1.2.3"                    the version itself, written into the page by the build
 *   data-version-json="build-site.json"      a JSON file next to the page with a "version" field
 *
 * Sends one request per page view. No cookies, no local storage, no IP address is stored.
 * The site is recognised by the page's origin; pages from unregistered origins (previews) are not counted.
 */
(function () {
  if (navigator.webdriver || !window.fetch) return;
  var script = document.currentScript;
  var api = script ? new URL(script.src).origin : 'https://visits.krm-demo.org';
  var lang = (document.documentElement.lang || '').slice(0, 5);

  function send(version) {
    var url = api + '/hit?l=' + encodeURIComponent(lang) + '&p=' + encodeURIComponent(location.pathname);
    if (version) url += '&v=' + encodeURIComponent(String(version).slice(0, 40));
    fetch(url, { mode: 'cors', credentials: 'omit', keepalive: true, cache: 'no-store' })['catch'](function () {});
  }

  var fixed = script && script.getAttribute('data-version');
  var file = script && script.getAttribute('data-version-json');
  if (fixed || !file) { send(fixed); return; }
  fetch(file, { cache: 'no-cache' })
    .then(function (r) { return r.ok ? r.json() : null; })
    .then(function (info) { send(info && info.version); }, function () { send(null); });
})();
