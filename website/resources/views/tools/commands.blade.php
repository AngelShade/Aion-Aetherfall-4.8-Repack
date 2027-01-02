@extends('layouts.app')
@section('title', 'All In-Game Commands & Shortcuts | Aetherfall Repack')
@section('meta_description', 'Complete searchable reference of all Aetherfall 4.8 player commands, .bot companion orders, world-bot controls, appearance toggles, and /slash UI shortcuts.')
@include('tools.assets')
@section('content')
<main class="container player-hub codex">
    <section class="page-intro"><div class="eyebrow">Complete in-game reference</div><h1>All commands &amp; shortcuts.</h1><p>Every verified dot-command (<code>.bot</code>, player utility, world bots, appearance) and client slash shortcut (<code>/afui</code>, <code>/moveui</code>, <code>/wardrobe</code>, <code>/codex</code>) in Aetherfall 4.8. Click any button to copy it directly for game chat.</p></section>
    @include('tools.navigation')
    <form class="hub-filters" data-commands-form method="GET" action="{{ route('tools.commands') }}"><label>Search commands<input type="search" name="q" value="{{ $q }}" maxlength="80" placeholder="Search .bot, .mane, /afui, loot, weapon, world…"></label><label>Category<select name="category"><option value="">All categories ({{ $commands->count() }})</option>@foreach($categories as $label)<option value="{{ $label }}" @selected($category===$label)>{{ $label }}</option>@endforeach</select></label><button class="btn" type="submit">FIND COMMANDS</button><a class="hub-text-link" data-commands-reset href="{{ route('tools.commands') }}">Reset</a></form>
    <div class="hub-result-heading"><h2>In-game command directory</h2><span data-commands-count>{{ $commands->count() }} commands</span></div><p class="codex-message" data-copy-status role="status" aria-live="polite"></p>
    <section class="codex-command-list" data-commands-list aria-label="Commands">
    @forelse($commands as $entry)<article class="codex-command" data-category="{{ $entry['category'] }}" data-search="{{ mb_strtolower($entry['syntax'].' '.$entry['description'].' '.$entry['category']) }}"><div><span class="eyebrow">{{ $entry['category'] }}</span><code>{{ $entry['syntax'] }}</code><p>{{ $entry['description'] }}</p></div><button type="button" class="btn btn-outline" data-copy-text="{{ $entry['syntax'] }}" hidden>Copy command</button></article>
    @empty<div class="hub-empty"><h2>No matching command</h2><p>Try a shorter search or another category.</p></div>@endforelse
    <div class="hub-empty" data-commands-empty hidden><h2>No matching command</h2><p>Try a shorter search or another category.</p></div>
    </section>
    <p class="hub-note">Replace angle-bracket placeholders like <code>&lt;name&gt;</code> with your character or companion name. Every window shortcut (<code>/companions</code>, <code>/wardrobe</code>, <code>/codex</code>, <code>/privatewarehouse</code>, <code>/seasonpass</code>) also has a clickable button on your in-game HUD.</p>
</main>
@endsection
