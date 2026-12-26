# Armor Clipping Fixes (`client-mods/armor-clipping-fixes`)

Deterministic CryEngine 1 (`.cgf`) geometry and bone-weight fixes for female character armor clipping across all three LOD levels (`LOD0`, `LOD1`, `LOD2`) for both Elyos Female (`lf`) and Asmodian Female (`df`):

1. **Courageous / Durable Courageous Greaves (`PL_V001_Leg`)**
   - Archives: `objects/pc/lf/mesh/Mesh_Meshes_028.pak`, `objects/pc/df/mesh/Mesh_Meshes_028.pak`
   - Entries: `lfpl_v001_leg.cgf`, `_lod1`, `_lod2` and `dfpl_v001_leg.cgf`, `_lod1`, `_lod2`
   - Root cause fixed: negative rest-pose backside/hip clearance (`-0.19 cm` to `-0.45 cm`, worse on `LOD1`/`LOD2` up to `-1.42 cm`), skirt-to-thigh bone-weight mismatches causing legs and backside to stab through the skirt during walking and running, and inner skirt lining self-clipping (`+1.42 cm` during sprint).
2. **`[Event] Dynasty Heavy Armor` (`CL_Cash_L2HeavyArmor01_body`)**
   - Archives: `objects/pc/lf/mesh/Mesh_Meshes_030.pak`, `objects/pc/df/mesh/Mesh_Meshes_030.pak`
   - Entries: `lfcl_cash_l2heavyarmor01_body.cgf`, `_lod1`, `_lod2` and `dfcl_cash_l2heavyarmor01_body.cgf`, `_lod1`, `_lod2`
   - Root cause fixed: `1.02 cm` left-hip skirt asymmetry (`+16.75 cm` left vs `-17.77 cm` right), a `100% bone_L3_00` back-left hip vertex (`v2180`) pulling the red skirt inward through the left hip during motion, wrong-side cloth weights (`bone_R1_01` on `+X` front-left skirt), and red-skirt/tasset/ruffle layer clipping.

## Usage

```powershell
# 1. Stage verified PAKs outside the client and repository
python client-mods/armor-clipping-fixes/prepare.py `
  --client "<client-root>" `
  --output "<external-staging-dir>"

# 2. Install while Aion is closed (verified external backup + atomic replace + live CGF re-parse)
python client-mods/armor-clipping-fixes/install.py `
  --client "<client-root>" `
  --package "<external-staging-dir>" `
  --backup-root "<external-backup-dir>"

# 3. Verify installed hashes and live CGF integrity
python client-mods/armor-clipping-fixes/install.py `
  --client "<client-root>" `
  --package "<external-staging-dir>" `
  --verify-only

# 4. Rollback to verified original PAKs (while Aion is closed)
python client-mods/armor-clipping-fixes/install.py `
  --client "<client-root>" `
  --restore
```

All untouched entries in each modified `.pak` archive are preserved byte-identically in original entry order using `client-mods/expanded-warehouse/codec.py`.
