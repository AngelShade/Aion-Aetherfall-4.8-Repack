@extends('layouts.app')
@section('title', 'Repack Tools & Codex | Aetherfall')
@section('meta_description', 'Real Aion 4.8 Aetherfall tools: adjustable Enchant & Manastone calculator, complete in-game command reference, Instance Atlas, Companion Party Synergy builder, and Class Explorer.')
@include('tools.assets')
@section('content')
@php($ver = $websiteSettings['repack_version'] ?: config('aetherfall_content.release.version'))
<main class="container player-hub codex">
    <section class="page-intro codex-intro"><div class="eyebrow">The Daeva’s field kit</div><h1>Tools built on real repack data.</h1><p>Interactive utilities for Aetherfall {{ $ver }}. Adjust your server’s enhancement rates, copy every in-game dot and slash command, filter all 112 instances, or check real 4.8 party buff &amp; dungeon coverage.</p></section>
    @include('tools.navigation')
    <section class="codex-tool-grid" aria-label="Adventure tools">
        @foreach ([
            ['tools.calculator','01 / Enhancement math','Enchant, Manastone & Tempering Calculator','Adjust your own Hub rates (1%–100%) and calculate exact step odds, expected stones, +2/+3 crits, manastone slots, and plume survival.','Open calculator','gladiator'],
            ['tools.commands','02 / Complete reference','All In-Game Commands & Shortcuts','Search and 1-click copy every verified .bot, player utility, appearance, world-bot, and /slash window command in Aetherfall.','Browse all commands','chanter'],
            ['tools.atlas','03 / 112 dungeons','Instance Atlas','Filter all 112 Aion 4.8 instances live by name, map ID, faction, level, and solo/party/alliance group limit.','Explore the atlas','ranger'],
            ['tools.planner','04 / Synergy & commands','Companion Party Synergy Builder','Check real Aion 4.8 party coverage (cleanse, buff strip, Word of Wind, MP sustain, CC, dungeon readiness) and export copy-pasteable .bot commands.','Build & export party','templar'],
            ['tools.classes','05 / Eleven paths','Class Explorer','Filter and compare all eleven Aion 4.8 advanced classes side-by-side to pick your main or companion lineup.','Compare classes','sorcerer']
        ] as [$route,$number,$title,$copy,$action,$icon])
        <article class="codex-tool"><div class="codex-tool-top"><span class="eyebrow">{{ $number }}</span><img src="{{ asset('images/icon/'.$icon.'.png') }}" alt="" width="48" height="48"></div><h2>{{ $title }}</h2><p>{{ $copy }}</p><a class="hub-text-link" href="{{ route($route) }}">{{ $action }} <span aria-hidden="true">↗</span></a></article>
        @endforeach
    </section>
</main>
@endsection
