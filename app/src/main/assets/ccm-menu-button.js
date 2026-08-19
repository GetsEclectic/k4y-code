// K4y Code menu button. The fourth and last document-start script.
//
// The app's entry point lives INSIDE the page, in claude.ai/code's own bottom control row,
// between the permission-mode toggle and the model selector.
//
// Why not a native control. Three native placements were tried and each failed in its own way:
// painted into the status-bar inset it was unreachable (the system owns gestures up there), as a
// 28dp band above the WebView it worked but cost 28dp of content height on every screen forever,
// and as a floating pill over the right edge of the page it cost nothing but sat on top of the
// conversation text (Ben, 2026-08-17: "looks kind of ugly covering session text, maybe we could
// put a button on the bottom between the mode and the model"). The row he pointed at is web
// content rendered by claude.ai, so nothing native can interleave with it - a native overlay can
// only be positioned NEAR those controls and would drift the moment the row's layout changed.
// A foreign node inside the row is the only placement that is genuinely IN the row: it flows with
// the layout, it disappears with the composer, and it costs no layout height anywhere else.
//
// Why this is safe to inject. The precedent is the userscript's own "+" proxy: never move or
// write into a React-owned node (that desyncs React's fiber tree, which produced both a
// NotFoundError error boundary and a vanishing button in earlier versions), only ADD a foreign
// child and re-add it if reconciliation drops it. React never tracked our node, so removing it
// cannot throw.
//
// This script ships in the app rather than in the public userscript on purpose. The app's only
// entry point must not depend on the version of a script fetched from GitHub at runtime, and the
// button would be dead weight in Firefox where there is no native menu to open.
;(function () {
  'use strict';

  var CODE_PATH = %%CCM_CODE_PATH_REGEX%%;
  var ACCENT = '%%CCM_ACCENT%%';
  var LABEL = '%%CCM_LABEL%%';
  var BUTTON_ID = 'k4y-menu-button';

  // The ONE control in that row we can name without knowing claude.ai's vocabulary: the model
  // selector. What it says is a product fact we already depend on everywhere else - "Opus 5",
  // "Fable 5", "Sonnet 5", "Haiku 4.5". Anchored at both ends and only ever tested against a
  // BUTTON's entire text, so conversation prose that mentions a model name cannot match.
  //
  // Why nothing here hooks the permission-mode control by name. It used to, on the four labels
  // "Accept edits" / "Plan mode" / "Auto mode" / "Ask every time", and that is exactly what broke:
  // versionCode 16 reached Ben's phone and his row rendered the SHORT form "Auto", so no control
  // matched, the button stood down and the fallback pill came back (2026-08-17). Widening the list
  // would have been worse, not better - "Auto" and "Plan" are short enough that a span of ordinary
  // conversation text can equal them, and a match there mounts the menu in the middle of the
  // transcript. So the mode control is never named at all: the button anchors on the model group
  // and lands immediately before it, which is the same gap Ben pointed at ("between the mode and
  // the model") described from the side that has a stable name.
  var MODEL_TEXT = /^(opus|sonnet|haiku|fable|mythos)\s*[\d.]+$/i;
  // The effort control sits inside the model's own group ("High", "Max"). Recognised so the climb
  // below can treat it as part of that group rather than as the row's other content.
  var EFFORT_TEXT = /^(low|medium|high|xhigh|max)$/i;
  // How far up from the model button the climb may go. Every level it accepts is model-only, so
  // the bound is a runaway guard, not a correctness knob - stopping early just anchors nearer the
  // model, which is still inside the same gap.
  var MAX_GROUP_DEPTH = 6;

  if (!CODE_PATH.test(location.pathname)) {
    // Not /code, so there is no control row to mount into. Saying so is not noise: the native
    // fallback handle keys off exactly this, and the login page is precisely where a user needs
    // the account switcher most.
    console.log('CCM_MENUBTN mounted=false reason=path');
    return;
  }

  function bridge() {
    try {
      return window.K4yCode || null;
    } catch (e) {
      return null;
    }
  }

  function textOf(el) {
    return (el.textContent || '').trim();
  }

  function squash(text) {
    return text.replace(/\s+/g, '');
  }

  function ours(el) {
    return el.id === BUTTON_ID || !!el.getAttribute('data-k4y');
  }

  /**
   * The model selector button itself - the leaf the whole placement hangs off.
   *
   * Scanned from the END of the document backwards, which is not a micro-optimisation: the
   * control row lives at the bottom of the page, below the whole transcript. If a message ever
   * renders a button whose text is exactly a model name, a forward scan would hook that and mount
   * the menu up in the conversation; a backward scan hooks the composer's own selector.
   */
  function modelButton() {
    var all = document.querySelectorAll('button, [role="button"]');
    for (var i = all.length - 1; i >= 0; i--) {
      if (!ours(all[i]) && MODEL_TEXT.test(textOf(all[i]))) return all[i];
    }
    return null;
  }

  /**
   * True when `el` holds the model group and nothing else.
   *
   * Two conditions, and both are load-bearing. Every button inside must be the model, the effort
   * control, or an icon-only button (claude.ai renders one right of the effort control, and an
   * icon button has no text to classify). And the element's own text must be exactly what those
   * buttons contribute - so an ancestor that also carries the permission mode fails, whether the
   * mode is a button or a bare span, which is what stops the climb at the row.
   */
  function isModelGroup(el) {
    var buttons = el.querySelectorAll('button, [role="button"]');
    var joined = '';
    var sawModel = false;
    for (var i = 0; i < buttons.length; i++) {
      if (ours(buttons[i])) continue;
      var text = squash(textOf(buttons[i]));
      if (!text) continue;
      if (MODEL_TEXT.test(textOf(buttons[i]))) sawModel = true;
      else if (!EFFORT_TEXT.test(textOf(buttons[i]))) return false;
      joined += text;
    }
    return sawModel && squash(textOf(el)) === joined;
  }

  /**
   * Where the button goes: immediately BEFORE the model group, inside whatever contains it.
   *
   * Climb from the model button while each ancestor still holds only the model group, and stop at
   * the first one that does not - that ancestor is the control row, and the node below it is the
   * model group's own box. Inserting before that box lands in the gap between the row's other
   * content and the model, without ever having to identify the other content.
   *
   * Every level the climb accepts is model-only, so an early stop is always safe: the worst case
   * is the model button itself, and inserting directly to its left is still the right gap.
   */
  function modelAnchor() {
    var node = modelButton();
    if (!node) return null;
    for (var depth = 0; depth < MAX_GROUP_DEPTH; depth++) {
      var parent = node.parentElement;
      if (!parent || parent === document.body || !isModelGroup(parent)) break;
      // A candidate whose own parent is the document body is the page, not a row. Without this
      // the climb runs away on a layout where nothing but the model group is present: measured in
      // headless Chromium, the button landed as a child of <body> instead of inside the row.
      if (!parent.parentElement || parent.parentElement === document.body) break;
      node = parent;
    }
    return node;
  }

  function build() {
    var button = document.createElement('button');
    button.id = BUTTON_ID;
    button.type = 'button';
    button.setAttribute('data-k4y', '1');
    // Same string the native handle carries, so the app has one label for one control however it
    // is reached - a TalkBack label and the hook an automated gate finds it by.
    button.setAttribute('aria-label', LABEL);
    // Never a tab stop: on a phone the only way to reach this is a tap, and taking focus would
    // put it in the composer's keyboard-navigation path.
    button.tabIndex = -1;
    button.style.cssText =
      'display:inline-flex;align-items:center;justify-content:center;' +
      'width:32px;height:26px;margin:0 2px;padding:0;flex:0 0 auto;' +
      'background:transparent;border:0;border-radius:6px;' +
      'cursor:pointer;-webkit-tap-highlight-color:transparent;';
    // The glyph is stroked in the ACCOUNT accent, which is the job the floating pill used to do:
    // with no band and no pill left, this is the only thing on screen that says which of the two
    // subscriptions is loaded.
    button.innerHTML =
      '<svg width="15" height="15" viewBox="0 0 15 15" aria-hidden="true" fill="none" ' +
      'stroke="' + ACCENT + '" stroke-width="1.7" stroke-linecap="round">' +
      '<path d="M2.5 4h10M2.5 7.5h10M2.5 11h10"/></svg>';
    button.addEventListener('click', function (event) {
      event.preventDefault();
      event.stopPropagation();
      var b = bridge();
      if (b && typeof b.openMenu === 'function') {
        try {
          b.openMenu();
          return;
        } catch (e) { /* fall through to the log below */ }
      }
      // Only reachable if the page somehow runs this script without the app's bridge, which
      // would mean the menu is unreachable - worth a line rather than a silent dead button.
      console.log('CCM_MENUBTN tap=unbridged');
    });
    return button;
  }

  // Reported on TRANSITIONS only. sync() runs on every animation frame the DOM changes in, and
  // a per-frame log line on claude.ai/code would drown the marker the gate greps for.
  var mounted = null;
  function report(next, detail) {
    if (mounted === next) return;
    mounted = next;
    console.log('CCM_MENUBTN mounted=' + next + ' ' + detail);
    var b = bridge();
    if (b && typeof b.setWebMenuMounted === 'function') {
      try {
        b.setWebMenuMounted(next);
      } catch (e) { /* the native side just keeps its last value */ }
    }
  }

  function sync() {
    try {
      var anchor = modelAnchor();
      var existing = document.getElementById(BUTTON_ID);
      if (!anchor || !anchor.parentElement) {
        // No control row right now: a soft-nav to the session list, the login page, a page the
        // app steered somewhere unexpected. Drop a stale button and tell the app to put its own
        // handle back, because otherwise the menu would be unreachable. The button count goes in
        // the line because it separates "not a page with controls" from "a page full of controls
        // where the model selector no longer looks like a model selector" - only the second is
        // a defect in this script, and on a phone this line is the whole diagnosis.
        if (existing) existing.remove();
        report(false, 'reason=no-model-control buttons=' +
          document.querySelectorAll('button, [role="button"]').length);
        return;
      }
      var button = existing || build();
      // Immediately BEFORE the model group, in the row that holds it: the gap Ben pointed at,
      // located from the side of it that has a name we can rely on.
      if (button.parentElement !== anchor.parentElement || button.nextElementSibling !== anchor) {
        anchor.parentElement.insertBefore(button, anchor);
      }
      report(true, 'before=' + anchor.tagName.toLowerCase() +
        ' model=' + textOf(anchor).replace(/\s+/g, '-').slice(0, 32));
    } catch (e) {
      // A reconciliation race must never be able to break the composer.
    }
  }

  var pending = false;
  function schedule() {
    if (pending) return;
    pending = true;
    requestAnimationFrame(function () {
      pending = false;
      sync();
    });
  }

  function start() {
    new MutationObserver(schedule).observe(document.documentElement, {
      childList: true, subtree: true,
    });
    sync();
  }

  // At document-start there may not be an <html> yet, which is the same reason the marker
  // script has a readyState branch.
  if (document.documentElement) {
    start();
  } else {
    document.addEventListener('DOMContentLoaded', start);
  }
})();
