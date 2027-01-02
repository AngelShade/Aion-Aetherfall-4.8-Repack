(function () {

  'use strict';

  var tr = window.AetherfallWeb.text, fmt = window.AetherfallWeb.format;

  function companionNotice(text, action) {
    if (!text) return text;
    var m;
    if (action === 'companiontransfer') {
      m = /^Moved (.+) x(\d+) from (\S+) to (\S+)\.$/.exec(text);
      if (m) return fmt('Moved {item} x{count} from {source} to {target}.', {item:m[1], count:m[2], source:m[3], target:m[4]});
    }
    if (action === 'collectionstipend') {
      m = /^Paid (\d+) Kinah to (\S+) from today's collection stipend\.$/.exec(text);
      if (m) return fmt("Paid {amount} Kinah to {name} from today's collection stipend.", {amount:m[1], name:m[2]});
    }
    if (action === 'transfer') {
      m = /^(Gave|Took) (.+) (?:to|from) (\S+)\.$/.exec(text);
      if (m) return fmt(m[1] === 'Gave' ? 'Gave {item} to {name}.' : 'Took {item} from {name}.', {item:m[2], name:m[3]});
    }
    if (action === 'sendalt') {
      m = /^Sent by express mail to (\S+)'s mailbox\.$/.exec(text);
      if (m) return fmt("Sent by express mail to {name}'s mailbox.", {name:m[1]});
    }
    if (action === 'saveparty' || action === 'editparty') {
      m = /^Saved party(?: preset)? (.+) \((\d+) companions\)\.$/.exec(text);
      if (m) return fmt('Saved party preset {name} ({count} companions).', {name:m[1], count:m[2]});
      m = /^Saved party (.+) updated \((\d+) companions\)\.$/.exec(text);
      if (m) return fmt('Saved party {name} updated ({count} companions).', {name:m[1], count:m[2]});
    }
    if (action === 'loadparty') {
      m = /^Party preset (.+) summoned\. (\d+) companions are online; owned-alt builds were kept\.$/.exec(text);
      if (m) return fmt('Party preset {name} summoned. {count} companions are online; owned-alt builds were kept.', {name:m[1], count:m[2]});
    }
    if (action === 'passaction') {
      m = /^Claimed (\d+) (?:reward|rewards) for (\S+)\. Collect them through the companion's Mail tab at a mailbox\.$/.exec(text);
      if (m) return fmt("Claimed {count} rewards for {name}. Collect them through the companion's Mail tab at a mailbox.", {count:m[1], name:m[2]});
    }
    if (action === 'useitem') {
      m = /^(\S+) used (.+)\.$/.exec(text);
      if (m) return fmt('{name} used {item}.', {name:m[1], item:m[2]});
    }
    return tr(text);
  }

  var state = null, busy = false, selectedDetails = {}, session = '', requestSerial = 0, spacingDrafts = {};

  var currentView = 'party', selectedBot = null, botTab = 'overview', rosterPage = 0, pageSize = 6, inspecting = false, careDrafts = {}, removalConfirmation = null, subTabs = {}, fieldDrafts = {}, teamDraft = {}, teamConfirmation = null;
  var cardFaces = {}, cardMore = {}, cardTurns = {}, cardScroll = {};
  var stateRevision = 0, receivedAt = 0, renderedViews = {}, partyRevision = -1;
  var mountedDetail = null, detailCache = {}, detailHistory = [], rosterView = 'characters';

  var itemSelections = {}, helpAbandon = '', inventoryFilters = {}, detailLoadKey = '';
  var pendingPresetEdit = null, pendingRename = null, pendingTransferPick = null;

  var parts = location.search.substring(1).split('&');

  for (var p = 0; p < parts.length; p++) {

    var pair = parts[p].split('=');

    if (pair[0] === 'help_requests') currentView = 'quests';
    if (pair[0] === 'session_id') { try { session = decodeURIComponent((pair[1] || '').replace(/\+/g, ' ')); } catch (ignore) {} }

  }

  function byId(id) { return document.getElementById(id); }

  function botText(text) {
    if (typeof text !== 'string' || !text) return text;
    var direct = tr(text), m;
    if (direct !== text || tr('Party') === 'Party') return direct;
    m = /^(.+): (On|Off)$/.exec(text); if (m) return fmt('{label}: {state}', {label: tr(m[1]), state: tr(m[2])});
    m = /^Level (\d+) ([^·]+)$/.exec(text); if (m) return fmt('Level {level} {cls}', {level: m[1], cls: tr(m[2].replace(/\s+$/, ''))});
    m = /^Level (\d+) ([^·]+) \u00b7 Gear rarity (.+)$/.exec(text); if (m) return fmt('Level {level} {cls} \u00b7 Gear rarity {rarity}', {level: m[1], cls: tr(m[2]), rarity: tr(m[3])});
    m = /^Level (\d+) ([^·]+) \u00b7 (.+)$/.exec(text); if (m) return fmt('Level {level} {cls} \u00b7 {origin}', {level: m[1], cls: tr(m[2]), origin: tr(m[3])});
    m = /^Lv\. (\d+) ([^·]+) \u00b7 (.+)$/.exec(text); if (m) return fmt('Lv. {level} {cls} \u00b7 {role}', {level: m[1], cls: tr(m[2]), role: tr(m[3])});
    m = /^Lv\. (\d+) ([^·]+)$/.exec(text); if (m) return fmt('Lv. {level} {cls}', {level: m[1], cls: tr(m[2].replace(/\s+$/, ''))});
    m = /^(.+) \u00b7 (\d+) equipped$/.exec(text); if (m) return fmt('{role} \u00b7 {count} equipped', {role: tr(m[1]), count: m[2]});
    m = /^(\d+) \/ (\d+) items$/.exec(text); if (m) return fmt('{carried} / {limit} items', {carried: m[1], limit: m[2]});
    m = /^(\d+) items$/.exec(text); if (m) return fmt('{count} items', {count: m[1]});
    m = /^(\d+) \/ (\d+) Kinah$/.exec(text); if (m) return fmt('{spent} / {budget} Kinah', {spent: m[1], budget: m[2]});
    m = /^(\d+) Kinah$/.exec(text); if (m) return fmt('{amount} Kinah', {amount: m[1]});
    m = /^Gear rarity: (.+) \(permanent\) \u00b7 Combat rank: (.+)$/.exec(text); if (m) return fmt('Gear rarity: {rarity} (permanent) \u00b7 Combat rank: {rank}', {rarity: tr(m[1]), rank: botText(m[2])});
    m = /^(.+) \((\d+) \/ (\d+) Learning XP\)$/.exec(text); if (m) return fmt('{rank} ({learning} / {needed} Learning XP)', {rank: tr(m[1]), learning: m[2], needed: m[3]});
    m = /^(.+) \(fully trained\)$/.exec(text); if (m) return fmt('{rank} (fully trained)', {rank: tr(m[1])});
    m = /^(\d+)% mistake chance \u00b7 (\d+) this session$/.exec(text); if (m) return fmt('{chance}% mistake chance \u00b7 {count} this session', {chance: m[1], count: m[2]});
    m = /^Gear rarity (.+)$/.exec(text); if (m) return fmt('Gear rarity {rarity}', {rarity: tr(m[1])});
    m = /^Combat rank (.+)$/.exec(text); if (m) return fmt('Combat rank {rank}', {rank: tr(m[1])});
    m = /^: permanent, equips up to (.+) gear\.$/.exec(text); if (m) return fmt(': permanent, equips up to {gear} gear.', {gear: tr(m[1])});
    m = /^: (\d+)% mistakes, (\d+) \/ (\d+) Learning XP\.$/.exec(text); if (m) return fmt(': {chance}% mistakes, {learning} / {needed} Learning XP.', {chance: m[1], learning: m[2], needed: m[3]});
    m = /^: (\d+)% mistakes, fully trained\.$/.exec(text); if (m) return fmt(': {chance}% mistakes, fully trained.', {chance: m[1]});
    m = /^Save (.+)$/.exec(text); if (m) return fmt('Save {origin}', {origin: tr(m[1])});
    m = /^Saved (.+)$/.exec(text); if (m) return fmt('Saved {origin}', {origin: tr(m[1])});
    m = /^Build: (.+)$/.exec(text); if (m) return fmt('Build: {build}', {build: tr(m[1])});
    m = /^(Health|Mana|XP) (\d+)%$/.exec(text); if (m) return fmt(m[1] + ' {value}%', {value: m[2]});
    m = /^Health (\d+)% \u00b7 Mana (\d+)%$/.exec(text); if (m) return fmt('Health {hp}% \u00b7 Mana {mp}%', {hp: m[1], mp: m[2]});
    m = /^Inventory \((\d+) \/ (\d+)\)$/.exec(text); if (m) return fmt('Inventory ({count} / {limit})', {count: m[1], limit: m[2]});
    m = /^Inventory \((\d+)\)$/.exec(text); if (m) return fmt('Inventory ({count})', {count: m[1]});
    m = /^Private warehouse \((\d+) \/ (\d+)\)$/.exec(text); if (m) return fmt('Private warehouse ({count} / {limit})', {count: m[1], limit: m[2]});
    m = /^Legion storage: (.+) \((\d+) \/ (\d+)\)$/.exec(text); if (m) return fmt('Legion storage: {name} ({count} / {limit})', {name: tr(m[1]), count: m[2], limit: m[3]});
    m = /^Mailbox \((\d+)\)$/.exec(text); if (m) return fmt('Mailbox ({count})', {count: m[1]});
    m = /^Send to (.+)$/.exec(text); if (m) return fmt('Send to {owner}', {owner: m[1]});
    m = /^Request mail to (.+)$/.exec(text); if (m) return fmt('Request mail to {owner}', {owner: m[1]});
    m = /^Quest journal \((\d+)\)$/.exec(text); if (m) return fmt('Quest journal ({count})', {count: m[1]});
    m = /^Quest (\d+) \u00b7 (.+)$/.exec(text); if (m) return fmt('Quest {id} \u00b7 {status}', {id: m[1], status: tr(m[2])});
    m = /^(.+) \u00b7 Catch-up request$/.exec(text); if (m) return fmt('{name} \u00b7 Catch-up request', {name: m[1]});
    m = /^Still needed: (.+)$/.exec(text); if (m) return fmt('Still needed: {list}', {list: m[1]});
    m = /^ Page (\d+) \/ (\d+) $/.exec(text); if (m) return ' ' + fmt('Page {page} / {total}', {page: m[1], total: m[2]}) + ' ';
    m = /^(.+)\u2019s bag$/.exec(text); if (m) return fmt('{name}\u2019s bag', {name: m[1]});
    m = /^(.+)\u2019s transferable items$/.exec(text); if (m) return fmt('{name}\u2019s transferable items', {name: m[1]});
    m = /^Kinah \(you have (\d+)\)$/.exec(text); if (m) return fmt('Kinah (you have {amount})', {amount: m[1]});
    m = /^Mail items to (.+)$/.exec(text); if (m) return fmt('Mail items to {name}', {name: m[1]});
    m = /^Bought today: (\d+) Kinah\. Also keeps at least 25% of its current balance\.$/.exec(text); if (m) return fmt('Bought today: {amount} Kinah. Also keeps at least 25% of its current balance.', {amount: m[1]});
    m = /^Current generated level ceiling: (\d+)\. Uses normal class, mastery, faction and equipment rules\. Shop purchases share the Care reserve and daily budget; Kinah bids are always passed\. Generated items are protected from automatic extraction\.$/.exec(text); if (m) return fmt('Current generated level ceiling: {level}. Uses normal class, mastery, faction and equipment rules. Shop purchases share the Care reserve and daily budget; Kinah bids are always passed. Generated items are protected from automatic extraction.', {level: m[1]});
    m = /^Play through (.+) \u00b7 level 1$/.exec(text); if (m) return fmt('Play through {starter} \u00b7 level 1', {starter: tr(m[1])});
    m = /^Skip (.+) \u00b7 level (\d+)$/.exec(text); if (m) return fmt('Skip {starter} \u00b7 level {level}', {starter: tr(m[1]), level: m[2]});
    m = /^All (\d+)$/.exec(text); if (m) return fmt('All {count}', {count: m[1]});
    m = /^Ready to turn in (\d+)$/.exec(text); if (m) return fmt('Ready to turn in {count}', {count: m[1]});
    m = /^Claim (\d+) available rewards$/.exec(text); if (m) return fmt('Claim {count} available rewards', {count: m[1]});
    m = /^Claim (\d+) Kinah$/.exec(text); if (m) return fmt('Claim {amount} Kinah', {amount: m[1]});
    m = /^Confirm permanent recycling of (.+)$/.exec(text); if (m) return fmt('Confirm permanent recycling of {name}', {name: m[1]});
    m = /^(.+) can gain (\d+) more Learning XP\.$/.exec(text); if (m) return fmt('{name} can gain {needed} more Learning XP.', {name: m[1], needed: m[2]});
    m = /^Group (\d+)$/.exec(text); if (m) return fmt('Group {number}', {number: m[1]});
    m = /^(Party|Alliance|Solo) management$/.exec(text); if (m) return fmt('{kind} management', {kind: tr(m[1])});
    m = /^(\d+) \/ (\d+) native members\. (.+)$/.exec(text); if (m) return fmt('{count} / {capacity} native members. {note}', {count: m[1], capacity: m[2], note: tr(m[3])});
    m = /^Leave (.+)\u2026$/.exec(text); if (m) return fmt('Leave {kind}\u2026', {kind: tr(m[1].charAt(0).toUpperCase() + m[1].slice(1))});
    m = /^Remove (.+) from this team\?$/.exec(text); if (m) return fmt('Remove {name} from this team?', {name: m[1]});
    m = /^Remove (.+) from your roster and saved parties\? They will be dismissed; archived progress is kept\.$/.exec(text); if (m) return fmt('Remove {name} from your roster and saved parties? They will be dismissed; archived progress is kept.', {name: m[1]});
    m = /^(\d+) \/ (\d+) saved parties$/.exec(text); if (m) return fmt('{count} / {limit} saved parties', {count: m[1], limit: m[2]});
    m = /^(Hide|Show) (\d+) automatic slots$/.exec(text); if (m) return fmt(m[1] + ' {count} automatic slots', {count: m[2]});
    m = /^(.+) \u00b7 Item level (\d+)$/.exec(text); if (m) return fmt('{quality} \u00b7 Item level {level}', {quality: tr(m[1]), level: m[2]});
    m = /^Enchant \+(\d+) \u00b7 Tempering \+(\d+)$/.exec(text); if (m) return fmt('Enchant +{enchant} \u00b7 Tempering +{tempering}', {enchant: m[1], tempering: m[2]});
    m = /^Fused with (.+)$/.exec(text); if (m) return fmt('Fused with {name}', {name: m[1]});
    m = /^Godstone: (.+)$/.exec(text); if (m) return fmt('Godstone: {name}', {name: m[1]});
    m = /^COMPANION \/ (.+)$/.exec(text); if (m) return fmt('COMPANION / {role}', {role: m[1]});
    m = /^Give a whole tradeable stack or Kinah to (.+) outside combat\. Ticket recruits keep what you give them\.$/.exec(text); if (m) return fmt('Give a whole tradeable stack or Kinah to {name} outside combat. Ticket recruits keep what you give them.', {name: m[1]});
    m = /^Move a whole tradeable stack or Kinah between you and (.+), anywhere outside combat\. Equipped, soul-bound and quest items stay where they are\.$/.exec(text); if (m) return fmt('Move a whole tradeable stack or Kinah between you and {name}, anywhere outside combat. Equipped, soul-bound and quest items stay where they are.', {name: m[1]});
    return direct;
  }

  function catchUpCount(count) { return fmt(count === 1 ? '{count} catch-up request' : '{count} catch-up requests', {count: count}); }
  function node(tag, text, className) { var el = document.createElement(tag); if (text != null) el.textContent = typeof text === 'string' ? botText(text) : text; if (className) el.className = className; return el; }
  function rawNode(tag, text, className) { var el = document.createElement(tag); if (text != null) el.textContent = String(text); if (className) el.className = className; return el; }
  function formatNumber(n) { var s = String(Math.max(0, Math.floor(Number(n) || 0))); return s.replace(/\B(?=(\d{3})+(?!\d))/g, ','); }
  function queueDetailLoad(key) {
    if (detailLoadKey === key) return;
    detailLoadKey = key;
    window.setTimeout(function () { if (!busy && state && detailLoadKey === key) request(null); }, 0);
  }

  function label(value) {
    return tr(value === 'RIDER' ? 'Aethertech' : String(value || '').toLowerCase().replace(/_/g, ' ').replace(/\b[a-z]/g, function (c) { return c.toUpperCase(); }));
  }

  function ticketRecruit(growth) { return !!growth && growth.origin === 'GACHA'; }

  function originLabel(temporary, world, growth) { return tr(world ? 'World Bot' : ticketRecruit(growth) ? 'Ticket Recruit' : temporary ? 'Temporary Bot' : 'Account Alt'); }

  function rarityClass(growth) { return growth ? ' rarity-' + growth.rarity.toLowerCase() : ''; }

  function rankLine(growth) { return label(growth.rank) + (growth.needed ? ' (' + growth.learning + ' / ' + growth.needed + ' Learning XP)' : ' (fully trained)'); }

  function mistakeLine(bot) { return bot.growth.mistakeChance + '% mistake chance \u00b7 ' + (bot.mistakes || 0) + ' this session'; }

  function originBadge(parent, temporary, world, growth) { parent.appendChild(node('span', originLabel(temporary, world, growth), 'companion-origin' + (world ? ' world' : temporary ? ' temporary' : ' alt'))); }

  function clear(el) { while (el.firstChild) el.removeChild(el.firstChild); }

  function notice(text, error) { byId('notice').textContent = tr(text); byId('notice').className = error ? 'error' : ''; document.querySelector('footer').className = error ? 'error' : ''; }
  // Class medallion: class initials in a ring coloured by combat role (no role: a plain ring for human members).
  // Client UI art served in memory by the native icon bridge (native-icon-bridge/prepare_ui_art.py); nothing is extracted.
  var ART = '/market/companions/media/art/';
  // The class's own emblem from the client in a ring coloured by combat role; initials if the image is missing.
  function crest(playerClass, role) {
    var words = label(playerClass).split(' '), letters = words.length > 1 ? words[0].charAt(0) + words[1].charAt(0) : words[0].substring(0, 2);
    var ring = node('span', null, 'crest ' + (role ? 'role-' + String(role).toLowerCase() : 'human')), emblem = node('img');
    emblem.alt = ''; emblem.src = ART + 'class-' + String(playerClass || '').toLowerCase() + '.png'; ring.title = label(playerClass);
    emblem.onerror = function () { this.parentNode.appendChild(node('span', letters || '?', 'crest-letters')); this.style.display = 'none'; };
    ring.appendChild(emblem); return ring;
  }
  // One shared illustrated setting across the window, selected companion and collection.
  function headerArt(header, character) { var art = node('img', null, 'bot-art'); art.alt = ''; art.src = '/market/companions/media/cards/castle-background.png?v=2'; art.onerror = function () { this.style.display = 'none'; }; header.appendChild(art); header.appendChild(node('div', null, 'bot-shade')); if (character) header.appendChild(cardPortrait(character.playerClass,'header-class-art',character.gender)); }

  var sectionNames = {
    behavior: [['combat',tr('Combat')],['automation',tr('Quest automation')],['spacing',tr('Spacing')],['focus',tr('Focus')]],
    equipment: [['profile',tr('Character')],['inventory',tr('Inventory')],['transfer',tr('Transfer items')],['build',tr('Stigma build')],['saved',tr('Saved gear')],['policy',tr('Equipment rules')],['warehouse',tr('Private warehouse')],['legion',tr('Legion storage')]],
    mail: [['inbox',tr('Inbox')],['send',tr('Send')]], quests: [['journal',tr('Journal')],['requests',tr('Requests')]],
    care: [['maintenance',tr('Maintenance')],['budget',tr('Spending budget')],['benefits',tr('Benefits')],['recycle',tr('Recycle')]]
  };

  function captureDrafts(scope) {
    var fields = (scope || document).querySelectorAll('[data-draft-key]');
    for (var i = 0; i < fields.length; i++) {
      var el = fields[i], owner = el.getAttribute('data-draft-owner'), key = el.getAttribute('data-draft-key');
      if (!fieldDrafts[owner]) fieldDrafts[owner] = {};
      if (String(el.value) === el.getAttribute('data-draft-base')) delete fieldDrafts[owner][key];
      else fieldDrafts[owner][key] = String(el.value);
    }
  }

  function draftField(el, bot, key) {
    el.setAttribute('data-draft-owner', bot.id); el.setAttribute('data-draft-key', key);
    el.setAttribute('data-draft-base', String(el.value));
    if (!el.id) el.id = 'draft-' + key;
    var draft = fieldDrafts[bot.id], value = draft && draft[key];
    if (value != null) {
      if (value === String(el.value)) delete draft[key];
      else if (el.tagName !== 'SELECT') el.value = value;
      else for (var i = 0; i < el.options.length; i++) if (el.options[i].value === value) { el.value = value; break; }
    }
    return el;
  }

  function captureFocus() {
    var el = document.activeElement, start = null, end = null;
    try { start = el && el.selectionStart; end = el && el.selectionEnd; } catch (ignore) {}
    return el ? { id: el.id, key: el.getAttribute('data-focus-key'), start: start, end: end } : null;
  }

  function restoreFocus(saved) {
    if (!saved) return;
    var el = saved.id && byId(saved.id), fields;
    if (!el && saved.key) {
      fields = document.querySelectorAll('[data-focus-key]');
      for (var i = 0; i < fields.length; i++) if (fields[i].getAttribute('data-focus-key') === saved.key && visible(fields[i]) && !fields[i].disabled) { el = fields[i]; break; }
    }
    if (el && !el.disabled && visible(el)) {
      el.focus(); if (el.setSelectionRange && saved.start != null) try { el.setSelectionRange(saved.start, saved.end); } catch (ignore) {}
    }
  }

  function visible(el) {
    for (var p = el; p && p.nodeType === 1; p = p.parentNode) if (p.style.display === 'none') return false;
    return !!el.getClientRects().length;
  }

  function subPanel(parent, key, title) {
    var el = node('section', null, 'control-panel'); el.id = 'bot-section-' + key;
    el.setAttribute('data-section', key); el.setAttribute('role', 'tabpanel');
    el.setAttribute('aria-labelledby', 'bot-subtab-' + key); el.appendChild(node('h3', title, 'section-toolbar'));
    parent.appendChild(el); return el;
  }

  function renderSubTabs(body, bot) {
    var names = sectionNames[botTab]; if (!names || !body.querySelector('[data-section]')) return;
    var selected = subTabs[botTab] || names[0][0], tabs = node('nav', null, 'tabs subtabs');
    tabs.id = 'bot-subtabs'; tabs.setAttribute('role', 'tablist'); tabs.setAttribute('aria-label', fmt('{section} sections', {section: label(botTab)}));
    if (!byId('bot-section-' + selected)) selected = names[0][0];
    body.insertBefore(tabs, body.firstChild);
    for (var i = 0; i < names.length; i++) (function (key, title) {
      var panel = byId('bot-section-' + key); if (!panel) return;
      var tab = localButton(tabs, title, function () { captureDrafts(); subTabs[botTab] = key; chooseSubTab(body, key); tab.focus(); if (key === 'benefits') request(null); });
      tab.id = 'bot-subtab-' + key; tab.setAttribute('role','tab'); tab.setAttribute('aria-controls',panel.id);
    }(names[i][0], names[i][1]));
    chooseSubTab(body, selected);
  }

  function chooseSubTab(body, key) {
    var panels = body.querySelectorAll('[data-section]'), tabs = body.querySelectorAll('#bot-subtabs button');
    for (var i = 0; i < panels.length; i++) {
      var panel = panels[i], match = panel.getAttribute('data-section') === key;
      if (match && body._builders && body._builders[key] && !panel.getAttribute('data-built')) {
        panel.setAttribute('data-built', '1');
        body._builders[key](panel);
        compactHelp(panel);
        skinSelects(panel);
        if (busy) setBusy();
      }
      panel.style.display = match ? 'block' : 'none';
    }
    for (var t = 0; t < tabs.length; t++) {
      var active = tabs[t].getAttribute('aria-controls') === 'bot-section-' + key;
      tabs[t].className = active ? 'selected' : ''; tabs[t].setAttribute('aria-selected',active ? 'true' : 'false'); tabs[t].tabIndex = active ? 0 : -1;
    }
    if (botTab === 'equipment' && key === 'transfer' && state && state.ownerBagLoaded === false) {
      queueDetailLoad('transfer|' + selectedBot);
    }
  }

  function compactHelp(body) {
    var hints = body.querySelectorAll('p.hint'), groups = {};
    for (var i = 0; i < hints.length; i++) if (!hints[i].getAttribute('data-compacted') && hints[i].textContent.length > 190 && hints[i].className.indexOf('availability-note') === -1) {
      var hint = hints[i], parent = hint.parentNode;
      while (parent && parent !== body && parent.className.indexOf('control-panel') === -1) parent = parent.parentNode;
      if (!parent) parent = body;
      var key = 'help-' + botTab + '-' + (parent.id || 'main'), group = groups[key];
      if (!group) {
        group = { section: node('section',null,'section-help'), toggle: node('button',tr('Details and rules'),'disclosure-toggle'), text: node('div') };
        group.toggle.type = 'button'; group.toggle.setAttribute('data-local-control','true');
        group.toggle.setAttribute('aria-expanded',selectedDetails[key] ? 'true' : 'false'); group.text.style.display = selectedDetails[key] ? 'block' : 'none';
        group.section.appendChild(group.toggle); group.section.appendChild(group.text); parent.appendChild(group.section); groups[key] = group;
        (function (button,text,id) { button.onclick = function () { selectedDetails[id] = !selectedDetails[id]; text.style.display = selectedDetails[id] ? 'block' : 'none'; button.setAttribute('aria-expanded',selectedDetails[id] ? 'true' : 'false'); }; }(group.toggle,group.text,key));
      }
      hint.setAttribute('data-compacted','1');
      group.text.appendChild(hint);
    }
  }

  function nativeItemLink(item) {
    if (!item.itemId || !/^[0-9]+$/.test(String(item.itemId))) return '';
    // The installed ItemInfo hover bridge consumes href/title, as Wardrobe does.
    return item.tooltip ? 'nc://aion.ItemInfo/ItemTooltip?' + item.tooltip : '';
  }

  function itemIcon(item, className) {
    var link = nativeItemLink(item), icon = rawNode(link ? 'a' : 'span',null,className || 'item-icon');
    if (link) { icon.href = link; icon.title = link; icon.onclick = function (event) { if (event) event.preventDefault(); return false; }; }
    if (item.itemId && /^[0-9]+$/.test(String(item.itemId))) {
      var picture = document.createElement('img'); picture.alt = ''; picture.src = '/shop/media/icons/' + encodeURIComponent(item.itemId) + '.png';
      picture.onerror = function () { this.style.display = 'none'; }; icon.appendChild(picture);
    } else icon.appendChild(rawNode('span','?', 'unknown-item'));
    return icon;
  }

  function itemHeading(parent,item) {
    var heading = rawNode('div',null,'item-title'); heading.appendChild(itemIcon(item));
    heading.appendChild(rawNode('span',item.name + ' \u00d7' + item.count)); parent.appendChild(heading);
    if (item.equipped) parent.appendChild(node('span',tr('Equipped'),'status-pill'));
    if (item.quality) parent.appendChild(node('p',label(item.quality) + ' \u00b7 Item level ' + item.itemLevel,'item-meta'));
    if (item.enchant || item.tempering) parent.appendChild(node('p','Enchant +' + (item.enchant || 0) + ' \u00b7 Tempering +' + (item.tempering || 0),'item-meta'));
    if (item.fusionItemId) parent.appendChild(node('p','Fused with ' + (item.fusionName || 'an unavailable item'),'item-meta'));
    if (item.godstoneId) parent.appendChild(node('p','Godstone: ' + (item.godstoneName || 'name unavailable'),'item-meta'));
    var bonusSets = [['bonusModifiers','Random bonuses'],['fusionModifiers','Fused bonuses']];
    for (var bs = 0; bs < bonusSets.length; bs++) {
      var mods = item[bonusSets[bs][0]] || [], lines = [];
      for (var m = 0; m < mods.length; m++) { var stat = mods[m], prefix = stat.operation === 'subtract' ? '-' : stat.operation === 'set' ? tr('Set to') + ' ' : stat.operation === 'absolute' ? tr('Absolute') + ' ' : '+';
        var statNames = {MAXHP:'Maximum HP',MAXMP:'Maximum MP',BOOST_MAGICAL_SKILL:'Magic boost',BOOST_CASTING_TIME:'Casting speed',BOOST_HATE:'Enmity boost'};
        lines.push((statNames[stat.name] ? tr(statNames[stat.name]) : label(stat.name)) + ' ' + prefix + stat.value + (stat.operation === 'rate' ? '%' : '') + (stat.conditional ? ' ' + tr('(conditional)') : ''));
      }
      if (lines.length) parent.appendChild(node('p',tr(bonusSets[bs][1]) + ': ' + lines.join(', '),'item-meta'));
      else if (item[bs === 0 ? 'bonusStatsId' : 'fusionBonusStatsId']) parent.appendChild(node('p',fmt('{label}: details unavailable', {label: tr(bonusSets[bs][1])}),'item-meta'));
    }
    var stoneSets = [['manastones','Manastones'],['fusionStones','Fused manastones']];
    for (var s = 0; s < stoneSets.length; s++) { var stones = item[stoneSets[s][0]] || []; if (stones.length) { var names = []; for (var n = 0; n < stones.length; n++) names.push(fmt('{name} (slot {slot})', {name: stones[n].name, slot: Number(stones[n].slot) + 1})); parent.appendChild(node('p',tr(stoneSets[s][1]) + ': ' + names.join(', '),'item-meta')); } }

  }

  function itemGrid(parent,bot,items,key,title,renderer) {
    var box = rawNode('section',null,'cube-panel'), grid = rawNode('div',null,'cube-grid'), details = rawNode('div',null,'cube-details');
    var choiceKey = bot.id + '|' + key, selected = itemSelections[choiceKey], exists = false, i;
    for (i = 0; i < items.length; i++) if (String(items[i].id) === String(selected)) { exists = true; break; }
    if (!exists) selected = items.length ? items[0].id : null; itemSelections[choiceKey] = selected;
    box.appendChild(node('h3',title)); grid.setAttribute('aria-label',botText(title)); grid.setAttribute('data-grid',key);
    var frag = document.createDocumentFragment(), byItemId = {}, selectedTile = null, selectedItem = null;
    for (i = 0; i < items.length; i++) {
      var item = items[i], idStr = String(item.id), isSel = idStr === String(selected);
      var tile = document.createElement('button'); tile.className = isSel ? 'cube-slot selected' : 'cube-slot';
      var link = nativeItemLink(item); if (link) tile.title = link;
      tile.type = 'button'; tile.setAttribute('data-local-control','true'); tile.setAttribute('data-item-id',idStr);
      tile.setAttribute('data-focus-key','cube|' + bot.id + '|' + key + '|' + idStr);
      tile.setAttribute('aria-label',item.name + ', ' + item.count); tile.setAttribute('aria-pressed',isSel ? 'true' : 'false');
      if (item.count > 1) tile.appendChild(rawNode('span',item.count,'stack-count'));
      var cell = document.createElement('div'); cell.className = 'cube-cell';
      cell.appendChild(itemIcon(item,'cube-icon')); cell.appendChild(tile);
      frag.appendChild(cell);
      byItemId[idStr] = {item: item, tile: tile};
      if (isSel) { selectedTile = tile; selectedItem = item; }
    }
    if (items.length) grid.appendChild(frag);
    else grid.appendChild(node('p',tr('Empty'),'empty-cube'));
    if (selectedItem) { renderer(details,bot,selectedItem); skinSelects(details); }
    grid.onclick = function (event) {
      var target = event && event.target;
      while (target && target !== grid && target.className.indexOf('cube-slot') === -1) target = target.parentNode;
      if (!target || target === grid) return;
      var entry = byItemId[target.getAttribute('data-item-id')];
      if (!entry || selectedTile === entry.tile) return;
      captureDrafts(details);
      if (selectedTile) { selectedTile.className = 'cube-slot'; selectedTile.setAttribute('aria-pressed','false'); }
      selectedTile = entry.tile; selectedTile.className = 'cube-slot selected'; selectedTile.setAttribute('aria-pressed','true');
      itemSelections[choiceKey] = entry.item.id;
      clear(details); renderer(details,bot,entry.item); skinSelects(details);
      if (busy) setBusy();
    };
    box.appendChild(grid); box.appendChild(details); parent.appendChild(box); return box;
  }

  // Character-panel layout of the native player info dialog: weapons and wings on top, armour left, accessories right.
  var DOLL = [['MAIN_HAND','rhand',0,0],['POWER_SHARD_RIGHT','battery',62,5],['WINGS','wing',134,0],['POWER_SHARD_LEFT','battery',215,5],['SUB_HAND','lhand',268,0],
    ['HELMET','helmet',0,62],['EARRINGS_LEFT','learring',0,110],['TORSO','armor',0,158],['PANTS','pants',0,206],['RING_LEFT','lring',0,254],['BOOTS','shoes',0,302],
    ['NECKLACE','amulet',268,62],['EARRINGS_RIGHT','rearring',268,110],['SHOULDER','shoulder',268,158],['GLOVES','glove',268,206],['RING_RIGHT','rring',268,254],['WAIST','belt',268,302],
    ['MAIN_OFF_HAND','switch',62,358],['PLUME','feather',138,362],['SUB_OFF_HAND','switch',206,358]];
  function renderProfile(parent,bot,items) {
    var layout = rawNode('div',null,'character-profile'), doll = rawNode('div',null,'paperdoll'), portrait = rawNode('div',null,'portrait'), details = rawNode('div',null,'doll-details');
    var choiceKey = bot.id + '|equipped', selected = itemSelections[choiceKey], chosen = null, selectedSlot = null, slotsById = {};
    portrait.appendChild(cardPortrait(bot.playerClass,'profile-class-art',bot.gender));
    portrait.appendChild(crest(bot.playerClass, bot.role)); portrait.appendChild(rawNode('strong',bot.name));
    portrait.appendChild(node('span','Level ' + bot.level + ' ' + label(bot.playerClass),'portrait-class'));
    portrait.appendChild(node('span',label(bot.role) + ' · ' + items.length + ' equipped','portrait-role')); doll.appendChild(portrait);
    for (var n = 0; n < DOLL.length; n++) {
      var slotName = DOLL[n][0], art = DOLL[n][1], x = DOLL[n][2], y = DOLL[n][3];
      var present = null, small = art === 'battery' || art === 'feather';
      for (var i = 0; i < items.length; i++) if ((items[i].equippedSlots || []).indexOf(slotName) !== -1) { present = items[i]; break; }
      var baseCls = 'doll-slot' + (small ? ' small' : '') + (present ? ' filled' : '');
      var slot = rawNode('div',null,baseCls); slot.style.left = x + 'px'; slot.style.top = y + 'px';
      slot.title = label(slotName);
      if (!present) { var empty = document.createElement('img'); empty.className = 'doll-empty'; empty.alt = ''; empty.src = ART + 'slot-' + art + '.png'; slot.appendChild(empty); doll.appendChild(slot); continue; }
      var pid = String(present.id);
      if (pid === String(selected)) { chosen = present; selectedSlot = slot; slot.className = baseCls + ' selected'; }
      slot.appendChild(itemIcon(present,'doll-icon'));
      var pick = document.createElement('button'); pick.className = 'doll-pick'; pick.type = 'button'; pick.setAttribute('data-local-control','true'); pick.setAttribute('data-item-id',pid);
      pick.setAttribute('data-focus-key','doll|' + bot.id + '|' + slotName); pick.setAttribute('aria-label',label(slotName) + ': ' + present.name);
      var plink = nativeItemLink(present); if (plink) pick.title = plink;
      slot.appendChild(pick); doll.appendChild(slot);
      if (!slotsById[pid]) slotsById[pid] = {item: present, slot: slot, baseCls: baseCls};
    }
    if (!chosen && items.length) {
      chosen = items[0]; itemSelections[choiceKey] = chosen.id;
      var firstEntry = slotsById[String(chosen.id)];
      if (firstEntry) { selectedSlot = firstEntry.slot; firstEntry.slot.className = firstEntry.baseCls + ' selected'; }
    }
    doll.onclick = function (event) {
      var target = event && event.target;
      while (target && target !== doll && target.className.indexOf('doll-pick') === -1) target = target.parentNode;
      if (!target || target === doll) return;
      var entry = slotsById[target.getAttribute('data-item-id')];
      if (!entry || selectedSlot === entry.slot) return;
      captureDrafts(details);
      if (selectedSlot) selectedSlot.className = selectedSlot.className.replace(/\s+selected\b/g, '');
      selectedSlot = entry.slot; selectedSlot.className = entry.baseCls + ' selected';
      itemSelections[choiceKey] = entry.item.id;
      clear(details); renderItem(details,bot,entry.item); skinSelects(details);
      if (busy) setBusy();
    };
    if (chosen) { renderItem(details,bot,chosen); skinSelects(details); }
    else details.appendChild(node('p',tr('Nothing equipped yet. Equip items from the Inventory section.'),'empty-state'));
    layout.appendChild(doll); layout.appendChild(details); parent.appendChild(layout);
    if (!bot.world) {
      var hasOffhand = items.some(function (item) {
        return (item.equippedSlots || []).some(function (slot) { return slot === 'MAIN_OFF_HAND' || slot === 'SUB_OFF_HAND'; });
      });
      var swapRow = rawNode('div', null, 'button-row');
      button(swapRow, tr('Switch weapon set'), { action: 'switchweapons', name: bot.name }, bot.closing || bot.dead || !hasOffhand);
      if (!hasOffhand) swapRow.appendChild(node('span', tr('Equip a secondary weapon set in the off-hand slots to swap.'), 'hint'));
      parent.appendChild(swapRow);
    }
    var other = items.filter(function (item) {
      return !(item.equippedSlots || []).some(function (slot) {
        return DOLL.some(function (position) { return position[0] === slot; });
      });
    });
    if (other.length) itemGrid(parent,bot,other,'other-equipment',tr('Other equipped items'),renderItem);
  }

  var ORDERS = [['attack',tr('Attack'),tr('Attack your selected target'),{action:'attack',name:'all'}],['follow',tr('Follow'),tr('Follow you'),{action:'order',name:'all',order:'FOLLOW'}],
    ['stay',tr('Stay'),tr('Hold position'),{action:'order',name:'all',order:'STAY'}],['guard',tr('Guard'),tr('Guard this position'),{action:'order',name:'all',order:'GUARD'}],
    ['passive',tr('Passive'),tr('Stop attacking and follow without casting'),{action:'order',name:'all',order:'PASSIVE'}],['summon',tr('Summon'),tr('Summon every companion to you (out of combat)'),{action:'summon',name:'all'}],
    ['pull',tr('Pull'),tr('The tank pulls your selected target back to the party'),{action:'pull'}],['mark-kill',tr('Kill'),tr('Mark your selected target to kill first'),{action:'mark',mark:'kill'}],
    ['mark-cc',tr('Crowd control'),tr('Mark your selected target for sleep, paralysis or fear; nobody hits it'),{action:'mark',mark:'cc'}],['mark-clear',tr('Clear marks'),tr('Remove kill and crowd-control marks'),{action:'mark',mark:'clear'}]];
  var GLYPHS = {attack:'⚔',follow:'➤',stay:'✋',guard:'⛨',passive:'☮',summon:'✧',pull:'⛓','mark-kill':'◎','mark-cc':'☾','mark-clear':'✖'};
  function renderOrders() {
    var parent = byId('party-orders'); if (!parent || !state) return; clear(parent);
    for (var i = 0; i < ORDERS.length; i++) {
      var order = button(parent,'',ORDERS[i][3],!state.active.length,'order'), icon = node('span', GLYPHS[ORDERS[i][0]], 'order-glyph ' + ORDERS[i][0]);
      order.title = ORDERS[i][1] + ': ' + ORDERS[i][2]; order.setAttribute('aria-label',ORDERS[i][1]); order.appendChild(icon);
    }
    var partyJunk = 0, partyJunkValue = 0, eligibleParty = 0;
    for (var j = 0; j < state.active.length; j++) {
      var member = state.active[j];
      if (!member.world && (member.generated || member.temporary)) {
        eligibleParty++;
        partyJunk += Number(member.junkCount) || 0;
        partyJunkValue += Number(member.junkValue) || 0;
      }
    }
    if (eligibleParty > 0) {
      var bagRow = rawNode('div', null, 'party-bag-actions');
      var sellLabel = partyJunk > 0
        ? tr('Sell party junk') + ' (' + partyJunk + ' \u00b7 ' + formatNumber(partyJunkValue) + ' Kinah)'
        : tr('Sell party junk') + ' (0)';
      var sellBtn = button(bagRow, sellLabel, { action: 'sellpartyjunk' }, !partyJunk, partyJunk > 0 ? 'primary small' : 'small');
      sellBtn.title = tr('Sell safe vendor trash and non-upgrade gear across generated companions without a nearby merchant. Account Alts keep their items unless cleaned on their Inventory tab.');
      parent.appendChild(bagRow);
    }
  }

  function metrics() {
    var parent = byId('party-metrics'); if (!parent || !state) return;
    clear(parent); var ready = 0, requests = 0;
    for (var i = 0; i < state.active.length; i++) { if (!state.active[i].dead && !state.active[i].closing) ready++; requests += (state.active[i].questions || []).length; }
    var values = [['Active companions',state.active.length + ' / ' + state.limit],['Alive companions',ready],['Quest requests',requests],['Recruitment slots',state.recruitRemaining == null ? 'Refresh to check' : state.recruitRemaining]];
    for (var n = 0; n < values.length; n++) { var card = node('div',null,'stat-card'); card.appendChild(node('span',values[n][0])); card.appendChild(node('strong',values[n][1])); parent.appendChild(card); }
  }

  function button(parent, text, values, disabled, className) {

    var el = node('button', text, className); el.type = 'button'; el.disabled = disabled || busy;

    el.setAttribute('data-action', values.action || '');
    el.setAttribute('data-focus-key', [values.action,values.name,values.setting,values.order,values.item,values.object,values.quest,values.answer,values.target,values.operation,values.team,values.member,values.group,values.second,values.preset].join('|'));

    if (values.operation) el.setAttribute('data-operation',values.operation);
    if (values.item != null) el.setAttribute('data-item',values.item);
    if (values.object != null) el.setAttribute('data-object',values.object);
    if (values.name) el.setAttribute('data-name', values.name);

    if (values.setting) el.setAttribute('data-setting', values.setting);

    if (values.order) el.setAttribute('data-order', values.order);

    el.onclick = function () { act(values); }; parent.appendChild(el); return el;

  }

  function select(parent, options, current) {

    var el = node('select');

    for (var i = 0; i < options.length; i++) { var opt = node('option', label(options[i])); opt.value = options[i]; el.appendChild(opt); }

    if (current) el.value = current; parent.appendChild(el); skinSelects(parent); return el;

  }

  function encode(values) { var encoded = []; for (var key in values) if (Object.prototype.hasOwnProperty.call(values, key)) encoded.push(encodeURIComponent(key) + '=' + encodeURIComponent(values[key])); return encoded.join('&'); }

  function request(values, followup) {

    if (busy) return;

    captureDrafts(); var focus = captureFocus(), original = values, recycleFlow = pendingRecycle, holdNotice = keepNotice; keepNotice = false;
    if (values) { values = {}; for (var key in original) if (Object.prototype.hasOwnProperty.call(original,key)) values[key] = original[key]; }
    busy = true; var serial = ++requestSerial; setBusy();

    var xhr = new XMLHttpRequest(), mutation = values !== null, finished = false, watchdog;

    var rosterArgs = {page:rosterPage, search:byId('roster-search').value, filter:currentView === 'roster' && rosterView === 'presets' ? 'all' : collectionFilter(), sort:byId('roster-sort').value};
    var detailTarget = activeBot(selectedBot);
    var wantsItems = currentView === 'party' && detailTarget != null && (botTab === 'equipment' || botTab === 'mail');
    rosterArgs.detailBot = wantsItems ? detailTarget.id : 0;
    rosterArgs.needOwnerBag = (wantsItems && botTab === 'equipment' && (subTabs.equipment || 'profile') === 'transfer') || !!mailTarget ? 1 : 0;
    if (currentView === 'party' && botTab === 'care' && subTabs.care === 'benefits' && inspecting && selectedBot != null) rosterArgs.benefitBot = selectedBot;
    xhr.open(mutation ? 'POST' : 'GET', '/market/companions/' + (mutation ? 'action' : 'state?session_id=' + encodeURIComponent(session) + '&' + encode(rosterArgs)), true);
    xhr.timeout = 30000;
    if (mutation) { for (var arg in rosterArgs) if (Object.prototype.hasOwnProperty.call(rosterArgs,arg)) values[arg] = rosterArgs[arg]; values.session_id = session; values.request = state.request; xhr.setRequestHeader('Content-Type', 'application/x-www-form-urlencoded'); }

    function finish() { if (finished || serial !== requestSerial) return false; finished = true; window.clearTimeout(watchdog); busy = false; setBusy(); return true; }

    xhr.onload = function () {

      if (!finish()) return;

      var result;

      try { result = JSON.parse(xhr.responseText); } catch (ignore) { pendingPresetEdit = pendingRename = pendingTransferPick = null; clearPendingRecruit(); if (state) state.request = ''; notice(tr('Companions is unavailable. Refresh before trying again.'), true); return; }

      if (!result || xhr.status !== 200 || result.error) {
        pendingPresetEdit = pendingRename = pendingTransferPick = null;
        clearPendingRecruit(); if (state) state.request = ''; notice(companionNotice(result && result.error, values && values.action) || tr('Refresh Companions to reconnect.'), true);
        // A refused action spends its nonce: fetch one fresh state now, under the same message.
        if (mutation && xhr.status === 400 && state) { keepNotice = true; request(null); }
        return;
      }

      if (!result || !Array.isArray(result.active) || !Array.isArray(result.roster) || !Array.isArray(result.quests) || !Array.isArray(result.classes) || !Array.isArray(result.roles) || typeof result.request !== 'string' || !result.request) { pendingPresetEdit = pendingRename = pendingTransferPick = null; clearPendingRecruit(); if (state) state.request = ''; notice(tr('Companion data is incomplete. Refresh before trying again.'),true); return; }

      if (mutation && values.action === 'spacing') { for (var d = 0; d < result.active.length; d++) if (result.active[d].name === values.name && Number(result.active[d].ownerSpacing) === Number(values.ownerSpacing) && Number(result.active[d].attackSpacing) === Number(values.attackSpacing)) delete spacingDrafts[result.active[d].id]; }

      if (mutation && values.action === 'carebudget') { for (var d = 0; d < result.active.length; d++) if (result.active[d].name === values.name && String(result.active[d].reserve) === String(values.reserve) && String(result.active[d].dailyBudget) === String(values.dailyBudget)) delete careDrafts[result.active[d].id]; }

      if (mutation && values.action === 'editparty' && pendingPresetEdit && String(pendingPresetEdit) === String(values.preset)) { presetEdit = null; pendingPresetEdit = null; }
      if (mutation && values.action === 'renamebot' && pendingRename && pendingRename.name === values.name) { if (cardRenames[pendingRename.id] === pendingRename.value) delete cardRenames[pendingRename.id]; pendingRename = null; }
      if (mutation && (values.action === 'transfer' || values.action === 'companiontransfer' || values.action === 'sendalt') && pendingTransferPick) { if (String(transferPick[pendingTransferPick.key]) === String(pendingTransferPick.item)) transferPick[pendingTransferPick.key] = null; pendingTransferPick = null; }
      if (mutation && values.action === 'helpabandon') helpAbandon = '';

      receivedAt = new Date().getTime();
      if (followup && (!recycleFlow || pendingRecycle === recycleFlow)) { state = result; invalidateViews(); request(followup); return; }
      // Refresh is explicit. Keep an unchanged visible panel instead of rebuilding it; skip fingerprint cost on mutations.
      if (mutation) {
        lastFingerprint = null;
      } else {
        var fingerprint = viewPrint(result);
        if (state && fingerprint === lastFingerprint) { state = result; invalidateViews(); quietUpdate(); advanceRecycling(); return; }
        lastFingerprint = fingerprint;
      }
      state = result; invalidateViews(); render(); restoreFocus(focus); if (!holdNotice) notice(companionNotice(result.notice, values && values.action) || fmt('Connected as {name}. Refresh when you want updated status.', {name: result.owner}), false);
      if (mutation && values.action === 'helptrack' && window.AionObject && AionObject.HelpRequestTrack) AionObject.HelpRequestTrack();
      advanceRecycling();

    };

    function interrupted() { if (finish()) { pendingPresetEdit = pendingRename = pendingTransferPick = null; clearPendingRecruit(); if (state) state.request = ''; notice(tr('Connection interrupted. Refresh to check the result before retrying.'), true); } }

    xhr.onerror = xhr.ontimeout = interrupted;

    // Older native WebKit may accept xhr.timeout without enforcing it.

    watchdog = window.setTimeout(function () { interrupted(); xhr.abort(); }, 30000);

    try { xhr.send(mutation ? encode(values) : null); } catch (ignore) { interrupted(); }

  }

  function setBusy() {
    var controls = document.querySelectorAll(busy ? 'button,select,input' : '[data-disabled]');

    for (var i = 0; i < controls.length; i++) {

      if (controls[i].getAttribute('data-local-control') === 'true' || controls[i].getAttribute('role') === 'tab') continue;
      if (busy) { if (!controls[i].hasAttribute('data-disabled')) controls[i].setAttribute('data-disabled', controls[i].disabled ? 'true' : 'false'); controls[i].disabled = true; }

      else if (controls[i].hasAttribute('data-disabled')) { controls[i].disabled = controls[i].getAttribute('data-disabled') === 'true'; controls[i].removeAttribute('data-disabled'); }

    }

    byId('active').className = busy ? 'busy' : ''; byId('notice').setAttribute('aria-busy',busy ? 'true' : 'false');

  }

  function act(values) {
    if (!state) { clearPendingRecruit(); notice(tr('Refresh Companions before submitting another action.'), true); return; }
    // Renew a spent or old nonce only when an action needs it; never poll or replay a submitted mutation.
    if (!state.request || new Date().getTime() - receivedAt > 90000) request(null,values); else request(values);
  }

  function vitals(parent, text, value, cls) {

    var el = node('div', null, 'vital ' + cls), bar = node('div', null, 'bar'), fill = node('div', null, 'fill');

    el.appendChild(node('span', text + ' ' + value + '%')); fill.style.width = Math.max(0, Math.min(100, Number(value) || 0)) + '%'; bar.appendChild(fill); el.appendChild(bar); parent.appendChild(el);

  }

  function detail(parent, title, key) {

    var section = node('section', null, 'disclosure'), toggle = node('button', title, 'disclosure-toggle'), body = node('div');

    toggle.type = 'button'; body.style.display = selectedDetails[key] ? 'block' : 'none';

    toggle.setAttribute('aria-expanded', selectedDetails[key] ? 'true' : 'false');
    toggle.setAttribute('data-focus-key','disclosure|' + key);

    toggle.onclick = function () { selectedDetails[key] = !selectedDetails[key]; body.style.display = selectedDetails[key] ? 'block' : 'none'; toggle.setAttribute('aria-expanded', selectedDetails[key] ? 'true' : 'false'); };

    section.appendChild(toggle); section.appendChild(body); parent.appendChild(section); return body;

  }

  function localButton(parent, text, handler, className) {

    var el = node('button', text, className); el.type = 'button'; el.setAttribute('data-local-control','true'); el.setAttribute('data-focus-key','local|' + encodeURIComponent(text)); el.onclick = handler; parent.appendChild(el); return el;

  }

  function rosterIdentity(character) { var parts = []; if (character.level != null) parts.push('Level ' + character.level); if (character.playerClass) parts.push(label(character.playerClass)); return parts.join(' ') || (character.generated ? 'Temporary Bot' : 'Account character'); }
  function factionName(race) { return race === 'ELYOS' ? tr('Elyos') : race === 'ASMODIANS' ? tr('Asmodian') : ''; }
  function otherFactionName(race) { return race === 'ELYOS' ? tr('Asmodian') : race === 'ASMODIANS' ? tr('Elyos') : ''; }
  function isOtherFaction(character) { return !!(character && character.race && state && state.ownerRace && character.race !== state.ownerRace); }

  function activeBot(id) { for (var i = 0; state && i < state.active.length; i++) if (String(state.active[i].id) === String(id)) return state.active[i]; return null; }

  function rosterBot(id) { for (var i = 0; state && i < state.roster.length; i++) if (String(state.roster[i].id) === String(id)) return state.roster[i]; return null; }

  function showView(view) {

    if (['party','roster','create','quests'].indexOf(view) === -1) return;
    captureDrafts(); currentView = view;

    var names = ['party', 'roster', 'create', 'quests'];

    for (var i = 0; i < names.length; i++) {

      var selected = view === names[i], tab = byId('tab-' + names[i]);

      byId('view-' + names[i]).style.display = selected ? 'block' : 'none'; tab.className = selected ? 'selected' : ''; tab.setAttribute('aria-selected', selected ? 'true' : 'false'); tab.tabIndex = selected ? 0 : -1;

    }

    if (state) renderCurrentView(true);

  }

  function openBot(id, tab) { selectedBot = id; if (tab) botTab = tab; inspecting = true; showView('party'); }

  function invalidateViews() {
    stateRevision++; renderedViews = {}; partyRevision = -1;
    mountedDetail = null; detailCache = {}; detailHistory = [];
  }

  function renderCurrentView(reuse) {
    if (currentView === 'party') { if (partyRevision !== stateRevision) renderOrders(); renderSelection(reuse); }
    else if (currentView === 'roster') {
      if (!reuse || renderedViews[rosterView] !== stateRevision) {
        if (rosterView === 'presets') renderPresets(); else renderRoster();
        renderedViews[rosterView] = stateRevision;
      }
    } else if (currentView === 'quests' && (!reuse || renderedViews.quests !== stateRevision)) {
      renderHelpRequests(); renderOverview();
      var quest = byId('owner-quest'), previous = quest.value; clear(quest);
      for (var q = 0; q < state.quests.length; q++) { var opt = node('option',questName(state.quests[q]) + ' \u00b7 ' + label(state.quests[q].status)); opt.value = state.quests[q].id; quest.appendChild(opt); }
      if (previous) quest.value = previous;
      if (quest.selectedIndex < 0 && quest.options.length) quest.selectedIndex = 0;
      updateShare(); renderedViews.quests = stateRevision;
    } else if (currentView === 'create' && (!reuse || renderedViews.create !== stateRevision)) {
      updateClasses(); updateCreation(); renderedViews.create = stateRevision;
    }
    setBusy();
  }

  // Fingerprint of only the data the visible section shows, with object keys sorted so the server's map
  // ordering cannot count as a change. Other sections draw the new state when they are opened.
  var lastFingerprint = null;
  function canon(value) {
    if (value === null || typeof value !== 'object') return JSON.stringify(value);
    var out = [], i;
    if (value instanceof Array) { for (i = 0; i < value.length; i++) out.push(canon(value[i])); return '[' + out.join(',') + ']'; }
    var keys = Object.keys(value).sort(); for (i = 0; i < keys.length; i++) out.push(JSON.stringify(keys[i]) + ':' + canon(value[keys[i]]));
    return '{' + out.join(',') + '}';
  }
  var VIEW_KEYS = { party: ['active', 'team', 'teamKind', 'recruitRemaining', 'limit', 'enabled', 'generatedEnabled', 'ownerBagLoaded', 'ownerBag', 'ownerKinah', 'movable', 'companionMovable', 'collectionRenown', 'benefits', 'recycleQuote', 'recyclingEnabled', 'recycleReceivers', 'roles', 'owner', 'ownerRace'],
    roster: ['roster', 'rosterTotal', 'rosterPage', 'presets', 'savedBots', 'presetLimit', 'presetCountTotal', 'otherFactionPresets', 'otherFactionCount', 'ownerRace', 'recruitRemaining', 'enabled', 'generatedEnabled', 'recyclingEnabled', 'recycleReceivers', 'ownerBagLoaded', 'ownerBag', 'ownerKinah', 'roles'],
    create: ['classes', 'startingClasses', 'creationJourney', 'generatedCount', 'freeGeneratedCount', 'generatedLimit', 'enabled', 'generatedEnabled', 'generatedRandomLooks', 'recruitRemaining', 'tickets'],
    quests: ['active', 'quests', 'helpRequest', 'helpRequests', 'helpMax', 'helpPosts'] };
  function viewPrint(result) {
    var keys = VIEW_KEYS[currentView] || [], picked = { view: currentView }, i;
    for (i = 0; i < keys.length; i++) picked[keys[i]] = result[keys[i]];
    // Only card-visible configuration/status, never moving positions, bags or changing HP.
    if (currentView === 'roster') {
      picked.party = [];
      for (i = 0; i < (result.active || []).length; i++) {
        var bot = result.active[i];
        picked.party.push([bot.id, bot.closing, bot.dead, bot.role, bot.order, bot.gear, bot.stigmaBuild, bot.gearProfile]);
      }
    }
    return canon(picked);
  }
  // Unchanged section: keep the page as it is and refresh only the small counters.
  function quietUpdate() {
    metrics(); byId('count').textContent = state.active.length + ' / ' + state.limit; byId('roster-count').textContent = state.rosterTotal == null ? state.roster.length : state.rosterTotal;
  }
  // Scrolling panes are emptied while redrawn; put each back where the player left it.
  function keepScroll(redraw) {
    var panes = document.querySelectorAll('.party-list, .detail-panel, .main-view.scroll'), tops = [];
    for (var i = 0; i < panes.length; i++) tops.push(panes[i].scrollTop);
    redraw();
    for (var j = 0; j < panes.length; j++) if (panes[j].scrollTop !== tops[j]) panes[j].scrollTop = tops[j];
  }
  function render() { keepScroll(redraw); summonEntry(); }
  function redraw() {

    captureDrafts(); metrics();
    byId('count').textContent = state.active.length + ' / ' + state.limit;
    byId('team-label').textContent = tr(state.teamKind || 'Party');

    byId('roster-count').textContent = state.rosterTotal == null ? state.roster.length : state.rosterTotal;

    byId('owner-label').textContent = state.owner;

    var pending = 0;

    for (var i = 0; i < state.active.length; i++) pending += (state.active[i].questions || []).length;

    byId('question-count').textContent = pending ? String(pending) : '';
    byId('question-count').title = fmt('{count} quest requests', {count: pending});
    byId('question-count').setAttribute('aria-label',fmt('{count} quest requests', {count: pending}));



    if (recycleSource && activeBot(recycleSource.id)) recycleSource = null;
    if (!activeBot(selectedBot) && !rosterBot(selectedBot) && !(recycleSource && String(recycleSource.id) === String(selectedBot))) selectedBot = state.active.length ? state.active[0].id : null;
    if (state.recycleQuote) recycleQuotes[String(state.recycleQuote.sourceId)] = state.recycleQuote;

    if (pendingTransfer) for (var pt = 0; pt < state.active.length; pt++) if (state.active[pt].name === pendingTransfer) { pendingTransfer = null; window.clearTimeout(pendingTransferTimer); subTabs.equipment = 'transfer'; selectedBot = state.active[pt].id; botTab = 'equipment'; inspecting = true; showView('party'); }
    renderCurrentView(false);
    byId('save-party').querySelector('button').disabled = !state.active.length || busy;

  }

  function botSummary(parent,bot) {
      var row = localButton(parent, null, function () { openBot(bot.id); }, 'bot-summary' + (String(selectedBot) === String(bot.id) ? ' selected' : ''));

      row.setAttribute('data-bot-id', bot.id); row.setAttribute('aria-pressed', String(selectedBot) === String(bot.id) ? 'true' : 'false'); row.appendChild(cardPortrait(bot.playerClass,'summary-class-art',bot.gender)); row.appendChild(crest(bot.playerClass, bot.role));

      row.appendChild(node('strong', bot.name)); row.appendChild(node('span', 'Lv. ' + bot.level + ' ' + label(bot.playerClass) + ' \u00b7 ' + label(bot.role), 'meta'));

      originBadge(row, bot.generated || bot.temporary, bot.world, bot.growth);

      row.appendChild(node('span', bot.closing ? tr('Saving and dismissing\u2026') : bot.dead ? tr('Waiting for resurrection') : label(bot.order) + ' \u00b7 ' + label(bot.status), 'summary-status'));

      var bars = node('span', null, 'mini-bars');

      for (var v = 0; v < 2; v++) { var track = node('span', null, 'mini-track'), fill = node('span', null, 'mini-fill' + (v ? ' mana' : '')); fill.style.width = Math.max(0, Math.min(100, Number(v ? bot.mana : bot.health) || 0)) + '%'; track.appendChild(fill); bars.appendChild(track); } row.appendChild(bars);

      if ((bot.questions || []).length) row.appendChild(node('span', catchUpCount(bot.questions.length), 'needs-attention'));

  }

  function teamMembers() {
    var result = [], groups = state && state.team && state.team.groups || [];
    for (var g = 0; g < groups.length; g++) for (var m = 0; m < groups[g].members.length; m++) result.push(groups[g].members[m]);
    return result;
  }

  function renderTeamGroups(parent) {
    var team = state.team, shown = {}, groups = team && team.groups || [];
    for (var g = 0; g < groups.length; g++) {
      var group = groups[g], panel = node('section',null,'team-group'), heading = node('div',null,'team-group-heading');
      panel.setAttribute('data-group-id',group.id);
      heading.appendChild(node('strong',team.kind === 'Alliance' ? 'Group ' + group.number : tr('Party')));
      heading.appendChild(node('span',group.members.length + ' / ' + group.capacity,'status-pill')); panel.appendChild(heading);
      for (var m = 0; m < group.members.length; m++) {
        var member = group.members[m], bot = activeBot(member.id); shown[member.id] = true;
        if (bot) botSummary(panel,bot);
        else {
          var row = node('div',null,'human-member'); row.appendChild(cardPortrait(member.playerClass,'summary-class-art',member.gender)); row.appendChild(crest(member.playerClass)); row.appendChild(node('strong',member.name + (member.self ? ' (you)' : '')));
          row.appendChild(node('span','Lv. ' + member.level + ' ' + label(member.playerClass),'meta'));
          var rank = member.leader ? 'Leader' : member.viceCaptain ? 'Vice-captain' : '';
          row.appendChild(node('span',(rank ? rank + ' \u00b7 ' : '') + (member.dead ? 'Dead' : member.online ? 'Online' : 'Offline'),'summary-status'));
          if (member.online && typeof member.health === 'number' && typeof member.mana === 'number') row.appendChild(node('span','Health ' + member.health + '% \u00b7 Mana ' + member.mana + '%','meta'));
          panel.appendChild(row);
        }
      }
      if (!group.members.length) panel.appendChild(node('p',tr('No members in this group.'),'empty-state'));
      parent.appendChild(panel);
    }
    for (var i = 0; i < state.active.length; i++) if (!shown[state.active[i].id]) botSummary(parent,state.active[i]);
  }

  function renderTeamControls() {
    var parent = byId('team-controls'), team = state.team; if (!parent) return; clear(parent);
    if (!team) { parent.appendChild(node('p',tr('Refresh to load native team controls.'),'hint')); return; }
    var members = teamMembers(), groups = team.groups || [], manager = !!team.canManage;
    if (String(teamDraft.team) !== String(team.id)) { teamDraft = {team:team.id}; teamConfirmation = null; }
    parent.appendChild(node('h3',team.kind + ' management','section-toolbar'));
    parent.appendChild(node('p',team.memberCount + ' / ' + team.capacity + ' native members. ' + (manager ? 'Your native team permissions apply.' : 'Team changes need native leadership rights.'),'hint'));
    function values(operation,extra) { var value = {action:'team',operation:operation,team:team.id}; if (extra) for (var k in extra) if (Object.prototype.hasOwnProperty.call(extra,k)) value[k] = extra[k]; return value; }
    function action(text,operation,extra,disabled) { return button(parent,text,values(operation,extra),disabled); }
    action('Convert party to alliance','convert',null,!team.canConvert);
    parent = detail(parent,'Team management','team-management');
    action('Start ready check','ready',null,!manager || team.ready && team.ready.active);
    action('Cancel ready check','cancelready',null,!manager || !(team.ready && team.ready.active));
    if (team.ready && team.ready.states && team.ready.states.length) {
      parent.appendChild(node('p',team.ready.active ? 'Ready check: waiting for ' + team.ready.waiting + ' members.' : tr('Ready check results'),'status-pill'));
      var readyStates = team.ready.states || [];
      for (var r = 0; r < readyStates.length; r++) for (var m = 0; m < members.length; m++) if (String(members[m].id) === String(readyStates[r].id)) parent.appendChild(node('span',members[m].name + ': ' + label(readyStates[r].status),'ready-state'));
    }
    var invitation = node('div',null,'team-invite control-grid'), inviteLabel = node('label',tr('Invite a player')), invite = node('input');
    invite.id = 'team-invite-name'; invite.type = 'text'; invite.maxLength = 24; invite.value = teamDraft.invite || ''; inviteLabel.htmlFor = invite.id; inviteLabel.appendChild(invite); invitation.appendChild(inviteLabel);
    invite.oninput = invite.onchange = function () { teamDraft.invite = invite.value; };
    var inviteButton = button(invitation,tr('Send native invitation'),values('invite'),!manager && team.kind !== 'Solo');
    inviteButton.onclick = function () { if (!invite.value.replace(/^\s+|\s+$/g,'')) { notice(tr('Enter a player name to invite.'),true); return; } act(values('invite',{name:invite.value})); }; parent.appendChild(invitation);
    if (members.length) {
      var management = node('div',null,'team-members control-panel'), memberLabel = node('label',tr('Team member')), memberChoice = node('select'); memberChoice.id = 'team-member'; memberLabel.htmlFor = memberChoice.id; memberLabel.appendChild(memberChoice); management.appendChild(memberLabel);
      for (var m = 0; m < members.length; m++) { var option = node('option',members[m].name + (members[m].self ? ' (you)' : '')); option.value = members[m].id; memberChoice.appendChild(option); }
      if (teamDraft.member) memberChoice.value = teamDraft.member; if (memberChoice.selectedIndex < 0) memberChoice.selectedIndex = 0;
      teamDraft.member = memberChoice.value; memberChoice.onchange = function () { teamDraft.member = memberChoice.value; teamConfirmation = null; renderTeamControls(); byId('team-member').focus(); };
      var member = null; for (var m = 0; m < members.length; m++) if (String(members[m].id) === memberChoice.value) member = members[m];
      function manage(text,operation,extra,disabled) { var value = extra || {}; value.member = memberChoice.value; return button(management,text,values(operation,value),disabled); }
      if (team.kind === 'Alliance') {
        var groupLabel = node('label',tr('Destination group')), groupChoice = node('select'); groupChoice.id = 'team-group'; groupLabel.htmlFor = groupChoice.id; groupLabel.appendChild(groupChoice); management.appendChild(groupLabel);
        for (var g = 0; g < groups.length; g++) { var option = node('option','Group ' + groups[g].number + ' (' + groups[g].members.length + '/' + groups[g].capacity + ')'); option.value = groups[g].id; groupChoice.appendChild(option); }
        if (teamDraft.group) groupChoice.value = teamDraft.group; if (groupChoice.selectedIndex < 0) groupChoice.selectedIndex = 0; groupChoice.onchange = function () { teamDraft.group = groupChoice.value; updateMove(); };
        var move = manage('Move to group','move',null,!manager);
        function updateMove() { var destination = null, already = false; for (var g = 0; g < groups.length; g++) if (String(groups[g].id) === groupChoice.value) { destination = groups[g]; for (var m = 0; m < groups[g].members.length; m++) if (String(groups[g].members[m].id) === memberChoice.value) already = true; } move.disabled = busy || !manager || !destination || already || destination.members.length >= destination.capacity; } updateMove();
        move.onclick = function () { act(values('move',{member:memberChoice.value,group:groupChoice.value})); };
        var secondLabel = node('label',tr('Swap with')), secondChoice = node('select'); secondChoice.id = 'team-second'; secondLabel.htmlFor = secondChoice.id; secondLabel.appendChild(secondChoice); management.appendChild(secondLabel);
        for (var m = 0; m < members.length; m++) if (String(members[m].id) !== memberChoice.value) { var option = node('option',members[m].name); option.value = members[m].id; secondChoice.appendChild(option); }
        if (teamDraft.second) secondChoice.value = teamDraft.second; if (secondChoice.selectedIndex < 0 && secondChoice.options.length) secondChoice.selectedIndex = 0; secondChoice.onchange = function () { teamDraft.second = secondChoice.value; };
        var swap = manage('Swap group positions','swap',null,!manager || !secondChoice.options.length); swap.onclick = function () { act(values('swap',{member:memberChoice.value,second:secondChoice.value})); };
      }
      manage('Make leader','leader',null,!team.canLead || !member || member.leader);
      if (team.kind === 'Alliance') manage(member && member.viceCaptain ? 'Remove vice-captain' : 'Make vice-captain','vice',{enabled:!(member && member.viceCaptain)},!team.canLead || !member || member.leader);
      localButton(management,tr('Remove member…'),function () { teamConfirmation = {operation:'kick',team:team.id,member:memberChoice.value,name:member && member.name}; renderTeamControls(); },'danger').disabled = !team.canLead || !member || member.self || member.leader;
      parent.appendChild(management);
    }
    if (team.kind !== 'Solo') localButton(parent,'Leave ' + team.kind.toLowerCase() + '…',function () { teamConfirmation = {operation:'leave',team:team.id}; renderTeamControls(); },'danger');
    if (teamConfirmation && teamConfirmation.operation === 'kick') { var validMember = false; for (var cm = 0; cm < members.length; cm++) if (String(members[cm].id) === String(teamConfirmation.member) && !members[cm].self && !members[cm].leader) validMember = true; if (!validMember || !team.canLead) teamConfirmation = null; }
    if (teamConfirmation && String(teamConfirmation.team) === String(team.id)) {
      var confirm = node('div',null,'team-confirmation control-panel'); confirm.setAttribute('role','alert');
      confirm.appendChild(node('strong',teamConfirmation.operation === 'kick' ? 'Remove ' + teamConfirmation.name + ' from this team?' : tr('Leave this native team?')));
      button(confirm,tr('Confirm'),values(teamConfirmation.operation,{member:teamConfirmation.member || '',confirm:'yes'}),teamConfirmation.operation === 'kick' && !team.canLead,'danger');
      localButton(confirm,tr('Cancel'),function () { teamConfirmation = null; renderTeamControls(); },'secondary'); parent.appendChild(confirm);
    }
    skinSelects(byId('team-controls'));
    setBusy();
  }

  function renderSelection(reuse) { drawSelection(reuse); }
  function drawSelection(reuse) {

    captureDrafts(); var savedFocus = captureFocus(), detailScroll = byId('bot-detail').scrollTop;
    var parent = byId('active'), scroll = parent.scrollTop;

    if (partyRevision !== stateRevision) {
      clear(parent);
      if (!state.active.length) parent.appendChild(node('p',tr('No active companions yet. Recruit from your roster to build a party.'),'hint'));
      renderTeamGroups(parent); renderTeamControls(); partyRevision = stateRevision;
    } else {
      var summaries = parent.querySelectorAll('.bot-summary');
      for (var s = 0; s < summaries.length; s++) {
        var chosen = String(summaries[s].getAttribute('data-bot-id')) === String(selectedBot);
        summaries[s].className = 'bot-summary' + (chosen ? ' selected' : ''); summaries[s].setAttribute('aria-pressed',chosen ? 'true' : 'false');
      }
    }

    parent.scrollTop = scroll;

    document.querySelector('.party-layout').className = 'party-layout' + (inspecting ? ' inspecting' : '');

    var detailPanel = byId('bot-detail'), key = String(selectedBot) + '|' + botTab;
    if (reuse && mountedDetail === key) return;
    // Take the destination out before evicting: cycling all seven tabs must not
    // discard the very oldest panel just as it is about to become visible.
    var cached = reuse ? detailCache[key] : null;
    if (cached) {
      delete detailCache[key];
      for (var h = detailHistory.length - 1; h >= 0; h--) if (detailHistory[h] === key) detailHistory.splice(h,1);
    }
    if (mountedDetail && mountedDetail !== key) {
      var fragment = document.createDocumentFragment();
      while (detailPanel.firstChild) fragment.appendChild(detailPanel.firstChild);
      detailCache[mountedDetail] = {nodes:fragment,scroll:detailScroll}; detailHistory.push(mountedDetail);
      while (detailHistory.length > 6) delete detailCache[detailHistory.shift()];
    } else clear(detailPanel);
    if (cached) {
      detailPanel.appendChild(cached.nodes); mountedDetail = key;
      var body = byId('bot-content'); if (body && sectionNames[botTab]) chooseSubTab(body,subTabs[botTab] || sectionNames[botTab][0][0]);
      detailPanel.scrollTop = cached.scroll; restoreFocus(savedFocus); setBusy(); return;
    }
    mountedDetail = key;

    var back = localButton(detailPanel, tr('\u2039 Back to active party'), function () { inspecting = false; renderSelection(); }, 'secondary'); back.id = 'bot-back';

    var bot = activeBot(selectedBot), character = rosterBot(selectedBot) || (recycleSource && String(recycleSource.id) === String(selectedBot) ? recycleSource : null);

    if (bot) renderBot(detailPanel, bot);

    else if (character) {

      var card = node('article', null, 'bot'), head = node('div', null, 'bot-header'), headTop = node('div', null, 'bot-top'), headId = node('div'); headerArt(head,character); head.appendChild(crest(character.playerClass, character.generated ? 'support' : null)); headId.appendChild(node('p', tr('ROSTER COMPANION'), 'eyebrow')); headId.appendChild(node('h3', character.name)); headId.appendChild(node('p', rosterIdentity(character), 'badge')); headTop.appendChild(headId); head.appendChild(headTop); card.appendChild(head);

      var wrongFaction = isOtherFaction(character);
      var body = node('div', null, 'bot-body'); body.appendChild(node('h3', character.generated ? originLabel(true, false, character.growth) : tr('Account character'))); body.appendChild(node('p', wrongFaction ? factionName(character.race) + ' companions can only be summoned by ' + factionName(character.race) + ' characters.' : !character.ready ? tr('Creation is pending.') : character.reserved ? tr('This character is active or saving and cannot currently be recruited.') : tr('This character is offline and in your roster.'), 'hint'));

      if (botTab === 'care' && subTabs.care === 'recycle' && ticketRecruit(character.growth)) renderRecycling(subPanel(body,'recycle',tr('Recycle a ticket recruit')), character);
      else { body.appendChild(node('p', wrongFaction ? factionName(character.race) + ' companions can only be summoned by ' + factionName(character.race) + ' characters.' : character.recruitmentEnabled === false ? tr('Temporary Bot recruitment is disabled by this server. Your saved companion and progress are kept.') : tr('Recruit this companion to view their live equipment, quests, orders and care settings.'), 'hint')); button(body, tr('Recruit companion'), { action: 'recruit', name: character.name }, wrongFaction || !state.enabled || character.recruitmentEnabled === false || character.reserved || !character.ready || !(state.recruitRemaining > 0), 'primary'); }
      localButton(body, tr('Back to roster'), function () { showView('roster'); }, 'secondary'); card.appendChild(body); detailPanel.appendChild(card);

    } else { var empty = node('div', null, 'empty'); empty.appendChild(node('h3', tr('Your next adventure starts with a party'))); empty.appendChild(node('p', tr('Recruit an existing character or create a Temporary Bot. Select them here to manage orders, equipment and quests.'))); localButton(empty, tr('Browse your roster'), function () { showView('roster'); }, 'primary'); detailPanel.appendChild(empty); }

    byId('bot-detail').scrollTop = detailScroll; restoreFocus(savedFocus);

  }

  byId('save-party').onsubmit = function (event) { event.preventDefault(); act({ action: 'saveparty', presetName: byId('preset-name').value }); };

  function isSavedBot(id) { var saved = state.savedBots || []; for (var i = 0; i < saved.length; i++) if (String(saved[i]) === String(id)) return true; return false; }

  function removalControls(parent, character, live) {
    if (!character.generated) return;
    if (String(removalConfirmation) === String(character.id)) {
      parent.appendChild(node('p', 'Remove ' + character.name + ' from your roster and saved parties? They will be dismissed; archived progress is kept.', 'hint'));
      button(parent, tr('Confirm removal'), { action: 'removebot', id: character.id, confirm: 'yes' }, live ? live.closing : character.reserved, 'secondary');
      var cancel = localButton(parent, tr('Cancel'), function () { removalConfirmation = null; render(); }, 'secondary'); cancel.setAttribute('data-action', 'cancel-removebot');
    } else {
      var remove = localButton(parent, tr('Remove from roster'), function () { removalConfirmation = character.id; render(); }, 'secondary');
      remove.setAttribute('data-action', 'confirm-removebot'); remove.disabled = busy || (live ? live.closing : character.reserved);
    }
  }
  // Saved parties: one banner per preset, members in party-sized groups (alliances show Group 1-4), edited in place.
  var presetEdit = null;
  function rosterEntry(id) { for (var i = 0; state && i < state.roster.length; i++) if (String(state.roster[i].id) === String(id)) return state.roster[i]; return null; }
  function presetMember(parent, member, editing) {
    var known = rosterEntry(member.id), chip = node('div', null, 'preset-member' + (editing ? ' editing' : ''));
    chip.appendChild(crest(known && known.playerClass, member.role));
    chip.appendChild(node('strong', member.name));
    chip.appendChild(node('span', (known && known.level != null ? 'Lv. ' + known.level + ' ' : '') + (known && known.playerClass ? label(known.playerClass) : member.temporary ? 'Temporary Bot' : 'Account character'), 'meta'));
    originBadge(chip, member.temporary);
    if (!editing) { chip.appendChild(node('span', label(member.role) + ' · ' + label(member.order), 'summary-status')); parent.appendChild(chip); return; }
    var role = select(chip, state.roles, member.role), order = select(chip, ['FOLLOW', 'STAY', 'GUARD', 'PASSIVE'], member.order);
    role.className = 'preset-role'; order.className = 'preset-order'; role.setAttribute('aria-label', member.name + ' role'); order.setAttribute('aria-label', member.name + ' order');
    role.onchange = function () { member.role = role.value; }; order.onchange = function () { member.order = order.value; };
    var drop = localButton(chip, '✖', function () { presetEdit.members.splice(presetEdit.members.indexOf(member), 1); renderPresets(); }, 'preset-drop');
    drop.title = 'Remove ' + member.name + ' from this saved party';
    parent.appendChild(chip);
  }
  function renderPresets() {
    var parent = byId('saved-parties'), presets = state.presets || [], otherPresets = state.otherFactionPresets || 0, totalPresets = state.presetCountTotal != null ? state.presetCountTotal : presets.length; clear(parent);
    var head = node('div', null, 'preset-summary'); head.appendChild(node('span', totalPresets + ' / ' + (state.presetLimit || 20) + ' saved parties', 'status-pill'));
    head.appendChild(node('span', tr('Save your current party from the Party tab. Edit a saved party to rename it, change roles and orders, or add and remove members.'), 'hint'));
    if (otherPresets > 0 && state.ownerRace) head.appendChild(node('span', otherPresets + ' ' + otherFactionName(state.ownerRace) + (otherPresets === 1 ? ' saved party is' : ' saved parties are') + ' hidden while playing an ' + factionName(state.ownerRace) + ' character.', 'hint'));
    parent.appendChild(head);
    if (!presets.length) { parent.appendChild(node('p', otherPresets > 0 && state.ownerRace ? 'No ' + factionName(state.ownerRace) + ' saved parties yet. Your ' + otherPresets + ' ' + otherFactionName(state.ownerRace) + (otherPresets === 1 ? ' saved party is' : ' saved parties are') + ' only available on ' + otherFactionName(state.ownerRace) + ' characters.' : tr('No saved parties yet. You can mix player-owned alts and Temporary Bots.'), 'empty')); return; }
    if (presetEdit) { var still = false; for (var k = 0; k < presets.length; k++) if (presets[k].id === presetEdit.id) still = true; if (!still) presetEdit = null; }
    for (var i = 0; i < presets.length; i++) (function (preset) {
      var editing = presetEdit && presetEdit.id === preset.id, members = editing ? presetEdit.members : preset.members;
      var card = node('article', null, 'preset-card' + (editing ? ' editing' : '')); card.setAttribute('data-preset-id', preset.id);
      var top = node('div', null, 'preset-head'), temporary = 0;
      for (var t = 0; t < members.length; t++) if (members[t].temporary) temporary++;
      if (editing) { var title = node('input'); title.id = 'preset-edit-name'; title.maxLength = 40; title.value = presetEdit.name; title.setAttribute('aria-label', tr('Saved party name')); title.oninput = function () { presetEdit.name = title.value; }; top.appendChild(title); }
      else top.appendChild(node('h4', preset.name));
      var alts = members.length - temporary;
      top.appendChild(node('span', (members.length > 5 ? 'Alliance' : 'Party') + ' · ' + members.length + ' companions · ' + temporary + (temporary === 1 ? ' Temporary Bot' : ' Temporary Bots') + ' · ' + alts + (alts === 1 ? ' Account Alt' : ' Account Alts'), 'preset-meta'));
      var actions = node('div', null, 'preset-actions');
      if (editing) {
        var save = button(actions, tr('Save changes'), {}, !members.length, 'primary small');
        save.onclick = function () { var spec = []; for (var m = 0; m < presetEdit.members.length; m++) spec.push(presetEdit.members[m].id + ':' + presetEdit.members[m].role + ':' + presetEdit.members[m].order); pendingPresetEdit = preset.id; act({ action: 'editparty', preset: preset.id, presetName: presetEdit.name, members: spec.join(',') }); };
        localButton(actions, tr('Cancel'), function () { presetEdit = null; renderPresets(); }, 'quiet small');
      } else {
        button(actions, tr('Summon'), { action: 'loadparty', preset: preset.id }, !state.enabled, 'primary small');
        localButton(actions, tr('Edit'), function () { var copy = []; for (var m = 0; m < preset.members.length; m++) copy.push({ id: preset.members[m].id, name: preset.members[m].name, temporary: preset.members[m].temporary, role: preset.members[m].role, order: preset.members[m].order }); presetEdit = { id: preset.id, name: preset.name, members: copy }; renderPresets(); }, 'small');
        button(actions, tr('Remove'), { action: 'deleteparty', preset: preset.id }, false, 'danger small');
      }
      top.appendChild(actions); card.appendChild(top);
      for (var g = 0; g * 6 < Math.max(members.length, 1); g++) {
        var group = node('div', null, 'preset-group');
        if (members.length > 6) group.appendChild(node('span', 'Group ' + (g + 1), 'preset-group-title'));
        for (var n = g * 6; n < Math.min(members.length, g * 6 + 6); n++) presetMember(group, members[n], editing);
        card.appendChild(group);
      }
      if (editing && members.length < 23) {
        var add = node('div', null, 'preset-add'), choice = node('select'), taken = {};
        var choiceLabel = node('label', tr('Choose a companion to add')); choice.id = 'preset-add-choice'; choiceLabel.htmlFor = choice.id; add.appendChild(choiceLabel);
        // Render inside the page: popup menus can extend beyond the native browser surface.
        var searchLabel = node('label', tr('Search the collection')); searchLabel.htmlFor = 'preset-roster-search'; add.appendChild(searchLabel);
        var search = node('input'); search.id = 'preset-roster-search'; search.type = 'search'; search.value = byId('roster-search').value;
        search.oninput = function () { byId('roster-search').value = search.value; rosterPage = 0; queueRosterSearch(); }; add.appendChild(search);
        var previousPage = localButton(add, tr('Previous companions'), function () { if (rosterPage > 0) { rosterPage--; request(null); } }, 'small'); previousPage.disabled = rosterPage === 0;
        var nextPage = localButton(add, tr('Next companions'), function () { rosterPage++; request(null); }, 'small'); nextPage.disabled = (rosterPage + 1) * pageSize >= state.rosterTotal;
        choice.size = 6;
        for (var a = 0; a < members.length; a++) taken[members[a].id] = true;
        for (var r = 0; r < state.roster.length; r++) { var c = state.roster[r]; if (taken[c.id] || (c.generated && !c.ready)) continue; var opt = node('option', '[' + originLabel(c.generated, false, c.growth) + '] ' + c.name + (c.level != null ? ' · Lv. ' + c.level : '') + (c.playerClass ? ' ' + label(c.playerClass) : '')); opt.value = c.id; choice.appendChild(opt); }
        if (choice.options.length) choice.selectedIndex = 0;
        else choice.disabled = true;
        choice.setAttribute('aria-label', tr('Companion to add')); add.appendChild(choice);
        localButton(add, tr('+ Add to party'), function () { var c = rosterEntry(choice.value); if (!c) return; presetEdit.members.push({ id: c.id, name: c.name, temporary: !!c.generated, role: state.roles[0], order: 'FOLLOW' }); renderPresets(); }, 'small').disabled = !choice.options.length;
        card.appendChild(add);
      }
      parent.appendChild(card);
    }(presets[i]));
    skinSelects(parent);
  }

  // Class illustrations are deliberately separate from a character's saved native face/equipment.
  var CARD_ART = '/market/companions/media/cards/';
  var cardRenames = {};
  var cardPortraits = { TEMPLAR:0, GLADIATOR:1, ASSASSIN:2, RANGER:3, SORCERER:4, SPIRIT_MASTER:5, CLERIC:6, CHANTER:7, GUNNER:8, RIDER:9, BARD:10,
    WARRIOR:1, SCOUT:3, MAGE:4, PRIEST:6, ENGINEER:8, ARTIST:10 };

  // Who each cell of the main atlas shows. The counterpart atlas has the other gender in the same cell.
  var cardPortraitMale = [true,true,false,false,true,false,false,true,true,false,false];

  function cardPortraitAtlas(index, gender) {
    var other = index < cardPortraitMale.length && (gender === 'MALE' || gender === 'FEMALE') && (gender === 'MALE') !== cardPortraitMale[index];
    return other ? 'class-portraits-counterpart.jpg?v=1' : 'class-portraits.jpg?v=2';
  }

  function cardPortrait(playerClass, className, gender) {
    var key = String(playerClass || '').toUpperCase(), index = Object.prototype.hasOwnProperty.call(cardPortraits,key) ? cardPortraits[key] : 11;
    var portrait = node('span',null,className), image = node('img');
    portrait.setAttribute('aria-hidden','true'); image.alt = ''; image.src = CARD_ART + cardPortraitAtlas(index, gender);
    image.style.left = -(index % 4) * 100 + '%'; image.style.top = -Math.floor(index / 4) * 100 + '%';
    portrait.appendChild(image); return portrait;
  }

  function cardStatus(character, live) {
    return live ? live.closing ? 'Saving progress' : live.dead ? 'Awaiting resurrection' : 'In your party' :
      isOtherFaction(character) ? factionName(character.race) + ' only' :
      !character.ready ? 'Creation pending' : character.reserved ? 'Active or saving' : 'Available';
  }

  function cardBuild(live) {
    if (!live) return 'Not loaded';
    if (!live.stigmaBuild || live.stigmaBuild === 'AUTO') return 'Automatic';
    var builds = live.stigmaBuilds || [];
    for (var i = 0; i < builds.length; i++) if (builds[i].key === live.stigmaBuild) return builds[i].name;
    return label(live.stigmaBuild);
  }

  // Gear rarity caps what auto-equip may wear: PlayerBotTemporary.ceiling.
  var RARITY_GEAR = { POOR:'Common', ORDINARY:'Rare', GOOD:'Legendary', GREAT:'Unique', EXCELLENT:'Mythic' };
  function cardTier(parent, title, value) {
    var tier = summonTier(value), row = node('span',null,'collection-tier t' + tier), pips = node('span',null,'collection-pips');
    row.appendChild(node('span',title,'collection-metric-label')); row.appendChild(node('strong',label(value)));
    for (var i = 0; i < 5; i++) pips.appendChild(node('i',null,i <= tier ? 'on' : ''));
    row.appendChild(pips); parent.appendChild(row);
  }
  function cardTierNote(parent, growth) {
    var rarity = String(growth.rarity).toUpperCase(), gear = node('p',null,'collection-tier-note t' + summonTier(rarity)), rank = node('p',null,'collection-tier-note t' + summonTier(growth.rank));
    gear.appendChild(node('strong','Gear rarity ' + label(growth.rarity))); gear.appendChild(node('span',': permanent, equips up to ' + (RARITY_GEAR[rarity] || 'its own') + ' gear.'));
    rank.appendChild(node('strong','Combat rank ' + label(growth.rank))); rank.appendChild(node('span',': ' + (growth.mistakeChance != null ? growth.mistakeChance + '% mistakes' : 'how well it fights') + (growth.needed ? ', ' + growth.learning + ' / ' + growth.needed + ' Learning XP.' : ', fully trained.')));
    parent.appendChild(gear); parent.appendChild(rank);
  }
  function cardMetric(parent, title, value) {
    var field = node('span',null,'collection-metric'); field.appendChild(node('span',title,'collection-metric-label'));
    field.appendChild(node('strong',value)); parent.appendChild(field);
  }

  function cancelCardTurn(id) {
    var turn = cardTurns[id]; if (!turn) return;
    window.clearTimeout(turn.swap); window.clearTimeout(turn.end); delete cardTurns[id];
  }

  // Authored painted icon atlas shared by card actions and the window chrome.
  var skinIcons = {summon:0,equipment:1,focus:2,progress:3,coins:4,more:5,profile:6,save:7,transfer:8,mail:9,retire:10,collection:11,create:12,quests:13,refresh:14,chevron:15};
  function paintedIcon(kind, className) {
    var index = Object.prototype.hasOwnProperty.call(skinIcons,kind) ? skinIcons[kind] : skinIcons.profile;
    var icon = node('span',null,'authored-icon ' + (className || '')), image = node('img');
    icon.setAttribute('aria-hidden','true'); image.alt = ''; image.src = CARD_ART + 'skin-icons.png?v=2';
    image.style.left = -(index % 4) * 100 + '%'; image.style.top = -Math.floor(index / 4) * 100 + '%';
    icon.appendChild(image); return icon;
  }
  function cardActionIcon(control, kind) {
    control.insertBefore(paintedIcon(kind,'collection-action-icon'),control.firstChild);
  }
  function skinChromeIcons() {
    var names = [['party','profile'],['roster','collection'],['create','create'],['quests','quests']];
    for (var i = 0; i < names.length; i++) {
      var glyph = byId('tab-' + names[i][0]).querySelector('.glyph'); clear(glyph); glyph.appendChild(paintedIcon(names[i][1]));
    }
    var refresh = byId('refresh'); refresh.textContent = tr('Refresh'); refresh.insertBefore(paintedIcon('refresh','refresh-icon'),refresh.firstChild);
  }
  // Keep the real select/label/change handler; only the generated chevron is overlaid.
  function skinSelects(parent) {
    var fields = parent.querySelectorAll('select');
    for (var i = 0; i < fields.length; i++) {
      var field = fields[i];
      if (field.hasAttribute('size') || field.parentNode.className === 'skin-select') continue;
      var wrap = node('span',null,'skin-select'); field.parentNode.insertBefore(wrap,field); wrap.appendChild(field);
    }
  }

  function cardActionKind(control) {
    var key = '';
    try { key = decodeURIComponent(control.getAttribute('data-focus-key') || ''); } catch (ignore) {}
    var text = key + ' ' + control.textContent;
    if (/Recruit|Summon|Manage|招募|召唤|管理/.test(text)) return 'summon';
    if (/Equipment|装备/.test(text)) return 'equipment';
    if (/Behavior|行为/.test(text)) return 'focus';
    if (/Quests|任务/.test(text)) return 'progress';
    if (/Care|维护/.test(text)) return 'coins';
    if (/actions$|更多操作|收起操作/.test(text)) return 'more';
    if (/Save|保存/.test(text)) return 'save';
    if (/Move|转移/.test(text)) return 'transfer';
    if (/Mail|邮寄/.test(text)) return 'mail';
    if (/remov|Remove|移除/.test(text)) return 'retire';
    return 'profile';
  }

  function collectionFilter() {
    var filter = byId('roster-filter').value, fields = ['class','rank','rarity'];
    for (var i = 0; i < fields.length; i++) { var field = byId('roster-' + fields[i]); if (field && field.value !== 'all') filter += '|' + fields[i] + ':' + field.value; }
    return filter;
  }
  function renderCollectionCard(parent, character) {
    var id = String(character.id), live = activeBot(character.id), flipped = !!cardFaces[id];
    var card = node('article',null,'collection-card'), shell = node('div',null,'collection-shell'), turn = node('div',null,'collection-turn');
    card.setAttribute('data-bot-id',id); card.setAttribute('aria-label',character.name + ', ' + botText(rosterIdentity(character)));
    var front = localButton(turn,null,function () { flip(true); },'collection-front');
    front.id = 'card-front-' + id; front.setAttribute('aria-controls','card-back-' + id);
    front.setAttribute('aria-label',fmt("Turn {name}'s card for details and actions", {name: character.name}));
    front.setAttribute('data-focus-key','card|' + id + '|front'); front.title = fmt('Illustrated {cls} class artwork', {cls: label(character.playerClass || 'Daeva')});
    front.appendChild(cardPortrait(character.playerClass,'collection-portrait',character.gender));
    front.appendChild(node('span',null,'collection-shade'));
    var origin = node('span',character.generated && isSavedBot(character.id) ? 'Saved ' + originLabel(true,false,character.growth) : originLabel(character.generated,false,character.growth),'collection-origin' + rarityClass(character.growth)); front.appendChild(origin);
    var identity = node('span',null,'collection-identity'); identity.appendChild(crest(character.playerClass,live ? live.role : null));
    identity.appendChild(node('strong',character.name,'collection-name'));
    identity.appendChild(node('span',rosterIdentity(character),'collection-class'));
    var metrics = node('span',null,'collection-metrics');
    cardMetric(metrics,'Auto-equip',ticketRecruit(character.growth) ? 'Always on' : live ? live.gear ? 'On' : 'Off' : 'Not loaded');
    cardMetric(metrics,'Build',cardBuild(live));
    if (ticketRecruit(character.growth)) { cardTier(metrics,'Gear rarity',character.growth.rarity); cardTier(metrics,'Combat rank',character.growth.rank); }
    identity.appendChild(metrics);
    var wrongFaction = isOtherFaction(character);
    var stateLine = node('span',cardStatus(character,live),'collection-status' + (!live && !wrongFaction && character.ready && !character.reserved ? ' available' : ''));
    identity.appendChild(stateLine); identity.appendChild(node('span',tr('Click to flip \u203a'),'collection-flip-hint')); front.appendChild(identity);

    var back = node('div',null,'collection-back'); back.id = 'card-back-' + id;
    var content = node('div',null,'collection-back-content'); content.setAttribute('data-card-scroll',id);
    var heading = node('div',null,'collection-back-heading'); heading.appendChild(cardPortrait(character.playerClass,'collection-mini',character.gender));
    heading.appendChild(node('h3',character.name)); heading.appendChild(node('p',rosterIdentity(character),'collection-class'));
    heading.appendChild(node('span',originLabel(character.generated,false,character.growth),'collection-back-origin')); content.appendChild(heading);
    content.appendChild(node('p',cardStatus(character,live),'collection-back-status'));
    if (ticketRecruit(character.growth)) cardTierNote(content,character.growth);
    if (live) {
      content.appendChild(node('p',label(live.role) + ' \u00b7 ' + label(live.order),'collection-config'));
      content.appendChild(node('p','Build: ' + cardBuild(live),'collection-config'));
    } else content.appendChild(node('p',tr('Recruit to inspect live equipment, builds and quests.'),'collection-config'));
    var actions = node('div',null,'collection-actions'); content.appendChild(actions);
    var unavailable = wrongFaction || !state.enabled || character.recruitmentEnabled === false || character.reserved || !character.ready || !(state.recruitRemaining > 0);
    if (live) localButton(actions,tr('Manage companion'),function () { openBot(character.id,'overview'); },'primary');
    else {
      var summon = button(actions,character.generated && isSavedBot(character.id) ? tr('Summon saved bot') : tr('Recruit companion'),{action:'recruit',name:character.name},unavailable,'primary');
      if (unavailable) summon.title = wrongFaction ? factionName(character.race) + ' companions can only be summoned by ' + factionName(character.race) + ' characters.' : !state.enabled ? tr('Companion recruitment is disabled.') : character.recruitmentEnabled === false ? tr('Temporary Bot recruitment is disabled by this server.') : !character.ready ? tr('Creation is still pending.') : character.reserved ? tr('This character is active or saving.') : tr('Your active team has no recruitment slots.');
      localButton(actions,tr('View companion record'),function () { openBot(character.id,'overview'); });
      if (character.generated && !live && character.ready) {
        var rename = node('div', null, 'collection-rename'), field = document.createElement('input'), renamed = cardRenames[id] || '';
        field.type = 'text'; field.maxLength = 16; field.placeholder = tr('New name'); field.value = renamed; field.setAttribute('aria-label', 'New name for ' + character.name);
        field.oninput = function () { cardRenames[id] = field.value; };
        rename.appendChild(field);
        var renameBtn = localButton(rename, tr('Rename'), function () { var wanted = field.value; pendingRename = { id: id, name: character.name, value: wanted }; act({ action:'renamebot', name:character.name, newName:wanted }); });
        field.onkeydown = function (event) { if ((event.which || event.keyCode) === 13) { event.preventDefault(); renameBtn.onclick(); } };
        actions.appendChild(rename);
      }
    }
    if (live) {
      localButton(actions,tr('Equipment & builds'),function () { subTabs.equipment = 'profile'; openBot(character.id,'equipment'); });
      localButton(actions,tr('Behavior & role'),function () { openBot(character.id,'behavior'); });
      localButton(actions,tr('Quests & progress'),function () { openBot(character.id,'quests'); });
      localButton(actions,tr('Care & spending'),function () { openBot(character.id,'care'); });
    }
    var extra = node('div',null,'collection-more'); extra.id = 'card-more-' + id;
    var more = localButton(actions,cardMore[id] ? tr('Fewer actions') : tr('More actions'),function () {
      cardMore[id] = !cardMore[id]; extra.style.display = cardMore[id] ? 'block' : 'none';
      more.textContent = cardMore[id] ? tr('Fewer actions') : tr('More actions'); cardActionIcon(more,'more'); more.setAttribute('aria-expanded',cardMore[id] ? 'true' : 'false');
    },'quiet'); more.setAttribute('aria-controls',extra.id); more.setAttribute('aria-expanded',cardMore[id] ? 'true' : 'false');
    if (character.generated && character.ready) button(extra,isSavedBot(character.id) ? tr('Save progress') : tr('Save bot'),{action:'savebot',name:character.name},live && live.closing,'secondary');
    if (live) localButton(extra,tr('Move items'),function () { subTabs.equipment = 'transfer'; openBot(character.id,'equipment'); });
    else if (!character.generated) {
      var move = button(extra,tr('Move items'),{action:'recruit',name:character.name},unavailable);
      move.title = fmt('Recruit {name}, then open item transfer', {name: character.name}); move.onclick = function () { if (busy) return; pendingTransfer = character.name; window.clearTimeout(pendingTransferTimer); pendingTransferTimer = window.setTimeout(function () { clearPendingRecruit(); notice(tr('The companion did not arrive. Refresh before trying again.'),true); },30000); act({action:'recruit',name:character.name}); };
      var mailBtn = localButton(extra,tr('Mail items'),function () { mailTarget = character.name; transferPick.mail = null; renderRoster(); });
      if (wrongFaction) { mailBtn.disabled = true; mailBtn.title = factionName(character.race) + ' companions can only be mailed from ' + factionName(character.race) + ' characters.'; }
    }
    if (ticketRecruit(character.growth)) {
      localButton(extra,tr('Recycle'),function () { openRecycling(live || character); });
    }
    removalControls(extra,character,live); extra.style.display = cardMore[id] ? 'block' : 'none'; actions.appendChild(extra);
    back.appendChild(content);
    back.appendChild(node('span',tr('\u2039 Click to flip'),'collection-flip-back')); back.tabIndex = -1;
    turn.appendChild(back);
    var frame = node('img',null,'collection-frame'); frame.src = CARD_ART + 'ornate-frame.png?v=2'; frame.alt = ''; frame.setAttribute('aria-hidden','true'); turn.appendChild(frame);
    shell.appendChild(turn); card.appendChild(shell); parent.appendChild(card);
    // Identical local labels on different cards still restore focus to the correct native identity.
    var controls = back.querySelectorAll('button');
    for (var c = 0; c < controls.length; c++) {
      controls[c].setAttribute('data-focus-key','card|' + id + '|' + (controls[c].getAttribute('data-focus-key') || c));
      if (controls[c].parentNode.className !== 'collection-rename') cardActionIcon(controls[c],cardActionKind(controls[c]));
    }
    function face(value, focus) {
      front.style.display = value ? 'none' : 'block'; back.style.display = value ? 'block' : 'none';
      front.setAttribute('aria-expanded',value ? 'true' : 'false'); front.setAttribute('aria-hidden',value ? 'true' : 'false'); back.setAttribute('aria-hidden',value ? 'false' : 'true');
      if (focus) {
        var pane = byId('view-roster'), top = pane.scrollTop, inside = content.scrollTop, x = window.pageXOffset, y = window.pageYOffset;
        (value ? back : front).focus();
        pane.scrollTop = top; content.scrollTop = inside;
        if (window.pageXOffset !== x || window.pageYOffset !== y) window.scrollTo(x,y);
      }
    }
    function flip(value) {
      if (cardTurns[id]) return;
      cardFaces[id] = value;
      var reduced = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
      var supported = typeof turn.style.webkitAnimationName !== 'undefined' || typeof turn.style.WebkitAnimationName !== 'undefined' || typeof turn.style.animationName !== 'undefined';
      if (!supported || reduced) { face(value,true); return; }
      turn.className = 'collection-turn collection-flipping';
      cardTurns[id] = {swap:window.setTimeout(function () { face(value,true); },160),end:window.setTimeout(function () {
        turn.className = 'collection-turn'; delete cardTurns[id];
      },340)};
    }
    // Anywhere on the back turns the card over, except the controls placed on it.
    turn.onclick = function (event) {
      if (!cardFaces[id]) return;
      for (var el = event.target; el && el !== turn; el = el.parentNode) if (/^(BUTTON|INPUT|SELECT|TEXTAREA|LABEL|OPTION|A)$/.test(el.tagName)) return;
      flip(false);
    };
    face(flipped,false); content.scrollTop = cardScroll[id] || 0;
  }

  function renderRoster() {

    var priorFocus = captureFocus(), oldScroll = parentCardScroll();
    for (var turnId in cardTurns) if (Object.prototype.hasOwnProperty.call(cardTurns,turnId)) cancelCardTurn(turnId);

    var parent = byId('roster'), query = byId('roster-search').value.toLowerCase().replace(/^\s+|\s+$/g, ''), filter = byId('roster-filter').value, sort = byId('roster-sort').value, rows = []; clear(parent);


    rows = state.roster;
    var total = state.rosterTotal == null ? rows.length : state.rosterTotal;
    rosterPage = state.rosterPage || 0;
    var pages = Math.max(1, Math.ceil(total / pageSize)), start = 0, end = rows.length;
    byId('roster-results').textContent = total ? fmt('Showing {first}–{last} of {total} companions', {first: rosterPage * pageSize + 1, last: rosterPage * pageSize + end, total: total}) : tr('No companions match your search.');
    byId('roster-page').textContent = fmt('Page {page} of {total}', {page: rosterPage + 1, total: pages}); byId('roster-prev').disabled = rosterPage === 0; byId('roster-next').disabled = rosterPage >= pages - 1;
    var otherCount = state.otherFactionCount || 0, factionNote = byId('roster-faction-note');
    if (factionNote) {
      if (otherCount > 0 && state.ownerRace) {
        factionNote.style.display = 'block';
        factionNote.textContent = otherCount + ' ' + otherFactionName(state.ownerRace) + (otherCount === 1 ? ' companion' : ' companions') + ' on this account ' + (otherCount === 1 ? 'is' : 'are') + ' hidden while playing an ' + factionName(state.ownerRace) + ' character.';
      } else {
        factionNote.style.display = 'none';
        factionNote.textContent = '';
      }
    }
    var mailPanel = byId('mail-alt-panel'); clear(mailPanel); if (mailTarget) renderMailAlt(mailPanel);
    var filtered = !!(query || filter !== 'all' || (byId('roster-class') && byId('roster-class').value !== 'all') || (byId('roster-rank') && byId('roster-rank').value !== 'all') || (byId('roster-rarity') && byId('roster-rarity').value !== 'all'));
    if (!rows.length) parent.appendChild(node('div', filtered ? tr('No companions match your search. Try another name, class or filter.') : otherCount > 0 && state.ownerRace ? 'No ' + factionName(state.ownerRace) + ' companions yet. Your ' + otherCount + ' ' + otherFactionName(state.ownerRace) + (otherCount === 1 ? ' companion is' : ' companions are') + ' only available on ' + otherFactionName(state.ownerRace) + ' characters. Create or recruit an ' + factionName(state.ownerRace) + ' companion to get started.' : tr('Your roster is empty. Create a companion to get started.'), 'empty'));

    var classSelect = byId('roster-class');
    if (classSelect && classSelect.options.length === 1) {
      var classes = (state.startingClasses || []).concat(state.classes || []).sort(), seenClasses = {};
      for (var k = 0; k < classes.length; k++) if (!seenClasses[classes[k]]) { var option = node('option',label(classes[k])); option.value = classes[k]; classSelect.appendChild(option); seenClasses[classes[k]] = true; }
    }
    for (var r = start; r < end; r++) renderCollectionCard(parent,rows[r]);
    restoreFocus(priorFocus); byId('view-roster').scrollTop = oldScroll; setBusy();
  }

  function parentCardScroll() {
    var content = byId('roster').querySelectorAll('[data-card-scroll]');
    for (var i = 0; i < content.length; i++) cardScroll[content[i].getAttribute('data-card-scroll')] = content[i].scrollTop;
    return byId('view-roster').scrollTop;
  }

  function renderSpacing(parent, bot) {
    if (!bot.rangedSpacing) return;
    var group = node('div', null, 'spacing-controls'), draft = spacingDrafts[bot.id];
    group.appendChild(node('h3', tr('Ranged spacing')));
    function distance(id, text, value, min, max) {
      var row = node('label', text), input = node('input'); input.id = id; input.type = 'number'; input.min = min; input.max = max; input.step = '0.5'; input.value = value; input.disabled = bot.closing || busy; row.htmlFor = id; row.appendChild(input); group.appendChild(row); return input;
    }
    var follow = distance('spacing-owner', 'Follow spread around you (2–12 m)', draft ? draft.follow : bot.ownerSpacing, 2, 12);
    var attack = distance('spacing-attack', 'Distance from enemy while attacking (4–18 m)', draft ? draft.attack : bot.attackSpacing, 4, 18);
    follow.oninput = attack.oninput = function () { spacingDrafts[bot.id] = { follow: follow.value, attack: attack.value }; };
    follow.onchange = follow.oninput; attack.onchange = attack.oninput;
    var save = button(group, tr('Save ranged spacing'), { action: 'spacing' }, bot.closing);
    save.onclick = function () { var f = Number(follow.value), a = Number(attack.value); if (!isFinite(f) || f < 2 || f > 12 || !isFinite(a) || a < 4 || a > 18) { notice(tr('Choose owner spacing 2–12 m and attack spacing 4–18 m.'), true); return; } act({ action: 'spacing', name: bot.name, ownerSpacing: f, attackSpacing: a }); };
    group.appendChild(node('p', tr('Follow spread sets the formation radius; inner Line slots stay closer. Attack distance is capped by usable skill range. A close enemy allows one short retreat, then the companion stands and fights. Combat hazards still take priority.'), 'hint')); parent.appendChild(group);
    draftField(follow,bot,'spacing-owner'); draftField(attack,bot,'spacing-attack');
  }

  // Overview: one framed tile for each area, each leading to the tab that manages it.
  function overviewTile(grid, title, target, section) {
    var tile = node('section', null, 'overview-tile'), head = node('div', null, 'overview-head'); head.appendChild(node('h4', title));
    if (target) localButton(head, tr('Open \u203a'), function () { captureDrafts(); if (section) subTabs[target] = section; botTab = target; renderSelection(true); }, 'overview-open');
    tile.appendChild(head); grid.appendChild(tile); return tile;
  }
  function overviewRow(tile, title, value) {
    var row = node('p', null, 'overview-row'); row.appendChild(node('span', title)); row.appendChild(node('strong', String(value))); tile.appendChild(row);
  }
  function overviewBoard(body, bot) {
    var grid = node('div', null, 'overview-grid'), items = bot.inventory || [], worn = bot.wornCount != null ? bot.wornCount : 0, carried = bot.carriedCount != null ? bot.carriedCount : 0, ready = 0;
    if (bot.wornCount == null || bot.carriedCount == null) { worn = 0; carried = 0; for (var i = 0; i < items.length; i++) { if (items[i].equipped) worn++; else carried++; } }
    for (var q = 0; q < (bot.quests || []).length; q++) if (bot.quests[q].ready) ready++;
    var now = overviewTile(grid, 'Right now', 'activity');
    overviewRow(now, 'Status', bot.closing ? 'Saving and dismissing' : bot.dead ? 'Waiting for resurrection' : label(bot.status));
    overviewRow(now, 'Doing', bot.action ? label(bot.action) : 'Nothing yet'); overviewRow(now, 'Order', label(bot.order));
    var progress = overviewTile(grid, ticketRecruit(bot.growth) ? 'Rarity and rank' : 'Character');
    if (ticketRecruit(bot.growth)) {
      cardTier(progress, 'Gear rarity', bot.growth.rarity); cardTier(progress, 'Combat rank', bot.growth.rank);
      overviewRow(progress, 'Learning XP', bot.growth.needed ? bot.growth.learning + ' / ' + bot.growth.needed : 'Fully trained');
      if (bot.growth.mistakeChance != null) overviewRow(progress, 'Mistake chance', bot.growth.mistakeChance + '%');
    } else { overviewRow(progress, 'Type', bot.characterType || 'Companion'); overviewRow(progress, 'Build', bot.build || 'Automatic'); }
    var gear = overviewTile(grid, 'Equipment', 'equipment', 'profile');
    overviewRow(gear, 'Worn', worn + ' items'); overviewRow(gear, 'Carried', carried + (bot.inventoryLimit ? ' / ' + bot.inventoryLimit : '') + ' items');
    overviewRow(gear, 'Auto-equip', ticketRecruit(bot.growth) ? 'Always on' : bot.gear ? 'On' : 'Off');
    var quests = overviewTile(grid, 'Quests', 'quests', 'journal');
    overviewRow(quests, 'Active', (bot.quests || []).length); overviewRow(quests, 'Ready to turn in', ready); overviewRow(quests, 'Requests', (bot.questions || []).length);
    var combat = overviewTile(grid, 'Combat', 'behavior', 'combat');
    overviewRow(combat, 'Role', label(bot.role)); overviewRow(combat, 'Build', bot.stigmaBuild ? label(bot.stigmaBuild) : bot.build || 'Automatic');
    overviewRow(combat, 'Mistakes this session', bot.mistakes || 0);
    var care = overviewTile(grid, 'Care', 'care', 'maintenance');
    overviewRow(care, 'Spent today', (bot.spent || 0) + (bot.dailyBudget ? ' / ' + bot.dailyBudget : '') + ' Kinah'); overviewRow(care, 'Mail', bot.mailCount || 0);
    body.appendChild(grid);
  }
  function renderBot(parent, bot) {

    var card = node('article', null, 'bot'), header = node('div', null, 'bot-header'), top = node('div', null, 'bot-top'), identity = node('div'); card.setAttribute('data-bot-id', bot.id); headerArt(header,bot); header.appendChild(crest(bot.playerClass, bot.role));

    identity.appendChild(node('p', 'COMPANION / ' + label(bot.role).toUpperCase(), 'eyebrow')); identity.appendChild(node('h3', bot.name)); identity.appendChild(node('p', 'Level ' + bot.level + ' ' + label(bot.playerClass) + ' · ' + originLabel(bot.generated || bot.temporary, bot.world, bot.growth), 'badge')); if (bot.growth) { identity.appendChild(node('p', 'Gear rarity: ' + label(bot.growth.rarity) + ' (permanent) · Combat rank: ' + rankLine(bot.growth), 'badge' + rarityClass(bot.growth))); identity.appendChild(node('p', mistakeLine(bot), 'badge')); } top.appendChild(identity); top.appendChild(node('div', bot.closing ? tr('Saving\u2026') : bot.dead ? tr('Awaiting resurrection') : label(bot.order), 'bot-state')); header.appendChild(top);

    var health = node('div', null, 'vitals'); vitals(health, 'Health', bot.health, 'health'); vitals(health, 'Mana', bot.mana, 'mana'); if (bot.xp != null) vitals(health, 'XP', bot.xp, 'xp'); header.appendChild(health); card.appendChild(header);

    var headerActions = node('div', null, 'bot-header-actions');
    if (bot.generated || bot.temporary) button(headerActions, 'Save ' + originLabel(true, false, bot.growth), { action: 'savebot', name: bot.name }, bot.closing, 'secondary');
    var dismissBtn = button(headerActions, tr('Dismiss'), { action: 'dismiss', name: bot.name }, bot.closing, 'secondary');
    dismissBtn.title = tr('Dismiss this companion from your active party. Saved progress and roster entry are kept.');
    header.appendChild(headerActions);
    var tabs = node('nav', null, 'tabs bot-tabs'), names = [['overview','Overview'],['behavior','Behavior'],['equipment','Equipment'],['mail','Mail'],['quests','Quests'],['care','Care'],['activity','Activity']]; tabs.setAttribute('role', 'tablist'); tabs.setAttribute('aria-label', fmt('{name} details', {name: bot.name}));

    for (var t = 0; t < names.length; t++) (function (name, title) { var tab = localButton(tabs, title, function () { captureDrafts(); botTab = name; renderSelection(true); var selected = byId('bot-tab-' + name); if (selected) selected.focus(); }, botTab === name ? 'selected' : ''); tab.id = 'bot-tab-' + name; tab.setAttribute('role','tab'); tab.setAttribute('aria-controls','bot-content'); tab.setAttribute('aria-selected',botTab === name ? 'true' : 'false'); tab.tabIndex = botTab === name ? 0 : -1; }(names[t][0], names[t][1])); card.appendChild(tabs);

    var body = node('div', null, 'bot-body'); body.id = 'bot-content'; body.setAttribute('role','tabpanel'); body.setAttribute('aria-labelledby','bot-tab-' + botTab); card.appendChild(body);

    if (botTab === 'overview') {

      overviewBoard(body,bot);

      if (bot.ownedProgression) {
        var together = node('div', null, 'role-row'); together.appendChild(node('h3', tr('Level together')));
        together.appendChild(node('p', tr('While alive, nearby, and in your team, this alt catches up to your level and XP progress after combat. Higher levels are kept. Equipment remains earned. A starting class still needs your advanced-class choice.'), 'hint'));
        button(together, bot.levelTogether ? tr('Disable level matching') : tr('Enable level matching'), { action: 'leveltogether', name: bot.name, enabled: !bot.levelTogether }, bot.closing); body.appendChild(together);
      }
      if (bot.ascensionChoices && bot.ascensionChoices.length) {
        var ascend = node('div', null, 'role-row'); ascend.appendChild(node('h3', tr('Choose advanced class')));
        ascend.appendChild(node('p', tr('This is a permanent class choice for your account character. Equipment and earned progress are preserved. Available from level 9.'), 'hint'));
        var advanced = select(ascend, bot.ascensionChoices, bot.ascensionChoices[0]); advanced.id = 'owned-advanced-class'; advanced.setAttribute('aria-label', tr('Advanced class'));
        var ascendButton = localButton(ascend, tr('Confirm advanced class'), function () { act({ action: 'ascend', name: bot.name, playerClass: advanced.value }); }, 'primary');
        ascendButton.disabled = bot.closing || busy || !bot.ascensionReady; body.appendChild(ascend);
      }

      if (bot.mission) { var mission = node('div', null, 'mission'); mission.appendChild(node('p', 'Quest ' + bot.mission + ' \u00b7 ' + label(bot.missionStatus), 'route')); button(mission, tr('Cancel quest mission'), { action: 'mission', name: bot.name, quest: 0 }, bot.closing); body.appendChild(mission); }



      var roleRow = node('div', null, 'role-row'), roleLabel = node('label', tr('Combat role')); roleLabel.htmlFor = 'bot-role'; roleRow.appendChild(roleLabel); var role = select(roleRow, state.roles, bot.role); role.id = 'bot-role'; role.disabled = bot.closing; role.onchange = function () { act({ action: 'role', name: bot.name, role: role.value }); }; body.appendChild(roleRow);

      renderQuestions(body, bot);

    } else if (botTab === 'behavior') {
      var combat = subPanel(body,'combat',tr('Combat behavior'));
      var settings = node('div', null, 'settings control-grid'), flags = [['area','Area attacks'],['supplies','Recovery and build supplies'],['gear','Auto equipment'],['loot','Auto loot']];
      if (ticketRecruit(bot.growth)) flags.splice(2,1);

      for (var f = 0; f < flags.length; f++) button(settings, flags[f][1] + ': ' + (bot[flags[f][0]] ? 'On' : 'Off'), { action: 'setting', name: bot.name, setting: flags[f][0], enabled: !bot[flags[f][0]] }, bot.closing || (flags[f][0] === 'gear' && !bot.temporary), 'setting-card' + (bot[flags[f][0]] ? ' on' : '')); combat.appendChild(settings);
      if (bot.temporary || bot.world) combat.appendChild(node('p',tr('Supply refills spend this companion\'s own Kinah at native replacement prices, within its Care reserve and daily spending limit. If funds run short it keeps the supplies it owns.'),'hint'));
      var automation = subPanel(body,'automation',tr('Quest automation')); automation.className += ' settings control-grid'; var flags = [['questing','Auto quests'],['questCombat','Nearby quest combat'],['partySync','Party completion sync']];
      if (bot.world) { flags = []; automation.appendChild(node('p', tr('World characters manage their own quests and progress automatically.'), 'hint')); }
      for (var f = 0; f < flags.length; f++) button(automation,flags[f][1] + ': ' + (bot[flags[f][0]] ? 'On' : 'Off'),{ action:'setting',name:bot.name,setting:flags[f][0],enabled:!bot[flags[f][0]] },bot.closing,'setting-card' + (bot[flags[f][0]] ? ' on' : ''));
      var spacing = subPanel(body,'spacing',tr('Follow and attack spacing')); renderSpacing(spacing,bot);
      if (!bot.rangedSpacing) spacing.appendChild(node('p',tr('Ranged spacing controls apply to ranged companions. This companion uses its native role spacing.'),'empty-state'));
      if (bot.focus && bot.focus.available) renderFocus(subPanel(body,'focus',tr('Optional activity focus')), bot);

    } else if (botTab === 'equipment') {

      if (bot.inventoryLoaded === false) {
        var loadingBox = subPanel(body, subTabs.equipment || 'profile', tr('Equipment'));
        loadingBox.appendChild(node('p', fmt('Loading equipment for {name}\u2026', {name: bot.name}), 'hint'));
        queueDetailLoad('equip|' + bot.id);
      } else {
        detailLoadKey = '';
        var equipped = [], carried = [];
        for (var i = 0; i < (bot.inventory || []).length; i++) (bot.inventory[i].equipped ? equipped : carried).push(bot.inventory[i]);
        body._builders = {};
        if (bot.temporary && (bot.stigmaBuilds || []).length) {
          subPanel(body,'build',tr('Stigma build'));
          body._builders.build = function (panel) { renderStigmaBuilds(panel, bot); };
        }
        if (bot.loadout) {
          subPanel(body,'saved',tr('Saved gear'));
          body._builders.saved = function (panel) { renderLoadout(panel, bot); };
        }
        subPanel(body,'policy',tr('Equipment rules'));
        body._builders.policy = function (panel) { renderGearPolicy(panel, bot); };

        subPanel(body,'profile',tr('Character equipment'));
        body._builders.profile = function (panel) { renderProfile(panel, bot, equipped); };

        subPanel(body,'inventory',tr('Inventory'));
        body._builders.inventory = function (panel) { renderInventoryPanel(panel, bot, carried); };

        subPanel(body,'transfer',tr('Transfer items'));
        body._builders.transfer = function (panel) {
          if (state && state.ownerBagLoaded === false) {
            panel.removeAttribute('data-built');
            if (!panel.querySelector('.transfer-loading')) panel.appendChild(node('p', tr('Loading your bag\u2026'), 'hint transfer-loading'));
            queueDetailLoad('transfer|' + bot.id);
            return;
          }
          renderTransfer(panel, bot);
        };

        subPanel(body,'warehouse',tr('Private warehouse'));
        body._builders.warehouse = function (panel) {
          if (bot.world) { panel.appendChild(node('p',tr('Independent bots retain ownership of their private warehouse.'),'empty-state')); return; }
          var warehouse = bot.warehouse || [];
          panel.appendChild(node('h3', 'Private warehouse (' + warehouse.length + ' / ' + (bot.warehouseLimit || 0) + ')'));
          panel.appendChild(node('p', bot.warehouseReason || tr('Deposit or withdraw a whole stack outside combat. Items stay owned by this companion.'), 'hint availability-note'));
          if (!warehouse.length) panel.appendChild(node('p', tr('The companion\u2019s private warehouse is empty.'), 'empty'));
          itemGrid(panel,bot,warehouse,'warehouse',tr('Stored items'),renderWarehouseItem);
          var bankable = [];
          for (var d = 0; d < carried.length; d++) if (carried[d].bankable) bankable.push(carried[d]);
          itemGrid(panel,bot,bankable,'bankdeposit',tr('Inventory available to deposit'),function(parent,bot,item) { var row = rawNode('div',null,'item'); itemHeading(row,item); var dep = button(row,tr('Deposit whole stack'),{action:'bankdeposit',name:bot.name,item:item.id},bot.closing || !bot.warehouseAvailable); if (!bot.warehouseAvailable && bot.warehouseReason) dep.title = tr(bot.warehouseReason); parent.appendChild(row); });
        };

        subPanel(body,'legion',tr('Legion storage'));
        body._builders.legion = function (panel) {
          if (bot.world) { panel.appendChild(node('p',tr('Inviting an independent bot does not grant access to its stored possessions.'),'empty-state')); return; }
          var shared = bot.legionStorage || [];
          panel.appendChild(node('h3', 'Legion storage: ' + (bot.legionStorageName || 'No access') + ' (' + shared.length + ' / ' + (bot.legionStorageLimit || 0) + ')'));
          panel.appendChild(node('p', bot.legionStorageReason || tr('Deposit a whole stack outside combat. Deposited items belong to the legion and can be withdrawn by members with native withdrawal rights.'), 'hint availability-note'));
          if (!shared.length) panel.appendChild(node('p', tr('No legion items to display.'), 'empty'));
          itemGrid(panel,bot,shared,'legion',tr('Legion items'),function(parent,bot,item) { var row = rawNode('div',null,'item'); itemHeading(row,item); row.appendChild(node('p',tr('Legion-owned item. Use the native legion warehouse for withdrawals.'),'hint')); parent.appendChild(row); });
          var legionable = [];
          for (var d = 0; d < carried.length; d++) if (carried[d].legionStorable) legionable.push(carried[d]);
          itemGrid(panel,bot,legionable,'legiondeposit',tr('Inventory available to deposit'),function(parent,bot,item) { var row = rawNode('div',null,'item'); itemHeading(row,item); var ldep = button(row,tr('Deposit whole stack to legion'),{action:'legiondeposit',name:bot.name,item:item.id},bot.closing || !bot.legionStorageAvailable); if (!bot.legionStorageAvailable && bot.legionStorageReason) ldep.title = tr(bot.legionStorageReason); parent.appendChild(row); });
        };
      }

    } else if (botTab === 'mail') {
      if (bot.world) { body.appendChild(node('p', tr('World bots retain their private mailbox. Inviting one does not grant access to its mail or money.'), 'hint')); }
      else if (bot.inventoryLoaded === false) {
        body.appendChild(node('p', fmt('Loading mail items for {name}\u2026', {name: bot.name}), 'hint'));
        queueDetailLoad('mail|' + bot.id);
      }
      else {
        detailLoadKey = '';
        var inbox = subPanel(body,'inbox',tr('Inbox')), send = subPanel(body,'send','Send to ' + state.owner);
        var mails = bot.mail || [], locked = bot.closing || !bot.mailAvailable;
        inbox.appendChild(node('h3', 'Mailbox (' + (bot.mailCount || 0) + ')'));
        inbox.appendChild(node('p', bot.mailReason || tr('Use a regular mailbox with your companion. Collected items and Kinah go into its own cube. Requested outgoing mail goes to you and charges native postage.'), 'hint availability-note'));
        button(inbox, tr('Refresh mailbox'), { action: 'maillist', name: bot.name }, locked);
        if (!bot.mailLoaded) inbox.appendChild(node('p', tr('Refresh beside a mailbox to load this companion’s letters.'), 'empty'));
        else if (!mails.length) inbox.appendChild(node('p', tr('The companion’s mailbox is empty.'), 'empty'));
        for (var m = 0; m < mails.length; m++) {
          var letter = mails[m], mailRow = node('div', null, 'item');
          mailRow.appendChild(node('div', letter.title + ' · From ' + letter.sender + (letter.unread ? ' · Unread' : '')));
          mailRow.appendChild(node('p', letter.message, 'detail'));
          if (letter.hasAttachments) mailRow.appendChild(node('p', (letter.item || '') + (letter.kinah ? ' ' + letter.kinah + ' Kinah' : ''), 'detail'));
          button(mailRow, tr('Read'), { action: 'mailread', name: bot.name, object: letter.id }, locked);
          button(mailRow, tr('Collect attachments'), { action: 'mailtake', name: bot.name, object: letter.id }, locked || !letter.hasAttachments);
          button(mailRow, tr('Delete empty letter'), { action: 'maildelete', name: bot.name, object: letter.id }, locked || letter.hasAttachments);
          inbox.appendChild(mailRow);
        }
        send.appendChild(node('h3', 'Request mail to ' + state.owner));
        send.appendChild(node('p', bot.mailSendEnabled ? tr('Choose one whole tradeable, unpacked stack, or a Kinah amount. Native postage is paid by this companion. Equipped items and private world-bot possessions cannot be requested.') : tr('Companion sending is disabled by server configuration; mailbox collection remains available.'), 'hint'));
        var outgoing = (bot.inventory || []).filter(function (item) { return item.mailable; });
        for (var o = 0; o < outgoing.length; o++) {
          var outgoingRow = node('div', null, 'item'); outgoingRow.appendChild(node('div', outgoing[o].name + ' ×' + outgoing[o].count));
          button(outgoingRow, tr('Mail whole stack to me'), { action: 'mailsenditem', name: bot.name, object: outgoing[o].id }, locked || !bot.mailSendEnabled);send.appendChild(outgoingRow);
        }
        var moneyLabel = node('label', tr('Kinah to request')), money = node('input');money.type = 'text';money.inputMode = 'numeric';money.setAttribute('aria-label',tr('Kinah to request'));money.value = '';draftField(money,bot,'mail-kinah');moneyLabel.appendChild(money);send.appendChild(moneyLabel);
        var moneyButton = button(send,tr('Mail Kinah to me'),{},locked || !bot.mailSendEnabled);
        moneyButton.setAttribute('data-action','mailsendkinah');moneyButton.onclick = function () {
          if (!/^[1-9][0-9]{0,18}$/.test(money.value) || money.value.length === 19 && money.value > '9223372036854775807') { notice(tr('Enter a positive whole Kinah amount within the native currency limit.'), true);return; }
          act({ action:'mailsendkinah',name:bot.name,kinah:money.value });
        };
        money.onkeydown = function (event) { if ((event.which || event.keyCode) === 13 && !moneyButton.disabled) { event.preventDefault(); moneyButton.onclick(); } };
      }

    } else if (botTab === 'quests') {
      var journal = subPanel(body,'journal',tr('Quest journal')), requests = subPanel(body,'requests',tr('Catch-up requests')); renderQuestions(requests,bot);

      if (!bot.world) button(journal, 'Nearby quest combat: ' + (bot.questCombat ? 'On' : 'Off'), { action: 'setting', name: bot.name, setting: 'questCombat', enabled: !bot.questCombat }, bot.closing, bot.questCombat ? 'on' : '');

      if (bot.world) journal.appendChild(node('p', tr('This world character manages its own quests. Party orders do not disable its autonomous quest progress.'), 'hint'));
      else journal.appendChild(node('p', tr('When On, the party tackles isolated quest targets within 25 m of you. Tanks lead; healers and support keep their roles. Untouched nearby packs are left for you to pull.'), 'hint'));

      journal.appendChild(node('h3', 'Quest journal (' + bot.quests.length + ')'));

      if (bot.mission) { var missionRow = node('div', null, 'mission'); missionRow.appendChild(node('p', 'Quest ' + bot.mission + ' \u00b7 ' + label(bot.missionStatus))); button(missionRow, tr('Cancel quest mission'), { action: 'mission', name: bot.name, quest: 0 }, bot.closing); journal.appendChild(missionRow); }

      if (!bot.quests.length) journal.appendChild(node('p', tr('Share an eligible quest or enable nearby quests.'), 'empty'));

      var journalStart = pageControls(journal, bot.id, journalPages, bot.quests.length, 4);
      for (var q = journalStart; q < Math.min(bot.quests.length, journalStart + 4); q++) { var row = node('div', null, 'quest'); journal.appendChild(row); renderQuest(row, bot.quests[q]); if (!bot.world && bot.quests[q].missionEligible) button(row, tr('Assign quest mission'), { action: 'mission', name: bot.name, quest: bot.quests[q].id }, bot.closing || bot.dead); }

    } else if (botTab === 'care') {
      renderCare(body, bot);
      if (bot.generated || bot.world) renderBenefits(subPanel(body,'benefits',tr('Benefits earned by this companion')), bot);
      if (bot.giveOnly) renderRecycling(subPanel(body,'recycle',tr('Recycle a ticket recruit')), bot);
    }

    else { body.appendChild(node('h3', tr('Recent activity'))); if (!bot.announcements || !bot.announcements.length) body.appendChild(node('p', tr('Companion announcements will appear here.'), 'empty')); else for (var msg = bot.announcements.length - 1; msg >= 0; msg--) body.appendChild(node('p', bot.announcements[msg], 'activity-row')); }

    parent.appendChild(card); renderSubTabs(body,bot); compactHelp(body); skinSelects(card); setBusy();

  }

  function renderInventoryPanel(panel, bot, carried) {
    panel.appendChild(node('p', tr('Items belong to this companion. Sell junk or individual sellable items directly from here without needing a nearby merchant. Hover for native item details; select a slot for available actions.'), 'hint'));
    var junkItems = [], boxItems = [], junkValue = 0;
    for (var i = 0; i < carried.length; i++) {
      if (carried[i].junk) { junkItems.push(carried[i]); junkValue += Number(carried[i].sellPrice) || 0; }
      if (carried[i].openable) boxItems.push(carried[i]);
    }
    var freeSlots = bot.freeSlots != null ? bot.freeSlots : Math.max(0, (bot.inventoryLimit || 0) - carried.length);
    var toolbar = rawNode('div', null, 'bag-toolbar'), meta = rawNode('div', null, 'bag-toolbar-meta');
    meta.appendChild(rawNode('span', freeSlots + (bot.inventoryLimit != null ? ' / ' + bot.inventoryLimit : '') + ' ' + tr('free slots'), 'status-pill'));
    if (freeSlots < 15) meta.appendChild(rawNode('span', tr('Low-value junk loot is paused below 15 free slots (quest items, upgrades, Kinah and valuables are still looted).'), 'bag-low-note'));
    toolbar.appendChild(meta);
    if (!bot.world) {
      var actions = rawNode('div', null, 'bag-toolbar-actions');
      var sellLabel = junkItems.length > 0
        ? tr('Sell junk') + ' (' + junkItems.length + ' \u00b7 ' + formatNumber(junkValue) + ' Kinah)'
        : tr('Sell junk') + ' (0)';
      var sellBtn = button(actions, sellLabel, { action: 'selljunk', name: bot.name }, bot.closing || bot.dead || !junkItems.length, junkItems.length > 0 ? 'primary small' : 'small');
      sellBtn.title = tr('Sells gray vendor trash and unenhanced non-upgrade gear/accessories directly for Kinah without needing a nearby merchant.');
      var boxLabel = tr('Open reward boxes') + ' (' + boxItems.length + ')';
      var boxBtn = button(actions, boxLabel, { action: 'openboxes', name: bot.name }, bot.closing || bot.dead || !boxItems.length, 'small');
      boxBtn.title = tr('Opens safe reward boxes and pouches while bag space remains.');
      toolbar.appendChild(actions);
    }
    panel.appendChild(toolbar);

    var filterBar = rawNode('div', null, 'bag-filters'), gridHost = rawNode('div', null, 'bag-grid-host');
    var activeFilter = inventoryFilters[bot.id] || 'all';
    if (activeFilter === 'junk' && !junkItems.length) activeFilter = 'all';
    if (activeFilter === 'boxes' && !boxItems.length) activeFilter = 'all';
    inventoryFilters[bot.id] = activeFilter;
    var filterDefs = [
      ['all', tr('All') + ' (' + carried.length + ')', carried],
      ['junk', tr('Junk') + ' (' + junkItems.length + ')', junkItems],
      ['boxes', tr('Reward boxes') + ' (' + boxItems.length + ')', boxItems]
    ];
    var filterButtons = [];
    function drawFiltered(key) {
      inventoryFilters[bot.id] = key;
      for (var fb = 0; fb < filterButtons.length; fb++) {
        var on = filterButtons[fb].key === key;
        filterButtons[fb].el.className = 'small' + (on ? ' on' : '');
        filterButtons[fb].el.setAttribute('aria-pressed', on ? 'true' : 'false');
      }
      var list = carried, heading = 'Inventory (' + carried.length + (bot.inventoryLimit != null ? ' / ' + bot.inventoryLimit : '') + ')';
      if (key === 'junk') { list = junkItems; heading = tr('Safe junk items') + ' (' + junkItems.length + ')'; }
      else if (key === 'boxes') { list = boxItems; heading = tr('Reward boxes') + ' (' + boxItems.length + ')'; }
      clear(gridHost);
      itemGrid(gridHost, bot, list, 'inventory', heading, renderItem);
      if (busy) setBusy();
    }
    for (var f = 0; f < filterDefs.length; f++) (function (def) {
      var btn = localButton(filterBar, def[1], function () { drawFiltered(def[0]); }, 'small' + (activeFilter === def[0] ? ' on' : ''));
      btn.setAttribute('aria-pressed', activeFilter === def[0] ? 'true' : 'false');
      if (def[0] !== 'all' && !def[2].length) btn.disabled = true;
      filterButtons.push({ key: def[0], el: btn });
    }(filterDefs[f]));
    panel.appendChild(filterBar);
    panel.appendChild(gridHost);
    drawFiltered(activeFilter);
  }

  function renderQuestions(parent, bot) {

    var questions = bot.questions || [];

    for (var ask = 0; ask < questions.length; ask++) {

      var question = questions[ask], prompt = node('div', null, 'catch-up'); prompt.appendChild(node('strong', question.name + ' \u00b7 Catch-up request')); prompt.appendChild(node('p', question.reason, 'hint'));

      if (question.prerequisites.length) { var missing = []; for (var m = 0; m < question.prerequisites.length; m++) missing.push(question.prerequisites[m].name); prompt.appendChild(node('p', 'Still needed: ' + missing.join(', '), 'hint')); }

      button(prompt, tr('Yes, I will help'), { action: 'answer', name: bot.name, quest: question.quest, answer: 'yes' }, bot.closing); button(prompt, tr('No, cancel this quest'), { action: 'answer', name: bot.name, quest: question.quest, answer: 'no' }, bot.closing); parent.appendChild(prompt);

    }

  }

  function mapName(place) { return place.mapName || fmt('Map {map}', {map: place.map}); }
  function questName(quest) { return quest.name || fmt('Quest {id}', {id: quest.id}); }
  function coordinates(destination) { return destination.name + ' \u00b7 ' + mapName(destination) + ' \u00b7 X ' + Math.round(destination.x) + ', Y ' + Math.round(destination.y) + ', Z ' + Math.round(destination.z) + (destination.distance == null ? '' : ' \u00b7 ' + fmt('{distance} m from you', {distance: destination.distance})); }
  // Display text only; quest readiness is decided from quest.ready, never from this label.
  function questStatus(quest) { return quest.ready ? tr('Ready to turn in') : quest.status === 'START' ? tr('In progress') : label(quest.status); }
  function canShowOnMap() { return !!(window.AionObject && AionObject.CodexAction); }
  function showOnMap(map, x, y, z) { AionObject.CodexAction('help-location', map, Math.round(x * 100), Math.round(y * 100), Math.round(z * 100)); }

  function renderQuest(parent, quest) {

    parent.appendChild(node('strong', questName(quest) + ' \u00b7 ' + questStatus(quest)));

    parent.appendChild(node('p', quest.guidance || tr('Lead this companion to its quest objective.'), 'hint'));

    var objectives = quest.objectives || [];

    for (var o = 0; o < objectives.length; o++) parent.appendChild(node('p', objectives[o].name + ': ' + objectives[o].current + ' / ' + objectives[o].required, 'route'));

    var destinations = quest.destinations || [];

    for (var d = 0; d < destinations.length; d++) parent.appendChild(node('p', coordinates(destinations[d]), 'route'));

    if (!destinations.length) parent.appendChild(node('p', tr('No known NPC location for this step. Follow your quest journal.'), 'hint'));

  }

  // One line per quest, a page at a time. Journals open once per companion, not once per quest.
  var QUEST_PAGE = 7, questBoard = { page:0, ready:false }, helpBoard = { page:0, open:'', canHelp:null };
  function helpWhere(c) { return c.mapName || 'Unknown map'; }
  function helpFacts(parent, c) {
    if (c.botLevel) parent.appendChild(node('p', 'Level ' + c.botLevel + ' ' + label(c.botClass) + ' \u00b7 Gear rarity ' + label(c.rarity), 'hint'));
    var counts = c.objectives || [];
    for (var i = 0; i < counts.length; i++) parent.appendChild(node('p', counts[i].name + ': ' + counts[i].current + (counts[i].required < 0 ? '' : ' / ' + counts[i].required), 'route'));
    parent.appendChild(node('p', helpWhere(c) + ' \u00b7 X ' + Math.round(c.x) + ', Y ' + Math.round(c.y) + ', Z ' + Math.round(c.z), 'hint'));
  }
  function helpControls(parent, c) {
    var controls = node('div', null, 'actions'), locate = localButton(controls, tr('Show location'), function () { showOnMap(c.map, c.x, c.y, c.z); });
    locate.disabled = !canShowOnMap(); parent.appendChild(controls); return controls;
  }
  function renderHelpRequests() {
    // Several requests at once (owner 8 Nov): one panel per accepted request, each with its own controls.
    var parent = byId('help-requests'), mines = state.helpRequests || (state.helpRequest && state.helpRequest.key ? [state.helpRequest] : []), all = state.helpPosts || [], posts = [], helpable = 0, busyBots = {}, open = [];
    function live(m) { return !!(m && m.key && m.status !== 'CLAIMED' && m.status !== 'ABANDONED'); }
    for (var m = 0; m < mines.length; m++) if (live(mines[m])) { open.push(mines[m]); busyBots[mines[m].bot] = true; }
    var limit = state.helpMax || 1, full = open.length >= limit; clear(parent);
    function redraw() { keepScroll(renderHelpRequests); }
    for (var i = 0; i < all.length; i++) if (!busyBots[all[i].bot]) { posts.push(all[i]); if (all[i].eligible) helpable++; }
    var board = node('div', null, 'quest-board help-board'), head = node('div', null, 'quest-board-head'), reward = (mines[0] && mines[0].reward) || (posts[0] && posts[0].reward) || '';
    head.appendChild(node('h3', tr('Help requests') + (open.length ? ' (' + open.length + '/' + limit + ')' : ''))); board.appendChild(head); parent.appendChild(board);
    board.appendChild(node('p', fmt("Accept a world companion's request to join their party automatically. You can help up to {limit} at once. {reward}", {limit: limit, reward: reward}), 'hint'));
    mines.forEach(function (mine) {
      if (!mine || !mine.key) return;
      var active = live(mine), panel = node('div', null, 'help-mine'), title = node('div', null, 'help-mine-head');
      title.appendChild(node('strong', mine.botName + ' \u00b7 ' + mine.need)); title.appendChild(node('span', label(mine.status))); panel.appendChild(title);
      helpFacts(panel, mine);
      var controls = helpControls(panel, mine);
      if (active) {
        button(controls, tr('Track'), { action:'helptrack', key:mine.key }, !mine.myCharacter || !(window.AionObject && AionObject.HelpRequestTrack));
        button(controls, tr('Collect reward'), { action:'helpclaim', key:mine.key }, mine.status !== 'COMPLETE');
        localButton(controls, tr('Abandon request'), function () { helpAbandon = mine.key; redraw(); }, 'quiet');
        if (helpAbandon === mine.key) {
          button(controls, tr('Confirm abandon'), { action:'helpabandon', key:mine.key }, false, 'danger');
          localButton(controls, tr('Cancel'), function () { helpAbandon = ''; redraw(); }, 'secondary');
        }
        if (!mine.myCharacter) panel.appendChild(node('p', tr('Track this request on the character that accepted it.'), 'hint'));
        if (mine.status === 'REVISED' || mine.status === 'CANCELLED' || mine.status === 'RESOLVED') panel.appendChild(node('p', tr('This request ended or changed. Credit you already earned stays, but no partial reward is paid.'), 'hint'));
      }
      board.appendChild(panel);
    });
    if (!posts.length) { board.appendChild(node('p', tr('No world companions need help right now. An accepted request stays saved when its listing ends.'), 'hint')); return; }
    var canHelp = helpBoard.canHelp === null ? helpable > 0 : helpBoard.canHelp && helpable > 0;
    var filters = node('div', null, 'quest-filters');
    function filter(text, value) { var choice = localButton(filters, text, function () { helpBoard.canHelp = value; helpBoard.page = 0; redraw(); }, canHelp === value ? 'on' : ''); if (value && !helpable) choice.disabled = true; }
    filter(fmt('All {count}', {count: posts.length}), false); filter(fmt('Can help {count}', {count: helpable}), true); head.appendChild(filters);
    var shown = posts.filter(function (c) { return !canHelp || c.eligible; });
    var pages = Math.max(1, Math.ceil(shown.length / QUEST_PAGE)); helpBoard.page = Math.min(helpBoard.page, pages - 1);
    var first = helpBoard.page * QUEST_PAGE, table = node('div', null, 'quest-table'), titles = node('div', null, 'quest-line help-line quest-titles');
    titles.appendChild(node('span', tr('Companion'))); titles.appendChild(node('span', tr('Request'))); titles.appendChild(node('span', tr('Where'))); titles.appendChild(node('span', tr('Level'))); table.appendChild(titles);
    shown.slice(first, first + QUEST_PAGE).forEach(function (c) {
      var key = String(c.bot), open = helpBoard.open === key, line = node('div', null, 'quest-line help-line t' + summonTier(c.rarity) + (c.eligible ? '' : ' locked'));
      var name = node('strong', c.botName), need = node('span', c.need), levels = node('span', 'Lv ' + c.minLevel + '-' + c.maxLevel + (c.eligible ? '' : ', you are ' + c.level));
      name.title = 'Gear rarity ' + label(c.rarity); need.title = c.need;
      line.appendChild(name); line.appendChild(need); line.appendChild(node('span', helpWhere(c))); line.appendChild(levels);
      localButton(line, open ? tr('Hide') : tr('Details'), function () { helpBoard.open = open ? '' : key; redraw(); }, 'small quest-show');
      table.appendChild(line);
      if (!open) return;
      var more = node('div', null, 'help-detail'); helpFacts(more, c);
      var actions = helpControls(more, c);
      button(actions, tr('Accept request'), { action:'helpaccept', bot:c.bot }, !c.eligible || full, 'primary');
      if (full) more.appendChild(node('p', 'You are helping ' + open.length + ' companions already. Finish or abandon one first.', 'hint'));
      table.appendChild(more);
    });
    board.appendChild(table);
    if (pages > 1) {
      var pager = node('div', null, 'quest-pager');
      var back = localButton(pager, tr('\u2039 Previous'), function () { helpBoard.page--; redraw(); }); back.disabled = helpBoard.page === 0;
      pager.appendChild(node('span', (first + 1) + '\u2013' + Math.min(first + QUEST_PAGE, shown.length) + ' of ' + shown.length));
      var next = localButton(pager, tr('Next \u203a'), function () { helpBoard.page++; redraw(); }); next.disabled = helpBoard.page >= pages - 1;
      board.appendChild(pager);
    }
  }

  function renderOverview() {
    var parent = byId('quest-overview'), groups = {}, order = []; clear(parent);
    if (!state.active.length) { parent.appendChild(node('div', tr('Recruit companions to track their quests together.'), 'empty')); return; }
    var body = node('div', null, 'quest-board'); parent.appendChild(body);
    var head = node('div', null, 'quest-board-head'); head.appendChild(node('h3', tr('Party quest tracker'))); body.appendChild(head);
    var journals = node('div', null, 'quest-journals'); journals.appendChild(node('span', tr('Open journal')));
    for (var j = 0; j < state.active.length; j++) (function (bot) { localButton(journals, bot.name, function () { openBot(bot.id, 'quests'); }, 'quest-member'); }(state.active[j]));
    body.appendChild(journals);
    for (var a = 0; a < state.active.length; a++) if ((state.active[a].questions || []).length) { var requestRow = node('div', null, 'catch-up'), asking = state.active[a]; requestRow.appendChild(node('strong', asking.name + ' \u00b7 ' + catchUpCount(asking.questions.length))); (function (id) { localButton(requestRow, tr('Review requests'), function () { openBot(id, 'quests'); }); }(asking.id)); body.appendChild(requestRow); }
    for (var b = 0; b < state.active.length; b++) {
      var bot = state.active[b];
      for (var q = 0; q < bot.quests.length; q++) {
        var quest = bot.quests[q], key = String(quest.id);
        if (!groups[key]) { groups[key] = { quest: quest, total: 0, ready: 0, states: {}, place: null, placeReady: false, bot: bot.id }; order.push(key); }
        var group = groups[key], status = questStatus(quest);
        group.total++; if (quest.ready) group.ready++;
        group.states[status] = (group.states[status] || 0) + 1;
        // A companion ready to turn in decides where the party goes next.
        var destinations = quest.destinations || []; if (destinations.length && (!group.place || (quest.ready && !group.placeReady))) { group.place = destinations[0]; group.placeReady = quest.ready; group.bot = bot.id; }
      }
    }
    if (!order.length) { body.appendChild(node('p', tr('Companion quests will appear here as they are accepted.'), 'hint')); return; }
    var readyCount = order.filter(function (k) { return groups[k].ready > 0; }).length;
    if (!readyCount) questBoard.ready = false;
    var filters = node('div', null, 'quest-filters');
    function filter(text, ready) { var choice = localButton(filters, text, function () { questBoard.ready = ready; questBoard.page = 0; renderOverview(); }, questBoard.ready === ready ? 'on' : ''); if (ready && !readyCount) choice.disabled = true; }
    filter('All ' + order.length, false); filter('Ready to turn in ' + readyCount, true); head.appendChild(filters);
    var shown = order.filter(function (k) { return !questBoard.ready || groups[k].ready > 0; });
    shown.sort(function (x, y) { return (groups[y].ready > 0) - (groups[x].ready > 0) || String(groups[x].quest.name).localeCompare(String(groups[y].quest.name)); });
    var pages = Math.max(1, Math.ceil(shown.length / QUEST_PAGE)); questBoard.page = Math.min(questBoard.page, pages - 1);
    var first = questBoard.page * QUEST_PAGE, table = node('div', null, 'quest-table'), titles = node('div', null, 'quest-line quest-titles');
    titles.appendChild(node('span', tr('Quest'))); titles.appendChild(node('span', tr('Progress'))); titles.appendChild(node('span', tr('Where to go'))); table.appendChild(titles);
    shown.slice(first, first + QUEST_PAGE).forEach(function (k) {
      var entry = groups[k], line = node('div', null, 'quest-line' + (entry.ready ? ' ready' : '')), parts = [];
      for (var name in entry.states) if (Object.prototype.hasOwnProperty.call(entry.states, name)) parts.push(name + ' ' + entry.states[name] + '/' + entry.total);
      line.appendChild(node('strong', questName(entry.quest))); line.appendChild(node('span', parts.join(' \u00b7 ')));
      if (entry.place) {
        var where = node('span', entry.place.name + ' \u00b7 ' + mapName(entry.place)); where.title = coordinates(entry.place); line.appendChild(where);
        var show = localButton(line, tr('Show'), function () { showOnMap(entry.place.map, entry.place.x, entry.place.y, entry.place.z); }, 'small quest-show'); show.disabled = !canShowOnMap();
      } else localButton(line, tr('See quest journal'), function () { openBot(entry.bot, 'quests'); }, 'quest-link');
      table.appendChild(line);
    });
    body.appendChild(table);
    if (pages > 1) {
      var pager = node('div', null, 'quest-pager');
      var back = localButton(pager, tr('\u2039 Previous'), function () { questBoard.page--; renderOverview(); }); back.disabled = questBoard.page === 0;
      pager.appendChild(node('span', (first + 1) + '\u2013' + Math.min(first + QUEST_PAGE, shown.length) + ' of ' + shown.length));
      var next = localButton(pager, tr('Next \u203a'), function () { questBoard.page++; renderOverview(); }); next.disabled = questBoard.page >= pages - 1;
      body.appendChild(pager);
    }
  }

  // Stigma builds (config/playerbots/stigma-builds.properties): the chosen build's Stigmas are equipped first, out of combat.
  // Item transfer: your bag on the left, the companion's on the right; one whole stack or a Kinah amount per move.
  var keepNotice = false, transferPick = {}, pendingTransfer = null, pendingTransferTimer = null, pendingRecycle = null, recycleTimer = null, recyclePoll = null, recycleSource = null, mailTarget = null;
  function bagGrid(parent, title, items, key, onSelect) {
    var box = rawNode('section', null, 'bag'), grid = rawNode('div', null, 'cube-grid');
    box.appendChild(node('h3', title));
    var frag = document.createDocumentFragment(), byItemId = {}, selectedTile = null, picked = null;
    for (var i = 0; i < items.length; i++) {
      var item = items[i], idStr = String(item.id), isSel = String(transferPick[key]) === idStr;
      var cell = document.createElement('div'); cell.className = 'cube-cell';
      var tile = document.createElement('button'); tile.className = isSel ? 'cube-slot selected' : 'cube-slot';
      cell.appendChild(itemIcon(item, 'cube-icon')); tile.type = 'button'; tile.setAttribute('data-local-control', 'true'); tile.setAttribute('data-item-id', idStr);
      tile.title = nativeItemLink(item) || item.name; tile.setAttribute('aria-label', item.name + ', ' + item.count);
      if (item.count > 1) tile.appendChild(rawNode('span', item.count, 'stack-count'));
      cell.appendChild(tile); frag.appendChild(cell);
      byItemId[idStr] = { item: item, tile: tile };
      if (isSel) { selectedTile = tile; picked = item; }
    }
    if (items.length) grid.appendChild(frag);
    else grid.appendChild(node('p', tr('Nothing tradeable here.'), 'empty-cube'));
    box.appendChild(grid);
    var pickLine = rawNode('p', picked ? picked.name + ' \u00d7' + picked.count : tr('Select a stack to move it.'), 'bag-pick');
    box.appendChild(pickLine);
    grid.onclick = function (event) {
      var target = event && event.target;
      while (target && target !== grid && target.className.indexOf('cube-slot') === -1) target = target.parentNode;
      if (!target || target === grid) return;
      var entry = byItemId[target.getAttribute('data-item-id')];
      if (!entry) return;
      if (selectedTile === entry.tile) {
        selectedTile.className = 'cube-slot';
        selectedTile = null; picked = null; transferPick[key] = null;
      } else {
        if (selectedTile) selectedTile.className = 'cube-slot';
        selectedTile = entry.tile; selectedTile.className = 'cube-slot selected';
        picked = entry.item; transferPick[key] = entry.item.id;
      }
      pickLine.textContent = picked ? picked.name + ' \u00d7' + picked.count : tr('Select a stack to move it.');
      if (onSelect) onSelect(picked);
    };
    parent.appendChild(box); return picked;
  }
  function kinahField(parent, id, text) {
    var row = node('label', text), input = node('input'); input.id = id; input.type = 'text'; input.setAttribute('inputmode', 'numeric'); input.placeholder = '0';
    row.appendChild(input); parent.appendChild(row); return input;
  }
  function wholeKinah(input) { return /^[1-9][0-9]{0,18}$/.test(input.value) ? input.value : null; }
  function renderTransfer(parent, bot) {
    if (bot.world) { parent.appendChild(node('p', tr('Invited world bots keep their own items.'), 'empty-state')); return; }
    var ids = (state.movable || {})[bot.name] || [], theirs = [], ownKey = 'own', botKey = 'bot' + bot.id;
    for (var i = 0; i < (bot.inventory || []).length; i++) if (ids.indexOf(bot.inventory[i].id) !== -1) theirs.push(bot.inventory[i]);
    parent.appendChild(node('p', bot.giveOnly ? 'Give a whole tradeable stack or Kinah to ' + bot.name + ' outside combat. Ticket recruits keep what you give them.' : 'Move a whole tradeable stack or Kinah between you and ' + bot.name + ', anywhere outside combat. Equipped, soul-bound and quest items stay where they are.', 'hint'));
    var layout = node('div', null, 'transfer'), mine = null, picked = null, give = null, take = null;
    mine = bagGrid(layout, 'Your bag', state.ownerBag || [], ownKey, function (item) { mine = item; if (give) give.disabled = busy || !mine || bot.closing; });
    var middle = node('div', null, 'transfer-arrows');
    give = button(middle, tr('Give \u2192'), { action: 'transfer', name: bot.name, direction: 'give', item: mine ? mine.id : 0 }, !mine || bot.closing, 'primary');
    layout.appendChild(middle);
    picked = bagGrid(layout, bot.name + '\u2019s bag', theirs, botKey, function (item) { picked = item; if (take) take.disabled = busy || !picked || bot.closing || bot.giveOnly; });
    take = button(middle, tr('\u2190 Take'), { action: 'transfer', name: bot.name, direction: 'take', item: picked ? picked.id : 0 }, !picked || bot.closing || bot.giveOnly, 'primary');
    give.onclick = function () { if (!mine) return; pendingTransferPick = { key: ownKey, item: mine.id }; act({ action: 'transfer', name: bot.name, direction: 'give', item: mine.id }); };
    take.onclick = function () { if (!picked) return; pendingTransferPick = { key: botKey, item: picked.id }; act({ action: 'transfer', name: bot.name, direction: 'take', item: picked.id }); };
    parent.appendChild(layout);
    if (bot.giveOnly) parent.appendChild(node('p', tr('Ticket companions keep their items and Kinah. Giving is permanent.'), 'hint'));
    var money = node('div', null, 'transfer-kinah'), amount = kinahField(money, 'transfer-kinah-' + bot.id, 'Kinah (you have ' + (state.ownerKinah || 0) + ')');
    var giveK = button(money, tr('Give Kinah \u2192'), {}, bot.closing), takeK = button(money, tr('\u2190 Take Kinah'), {}, bot.closing || bot.giveOnly);
    giveK.onclick = function () { var k = wholeKinah(amount); if (!k) { notice(tr('Enter a whole Kinah amount.'), true); return; } act({ action: 'transfer', name: bot.name, direction: 'give', kinah: k }); };
    takeK.onclick = function () { var k = wholeKinah(amount); if (!k) { notice(tr('Enter a whole Kinah amount.'), true); return; } act({ action: 'transfer', name: bot.name, direction: 'take', kinah: k }); };
    amount.onkeydown = function (event) { if ((event.which || event.keyCode) === 13 && !giveK.disabled) { event.preventDefault(); giveK.onclick(); } };
    draftField(amount, bot, 'transfer-kinah'); parent.appendChild(money);
    if (bot.giveOnly) renderCompanionTransfer(parent, bot);
  }
  function renderCompanionTransfer(parent, bot) {
    var allowed = (state.companionMovable || {})[bot.name];
    if (!allowed) return;
    var panel = node('section', null, 'control-panel'), items = [], targets = [];
    panel.appendChild(node('h3', tr('Give to another ticket recruit')));
    panel.appendChild(node('p', tr('Move one eligible whole stack between your active ticket recruits. Equipped, bound, saved-loadout and protected quest or crafting items stay with their current companion.'), 'hint'));
    for (var i = 0; i < (bot.inventory || []).length; i++) if (allowed.indexOf(bot.inventory[i].id) !== -1) items.push(bot.inventory[i]);
    for (var n = 0; n < state.active.length; n++) {
      var candidate = state.active[n];
      if (candidate.id !== bot.id && !candidate.closing && Object.prototype.hasOwnProperty.call(state.companionMovable || {}, candidate.name)) targets.push(candidate.name);
    }
    var picked = null, send = null;
    picked = bagGrid(panel, bot.name + '\u2019s transferable items', items, 'collection' + bot.id, function (item) { picked = item; if (send) send.disabled = busy || bot.closing || !picked; });
    if (!targets.length) panel.appendChild(node('p', tr('Recruit another ticket companion from this account to receive items.'), 'hint'));
    else {
      var targetLabel = node('label', tr('Receiving ticket recruit')); panel.appendChild(targetLabel);
      var target = select(panel, targets, targets[0]);
      target.id = 'companion-transfer-target-' + bot.id; targetLabel.htmlFor = target.id;
      draftField(target, bot, 'companion-transfer-target');
      send = localButton(panel, tr('Give selected stack'), function () {
        if (!picked) return;
        pendingTransferPick = { key: 'collection' + bot.id, item: picked.id };
        act({action:'companiontransfer',name:bot.name,target:target.value,item:picked.id});
      }, 'primary');
      send.disabled = busy || bot.closing || !picked;
    }
    parent.appendChild(panel);
  }
  function renderMailAlt(parent) {
    var panel = node('section', null, 'mail-alt'), head = node('div', null, 'preset-head');
    head.appendChild(node('h4', 'Mail items to ' + mailTarget));
    head.appendChild(node('span', tr('Express mail: arrives in their mailbox at once; normal postage applies'), 'preset-meta'));
    var actions = node('div', null, 'preset-actions'); localButton(actions, tr('Close'), function () { mailTarget = null; renderRoster(); }, 'quiet small'); head.appendChild(actions);
    panel.appendChild(head);
    if (state && state.ownerBagLoaded === false) {
      panel.appendChild(node('p', tr('Loading your bag\u2026'), 'hint'));
      parent.appendChild(panel);
      queueDetailLoad('mailalt|' + mailTarget);
      return;
    }
    var picked = null, send = null;
    picked = bagGrid(panel, 'Your bag', state.ownerBag || [], 'mail', function (item) { picked = item; if (send) send.disabled = busy || !picked; });
    send = button(panel, tr('Mail this stack'), {}, !picked, 'primary');
    send.onclick = function () { if (!picked) return; pendingTransferPick = { key: 'mail', item: picked.id }; act({ action: 'sendalt', alt: mailTarget, item: picked.id }); };
    var money = node('div', null, 'transfer-kinah'), amount = kinahField(money, 'mail-alt-kinah', 'Kinah (you have ' + (state.ownerKinah || 0) + ')');
    var sendK = button(money, tr('Mail Kinah'), {}, false); sendK.onclick = function () { var k = wholeKinah(amount); if (!k) { notice(tr('Enter a whole Kinah amount.'), true); return; } act({ action: 'sendalt', alt: mailTarget, kinah: k }); };
    amount.onkeydown = function (event) { if ((event.which || event.keyCode) === 13 && !sendK.disabled) { event.preventDefault(); sendK.onclick(); } };
    panel.appendChild(money); parent.appendChild(panel);
  }

  var stoneOpen = {}, loadoutOpen = {}, loadoutAuto = false;
  function renderStigmaBuilds(parent, bot) {
    var builds = bot.stigmaBuilds || []; if (!bot.temporary || !builds.length) return;
    var box = node('section', null, 'stigma-builds');
    box.appendChild(node('p', tr('Your companion swaps to the chosen build the next time it is out of combat.'), 'hint'));
    // Automatic is a default, not a build to compare: one line above the choices.
    var automatic = node('div', null, 'build-auto' + ((bot.stigmaBuild || 'AUTO') === 'AUTO' ? ' active' : ''));
    automatic.appendChild(node('strong', tr('Automatic'))); automatic.appendChild(node('span', tr('Chooses Stigmas for the companion’s combat role.')));
    if ((bot.stigmaBuild || 'AUTO') === 'AUTO') automatic.appendChild(node('em', tr('In use'), 'status-pill'));
    else button(automatic, tr('Use automatic'), { action: 'stigmabuild', name: bot.name, build: 'AUTO' }, bot.closing, 'small');
    box.appendChild(automatic);
    var choices = builds;
    for (var i = 0; i < choices.length; i++) (function (build) {
      var active = (bot.stigmaBuild || 'AUTO') === build.key, card = node('div', null, 'build-card' + (active ? ' active' : ''));
      card.appendChild(node('strong', build.name)); card.appendChild(node('p', build.text, 'hint'));
      var buttons = node('div', null, 'build-actions'), stones = node('div', null, 'build-stones'); stones.style.display = stoneOpen[build.key] ? 'block' : 'none';
      for (var n = 0; n < build.stigmas.length; n++) { var stone = node('span', build.stigmas[n], 'build-stone' + (n < 6 ? ' core' : '')); stones.appendChild(stone); }
      if (build.stigmas.length) {
        card.appendChild(stones);
        var toggle = localButton(buttons, (stoneOpen[build.key] ? 'Hide' : 'Show') + ' stones', function () { stoneOpen[build.key] = !stoneOpen[build.key]; stones.style.display = stoneOpen[build.key] ? 'block' : 'none'; toggle.textContent = (stoneOpen[build.key] ? 'Hide' : 'Show') + ' stones'; }, 'build-toggle small');
      }
      if (build.savedStages) card.appendChild(node('p', 'Saved equipment: ' + build.savedStages + (build.savedStages === 1 ? ' level range' : ' level ranges'), 'hint'));
      if (active) buttons.appendChild(node('span', tr('In use'), 'status-pill'));
      else button(buttons, tr('Use this build'), { action: 'stigmabuild', name: bot.name, build: build.key }, bot.closing, 'primary small');
      card.appendChild(buttons); box.appendChild(card);
    }(choices[i]));
    parent.appendChild(box);
  }

  var LOADOUT_STATUS = { SAVED: 'Saved', HELD: 'Not usable now', MISSING: 'Item gone', GAP: 'Gap', AUTO: 'Automatic' };
  function loadoutNote(row) {
    var goal = row.target ? row.source + (row.moreSources ? ' (+' + row.moreSources + ' more)' : '') + '.' + (row.usableAt ? ' Usable at level ' + row.usableAt + '.' : '') + (row.market ? ' Also tradable on the Central Market.' : '') : '';
    if (row.status === 'HELD') return row.saved + ' is held but cannot be worn at this level or with this weapon choice. Wearing the best fallback.';
    if (row.status === 'MISSING') return row.saved + ' is no longer owned. Wearing the best fallback. ' + (row.target ? 'Goal: ' + goal : 'No recorded source to plan from.');
    if (row.status === 'GAP') return goal;
    if (row.status === 'SAVED' && row.saved !== row.worn) return 'Putting on ' + row.saved + ' when out of combat.';
    return '';
  }
  function renderLoadout(parent, bot) {
    var plan = bot.loadout; if (!plan) return;
    var box = node('section', null, 'loadout-plan'); box.appendChild(node('h3', plan.build + ' equipment, levels ' + plan.from + '–' + plan.to));
    box.appendChild(node('p', (ticketRecruit(bot.growth) ? 'Equipment is automatic, up to ' + label(bot.growth.rarity) + ' gear rarity. ' : '') + 'Saved items are worn instead of automatic picks. Click a row for its goal and source.', 'hint'));
    if (!bot.gear) box.appendChild(node('p', tr('Auto equipment is Off, so saved items are not put on until you turn it On.'), 'hint'));
    if (!plan.ready) box.appendChild(node('p', tr('Item sources are still loading. Gaps appear shortly.'), 'hint'));
    var stages = node('div', null, 'loadout-stages'), current = 0, i;
    for (i = 0; i < plan.stages.length; i++) {
      var stage = plan.stages[i]; if (stage.current) current = stage.saved;
      stages.appendChild(node('span', stage.from + (stage.to > stage.from ? '–' + stage.to : '') + (stage.saved ? ' · ' + stage.saved : ''), 'loadout-stage' + (stage.current ? ' current' : '') + (stage.saved ? ' saved' : '')));
    }
    box.appendChild(stages);
    var actions = node('div', null, 'loadout-actions'); box.appendChild(actions);
    button(actions, tr('Save worn gear for this level range'), { action: 'loadoutsave', name: bot.name }, bot.closing, 'primary small');
    if (current) button(actions, tr('Clear saved gear for this level range'), { action: 'loadoutclear', name: bot.name }, bot.closing, 'quiet small');
    var automatic = [];
    for (i = 0; i < plan.rows.length; i++) (function (index) {
      var row = plan.rows[index], line = node('div', null, 'loadout-row ' + row.status.toLowerCase()), text = loadoutNote(row);
      if (row.status === 'AUTO') { automatic.push(line); line.style.display = loadoutAuto ? 'block' : 'none'; }
      line.appendChild(node('span', LOADOUT_STATUS[row.status], 'status-pill'));
      line.appendChild(node('span', row.slot, 'loadout-slot')); line.appendChild(node('span', (row.worn || 'Empty') + (row.target ? ' \u2192 ' + row.target : ''), 'loadout-worn'));
      if (text) {
        var note = node('p', text, 'hint'); if (row.sourceDetail) note.title = row.sourceDetail;
        note.style.display = loadoutOpen[index] ? 'block' : 'none'; line.className += ' expandable'; line.setAttribute('role', 'button'); line.setAttribute('tabindex', '0');
        line.onclick = function () { loadoutOpen[index] = !loadoutOpen[index]; note.style.display = loadoutOpen[index] ? 'block' : 'none'; };
        line.appendChild(note);
      }
      box.appendChild(line);
    }(i));
    if (automatic.length) {
      var more = localButton(box, (loadoutAuto ? 'Hide ' : 'Show ') + automatic.length + ' automatic slots', function () {
        loadoutAuto = !loadoutAuto; for (var a = 0; a < automatic.length; a++) automatic[a].style.display = loadoutAuto ? 'block' : 'none';
        more.textContent = (loadoutAuto ? 'Hide ' : 'Show ') + automatic.length + ' automatic slots';
      }, 'loadout-more');
    }
    parent.appendChild(box);
  }

  function renderGearPolicy(parent, bot) {

    var body = node('div', null, 'gear-policy'); parent.appendChild(body);
    var rollOptions = ['PASS', 'AFTER_PASS', 'UPGRADES', 'ALL'];
    var rollHint = tr('After Pass waits for players: passes if any player rolls, or rolls Need on class items if all players pass.');

    if (!bot.temporary || ticketRecruit(bot.growth)) {
      body.appendChild(node('p', ticketRecruit(bot.growth) ? 'Ticket recruit: equipment is automatic, up to ' + label(bot.growth.rarity) + ' gear rarity.' : bot.world ? tr('Independent bot: equipment comes from its own earned loot, quests and native shops. Private ownership and progression stay with this bot.') : tr('Player-owned alt: automatic equipment, build and Stigma management are disabled. Your existing setup is preserved; you can equip items manually below.'), 'hint'));
      var rollRow = node('label', tr('Party dice rolls')), rollSelect = select(rollRow, rollOptions, bot.gearRolls || 'UPGRADES');
      rollSelect.disabled = bot.closing; draftField(rollSelect, bot, 'gear-rolls'); body.appendChild(rollRow);
      body.appendChild(node('p', rollHint, 'hint'));
      var saveRolls = button(body, tr('Save dice rolls'), { action: 'gearrolls', name: bot.name }, bot.closing);
      saveRolls.onclick = function () { act({ action: 'gearrolls', name: bot.name, rolls: rollSelect.value }); };
      return;
    }

    body.appendChild(node('p', (bot.build || 'Temporary Bot') + '. Automatic native skills and Stigmas follow your role and level. Catch-up gear is checked every level, up to its permanent gear rarity. Only replaced system-generated gear is retired, and never an item saved in a build; earned equipment stays in your inventory.', 'hint'));

    button(body, 'Auto equipment: ' + (bot.gear ? 'On' : 'Off'), { action: 'setting', name: bot.name, setting: 'gear', enabled: !bot.gear }, bot.closing, bot.gear ? 'on' : '');

    var fields = {};

    function choice(key, title, options, value) { var row = node('label', title); fields[key] = select(row, options, value); fields[key].disabled = bot.closing; draftField(fields[key],bot,'gear-' + key); body.appendChild(row); }

    choice('mode', 'How equipment is gained', ['EARNED', 'STARTER', 'GENERATED'], bot.gearMode || 'EARNED');

    body.appendChild(node('p', tr('Earned: loot, quest rewards and optional real shops. Starter: generates gear for empty slots once, then progresses through the game. Generated: adds useful level-appropriate upgrades automatically. Existing equipment is kept. Auto equipment must be On.'), 'hint'));

    choice('profile', 'Equipment priority (independent of combat role)', ['AUTO', 'TANK', 'HEALER', 'DAMAGE', 'SUPPORT'], bot.gearProfile || 'AUTO');

    choice('quality', 'Maximum generated quality', ['COMMON', 'RARE', 'LEGEND', 'UNIQUE', 'EPIC', 'MYTHIC'], bot.gearQuality || 'LEGEND');

    choice('weapon', 'Preferred weapon', ['AUTO', 'SWORD', '2H_SWORD', 'DAGGER', 'MACE', 'ORB', 'SPELLBOOK', 'POLEARM', 'STAFF', 'BOW', 'HARP', 'GUN', 'CANNON', 'KEYBLADE'], bot.gearWeapon || 'AUTO');

    choice('rolls', 'Party dice rolls', rollOptions, bot.gearRolls || 'UPGRADES');

    body.appendChild(node('p', rollHint, 'hint'));

    choice('vendors', 'Buy equipment upgrades at nearby shops', ['false', 'true'], String(!!bot.gearVendors));

    function input(key, title, value) { var row = node('label', title); fields[key] = node('input'); fields[key].type = 'text'; fields[key].value = value; fields[key].disabled = bot.closing; draftField(fields[key],bot,'gear-' + key); row.appendChild(fields[key]); body.appendChild(row); }

    input('level', 'Generated item level limit (0 follows your level, up to the bot\u2019s level)', bot.gearLevel || 0);

    input('threshold', 'Upgrade score ratio (1.1 requires a 10% improvement)', bot.gearThreshold == null ? 1.1 : bot.gearThreshold);

    body.appendChild(node('p', 'Current generated level ceiling: ' + (bot.gearTargetLevel || bot.level) + '. Uses normal class, mastery, faction and equipment rules. Shop purchases share the Care reserve and daily budget; Kinah bids are always passed. Generated items are protected from automatic extraction.', 'hint'));

    var save = button(body, tr('Save equipment choices'), {action:'gearpolicy',name:bot.name}, bot.closing); save.onclick = function () { var request = { action: 'gearpolicy', name: bot.name }; for (var key in fields) if (fields.hasOwnProperty(key)) request[key] = fields[key].value; act(request); };

  }

  function renderFocus(parent, bot) {
    var focus = bot.focus;
    parent.appendChild(node('p', focus.scope, 'hint'));
    var focusLabel = node('label', tr('Activity priority')), choice = node('select'); choice.id = 'focus-' + bot.id; focusLabel.htmlFor = choice.id;
    for (var i = 0; i < focus.choices.length; i++) { var option = node('option', focus.choices[i].name); option.value = focus.choices[i].id; choice.appendChild(option); }
    choice.value = focus.selected; parent.appendChild(focusLabel); parent.appendChild(choice); draftField(choice, bot, 'focus-choice');
    var professionLabel = node('label', tr('Profession')), profession = node('select'); profession.id = 'focus-profession-' + bot.id; professionLabel.htmlFor = profession.id;
    var automatic = node('option', tr('Best currently learned profession')); automatic.value = '0'; profession.appendChild(automatic);
    for (var n = 0; n < focus.professions.length; n++) { var p = focus.professions[n], opt = node('option', label(p.name) + ' \u00b7 ' + p.level); opt.value = p.id; profession.appendChild(opt); }
    profession.value = String(focus.profession); parent.appendChild(professionLabel); parent.appendChild(profession); draftField(profession, bot, 'focus-profession');
    var save = localButton(parent, tr('Save activity focus'), function () { act({action:'focus',name:bot.name,focus:choice.value,profession:profession.value}); }, 'primary'); save.disabled = busy || bot.closing;
    parent.appendChild(node('p', focus.knownRecipes + ' known native recipes \u00b7 ' + focus.reason, 'hint'));
    parent.appendChild(node('p', tr('Instance PvE prioritizes equipment readiness; it does not enter a queue or leave your party. Gathering and crafting use real nearby sources, trainers, materials, tools and this companion\u2019s own budget.'), 'hint'));
    renderMarket(parent, focus.market);
  }
  function renderMarket(parent, market) {
    if (!market || !market.available) return;
    parent.appendChild(node('h4', tr('Central Market')));
    parent.appendChild(node('p', market.scope, 'hint'));
    if (market.held > 0) parent.appendChild(node('p', market.held.toLocaleString() + ' Kinah waiting in this companion\u2019s market wallet.', 'hint'));
    var rows = market.orders.concat(market.trades);
    if (!rows.length) parent.appendChild(node('p', tr('No market activity yet.'), 'hint'));
    for (var i = 0; i < rows.length; i++) parent.appendChild(node('p', rows[i].text, 'market-line'));
  }
  var passConfirmation = {}, recycleQuotes = {}, recycleTargets = {};
  var benefitPages = {}, missionPages = {}, journalPages = {};
  function pageControls(parent, key, pages, total, size) {
    var page = Math.min(pages[key] || 0, Math.max(0, Math.ceil(total / size) - 1)); pages[key] = page;
    var bar = node("div", null, "pagination"); parent.appendChild(bar);
    localButton(bar, tr("Previous"), function () { pages[key] = page - 1; renderSelection(); byId('bot-detail').scrollTop = 0; }).disabled = page === 0;
    bar.appendChild(node("span", " Page " + (page + 1) + " / " + Math.max(1, Math.ceil(total / size)) + " "));
    localButton(bar, tr("Next"), function () { pages[key] = page + 1; renderSelection(); byId('bot-detail').scrollTop = 0; }).disabled = (page + 1) * size >= total;
    return page * size;
  }
  function renderBenefits(parent, bot) {
    var frame = parent, chronicle = bot.chronicle || {}, collection = state.collectionRenown || {};
    var tabs = node('nav', null, 'tabs benefit-tabs'), summary = node('div', null, 'benefit-summary');
    var missionsPane = node('div', null, 'benefit-missions'), rewardsPane = node('div', null, 'benefit-rewards'), upgradesPane = node('div', null, 'benefit-upgrades');
    var key = 'benefit-view-' + bot.id, panes = {summary:summary, missions:missionsPane, rewards:rewardsPane, upgrades:upgradesPane};
    frame.appendChild(tabs); frame.appendChild(summary); frame.appendChild(missionsPane); frame.appendChild(rewardsPane); frame.appendChild(upgradesPane);
    function choose(view) {
      selectedDetails[key] = view;
      for (var id in panes) if (panes.hasOwnProperty(id)) panes[id].style.display = id === view ? 'block' : 'none';
      var buttons = tabs.querySelectorAll('button');
      for (var i = 0; i < buttons.length; i++) buttons[i].setAttribute('aria-selected', buttons[i].getAttribute('data-benefit-view') === view ? 'true' : 'false');
    }
    var labels = [['summary','Summary'],['missions','Activity missions'],['rewards','Pass rewards']];
    if (!bot.world && bot.generated) labels.push(['upgrades','Pass upgrades']);
    for (var i = 0; i < labels.length; i++) (function (id, title) {
      localButton(tabs, title, function () { choose(id); byId('bot-detail').scrollTop = 0; }).setAttribute('data-benefit-view', id);
    }(labels[i][0], labels[i][1]));
    var grid = node('div', null, 'overview-grid benefit-grid'); summary.appendChild(grid);
    var chapter = overviewTile(grid, 'Chronicle of Atreia');
    overviewRow(chapter, 'Chapters', (chronicle.chapters || 0) + ' / ' + (chronicle.chapterGoal || 5));
    overviewRow(chapter, 'Own completed quests', chronicle.completedQuests || 0);
    chapter.appendChild(node('p', chronicle.pending ? tr('Recent quest progress awaits native save.') : tr('Earned from this character’s own quest history.'), 'hint'));
    if (bot.giveOnly && collection.enabled) {
      var renown = overviewTile(grid, 'Collection Renown');
      overviewRow(renown, 'Combat / Life / Legend', collection.combat + ' / ' + collection.life + ' / ' + collection.legend);
      overviewRow(renown, 'Credited recruits', collection.creditedBots);
      button(renown, collection.stipendClaimed ? tr('Stipend claimed today') : 'Claim ' + collection.stipend + ' Kinah', {action:'collectionstipend',name:bot.name}, bot.closing || collection.stipendClaimed || !(collection.stipend > 0), 'primary');
      renown.appendChild(node('p', tr('One daily collection stipend. Recruits also claim it automatically while idle.'), 'hint'));
    }
    var data = state.benefits;
    if (!data || String(data.id) !== String(bot.id) || data.error) {
      var loading = overviewTile(grid, 'Personal Season Pass'); loading.appendChild(node('p', data && data.error ? tr(data.error) : tr('Refresh to load this companion’s Pass.'), 'hint'));
      localButton(loading, tr('Refresh Pass'), function () { request(null); });
      choose('summary'); return;
    }
    var pass = data.pass, season = pass.season || {}, personal = overviewTile(grid, season.name || 'Personal Season Pass');
    overviewRow(personal, 'Level / XP', pass.level + ' / ' + pass.xp);
    overviewRow(personal, 'Own Kinah', pass.kinah);
    overviewRow(personal, 'Pass tier', pass.tier >= 2 ? 'Grace of the Tower' : pass.tier >= 1 ? 'Charter of Atreia' : 'Free');
    if (pass.queuedActivity) personal.appendChild(node('p', pass.queuedActivity + ' activities awaiting native save.', 'hint'));
    localButton(personal, tr('Refresh Pass'), function () { request(null); }, 'secondary').disabled = busy || bot.closing;
    if (pass.canManage && pass.active && pass.tier < 2) {
      var upgrades = upgradesPane; upgrades.appendChild(node('h3', tr('Optional Pass upgrades')));
      upgrades.appendChild(node('p', 'Paid from ' + bot.name + '’s own Kinah. Purchases require your confirmation.', 'hint'));
      for (var tier = 1; tier <= 2; tier++) (function (tier) {
        if (pass.tier >= tier) return;
        var cost = (tier === 1 ? season.premiumKinah : season.advancedKinah) - (pass.tier === 1 ? season.premiumKinah : 0);
        var title = tier === 1 ? 'Charter of Atreia / Premium' : 'Grace of the Tower / Advanced Premium';
        if (passConfirmation[bot.id] === tier) {
          upgrades.appendChild(node('p', 'Pay ' + cost + ' Kinah from ' + bot.name + ' for ' + title + '?', 'detail'));
          button(upgrades, 'Confirm purchase · ' + cost + ' Kinah', {action:'passaction',passAction:'purchase',name:bot.name,tier:tier}, bot.closing || pass.kinah < cost, 'primary');
          localButton(upgrades, tr('Cancel purchase'), function () { delete passConfirmation[bot.id]; renderSelection(); }, 'secondary');
        } else localButton(upgrades, 'Review ' + title + ' · ' + cost + ' Kinah', function () { passConfirmation[bot.id] = tier; renderSelection(); }, 'secondary').disabled = busy || bot.closing || pass.kinah < cost;
      }(tier));
    }
    summary.appendChild(node('p', bot.world ? tr('This independent world character owns its progress, Pass and items. These pages show its status.') : tr('Rewards and boxes are managed automatically while idle, outside party combat. Optional manual claims remain available.'), 'benefit-note'));
    summary.appendChild(node('p', tr('Veteran’s Coffer is unavailable for generated companions.'), 'benefit-note'));
    var missions = pass.missions || [], missionStart = pageControls(missionsPane, bot.id, missionPages, missions.length, 5);
    for (var m = missionStart; m < Math.min(missions.length, missionStart + 5); m++) {
      var mission = missions[m], missionRow = node('div', null, 'benefit-mission');
      missionRow.appendChild(node('strong', mission.name));
      missionRow.appendChild(node('p', mission.progress + ' / ' + mission.target + (mission.complete ? ' · Complete' : ' · ' + mission.xp + ' XP'), 'route')); missionsPane.appendChild(missionRow);
    }
    var rewards = pass.rewards || [], available = 0;
    for (var r = 0; r < rewards.length; r++) if (rewards[r].available) available++;
    if (pass.canManage) button(rewardsPane, 'Claim ' + available + ' available rewards', {action:'passaction',passAction:'claimAll',name:bot.name}, !available || bot.closing, 'primary');
    rewardsPane.appendChild(node('p', tr('Available rewards, reward mail and boxes are handled automatically while idle and outside party combat.'), 'benefit-note'));
    var rewardStart = pageControls(rewardsPane, bot.id, benefitPages, rewards.length, 5);
    for (var n = rewardStart; n < Math.min(rewards.length, rewardStart + 5); n++) {
      var reward = rewards[n], row = node('div', null, 'item benefit-reward');
      row.appendChild(node('strong', 'Lv. ' + reward.level + ' · ' + (reward.track === 0 ? 'Free' : reward.track === 1 ? 'Premium' : 'Advanced') + ' · ' + reward.name + ' x' + reward.quantity));
      row.appendChild(node('span', reward.claimed ? tr('Claimed') : reward.available ? tr('Available') : tr('Locked'), 'reward-status'));
      if (reward.available && pass.canManage) button(row, tr('Claim reward'), {action:'passaction',passAction:'claim',name:bot.name,level:reward.level,track:reward.track}, bot.closing);
      rewardsPane.appendChild(row);
    }
    choose(selectedDetails[key] || 'summary');
  }
  var recyclePages = {};
  function stopRecycling(message) {
    pendingRecycle = null; window.clearTimeout(recycleTimer); window.clearTimeout(recyclePoll);
    if (message) { if (state) { invalidateViews(); renderCurrentView(false); } notice(message,true); }
  }
  function clearPendingRecruit() {
    var pending = pendingRecycle || pendingTransfer;
    pendingTransfer = null; window.clearTimeout(pendingTransferTimer); stopRecycling();
    if (state && pending) { invalidateViews(); renderCurrentView(false); }
  }
  function openRecycling(bot) {
    if (busy || pendingRecycle) return;
    recycleSource = bot; subTabs.care = 'recycle'; openBot(bot.id,'care');
  }
  function recyclingTargets(bot) {
    var targets = [], receivers = state.recycleReceivers || [];
    for (var i = 0; i < receivers.length; i++) if (String(receivers[i].id) !== String(bot.id) && receivers[i].needed > 0 && receivers[i].rank !== 'EXCELLENT') targets.push(receivers[i]);
    return targets;
  }
  function startRecycling(bot, target) {
    if (busy || pendingRecycle) return;
    delete recycleQuotes[String(bot.id)]; recycleSource = bot;
    pendingRecycle = {source:bot,target:target,waiting:null}; advanceRecycling();
  }
  function advanceRecycling() {
    var flow = pendingRecycle; if (!flow || busy) return;
    if (currentView !== 'party' || String(selectedBot) !== String(flow.source.id) || botTab !== 'care' || subTabs.care !== 'recycle') { stopRecycling(); return; }
    var source = activeBot(flow.source.id), target = activeBot(flow.target.id);
    if (source && source.closing || target && target.closing) { stopRecycling('A companion is saving or leaving the party. Refresh before trying again.'); return; }
    if (flow.waiting && !activeBot(flow.waiting.id)) {
      window.clearTimeout(recyclePoll); recyclePoll = window.setTimeout(function () { if (pendingRecycle === flow) request(null); },1000); return;
    }
    window.clearTimeout(recycleTimer); window.clearTimeout(recyclePoll); flow.waiting = null;
    if (source && target) {
      stopRecycling(); recycleTargets[source.id] = target.name; subTabs.care = 'recycle'; openBot(source.id,'care');
      act({action:'recyclequote',name:source.name,target:target.name}); return;
    }
    flow.waiting = !source ? flow.source : flow.target;
    recycleTimer = window.setTimeout(function () { if (pendingRecycle === flow) stopRecycling('The companion did not arrive. Refresh before trying again.'); },30000);
    invalidateViews(); renderCurrentView(false);
    notice(fmt('Bringing {source} and {target} into your party. Waiting for {waiting}.', {source:flow.source.name, target:flow.target.name, waiting:flow.waiting.name}), false);
    act({action:'recruit',name:flow.waiting.name});
  }
  function renderRecycling(parent, bot) {
    parent.appendChild(node('p', tr('Recycling permanently archives this recruit. Their items and stored Kinah cannot be withdrawn. All three displayed rewards are granted together once.'), 'hint'));
    if (!state.recyclingEnabled) { parent.appendChild(node('p', tr('Recycling is disabled.'), 'hint')); return; }
    if (pendingRecycle && String(pendingRecycle.source.id) === String(bot.id)) {
      parent.appendChild(node('p', 'Bringing ' + pendingRecycle.source.name + ' and ' + pendingRecycle.target.name + ' into your party. Both must be here before you can review the rewards.', 'detail'));
      if (pendingRecycle.waiting) parent.appendChild(node('p', 'Waiting for ' + pendingRecycle.waiting.name + '\u2026', 'hint'));
      localButton(parent,tr('Cancel'),function () { stopRecycling(); invalidateViews(); renderSelection(); },'secondary'); return;
    }
    var targets = recyclingTargets(bot), target = null;
    if (!targets.length) { parent.appendChild(node('p', tr('Recycling needs another ticket recruit that can still gain Learning XP.'), 'hint')); return; }
    for (var t = 0; t < targets.length; t++) if (targets[t].name === recycleTargets[bot.id]) target = targets[t];
    if (!target) target = targets[0]; recycleTargets[bot.id] = target.name;
    parent.appendChild(node('h3', tr('Who receives the Learning XP?')));
    parent.appendChild(node('p', tr('Choose another ticket recruit. Both companions will be brought into your party before you review the rewards.'), 'hint'));
    var start = targets.length > 5 ? pageControls(parent,bot.id,recyclePages,targets.length,5) : 0;
    for (var i = start; i < Math.min(targets.length,start + 5); i++) (function (candidate) {
      var chosen = candidate.name === target.name;
      var pick = localButton(parent,candidate.name + ' \u00b7 ' + label(candidate.playerClass) + ' \u00b7 ' + label(candidate.rank) + ' \u00b7 ' + (activeBot(candidate.id) ? 'In your party' : 'Saved'),function () {
        recycleTargets[bot.id] = candidate.name; delete recycleQuotes[String(bot.id)]; renderSelection();
      },'recycle-choice' + (chosen ? ' on' : ''));
      pick.setAttribute('aria-pressed',chosen ? 'true' : 'false');
    }(targets[i]));
    parent.appendChild(node('p', target.name + ' can gain ' + target.needed + ' more Learning XP.', 'detail'));
    var prepare = localButton(parent, activeBot(bot.id) && activeBot(target.id) ? tr('Preview exact recycling rewards') : tr('Bring both into the party and preview rewards'),function () { startRecycling(bot,target); },'secondary');
    prepare.disabled = busy || bot.closing || (!activeBot(bot.id) && (!bot.ready || bot.reserved));
    var quote = recycleQuotes[String(bot.id)];
    if (quote && quote.target === target.name && activeBot(bot.id) && activeBot(target.id)) {
      parent.appendChild(node('p', 'Account: +0.33 Ticket credit \u00b7 ' + quote.target + ': +' + quote.learningXp + ' Learning XP \u00b7 Your inventory: +' + quote.kinah + ' Kinah', 'detail'));
      parent.appendChild(node('p', quote.appraisedItems + ' eligible owned items appraised at ' + quote.itemAppraisal + ' Kinah. ' + quote.warning, 'hint'));
      var expired = quote.expiresAt <= new Date().getTime();
      button(parent, expired ? tr('Quote expired \u00b7 preview again') : 'Confirm permanent recycling of ' + bot.name, {action:'recycle',name:bot.name,target:quote.target,quote:quote.key,confirm:'yes'}, bot.closing || expired, 'danger');
    }
  }
  function renderCare(parent, bot) {

    var body = subPanel(parent,'maintenance',tr('Equipment care')); body.className += ' care-fields'; body.appendChild(node('h3', tr('Equipment care')));

    if (!bot.temporary) { body.appendChild(node('p', bot.world ? tr('Independent bots retain their own care settings and funds.') : tr('Automatic enchanting, manastone socketing and extraction apply to Temporary Bots and Ticket Recruits. Your alt retains its existing items.'), 'hint')); return; }

    var draft = careDrafts[bot.id];

    button(body, 'Auto enchant: ' + (bot.enchant ? 'On' : 'Off'), { action: 'setting', name: bot.name, setting: 'enchant', enabled: !bot.enchant }, bot.closing, bot.enchant ? 'on' : '');

    button(body, 'Extract unused loot: ' + (bot.salvage ? 'On' : 'Off'), { action: 'setting', name: bot.name, setting: 'salvage', enabled: !bot.salvage }, bot.closing, bot.salvage ? 'on' : '');

    body.appendChild(node('p', tr('Uses this companion\u2019s own stones, manastones, tools and Kinah. Visits nearby real shops and Central Market when needed. Enchants equipped weapons and armour toward the configured cap (+15 by default) and sockets class-appropriate manastones using native success/failure rules. Extracts expendable new loot; protects existing possessions, upgrades, quest items and valuable gear.'), 'hint'));

    body = subPanel(parent,'budget',tr('Spending limits'));
    var reserveLabel = node('label', tr('Minimum Kinah reserve (at least 10,000)')), reserve = node('input'); reserve.id = 'care-reserve'; reserve.type = 'text'; reserve.value = draft ? draft.reserve : (bot.reserve == null ? '10000' : bot.reserve); reserve.disabled = bot.closing; reserveLabel.appendChild(reserve); body.appendChild(reserveLabel);

    var budgetLabel = node('label', tr('Daily purchase budget (0 disables purchases)')), budget = node('input'); budget.id = 'care-budget'; budget.type = 'text'; budget.value = draft ? draft.dailyBudget : (bot.dailyBudget == null ? '50000000' : bot.dailyBudget); budget.disabled = bot.closing; budgetLabel.appendChild(budget); body.appendChild(budgetLabel);

    reserve.oninput = budget.oninput = function () { careDrafts[bot.id] = { reserve: reserve.value, dailyBudget: budget.value }; };

    reserve.onchange = reserve.oninput; budget.onchange = budget.oninput;

    var save = button(body, tr('Save spending limits'), { action: 'carebudget' }, bot.closing); save.onclick = function () { act({ action: 'carebudget', name: bot.name, reserve: reserve.value, dailyBudget: budget.value }); };

    draftField(reserve,bot,'care-reserve'); draftField(budget,bot,'care-budget');
    body.appendChild(node('p', 'Bought today: ' + (bot.spent || 0) + ' Kinah. Also keeps at least 25% of its current balance.', 'hint'));

  }

  function renderItem(parent, bot, item) {

    var row = node('div', null, 'item'); row.setAttribute('data-item-id',item.id); itemHeading(row,item);

    if (item.equipped && item.appearanceSet) {
      row.appendChild(node('p', 'Appearance: ' + item.skinName + ' (combat stats kept)', 'hint'));
      button(row, tr('Restore original look'), { action: 'resetappearance', name: bot.name, target: item.id }, bot.closing);
    }
    if (item.appearanceTargets && item.appearanceTargets.length) {
      var looks = node('select'); looks.setAttribute('aria-label', 'Combat equipment to transmog with ' + item.name);
      for (var t = 0; t < item.appearanceTargets.length; t++) { var option = node('option', item.appearanceTargets[t].name); option.value = item.appearanceTargets[t].id; looks.appendChild(option); }
      draftField(looks,bot,'look-' + item.id); row.appendChild(looks);
      var transmog = button(row, tr('Use as transmog'), {}, bot.closing);
      transmog.onclick = function () { act({ action: 'appearance', name: bot.name, item: item.id, target: looks.value }); };
      row.appendChild(node('p', tr('Keeps combat stats and this appearance item. The look follows this slot through gear upgrades.'), 'hint'));
    }

    if (!item.equipped && item.slots.length) {

      var slot = draftField(select(row, item.slots),bot,'slot-' + item.id), equip = button(row, tr('Equip'), { action: 'equip', name: bot.name, item: item.id, slot: slot.value }, bot.closing);

      equip.onclick = function () { act({ action: 'equip', name: bot.name, item: item.id, slot: slot.value }); };

    }

    if (!bot.world && !item.equipped && item.usable) button(row, tr('Use'), { action: 'useitem', name: bot.name, item: item.id }, bot.closing || bot.dead);

    if (!bot.world && !item.equipped && item.openable) button(row, tr('Open box'), { action: 'openboxes', name: bot.name, item: item.id }, bot.closing || bot.dead, 'primary');

    if (!bot.world && !item.equipped && item.marketBuyable && Number(item.marketBuyPrice) > 0) {
      var marketCost = Number(item.marketBuyPrice);
      var ownerKinah = Number(state && state.ownerKinah) || 0;
      var canAfford = ownerKinah >= marketCost;
      row.appendChild(rawNode('p', tr('Central Market price') + ': ' + formatNumber(marketCost) + ' Kinah', 'item-meta'));
      var buyBtn = button(row, tr('Buy at Market Price') + ' (' + formatNumber(marketCost) + ' Kinah)', { action: 'buyfrombot', name: bot.name, item: item.id }, bot.closing || bot.dead || !canAfford, 'primary');
      buyBtn.title = canAfford
        ? tr('Buy this stack from your companion at live Central Market price. Kinah goes to the companion and the item moves to your bag.')
        : tr('Requires') + ' ' + formatNumber(marketCost) + ' Kinah (' + tr('you have') + ' ' + formatNumber(ownerKinah) + ' Kinah).';
    }

    if (!bot.world && !item.equipped && item.sellable) {
      var sellBtn = button(row, tr('Sell') + ' (' + formatNumber(item.sellPrice) + ' Kinah)', { action: 'sellitem', name: bot.name, item: item.id }, bot.closing || bot.dead);
      sellBtn.title = tr('Sell this stack directly for Kinah without needing a nearby merchant.');
    }

    if (!bot.world && item.legionStorable) {
      var lbtn = button(row, tr('Deposit to legion'), { action: 'legiondeposit', name: bot.name, item: item.id }, bot.closing || !bot.legionStorageAvailable);
      if (!bot.legionStorageAvailable && bot.legionStorageReason) lbtn.title = tr(bot.legionStorageReason);
    }
    if (!bot.world && item.bankable) {
      var wbtn = button(row, tr('Deposit'), { action: 'bankdeposit', name: bot.name, item: item.id }, bot.closing || !bot.warehouseAvailable);
      if (!bot.warehouseAvailable && bot.warehouseReason) wbtn.title = tr(bot.warehouseReason);
    }

    if (!bot.world && !item.equipped && item.discardable) {
      var discardWrap = rawNode('div', null, 'discard-wrap'), confirmBox = rawNode('div', null, 'discard-confirm');
      confirmBox.style.display = 'none';
      confirmBox.appendChild(rawNode('p', fmt('Permanently discard {item}?', { item: item.name + (item.count > 1 ? ' \u00d7' + item.count : '') })));
      button(confirmBox, tr('Confirm discard'), { action: 'discarditem', name: bot.name, item: item.id, confirm: 'yes' }, bot.closing || bot.dead, 'danger');
      localButton(confirmBox, tr('Cancel'), function () { confirmBox.style.display = 'none'; discardTrigger.style.display = ''; }, 'secondary');
      var discardTrigger = localButton(discardWrap, tr('Discard\u2026'), function () { discardTrigger.style.display = 'none'; confirmBox.style.display = 'block'; }, 'danger');
      discardTrigger.disabled = busy || bot.closing || bot.dead;
      discardWrap.appendChild(confirmBox);
      row.appendChild(discardWrap);
    }

    parent.appendChild(row);

  }

  function renderWarehouseItem(parent, bot, item) {
    var row = node('div', null, 'item'); row.setAttribute('data-item-id',item.id); itemHeading(row,item);
    var wbtn = button(row, tr('Withdraw'), { action: 'bankwithdraw', name: bot.name, item: item.id }, bot.closing || !bot.warehouseAvailable);
    if (!bot.warehouseAvailable && bot.warehouseReason) wbtn.title = tr(bot.warehouseReason);
    parent.appendChild(row);
  }

  function updateClasses() {

    if (!state) return;
    var model = byId('model'), temporaryDisabled = state.generatedEnabled === false;
    model.querySelector('option[value="generate"]').disabled = temporaryDisabled;
    if (temporaryDisabled && model.value === 'generate') model.value = 'create';
    var temporaryNotice = byId('temporary-recruitment-notice');
    if (temporaryNotice) temporaryNotice.style.display = temporaryDisabled ? 'block' : 'none';

    var accountCharacter = byId('model').value === 'create';
    var journey = state.creationJourney, journeySelect = byId('new-journey'), previousJourney = journeySelect.value;
    clear(journeySelect);
    var play = node('option', 'Play through ' + journey.starter + ' · level 1'); play.value = 'level1'; journeySelect.appendChild(play);
    if (journey.enabled) {
      var skip = node('option', 'Skip ' + journey.starter + ' · level ' + journey.skipLevel); skip.value = 'skip'; journeySelect.appendChild(skip);
    }
    if (previousJourney === 'skip' && journey.enabled) journeySelect.value = 'skip';
    var skipJourney = accountCharacter && journeySelect.value === 'skip';

    var classes = accountCharacter ? (skipJourney ? journey.classes : state.startingClasses) : state.classes, el = byId('new-class'), previous = el.value; clear(el);

    for (var i = 0; i < classes.length; i++) { var opt = node('option', label(classes[i])); opt.value = classes[i]; el.appendChild(opt); }

    if (classes.indexOf(previous) !== -1) el.value = previous;

    byId('starting-level').style.display = accountCharacter ? 'none' : 'block';
    byId('creation-journey').style.display = accountCharacter ? 'block' : 'none';

    byId('model-hint').textContent = accountCharacter ? (skipJourney ?
      fmt('Choose Your Journey: starts at level {level} in {capital} with your selected advanced class. Skipped quest rewards arrive in its mailbox. Complete the capital ceremony normally. Uses a normal character slot.', {level: journey.skipLevel, capital: tr(journey.capital)}) :
      fmt('Begins at level 1 in {starter}. Uses a normal character slot; quests, class advancement and rewards follow normal progression.', {starter: tr(journey.starter)})) :
      fmt('Temporary Bot: matches your level, receives class and role gear, native skills and Stigmas. {random}Automatically follows map and dungeon transitions. Dismissal keeps its private roster entry for later.', {random: state.generatedRandomLooks ? tr('Randomized looks keep your height. ') : ''});

  }

  var ticketRequest = '';
  function freshTicketRequest() { return 'r' + new Date().getTime().toString(36) + Math.floor(Math.random() * 1e9).toString(36); }

  // Companion Recruitment. The saved result decides everything; the animation has no say in it.
  var RANKS = { POOR:0, ORDINARY:1, GOOD:2, GREAT:3, EXCELLENT:4 };
  var summon = { phase:'ready', timers:[], waiting:null, result:null, odds:false, start:'matched' };
  function summonTier(value) { var key = String(value || '').toUpperCase(); return Object.prototype.hasOwnProperty.call(RANKS,key) ? RANKS[key] : 1; }
  function summonLater(handler, delay) { summon.timers.push(window.setTimeout(handler, delay)); }
  function summonClear() { while (summon.timers.length) window.clearTimeout(summon.timers.pop()); }
  function summonPhase(phase) { summon.phase = phase; byId('summon').className = 'recruit-gate s-' + phase; }
  function summonRoll(parent, title, value, tier) {
    var row = node('div', null, 'summon-roll t' + tier); row.appendChild(node('span', title)); row.appendChild(node('strong', label(value))); parent.appendChild(row);
  }
  function summonPanel() {
    var t = state && state.tickets, actions = byId('summon-actions'), cards = byId('summon-card'), rolls = byId('summon-rolls'), hint = byId('summon-hint'), result = summon.result;
    clear(actions); clear(cards); clear(rolls); clear(byId('summon-result-card')); hint.textContent = '';
    byId('summon-balance').textContent = t ? t.tickets : '';
    byId('summon-credit').textContent = t && t.credit ? fmt('Recycle credit: {credit}', {credit: (t.credit / 100).toFixed(2)}) : '';
    byId('summon-start-matched').className = summon.start === 'matched' ? 'on' : ''; byId('summon-start-level1').className = summon.start === 'level1' ? 'on' : '';
    var go = byId('summon-go'), pending = !!(t && t.unfinished), broke = !t || (!pending && t.tickets < t.cost);
    go.textContent = pending ? tr('Reveal your paid recruit') : fmt('Recruit · {cost} Ticket', {cost: t ? t.cost : 1}); go.disabled = broke || summon.phase !== 'ready' && summon.phase !== 'result';
    if (summon.phase === 'result' && result) {
      byId('summon-panel-title').textContent = tr('Companion recruited');
      var medal = node('span', label(result.advancedClass).slice(0, 2), 'summon-medal'), who = node('span', null, 'summon-who');
      who.appendChild(node('strong', result.name)); who.appendChild(node('span', label(result.advancedClass)));
      cards.appendChild(medal); cards.appendChild(who);
      var shown = byId('summon-result-card'); shown.appendChild(cardPortrait(result.advancedClass, 'summon-mini', result.gender));
      var plate = node('span', null, 'summon-plate'); plate.appendChild(node('strong', result.name)); plate.appendChild(node('span', label(result.advancedClass))); shown.appendChild(plate);
      summonRoll(rolls, tr('Auto-equip'), result.gear, summonTier(result.gear)); summonRoll(rolls, tr('Combat rank'), result.rank, summonTier(result.rank));
      localButton(actions, tr('View companion'), function () { closeSummon(); byId('tab-roster').onclick(); });
      go.textContent = fmt('Recruit again · {cost} Ticket', {cost: t.cost});
      if (broke) hint.textContent = tr('You have no Tickets left.');
    } else {
      byId('summon-panel-title').textContent = tr('Recruit a companion');
      hint.textContent = pending ? tr('Your Ticket is already spent. Revealing it costs nothing more.') : broke ? tr('You need a Recruitment Ticket to recruit.') : fmt('Each of the {count} classes is equally likely. A name is chosen for you, and you can rename them later from their card.', {count: t ? t.classCount : 11});
    }
    var odds = byId('summon-odds'); clear(odds); odds.style.display = summon.odds ? 'block' : 'none';
    if (summon.odds && t) {
      odds.appendChild(node('p', tr('Auto-equip and Combat rank are drawn separately, each with these chances:'), 'hint'));
      for (var tier in t.odds) if (Object.prototype.hasOwnProperty.call(t.odds, tier)) odds.appendChild(node('span', label(tier) + ' ' + t.odds[tier].toFixed(2) + '%'));
    }
  }
  function summonShowResult() { summonClear(); summonPhase('result'); summonPanel(); }
  // The frames and the companion's own 3D model play natively; a browser window cannot animate at this size.
  function nativePull(r) {
    if (!window.AionObject || !AionObject.CompanionPull) return false;
    AionObject.CompanionPull([r.advancedClass, r.gear, r.rank, r.name].join(' '));
    if (AionObject.CompanionModel) AionObject.CompanionModel(r.model, r.look, r.items || '');
    return true;
  }
  function summonWatch(started) {
    // The roll is stored by the server. Show it only once its answer is here, however long the gate has to charge.
    if (!summon.waiting) return;
    if (busy) { summonLater(function () { summonWatch(started); }, 120); return; }
    var t = state.tickets, key = summon.waiting; summon.waiting = null;
    if (t && t.last && t.last.request === key) {
      summon.result = t.last; ticketRequest = '';
      // The native stage takes a moment to load and fade in. Keep the gate charging behind it so the rolls never show first.
      if (nativePull(t.last)) summonLater(summonShowResult, 2000); else summonShowResult();
      return;
    }
    summonClear(); summonPhase('ready'); summonPanel();
    byId('summon-hint').textContent = byId('notice').textContent;
  }
  function summonRecruit() {
    var t = state && state.tickets; if (!t || busy || summon.waiting) return;
    if (t.unfinished) ticketRequest = t.unfinished.request;
    if (!ticketRequest || (t.last && t.last.request === ticketRequest)) ticketRequest = freshTicketRequest();
    summon.result = null; summon.waiting = ticketRequest;
    summonPhase('charge'); summonPanel();
    act({ action:'recruitticket', name:'', recruitRequest:ticketRequest, start:summon.start });
    if (!busy) { summon.waiting = null; summonClear(); summonPhase('ready'); summonPanel(); return; }
    summonLater(function () { summonWatch(new Date().getTime()); }, 120);
  }
  function openSummon() {
    summonClear(); summon.result = null; summon.waiting = null; summon.odds = false;
    byId('summon').style.display = 'block'; summonPhase('ready'); summonPanel();
  }
  function closeSummon() { if (summon.waiting) return; summonClear(); byId('summon').style.display = 'none'; }
  function summonEntry() { var t = state && state.tickets; byId('open-summon').style.display = t && t.enabled ? 'block' : 'none'; }
  byId('open-summon').onclick = function () { openSummon(); };
  byId('summon-go').onclick = function () { summonRecruit(); };
  byId('summon-start-matched').onclick = function () { summon.start = 'matched'; summonPanel(); };
  byId('summon-start-level1').onclick = function () { summon.start = 'level1'; summonPanel(); };
  byId('summon-close').onclick = function () { closeSummon(); };
  byId('summon-collection').onclick = function () { closeSummon(); byId('tab-roster').onclick(); };
  byId('summon-odds-toggle').onclick = function () { summon.odds = !summon.odds; summonPanel(); };
  document.addEventListener('keydown', function (event) { if (event.keyCode === 27 && byId('summon').style.display === 'block') closeSummon(); }, false);

  function updateCreation() {
    if (!state) return;
    var temporary = byId('model').value === 'generate', freeCount = state.freeGeneratedCount == null ? state.generatedCount : state.freeGeneratedCount;
    byId('create').querySelector('button').disabled = !state.enabled || (temporary ?
      !state.generatedEnabled || freeCount >= state.generatedLimit : !(state.recruitRemaining > 0));
    byId('creation-capacity').textContent = temporary ? fmt('Free-generation companions: {count} / {limit} created. Full teams keep new bots in your roster for later recruitment.', {count: freeCount, limit: state.generatedLimit}) : '';
  }

  var mainTabs = document.querySelectorAll('#main-tabs button[data-view]');

  for (var nav = 0; nav < mainTabs.length; nav++) mainTabs[nav].onclick = function () { showView(this.getAttribute('data-view')); };

  byId('browse-roster').onclick = byId('create-roster').onclick = function () { showView('roster'); };

  byId('roster-create').onclick = function () { showView('create'); };

  var rosterSearchTimer;
  function queueRosterSearch() { window.clearTimeout(rosterSearchTimer); rosterSearchTimer = window.setTimeout(function () { if (busy) queueRosterSearch(); else request(null); }, 250); }
  byId('roster-search').oninput = byId('roster-filter').onchange = byId('roster-sort').onchange = function () { rosterPage = 0; queueRosterSearch(); };
  if (byId('roster-search-clear')) byId('roster-search-clear').onclick = function () { byId('roster-search').value = ''; rosterPage = 0; queueRosterSearch(); byId('roster-search').focus(); };
  byId('roster-class').onchange = byId('roster-rank').onchange = byId('roster-rarity').onchange = function () { rosterPage = 0; queueRosterSearch(); };

  byId('roster-prev').onclick = function () { if (rosterPage > 0) rosterPage--; request(null); };

  byId('roster-next').onclick = function () { rosterPage++; request(null); };

  byId('refresh').onclick = function () { request(null); };

  byId('model').onchange = function () { updateClasses(); updateCreation(); };

  byId('start-level').onchange = updateClasses;
  byId('new-journey').onchange = updateClasses;

  byId('create').onsubmit = function (event) { event.preventDefault(); act({ action: byId('model').value, name: byId('new-name').value, playerClass: byId('new-class').value, start: byId('model').value === 'create' ? byId('new-journey').value : byId('start-level').value }); };

  byId('share').onclick = function () { act({action:'share',name:'all',quest:byId('owner-quest').value}); };
  function updateShare() { if (!state) return; byId('share').disabled = busy || !state.quests.length || !state.active.length; byId('share').textContent = tr('Share with party'); }

  function rosterSection(view) {
    rosterView = view;
    var names = ['characters','presets'];
    for (var i = 0; i < names.length; i++) {
      var panel = byId('roster-' + names[i]), tab = byId('roster-tab-' + names[i]), active = view === names[i];
      if (panel) panel.style.display = active ? 'block' : 'none';
      if (tab) { tab.className = active ? 'selected' : ''; tab.setAttribute('aria-selected',active ? 'true' : 'false'); tab.tabIndex = active ? 0 : -1; }
    }
    if (state && currentView === 'roster') renderCurrentView(true);
  }

  function disclosure(toggleId,panelId) {
    var toggle = byId(toggleId), panel = byId(panelId); if (!toggle || !panel) return;
    toggle.setAttribute('data-local-control','true'); toggle.setAttribute('aria-controls',panelId); toggle.setAttribute('aria-expanded','false'); panel.style.display = 'none';
    toggle.onclick = function () { var open = panel.style.display === 'none'; panel.style.display = open ? 'block' : 'none'; toggle.setAttribute('aria-expanded',open ? 'true' : 'false'); };
  }
  disclosure('keyboard-help','keyboard-panel'); disclosure('creation-help-toggle','creation-help');
  if (byId('keyboard-close')) { byId('keyboard-close').setAttribute('data-local-control','true'); byId('keyboard-close').onclick = function () { byId('keyboard-panel').style.display = 'none'; byId('keyboard-help').setAttribute('aria-expanded','false'); byId('keyboard-help').focus(); }; }
  var rosterTabs = document.querySelectorAll('[data-roster-view]');
  for (var rt = 0; rt < rosterTabs.length; rt++) { rosterTabs[rt].setAttribute('data-local-control','true'); rosterTabs[rt].onclick = function () { rosterSection(this.getAttribute('data-roster-view')); }; }
  rosterSection('characters');
  for (var mt = 0; mt < mainTabs.length; mt++) mainTabs[mt].tabIndex = mt ? -1 : 0;

  document.addEventListener('keydown',function (event) {
    var target = event.target || document.activeElement, code = event.which || event.keyCode;
    if (!target || target.tagName === 'INPUT' || target.tagName === 'SELECT' || target.tagName === 'TEXTAREA' || target.isContentEditable) return;
    if (event.ctrlKey || event.metaKey) return;
    if (event.altKey && code >= 49 && code <= 52) { event.preventDefault(); var name = ['party','roster','create','quests'][code-49]; showView(name); byId('tab-' + name).focus(); return; }
    if (event.altKey) return;
    if (code === 191 && event.shiftKey && byId('keyboard-help')) { event.preventDefault(); byId('keyboard-help').click(); return; }
    if (target.getAttribute('role') === 'tab' && (code === 37 || code === 39 || code === 36 || code === 35)) {
      var list = target.parentNode.querySelectorAll('[role="tab"]'), index = 0;
      for (var i = 0; i < list.length; i++) if (list[i] === target) index = i;
      index = code === 36 ? 0 : code === 35 ? list.length-1 : (index + (code === 39 ? 1 : -1) + list.length) % list.length;
      event.preventDefault(); if (!list[index].disabled) { var id = list[index].id; list[index].click(); if (byId(id)) byId(id).focus(); } return;
    }
    if (code === 191 && !event.shiftKey) { event.preventDefault(); showView('roster'); rosterSection('characters'); byId('roster-search').focus(); return; }
    if (code === 27) {
      if (byId('keyboard-panel') && byId('keyboard-panel').style.display !== 'none') { event.preventDefault(); byId('keyboard-panel').style.display = 'none'; byId('keyboard-help').setAttribute('aria-expanded','false'); byId('keyboard-help').focus(); }
      else if (currentView === 'party' && inspecting) { event.preventDefault(); inspecting = false; renderSelection(); var rows = byId('active').querySelectorAll('[data-bot-id]'); for (var n = 0; n < rows.length; n++) if (String(rows[n].getAttribute('data-bot-id')) === String(selectedBot)) rows[n].focus(); }
    }
  },false);

  skinChromeIcons(); skinSelects(document);
  if (currentView !== 'party') showView(currentView);
  if (session) request(null); else notice(tr('Open Companions from Additional Functions while logged in to your character.'), true);

}());
