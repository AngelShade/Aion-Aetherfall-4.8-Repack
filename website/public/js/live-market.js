(function () {
  'use strict';

  var page = 1;
  var totalPages = 1;
  var currentSide = 'S';
  var searchTimer = null;

  function byId(id) { return document.getElementById(id); }
  function esc(s) {
    return String(s == null ? '' : s)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  }
  function money(n) {
    return String(Math.floor(Number(n) || 0)).replace(/\B(?=(\d{3})+(?!\d))/g, ',');
  }
  function timeAgo(ms) {
    var diff = Math.max(0, Math.floor((Date.now() - Number(ms || 0)) / 1000));
    if (diff < 60) return diff + 's ago';
    if (diff < 3600) return Math.floor(diff / 60) + 'm ago';
    if (diff < 86400) return Math.floor(diff / 3600) + 'h ago';
    return Math.floor(diff / 86400) + 'd ago';
  }
  function itemTitleHtml(row) {
    var q = esc(row.quality || 'COMMON');
    var badges = '';
    if (row.enchant > 0) badges += '<span class="af-pill af-pill-enchant">+' + esc(row.enchant) + '</span>';
    if (row.tempering > 0) badges += '<span class="af-pill af-pill-temper">T+' + esc(row.tempering) + '</span>';
    return '<span class="af-mkt-item-name af-q-' + q + '">' + badges + '<span>' + esc(row.name || ('Item #' + row.itemId)) + '</span></span>';
  }
  function formatAttrs(attrs) {
    if (!attrs || typeof attrs !== 'object') return '';
    var skip = { Enchantment: true, Tempering: true };
    var parts = [];
    for (var k in attrs) {
      if (!Object.prototype.hasOwnProperty.call(attrs, k) || skip[k]) continue;
      if (attrs[k]) parts.push(k + ': ' + attrs[k]);
      if (parts.length >= 3) break;
    }
    return parts.join(' · ');
  }

  function setStatus(online, text) {
    var pill = byId('af-market-pill');
    var label = byId('af-market-pill-text');
    if (pill) pill.className = 'af-mkt-eyebrow' + (online ? '' : ' is-offline');
    if (label) label.textContent = text;
  }

  function renderListings(data) {
    var body = byId('af-listings-body');
    if (!body) return;
    if (!data.configured) {
      body.innerHTML = '<tr><td colspan="7" class="af-mkt-empty"><span class="af-mkt-empty-ico" aria-hidden="true">⚖</span><strong>Live Exchange Initializing</strong><span>The cross-repack market database is being connected. Check back in a moment.</span></td></tr>';
      return;
    }
    var list = data.listings || [];
    if (!list.length) {
      var emptyMsg = currentSide === 'B'
        ? 'No active Online buy orders match your filters right now.'
        : 'No active Online listings match your filters right now. Turn on Cross-Repack Online Market in Aetherfall Hub and list an item to be the first on the board.';
      body.innerHTML = '<tr><td colspan="7" class="af-mkt-empty"><span class="af-mkt-empty-ico" aria-hidden="true">⚖</span><strong>The Board Is Quiet</strong><span>' + esc(emptyMsg) + '</span></td></tr>';
      return;
    }
    var html = '';
    for (var i = 0; i < list.length; i++) {
      var r = list[i];
      var q = esc(r.quality || 'COMMON');
      var attrs = formatAttrs(r.attributes);
      html += '<tr>'
        + '<td><div class="af-mkt-row-item"><span class="af-mkt-grade-bar g-' + q + '" aria-hidden="true"></span><div>'
        + itemTitleHtml(r)
        + '<span class="af-mkt-item-sub">Lv. ' + esc(r.level || 1) + ' · ID ' + esc(r.itemId) + '</span>'
        + (attrs ? '<span class="af-mkt-item-attrs">' + esc(attrs) + '</span>' : '')
        + '</div></div></td>'
        + '<td><span class="af-pill ' + (r.side === 'B' ? 'af-pill-buy' : 'af-pill-sell') + '">' + (r.side === 'B' ? 'Buy Order' : 'Online Sale') + '</span></td>'
        + '<td>' + esc(r.category || 'Other') + '</td>'
        + '<td class="num">' + esc(money(r.remaining)) + (r.quantity > r.remaining ? ' <small style="color:#8ea4b8">/ ' + esc(money(r.quantity)) + '</small>' : '') + '</td>'
        + '<td class="num"><span class="af-mkt-price">' + esc(money(r.price)) + '<small>Kinah</small></span></td>'
        + '<td><span class="af-mkt-realm">' + esc(r.realm || 'Atreia Realm') + '</span></td>'
        + '<td class="num" style="color:#95abc0">' + esc(timeAgo(r.createdAt)) + '</td>'
        + '</tr>';
    }
    body.innerHTML = html;
  }

  function renderTrades(data) {
    var body = byId('af-trades-body');
    if (!body) return;
    var list = data.recentTrades || [];
    if (!list.length) {
      body.innerHTML = '<tr><td colspan="6" class="af-mkt-empty"><strong>No Completed Trades Yet</strong><span>Completed cross-repack purchases and sales will appear here in real time.</span></td></tr>';
      return;
    }
    var html = '';
    for (var i = 0; i < list.length; i++) {
      var t = list[i];
      var q = esc(t.quality || 'COMMON');
      html += '<tr>'
        + '<td><div class="af-mkt-row-item"><span class="af-mkt-grade-bar g-' + q + '" aria-hidden="true"></span><div>'
        + itemTitleHtml(t)
        + '</div></div></td>'
        + '<td class="num">' + esc(money(t.quantity)) + '</td>'
        + '<td class="num"><span class="af-mkt-price">' + esc(money(t.unitPrice)) + '<small>Kinah</small></span></td>'
        + '<td class="num"><span class="af-mkt-price">' + esc(money(t.grossKinah)) + '<small>Total</small></span></td>'
        + '<td><span class="af-mkt-realm">' + esc(t.sellerRealm) + '</span> <span style="color:#d6b878;margin:0 4px">→</span> <span class="af-mkt-realm">' + esc(t.buyerRealm) + '</span></td>'
        + '<td class="num" style="color:#95abc0">' + esc(timeAgo(t.tradedAt)) + '</td>'
        + '</tr>';
    }
    body.innerHTML = html;
  }

  function loadMarket() {
    var params = new URLSearchParams();
    var q = (byId('af-q') && byId('af-q').value || '').trim();
    if (q) params.set('q', q);
    params.set('category', byId('af-category') ? byId('af-category').value : 'All');
    params.set('quality', byId('af-quality') ? byId('af-quality').value : 'ALL');
    params.set('side', currentSide);
    params.set('sort', byId('af-sort') ? byId('af-sort').value : 'newest');
    params.set('page', String(page));

    fetch('/api/market/public?' + params.toString(), { headers: { Accept: 'application/json' } })
      .then(function (resp) { return resp.json(); })
      .then(function (data) {
        if (!data || !data.ok) {
          setStatus(false, 'Live Exchange Temporarily Unavailable');
          if (byId('af-updated')) byId('af-updated').textContent = (data && data.error) ? data.error : 'Could not load live listings.';
          return;
        }
        setStatus(data.configured !== false, data.configured === false ? 'Live Exchange Initializing' : 'Live Cross-Repack Exchange');
        var st = data.stats || {};
        byId('af-stat-listings').textContent = money(st.activeListings || 0);
        byId('af-stat-buys').textContent = money(st.buyOrders || 0);
        byId('af-stat-realms').textContent = money(st.activeRealms || 0);
        byId('af-stat-trades').textContent = money(st.trades24h || 0);

        page = data.page || 1;
        totalPages = data.pages || 1;
        if (byId('af-results-count')) {
          byId('af-results-count').textContent = money(data.total || 0) + (data.total === 1 ? ' matching order' : ' matching orders');
        }
        byId('af-page-label').textContent = 'Page ' + page + ' of ' + totalPages;
        byId('af-prev').disabled = page <= 1;
        byId('af-next').disabled = page >= totalPages;
        byId('af-updated').textContent = 'Synced ' + new Date(data.serverTime || Date.now()).toLocaleTimeString();

        renderListings(data);
        renderTrades(data);
      })
      .catch(function () {
        setStatus(false, 'Live Exchange Unavailable');
        if (byId('af-updated')) byId('af-updated').textContent = 'Connection error — retrying automatically.';
      });
  }

  function resetAndLoad() { page = 1; loadMarket(); }

  document.addEventListener('DOMContentLoaded', function () {
    var form = byId('af-market-filters');
    if (form) form.addEventListener('submit', function (e) { e.preventDefault(); resetAndLoad(); });
    var q = byId('af-q');
    if (q) q.addEventListener('input', function () { clearTimeout(searchTimer); searchTimer = setTimeout(resetAndLoad, 260); });
    ['af-category', 'af-quality', 'af-sort'].forEach(function (id) {
      var el = byId(id);
      if (el) el.addEventListener('change', resetAndLoad);
    });
    var tabs = document.querySelectorAll('#af-side-tabs [data-side]');
    tabs.forEach(function (btn) {
      btn.addEventListener('click', function () {
        currentSide = btn.getAttribute('data-side') || 'S';
        tabs.forEach(function (b) {
          var active = b === btn;
          b.classList.toggle('is-active', active);
          b.setAttribute('aria-selected', String(active));
        });
        resetAndLoad();
      });
    });
    if (byId('af-refresh')) byId('af-refresh').addEventListener('click', loadMarket);
    if (byId('af-prev')) byId('af-prev').addEventListener('click', function () { if (page > 1) { page--; loadMarket(); } });
    if (byId('af-next')) byId('af-next').addEventListener('click', function () { if (page < totalPages) { page++; loadMarket(); } });

    loadMarket();
    setInterval(function () {
      if (!document.hidden) loadMarket();
    }, 20000);
  });
}());
