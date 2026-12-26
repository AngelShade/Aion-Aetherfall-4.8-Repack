# Terath Dredgion Lv 61-65 Quest Icons

Raises `maxlevel_permitted` from `60` to `65` inside both
`Data/Quest/Quest.pak` (`quest.xml`) and `Data/Special01/Quest/Quest.pak`
(`quest_special01.xml`, loaded by `Game.dll 0x99100` when `[0x134e410] != 0`)
for the 10 active Terath Dredgion quests (`30600-30604` Elyos, `30610-30614`
Asmodians), matching the 26 Dec 2026 server overhaul in
`game-server/data/static_data/quest_data/quest_data.xml`.

Without this change, Lv 61-65 characters can accept these quests on the server,
but the client suppresses their quest icons because `quest.xml` still caps them at 60.
`client_level` remains `56` (matching native `56-65` quests), and unused retail
duplicate quests `80601-80610` already carry `min=61`, `max=65` on both sides.

## Build & Verify (staging only; never edits the live client)

```powershell
python client-mods/terath-dredgion-quests/prepare.py `
  --client "<path-to-aion-4.8-client>" `
  --output "<external-dev-workspace>\staging\terath-quest-icons-20261226"

python client-mods/terath-dredgion-quests/test_prepare.py
```

Reuses `client-mods/expanded-warehouse/codec.py` and `client-mods/bundle-opening/prepare_client.py`
so every unrelated quest record and every untouched compressed archive member
(`challenge_task.xml`, `combine_task.xml`, `data_driven_quest.xml`,
`quest_monster.csv`, `quest_script_monster.csv`) is preserved byte-identically
(apart from relocated central-directory offsets).

## Sync & Guard Notes

- **Launcher `CustomQuests.cs` (`--custom-quests-sync`):** owns only custom quest IDs
  (`14979-14999`, `3999`). After `Data/Quest/Quest.pak` is replaced, `--custom-quests-sync`
  detects the updated archive stamp, verifies its owned records are intact, writes 0 archives,
  and refreshes `Mods/CustomQuests/installed.json`.
- **Launcher `Languages.cs` (`--language-sync`):** does not touch `Data/Quest/Quest.pak`.
- **`Mods/GraphicsMenu` / `Mods/AetherfallUI` / `AionUiArt.index` / `AionIconBridge.index`:**
  none guard `Data/Quest/Quest.pak` or `Data/Special01/Quest/Quest.pak`.
- **Not modified (separate follow-up candidate):**
  - `quest_monster.csv` / `quest_script_monster.csv` still list `iddreadgion_03_*_60_*` names
    (`219xxx`); server spawns and `30600`/`30610` use `2333xx` (`IDdreadgion_04_*_65_*`), though
    localized display names in `client_strings_monster.xml` are identical and `STR_DIC_M_*`
    dictionary keys in `quest_q30604.html`/`quest_q30614.html` only exist for `IDDreadgion_03_*_60_*`.
