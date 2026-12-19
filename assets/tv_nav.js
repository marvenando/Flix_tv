(function () {
  if (window.__cjNavInstalled) {
    return;
  }
  window.__cjNavInstalled = true;

  // Enforce desktop/TV viewport (>= 1024px) so cinejoy.pk renders .desktop-nav
  function ensureTvViewport() {
    try {
      var meta = document.querySelector('meta[name="viewport"]');
      if (!meta) {
        meta = document.createElement('meta');
        meta.name = 'viewport';
        document.head.appendChild(meta);
      }
      meta.setAttribute('content', 'width=1280, initial-scale=1.0, maximum-scale=1.0, user-scalable=no');
    } catch (e) {}
  }

  // Inject Netflix-style focus CSS (#95FF50 lime-green matching CineJoy theme)
  function injectStyles() {
    if (document.getElementById('cj-tv-nav-style')) return;
    var style = document.createElement('style');
    style.id = 'cj-tv-nav-style';
    style.type = 'text/css';
    style.appendChild(document.createTextNode(
      'html, body { overscroll-behavior: none; }' +
      '* { scroll-snap-type: none !important; }' +
      '.overflow-x-auto { padding-top: 8px !important; padding-bottom: 8px !important; }' +
      '.cj-tv-focus {' +
      '  outline: 3px solid #95FF50 !important;' +
      '  outline-offset: 2px !important;' +
      '  border-radius: 8px !important;' +
      '  position: relative !important;' +
      '  z-index: 60 !important;' +
      '}' +
      '#cj-tv-hud {' +
      '  position: fixed; left: 50%; bottom: 48px; transform: translateX(-50%);' +
      '  background: rgba(12, 16, 12, 0.9); color: #95FF50;' +
      '  border: 1px solid rgba(149, 255, 80, 0.45); border-radius: 999px;' +
      '  padding: 10px 22px; font-family: sans-serif; font-size: 18px; font-weight: 600;' +
      '  z-index: 2147483647; pointer-events: none; opacity: 0;' +
      '  transition: opacity 0.18s ease;' +
      '}' +
      '#cj-tv-hud.show { opacity: 1; }'
    ));
    (document.head || document.documentElement).appendChild(style);
  }

  var hudTimer = null;
  function showHud(text) {
    try {
      var hud = document.getElementById('cj-tv-hud');
      if (!hud) {
        hud = document.createElement('div');
        hud.id = 'cj-tv-hud';
        document.body.appendChild(hud);
      }
      hud.textContent = text;
      hud.className = 'show';
      if (hudTimer) clearTimeout(hudTimer);
      hudTimer = setTimeout(function () {
        if (hud) hud.className = '';
      }, 1400);
    } catch (e) {}
  }

  var currentEl = null;
  var lastPath = location.pathname;
  var lastMoveTime = 0;
  var isRapidMove = false;
  var hScrollerCache = null;

  function isVisible(el) {
    if (!el || el.nodeType !== 1) return false;
    if (el.disabled) return false;
    if (el.getAttribute('aria-hidden') === 'true') return false;
    var rect = el.getBoundingClientRect();
    if (rect.width < 8 || rect.height < 8) return false;
    // Skip elements far outside vertical viewport to avoid getComputedStyle layout thrashing on Android 7 TV
    if (rect.bottom < -480 || rect.top > window.innerHeight + 480) return false;
    var style = window.getComputedStyle(el);
    if (!style) return false;
    if (style.display === 'none' || style.visibility === 'hidden' || parseFloat(style.opacity) === 0) {
      return false;
    }
    return true;
  }

  function findActiveModal() {
    // 1. Open dropdowns / theme pickers / menus take highest priority
    var popups = document.querySelectorAll('[role="listbox"], [role="menu"]');
    for (var p = popups.length - 1; p >= 0; p--) {
      if (isVisible(popups[p])) {
        var opts = popups[p].querySelectorAll('[role="option"], [role="menuitem"], button, a[href]');
        if (opts.length > 0) return popups[p];
      }
    }
    // 2. Dialogs & modals
    var dialogs = document.querySelectorAll('[role="dialog"], [aria-modal="true"]');
    for (var i = dialogs.length - 1; i >= 0; i--) {
      if (isVisible(dialogs[i])) return dialogs[i];
    }
    // 3. Fixed full-screen announcement overlays (e.g. "Got it!" modal)
    var fixedEls = document.querySelectorAll('div.fixed');
    for (var j = fixedEls.length - 1; j >= 0; j--) {
      var el = fixedEls[j];
      if (!isVisible(el)) continue;
      var cls = el.className || '';
      if (typeof cls === 'string' && cls.indexOf('inset-0') !== -1) {
        var r = el.getBoundingClientRect();
        if (r.width >= window.innerWidth * 0.7 && r.height >= window.innerHeight * 0.7) {
          var btns = el.querySelectorAll('button, a[href], input');
          if (btns.length > 0) {
            return el;
          }
        }
      }
    }
    return null;
  }

  function findHorizontalScroller(el) {
    var p = el ? el.parentElement : null;
    if (p && hScrollerCache && hScrollerCache.has(p)) {
      return hScrollerCache.get(p);
    }
    var firstParent = p;
    var found = null;
    while (p && p !== document.body) {
      var st = window.getComputedStyle(p);
      if (st && p.scrollWidth > p.clientWidth + 4) {
        if (st.overflowX === 'auto' || st.overflowX === 'scroll' || st.overflowX === 'overlay') {
          found = p;
          break;
        }
        if (p.parentElement && p.parentElement.querySelector('[aria-label="Scroll right"], [aria-label="Scroll left"]')) {
          found = p;
          break;
        }
      }
      p = p.parentElement;
    }
    if (firstParent && hScrollerCache) {
      hScrollerCache.set(firstParent, found);
    }
    return found;
  }

  function findVerticalScroller(el) {
    var p = el ? el.parentElement : null;
    while (p && p !== document.body && p !== document.documentElement) {
      var st = window.getComputedStyle(p);
      if (st && (st.overflowY === 'auto' || st.overflowY === 'scroll') && p.scrollHeight > p.clientHeight + 8) {
        return p;
      }
      p = p.parentElement;
    }
    return null;
  }

  function isInTopNav(el) {
    if (!el) return false;
    var p = el;
    while (p && p !== document.body) {
      var cls = (typeof p.className === 'string') ? p.className : '';
      if (p.tagName === 'NAV' || cls.indexOf('desktop-nav') !== -1 || cls.indexOf('header-row') !== -1) {
        return true;
      }
      p = p.parentElement;
    }
    return false;
  }

  function getFocusableElements() {
    var modal = findActiveModal();
    var root = modal || document.body;
    if (!root) return [];

    var selector = 'a[href], button, input, select, textarea, [role="button"], [role="tab"], [role="option"], [role="menuitem"], [tabindex]:not([tabindex="-1"])';
    var raw = root.querySelectorAll(selector);
    var result = [];

    for (var i = 0; i < raw.length; i++) {
      var el = raw[i];
      if (!isVisible(el)) continue;
      // Never focus video elements or giant full-screen player wrappers (prevents full-screen green flash)
      if (el.tagName === 'VIDEO') continue;
      var r = el.getBoundingClientRect();
      if (r.width > window.innerWidth * 0.85 && r.height > window.innerHeight * 0.72) continue;
      // Skip decorative CineJoy clapperboard logo (Home tab is right next to it)
      var aria = el.getAttribute('aria-label') || '';
      if (aria === 'Home' && el.tagName === 'A' && (el.getAttribute('href') === '/')) continue;
      // Skip tiny drag/reorder handles on server selector that clutter TV nav
      if (aria.indexOf('Reorder ') === 0) continue;
      // Skip scroll left/right arrow buttons inside carousels (D-Pad scrolls cards directly)
      if (aria === 'Scroll left' || aria === 'Scroll right') continue;
      // If inside a horizontal scroller, allow horizontally off-screen cards; otherwise require partially in horizontal viewport
      var scroller = findHorizontalScroller(el);
      if (!scroller && (r.right < 0 || r.left > window.innerWidth)) continue;
      result.push(el);
    }

    // Fallback: include clickable card/episode divs (.cursor-pointer, [onclick]) that don't wrap native controls
    var clickables = root.querySelectorAll('.cursor-pointer, [onclick]');
    for (var c = 0; c < clickables.length; c++) {
      var cel = clickables[c];
      if (result.indexOf(cel) !== -1) continue;
      if (!isVisible(cel)) continue;
      if (cel.tagName === 'BODY' || cel.tagName === 'MAIN' || cel.tagName === 'SECTION') continue;
      var cr = cel.getBoundingClientRect();
      if (cr.width < 32 || cr.height < 20) continue;
      if (cr.width > window.innerWidth * 0.85 || cr.height > window.innerHeight * 0.55) continue;
      if (cel.querySelector('a[href], button, input, select, [role="button"], [role="tab"], [role="option"]')) continue;
      var cScroller = findHorizontalScroller(cel);
      if (!cScroller && (cr.right < 0 || cr.left > window.innerWidth)) continue;
      result.push(cel);
    }
    return result;
  }

  function clearFocusClass() {
    var prev = document.querySelectorAll('.cj-tv-focus');
    for (var i = 0; i < prev.length; i++) {
      prev[i].classList.remove('cj-tv-focus');
    }
  }

  // Smooth YouTube-TV-style eased scrolling (60fps rAF, cancels cleanly on rapid D-Pad presses)
  var winScrollRaf = 0;
  function smoothWindowScrollBy(deltaY) {
    if (Math.abs(deltaY) < 2) return;
    if (winScrollRaf) {
      cancelAnimationFrame(winScrollRaf);
      winScrollRaf = 0;
    }
    var startY = window.pageYOffset || document.documentElement.scrollTop || 0;
    var targetY = Math.max(0, startY + deltaY);
    if (isRapidMove) {
      window.scrollTo(0, Math.round(targetY));
      return;
    }
    var startTime = Date.now();
    var duration = 140;
    function step() {
      var t = Math.min(1, (Date.now() - startTime) / duration);
      var ease = 1 - Math.pow(1 - t, 3);
      window.scrollTo(0, Math.round(startY + (targetY - startY) * ease));
      if (t < 1) {
        winScrollRaf = requestAnimationFrame(step);
      } else {
        winScrollRaf = 0;
      }
    }
    winScrollRaf = requestAnimationFrame(step);
  }

  function smoothHorizontalScrollBy(el, deltaX) {
    if (!el || Math.abs(deltaX) < 2) return;
    if (el.__cjRafX) {
      cancelAnimationFrame(el.__cjRafX);
      el.__cjRafX = 0;
    }
    var startX = el.scrollLeft;
    var targetX = Math.max(0, startX + deltaX);
    if (isRapidMove) {
      el.scrollLeft = Math.round(targetX);
      return;
    }
    var startTime = Date.now();
    var duration = 130;
    function step() {
      var t = Math.min(1, (Date.now() - startTime) / duration);
      var ease = 1 - Math.pow(1 - t, 3);
      el.scrollLeft = Math.round(startX + (targetX - startX) * ease);
      if (t < 1) {
        el.__cjRafX = requestAnimationFrame(step);
      } else {
        el.__cjRafX = 0;
      }
    }
    el.__cjRafX = requestAnimationFrame(step);
  }

  function scrollElementNicely(el) {
    if (!el) return;
    try {
      var hScroller = findHorizontalScroller(el);
      if (hScroller) {
        var sr = hScroller.getBoundingClientRect();
        var er = el.getBoundingClientRect();
        var padX = 110;
        if (er.left < sr.left + padX) {
          smoothHorizontalScrollBy(hScroller, -(sr.left + padX - er.left));
        } else if (er.right > sr.right - padX) {
          smoothHorizontalScrollBy(hScroller, er.right - (sr.right - padX));
        }
      }

      // Scroll inner vertical containers (Settings, Theme picker, Subtitles, Server list)
      var vScroller = findVerticalScroller(el);
      if (vScroller) {
        var vsr = vScroller.getBoundingClientRect();
        var ver = el.getBoundingClientRect();
        var padY = 36;
        if (ver.top < vsr.top + padY) {
          vScroller.scrollTop -= (vsr.top + padY - ver.top);
        } else if (ver.bottom > vsr.bottom - padY) {
          vScroller.scrollTop += (ver.bottom - (vsr.bottom - padY));
        }
      }

      if (!isInTopNav(el)) {
        var rect = el.getBoundingClientRect();
        var padTop = 110;
        var padBottom = 110;
        if (rect.top < padTop) {
          smoothWindowScrollBy(rect.top - padTop);
        } else if (rect.bottom > window.innerHeight - padBottom) {
          smoothWindowScrollBy(rect.bottom - (window.innerHeight - padBottom));
        }
      }
    } catch (e) {}
  }

  function setFocus(el) {
    if (!el) return false;
    clearFocusClass();
    currentEl = el;
    el.classList.add('cj-tv-focus');
    try {
      // Focus first, then scrollElementNicely corrects scroll even on older Android 7 WebViews (pre-Chrome 64)
      if (el.tagName !== 'INPUT' && el.tagName !== 'TEXTAREA') {
        el.focus({ preventScroll: true });
      }
    } catch (e) {}
    scrollElementNicely(el);
    return true;
  }

  function pickInitialElement() {
    var candidates = getFocusableElements();
    if (!candidates.length) return null;

    // 1. If in modal, prefer primary action button (e.g. "Got it!")
    var modal = findActiveModal();
    if (modal) {
      for (var m = 0; m < candidates.length; m++) {
        var txt = (candidates[m].textContent || '').trim().toLowerCase();
        if (txt.indexOf('got it') !== -1 || txt.indexOf('ok') !== -1 || txt.indexOf('close') !== -1) {
          return candidates[m];
        }
      }
      return candidates[0];
    }

    // 1b. On /search page, prefer the search text input box
    if (location.pathname.indexOf('/search') === 0) {
      for (var s = 0; s < candidates.length; s++) {
        if (candidates[s].tagName === 'INPUT') {
          return candidates[s];
        }
      }
    }

    // 2. On detail/home page, prefer primary Play button
    for (var i = 0; i < candidates.length; i++) {
      var c = candidates[i];
      var t = (c.textContent || '').trim().toLowerCase();
      if ((c.className && typeof c.className === 'string' && c.className.indexOf('theme-btn-primary') !== -1) || t === 'play') {
        var r = c.getBoundingClientRect();
        if (r.top >= 0 && r.top < window.innerHeight) return c;
      }
    }

    // 3. On catalog/provider/search pages, prefer first visible movie/series poster card
    for (var p = 0; p < candidates.length; p++) {
      var pc = candidates[p];
      var href = pc.getAttribute('href') || '';
      if (href.indexOf('/movie/') === 0 || href.indexOf('/series/') === 0 || href.indexOf('/watch/') === 0) {
        var pr = pc.getBoundingClientRect();
        if (pr.top >= 40 && pr.top < window.innerHeight && pr.left >= 0 && pr.left < window.innerWidth) {
          return pc;
        }
      }
    }

    // 4. Otherwise pick first visible non-back element in viewport
    for (var j = 0; j < candidates.length; j++) {
      var cand = candidates[j];
      var aria = (cand.getAttribute('aria-label') || '').toLowerCase();
      if (aria === 'back' || aria === 'home') continue;
      var cr = cand.getBoundingClientRect();
      if (cr.top >= 0 && cr.top < window.innerHeight && cr.left >= 0 && cr.left < window.innerWidth) {
        return cand;
      }
    }
    return candidates[0];
  }

  function scoreCandidate(fromRect, toRect, dir) {
    var fx = fromRect.left + fromRect.width / 2;
    var fy = fromRect.top + fromRect.height / 2;
    var tx = toRect.left + toRect.width / 2;
    var ty = toRect.top + toRect.height / 2;

    var dx = tx - fx;
    var dy = ty - fy;

    var primary = 0;
    var secondary = 0;
    var overlap = false;

    if (dir === 'right') {
      if (dx <= 4) return Infinity;
      primary = dx;
      secondary = Math.abs(dy);
      overlap = !(toRect.bottom < fromRect.top || toRect.top > fromRect.bottom);
    } else if (dir === 'left') {
      if (dx >= -4) return Infinity;
      primary = -dx;
      secondary = Math.abs(dy);
      overlap = !(toRect.bottom < fromRect.top || toRect.top > fromRect.bottom);
    } else if (dir === 'down') {
      if (dy <= 4) return Infinity;
      primary = dy;
      secondary = Math.abs(dx);
      overlap = !(toRect.right < fromRect.left || toRect.left > fromRect.right);
    } else if (dir === 'up') {
      if (dy >= -4) return Infinity;
      primary = -dy;
      secondary = Math.abs(dx);
      overlap = !(toRect.right < fromRect.left || toRect.left > fromRect.right);
    } else {
      return Infinity;
    }

    // Penalize misaligned candidates so rows/columns feel crisp like Netflix
    var weight = overlap ? 0.6 : 3.0;
    return primary + secondary * weight;
  }

  function wakeVideoControls() {
    var video = document.querySelector('video');
    if (!video) return;
    try {
      var rect = video.getBoundingClientRect();
      var evt = document.createEvent('MouseEvents');
      evt.initMouseEvent('mousemove', true, true, window, 0, 0, 0,
        rect.left + rect.width / 2, rect.top + rect.height / 2,
        false, false, false, false, 0, null);
      video.dispatchEvent(evt);
      if (video.parentElement) video.parentElement.dispatchEvent(evt);
    } catch (e) {}
  }

  function move(dir) {
    var now = Date.now();
    isRapidMove = (now - lastMoveTime) < 150;
    lastMoveTime = now;
    hScrollerCache = (typeof WeakMap !== 'undefined') ? new WeakMap() : null;
    // While typing in a text input, keep Left/Right inside the box; Up/Down exits to results
    if (isTextInputFocused()) {
      if (dir === 'left' || dir === 'right') return false;
      try { document.activeElement.blur(); } catch (e) {}
    }

    // On watch page: if controls are auto-hidden, Left/Right seeks -10s/+10s like Netflix TV!
    if (location.pathname.indexOf('/watch') === 0) {
      var hasVisibleControl = currentEl && document.body.contains(currentEl) && isVisible(currentEl);
      if (!hasVisibleControl && (dir === 'left' || dir === 'right')) {
        if (media(dir === 'left' ? 'rewind' : 'forward')) {
          return true;
        }
      }
      wakeVideoControls();
    }

    var candidates = getFocusableElements();
    if (!candidates.length) {
      // Fallback scroll if page has no focusable elements yet
      if (dir === 'down') window.scrollBy(0, 260);
      if (dir === 'up') window.scrollBy(0, -260);
      return false;
    }

    var modal = findActiveModal();
    if (!currentEl || !document.body.contains(currentEl) || !isVisible(currentEl) || (modal && !modal.contains(currentEl))) {
      return setFocus(pickInitialElement());
    }

    var fromRect = currentEl.getBoundingClientRect();
    var currentScroller = findHorizontalScroller(currentEl);
    var currentVScroller = findVerticalScroller(currentEl);
    var best = null;
    var bestScore = Infinity;

    // 1. If moving left/right inside a horizontal carousel, prefer staying in the same carousel
    if ((dir === 'left' || dir === 'right') && currentScroller) {
      for (var k = 0; k < candidates.length; k++) {
        var cand = candidates[k];
        if (cand === currentEl) continue;
        if (findHorizontalScroller(cand) !== currentScroller) continue;
        var sc = scoreCandidate(fromRect, cand.getBoundingClientRect(), dir);
        if (sc < bestScore) {
          bestScore = sc;
          best = cand;
        }
      }
      if (best) return setFocus(best);
      if (dir === 'right' && currentScroller.scrollLeft + currentScroller.clientWidth < currentScroller.scrollWidth - 4) {
        smoothHorizontalScrollBy(currentScroller, 260);
        return true;
      }
      if (dir === 'left' && currentScroller.scrollLeft > 4) {
        smoothHorizontalScrollBy(currentScroller, -260);
        return true;
      }
    }

    // 1b. If moving up/down inside a vertical scrollable container (e.g. Settings / Theme picker / Subtitles),
    // stay inside that container until reaching its true top/bottom!
    if ((dir === 'up' || dir === 'down') && currentVScroller) {
      for (var v = 0; v < candidates.length; v++) {
        var vcand = candidates[v];
        if (vcand === currentEl) continue;
        if (!currentVScroller.contains(vcand)) continue;
        var vsc = scoreCandidate(fromRect, vcand.getBoundingClientRect(), dir);
        if (vsc < bestScore) {
          bestScore = vsc;
          best = vcand;
        }
      }
      if (best) return setFocus(best);
      // If still room to scroll inside the vertical container, scroll it instead of jumping outside!
      if (dir === 'down' && currentVScroller.scrollTop + currentVScroller.clientHeight < currentVScroller.scrollHeight - 4) {
        currentVScroller.scrollTop += 120;
        return true;
      }
      if (dir === 'up' && currentVScroller.scrollTop > 4) {
        currentVScroller.scrollTop -= 120;
        return true;
      }
    }

    // 2. General spatial search across all candidates
    // Prevent DPAD_UP from jumping into the fixed top navbar while browsing scrolled movie rows!
    var currentlyInNav = isInTopNav(currentEl);
    var allowTopNav = currentlyInNav || ((window.pageYOffset || 0) <= 120);

    // First pass: prefer content elements (excluding fixed top nav when moving up from content)
    for (var i = 0; i < candidates.length; i++) {
      var el = candidates[i];
      if (el === currentEl) continue;
      if (dir === 'up' && !currentlyInNav && isInTopNav(el)) continue;
      if ((dir === 'left' || dir === 'right') && currentlyInNav && !isInTopNav(el)) continue;
      var r = el.getBoundingClientRect();
      if ((dir === 'up' || dir === 'down') && (r.right < 20 || r.left > window.innerWidth - 20)) {
        continue;
      }
      var score = scoreCandidate(fromRect, r, dir);
      if (score < bestScore) {
        bestScore = score;
        best = el;
      }
    }

    if (best) {
      return setFocus(best);
    }

    // Second pass: if moving UP from top-most content element (no content above), now allow entering top navbar!
    if (dir === 'up' && !currentlyInNav && allowTopNav) {
      for (var n = 0; n < candidates.length; n++) {
        var navEl = candidates[n];
        if (!isInTopNav(navEl)) continue;
        var nScore = scoreCandidate(fromRect, navEl.getBoundingClientRect(), 'up');
        if (nScore < bestScore) {
          bestScore = nScore;
          best = navEl;
        }
      }
      if (best) return setFocus(best);
    }

    // 3. If nothing found in up/down direction, smoothly scroll page
    if (dir === 'down') {
      smoothWindowScrollBy(320);
      return true;
    }
    if (dir === 'up') {
      smoothWindowScrollBy(-320);
      return true;
    }
    return false;
  }

  function ok() {
    if (location.pathname.indexOf('/watch') === 0) {
      wakeVideoControls();
      // If controls were auto-hidden (no valid focused control), toggle play/pause cleanly for simple TV remotes
      if (!currentEl || !document.body.contains(currentEl) || !isVisible(currentEl)) {
        if (media('playpause')) {
          var initBtn = pickInitialElement();
          if (initBtn) setFocus(initBtn);
          return true;
        }
      }
    }
    var modal = findActiveModal();
    if (!currentEl || !document.body.contains(currentEl) || !isVisible(currentEl) || (modal && !modal.contains(currentEl))) {
      var init = pickInitialElement();
      if (init) {
        setFocus(init);
        return true;
      }
      return false;
    }

    if (currentEl.tagName === 'INPUT' || currentEl.tagName === 'TEXTAREA') {
      if (isTextInputFocused()) {
        // User pressed Enter/OK while already typing -> close keyboard & jump to first result
        try { currentEl.blur(); } catch (e) {}
        setTimeout(function () { move('down'); }, 150);
        return 'blur';
      }
      var r = currentEl.getBoundingClientRect();
      var rx = (r.left + r.width / 2) / (window.innerWidth || 1280);
      var ry = (r.top + r.height / 2) / (window.innerHeight || 720);
      currentEl.focus();
      try { currentEl.click(); } catch (e) {}
      return 'input:' + rx.toFixed(4) + ',' + ry.toFixed(4);
    }

    try {
      currentEl.click();
    } catch (e) {}
    return true;
  }

  function isTextInputFocused() {
    var ae = document.activeElement;
    if (!ae) return false;
    var tag = ae.tagName;
    if (tag === 'INPUT' || tag === 'TEXTAREA') {
      var type = (ae.type || '').toLowerCase();
      if (type !== 'button' && type !== 'submit' && type !== 'checkbox' && type !== 'radio') {
        return true;
      }
    }
    return false;
  }

  function back() {
    // Blur active text input first
    if (isTextInputFocused()) {
      try { document.activeElement.blur(); } catch (e) {}
      return 'handled';
    }
    // Close active modal/dialog if present
    var modal = findActiveModal();
    if (modal) {
      var closeBtn = modal.querySelector('button[aria-label="Close"], button[aria-label="close"]');
      if (!closeBtn) {
        var btns = modal.querySelectorAll('button');
        for (var i = 0; i < btns.length; i++) {
          var t = (btns[i].textContent || '').trim().toLowerCase();
          if (t === 'close' || t === 'got it!' || t === 'got it' || t === 'cancel' || t === 'x') {
            closeBtn = btns[i];
            break;
          }
        }
      }
      if (closeBtn) {
        closeBtn.click();
        setTimeout(function () { setFocus(pickInitialElement()); }, 150);
        return 'handled';
      }
      // Try Escape key for Svelte dialogs
      try {
        var esc = new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, bubbles: true });
        document.dispatchEvent(esc);
        return 'handled';
      } catch (e) {}
    }
    // On watch page, close any open player drawer (Subtitles/Settings) with a visible CLOSE button
    if (location.pathname.indexOf('/watch') === 0) {
      var allBtns = document.querySelectorAll('button');
      for (var b = allBtns.length - 1; b >= 0; b--) {
        if (!isVisible(allBtns[b])) continue;
        var bt = (allBtns[b].textContent || '').trim().toLowerCase();
        if (bt === 'close') {
          allBtns[b].click();
          return 'handled';
        }
      }
    }
    return 'pass';
  }

  function media(action) {
    var video = document.querySelector('video');
    if (!video) return false;
    wakeVideoControls();
    if (action === 'playpause') {
      if (video.paused) {
        video.play();
        showHud('Play');
      } else {
        video.pause();
        showHud('Pause');
      }
      return true;
    } else if (action === 'rewind') {
      video.currentTime = Math.max(0, (video.currentTime || 0) - 10);
      showHud('-10s');
      return true;
    } else if (action === 'forward') {
      var dur = video.duration || 999999;
      video.currentTime = Math.min(dur, (video.currentTime || 0) + 10);
      showHud('+10s');
      return true;
    }
    return false;
  }

  // Hook SPA route changes (compare pathname ONLY so typing in /search?q=... NEVER steals keyboard focus!)
  function onRouteChange() {
    if (isTextInputFocused()) return;
    if (location.pathname !== lastPath) {
      lastPath = location.pathname;
      currentEl = null;
      setTimeout(function () {
        if (isTextInputFocused()) return;
        var el = pickInitialElement();
        if (el) setFocus(el);
      }, 350);
    }
  }

  // When user presses Enter on keyboard inside Search input, blur keyboard & move to results
  document.addEventListener('keydown', function (e) {
    if (e && (e.key === 'Enter' || e.keyCode === 13) && isTextInputFocused()) {
      try { document.activeElement.blur(); } catch (err) {}
      setTimeout(function () { move('down'); }, 200);
    }
  }, true);

  try {
    var origPush = history.pushState;
    history.pushState = function () {
      var res = origPush.apply(this, arguments);
      onRouteChange();
      return res;
    };
    var origReplace = history.replaceState;
    history.replaceState = function () {
      var res = origReplace.apply(this, arguments);
      onRouteChange();
      return res;
    };
    window.addEventListener('popstate', onRouteChange);
  } catch (e) {}

  ensureTvViewport();
  injectStyles();

  // Initial focus once SvelteKit finishes hydrating
  setTimeout(function () {
    var el = pickInitialElement();
    if (el) setFocus(el);
  }, 600);
  setTimeout(function () {
    if (!currentEl || !document.body.contains(currentEl)) {
      var el2 = pickInitialElement();
      if (el2) setFocus(el2);
    }
  }, 1500);

  window.__cjNav = {
    move: move,
    ok: ok,
    back: back,
    media: media,
    isTextInputFocused: isTextInputFocused,
    refreshFocus: function () {
      var el = pickInitialElement();
      if (el) setFocus(el);
    },
    getFocusedText: function () {
      if (!currentEl) return '';
      return (currentEl.getAttribute('aria-label') || currentEl.textContent || currentEl.tagName || '').trim().slice(0, 60);
    }
  };
})();
