"""Docs-as-Code integrity and anti-drift verifier for Aion Aetherfall 4.8.

Checks:
1. Every local markdown link in living docs resolves to an existing path.
2. Every directory in client-mods/ is documented in client-mods/README.md.
3. Every C++ header in client-mods/aetherfall-core/*.h is documented in
   docs/architecture/CLIENT_RUNTIME_AND_HOOKS.md.
4. Shared skills in plugins/aion-48-development-studio/skills/ and
   .opencode/skills/ stay byte-identical (zero skill drift).
5. No stray dated session reports (*_20YYMMDD.md) accumulate in top-level docs/.
6. No personal machine paths leak into Git-trackable living docs.

Usage:
    python tools/check-docs.py
"""
from __future__ import annotations

import hashlib
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
DOCS = ROOT / "docs"

LINK_RE = re.compile(r"\[[^\]]*\]\(([^)]+)\)")
DATED_DOC_RE = re.compile(r"_20\d{6}")
PERSONAL_PATH_RE = re.compile(
    r"(?:C:[/\\]Users[/\\]|D:[/\\]Proiecte[/\\]|C:[/\\]Git[/\\]aion-server)",
    re.IGNORECASE,
)

SHARED_SKILLS = [
    "aion-development/SKILL.md",
    "aion-native-client/SKILL.md",
    "aion-native-client/references/aetherfall-interface.md",
    "aion-playerbots/SKILL.md",
    "aion-repack/SKILL.md",
]


