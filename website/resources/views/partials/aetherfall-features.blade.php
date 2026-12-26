@if ($aionFeatures['news'] ?? false)
@php
    $realmFeatures = [
        [
            'kind' => 'art',
            'file' => 'discord/siege-weapons-divine-fortress.jpg',
            'title' => 'Companions & 48v48 sieges.',
            'tab' => 'Parties & sieges',
            'body' => 'Recruit offline alts or Ticket Recruits, bind 18 Companion Commands in Options → Key Mapping or order them in party chat (focus heal, healer dps, save mana, flee), and fight alongside autonomous 48v48 fortress, outpost and Panesterra forces.',
            'guide' => 'party-companions',
            'label' => 'Together, on your terms',
            'tags' => ['250 ms reactions', 'After Pass rolls', 'Siege weapons'],
        ],
        [
            'kind' => 'art',
            'file' => 'discord/living-town-market.jpg',
            'title' => 'Road Wardens & world events.',
            'tab' => 'Events & Atreia',
            'body' => 'Six dynamic event chains across twelve Warden maps escalate into timed World Boss battles with Event Assistant tracking, personal World Event Chests, persistent world bots and town-square Road Merchants.',
            'guide' => 'aetherfall-0-98-16',
            'label' => 'A world worth getting lost in',
            'tags' => ['12 Warden maps', '11,448 chat lines', '30% merchants'],
        ],
        [
            'kind' => 'art',
            'file' => 'discord/atreia-citadel.jpg',
            'title' => 'Market, Wardrobe & 5.x looks.',
            'tab' => 'Market & style',
            'body' => 'Trade freely on the unrestricted Central Market with live tooltip prices, unlock 114 Aion 5.x hairstyles and Wardrobe dyes, tune the expanded Chest slider with bust physics, and climb the 90-slot Solorius Starlight Pass.',
            'guide' => 'aetherfall-0-98-21',
            'label' => 'Familiar world. More possibilities.',
            'tags' => ['114 5.x hairs', '90 Pass slots', 'Live tooltip prices'],
        ],
        [
            'kind' => 'art',
            'file' => 'discord/world-boss-andre.jpg',
            'title' => 'Aion 2 UI, Hub & Wine fixes.',
            'tab' => 'UI & Hub',
            'body' => 'Switch anytime between Classic and the obsidian-gold Aion 2 UI look, tune 110 controls inside Aetherfall Hub’s searchable Mods Config and Server Ports tabs, uncap 60 FPS in High Quality and launch cleanly on Vulkan or Wine/Proton.',
            'guide' => 'aetherfall-in-game-features',
            'label' => 'Full control. Zero file editing.',
            'tags' => ['110 Hub controls', 'DX9 / Vulkan', 'EN / KO / ZH / JA'],
        ],
    ];
@endphp
<section class="section portal-features" data-feature-showcase aria-labelledby="af-discover-title">
    <div class="section-heading af-editorial-heading">
        <div class="eyebrow">Discover the repack <span aria-hidden="true">/ 01</span></div>
        <h2 id="af-discover-title">Atreia is better<br>with a party.</h2>
        <p>A complete Aion 4.8 NA repack updated through <strong>{{ $websiteSettings['repack_version'] ?: config('aetherfall_content.release.version') }}</strong>. Play solo, host friends and tailor every system to your world.</p>
    </div>
    <div class="af-feature-tabs af-feature-tabs-4" data-feature-tabs role="tablist" aria-label="Discover ways to play" hidden>
        @foreach ($realmFeatures as $feature)
            <button type="button" role="tab" id="af-tab-{{ $loop->iteration }}" aria-controls="af-panel-{{ $loop->iteration }}" aria-selected="{{ $loop->first ? 'true' : 'false' }}" tabindex="{{ $loop->first ? '0' : '-1' }}" data-feature-tab="{{ $loop->index }}">
                <span aria-hidden="true">0{{ $loop->iteration }}</span>{{ $feature['tab'] }}<span aria-hidden="true">↗</span>
            </button>
        @endforeach
    </div>
    <div class="portal-feature-grid" data-feature-panels>
        @foreach ($realmFeatures as $feature)
            <article class="portal-feature-card" id="af-panel-{{ $loop->iteration }}" data-feature-panel>
                <a href="{{ route('news.show', $feature['guide']) }}" aria-label="Read more: {{ $feature['tab'] }}">
                    @if ($feature['kind'] === 'shot')
                        @php($shot = collect(config('aetherfall_content.screenshots'))->firstWhere('file', $feature['file']))
                        @include('partials.game-shot', ['shot'=>$shot, 'src'=>asset('images/aetherfall/screenshots/'.$shot['file'])])
                    @else
                        <span class="game-shot af-art-frame">
                            <img src="{{ asset('images/aetherfall/'.$feature['file']) }}" alt="{{ $feature['title'] }}" loading="lazy" decoding="async" width="1672" height="941">
                        </span>
                    @endif
                </a>
                <div class="portal-feature-copy">
                    <span class="eyebrow">✦ {{ $feature['label'] }}</span>
                    <h3>{{ $feature['title'] }}</h3>
                    <p>{{ $feature['body'] }}</p>
                    <ul class="af-chip-row" aria-label="Key highlights">
                        @foreach ($feature['tags'] as $tag)<li>{{ $tag }}</li>@endforeach
                    </ul>
                    <a href="{{ route('news.show', $feature['guide']) }}">EXPLORE THE GUIDE <span aria-hidden="true">↗</span></a>
                </div>
            </article>
        @endforeach
    </div>
    @if ($aionFeatures['info'] ?? false)
        <p class="portal-gallery-link"><span>Captured in the Aetherfall client &amp; release showcases</span><a href="{{ route('gallery') }}">Step into the gallery <span aria-hidden="true">↗</span></a></p>
    @endif
</section>
@endif
