@extends('layouts.app')
@section('title', 'Gallery & Showcase | Aetherfall')
@section('meta_description', 'Recent Discord clips, in-game screenshots and release showcase artwork from Aetherfall.')
@section('content')
<main class="container portal-gallery">
    <section class="page-intro">
        <div class="eyebrow">✦ Inside Aetherfall</div>
        <h1>Around Atreia</h1>
        <p>Recent Discord captures, video clips, client screenshots and release showcase artwork. Click any image to inspect it full-size.</p>
    </section>

    @php($discordMedia = config('aetherfall_content.discord_media', []))
    @if (!empty($discordMedia))
    <section class="af-gallery-section" aria-labelledby="af-gallery-discord">
        <div class="af-gallery-head">
            <span class="eyebrow">Latest From Discord · Dec 2026</span>
            <h2 id="af-gallery-discord">Recent Clips &amp; Captures</h2>
        </div>
        <div class="portal-gallery-grid">
            @foreach ($discordMedia as $clip)
                <figure class="portal-gallery-card">
                    @if (($clip['type'] ?? 'image') === 'video')
                        <div class="af-video-frame">
                            <video controls preload="metadata" playsinline @if(!empty($clip['poster'])) poster="{{ asset('images/aetherfall/'.$clip['poster']) }}" @endif>
                                <source src="{{ asset('images/aetherfall/'.$clip['file']) }}" type="{{ $clip['mime'] ?? 'video/mp4' }}">
                            </video>
                            <span class="af-media-badge">VIDEO CLIP</span>
                        </div>
                    @else
                        <a href="{{ asset('images/aetherfall/'.$clip['file']) }}" data-lightbox-img="{{ asset('images/aetherfall/'.$clip['file']) }}" data-lightbox-title="{{ $clip['title'] }}" data-lightbox-caption="{{ $clip['caption'] }}" target="_blank" rel="noopener noreferrer">
                            <span class="game-shot af-art-frame {{ ($clip['fit'] ?? '') === 'portrait' ? 'af-portrait-frame' : '' }}">
                                <img src="{{ asset('images/aetherfall/'.$clip['file']) }}" alt="{{ $clip['title'] }}" loading="lazy" decoding="async">
                            </span>
                        </a>
                    @endif
                    <figcaption><h2>{{ $clip['title'] }}</h2><p>{{ $clip['caption'] }}</p></figcaption>
                </figure>
            @endforeach
        </div>
    </section>
    @endif

    <section class="af-gallery-section" aria-labelledby="af-gallery-shots">
        <div class="af-gallery-head">
            <span class="eyebrow">Client Captures</span>
            <h2 id="af-gallery-shots">In-Game Screenshots</h2>
        </div>
        <div class="portal-gallery-grid">
            @foreach (config('aetherfall_content.screenshots', []) as $shot)
                <figure class="portal-gallery-card">
                    <a href="{{ asset('images/aetherfall/screenshots/'.$shot['file']) }}" data-lightbox-img="{{ asset('images/aetherfall/screenshots/'.$shot['file']) }}" data-lightbox-title="{{ $shot['title'] }}" data-lightbox-caption="{{ $shot['caption'] }}" target="_blank" rel="noopener noreferrer">
                        @include('partials.game-shot', ['shot'=>$shot, 'src'=>asset('images/aetherfall/screenshots/'.$shot['file'])])
                    </a>
                    <figcaption><h2>{{ $shot['title'] }}</h2><p>{{ $shot['caption'] }}</p></figcaption>
                </figure>
            @endforeach
        </div>
    </section>

    @php($artwork = config('aetherfall_content.feature_artwork', []))
    @if (!empty($artwork))
    <section class="af-gallery-section" aria-labelledby="af-gallery-art">
        <div class="af-gallery-head">
            <span class="eyebrow">Release Artwork</span>
            <h2 id="af-gallery-art">Feature Showcases</h2>
        </div>
        <div class="portal-gallery-grid">
            @foreach ($artwork as $item)
                <figure class="portal-gallery-card">
                    <a href="{{ asset('images/aetherfall/'.$item['file']) }}" data-lightbox-img="{{ asset('images/aetherfall/'.$item['file']) }}" data-lightbox-title="{{ $item['title'] }}" data-lightbox-caption="{{ $item['caption'] }}" target="_blank" rel="noopener noreferrer">
                        <span class="game-shot af-art-frame">
                            <img src="{{ asset('images/aetherfall/'.$item['file']) }}" alt="{{ $item['title'] }}" loading="lazy" decoding="async">
                        </span>
                    </a>
                    <figcaption><h2>{{ $item['title'] }}</h2><p>{{ $item['caption'] }}</p></figcaption>
                </figure>
            @endforeach
        </div>
    </section>
    @endif

    <dialog class="af-lightbox" id="afLightbox" aria-labelledby="afLightboxTitle">
        <div class="af-lightbox-inner">
            <button type="button" class="af-lightbox-close" data-lightbox-close aria-label="Close preview">✕</button>
            <img src="" alt="" data-lightbox-preview>
            <div class="af-lightbox-meta">
                <strong id="afLightboxTitle" data-lightbox-title-out></strong>
                <p data-lightbox-caption-out></p>
            </div>
        </div>
    </dialog>
</main>
@endsection
