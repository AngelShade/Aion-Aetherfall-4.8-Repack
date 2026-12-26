# Wardrobe

Wardrobe replaces **Transmog** in **Game Menu → Additional Functions**. It opens
inside Aion; `/wardrobe` opens the same window.

## Unlock and apply an appearance

1. Buy **Appearance Unlock** from **Cash Shop → Character services** for
   **30,000 Kinah**.
2. Keep the equipment whose appearance you want in Inventory or equip it.
3. Open Wardrobe, choose **Ready to unlock**, and select its appearance.
4. Choose **Unlock Appearance** and confirm. This consumes **one Appearance
   Unlock**. The equipment stays with you.
   To unlock everything at once, choose **Unlock All Ready (N)** and confirm.
   It unlocks every appearance whose item you hold (not the whole catalogue),
   one Appearance Unlock each. With fewer tickets than ready appearances, the
   first ones by name are unlocked. A Shugo Trade Charter makes both free.
5. Select equipment on the right and choose **Try On** on an appearance in the
   left collection, or double-click the appearance. Double-click also tries on a
   dye or a saved outfit. Add appearances to several equipment items, then choose
   **Apply Changes** and confirm. Applying unlocked skins costs no item or Kinah.

Unlocks belong to the account and remain available after the source equipment
is sold or removed. Unlocking the same appearance again does not consume a ticket.
The source's current appearance is collected, including an existing permanent
remodel. Enchantment, sockets, fusion, tempering and other equipment attributes
stay intact. Applying a skin keeps the target equipment's dye.

An appearance that is already applied is accepted without rewriting the item.
It does not prevent the remaining changes in a batch from being applied. A stale
preview that would overwrite a different current appearance is still rejected;
the message names the affected equipment. A saved-inventory mismatch asks you to
log in again and records the differing fields in the server log.

**All appearances** shows eligible client-supported equipment skins; **Locked**
shows skins not collected yet. Search and category buttons narrow the list.
Selecting equipment also filters by compatible equipment type. Race and gender
restrictions still apply. Permanent appearance items and equipment with stats
can both be collected, including items excluded by normal NPC remodeling.
Weapons accept skins of the same weapon type. Armor accepts Cloth, Leather,
Chain, Plate and costume skins on matching body slots. Shield skins work on
shields; headwear and wings use their respective slots. The Costumes category
includes generic appearance armor and clothing. Changing categories clears the
equipment filter so a selected weapon cannot hide the costume collection.
Temporary appearances, test items, Power Shards, Stigmas and accessories without
a visible appearance are excluded.

Hover an item icon for Aion's item tooltip. The center panel contains Aion's
existing native character preview, including its normal, zoom and Aethertech
views. **Left**, **Right**, **Zoom**, **Helmet** and **Combat** use the native
preview controller. Trying on appearances does not change equipment or require
a server request. Locked skins can be tried on but must be unlocked before apply.
**Wings** uses the client's wing-display pose. Trying on a wing appearance
switches to that pose automatically. Wings can be previewed without equipped
wings; applying a wing appearance still requires a wing item.
**Reset Preview** discards staged changes. **Restore Appearance** stages the
selected equipment's original skin; choose **Apply Changes** to save it.
For Asmodian characters, **Back Mane: Shown / Hidden** (`WardrobeMane`) sits
between **Reset Preview** and **Apply Changes**; clicking it immediately toggles
and saves that character's back mane and tail (`toggleMane` →
`player_appearance.hide_mane`) without discarding staged appearance or dye
drafts, refreshing both the live 3D preview and the in-world character.

## Dyes

The **Dyes** tab keeps an account dye palette, like a permanent color collection.
It uses Aion's own dyes: one color per equipment item, the same dye field the
native dye items write. The palette lists every permanent equipment dye with a
client item (Dye:, Legion Reward and event dyes, and flower Petals). Housing
paints, test items and timed dyes (1 to 30 days) are not part of it.

- **Register Dye** consumes one permanent dye from Inventory and adds its color
  for every character on the account. A color already in the palette is not
  consumed again.
- **Aether Palette** (item 168100002, Season Pass free track level 19) opens every
  palette color at once. Choose **Unlock Palette** in the Dyes tab to use it.
  It is not sold in the Cash Shop.
- Select equipment and a color, then **Try On**, or **Try On All** for every
  equipped dyeable item. **Remove Dye** stages the undyed look. Colors that are
  not registered can be tried on, but must be registered before applying.
- **Apply Changes** saves skins and dyes together in one transaction. Palette dyes
  and dye removal are free and unlimited, and replace timed native dyes with a
  permanent color. Items whose appearance Aion marks as not dyeable stay blocked.

