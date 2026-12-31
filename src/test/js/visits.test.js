// The page-view beacon in a tiny make-believe browser: the page and the version it sends.
'use strict';
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const CODE = fs.readFileSync(path.join(__dirname, '../../main/resources/visits.js'), 'utf8');

function hit(href, attributes, navigator = {}) {
  const sent = [];
  const fetch = url => { sent.push(new URL(url)); return Promise.resolve(); };
  vm.runInNewContext(CODE, {
    document: { documentElement: { lang: 'ru' }, currentScript: { src: 'https://visits.krm-demo.org/visits.js', getAttribute: n => attributes[n] ?? null } },
    window: { fetch }, fetch, navigator, URL, encodeURIComponent, location: new URL(href)
  });
  return sent;
}

test('the page is sent as it stands in the address', () => {
  const [url] = hit('https://krm-demo.org/fft.ru.html?from=x#s3', { 'data-version': 'v1.2.3' });
  assert.equal(url.href, 'https://visits.krm-demo.org/hit?l=ru&p=%2Ffft.ru.html&v=v1.2.3');
});

test('a site in a folder has the same pages as one at the root', () => {
  const root = { 'data-root': './' };
  assert.equal(hit('https://krm-demo.github.io/krm-demo-org-site/fft.ru.html', root)[0].searchParams.get('p'), '/fft.ru.html');
  assert.equal(hit('https://krm-demo.github.io/krm-demo-org-site/', root)[0].searchParams.get('p'), '/');
  assert.equal(hit('https://krm-demo.org/', root)[0].searchParams.get('p'), '/');
});

test('an automated browser is not counted', () => {
  assert.deepEqual(hit('https://krm-demo.org/', {}, { webdriver: true }), []);
});
