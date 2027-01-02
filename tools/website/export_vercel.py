"""Export the real Aetherfall Laravel website as static HTML/assets for Vercel hosting."""
import argparse
import contextlib
import hashlib
import json
import os
import re
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import zipfile
from datetime import datetime, timezone
from html import unescape
from pathlib import Path
from urllib.parse import parse_qs, quote, unquote, urlparse

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_repack_catalog import build_catalog

def _default_workspace() -> Path | None:
    env_root = os.environ.get('AION_DEV_ROOT')
    if env_root:
        return Path(env_root)
    local_cfg = REPO_DEFAULT / 'tools' / 'dev-workspace.local.json'
    if local_cfg.is_file():
        data = json.loads(local_cfg.read_text(encoding='utf-8-sig'))
        dev_root = data.get('devRoot') if isinstance(data, dict) else None
        if isinstance(dev_root, str) and dev_root.strip():
            return Path(dev_root.strip())
    return None


REPO_DEFAULT = Path(__file__).resolve().parents[2]
WORKSPACE_DEFAULT = _default_workspace()
SITE_DEFAULT = (WORKSPACE_DEFAULT / 'Aetherfall Website') if WORKSPACE_DEFAULT else None
OUTPUT_DEFAULT = (WORKSPACE_DEFAULT / 'Aetherfall Website Vercel') if WORKSPACE_DEFAULT else None
DEFAULT_SITE_URL = 'https://aetherfall-website.vercel.app'
STATIC_DISABLED_FEATURES = (
    'account.registration',
    'account.login',
    'account.characters',
    'account.password',
    'server.status',
    'rankings',
    'donation',
)
DAYS = ('MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT', 'SUN')

PHP_EXPORTER = r"""<?php
$spec = json_decode(file_get_contents($argv[1]), true, 512, JSON_THROW_ON_ERROR);
$root = $spec['wrapper_root'];
$appDir = $spec['app_dir'];
putenv('AETHERFALL_WEBSITE_ROOT=' . $root);
$_ENV['AETHERFALL_WEBSITE_ROOT'] = $_SERVER['AETHERFALL_WEBSITE_ROOT'] = $root;
putenv('PHP_INI_SCAN_DIR=');

$local = $root . '/local';
$state = $local . '/state';
foreach (['', '/app/private', '/app/public', '/framework/cache/data', '/framework/sessions', '/framework/views', '/logs'] as $directory) {
    if (!is_dir($state . $directory)) mkdir($state . $directory, 0700, true);
}

require_once $appDir . '/vendor/autoload.php';
$settings = \Dotenv\Dotenv::parse(file_get_contents($local . '/settings.env'));
$database = $local . '/website.sqlite';
$defaults = [
    'APP_NAME' => 'Aetherfall',
    'APP_ENV' => 'production',
    'APP_DEBUG' => 'false',
    'APP_TIMEZONE' => 'UTC',
    'DB_CONNECTION' => 'sqlite',
    'DB_DATABASE' => $database,
    'AION_BACKEND' => 'aetherfall',
    'SESSION_DRIVER' => 'array',
    'CACHE_STORE' => 'file',
    'QUEUE_CONNECTION' => 'sync',
    'FILESYSTEM_DISK' => 'local',
    'LARAVEL_STORAGE_PATH' => $state,
];
foreach (array_merge($defaults, $settings, [
    'DB_CONNECTION' => 'sqlite',
    'DB_DATABASE' => $database,
    'LARAVEL_STORAGE_PATH' => $state,
    'SESSION_DRIVER' => 'array',
    'AION_DB_USERNAME' => '',
    'AION_DB_PASSWORD' => '',
    'GEMINI_API_KEY' => '',
]) as $key => $value) {
    $_ENV[$key] = $_SERVER[$key] = (string) $value;
    putenv($key . '=' . $value);
}

$app = require $appDir . '/bootstrap/app.php';
$kernel = $app->make(Illuminate\Contracts\Http\Kernel::class);

$results = [];
foreach ($spec['requests'] as $req) {
    $uri = $req['uri'];
    $outFile = $spec['out_dir'] . '/' . $req['out'];
    $request = Illuminate\Http\Request::create($spec['site_url'] . $uri, 'GET');
    $response = $kernel->handle($request);
    $status = $response->getStatusCode();
    $body = $response->getContent();
    $kernel->terminate($request, $response);
    $dir = dirname($outFile);
    if (!is_dir($dir)) mkdir($dir, 0777, true);
    file_put_contents($outFile, $body);
    $results[] = [
        'uri' => $uri,
        'out' => $req['out'],
        'status' => $status,
        'bytes' => strlen($body),
        'content_type' => $response->headers->get('Content-Type', ''),
    ];
}
file_put_contents($spec['manifest'], json_encode($results, JSON_PRETTY_PRINT | JSON_UNESCAPED_SLASHES));
"""


