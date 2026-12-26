@extends('layouts.app')

@section('title', 'Download Center | Aetherfall')
@section('meta_description', 'Download the Aetherfall 0.98.14 full repack from Google Drive and update to the latest release.')

@section('content')
<main class="container download-center">
    <section class="page-intro download-intro">
        <div class="eyebrow">Prepare for Atreia</div>
        <h1>Download Center</h1>
        <p>Start with the <strong>Aetherfall 0.98.14 Full Repack</strong> from Google Drive, extract it with 7-Zip, then open <strong>Aetherfall Hub.exe</strong> (or <strong>Setup.exe</strong>) and click <strong>Update Repack</strong> to reach <strong>{{ $websiteSettings['repack_version'] ?: config('aetherfall_content.release.version') }}</strong>.</p>
        <div class="download-flow" aria-label="Quick installation steps">
            <span><b>01</b> Download 0.98.14 (Google Drive)</span>
            <span><b>02</b> Extract with 7-Zip</span>
            <span><b>03</b> Update Repack → {{ $websiteSettings['repack_version'] ?: config('aetherfall_content.release.version') }}</span>
            <span><b>04</b> Start servers &amp; PLAY</span>
        </div>
        @if ($aionFeatures['start'] ?? false)<a class="btn btn-outline" href="{{ route('start') }}">FIRST TIME? OPEN THE PLAY CHECKLIST →</a>@endif
    </section>

    <section class="download-list" aria-label="Available downloads">
        @forelse ($downloadItems as $item)
            <article class="download-card {{ $item->slug === 'aetherfall-full-repack' ? 'download-card-primary' : '' }}">
                <div class="download-card-top">
                    <span class="download-kind">{{ $item->slug === 'aetherfall-full-repack' ? 'Recommended · New Installs' : match ($item->type) { 'manual_patch' => 'Update · Existing Installs', 'installer' => 'Installer', default => 'Game Client' } }}</span>
                    @if ($item->version)
                        <span class="download-version">Version {{ $item->version }}</span>
                    @endif
                </div>
                <h2>{{ $item->title }}</h2>
                @if ($item->description)
                    <p class="download-description">{{ $item->description }}</p>
                @endif

                <div class="download-meta">
                    @if (!is_null($item->file_size_bytes))
                        <span>File size: {{ $item->file_size_bytes >= 1073741824
                            ? number_format($item->file_size_bytes / 1073741824, 2) . ' GB'
                            : ($item->file_size_bytes >= 1048576
                                ? number_format($item->file_size_bytes / 1048576, 2) . ' MB'
                                : number_format($item->file_size_bytes / 1024, 0) . ' KB') }}</span>
                    @endif
                    @if ($item->sha256)
                        <details class="checksum">
                            <summary>Verify SHA-256</summary>
                            <code>{{ $item->sha256 }}</code>
                            <button type="button" class="af-mini-copy" data-copy-sha="{{ $item->sha256 }}" hidden>Copy checksum</button>
                        </details>
                    @endif
                </div>

                @if ($item->release_notes)
                    <details class="release-notes">
                        <summary>Release notes</summary>
                        <p>{{ $item->release_notes }}</p>
                    </details>
                @endif

                @if ($item->download_url)
                    <a class="btn download-button" href="{{ $item->download_url }}" target="_blank" rel="noopener noreferrer">
                        DOWNLOAD FILE <span aria-hidden="true">↗</span>
                    </a>
                @else
                    <button class="btn download-button is-disabled" type="button" disabled aria-disabled="true">
                        DOWNLOAD LINK PENDING
                    </button>
                    <p class="download-pending">The official file URL has not been configured yet.</p>
                @endif
            </article>
        @empty
            <article class="download-card download-empty">
                <div class="download-emblem" aria-hidden="true">AION</div>
                <div class="eyebrow">Client preparation</div>
                <h2>Official Client Coming Soon</h2>
                <p>The client download source has not been confirmed yet. No third-party or placeholder download links are shown.</p>
                @if ($aionFeatures['news'] ?? false)<a href="{{ route('news.index') }}" class="btn btn-outline">CHECK LATEST NEWS <span aria-hidden="true">→</span></a>@endif
            </article>
        @endforelse
    </section>

    <section class="download-notice download-drive-notice" id="google-drive-limit" aria-labelledby="gdrive-limit-title">
        <div class="notice-mark" aria-hidden="true">!</div>
        <div class="notice-body">
            <h2 id="gdrive-limit-title">Google Drive download limit? How to download properly</h2>
            <p class="drive-error-quote">“Sorry, you can't view or download this file at this time. Too many users have viewed or downloaded this file recently. Please try accessing the file again later.”</p>
            <p>That message only means Google Drive hit its shared 24-hour download limit for the file. Use one of these options to download <code>Aetherfall-0.98.14.7z</code> properly:</p>
            <ol class="drive-steps">
                <li><strong>Add a shortcut &amp; download as a folder (try first — no extra Drive space needed):</strong> Sign in to Google Drive, open the 0.98.14 link, and click <strong>Add shortcut to Drive</strong> (or right-click → <em>Organize → Add shortcut</em>). Go to <a href="https://drive.google.com" target="_blank" rel="noopener noreferrer">drive.google.com</a>, create a <strong>new empty folder</strong>, and move the shortcut into it. Right-click the <strong>folder</strong> (not the file itself) and choose <strong>Download</strong>. <em>(Very large single files can occasionally fail browser zipping; if so, use option 2 or 3.)</em></li>
                <li><strong>Make a copy (most reliable if you have ~40 GB free):</strong> Sign in to a Google account with at least <strong>~40 GB free Drive storage</strong> (free accounts only include 15 GB), right-click <code>Aetherfall-0.98.14.7z</code>, choose <strong>Make a copy</strong>, then download <em>Copy of Aetherfall-0.98.14.7z</em> from your own <strong>My Drive</strong>. Your private copy has its own fresh quota.</li>
                <li><strong>Wait up to 24 hours (or use <code>rclone</code>):</strong> Google resets the shared limit within 24 hours. If your browser drops or times out on the 37.62 GB file, downloading through <code>rclone</code> with your linked Google Drive account avoids browser limits.</li>
            </ol>
        </div>
    </section>

    <section class="download-notice">
        <div class="notice-mark" aria-hidden="true">→</div>
        <div>
            <h2>Install and play</h2>
            <p>Extract <code>Aetherfall-0.98.14.7z</code> with 7-Zip, then open <strong>Aetherfall Hub.exe</strong> (or <strong>Aetherfall Setup.exe</strong>) and click <strong>Update Repack</strong> to reach <strong>{{ $websiteSettings['repack_version'] ?: config('aetherfall_content.release.version') }}</strong>. Start the database and servers in Server Control and wait for GameServer to finish loading before pressing PLAY. Use 64-bit Windows and leave room for both the 37.62 GB archive and the extracted game. Legacy <code>0.86</code> download links have been retired.</p>
            <p><a href="{{ route('news.show', 'getting-started') }}">Full installation and update guide →</a>@if (filled($websiteSettings['discord_url'])) &nbsp;·&nbsp; <a href="{{ $websiteSettings['discord_url'] }}" target="_blank" rel="noopener noreferrer">Need help? Join Discord ↗</a>@endif</p>
        </div>
    </section>
