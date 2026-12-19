(function () {
  // Default Reduce Motion ON: spoof prefers-reduced-motion: reduce for JS checks
  try {
    if (!window.__cjMatchMediaPatched && window.matchMedia) {
      window.__cjMatchMediaPatched = true;
      var origMatchMedia = window.matchMedia.bind(window);
      window.matchMedia = function (query) {
        if (typeof query === 'string' && query.indexOf('prefers-reduced-motion') !== -1) {
          var isReduce = query.indexOf('no-preference') === -1;
          return {
            matches: isReduce,
            media: query,
            onchange: null,
            addListener: function () {},
            removeListener: function () {},
            addEventListener: function () {},
            removeEventListener: function () {},
            dispatchEvent: function () { return false; }
          };
        }
        return origMatchMedia(query);
      };
    }
  } catch (e) {}

  if (document.getElementById('cj-perf-boost')) return;
  var style = document.createElement('style');
  style.id = 'cj-perf-boost';
  style.type = 'text/css';
  style.appendChild(document.createTextNode(
    /* Instant tap response on phones (no 300ms delay) */
    'html, body, a, button, [role="button"] { touch-action: manipulation !important; -webkit-tap-highlight-color: transparent !important; }' +
    /* Kill heavy GPU effects (backdrop-blur, shadows, filters, animations) for slow Android 7 TVs */
    '*, *::before, *::after {' +
    '  backdrop-filter: none !important;' +
    '  -webkit-backdrop-filter: none !important;' +
    '  box-shadow: none !important;' +
    '  filter: none !important;' +
    '  -webkit-filter: none !important;' +
    '  mix-blend-mode: normal !important;' +
    '  animation-duration: 0.001ms !important;' +
    '  animation-iteration-count: 1 !important;' +
    '  transition-duration: 0.001ms !important;' +
    '  scroll-behavior: auto !important;' +
    '}' +
    'img { image-rendering: optimizeSpeed !important; }' +
    '.cj-tv-focus {' +
    '  transition: none !important;' +
    '}' +
    /* Keep floating nav bars & dialogs crisp dark without blur */
    '[role="dialog"], .mobile-nav-bar, .desktop-nav {' +
    '  background-color: rgba(14, 16, 14, 0.94) !important;' +
    '}' +
    /* Top header gradient scrim so scrolled posters stay cleanly separated from fixed logo/navbar */
    'header, .header-row {' +
    '  background: linear-gradient(to bottom, rgba(10, 12, 10, 0.92) 0%, rgba(10, 12, 10, 0.55) 65%, rgba(10, 12, 10, 0) 100%) !important;' +
    '}' +
    /* Bottom safe padding so floating mobile nav pill doesn't trap last row */
    'main, body { padding-bottom: 84px !important; }' +
    /* Disable only decorative Aurora background layers (NEVER hide backdrop-blur-* UI like Search bar!) */
    '[class*="aurora"], [class*="Aurora"] {' +
    '  display: none !important;' +
    '}' +
    /* Snappier rendering */
    '.group\\/card, a[href^="/movie/"], a[href^="/series/"] {' +
    '  will-change: auto !important;' +
    '}' +
    'section { content-visibility: auto; contain-intrinsic-size: auto 320px; }'
  ));
  (document.head || document.documentElement).appendChild(style);

  // Downscale oversized TMDB posters/backdrops & enforce lazy/async decoding for low-RAM TVs
  function optimizeImg(img) {
    if (!img || img.nodeType !== 1 || img.__cjOpt) return;
    img.__cjOpt = true;
    if (!img.getAttribute('loading')) img.setAttribute('loading', 'lazy');
    img.setAttribute('decoding', 'async');
    var src = img.getAttribute('src') || '';
    if (src.indexOf('image.tmdb.org/t/p/') !== -1) {
      var nextSrc = src
        .replace('/t/p/original/', '/t/p/w780/')
        .replace('/t/p/w1280/', '/t/p/w780/')
        .replace('/t/p/w500/', '/t/p/w342/');
      if (nextSrc !== src) {
        img.setAttribute('src', nextSrc);
      }
    }
  }

  function optimizeImages(root) {
    try {
      if (!root) return;
      if (root.tagName === 'IMG') {
        optimizeImg(root);
        return;
      }
      var imgs = root.querySelectorAll ? root.querySelectorAll('img') : [];
      for (var i = 0; i < imgs.length; i++) {
        optimizeImg(imgs[i]);
      }
    } catch (e) {}
  }

  optimizeImages(document);
  if (!window.__cjImgObserver && typeof MutationObserver !== 'undefined') {
    window.__cjImgObserver = new MutationObserver(function (mutations) {
      for (var m = 0; m < mutations.length; m++) {
        var added = mutations[m].addedNodes;
        if (!added) continue;
        for (var n = 0; n < added.length; n++) {
          if (added[n].nodeType === 1) {
            optimizeImages(added[n]);
          }
        }
      }
    });
    if (document.body) {
      window.__cjImgObserver.observe(document.body, { childList: true, subtree: true });
    }
  }
})();