The character preview receives each staged color in the native appearance record
(the same 16-byte layout as the equipment appearance packet: item, godstone, dye,
enchant).

## Saved outfits

Equip the items you want, apply their collected appearances, then choose
**Saved Outfits → Save Current Outfit**. Up to 20 named outfits are saved per
account. Saving with an existing name asks to replace it.

**Try On Outfit** stages appearances on the currently equipped items in its saved
slots. **Apply Changes** saves the whole selection in one transaction.
Every slot must exist and match the stored appearance. If any slot is incompatible,
the whole operation is rejected. Outfits contain appearances and palette dyes, not equipment or
stats. Dyes outside your palette are not saved; outfits saved before Dyes keep the current dyes. Original appearances are stored as “use this item's original skin”.

## Server files and database

The GameServer creates seven dedicated InnoDB tables at startup from
`config/wardrobe/schema.sql`:

- `wardrobe_accounts`: account transaction locks.
- `wardrobe_skins`: permanent account appearance collection.
- `wardrobe_outfits`: named equipped appearance sets.
- `wardrobe_requests`: completed request receipts to prevent repeated consumption.
- `wardrobe_dyes`: registered palette colors per account.
- `wardrobe_palettes`: accounts that used an Aether Palette.
- `wardrobe_outfit_dyes`: saved outfit dyes per slot (-1 for no dye).
- `player_appearance.hide_mane`: per-character Asmodian back mane/tail toggle (`TINYINT(1) NOT NULL DEFAULT 0`, added automatically at startup by `PlayerAppearanceDAO.ensureSchema()`).

The existing `inventory` table must also use InnoDB. Ticket consumption and the
collection insert commit in one transaction. Equipment appearance changes commit
before the live item packets are sent; a failed item update rolls back the entire
appearance batch. One equipment appearance broadcast follows each committed batch.
A refresh failure after a committed update
disconnects the character and blocks stale inventory saves until its next login.

The dedicated item is **168100001**, Appearance Unlock. Server template:
`data/static_data/items/item_templates.xml`; offer:
`config/ingameshop/marketplace_cash.tsv`. The client builder installs the matching
item and English strings. The existing Pattern Reshaper item remains available
for standard NPC remodeling.

Deploy the compiled GameServer JAR, `config/wardrobe/`, item templates and cash
catalog together. Restart GameServer after characters are offline. No account
collection is populated automatically and no existing equipment is consumed.

## Client installation and rollback

Use the existing `client-mods/transmog-menu/build_package.py` builder and
`Install.ps1` installer. Its manifest includes Wardrobe, the matching client item,
native icon index and the signed addon package. Close Aion before installation.
The installer checks source hashes, backs up each file and verifies replacements.
The stock `Pub.key` remains unchanged; addon archives use `Addon.key`.

When the native Graphics menu is installed, the builder also preserves its
checkbox hooks and native cursor patch. It stages matching graphics package and
installation records with new restore baselines. Removing Graphics or DXVK then
keeps the current Wardrobe, Inventory and market modifications. Unknown later
client changes still cause installation or launcher verification to stop.

Restore the exact recorded client backup with `Restore.ps1` while Aion is closed.
It restores the old client item archive and icon index together. Restore the
matching server deployment backup if reverting the service. Keep the new database
tables when reverting so unlocked collections are not lost.

The button uses the new collection. `.transmog` remains the standard NPC remodel
command and still follows its original material and cost rules.

## Verification

Appearance browsing caches short-lived account collection reads and compatible
race/gender catalogs. The client keeps a short browsing cache and redraws only
changed panels. Selecting or trying on a skin stays local. Native preview updates
are combined after a short delay; item icons retain the 512-texture native cache.

The native integration reparents the client's three character views while Wardrobe
is open and restores them when it closes or either dialog is destroyed. It does
not recreate a character model. Confirmation dialogs temporarily hide the native
views so the model cannot cover the confirmation text. Other Item Preview windows
retain their existing callback and detach the Wardrobe preview before opening.

Mouse controls: left-drag to rotate, right-drag to reposition, and scroll over
the character to zoom. Reset Preview restores the camera and clears staged
appearances. Mouse input over other panels keeps its normal behavior.

The build, isolated database transaction checks, native route/fullscreen/preview
checks and browser fixture checks are automated. Browser checks exercise search,
unlock confirmation, repeated clicks, saved outfits and 1024–5120 pixel layouts.
These fixtures do not unlock anything on a real account.

After installation, verify in Aion: menu entry, fullscreen layout, cursor-following
item tooltips, native preview, one ticket consumed for one unlock, source equipment
retained, free apply, outfit apply and persistence after relogging. Also summon a
pet and open Additional Functions to confirm stock model and addon signing together.
