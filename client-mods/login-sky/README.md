# Classic Login Sky — Moonie contribution

[PR #10](https://github.com/AngelShade/Aion-Aetherfall-4.8-Repack/pull/10) supplied `aion-login-sky.py`, retained byte-for-byte. The active Classic login build uses the authentic 1.0.2.11 purple/lavender sky and original 1.x drifting clouds with Classic v8 framing and zero sun/bloom whiteout (`use_lensflare="0"`).

Build from the archived 0.98.28 v8 scene in a fresh external folder:

```text
python client-mods/login-sky/prepare.py --baseline <v8-stage> --classic <1.x-client-root> --output <fresh-external-stage>
```

The wrapper hash-checks both baseline files, invokes the unchanged contributor script with `--classic`, verifies the contributor's output hashes, then enables `Render_SkyCloud="1"` in `leveldata.xml` for the 4.8 renderer while keeping the donor mission intact (no experimental sun/lensflare or 5x cloud-washout overrides). The final `receipt.json` lists the 6-file cohort: `Levels/login_classic/Level.pak`, `Data/skybox/xml/login_classic.xml`, `lf1daylight_12.dds`, `lf1daylight_34.dds`, `lf1daylight_5.dds`, and `login_clouds.dds`. For the optional blue-sky cloud-only fallback, replace `--classic <1.x-client-root>` with `--cloud-only <1.x-client-root>` (uses unmodified 1.x `login_clouds.dds` and `use_lensflare="0"`). Both builds belong to the Classic login option; Modern uses the stock login scene.

Run the contributor script only through this isolated stage. Back up the current files and inventory before delivery, and verify the login scene with the client running.