def sha256_file(path: Path) -> str:
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def slugify(value: str) -> str:
    return re.sub(r'[^a-z0-9]+', '-', value.lower()).strip('-') or 'all'


def find_installed_app_dir(site: Path, temp_root: Path) -> Path:
    component = json.loads((site / 'component.json').read_text(encoding='utf-8-sig'))
    app_sha = component['app']['sha256']
    extracted = site / 'local' / f'app-{app_sha[:16]}'
    if (extracted / '.complete').is_file() and (extracted / 'vendor/autoload.php').is_file():
        return extracted
    app_zip = site / 'app.zip'
    if not app_zip.is_file():
        raise FileNotFoundError(f'No app.zip or extracted app found in {site}')
    target = temp_root / 'extracted-app'
    target.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(app_zip) as archive:
        archive.extractall(target)
    return target


def find_php_runtime(site: Path) -> Path:
    component = json.loads((site / 'component.json').read_text(encoding='utf-8-sig'))
    rt_sha = component['runtime']['sha256']
    runtime = site / 'local' / f'runtime-{rt_sha[:16]}'
    if (runtime / 'php.exe').is_file():
        return runtime
    raise FileNotFoundError(f'Bundled PHP runtime missing under {runtime}')


def make_dir_junction(link: Path, target: Path) -> None:
    if os.name == 'nt':
        res = subprocess.run(['cmd', '/c', 'mklink', '/J', str(link), str(target)], capture_output=True, text=True)
        if res.returncode != 0:
            raise RuntimeError(f'mklink /J failed: {res.stdout} {res.stderr}')
    else:
        os.symlink(target, link, target_is_directory=True)


def remove_dir_junction(link: Path) -> None:
    if link.exists() or link.is_symlink():
        if os.name == 'nt':
            # rmdir removes a junction link itself without recursing into its target.
            subprocess.run(['cmd', '/c', 'rmdir', str(link)], capture_output=True, text=True, check=True)
        else:
            link.unlink()


def prepare_app_copy(repo: Path, base_app: Path, dest_app: Path) -> list[Path]:
    """Copy prebuilt app (public/build) with a vendor junction, overlaying live website source."""
    shutil.copytree(base_app, dest_app, ignore=shutil.ignore_patterns('vendor', '*.sqlite*', '*.log', '.env', 'hot'))
    junctions: list[Path] = []
    vendor_src = base_app / 'vendor'
    if vendor_src.is_dir():
        # Copy vendor/composer and top-level files into a real vendor/ dir so Composer's
        # __DIR__-relative $baseDir resolves to dest_app (not base_app) and loads live website/app/.
        vendor_dst = dest_app / 'vendor'
        vendor_dst.mkdir(parents=True, exist_ok=True)
        for child in vendor_src.iterdir():
            target = vendor_dst / child.name
            if child.name == 'composer' and child.is_dir():
                shutil.copytree(child, target)
            elif child.is_dir():
                make_dir_junction(target, child)
                junctions.append(target)
            else:
                shutil.copy2(child, target)
    website_src = repo / 'website'
    for src in website_src.rglob('*'):
        if not src.is_file():
            continue
        rel = src.relative_to(website_src)
        if any(p in {'.git', 'vendor', 'node_modules', 'tests', 'storage'} for p in rel.parts):
            continue
        if rel.parts[:2] == ('public', 'build') or rel.name in {'.env', 'hot'} or rel.name.endswith('.sqlite'):
            continue
        dst = dest_app / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, dst)
    # Remove any cached bootstrap manifests that might hold stale paths.
    cache_dir = dest_app / 'bootstrap/cache'
    if cache_dir.is_dir():
        for file in cache_dir.glob('*.php'):
            file.unlink()
    shutil.copyfile(repo / 'game-server/config/schedule/siege_schedule.xml', dest_app / 'resources/content/siege-schedule.xml')
    build_catalog(repo, dest_app)
    return junctions


