(function () {
  function fmtSec(sec) {
    sec = Math.max(0, Math.floor(sec || 0));
    var h = Math.floor(sec / 3600);
    var m = Math.floor((sec % 3600) / 60);
    var s = sec % 60;
    var mm = (h > 0 && m < 10) ? ('0' + m) : ('' + m);
    var ss = (s < 10) ? ('0' + s) : ('' + s);
    return (h > 0) ? (h + ':' + mm + ':' + ss) : (mm + ':' + ss);
  }

  function resolveImg(path) {
    if (!path || typeof path !== 'string') return '';
    var p = path.trim();
    if (!p || p === 'null' || p === 'undefined' || p.indexOf('/null') !== -1 || p.indexOf('/undefined') !== -1) return '';
    if (p.indexOf('https://') === 0) return p;
    if (p.indexOf('http://image.tmdb.org/') === 0) return p.replace('http://', 'https://');
    if (/^\/[A-Za-z0-9_-]+\.(jpg|jpeg|png|webp)$/i.test(p)) return 'https://image.tmdb.org/t/p/w342' + p;
    return '';
  }

  var healAttempted = {};

  function findDomPosterForId(id, isShow) {
    try {
      var prefix = isShow ? ('/series/' + id) : ('/movie/' + id);
      var links = document.querySelectorAll('a[href^="' + prefix + '"]');
      for (var i = 0; i < links.length; i++) {
        var img = links[i].querySelector('img[src*="image.tmdb.org"]');
        if (img && img.src && img.src.indexOf('/null') === -1) {
          return img.src;
        }
      }
    } catch (e) {}
    return '';
  }

  function persistHealedPoster(id, imgUrl) {
    if (!id || !imgUrl) return;
    try {
      var raw = localStorage.getItem('Cinejoy::Progress');
      if (!raw) return;
      var store = JSON.parse(raw);
      if (store && store.state && store.state.items && store.state.items[id]) {
        store.state.items[id].backdrop = imgUrl;
        store.state.items[id].poster = imgUrl;
        localStorage.setItem('Cinejoy::Progress', JSON.stringify(store));
      }
    } catch (e) {}
  }

  function healMissingPoster(it, cardEl, imgEl) {
    if (!it || !it.id || healAttempted[it.id]) return;
    healAttempted[it.id] = true;

    var domUrl = findDomPosterForId(it.id, it.isShow);
    if (domUrl) {
      applyHealedImg(it.id, domUrl, cardEl, imgEl);
      return;
    }

    if (typeof fetch !== 'function') return;
    var detailPath = (it.isShow ? '/series/' : '/movie/') + it.id;
    fetch(detailPath, { credentials: 'same-origin' })
      .then(function (r) { return r.ok ? r.text() : ''; })
      .then(function (html) {
        if (!html) return;
        var m = html.match(/https:\/\/image\.tmdb\.org\/t\/p\/(?:w\d+|original)\/[A-Za-z0-9_-]+\.(?:jpg|jpeg|png|webp)/i);
        if (m && m[0]) {
          var cleanUrl = m[0]
            .replace('/t/p/original/', '/t/p/w780/')
            .replace('/t/p/w1280/', '/t/p/w780/')
            .replace('/t/p/w500/', '/t/p/w342/');
          applyHealedImg(it.id, cleanUrl, cardEl, imgEl);
        }
      })
      .catch(function () {});
  }

  function applyHealedImg(id, url, cardEl, imgEl) {
    if (!url) return;
    persistHealedPoster(id, url);
    if (imgEl && imgEl.parentNode) {
      imgEl.style.display = 'block';
      imgEl.setAttribute('src', url);
    } else if (cardEl && cardEl.parentNode) {
      var ni = document.createElement('img');
      ni.setAttribute('src', url);
      ni.setAttribute('loading', 'lazy');
      ni.setAttribute('alt', '');
      ni.onerror = function () { ni.style.display = 'none'; };
      cardEl.insertBefore(ni, cardEl.firstChild);
    }
  }

  function injectCwStyles() {
    if (document.getElementById('cj-cw-style')) return;
    var st = document.createElement('style');
    st.id = 'cj-cw-style';
    st.type = 'text/css';
    st.appendChild(document.createTextNode(
      '#cj-cw-section { margin: 18px 0 24px 0; padding: 0 24px; }' +
      '#cj-cw-header { display: flex; align-items: center; justify-content: space-between; margin-bottom: 12px; }' +
      '#cj-cw-title { color: #ffffff; font-size: 20px; font-weight: 700; margin: 0; }' +
      '#cj-cw-all { color: #95FF50; font-size: 13px; font-weight: 600; text-decoration: none; padding: 4px 10px; border-radius: 6px; }' +
      '#cj-cw-track { display: flex; gap: 16px; overflow-x: auto; overflow-y: hidden; padding: 6px 2px 10px 2px; scrollbar-width: none; }' +
      '#cj-cw-track::-webkit-scrollbar { display: none; }' +
      '.cj-cw-card { position: relative; flex: 0 0 250px; height: 152px; border-radius: 10px; overflow: hidden; background: #161B16; text-decoration: none; display: block; border: 1px solid rgba(255,255,255,0.08); }' +
      '.cj-cw-card img { width: 100%; height: 100%; object-fit: cover; display: block; }' +
      '.cj-cw-scrim { position: absolute; left: 0; right: 0; bottom: 0; height: 78px; background: linear-gradient(to top, rgba(6,8,6,0.95) 0%, rgba(6,8,6,0.65) 55%, rgba(6,8,6,0) 100%); }' +
      '.cj-cw-info { position: absolute; left: 10px; right: 10px; bottom: 10px; }' +
      '.cj-cw-name { color: #ffffff; font-size: 13.5px; font-weight: 700; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }' +
      '.cj-cw-meta { color: #cfd6cf; font-size: 11.5px; margin-top: 2px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }'
    ));
    (document.head || document.documentElement).appendChild(st);
  }

  function getContinueWatchingItems() {
    var raw = null;
    try { raw = localStorage.getItem('Cinejoy::Progress'); } catch (e) {}
    if (!raw) return [];
    var store = null;
    try { store = JSON.parse(raw); } catch (e) {}
    if (!store || !store.state || !store.state.items) return [];

    var itemsMap = store.state.items;
    var list = [];

    for (var id in itemsMap) {
      if (!Object.prototype.hasOwnProperty.call(itemsMap, id)) continue;
      if (!/^\d+$/.test(String(id))) continue;
      var item = itemsMap[id];
      if (!item) continue;
      var upd = item.updatedAt || 0;

      if (item.type === 'movie') {
        var p = item.progress || {};
        var dur = p.duration || 0;
        var wat = p.watched || 0;
        var ratio = (dur > 0) ? (wat / dur) : 0;
        var metaText = (dur > 0) ? (fmtSec(wat) + ' / ' + fmtSec(dur)) : 'Film';
        var bdImg = resolveImg(item.backdrop);
        var poImg = resolveImg(item.poster);
        list.push({
          id: id,
          isShow: false,
          updatedAt: upd,
          title: item.title || ('Movie #' + id),
          meta: metaText,
          pct: (dur > 0 && wat > 0) ? Math.max(3, Math.min(100, Math.round(ratio * 100))) : 0,
          href: '/watch/movie/' + id,
          img: bdImg || poImg,
          fallbackImg: (bdImg && poImg && bdImg !== poImg) ? poImg : ''
        });
      } else if (item.episodes) {
        var bestEp = null;
        for (var ek in item.episodes) {
          if (!Object.prototype.hasOwnProperty.call(item.episodes, ek)) continue;
          var ep = item.episodes[ek];
          if (!ep) continue;
          if (!bestEp || (ep.updatedAt || 0) > (bestEp.updatedAt || 0)) {
            bestEp = ep;
          }
        }
        if (!bestEp) continue;
        var epProg = bestEp.progress || {};
        var eDur = epProg.duration || 0;
        var eWat = epProg.watched || 0;
        var eRatio = (eDur > 0) ? (eWat / eDur) : 0;

        var sNum = 1;
        if (item.seasons && bestEp.seasonId && item.seasons[bestEp.seasonId] && item.seasons[bestEp.seasonId].number) {
          sNum = item.seasons[bestEp.seasonId].number;
        } else {
          var sm = String(bestEp.id || bestEp.seasonId || '').match(/s(\d+)/i);
          if (sm) sNum = parseInt(sm[1], 10) || 1;
        }
        var eNum = bestEp.number || 1;
        var epMeta = 'S' + sNum + ' E' + eNum + (eDur > 0 ? ('  •  ' + fmtSec(eWat) + ' / ' + fmtSec(eDur)) : '');

        var sBdImg = resolveImg(item.backdrop);
        var sPoImg = resolveImg(item.poster);
        list.push({
          id: id,
          isShow: true,
          updatedAt: Math.max(upd, bestEp.updatedAt || 0),
          title: item.title || ('Series #' + id),
          meta: epMeta,
          pct: (eDur > 0 && eWat > 0) ? Math.max(3, Math.min(100, Math.round(eRatio * 100))) : 0,
          href: '/watch/tv/' + id + '/' + sNum + '/' + eNum,
          img: sBdImg || sPoImg,
          fallbackImg: (sBdImg && sPoImg && sBdImg !== sPoImg) ? sPoImg : ''
        });
      }
    }

    list.sort(function (a, b) { return b.updatedAt - a.updatedAt; });
    return list.slice(0, 20);
  }

  function hideNativeContinueWatching() {
    var headings = document.querySelectorAll('h2');
    for (var i = 0; i < headings.length; i++) {
      var h = headings[i];
      if (h.id === 'cj-cw-title') continue;
      var txt = (h.textContent || '').trim().toLowerCase();
      if (txt.indexOf('continue watching') !== -1) {
        var sec = h.closest ? h.closest('section, div.relative, div.space-y-4') : h.parentElement;
        if (sec && sec !== document.body && sec.id !== 'cj-cw-section') {
          sec.style.display = 'none';
          return sec;
        }
      }
    }
    return null;
  }

  function findFirstHomeSectionAnchor() {
    var headings = document.querySelectorAll('h2');
    for (var i = 0; i < headings.length; i++) {
      var h = headings[i];
      if (h.id === 'cj-cw-title') continue;
      if (h.offsetParent === null) continue;
      // Walk up to the section block inside the main vertical feed container
      var node = h;
      while (node && node.parentElement && node.parentElement !== document.body) {
        var parent = node.parentElement;
        if (parent.children.length >= 3 && parent.scrollHeight > window.innerHeight * 0.8) {
          return node;
        }
        node = parent;
      }
      return h.parentElement;
    }
    return null;
  }

  function renderRealtimeContinueWatching() {
    var path = location.pathname || '/';
    if (path !== '/' && path !== '' && path !== '/index.html') return;

    injectCwStyles();
    var nativeSec = hideNativeContinueWatching();
    var items = getContinueWatchingItems();
    var existing = document.getElementById('cj-cw-section');

    if (!items.length) {
      if (existing && existing.parentNode) existing.parentNode.removeChild(existing);
      return;
    }

    var anchor = (nativeSec && nativeSec.parentNode) ? nativeSec : findFirstHomeSectionAnchor();
    if (!anchor || !anchor.parentNode) {
      // Page still hydrating; wait for next scheduled render rather than appending at the bottom
      return;
    }

    if (!existing) {
      existing = document.createElement('section');
      existing.id = 'cj-cw-section';
    }
    if (existing.parentNode !== anchor.parentNode || existing.nextSibling !== anchor) {
      anchor.parentNode.insertBefore(existing, anchor);
    }

    var sig = '';
    for (var s = 0; s < items.length; s++) {
      sig += items[s].id + ':' + items[s].updatedAt + ':' + items[s].meta + '|';
    }
    if (existing.getAttribute('data-sig') === sig && existing.children.length > 0) {
      return;
    }
    existing.setAttribute('data-sig', sig);

    while (existing.firstChild) {
      existing.removeChild(existing.firstChild);
    }

    var header = document.createElement('div');
    header.id = 'cj-cw-header';
    var h2 = document.createElement('h2');
    h2.id = 'cj-cw-title';
    h2.textContent = 'Continue Watching';
    var allLink = document.createElement('a');
    allLink.id = 'cj-cw-all';
    allLink.setAttribute('href', '/continue-watching');
    allLink.textContent = 'Watch History \u203A';
    header.appendChild(h2);
    header.appendChild(allLink);
    existing.appendChild(header);

    var track = document.createElement('div');
    track.id = 'cj-cw-track';

    for (var i = 0; i < items.length; i++) {
      (function (it) {
        var card = document.createElement('a');
        card.className = 'cj-cw-card';
        card.setAttribute('href', it.href);

        if (it.img) {
          var imgEl = document.createElement('img');
          imgEl.setAttribute('src', it.img);
          imgEl.setAttribute('loading', 'lazy');
          imgEl.setAttribute('alt', '');
          var triedFallback = false;
          imgEl.onerror = function () {
            if (!triedFallback && it.fallbackImg) {
              triedFallback = true;
              imgEl.setAttribute('src', it.fallbackImg);
              return;
            }
            imgEl.style.display = 'none';
            healMissingPoster(it, card, imgEl);
          };
          card.appendChild(imgEl);
        } else {
          healMissingPoster(it, card, null);
        }

        var scrim = document.createElement('div');
        scrim.className = 'cj-cw-scrim';
        card.appendChild(scrim);

        var info = document.createElement('div');
        info.className = 'cj-cw-info';
        var nameEl = document.createElement('div');
        nameEl.className = 'cj-cw-name';
        nameEl.textContent = String(it.title || '');
        var metaEl = document.createElement('div');
        metaEl.className = 'cj-cw-meta';
        metaEl.textContent = String(it.meta || '');
        info.appendChild(nameEl);
        info.appendChild(metaEl);
        card.appendChild(info);

        track.appendChild(card);
      })(items[i]);
    }
    existing.appendChild(track);
  }

  function escapeHtml(s) {
    return String(s || '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  window.__cjRenderContinueWatching = renderRealtimeContinueWatching;

  if (!window.__cjCwHooked) {
    window.__cjCwHooked = true;
    try {
      var origPush = history.pushState;
      history.pushState = function () {
        var r = origPush.apply(this, arguments);
        setTimeout(renderRealtimeContinueWatching, 350);
        setTimeout(renderRealtimeContinueWatching, 1000);
        return r;
      };
      var origReplace = history.replaceState;
      history.replaceState = function () {
        var r = origReplace.apply(this, arguments);
        setTimeout(renderRealtimeContinueWatching, 350);
        return r;
      };
      window.addEventListener('popstate', function () {
        setTimeout(renderRealtimeContinueWatching, 350);
        setTimeout(renderRealtimeContinueWatching, 1000);
      });
      window.addEventListener('storage', function () {
        setTimeout(renderRealtimeContinueWatching, 100);
      });
    } catch (e) {}
  }

  setTimeout(renderRealtimeContinueWatching, 500);
  setTimeout(renderRealtimeContinueWatching, 1500);
})();
