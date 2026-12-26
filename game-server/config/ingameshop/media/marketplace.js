/* Aion 4.8 browser: ES5, native item windows and asynchronous shop navigation. */
(function () {
  'use strict';
  var request = null, serial = 0, writing = false, timer = null;
  var tr = window.AetherfallWeb.text, fmt = window.AetherfallWeb.format;
  function message(text, error) {
    var main = document.querySelector('.main-content');
    if (!main) return;
    var node = main.querySelector('.shop-status');
    if (!node) { node = document.createElement('div'); main.insertBefore(node, main.firstChild); }
    node.className = 'shop-status' + (error ? ' is-error' : '');
    node.setAttribute('role', 'status'); node.textContent = tr(text);
  }
  function busy(value) {
    var shell = document.querySelector('.shell');
    if (shell) { shell.setAttribute('aria-busy', value ? 'true' : 'false'); shell.className = 'shell' + (value ? ' is-loading' : ''); }
  }
  window.shopPreview = function (button, itemId) {
    var aion = window.AionObject;
    if (!aion || !aion.ItemPreview) { message('Item Preview is available in Aion.', true); return false; }
    try { aion.ItemPreview(+itemId); } catch (error) { message('Item Preview could not open.', true); }
    return false;
  };
  window.shopConfirm = function (form) {
    if (writing) return false;
    if (!validQuantity(form)) return false;
    var button = form.querySelector('button[type="submit"]');
    if (!button || button.disabled) return false;
    button.disabled = true; button.textContent = tr('Purchasing...');
    return true;
  };
  function money(value) { return String(value).replace(/\B(?=(\d{3})+(?!\d))/g, ','); }
  function validQuantity(form) {
    var box = form.querySelector('.shop-quantity');
    if (!box) return true;
    var max = +box.getAttribute('data-max'), input = box.querySelector('[name="quantity"]');
    if (window.AionQuantity.value(input, max)) return true;
    message(fmt('Quantity must be between 1 and {max}.', {max: money(max)}), true); input.focus(); return false;
  }
  function initQuantity() {
    var box = document.querySelector('.shop-quantity'); if (!box) return;
    var input = box.querySelector('[name="quantity"]'), max = +box.getAttribute('data-max');
    if (+box.getAttribute('data-count') > 1) box.querySelector('label').textContent = fmt('Packs · maximum {max}', {max: money(max)});
    window.AionQuantity.bindMax(input, box.querySelector('#max-quantity'), max);
    input.oninput = function () {
      var value = window.AionQuantity.value(input, max), price = +box.getAttribute('data-price'), count = +box.getAttribute('data-count');
      box.querySelector('.quantity-summary').textContent = value ? (count > 1
        ? fmt('{total} items total ({packs} packs of {count})', {total: money(value * count), packs: money(value), count: money(count)})
        : fmt('{total} items total', {total: money(value * count)})) : fmt('Enter 1–{max}.', {max: money(max)});
      var total = document.getElementById('review-price'), after = document.getElementById('review-balance-after');
      if (total) total.textContent = value ? fmt('{amount} Kinah', {amount: money(value * price)}) : '—';
      if (after) after.textContent = value ? fmt('{amount} Kinah', {amount: money(+box.getAttribute('data-balance') - value * price)}) : '—';
      var confirm = box.parentNode && box.parentNode.querySelector('button[type="submit"]');
      if (confirm) {
        confirm.textContent = value ? fmt('Confirm & pay {amount} Kinah →', {amount: money(value * price)}) : tr('Enter a valid quantity');
        confirm.disabled = !value;
      }
    };
    input.oninput();
  }
  window.shopAction = function (form) {
    if (writing) return false;
    var button = form.querySelector('button');
    if (!button || button.disabled) return false;
    button.disabled = true; form.className += ' submitting'; return true;
  };
  function encode(form) {
    var fields = form.elements, parts = [], i, f;
    for (i = 0; i < fields.length; i++) {
      f = fields[i];
      if (!f.name || f.disabled || ((f.type === 'checkbox' || f.type === 'radio') && !f.checked)) continue;
      parts.push(encodeURIComponent(f.name) + '=' + encodeURIComponent(f.value));
    }
    return parts.join('&');
  }
  function releaseSubmitting() {
    var forms = document.querySelectorAll('form.submitting'), i, j, buttons;
    for (i = 0; i < forms.length; i++) {
      forms[i].className = forms[i].className.replace(/\s*\bsubmitting\b/g, '');
      buttons = forms[i].querySelectorAll('button:disabled');
      for (j = 0; j < buttons.length; j++) buttons[j].disabled = false;
    }
  }
  function load(url, method, data, keepScroll, updateHistory) {
    if (writing) return false;
    ++serial;
    if (request) request.abort();
    if (timer) clearTimeout(timer);
    var current = serial, xhr = new XMLHttpRequest(), main = document.querySelector('.main-content');
    var scroll = keepScroll && main ? main.scrollTop : 0;
    request = xhr; writing = method === 'POST'; busy(true);
    function finish() { clearTimeout(timer); request = null; writing = false; busy(false); releaseSubmitting(); }
    function failure(text) {
      if (current !== serial) return;
      var wasWriting = writing;
      finish();
      message(text || (wasWriting ? 'Confirmation unavailable. Check Kinah and Purchase history before another purchase.' : 'Cash Shop could not load. Select a category to try again.'), true);
    }
    var targetUrl = url.split('#')[0];
    targetUrl += (targetUrl.indexOf('?') >= 0 ? '&' : '?') + 'af_fetch=1';
    xhr.open(method, targetUrl, true);
    if (method === 'POST') xhr.setRequestHeader('Content-Type', 'application/x-www-form-urlencoded; charset=UTF-8');
    xhr.onreadystatechange = function () {
      if (xhr.readyState !== 4 || current !== serial) return;
      if (!xhr.status || xhr.status >= 500) { failure(); return; }
      var raw = String(xhr.responseText || ''), trimmed = raw.replace(/^\s+/, '');
      if (trimmed.charAt(0) === '{') {
        try {
          var payload = JSON.parse(trimmed);
          failure(payload && payload.error ? payload.error : null);
        } catch (ignore) { failure(); }
        return;
      }
      var markup = document.createElement('div'), html = raw;
      var start = html.indexOf('<body>'), end = html.lastIndexOf('</body>');
      markup.innerHTML = start >= 0 && end > start ? html.substring(start + 6, end) : html;
      window.AetherfallWeb.shell(markup);
      var nextMain = markup.querySelector('.main-content');
      if (!nextMain) {
        var statusNode = markup.querySelector('.shop-status');
        failure(statusNode && statusNode.textContent ? statusNode.textContent : null);
        return;
      }
      if (xhr.status >= 400) {
        var errNode = nextMain.querySelector('.shop-status');
        failure(errNode && errNode.textContent ? errNode.textContent : null);
        return;
      }
      var selectors = ['.main-content', '.side-nav', '.sidebar-top', '.shop-tabs'], i, from, to;
      for (i = 0; i < selectors.length; i++) {
        from = markup.querySelector(selectors[i]); to = document.querySelector(selectors[i]);
        // Move the already parsed response subtree. Comparing server-computed
        // hashes skips innerHTML serialization of untouched panes in old WebKit.
        if (!from || !to) continue;
        var fromHash = from.getAttribute('data-af-hash'), toHash = to.getAttribute('data-af-hash');
        if (fromHash && toHash ? fromHash !== toHash : from.innerHTML !== to.innerHTML) to.parentNode.replaceChild(from, to);
      }
      main = document.querySelector('.main-content'); main.scrollTop = scroll;
      initQuantity();
      var fragment = url.split('#')[1], target = fragment ? document.getElementById(fragment) : null;
      if (target && fragment !== 'shop-content' && !keepScroll) main.scrollTop = target.offsetTop;
      finish();
      if (updateHistory && window.history && history.pushState) history.pushState(null, '', url);
    };
    xhr.onerror = failure;
    timer = setTimeout(function () { if (current === serial) { xhr.onreadystatechange = null; xhr.abort(); failure(); } }, 20000);
    xhr.send(data || null);
    return false;
  }
  document.addEventListener('click', function (event) {
    var link = event.target;
    while (link && link.tagName !== 'A') link = link.parentNode;
    if (!link || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey || event.button > 0) return;
    if (link.className.indexOf('native-item-icon') >= 0) { event.preventDefault(); return; }
    if (link.pathname !== '/shop' || link.host !== location.host) return;
    event.preventDefault(); load(link.href, 'GET', null, false, true);
  }, false);
  document.addEventListener('submit', function (event) {
    var form = event.target;
    if (!form || form.tagName !== 'FORM' || event.defaultPrevented) return;
    event.preventDefault();
    if (!validQuantity(form)) return;
    var data = encode(form), method = form.method.toUpperCase();
    if (method === 'GET') load('/shop?' + data + '#shop-content', 'GET', null, false, true);
    // The hidden input named "action" shadows form.action in old WebKit.
    // Read the attribute so favorite/purchase submissions use a URL.
    else load(form.getAttribute('action') || location.href, 'POST', data, !form.querySelector('[name="review"]') && !form.querySelector('.purchase-button'), false);
  }, false);
  // Changing a filter applies it directly; Enter still submits the search.
  document.addEventListener('change', function (event) {
    var field = event.target;
    if (field.tagName === 'SELECT' && field.form && (' ' + field.form.className + ' ').indexOf(' finder ') >= 0)
      load('/shop?' + encode(field.form) + '#shop-content', 'GET', null, false, true);
  }, false);
  document.addEventListener('keydown', function (event) {
    var target = event.target || document.activeElement, code = event.which || event.keyCode;
    if (event.ctrlKey || event.metaKey || event.altKey) return;
    if (target && (target.tagName === 'INPUT' || target.tagName === 'SELECT' || target.tagName === 'TEXTAREA')) return;
    if (code === 191 && !event.shiftKey) {
      var search = document.querySelector('form.finder input[name="q"]');
      if (search) { event.preventDefault(); search.focus(); search.select(); }
    } else if (code === 27 && !writing) {
      var back = document.querySelector('.review-page a.quiet-link') || document.querySelector('.breadcrumb a');
      if (back && back.pathname === '/shop' && back.host === location.host) {
        event.preventDefault();
        load(back.href, 'GET', null, false, true);
      }
    }
  }, false);
  window.addEventListener('popstate', function () { load(location.href, 'GET', null, false, false); }, false);
  initQuantity();
}());