def sha256(path: pathlib.Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def check_links(errors: list[str]) -> int:
    files: list[pathlib.Path] = []
    for rel in (
        "docs/INDEX.md",
        "client-mods/README.md",
        "client-mods/aetherfall-core/ARCHITECTURE.md",
        "client-mods/aetherfall-ui/README.md",
        "tools/README.md",
        "docs/BUILD_DELIVERY_WORKFLOW.md",
        "docs/PLAYERBOTS.md",
        "docs/PLAYERBOTS_CLASS_STRATEGIES.md",
        "docs/PLAYERBOTS_CURRENT_STATUS.md",
        "docs/PLAYERBOTS_PORT_SCOPE.md",
        "docs/PLAYERBOTS_SUBSYSTEM_INVENTORY.md",
        "docs/BEYONDAIONSHARP_COMPARISON.md",
        "docs/DECOMPOSABLE_PR_REVIEW.md",
        "docs/archive/README.md",
    ):
        p = ROOT / rel
        if p.is_file():
            files.append(p)
    for sub in ("architecture", "guides", "adr"):
        sp = DOCS / sub
        if sp.is_dir():
            files.extend(sorted(sp.glob("*.md")))

    checked = 0
    for md in files:
        txt = md.read_text(encoding="utf-8", errors="replace")
        # Skip fenced code blocks when checking links
        in_fence = False
        for lineno, line in enumerate(txt.splitlines(), 1):
            stripped = line.strip()
            if stripped.startswith("```"):
                in_fence = not in_fence
                continue
            if in_fence:
                continue
            for raw_target in LINK_RE.findall(line):
                target = raw_target.strip().split()[0]
                if not target or target.startswith(("#", "http://", "https://", "mailto:", "file://")):
                    continue
                target_path = target.split("#", 1)[0]
                if not target_path:
                    continue
                checked += 1
                resolved = (md.parent / target_path).resolve()
                if not resolved.exists():
                    rel_md = md.relative_to(ROOT).as_posix()
                    errors.append(f"[BROKEN LINK] {rel_md}:{lineno} -> {raw_target}")
    return checked


def check_client_mods_catalog(errors: list[str]) -> int:
    catalog_path = ROOT / "client-mods" / "README.md"
    if not catalog_path.is_file():
        errors.append("[MISSING CATALOG] client-mods/README.md does not exist")
        return 0
    txt = catalog_path.read_text(encoding="utf-8", errors="replace")
    dirs = sorted(
        d.name for d in (ROOT / "client-mods").iterdir()
        if d.is_dir() and d.name != "__pycache__"
    )
    for name in dirs:
        if f"`{name}`" not in txt:
            errors.append(f"[UNCATALOGED CLIENT MOD] client-mods/{name} missing from client-mods/README.md")
    return len(dirs)


def check_core_hooks_atlas(errors: list[str]) -> int:
    atlas_path = DOCS / "architecture" / "CLIENT_RUNTIME_AND_HOOKS.md"
    if not atlas_path.is_file():
        errors.append("[MISSING ATLAS] docs/architecture/CLIENT_RUNTIME_AND_HOOKS.md does not exist")
        return 0
    txt = atlas_path.read_text(encoding="utf-8", errors="replace")
    headers = sorted(p.name for p in (ROOT / "client-mods" / "aetherfall-core").glob("*.h"))
    for name in headers:
        if f"`{name}`" not in txt:
            errors.append(
                f"[UNDOCUMENTED HOOK HEADER] client-mods/aetherfall-core/{name} "
                "missing from docs/architecture/CLIENT_RUNTIME_AND_HOOKS.md"
            )
    return len(headers)


def check_skill_parity(errors: list[str]) -> int:
    plugins_dir = ROOT / "plugins" / "aion-48-development-studio" / "skills"
    opencode_dir = ROOT / ".opencode" / "skills"
    if not plugins_dir.is_dir() or not opencode_dir.is_dir():
        return 0
    checked = 0
    for rel in SHARED_SKILLS:
        p1 = plugins_dir / rel
        p2 = opencode_dir / rel
        if not p1.is_file():
            errors.append(f"[MISSING CANONICAL SKILL] plugins/.../skills/{rel}")
            continue
        if not p2.is_file():
            errors.append(f"[MISSING OPENCODE SKILL] .opencode/skills/{rel}")
            continue
        checked += 1
        if sha256(p1) != sha256(p2):
            errors.append(f"[SKILL DRIFT] {rel} differs between plugins/ and .opencode/skills/")
    return checked


def check_no_stray_dated_docs(errors: list[str]) -> int:
    strays = sorted(
        p.name for p in DOCS.iterdir()
        if p.is_file() and p.suffix == ".md" and DATED_DOC_RE.search(p.name)
    )
    for name in strays:
        errors.append(
            f"[STRAY DATED REPORT] docs/{name} should be in docs/archive/sessions-2026/"
        )
    return len(strays)


def check_no_personal_paths_in_tracked_living_docs(errors: list[str]) -> int:
    tracked_living = [
        DOCS / "INDEX.md",
        ROOT / "client-mods" / "README.md",
        ROOT / "tools" / "README.md",
    ]
    for sub in ("architecture", "guides", "adr"):
        sp = DOCS / sub
        if sp.is_dir():
            tracked_living.extend(sorted(sp.glob("*.md")))
    checked = 0
    for md in tracked_living:
        if not md.is_file():
            continue
        checked += 1
        for lineno, line in enumerate(md.read_text(encoding="utf-8", errors="replace").splitlines(), 1):
            m = PERSONAL_PATH_RE.search(line)
            if m:
                rel = md.relative_to(ROOT).as_posix()
                errors.append(f"[PERSONAL PATH] {rel}:{lineno} contains '{m.group(0)}'")
    return checked


def main() -> int:
    errors: list[str] = []
    n_links = check_links(errors)
    n_mods = check_client_mods_catalog(errors)
    n_hooks = check_core_hooks_atlas(errors)
    n_skills = check_skill_parity(errors)
    n_strays = check_no_stray_dated_docs(errors)
    n_privacy = check_no_personal_paths_in_tracked_living_docs(errors)

    print(
        f"check-docs: links={n_links}, client_mods={n_mods}, "
        f"core_headers={n_hooks}, shared_skills={n_skills}, "
        f"stray_dated_docs={n_strays}, privacy_checked={n_privacy}"
    )
    if errors:
        print(f"FAILED with {len(errors)} issue(s):")
        for e in errors:
            print("  " + e)
        return 1
    print("PASS: all living documentation checks succeeded.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
