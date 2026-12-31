// The reading beacon in a tiny make-believe browser: which section gets the seconds, what is sent and when.
'use strict';
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const CODE = fs.readFileSync(path.join(__dirname, '../../main/resources/reading.js'), 'utf8');

// A page of 800 px high sections "s1", "s2" after a "top" of 400 px, in a window 1000 px high.
function browser({ attributes = {}, navigator = {}, href = 'https://krm-demo.org/fft.ru.html' } = {}) {
  const b = { now: 1_000_000, scroll: 0, sent: [], timers: [], win: {}, doc: {} };
  const at = (top, height) => ({ getBoundingClientRect: () => ({ top: top - b.scroll, bottom: top + height - b.scroll }) });
  const main = at(0, 2000);
  const heads = [['s1', 400], ['s2', 1200]].map(([id, top]) => ({ id, closest: () => main, ...at(top, 40) }));
  const document = {
    readyState: 'complete', visibilityState: 'visible', documentElement: { lang: 'ru' }, body: main,
    currentScript: { src: 'https://visits.krm-demo.org/reading.js', getAttribute: n => attributes[n] ?? null, hasAttribute: n => n in attributes },
    querySelectorAll: () => heads, querySelector: () => main,
    addEventListener: (n, f) => { (b.doc[n] ||= []).push(f); }
  };
  const window = { innerHeight: 1000, addEventListener: (n, f) => { (b.win[n] ||= []).push(f); }, fetch: true };
  const context = vm.createContext({
    document, window, navigator, URL, Math, encodeURIComponent, location: new URL(href),
    Date: { now: () => b.now }, setInterval: f => b.timers.push(f),
    fetch: url => { b.sent.push(new URL(url)); return Promise.resolve(); }
  });
  vm.runInContext(CODE, context);
  b.window = window;
  b.move = () => b.win.pointermove.forEach(f => f({ isTrusted: true }));
  b.wait = (s, moving = true) => { for (let i = 0; i < s; i++) { b.now += 1000; if (moving) b.move(); b.timers.forEach(f => f()); } };
  b.hide = () => { document.visibilityState = 'hidden'; b.doc.visibilitychange.forEach(f => f()); };
  b.show = () => { document.visibilityState = 'visible'; b.doc.visibilitychange.forEach(f => f()); };
  return b;
}

test('the section that fills most of the screen gets the seconds', () => {
  const b = browser();
  b.wait(5);          // top 400 px, s1 600 px
  b.scroll = 1000;    // s1 200 px, s2 800 px
  b.wait(20);
  b.hide();
  assert.equal(b.sent.length, 1);
  const q = b.sent[0].searchParams;
  assert.equal(b.sent[0].pathname, '/read');
  assert.equal(q.get('p'), '/fft.ru.html');
  assert.equal(q.get('l'), 'ru');
  assert.match(q.get('k'), /^[0-9a-f]{8}$/);
  assert.equal(q.get('t'), '0::25');
  assert.equal(q.get('s'), '0::0,1::5,2::20', 'the top was seen, but never the biggest');
});

test('coming back tells what was told before', () => {
  const b = browser();
  b.wait(10);
  b.hide();
  b.wait(100);        // hidden: nothing counts
  b.show();
  b.wait(5);
  b.hide();
  assert.equal(b.sent[1].searchParams.get('t'), '0:10:15');
  assert.equal(b.sent[1].searchParams.get('s'), '1:10:15');
  b.show(); b.hide();
  assert.equal(b.sent.length, 2, 'nothing new, nothing sent');
});

test('a page nobody touches is not counted, an idle reader for 30 seconds only', () => {
  const nobody = browser();
  nobody.wait(60, false);
  nobody.hide();
  assert.equal(nobody.sent.length, 0);
  const idle = browser();
  idle.wait(1);
  idle.wait(300, false);
  idle.hide();
  assert.equal(idle.sent[0].searchParams.get('t'), '0::31');
});

test('robots and readers who ask not to be tracked are left alone', () => {
  assert.equal(browser({ navigator: { webdriver: true } }).timers.length, 0);
  assert.equal(browser({ navigator: { globalPrivacyControl: true } }).timers.length, 0);
});

test('a site in a folder, and links only where asked for', () => {
  const b = browser({ attributes: { 'data-root': '/krm-demo-org-site/', 'data-links': '' },
    href: 'https://krm-demo.github.io/krm-demo-org-site/about.en.html' });
  const click = href => b.doc.click.forEach(f => f({ isTrusted: true, target: { closest: () => ({ href }) } }));
  click('https://krm-demo.github.io/krm-demo-org-site/fft.en.html#s3');
  click('https://github.com/krm-demo');
  click('mailto:someone@example.com');
  click('https://krm-demo.github.io/krm-demo-org-site/about.en.html#s2');
  assert.deepEqual(b.sent.map(u => u.searchParams.get('g')), ['/fft.en.html', 'github.com', 'mailto']);
  assert.equal(b.sent[0].searchParams.get('p'), '/about.en.html');
  assert.equal(browser().doc.click, undefined);
});
