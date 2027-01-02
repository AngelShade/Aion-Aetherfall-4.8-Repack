@extends('layouts.app')
@section('title', 'Enchant, Manastone & Tempering Calculator | Aetherfall Repack')
@section('meta_description', 'Adjust your server rates and calculate exact Aion 4.8 Enchantment Stone, Manastone socketing, and Tempering odds and expected stone costs.')
@include('tools.assets')
@section('content')
<main class="container player-hub codex" data-enh-calc>
    <section class="page-intro">
        <div class="eyebrow">Real Aetherfall 4.8 server math</div>
        <h1>Enhancement calculator.</h1>
        <p>Dial in your own server’s Hub rates to see exact per-level success chances, expected stones needed (including +2/+3 crits and +10 resets), manastone slot odds, and plume tempering survival.</p>
    </section>
    @include('tools.navigation')

    <section class="calc-rates-card" aria-label="Your server rates">
        <div class="calc-rates-head">
            <div>
                <span class="eyebrow">Match your Aetherfall Hub settings</span>
                <h2>Your Server Rates</h2>
            </div>
            <div class="calc-presets">
                <button type="button" class="btn btn-outline" data-rate-preset="default">Aetherfall Default (80 / 85 / 65%)</button>
                <button type="button" class="btn btn-outline" data-rate-preset="vanilla">Vanilla+ / Retail (65 / 75 / 65%)</button>
                <button type="button" class="btn btn-outline" data-rate-preset="high">High Rate (90 / 90 / 80%)</button>
            </div>
        </div>
        <div class="calc-rates-grid">
            <label>
                <span>Enchant Base % <strong data-rate-val="enchant">80%</strong></span>
                <input type="range" min="1" max="100" step="1" value="80" data-rate-input="enchant">
                <small>gameserver.rates.enchantment_stone.base_chances</small>
            </label>
            <label>
                <span>Amplified (+16..+20) % <strong data-rate-val="amplified">61%</strong></span>
                <input type="range" min="1" max="100" step="1" value="61" data-rate-input="amplified">
                <small>gameserver.rates.enchantment_stone.amplified_chances</small>
            </label>
            <label>
                <span>Manastone Base % <strong data-rate-val="manastone">85%</strong></span>
                <input type="range" min="1" max="100" step="1" value="85" data-rate-input="manastone">
                <small>gameserver.rates.manastone_chances</small>
            </label>
            <label>
                <span>Tempering Base % <strong data-rate-val="tempering">65%</strong></span>
                <input type="range" min="1" max="100" step="1" value="65" data-rate-input="tempering">
                <small>gameserver.rates.tampering_chances (Accessories)</small>
            </label>
        </div>
    </section>

    <div class="calc-mode-tabs" role="tablist" aria-label="Calculator mode">
        <button type="button" class="is-active" role="tab" aria-selected="true" data-calc-tab="enchant">Enchantment Stones</button>
        <button type="button" role="tab" aria-selected="false" data-calc-tab="manastone">Manastone Socketing</button>
        <button type="button" role="tab" aria-selected="false" data-calc-tab="tempering">Tempering &amp; Plumes</button>
    </div>

    {{-- ENCHANTMENT TAB --}}
    <section class="calc-panel" data-calc-panel="enchant">
        <div class="hub-filters calc-inputs">
            <label>Item Level<input type="number" min="1" max="65" value="65" data-e="itemLevel"></label>
            <label>Item Grade
                <select data-e="itemQuality">
                    <option value="1">Common</option>
                    <option value="2">Superior (Green)</option>
                    <option value="3">Heroic (Blue)</option>
                    <option value="4">Fabled (Gold)</option>
                    <option value="5">Eternal (Orange)</option>
                    <option value="6" selected>Mythic (Purple)</option>
                </select>
            </label>
            <label>Stone Tier
                <select data-e="stone">
                    <option value="ALPHA">Alpha (Lv 20 · Superior)</option>
                    <option value="BETA">Beta (Lv 40 · Heroic)</option>
                    <option value="GAMMA">Gamma (Lv 55 · Fabled)</option>
                    <option value="DELTA">Delta (Lv 60 · Eternal)</option>
                    <option value="EPSILON" selected>Epsilon (Lv 65 · Mythic)</option>
                    <option value="OMEGA">Omega (Lv 65 · Mythic / +16+)</option>
                </select>
            </label>
            <label>Supplements
                <select data-e="supp">
                    <option value="0">None (+0%)</option>
                    <option value="5">Lesser (+5%)</option>
                    <option value="10">Regular (+10%)</option>
                    <option value="15">Greater (+15%)</option>
                </select>
            </label>
            <label>Start +<input type="number" min="0" max="19" value="0" data-e="from"></label>
            <label>Target +<input type="number" min="1" max="20" value="15" data-e="to"></label>
            <label>Max Base +
                <select data-e="maxBase">
                    <option value="10">+10</option>
                    <option value="15" selected>+15</option>
                </select>
            </label>
            <label>Stone Price (Kinah, optional)<input type="number" min="0" step="100000" value="0" placeholder="e.g. 5000000" data-e="price"></label>
        </div>

        <div class="calc-summary" data-e-summary></div>

        <div class="hub-result-heading"><h2>Step-by-step enchant odds</h2><span>Includes 80% pre-supplement cap, 95% post-supplement cap, +2/+3 crits &amp; +10 resets</span></div>
        <div class="hub-table-wrap"><table class="hub-table"><thead><tr><th>Step</th><th>Base Chance</th><th>With Supplement</th><th>On Failure</th><th>Expected Stones From Step</th></tr></thead><tbody data-e-table></tbody></table></div>

        <div class="hub-result-heading"><h2>Stone tier comparison</h2><span>Same item &amp; rates across all stone tiers</span></div>
        <div class="hub-table-wrap"><table class="hub-table"><thead><tr><th>Stone Tier</th><th>+0 → +1</th><th>+5 → +6</th><th>+10 → +11</th><th>Expected Stones (Start → Target)</th></tr></thead><tbody data-e-compare></tbody></table></div>
    </section>

    {{-- MANASTONE TAB --}}
    <section class="calc-panel" data-calc-panel="manastone" hidden>
        <div class="hub-filters calc-inputs">
            <label>Item Level<input type="number" min="1" max="65" value="65" data-m="itemLevel"></label>
            <label>Manastone Level<input type="number" min="10" max="70" value="60" data-m="stoneLevel"></label>
            <label>Manastone Grade
                <select data-m="rare">
                    <option value="0">Normal / White (×1.0)</option>
                    <option value="1" selected>Rare / Composite / Ancient (×0.8)</option>
                </select>
            </label>
            <label>Sockets to Fill
                <select data-m="sockets">
                    <option value="1">1 socket</option>
                    <option value="2">2 sockets</option>
                    <option value="3">3 sockets</option>
                    <option value="4">4 sockets</option>
                    <option value="5">5 sockets</option>
                    <option value="6" selected>6 sockets</option>
                </select>
            </label>
            <label>Supplements
                <select data-m="supp">
                    <option value="0">None (+0%)</option>
                    <option value="5">Lesser (+5%)</option>
                    <option value="10">Regular (+10%)</option>
                    <option value="15">Greater (+15%)</option>
                </select>
            </label>
            <label>Stone Price (Kinah, optional)<input type="number" min="0" step="100000" value="0" placeholder="e.g. 2000000" data-m="price"></label>
        </div>

        <div class="calc-summary" data-m-summary></div>
        <div class="hub-result-heading"><h2>Per-slot socketing breakdown</h2><span>Failed sockets consume the manastone without wiping already socketed stones in 4.8</span></div>
        <div class="hub-table-wrap"><table class="hub-table"><thead><tr><th>Socket Slot</th><th>Difficulty Divisor</th><th>Level Bonus</th><th>Final Success %</th><th>Expected Stones for Slot</th></tr></thead><tbody data-m-table></tbody></table></div>
    </section>

    {{-- TEMPERING TAB --}}
    <section class="calc-panel" data-calc-panel="tempering" hidden>
        <div class="hub-filters calc-inputs">
            <label>Item Type
                <select data-t="kind">
                    <option value="accessory">Accessory / Bracelet (resets to +0 on fail)</option>
                    <option value="plume">Plume (destroyed on fail — 100% − 10%/lvl, min 25%)</option>
                </select>
            </label>
            <label>Target Tempering +<input type="number" min="1" max="10" value="5" data-t="target"></label>
            <label>Tempering Solution Price (optional)<input type="number" min="0" step="1000000" value="0" placeholder="e.g. 30000000" data-t="solPrice"></label>
            <label>Base Plume Price (optional)<input type="number" min="0" step="1000000" value="0" placeholder="e.g. 50000000" data-t="itemPrice"></label>
        </div>

        <div class="calc-summary" data-t-summary></div>
        <div class="hub-result-heading"><h2>Per-level tempering table</h2><span>+0 → +1 is always 100% safe on both accessories and plumes</span></div>
        <div class="hub-table-wrap"><table class="hub-table"><thead><tr><th>Step</th><th>Step Chance</th><th>Cumulative Chance (+0 → Step)</th><th>Expected Solutions</th><th>On Failure</th></tr></thead><tbody data-t-table></tbody></table></div>
    </section>
</main>
@endsection
