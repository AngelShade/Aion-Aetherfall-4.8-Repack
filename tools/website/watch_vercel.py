"""Watch local website source and CMS changes, then auto-export and push to Vercel via GitHub."""
import argparse
import os
import sys
import time
from datetime import datetime, timezone
from pathlib import Path

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parent))
from export_vercel import DEFAULT_SITE_URL, OUTPUT_DEFAULT, REPO_DEFAULT, SITE_DEFAULT, export_site


def snapshot(repo: Path, site: Path) -> dict[str, tuple[int, int]]:
    items: dict[str, tuple[int, int]] = {}
    roots = [
        repo / 'website',
        repo / 'CHANGELOG.md',
        repo / 'game-server/config/schedule/siege_schedule.xml',
        site / 'local/website.sqlite',
        site / 'local/website.sqlite-wal',
        site / 'local/state/app/public',
    ]
    skip = {'.git', 'node_modules', 'vendor', 'storage', 'tests'}
    for target in roots:
        if target.is_file():
            st = target.stat()
            items[str(target)] = (st.st_mtime_ns, st.st_size)
        elif target.is_dir():
            for root, dirs, files in os.walk(target):
                dirs[:] = [d for d in dirs if d not in skip]
                for name in files:
                    if name.endswith('.log'):
                        continue
                    p = Path(root) / name
                    try:
                        st = p.stat()
                        items[str(p)] = (st.st_mtime_ns, st.st_size)
                    except OSError:
                        continue
    return items


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=REPO_DEFAULT)
    parser.add_argument('--site', type=Path, default=SITE_DEFAULT)
    parser.add_argument('--output', type=Path, default=OUTPUT_DEFAULT)
    parser.add_argument('--site-url', default=DEFAULT_SITE_URL)
    parser.add_argument('--interval', type=float, default=3.0)
    parser.add_argument('--debounce', type=float, default=5.0)
    parser.add_argument('--once', action='store_true', help='Run one export+push and exit')
    args = parser.parse_args()

    if args.once:
        res = export_site(args.repo, args.site, args.output, args.site_url, push=True)
        print(res, flush=True)
        return

    log_path = args.site / 'local/vercel-autosync.log'

    def log(msg: str) -> None:
        line = f'[{datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M:%SZ")}] {msg}'
        print(line, flush=True)
        try:
            log_path.parent.mkdir(parents=True, exist_ok=True)
            with log_path.open('a', encoding='utf-8') as f:
                f.write(line + '\n')
        except OSError:
            pass

    log(f'Watching {args.repo / "website"} and {args.site / "local/website.sqlite"} -> {args.output}')
    last = snapshot(args.repo, args.site)
    pending_since: float | None = None
    while True:
        time.sleep(args.interval)
        current = snapshot(args.repo, args.site)
        if current != last:
            last = current
            pending_since = time.monotonic()
            continue
        if pending_since is not None and (time.monotonic() - pending_since) >= args.debounce:
            pending_since = None
            log('Change detected; exporting static site and pushing to Vercel...')
            try:
                res = export_site(args.repo, args.site, args.output, args.site_url, push=True)
                log(f'Done: {res["routesRendered"]} routes, pushed={res["pushed"]}')
            except Exception as exc:
                log(f'ERROR: {exc}')


if __name__ == '__main__':
    main()