def run_php(runtime: Path, app_dir: Path, wrapper_root: Path, args: list[str]) -> subprocess.CompletedProcess:
    env = os.environ.copy()
    env['AETHERFALL_WEBSITE_ROOT'] = str(wrapper_root)
    env['PHP_INI_SCAN_DIR'] = ''
    cmd = [
        str(runtime / 'php.exe'),
        '-c', str(runtime / 'php.ini'),
        '-d', 'extension_dir=' + str(runtime / 'ext'),
        *args,
    ]
    res = subprocess.run(cmd, cwd=app_dir, env=env, capture_output=True, text=True)
    if res.returncode != 0:
        raise RuntimeError(f'PHP command failed ({res.returncode}): {args}\nSTDOUT:\n{res.stdout}\nSTDERR:\n{res.stderr}')
    return res


def prepare_wrapper_root(site: Path, wrapper_root: Path, site_url: str, app_key: str) -> Path:
    local = wrapper_root / 'local'
    state = local / 'state'
    (state / 'app/public').mkdir(parents=True, exist_ok=True)
    # Preserve any existing public CMS uploads into the temp state directory.
    src_media = site / 'local/state/app/public'
    if src_media.is_dir():
        shutil.copytree(src_media, state / 'app/public', dirs_exist_ok=True)
    # Copy SQLite read-only snapshot so the live CMS database is never touched or locked.
    src_db = site / 'local/website.sqlite'
    dst_db = local / 'website.sqlite'
    if src_db.is_file():
        with contextlib.closing(sqlite3.connect(src_db.as_uri() + '?mode=ro', uri=True)) as src, \
                contextlib.closing(sqlite3.connect(dst_db)) as dst:
            src.backup(dst)
    (wrapper_root / 'component.json').write_text((site / 'component.json').read_text(encoding='utf-8-sig'), encoding='utf-8')
    # Sanitized config only — zero DB passwords, zero API keys.
    settings = (
        f'APP_KEY={app_key}\n'
        f'APP_URL={site_url}\n'
        'APP_TIMEZONE=UTC\n'
        'AION_DB_HOST=127.0.0.1\n'
        'AION_DB_PORT=3306\n'
        'AION_DB_USERNAME=\n'
        'AION_DB_PASSWORD=\n'
        'AION_ACCOUNT_DATABASE=aion_ls\n'
        'AION_WORLD_DATABASE=aion_gs\n'
        'AION_STATUS_HOST=127.0.0.1\n'
        'AION_STATUS_PORT=7777\n'
        'GEMINI_API_KEY=\n'
    )
    (local / 'settings.env').write_text(settings, encoding='utf-8')
    return dst_db


def read_app_key(site: Path) -> str:
    env_file = site / 'local/settings.env'
    if env_file.is_file():
        match = re.search(r'^APP_KEY=(.+)$', env_file.read_text(encoding='utf-8-sig'), re.M)
        if match:
            return match.group(1).strip()
    import base64
    return 'base64:' + base64.b64encode(os.urandom(32)).decode('ascii')


def disable_dynamic_features(db_path: Path) -> None:
    with contextlib.closing(sqlite3.connect(db_path)) as con:
        placeholders = ','.join('?' for _ in STATIC_DISABLED_FEATURES)
        con.execute(f'UPDATE module_plugins SET is_enabled = 0 WHERE feature_key IN ({placeholders})', STATIC_DISABLED_FEATURES)
        con.commit()


