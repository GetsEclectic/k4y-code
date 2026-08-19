// K4y Code marker. The third and last document-start script, registered after the wrapped
// userscript so it observes what the userscript did.
//
// This one line in logcat is the whole observability story for the injection pipeline:
// whether the userscript ran at all on this navigation, whether its stylesheet actually
// applied (and by which of the two mechanisms), which version is live, and what the module
// flags were. An emulator gate greps for it, and `adb logcat -s K4yCode` is useful forever
// after that.
;(function () {
  'use strict';
  function safe(fn, dflt) {
    try { return fn(); } catch (e) { return dflt; }
  }
  var inject = safe(function () { return window.__ccmInject; }, null);
  var styleEl = safe(function () { return window.__ccmStyleEl; }, null);
  var sheet = safe(function () { return styleEl && styleEl.sheet ? 'yes' : 'no'; }, 'no');
  var flags = safe(function () { return JSON.stringify(window.__ccmFlags); }, 'null');
  console.log(
    'CCM_INJECT ok=' + (!!styleEl) +
    ' sheet=' + sheet +
    ' ran=' + (inject ? !!inject.ran : 'unknown') +
    ' version=%%CCM_VERSION%%' +
    ' path=' + safe(function () { return location.pathname; }, '?') +
    ' flags=' + flags
  );
  try {
    window.__ccmMarker = {
      ok: !!styleEl,
      sheet: sheet,
      ran: inject ? !!inject.ran : null,
      version: '%%CCM_VERSION%%'
    };
  } catch (e) {}

  // Viewport-height units are the one thing an embedder can break silently. Android WebView can
  // pin its layout size independently of the view's actual size, and when that layout height
  // lands on 0 every vh unit and every percentage height collapses to nothing while innerHeight,
  // visualViewport and clientHeight all keep reporting the real number - so nothing looks wrong
  // from inside the page. claude.ai's entire shell is built on h-screen / min-h-screen, so that
  // failure renders as an almost-empty page with no error in any log.
  //
  // Measuring it costs one line and turns a CDP-over-adb investigation into a logcat grep, on a
  // real device or an emulator, on the live site or on the bundled fixture. Worth keeping.
  function measureViewport() {
    function height(css) {
      return safe(function () {
        var probe = document.createElement('div');
        probe.style.cssText =
          'position:absolute;left:0;top:0;width:1px;visibility:hidden;pointer-events:none;height:' + css;
        document.body.appendChild(probe);
        var measured = Math.round(probe.getBoundingClientRect().height);
        probe.remove();
        return measured;
      }, -1);
    }
    console.log(
      'CCM_VIEWPORT vh=' + height('100vh') +
      ' dvh=' + height('100dvh') +
      // A percentage height on an absolutely positioned box with no positioned ancestor resolves
      // against the initial containing block, which is the same quantity vh units use. Reading
      // both distinguishes "vh is broken" from "the whole ICB height is 0".
      ' icb=' + height('100%') +
      ' innerH=' + safe(function () { return window.innerHeight; }, -1) +
      ' clientH=' + safe(function () { return document.documentElement.clientHeight; }, -1) +
      ' htmlH=' + safe(function () { return getComputedStyle(document.documentElement).height; }, '?') +
      ' bodyH=' + safe(function () { return getComputedStyle(document.body).height; }, '?')
    );
  }
  // This script runs at document-start, so the body is not there yet on a normal navigation.
  // The readyState branch is for a re-injection into an already-parsed document.
  if (document.readyState === 'loading') {
    window.addEventListener('DOMContentLoaded', function () { setTimeout(measureViewport, 0); });
  } else {
    setTimeout(measureViewport, 0);
  }
})();
