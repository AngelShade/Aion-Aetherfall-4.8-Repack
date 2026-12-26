# ADR-0003: Unified `aetherfall-mods.properties` Override Tier & Aetherfall Hub Parity

* **Status:** accepted
* **Date:** 2026-12-07 *(implemented 5 December 2026 for Discord suggestion `1575626371525509241`)*
* **Scope:** Server Configuration & Aetherfall Hub (`game-server/configs/Config.java`, `config/aetherfall-mods.properties`, `tools/distribution/gui/HubModsConfig.cs`)

## Context and Problem Statement
GameServer has 51 `.properties` files across `administration/`, `main/`, `network/`, `playerbots/`, `dynamic-events/`, and `season-pass/`. Players wanting to toggle custom mods, scale shop/market prices, or adjust rates/difficulty had to edit `mygs.properties` (risking DB/network misconfiguration) or dig through dozens of config files that could drift across repack updates.

## Decision Drivers
* Give players one clean file and one visual Hub editor (`Mods Config` with 5 categories, 71 controls, and 1-click presets) without risking database or network settings.
* Preserve 100% of existing installs' behavior until a player actively edits a setting.
* Preserve player customizations automatically across repack updates.

## Decision Outcome
1. `Config.java` loads `./config/aetherfall-mods.properties` **last** among config files (after base defaults, named feature configs, and `mygs.properties`), followed only by `ServerAddress` and active timed-event overrides.
2. The shipped `aetherfall-mods.properties` has all keys commented out (`0` active overrides by default).
3. `tools/distribution/gui/HubModsConfig.cs` provides atomic read/write UI editing (preserving manual comments/extra overrides), and `tools/distribution/player_settings.py` preserves `aetherfall-mods.properties` via `mode: properties`.

### Consequences
* **Good:** Clean separation of infrastructure config (`mygs.properties`) from gameplay/mod tuning (`aetherfall-mods.properties`); zero disruption to existing installations.
* **Trade-offs / Guardrails:** Every key in `aetherfall-mods.properties` and `HubModsConfig.cs` must match a real `@Property` in `Config.CONFIGS` (zero unknown keys); adding a new player-facing mod toggle requires updating both server config and Hub parity checks.