def collect_requests(db_path: Path) -> tuple[list[dict], dict[str, str]]:
    with contextlib.closing(sqlite3.connect(db_path)) as con:
        news_rows = con.execute(
            "SELECT slug, category FROM news WHERE status = 'published' "
            "AND (published_at IS NULL OR published_at <= datetime('now')) ORDER BY published_at DESC, id DESC"
        ).fetchall()
        atlas_count = 0
    categories = sorted({cat for _, cat in news_rows if cat and cat != 'Guide'})
    non_guide_count = sum(1 for _, cat in news_rows if cat != 'Guide')
    guide_count = sum(1 for _, cat in news_rows if cat == 'Guide')
    cat_counts = {cat: sum(1 for _, c in news_rows if c == cat) for cat in categories}

    requests = [
        {'uri': '/', 'out': 'index.html'},
        {'uri': '/info', 'out': 'info/index.html'},
        {'uri': '/download', 'out': 'download/index.html'},
        {'uri': '/support', 'out': 'support/index.html'},
        {'uri': '/start', 'out': 'start/index.html'},
        {'uri': '/gallery', 'out': 'gallery/index.html'},
        {'uri': '/market', 'out': 'market/index.html'},
        {'uri': '/events', 'out': 'events/index.html'},
        {'uri': '/tools', 'out': 'tools/index.html'},
        {'uri': '/tools/calculator', 'out': 'tools/calculator/index.html'},
        {'uri': '/tools/classes', 'out': 'tools/classes/index.html'},
        {'uri': '/tools/party-planner', 'out': 'tools/party-planner/index.html'},
        {'uri': '/tools/commands', 'out': 'tools/commands/index.html'},
        {'uri': '/tools/instances', 'out': 'tools/instances/index.html'},
        {'uri': '/feed.xml', 'out': 'feed.xml'},
        {'uri': '/sitemap.xml', 'out': 'sitemap.xml'},
        {'uri': '/__static-404-missing-route__', 'out': '404.html'},
    ]
    for day in DAYS:
        requests.append({'uri': f'/events?day={day}', 'out': f'events/{day.lower()}/index.html'})

    cat_map = {}
    for page in range(1, max(1, (non_guide_count + 8) // 9) + 1):
        uri = '/news' if page == 1 else f'/news?page={page}'
        out = 'news/index.html' if page == 1 else f'news/page/{page}/index.html'
        requests.append({'uri': uri, 'out': out})
    for cat in categories:
        slug = slugify(cat)
        cat_map[cat] = slug
        for page in range(1, max(1, (cat_counts[cat] + 8) // 9) + 1):
            uri = f'/news?category={quote(cat)}' if page == 1 else f'/news?category={quote(cat)}&page={page}'
            out = f'news/category/{slug}/index.html' if page == 1 else f'news/category/{slug}/page/{page}/index.html'
            requests.append({'uri': uri, 'out': out})
    for page in range(1, max(1, (guide_count + 8) // 9) + 1):
        uri = '/guides' if page == 1 else f'/guides?page={page}'
        out = 'guides/index.html' if page == 1 else f'guides/page/{page}/index.html'
        requests.append({'uri': uri, 'out': out})
    for slug, _ in news_rows:
        requests.append({'uri': f'/news/{slug}', 'out': f'news/{slug}/index.html'})
    return requests, cat_map


def rewrite_static_links(text: str, site_url: str, cat_map: dict[str, str], is_html: bool) -> str:
    base = site_url.rstrip('/')
    if is_html:
        # Rewrite day/category/page query links to pre-rendered static paths.
        def replace_href(match):
            prefix, raw_url, suffix = match.group(1), unescape(match.group(2)), match.group(3)
            parsed = urlparse(raw_url)
            if parsed.scheme in ('http', 'https') and f'{parsed.scheme}://{parsed.netloc}'.rstrip('/') != base:
                return match.group(0)
            path = parsed.path or '/'
            if not parsed.query:
                return match.group(0)
            qs = parse_qs(parsed.query, keep_blank_values=False)
            frag = f'#{parsed.fragment}' if parsed.fragment else ''
            if path == '/events' and 'day' in qs:
                day = qs['day'][0].upper()
                if day in DAYS:
                    return f'{prefix}/events/{day.lower()}{frag}{suffix}'
            if path == '/news':
                cat = qs.get('category', [''])[0]
                page = qs.get('page', ['1'])[0]
                if cat and cat in cat_map:
                    cslug = cat_map[cat]
                    dest = f'/news/category/{cslug}' if page == '1' else f'/news/category/{cslug}/page/{page}'
                    return f'{prefix}{dest}{frag}{suffix}'
                if 'page' in qs and cat == '':
                    dest = '/news' if page == '1' else f'/news/page/{page}'
                    return f'{prefix}{dest}{frag}{suffix}'
            if path == '/guides' and 'page' in qs:
                page = qs['page'][0]
                dest = '/guides' if page == '1' else f'/guides/page/{page}'
                return f'{prefix}{dest}{frag}{suffix}'
            if path == '/tools/instances' and 'page' in qs:
                page = qs['page'][0]
                dest = '/tools/instances' if page == '1' else f'/tools/instances/page/{page}'
                return f'{prefix}{dest}{frag}{suffix}'
            return match.group(0)

        text = re.sub(r'(href=")([^"]+)(")', replace_href, text)
    # Never leave accidental localhost URLs or synthetic 404 probe paths in exported HTML/XML.
    text = text.replace('http://127.0.0.1:8090', base)
    text = text.replace('/__static-404-missing-route__', '/404')
    return text


def copy_public_assets(app_dir: Path, wrapper_root: Path, out_dir: Path, site_url: str) -> None:
    pub = app_dir / 'public'
    skip_dirs = {'filament', 'vendor'}
    for src in pub.rglob('*'):
        if not src.is_file():
            continue
        rel = src.relative_to(pub)
        if rel.name in {'index.php', '.htaccess', 'hot'}:
            continue
        if rel.parts[0] in skip_dirs or (len(rel.parts) >= 2 and rel.parts[1] == 'filament'):
            continue
        dst = out_dir / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, dst)
    # Copy public uploaded CMS media to /media/...
    media_src = wrapper_root / 'local/state/app/public'
    if media_src.is_dir():
        for src in media_src.rglob('*'):
            if src.is_file():
                dst = out_dir / 'media' / src.relative_to(media_src)
                dst.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(src, dst)
    robots = out_dir / 'robots.txt'
    robots_text = f'User-agent: *\nAllow: /\nSitemap: {site_url.rstrip("/")}/sitemap.xml\n'
    robots.write_text(robots_text, encoding='utf-8')


def write_vercel_config(out_dir: Path, has_private_api: bool = False) -> None:
    config = {
        '$schema': 'https://openapi.vercel.sh/vercel.json',
        'cleanUrls': True,
        'trailingSlash': False,
        'headers': [
            {
                'source': '/(.*)',
                'headers': [
                    {'key': 'X-Content-Type-Options', 'value': 'nosniff'},
                    {'key': 'Referrer-Policy', 'value': 'strict-origin-when-cross-origin'},
                ],
            },
            {
                'source': '/(fonts|build|images)/(.*)',
                'headers': [
                    {'key': 'Cache-Control', 'value': 'public, max-age=604800, stale-while-revalidate=86400'},
                ],
            },
            {
                'source': '/(css|js)/(.*)',
                'headers': [
                    {'key': 'Cache-Control', 'value': 'public, max-age=3600, must-revalidate'},
                ],
            },
        ],
    }
    if has_private_api:
        config['functions'] = {
            'api/market/**/*.js': {
                'includeFiles': 'api/_lib/market/market-catalog.json.gz',
                'maxDuration': 30,
            }
        }
    (out_dir / 'vercel.json').write_text(json.dumps(config, indent=2) + '\n', encoding='utf-8')


def verify_export(out_dir: Path, site_url: str) -> dict:
    broken = []
    html_files = sorted(out_dir.rglob('*.html'))
    base = site_url.rstrip('/')
    checked_links = 0
    for page in html_files:
        content = page.read_text(encoding='utf-8')
        assert '127.0.0.1:8090' not in content, f'Localhost leaked into {page}'
        assert '1kzr5xNIezRPlFHVDQrV1P6B7nNScS_R2' not in content, f'Old 0.86 Google Drive link leaked into {page}'
        if page.name != '404.html':
            assert 'Aetherfall-Downloader.zip' not in content or 'Do NOT use the old' in content or 'Do not use the old' in content or '0.86' in content, f'Unexpected downloader ref in {page}'
        for match in re.finditer(r'(?:href|src)="([^"]+)"', content):
            raw = unescape(match.group(1)).strip()
            if not raw or raw.startswith(('#', 'mailto:', 'javascript:', 'data:')):
                continue
            parsed = urlparse(raw)
            if parsed.scheme in ('http', 'https') and f'{parsed.scheme}://{parsed.netloc}'.rstrip('/') != base:
                continue
            path = unquote(parsed.path.split('?')[0])
            if not path or path == '/':
                target = out_dir / 'index.html'
            else:
                rel = path.lstrip('/')
                candidates = [
                    out_dir / rel,
                    out_dir / rel / 'index.html',
                    out_dir / (rel + '.html'),
                ]
                target = next((c for c in candidates if c.is_file()), None)
            checked_links += 1
            if not target:
                broken.append((page.relative_to(out_dir).as_posix(), raw))
    if broken:
        sample = '\n'.join(f'  {src} -> {href}' for src, href in broken[:25])
        raise RuntimeError(f'Found {len(broken)} broken internal link(s)/asset(s):\n{sample}')
    return {'htmlPages': len(html_files), 'internalRefsChecked': checked_links, 'broken': 0}


PRESERVE_IN_VERCEL_OUTPUT = {
    '.git', '.gitignore', '.vercel', 'api',
    'package.json', 'package-lock.json', 'node_modules',
}


def clean_output_keep_git(out_dir: Path) -> None:
    out_dir.mkdir(parents=True, exist_ok=True)
    for child in out_dir.iterdir():
        if child.name in PRESERVE_IN_VERCEL_OUTPUT:
            continue
        if child.is_dir():
            shutil.rmtree(child)
        else:
            child.unlink()


def git_commit_and_push(out_dir: Path, message: str) -> bool:
    status = subprocess.run(['git', '-C', str(out_dir), 'status', '--porcelain'], capture_output=True, text=True, check=True)
    if not status.stdout.strip():
        print('No exported changes to push.')
        return False
    subprocess.run(['git', '-C', str(out_dir), 'add', '-A'], check=True)
    subprocess.run(['git', '-C', str(out_dir), 'commit', '-m', message], check=True)
    subprocess.run(['git', '-C', str(out_dir), 'push', 'origin', 'main'], check=True)
    print('Pushed updated static website to origin/main.')
    return True


def export_site(repo: Path, site: Path | None, out_dir: Path | None, site_url: str, app_dir_override: Path | None = None, push: bool = False) -> dict:
    if site is None or out_dir is None:
        raise ValueError('Pass --site and --output, set AION_DEV_ROOT, or configure tools/dev-workspace.local.json.')
    runtime = find_php_runtime(site)
    with tempfile.TemporaryDirectory(prefix='aetherfall-vercel-') as tmp:
        tmp_path = Path(tmp)
        junctions: list[Path] = []
        try:
            base_app = app_dir_override.resolve() if app_dir_override else find_installed_app_dir(site, tmp_path)
            app_dir = tmp_path / 'app'
            junctions = prepare_app_copy(repo, base_app, app_dir)
            wrapper_root = tmp_path / 'wrapper'
            app_key = read_app_key(site)
            db_path = prepare_wrapper_root(site, wrapper_root, site_url, app_key)
            # Ensure fresh migrations & shipped content from current source apply cleanly to temp DB copy.
            run_php(runtime, app_dir, wrapper_root, ['portable.php', 'aetherfall:website-content', '--no-interaction'])
            disable_dynamic_features(db_path)

            requests, cat_map = collect_requests(db_path)
            rendered_dir = tmp_path / 'dist'
            rendered_dir.mkdir(parents=True)
            # First render pass (also discovers how many instance atlas pages exist).
            spec_path = tmp_path / 'spec.json'
            manifest_path = tmp_path / 'manifest.json'
            spec = {
                'wrapper_root': str(wrapper_root),
                'app_dir': str(app_dir),
                'out_dir': str(rendered_dir),
                'site_url': site_url.rstrip('/'),
                'manifest': str(manifest_path),
                'requests': requests,
            }
            exporter_php = tmp_path / 'export.php'
            exporter_php.write_text(PHP_EXPORTER, encoding='utf-8')
            spec_path.write_text(json.dumps(spec), encoding='utf-8')
            run_php(runtime, app_dir, wrapper_root, [str(exporter_php), str(spec_path)])
            results = json.loads(manifest_path.read_text(encoding='utf-8'))

            # Discover extra paginated pages from /tools/instances page 1.
            atlas_p1 = (rendered_dir / 'tools/instances/index.html').read_text(encoding='utf-8')
            extra_pages = sorted({int(m) for m in re.findall(r'/tools/instances\?page=(\d+)', atlas_p1) if int(m) > 1})
            if extra_pages:
                max_page = max(extra_pages)
                extra_reqs = [{'uri': f'/tools/instances?page={p}', 'out': f'tools/instances/page/{p}/index.html'} for p in range(2, max_page + 1)]
                spec['requests'] = extra_reqs
                spec_path.write_text(json.dumps(spec), encoding='utf-8')
                run_php(runtime, app_dir, wrapper_root, [str(exporter_php), str(spec_path)])
                results.extend(json.loads(manifest_path.read_text(encoding='utf-8')))

            bad = [r for r in results if (r['out'] == '404.html' and r['status'] != 404) or (r['out'] != '404.html' and r['status'] != 200)]
            if bad:
                raise RuntimeError('Unexpected HTTP status while rendering static routes:\n' + json.dumps(bad, indent=2))

            for r in results:
                file_path = rendered_dir / r['out']
                raw = file_path.read_text(encoding='utf-8')
                rewritten = rewrite_static_links(raw, site_url, cat_map, is_html=file_path.suffix == '.html')
                file_path.write_text(rewritten, encoding='utf-8', newline='\n')

            copy_public_assets(app_dir, wrapper_root, rendered_dir, site_url)
            has_private_api = (out_dir / 'api' / 'market').is_dir()
            write_vercel_config(rendered_dir, has_private_api=has_private_api)
            check = verify_export(rendered_dir, site_url)

            clean_output_keep_git(out_dir)
            shutil.copytree(rendered_dir, out_dir, dirs_exist_ok=True)
        finally:
            # Always unlink junctions before TemporaryDirectory cleans up so base_app/vendor is untouched.
            for j in junctions:
                remove_dir_junction(j)

    pushed = False
    if push:
        stamp = datetime.now(timezone.utc).strftime('%Y-%m-%d %H:%M UTC')
        pushed = git_commit_and_push(out_dir, f'Update Aetherfall website ({stamp})')
    return {
        'output': str(out_dir),
        'siteUrl': site_url,
        'routesRendered': len(results),
        **check,
        'pushed': pushed,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=REPO_DEFAULT)
    parser.add_argument('--site', type=Path, default=SITE_DEFAULT, required=SITE_DEFAULT is None)
    parser.add_argument('--output', type=Path, default=OUTPUT_DEFAULT, required=OUTPUT_DEFAULT is None)
    parser.add_argument('--app-dir', type=Path, default=None, help='Optional built app directory override')
    parser.add_argument('--site-url', default=DEFAULT_SITE_URL)
    parser.add_argument('--push', action='store_true', help='Commit and push changes to origin/main')
    args = parser.parse_args()
    result = export_site(args.repo, args.site, args.output, args.site_url, args.app_dir, args.push)
    print(json.dumps(result, indent=2))


if __name__ == '__main__':
    main()
