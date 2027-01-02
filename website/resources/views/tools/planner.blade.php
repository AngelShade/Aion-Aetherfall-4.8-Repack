@extends('layouts.app')
@section('title', 'Companion Party Synergy & Command Builder | Aetherfall Repack')
@section('meta_description', 'Analyze real Aion 4.8 party buff, cleanse, dispel, MP sustain, and dungeon readiness, then generate copy-pasteable .bot commands for your companions.')
@include('tools.assets')
@section('content')
<main class="container player-hub codex" data-party-planner>
    <section class="page-intro"><div class="eyebrow">Real Aion 4.8 synergy &amp; commands</div><h1>Party synergy &amp; .bot builder.</h1><p>Pick your 6-person lineup to check real Aion 4.8 mechanics (cleanse, enemy buff strip, Word of Wind, MP sustain, CC, endgame dungeon readiness) and generate ready-to-paste <code>.bot</code> setup commands for in-game chat.</p></section>
    @include('tools.navigation')
    <noscript><div class="hub-empty"><h2>Enable JavaScript to use the builder</h2><p>The command reference and instance atlas work without it.</p></div></noscript>
    <section class="codex-planner" data-planner-controls hidden>
        <div class="codex-planner-bar">
            <label for="party-preset">Starting lineup
                <select id="party-preset" data-party-preset>
                    <option value="balanced">Balanced 6-man (Temp / Cleric / Chanter / Glad / Sorc / SM)</option>
                    <option value="physical">Physical Burst (Temp / Cleric / Chanter / Glad / Sin / Ranger)</option>
                    <option value="magic">Magic &amp; Control (Temp / Cleric / SW / Sorc / SM / Gunner)</option>
                    <option value="small">Duo / Trio (Temp / Cleric / Chanter)</option>
                    <option value="empty">Solo (Only your Daeva)</option>
                </select>
            </label>
            <label for="party-formation">Formation
                <select id="party-formation" data-party-formation>
                    <option value="circle">Circle (default)</option>
                    <option value="box">Box</option>
                    <option value="line">Line</option>
                    <option value="spread">Spread (AoE bosses)</option>
                </select>
            </label>
            <button class="btn btn-outline" type="button" data-party-apply>APPLY LINEUP</button>
        </div>

        <form data-party-form><div class="codex-party-grid">
        @for($slot=0;$slot<6;$slot++)
            <fieldset data-party-slot="{{ $slot }}">
                <legend>{{ $slot===0?'01 / Your Daeva':sprintf('%02d / Companion',$slot+1) }}</legend>
                <label>Class<select data-party-class @if($slot===0) required @endif>@if($slot!==0)<option value="">Empty slot</option>@endif @foreach($classes as $entry)<option value="{{ $entry['key'] }}" data-default-role="{{ $entry['role'] }}">{{ $entry['name'] }}</option>@endforeach</select></label>
                @if($slot!==0)
                <label>Companion name (for .bot commands)<input type="text" maxlength="20" placeholder="e.g. Companion{{ $slot }}" data-party-name></label>
                @endif
                <label>Played by<select data-party-kind @if($slot===0) disabled @endif><option value="player">{{ $slot===0?'You':'Friend / player' }}</option>@if($slot!==0)<option value="alt">Owned alt (.bot add)</option><option value="temporary">Temporary bot (.bot generate)</option>@endif</select></label>
                <label>Combat role<select data-party-role>@foreach(['tank'=>'Tank','healer'=>'Healer','support'=>'Support','melee'=>'Melee damage','ranged'=>'Ranged damage'] as $key=>$label)<option value="{{ $key }}">{{ $label }}</option>@endforeach</select></label>
            </fieldset>
        @endfor
        </div></form>

        <section class="codex-party-summary" aria-labelledby="party-summary-title">
            <h2 id="party-summary-title">Aion 4.8 Synergy &amp; Dungeon Readiness</h2>
            <div class="codex-party-counts" data-party-counts></div>
            <div class="synergy-grid" data-party-synergy></div>
            <div class="dungeon-readiness" data-party-dungeons></div>
            <p data-party-advice></p>
        </section>

        <section class="codex-cmd-export" aria-labelledby="cmd-export-title">
            <div class="hub-result-heading"><h2 id="cmd-export-title">Ready-to-paste in-game .bot commands</h2><button class="btn" type="button" data-party-copy-cmds>COPY .BOT COMMANDS</button></div>
            <pre class="codex-cmd-block" data-party-cmd-output></pre>
        </section>

        <div class="codex-party-actions">
            <button class="btn btn-outline" type="button" data-party-save>SAVE IN BROWSER</button>
            <button class="btn btn-outline" type="button" data-party-share>CREATE SHARE LINK</button>
            <button class="btn btn-outline" type="button" data-party-copy>COPY ROSTER TEXT</button>
        </div>
        <label class="codex-share" data-party-share-output hidden>Share this plan<input type="text" readonly data-party-link><span class="hub-note">Copy this link to open the same class, role and member choices on another device.</span></label>
        <p class="codex-message" data-party-status role="status" aria-live="polite"></p>
    </section>
</main>
@endsection
