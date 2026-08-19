#!/usr/bin/env node
//
// The fast gate for the injected menu button's DOM hook.
//
// Runs the REAL `assets/ccm-menu-button.js` against a set of pages in headless Chromium - the
// same engine as the app's WebView - and asserts where the button landed. Seconds, no emulator,
// no APK, no network.
//
// Why this exists. Three menu placements reached Ben's phone broken, and the only instrument that
// could have caught any of them was a ~10 minute emulator gate against a single fixture. The third
// one shipped green on that gate and was dead on his phone: the hook matched the permission-mode
// control by its label, his row renders the short form "Auto", the script knew only "Auto mode",
// and the button silently stood down (2026-08-17). The fixture could not have caught it, because
// the fixture said "Accept edits". A hook that has to survive someone else's DOM needs to be tried
// against more than one shape of that DOM, and that has to be cheap enough to run on every edit.
//
// So each case below is a DOM the hook has to get right, and the interesting ones are the DOMs no
// fixture reproduces: the row Ben's screenshot actually shows, a row with nothing but the model
// group, and a transcript that renders a model-named button of its own above the composer.
//
// Usage: node apps/k4y-code/tools/menu-hook-probe.js
// Exit code: 0 iff every case matched its expectation.

const fs = require('fs');
const path = require('path');
const { execSync } = require('child_process');

function loadPlaywright() {
  try {
    return require('playwright');
  } catch (e) { /* not resolvable from here - try the global root below */ }
  try {
    const root = execSync('npm root -g', { encoding: 'utf8' }).trim();
    return require(path.join(root, 'playwright'));
  } catch (e) {
    // Loud, not skipped. A probe that quietly passes when it could not run is worse than no
    // probe: it is the false green this whole file exists to remove.
    console.error('menu-hook-probe: playwright is not installed, so the hook was NOT checked.');
    console.error('menu-hook-probe: install it (npm i -g playwright) or run this in the cloud');
    console.error('menu-hook-probe: sandbox, where Chromium is preinstalled at $PLAYWRIGHT_BROWSERS_PATH.');
    process.exit(2);
  }
}

const ASSETS = path.join(__dirname, '..', 'app', 'src', 'main', 'assets');

// The same substitutions ScriptAssembler makes at runtime. The path regex is the one constant in
// UrlPolicy; if it changes there this probe's pages stop matching and every case fails loudly.
const script = fs.readFileSync(path.join(ASSETS, 'ccm-menu-button.js'), 'utf8')
  .replace('%%CCM_CODE_PATH_REGEX%%', '/^\\/code(\\/|$|\\?|#)/')
  .replace('%%CCM_ACCENT%%', '#D97757')
  .replace('%%CCM_LABEL%%', 'K4y Code menu');

const fixture = (name) => fs.readFileSync(path.join(ASSETS, 'selftest', name), 'utf8');

// Ben's row as his 2026-08-17 screenshot shows it: a short mode label on the left, then the model,
// the effort control and an icon-only button grouped on the right, nested the way a real design
// system nests. The <p>Auto</p> above it is deliberate - it is the transcript text that a
// label-matching hook would have mounted the menu into.
const BEN_ROW = `<!doctype html><html><body><main><p>Auto</p><p>Plan</p>
<div class="composer"><div class="row">
  <div class="left"><button type="button" class="mode"><span>Auto</span></button></div>
  <div class="right">
    <div class="modelgroup">
      <button type="button" class="model">Fable 5</button>
      <button type="button" class="effort">High</button>
      <button type="button" class="think" aria-label="thinking"><svg></svg></button>
    </div>
  </div>
</div></div></main></body></html>`;

// A row holding nothing but the model group. Every ancestor qualifies as model-only, so this is
// what makes the climb run away: before the body-parent guard the button landed as a child of
// <body>, outside the row entirely.
const MODEL_ONLY_ROW = `<!doctype html><html><body><div class="row"><div class="modelgroup">
  <button type="button">Opus 5</button><button type="button">High</button>
</div></div></body></html>`;

// A transcript rendering its own model-named button above the real row. Document order would hook
// that one; the composer's selector is the last match, not the first.
const DECOY_ROW = `<!doctype html><html><body>
<main><article><p>switched to</p><button type="button" class="decoy">Opus 5</button></article></main>
<div class="composer"><div class="row">
  <div class="left"><button type="button" class="mode"><span>Auto</span></button></div>
  <div class="right"><div class="modelgroup">
    <button type="button" class="model">Fable 5</button>
    <button type="button" class="effort">High</button>
  </div></div>
</div></div></body></html>`;

// No control row at all - the session list. The button must stand down so the native pill takes
// over, and the loose "Opus 5" in prose must not talk it into mounting.
const NO_ROW = `<!doctype html><html><body><h1>Sessions</h1>
<button type="button">New session</button><p>Opus 5 was used here</p></body></html>`;

const CODE_URL = 'https://claude.ai/code/abc-123';
const ASSET_URL = 'https://appassets.androidplatform.net/code/selftest/';

