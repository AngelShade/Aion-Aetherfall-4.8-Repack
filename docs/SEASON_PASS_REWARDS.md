# Solorius Starlight (`2026-christmas`) reward catalog

This is a server-configured Aetherfall winter season using verified Aion 4.8 item templates, native icons, native item stats, and native box opening behavior. There are 90 permanent reward slots across 3 tracks × 30 levels, zero serum (`162xxx`) or Dye filler, zero timed pets, and **zero instant-level skips** (`advancedLevels=0`).

## Pricing and economy discipline

| Pass | Kinah Cost | Instant Levels | Included Account Boons (57 days) |
| --- | ---: | ---: | :--- |
| Free | 0 | 0 | — |
| Premium | 15,000,000 | 0 | **Shugo Trade Charter** (`+30%` All XP, `+5%` Central Market net return) |
| Advanced Premium | 35,000,000 | 0 | **Shugo Trade Charter** + **Grace of the Tower** (`+20%` Drop Rate, `+20,000` Market Warehouse) |
| Premium → Advanced | 20,000,000 | 0 | Upgrades to full Advanced track & both 57-day boons |

Pricing acts as a real Aion 4.8 endgame Kinah sink (`15M` / `35M` Kinah) rather than trivial pocket change, while endgame power items are tightly budgeted so dungeons, Abyss sieges, crafting, and the Central Market remain the primary progression loop. No Mythic endgame weapon/shield handouts (`Nether Dragon King's Sealed Box` removed) are given on the track.

## Track totals

Paid columns list the additional rewards on that track. Premium also includes Free; Advanced also includes Free and Premium. Every item requires reaching its season level through gameplay missions.

| Reward family | Free | Premium additional | Advanced additional | Combined 3-track total |
| --- | ---: | ---: | ---: | ---: |
| **Omega Enchantment Stone** | 0 | 1 | 3 | **4** |
| **[Event] Tempering Solution** | 0 | 1 | 3 | **4** |
| **Assured Greater Felicitous Socketing (Mythic)** | 0 | 1 | 1 | **2** |
| **Assured Greater Felicitous Socketing (Eternal)** | 0 | 1 | 0 | **1** |
| **Felicitous Socketing (Fabled / Eternal / Mythic)** | 2 Fabled | 2 Eternal | 2 Mythic | **6** |
| **Enchantment Stones (Alpha / Beta / Gamma / Delta / Epsilon)** | 2α, 2β, 2γ, 2δ | 2γ, 4δ, 2ε | 2δ, 2ε | **20** |
| **Supplements & Greater Supplements** | 10 Gr. Fabled | 10 Et., 10 Gr. Et. | 10 My., 10 Gr. My. | **50** |
| **Composite Manastone Choice Bundles (`188052741`)** | 0 | 1 | 1 | **2** |
| **Random Composite Manastone Bundles (Middle / High)** | 1 Mid | 2 High | 1 High | **4** |
| **[Event] Ceramium Medal Box (1–3 medals each)** | 1 | 3 | 4 | **8** (8–24 medals) |
| **Chargeable Stigma Bundles (Normal / Greater / Major)** | 1 Normal | 1 Normal, 1 Greater | 1 Greater, 1 Major | **5** |
| **[Event] Empyrean Plume Chest** | 0 | 0 | 1 | **1** |
| **Ancient Coins / Blood Marks / AP Crowns** | 90 AC / 40 BM / 2 Ancient | 2 Greater Crowns | 2 Major Crowns | **90 AC, 40 BM, 6 Crowns** |
| **Scrolls, Revival & Amulets** | 30 scrolls, 2 revival, 4 XP amulets | 30 crit scrolls, 2 drop amulets | 3 drop amulets | **60 scrolls, 2 revival, 9 amulets** |
| **Solorius Candy & Mystery Boxes** | 4 candy boxes, 1 mystery box | 3 candy boxes | 3 candy boxes, 1 mystery box | **10 candy, 2 mystery** |
| **Festive Cosmetics, Emote & Housing** | Lv 5 Deer Hat, Lv 15 Snowman Emote, Lv 25 Solorius Furniture Set Box, **Lv 30 Dashing Solorius Costume** | Lv 5 Siel's Solorius Beret, Lv 15 Snowkissed Boarding Hat, Lv 20 Snowkissed Boarding Outfit, Lv 25 Aether Palette | Lv 5 Snowman Skin, Lv 10 Refined Santa Coat, Lv 15 Frosted Ensemble | **11 festive cosmetics/housing** |
| **Permanent Companions, Mount & Mythic Wings** | — | Lv 10 **Snowy Radama Egg**, **Lv 30 Snowkissed Aetherboard** | Lv 25 **[Event] Stormwing Egg**, **Lv 30 Trillirunerk's Ice Flame Feather** (Lv 65 Mythic) | **2 pets, 1 mount, 1 Mythic wings** |

