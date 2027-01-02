(() => {
    'use strict';
    const roles = ['tank', 'healer', 'support', 'melee', 'ranged'];
    const kinds = ['player', 'alt', 'temporary'];
    const roleNames = {tank:'Tank', healer:'Healer', support:'Support', melee:'Melee damage', ranged:'Ranged damage'};
    const kindNames = {player:'Player', alt:'Owned alt', temporary:'Temporary companion'};
    const plans = {
        validate(value, classKeys) {
            if (!value || value.schema !== 1 || !Array.isArray(value.members) || value.members.length !== 6) throw new Error('Invalid party plan');
            return {schema:1, members:value.members.map((member, index) => {
                if (!member || typeof member.class !== 'string' || (member.class !== '' && !classKeys.includes(member.class))
                    || (index === 0 && member.class === '') || !roles.includes(member.role) || !kinds.includes(member.kind)
                    || (index === 0 && member.kind !== 'player')) throw new Error('Invalid party member');
                return {class:member.class, role:member.role, kind:member.kind};
            })};
        },
        preset(name) {
            const row = (key, role, kind='temporary') => ({class:key,role,kind});
            const leader = row('TEMPLAR','tank','player');
            const empty = () => row('','ranged');
            const presets = {
                balanced:[leader,row('CLERIC','healer'),row('CHANTER','support'),row('GLADIATOR','melee'),row('SORCERER','ranged'),row('SPIRIT_MASTER','ranged')],
                physical:[leader,row('CLERIC','healer'),row('CHANTER','support'),row('GLADIATOR','melee'),row('ASSASSIN','melee'),row('RANGER','ranged')],
                magic:[leader,row('CLERIC','healer'),row('BARD','support'),row('SORCERER','ranged'),row('SPIRIT_MASTER','ranged'),row('GUNNER','ranged')],
                small:[leader,row('CLERIC','healer'),row('CHANTER','support'),empty(),empty(),empty()],
                empty:[leader,empty(),empty(),empty(),empty(),empty()]
            };
            return {schema:1,members:presets[name] || presets.balanced};
        },
        summary(plan) {
            const members = plan.members.filter(member => member.class !== '');
            const counts = Object.fromEntries(roles.map(role => [role,members.filter(member => member.role === role).length]));
            return {members:members.length, players:members.filter(member=>member.kind==='player').length,
                companions:members.filter(member=>member.kind!=='player').length,roles:counts};
        },
        encode(plan) {
            const bytes = new TextEncoder().encode(JSON.stringify(plan));
            return btoa(String.fromCharCode(...bytes)).replace(/\+/g,'-').replace(/\//g,'_').replace(/=+$/,'');
        },
        decode(value, classKeys) {
            if (typeof value !== 'string' || value.length > 6000 || !/^[A-Za-z0-9_-]+$/.test(value)) throw new Error('Invalid share link');
            const raw = atob(value.replace(/-/g,'+').replace(/_/g,'/'));
            return plans.validate(JSON.parse(new TextDecoder().decode(Uint8Array.from(raw, c=>c.charCodeAt(0)))),classKeys);
        }
    };
    if (typeof module === 'object' && module.exports) module.exports = plans;
    if (typeof document === 'undefined') return;

    async function copy(text) {
        if (!navigator.clipboard?.writeText) throw new Error('Clipboard unavailable');
        await navigator.clipboard.writeText(text);
    }
    document.querySelectorAll('[data-copy-text]').forEach(button => {
        button.hidden = false;
        button.addEventListener('click',async () => {
            const status=document.querySelector('[data-copy-status]');
            try { await copy(button.dataset.copyText); status.textContent='Command copied. Paste it in game chat and replace any placeholders.'; }
            catch (_) { status.textContent='Clipboard access is unavailable. Select the command text to copy it manually.'; }
        });
    });

    function escHtml(v) {
        return String(v == null ? '' : v).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;').replace(/'/g,'&#39;');
    }

    // 1. Static-safe client-side Instance Atlas filtering & pagination (/tools/instances)
    const atlasForm = document.querySelector('[data-atlas-form]');
    const atlasDataEl = document.getElementById('codex-atlas-data');
    if (atlasForm && atlasDataEl) {
        let allInstances = [];
        try { allInstances = JSON.parse(atlasDataEl.textContent || '[]'); } catch (_) { allInstances = []; }
        if (Array.isArray(allInstances) && allInstances.length) {
            const grid = document.querySelector('[data-atlas-grid]');
            const countEl = document.querySelector('[data-atlas-count]');
            const pagerEl = document.querySelector('[data-atlas-pagination]');
            const plannerUrl = (grid && grid.dataset.plannerUrl) || '/tools/party-planner';
            const qInput = atlasForm.querySelector('[name="q"]');
            const raceSel = atlasForm.querySelector('[name="race"]');
            const levelInput = atlasForm.querySelector('[name="level"]');
            const sizeSel = atlasForm.querySelector('[name="size"]');
            const resetLink = atlasForm.querySelector('[data-atlas-reset]');
            const pageSize = 18;
            let currentPage = 1;

            const matchesFilters = (inst, f) => {
                if (f.q && !(String(inst.name || '') + ' ' + String(inst.id || '')).toLowerCase().includes(f.q)) return false;
                const factionsObj = inst.factions || {};
                const keys = f.race ? (factionsObj[f.race] ? [f.race] : []) : Object.keys(factionsObj);
                if (!keys.length) return false;
                return keys.some(k => {
                    const e = factionsObj[k] || {};
                    if (f.level) {
                        if (e.min_level && f.level < e.min_level) return false;
                        if (e.max_level && f.level > e.max_level) return false;
                    }
                    if (f.size === 'solo') return e.members === 1;
                    if (f.size === 'party') return e.members != null && e.members > 1 && e.members <= 6;
                    if (f.size === 'alliance') return e.members != null && e.members > 6;
                    return true;
                });
            };

            const readForm = () => {
                const lvlRaw = parseInt((levelInput && levelInput.value || '').trim(), 10);
                return {
                    q: (qInput && qInput.value || '').trim().toLowerCase(),
                    race: (raceSel && raceSel.value) || '',
                    level: Number.isInteger(lvlRaw) && lvlRaw >= 1 && lvlRaw <= 65 ? lvlRaw : null,
                    size: (sizeSel && sizeSel.value) || ''
                };
            };

            const syncUrl = (f, page) => {
                const params = new URLSearchParams();
                if (f.q) params.set('q', f.q);
                if (f.race) params.set('race', f.race);
                if (f.level) params.set('level', String(f.level));
                if (f.size) params.set('size', f.size);
                if (page > 1) params.set('page', String(page));
                const qs = params.toString();
                const target = '/tools/instances' + (qs ? '?' + qs : '');
                if (window.location.pathname + window.location.search !== target) {
                    window.history.replaceState(null, '', target);
                }
            };

            const renderAtlas = (updateUrl) => {
                const f = readForm();
                const filtered = allInstances.filter(inst => matchesFilters(inst, f));
                const totalPages = Math.max(1, Math.ceil(filtered.length / pageSize));
                if (currentPage > totalPages) currentPage = totalPages;
                const startIdx = (currentPage - 1) * pageSize;
                const slice = filtered.slice(startIdx, startIdx + pageSize);
                if (countEl) countEl.textContent = filtered.length + ' matches · ' + allInstances.length + ' included instances';
                if (grid) {
                    if (!slice.length) {
                        grid.innerHTML = '<div class="hub-empty"><h2>No matching destination</h2><p>Try another faction, level or group size.</p></div>';
                    } else {
                        grid.innerHTML = slice.map(inst => {
                            const fEntries = Object.entries(inst.factions || {});
                            const dlHtml = fEntries.map(([race, e]) => {
                                const lvl = 'Level ' + (e.min_level != null ? e.min_level : '—') + (e.max_level ? '–' + e.max_level : (e.min_level ? '+' : ''));
                                const mem = e.members ? (e.members + ' member' + (e.members === 1 ? '' : 's')) : 'Member limit unspecified';
                                return '<div><dt>' + (race === 'ELYOS' ? 'Elyos' : 'Asmodians') + '</dt><dd>' + escHtml(lvl) + ' <span>· ' + escHtml(mem) + '</span></dd></div>';
                            }).join('');
                            const hasParty = fEntries.some(([, e]) => (e.members || 0) > 1);
                            return '<article class="codex-instance"><span class="eyebrow">Map ' + escHtml(inst.id) + '</span><h3>' + escHtml(inst.name) + '</h3><dl>' + dlHtml + '</dl>' + (hasParty ? '<a class="hub-text-link" href="' + escHtml(plannerUrl) + '">Prepare a party →</a>' : '') + '</article>';
                        }).join('');
                    }
                }
                if (pagerEl) {
                    if (totalPages <= 1) {
                        pagerEl.innerHTML = '';
                    } else {
                        const from = filtered.length ? startIdx + 1 : 0;
                        const to = Math.min(filtered.length, startIdx + pageSize);
                        let buttons = '<button type="button" data-atlas-page="' + (currentPage - 1) + '"' + (currentPage <= 1 ? ' disabled' : '') + '>‹ Prev</button>';
                        for (let p = 1; p <= totalPages; p++) {
                            buttons += p === currentPage
                                ? '<span aria-current="page"><span>' + p + '</span></span>'
                                : '<a href="#page-' + p + '" data-atlas-page="' + p + '">' + p + '</a>';
                        }
                        buttons += '<button type="button" data-atlas-page="' + (currentPage + 1) + '"' + (currentPage >= totalPages ? ' disabled' : '') + '>Next ›</button>';
                        pagerEl.innerHTML = '<nav role="navigation" aria-label="Pagination Navigation"><div></div><div><div><p>Showing <span>' + from + '</span> to <span>' + to + '</span> of <span>' + filtered.length + '</span> results</p></div><div><span class="inline-flex">' + buttons + '</span></div></div></nav>';
                        pagerEl.querySelectorAll('[data-atlas-page]').forEach(btn => {
                            btn.addEventListener('click', e => {
                                e.preventDefault();
                                const next = parseInt(btn.dataset.atlasPage, 10);
                                if (next >= 1 && next <= totalPages && next !== currentPage) {
                                    currentPage = next;
                                    renderAtlas(true);
                                    grid && grid.scrollIntoView({ behavior: 'smooth', block: 'start' });
                                }
                            });
                        });
                    }
                }
                if (updateUrl) syncUrl(f, currentPage);
            };

            const params = new URLSearchParams(window.location.search);
            const pathPageMatch = /\/tools\/instances\/page\/(\d+)/.exec(window.location.pathname);
            if (params.has('q') && qInput) qInput.value = params.get('q') || '';
            if (params.has('race') && raceSel) raceSel.value = params.get('race') || '';
            if (params.has('level') && levelInput) levelInput.value = params.get('level') || '';
            if (params.has('size') && sizeSel) sizeSel.value = params.get('size') || '';
            currentPage = parseInt(params.get('page') || (pathPageMatch ? pathPageMatch[1] : '1'), 10) || 1;
            if (params.toString()) renderAtlas(false);

            atlasForm.addEventListener('submit', e => { e.preventDefault(); currentPage = 1; renderAtlas(true); });
            [raceSel, sizeSel].forEach(el => el && el.addEventListener('change', () => { currentPage = 1; renderAtlas(true); }));
            [qInput, levelInput].forEach(el => el && el.addEventListener('input', () => { currentPage = 1; renderAtlas(true); }));
            if (resetLink) resetLink.addEventListener('click', e => {
                e.preventDefault();
                if (qInput) qInput.value = '';
                if (raceSel) raceSel.value = '';
                if (levelInput) levelInput.value = '';
                if (sizeSel) sizeSel.value = '';
                currentPage = 1;
                renderAtlas(true);
            });
        }
    }

    // 2. Static-safe client-side Companion Commands filtering (/tools/commands)
    const cmdForm = document.querySelector('[data-commands-form]');
    const cmdList = document.querySelector('[data-commands-list]');
    if (cmdForm && cmdList) {
        const qInput = cmdForm.querySelector('[name="q"]');
        const catSel = cmdForm.querySelector('[name="category"]');
        const resetLink = cmdForm.querySelector('[data-commands-reset]');
        const countEl = document.querySelector('[data-commands-count]');
        const emptyEl = cmdList.querySelector('[data-commands-empty]');
        const cards = [...cmdList.querySelectorAll('.codex-command')];

        const applyCmdFilter = (updateUrl) => {
            const q = (qInput && qInput.value || '').trim().toLowerCase();
            const cat = (catSel && catSel.value) || '';
            let visible = 0;
            cards.forEach(card => {
                const ok = (!cat || card.dataset.category === cat) && (!q || (card.dataset.search || '').includes(q));
                card.hidden = !ok;
                if (ok) visible++;
            });
            if (countEl) countEl.textContent = visible + (visible === 1 ? ' command' : ' commands');
            if (emptyEl) emptyEl.hidden = visible > 0;
            if (updateUrl) {
                const params = new URLSearchParams();
                if (q) params.set('q', q);
                if (cat) params.set('category', cat);
                const qs = params.toString();
                window.history.replaceState(null, '', '/tools/commands' + (qs ? '?' + qs : ''));
            }
        };

        const params = new URLSearchParams(window.location.search);
        if (params.has('q') && qInput) qInput.value = params.get('q') || '';
        if (params.has('category') && catSel) catSel.value = params.get('category') || '';
        if (params.toString()) applyCmdFilter(false);

        cmdForm.addEventListener('submit', e => { e.preventDefault(); applyCmdFilter(true); });
        if (catSel) catSel.addEventListener('change', () => applyCmdFilter(true));
        if (qInput) qInput.addEventListener('input', () => applyCmdFilter(true));
        if (resetLink) resetLink.addEventListener('click', e => {
            e.preventDefault();
            if (qInput) qInput.value = '';
            if (catSel) catSel.value = '';
            applyCmdFilter(true);
        });
    }

    // 3. Static-safe client-side Class Explorer & Comparison (/tools/classes)
    const clsForm = document.querySelector('[data-classes-form]');
    const clsGrid = document.querySelector('[data-classes-grid]');
    const clsDataEl = document.getElementById('codex-classes-data');
    if (clsForm && clsGrid) {
        let allClasses = [];
        try { allClasses = JSON.parse((clsDataEl && clsDataEl.textContent) || '[]'); } catch (_) { allClasses = []; }
        const classByKey = Object.fromEntries(allClasses.map(c => [c.key, c]));
        const qInput = clsForm.querySelector('[name="q"]');
        const focusSel = clsForm.querySelector('[name="focus"]');
        const resetLink = clsForm.querySelector('[data-classes-reset]');
        const countEl = document.querySelector('[data-classes-count]');
        const emptyEl = clsGrid.querySelector('[data-classes-empty]');
        const cards = [...clsGrid.querySelectorAll('.codex-class')];
        const cmpForm = document.querySelector('[data-compare-form]');
        const cmpPanel = document.querySelector('[data-compare-panel]');
        const cmpGrid = document.querySelector('[data-compare-grid]');
        const cmpCount = document.querySelector('[data-compare-count]');
        const plannerBase = (cmpPanel && cmpPanel.dataset.plannerBase) || '/tools/party-planner';

        const applyClsFilter = (updateUrl) => {
            const q = (qInput && qInput.value || '').trim().toLowerCase();
            const focus = (focusSel && focusSel.value) || '';
            let visible = 0;
            cards.forEach(card => {
                const tags = (card.dataset.tags || '').split(',');
                const ok = (!focus || tags.includes(focus)) && (!q || (card.dataset.search || '').includes(q));
                card.hidden = !ok;
                if (ok) visible++;
            });
            if (countEl) countEl.textContent = visible + ' classes · select up to three to compare';
            if (emptyEl) emptyEl.hidden = visible > 0;
            if (updateUrl) {
                const params = new URLSearchParams();
                if (q) params.set('q', q);
                if (focus) params.set('focus', focus);
                const qs = params.toString();
                window.history.replaceState(null, '', '/tools/classes' + (qs ? '?' + qs : ''));
            }
        };

        const renderComparison = () => {
            if (!cmpForm || !cmpPanel || !cmpGrid) return;
            const checked = [...cmpForm.querySelectorAll('input[name="compare[]"]:checked')].map(i => i.value).slice(0, 3);
            const entries = checked.map(k => classByKey[k]).filter(Boolean);
            cmpPanel.hidden = entries.length === 0;
            if (!entries.length) return;
            if (cmpCount) cmpCount.textContent = entries.length + ' selected · up to three';
            cmpGrid.innerHTML = entries.map(e =>
                '<article><h3>' + escHtml(e.name) + '</h3><p class="eyebrow">' + escHtml(e.family) + ' → ' + escHtml(e.name) + '</p><p><strong>Focus:</strong> ' + escHtml(e.strength) + '</p><p>' + escHtml(e.tip) + '</p><a class="hub-text-link" href="' + escHtml(plannerBase + '?class=' + encodeURIComponent(e.key)) + '">Plan a party with this class →</a></article>'
            ).join('');
        };

        const params = new URLSearchParams(window.location.search);
        if (params.has('q') && qInput) qInput.value = params.get('q') || '';
        if (params.has('focus') && focusSel) focusSel.value = params.get('focus') || '';
        if (params.toString()) applyClsFilter(false);
        const cmpKeys = params.getAll('compare[]').slice(0, 3);
        if (cmpKeys.length && cmpForm) {
            cmpForm.querySelectorAll('input[name="compare[]"]').forEach(cb => { cb.checked = cmpKeys.includes(cb.value); });
            renderComparison();
        }

        clsForm.addEventListener('submit', e => { e.preventDefault(); applyClsFilter(true); });
        if (focusSel) focusSel.addEventListener('change', () => applyClsFilter(true));
        if (qInput) qInput.addEventListener('input', () => applyClsFilter(true));
        if (resetLink) resetLink.addEventListener('click', e => {
            e.preventDefault();
            if (qInput) qInput.value = '';
            if (focusSel) focusSel.value = '';
            applyClsFilter(true);
        });
        if (cmpForm) {
            cmpForm.addEventListener('submit', e => {
                e.preventDefault();
                renderComparison();
                if (cmpPanel && !cmpPanel.hidden) cmpPanel.scrollIntoView({ behavior: 'smooth', block: 'start' });
            });
            cmpForm.addEventListener('change', e => {
                if (e.target && e.target.name === 'compare[]') {
                    const checked = [...cmpForm.querySelectorAll('input[name="compare[]"]:checked')];
                    if (checked.length > 3) e.target.checked = false;
                    renderComparison();
                }
            });
        }
    }

    // 4. Adjustable Enchant, Manastone & Tempering Calculator (/tools/calculator)
    const calcRoot = document.querySelector('[data-enh-calc]');
    if (calcRoot) {
        const STONES = {
            ALPHA:   { name: 'Alpha',   baseLevel: 20, qualityId: 2 },
            BETA:    { name: 'Beta',    baseLevel: 40, qualityId: 3 },
            GAMMA:   { name: 'Gamma',   baseLevel: 55, qualityId: 4 },
            DELTA:   { name: 'Delta',   baseLevel: 60, qualityId: 5 },
            EPSILON: { name: 'Epsilon', baseLevel: 65, qualityId: 6 },
            OMEGA:   { name: 'Omega',   baseLevel: 65, qualityId: 6 },
        };
        const RATE_STORAGE = 'aetherfall.calc-rates.v1';
        const rates = { enchant: 80, amplified: 61, manastone: 85, tempering: 65 };
        try {
            const saved = JSON.parse(localStorage.getItem(RATE_STORAGE) || 'null');
            if (saved && typeof saved === 'object') {
                ['enchant', 'amplified', 'manastone', 'tempering'].forEach(k => {
                    const v = Number(saved[k]);
                    if (Number.isFinite(v) && v >= 1 && v <= 100) rates[k] = Math.round(v);
                });
            }
        } catch (_) {}

        const fmtInt = n => Math.round(n).toLocaleString();
        const fmtDec = (n, d = 1) => Number.isFinite(n) ? (n >= 10000 ? '> 10,000' : n.toFixed(d)) : '∞';
        const fmtPct = p => Math.max(0, Math.min(100, p)).toFixed(1) + '%';
        const pctClass = p => p >= 70 ? 'calc-pill-ok' : (p >= 40 ? 'calc-pill-warn' : 'calc-pill-bad');

        const syncRateControls = () => {
            ['enchant', 'amplified', 'manastone', 'tempering'].forEach(k => {
                const inp = calcRoot.querySelector('[data-rate-input="' + k + '"]');
                const val = calcRoot.querySelector('[data-rate-val="' + k + '"]');
                if (inp) inp.value = String(rates[k]);
                if (val) val.textContent = rates[k] + '%';
            });
            try { localStorage.setItem(RATE_STORAGE, JSON.stringify(rates)); } catch (_) {}
        };

        // Exact EnchantService.enchantChance mirror
        const enchantBaseChance = (itemLevel, itemQuality, level, maxBase, stoneKey) => {
            if (level >= maxBase) return rates.amplified;
            const st = STONES[stoneKey] || STONES.EPSILON;
            let c = rates.enchant;
            c += st.baseLevel - Math.max(itemLevel, 20);
            c += (st.qualityId - itemQuality) * 5;
            if (level === 0) c *= 1.2;
            else if (level < 5) c *= 1.1;
            else if (level >= 10) c *= 0.9;
            return Math.max(0, Math.min(80, c));
        };

        const enchantFinalChance = (itemLevel, itemQuality, level, maxBase, stoneKey, supp) => {
            const base = enchantBaseChance(itemLevel, itemQuality, level, maxBase, stoneKey);
            if (supp <= 0) return Math.max(0, Math.min(100, base));
            return Math.max(0, Math.min(95, base + supp));
        };

        const solveLinear = (a) => {
            const n = a.length;
            for (let col = 0; col < n; col++) {
                let pivot = col;
                for (let row = col + 1; row < n; row++) if (Math.abs(a[row][col]) > Math.abs(a[pivot][col])) pivot = row;
                if (Math.abs(a[pivot][col]) < 1e-12) return null;
                const tmp = a[col]; a[col] = a[pivot]; a[pivot] = tmp;
                const d = a[col][col];
                for (let j = col; j <= n; j++) a[col][j] /= d;
                for (let row = 0; row < n; row++) if (row !== col) {
                    const f = a[row][col];
                    for (let j = col; j <= n; j++) a[row][j] -= f * a[col][j];
                }
            }
            return a.map(r => r[n]);
        };

        // Exact Markov expected stones from every level 0..target-1 to target
        const expectedEnchantStones = (itemLevel, itemQuality, maxBase, target, stoneKey, supp) => {
            const matrix = [];
            for (let lvl = 0; lvl < target; lvl++) {
                const row = new Array(target + 1).fill(0);
                const p = enchantFinalChance(itemLevel, itemQuality, lvl, maxBase, stoneKey, supp) / 100;
                if (p <= 0) return null;
                row[lvl] = 1;
                row[target] = 1;
                const amp = lvl >= maxBase;
                const failLvl = amp ? maxBase : (lvl > 10 && maxBase > 10 ? 10 : Math.max(0, lvl - 1));
                if (failLvl < target) row[failLvl] -= (1 - p);
                if (!amp) {
                    const weights = [[1, 0.90], [2, 0.05], [3, 0.05]];
                    for (const [add, w] of weights) {
                        const next = Math.min(maxBase, lvl + add);
                        if (next < target) row[next] -= p * w;
                    }
                } else {
                    const next = lvl + 1;
                    if (next < target) row[next] -= p;
                }
                matrix.push(row);
            }
            return solveLinear(matrix);
        };

        const recalcEnchant = () => {
            const itemLevel = Math.max(1, Math.min(65, parseInt(calcRoot.querySelector('[data-e="itemLevel"]').value, 10) || 65));
            const itemQuality = parseInt(calcRoot.querySelector('[data-e="itemQuality"]').value, 10) || 6;
            const stoneKey = calcRoot.querySelector('[data-e="stone"]').value || 'EPSILON';
            const supp = parseFloat(calcRoot.querySelector('[data-e="supp"]').value) || 0;
            const maxBase = parseInt(calcRoot.querySelector('[data-e="maxBase"]').value, 10) || 15;
            let from = Math.max(0, Math.min(19, parseInt(calcRoot.querySelector('[data-e="from"]').value, 10) || 0));
            let to = Math.max(1, Math.min(20, parseInt(calcRoot.querySelector('[data-e="to"]').value, 10) || 15));
            if (to <= from) to = Math.min(20, from + 1);
            const price = Math.max(0, Number(calcRoot.querySelector('[data-e="price"]').value) || 0);

            const expectedArr = expectedEnchantStones(itemLevel, itemQuality, maxBase, to, stoneKey, supp);
            const expTotal = expectedArr ? expectedArr[from] : Infinity;
            const firstStepP = enchantFinalChance(itemLevel, itemQuality, from, maxBase, stoneKey, supp);
            const lastStepP = enchantFinalChance(itemLevel, itemQuality, to - 1, maxBase, stoneKey, supp);

            const sumEl = calcRoot.querySelector('[data-e-summary]');
            if (sumEl) {
                sumEl.innerHTML =
                    '<div class="calc-kpi is-cyan"><small>Expected Stones (+' + from + ' → +' + to + ')</small><strong>' + fmtDec(expTotal) + '</strong><span>Exact Markov average (includes +2/+3 crits &amp; fails)</span></div>' +
                    '<div class="calc-kpi"><small>Next Step (+' + from + ' → +' + (from + 1) + ')</small><strong class="' + pctClass(firstStepP) + '">' + fmtPct(firstStepP) + '</strong><span>' + STONES[stoneKey].name + ' stone' + (supp ? ' + ' + supp + '% supp' : '') + '</span></div>' +
                    '<div class="calc-kpi"><small>Hardest Step (+' + (to - 1) + ' → +' + to + ')</small><strong class="' + pctClass(lastStepP) + '">' + fmtPct(lastStepP) + '</strong><span>' + (to > maxBase ? 'Amplified breakthrough tier' : (to > 10 ? 'Fails drop back to +10' : 'Fails drop by -1')) + '</span></div>' +
                    '<div class="calc-kpi"><small>Expected Kinah Cost</small><strong>' + (price > 0 && Number.isFinite(expTotal) ? fmtInt(expTotal * price) : '—') + '</strong><span>' + (price > 0 ? 'At ' + fmtInt(price) + ' Kinah per stone' : 'Enter a stone price to estimate Kinah') + '</span></div>';
            }

            const tbody = calcRoot.querySelector('[data-e-table]');
            if (tbody) {
                let rows = '';
                for (let lvl = from; lvl < to; lvl++) {
                    const baseP = enchantBaseChance(itemLevel, itemQuality, lvl, maxBase, stoneKey);
                    const finalP = enchantFinalChance(itemLevel, itemQuality, lvl, maxBase, stoneKey, supp);
                    const amp = lvl >= maxBase;
                    const failText = amp ? 'Resets to +' + maxBase + ' (loses Amplification)' : (lvl > 10 && maxBase > 10 ? 'Drops back to +10' : (lvl === 0 ? 'Stays +0' : 'Drops to +' + (lvl - 1)));
                    const remStones = expectedArr ? fmtDec(expectedArr[lvl]) : '∞';
                    rows += '<tr><td><strong>+' + lvl + ' → +' + (lvl + 1) + '</strong>' + (amp ? ' <small>Amplified</small>' : '') + '</td>' +
                        '<td class="' + pctClass(baseP) + '">' + fmtPct(baseP) + '</td>' +
                        '<td class="' + pctClass(finalP) + '">' + fmtPct(finalP) + '</td>' +
                        '<td>' + failText + '</td><td>' + remStones + ' stones</td></tr>';
                }
                tbody.innerHTML = rows;
            }

            const cmpBody = calcRoot.querySelector('[data-e-compare]');
            if (cmpBody) {
                let rows = '';
                for (const [k, info] of Object.entries(STONES)) {
                    const p0 = enchantFinalChance(itemLevel, itemQuality, 0, maxBase, k, supp);
                    const p5 = enchantFinalChance(itemLevel, itemQuality, 5, maxBase, k, supp);
                    const p10 = enchantFinalChance(itemLevel, itemQuality, 10, maxBase, k, supp);
                    const exp = expectedEnchantStones(itemLevel, itemQuality, maxBase, to, k, supp);
                    rows += '<tr' + (k === stoneKey ? ' style="background:#c8aa7014"' : '') + '><td><strong>' + info.name + '</strong> <small>Lv ' + info.baseLevel + '</small></td>' +
                        '<td class="' + pctClass(p0) + '">' + fmtPct(p0) + '</td>' +
                        '<td class="' + pctClass(p5) + '">' + fmtPct(p5) + '</td>' +
                        '<td class="' + pctClass(p10) + '">' + fmtPct(p10) + '</td>' +
                        '<td><strong>' + (exp ? fmtDec(exp[from]) + ' stones' : 'Impossible (0%)') + '</strong></td></tr>';
                }
                cmpBody.innerHTML = rows;
            }
        };

        const recalcManastone = () => {
            const itemLevel = Math.max(1, Math.min(65, parseInt(calcRoot.querySelector('[data-m="itemLevel"]').value, 10) || 65));
            const stoneLevel = Math.max(10, Math.min(70, parseInt(calcRoot.querySelector('[data-m="stoneLevel"]').value, 10) || 60));
            const isRare = calcRoot.querySelector('[data-m="rare"]').value === '1';
            const sockets = Math.max(1, Math.min(6, parseInt(calcRoot.querySelector('[data-m="sockets"]').value, 10) || 6));
            const supp = parseFloat(calcRoot.querySelector('[data-m="supp"]').value) || 0;
            const price = Math.max(0, Number(calcRoot.querySelector('[data-m="price"]').value) || 0);

            const baseStart = rates.manastone * (isRare ? 0.8 : 1.0);
            let totalExp = 0;
            let cleanSweep = 1;
            let rows = '';
            for (let slot = 0; slot < sockets; slot++) {
                const div = slot * 1.25 + 1.75;
                const lvlBonus = (itemLevel - stoneLevel) / div;
                const finalP = Math.max(0, Math.min(100, baseStart + lvlBonus + supp));
                const exp = finalP > 0 ? 100 / finalP : Infinity;
                totalExp += exp;
                cleanSweep *= (finalP / 100);
                rows += '<tr><td><strong>Slot #' + (slot + 1) + '</strong></td><td>÷ ' + div.toFixed(2) + '</td>' +
                    '<td>' + (lvlBonus >= 0 ? '+' : '') + lvlBonus.toFixed(1) + '%</td>' +
                    '<td class="' + pctClass(finalP) + '">' + fmtPct(finalP) + '</td>' +
                    '<td>' + fmtDec(exp, 2) + ' stones</td></tr>';
            }

            const sumEl = calcRoot.querySelector('[data-m-summary]');
            if (sumEl) {
                sumEl.innerHTML =
                    '<div class="calc-kpi is-cyan"><small>Expected Manastones (' + sockets + ' slots)</small><strong>' + fmtDec(totalExp) + '</strong><span>Average stones consumed to fill all ' + sockets + ' slots</span></div>' +
                    '<div class="calc-kpi"><small>Base After Grade</small><strong>' + fmtPct(baseStart) + '</strong><span>' + (isRare ? 'Rare/Composite ×0.8 penalty applied' : 'Normal stone (no grade penalty)') + '</span></div>' +
                    '<div class="calc-kpi"><small>Zero-Fail Streak Chance</small><strong>' + fmtPct(cleanSweep * 100) + '</strong><span>Odds of landing all ' + sockets + ' slots first try</span></div>' +
                    '<div class="calc-kpi"><small>Expected Kinah Cost</small><strong>' + (price > 0 && Number.isFinite(totalExp) ? fmtInt(totalExp * price) : '—') + '</strong><span>' + (price > 0 ? 'At ' + fmtInt(price) + ' Kinah per stone' : 'Enter a stone price to estimate Kinah') + '</span></div>';
            }
            const tbody = calcRoot.querySelector('[data-m-table]');
            if (tbody) tbody.innerHTML = rows;
        };

        const recalcTempering = () => {
            const kind = calcRoot.querySelector('[data-t="kind"]').value || 'accessory';
            const target = Math.max(1, Math.min(10, parseInt(calcRoot.querySelector('[data-t="target"]').value, 10) || 5));
            const solPrice = Math.max(0, Number(calcRoot.querySelector('[data-t="solPrice"]').value) || 0);
            const itemPrice = Math.max(0, Number(calcRoot.querySelector('[data-t="itemPrice"]').value) || 0);

            const stepP = lvl => lvl === 0 ? 100 : (kind === 'plume' ? Math.max(25, 100 - lvl * 10) : rates.tempering);
            let expSol = 0;
            let expPlumes = 1;
            let cumProb = 1;
            let rows = '';
            for (let lvl = 0; lvl < target; lvl++) {
                const p = Math.max(0, Math.min(100, stepP(lvl))) / 100;
                cumProb *= p;
                expSol = p > 0 ? (expSol + 1) / p : Infinity;
                if (kind === 'plume') expPlumes = cumProb > 0 ? 1 / cumProb : Infinity;
                rows += '<tr><td><strong>+' + lvl + ' → +' + (lvl + 1) + '</strong></td>' +
                    '<td class="' + pctClass(p * 100) + '">' + fmtPct(p * 100) + '</td>' +
                    '<td>' + fmtPct(cumProb * 100) + '</td>' +
                    '<td>' + fmtDec(expSol) + ' solutions</td>' +
                    '<td>' + (lvl === 0 ? 'Safe (100%)' : (kind === 'plume' ? '<span class="calc-pill-bad">Plume destroyed</span>' : 'Resets to +0')) + '</td></tr>';
            }
            const totalKinah = (solPrice > 0 ? expSol * solPrice : 0) + (kind === 'plume' && itemPrice > 0 ? expPlumes * itemPrice : 0);

            const sumEl = calcRoot.querySelector('[data-t-summary]');
            if (sumEl) {
                sumEl.innerHTML =
                    '<div class="calc-kpi is-cyan"><small>Expected Solutions (+0 → +' + target + ')</small><strong>' + fmtDec(expSol) + '</strong><span>Exact expected Tempering Solutions</span></div>' +
                    '<div class="calc-kpi"><small>' + (kind === 'plume' ? 'Single-Plume Survival' : 'Straight-Run Chance') + '</small><strong class="' + pctClass(cumProb * 100) + '">' + fmtPct(cumProb * 100) + '</strong><span>Odds of hitting +' + target + ' without failing once</span></div>' +
                    '<div class="calc-kpi"><small>' + (kind === 'plume' ? 'Expected Plumes Needed' : 'Item Risk') + '</small><strong>' + (kind === 'plume' ? fmtDec(expPlumes) : 'Safe') + '</strong><span>' + (kind === 'plume' ? 'Plumes break on failure at +1 or higher' : 'Accessories reset to +0, never break') + '</span></div>' +
                    '<div class="calc-kpi"><small>Expected Kinah Cost</small><strong>' + (totalKinah > 0 && Number.isFinite(totalKinah) ? fmtInt(totalKinah) : '—') + '</strong><span>' + (totalKinah > 0 ? 'Solutions' + (kind === 'plume' && itemPrice > 0 ? ' + replacement plumes' : '') : 'Enter prices to estimate Kinah') + '</span></div>';
            }
            const tbody = calcRoot.querySelector('[data-t-table]');
            if (tbody) tbody.innerHTML = rows;
        };

        const recalcAll = () => { recalcEnchant(); recalcManastone(); recalcTempering(); };

        syncRateControls();
        recalcAll();

        calcRoot.querySelectorAll('[data-rate-input]').forEach(inp => {
            inp.addEventListener('input', () => {
                rates[inp.dataset.rateInput] = Math.max(1, Math.min(100, parseInt(inp.value, 10) || 1));
                syncRateControls();
                recalcAll();
            });
        });
        calcRoot.querySelectorAll('[data-rate-preset]').forEach(btn => {
            btn.addEventListener('click', () => {
                const p = btn.dataset.ratePreset;
                if (p === 'vanilla') { rates.enchant = 65; rates.amplified = 61; rates.manastone = 75; rates.tempering = 65; }
                else if (p === 'high') { rates.enchant = 90; rates.amplified = 75; rates.manastone = 90; rates.tempering = 80; }
                else { rates.enchant = 80; rates.amplified = 61; rates.manastone = 85; rates.tempering = 65; }
                syncRateControls();
                recalcAll();
            });
        });
        calcRoot.querySelectorAll('[data-calc-tab]').forEach(tab => {
            tab.addEventListener('click', () => {
                const target = tab.dataset.calcTab;
                calcRoot.querySelectorAll('[data-calc-tab]').forEach(t => {
                    const active = t === tab;
                    t.classList.toggle('is-active', active);
                    t.setAttribute('aria-selected', String(active));
                });
                calcRoot.querySelectorAll('[data-calc-panel]').forEach(p => {
                    p.hidden = p.dataset.calcPanel !== target;
                });
            });
        });
        calcRoot.querySelectorAll('[data-e]').forEach(el => { el.addEventListener('input', recalcEnchant); el.addEventListener('change', recalcEnchant); });
        calcRoot.querySelectorAll('[data-m]').forEach(el => { el.addEventListener('input', recalcManastone); el.addEventListener('change', recalcManastone); });
        calcRoot.querySelectorAll('[data-t]').forEach(el => { el.addEventListener('input', recalcTempering); el.addEventListener('change', recalcTempering); });
    }

    const root=document.querySelector('[data-party-planner]');
    if (!root) return;
    const status=root.querySelector('[data-party-status]');
    const controls=root.querySelector('[data-planner-controls]');
    const formationSel=root.querySelector('[data-party-formation]');
    const slots=[...root.querySelectorAll('[data-party-slot]')].map((node,idx)=>({node,
        name:node.querySelector('[data-party-name]'),
        defaultName:'Companion'+idx,
        class:node.querySelector('[data-party-class]'),role:node.querySelector('[data-party-role]'),kind:node.querySelector('[data-party-kind]')}));
    const classKeys=[...slots[0].class.options].map(option=>option.value);
    const names=Object.fromEntries([...slots[0].class.options].map(option=>[option.value,option.textContent]));
    const storageKey='aetherfall.party-plan.v1';
    const message=text=>{status.textContent=text;};
    const capture=()=>plans.validate({schema:1,members:slots.map(slot=>({class:slot.class.value,role:slot.role.value,kind:slot.kind.value}))},classKeys);

    function renderSynergyAndCommands(plan) {
        const active = plan.members.filter(m => m.class !== '');
        const cls = new Set(active.map(m => m.class));
        const hasTank = active.some(m => m.role === 'tank') || cls.has('TEMPLAR') || cls.has('GLADIATOR') || cls.has('RIDER');
        const hasMainHeal = cls.has('CLERIC') || (cls.has('BARD') && cls.has('CHANTER'));
        const hasCleanse = cls.has('CLERIC') || cls.has('BARD');
        const hasDispel = cls.has('SPIRIT_MASTER') || cls.has('BARD');
        const hasSpeedBuff = cls.has('CHANTER');
        const hasMpSustain = cls.has('BARD') || cls.has('CHANTER');
        const hasCc = cls.has('SORCERER') || cls.has('SPIRIT_MASTER') || cls.has('RANGER') || cls.has('BARD');
        const hasBurstDps = active.filter(m => m.role === 'melee' || m.role === 'ranged').length >= 2;

        const checks = [
            ['Frontline / Taunt', hasTank, hasTank ? 'Templar / Glad / AT holds boss aggro' : 'No tank — fragile casters will pull aggro'],
            ['Main Healing', hasMainHeal, hasMainHeal ? 'Sustained group healing & rez covered' : 'Add a Cleric for 6-man boss damage'],
            ['Cleanse & Disease', hasCleanse, hasCleanse ? 'Cleric / Songweaver clears lethal debuffs' : 'Missing cleanse for Sauro / Danuar / IS'],
            ['Enemy Buff Strip', hasDispel, hasDispel ? 'SM / SW strips boss reflect & shields' : 'Optional, very strong vs Rentus & PvP'],
            ['Word of Wind / Mantras', hasSpeedBuff, hasSpeedBuff ? 'Chanter boosts party DPS & survival' : 'Consider Chanter for faster boss burns'],
            ['MP Sustain', hasMpSustain, hasMpSustain ? 'Mana recovery keeps long fights moving' : 'Bring extra mana potions on long bosses'],
            ['CC / Sleep / Fear', hasCc, hasCc ? 'Safe crowd-control on multi-mob pulls' : 'Focus-pull carefully with .bot pull'],
            ['DPS Check', hasBurstDps, hasBurstDps ? 'Enough damage dealers for timers' : 'Low DPS — boss enrages may get tight'],
        ];

        const synEl = root.querySelector('[data-party-synergy]');
        if (synEl) {
            synEl.innerHTML = checks.map(([title, ok, note]) =>
                '<div class="synergy-chip ' + (ok ? 'is-ok' : 'is-miss') + '"><strong>' + (ok ? '✓ ' : '✗ ') + escHtml(title) + '</strong><span>' + escHtml(note) + '</span></div>'
            ).join('');
        }

        const dungEl = root.querySelector('[data-party-dungeons]');
        if (dungEl) {
            const dungeons = [
                ['Rentus Base / Steel Rose', active.length >= 3 && hasTank && hasMainHeal],
                ['Beshmundir Temple', active.length >= 4 && hasTank && hasMainHeal && hasCleanse],
                ['Sauro Supply Base', active.length >= 5 && hasTank && hasMainHeal && hasCleanse && hasBurstDps],
                ['Danuar Reliquary', active.length >= 5 && hasTank && hasMainHeal && hasCleanse && hasBurstDps],
                ['Infinity Shard', active.length === 6 && hasTank && hasMainHeal && hasCleanse && hasSpeedBuff && hasBurstDps],
            ];
            dungEl.innerHTML = dungeons.map(([name, ready]) =>
                '<span class="dungeon-pill ' + (ready ? 'is-ready' : 'is-warn') + '">' + (ready ? '✓ Ready: ' : '• Needs tweaks: ') + escHtml(name) + '</span>'
            ).join('');
        }

        const cmdOut = root.querySelector('[data-party-cmd-output]');
        if (cmdOut) {
            const lines = [];
            slots.forEach((slot, idx) => {
                if (idx === 0 || !slot.class.value) return;
                const rawName = (slot.name && slot.name.value.trim()) || slot.defaultName;
                const safeName = rawName.replace(/[^A-Za-z0-9_]/g, '') || slot.defaultName;
                if (slot.kind.value === 'alt') lines.push('.bot add ' + safeName);
                else if (slot.kind.value === 'temporary') lines.push('.bot generate ' + safeName + ' ' + slot.class.value.toLowerCase());
                if (slot.kind.value !== 'player') lines.push('.bot role ' + safeName + ' ' + slot.role.value);
            });
            const formVal = (formationSel && formationSel.value) || 'circle';
            if (lines.length) {
                lines.push('.bot formation ' + formVal);
                lines.push('.bot supplies on all');
                lines.push('.bot guard all');
            }
            cmdOut.textContent = lines.length
                ? lines.join('\n')
                : '# Add at least one companion (Owned alt or Temporary bot) in slots 02-06 to generate .bot commands.';
        }
    }

    function update() {
        slots.forEach((slot,index)=>{
            const empty=slot.class.value==='';slot.node.classList.toggle('is-empty',empty);
            slot.role.disabled=empty;slot.kind.disabled=index===0 || empty;
            if (slot.name) slot.name.disabled = empty || slot.kind.value === 'player';
        });
        const plan=capture(),summary=plans.summary(plan),counts=root.querySelector('[data-party-counts]');
        counts.replaceChildren();
        for (const [label,count] of [['Members',summary.members],['Players',summary.players],['Companions',summary.companions],...roles.map(role=>[roleNames[role],summary.roles[role]])]) {
            const item=document.createElement('div'),value=document.createElement('strong'),name=document.createElement('span');
            value.textContent=String(count);name.textContent=label;item.append(value,name);counts.append(item);
        }
        renderSynergyAndCommands(plan);
        const advice=[];
        if (!summary.roles.tank) advice.push('No tank role assigned — assign a Templar, Gladiator, or Aethertech for boss pulls.');
        if (!summary.roles.healer) advice.push('No main healer assigned — add a Cleric for sustained group heals and cleanses.');
        if (plan.members.some(member=>member.class!=='' && member.role==='healer' && !['CLERIC','CHANTER','BARD'].includes(member.class))) advice.push('Check that your planned healer class actually has healing skills.');
        if (!advice.length) advice.push('Solid lineup — copy the .bot commands below or save your party inside the in-game Companions window.');
        root.querySelector('[data-party-advice]').textContent=advice.join(' ');
        root.querySelector('[data-party-share-output]').hidden=true;
    }
    function render(plan) {
        plan.members.forEach((member,index)=>{
            slots[index].class.value=member.class;slots[index].role.value=member.role;slots[index].kind.value=member.kind;
        });
        update();
    }
    let initial=plans.preset('balanced'),initialMessage='Choose your classes and roles, then save or share your plan.';
    try {
        const saved=localStorage.getItem(storageKey);
        if (saved) { initial=plans.validate(JSON.parse(saved),classKeys); initialMessage='Your saved party plan is loaded.'; }
    } catch (_) { initialMessage='No usable saved plan was found. You can build a new one below.'; }
    const requestedClass=new URLSearchParams(window.location.search).get('class');
    if (classKeys.includes(requestedClass)) {
        initial.members[0].class=requestedClass;
        initial.members[0].role=[...slots[0].class.options].find(option=>option.value===requestedClass).dataset.defaultRole;
        initialMessage='Your chosen class is in the first slot. Adjust the rest of your party below.';
    }
    if (window.location.hash.startsWith('#party=')) {
        try { initial=plans.decode(window.location.hash.slice(7),classKeys); initialMessage='Shared plan loaded. Save it on this device if you want to keep it.'; }
        catch (_) { initialMessage='This share link could not be read. Your saved plan or a starting formation is shown instead.'; }
    }
    render(initial);message(initialMessage);controls.hidden=false;
    root.querySelector('[data-party-form]').addEventListener('submit',event=>event.preventDefault());
    root.querySelector('[data-party-form]').addEventListener('input',()=>update());
    if (formationSel) formationSel.addEventListener('change',()=>update());
    root.querySelector('[data-party-form]').addEventListener('change',event=>{
        const slot=slots.find(slot=>slot.class===event.target);
        if (slot && slot.class.value!=='') slot.role.value=slot.class.selectedOptions[0].dataset.defaultRole;
        update();message('Lineup updated — .bot commands refreshed below.');
    });
    const copyCmdsBtn = root.querySelector('[data-party-copy-cmds]');
    if (copyCmdsBtn) copyCmdsBtn.addEventListener('click',async ()=>{
        const text = (root.querySelector('[data-party-cmd-output]')?.textContent || '').trim();
        try { await copy(text); message('.bot commands copied! Paste them line-by-line into Aion chat.'); }
        catch (_) { message('Clipboard access is unavailable. Select and copy the commands box above.'); }
    });
    root.querySelector('[data-party-apply]').addEventListener('click',()=>{
        render(plans.preset(root.querySelector('[data-party-preset]').value));
        message('Starting formation applied. Your saved plan stays available until you save these choices.');
    });
    root.querySelector('[data-party-save]').addEventListener('click',()=>{
        try { localStorage.setItem(storageKey,JSON.stringify(capture()));message('Party plan saved on this device.'); }
        catch (_) { message('Browser storage is unavailable. Create a share link to keep your plan.'); }
    });
    root.querySelector('[data-party-share]').addEventListener('click',async ()=>{
        const url=new URL(window.location.href);url.search='';url.hash='party='+plans.encode(capture());
        const output=root.querySelector('[data-party-link]');output.value=url.href;
        root.querySelector('[data-party-share-output]').hidden=false;output.focus();output.select();
        try { await copy(url.href);message('Share link copied. It contains your class, role and member choices.'); }
        catch (_) { message('Share link ready. Copy it from the field above.'); }
    });
    root.querySelector('[data-party-copy]').addEventListener('click',async ()=>{
        const lines=['Aetherfall party plan',...capture().members.map((member,index)=>member.class!==''
            ? `${index+1}. ${names[member.class]} / ${roleNames[member.role]} / ${kindNames[member.kind]}` : `${index+1}. Empty slot`)];
        const text=lines.join('\n');
        try { await copy(text);message('Party roster copied.'); }
        catch (_) {
            message('Clipboard access is unavailable. Use Create Share Link to keep or share this composition.');
        }
    });
})();
