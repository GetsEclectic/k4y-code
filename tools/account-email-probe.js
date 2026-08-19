#!/usr/bin/env node
//
// The fast gate for the account-email resolver.
//
// Runs the REAL `assets/ccm-account-email.js` in headless Chromium - the same engine as the app's
// WebView - against a set of stubbed claude.ai responses, and asserts what it reported to the
// bridge. Seconds, no emulator, no APK, no claude.ai account.
//
// Why this exists. The resolver's whole job is to guess right about someone else's private API,
// and the only two ways to be wrong both look like success from the app side: reporting NOTHING
// (the menu quietly keeps saying "K4y Code · B" forever) and reporting the WRONG address (the
// menu confidently says someone else's, and nothing about the UI suggests it might be made up).
// The second is the one worth a harness: an emulator gate against a signed-in account cannot
// produce a page that quotes an email in a conversation, and that is exactly the case that would
// poison the label.
//
// So the cases below are the response shapes the resolver has to survive: an endpoint that
// answers, one that 401s while a later one answers, a Cloudflare challenge on all of them, a page
// with the address only in its embedded JSON, a page whose only email-shaped text is prose, and a
// login that completes after the first attempt has already failed.
//
// Usage: node apps/k4y-code/tools/account-email-probe.js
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
    // Loud, not skipped. A probe that quietly passes when it could not run is worse than no probe.
    console.error('account-email-probe: playwright is not installed, so the resolver was NOT checked.');
    console.error('account-email-probe: install it (npm i -g playwright) or run this in the cloud');
    console.error('account-email-probe: sandbox, where Chromium is preinstalled at $PLAYWRIGHT_BROWSERS_PATH.');
    process.exit(2);
  }
}

const ASSETS = path.join(__dirname, '..', 'app', 'src', 'main', 'assets');
// No placeholders: ScriptAssembler passes this asset through verbatim, and a JVM test pins that.
const script = fs.readFileSync(path.join(ASSETS, 'ccm-account-email.js'), 'utf8');

const CODE_URL = 'https://claude.ai/code/abc-123';
const ACCOUNT = 'first.last@example.com';

const PLAIN_PAGE = '<!doctype html><html><body><main>a session</main></body></html>';

// The case the "only read a key that names an email" rule exists for: an address sitting in the
// transcript, in an aria-label, and in a link. None of it is the account.
const PROSE_PAGE = `<!doctype html><html><body><main>
<p>forward it to stranger@example.com and cc payroll@example.org</p>
<a href="mailto:someone.else@example.net" aria-label="email someone.else@example.net">mail</a>
</main></body></html>`;

const EMBEDDED_PAGE = `<!doctype html><html><body>
<script id="__NEXT_DATA__" type="application/json">
{"props":{"pageProps":{"user":{"full_name":"Ben","email_address":"${ACCOUNT}"}}}}
</script>
<main>a session</main></body></html>`;

// An embedded blob whose only email-shaped string hangs off a key that does not name an email.
const EMBEDDED_DECOY_PAGE = `<!doctype html><html><body>
<script id="__NEXT_DATA__" type="application/json">
{"props":{"pageProps":{"lastMessage":"ping stranger@example.com about it","title":"other@example.org"}}}
</script>
<main>a session</main></body></html>`;

