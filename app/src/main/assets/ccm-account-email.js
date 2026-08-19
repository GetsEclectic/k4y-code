// K4y Code account-email resolver. The fourth document-start script, registered after the
// marker and before the menu button.
//
// ## What it is for
//
// The app knows its two accounts as "A" and "B" - two WebView profile directories - and that is
// all it can know on its own: the claude.ai session lives entirely inside the profile's cookie
// jar, which is opaque to the app. So the menu could only ever say "Switch to K4y Code · B",
// which names a profile slot rather than an account (Ben, 2026-08-19: the switch item should show
// "the email address that account is associated with, not 'a' or 'b'").
//
// The page is the one place that knows. This script asks claude.ai who is signed in, and hands
// the answer to the app through the same bridge the menu button uses. The app stores it per
// account and shows it in the menu; if this script never resolves anything, the menu falls back
// to the old label, so a claude.ai change here degrades the wording and breaks nothing.
//
// ## Why the email is only ever read from a key that NAMES it
//
// The obvious implementation - regex the document for something email-shaped - would happily
// pick an address out of the conversation and then label the account switch with a stranger's
// email, permanently and with no way for Ben to tell it is wrong. So an email is accepted only
// as the value of a key whose NAME matches /email/i, inside JSON that claude.ai itself served
// (an API response, or a JSON <script> block the page embedded). Free text is never scanned.
// Getting no answer is a fine outcome; getting a confidently wrong one is not.
//
// ## PII stays out of logcat
//
// The marker reports WHETHER an address was found and by which source, never the address. The
// address goes to the bridge and nowhere else. logcat gets read into transcripts and pasted into
// issues; an account identity does not belong there.
;(function () {
  'use strict';

  var BRIDGE = 'K4yCode';

  // Same-origin JSON endpoints, tried in order until one yields an email. Every one of them is a
  // guess about someone else's private API, which is exactly why there is a list and a DOM
  // fallback rather than a single hardcoded path: any one of these can 404 or be renamed without
  // costing anything but a wasted request. A logged-out page answers 401/403 to all of them,
  // which is what the retry schedule below is for.
  var ENDPOINTS = ['/api/bootstrap', '/api/auth/current_account', '/api/account', '/api/organizations'];

  // Attempt schedule, in ms from script start. The first attempt covers the normal case (already
  // signed in). The later ones cover the case this app hits constantly: the WebView opened on
  // /login, Ben typed a code, and the SPA moved to /code without a navigation this script would
  // see. Four attempts, then it stops - a page that has not answered in half a minute is not
  // going to.
  var ATTEMPT_DELAYS_MS = [0, 2000, 8000, 30000];

  // RFC 5321's limit on a whole address. Anything longer is not an address, it is a payload.
  var MAX_EMAIL_LENGTH = 254;

  // Deliberately stricter than the RFC. It has to reject prose, HTML and JSON fragments that
  // merely contain an @, and it never has to accept a quoted local part or an IP-literal domain -
  // no claude.ai account has one.
  //
  // Written so the source text is legal in BOTH JavaScript and java.util.regex, character class
  // included: `AccountEmailTest` reads this literal out of the shipped asset and compiles it as a
  // Kotlin Regex to prove the page-side and app-side rules still agree. A `[` inside the class
  // would be legal here and a syntax error there, so there is none.
  var EMAIL_SHAPE = /^[^\s@"'<>]{1,64}@[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$/i;

  // The key names an address: `email`, `email_address`, `emailAddress`, `primary_email`.
  var EMAIL_KEY = /email/i;

  // Depth bound on the JSON walk. /api/bootstrap nests the account a few levels down; nothing
  // legitimate is deeper than this, and an unbounded walk over a hostile response is a hang.
  var MAX_DEPTH = 8;

  // Embedded JSON blocks larger than this are skipped rather than parsed. A page can carry a
  // multi-megabyte state blob, and blocking the main thread to parse one for a menu label is a
  // bad trade.
  var MAX_EMBEDDED_JSON_BYTES = 1024 * 1024;

  var reported = null;
  var attempt = 0;

  function isEmail(value) {
    return typeof value === 'string' &&
      value.length > 0 &&
      value.length <= MAX_EMAIL_LENGTH &&
      EMAIL_SHAPE.test(value);
  }

  // Depth-first, but every level answers its own keys before any child is walked: when a response
  // carries both the signed-in account and, say, an organisation contact, the shallower one is
  // the account.
  function findEmail(value, depth) {
    if (!value || typeof value !== 'object' || depth > MAX_DEPTH) return null;
    if (Array.isArray(value)) {
      for (var i = 0; i < value.length; i++) {
        var fromItem = findEmail(value[i], depth + 1);
        if (fromItem) return fromItem;
      }
      return null;
    }
    var keys = Object.keys(value);
    var k;
    for (var j = 0; j < keys.length; j++) {
      k = keys[j];
      if (EMAIL_KEY.test(k) && isEmail(value[k])) return value[k];
    }
    for (var n = 0; n < keys.length; n++) {
      var nested = findEmail(value[keys[n]], depth + 1);
      if (nested) return nested;
    }
    return null;
  }

  function fetchJson(path) {
    if (typeof fetch !== 'function') return Promise.resolve(null);
    return fetch(path, {
      credentials: 'same-origin',
      headers: { accept: 'application/json' },
      cache: 'no-store'
    }).then(function (res) {
      if (!res || !res.ok) return null;
      var type = res.headers && res.headers.get ? (res.headers.get('content-type') || '') : '';
      // A Cloudflare challenge and a login redirect both answer 200 with HTML. Parsing that as
      // JSON throws, and a thrown parse is indistinguishable from a real failure - so check the
      // type first and skip the endpoint quietly.
      if (type.indexOf('json') < 0) return null;
      return res.json().then(function (body) { return body; }, function () { return null; });
    }, function () {
      return null;
    });
  }

  // The page's own embedded state, e.g. a __NEXT_DATA__ block. Same rule as the API responses:
  // parsed as JSON and searched by key, never scanned as text.
  function fromEmbeddedJson() {
    var blocks;
    try {
      blocks = document.querySelectorAll('script[type="application/json"], script[type="application/ld+json"]');
    } catch (e) {
      return null;
    }
    for (var i = 0; i < blocks.length; i++) {
      var text = blocks[i].textContent;
      if (!text || text.length > MAX_EMBEDDED_JSON_BYTES) continue;
      var parsed = null;
      try {
        parsed = JSON.parse(text);
      } catch (e) {
        continue;
      }
      var found = findEmail(parsed, 0);
      if (found) return found;
    }
    return null;
  }

  function report(email, source) {
    if (email === reported) return;
    reported = email;
    try {
      window.__ccmAccountEmail = email;
    } catch (e) { /* a frozen window is not worth failing over */ }
    var bridge = null;
    try {
      bridge = window[BRIDGE];
    } catch (e) { /* no bridge in a plain browser - Firefox runs the userscript without one */ }
    if (bridge && typeof bridge.reportAccountEmail === 'function') {
      try {
        bridge.reportAccountEmail(email);
      } catch (e) { /* the app is the one place a failure here is already visible */ }
    }
    // No address in this line, on purpose. See the header.
    console.log('CCM_ACCOUNT found=true source=' + source + ' attempt=' + attempt);
  }

  function runAttempt() {
    attempt += 1;
    var index = 0;

    function next() {
      if (index >= ENDPOINTS.length) {
        var embedded = fromEmbeddedJson();
        if (embedded) {
          report(embedded, 'embedded-json');
          return;
        }
        console.log('CCM_ACCOUNT found=false attempt=' + attempt + ' tried=' + ENDPOINTS.length);
        schedule();
        return;
      }
      var path = ENDPOINTS[index++];
      fetchJson(path).then(function (body) {
        var email = findEmail(body, 0);
        if (email) {
          report(email, path);
        } else {
          next();
        }
      });
    }

    next();
  }

  function schedule() {
    if (reported) return;
    if (attempt >= ATTEMPT_DELAYS_MS.length) return;
    var delay = ATTEMPT_DELAYS_MS[attempt] - ATTEMPT_DELAYS_MS[attempt - 1];
    setTimeout(runAttempt, delay > 0 ? delay : 0);
  }

  // document-start, so there is no document to read yet and no cookie jar warmed up. The first
  // attempt waits for the document either way: the fetch would work now, but the embedded-JSON
  // fallback would not, and one code path is easier to reason about than two.
  if (document.readyState === 'loading') {
    window.addEventListener('DOMContentLoaded', function () { setTimeout(runAttempt, 0); });
  } else {
    setTimeout(runAttempt, 0);
  }
})();
