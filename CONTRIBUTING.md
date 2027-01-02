# Contributing to Aion Aetherfall 4.8

Thanks for helping improve Aetherfall. This guide covers branch conventions, local build setup, team coordination, and pull request rules for working on the `4.8` source tree.

## 1. Branching & Where to Start

All source code lives on the **`4.8`** branch — do **not** branch from or open pull requests against `main` (which is used only for the updater's `latest-update.json` and landing README).

```powershell
git clone --branch 4.8 --single-branch https://github.com/AngelShade/Aion-Aetherfall-4.8-Repack.git
cd Aion-Aetherfall-4.8-Repack
git checkout -b fix/short-description
```

Keep your branch current before starting work and before opening a pull request:

```powershell
git fetch origin 4.8
git rebase origin/4.8
```

Before changing an unfamiliar system, start with the architecture docs:

- [docs/INDEX.md](docs/INDEX.md) — task routing table and architecture/contract maps
- [client-mods/README.md](client-mods/README.md) — catalog of client mod directories and build tools
- [tools/README.md](tools/README.md) — build, verification, distribution, and website tooling

## 2. Prerequisites & External Workspace (`AION_DEV_ROOT`)

- **Server (Java):** **JDK 25** (`maven.compiler.release` is `25`), **Maven**, **Python 3**, and **Git** on `PATH`.
- **Client mods (optional):** **Visual Studio C++ Build Tools** (MSVC x64) for `AetherfallCore.dll` and `AionIconBridge.dll`, **Python 3**, and a local extracted Aetherfall repack client for testing.
- **Hub / Setup (optional):** Windows built-in **.NET Framework 4.x `csc.exe`** (no extra SDK required for `build-setup.ps1`).

Build outputs stay **outside** the source checkout. Configure `AION_DEV_ROOT` (or write the absolute path into a Git-ignored `.aion-dev/workspace-root.txt` file). If neither is set, `tools/build-components.ps1` defaults to `$env:USERPROFILE\Aetherfall-build`:

```powershell
$env:AION_DEV_ROOT = Join-Path $env:USERPROFILE 'Aetherfall-build'
```

> **Note:** A few older helper scripts under `client-mods/` and `tools/` expect `AION_DEV_ROOT` or explicit CLI path flags (for example, pointing to your local repack/client folder). Always pass flags or set `AION_DEV_ROOT` rather than hardcoding machine paths into committed files.

## 3. Building & Testing Locally

### Server (`game-server`, `login-server`, `chat-server`, `commons`)

```powershell
$env:AION_DEV_ROOT = Join-Path $env:USERPROFILE 'Aetherfall-build'
powershell -NoProfile -File .\tools\build-components.ps1 -Modules 'game-server' -Online
```

- When changing `commons/`, `login-server/`, or `chat-server/`, build all three together:
  `-Modules 'game-server,login-server,chat-server'`
- After the first build populates your Maven cache, you can omit `-Online` for faster offline builds.
- Maven tests are skipped by default; compiled artifacts and packaged resources are written to a fresh directory under `$env:AION_DEV_ROOT\staging\target\`.

### Aetherfall Hub / Setup (optional)

```powershell
powershell -NoProfile -File .\tools\distribution\gui\build-setup.ps1 -OutputExePath (Join-Path $env:AION_DEV_ROOT 'Aetherfall Hub.exe')
```

### Testing Against a Local Repack

1. Install the public repack in its own folder (keep `Client`, `Server`, and `Control` together).
2. Stop the servers before replacing files.
3. Back up the files you are replacing, then copy only the changed build outputs (for example `libs/game-server-4.8-SNAPSHOT.jar` and any modified `config/` or `data/` files) into the repack's `Server/`.
4. Restart the affected server(s) and test your change in-game.

### Pre-PR Checks

Run these from the repo root before opening a pull request:

```powershell
python tools/check-docs.py
git diff --check
```

For server or PlayerBot changes, also run the relevant targeted checks listed in `tools/check-source-build.py` against your fresh build output.

## 4. Team Coordination

To keep multiple contributors working smoothly without conflicts:

- **Coordinate before editing binary files** (`game-server/data/geo/models.mesh`, `.geo`, `.dds`, `.png`) — Git cannot auto-merge them.
- **Avoid unrelated edits in large shared files** such as `item_templates.xml`, `npc_templates.xml`, `quest_data.xml`, `aetherfall_core.cpp`, `icon_bridge.cpp`, and `CHANGELOG.md`. Keep diffs minimal and never reformat unrelated lines.
- **Maintainer-only actions:** Repack sync, GitHub Releases (`main` / `latest-update.json`), website deploys, and forum/Discord release announcements are handled by the maintainer after merging PRs. Contributors only need to open PRs against `4.8`.

## 5. Pull Request Rules

1. **Target `4.8`** with one focused change per pull request (split unrelated fixes into separate PRs).
2. **Keep docs in sync:** If you change hooks, cross-boundary contracts, or config keys, update the matching file under `docs/architecture/` in the same PR.
3. **Player-facing changelog note:** For player-visible fixes or features, add a short, clear bullet under `## Next update` in [CHANGELOG.md](CHANGELOG.md).
4. **Never commit secrets or local state:** Do not commit credentials, `mygs.properties` / `myls.properties` / `mycs.properties`, local databases, personal machine paths, build outputs, logs, or receipts. Review `git diff --cached` before committing and never use `git add -f` on ignored files.
5. **Describe what was tested:** State clearly in the PR description which build, automated checks, and live in-game tests you ran, and call out anything that still needs live gameplay verification.