const CASES = [
  {
    name: 'fixture code.html - the emulator gate\'s own page',
    html: () => fixture('code.html'),
    url: ASSET_URL + 'code.html',
    expect: { mounted: true, prev: '#ccm-mock-mode', next: '#ccm-mock-model', opened: true },
  },
  {
    name: 'fixture nodock.html - no row, so the native pill is the entry point',
    html: () => fixture('nodock.html'),
    url: ASSET_URL + 'nodock.html',
    expect: { mounted: false, reason: 'no-model-control' },
  },
  {
    name: "Ben's row - short mode label, grouped model/effort/icon",
    html: () => BEN_ROW,
    url: CODE_URL,
    expect: { mounted: true, parent: '.row', prev: '.left', next: '.right', opened: true },
  },
  {
    name: 'model-only row - the climb must stop inside the row, not at <body>',
    html: () => MODEL_ONLY_ROW,
    url: CODE_URL,
    expect: { mounted: true, parent: '.row', next: '.modelgroup', opened: true },
  },
  {
    name: 'decoy model button in the transcript - the composer wins',
    html: () => DECOY_ROW,
    url: CODE_URL,
    expect: { mounted: true, parent: '.row', prev: '.left', next: '.right', opened: true },
  },
  {
    name: 'session list - a model name in prose must not mount anything',
    html: () => NO_ROW,
    url: 'https://claude.ai/code',
    expect: { mounted: false, reason: 'no-model-control' },
  },
];

async function probe(browser, testCase) {
  const page = await browser.newPage();
  const logs = [];
  page.on('console', (m) => logs.push(m.text()));
  // Stand in for the native MenuBridge, so the click can be followed all the way to "the app was
  // asked to open its menu" rather than stopping at "a button exists".
  await page.addInitScript(() => {
    window.K4yCode = {
      _opened: 0,
      openMenu() { this._opened += 1; },
      setWebMenuMounted() { /* the native side's business, not this probe's */ },
    };
  });
  await page.addInitScript(script);
  await page.route('**/*', (route) =>
    route.fulfill({ contentType: 'text/html', body: testCase.html() }));
  await page.goto(testCase.url);
  await page.waitForTimeout(500);

  const seen = await page.evaluate(() => {
    const b = document.getElementById('k4y-menu-button');
    const sel = (el) => {
      if (!el) return null;
      const cls = typeof el.className === 'string' && el.className.trim()
        ? '.' + el.className.trim().split(/\s+/).join('.') : '';
      return el.tagName.toLowerCase() + (el.id ? '#' + el.id : '') + cls;
    };
    return {
      mounted: !!b,
      copies: document.querySelectorAll('#k4y-menu-button').length,
      parent: sel(b && b.parentElement),
      prev: sel(b && b.previousElementSibling),
      next: sel(b && b.nextElementSibling),
    };
  });

  const matches = async (which, selector) => page.evaluate(({ which, selector }) => {
    const b = document.getElementById('k4y-menu-button');
    if (!b) return false;
    const el = which === 'parent' ? b.parentElement
      : which === 'prev' ? b.previousElementSibling : b.nextElementSibling;
    return !!el && el.matches(selector);
  }, { which, selector });

  if (seen.mounted) {
    await page.click('#k4y-menu-button');
    await page.waitForTimeout(100);
    seen.opened = await page.evaluate(() => window.K4yCode._opened > 0);
  } else {
    seen.opened = false;
  }
  seen.marker = logs.filter((l) => l.indexOf('CCM_MENUBTN') === 0).pop() || '(none)';

  const failures = [];
  const want = testCase.expect;
  if (seen.mounted !== want.mounted) {
    failures.push(`mounted=${seen.mounted}, wanted ${want.mounted}`);
  }
  if (seen.mounted && seen.copies !== 1) {
    failures.push(`${seen.copies} copies of the button in the DOM, wanted exactly 1`);
  }
  for (const which of ['parent', 'prev', 'next']) {
    if (!want[which]) continue;
    if (!(await matches(which, want[which]))) {
      failures.push(`${which} is ${seen[which]}, wanted it to match ${want[which]}`);
    }
  }
  if (want.opened && !seen.opened) failures.push('the click never reached the bridge');
  if (want.reason && seen.marker.indexOf('reason=' + want.reason) < 0) {
    failures.push(`marker ${JSON.stringify(seen.marker)} does not say reason=${want.reason}`);
  }

  await page.close();
  return { seen, failures };
}

(async () => {
  const { chromium } = loadPlaywright();
  const browser = await chromium.launch();
  let failed = 0;
  for (const testCase of CASES) {
    const { seen, failures } = await probe(browser, testCase);
    const status = failures.length ? 'FAIL' : 'PASS';
    if (failures.length) failed += 1;
    console.log(`${status}  ${testCase.name}`);
    console.log(`      ${seen.marker}`);
    if (seen.mounted) console.log(`      ${seen.prev} < [menu] > ${seen.next}   in ${seen.parent}`);
    failures.forEach((f) => console.log(`      -> ${f}`));
  }
  await browser.close();
  console.log(failed ? `\nmenu-hook-probe: ${failed}/${CASES.length} cases FAILED`
    : `\nmenu-hook-probe: all ${CASES.length} cases passed`);
  process.exit(failed ? 1 : 0);
})();
