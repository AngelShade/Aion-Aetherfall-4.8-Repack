# Architecture Decision Records (ADRs)

We record important, hard-to-reverse, or non-obvious architectural choices using the **MADR (Markdown Architectural Decision Records)** format so future sessions understand **why** the system is built the way it is and never undo hard-won constraints.

## Decision Log

| ID | Status | Decision |
| :--- | :---: | :--- |
| [ADR-0001](ADR-0001-client-runtime-hooks-and-pe-constraints.md) | Accepted | Place new native client hooks in `AetherfallCore.dll` (byte-guarded runtime relays + Win32 `SetWindowSubclass`) instead of adding `Game.dll` PE sections or raw `.text` call-site patches. |
| [ADR-0002](ADR-0002-aetherfall-core-vs-aetherfall-ui-ownership.md) | Accepted | Split ownership cleanly: `aetherfall-core` owns the modular Lua HUD, Core DLL, and startup XML shells; `aetherfall-ui` owns the switchable skin recolourer. |
| [ADR-0003](ADR-0003-server-config-precedence-and-hub-parity.md) | Accepted | Load `aetherfall-mods.properties` as the highest-precedence file override after `mygs.properties` and keep 1:1 verified key parity with Aetherfall Hub. |
| [ADR-0004](ADR-0004-documentation-architecture-and-anti-drift.md) | Accepted | Organize full-project docs around arc42 + C4 + Diátaxis + ICD, archive dated session logs out of top-level `docs/`, and enforce anti-drift via `tools/check-docs.py`. |

---

## MADR Template (Copy for New Decisions)

```markdown
# ADR-XXXX: <Short Decision Title>

* **Status:** proposed | accepted | superseded by ADR-YYYY
* **Date:** YYYY-MM-DD
* **Scope:** Client | Server | Contracts | Distribution | Governance

## Context and Problem Statement
What technical constraint, bug pattern, or architectural tension forced a decision?

## Decision Drivers
* Driver 1
* Driver 2

## Considered Options
1. Option A
2. Option B

## Decision Outcome
Chosen option and why.

### Consequences
* **Good:** ...
* **Trade-offs / Guardrails:** ...
```
