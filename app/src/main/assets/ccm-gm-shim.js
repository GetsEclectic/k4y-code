// K4y Code prelude. Runs at document-start, BEFORE the wrapped userscript and before any
// script the page itself carries.
//
// Two jobs, and deliberately only two:
//
//   1. Seed the userscript's localStorage feature flags from the app's own preferences, so the
//      long-press menu's toggles are what the userscript reads a few milliseconds later.
//   2. Define window.GM_addStyle.
//
// GM_xmlhttpRequest is NOT defined here, and that is a decision, not an omission. The
// userscript's telemetry module is guarded by `if (typeof GM_xmlhttpRequest !== 'function')
// return;` and that guard fires on an undeclared identifier without throwing. Defining even a
// no-op stub would let the telemetry module walk PAST its own guard and start doing work it
// should not be doing here. Leaving the identifier undefined is strictly safer than any stub.
;(function () {
  'use strict';

  var FLAGS = %%CCM_FLAGS_JSON%%;

  // Seed before the userscript reads them. Its flag block runs `localStorage.getItem(k)` once
  // at script start and treats a null as "on", so we only ever need to write the OFF value -
  // but we write both so a flag toggled back on in the menu actually clears the stored '0'.
  try {
    for (var key in FLAGS) {
      if (!Object.prototype.hasOwnProperty.call(FLAGS, key)) continue;
      if (FLAGS[key]) {
        localStorage.removeItem(key);
      } else {
        localStorage.setItem(key, '0');
      }
    }
  } catch (e) { /* localStorage can throw on an opaque origin */ }

  // GM_addStyle.
  //
  // The userscript calls this UNGUARDED at top level and keeps the return value in
  // window.__ccmStyleEl, later calling .remove() on it when the ccmCss=0 bisect flag is set.
  // So this must return something with a .remove() SYNCHRONOUSLY - there is no promise, no
  // callback, and no second chance.
  //
  // At document-start the document element may not exist yet, so the append can be deferred
  // even though the return value cannot be.
  window.GM_addStyle = function (css) {
    var el = document.createElement('style');
    el.type = 'text/css';
    el.textContent = css;

    var cancelled = false;
    var appended = false;

    function append() {
      // A .remove() that landed before the deferred append must win. Without this flag the
      // append would silently resurrect a stylesheet the script explicitly took away.
      if (cancelled || appended) return;
      var parent = document.head || document.documentElement;
      if (!parent) return;
      parent.appendChild(el);
      appended = true;
      afterAppend();
    }

    var adopted = null;

    function afterAppend() {
      // el.sheet stays null when a Content-Security-Policy style-src directive blocked the
      // element. Constructible stylesheets are not a CSP-governed resource load, so
      // adoptedStyleSheets still works - and the userscript only ever tests __ccmStyleEl for
      // truthiness and for .remove, so handing it a duck type instead of the real element is
      // safe.
      if (el.sheet !== null || typeof CSSStyleSheet !== 'function') return;
      try {
        var sheet = new CSSStyleSheet();
        sheet.replaceSync(css);
        document.adoptedStyleSheets = document.adoptedStyleSheets.concat([sheet]);
        adopted = sheet;
        console.log('CCM_PRELUDE gm_addStyle=adoptedStyleSheets (CSP blocked <style>)');
      } catch (e) {
        console.log('CCM_PRELUDE gm_addStyle=failed ' + e);
      }
    }

    var handle = {
      // Duck type: whichever mechanism actually carried the CSS is the one undone here.
      remove: function () {
        cancelled = true;
        try { el.remove(); } catch (e) {}
        if (adopted) {
          try {
            document.adoptedStyleSheets = document.adoptedStyleSheets.filter(function (s) {
              return s !== adopted;
            });
          } catch (e) {}
          adopted = null;
        }
      },
      get sheet() { return el.sheet || adopted; },
      element: el
    };

    if (document.head || document.documentElement) {
      append();
    } else {
      // Nothing to append to yet. A microtask usually suffices because the parser produces
      // <html> almost immediately; the observer is the belt to that braces and disconnects
      // itself the moment it fires.
      try {
        queueMicrotask(append);
      } catch (e) { /* pre-2018 engines; the observer below still covers it */ }
      try {
        var observer = new MutationObserver(function () {
          if (document.head || document.documentElement) {
            observer.disconnect();
            append();
          }
        });
        observer.observe(document, { childList: true, subtree: true });
      } catch (e) { /* no document to observe; the microtask is the only path left */ }
    }

    return handle;
  };

  try {
    console.log(
      'CCM_PRELUDE origin=' + location.origin + ' path=' + location.pathname + ' shim=ok'
    );
  } catch (e) {}
})();