## Milestone structure (every 5 levels)

| Level | Free Track | Premium Track | Advanced Track |
| :---: | :--- | :--- | :--- |
| **5** | `[Event] Solorius Deer Hat` (`125040048`) | `Siel's Solorius Beret` (`125040125`) | `Snowman Skin` (`110900680`) |
| **10** | `[Event] Unidentifiable Solorius Box` (`188051720`) | `Snowy Radama Egg` (`190020061`, permanent pet) | `Refined Santa Coat` (`110900961`) |
| **15** | `[Emotion Card] Snowman` (`169600206`) | `Snowkissed Boarding Hat` (`125045436`) | `Frosted Ensemble` (`110900508`) |
| **20** | Chargeable Normal Stigma Bundle (`188053750+`) | `Snowkissed Boarding Outfit` (`110900738`) | `[Event] Empyrean Plume Chest` (`188053321`) |
| **25** | `Solorius Furniture Set Box` (`188051879`) | `Aether Palette` (`168100002`, Wardrobe dye palette) | `[Event] Stormwing Egg` (`190020133`, auto-loot + 2 buffs) |
| **30** | **`Dashing Solorius Costume`** (`110900932`) | **`Snowkissed Aetherboard`** (`190100128`, permanent mount) | **`Trillirunerk's Ice Flame Feather`** (`187060166`, Mythic Lv 65 wings) |

## Box provenance and verification

Every reward box is validated against `game-server/data/static_data/items/item_templates.xml`, `game-server/data/static_data/decomposable_items/decomposable_items.xml`, `game-server/config/central-market/media/icon_sources.tsv`, and `WardrobeIcons.lua` (with `EXTRA_ICONS` covering `168100002` `Aether Palette` via `Data/Items/icon_cash_item_dye_pack_01_64`):

| Native box | Verified opening behavior |
| --- | --- |
| `188053940` `[Event] Santa Dandi Transformation Candy Box` | Faction-matched festive transformation candies (`PC_ALL`) |
| `188053848` `Healthy Polar Bear Transformation Candy Box` | Faction-matched festive polar bear transformation candies (`PC_ALL`) |
| `188051720` `[Event] Unidentifiable Solorius Box` | Random festive Solorius consumables or holiday decor |
| `188051879` `Solorius Furniture Set Box` | Complete Solorius housing collection (Display, Functional, Decorative, Garden packs) |
| `188053904` / `188053905` / `188053745` Composite Bundles | Random middle-grade or high-grade composite manastone |
| `188052741` `[Event] Brilliant Composite Manastone Bundle` | Choose 1 of 18 level-60/65 composite manastones |
| `188053321` `[Event] Empyrean Plume Chest` | Choose Attack or Magic Boost plume for the character's faction |
| `188053666` `[Event] Ceramium Medal Box` | 1–3 Ceramium Medals |
| `188053750`–`188053782` Stigma Bundles | 33 class-matched chargeable Normal / Greater / Major stigma pools (base classes ascend before claiming) |

Sixteen separate restored native box IDs (`188052187`, `188052555`, `188053068`, `188053975`, `188053976`, `188053979`–`188053989`) remain intact in `decomposable_items.xml`; see [restoration evidence](RESTORED_REWARD_BOXES.md).

Run `python client-mods/season-pass/verify_rewards.py` to validate all 90 slots, 33 class stigma bundles, non-empty box contents, stack/permanence rules, native icons, and anti-handout totals.