</main>
@endsection

@push('head')
<style>
.download-center { padding-bottom: 72px; }
.download-intro { padding-top: 58px; padding-bottom: 34px; }
.download-intro p { max-width: 680px; }
.download-list { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:18px; padding:0 0 30px; }
.download-flow { display:grid; grid-template-columns:repeat(4,minmax(0,1fr)); gap:10px; margin:22px 0 24px; max-width:980px; }
.download-flow span { display:flex; align-items:center; gap:10px; padding:11px 14px; border:1px solid #294050; background:#0d1b29; color:#d4e2eb; font-size:11px; line-height:1.4; }
.download-flow b { flex:0 0 auto; color:#8fe3ec; font:600 11px 'Cinzel',serif; letter-spacing:1px; }
.download-card { min-width:0; display:flex; flex-direction:column; padding:clamp(22px,3vw,32px); background:linear-gradient(145deg,#171c26 0%,#101319 76%); border:1px solid rgba(200,170,112,.22); box-shadow:0 18px 50px rgba(0,0,0,.12); }
.download-card-primary { border-color:rgba(214,184,120,.58); border-top:3px solid #d6b878; background:radial-gradient(ellipse at 100% 0%,rgba(214,184,120,.12),transparent 52%),linear-gradient(145deg,#152436 0%,#0c1521 82%); }
.download-card .download-button { align-self:flex-start; margin-top:auto; }
.download-card h2 { margin:15px 0 10px; font-size:clamp(21px,3vw,28px); overflow-wrap:anywhere; }
.download-kind { display:inline-flex; padding:6px 9px; border:1px solid rgba(200,170,112,.4); color:var(--gold); font-size:9px; font-weight:700; letter-spacing:1.5px; text-transform:uppercase; }
.download-version { color:var(--muted); font-size:10px; letter-spacing:.7px; }
.download-card-top { display:flex; flex-wrap:wrap; align-items:center; justify-content:space-between; gap:10px; }
.download-description, .download-empty > p { color:#b2b7c2; font-size:13px; line-height:1.8; white-space:pre-line; }
.download-meta { display:flex; flex-wrap:wrap; align-items:center; gap:14px; margin:18px 0; color:var(--muted); font-size:11px; }
.checksum summary, .release-notes summary { color:var(--gold); cursor:pointer; font-size:11px; }
.checksum code { display:block; margin-top:8px; color:#c8cbd2; font-size:10px; overflow-wrap:anywhere; }
.release-notes { margin:16px 0 20px; padding-top:14px; border-top:1px solid var(--line); }
.release-notes p { color:var(--muted); font-size:12px; line-height:1.8; white-space:pre-line; }
.download-button { margin-top:8px; gap:12px; }
.download-button.is-disabled { cursor:not-allowed; opacity:.58; background:transparent; color:var(--muted); border-color:rgba(255,255,255,.16); transform:none; }
.download-pending { margin:10px 0 0; color:#8c929e; font-size:10px; }
.download-empty { grid-column:1/-1; padding:clamp(30px,6vw,58px); text-align:center; background:radial-gradient(ellipse at 50% 0%,rgba(200,170,112,.10),transparent 55%),linear-gradient(145deg,#171c26,#101319); }
.download-empty .eyebrow { margin-top:12px; }
.download-empty h2 { font-size:clamp(26px,4vw,38px); }
.download-empty > p { max-width:620px; margin:0 auto 22px; }
.download-emblem { display:grid; place-items:center; width:66px; height:66px; margin:0 auto 18px; border:1px solid rgba(200,170,112,.55); color:var(--gold); font-family:'Cinzel',serif; letter-spacing:2px; transform:rotate(45deg); }
.download-notice { display:flex; align-items:flex-start; gap:16px; padding:22px 24px; border:1px solid var(--line); background:rgba(255,255,255,.025); }
.download-notice + .download-notice { margin-top:16px; }
.download-drive-notice { border-color:rgba(200,170,112,.45); background:linear-gradient(145deg,rgba(200,170,112,.09),rgba(16,19,25,.92)); }
.notice-body { min-width:0; }
.drive-error-quote { margin:0 0 10px !important; padding:10px 14px; border-left:2px solid #dc6969; background:rgba(220,105,105,.09); color:#f2c9c9 !important; font-size:12px; }
.drive-steps { margin:10px 0 0; padding-left:20px; color:#c8cbd2; font-size:12px; line-height:1.8; }
.drive-steps li + li { margin-top:8px; }
.drive-steps strong { color:#f0e4c8; }
.drive-steps a { color:var(--gold); text-decoration:underline; }
.download-notice code { color:#f0e4c8; font-size:11px; overflow-wrap:anywhere; }
.notice-mark { display:grid; flex:0 0 28px; place-items:center; width:28px; height:28px; border:1px solid rgba(200,170,112,.55); color:var(--gold); font-family:'Cinzel',serif; }
.download-notice h2 { margin:0 0 8px; font-size:17px; }
.download-notice p { margin:0; color:var(--muted); font-size:12px; line-height:1.8; }
@media(max-width:720px) { .download-list { grid-template-columns:1fr; } .download-flow { grid-template-columns:repeat(2,minmax(0,1fr)); } .download-notice { padding:18px; } }
@media(max-width:460px) { .download-flow { grid-template-columns:1fr; } }
</style>
@endpush
