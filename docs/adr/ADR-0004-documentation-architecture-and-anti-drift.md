# ADR-0004: Full-Project Living Documentation Architecture & Anti-Drift Verification

* **Status:** accepted
* **Date:** 2026-12-07
* **Scope:** Governance & Documentation (`docs/`, `client-mods/README.md`, `tools/README.md`, `AGENTS.md`, `plugins/`, `.opencode/`, `tools/check-docs.py`)

## Context and Problem Statement
Prior to December 2026, repository documentation had no entry index (`docs/INDEX.md` did not exist), mixed **150 dated session/incident reports (80%)** flat inside `docs/` alongside 19 tracked evergreen docs, accumulated an **888 KB (6,436-line) `project-notes/current-state.md`**, left 47 `client-mods/` and 32 `aetherfall-core` hook headers uncataloged, harbored live contradictions (e.g., lazy XML vs startup XML), and drifted 5/5 duplicated skills between `plugins/aion-48-development-studio/skills/` and `.opencode/skills/`. Consequently, agents repeatedly lacked visibility into real client/server chains (leading to 10 consecutive builds `1.3.48 -> 1.3.58` on one client dialogue feature).

## Decision Drivers
* Give every developer and AI agent a complete, single-entry map of the **entire** project (client, server, contracts, build/repack, Hub, website, Discord) before touching code.
* Separate living architecture/contracts/runbooks (arc42 + C4 + Diátaxis + ICD + MADR) from chronological session logs and auto-generated runtime inventories.
* Prevent future documentation and skill drift mechanically rather than relying on memory.

## Decision Outcome
1. Establish [docs/INDEX.md](../INDEX.md) as the single task-routing index pointing to `docs/architecture/`, `docs/guides/`, `docs/adr/`, `client-mods/README.md`, `tools/README.md`, and evergreen feature specs.
2. Archive dated `*_2026MMDD.md` session reports into `docs/archive/sessions-2026/` (updating internal markdown links while preserving every script-referenced path) and roll historical `project-notes/current-state.md` entries into an indexed `project-notes/agent-history/` snapshot.
3. Embed a mandatory **5-Point Pre-Edit Chain-Trace Gate** into `AGENTS.md` and the unified skills (`plugins/aion-48-development-studio/skills/` as canonical source, synced cleanly to `.opencode/skills/`).
4. Ship `tools/check-docs.py` to mechanically verify internal links, `client-mods/` coverage, `aetherfall-core/*.h` hook registry coverage, and skill parity.

### Consequences
* **Good:** Any agent or developer can see full client, server, and cross-boundary chains in 2 minutes before making changes; proven `Game.dll` RVAs and contracts stop vanishing into append-only logs.
* **Trade-offs / Guardrails:** Structural changes (new client mods, new native hook headers, new cross-boundary contracts) must update the corresponding living doc in the same change and pass `python tools/check-docs.py`.