const json = (body) => ({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
const denied = () => ({ status: 403, contentType: 'application/json', body: '{"error":"unauthorized"}' });
// What Cloudflare actually returns: a 403 carrying an HTML challenge page. The resolver must not
// try to parse it, and must not mistake anything in it for an answer.
const challenge = () => ({ status: 403, contentType: 'text/html', body: '<html><body>checking your browser</body></html>' });
// The other shape that has bitten this app: a 200 that is HTML because the request was redirected
// to the login page.
const loginHtml = () => ({ status: 200, contentType: 'text/html', body: '<html><body>sign in</body></html>' });

const CASES = [
  {
    name: 'the first endpoint answers with the account',
    page: PLAIN_PAGE,
    api: { '/api/bootstrap': json({ account: { uuid: 'x', email_address: ACCOUNT } }) },
    expect: { reported: [ACCOUNT], source: '/api/bootstrap' },
  },
  {
    name: 'the first endpoint is gone, a later one answers',
    page: PLAIN_PAGE,
    api: {
      '/api/bootstrap': { status: 404, contentType: 'text/html', body: 'not found' },
      '/api/auth/current_account': json({ account: { email: ACCOUNT } }),
    },
    expect: { reported: [ACCOUNT], source: '/api/auth/current_account' },
  },
  {
    name: 'a response nests the account a few levels down',
    page: PLAIN_PAGE,
    api: {
      '/api/bootstrap': json({
        statsig: { values: {} },
        account: { memberships: [{ organization: { name: 'personal' } }], settings: { emailAddress: ACCOUNT } },
      }),
    },
    expect: { reported: [ACCOUNT] },
  },
  {
    name: 'signed out - every endpoint 401/403, nothing is reported',
    page: PLAIN_PAGE,
    api: { '*': denied() },
    expect: { reported: [], found: false },
  },
  {
    name: 'a Cloudflare challenge is not an answer',
    page: PLAIN_PAGE,
    api: { '*': challenge() },
    expect: { reported: [], found: false },
  },
  {
    name: 'an HTML login redirect answering 200 is not an answer',
    page: PLAIN_PAGE,
    api: { '*': loginHtml() },
    expect: { reported: [], found: false },
  },
  {
    name: 'addresses in the transcript are never the account',
    page: PROSE_PAGE,
    api: { '*': denied() },
    expect: { reported: [], found: false },
  },
  {
    name: 'the embedded JSON carries the account when the API does not',
    page: EMBEDDED_PAGE,
    api: { '*': denied() },
    expect: { reported: [ACCOUNT], source: 'embedded-json' },
  },
  {
    name: 'an embedded blob whose emails hang off other keys reports nothing',
    page: EMBEDDED_DECOY_PAGE,
    api: { '*': denied() },
    expect: { reported: [], found: false },
  },
  {
    name: 'a bad shape from the API is dropped rather than reported',
    page: PLAIN_PAGE,
    api: { '*': json({ account: { email_address: 'mail me at user@example.com' } }) },
    expect: { reported: [], found: false },
  },
  {
    name: 'the login completes after the first attempt failed - the retry catches it',
    page: PLAIN_PAGE,
    // Denied until the retry schedule's second attempt (2s in), then answering.
    api: { '*': denied() },
    signInAfterMs: 1200,
    waitMs: 5000,
    expect: { reported: [ACCOUNT], attempt: 2 },
  },
];

async function probe(browser, testCase) {
  const page = await browser.newPage();
  const logs = [];
  page.on('console', (m) => logs.push(m.text()));

  // Stand in for the native MenuBridge, so a case can be followed all the way to "the app was
  // told", not just to "the script did not throw".
  await page.addInitScript(() => {
    window.K4yCode = {
      reported: [],
      reportAccountEmail(email) { this.reported.push(email); },
      openMenu() {},
      setWebMenuMounted() {},
    };
  });
  await page.addInitScript(script);

  let signedIn = false;
  await page.route('**/*', (route) => {
    const url = new URL(route.request().url());
    if (url.pathname.indexOf('/api/') !== 0) {
      return route.fulfill({ contentType: 'text/html', body: testCase.page });
    }
    if (testCase.signInAfterMs && signedIn) {
      return route.fulfill(json({ account: { email_address: ACCOUNT } }));
    }
    const response = testCase.api[url.pathname] || testCase.api['*'];
    if (!response) return route.fulfill({ status: 404, contentType: 'text/html', body: 'not found' });
    return route.fulfill(response);
  });

  await page.goto(CODE_URL);
  if (testCase.signInAfterMs) {
    await page.waitForTimeout(testCase.signInAfterMs);
    signedIn = true;
  }
  await page.waitForTimeout(testCase.waitMs || 1500);

  const reported = await page.evaluate(() => window.K4yCode.reported.slice());
  const markers = logs.filter((l) => l.indexOf('CCM_ACCOUNT') === 0);
  const last = markers[markers.length - 1] || '(none)';

  const failures = [];
  const want = testCase.expect;
  if (JSON.stringify(reported) !== JSON.stringify(want.reported)) {
    failures.push(`reported ${JSON.stringify(reported)}, wanted ${JSON.stringify(want.reported)}`);
  }
  if (want.source && last.indexOf('source=' + want.source) < 0) {
    failures.push(`marker ${JSON.stringify(last)} does not say source=${want.source}`);
  }
  if (want.attempt && last.indexOf('attempt=' + want.attempt) < 0) {
    failures.push(`marker ${JSON.stringify(last)} does not say attempt=${want.attempt}`);
  }
  if (want.found === false && last.indexOf('found=false') < 0) {
    failures.push(`marker ${JSON.stringify(last)} does not report found=false`);
  }
  // The address must never reach logcat, whatever the outcome. Asserted on every case rather than
  // once, because a future edit is far more likely to add a log line than to add a case.
  const leaked = logs.filter((l) => l.indexOf(ACCOUNT) >= 0);
  if (leaked.length) failures.push(`the address reached the console: ${JSON.stringify(leaked[0])}`);

  await page.close();
  return { reported, marker: last, failures };
}

(async () => {
  const { chromium } = loadPlaywright();
  const browser = await chromium.launch();
  let failed = 0;
  for (const testCase of CASES) {
    const { marker, failures } = await probe(browser, testCase);
    const status = failures.length ? 'FAIL' : 'PASS';
    if (failures.length) failed += 1;
    console.log(`${status}  ${testCase.name}`);
    console.log(`      ${marker}`);
    failures.forEach((f) => console.log(`      -> ${f}`));
  }
  await browser.close();
  console.log(failed ? `\naccount-email-probe: ${failed}/${CASES.length} cases FAILED`
    : `\naccount-email-probe: all ${CASES.length} cases passed`);
  process.exit(failed ? 1 : 0);
})();
