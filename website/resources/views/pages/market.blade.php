@extends('layouts.app')
@section('title', 'Live Central Market | Aetherfall')
@section('meta_description', 'Browse real-time Cross-Repack Online Central Market listings and recent trades across opted-in Aetherfall 4.8 repack realms.')
@push('head')
<style>
.af-mkt-hero {
    position: relative;
    overflow: hidden;
    padding: 72px 0 54px;
    background: #070d16;
    border-bottom: 1px solid rgba(143, 227, 236, .22);
}
.af-mkt-hero::before {
    content: "";
    position: absolute;
    inset: 0;
    background:
        linear-gradient(180deg, rgba(7, 13, 22, .62) 0%, rgba(7, 13, 22, .88) 68%, #070d16 100%),
        radial-gradient(ellipse 70% 60% at 72% 18%, rgba(58, 159, 190, .20), transparent 70%),
        url("{{ asset('images/aetherfall/hero-v1.png') }}") center 28% / cover no-repeat;
    opacity: .92;
    pointer-events: none;
}
.af-mkt-hero::after {
    content: "";
    position: absolute;
    left: 0;
    right: 0;
    bottom: 0;
    height: 2px;
    background: linear-gradient(90deg, transparent, #397b98, #bcdfeb, #d6b878, #397b98, transparent);
    pointer-events: none;
}
.af-mkt-hero-inner { position: relative; z-index: 2; }
.af-mkt-hero-top {
    display: flex;
    flex-wrap: wrap;
    justify-content: space-between;
    align-items: flex-end;
    gap: 24px;
    margin-bottom: 34px;
}
.af-mkt-hero-copy { max-width: 680px; }
.af-mkt-eyebrow {
    display: inline-flex;
    align-items: center;
    gap: 10px;
    font-size: 10px;
    font-weight: 600;
    letter-spacing: 2.6px;
    text-transform: uppercase;
    color: #9ddce6;
    margin-bottom: 12px;
}
.af-mkt-eyebrow i {
    width: 7px;
    height: 7px;
    border-radius: 50%;
    background: #8fe3ec;
    box-shadow: 0 0 10px rgba(143, 227, 236, .85);
    display: inline-block;
}
.af-mkt-eyebrow.is-offline { color: #d6b878; }
.af-mkt-eyebrow.is-offline i { background: #d6b878; box-shadow: none; }
.af-mkt-hero h1 {
    margin: 0 0 12px;
    font: 600 clamp(30px, 4.4vw, 48px)/1.12 'Cinzel', Georgia, serif;
    letter-spacing: 2px;
    color: #f4ebd8;
    text-transform: uppercase;
}
.af-mkt-hero p {
    margin: 0;
    color: #b4c6d8;
    font-size: 14px;
    line-height: 1.75;
}
.af-mkt-hero-meta {
    display: flex;
    align-items: center;
    gap: 12px;
}
.af-mkt-updated {
    font-size: 11px;
    letter-spacing: .8px;
    color: #91abc0;
    white-space: nowrap;
}
.af-mkt-stats {
    display: grid;
    grid-template-columns: repeat(4, minmax(0, 1fr));
    background: rgba(10, 23, 37, .90);
    border: 1px solid rgba(145, 217, 224, .26);
    border-top: 1px solid rgba(143, 227, 236, .48);
}
.af-mkt-stat {
    display: flex;
    align-items: center;
    gap: 16px;
    padding: 20px 24px;
    min-width: 0;
}
.af-mkt-stat + .af-mkt-stat { border-left: 1px solid rgba(215, 190, 137, .18); }
.af-mkt-stat-ico {
    flex: 0 0 32px;
    text-align: center;
    font-size: 22px;
    color: #9ddce6;
    text-shadow: 0 0 16px rgba(143, 227, 236, .35);
}
.af-mkt-stat-ico.gold { color: #d6b878; text-shadow: 0 0 16px rgba(214, 184, 120, .30); }
.af-mkt-stat small {
    display: block;
    font-size: 9px;
    letter-spacing: 1.8px;
    text-transform: uppercase;
    color: #96b0c4;
    margin-bottom: 4px;
}
.af-mkt-stat strong {
    display: block;
    font: 600 clamp(20px, 2.4vw, 28px)/1.15 'Cinzel', Georgia, serif;
    color: #f2e5c8;
    font-variant-numeric: tabular-nums;
}
.af-mkt-stat.is-cyan strong { color: #9de4ed; }

.af-mkt-body { padding: 40px 0 78px; }
.af-mkt-tabs-bar {
    display: flex;
    flex-wrap: wrap;
    justify-content: space-between;
    align-items: center;
    gap: 14px;
    margin-bottom: 20px;
    padding-bottom: 14px;
    border-bottom: 1px solid var(--line);
}
.af-mkt-tabs { display: flex; gap: 6px; flex-wrap: wrap; }
.af-mkt-tab {
    padding: 10px 18px;
    background: transparent;
    border: 1px solid transparent;
    color: #a9bccf;
    font: 600 11px/1 'Inter', sans-serif;
    letter-spacing: 1.4px;
    text-transform: uppercase;
    cursor: pointer;
    transition: background .2s, color .2s, border-color .2s;
}
.af-mkt-tab:hover { color: #ead3a0; border-color: rgba(200, 170, 112, .35); }
.af-mkt-tab.is-active {
    color: #f1dca8;
    background: rgba(200, 170, 112, .11);
    border-color: rgba(200, 170, 112, .45);
}
.af-mkt-count {
    font-size: 11px;
    letter-spacing: 1px;
    color: #8fa6ba;
    text-transform: uppercase;
}
.af-mkt-filters {
    display: grid;
    grid-template-columns: minmax(220px, 2fr) repeat(3, minmax(135px, 1fr));
    gap: 14px;
    padding: 20px 22px;
    margin-bottom: 28px;
    background: linear-gradient(130deg, #132234, #0b1420);
    border: 1px solid rgba(132, 205, 221, .18);
}
.af-mkt-filters label {
    display: grid;
    gap: 7px;
    font-size: 10px;
    letter-spacing: 1.4px;
    text-transform: uppercase;
    color: #9cb4c8;
}
.af-mkt-filters input,
.af-mkt-filters select {
    height: 42px;
    width: 100%;
    padding: 0 12px;
    background: #08121e;
    border: 1px solid rgba(82, 103, 124, .55);
    color: #e8eff4;
    font: 13px 'Inter', sans-serif;
    border-radius: 0;
}
.af-mkt-filters input:focus,
.af-mkt-filters select:focus {
    outline: none;
    border-color: #8fe3ec;
}

.af-mkt-table-wrap {
    overflow-x: auto;
    border: 1px solid rgba(144, 194, 215, .20);
    background: #0a1420;
}
.af-mkt-table {
    width: 100%;
    border-collapse: collapse;
    text-align: left;
    font-size: 13px;
}
.af-mkt-table th {
    padding: 15px 18px;
    background: #102032;
    border-bottom: 1px solid rgba(200, 170, 112, .28);
    color: #c9b483;
    font-size: 10px;
    font-weight: 600;
    letter-spacing: 1.5px;
    text-transform: uppercase;
    white-space: nowrap;
}
.af-mkt-table td {
    padding: 16px 18px;
    border-top: 1px solid rgba(157, 203, 224, .09);
    vertical-align: middle;
    color: #dce6ef;
}
.af-mkt-table tbody tr { transition: background .15s; }
.af-mkt-table tbody tr:hover td { background: rgba(144, 194, 215, .055); }
.af-mkt-table th.num, .af-mkt-table td.num { text-align: right; white-space: nowrap; font-variant-numeric: tabular-nums; }
.af-mkt-row-item {
    display: flex;
    align-items: center;
    gap: 14px;
    min-width: 240px;
}
.af-mkt-grade-bar {
    flex: 0 0 3px;
    align-self: stretch;
    min-height: 36px;
    background: #6f889a;
}
.af-mkt-grade-bar.g-COMMON { background: #b6c8d4; }
.af-mkt-grade-bar.g-RARE { background: #8bcb6d; }
.af-mkt-grade-bar.g-LEGEND { background: #6fb0f5; }
.af-mkt-grade-bar.g-UNIQUE { background: #f1d08a; }
.af-mkt-grade-bar.g-EPIC { background: #f0a85e; }
.af-mkt-grade-bar.g-MYTHIC { background: #d395ee; }
.af-mkt-item-name {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 7px;
    font-weight: 600;
    font-size: 14px;
    line-height: 1.35;
}
.af-q-COMMON { color: #e2ecf4; }
.af-q-RARE { color: #8bcb6d; }
.af-q-LEGEND { color: #6fb0f5; }
.af-q-UNIQUE { color: #f1d08a; }
.af-q-EPIC { color: #f0a85e; }
.af-q-MYTHIC { color: #d395ee; }
.af-q-JUNK { color: #8a96a0; }
.af-pill {
    display: inline-block;
    padding: 2px 7px;
    font-size: 10px;
    font-weight: 700;
    letter-spacing: .7px;
    text-transform: uppercase;
    line-height: 1.35;
}
.af-pill-enchant { background: rgba(143, 227, 236, .12); color: #8fe3ec; border: 1px solid rgba(143, 227, 236, .42); }
.af-pill-temper { background: rgba(214, 184, 120, .12); color: #f1dca8; border: 1px solid rgba(214, 184, 120, .42); }
.af-pill-sell { background: rgba(58, 159, 190, .15); color: #9de4ed; border: 1px solid rgba(58, 159, 190, .50); }
.af-pill-buy { background: rgba(200, 170, 112, .14); color: #f1dca8; border: 1px solid rgba(200, 170, 112, .45); }
.af-mkt-item-sub { display: block; margin-top: 3px; font-size: 11px; color: #8ea4b8; }
.af-mkt-item-attrs { display: block; margin-top: 4px; font-size: 11px; color: #8fe3ec; }
.af-mkt-price {
    font: 600 15px/1.2 'Cinzel', Georgia, serif;
    color: #f1dca8;
    font-variant-numeric: tabular-nums;
}
.af-mkt-price small { display: block; font: 400 10px/1.3 'Inter', sans-serif; color: #8ea4b8; letter-spacing: .8px; text-transform: uppercase; margin-top: 2px; }
.af-mkt-realm {
    display: inline-block;
    padding: 3px 9px;
    background: #0f1f30;
    border: 1px solid rgba(144, 194, 215, .20);
    color: #b7ccde;
    font-size: 11px;
    white-space: nowrap;
}
.af-mkt-empty {
    padding: 56px 24px !important;
    text-align: center;
    background: radial-gradient(ellipse at center, rgba(58, 159, 190, .06), transparent 70%);
}
.af-mkt-empty-ico { font-size: 32px; color: #8fe3ec; opacity: .75; display: block; margin-bottom: 10px; }
.af-mkt-empty strong { display: block; font: 600 19px/1.3 'Cinzel', Georgia, serif; color: #ead7b0; margin-bottom: 8px; }
.af-mkt-empty span { display: block; max-width: 520px; margin: 0 auto; color: #95abc0; font-size: 13px; line-height: 1.7; }
.af-mkt-pager {
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 14px;
    padding: 14px 20px;
    background: #0e1a28;
    border-top: 1px solid rgba(144, 194, 215, .15);
    font-size: 12px;
    color: #96adc2;
}
.af-mkt-pager-btns { display: flex; gap: 8px; }
.af-mkt-pager button {
    padding: 8px 16px;
    background: transparent;
    border: 1px solid rgba(144, 194, 215, .30);
    color: #d7e4ef;
    font: 600 11px/1 'Inter', sans-serif;
    letter-spacing: 1px;
    text-transform: uppercase;
    cursor: pointer;
    transition: border-color .2s, color .2s;
}
.af-mkt-pager button:hover:not(:disabled) { border-color: #d6b878; color: #f1dca8; }
.af-mkt-pager button:disabled { opacity: .35; cursor: default; }

.af-mkt-section-head {
    display: flex;
    justify-content: space-between;
    align-items: baseline;
    gap: 16px;
    margin: 46px 0 18px;
}
.af-mkt-section-head h2 {
    margin: 0;
    font: 600 22px/1.25 'Cinzel', Georgia, serif;
    letter-spacing: 1.2px;
    color: #f0e3c6;
    text-transform: uppercase;
}
.af-mkt-section-head span { font-size: 11px; color: #8da4b8; letter-spacing: 1px; text-transform: uppercase; }

@media (max-width: 1020px) {
    .af-mkt-stats { grid-template-columns: repeat(2, minmax(0, 1fr)); }
    .af-mkt-stat:nth-child(3) { border-left: 0; }
    .af-mkt-stat:nth-child(n+3) { border-top: 1px solid rgba(215, 190, 137, .18); }
    .af-mkt-filters { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 620px) {
    .af-mkt-hero { padding: 48px 0 38px; }
    .af-mkt-stats { grid-template-columns: 1fr; }
    .af-mkt-stat + .af-mkt-stat { border-left: 0; border-top: 1px solid rgba(215, 190, 137, .18); }
    .af-mkt-filters { grid-template-columns: 1fr; padding: 16px; }
    .af-mkt-table th, .af-mkt-table td { padding: 13px 12px; }
    .af-mkt-pager { flex-direction: column; }
}
</style>
@endpush
@section('content')
<section class="af-mkt-hero">
    <div class="container af-mkt-hero-inner">
        <div class="af-mkt-hero-top">
            <div class="af-mkt-hero-copy">
                <div class="af-mkt-eyebrow" id="af-market-pill"><i></i><span id="af-market-pill-text">Connecting to Live Exchange…</span></div>
                <h1>Live Central Market</h1>
                <p>Real-time cross-repack listings and completed trades from opted-in Aetherfall 4.8 players. In-game, Online listings sit directly inside Central Market beside your local Offline rows.</p>
            </div>
            <div class="af-mkt-hero-meta">
                <span class="af-mkt-updated" id="af-updated">Syncing…</span>
                <button type="button" class="btn btn-outline" id="af-refresh" style="cursor:pointer">REFRESH</button>
            </div>
        </div>

        <div class="af-mkt-stats" aria-label="Live market statistics">
            <div class="af-mkt-stat is-cyan">
                <span class="af-mkt-stat-ico" aria-hidden="true">⚖</span>
                <div><small>Active Online Listings</small><strong id="af-stat-listings">—</strong></div>
            </div>
            <div class="af-mkt-stat">
                <span class="af-mkt-stat-ico gold" aria-hidden="true">✦</span>
                <div><small>Waiting Buy Orders</small><strong id="af-stat-buys">—</strong></div>
            </div>
            <div class="af-mkt-stat is-cyan">
                <span class="af-mkt-stat-ico" aria-hidden="true">✺</span>
                <div><small>Active Realms (15m)</small><strong id="af-stat-realms">—</strong></div>
            </div>
            <div class="af-mkt-stat">
                <span class="af-mkt-stat-ico gold" aria-hidden="true">⚔</span>
                <div><small>Trades (Last 24h)</small><strong id="af-stat-trades">—</strong></div>
            </div>
        </div>
    </div>
</section>

<main class="container af-mkt-body">
    <div class="af-mkt-tabs-bar">
        <div class="af-mkt-tabs" id="af-side-tabs" role="tablist" aria-label="Order type">
            <button type="button" class="af-mkt-tab is-active" data-side="S" role="tab" aria-selected="true">For Sale</button>
            <button type="button" class="af-mkt-tab" data-side="B" role="tab" aria-selected="false">Buy Orders</button>
            <button type="button" class="af-mkt-tab" data-side="ALL" role="tab" aria-selected="false">All Orders</button>
        </div>
        <span class="af-mkt-count" id="af-results-count">Loading listings…</span>
    </div>

    <form class="af-mkt-filters" id="af-market-filters" autocomplete="off">
        <label>
            Search item or realm
            <input type="search" id="af-q" placeholder="Sword, Manastone, item ID, or realm…" maxlength="60">
        </label>
        <label>
            Category
            <select id="af-category">
                <option value="All">All Categories</option>
                <option value="Weapons">Weapons</option>
                <option value="Armor">Armor</option>
                <option value="Accessories">Accessories</option>
                <option value="Enhancement">Enhancement</option>
                <option value="Materials">Materials</option>
                <option value="Consumables">Consumables</option>
                <option value="Stigmas">Stigmas</option>
                <option value="Recipes &amp; Skills">Recipes &amp; Skills</option>
                <option value="Coins &amp; Medals">Coins &amp; Medals</option>
                <option value="Appearance">Appearance</option>
                <option value="Other">Other</option>
            </select>
        </label>
        <label>
            Grade
            <select id="af-quality">
                <option value="ALL">Any Grade</option>
                <option value="MYTHIC">Mythic</option>
                <option value="EPIC">Eternal</option>
                <option value="UNIQUE">Fabled</option>
                <option value="LEGEND">Heroic</option>
                <option value="RARE">Superior</option>
                <option value="COMMON">Common</option>
            </select>
        </label>
        <label>
            Sort by
            <select id="af-sort">
                <option value="newest">Newest Listed</option>
                <option value="price-asc">Lowest Price</option>
                <option value="price-desc">Highest Price</option>
                <option value="enchant">Highest Enchant</option>
            </select>
        </label>
    </form>

    <section class="af-mkt-table-wrap" aria-label="Live online listings">
        <table class="af-mkt-table">
            <thead>
                <tr>
                    <th>Item</th>
                    <th>Type</th>
                    <th>Category</th>
                    <th class="num">Qty</th>
                    <th class="num">Unit Price</th>
                    <th>Realm</th>
                    <th class="num">Listed</th>
                </tr>
            </thead>
            <tbody id="af-listings-body">
                <tr>
                    <td colspan="7" class="af-mkt-empty">
                        <span class="af-mkt-empty-ico" aria-hidden="true">⚖</span>
                        <strong>Loading Live Exchange…</strong>
                        <span>Fetching active Online Central Market listings across opted-in realms.</span>
                    </td>
                </tr>
            </tbody>
        </table>
        <div class="af-mkt-pager">
            <span id="af-page-label">Page 1 / 1</span>
            <div class="af-mkt-pager-btns">
                <button type="button" id="af-prev" disabled>← Previous</button>
                <button type="button" id="af-next" disabled>Next →</button>
            </div>
        </div>
    </section>

    <div class="af-mkt-section-head">
        <h2>Recent Cross-Repack Trades</h2>
        <span>Latest 25 completed exchanges</span>
    </div>
    <section class="af-mkt-table-wrap" aria-label="Recent cross-repack trades">
        <table class="af-mkt-table">
            <thead>
                <tr>
                    <th>Item</th>
                    <th class="num">Qty</th>
                    <th class="num">Unit Price</th>
                    <th class="num">Total Kinah</th>
                    <th>Exchange</th>
                    <th class="num">Time</th>
                </tr>
            </thead>
            <tbody id="af-trades-body">
                <tr>
                    <td colspan="6" class="af-mkt-empty">
                        <strong>No Completed Trades Yet</strong>
                        <span>Completed cross-repack purchases and sales will appear here in real time.</span>
                    </td>
                </tr>
            </tbody>
        </table>
    </section>

    <section class="hub-callout">
        <div>
            <span class="eyebrow">Opt-In · Honor-System Play</span>
            <h2>Trade Directly With Other Repack Players</h2>
            <p>Enable <strong>Cross-Repack Online Market</strong> in <strong>Aetherfall Hub → Mods Config → Stores &amp; Economy</strong>, restart GameServer, and switch the small <strong>Offline / Online</strong> toggle when buying or registering a sale inside Central Market. Your local Offline market stays completely untouched.</p>
        </div>
        <a class="btn btn-outline" href="{{ route('download') }}">GET THE REPACK →</a>
    </section>
</main>
@endsection
@push('scripts')
<script src="{{ asset('js/live-market.js') }}?v=20261231-2" defer></script>
@endpush
