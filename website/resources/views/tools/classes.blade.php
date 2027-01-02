@extends('layouts.app')
@section('title', 'Class Explorer | Aetherfall Repack')
@section('meta_description', 'Explore and compare the eleven Aion 4.8 advanced classes for your Daeva and companion party.')
@include('tools.assets')
@section('content')
<main class="container player-hub codex">
    <section class="page-intro"><div class="eyebrow">Find your calling</div><h1>Eleven paths through Atreia.</h1><p>Explore the advanced classes available after your starting class. The focus tags describe playstyles; your build, skills and equipment shape how you play.</p></section>
    @include('tools.navigation')
    <form class="hub-filters" data-classes-form method="GET" action="{{ route('tools.classes') }}"><label>Search classes<input type="search" name="q" value="{{ $q }}" maxlength="80" placeholder="Class, starting class or playstyle"></label><label>Focus<select name="focus"><option value="">All playstyles</option>@foreach($focuses as $key=>$label)<option value="{{ $key }}" @selected($focus===$key)>{{ $label }}</option>@endforeach</select></label><button class="btn" type="submit">FIND YOUR CLASS</button><a class="hub-text-link" data-classes-reset href="{{ route('tools.classes') }}">Reset</a></form>
    <section class="codex-comparison" data-compare-panel data-planner-base="{{ route('tools.planner') }}" aria-labelledby="comparison-title" @if($comparison->isEmpty()) hidden @endif><div class="hub-result-heading"><h2 id="comparison-title">Your class comparison</h2><span data-compare-count>{{ $comparison->count() }} selected · up to three</span></div><div class="codex-comparison-grid" data-compare-grid>@foreach($comparison as $entry)<article><h3>{{ $entry['name'] }}</h3><p class="eyebrow">{{ $entry['family'] }} → {{ $entry['name'] }}</p><p><strong>Focus:</strong> {{ $entry['strength'] }}</p><p>{{ $entry['tip'] }}</p><a class="hub-text-link" href="{{ route('tools.planner', ['class'=>$entry['key']]) }}">Plan a party with this class →</a></article>@endforeach</div></section>
    <form method="GET" data-compare-form action="{{ route('tools.classes') }}">
        <input type="hidden" name="q" value="{{ $q }}"><input type="hidden" name="focus" value="{{ $focus }}">
        <div class="hub-result-heading"><h2>Choose your Daeva</h2><span data-classes-count>{{ $classes->count() }} classes · select up to three to compare</span></div>
        <div class="codex-class-grid" data-classes-grid>
        @forelse($classes as $entry)
            <article class="codex-class" id="class-{{ $entry['key'] }}" data-class-key="{{ $entry['key'] }}" data-tags="{{ implode(',', $entry['tags']) }}" data-search="{{ mb_strtolower($entry['name'].' '.$entry['family'].' '.$entry['summary']) }}"><header><img src="{{ asset('images/icon/'.$entry['icon'].'.png') }}" alt="" width="48" height="48"><div><span class="eyebrow">{{ $entry['family'] }}</span><h2>{{ $entry['name'] }}</h2></div></header><p class="codex-subtitle">{{ $entry['subtitle'] }}</p><p>{{ $entry['summary'] }}</p><div class="codex-tags">@foreach($entry['tags'] as $tag)<span>{{ $focuses[$tag] }}</span>@endforeach</div><label class="codex-compare-choice"><input type="checkbox" name="compare[]" value="{{ $entry['key'] }}" @checked(in_array($entry['key'],$chosen,true))> Compare {{ $entry['name'] }}</label></article>
        @empty<div class="hub-empty"><h2>No matching class</h2><p>Try another search or remove the focus filter.</p></div>@endforelse
        <div class="hub-empty" data-classes-empty hidden><h2>No matching class</h2><p>Try another search or remove the focus filter.</p></div>
        </div>
        @if($classes->isNotEmpty())<button type="submit" class="btn codex-compare-submit">COMPARE SELECTED CLASSES →</button>@endif
    </form>
    <script type="application/json" id="codex-classes-data">@json($classes->values())</script>
</main>
@endsection
