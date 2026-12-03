/*
 * ai-sites-visits beacon — https://github.com/krm-demo/ai-sites-visits (Apache License 2.0)
 * Include once per page:  <script src="https://visits.krm-demo.org/visits.js" defer></script>
 * Sends one request per page view. No cookies, no local storage, no IP address is stored.
 * The site is recognised by the page's origin; pages from unregistered origins (previews) are not counted.
 */
(function () {
  if (navigator.webdriver) return;
  var script = document.currentScript;
  var api = script ? new URL(script.src).origin : 'https://visits.krm-demo.org';
  var lang = (document.documentElement.lang || '').slice(0, 5);
  var url = api + '/hit?l=' + encodeURIComponent(lang) + '&p=' + encodeURIComponent(location.pathname);
  try {
    fetch(url, { mode: 'cors', credentials: 'omit', keepalive: true, cache: 'no-store' })['catch'](function () {});
  } catch (e) { /* old browser: not counted */ }
})();
